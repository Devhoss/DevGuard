package com.devhoss.devguard.sessions;

import com.devhoss.devguard.environment.ConfigValidator;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.environment.EnvironmentController;
import com.devhoss.devguard.environment.OperationResult;
import com.devhoss.devguard.environment.SettingGateway;
import com.devhoss.devguard.profiles.Profile;
import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingValue;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Timed-session lifecycle: start (capture → persist → schedule → drift-check → guarded
 * apply), crash reconciliation, and conflict-aware restoration — all through the one
 * existing `EnvironmentController` engine and `SessionStore` journal.
 *
 * <p>Crash-safety invariants: the recovery snapshot is persisted before any system
 * write; every write is journaled `INTENT` before it happens and terminally phased
 * after its verify read; state transitions are conditional updates. A crash at any
 * boundary leaves a persisted state that {@link #reconcileOnLaunch()} (or the next
 * alarm/boot delivery) can classify from journal + live reads without guessing
 * ownership. Ambiguous writes are never auto-restored.</p>
 */
public final class SessionController {

    /** A requested setting had no known original value at capture time. */
    public static final class UnknownOriginalValueException extends RuntimeException {
        public final SettingId settingId;

        public UnknownOriginalValueException(SettingId settingId) {
            super("No known original value for " + settingId.stableId()
                    + "; automatic restore cannot be guaranteed");
            this.settingId = settingId;
        }
    }

    /** The device changed between snapshot capture and apply; nothing was written. */
    public static final class SessionDriftException extends RuntimeException {
        public final SettingId settingId;

        public SessionDriftException(SettingId settingId) {
            super("Setting " + settingId.stableId()
                    + " changed since the recovery snapshot; start a fresh session");
            this.settingId = settingId;
        }
    }

    /** Alarms could not be installed; the session was aborted before any write. */
    public static final class SessionSchedulingException extends RuntimeException {
        public SessionSchedulingException(String message) {
            super(message);
        }
    }

    /** Internal control-flow carrier for drift aborts inside the apply phase. */
    private static final class DriftAbort extends RuntimeException {
        final SettingId settingId;

        DriftAbort(SettingId settingId) {
            this.settingId = settingId;
        }
    }

    /** Outcome of an extension attempt. */
    public static final class ExtendOutcome {
        public final boolean extended;
        public final boolean schedulingConfirmed;
        public final SchedulingMode mode;

        ExtendOutcome(boolean extended, boolean schedulingConfirmed, SchedulingMode mode) {
            this.extended = extended;
            this.schedulingConfirmed = schedulingConfirmed;
            this.mode = mode;
        }
    }

    private final SettingGateway gateway;
    private final SessionStore store;
    private final SessionScheduler scheduler;
    private final Clock clock;
    private final LongSupplier elapsedRealtimeMs;
    private final LongSupplier bootCount;
    private final IntSupplier sdkInt;

    public SessionController(
            SettingGateway gateway,
            SessionStore store,
            SessionScheduler scheduler,
            Clock clock,
            LongSupplier elapsedRealtimeMs,
            LongSupplier bootCount,
            IntSupplier sdkInt) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.store = Objects.requireNonNull(store, "store");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.elapsedRealtimeMs = Objects.requireNonNull(elapsedRealtimeMs, "elapsedRealtimeMs");
        this.bootCount = Objects.requireNonNull(bootCount, "bootCount");
        this.sdkInt = Objects.requireNonNull(sdkInt, "sdkInt");
    }

    // ------------------------------------------------------------------ start

    /**
     * Starts a session for {@code profile}: captures the current device state,
     * refuses when any requested setting is unknown, persists `PREPARING`, schedules
     * alarms, drift-checks, then applies through the guarded engine.
     *
     * @throws UnknownOriginalValueException when a requested setting cannot be read
     * @throws SessionDriftException when the device changed since capture (no writes)
     * @throws SessionSchedulingException when alarms could not be installed (no writes)
     * @throws SessionConflictException when an unresolved obligation already exists
     */
    public Session startSession(Profile profile, long durationMs, SchedulingMode mode) {
        Objects.requireNonNull(profile, "profile");
        if (durationMs <= 0) {
            throw new IllegalArgumentException("Session duration must be positive");
        }
        EnvironmentConfig recovery = EnvironmentController.readCurrent(gateway);
        for (SettingId id : profile.config.requestedIds()) {
            if (recovery.isUnknown(id) || !recovery.isRequested(id)) {
                throw new UnknownOriginalValueException(id);
            }
        }
        long wallNow = clock.millis();
        Session session = Session.prepareNew(
                profile.id,
                profile.name,
                profile.config,
                recovery,
                wallNow,
                wallNow + durationMs,
                durationMs,
                elapsedRealtimeMs.getAsLong(),
                bootCount.getAsLong(),
                mode);
        store.createSession(session);

        if (!scheduleAndConfirm(session)) {
            store.transitionStatus(
                    session.id, EnumSet.of(SessionStatus.PREPARING),
                    SessionStatus.FAILED, wallNow);
            scheduler.cancelAll(session.id);
            throw new SessionSchedulingException(
                    "Session alarms could not be installed; nothing was changed");
        }
        if (!store.transitionStatus(
                session.id, EnumSet.of(SessionStatus.PREPARING),
                SessionStatus.APPLYING, wallNow)) {
            scheduler.cancelAll(session.id);
            throw new SessionConflictException(session.id);
        }
        Session applying = store.getSession(session.id);
        try {
            runApplyPhase(applying);
        } catch (DriftAbort drift) {
            throw new SessionDriftException(drift.settingId);
        }
        return store.getSession(session.id);
    }

    // ------------------------------------------------------------- reconciliation

    /**
     * Launch/boot/alarm entry reconciliation for the (single) blocking session, if
     * any. Terminal-but-obligated states (`RESTORE_FAILED`, conflicts, corrupt rows)
     * are intentionally left for explicit user action.
     */
    public void reconcileOnLaunch() {
        String blockingId = store.findBlockingSessionId();
        if (blockingId == null) {
            return;
        }
        Session session = store.getSession(blockingId);
        if (session == null) {
            return; // Malformed row: surfaces in UI, never auto-guessed.
        }
        if (hasDiscardResolution(session.id)) {
            boolean moved = store.transitionStatus(
                    session.id, EnumSet.of(session.status), SessionStatus.DISCARDED, now());
            if (moved) {
                store.clearRecoveryPayload(session.id, now());
                scheduler.cancelAll(session.id);
            }
            return;
        }
        switch (session.status) {
            case PREPARING:
                if (remainingMs(session) <= 0) {
                    boolean moved = store.transitionStatus(
                            session.id, EnumSet.of(SessionStatus.PREPARING),
                            SessionStatus.FAILED, now());
                    if (moved) {
                        scheduler.cancelAll(session.id);
                    }
                } else if (scheduleAndConfirm(session)
                        && store.transitionStatus(
                                session.id, EnumSet.of(SessionStatus.PREPARING),
                                SessionStatus.APPLYING, now())) {
                    try {
                        runApplyPhase(store.getSession(session.id));
                    } catch (DriftAbort ignored) {
                        // runApplyPhase already settled the session as FAILED.
                    }
                }
                break;
            case APPLYING:
                reconcileApplying(session);
                break;
            case ACTIVE:
            case ACTIVE_PARTIAL:
                if (session.scheduledGeneration != session.alarmGeneration) {
                    repairScheduling(session);
                }
                if (remainingMs(session) <= 0) {
                    restoreSession(session.id);
                }
                break;
            case RESTORING:
                restoreSession(session.id);
                break;
            default:
                break;
        }
    }

    private void reconcileApplying(Session session) {
        if (ConfigValidator.validate(session.requested, sdk()).hasErrors()) {
            store.updateResultJson(session.id, "{\"error\":\"invalid_config\"}", now());
            store.transitionStatus(
                    session.id, EnumSet.of(SessionStatus.APPLYING),
                    SessionStatus.FAILED, now());
            scheduler.cancelAll(session.id);
            return;
        }
        List<SessionWrite> applyWrites = writesFor(session.id, WriteOperation.APPLY);
        for (SessionWrite write : applyWrites) {
            if (write.phase == WritePhase.INTENT) {
                SettingValue current = readLive(write.settingId);
                SettingValue before = session.recovery == null
                        ? null
                        : session.recovery.value(write.settingId);
                ReconciliationClass classification = valuesMatch(current, before)
                        ? ReconciliationClass.NOT_APPLIED
                        : ReconciliationClass.CONFLICT;
                store.appendReconciliation(new SessionWriteReconciliation(
                        session.id, WriteOperation.APPLY, write.operationId,
                        write.settingId, classification, null, current, now()));
            }
        }
        SessionStatus target = classifyFromJournal(session, applyWrites);
        persistAppliedConfig(session, applyWrites);
        store.transitionStatus(
                session.id, EnumSet.of(SessionStatus.APPLYING), target, now());
        if (target == SessionStatus.FAILED || target == SessionStatus.FAILED_INTERRUPTED) {
            scheduler.cancelAll(session.id);
        }
        if ((target == SessionStatus.ACTIVE || target == SessionStatus.ACTIVE_PARTIAL)
                && remainingMs(session) <= 0) {
            restoreSession(session.id);
        }
    }

    // ------------------------------------------------------------------ restore

    /**
     * The common restoration path (expiry, manual end, retry, boot/launch resume).
     * Restores only settings with verified APPLY changes; everything ambiguous or
     * externally changed is preserved and reported, never overwritten automatically.
     */
    public Session restoreSession(String sessionId) {
        Session session = store.getSession(sessionId);
        if (session == null) {
            return null;
        }
        if (session.status == SessionStatus.COMPLETED
                || session.status == SessionStatus.DISCARDED
                || session.status == SessionStatus.FAILED) {
            return session;
        }
        boolean resumed = session.status == SessionStatus.RESTORING;
        if (!resumed) {
            boolean moved = store.transitionStatus(
                    sessionId,
                    EnumSet.of(
                            SessionStatus.ACTIVE,
                            SessionStatus.ACTIVE_PARTIAL,
                            SessionStatus.RESTORE_FAILED),
                    SessionStatus.RESTORING,
                    now());
            if (!moved) {
                Session reloaded = store.getSession(sessionId);
                if (reloaded == null || reloaded.status != SessionStatus.RESTORING) {
                    return reloaded;
                }
                session = reloaded;
                resumed = true;
            } else {
                session = store.getSession(sessionId);
            }
        }
        scheduler.scheduleRecovery(session);

        Set<SettingId> satisfiedByObservation = new HashSet<>();
        Set<SettingId> restoreConflicts = new HashSet<>();
        if (resumed) {
            reconcileRestoreOrphans(session, satisfiedByObservation, restoreConflicts);
        }

        List<SessionWrite> applyWrites = writesFor(session.id, WriteOperation.APPLY);
        List<SessionWriteReconciliation> reconciliations =
                store.listReconciliations(session.id);
        Map<SettingId, SettingValue> current = EnvironmentController.readRequested(
                gateway, session.requested);

        List<RestoreEntry> entries = new ArrayList<>();
        EnvironmentConfig.Builder restoreBuilder = EnvironmentConfig.builder();
        Map<SettingId, SettingValue> expected = new EnumMap<>(SettingId.class);
        for (SessionWrite entry : latestPerSetting(applyWrites)) {
            SettingId id = entry.settingId;
            SettingValue before = session.recovery == null
                    ? null
                    : session.recovery.value(id);
            if (entry.phase == WritePhase.FAILED_NO_CHANGE
                    || entry.phase == WritePhase.GUARD_SKIPPED
                    || entry.phase == WritePhase.SKIPPED_MATCH) {
                continue; // Proven: this session never changed the setting.
            }
            if (entry.phase != WritePhase.DONE) {
                if (!isJournalEntryCleared(entry)) {
                    entries.add(RestoreEntry.conflict(id, entry.operationId, before, entry.observed,
                            current.get(id), true));
                }
                continue;
            }
            SettingValue appliedAfter = entry.observed != null ? entry.observed : entry.intended;
            if (valuesMatch(appliedAfter, before)) {
                continue; // Proven change set excludes no-ops by construction.
            }
            if (satisfiedByObservation.contains(id)) {
                RestoreEntry satisfied =
                        RestoreEntry.satisfied(id, entry.operationId, before, appliedAfter, current.get(id));
                satisfied.outcome = RestoreOutcome.SATISFIED_BY_OBSERVATION;
                entries.add(satisfied);
                continue;
            }
            if (restoreConflicts.contains(id)) {
                entries.add(RestoreEntry.conflict(id, entry.operationId, before, appliedAfter, current.get(id), false));
                continue;
            }
            SettingValue live = current.get(id);
            if (valuesMatch(live, before)) {
                entries.add(RestoreEntry.satisfied(id, entry.operationId, before, appliedAfter, live));
            } else if (valuesMatch(live, appliedAfter)) {
                entries.add(RestoreEntry.eligible(id, entry.operationId, before, appliedAfter));
                restoreBuilder.put(id, before);
                expected.put(id, appliedAfter);
            } else {
                entries.add(RestoreEntry.conflict(id, entry.operationId, before, appliedAfter, live, false));
            }
        }

        OperationResult result = null;
        if (!restoreBuilder.build().requestedIds().isEmpty()) {
            String operationId = UUID.randomUUID().toString();
            String retryOf = latestRestoreOperationId(session.id);
            result = EnvironmentController.applyGuarded(
                    gateway,
                    restoreBuilder.build(),
                    sdk(),
                    expected,
                    journalListener(session.id, WriteOperation.RESTORE, operationId, retryOf));
            applyRestoreOutcomes(entries, result, session, operationId);
        }

        boolean anyFailure = entries.stream().anyMatch(e -> e.outcome == RestoreOutcome.FAILED);
        long conflictCount = entries.stream()
                .filter(e -> e.outcome == RestoreOutcome.CONFLICT
                        || e.outcome == RestoreOutcome.AMBIGUOUS)
                .count();
        store.updateResultJson(session.id, buildResultJson(entries), now());
        SessionStatus target;
        if (anyFailure) {
            target = SessionStatus.RESTORE_FAILED;
        } else if (conflictCount > 0) {
            target = SessionStatus.COMPLETED_WITH_CONFLICTS;
        } else {
            target = SessionStatus.COMPLETED;
        }
        boolean moved = store.transitionStatus(
                session.id, EnumSet.of(SessionStatus.RESTORING), target, now());
        if (!moved) {
            return store.getSession(session.id);
        }
        if (target == SessionStatus.COMPLETED) {
            store.clearRecoveryPayload(session.id, now());
        }
        // The attempt has concluded (including RESTORE_FAILED): cancel every alarm so
        // no automatic retry can fire. RESTORING crashes never reach this line, so the
        // recovery safeguard stays pending exactly while it is still needed.
        scheduler.cancelAll(session.id);
        return store.getSession(session.id);
    }

    private void reconcileRestoreOrphans(
            Session session,
            Set<SettingId> satisfiedByObservation,
            Set<SettingId> conflicts) {
        for (SessionWrite orphan : writesFor(session.id, WriteOperation.RESTORE)) {
            if (orphan.phase != WritePhase.INTENT) {
                continue;
            }
            SettingValue current = readLive(orphan.settingId);
            ReconciliationClass classification;
            if (valuesMatch(current, orphan.intended)) {
                classification = ReconciliationClass.SATISFIED_BY_OBSERVATION;
                satisfiedByObservation.add(orphan.settingId);
            } else if (valuesMatch(current, orphan.expected)) {
                classification = ReconciliationClass.RESUMABLE;
            } else {
                classification = ReconciliationClass.CONFLICT;
                conflicts.add(orphan.settingId);
            }
            store.appendReconciliation(new SessionWriteReconciliation(
                    session.id, WriteOperation.RESTORE, orphan.operationId,
                    orphan.settingId, classification, null, current, now()));
        }
    }

    private void applyRestoreOutcomes(
            List<RestoreEntry> entries,
            OperationResult result,
            Session session,
            String operationId) {
        if (result == null) {
            return;
        }
        for (RestoreEntry entry : entries) {
            if (entry.outcome != RestoreOutcome.ELIGIBLE) {
                continue;
            }
            OperationResult.SettingResult settingResult = result.forId(entry.settingId);
            if (settingResult == null) {
                continue;
            }
            switch (settingResult.status) {
                case APPLIED:
                    entry.outcome = RestoreOutcome.RESTORED;
                    entry.after = settingResult.after;
                    appendResolvedByRetryForSetting(session.id, entry.settingId, operationId);
                    break;
                case ALREADY_MATCHES:
                    entry.outcome = RestoreOutcome.ALREADY_RESTORED;
                    entry.after = settingResult.after;
                    break;
                case FAILED:
                    if (settingResult.reason == OperationResult.Reason.PRECONDITION_MISMATCH) {
                        entry.outcome = RestoreOutcome.CONFLICT;
                        entry.current = settingResult.after;
                    } else {
                        entry.outcome = RestoreOutcome.FAILED;
                        entry.after = settingResult.after;
                    }
                    break;
                default:
                    entry.outcome = RestoreOutcome.FAILED;
                    entry.after = settingResult.after;
                    break;
            }
        }
    }

    private void appendResolvedByRetryForSetting(
            String sessionId, SettingId settingId, String successfulOperationId) {
        for (SessionWrite write : writesFor(sessionId, WriteOperation.RESTORE)) {
            if (write.settingId == settingId
                    && write.phase == WritePhase.INTENT
                    && !write.operationId.equals(successfulOperationId)) {
                store.appendReconciliation(new SessionWriteReconciliation(
                        sessionId, WriteOperation.RESTORE, write.operationId,
                        settingId, ReconciliationClass.RESOLVED_BY_RETRY,
                        successfulOperationId, write.intended, now()));
            }
        }
    }

    // ------------------------------------------------------------------ resolve

    /**
     * Records the user's accept-current decision for one journal entry. Returns true
     * when the session thereby reaches a clean terminal state.
     */
    /** Outcome of an explicit accept-current action, distinguishing rejection from progress. */
    public enum AcceptResult {
        /** Live value unreadable: nothing was appended; the obligation remains. */
        REJECTED_UNREADABLE,
        /** This entry was accepted; other obligations still need review. */
        ACCEPTED_PENDING_OTHER_OBLIGATIONS,
        /** This entry was accepted and the session is now cleanly complete. */
        SESSION_COMPLETED
    }

    public boolean acceptCurrent(
            String sessionId, WriteOperation operation, String operationId, SettingId settingId) {
        return acceptCurrentTyped(sessionId, operation, operationId, settingId)
                == AcceptResult.SESSION_COMPLETED;
    }

    public AcceptResult acceptCurrentTyped(
            String sessionId, WriteOperation operation, String operationId, SettingId settingId) {
        SettingValue current = readLive(settingId);
        if (current == null) {
            // Fail closed: accepting an unreadable current value would record a
            // successful resolution for a value nobody observed. The obligation
            // stays unresolved until the setting can be read again.
            return AcceptResult.REJECTED_UNREADABLE;
        }
        store.appendResolution(new SessionWriteResolution(
                sessionId, operation, operationId, settingId,
                SessionWriteResolution.Resolution.ACCEPT_CURRENT,
                SessionWriteResolution.Outcome.ACCEPTED,
                current, now()));
        return settleIfConflictsResolved(sessionId)
                ? AcceptResult.SESSION_COMPLETED
                : AcceptResult.ACCEPTED_PENDING_OTHER_OBLIGATIONS;
    }

    /**
     * Explicit overwrite: guarded write of the pre-session value for one entry,
     * expected = the value captured at resolution time. Only generated journal
     * evidence (CONFLICT_OVERWRITE run) plus the resolution row can clear it.
     */
    public boolean overwriteWithOriginal(
            String sessionId, WriteOperation operation, String operationId, SettingId settingId) {
        Session session = store.getSession(sessionId);
        if (session == null || session.recovery == null) {
            return false;
        }
        SettingValue target = session.recovery.value(settingId);
        if (target == null) {
            return false;
        }
        SettingValue current = readLive(settingId);
        EnvironmentConfig config = EnvironmentConfig.builder().put(settingId, target).build();
        Map<SettingId, SettingValue> expected = new EnumMap<>(SettingId.class);
        expected.put(settingId, current);
        String newOperationId = UUID.randomUUID().toString();
        OperationResult result = EnvironmentController.applyGuarded(
                gateway, config, sdk(), expected,
                journalListener(sessionId, WriteOperation.CONFLICT_OVERWRITE, newOperationId, null));
        OperationResult.SettingResult settingResult = result.forId(settingId);
        SessionWriteResolution.Outcome outcome;
        boolean resolved;
        if (settingResult.status == OperationResult.SettingStatus.APPLIED) {
            outcome = SessionWriteResolution.Outcome.DONE;
            resolved = true;
        } else if (settingResult.status == OperationResult.SettingStatus.ALREADY_MATCHES) {
            outcome = SessionWriteResolution.Outcome.SATISFIED_BY_OBSERVATION;
            resolved = true;
        } else if (valuesMatch(settingResult.after, current)) {
            outcome = SessionWriteResolution.Outcome.FAILED_NO_CHANGE;
            resolved = false;
        } else {
            outcome = SessionWriteResolution.Outcome.FAILED_UNVERIFIED;
            resolved = false;
        }
        store.appendResolution(new SessionWriteResolution(
                sessionId, operation, operationId, settingId,
                SessionWriteResolution.Resolution.RESTORE_ORIGINAL,
                outcome, settingResult.after, now()));
        if (resolved) {
            settleIfConflictsResolved(sessionId);
        }
        return resolved;
    }

    /** Session-level discard: appends the session resolution, then marks DISCARDED. */
    public boolean discardRecovery(String sessionId) {
        Session session = store.getSession(sessionId);
        if (session == null) {
            // Unreadable row: the transactional malformed-discard path is the only way
            // its obligation can be relinquished, after explicit user confirmation.
            boolean discarded = store.discardMalformedSession(sessionId, now());
            if (discarded) {
                scheduler.cancelAll(sessionId);
            }
            return discarded;
        }
        store.appendResolution(new SessionWriteResolution(
                sessionId, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.ACCEPTED,
                null, now()));
        boolean marked = store.transitionStatus(
                sessionId, EnumSet.of(session.status), SessionStatus.DISCARDED, now());
        if (marked) {
            // Guarded by the store: DISCARDED + zero unresolved entries required.
            store.clearRecoveryPayload(sessionId, now());
            scheduler.cancelAll(sessionId);
        }
        return marked;
    }

    // ------------------------------------------------------------------ extend

    /**
     * Extends the deadline: conditional DB update first, then replacement scheduling
     * (new generation identity), confirm, and only then cancel the old generation.
     */
    public ExtendOutcome extendSession(String sessionId, long addMs) {
        Session session = store.getSession(sessionId);
        if (session == null || addMs <= 0) {
            return new ExtendOutcome(false, false, session == null ? SchedulingMode.EXACT : session.schedulingMode);
        }
        // Only a live session whose deadline is still in the future may be extended:
        // an expired session is waiting for restoration, and restoring/terminal ones
        // have no countdown to extend.
        boolean extendable = (session.status == SessionStatus.ACTIVE
                || session.status == SessionStatus.ACTIVE_PARTIAL)
                && remainingMs(session) > 0;
        if (!extendable) {
            return new ExtendOutcome(false, false, session.schedulingMode);
        }
        int oldGeneration = session.alarmGeneration;
        long newEnds = session.endsAtWallMs + addMs;
        boolean extended = store.extendDeadline(
                sessionId, session.endsAtWallMs, newEnds, oldGeneration + 1, now());
        if (!extended) {
            return new ExtendOutcome(false, false, session.schedulingMode);
        }
        Session updated = store.getSession(sessionId);
        // scheduleAndConfirm sweeps every older generation once this one confirms.
        boolean confirmed = scheduleAndConfirm(updated);
        Session settled = store.getSession(sessionId);
        return new ExtendOutcome(
                true, confirmed, settled == null ? session.schedulingMode : settled.schedulingMode);
    }

    /**
     * Entry point for alarm deliveries (expiry pair and recovery safeguard). The
     * database is authoritative: a stale generation or deadline token repairs
     * scheduling from persisted state instead of restoring early, and a
     * current-generation delivery before the deadline re-arms rather than restores.
     */
    public void handleAlarmDelivery(
            String sessionId, int generation, long tokenEndsAtWallMs, boolean recoveryAlarm) {
        Session session = store.getSession(sessionId);
        if (session == null) {
            return;
        }
        if (recoveryAlarm) {
            if (session.status == SessionStatus.RESTORING) {
                restoreSession(sessionId);
            }
            return;
        }
        boolean stale = generation != session.alarmGeneration || tokenEndsAtWallMs != session.endsAtWallMs;
        if (stale) {
            repairSchedulingIfActive(session);
            return;
        }
        if (remainingMs(session) > 0) {
            if (session.status == SessionStatus.ACTIVE
                    || session.status == SessionStatus.ACTIVE_PARTIAL) {
                repairScheduling(session);
            }
            return;
        }
        if (session.status == SessionStatus.ACTIVE
                || session.status == SessionStatus.ACTIVE_PARTIAL
                || session.status == SessionStatus.RESTORING) {
            restoreSession(sessionId);
        } else {
            reconcileOnLaunch();
        }
    }

    private void repairSchedulingIfActive(Session session) {
        if (session.status == SessionStatus.ACTIVE
                || session.status == SessionStatus.ACTIVE_PARTIAL) {
            repairScheduling(session);
        } else {
            reconcileOnLaunch();
        }
    }

    /**
     * Boot / package-replaced recovery: reconcile first (expired sessions restore,
     * interrupted ones resume), then reinstall alarms for whatever remains active —
     * persisted generations alone do not prove alarms survived the reboot.
     */
    public void rescheduleAfterBoot() {
        reconcileOnLaunch();
        String blockingId = store.findBlockingSessionId();
        if (blockingId == null) {
            return;
        }
        Session session = store.getSession(blockingId);
        if (session == null) {
            return;
        }
        if (session.status == SessionStatus.ACTIVE
                || session.status == SessionStatus.ACTIVE_PARTIAL) {
            scheduleAndConfirm(session);
            if (remainingMs(session) <= 0) {
                restoreSession(session.id);
            }
        }
    }

    /**
     * Exact-alarm permission-granted broadcast handling: re-checks by attempting to
     * install exact alarms for the active session. Explicit INEXACT consent is
     * preserved; nothing is upgraded on assumption.
     */
    public void handleExactPermissionGranted() {
        String blockingId = store.findBlockingSessionId();
        if (blockingId == null) {
            return;
        }
        Session session = store.getSession(blockingId);
        if (session == null
                || (session.status != SessionStatus.ACTIVE
                        && session.status != SessionStatus.ACTIVE_PARTIAL)
                || session.schedulingMode == SchedulingMode.INEXACT) {
            return;
        }
        // scheduleAndConfirm sweeps every older generation once this one confirms.
        scheduleAndConfirm(session);
    }

    /** Releases the underlying store. Receivers call this after handling completes. */
    public void close() {
        store.close();
    }

    /** Read-through accessor for presentation/notification code; null when absent/malformed. */
    public Session sessionOf(String sessionId) {
        return store.getSession(sessionId);
    }

    /** Id of the single blocking session, or null when no obligation blocks. */
    public String blockingSessionId() {
        return store.findBlockingSessionId();
    }

    /** True when any journal row of this session cannot be decoded (fail-closed). */
    public boolean hasMalformedJournal(String sessionId) {
        return store.hasMalformedJournal(sessionId);
    }

    /** True iff the latest session-level DISCARD_SESSION resolution is ACCEPTED. */
    public boolean latestDiscardAccepted(String sessionId) {
        return store.latestSessionDiscardResolved(sessionId);
    }

    /**
     * One unresolved setting-level recovery decision for a session. Returned only for
     * entries that still need user action; `resolved` is therefore false for every
     * returned entry (resolved history stays in the journal, not in this listing).
     */
    public static final class RecoveryEntry {
        public final String sessionId;
        public final SettingId settingId;
        public final WriteOperation operation;
        public final String operationId;
        /** Captured pre-session value; null when it was unknown (restore-original unavailable). */
        public final SettingValue original;
        /** Value the session applied or wanted (display only; never trusted for writes). */
        public final SettingValue intended;
        /** Live value observed while building this listing. */
        public final SettingValue observed;
        public final boolean resolved;
        public final boolean acceptAllowed;
        public final boolean restoreAllowed;

        RecoveryEntry(String sessionId, SettingId settingId, WriteOperation operation,
                      String operationId, SettingValue original, SettingValue intended,
                      SettingValue observed, boolean resolved,
                      boolean acceptAllowed, boolean restoreAllowed) {
            this.sessionId = sessionId;
            this.settingId = settingId;
            this.operation = operation;
            this.operationId = operationId;
            this.original = original;
            this.intended = intended;
            this.observed = observed;
            this.resolved = resolved;
            this.acceptAllowed = acceptAllowed;
            this.restoreAllowed = restoreAllowed;
        }
    }

    /**
     * Every unresolved recovery decision for a session, from the authoritative journal
     * latest-event semantics plus the restore attempt's persisted result entries
     * (CONFLICT/AMBIGUOUS carry no journal write of their own). Deduplicated to the
     * newest attempt per (operation, setting); entries whose latest event is resolved
     * are omitted. Presentation code formats these; it does not reinterpret them.
     */
    public List<RecoveryEntry> recoveryEntries(String sessionId) {
        Session session = store.getSession(sessionId);
        if (session == null) {
            return new ArrayList<>();
        }
        Map<String, SessionWrite> newestJournal = new LinkedHashMap<>();
        for (SessionWrite write : store.listWrites(sessionId)) {
            Boolean latest = store.latestEventResolved(
                    sessionId, write.operation, write.operationId, write.settingId);
            boolean unresolved = latest == null
                    ? write.phase == WritePhase.INTENT
                            || write.phase == WritePhase.FAILED_UNVERIFIED
                            || write.phase == WritePhase.GUARD_SKIPPED
                    : !latest;
            if (!unresolved) {
                continue;
            }
            String key = write.operation.name() + "/" + write.operationId + "/"
                    + write.settingId.name();
            SessionWrite existing = newestJournal.get(key);
            if (existing == null || write.updatedAt > existing.updatedAt) {
                newestJournal.put(key, write);
            }
        }
        Map<String, RecoveryEntry> byKey = new LinkedHashMap<>();
        for (SessionWrite write : newestJournal.values()) {
            SettingValue original = session.recovery == null
                    ? null
                    : session.recovery.value(write.settingId);
            String key = write.operation.name() + "/" + write.operationId + "/"
                    + write.settingId.name();
            SettingValue observed = readLive(write.settingId);
            byKey.put(key, new RecoveryEntry(sessionId, write.settingId, write.operation,
                    write.operationId, original, write.intended, observed,
                    false, observed != null, original != null));
        }
        if (session.resultJson != null) {
            try {
                JSONArray entries = new JSONObject(session.resultJson).optJSONArray("entries");
                if (entries != null) {
                    for (int i = 0; i < entries.length(); i++) {
                        JSONObject item = entries.optJSONObject(i);
                        if (item == null) {
                            continue;
                        }
                        String outcome = item.optString("outcome");
                        if (!"CONFLICT".equals(outcome) && !"AMBIGUOUS".equals(outcome)) {
                            continue;
                        }
                        SettingId settingId =
                                SettingId.fromStableId(item.optString("setting"));
                        if (settingId == null || item.isNull("operationId")) {
                            continue;
                        }
                        String operationId = item.optString("operationId", null);
                        if (operationId == null) {
                            continue;
                        }
                        String key = WriteOperation.APPLY.name() + "/" + operationId + "/"
                                + settingId.name();
                        if (byKey.containsKey(key)) {
                            continue;
                        }
                        Boolean latest = store.latestEventResolved(
                                sessionId, WriteOperation.APPLY, operationId, settingId);
                        if (Boolean.TRUE.equals(latest)) {
                            continue;
                        }
                        SettingValue original = decodeJsonValue(item, "before", settingId);
                        if (original == null && session.recovery != null) {
                            original = session.recovery.value(settingId);
                        }
                        SettingValue observed = readLive(settingId);
                        byKey.put(key, new RecoveryEntry(sessionId, settingId,
                                WriteOperation.APPLY, operationId, original,
                                decodeJsonValue(item, "appliedAfter", settingId),
                                observed, false, observed != null, original != null));
                    }
                }
            } catch (JSONException ignored) {
                // Corrupt result JSON: journal entries above remain authoritative.
            }
        }
        List<RecoveryEntry> result = new ArrayList<>(byKey.values());
        result.sort(Comparator.comparingInt(entry -> entry.settingId.ordinal()));
        return result;
    }

    private static SettingValue decodeJsonValue(JSONObject item, String key, SettingId settingId) {
        if (!item.has(key) || item.isNull(key)) {
            return null;
        }
        try {
            if (settingId.type() == SettingValue.Kind.BOOLEAN) {
                return SettingValue.ofBoolean(item.getBoolean(key));
            }
            return SettingValue.ofFloat((float) item.getDouble(key));
        } catch (JSONException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ internals

    private Session runApplyPhase(Session session) {
        // Drift check: live values must still match the persisted recovery snapshot.
        Map<SettingId, SettingValue> live = EnvironmentController.readRequested(
                gateway, session.requested);
        for (SettingId id : session.requested.requestedIds()) {
            SettingValue snapshot = session.recovery.value(id);
            SettingValue liveNow = live.get(id);
            if (liveNow == null || !valuesMatch(snapshot, liveNow)) {
                store.transitionStatus(
                        session.id, EnumSet.of(SessionStatus.APPLYING),
                        SessionStatus.FAILED, now());
                scheduler.cancelAll(session.id);
                throw new DriftAbort(id);
            }
        }

        String operationId = UUID.randomUUID().toString();
        Map<SettingId, SettingValue> expected = new EnumMap<>(SettingId.class);
        for (SettingId id : session.requested.requestedIds()) {
            expected.put(id, session.recovery.value(id));
        }
        OperationResult result = EnvironmentController.applyGuarded(
                gateway, session.requested, sdk(), expected,
                journalListener(session.id, WriteOperation.APPLY, operationId, null));

        List<SessionWrite> entries = writesForOperation(session.id, WriteOperation.APPLY, operationId);
        boolean invalidConfig = result.settings.stream()
                .anyMatch(s -> s.status == OperationResult.SettingStatus.SKIPPED_INVALID);
        SessionStatus target = invalidConfig
                ? SessionStatus.FAILED
                : classifyApply(entries, session.recovery, result);
        persistAppliedConfig(session, entries);
        store.updateResultJson(session.id, "{\"phase\":\"apply\"}", now());
        store.transitionStatus(
                session.id, EnumSet.of(SessionStatus.APPLYING), target, now());
        if (target == SessionStatus.FAILED || target == SessionStatus.FAILED_INTERRUPTED) {
            scheduler.cancelAll(session.id);
        }
        return store.getSession(session.id);
    }

    private void persistAppliedConfig(Session session, List<SessionWrite> applyEntries) {
        EnvironmentConfig.Builder builder = EnvironmentConfig.builder();
        for (SessionWrite entry : applyEntries) {
            if (entry.phase != WritePhase.DONE) {
                continue;
            }
            SettingValue before = session.recovery == null
                    ? null
                    : session.recovery.value(entry.settingId);
            SettingValue after = entry.observed != null ? entry.observed : entry.intended;
            if (!valuesMatch(after, before)) {
                builder.put(entry.settingId, after);
            }
        }
        store.updateAppliedConfig(session.id, builder.build(), now());
    }

    /**
     * Classification from journal evidence (crash reconciliation): DONE entries prove
     * changes; INTENT orphans proven NOT_APPLIED are ordinary no-changes, all other
     * INTENT/FAILED_UNVERIFIED entries are unresolved.
     */
    SessionStatus classifyFromJournal(Session session, List<SessionWrite> applyEntries) {
        int changed = 0;
        int ordinaryFailed = 0;
        int unresolved = 0;
        for (SessionWrite entry : applyEntries) {
            if (store.latestEventIsNotApplied(
                    session.id, entry.operation, entry.operationId, entry.settingId)) {
                ordinaryFailed++;
                continue;
            }
            Boolean latest = store.latestEventResolved(
                    session.id, entry.operation, entry.operationId, entry.settingId);
            if (entry.phase == WritePhase.DONE && !Boolean.FALSE.equals(latest)) {
                SettingValue before = session.recovery == null
                        ? null
                        : session.recovery.value(entry.settingId);
                SettingValue after = entry.observed != null ? entry.observed : entry.intended;
                if (!valuesMatch(after, before)) {
                    changed++;
                }
                continue;
            }
            if (latest != null) {
                if (!latest) {
                    unresolved++;
                }
                continue;
            }
            switch (entry.phase) {
                case INTENT:
                case FAILED_UNVERIFIED:
                    unresolved++;
                    break;
                case FAILED_NO_CHANGE:
                case GUARD_SKIPPED:
                    ordinaryFailed++;
                    break;
                default:
                    break;
            }
        }
        return targetStatus(changed, ordinaryFailed, unresolved);
    }

    SessionStatus classifyApply(
            List<SessionWrite> applyEntries,
            EnvironmentConfig recovery,
            OperationResult result) {
        int changed = 0;
        int ordinaryFailed = 0;
        int unresolved = 0;
        java.util.Set<SettingId> journaledSettings = new java.util.HashSet<>();
        for (SessionWrite entry : applyEntries) {
            journaledSettings.add(entry.settingId);
            SettingValue before = recovery == null ? null : recovery.value(entry.settingId);
            switch (entry.phase) {
                case DONE: {
                    SettingValue after = entry.observed != null ? entry.observed : entry.intended;
                    if (!valuesMatch(after, before)) {
                        changed++;
                    }
                    break;
                }
                case FAILED_UNVERIFIED:
                    unresolved++;
                    break;
                case INTENT:
                    if (store.latestEventIsNotApplied(
                            entry.sessionId, entry.operation, entry.operationId, entry.settingId)) {
                        ordinaryFailed++;
                    } else {
                        unresolved++;
                    }
                    break;
                case FAILED_NO_CHANGE:
                case GUARD_SKIPPED:
                    ordinaryFailed++;
                    break;
                case SKIPPED_MATCH:
                    break;
            }
        }
        if (result != null) {
            // Defense in depth: any requested setting the journal does not account
            // for (e.g. outcomes produced before journaling existed for that path)
            // still counts as an ordinary failure rather than vanishing.
            for (OperationResult.SettingResult settingResult : result.settings) {
                if (settingResult.requested != null
                        && !journaledSettings.contains(settingResult.id)
                        && (settingResult.status == OperationResult.SettingStatus.FAILED
                                || settingResult.status == OperationResult.SettingStatus.UNSUPPORTED
                                || settingResult.status == OperationResult.SettingStatus.SKIPPED_INVALID)) {
                    ordinaryFailed++;
                }
            }
        }
        return targetStatus(changed, ordinaryFailed, unresolved);
    }

    static SessionStatus targetStatus(int changed, int ordinaryFailed, int unresolved) {
        if (changed == 0) {
            if (unresolved > 0) {
                return SessionStatus.FAILED_INTERRUPTED;
            }
            // Nothing changed and nothing failed: a successful no-op session.
            return ordinaryFailed == 0 ? SessionStatus.ACTIVE : SessionStatus.FAILED;
        }
        return (ordinaryFailed == 0 && unresolved == 0)
                ? SessionStatus.ACTIVE
                : SessionStatus.ACTIVE_PARTIAL;
    }

    private boolean isJournalEntryCleared(SessionWrite entry) {
        // The store's latest-event verdict is authoritative (NOT_APPLIED counts as
        // resolved there: it proves the interrupted write never landed).
        return Boolean.TRUE.equals(store.latestEventResolved(
                entry.sessionId, entry.operation, entry.operationId, entry.settingId));
    }

    private boolean scheduleAndConfirm(Session session) {
        SessionScheduler.SchedulingResult result = scheduler.scheduleGeneration(session);
        if (!result.inexactInstalled) {
            return false;
        }
        SchedulingMode mode = result.exactInstalled
                ? SchedulingMode.EXACT
                : (session.schedulingMode == SchedulingMode.EXACT
                        ? SchedulingMode.EXACT_FALLBACK
                        : SchedulingMode.INEXACT);
        boolean confirmed = store.confirmScheduling(
                session.id, session.alarmGeneration, mode, now());
        if (!confirmed) {
            // Generation was superseded (or the row changed) after installation:
            // cancel the just-installed alarms so no untracked generation leaks.
            scheduler.cancelGeneration(session.id, session.alarmGeneration);
            return false;
        }
        // Replacement confirmed: every older generation is now obsolete. Sweep them
        // all so orphans from crashes between earlier confirmations and their
        // cancellations cannot survive. Failures never reach here, the current
        // generation is never cancelled, and cancelling a never-installed
        // PendingIntent is a harmless no-op.
        for (int generation = 0; generation < session.alarmGeneration; generation++) {
            scheduler.cancelGeneration(session.id, generation);
        }
        return true;
    }

    private void repairScheduling(Session session) {
        int supersededGeneration = session.scheduledGeneration;
        if (scheduleAndConfirm(session) && supersededGeneration >= 0
                && supersededGeneration != session.alarmGeneration) {
            scheduler.cancelGeneration(session.id, supersededGeneration);
        }
    }

    private boolean hasDiscardResolution(String sessionId) {
        return store.latestSessionDiscardResolved(sessionId);
    }

    private boolean settleIfConflictsResolved(String sessionId) {
        Session session = store.getSession(sessionId);
        if (session == null) {
            return false;
        }
        if (session.status == SessionStatus.FAILED_INTERRUPTED) {
            if (store.hasUnresolvedJournalEntriesForSession(sessionId)) {
                return false;
            }
            boolean moved = store.transitionStatus(
                    sessionId, EnumSet.of(SessionStatus.FAILED_INTERRUPTED),
                    SessionStatus.COMPLETED, now());
            if (moved) {
                store.clearRecoveryPayload(sessionId, now());
                scheduler.cancelAll(sessionId);
            }
            return moved;
        }
        if (session.status != SessionStatus.COMPLETED_WITH_CONFLICTS) {
            return false;
        }
        if (!allResultConflictsResolved(session)) {
            return false;
        }
        if (store.hasUnresolvedJournalEntriesForSession(sessionId)) {
            return false;
        }
        boolean moved = store.transitionStatus(
                sessionId,
                EnumSet.of(SessionStatus.COMPLETED_WITH_CONFLICTS),
                SessionStatus.COMPLETED,
                now());
        if (moved) {
            store.clearRecoveryPayload(sessionId, now());
            scheduler.cancelAll(sessionId);
        }
        return moved;
    }

    /**
     * Every CONFLICT/AMBIGUOUS/FAILED entry in the restore result must be covered by
     * a terminal-success resolution referencing its original APPLY journal entry
     * (or a session-level discard). Unparseable results fail closed.
     */
    private boolean allResultConflictsResolved(Session session) {
        if (session.resultJson == null) {
            return false;
        }
        try {
            JSONArray entries = new JSONObject(session.resultJson).optJSONArray("entries");
            if (entries == null) {
                return false;
            }
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                String outcome = entry.optString("outcome");
                if (outcome.equals("RESTORED")
                        || outcome.equals("ALREADY_RESTORED")
                        || outcome.equals("SATISFIED_BY_OBSERVATION")) {
                    continue;
                }
                String setting = entry.optString("setting");
                String operationId = entry.optString("operationId", null);
                if (operationId == null || operationId.isEmpty()) {
                    return false;
                }
                SettingId settingId = SettingId.fromStableId(setting);
                if (settingId == null) {
                    return false;
                }
                boolean covered = Boolean.TRUE.equals(store.latestEventResolved(
                        session.id, WriteOperation.APPLY, operationId, settingId));
                if (!covered) {
                    return false;
                }
            }
            return true;
        } catch (JSONException e) {
            return false;
        }
    }

    private String latestRestoreOperationId(String sessionId) {
        String latest = null;
        long latestUpdated = Long.MIN_VALUE;
        for (SessionWrite write : writesFor(sessionId, WriteOperation.RESTORE)) {
            if (write.updatedAt >= latestUpdated) {
                latestUpdated = write.updatedAt;
                latest = write.operationId;
            }
        }
        return latest;
    }

    private List<SessionWrite> writesFor(String sessionId, WriteOperation operation) {
        List<SessionWrite> result = new ArrayList<>();
        for (SessionWrite write : store.listWrites(sessionId)) {
            if (write.operation == operation) {
                result.add(write);
            }
        }
        return result;
    }

    private List<SessionWrite> writesForOperation(
            String sessionId, WriteOperation operation, String operationId) {
        List<SessionWrite> result = new ArrayList<>();
        for (SessionWrite write : writesFor(sessionId, operation)) {
            if (write.operationId.equals(operationId)) {
                result.add(write);
            }
        }
        return result;
    }

    /** Latest APPLY entry per setting (a session start applies each setting once). */
    private List<SessionWrite> latestPerSetting(List<SessionWrite> writes) {
        Map<SettingId, SessionWrite> bySetting = new LinkedHashMap<>();
        for (SessionWrite write : writes) {
            bySetting.put(write.settingId, write);
        }
        return new ArrayList<>(bySetting.values());
    }

    private EnvironmentController.WriteJournalListener journalListener(
            String sessionId, WriteOperation operation, String operationId, String retryOf) {
        return new EnvironmentController.WriteJournalListener() {
            private final Map<SettingId, SettingValue> expectedBySetting =
                    new EnumMap<>(SettingId.class);

            @Override
            public void onIntent(SettingId id, SettingValue expected, SettingValue intended) {
                expectedBySetting.put(id, expected);
                store.appendWrite(SessionWrite.intent(
                        sessionId, operation, operationId, id, retryOf,
                        expected, intended, now()));
            }

            @Override
            public void onGuardSkipped(SettingId id, SettingValue observedLive) {
                store.advanceWritePhase(
                        sessionId, operation, operationId, id,
                        WritePhase.GUARD_SKIPPED, observedLive, now());
            }

            @Override
            public void onSkippedMatch(SettingId id, SettingValue intended) {
                store.appendWrite(SessionWrite.intent(
                        sessionId, operation, operationId, id, retryOf,
                        intended, intended, now()));
                store.advanceWritePhase(
                        sessionId, operation, operationId, id,
                        WritePhase.SKIPPED_MATCH, intended, now());
            }

            @Override
            public void onPrecheckFailed(SettingId id, SettingValue intended, SettingValue observed) {
                store.appendWrite(SessionWrite.intent(
                        sessionId, operation, operationId, id, retryOf,
                        observed, intended, now()));
                store.advanceWritePhase(
                        sessionId, operation, operationId, id,
                        WritePhase.FAILED_NO_CHANGE, observed, now());
            }

            @Override
            public void onWriteConfirmed(SettingId id, SettingValue intended, SettingValue after) {
                store.advanceWritePhase(
                        sessionId, operation, operationId, id,
                        WritePhase.DONE, after, now());
            }

            @Override
            public void onWriteFailed(SettingId id, SettingValue intended, SettingValue after) {
                SettingValue expected = expectedBySetting.get(id);
                WritePhase phase = valuesMatch(after, expected)
                        ? WritePhase.FAILED_NO_CHANGE
                        : WritePhase.FAILED_UNVERIFIED;
                store.advanceWritePhase(
                        sessionId, operation, operationId, id, phase, after, now());
            }
        };
    }

    private enum RestoreOutcome {
        ELIGIBLE, RESTORED, ALREADY_RESTORED, SATISFIED_BY_OBSERVATION,
        CONFLICT, AMBIGUOUS, FAILED
    }

    private static final class RestoreEntry {
        final SettingId settingId;
        final String applyOperationId;
        final SettingValue before;
        final SettingValue appliedAfter;
        SettingValue current;
        SettingValue after;
        RestoreOutcome outcome;

        RestoreEntry(
                SettingId settingId, String applyOperationId, SettingValue before,
                SettingValue appliedAfter,
                SettingValue current, RestoreOutcome outcome) {
            this.settingId = settingId;
            this.applyOperationId = applyOperationId;
            this.before = before;
            this.appliedAfter = appliedAfter;
            this.current = current;
            this.outcome = outcome;
        }

        static RestoreEntry eligible(SettingId id, String opId, SettingValue before, SettingValue appliedAfter) {
            return new RestoreEntry(id, opId, before, appliedAfter, appliedAfter, RestoreOutcome.ELIGIBLE);
        }

        static RestoreEntry satisfied(SettingId id, String opId, SettingValue before, SettingValue appliedAfter,
                                      SettingValue current) {
            return new RestoreEntry(id, opId, before, appliedAfter, current,
                    RestoreOutcome.ALREADY_RESTORED);
        }

        static RestoreEntry conflict(SettingId id, String opId, SettingValue before, SettingValue appliedAfter,
                                     SettingValue current, boolean ambiguous) {
            return new RestoreEntry(id, opId, before, appliedAfter, current,
                    ambiguous ? RestoreOutcome.AMBIGUOUS : RestoreOutcome.CONFLICT);
        }
    }

    private String buildResultJson(List<RestoreEntry> entries) {
        JSONArray array = new JSONArray();
        for (RestoreEntry entry : entries) {
            JSONObject item = new JSONObject();
            try {
                item.put("setting", entry.settingId.stableId());
                item.put("operationId",
                        entry.applyOperationId == null ? JSONObject.NULL : entry.applyOperationId);
                item.put("outcome", entry.outcome.name());
                item.put("before", encodeJsonValue(entry.before));
                item.put("appliedAfter", encodeJsonValue(entry.appliedAfter));
                item.put("current", encodeJsonValue(entry.current));
                item.put("after", encodeJsonValue(entry.after));
            } catch (JSONException ignored) {
                // Keys/values are primitives; unreachable.
            }
            array.put(item);
        }
        JSONObject root = new JSONObject();
        try {
            root.put("entries", array);
        } catch (JSONException ignored) {
            // Unreachable.
        }
        return root.toString();
    }

    private static Object encodeJsonValue(SettingValue value) {
        if (value == null) {
            return JSONObject.NULL;
        }
        return value.kind() == SettingValue.Kind.BOOLEAN
                ? Boolean.valueOf(value.asBoolean())
                : Double.valueOf(value.asFloat());
    }

    private SettingValue readLive(SettingId id) {
        return gateway.isSupported(id) ? gateway.read(id) : null;
    }

    static boolean valuesMatch(SettingValue expected, SettingValue live) {
        if (expected == null || live == null) {
            return expected == live;
        }
        return expected.matches(live, SettingValue.MATCH_TOLERANCE);
    }

    /**
     * Remaining time under the one shared clock model: same-boot sessions measure
     * against the elapsed-realtime anchor (wall-clock immune), cross-boot sessions
     * against the wall deadline. May return negative once expired. Presentation code
     * must use this instead of re-deriving the formula.
     */
    public long remainingMs(Session session) {
        if (bootCount.getAsLong() == session.bootCount) {
            long endsElapsed = session.startedElapsedMs
                    + (session.endsAtWallMs - session.startedAtWallMs);
            return endsElapsed - elapsedRealtimeMs.getAsLong();
        }
        return session.endsAtWallMs - clock.millis();
    }

    private int sdk() {
        return sdkInt.getAsInt();
    }

    private long now() {
        return clock.millis();
    }
}

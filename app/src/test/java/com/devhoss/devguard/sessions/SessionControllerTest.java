package com.devhoss.devguard.sessions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.environment.EnvironmentController;
import com.devhoss.devguard.profiles.Profile;
import com.devhoss.devguard.profiles.ProfileStore;
import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Session lifecycle against a real SessionStore (Robolectric SQLite) and a fake
 * gateway/scheduler: start, no-op and partial sessions, drift aborts, crash-point
 * reconciliation, conflict-aware restore, extension, and retry lineage. Alarm
 * delivery itself is PR #9; scheduler calls are recorded fakes here.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SessionControllerTest {

    private static final class SimulatedCrash extends RuntimeException {
    }

    private static final class FakeGateway
            implements com.devhoss.devguard.environment.SettingGateway {
        final Map<SettingId, SettingValue> values = new EnumMap<>(SettingId.class);
        final List<SettingId> writes = new ArrayList<>();
        final Set<SettingId> rejected = EnumSet.noneOf(SettingId.class);
        final Set<SettingId> nonWritable = EnumSet.noneOf(SettingId.class);
        final Map<SettingId, SettingValue> clampOnReject = new EnumMap<>(SettingId.class);
        final Map<SettingId, Integer> readCounts = new EnumMap<>(SettingId.class);
        boolean permitted = true;
        int crashOnWriteNumber = -1;
        int writeAttempts;
        SettingId mutateSetting;
        int mutateOnReadNumber = -1;
        SettingValue mutateValue;

        FakeGateway withBool(SettingId id, boolean value) {
            values.put(id, SettingValue.ofBoolean(value));
            return this;
        }

        FakeGateway withFloat(SettingId id, float value) {
            values.put(id, SettingValue.ofFloat(value));
            return this;
        }

        @Override
        public boolean hasPermission() {
            return permitted;
        }

        @Override
        public boolean isSupported(SettingId id) {
            return true;
        }

        @Override
        public boolean isWritable(SettingId id) {
            return EnvironmentController.isEngineSupported(id) && !nonWritable.contains(id);
        }

        @Override
        public SettingValue read(SettingId id) {
            int count = readCounts.merge(id, 1, Integer::sum);
            if (id == mutateSetting && count == mutateOnReadNumber) {
                values.put(id, mutateValue);
                return mutateValue;
            }
            return values.get(id);
        }

        @Override
        public DevSettings.Result write(SettingId id, SettingValue value) {
            writes.add(id);
            writeAttempts++;
            if (writeAttempts == crashOnWriteNumber) {
                values.put(id, value);
                throw new SimulatedCrash();
            }
            if (rejected.contains(id)) {
                SettingValue clamped = clampOnReject.get(id);
                if (clamped != null) {
                    values.put(id, clamped);
                }
                return DevSettings.Result.REJECTED;
            }
            values.put(id, value);
            return DevSettings.Result.OK;
        }
    }

    private static final class FakeScheduler implements SessionScheduler {
        final List<Session> generationCalls = new ArrayList<>();
        final List<Session> recoveryCalls = new ArrayList<>();
        final List<String> cancelGenerationCalls = new ArrayList<>();
        final List<String> cancelAllCalls = new ArrayList<>();
        boolean inexactInstalled = true;
        boolean exactInstalled = true;
        Runnable onNextSchedule;

        @Override
        public SchedulingResult scheduleGeneration(Session session) {
            if (onNextSchedule != null) {
                Runnable hook = onNextSchedule;
                onNextSchedule = null;
                hook.run();
            }
            generationCalls.add(session);
            return new SchedulingResult(inexactInstalled, exactInstalled);
        }

        @Override
        public void scheduleRecovery(Session session) {
            recoveryCalls.add(session);
        }

        @Override
        public void cancelGeneration(String sessionId, int generation) {
            cancelGenerationCalls.add(sessionId + "#" + generation);
        }

        @Override
        public void cancelAll(String sessionId) {
            cancelAllCalls.add(sessionId);
        }
    }

    private static final class MutableClock extends Clock {
        long millis = 1_700_000_000_000L;

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }
    }

    private static final String DB_NAME = "devguard.db";

    private Context context;
    private SessionStore store;
    private FakeGateway gateway;
    private FakeScheduler scheduler;
    private MutableClock clock;
    private AtomicLong elapsed;
    private AtomicLong bootCount;
    private java.util.concurrent.atomic.AtomicInteger sdkLevel;
    private SessionController controller;

    private static Profile profile(String name, EnvironmentConfig config) {
        return Profile.createNew(name, "", config);
    }

    private static EnvironmentConfig config(Object... pairs) {
        EnvironmentConfig.Builder builder = EnvironmentConfig.builder();
        for (int i = 0; i < pairs.length; i += 2) {
            SettingId id = (SettingId) pairs[i];
            Object value = pairs[i + 1];
            builder.put(id, value instanceof Boolean
                    ? SettingValue.ofBoolean((Boolean) value)
                    : SettingValue.ofFloat((Float) value));
        }
        return builder.build();
    }

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.deleteDatabase(DB_NAME);
        store = new SessionStore(context);
        gateway = new FakeGateway()
                .withBool(SettingId.DEVELOPER_OPTIONS, false)
                .withBool(SettingId.USB_DEBUGGING, false)
                .withBool(SettingId.WIRELESS_DEBUGGING, false)
                .withFloat(SettingId.WINDOW_ANIMATION_SCALE, 1.0f)
                .withFloat(SettingId.TRANSITION_ANIMATION_SCALE, 1.0f)
                .withFloat(SettingId.ANIMATOR_DURATION_SCALE, 1.0f);
        scheduler = new FakeScheduler();
        clock = new MutableClock();
        elapsed = new AtomicLong(100_000L);
        bootCount = new AtomicLong(7L);
        sdkLevel = new java.util.concurrent.atomic.AtomicInteger(35);
        controller = new SessionController(
                gateway, store, scheduler, clock,
                elapsed::get, bootCount::get, sdkLevel::get);
    }

    @After
    public void tearDown() {
        store.close();
        context.deleteDatabase(DB_NAME);
    }

    private SessionController freshController() {
        return new SessionController(
                gateway, store, scheduler, clock,
                elapsed::get, bootCount::get, sdkLevel::get);
    }

    private void advancePastDeadline(Session session) {
        clock.millis = session.endsAtWallMs + 1_000L;
        elapsed.addAndGet(session.durationMs + 1_000L);
    }

    private SessionWrite findWrite(String sessionId, WriteOperation op, SettingId setting) {
        for (SessionWrite write : store.listWrites(sessionId)) {
            if (write.operation == op && write.settingId == setting) {
                return write;
            }
        }
        return null;
    }

    @Test
    public void startAppliesAndPersistsRecoveryAndSchedule() {
        Profile profile = profile("Temp", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.USB_DEBUGGING, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));

        Session started = controller.startSession(
                profile, 45L * 60_000L, SchedulingMode.EXACT);

        assertEquals(SessionStatus.ACTIVE, started.status);
        assertTrue(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertTrue(gateway.values.get(SettingId.USB_DEBUGGING).asBoolean());
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertFalse(started.recovery.value(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertEquals(0.5f, started.applied.value(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertEquals(1, scheduler.generationCalls.size());
        assertEquals(0, started.scheduledGeneration);
        assertEquals(SchedulingMode.EXACT, started.schedulingMode);
        assertEquals(WritePhase.DONE,
                findWrite(started.id, WriteOperation.APPLY, SettingId.USB_DEBUGGING).phase);
    }

    @Test
    public void noOpSessionCompletesAtExpiryWithoutWrites() {
        Profile profile = profile("NoOp", config(
                SettingId.DEVELOPER_OPTIONS, false,
                SettingId.WINDOW_ANIMATION_SCALE, 1.0f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE, started.status);
        assertTrue(gateway.writes.isEmpty());
        assertTrue(started.applied.requestedIds().isEmpty());

        advancePastDeadline(started);
        Session restored = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED, restored.status);
        assertTrue(gateway.writes.isEmpty());
        assertNull(restored.recovery);
    }

    @Test
    public void partialStartRestoresOnlyVerifiedChanges() {
        gateway.rejected.add(SettingId.USB_DEBUGGING);
        Profile profile = profile("Partial", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.USB_DEBUGGING, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE_PARTIAL, started.status);
        assertEquals(WritePhase.FAILED_NO_CHANGE,
                findWrite(started.id, WriteOperation.APPLY, SettingId.USB_DEBUGGING).phase);

        advancePastDeadline(started);
        Session restored = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED, restored.status);
        assertFalse(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertFalse(gateway.values.get(SettingId.USB_DEBUGGING).asBoolean());
    }

    @Test
    public void clampedUnverifiedBecomesPartialObligationUntilAccepted() {
        gateway.rejected.add(SettingId.WINDOW_ANIMATION_SCALE);
        gateway.clampOnReject.put(
                SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.7f));
        Profile profile = profile("Clamp", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE_PARTIAL, started.status);
        SessionWrite window = findWrite(
                started.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE);
        assertEquals(WritePhase.FAILED_UNVERIFIED, window.phase);
        assertEquals(SettingValue.ofFloat(0.7f), window.observed);

        advancePastDeadline(started);
        Session restored = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, restored.status);
        assertFalse(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertEquals(0.7f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertTrue(store.hasUnresolvedObligation());
        assertThrows(SessionConflictException.class, () -> controller.startSession(
                profile("Next", config(SettingId.WINDOW_ANIMATION_SCALE, 0.25f)),
                60_000L, SchedulingMode.EXACT));

        assertTrue(controller.acceptCurrent(
                started.id, WriteOperation.APPLY, window.operationId,
                SettingId.WINDOW_ANIMATION_SCALE));
        assertEquals(SessionStatus.COMPLETED, store.getSession(started.id).status);
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void startFailsCleanlyWhenNothingApplies() {
        gateway.rejected.add(SettingId.DEVELOPER_OPTIONS);
        gateway.rejected.add(SettingId.WINDOW_ANIMATION_SCALE);
        Profile profile = profile("AllFail", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.FAILED, started.status);
        assertTrue(scheduler.cancelAllCalls.contains(started.id));
        assertFalse(store.hasUnresolvedObligation());

        Session next = controller.startSession(
                profile("Empty", EnvironmentConfig.builder().build()),
                60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE, next.status);
    }

    @Test
    public void unknownRequestedValueBlocksStartWithoutSession() {
        gateway.values.remove(SettingId.WINDOW_ANIMATION_SCALE);
        Profile profile = profile("Unknown", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        SessionController.UnknownOriginalValueException thrown =
                assertThrows(SessionController.UnknownOriginalValueException.class,
                        () -> controller.startSession(
                                profile, 60_000L, SchedulingMode.EXACT));
        assertEquals(SettingId.WINDOW_ANIMATION_SCALE, thrown.settingId);
        assertTrue(gateway.writes.isEmpty());
        assertTrue(store.listSessions().isEmpty());
    }

    @Test
    public void driftBetweenSnapshotAndApplyAbortsWithoutWrites() {
        gateway.mutateSetting = SettingId.WINDOW_ANIMATION_SCALE;
        gateway.mutateOnReadNumber = 2;
        gateway.mutateValue = SettingValue.ofFloat(0.9f);
        Profile profile = profile("Drift", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        SessionController.SessionDriftException thrown =
                assertThrows(SessionController.SessionDriftException.class,
                        () -> controller.startSession(
                                profile, 60_000L, SchedulingMode.EXACT));
        assertEquals(SettingId.WINDOW_ANIMATION_SCALE, thrown.settingId);
        assertTrue(gateway.writes.isEmpty());
        assertEquals(SessionStatus.FAILED, store.listSessions().get(0).status);
        assertTrue(scheduler.cancelAllCalls.contains(store.listSessions().get(0).id));
    }

    @Test
    public void crashDuringApplyReconcilesToPartialAndRestoresProvenOnly() {
        gateway.crashOnWriteNumber = 2;
        Profile profile = profile("Crash", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f,
                SettingId.ANIMATOR_DURATION_SCALE, 0.75f));
        assertThrows(SimulatedCrash.class, () -> controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT));
        gateway.crashOnWriteNumber = -1;

        Session crashed = store.listSessions().get(0);
        assertEquals(SessionStatus.APPLYING, crashed.status);

        SessionController recovered = freshController();
        recovered.reconcileOnLaunch();
        Session active = store.getSession(crashed.id);
        assertEquals(SessionStatus.ACTIVE_PARTIAL, active.status);
        assertTrue(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);

        advancePastDeadline(active);
        Session restored = recovered.restoreSession(active.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, restored.status);
        assertFalse(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
    }

    @Test
    public void restoreOrphanSatisfiedByObservationSkipsWrite() {
        Profile profile = profile("Temp", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertTrue(store.transitionStatus(
                started.id, EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.RESTORING, clock.millis));
        store.appendWrite(SessionWrite.intent(
                started.id, WriteOperation.RESTORE, "restore-op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(1.0f),
                clock.millis));
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        int writesBefore = gateway.writes.size();

        Session restored = freshController().restoreSession(started.id);

        assertEquals(SessionStatus.COMPLETED, restored.status);
        assertEquals(writesBefore + 1, gateway.writes.size());
        assertFalse(gateway.writes.subList(writesBefore, gateway.writes.size())
                .contains(SettingId.WINDOW_ANIMATION_SCALE));
        SessionWrite orphan = findWrite(started.id, WriteOperation.RESTORE,
                SettingId.WINDOW_ANIMATION_SCALE);
        assertEquals(WritePhase.INTENT, orphan.phase);
        assertTrue(store.listReconciliations(started.id).stream().anyMatch(r ->
                r.classification == ReconciliationClass.SATISFIED_BY_OBSERVATION));
    }

    @Test
    public void restoreOrphanResumableRetriesAndResolvesChain() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertTrue(store.transitionStatus(
                started.id, EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.RESTORING, clock.millis));
        store.appendWrite(SessionWrite.intent(
                started.id, WriteOperation.RESTORE, "restore-op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(1.0f),
                clock.millis));

        Session restored = freshController().restoreSession(started.id);

        assertEquals(SessionStatus.COMPLETED, restored.status);
        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertTrue(store.listReconciliations(started.id).stream().anyMatch(r ->
                r.classification == ReconciliationClass.RESUMABLE));
        assertTrue(store.listReconciliations(started.id).stream().anyMatch(r ->
                r.classification == ReconciliationClass.RESOLVED_BY_RETRY
                        && r.operationId.equals("restore-op-1")));
        SessionWrite orphan = findWrite(started.id, WriteOperation.RESTORE,
                SettingId.WINDOW_ANIMATION_SCALE);
        assertEquals(WritePhase.INTENT, orphan.phase);
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void externalModificationConflictsThenOverwriteResolves() {
        Profile profile = profile("Temp", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));

        advancePastDeadline(started);
        Session restored = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, restored.status);
        assertFalse(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertEquals(0.9f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertThrows(SessionConflictException.class, () -> controller.startSession(
                profile("Next", config(SettingId.WINDOW_ANIMATION_SCALE, 0.25f)),
                60_000L, SchedulingMode.EXACT));

        SessionWrite applyEntry = findWrite(
                started.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE);
        assertTrue(controller.overwriteWithOriginal(
                started.id, WriteOperation.APPLY, applyEntry.operationId,
                SettingId.WINDOW_ANIMATION_SCALE));
        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertEquals(SessionStatus.COMPLETED, store.getSession(started.id).status);
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void restoreFailureRetainsPayloadAndManualRetrySucceeds() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);

        gateway.permitted = false;
        Session failed = controller.restoreSession(started.id);
        assertEquals(SessionStatus.RESTORE_FAILED, failed.status);
        assertNotNull(failed.recovery);
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);

        gateway.permitted = true;
        Session retried = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED, retried.status);
        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
    }

    @Test
    public void manualEndRestoresAndCancelsAlarms() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 45L * 60_000L, SchedulingMode.EXACT);

        Session restored = controller.restoreSession(started.id);

        assertEquals(SessionStatus.COMPLETED, restored.status);
        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertNull(restored.recovery);
        assertTrue(scheduler.recoveryCalls.stream()
                .anyMatch(s -> s.id.equals(started.id)));
        assertTrue(scheduler.cancelAllCalls.contains(started.id));
    }

    @Test
    public void extendReschedulesNewGenerationAndCancelsOld() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);

        SessionController.ExtendOutcome outcome =
                controller.extendSession(started.id, 15L * 60_000L);

        assertTrue(outcome.extended);
        assertTrue(outcome.schedulingConfirmed);
        assertEquals(SchedulingMode.EXACT, outcome.mode);
        Session extended = store.getSession(started.id);
        assertEquals(started.endsAtWallMs + 15L * 60_000L, extended.endsAtWallMs);
        assertEquals(1, extended.alarmGeneration);
        assertEquals(1, extended.scheduledGeneration);
        assertEquals(2, scheduler.generationCalls.size());
        assertTrue(scheduler.cancelGenerationCalls.contains(started.id + "#0"));
    }

    @Test
    public void exactGrantCancelsPreviouslyScheduledGeneration() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT_FALLBACK);
        // Generation 0 is installed and confirmed; a failed extension persists
        // generation 1 while generation 0 remains the scheduled one.
        scheduler.inexactInstalled = false;
        SessionController.ExtendOutcome failed =
                controller.extendSession(started.id, 15L * 60_000L);
        assertTrue(failed.extended);
        assertFalse(failed.schedulingConfirmed);
        assertEquals(0, store.getSession(started.id).scheduledGeneration);

        scheduler.inexactInstalled = true;
        controller.handleExactPermissionGranted();

        Session settled = store.getSession(started.id);
        assertEquals(1, settled.scheduledGeneration);
        assertTrue(scheduler.cancelGenerationCalls.contains(started.id + "#0"));
    }

    @Test
    public void successfulReplacementSweepsAllOlderGenerationsAfterConfirmation() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(0, store.getSession(started.id).scheduledGeneration);

        // Simulate a lost cancellation: generation 1 confirmed at the store level
        // (as after process death between confirmation and previous-generation
        // cancel), leaving generation 0 orphaned and never cancelled.
        Session current = store.getSession(started.id);
        assertTrue(store.extendDeadline(started.id, current.endsAtWallMs,
                current.endsAtWallMs + 60_000L, 1, clock.millis));
        assertTrue(store.confirmScheduling(
                started.id, 1, SchedulingMode.EXACT, clock.millis));
        scheduler.scheduleGeneration(store.getSession(started.id));
        assertFalse(scheduler.cancelGenerationCalls.contains(started.id + "#0"));

        SessionController.ExtendOutcome outcome =
                controller.extendSession(started.id, 15L * 60_000L);

        assertTrue(outcome.schedulingConfirmed);
        assertEquals(2, store.getSession(started.id).scheduledGeneration);
        assertTrue(scheduler.cancelGenerationCalls.contains(started.id + "#0"));
        assertTrue(scheduler.cancelGenerationCalls.contains(started.id + "#1"));
        assertFalse(scheduler.cancelGenerationCalls.contains(started.id + "#2"));
    }

    @Test
    public void remainingMsSameBootUsesElapsedAnchorIgnoringWallChanges() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 600_000L, SchedulingMode.EXACT);
        elapsed.addAndGet(100_000L);
        clock.millis -= 400_000L;
        assertEquals(500_000L, controller.remainingMs(store.getSession(started.id)));
    }

    @Test
    public void remainingMsCrossBootUsesWallDeadline() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 600_000L, SchedulingMode.EXACT);
        bootCount.set(8L);
        clock.millis += 300_000L;
        assertEquals(300_000L, controller.remainingMs(store.getSession(started.id)));
    }

    @Test
    public void expiredActiveSessionShowsPendingUntilAlarmRestores() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(SessionUi.DisplayState.RUNNING,
                SessionUi.displayState(started.status, controller.remainingMs(started)));

        advancePastDeadline(started);

        // Deadline passed, alarm not delivered yet: still non-terminal, payload intact.
        Session pending = store.getSession(started.id);
        assertEquals(SessionStatus.ACTIVE, pending.status);
        assertTrue(controller.remainingMs(pending) <= 0);
        assertEquals(SessionUi.DisplayState.EXPIRED_PENDING,
                SessionUi.displayState(pending.status, controller.remainingMs(pending)));
        assertNotNull("recovery payload must survive until verified restore", pending.recovery);
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertTrue(scheduler.recoveryCalls.stream().noneMatch(s -> s.id.equals(started.id)));

        // The delayed (inexact) expiry alarm finally arrives.
        controller.handleAlarmDelivery(
                started.id, pending.alarmGeneration, pending.endsAtWallMs, false);

        Session done = store.getSession(started.id);
        assertEquals(SessionStatus.COMPLETED, done.status);
        assertEquals(SessionUi.DisplayState.COMPLETED,
                SessionUi.displayState(done.status, controller.remainingMs(done)));
        assertNull(done.recovery);
        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertNull(store.findBlockingSessionId());
    }

    @Test
    public void foregroundResumeReconcilesOverdueSessionBeforeAlarmDelivery() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        advancePastDeadline(started);

        freshController().reconcileOnLaunch();

        Session done = store.getSession(started.id);
        assertEquals(SessionStatus.COMPLETED, done.status);
        assertNull(done.recovery);
        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertNull(store.findBlockingSessionId());
    }

    @Test
    public void pendingRestoreFailureKeepsAttentionStateAndPayload() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        advancePastDeadline(started);
        gateway.permitted = false;

        Session failed = controller.restoreSession(started.id);

        assertEquals(SessionStatus.RESTORE_FAILED, failed.status);
        assertEquals(SessionUi.DisplayState.ATTENTION,
                SessionUi.displayState(failed.status, controller.remainingMs(failed)));
        assertNotNull(failed.recovery);
        assertEquals(started.id, store.findBlockingSessionId());
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
    }

    @Test
    public void repeatedReconciliationDoesNotClearUnresolvedObligation() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        advancePastDeadline(started);

        Session settled = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, settled.status);
        assertNotNull(settled.recovery);
        assertEquals(started.id, store.findBlockingSessionId());
        long restoreOperations = store.listWrites(started.id).stream()
                .filter(w -> w.operation == WriteOperation.RESTORE)
                .map(w -> w.operationId)
                .distinct()
                .count();

        freshController().reconcileOnLaunch();
        freshController().reconcileOnLaunch();

        Session again = store.getSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, again.status);
        assertNotNull("unresolved recovery payload must not be cleared", again.recovery);
        assertEquals(started.id, store.findBlockingSessionId());
        assertEquals("reconciliation must not start a second restore", restoreOperations,
                store.listWrites(started.id).stream()
                        .filter(w -> w.operation == WriteOperation.RESTORE)
                        .map(w -> w.operationId)
                        .distinct()
                        .count());
    }

    @Test
    public void expiredPendingSessionCannotBeExtended() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        advancePastDeadline(started);
        Session before = store.getSession(started.id);
        assertEquals(SessionStatus.ACTIVE, before.status);
        int scheduledCalls = scheduler.generationCalls.size();

        SessionController.ExtendOutcome outcome =
                controller.extendSession(started.id, 15L * 60_000L);

        assertFalse(outcome.extended);
        assertFalse(outcome.schedulingConfirmed);
        Session after = store.getSession(started.id);
        assertEquals(before.endsAtWallMs, after.endsAtWallMs);
        assertEquals(before.alarmGeneration, after.alarmGeneration);
        assertEquals(before.scheduledGeneration, after.scheduledGeneration);
        assertEquals(scheduledCalls, scheduler.generationCalls.size());
    }

    @Test
    public void restoringOrConflictedSessionCannotBeExtended() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertTrue(store.transitionStatus(started.id,
                EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.RESTORING, clock.millis));
        long endsAt = store.getSession(started.id).endsAtWallMs;

        assertFalse(controller.extendSession(started.id, 60_000L).extended);
        assertEquals(endsAt, store.getSession(started.id).endsAtWallMs);

        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        Session settled = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, settled.status);
        assertFalse(controller.extendSession(started.id, 60_000L).extended);
        assertEquals(endsAt, store.getSession(started.id).endsAtWallMs);
    }

    @Test
    public void recoveryEntriesListConflictWithOriginalAndAllowedActions() {
        Profile profile = profile("Temp", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        Session restored = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, restored.status);

        List<SessionController.RecoveryEntry> entries =
                controller.recoveryEntries(started.id);
        assertEquals(1, entries.size());
        SessionController.RecoveryEntry entry = entries.get(0);
        assertEquals(SettingId.WINDOW_ANIMATION_SCALE, entry.settingId);
        assertEquals(WriteOperation.APPLY, entry.operation);
        assertEquals(0.9f, entry.observed.asFloat(), 0.0f);
        assertEquals(0.5f, entry.intended.asFloat(), 0.0f);
        assertEquals(1.0f, entry.original.asFloat(), 0.0f);
        assertFalse(entry.resolved);
        assertTrue(entry.acceptAllowed);
        assertTrue(entry.restoreAllowed);

        SessionWrite applyEntry = findWrite(
                started.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE);
        assertEquals(applyEntry.operationId, entry.operationId);
        assertTrue(controller.overwriteWithOriginal(
                started.id, WriteOperation.APPLY, applyEntry.operationId,
                SettingId.WINDOW_ANIMATION_SCALE));
        assertTrue(controller.recoveryEntries(started.id).isEmpty());
    }

    private Session createStoredSession(String name) {
        long now = clock.millis;
        EnvironmentConfig recovery = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
        Session session = Session.prepareNew("p-" + name, name,
                config(SettingId.WINDOW_ANIMATION_SCALE, 0.5f), recovery,
                now, now + 900_000L, 900_000L, elapsed.get(), bootCount.get(),
                SchedulingMode.EXACT);
        store.createSession(session);
        return session;
    }

    private void corruptSql(String sql, String sessionId) {
        android.database.sqlite.SQLiteDatabase raw =
                android.database.sqlite.SQLiteDatabase.openDatabase(
                        context.getDatabasePath("devguard.db").getAbsolutePath(),
                        null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
        try {
            raw.execSQL(sql, new Object[]{sessionId});
        } finally {
            raw.close();
        }
    }

    @Test
    public void discardGateRequiresAcceptedAuditEventForMalformedPayload() {
        Session malformed = createStoredSession("Broken");
        corruptSql("UPDATE sessions SET recovery_json = 'corrupt' WHERE id = ?",
                malformed.id);
        assertEquals(malformed.id, store.findBlockingSessionId());

        // Status flipped to DISCARDED by hand, with no audit event: still blocks.
        corruptSql("UPDATE sessions SET status = 'DISCARDED' WHERE id = ?",
                malformed.id);
        assertEquals(malformed.id, store.findBlockingSessionId());

        // An ACCEPTED discard resolution is the audit trail that exempts it.
        store.appendResolution(new SessionWriteResolution(
                malformed.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.ACCEPTED, null, clock.millis));
        assertNull(store.findBlockingSessionId());

        // A later FAILED discard supersedes it: blocks again.
        store.appendResolution(new SessionWriteResolution(
                malformed.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.FAILED_NO_CHANGE, null, clock.millis + 1));
        assertEquals(malformed.id, store.findBlockingSessionId());
    }

    @Test
    public void discardGateRequiresAcceptedAuditEventForMalformedJournal() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.COMPLETED,
                controller.restoreSession(started.id).status);
        corruptSql("UPDATE session_writes SET intended_json = 'corrupt' "
                + "WHERE session_id = ?", started.id);
        assertEquals(started.id, store.findBlockingSessionId());

        corruptSql("UPDATE sessions SET status = 'DISCARDED' WHERE id = ?",
                started.id);
        assertEquals("DISCARDED status alone must not exempt malformed journal data",
                started.id, store.findBlockingSessionId());

        store.appendResolution(new SessionWriteResolution(
                started.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.ACCEPTED, null, clock.millis));
        assertNull(store.findBlockingSessionId());

        store.appendResolution(new SessionWriteResolution(
                started.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.FAILED_NO_CHANGE, null, clock.millis + 1));
        assertEquals(started.id, store.findBlockingSessionId());
    }

    @Test
    public void discardMalformedRejectsDecodableSession() {
        Session valid = createStoredSession("Valid");
        assertFalse(store.discardMalformedSession(valid.id, clock.millis));
        assertTrue(store.listResolutions(valid.id).isEmpty());
        assertEquals(valid.id, store.findBlockingSessionId());
        assertEquals(SessionStatus.PREPARING, store.getSession(valid.id).status);
    }

    @Test
    public void acceptCurrentTypedDistinguishesUnreadablePendingAndCompleted() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f,
                SettingId.TRANSITION_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        gateway.values.put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS,
                controller.restoreSession(started.id).status);
        SessionWrite windowEntry = findWrite(
                started.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE);
        SessionWrite transitionEntry = findWrite(
                started.id, WriteOperation.APPLY, SettingId.TRANSITION_ANIMATION_SCALE);

        gateway.values.remove(SettingId.WINDOW_ANIMATION_SCALE);
        assertEquals(SessionController.AcceptResult.REJECTED_UNREADABLE,
                controller.acceptCurrentTyped(started.id, WriteOperation.APPLY,
                        windowEntry.operationId, SettingId.WINDOW_ANIMATION_SCALE));
        assertTrue(store.listResolutions(started.id).stream().noneMatch(r ->
                r.resolution == SessionWriteResolution.Resolution.ACCEPT_CURRENT
                        && r.outcome == SessionWriteResolution.Outcome.ACCEPTED));
        assertEquals(started.id, store.findBlockingSessionId());

        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        assertEquals(SessionController.AcceptResult.ACCEPTED_PENDING_OTHER_OBLIGATIONS,
                controller.acceptCurrentTyped(started.id, WriteOperation.APPLY,
                        windowEntry.operationId, SettingId.WINDOW_ANIMATION_SCALE));
        assertEquals(started.id, store.findBlockingSessionId());

        assertEquals(SessionController.AcceptResult.SESSION_COMPLETED,
                controller.acceptCurrentTyped(started.id, WriteOperation.APPLY,
                        transitionEntry.operationId, SettingId.TRANSITION_ANIMATION_SCALE));
        assertNull(store.findBlockingSessionId());
    }

    @Test
    public void discardedStatusWithoutAuditEventStillBlocks() {
        Session valid = createStoredSession("Valid");
        assertEquals(valid.id, store.findBlockingSessionId());

        corruptSql("UPDATE sessions SET status = 'DISCARDED' WHERE id = ?", valid.id);
        assertEquals("DISCARDED without an accepted discard event must still block",
                valid.id, store.findBlockingSessionId());

        store.appendResolution(new SessionWriteResolution(
                valid.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.ACCEPTED, null, clock.millis));
        assertNull(store.findBlockingSessionId());

        store.appendResolution(new SessionWriteResolution(
                valid.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.FAILED_NO_CHANGE, null, clock.millis + 1));
        assertEquals(valid.id, store.findBlockingSessionId());
    }

    @Test
    public void malformedPayloadBlocksUntilExplicitDiscardClearsOnlyThatSession() {
        // A completed session exists first and must survive the discard untouched.
        Session completed = controller.startSession(
                profile("Done", config(SettingId.WINDOW_ANIMATION_SCALE, 0.5f)),
                60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.COMPLETED,
                controller.restoreSession(completed.id).status);

        Session malformed = createStoredSession("Broken");
        corruptSql("UPDATE sessions SET recovery_json = 'corrupt' WHERE id = ?",
                malformed.id);
        assertNull(store.getSession(malformed.id));
        assertEquals(malformed.id, store.findBlockingSessionId());
        assertThrows(SessionConflictException.class, () -> controller.startSession(
                profile("Next", config(SettingId.WINDOW_ANIMATION_SCALE, 0.25f)),
                60_000L, SchedulingMode.EXACT));

        assertTrue(controller.discardRecovery(malformed.id));
        assertNull("explicit discard must clear the malformed blocker",
                store.findBlockingSessionId());
        assertTrue(store.listResolutions(malformed.id).stream().anyMatch(r ->
                r.resolution == SessionWriteResolution.Resolution.DISCARD_SESSION
                        && r.outcome == SessionWriteResolution.Outcome.ACCEPTED));
        assertEquals(SessionStatus.COMPLETED, store.getSession(completed.id).status);

        Session started = controller.startSession(
                profile("Next", config(SettingId.WINDOW_ANIMATION_SCALE, 0.25f)),
                60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE, started.status);
    }

    @Test
    public void malformedJournalRowBlocksUntilExplicitDiscard() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.COMPLETED,
                controller.restoreSession(started.id).status);

        corruptSql("UPDATE session_writes SET intended_json = 'corrupt' "
                + "WHERE session_id = ?", started.id);
        assertNotNull(store.getSession(started.id));
        assertEquals(started.id, store.findBlockingSessionId());

        assertTrue(controller.discardRecovery(started.id));
        assertNull(store.findBlockingSessionId());
    }

    @Test
    public void acceptCurrentRejectsUnknownLiveValue() {
        Profile profile = profile("Temp", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS,
                controller.restoreSession(started.id).status);
        SessionWrite applyEntry = findWrite(
                started.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE);

        gateway.values.remove(SettingId.WINDOW_ANIMATION_SCALE);
        List<SessionController.RecoveryEntry> entries =
                controller.recoveryEntries(started.id);
        assertEquals(1, entries.size());
        assertNull(entries.get(0).observed);
        assertFalse(entries.get(0).acceptAllowed);

        assertFalse(controller.acceptCurrent(
                started.id, WriteOperation.APPLY, applyEntry.operationId,
                SettingId.WINDOW_ANIMATION_SCALE));
        assertTrue(store.listResolutions(started.id).stream().noneMatch(r ->
                r.resolution == SessionWriteResolution.Resolution.ACCEPT_CURRENT
                        && r.outcome == SessionWriteResolution.Outcome.ACCEPTED));
        assertEquals(started.id, store.findBlockingSessionId());

        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        assertTrue(controller.acceptCurrent(
                started.id, WriteOperation.APPLY, applyEntry.operationId,
                SettingId.WINDOW_ANIMATION_SCALE));
    }

    @Test
    public void extendCancelsPreviouslyScheduledGenerationAfterFailedExtension() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(0, store.getSession(started.id).scheduledGeneration);

        scheduler.inexactInstalled = false;
        SessionController.ExtendOutcome failed =
                controller.extendSession(started.id, 15L * 60_000L);
        assertTrue(failed.extended);
        assertFalse(failed.schedulingConfirmed);
        // Generation 0 alarms must survive the failed replacement attempt.
        assertFalse(scheduler.cancelGenerationCalls.contains(started.id + "#0"));
        assertEquals(0, store.getSession(started.id).scheduledGeneration);

        scheduler.inexactInstalled = true;
        SessionController.ExtendOutcome confirmed =
                controller.extendSession(started.id, 15L * 60_000L);
        assertTrue(confirmed.schedulingConfirmed);
        Session settled = store.getSession(started.id);
        assertEquals(2, settled.alarmGeneration);
        assertEquals(2, settled.scheduledGeneration);
        // The previously *scheduled* generation (0), not the failed attempt (1), is cancelled.
        assertTrue(scheduler.cancelGenerationCalls.contains(started.id + "#0"));
    }

    @Test
    public void confirmFailureCancelsJustInstalledGeneration() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        scheduler.onNextSchedule = () -> {
            Session current = store.getSession(started.id);
            assertTrue(store.extendDeadline(
                    started.id, current.endsAtWallMs,
                    current.endsAtWallMs + 60_000L, 2, clock.millis));
        };

        SessionController.ExtendOutcome outcome =
                controller.extendSession(started.id, 15L * 60_000L);

        assertTrue(outcome.extended);
        assertFalse(outcome.schedulingConfirmed);
        assertTrue(scheduler.cancelGenerationCalls.contains(started.id + "#1"));
    }

    @Test
    public void extendWithExactUnavailablePersistsFallbackMode() {
        Profile profile = profile("Temp", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        scheduler.exactInstalled = false;

        SessionController.ExtendOutcome outcome =
                controller.extendSession(started.id, 15L * 60_000L);

        assertTrue(outcome.extended);
        assertTrue(outcome.schedulingConfirmed);
        assertEquals(SchedulingMode.EXACT_FALLBACK, outcome.mode);
        Session extended = store.getSession(started.id);
        assertEquals(SchedulingMode.EXACT_FALLBACK, extended.schedulingMode);
        assertEquals(1, extended.scheduledGeneration);
    }

    @Test
    public void nonWritableRequestedSettingFailsCleanlyWithoutObligation() {
        // Supported and readable, but the gateway refuses writability: this exercises
        // the !isWritable precheck branch itself (not platform-unsupported, not
        // missing permission — both verified in their own tests).
        gateway.nonWritable.add(SettingId.WINDOW_ANIMATION_SCALE);
        Profile profile = profile("NotWritable", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));

        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);

        assertEquals(SessionStatus.FAILED, started.status);
        assertTrue(gateway.writes.isEmpty());
        assertTrue(scheduler.cancelAllCalls.contains(started.id));
        SessionWrite entry = findWrite(
                started.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE);
        assertNotNull(entry);
        assertEquals(WritePhase.FAILED_NO_CHANGE, entry.phase);
        assertEquals(SettingValue.ofFloat(1.0f), entry.observed);
        assertFalse(store.hasUnresolvedObligation());

        gateway.nonWritable.clear();
        Session next = controller.startSession(
                profile("Next", config(SettingId.WINDOW_ANIMATION_SCALE, 0.5f)),
                60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE, next.status);
    }

    @Test
    public void allPermissionDeniedFailsCleanlyWithoutObligation() {
        gateway.permitted = false;
        Profile profile = profile("NoPerm", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));

        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);

        assertEquals(SessionStatus.FAILED, started.status);
        assertTrue(gateway.writes.isEmpty());
        assertTrue(scheduler.cancelAllCalls.contains(started.id));
        for (SessionWrite write : store.listWrites(started.id)) {
            assertEquals(WritePhase.FAILED_NO_CHANGE, write.phase);
        }
        assertEquals(2, store.listWrites(started.id).size());
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void unsupportedWirelessIsPartialAndRestoresProvenOnly() {
        sdkLevel.set(29);
        Profile profile = profile("Wireless29", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WIRELESS_DEBUGGING, true));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE_PARTIAL, started.status);
        assertTrue(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertFalse(gateway.values.get(SettingId.WIRELESS_DEBUGGING).asBoolean());
        assertEquals(WritePhase.FAILED_NO_CHANGE,
                findWrite(started.id, WriteOperation.APPLY, SettingId.WIRELESS_DEBUGGING).phase);
        assertFalse(scheduler.cancelAllCalls.contains(started.id));

        advancePastDeadline(started);
        Session restored = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED, restored.status);
        assertFalse(gateway.values.get(SettingId.DEVELOPER_OPTIONS).asBoolean());
    }

    @Test
    public void schedulingFailureAbortsAndCleansAlarms() {
        scheduler.inexactInstalled = false;
        Profile profile = profile("NoAlarm", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        assertThrows(SessionController.SessionSchedulingException.class,
                () -> controller.startSession(profile, 60_000L, SchedulingMode.EXACT));
        Session aborted = store.listSessions().get(0);
        assertEquals(SessionStatus.FAILED, aborted.status);
        assertTrue(scheduler.cancelAllCalls.contains(aborted.id));
        assertTrue(gateway.writes.isEmpty());
    }

    private Session crashedInterruptedSession() {
        gateway.crashOnWriteNumber = 1;
        Profile profile = profile("Crash", config(
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f));
        assertThrows(SimulatedCrash.class, () -> controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT));
        gateway.crashOnWriteNumber = -1;
        freshController().reconcileOnLaunch();
        Session session = store.listSessions().get(0);
        assertEquals(SessionStatus.FAILED_INTERRUPTED, session.status);
        return session;
    }

    @Test
    public void failedInterruptedResolvesByAcceptCurrent() {
        Session interrupted = crashedInterruptedSession();
        SessionWrite orphan = findWrite(
                interrupted.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE);
        assertThrows(SessionConflictException.class, () -> controller.startSession(
                profile("Next", EnvironmentConfig.builder().build()),
                60_000L, SchedulingMode.EXACT));

        assertTrue(controller.acceptCurrent(
                interrupted.id, WriteOperation.APPLY, orphan.operationId,
                SettingId.WINDOW_ANIMATION_SCALE));

        assertEquals(SessionStatus.COMPLETED, store.getSession(interrupted.id).status);
        assertNull(store.getSession(interrupted.id).recovery);
        assertFalse(store.hasUnresolvedObligation());
        Session next = controller.startSession(
                profile("Next", EnvironmentConfig.builder().build()),
                60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE, next.status);
    }

    @Test
    public void failedInterruptedResolvesByOverwriteOriginal() {
        Session interrupted = crashedInterruptedSession();
        SessionWrite orphan = findWrite(
                interrupted.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE);

        assertTrue(controller.overwriteWithOriginal(
                interrupted.id, WriteOperation.APPLY, orphan.operationId,
                SettingId.WINDOW_ANIMATION_SCALE));

        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertEquals(SessionStatus.COMPLETED, store.getSession(interrupted.id).status);
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void latestDiscardEventDeterminesAutomaticDiscard() {
        Session interrupted = crashedInterruptedSession();
        assertEquals(SessionStatus.FAILED_INTERRUPTED, store.getSession(interrupted.id).status);

        // A successful session-level discard is persisted (e.g. crash right after).
        store.appendResolution(new SessionWriteResolution(
                interrupted.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.ACCEPTED, null, 100L));
        // Status still blocks until reconciliation performs the discard transition.
        assertTrue(store.hasUnresolvedObligation());

        // A later FAILED discard supersedes it: no automatic discard may occur.
        store.appendResolution(new SessionWriteResolution(
                interrupted.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.FAILED_NO_CHANGE, null, 200L));
        freshController().reconcileOnLaunch();
        assertEquals(SessionStatus.FAILED_INTERRUPTED,
                store.getSession(interrupted.id).status);
        assertTrue(store.hasUnresolvedObligation());
        assertNotNull(store.getSession(interrupted.id).recovery);

        // A later successful discard wins and the obligation clears.
        store.appendResolution(new SessionWriteResolution(
                interrupted.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.ACCEPTED, null, 300L));
        freshController().reconcileOnLaunch();
        assertEquals(SessionStatus.DISCARDED, store.getSession(interrupted.id).status);
        assertNull(store.getSession(interrupted.id).recovery);
        assertNull(store.getSession(interrupted.id).applied);
        assertFalse(store.hasUnresolvedObligation());
        Session next = controller.startSession(
                profile("Next", EnvironmentConfig.builder().build()),
                60_000L, SchedulingMode.EXACT);
        assertEquals(SessionStatus.ACTIVE, next.status);
    }

    @Test
    public void failedInterruptedResolvesByDiscard() {
        Session interrupted = crashedInterruptedSession();

        assertTrue(controller.discardRecovery(interrupted.id));

        assertEquals(SessionStatus.DISCARDED, store.getSession(interrupted.id).status);
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertNull(store.getSession(interrupted.id).recovery);
        assertNull(store.getSession(interrupted.id).applied);
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void notAppliedSupersededByLaterConflictStaysUnresolved() {
        EnvironmentConfig recovery = EnvironmentController.readCurrent(gateway);
        Session prepared = Session.prepareNew(
                "profile-1", "Temp",
                config(SettingId.WINDOW_ANIMATION_SCALE, 0.5f), recovery,
                clock.millis, clock.millis + 900_000L, 900_000L,
                elapsed.get(), bootCount.get(), SchedulingMode.EXACT);
        store.createSession(prepared);
        store.appendWrite(SessionWrite.intent(
                prepared.id, WriteOperation.APPLY, "op-orphan",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(1.0f), SettingValue.ofFloat(0.5f), clock.millis));
        assertTrue(store.transitionStatus(
                prepared.id, EnumSet.of(SessionStatus.PREPARING),
                SessionStatus.APPLYING, clock.millis));
        // Recovery event persisted immediately before process death: the orphaned
        // write provably never landed (device still at the before value).
        store.appendReconciliation(new SessionWriteReconciliation(
                prepared.id, WriteOperation.APPLY, "op-orphan",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.NOT_APPLIED, null,
                SettingValue.ofFloat(1.0f), clock.millis));
        // The live value then moves to a third value before recovery runs again:
        // reconcileApplying must append the later CONFLICT and let it win.
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));

        freshController().reconcileOnLaunch();

        Session settled = store.getSession(prepared.id);
        assertEquals(SessionStatus.FAILED_INTERRUPTED, settled.status);
        assertTrue(store.listReconciliations(prepared.id).stream().anyMatch(r ->
                r.classification == ReconciliationClass.CONFLICT));
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(prepared.id, store.findBlockingSessionId());
        assertFalse(store.clearRecoveryPayload(prepared.id, clock.millis));
        assertNotNull(store.getSession(prepared.id).recovery);

        assertTrue(controller.acceptCurrent(
                prepared.id, WriteOperation.APPLY, "op-orphan",
                SettingId.WINDOW_ANIMATION_SCALE));
        assertEquals(SessionStatus.COMPLETED, store.getSession(prepared.id).status);
        assertNull(store.getSession(prepared.id).recovery);
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void acceptedThenFailedOverwriteKeepsSessionUnresolved() {
        Profile profile = profile("Temp", config(
                SettingId.DEVELOPER_OPTIONS, true,
                SettingId.WINDOW_ANIMATION_SCALE, 0.5f,
                SettingId.ANIMATOR_DURATION_SCALE, 0.75f));
        Session started = controller.startSession(
                profile, 15L * 60_000L, SchedulingMode.EXACT);
        String windowOp = findWrite(
                started.id, WriteOperation.APPLY, SettingId.WINDOW_ANIMATION_SCALE).operationId;
        String animatorOp = findWrite(
                started.id, WriteOperation.APPLY, SettingId.ANIMATOR_DURATION_SCALE).operationId;
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.9f));
        gateway.values.put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(0.8f));

        advancePastDeadline(started);
        Session restored = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, restored.status);

        assertFalse(controller.acceptCurrent(
                started.id, WriteOperation.APPLY, windowOp,
                SettingId.WINDOW_ANIMATION_SCALE));
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS,
                store.getSession(started.id).status);

        gateway.rejected.add(SettingId.WINDOW_ANIMATION_SCALE);
        assertFalse(controller.overwriteWithOriginal(
                started.id, WriteOperation.APPLY, windowOp,
                SettingId.WINDOW_ANIMATION_SCALE));
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS,
                store.getSession(started.id).status);

        assertFalse(controller.acceptCurrent(
                started.id, WriteOperation.APPLY, animatorOp,
                SettingId.ANIMATOR_DURATION_SCALE));
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS,
                store.getSession(started.id).status);
        assertTrue(store.hasUnresolvedObligation());
        assertFalse(store.clearRecoveryPayload(started.id, clock.millis));

        gateway.rejected.clear();
        assertTrue(controller.overwriteWithOriginal(
                started.id, WriteOperation.APPLY, windowOp,
                SettingId.WINDOW_ANIMATION_SCALE));
        assertEquals(1.0f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertEquals(SessionStatus.COMPLETED, store.getSession(started.id).status);
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void expiredPreparingCancelsAlarmsOnReconcile() {
        EnvironmentConfig recovery = EnvironmentController.readCurrent(gateway);
        Session prepared = Session.prepareNew(
                "profile-1", "Temp",
                config(SettingId.WINDOW_ANIMATION_SCALE, 0.5f), recovery,
                clock.millis, clock.millis + 1_000L, 1_000L,
                elapsed.get(), bootCount.get(), SchedulingMode.EXACT);
        store.createSession(prepared);
        scheduler.scheduleGeneration(prepared);
        assertTrue(store.confirmScheduling(
                prepared.id, 0, SchedulingMode.EXACT, clock.millis));
        clock.millis += 10_000L;
        elapsed.addAndGet(10_000L);

        freshController().reconcileOnLaunch();

        assertEquals(SessionStatus.FAILED, store.getSession(prepared.id).status);
        assertTrue(scheduler.cancelAllCalls.contains(prepared.id));
    }
}

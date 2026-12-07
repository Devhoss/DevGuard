package com.devhoss.devguard.profiles;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;

import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.sessions.ReconciliationClass;
import com.devhoss.devguard.sessions.SchedulingMode;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionConflictException;
import com.devhoss.devguard.sessions.SessionStatus;
import com.devhoss.devguard.sessions.SessionWrite;
import com.devhoss.devguard.sessions.SessionWriteReconciliation;
import com.devhoss.devguard.sessions.SessionWriteResolution;
import com.devhoss.devguard.sessions.WriteOperation;
import com.devhoss.devguard.sessions.WritePhase;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * SQLite persistence for timed sessions and their write journals (schema v3, shared
 * database with {@link ProfileStore}).
 *
 * <p>This store owns only durable facts and the obligation predicate; all session
 * lifecycle decisions (when to write, reconcile, or restore) belong to the session
 * controller in the next PR. Journal rows are append-only across operations: an
 * attempt may advance its own phase from {@code INTENT} to a terminal phase, but no
 * later operation ever rewrites an earlier operation's rows. Resolutions and
 * reconciliations are append-only records referencing journal entries by key.</p>
 *
 * <p><b>Unresolved recovery obligations.</b> A new session may not start while any
 * session row is in a blocking status (anything except {@code COMPLETED}, {@code FAILED},
 * {@code DISCARDED} — including {@code COMPLETED_WITH_CONFLICTS} and
 * {@code FAILED_INTERRUPTED}), while any row is malformed, or while any journal entry
 * in {@code INTENT}/{@code FAILED_UNVERIFIED} lacks a covering terminal resolution or
 * reconciliation. Timer expiry alone never clears an obligation.</p>
 *
 * <p>All operations are synchronized on the store instance; callers own the lifecycle.
 * A malformed session row reads as absent from {@link #getSession}/{@link #listSessions}
 * (mirroring profile handling) but still counts as blocking and is reported by
 * {@link #findMalformedSessionIds()} — corrupt recovery data is never silently dropped.</p>
 */
public final class SessionStore implements AutoCloseable {

    private static final String TABLE_SESSIONS = "sessions";
    private static final String TABLE_WRITES = "session_writes";
    private static final String TABLE_RECONCILIATIONS = "session_write_reconciliations";
    private static final String TABLE_RESOLUTIONS = "session_write_resolutions";
    private static final String TABLE_METADATA = "metadata";
    private static final String KEY_EVENT_SEQ = "session_event_seq";

    private final ProfileStore.ProfileDbHelper helper;

    public SessionStore(Context context) {
        Objects.requireNonNull(context, "context");
        this.helper = new ProfileStore.ProfileDbHelper(context.getApplicationContext());
    }

    // ------------------------------------------------------------------ sessions

    /**
     * Persists a new session (expected in {@code PREPARING}) inside a transaction that
     * first proves no unresolved recovery obligation exists.
     *
     * @throws SessionConflictException when another session or journal entry still
     *                                  carries an unresolved obligation
     */
    public synchronized Session createSession(Session session) {
        Objects.requireNonNull(session, "session");
        // Start invariants (fail before any transaction or write): a new session is
        // always PREPARING with a complete recovery snapshot, and every requested
        // setting has a known original value to restore to.
        if (session.status != SessionStatus.PREPARING) {
            throw new IllegalArgumentException(
                    "New sessions must start PREPARING, not " + session.status);
        }
        if (session.recovery == null) {
            throw new IllegalArgumentException("New sessions require a recovery snapshot");
        }
        if (session.requested.isRecovery()) {
            throw new IllegalArgumentException("Requested config must be profile-kind");
        }
        if (!session.recovery.isRecovery()) {
            throw new IllegalArgumentException("Recovery config must be recovery-kind");
        }
        for (SettingId id : session.requested.requestedIds()) {
            if (session.recovery.isUnknown(id) || !session.recovery.isRequested(id)) {
                throw new IllegalArgumentException(
                        "Requested setting " + id.stableId()
                                + " has no known original value; automatic restore cannot be guaranteed");
            }
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            String blocker = findBlockingSessionId(db);
            if (blocker != null) {
                throw new SessionConflictException(blocker);
            }
            insertSession(db, session);
            db.setTransactionSuccessful();
            return session;
        } catch (SQLiteConstraintException e) {
            throw new IllegalStateException("Duplicate session id: " + session.id, e);
        } finally {
            db.endTransaction();
        }
    }

    /** @return the session, or null when absent or its stored payload is unreadable. */
    public synchronized Session getSession(String id) {
        if (id == null) {
            return null;
        }
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.query(
                TABLE_SESSIONS, null, "id = ?", new String[]{id}, null, null, null);
        try {
            if (!cursor.moveToFirst()) {
                return null;
            }
            try {
                return readSession(cursor);
            } catch (RuntimeException e) {
                return null;
            }
        } finally {
            cursor.close();
        }
    }

    /** All readable sessions, newest first. Malformed rows are skipped (see class doc). */
    public synchronized List<Session> listSessions() {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<Session> sessions = new ArrayList<>();
        Cursor cursor = db.query(
                TABLE_SESSIONS, null, null, null, null, null, "created_at DESC");
        try {
            while (cursor.moveToNext()) {
                try {
                    sessions.add(readSession(cursor));
                } catch (RuntimeException ignored) {
                    // Malformed row: counted by the obligation check, hidden here.
                }
            }
        } finally {
            cursor.close();
        }
        return sessions;
    }

    /** Ids of rows whose stored payload cannot be parsed as a session. */
    public synchronized List<String> findMalformedSessionIds() {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<String> malformed = new ArrayList<>();
        Cursor cursor = db.query(
                TABLE_SESSIONS, new String[]{"id"}, null, null, null, null, null);
        try {
            List<String> ids = new ArrayList<>();
            while (cursor.moveToNext()) {
                ids.add(cursor.getString(0));
            }
            cursor.close();
            cursor = null;
            for (String id : ids) {
                if (getSession(id) == null) {
                    malformed.add(id);
                }
            }
            return malformed;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    /**
     * Conditional status transition: updates only when the current status is one of
     * {@code expectedFrom}. Returns false when the guard did not match (another caller
     * won the race, or the session is gone) — callers must treat false as "reload and
     * reconsider", never as success.
     */
    public synchronized boolean transitionStatus(
            String id,
            Collection<SessionStatus> expectedFrom,
            SessionStatus target,
            long nowMs) {
        if (expectedFrom == null || expectedFrom.isEmpty()) {
            return false;
        }
        StringBuilder selection = new StringBuilder("id = ? AND status IN (");
        List<String> args = new ArrayList<>();
        args.add(id);
        boolean first = true;
        for (SessionStatus status : expectedFrom) {
            if (!first) {
                selection.append(',');
            }
            selection.append('?');
            args.add(status.name());
            first = false;
        }
        selection.append(')');
        ContentValues values = new ContentValues();
        values.put("status", target.name());
        values.put("updated_at", nowMs);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.update(
                TABLE_SESSIONS, values, selection.toString(),
                args.toArray(new String[0])) == 1;
    }

    /**
     * Conditional deadline extension: updates only when the stored deadline still
     * equals {@code expectedEndsAtWallMs} and the session is active. Bumps the alarm
     * generation in the same transaction so stale alarms are identifiable.
     */
    public synchronized boolean extendDeadline(
            String id,
            long expectedEndsAtWallMs,
            long newEndsAtWallMs,
            int newAlarmGeneration,
            long nowMs) {
        ContentValues values = new ContentValues();
        values.put("ends_at_wall_ms", newEndsAtWallMs);
        values.put("alarm_generation", newAlarmGeneration);
        values.put("updated_at", nowMs);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.update(
                TABLE_SESSIONS,
                values,
                "id = ? AND ends_at_wall_ms = ? AND status IN (?, ?)",
                new String[]{
                    id,
                    Long.toString(expectedEndsAtWallMs),
                    SessionStatus.ACTIVE.name(),
                    SessionStatus.ACTIVE_PARTIAL.name()
                }) == 1;
    }

    /**
     * Raw alarm generations persisted for a session ({alarmGeneration, scheduledGeneration}),
     * or {-1, -1} when no such row exists. Works even for malformed rows so cancellation
     * can always name every generation that may have been installed.
     */
    public synchronized int[] alarmGenerationsOf(String sessionId) {
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.query(
                TABLE_SESSIONS,
                new String[]{"alarm_generation", "scheduled_generation"},
                "id = ?",
                new String[]{sessionId},
                null,
                null,
                null);
        try {
            if (!cursor.moveToFirst()) {
                return new int[]{-1, -1};
            }
            return new int[]{cursor.getInt(0), cursor.getInt(1)};
        } finally {
            cursor.close();
        }
    }

    /**
     * Records which alarm generation was actually installed and in which mode, guarded
     * on the generation still being current. Returns false when superseded.
     */
    public synchronized boolean confirmScheduling(
            String id, int generation, SchedulingMode mode, long nowMs) {
        ContentValues values = new ContentValues();
        values.put("scheduling_mode", mode.name());
        values.put("scheduled_generation", generation);
        values.put("updated_at", nowMs);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.update(
                TABLE_SESSIONS,
                values,
                "id = ? AND alarm_generation = ?",
                new String[]{id, Integer.toString(generation)}) == 1;
    }

    /** Persists the result detail JSON (restore outcomes/conflicts) for a session. */
    public synchronized boolean updateResultJson(String id, String resultJson, long nowMs) {
        ContentValues values = new ContentValues();
        values.put("result_json", resultJson);
        values.put("updated_at", nowMs);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.update(TABLE_SESSIONS, values, "id = ?", new String[]{id}) == 1;
    }

    /** Persists the verified post-apply state after the apply phase reconciles. */
    public synchronized boolean updateAppliedConfig(
            String id, EnvironmentConfig applied, long nowMs) {
        ContentValues values = new ContentValues();
        values.put("applied_json", applied == null ? null : applied.toJson().toString());
        values.put("updated_at", nowMs);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.update(TABLE_SESSIONS, values, "id = ?", new String[]{id}) == 1;
    }

    /**
     * Clears the recovery + applied payloads after verified completion. Journal,
     * reconciliation, and resolution rows are retained as provenance. Transactional
     * and conditional: refuses (returns false, payload untouched) unless the session
     * is {@code COMPLETED} or {@code DISCARDED} and carries no unresolved journal
     * entries — a live, failed-restore, or conflicted session can never lose its
     * recovery payload through this method.
     */
    public synchronized boolean clearRecoveryPayload(String id, long nowMs) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            Cursor cursor = db.query(
                    TABLE_SESSIONS, new String[]{"status"}, "id = ?",
                    new String[]{id}, null, null, null);
            SessionStatus status;
            try {
                if (!cursor.moveToFirst()) {
                    return false;
                }
                try {
                    status = SessionStatus.valueOf(cursor.getString(0));
                } catch (RuntimeException e) {
                    return false; // Unknown/corrupt status text fails closed.
                }
            } finally {
                cursor.close();
            }
            if (status != SessionStatus.COMPLETED && status != SessionStatus.DISCARDED) {
                return false;
            }
            if (hasUnresolvedJournalEntries(db, id)) {
                return false;
            }
            ContentValues values = new ContentValues();
            values.putNull("recovery_json");
            values.putNull("applied_json");
            values.put("updated_at", nowMs);
            boolean updated = db.update(
                    TABLE_SESSIONS, values, "id = ?", new String[]{id}) == 1;
            if (updated) {
                db.setTransactionSuccessful();
            }
            return updated;
        } finally {
            db.endTransaction();
        }
    }

    /** True when any journal entry of this session still owes resolution. */
    public synchronized boolean hasUnresolvedJournalEntriesForSession(String sessionId) {
        return hasUnresolvedJournalEntries(helper.getReadableDatabase(), sessionId);
    }

    /** True when any journal row of this session cannot be decoded (fail-closed). */
    public synchronized boolean hasMalformedJournal(String sessionId) {
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.query(TABLE_WRITES, null, "session_id = ?",
                new String[]{sessionId}, null, null, null);
        try {
            while (cursor.moveToNext()) {
                try {
                    readWrite(cursor);
                } catch (RuntimeException e) {
                    return true;
                }
            }
            return false;
        } finally {
            cursor.close();
        }
    }

    /**
     * Marks a session DISCARDED by id without loading it first (used when the stored
     * row itself is malformed and the user has explicitly acknowledged/discarded the
     * recovery obligation). Returns false when no such session row exists.
     */
    public synchronized boolean markDiscardedById(String id, long nowMs) {
        ContentValues values = new ContentValues();
        values.put("status", SessionStatus.DISCARDED.name());
        values.put("updated_at", nowMs);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.update(TABLE_SESSIONS, values, "id = ?", new String[]{id}) == 1;
    }

    /**
     * Explicit, confirmed discard of a session whose stored row cannot be decoded,
     * as one transaction: appends the auditable DISCARD_SESSION/ACCEPTED resolution
     * (with the global event sequence) and marks the row DISCARDED. Afterwards the
     * row no longer blocks (see {@link #findMalformedSessionIds} and the journal scan
     * in {@link #findBlockingSessionId}); nothing is deleted and no other session is
     * touched. Returns false when no such session row exists.
     */
    public synchronized boolean discardMalformedSession(String id, long nowMs) {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            Cursor one = db.query(
                    TABLE_SESSIONS, null, "id = ?", new String[]{id}, null, null, null);
            try {
                if (!one.moveToFirst()) {
                    return false;
                }
                String status = one.getString(one.getColumnIndexOrThrow("status"));
                if (SessionStatus.DISCARDED.name().equals(status)
                        && latestDiscardAccepted(db, id)) {
                    // Already explicitly discarded with audit trail: idempotent success.
                    db.setTransactionSuccessful();
                    return true;
                }
                try {
                    readSession(one);
                    // Decodable after all: the normal discard path owns this session.
                    return false;
                } catch (RuntimeException undecodable) {
                    // Confirmed still unreadable inside the transaction: proceed.
                }
            } finally {
                one.close();
            }
            ContentValues values = new ContentValues();
            values.put("event_seq", nextEventSeq(db));
            values.put("session_id", id);
            values.putNull("ref_operation");
            values.putNull("ref_operation_id");
            values.putNull("setting_id");
            values.put("resolution", SessionWriteResolution.Resolution.DISCARD_SESSION.name());
            values.put("outcome", SessionWriteResolution.Outcome.ACCEPTED.name());
            values.putNull("observed_json");
            values.put("resolved_at_ms", nowMs);
            db.insertOrThrow(TABLE_RESOLUTIONS, null, values);
            ContentValues status = new ContentValues();
            status.put("status", SessionStatus.DISCARDED.name());
            status.put("updated_at", nowMs);
            boolean updated = db.update(
                    TABLE_SESSIONS, status, "id = ?", new String[]{id}) == 1;
            if (updated) {
                db.setTransactionSuccessful();
            }
            return updated;
        } finally {
            db.endTransaction();
        }
    }

    private boolean hasUnresolvedJournalEntries(SQLiteDatabase db, String sessionId) {
        Cursor cursor = db.query(
                TABLE_WRITES, null, "session_id = ?", new String[]{sessionId},
                null, null, "updated_at ASC");
        try {
            while (cursor.moveToNext()) {
                SessionWrite write;
                try {
                    write = readWrite(cursor);
                } catch (RuntimeException e) {
                    return true; // Malformed journal row fails closed.
                }
                if (entryIsUnresolved(db, write)) {
                    return true;
                }
            }
            return false;
        } finally {
            cursor.close();
        }
    }

    // ------------------------------------------------------------ obligations

    /** True while any session or journal entry still owes recovery or resolution. */
    public synchronized boolean hasUnresolvedObligation() {
        return findBlockingSessionId(helper.getReadableDatabase()) != null;
    }

    /** The session blocking a new start, or null when no obligation exists. */
    public synchronized String findBlockingSessionId() {
        return findBlockingSessionId(helper.getReadableDatabase());
    }

    private String findBlockingSessionId(SQLiteDatabase db) {
        // 1) Blocking statuses (garbage status text also blocks via NOT IN).
        // DISCARDED rows are exempt only with an accepted latest DISCARD_SESSION
        // audit event; status alone never relinquishes the obligation, including
        // for otherwise valid, decodable rows with no journal entries.
        Cursor cursor = db.query(
                TABLE_SESSIONS,
                new String[]{"id", "status"},
                "status NOT IN (?, ?)",
                new String[]{
                    SessionStatus.COMPLETED.name(),
                    SessionStatus.FAILED.name()
                },
                null,
                null,
                "created_at ASC");
        try {
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                String status = cursor.getString(1);
                if (!SessionStatus.DISCARDED.name().equals(status)) {
                    return id;
                }
                if (!latestDiscardAccepted(db, id)) {
                    return id;
                }
            }
        } finally {
            cursor.close();
        }
        // 2) Malformed rows: unreadable payloads still block.
        List<String> malformed = findMalformedSessionIds(db);
        if (!malformed.isEmpty()) {
            return malformed.get(0);
        }
        // 3) Journal entries that still owe resolution. Every row is fully decoded:
        // malformed values of any phase (including terminal DONE rows) fail closed.
        // Writes of explicitly discarded sessions are relinquished with them.
        Map<String, String> statusById = new HashMap<>();
        Map<String, Boolean> discardAcceptedById = new HashMap<>();
        Cursor statusCursor = db.query(TABLE_SESSIONS, new String[]{"id", "status"},
                null, null, null, null, null);
        try {
            while (statusCursor.moveToNext()) {
                statusById.put(statusCursor.getString(0), statusCursor.getString(1));
            }
        } finally {
            statusCursor.close();
        }
        cursor = db.query(
                TABLE_WRITES, null, null, null, null, null, "updated_at ASC");
        try {
            while (cursor.moveToNext()) {
                String sessionId =
                        cursor.getString(cursor.getColumnIndexOrThrow("session_id"));
                if (SessionStatus.DISCARDED.name().equals(statusById.get(sessionId))) {
                    Boolean accepted = discardAcceptedById.get(sessionId);
                    if (accepted == null) {
                        accepted = latestDiscardAccepted(db, sessionId);
                        discardAcceptedById.put(sessionId, accepted);
                    }
                    if (accepted) {
                        continue;
                    }
                }
                SessionWrite write;
                try {
                    write = readWrite(cursor);
                } catch (RuntimeException e) {
                    return sessionId;
                }
                if (entryIsUnresolved(db, write)) {
                    return sessionId;
                }
            }
            return null;
        } finally {
            cursor.close();
        }
    }

    private List<String> findMalformedSessionIds(SQLiteDatabase db) {
        List<String> ids = new ArrayList<>();
        Cursor cursor = db.query(
                TABLE_SESSIONS, new String[]{"id", "status"}, null, null, null, null, null);
        try {
            while (cursor.moveToNext()) {
                // An explicitly discarded row is relinquished only when the audit
                // trail agrees: status DISCARDED plus a latest ACCEPTED
                // DISCARD_SESSION resolution. Status alone never exempts a row —
                // a hand-flipped (or superseded) discard still fails closed here.
                String status = cursor.getString(1);
                String id = cursor.getString(0);
                boolean exempt = SessionStatus.DISCARDED.name().equals(status)
                        && latestDiscardAccepted(db, id);
                if (!exempt) {
                    ids.add(id);
                }
            }
        } finally {
            cursor.close();
        }
        List<String> malformed = new ArrayList<>();
        for (String id : ids) {
            Cursor one = db.query(
                    TABLE_SESSIONS, null, "id = ?", new String[]{id}, null, null, null);
            try {
                if (one.moveToFirst()) {
                    try {
                        readSession(one);
                    } catch (RuntimeException e) {
                        malformed.add(id);
                    }
                }
            } finally {
                one.close();
            }
        }
        return malformed;
    }

    /**
     * Latest-event resolution semantics: reconciliations and resolutions for one entry
     * form a single timeline ordered by the database-assigned monotonic
     * {@code event_seq} (persistence order — never wall-clock time, which can jump
     * backwards). The entry is resolved iff the LATEST applicable event is
     * terminal-success; a historical success superseded by a later CONFLICT/FAILED
     * event does not resolve it. Session-level {@code DISCARD_SESSION} resolutions
     * participate as events covering every entry of the session.
     */
    private Boolean latestEventResolved(
            SQLiteDatabase db,
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId) {
        List<ResolutionEvent> events = collectEvents(db, sessionId, operation, operationId, settingId);
        if (events.isEmpty()) {
            return null;
        }
        events.sort((left, right) -> Long.compare(left.seq, right.seq));
        return events.get(events.size() - 1).resolved;
    }

    private List<ResolutionEvent> collectEvents(
            SQLiteDatabase db,
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId) {
        List<ResolutionEvent> events = new ArrayList<>();
        collectReconciliationEvents(db, events, sessionId, operation, operationId, settingId);
        collectResolutionEvents(db, events, sessionId, operation.name(), operationId,
                settingId.stableId());
        collectSessionDiscardEvents(db, events, sessionId);
        return events;
    }

    /** Latest-event verdict for one journal entry, or null when no event applies. */
    public synchronized Boolean latestEventResolved(
            String sessionId, WriteOperation operation, String operationId, SettingId settingId) {
        return latestEventResolved(
                helper.getReadableDatabase(), sessionId, operation, operationId, settingId);
    }

    /** True iff the latest applicable event is a NOT_APPLIED reconciliation. */
    public synchronized boolean latestEventIsNotApplied(
            String sessionId, WriteOperation operation, String operationId, SettingId settingId) {
        List<ResolutionEvent> events = collectEvents(
                helper.getReadableDatabase(), sessionId, operation, operationId, settingId);
        if (events.isEmpty()) {
            return false;
        }
        events.sort((left, right) -> Long.compare(left.seq, right.seq));
        return events.get(events.size() - 1).notApplied;
    }

    /**
     * True iff the latest session-level discard event (by event_seq) is ACCEPTED.
     * Authoritative for automatic discard: an earlier accepted discard superseded by
     * a later failed discard event does not count.
     */
    public synchronized boolean latestSessionDiscardResolved(String sessionId) {
        return latestDiscardAccepted(helper.getReadableDatabase(), sessionId);
    }

    /**
     * True iff the latest session-level DISCARD_SESSION resolution (by event_seq) is
     * ACCEPTED. This audit event — not the status column alone — gates every
     * exemption for discarded records in the blocking scans below.
     */
    private boolean latestDiscardAccepted(SQLiteDatabase db, String sessionId) {
        Cursor cursor = db.query(
                TABLE_RESOLUTIONS,
                new String[]{"outcome"},
                "session_id = ? AND resolution = ?",
                new String[]{
                    sessionId, SessionWriteResolution.Resolution.DISCARD_SESSION.name()},
                null,
                null,
                "event_seq DESC");
        try {
            return cursor.moveToFirst()
                    && SessionWriteResolution.Outcome.ACCEPTED.name().equals(cursor.getString(0));
        } finally {
            cursor.close();
        }
    }

    private boolean isEntryResolved(
            SQLiteDatabase db,
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId) {
        return Boolean.TRUE.equals(
                latestEventResolved(db, sessionId, operation, operationId, settingId));
    }

    /**
     * Full-row unresolved check: malformed rows are the caller's fail-closed case.
     * With events present, the latest event decides; without any, phase decides
     * (INTENT/FAILED_UNVERIFIED unresolved, proven-terminal phases resolved).
     */
    private boolean entryIsUnresolved(SQLiteDatabase db, SessionWrite write) {
        Boolean latest = latestEventResolved(
                db, write.sessionId, write.operation, write.operationId, write.settingId);
        if (latest != null) {
            return !latest;
        }
        return write.phase == WritePhase.INTENT
                || write.phase == WritePhase.FAILED_UNVERIFIED;
    }

    private static final class ResolutionEvent {
        final long seq;
        final boolean resolved;
        final boolean notApplied;

        ResolutionEvent(long seq, boolean resolved, boolean notApplied) {
            this.seq = seq;
            this.resolved = resolved;
            this.notApplied = notApplied;
        }
    }

    private void collectReconciliationEvents(
            SQLiteDatabase db,
            List<ResolutionEvent> events,
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId) {
        Cursor cursor = db.query(
                TABLE_RECONCILIATIONS,
                new String[]{"id", "classification", "event_seq"},
                "session_id = ? AND operation = ? AND operation_id = ? AND setting_id = ?",
                new String[]{sessionId, operation.name(), operationId, settingId.stableId()},
                null,
                null,
                null);
        try {
            while (cursor.moveToNext()) {
                String classification = cursor.getString(1);
                boolean resolved =
                        ReconciliationClass.SATISFIED_BY_OBSERVATION.name().equals(classification)
                                || ReconciliationClass.RESOLVED_BY_RETRY.name().equals(classification)
                                || ReconciliationClass.NOT_APPLIED.name().equals(classification);
                events.add(new ResolutionEvent(
                        cursor.getLong(2), resolved,
                        ReconciliationClass.NOT_APPLIED.name().equals(classification)));
            }
        } finally {
            cursor.close();
        }
    }

    private void collectResolutionEvents(
            SQLiteDatabase db,
            List<ResolutionEvent> events,
            String sessionId,
            String refOperation,
            String refOperationId,
            String settingId) {
        Cursor cursor = db.query(
                TABLE_RESOLUTIONS,
                new String[]{"id", "outcome", "event_seq"},
                "session_id = ? AND ref_operation = ? AND ref_operation_id = ? AND setting_id = ?",
                new String[]{sessionId, refOperation, refOperationId, settingId},
                null,
                null,
                null);
        try {
            while (cursor.moveToNext()) {
                String outcome = cursor.getString(1);
                boolean resolved =
                        SessionWriteResolution.Outcome.ACCEPTED.name().equals(outcome)
                                || SessionWriteResolution.Outcome.DONE.name().equals(outcome)
                                || SessionWriteResolution.Outcome.SATISFIED_BY_OBSERVATION.name()
                                        .equals(outcome);
                events.add(new ResolutionEvent(cursor.getLong(2), resolved, false));
            }
        } finally {
            cursor.close();
        }
    }

    private void collectSessionDiscardEvents(
            SQLiteDatabase db, List<ResolutionEvent> events, String sessionId) {
        Cursor cursor = db.query(
                TABLE_RESOLUTIONS,
                new String[]{"id", "outcome", "event_seq"},
                "session_id = ? AND resolution = ?",
                new String[]{
                    sessionId, SessionWriteResolution.Resolution.DISCARD_SESSION.name()},
                null,
                null,
                null);
        try {
            while (cursor.moveToNext()) {
                boolean resolved = SessionWriteResolution.Outcome.ACCEPTED.name()
                        .equals(cursor.getString(1));
                events.add(new ResolutionEvent(cursor.getLong(2), resolved, false));
            }
        } finally {
            cursor.close();
        }
    }

    // ------------------------------------------------------------------ journal

    /** Appends one attempt row. The key must be new: retries use a fresh operation id. */
    public synchronized void appendWrite(SessionWrite write) {
        Objects.requireNonNull(write, "write");
        if (write.phase != WritePhase.INTENT) {
            throw new IllegalArgumentException(
                    "Journal rows must start as INTENT; terminal phases are reached via advanceWritePhase");
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        try {
            db.insertOrThrow(TABLE_WRITES, null, writeToValues(write));
        } catch (SQLiteConstraintException e) {
            throw new IllegalStateException(
                    "Duplicate journal entry for " + write.sessionId + "/"
                            + write.operation + "/" + write.operationId + "/"
                            + write.settingId.stableId(), e);
        }
    }

    /**
     * Advances one attempt from {@code INTENT} to a terminal phase. Refuses (returns
     * false) when the row is missing or already terminal — journal provenance of a
     * completed attempt is never rewritten.
     */
    public synchronized boolean advanceWritePhase(
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId,
            WritePhase terminalPhase,
            SettingValue observed,
            long nowMs) {
        if (terminalPhase == null || terminalPhase == WritePhase.INTENT) {
            throw new IllegalArgumentException("terminalPhase must not be INTENT");
        }
        ContentValues values = new ContentValues();
        values.put("phase", terminalPhase.name());
        values.put("observed_json", encodeValue(observed));
        values.put("updated_at", nowMs);
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.update(
                TABLE_WRITES,
                values,
                "session_id = ? AND operation = ? AND operation_id = ? AND setting_id = ? "
                        + "AND phase = ?",
                new String[]{
                    sessionId, operation.name(), operationId, settingId.stableId(),
                    WritePhase.INTENT.name()
                }) == 1;
    }

    /** All journal rows for a session in insertion order; malformed rows are skipped. */
    public synchronized List<SessionWrite> listWrites(String sessionId) {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<SessionWrite> writes = new ArrayList<>();
        Cursor cursor = db.query(
                TABLE_WRITES, null, "session_id = ?", new String[]{sessionId},
                null, null, "rowid ASC");
        try {
            while (cursor.moveToNext()) {
                try {
                    writes.add(readWrite(cursor));
                } catch (RuntimeException ignored) {
                    // Malformed journal row: hidden here, still blocks via phase query.
                }
            }
        } finally {
            cursor.close();
        }
        return writes;
    }

    /**
     * Next global event sequence, assigned inside the caller's transaction. Ordering
     * of reconciliation/resolution events comes from this DB-assigned sequence
     * (persistence order), never from wall-clock timestamps.
     */
    private static long nextEventSeq(SQLiteDatabase db) {
        Cursor cursor = db.query(
                TABLE_METADATA, new String[]{"value"}, "key = ?",
                new String[]{KEY_EVENT_SEQ}, null, null, null);
        long current = 0;
        try {
            if (cursor.moveToFirst()) {
                String raw = cursor.getString(0);
                try {
                    current = raw == null ? 0 : Long.parseLong(raw);
                } catch (NumberFormatException e) {
                    throw new IllegalStateException("Corrupt session event sequence", e);
                }
            }
        } finally {
            cursor.close();
        }
        long next = current + 1;
        ContentValues values = new ContentValues();
        values.put("key", KEY_EVENT_SEQ);
        values.put("value", Long.toString(next));
        db.insertWithOnConflict(
                TABLE_METADATA, null, values, SQLiteDatabase.CONFLICT_REPLACE);
        return next;
    }

    /** Appends a reconciliation record. Returns the new row id. */
    public synchronized long appendReconciliation(SessionWriteReconciliation record) {
        Objects.requireNonNull(record, "record");
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("event_seq", nextEventSeq(db));
            values.put("session_id", record.sessionId);
            values.put("operation", record.operation.name());
            values.put("operation_id", record.operationId);
            values.put("setting_id", record.settingId.stableId());
            values.put("classification", record.classification.name());
            values.put("retry_operation_id", record.retryOperationId);
            values.put("observed_json", encodeValue(record.observed));
            values.put("recorded_at_ms", record.recordedAtMs);
            long rowId = db.insertOrThrow(TABLE_RECONCILIATIONS, null, values);
            db.setTransactionSuccessful();
            return rowId;
        } finally {
            db.endTransaction();
        }
    }

    public synchronized List<SessionWriteReconciliation> listReconciliations(String sessionId) {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<SessionWriteReconciliation> records = new ArrayList<>();
        Cursor cursor = db.query(
                TABLE_RECONCILIATIONS, null, "session_id = ?", new String[]{sessionId},
                null, null, "id ASC");
        try {
            while (cursor.moveToNext()) {
                try {
                    records.add(readReconciliation(cursor));
                } catch (RuntimeException ignored) {
                    // Skip malformed append-only history rows.
                }
            }
        } finally {
            cursor.close();
        }
        return records;
    }

    /** Appends a user resolution record. Returns the new row id. */
    public synchronized long appendResolution(SessionWriteResolution resolution) {
        Objects.requireNonNull(resolution, "resolution");
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("event_seq", nextEventSeq(db));
            values.put("session_id", resolution.sessionId);
            values.put("ref_operation",
                    resolution.refOperation == null ? null : resolution.refOperation.name());
            values.put("ref_operation_id", resolution.refOperationId);
            values.put(
                    "setting_id",
                    resolution.settingId == null ? null : resolution.settingId.stableId());
            values.put("resolution", resolution.resolution.name());
            values.put("outcome", resolution.outcome.name());
            values.put("observed_json", encodeValue(resolution.observed));
            values.put("resolved_at_ms", resolution.resolvedAtMs);
            long rowId = db.insertOrThrow(TABLE_RESOLUTIONS, null, values);
            db.setTransactionSuccessful();
            return rowId;
        } finally {
            db.endTransaction();
        }
    }

    public synchronized List<SessionWriteResolution> listResolutions(String sessionId) {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<SessionWriteResolution> resolutions = new ArrayList<>();
        Cursor cursor = db.query(
                TABLE_RESOLUTIONS, null, "session_id = ?", new String[]{sessionId},
                null, null, "id ASC");
        try {
            while (cursor.moveToNext()) {
                try {
                    resolutions.add(readResolution(cursor));
                } catch (RuntimeException ignored) {
                    // Skip malformed append-only history rows.
                }
            }
        } finally {
            cursor.close();
        }
        return resolutions;
    }

    @Override
    public void close() {
        helper.close();
    }

    // ------------------------------------------------------------------ mapping

    private static void insertSession(SQLiteDatabase db, Session session) {
        long rowId = db.insertOrThrow(TABLE_SESSIONS, null, sessionToValues(session));
        if (rowId < 0) {
            throw new IllegalStateException("Duplicate session id: " + session.id);
        }
    }

    private static ContentValues sessionToValues(Session session) {
        ContentValues values = new ContentValues();
        values.put("id", session.id);
        values.put("profile_id", session.profileId);
        values.put("profile_name", session.profileName);
        values.put("requested_json", session.requested.toJson().toString());
        values.put(
                "recovery_json",
                session.recovery == null ? null : session.recovery.toJson().toString());
        values.put(
                "applied_json",
                session.applied == null ? null : session.applied.toJson().toString());
        values.put("started_at_wall_ms", session.startedAtWallMs);
        values.put("ends_at_wall_ms", session.endsAtWallMs);
        values.put("duration_ms", session.durationMs);
        values.put("started_elapsed_ms", session.startedElapsedMs);
        values.put("boot_count", session.bootCount);
        values.put("alarm_generation", session.alarmGeneration);
        values.put("scheduled_generation", session.scheduledGeneration);
        values.put("scheduling_mode", session.schedulingMode.name());
        values.put("status", session.status.name());
        values.put("result_json", session.resultJson);
        values.put("last_error", session.lastError);
        values.put("created_at", session.createdAt);
        values.put("updated_at", session.updatedAt);
        return values;
    }

    private static Session readSession(Cursor cursor) {
        EnvironmentConfig requested = EnvironmentConfig.fromJson(
                cursor.getString(cursor.getColumnIndexOrThrow("requested_json")));
        String recoveryJson = cursor.getString(cursor.getColumnIndexOrThrow("recovery_json"));
        String appliedJson = cursor.getString(cursor.getColumnIndexOrThrow("applied_json"));
        return new Session(
                cursor.getString(cursor.getColumnIndexOrThrow("id")),
                cursor.getString(cursor.getColumnIndexOrThrow("profile_id")),
                cursor.getString(cursor.getColumnIndexOrThrow("profile_name")),
                requested,
                recoveryJson == null ? null : EnvironmentConfig.fromJson(recoveryJson),
                appliedJson == null ? null : EnvironmentConfig.fromJson(appliedJson),
                cursor.getLong(cursor.getColumnIndexOrThrow("started_at_wall_ms")),
                cursor.getLong(cursor.getColumnIndexOrThrow("ends_at_wall_ms")),
                cursor.getLong(cursor.getColumnIndexOrThrow("duration_ms")),
                cursor.getLong(cursor.getColumnIndexOrThrow("started_elapsed_ms")),
                cursor.getLong(cursor.getColumnIndexOrThrow("boot_count")),
                cursor.getInt(cursor.getColumnIndexOrThrow("alarm_generation")),
                cursor.getInt(cursor.getColumnIndexOrThrow("scheduled_generation")),
                SchedulingMode.valueOf(
                        cursor.getString(cursor.getColumnIndexOrThrow("scheduling_mode"))),
                SessionStatus.valueOf(cursor.getString(cursor.getColumnIndexOrThrow("status"))),
                cursor.getString(cursor.getColumnIndexOrThrow("result_json")),
                cursor.getString(cursor.getColumnIndexOrThrow("last_error")),
                cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                cursor.getLong(cursor.getColumnIndexOrThrow("updated_at")));
    }

    private static ContentValues writeToValues(SessionWrite write) {
        ContentValues values = new ContentValues();
        values.put("session_id", write.sessionId);
        values.put("operation", write.operation.name());
        values.put("operation_id", write.operationId);
        values.put("setting_id", write.settingId.stableId());
        values.put("retry_of_operation_id", write.retryOfOperationId);
        values.put("expected_json", encodeValue(write.expected));
        values.put("intended_json", encodeValue(write.intended));
        values.put("phase", write.phase.name());
        values.put("observed_json", encodeValue(write.observed));
        values.put("updated_at", write.updatedAt);
        return values;
    }

    private static SessionWrite readWrite(Cursor cursor) {
        SettingId settingId = SettingId.fromStableId(
                cursor.getString(cursor.getColumnIndexOrThrow("setting_id")));
        if (settingId == null) {
            throw new IllegalArgumentException("Unknown setting in journal row");
        }
        SettingValue expected =
                decodeValue(cursor.getString(cursor.getColumnIndexOrThrow("expected_json")));
        SettingValue intended =
                decodeValue(cursor.getString(cursor.getColumnIndexOrThrow("intended_json")));
        SettingValue observed =
                decodeValue(cursor.getString(cursor.getColumnIndexOrThrow("observed_json")));
        // Structural validation: every present value must be typed for this setting.
        // SQL NULL stays legitimate for expected/observed (unknown), never for intended.
        if (intended == null || intended.kind() != settingId.type()) {
            throw new IllegalArgumentException(
                    "Journal intended value missing or wrong kind for " + settingId);
        }
        if (expected != null && expected.kind() != settingId.type()) {
            throw new IllegalArgumentException(
                    "Journal expected value wrong kind for " + settingId);
        }
        if (observed != null && observed.kind() != settingId.type()) {
            throw new IllegalArgumentException(
                    "Journal observed value wrong kind for " + settingId);
        }
        return new SessionWrite(
                cursor.getString(cursor.getColumnIndexOrThrow("session_id")),
                WriteOperation.valueOf(
                        cursor.getString(cursor.getColumnIndexOrThrow("operation"))),
                cursor.getString(cursor.getColumnIndexOrThrow("operation_id")),
                settingId,
                cursor.getString(cursor.getColumnIndexOrThrow("retry_of_operation_id")),
                expected,
                intended,
                WritePhase.valueOf(cursor.getString(cursor.getColumnIndexOrThrow("phase"))),
                observed,
                cursor.getLong(cursor.getColumnIndexOrThrow("updated_at")));
    }

    private static SessionWriteReconciliation readReconciliation(Cursor cursor) {
        SettingId settingId = SettingId.fromStableId(
                cursor.getString(cursor.getColumnIndexOrThrow("setting_id")));
        if (settingId == null) {
            throw new IllegalArgumentException("Unknown setting in reconciliation row");
        }
        return new SessionWriteReconciliation(
                cursor.getString(cursor.getColumnIndexOrThrow("session_id")),
                WriteOperation.valueOf(
                        cursor.getString(cursor.getColumnIndexOrThrow("operation"))),
                cursor.getString(cursor.getColumnIndexOrThrow("operation_id")),
                settingId,
                ReconciliationClass.valueOf(
                        cursor.getString(cursor.getColumnIndexOrThrow("classification"))),
                cursor.getString(cursor.getColumnIndexOrThrow("retry_operation_id")),
                decodeValue(cursor.getString(cursor.getColumnIndexOrThrow("observed_json"))),
                cursor.getLong(cursor.getColumnIndexOrThrow("recorded_at_ms")));
    }

    private static SessionWriteResolution readResolution(Cursor cursor) {
        String refOperation = cursor.getString(cursor.getColumnIndexOrThrow("ref_operation"));
        String settingIdText = cursor.getString(cursor.getColumnIndexOrThrow("setting_id"));
        SettingId settingId = settingIdText == null ? null : SettingId.fromStableId(settingIdText);
        if (settingIdText != null && settingId == null) {
            throw new IllegalArgumentException("Unknown setting in resolution row");
        }
        return new SessionWriteResolution(
                cursor.getString(cursor.getColumnIndexOrThrow("session_id")),
                refOperation == null ? null : WriteOperation.valueOf(refOperation),
                cursor.getString(cursor.getColumnIndexOrThrow("ref_operation_id")),
                settingId,
                SessionWriteResolution.Resolution.valueOf(
                        cursor.getString(cursor.getColumnIndexOrThrow("resolution"))),
                SessionWriteResolution.Outcome.valueOf(
                        cursor.getString(cursor.getColumnIndexOrThrow("outcome"))),
                decodeValue(cursor.getString(cursor.getColumnIndexOrThrow("observed_json"))),
                cursor.getLong(cursor.getColumnIndexOrThrow("resolved_at_ms")));
    }

    /** Encodes one typed value as {@code {"kind":…,"value":…}}; null encodes unknown. */
    static String encodeValue(SettingValue value) {
        if (value == null) {
            return null;
        }
        JSONObject json = new JSONObject();
        try {
            json.put("kind", value.kind().name());
            if (value.kind() == SettingValue.Kind.BOOLEAN) {
                json.put("value", value.asBoolean());
            } else {
                json.put("value", (double) value.asFloat());
            }
        } catch (JSONException e) {
            throw new IllegalStateException("Could not encode journal value", e);
        }
        return json.toString();
    }

    /** Inverse of {@link #encodeValue}; malformed payloads throw IllegalArgumentException. */
    static SettingValue decodeValue(String encoded) {
        if (encoded == null) {
            return null;
        }
        final JSONObject json;
        try {
            json = new JSONObject(encoded);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Malformed journal value", e);
        }
        String kind = json.optString("kind", "");
        if (SettingValue.Kind.BOOLEAN.name().equals(kind)) {
            Object raw = json.opt("value");
            if (!(raw instanceof Boolean)) {
                throw new IllegalArgumentException("Boolean journal value has wrong type");
            }
            return SettingValue.ofBoolean((Boolean) raw);
        }
        if (SettingValue.Kind.FLOAT.name().equals(kind)) {
            Object raw = json.opt("value");
            if (!(raw instanceof Number)) {
                throw new IllegalArgumentException("Float journal value has wrong type");
            }
            return SettingValue.ofFloat(((Number) raw).floatValue());
        }
        throw new IllegalArgumentException("Unknown journal value kind: " + kind);
    }
}

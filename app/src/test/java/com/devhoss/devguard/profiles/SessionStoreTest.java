package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.ContentValues;
import android.content.Context;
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

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.EnumSet;
import java.util.List;

/**
 * Storage-layer pins for timed sessions (schema v3): CRUD round-trip, conditional
 * transitions, transactional single-active enforcement, journal/reconciliation/
 * resolution persistence, retry lineage, obligation semantics, and the v2→v3
 * migration. Controller behaviour (when entries are written) is PR #8's scope; here
 * the store is exercised directly against real SQLite via Robolectric shadows.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SessionStoreTest {

    private Context context;
    private SessionStore store;

    private static EnvironmentConfig requestedConfig() {
        return EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
    }

    private static EnvironmentConfig recoveryConfig() {
        return EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.75f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
    }

    private static Session sampleSession(String profileName) {
        return Session.prepareNew(
                "profile-1",
                profileName,
                requestedConfig(),
                recoveryConfig(),
                1_700_000_000_000L,
                1_700_000_000_000L + 45L * 60_000L,
                45L * 60_000L,
                123_456L,
                7L,
                SchedulingMode.EXACT);
    }

    private static SessionWrite intent(
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId,
            String retryOf,
            SettingValue expected,
            SettingValue intended) {
        return SessionWrite.intent(
                sessionId, operation, operationId, settingId, retryOf,
                expected, intended, 1_700_000_100_000L);
    }

    /** Creates a PREPARING session then transitions it, mirroring lifecycle order. */
    private Session createInStatus(SessionStatus status) {
        Session created = store.createSession(sampleSession("Temp"));
        if (status != SessionStatus.PREPARING) {
            assertTrue(store.transitionStatus(
                    created.id, EnumSet.of(SessionStatus.PREPARING), status, 1L));
        }
        return store.getSession(created.id);
    }

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
        store = new SessionStore(context);
    }

    @After
    public void tearDown() {
        store.close();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
    }

    @Test
    public void createAndReadRoundTrip() {
        Session created = store.createSession(sampleSession("Temp"));
        Session read = store.getSession(created.id);
        assertEquals(created, read);
        assertEquals(1, store.listSessions().size());
    }

    @Test
    public void secondSessionBlockedWhileFirstIsNonTerminal() {
        Session first = createInStatus(SessionStatus.ACTIVE);
        SessionConflictException thrown = assertThrows(SessionConflictException.class,
                () -> store.createSession(sampleSession("Second")));
        assertEquals(first.id, thrown.blockingSessionId());
        assertTrue(store.hasUnresolvedObligation());

        boolean moved = store.transitionStatus(
                first.id,
                EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.COMPLETED,
                1_700_000_200_000L);
        assertTrue(moved);
        assertFalse(store.hasUnresolvedObligation());
        store.createSession(sampleSession("Second"));
        assertEquals(2, store.listSessions().size());
    }

    @Test
    public void conditionalTransitionOnlyAppliesFromExpectedStatuses() {
        Session created = store.createSession(sampleSession("Temp"));
        boolean wrong = store.transitionStatus(
                created.id,
                EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.COMPLETED,
                1_700_000_200_000L);
        assertFalse(wrong);
        assertEquals(SessionStatus.PREPARING, store.getSession(created.id).status);

        boolean right = store.transitionStatus(
                created.id,
                EnumSet.of(SessionStatus.PREPARING, SessionStatus.APPLYING),
                SessionStatus.ACTIVE,
                1_700_000_200_000L);
        assertTrue(right);
        assertEquals(SessionStatus.ACTIVE, store.getSession(created.id).status);
    }

    @Test
    public void conditionalExtendOnlyFromActiveWithMatchingDeadline() {
        Session created = createInStatus(SessionStatus.ACTIVE);
        long ends = created.endsAtWallMs;

        assertFalse(store.extendDeadline(created.id, ends + 1, ends + 60_000L, 1, 2L));
        assertEquals(ends, store.getSession(created.id).endsAtWallMs);

        assertTrue(store.extendDeadline(created.id, ends, ends + 60_000L, 1, 2L));
        Session extended = store.getSession(created.id);
        assertEquals(ends + 60_000L, extended.endsAtWallMs);
        assertEquals(1, extended.alarmGeneration);
    }

    @Test
    public void confirmSchedulingIsGenerationGuarded() {
        Session created = store.createSession(sampleSession("Temp"));
        assertFalse(store.confirmScheduling(created.id, 9, SchedulingMode.EXACT, 5L));
        assertEquals(-1, store.getSession(created.id).scheduledGeneration);

        assertTrue(store.confirmScheduling(created.id, 0, SchedulingMode.EXACT, 5L));
        Session confirmed = store.getSession(created.id);
        assertEquals(0, confirmed.scheduledGeneration);
        assertEquals(SchedulingMode.EXACT, confirmed.schedulingMode);
    }

    @Test
    public void journalAppendAndTerminalPhaseAdvance() {
        Session created = store.createSession(sampleSession("Temp"));
        store.appendWrite(intent(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(0.75f), SettingValue.ofFloat(0.5f)));

        boolean advanced = store.advanceWritePhase(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                WritePhase.DONE, SettingValue.ofFloat(0.5f), 2_000L);
        assertTrue(advanced);

        // Provenance is immutable: a second advance on the same attempt is refused.
        boolean again = store.advanceWritePhase(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                WritePhase.FAILED_UNVERIFIED, SettingValue.ofFloat(0.7f), 3_000L);
        assertFalse(again);

        List<SessionWrite> writes = store.listWrites(created.id);
        assertEquals(1, writes.size());
        assertEquals(WritePhase.DONE, writes.get(0).phase);
        assertEquals(SettingValue.ofFloat(0.5f), writes.get(0).observed);
        assertEquals(SettingValue.ofFloat(0.75f), writes.get(0).expected);
    }

    @Test
    public void duplicateJournalKeyIsRejected() {
        Session created = store.createSession(sampleSession("Temp"));
        SessionWrite write = intent(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.USB_DEBUGGING, null,
                SettingValue.ofBoolean(true), SettingValue.ofBoolean(false));
        store.appendWrite(write);
        assertThrows(IllegalStateException.class, () -> store.appendWrite(write));
    }

    @Test
    public void retryChainOrphansResolveWithoutMutatingOriginals() {
        Session created = createInStatus(SessionStatus.FAILED);
        String orphanSetting = SettingId.WINDOW_ANIMATION_SCALE.stableId();

        store.appendWrite(intent(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(0.75f)));
        // FAILED status alone does not clear the obligation: the orphan INTENT blocks.
        assertTrue(store.hasUnresolvedObligation());

        store.appendWrite(intent(
                created.id, WriteOperation.RESTORE, "op-2",
                SettingId.WINDOW_ANIMATION_SCALE, "op-1",
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(0.75f)));
        store.appendWrite(intent(
                created.id, WriteOperation.RESTORE, "op-3",
                SettingId.WINDOW_ANIMATION_SCALE, "op-2",
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(0.75f)));
        assertTrue(store.advanceWritePhase(
                created.id, WriteOperation.RESTORE, "op-3",
                SettingId.WINDOW_ANIMATION_SCALE,
                WritePhase.DONE, SettingValue.ofFloat(0.75f), 1_700_000_300_001L));
        assertTrue(store.hasUnresolvedObligation());

        // Successful retry resolves the whole chain via append-only reconciliations.
        store.appendReconciliation(new SessionWriteReconciliation(
                created.id, WriteOperation.RESTORE, "op-2",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.RESOLVED_BY_RETRY, "op-3",
                SettingValue.ofFloat(0.75f), 1_700_000_400_000L));
        store.appendReconciliation(new SessionWriteReconciliation(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.RESOLVED_BY_RETRY, "op-3",
                SettingValue.ofFloat(0.75f), 1_700_000_400_001L));
        assertFalse(store.hasUnresolvedObligation());

        // Originals are untouched provenance: both orphans still read INTENT.
        List<SessionWrite> writes = store.listWrites(created.id);
        assertEquals(3, writes.size());
        assertEquals(WritePhase.INTENT, writes.get(0).phase);
        assertEquals(WritePhase.INTENT, writes.get(1).phase);
        assertEquals(WritePhase.DONE, writes.get(2).phase);
        assertEquals("op-2", writes.get(2).retryOfOperationId);
        assertEquals(orphanSetting, SettingId.WINDOW_ANIMATION_SCALE.stableId());
    }

    @Test
    public void failedUnverifiedBlocksUntilExplicitResolution() {
        Session created = createInStatus(SessionStatus.FAILED);
        store.appendWrite(intent(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(1.0f), SettingValue.ofFloat(0.5f)));
        assertTrue(store.advanceWritePhase(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                WritePhase.FAILED_UNVERIFIED, SettingValue.ofFloat(0.7f), 11L));
        assertTrue(store.hasUnresolvedObligation());

        store.appendResolution(new SessionWriteResolution(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                SessionWriteResolution.Resolution.ACCEPT_CURRENT,
                SessionWriteResolution.Outcome.ACCEPTED,
                SettingValue.ofFloat(0.7f), 12L));
        assertFalse(store.hasUnresolvedObligation());

        // Journal evidence itself is unchanged by the resolution.
        assertEquals(WritePhase.FAILED_UNVERIFIED, store.listWrites(created.id).get(0).phase);
    }

    @Test
    public void satisfiedByObservationClearsOrphan() {
        Session created = createInStatus(SessionStatus.FAILED);
        store.appendWrite(intent(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.USB_DEBUGGING, null,
                SettingValue.ofBoolean(true), SettingValue.ofBoolean(false)));
        assertTrue(store.hasUnresolvedObligation());

        store.appendReconciliation(new SessionWriteReconciliation(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.USB_DEBUGGING,
                ReconciliationClass.SATISFIED_BY_OBSERVATION, null,
                SettingValue.ofBoolean(false), 99L));
        assertFalse(store.hasUnresolvedObligation());
        assertEquals(WritePhase.INTENT, store.listWrites(created.id).get(0).phase);
    }

    @Test
    public void clearRecoveryPayloadKeepsRequestedAndJournals() {
        Session created = createInStatus(SessionStatus.COMPLETED);
        // Rebuild through the store's own update path for applied_json.
        assertTrue(store.updateAppliedConfig(created.id, requestedConfig(), 6L));

        assertTrue(store.clearRecoveryPayload(created.id, 7L));
        Session cleared = store.getSession(created.id);
        assertNotNull(cleared);
        assertNull(cleared.recovery);
        assertNull(cleared.applied);
        assertEquals(created.requested, cleared.requested);
    }

    @Test
    public void malformedSessionRowIsHiddenButBlocks() {
        store.listSessions(); // Force schema creation before the raw insert below.
        SQLiteDatabase db = context.openOrCreateDatabase(
                ProfileStore.DATABASE_NAME, Context.MODE_PRIVATE, null);
        ContentValues values = new ContentValues();
        values.put("id", "broken-session");
        values.put("profile_name", "Broken");
        values.put("requested_json", "not json at all");
        values.put("started_at_wall_ms", 1L);
        values.put("ends_at_wall_ms", 2L);
        values.put("duration_ms", 1_000L);
        values.put("started_elapsed_ms", 3L);
        values.put("boot_count", 1L);
        values.put("alarm_generation", 0);
        values.put("scheduled_generation", -1);
        values.put("scheduling_mode", "EXACT");
        values.put("status", "ACTIVE");
        values.put("created_at", 4L);
        values.put("updated_at", 4L);
        db.insertOrThrow("sessions", null, values);
        db.close();

        assertNull(store.getSession("broken-session"));
        assertTrue(store.listSessions().isEmpty());
        assertTrue(store.findMalformedSessionIds().contains("broken-session"));
        assertTrue(store.hasUnresolvedObligation());
        assertEquals("broken-session", store.findBlockingSessionId());
    }

    @Test
    public void latestReconciliationDeterminesResolution() {
        Session created = createInStatus(SessionStatus.FAILED);
        store.appendWrite(intent(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(0.75f)));
        assertTrue(store.hasUnresolvedObligation());

        store.appendReconciliation(new SessionWriteReconciliation(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.SATISFIED_BY_OBSERVATION, null,
                SettingValue.ofFloat(0.75f), 100L));
        assertFalse(store.hasUnresolvedObligation());

        // A later CONFLICT observation supersedes the earlier satisfaction.
        store.appendReconciliation(new SessionWriteReconciliation(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.CONFLICT, null,
                SettingValue.ofFloat(0.9f), 200L));
        assertTrue(store.hasUnresolvedObligation());

        store.appendReconciliation(new SessionWriteReconciliation(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.SATISFIED_BY_OBSERVATION, null,
                SettingValue.ofFloat(0.75f), 300L));
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void latestResolutionDeterminesResolution() {
        Session created = createInStatus(SessionStatus.FAILED);
        store.appendWrite(intent(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(1.0f), SettingValue.ofFloat(0.5f)));
        assertTrue(store.advanceWritePhase(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                WritePhase.FAILED_UNVERIFIED, SettingValue.ofFloat(0.7f), 11L));
        assertTrue(store.hasUnresolvedObligation());

        store.appendResolution(new SessionWriteResolution(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                SessionWriteResolution.Resolution.ACCEPT_CURRENT,
                SessionWriteResolution.Outcome.ACCEPTED,
                SettingValue.ofFloat(0.7f), 100L));
        assertFalse(store.hasUnresolvedObligation());

        // A later failed restore-original attempt reopens the obligation.
        store.appendResolution(new SessionWriteResolution(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                SessionWriteResolution.Resolution.RESTORE_ORIGINAL,
                SessionWriteResolution.Outcome.FAILED_UNVERIFIED,
                SettingValue.ofFloat(0.7f), 200L));
        assertTrue(store.hasUnresolvedObligation());

        store.appendResolution(new SessionWriteResolution(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                SessionWriteResolution.Resolution.RESTORE_ORIGINAL,
                SessionWriteResolution.Outcome.DONE,
                SettingValue.ofFloat(1.0f), 300L));
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void clearRecoveryPayloadRefusesUnresolvedStates() {
        SessionStatus[] refused = {
            SessionStatus.PREPARING,
            SessionStatus.ACTIVE,
            SessionStatus.RESTORE_FAILED,
            SessionStatus.COMPLETED_WITH_CONFLICTS
        };
        for (SessionStatus status : refused) {
            Session created = createInStatus(status);
            assertFalse("clear must refuse " + status,
                    store.clearRecoveryPayload(created.id, 10L));
            assertNotNull(store.getSession(created.id).recovery);
            assertTrue(store.transitionStatus(
                    created.id, EnumSet.of(status), SessionStatus.DISCARDED, 11L));
            // A proper discard carries its audit event; without it the row would
            // legitimately block the next iteration's createSession.
            store.appendResolution(new SessionWriteResolution(
                    created.id, null, null, null,
                    SessionWriteResolution.Resolution.DISCARD_SESSION,
                    SessionWriteResolution.Outcome.ACCEPTED, null, 11L));
        }

        // Even COMPLETED refuses while a journal orphan remains unresolved.
        Session done = createInStatus(SessionStatus.COMPLETED);
        store.appendWrite(intent(
                done.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(0.75f)));
        assertFalse(store.clearRecoveryPayload(done.id, 12L));
        assertNotNull(store.getSession(done.id).recovery);

        store.appendReconciliation(new SessionWriteReconciliation(
                done.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.SATISFIED_BY_OBSERVATION, null,
                SettingValue.ofFloat(0.75f), 13L));
        assertTrue(store.clearRecoveryPayload(done.id, 14L));
        assertNull(store.getSession(done.id).recovery);
    }

    @Test
    public void createSessionRejectsInvariantViolations() {
        assertThrows(IllegalArgumentException.class, () -> store.createSession(
                sampleSession("Temp").withStatus(SessionStatus.ACTIVE, 1L)));
        assertThrows(IllegalArgumentException.class, () -> store.createSession(
                Session.prepareNew(
                        "profile-1", "Temp", requestedConfig(), null,
                        1_700_000_000_000L, 1_700_000_100_000L, 100_000L, 1L, 7L,
                        SchedulingMode.EXACT)));

        EnvironmentConfig unknownWindow = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .markUnknown(SettingId.WINDOW_ANIMATION_SCALE)
                .markUnknown(SettingId.TRANSITION_ANIMATION_SCALE)
                .markUnknown(SettingId.ANIMATOR_DURATION_SCALE)
                .build();
        assertThrows(IllegalArgumentException.class, () -> store.createSession(
                Session.prepareNew(
                        "profile-1", "Temp", requestedConfig(), unknownWindow,
                        1_700_000_000_000L, 1_700_000_100_000L, 100_000L, 1L, 7L,
                        SchedulingMode.EXACT)));

        // A profile-kind config passed as recovery is also rejected.
        assertThrows(IllegalArgumentException.class, () -> store.createSession(
                Session.prepareNew(
                        "profile-1", "Temp", requestedConfig(), requestedConfig(),
                        1_700_000_000_000L, 1_700_000_100_000L, 100_000L, 1L, 7L,
                        SchedulingMode.EXACT)));

        assertTrue(store.listSessions().isEmpty());
    }

    @Test
    public void appendWriteRejectsTerminalPhase() {
        Session created = store.createSession(sampleSession("Temp"));
        SessionWrite terminal = intent(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(1.0f), SettingValue.ofFloat(0.5f))
                .withPhase(WritePhase.DONE, SettingValue.ofFloat(0.5f), 5L);
        assertThrows(IllegalArgumentException.class, () -> store.appendWrite(terminal));
        assertTrue(store.listWrites(created.id).isEmpty());
    }

    @Test
    public void unknownJournalPhaseBlocksAsObligation() {
        Session created = createInStatus(SessionStatus.FAILED);
        SQLiteDatabase db = context.openOrCreateDatabase(
                ProfileStore.DATABASE_NAME, Context.MODE_PRIVATE, null);
        ContentValues values = new ContentValues();
        values.put("session_id", created.id);
        values.put("operation", "APPLY");
        values.put("operation_id", "op-garbage");
        values.put("setting_id", SettingId.WINDOW_ANIMATION_SCALE.stableId());
        values.put("intended_json", "{\"kind\":\"FLOAT\",\"value\":0.5}");
        values.put("phase", "GARBAGE_PHASE");
        values.put("updated_at", 1L);
        db.insertOrThrow("session_writes", null, values);
        db.close();

        // Undecodable row is hidden from listWrites but must fail closed as obligation.
        assertTrue(store.listWrites(created.id).isEmpty());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
    }

    @Test
    public void monotonicEventOrderBeatsWallClock() {
        Session created = createInStatus(SessionStatus.FAILED);
        store.appendWrite(intent(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(0.75f)));

        // Persisted FIRST but carrying the LATER wall-clock timestamp.
        store.appendResolution(new SessionWriteResolution(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                SessionWriteResolution.Resolution.ACCEPT_CURRENT,
                SessionWriteResolution.Outcome.ACCEPTED,
                SettingValue.ofFloat(0.75f), 300L));
        assertFalse(store.hasUnresolvedObligation());

        // Persisted SECOND with an EARLIER wall-clock time: persistence order wins,
        // so this later conflict reopens the obligation despite its older timestamp.
        store.appendReconciliation(new SessionWriteReconciliation(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.CONFLICT, null,
                SettingValue.ofFloat(0.9f), 100L));
        assertTrue(store.hasUnresolvedObligation());

        store.appendResolution(new SessionWriteResolution(
                created.id, WriteOperation.RESTORE, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                SessionWriteResolution.Resolution.ACCEPT_CURRENT,
                SessionWriteResolution.Outcome.ACCEPTED,
                SettingValue.ofFloat(0.9f), 50L));
        assertFalse(store.hasUnresolvedObligation());
    }

    @Test
    public void doneEntryWithLaterConflictBlocksAndClears() {
        Session created = createInStatus(SessionStatus.COMPLETED);
        store.appendWrite(intent(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(1.0f), SettingValue.ofFloat(0.5f)));
        assertTrue(store.advanceWritePhase(
                created.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                WritePhase.DONE, SettingValue.ofFloat(0.5f), 10L));
        assertFalse(store.hasUnresolvedObligation());
        assertTrue(store.clearRecoveryPayload(created.id, 11L));
        // Restore the payload-visible state for the conflict assertions below by
        // verifying the cleared session still blocks nothing, then use a fresh session.
        Session conflicted = createInStatus(SessionStatus.COMPLETED);
        store.appendWrite(intent(
                conflicted.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(1.0f), SettingValue.ofFloat(0.5f)));
        assertTrue(store.advanceWritePhase(
                conflicted.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                WritePhase.DONE, SettingValue.ofFloat(0.5f), 20L));
        assertFalse(store.hasUnresolvedObligation());

        store.appendReconciliation(new SessionWriteReconciliation(
                conflicted.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                ReconciliationClass.CONFLICT, null,
                SettingValue.ofFloat(0.9f), 100L));
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(conflicted.id, store.findBlockingSessionId());
        assertThrows(SessionConflictException.class,
                () -> store.createSession(sampleSession("Blocked")));
        assertFalse(store.clearRecoveryPayload(conflicted.id, 101L));
        assertNotNull(store.getSession(conflicted.id).recovery);

        store.appendResolution(new SessionWriteResolution(
                conflicted.id, WriteOperation.APPLY, "op-1",
                SettingId.WINDOW_ANIMATION_SCALE,
                SessionWriteResolution.Resolution.ACCEPT_CURRENT,
                SessionWriteResolution.Outcome.ACCEPTED,
                SettingValue.ofFloat(0.9f), 200L));
        assertFalse(store.hasUnresolvedObligation());
        assertTrue(store.clearRecoveryPayload(conflicted.id, 201L));
    }

    @Test
    public void doneRowWithInvalidOperationBlocks() {
        Session created = createInStatus(SessionStatus.FAILED);
        insertRawWrite(created.id, "BOGUS_OP", "op-x",
                SettingId.WINDOW_ANIMATION_SCALE.stableId(),
                "{\"kind\":\"FLOAT\",\"value\":0.5}", "DONE");
        assertTrue(store.listWrites(created.id).isEmpty());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
    }

    @Test
    public void doneRowWithUnknownSettingBlocks() {
        Session created = createInStatus(SessionStatus.FAILED);
        insertRawWrite(created.id, "APPLY", "op-x",
                "NOPE_SETTING",
                "{\"kind\":\"FLOAT\",\"value\":0.5}", "DONE");
        assertTrue(store.listWrites(created.id).isEmpty());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
    }

    @Test
    public void doneRowWithMalformedValueBlocks() {
        Session created = createInStatus(SessionStatus.FAILED);
        insertRawWrite(created.id, "APPLY", "op-x",
                SettingId.WINDOW_ANIMATION_SCALE.stableId(),
                "not json at all", "DONE");
        assertTrue(store.listWrites(created.id).isEmpty());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
    }

    private void insertRawWrite(
            String sessionId, String operation, String operationId,
            String settingId, String intendedJson, String phase) {
        SQLiteDatabase db = context.openOrCreateDatabase(
                ProfileStore.DATABASE_NAME, Context.MODE_PRIVATE, null);
        ContentValues values = new ContentValues();
        values.put("session_id", sessionId);
        values.put("operation", operation);
        values.put("operation_id", operationId);
        values.put("setting_id", settingId);
        values.put("intended_json", intendedJson);
        values.put("phase", phase);
        values.put("updated_at", 1L);
        db.insertOrThrow("session_writes", null, values);
        db.close();
    }

    @Test
    public void doneRowWithMalformedExpectedBlocks() {
        Session created = createInStatus(SessionStatus.COMPLETED);
        // Legitimate nulls first: expected/observed SQL NULL is valid unknown.
        store.appendWrite(intent(
                created.id, WriteOperation.APPLY, "op-valid",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                null, SettingValue.ofFloat(0.5f)));
        assertTrue(store.advanceWritePhase(
                created.id, WriteOperation.APPLY, "op-valid",
                SettingId.WINDOW_ANIMATION_SCALE,
                WritePhase.DONE, null, 5L));
        assertEquals(1, store.listWrites(created.id).size());
        assertFalse(store.hasUnresolvedObligation());

        insertRawWriteFull(created.id, "APPLY", "op-x",
                SettingId.WINDOW_ANIMATION_SCALE.stableId(),
                "not json at all",
                "{\"kind\":\"FLOAT\",\"value\":0.5}", null, "DONE");
        assertEquals(1, store.listWrites(created.id).size());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
        assertFalse(store.clearRecoveryPayload(created.id, 6L));
        assertNotNull(store.getSession(created.id).recovery);
    }

    @Test
    public void doneRowWithMalformedObservedBlocks() {
        Session created = createInStatus(SessionStatus.COMPLETED);
        insertRawWriteFull(created.id, "APPLY", "op-x",
                SettingId.WINDOW_ANIMATION_SCALE.stableId(),
                "{\"kind\":\"FLOAT\",\"value\":1.0}",
                "{\"kind\":\"FLOAT\",\"value\":0.5}",
                "not json at all", "DONE");
        assertTrue(store.listWrites(created.id).isEmpty());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
        assertFalse(store.clearRecoveryPayload(created.id, 6L));
        assertNotNull(store.getSession(created.id).recovery);
    }

    @Test
    public void doneRowWithWrongKindIntendedBlocks() {
        Session created = createInStatus(SessionStatus.COMPLETED);
        insertRawWriteFull(created.id, "APPLY", "op-x",
                SettingId.WINDOW_ANIMATION_SCALE.stableId(),
                null,
                "{\"kind\":\"BOOLEAN\",\"value\":true}", null, "DONE");
        assertTrue(store.listWrites(created.id).isEmpty());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
        assertFalse(store.clearRecoveryPayload(created.id, 6L));
        assertNotNull(store.getSession(created.id).recovery);
    }

    @Test
    public void doneRowWithWrongKindExpectedAndObservedBlocks() {
        Session created = createInStatus(SessionStatus.COMPLETED);
        insertRawWriteFull(created.id, "APPLY", "op-x",
                SettingId.WINDOW_ANIMATION_SCALE.stableId(),
                "{\"kind\":\"BOOLEAN\",\"value\":true}",
                "{\"kind\":\"FLOAT\",\"value\":0.5}",
                "{\"kind\":\"BOOLEAN\",\"value\":false}", "DONE");
        assertTrue(store.listWrites(created.id).isEmpty());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
        assertFalse(store.clearRecoveryPayload(created.id, 6L));
        assertNotNull(store.getSession(created.id).recovery);
    }

    @Test
    public void doneRowWithWrongKindObservedBlocks() {
        Session created = createInStatus(SessionStatus.COMPLETED);
        // Expected and intended are valid FLOAT values; only observed is wrong-kind,
        // so this exercises the observed-kind check independently of the expected one.
        insertRawWriteFull(created.id, "APPLY", "op-x",
                SettingId.WINDOW_ANIMATION_SCALE.stableId(),
                "{\"kind\":\"FLOAT\",\"value\":1.0}",
                "{\"kind\":\"FLOAT\",\"value\":0.5}",
                "{\"kind\":\"BOOLEAN\",\"value\":false}", "DONE");
        assertTrue(store.listWrites(created.id).isEmpty());
        assertTrue(store.hasUnresolvedObligation());
        assertEquals(created.id, store.findBlockingSessionId());
        assertFalse(store.clearRecoveryPayload(created.id, 6L));
        assertNotNull(store.getSession(created.id).recovery);
    }

    private void insertRawWriteFull(
            String sessionId, String operation, String operationId,
            String settingId, String expectedJson, String intendedJson,
            String observedJson, String phase) {
        SQLiteDatabase db = context.openOrCreateDatabase(
                ProfileStore.DATABASE_NAME, Context.MODE_PRIVATE, null);
        ContentValues values = new ContentValues();
        values.put("session_id", sessionId);
        values.put("operation", operation);
        values.put("operation_id", operationId);
        values.put("setting_id", settingId);
        values.put("expected_json", expectedJson);
        values.put("intended_json", intendedJson);
        values.put("phase", phase);
        values.put("observed_json", observedJson);
        values.put("updated_at", 1L);
        db.insertOrThrow("session_writes", null, values);
        db.close();
    }

    @Test
    public void migrationFromSchema2PreservesProfilesAndSeededFlag() {
        String profileConfig = requestedConfig().toJson().toString();
        store.close();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);

        SQLiteDatabase db = context.openOrCreateDatabase(
                ProfileStore.DATABASE_NAME, Context.MODE_PRIVATE, null);
        db.execSQL("CREATE TABLE profiles (id TEXT PRIMARY KEY, name TEXT NOT NULL, "
                + "description TEXT NOT NULL DEFAULT '', config_json TEXT NOT NULL, "
                + "schema_version INTEGER NOT NULL, created_at INTEGER NOT NULL, "
                + "updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE UNIQUE INDEX profiles_name_lower "
                + "ON profiles(name COLLATE NOCASE)");
        db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
        db.execSQL("INSERT INTO metadata VALUES ('starter_templates_seeded', '1')");
        ContentValues values = new ContentValues();
        values.put("id", "legacy-profile");
        values.put("name", "Legacy");
        values.put("description", "");
        values.put("config_json", profileConfig);
        values.put("schema_version", 1);
        values.put("created_at", 1L);
        values.put("updated_at", 1L);
        db.insertOrThrow("profiles", null, values);
        db.setVersion(2);
        db.close();

        ProfileStore profiles = new ProfileStore(context);
        assertNotNull(profiles.getProfile("legacy-profile"));
        assertEquals(1, profiles.listProfiles().size());
        profiles.close();

        store = new SessionStore(context);
        Session created = store.createSession(sampleSession("PostMigration"));
        assertNotNull(store.getSession(created.id));
    }
}

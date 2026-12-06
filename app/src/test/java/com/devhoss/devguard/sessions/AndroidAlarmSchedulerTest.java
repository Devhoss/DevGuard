package com.devhoss.devguard.sessions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import com.devhoss.devguard.environment.EnvironmentConfig;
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
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowPendingIntent;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.robolectric.Shadows.shadowOf;

/**
 * Robolectric evidence for the production AlarmManager scheduler: pair installation,
 * fallback results, elapsed/wall trigger maths, generation-specific cancellation.
 * Alarm *delivery* semantics are exercised in SessionReceiverTest; OEM behaviour
 * remains PR #10 hardware scope.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class AndroidAlarmSchedulerTest {

    private static final long WALL_START = 1_700_000_000_000L;
    private static final long DURATION_MS = 45L * 60_000L;

    private Context context;
    private SessionStore store;
    private AlarmManager alarmManager;
    private ShadowAlarmManager shadowAlarmManager;
    private AtomicLong elapsed;
    private AtomicLong bootCount;
    private long wallNow;
    private AndroidAlarmScheduler scheduler;

    private static EnvironmentConfig requestedConfig() {
        return EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
    }

    private static EnvironmentConfig recoveryConfig() {
        return EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
    }

    private Session session(int generation, SchedulingMode mode, long startedElapsed) {
        return new Session(
                "session-1", "profile-1", "Temp", requestedConfig(), recoveryConfig(), null,
                WALL_START, WALL_START + DURATION_MS, DURATION_MS,
                startedElapsed, 7L, generation, -1, mode,
                SessionStatus.PREPARING, null, null, WALL_START, WALL_START);
    }

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.deleteDatabase("devguard.db");
        store = new SessionStore(context);
        elapsed = new AtomicLong(100_000L);
        bootCount = new AtomicLong(7L);
        wallNow = WALL_START;
        Clock clock = Clock.fixed(Instant.ofEpochMilli(wallNow), ZoneOffset.UTC);
        scheduler = new AndroidAlarmScheduler(
                context, store, clock, elapsed::get, bootCount::get);
        alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        shadowAlarmManager = shadowOf(alarmManager);
        shadowAlarmManager.setCanScheduleExactAlarms(true);
    }

    @After
    public void tearDown() {
        store.close();
        context.deleteDatabase("devguard.db");
    }

    private List<ShadowAlarmManager.ScheduledAlarm> alarmsFor(String sessionId) {
        List<ShadowAlarmManager.ScheduledAlarm> result = new java.util.ArrayList<>();
        for (ShadowAlarmManager.ScheduledAlarm alarm : shadowAlarmManager.getScheduledAlarms()) {
            PendingIntent operation = alarm.operation;
            ShadowPendingIntent shadow = shadowOf(operation);
            if (shadow == null || shadow.getSavedIntent() == null) {
                continue;
            }
            String data = shadow.getSavedIntent().getDataString();
            if (data != null && data.contains(sessionId)) {
                result.add(alarm);
            }
        }
        return result;
    }

    private static final class FakeAlarmOps implements AndroidAlarmScheduler.AlarmOps {
        final java.util.Set<String> installedData = new java.util.LinkedHashSet<>();
        boolean failInexact;
        boolean failExactSecurity;
        boolean canScheduleExact = true;

        private String dataOf(android.app.PendingIntent operation) {
            return shadowOf(operation).getSavedIntent().getDataString();
        }

        @Override
        public void setAndAllowWhileIdle(int type, long triggerAtMs, android.app.PendingIntent op) {
            if (failInexact) {
                throw new RuntimeException("inexact install failed (test)");
            }
            installedData.add(dataOf(op));
        }

        @Override
        public void setExactAndAllowWhileIdle(int type, long triggerAtMs, android.app.PendingIntent op) {
            if (failExactSecurity) {
                throw new SecurityException("exact alarm denied (test race)");
            }
            installedData.add(dataOf(op));
        }

        @Override
        public void cancel(android.app.PendingIntent operation) {
            installedData.remove(dataOf(operation));
        }

        @Override
        public boolean canScheduleExactAlarms() {
            return canScheduleExact;
        }
    }

    @Test
    public void inexactFailureReportsFalseAndCleansPartialExactInstall() {
        FakeAlarmOps ops = new FakeAlarmOps();
        ops.failInexact = true;
        AndroidAlarmScheduler fakeScheduler = new AndroidAlarmScheduler(
                context, store,
                java.time.Clock.fixed(
                        java.time.Instant.ofEpochMilli(WALL_START), java.time.ZoneOffset.UTC),
                elapsed::get, bootCount::get, ops);

        SessionScheduler.SchedulingResult result =
                fakeScheduler.scheduleGeneration(session(0, SchedulingMode.EXACT, 100_000L));

        assertFalse(result.inexactInstalled);
        assertFalse(result.exactInstalled);
        assertTrue("no alarm from the failed generation may remain",
                ops.installedData.isEmpty());
    }

    @Test
    public void exactSecurityExceptionDegradesToInexactOnly() {
        FakeAlarmOps ops = new FakeAlarmOps();
        ops.failExactSecurity = true;
        AndroidAlarmScheduler fakeScheduler = new AndroidAlarmScheduler(
                context, store,
                java.time.Clock.fixed(
                        java.time.Instant.ofEpochMilli(WALL_START), java.time.ZoneOffset.UTC),
                elapsed::get, bootCount::get, ops);

        SessionScheduler.SchedulingResult result =
                fakeScheduler.scheduleGeneration(session(0, SchedulingMode.EXACT, 100_000L));

        assertTrue(result.inexactInstalled);
        assertFalse(result.exactInstalled);
        assertEquals(1, ops.installedData.size());
    }

    @Test
    public void crashBetweenConfirmAndCancelStillFullyCancelledByRebuiltScheduler() {
        Session gen0 = session(0, SchedulingMode.EXACT, 100_000L);
        store.createSession(gen0);
        scheduler.scheduleGeneration(gen0);
        assertEquals(2, alarmsFor(gen0.id).size());

        // Generation 1 installed and confirmed, then "process death" before the
        // previously scheduled generation 0 was cancelled.
        assertTrue(store.transitionStatus(gen0.id,
                java.util.EnumSet.of(SessionStatus.PREPARING), SessionStatus.ACTIVE, WALL_START));
        assertTrue(store.extendDeadline(
                gen0.id, gen0.endsAtWallMs, gen0.endsAtWallMs + 60_000L, 1, WALL_START));
        assertTrue(store.confirmScheduling(
                gen0.id, 1, SchedulingMode.EXACT, WALL_START));
        Session gen1 = session(1, SchedulingMode.EXACT, 100_000L);
        scheduler.scheduleGeneration(gen1);
        scheduler.scheduleRecovery(gen1);
        assertEquals(5, alarmsFor(gen0.id).size());
        assertEquals(1, store.getSession(gen0.id).alarmGeneration);
        assertEquals(1, store.getSession(gen0.id).scheduledGeneration);

        // Reconstruct from persisted state only, then terminal cancellation.
        SessionStore reopened = new SessionStore(context);
        try {
            AndroidAlarmScheduler rebuilt = new AndroidAlarmScheduler(
                    context, reopened,
                    java.time.Clock.fixed(
                            java.time.Instant.ofEpochMilli(WALL_START), java.time.ZoneOffset.UTC),
                    elapsed::get, bootCount::get);
            rebuilt.cancelAll(gen0.id);
        } finally {
            reopened.close();
        }
        assertTrue("no generation may survive cancelAll after reconstruction",
                alarmsFor(gen0.id).isEmpty());
    }

    @Test
    public void cancelAllWorksWhenSessionRowFailsDecoding() {
        Session gen0 = session(0, SchedulingMode.EXACT, 100_000L);
        store.createSession(gen0);
        scheduler.scheduleGeneration(gen0);
        assertTrue(store.transitionStatus(gen0.id,
                java.util.EnumSet.of(SessionStatus.PREPARING),
                SessionStatus.ACTIVE, WALL_START));
        assertTrue(store.extendDeadline(
                gen0.id, gen0.endsAtWallMs, gen0.endsAtWallMs + 60_000L, 1, WALL_START));
        assertTrue(store.confirmScheduling(
                gen0.id, 1, SchedulingMode.EXACT, WALL_START));
        Session gen1 = session(1, SchedulingMode.EXACT, 100_000L);
        scheduler.scheduleGeneration(gen1);
        scheduler.scheduleRecovery(gen1);
        assertEquals(5, alarmsFor(gen0.id).size());

        // Corrupt status so full-row decoding fails while the raw generation
        // columns stay readable.
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath("devguard.db").getAbsolutePath(),
                null, SQLiteDatabase.OPEN_READWRITE);
        try {
            raw.execSQL("UPDATE sessions SET status = 'CORRUPT' WHERE id = ?",
                    new Object[]{gen0.id});
        } finally {
            raw.close();
        }
        assertNull(store.getSession(gen0.id));

        scheduler.cancelAll(gen0.id);

        assertTrue("cancelAll must remove every generation even for malformed rows",
                alarmsFor(gen0.id).isEmpty());
    }

    @Test
    public void exactModeInstallsPairAtElapsedTrigger() {
        Session session = session(0, SchedulingMode.EXACT, 100_000L);
        SessionScheduler.SchedulingResult result = scheduler.scheduleGeneration(session);

        assertTrue(result.inexactInstalled);
        assertTrue(result.exactInstalled);
        List<ShadowAlarmManager.ScheduledAlarm> alarms = alarmsFor(session.id);
        assertEquals(2, alarms.size());
        long expectedTrigger = 100_000L + DURATION_MS;
        for (ShadowAlarmManager.ScheduledAlarm alarm : alarms) {
            assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarm.type);
            assertEquals(expectedTrigger, alarm.triggerAtTime);
        }
    }

    @Test
    public void inexactModeInstallsOnlyInexact() {
        Session session = session(0, SchedulingMode.INEXACT, 100_000L);
        SessionScheduler.SchedulingResult result = scheduler.scheduleGeneration(session);

        assertTrue(result.inexactInstalled);
        assertFalse(result.exactInstalled);
        assertEquals(1, alarmsFor(session.id).size());
    }

    @Test
    public void exactUnavailableFallsBackToInexactOnly() {
        shadowAlarmManager.setCanScheduleExactAlarms(false);
        Session session = session(0, SchedulingMode.EXACT, 100_000L);
        SessionScheduler.SchedulingResult result = scheduler.scheduleGeneration(session);

        assertTrue(result.inexactInstalled);
        assertFalse(result.exactInstalled);
        assertEquals(1, alarmsFor(session.id).size());
    }

    @Test
    public void rebootReconstructsRemainingFromWallClock() {
        bootCount.set(8L);
        Session session = session(0, SchedulingMode.EXACT, 50_000L);
        scheduler.scheduleGeneration(session);

        List<ShadowAlarmManager.ScheduledAlarm> alarms = alarmsFor(session.id);
        assertEquals(2, alarms.size());
        for (ShadowAlarmManager.ScheduledAlarm alarm : alarms) {
            assertEquals(100_000L + DURATION_MS, alarm.triggerAtTime);
        }
    }

    @Test
    public void expiredSessionClampsToImmediateTrigger() {
        elapsed.set(100_000L + DURATION_MS + 60_000L);
        Session session = session(0, SchedulingMode.EXACT, 100_000L);
        scheduler.scheduleGeneration(session);

        List<ShadowAlarmManager.ScheduledAlarm> alarms = alarmsFor(session.id);
        assertEquals(2, alarms.size());
        for (ShadowAlarmManager.ScheduledAlarm alarm : alarms) {
            assertEquals(elapsed.get(), alarm.triggerAtTime);
        }
    }

    @Test
    public void cancelGenerationOnlyRemovesThatGeneration() {
        store.createSession(session(0, SchedulingMode.EXACT, 100_000L));
        scheduler.scheduleGeneration(session(0, SchedulingMode.EXACT, 100_000L));
        scheduler.scheduleGeneration(session(1, SchedulingMode.EXACT, 100_000L));
        assertEquals(4, alarmsFor("session-1").size());

        scheduler.cancelGeneration("session-1", 0);

        List<ShadowAlarmManager.ScheduledAlarm> remaining = alarmsFor("session-1");
        assertEquals(2, remaining.size());
        for (ShadowAlarmManager.ScheduledAlarm alarm : remaining) {
            String data = shadowOf(alarm.operation).getSavedIntent().getDataString();
            assertTrue(data.endsWith("/1"));
        }
    }

    @Test
    public void cancelAllRemovesPairAndRecovery() {
        Session session = session(0, SchedulingMode.EXACT, 100_000L);
        store.createSession(session);
        scheduler.scheduleGeneration(session);
        scheduler.scheduleRecovery(session);
        assertEquals(3, alarmsFor(session.id).size());

        scheduler.cancelAll(session.id);

        assertTrue(alarmsFor(session.id).isEmpty());
    }

    @Test
    public void identitiesDifferAcrossSessionsGenerationsAndKinds() {
        Session first = session(0, SchedulingMode.EXACT, 100_000L);
        Session other = new Session(
                "session-2", first.profileId, first.profileName, first.requested,
                first.recovery, null, first.startedAtWallMs, first.endsAtWallMs,
                first.durationMs, first.startedElapsedMs, first.bootCount,
                0, -1, SchedulingMode.EXACT, SessionStatus.ACTIVE,
                null, null, first.createdAt, first.updatedAt);
        scheduler.scheduleGeneration(first);
        scheduler.scheduleGeneration(other);
        scheduler.scheduleGeneration(session(1, SchedulingMode.EXACT, 100_000L));

        java.util.Set<String> identities = new java.util.HashSet<>();
        for (ShadowAlarmManager.ScheduledAlarm alarm : shadowAlarmManager.getScheduledAlarms()) {
            android.content.Intent intent = shadowOf(alarm.operation).getSavedIntent();
            identities.add(intent.getAction() + "|" + intent.getDataString());
        }
        assertEquals(6, identities.size());
    }
}

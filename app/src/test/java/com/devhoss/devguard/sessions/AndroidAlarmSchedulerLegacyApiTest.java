package com.devhoss.devguard.sessions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.PendingIntent;
import android.content.Context;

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

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pre-API-31 scheduler path: exact alarms need no permission check, so
 * `canScheduleExactAlarms()` must never be consulted (the method does not even
 * exist below API 31) while both legs still install for an EXACT session.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class AndroidAlarmSchedulerLegacyApiTest {

    private static final long WALL_START = 1_700_000_000_000L;
    private static final long DURATION_MS = 45L * 60_000L;

    private Context context;
    private SessionStore store;

    private static final class LegacyFakeOps implements AndroidAlarmScheduler.AlarmOps {
        final Set<String> installedData = new LinkedHashSet<>();

        private String dataOf(PendingIntent operation) {
            return shadowOf(operation).getSavedIntent().getDataString();
        }

        @Override
        public void setAndAllowWhileIdle(int type, long triggerAtMs, PendingIntent operation) {
            installedData.add(dataOf(operation));
        }

        @Override
        public void setExactAndAllowWhileIdle(int type, long triggerAtMs, PendingIntent operation) {
            installedData.add(dataOf(operation));
        }

        @Override
        public void cancel(PendingIntent operation) {
            installedData.remove(dataOf(operation));
        }

        @Override
        public boolean canScheduleExactAlarms() {
            throw new AssertionError("exact-permission check must not run below API 31");
        }
    }

    private static Session exactSession() {
        EnvironmentConfig requested = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        EnvironmentConfig recovery = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
        return new Session(
                "session-1", "profile-1", "Temp", requested, recovery, null,
                WALL_START, WALL_START + DURATION_MS, DURATION_MS,
                100_000L, 7L, 0, -1, SchedulingMode.EXACT,
                SessionStatus.PREPARING, null, null, WALL_START, WALL_START);
    }

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.deleteDatabase("devguard.db");
        store = new SessionStore(context);
    }

    @After
    public void tearDown() {
        store.close();
        context.deleteDatabase("devguard.db");
    }

    @Test
    public void exactSessionInstallsPairWithoutExactPermissionCheck() {
        LegacyFakeOps ops = new LegacyFakeOps();
        AtomicLong elapsed = new AtomicLong(100_000L);
        AtomicLong bootCount = new AtomicLong(7L);
        Clock clock = Clock.fixed(Instant.ofEpochMilli(WALL_START), ZoneOffset.UTC);
        AndroidAlarmScheduler scheduler = new AndroidAlarmScheduler(
                context, store, clock, elapsed::get, bootCount::get, ops);

        SessionScheduler.SchedulingResult result = scheduler.scheduleGeneration(exactSession());

        assertTrue(result.inexactInstalled);
        assertTrue(result.exactInstalled);
        assertEquals(2, ops.installedData.size());
    }
}

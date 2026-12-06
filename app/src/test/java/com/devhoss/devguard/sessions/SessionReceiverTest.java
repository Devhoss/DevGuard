package com.devhoss.devguard.sessions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.app.Notification;
import android.app.NotificationManager;
import android.os.Looper;
import android.provider.Settings;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.profiles.Profile;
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
import org.robolectric.shadows.ShadowSystemClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Receiver delivery against the real controller + AlarmManager shadows (Robolectric
 * evidence, not device evidence): expiry at/after deadline restores, early and stale
 * deliveries repair instead of restoring, duplicates are harmless, boot/package
 * events reschedule or restore overdue sessions, and the exact-grant broadcast
 * upgrades a fallback session. Hardware alarm delivery remains PR #10 scope.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SessionReceiverTest {

    private static final String DB_NAME = "devguard.db";

    private Context context;
    private SessionStore store;
    private SessionAlarmReceiver alarmReceiver;
    private SessionBootReceiver bootReceiver;
    private SessionController controller;
    private AlarmManager alarmManager;
    private ShadowAlarmManager shadowAlarmManager;

    private static EnvironmentConfig profileConfig() {
        return EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
    }

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        context = app;
        context.deleteDatabase(DB_NAME);
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 0);
        putGlobal(DevSettings.KEY_USB, 0);
        putGlobal(DevSettings.KEY_WIRELESS, 0);
        Settings.Global.putFloat(context.getContentResolver(), "window_animation_scale", 1.0f);
        Settings.Global.putFloat(context.getContentResolver(), "transition_animation_scale", 1.0f);
        Settings.Global.putFloat(context.getContentResolver(), "animator_duration_scale", 1.0f);
        store = new SessionStore(context);
        // Runtime registration: Robolectric does not reliably deliver sendBroadcast
        // to manifest receivers; the same receiver classes handle both paths.
        alarmReceiver = new SessionAlarmReceiver();
        IntentFilter alarmFilter = new IntentFilter();
        alarmFilter.addAction(SessionAlarmReceiver.ACTION_EXPIRY_EXACT);
        alarmFilter.addAction(SessionAlarmReceiver.ACTION_EXPIRY_INEXACT);
        alarmFilter.addAction(SessionAlarmReceiver.ACTION_RECOVERY);
        context.registerReceiver(alarmReceiver, alarmFilter, Context.RECEIVER_NOT_EXPORTED);
        bootReceiver = new SessionBootReceiver();
        IntentFilter bootFilter = new IntentFilter();
        bootFilter.addAction(Intent.ACTION_BOOT_COMPLETED);
        bootFilter.addAction(Intent.ACTION_MY_PACKAGE_REPLACED);
        bootFilter.addAction(SessionBootReceiver.ACTION_EXACT_PERMISSION_GRANTED);
        context.registerReceiver(bootReceiver, bootFilter, Context.RECEIVER_NOT_EXPORTED);
        controller = SessionRuntime.controller(context);
        alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        shadowAlarmManager = shadowOf(alarmManager);
        shadowAlarmManager.setCanScheduleExactAlarms(true);
    }

    @After
    public void tearDown() {
        BaseSessionReceiver.resetExecutorForTesting();
        try {
            context.unregisterReceiver(alarmReceiver);
        } catch (IllegalArgumentException ignored) {
            // Never registered.
        }
        try {
            context.unregisterReceiver(bootReceiver);
        } catch (IllegalArgumentException ignored) {
            // Never registered.
        }
        controller.close();
        store.close();
        context.deleteDatabase(DB_NAME);
    }

    private void putGlobal(String key, int value) {
        Settings.Global.putInt(context.getContentResolver(), key, value);
    }

    private int getGlobal(String key) {
        return Settings.Global.getInt(context.getContentResolver(), key, -999);
    }

    private float getFloatGlobal(String key) {
        return Settings.Global.getFloat(context.getContentResolver(), key, -1f);
    }

    private Session startSession(long durationMs, SchedulingMode mode) {
        Profile profile = Profile.createNew("Temp", "", profileConfig());
        return controller.startSession(profile, durationMs, mode);
    }

    private void awaitTrue(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            boolean met;
            try {
                met = condition.getAsBoolean();
            } catch (RuntimeException e) {
                met = false; // Transient cross-connection SQLITE_BUSY while receiver writes.
            }
            if (met) {
                return;
            }
            Thread.sleep(50L);
        }
        fail("Timed out waiting for: " + what);
    }

    /** Sends a broadcast and flushes Robolectric's paused main looper so delivery runs. */
    private void send(Intent intent) {
        context.sendBroadcast(intent);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void deliverExpiry(String sessionId, int generation, long endsAtWallMs, boolean exact) {
        Intent intent = new Intent(
                        exact
                                ? SessionAlarmReceiver.ACTION_EXPIRY_EXACT
                                : SessionAlarmReceiver.ACTION_EXPIRY_INEXACT)
                .setComponent(new ComponentName(context, SessionAlarmReceiver.class));
        intent.putExtra(SessionAlarmReceiver.EXTRA_SESSION_ID, sessionId);
        intent.putExtra(SessionAlarmReceiver.EXTRA_GENERATION, generation);
        intent.putExtra(SessionAlarmReceiver.EXTRA_ENDS_AT_WALL_MS, endsAtWallMs);
        send(intent);
    }

    private void deliverRecovery(String sessionId) {
        Intent intent = new Intent(SessionAlarmReceiver.ACTION_RECOVERY)
                .setComponent(new ComponentName(context, SessionAlarmReceiver.class));
        intent.putExtra(SessionAlarmReceiver.EXTRA_SESSION_ID, sessionId);
        send(intent);
    }

    /** Simulates reboot: every pending alarm vanishes without the app running. */
    private void simulateRebootAlarmLoss() {
        for (ShadowAlarmManager.ScheduledAlarm alarm
                : new ArrayList<>(shadowAlarmManager.getScheduledAlarms())) {
            alarmManager.cancel(alarm.operation);
        }
    }

    private void deliverBoot() {
        Intent intent = new Intent(Intent.ACTION_BOOT_COMPLETED)
                .setComponent(new ComponentName(context, SessionBootReceiver.class));
        send(intent);
    }

    private List<ShadowAlarmManager.ScheduledAlarm> alarmsFor(String sessionId) {
        List<ShadowAlarmManager.ScheduledAlarm> result = new ArrayList<>();
        for (ShadowAlarmManager.ScheduledAlarm alarm : shadowAlarmManager.getScheduledAlarms()) {
            Intent saved = shadowOf(alarm.operation).getSavedIntent();
            if (saved != null && saved.getDataString() != null
                    && saved.getDataString().contains(sessionId)) {
                result.add(alarm);
            }
        }
        return result;
    }

    @Test
    public void expiryDeliveryRestoresAtDeadline() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        assertEquals(1, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(0.5f, getFloatGlobal("window_animation_scale"), 0.0f);
        assertEquals(2, alarmsFor(started.id).size());

        ShadowSystemClock.advanceBy(Duration.ofSeconds(61));
        deliverExpiry(started.id, 0, started.endsAtWallMs, true);

        awaitTrue("session completed", () ->
                store.getSession(started.id).status == SessionStatus.COMPLETED);
        assertEquals(0, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(1.0f, getFloatGlobal("window_animation_scale"), 0.0f);

        // Expiry completion posts the finished notification.
        NotificationManager notificationManager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        awaitTrue("completion notification posted", () ->
                shadowOf(notificationManager).getAllNotifications().size() == 1);
        java.util.List<Notification> posted =
                shadowOf(notificationManager).getAllNotifications();
        assertEquals(1, posted.size());
        assertTrue(posted.get(0).extras.getCharSequence(Notification.EXTRA_TITLE).toString()
                .contains("finished"));
    }

    @Test
    public void earlyDeliveryDoesNotRestoreAndRearms() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        deliverExpiry(started.id, 0, started.endsAtWallMs, true);
        Thread.sleep(700L);

        assertEquals(SessionStatus.ACTIVE, store.getSession(started.id).status);
        assertEquals(1, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(0.5f, getFloatGlobal("window_animation_scale"), 0.0f);
        assertEquals(2, alarmsFor(started.id).size());
    }

    @Test
    public void staleGenerationDoesNotRestoreEarly() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        SessionController.ExtendOutcome extended =
                controller.extendSession(started.id, 15L * 60_000L);
        assertTrue(extended.extended);
        assertTrue(extended.schedulingConfirmed);
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61));

        deliverExpiry(started.id, 0, started.endsAtWallMs, true);
        Thread.sleep(700L);

        assertEquals(SessionStatus.ACTIVE, store.getSession(started.id).status);
        assertEquals(1, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(2, alarmsFor(started.id).size());
    }

    @Test
    public void duplicateExpiryDeliveryIsHarmless() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61));
        deliverExpiry(started.id, 0, started.endsAtWallMs, true);
        awaitTrue("session completed", () ->
                store.getSession(started.id).status == SessionStatus.COMPLETED);

        deliverExpiry(started.id, 0, started.endsAtWallMs, false);
        Thread.sleep(700L);
        assertEquals(SessionStatus.COMPLETED, store.getSession(started.id).status);
        assertEquals(0, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(1.0f, getFloatGlobal("window_animation_scale"), 0.0f);
    }

    @Test
    public void recoveryAlarmResumesRestoringSession() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        assertTrue(store.transitionStatus(
                started.id, java.util.EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.RESTORING, System.currentTimeMillis()));
        store.appendWrite(SessionWrite.intent(
                started.id, WriteOperation.RESTORE, "restore-op-1",
                SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(0.5f), SettingValue.ofFloat(1.0f),
                System.currentTimeMillis()));
        Settings.Global.putFloat(
                context.getContentResolver(), "window_animation_scale", 1.0f);

        deliverRecovery(started.id);

        awaitTrue("session completed", () ->
                store.getSession(started.id).status == SessionStatus.COMPLETED);
        assertEquals(0, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(1.0f, getFloatGlobal("window_animation_scale"), 0.0f);
    }

    @Test
    public void recoveryAlarmDoesNotRetryFailedRestore() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        shadowOf((Application) context)
                .denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        Session failed = controller.restoreSession(started.id);
        assertEquals(SessionStatus.RESTORE_FAILED, failed.status);
        // A concluded failed attempt cancels every alarm (expiry pair + recovery),
        // while the payload and unresolved obligation stay for manual resolution.
        assertTrue(alarmsFor(started.id).isEmpty());
        assertNotNull(store.getSession(started.id).recovery);
        shadowOf((Application) context)
                .grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);

        deliverRecovery(started.id);
        Thread.sleep(700L);

        assertEquals(SessionStatus.RESTORE_FAILED, store.getSession(started.id).status);
        assertEquals(1, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(0.5f, getFloatGlobal("window_animation_scale"), 0.0f);

        // Manual retry through the controller still works after alarms were cancelled.
        Session retried = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED, retried.status);
        assertEquals(0, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(1.0f, getFloatGlobal("window_animation_scale"), 0.0f);
    }

    @Test
    public void bootReschedulesActiveSession() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        simulateRebootAlarmLoss();
        assertTrue(alarmsFor(started.id).isEmpty());

        deliverBoot();

        awaitTrue("alarms rescheduled", () -> alarmsFor(started.id).size() == 2);
        assertEquals(SessionStatus.ACTIVE, store.getSession(started.id).status);
    }

    @Test
    public void bootRestoresExpiredSession() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61));
        simulateRebootAlarmLoss();

        deliverBoot();

        awaitTrue("session completed", () ->
                store.getSession(started.id).status == SessionStatus.COMPLETED);
        assertEquals(0, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(1.0f, getFloatGlobal("window_animation_scale"), 0.0f);

        // Boot-time clean completion still posts its notification (identity was
        // captured before rescheduling completed the restore).
        NotificationManager bootManager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        awaitTrue("boot completion notification posted", () ->
                shadowOf(bootManager).getAllNotifications().size() >= 1);
    }

    @Test
    public void exactPermissionGrantedUpgradesFallbackSession() throws Exception {
        shadowAlarmManager.setCanScheduleExactAlarms(false);
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        assertEquals(SchedulingMode.EXACT_FALLBACK, started.schedulingMode);
        assertEquals(1, alarmsFor(started.id).size());

        shadowAlarmManager.setCanScheduleExactAlarms(true);
        Intent intent = new Intent(SessionBootReceiver.ACTION_EXACT_PERMISSION_GRANTED)
                .setComponent(new ComponentName(context, SessionBootReceiver.class));
        send(intent);

        awaitTrue("mode upgraded to EXACT", () ->
                store.getSession(started.id).schedulingMode == SchedulingMode.EXACT);
        assertEquals(2, alarmsFor(started.id).size());
    }

    private static final class RejectingExecutor extends AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            throw new RejectedExecutionException("queue full (test)");
        }

        @Override
        public void shutdown() {
        }

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }

    @Test
    public void receiverHandlerFailureFinishesAndLaterDeliveryStillWorks() throws Exception {
        Session started = startSession(60_000L, SchedulingMode.EXACT);
        AtomicBoolean handlerRan = new AtomicBoolean(false);
        BaseSessionReceiver throwingReceiver = new BaseSessionReceiver() {
            @Override
            protected void handle(Context receiverContext, Intent intent) {
                handlerRan.set(true);
                throw new RuntimeException("simulated handler failure");
            }
        };
        context.registerReceiver(throwingReceiver,
                new IntentFilter(SessionAlarmReceiver.ACTION_RECOVERY),
                Context.RECEIVER_NOT_EXPORTED);
        try {
            send(new Intent(SessionAlarmReceiver.ACTION_RECOVERY)
                    .putExtra(SessionAlarmReceiver.EXTRA_SESSION_ID, started.id));
            awaitTrue("throwing handler ran", handlerRan::get);
        } finally {
            context.unregisterReceiver(throwingReceiver);
        }

        ShadowSystemClock.advanceBy(Duration.ofSeconds(61));
        deliverExpiry(started.id, 0, started.endsAtWallMs, true);
        awaitTrue("session completed after handler failure", () ->
                store.getSession(started.id).status == SessionStatus.COMPLETED);
    }

    @Test
    public void receiverRejectionSkipsHandlerAndFinishesPendingResult() throws Exception {
        AtomicBoolean handled = new AtomicBoolean(false);
        BaseSessionReceiver recordingReceiver = new BaseSessionReceiver() {
            @Override
            protected void handle(Context receiverContext, Intent intent) {
                handled.set(true);
            }
        };
        context.registerReceiver(recordingReceiver,
                new IntentFilter(SessionAlarmReceiver.ACTION_RECOVERY),
                Context.RECEIVER_NOT_EXPORTED);
        BaseSessionReceiver.setExecutorForTesting(new RejectingExecutor());
        try {
            send(new Intent(SessionAlarmReceiver.ACTION_RECOVERY)
                    .putExtra(SessionAlarmReceiver.EXTRA_SESSION_ID, "session-1"));
            Thread.sleep(500L);
            assertFalse("rejected work must not run handler (never on main thread)",
                    handled.get());
        } finally {
            BaseSessionReceiver.resetExecutorForTesting();
            context.unregisterReceiver(recordingReceiver);
        }
    }

    @Test
    public void expiryForUnknownSessionIsHarmlessNoOp() throws Exception {
        deliverExpiry("no-such-session", 0, 123L, true);
        Thread.sleep(700L);
        assertTrue(store.listSessions().isEmpty());
    }
}

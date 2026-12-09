package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.profiles.Profile;
import com.devhoss.devguard.profiles.ProfileStore;
import com.devhoss.devguard.profiles.ProfileTemplates;
import com.devhoss.devguard.profiles.ProfilesActivity;
import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.sessions.SchedulingMode;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionActivity;
import com.devhoss.devguard.sessions.SessionController;
import com.devhoss.devguard.sessions.SessionRuntime;
import com.devhoss.devguard.sessions.SessionStatus;
import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;
import com.devhoss.devguard.ui.DialView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

/** Home console: profile selection, duration validation and the existing session start path. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class MainActivitySessionStartTest {

    private static final String DB_NAME = "devguard.db";
    private static final String PREFS = "devguard_state";

    private Application application;
    private Context context;
    private ActivityController<MainActivity> controller;
    private MainActivity activity;
    private ShadowAlarmManager alarmShadow;

    private static final class DirectExecutor
            extends java.util.concurrent.AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {
        }

        @Override
        public java.util.List<Runnable> shutdownNow() {
            return java.util.List.of();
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
        public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) {
            return true;
        }
    }

    private static final class QueueExecutor
            extends java.util.concurrent.AbstractExecutorService {
        final java.util.List<Runnable> queued = new java.util.ArrayList<>();

        @Override
        public void execute(Runnable command) {
            queued.add(command);
        }

        void runAll() {
            java.util.List<Runnable> drain = new java.util.ArrayList<>(queued);
            queued.clear();
            for (Runnable runnable : drain) {
                runnable.run();
            }
        }

        @Override
        public void shutdown() {
        }

        @Override
        public java.util.List<Runnable> shutdownNow() {
            return java.util.List.of();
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
        public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) {
            return true;
        }
    }

    @Before
    public void setUp() {
        application = RuntimeEnvironment.getApplication();
        context = application;
        context.deleteDatabase(DB_NAME);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().clear().commit();
        SessionUi.setExecutorForTesting(new DirectExecutor());
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 1);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_WIRELESS, 0);
        setScales(1.0f);
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        alarmShadow = shadowOf(alarms);
        alarmShadow.setCanScheduleExactAlarms(true);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
            controller = null;
        }
        SessionUi.resetExecutorForTesting();
        context.deleteDatabase(DB_NAME);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    private MainActivity launch() {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        shadowOf(Looper.getMainLooper()).idle();
        return activity;
    }

    private void setScales(float value) {
        Settings.Global.putFloat(context.getContentResolver(), "window_animation_scale", value);
        Settings.Global.putFloat(context.getContentResolver(), "transition_animation_scale", value);
        Settings.Global.putFloat(context.getContentResolver(), "animator_duration_scale", value);
    }

    private void assertScales(float expected) {
        assertEquals(expected, Settings.Global.getFloat(
                context.getContentResolver(), "window_animation_scale", -1f), 0.001f);
        assertEquals(expected, Settings.Global.getFloat(
                context.getContentResolver(), "transition_animation_scale", -1f), 0.001f);
        assertEquals(expected, Settings.Global.getFloat(
                context.getContentResolver(), "animator_duration_scale", -1f), 0.001f);
    }

    private Profile seedAnimationProfile() {
        ProfileStore store = new ProfileStore(context);
        try {
            return store.createProfile(
                    ProfileTemplates.animationTesting(System.currentTimeMillis()));
        } finally {
            store.close();
        }
    }

    private Profile seedUsbProfile() {
        ProfileStore store = new ProfileStore(context);
        try {
            return store.createProfile(
                    ProfileTemplates.usbDevelopment(System.currentTimeMillis()));
        } finally {
            store.close();
        }
    }

    private AlertDialog latestShowingDialog() {
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        return dialog != null && dialog.isShowing() ? dialog : null;
    }

    private static TextView findText(View root, String text) {
        if (root instanceof TextView) {
            CharSequence value = ((TextView) root).getText();
            if (value != null && text.contentEquals(value)) {
                return (TextView) root;
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private void selectProfile(String name) {
        activity.findViewById(R.id.profile_selector).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog picker = latestShowingDialog();
        assertNotNull("profile picker must show", picker);
        TextView row = findText(picker.getWindow().getDecorView(), name);
        assertNotNull("profile row must exist: " + name, row);
        row.performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void setDial(int index) {
        DialView dial = activity.findViewById(R.id.home_dial);
        while (dial.getDetentIndex() < index) {
            dial.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null);
        }
        while (dial.getDetentIndex() > index) {
            dial.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null);
        }
        shadowOf(Looper.getMainLooper()).idle();
    }

    private AlertDialog openStartConfirm() {
        TextView start = activity.findViewById(R.id.btn_start_session);
        assertTrue("start action must be enabled; text=" + start.getText()
                + " subtitle=" + ((TextView) activity.findViewById(R.id.brand_subtitle)).getText(),
                start.isEnabled());
        start.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = latestShowingDialog();
        assertNotNull("start confirmation must show", dialog);
        return dialog;
    }

    private void confirmStart(AlertDialog dialog) {
        TextView start = dialog.findViewById(R.id.confirm_start);
        assertNotNull(start);
        start.performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private int sessionCount() {
        SessionStore store = new SessionStore(context);
        try {
            return store.listSessions().size();
        } finally {
            store.close();
        }
    }

    private Session blockingSession() {
        SessionStore store = new SessionStore(context);
        try {
            String id = store.findBlockingSessionId();
            return id == null ? null : store.getSession(id);
        } finally {
            store.close();
        }
    }

    private void seedBlockingSession() {
        EnvironmentConfig requested = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        EnvironmentConfig recovery = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
        long now = System.currentTimeMillis();
        Session session = Session.prepareNew(
                "p-existing", "Existing", requested, recovery,
                now, now + 900_000L, 900_000L, 0L, 0L, SchedulingMode.EXACT);
        SessionStore store = new SessionStore(context);
        try {
            store.createSession(session);
        } finally {
            store.close();
        }
    }

    @Test
    public void singleProfileIsSelectedAutomatically() {
        seedAnimationProfile();
        launch();
        TextView subtitle = activity.findViewById(R.id.brand_subtitle);
        assertTrue(subtitle.getText().toString().contains("Animation Testing"));
    }

    @Test
    public void multipleProfilesRequireExplicitSelection() {
        seedAnimationProfile();
        seedUsbProfile();
        launch();
        TextView subtitle = activity.findViewById(R.id.brand_subtitle);
        assertEquals(activity.getString(R.string.dg_profile_select),
                subtitle.getText().toString());
        TextView start = activity.findViewById(R.id.btn_start_session);
        assertEquals(activity.getString(R.string.dg_select_profile_action),
                start.getText().toString());
    }

    @Test
    public void noProfilesOpensProfileManagement() {
        launch();
        TextView subtitle = activity.findViewById(R.id.brand_subtitle);
        assertEquals(activity.getString(R.string.dg_profile_none),
                subtitle.getText().toString());
        TextView start = activity.findViewById(R.id.btn_start_session);
        assertEquals(activity.getString(R.string.dg_open_profiles_action),
                start.getText().toString());
        start.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Intent next = shadowOf(activity).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(ProfilesActivity.class.getName(),
                next.getComponent().getClassName());
    }

    @Test
    public void durationRequiredBeforeStart() {
        seedAnimationProfile();
        launch();
        selectProfile("Animation Testing");
        TextView start = activity.findViewById(R.id.btn_start_session);
        assertEquals(activity.getString(R.string.dg_start_session),
                start.getText().toString());
        assertFalse("OFF duration must block Start", start.isEnabled());
    }

    @Test
    public void selectedProfileAndDurationReachSessionController() {
        seedAnimationProfile();
        launch();
        selectProfile("Animation Testing");
        setDial(1);
        confirmStart(openStartConfirm());
        Session session = blockingSession();
        assertNotNull(session);
        assertEquals("Animation Testing", session.profileName);
        assertEquals(15L * 60_000L, session.durationMs);
        assertScales(0.5f);
    }

    @Test
    public void exactUnavailableBlocksExactAndAllowsInexact() {
        alarmShadow.setCanScheduleExactAlarms(false);
        seedAnimationProfile();
        launch();
        selectProfile("Animation Testing");
        setDial(1);
        AlertDialog dialog = openStartConfirm();
        TextView exact = dialog.findViewById(R.id.sched_exact);
        exact.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        TextView start = dialog.findViewById(R.id.confirm_start);
        assertFalse("exact choice must be blocked", start.isEnabled());
        assertEquals(View.VISIBLE, dialog.findViewById(R.id.sched_warning).getVisibility());

        dialog.findViewById(R.id.sched_inexact).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue("inexact fallback must be allowed", start.isEnabled());
        assertEquals(View.VISIBLE,
                dialog.findViewById(R.id.inexact_disclosure).getVisibility());
    }

    @Test
    public void returnFromExactAlarmSettingsRefreshesState() {
        alarmShadow.setCanScheduleExactAlarms(false);
        seedAnimationProfile();
        launch();
        selectProfile("Animation Testing");
        setDial(1);
        AlertDialog dialog = openStartConfirm();
        dialog.findViewById(R.id.sched_exact).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        dialog.findViewById(R.id.open_exact_settings).performClick();

        ShadowActivity.IntentForResult request =
                shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(request);

        alarmShadow.setCanScheduleExactAlarms(true);
        ReflectionHelpers.callInstanceMethod(activity, "onActivityResult",
                ReflectionHelpers.ClassParameter.from(int.class, request.requestCode),
                ReflectionHelpers.ClassParameter.from(int.class, Activity.RESULT_OK),
                ReflectionHelpers.ClassParameter.from(Intent.class, null));
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue(dialog.findViewById(R.id.confirm_start).isEnabled());
        assertEquals(View.GONE,
                dialog.findViewById(R.id.sched_warning).getVisibility());
    }

    @Test
    public void repeatedStartTapsCreateOneSession() {
        seedAnimationProfile();
        launch();
        selectProfile("Animation Testing");
        setDial(1);
        AlertDialog dialog = openStartConfirm();

        QueueExecutor queue = new QueueExecutor();
        SessionUi.setExecutorForTesting(queue);
        TextView start = dialog.findViewById(R.id.confirm_start);
        start.performClick();
        start.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, queue.queued.size());

        queue.runAll();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, sessionCount());
    }

    @Test
    public void controllerConflictDoesNotLaunchSecondSession() {
        seedAnimationProfile();
        launch();
        selectProfile("Animation Testing");
        setDial(1);
        AlertDialog dialog = openStartConfirm();
        seedBlockingSession();

        confirmStart(dialog);
        assertEquals(1, sessionCount());
        AlertDialog conflict = latestShowingDialog();
        assertNotNull(conflict);
        assertNotNull(findText(conflict.getWindow().getDecorView(),
                activity.getString(R.string.session_start_conflict_title)));
        assertNull(shadowOf(activity).getNextStartedActivity());
    }

    @Test
    public void successfulStartNavigatesToSessionActivity() {
        seedAnimationProfile();
        launch();
        selectProfile("Animation Testing");
        setDial(1);
        confirmStart(openStartConfirm());
        Intent next = shadowOf(activity).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(SessionActivity.class.getName(),
                next.getComponent().getClassName());
    }

    @Test
    public void notificationDenialDoesNotBlockStartOrRestore() {
        shadowOf(application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        assertEquals(PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));

        seedAnimationProfile();
        launch();
        selectProfile("Animation Testing");
        setDial(1);
        confirmStart(openStartConfirm());

        Session session = blockingSession();
        assertNotNull("session must start without notification permission", session);
        assertScales(0.5f);

        SessionController restore = SessionRuntime.controller(context);
        try {
            restore.restoreSession(session.id);
        } finally {
            restore.close();
        }
        assertScales(1.0f);
    }

    @Test
    public void overdueSessionTransitionsHomeCardToPendingWhileOpen() {
        Profile profile = seedUsbProfile();
        SessionController sessions = SessionRuntime.controller(context);
        try {
            sessions.startSession(profile, 2_000L, SchedulingMode.EXACT);
        } finally {
            sessions.close();
        }

        launch();

        // The deadline passes while Home stays open; no alarm is delivered here.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3));

        assertEquals(activity.getString(R.string.dg_lcd_timer_expired),
                ((TextView) activity.findViewById(R.id.lcd_timer_state)).getText().toString());
        assertEquals(activity.getString(R.string.dg_timer_pending),
                ((TextView) activity.findViewById(R.id.timer_value)).getText().toString());
        assertEquals(activity.getString(R.string.dg_timer_hint_pending),
                ((TextView) activity.findViewById(R.id.timer_hint)).getText().toString());
        Session session = blockingSession();
        assertNotNull(session);
        assertEquals(SessionStatus.ACTIVE, session.status);
    }

    private Session startRunningSession(Profile profile, long durationMs) {
        SessionController sessions = SessionRuntime.controller(context);
        try {
            return sessions.startSession(profile, durationMs, SchedulingMode.EXACT);
        } finally {
            sessions.close();
        }
    }

    private static void runOnBackgroundThread(Runnable task) {
        Thread thread = new Thread(task, "summary-test");
        thread.start();
        try {
            thread.join(10_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    public void summaryResultAfterPauseIsDropped() {
        startRunningSession(seedUsbProfile(), 15L * 60_000L);
        launch();
        TextView timer = activity.findViewById(R.id.timer_value);
        String running = timer.getText().toString();

        QueueExecutor queue = new QueueExecutor();
        SessionUi.setExecutorForTesting(queue);
        context.sendBroadcast(new Intent(RefreshCenter.ACTION_REFRESH));
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, queue.queued.size());

        controller.pause();
        queue.runAll();
        shadowOf(Looper.getMainLooper()).idle();

        // The late background result neither updated the inactive Activity nor
        // re-armed the deadline update.
        assertEquals(running, timer.getText().toString());
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(16));
        assertEquals(running, timer.getText().toString());
    }

    @Test
    public void summaryResultAfterDestroyIsDropped() {
        Session started = startRunningSession(seedUsbProfile(), 15L * 60_000L);
        launch();
        TextView timer = activity.findViewById(R.id.timer_value);
        String running = timer.getText().toString();

        QueueExecutor queue = new QueueExecutor();
        SessionUi.setExecutorForTesting(queue);
        context.sendBroadcast(new Intent(RefreshCenter.ACTION_REFRESH));
        shadowOf(Looper.getMainLooper()).idle();

        controller.pause().stop().destroy();
        controller = null;

        // Persisted state changes while the request is in flight: an unguarded result
        // would now clear the card on the destroyed Activity.
        SessionController sessions = SessionRuntime.controller(context);
        try {
            sessions.restoreSession(started.id);
        } finally {
            sessions.close();
        }
        queue.runAll();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(running, timer.getText().toString());
    }

    @Test
    public void olderSummaryResultCannotOverwriteNewerRequest() {
        Profile first = seedUsbProfile();
        Session started = startRunningSession(first, 15L * 60_000L);
        launch();
        TextView subtitle = activity.findViewById(R.id.brand_subtitle);
        assertTrue(subtitle.getText().toString().contains(first.name));

        QueueExecutor queue = new QueueExecutor();
        SessionUi.setExecutorForTesting(queue);
        context.sendBroadcast(new Intent(RefreshCenter.ACTION_REFRESH));
        shadowOf(Looper.getMainLooper()).idle();
        context.sendBroadcast(new Intent(RefreshCenter.ACTION_REFRESH));
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2, queue.queued.size());
        Runnable older = queue.queued.get(0);
        Runnable newer = queue.queued.get(1);

        // The newer request reads and posts first, from a background thread so its UI
        // update stays queued on the main looper.
        runOnBackgroundThread(newer);

        // Persisted state changes before the older request finishes.
        SessionController sessions = SessionRuntime.controller(context);
        try {
            sessions.restoreSession(started.id);
            sessions.startSession(seedAnimationProfile(), 15L * 60_000L, SchedulingMode.EXACT);
        } finally {
            sessions.close();
        }

        runOnBackgroundThread(older);
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue("older request must not overwrite the newer card state",
                subtitle.getText().toString().contains(first.name));
        assertFalse(subtitle.getText().toString().contains("Animation Testing"));
    }
}

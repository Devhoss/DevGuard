package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.TextView;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.R;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.sessions.SchedulingMode;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionStatus;
import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowAlarmManager;

/**
 * Profiles start-dialog behavior: custom duration validation, and the exact-alarm
 * blocked state (Start disabled until the user grants access or chooses inexact).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ProfilesSessionStartTest {

    private static final String DB_NAME = "devguard.db";

    private Context context;
    private org.robolectric.android.controller.ActivityController<ProfilesActivity>
            profilesController;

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

    private static final class RejectingExecutor
            extends java.util.concurrent.AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            throw new java.util.concurrent.RejectedExecutionException("queue full (test)");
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
        Application app = RuntimeEnvironment.getApplication();
        context = app;
        context.deleteDatabase(DB_NAME);
        SessionUi.setExecutorForTesting(new SessionUiTestDirectExecutor());
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 1);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_WIRELESS, 0);
    }

    @After
    public void tearDown() {
        SessionUi.resetExecutorForTesting();
        context.deleteDatabase(DB_NAME);
    }

    /** Synchronous executor so any background start attempt completes inline. */
    private static final class SessionUiTestDirectExecutor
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

    private AlertDialog openStartDialog() {
        ProfilesActivity activity = Robolectric.buildActivity(ProfilesActivity.class)
                .create().start().resume().get();
        shadowOf(Looper.getMainLooper()).idle();
        View firstRow = activity.findViewById(R.id.profiles_list);
        assertTrue(firstRow instanceof android.view.ViewGroup);
        View timerButton = ((android.view.ViewGroup) firstRow).getChildAt(0)
                .findViewById(R.id.profile_action_timer);
        assertTrue("timer button must exist on seeded profile rows", timerButton != null);
        timerButton.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue("start dialog must show", dialog != null && dialog.isShowing());
        return dialog;
    }

    @Test
    public void invalidCustomDurationShowsErrorAndDoesNotStart() {
        AlertDialog dialog = openStartDialog();
        View decor = dialog.getWindow().getDecorView();
        ((RadioButton) decor.findViewById(R.id.session_dur_custom)).performClick();
        EditText custom = decor.findViewById(R.id.session_duration_custom_minutes);
        custom.setText("0");
        decor.findViewById(R.id.session_start_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(View.VISIBLE,
                decor.findViewById(R.id.session_duration_error).getVisibility());
        assertTrue("dialog stays open with the validation error", dialog.isShowing());
    }

    private ProfilesActivity launchProfiles() {
        profilesController = Robolectric.buildActivity(ProfilesActivity.class)
                .create().start().resume();
        ProfilesActivity activity = profilesController.get();
        shadowOf(Looper.getMainLooper()).idle();
        return activity;
    }

    private Session seedBlockingSession(SessionStatus targetStatus) {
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
                "p1", "Temp", requested, recovery, now, now + 900_000L, 900_000L,
                0L, 0L, SchedulingMode.EXACT);
        SessionStore store = new SessionStore(context);
        try {
            store.createSession(session);
            if (targetStatus != SessionStatus.PREPARING) {
                assertTrue(store.transitionStatus(session.id,
                        java.util.EnumSet.of(SessionStatus.PREPARING),
                        targetStatus, now));
            }
        } finally {
            store.close();
        }
        return session;
    }

    private View firstRowTimerButton(ProfilesActivity activity) {
        View list = activity.findViewById(R.id.profiles_list);
        View firstRow = ((android.view.ViewGroup) list).getChildAt(0);
        return firstRow.findViewById(R.id.profile_action_timer);
    }

    @Test
    public void sessionCardHidesTimerWhileActive() {
        seedBlockingSession(SessionStatus.PREPARING);
        ProfilesActivity activity = launchProfiles();
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_card_profiles).getVisibility());
        TextView summary = activity.findViewById(R.id.session_profiles_summary);
        assertTrue(summary.getText().toString().contains("Temp"));
        assertEquals(View.GONE, firstRowTimerButton(activity).getVisibility());
    }

    @Test
    public void sessionCardAbsentWithoutBlocker() {
        ProfilesActivity activity = launchProfiles();
        assertEquals(View.GONE,
                activity.findViewById(R.id.session_card_profiles).getVisibility());
        assertEquals(View.VISIBLE, firstRowTimerButton(activity).getVisibility());
    }

    @Test
    public void malformedBlockerShowsReviewCard() {
        Session seeded = seedBlockingSession(SessionStatus.PREPARING);
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath("devguard.db").getAbsolutePath(),
                null, SQLiteDatabase.OPEN_READWRITE);
        try {
            raw.execSQL("UPDATE sessions SET status = 'CORRUPT' WHERE id = ?",
                    new Object[]{seeded.id});
        } finally {
            raw.close();
        }
        ProfilesActivity activity = launchProfiles();
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_card_profiles).getVisibility());
        assertEquals(View.GONE, firstRowTimerButton(activity).getVisibility());
    }

    private void setAllScales(float value) {
        Settings.Global.putFloat(context.getContentResolver(), "window_animation_scale", value);
        Settings.Global.putFloat(context.getContentResolver(), "transition_animation_scale", value);
        Settings.Global.putFloat(context.getContentResolver(), "animator_duration_scale", value);
    }

    private ProfilesActivity startFirstProfileSession() {
        setAllScales(1.0f);
        AlarmManager alarmManager = (AlarmManager)
                context.getSystemService(Context.ALARM_SERVICE);
        shadowOf(alarmManager).setCanScheduleExactAlarms(true);
        ProfilesActivity activity = launchProfiles();
        firstRowTimerButton(activity).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        dialog.getWindow().getDecorView()
                .findViewById(R.id.session_start_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        return activity;
    }

    @Test
    public void rationaleNotNowMarksAskedWithoutSystemRequest() {
        ProfilesActivity activity = startFirstProfileSession();
        AlertDialog rationale = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(rationale != null && rationale.isShowing());
        rationale.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(SessionUi.notificationPermissionAsked(context));
        assertTrue(shadowOf(activity).getLastRequestedPermission() == null);
    }

    @Test
    public void rationaleEnableRequestsNotificationPermission() {
        ProfilesActivity activity = startFirstProfileSession();
        AlertDialog rationale = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(rationale != null && rationale.isShowing());
        rationale.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        org.robolectric.shadows.ShadowActivity.PermissionsRequest requested =
                shadowOf(activity).getLastRequestedPermission();
        assertTrue(requested != null && java.util.Arrays.asList(requested.requestedPermissions)
                .contains(Manifest.permission.POST_NOTIFICATIONS));
    }

    @Test
    public void rejectedBlockerReadFailsClosedWithCardAndHiddenTimers() {
        ProfilesActivity activity = launchProfiles();
        assertEquals(View.GONE,
                activity.findViewById(R.id.session_card_profiles).getVisibility());
        SessionUi.setExecutorForTesting(new RejectingExecutor());
        try {
            profilesController.pause().resume();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(View.VISIBLE,
                    activity.findViewById(R.id.session_card_profiles).getVisibility());
            TextView detail = activity.findViewById(R.id.session_profiles_detail);
            assertEquals(activity.getString(R.string.session_op_failed),
                    detail.getText().toString());
            assertEquals(View.GONE, firstRowTimerButton(activity).getVisibility());
        } finally {
            SessionUi.resetExecutorForTesting();
        }
    }

    @Test
    public void destroyWhileBlockerReadQueuedDoesNotCrashOrApply() {
        QueueExecutor queue = new QueueExecutor();
        SessionUi.setExecutorForTesting(queue);
        try {
            ProfilesActivity activity = launchProfiles();
            assertFalse(queue.queued.isEmpty());
            profilesController.destroy();
            queue.runAll();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(activity.isDestroyed());
        } finally {
            SessionUi.resetExecutorForTesting();
        }
    }

    @Test
    public void activePartialCardDistinguishesPartialApplication() {
        seedBlockingSession(SessionStatus.ACTIVE_PARTIAL);
        ProfilesActivity activity = launchProfiles();
        TextView summary = activity.findViewById(R.id.session_profiles_summary);
        assertTrue(summary.getText().toString().contains("partly applied"));
        assertEquals(View.GONE, firstRowTimerButton(activity).getVisibility());
    }

    @Test
    public void exactBlockedDisablesStartUntilInexactChosen() {
        AlarmManager alarmManager = (AlarmManager)
                context.getSystemService(Context.ALARM_SERVICE);
        ShadowAlarmManager shadowAlarmManager = shadowOf(alarmManager);
        shadowAlarmManager.setCanScheduleExactAlarms(false);
        try {
            AlertDialog dialog = openStartDialog();
            View decor = dialog.getWindow().getDecorView();
            TextView start = decor.findViewById(R.id.session_start_confirm);
            assertFalse("Start must be blocked while exact chosen but unavailable",
                    start.isEnabled());
            assertEquals(View.VISIBLE,
                    decor.findViewById(R.id.session_exact_warning).getVisibility());

            ((RadioButton) decor.findViewById(R.id.session_sched_inexact)).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue("choosing inexact re-enables Start with disclosure",
                    start.isEnabled());
            assertEquals(View.VISIBLE,
                    decor.findViewById(R.id.session_inexact_disclosure).getVisibility());
        } finally {
            shadowAlarmManager.setCanScheduleExactAlarms(true);
        }
    }
}

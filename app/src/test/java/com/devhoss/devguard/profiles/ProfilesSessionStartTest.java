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
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.TextView;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.R;
import com.devhoss.devguard.sessions.SessionUi;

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

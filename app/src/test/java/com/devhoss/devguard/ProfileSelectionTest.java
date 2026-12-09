package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.os.Looper;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.profiles.Profile;
import com.devhoss.devguard.profiles.ProfileStore;
import com.devhoss.devguard.profiles.SessionStore;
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
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

/** Home profile selection: visible feedback, durable persistence and no side effects. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ProfileSelectionTest {

    private static final String DB_NAME = "devguard.db";
    private static final String PREFS = "devguard_state";

    private Application application;
    private Context context;
    private ActivityController<MainActivity> controller;
    private MainActivity activity;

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
        Settings.Global.putFloat(
                context.getContentResolver(), "window_animation_scale", 1.0f);
        Settings.Global.putFloat(
                context.getContentResolver(), "transition_animation_scale", 1.0f);
        Settings.Global.putFloat(
                context.getContentResolver(), "animator_duration_scale", 1.0f);
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        shadowOf(alarms).setCanScheduleExactAlarms(true);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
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

    private Profile createProfile(String name, EnvironmentConfig config) {
        ProfileStore store = new ProfileStore(context);
        try {
            return store.createProfile(Profile.createNew(name, "", config));
        } finally {
            store.close();
        }
    }

    private void selectProfile(String name) {
        activity.findViewById(R.id.profile_selector).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        LinearLayout list = dialog.findViewById(R.id.profile_picker_list);
        TextView row = findText(list, name);
        assertNotNull("Missing picker row " + name, row);
        row.performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static TextView findText(android.view.View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) {
            return (TextView) root;
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private String subtitle() {
        return ((TextView) activity.findViewById(R.id.brand_subtitle)).getText().toString();
    }

    private String primaryAction() {
        return ((TextView) activity.findViewById(R.id.btn_start_session)).getText().toString();
    }

    private String timerHint() {
        return ((TextView) activity.findViewById(R.id.timer_hint)).getText().toString();
    }

    @Test
    public void selectionUpdatesHeaderAndReadinessState() {
        createProfile("Alpha", EnvironmentConfig.builder().build());
        createProfile("Beta", EnvironmentConfig.builder().build());
        launch();

        assertEquals(activity.getString(R.string.dg_profile_select), subtitle());
        assertEquals(activity.getString(R.string.dg_select_profile_action), primaryAction());

        selectProfile("Beta");
        assertEquals(activity.getString(R.string.dg_profile_selected, "Beta"), subtitle());
        assertEquals(activity.getString(R.string.dg_start_session), primaryAction());
        assertEquals(activity.getString(R.string.dg_timer_hint_duration), timerHint());

        selectProfile("Alpha");
        assertEquals(activity.getString(R.string.dg_profile_selected, "Alpha"), subtitle());
    }

    @Test
    public void selectionAloneDoesNotChangeAndroidSettings() {
        createProfile("USB Profile", EnvironmentConfig.builder()
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build());
        createProfile("Other", EnvironmentConfig.builder().build());
        launch();
        selectProfile("USB Profile");

        assertEquals(0, Settings.Global.getInt(
                context.getContentResolver(), DevSettings.KEY_USB, -1));
        assertEquals(1.0f, Settings.Global.getFloat(
                context.getContentResolver(), "window_animation_scale", -1f), 0.001f);
    }

    @Test
    public void selectionSurvivesFreshProcessLaunch() {
        createProfile("Alpha", EnvironmentConfig.builder().build());
        Profile beta = createProfile("Beta", EnvironmentConfig.builder().build());
        launch();
        selectProfile("Beta");
        assertEquals(beta.id, ProfileSelection.load(context));

        controller.pause().stop().destroy();
        controller = null;
        launch();

        assertEquals(activity.getString(R.string.dg_profile_selected, "Beta"), subtitle());
        assertEquals(beta.id, ProfileSelection.load(context));
        assertNull("restoring a selection must not start a session", blockingSessionId());
    }

    private String blockingSessionId() {
        SessionStore store = new SessionStore(context);
        try {
            return store.findBlockingSessionId();
        } finally {
            store.close();
        }
    }

    @Test
    public void deletedProfileClearsSavedSelection() {
        createProfile("Alpha", EnvironmentConfig.builder().build());
        Profile beta = createProfile("Beta", EnvironmentConfig.builder().build());
        launch();
        selectProfile("Beta");
        assertEquals(beta.id, ProfileSelection.load(context));

        ProfileStore store = new ProfileStore(context);
        try {
            store.deleteProfile(beta.id);
        } finally {
            store.close();
        }
        controller.pause().resume();
        shadowOf(Looper.getMainLooper()).idle();

        assertNull(ProfileSelection.load(context));
        assertEquals(activity.getString(R.string.dg_profile_selected, "Alpha"), subtitle());
    }

    @Test
    public void multipleProfilesWithoutSavedSelectionRequireChoice() {
        createProfile("Alpha", EnvironmentConfig.builder().build());
        createProfile("Beta", EnvironmentConfig.builder().build());
        launch();

        assertNull(ProfileSelection.load(context));
        assertEquals(activity.getString(R.string.dg_profile_select), subtitle());
        assertEquals(activity.getString(R.string.dg_select_profile_action), primaryAction());
    }

    @Test
    public void singleProfileStillAutoSelectsWithoutPersisting() {
        createProfile("Only", EnvironmentConfig.builder().build());
        launch();

        assertEquals(activity.getString(R.string.dg_profile_selected, "Only"), subtitle());
        assertNull(ProfileSelection.load(context));
    }

    @Test
    public void renamedProfileShowsItsCurrentName() {
        createProfile("Alpha", EnvironmentConfig.builder().build());
        Profile beta = createProfile("Beta", EnvironmentConfig.builder().build());
        launch();
        selectProfile("Beta");

        ProfileStore store = new ProfileStore(context);
        try {
            store.updateProfile(beta.withEdits(
                    "Beta Renamed", beta.description, beta.config));
        } finally {
            store.close();
        }
        controller.pause().resume();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(activity.getString(R.string.dg_profile_selected, "Beta Renamed"),
                subtitle());
        assertEquals(beta.id, ProfileSelection.load(context));
        assertFalse(subtitle().contains("Beta ›"));
    }
}

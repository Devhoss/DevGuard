package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.R;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.sessions.SchedulingMode;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionActivity;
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
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.util.List;

/** DG-01 Profiles: card states, empty quick-start, apply overlays and session recovery card. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ProfilesRedesignTest {

    private Application application;
    private Context context;
    private ActivityController<ProfilesActivity> controller;
    private ProfilesActivity activity;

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
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
        context.getSharedPreferences("devguard_state", Context.MODE_PRIVATE)
                .edit().clear().commit();
        SessionUi.setExecutorForTesting(new DirectExecutor());
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_WIRELESS, 0);
        Settings.Global.putFloat(context.getContentResolver(), "window_animation_scale", 1.0f);
        Settings.Global.putFloat(context.getContentResolver(), "transition_animation_scale", 1.0f);
        Settings.Global.putFloat(context.getContentResolver(), "animator_duration_scale", 1.0f);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
        }
        SessionUi.resetExecutorForTesting();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
        context.getSharedPreferences("devguard_state", Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    private ProfilesActivity launch() {
        controller = Robolectric.buildActivity(ProfilesActivity.class)
                .create().start().resume();
        activity = controller.get();
        shadowOf(Looper.getMainLooper()).idle();
        return activity;
    }

    private void resume() {
        controller.pause().resume();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private ProfileStore store() {
        return new ProfileStore(context);
    }

    private void deleteAllProfiles() {
        ProfileStore store = store();
        try {
            for (Profile profile : store.listProfiles()) {
                store.deleteProfile(profile.id);
            }
        } finally {
            store.close();
        }
        resume();
    }

    private View rowFor(String name) {
        LinearLayout list = activity.findViewById(R.id.profiles_list);
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            TextView title = row.findViewById(R.id.profile_name);
            if (title != null && name.contentEquals(title.getText())) {
                return row;
            }
        }
        return null;
    }

    private static TextView findText(View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) {
            return (TextView) root;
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

    private static View findByTag(View root, String tag) {
        if (tag.equals(root.getTag())) {
            return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByTag(group.getChildAt(i), tag);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private void makeEmpty() {
        launch();
        deleteAllProfiles();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.profiles_empty).getVisibility());
    }

    private Dialog latestDialog() {
        return ShadowDialog.getLatestDialog();
    }

    @Test
    public void countSlotsAndStatusIndicators() {
        Settings.Global.putFloat(context.getContentResolver(), "window_animation_scale", 0.5f);
        Settings.Global.putFloat(context.getContentResolver(), "transition_animation_scale", 0.5f);
        Settings.Global.putFloat(context.getContentResolver(), "animator_duration_scale", 0.5f);
        launch();

        TextView count = activity.findViewById(R.id.profiles_count);
        assertEquals(activity.getString(R.string.profiles_count, 3, 17),
                count.getText().toString());

        View row = rowFor(ProfileTemplates.ANIMATION_TESTING_NAME);
        assertNotNull(row);
        TextView state = row.findViewById(R.id.profile_state);
        assertEquals(activity.getString(R.string.dg_state_applied),
                state.getText().toString());
        assertNotNull(row.findViewById(R.id.profile_led).getBackground());
    }

    @Test
    public void emptyStateShowsLcdAndQuickStart() {
        makeEmpty();
        TextView used = activity.findViewById(R.id.profiles_empty_used);
        assertEquals(activity.getString(R.string.dg_slots_used, 0), used.getText().toString());
        LinearLayout quick = activity.findViewById(R.id.profiles_quick_list);
        assertEquals(3, quick.getChildCount());
    }

    @Test
    public void individualTemplateAddWorks() {
        makeEmpty();
        View add = findByTag(activity.findViewById(R.id.profiles_quick_list),
                ProfileTemplates.USB_DEVELOPMENT_NAME);
        assertNotNull(add);
        add.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        ProfileStore store = store();
        try {
            List<Profile> saved = store.listProfiles();
            assertEquals(1, saved.size());
            assertEquals(ProfileTemplates.USB_DEVELOPMENT_NAME, saved.get(0).name);
        } finally {
            store.close();
        }
        assertEquals(View.GONE, activity.findViewById(R.id.profiles_empty).getVisibility());
    }

    @Test
    public void alreadySavedTemplateIsRejected() {
        makeEmpty();
        ProfileStore store = store();
        try {
            store.createProfile(ProfileTemplates.usbDevelopment(System.currentTimeMillis()));
        } finally {
            store.close();
        }
        View add = findByTag(activity.findViewById(R.id.profiles_quick_list),
                ProfileTemplates.USB_DEVELOPMENT_NAME);
        add.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertNotNull(ShadowToast.getTextOfLatestToast());
        store = store();
        try {
            int matches = 0;
            for (Profile profile : store.listProfiles()) {
                if (profile.name.equals(ProfileTemplates.USB_DEVELOPMENT_NAME)) {
                    matches++;
                }
            }
            assertEquals(1, matches);
        } finally {
            store.close();
        }
    }

    @Test
    public void profileLimitIsReported() {
        makeEmpty();
        ProfileStore store = store();
        try {
            for (int i = 0; i < ProfileStore.MAX_PROFILES; i++) {
                store.createProfile(Profile.createNew(
                        "Limit " + i, "", EnvironmentConfig.builder().build()));
            }
        } finally {
            store.close();
        }
        View add = findByTag(activity.findViewById(R.id.profiles_quick_list),
                ProfileTemplates.USB_DEVELOPMENT_NAME);
        add.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertNotNull(ShadowToast.getTextOfLatestToast());
        store = store();
        try {
            assertEquals(ProfileStore.MAX_PROFILES, store.listProfiles().size());
        } finally {
            store.close();
        }
    }

    @Test
    public void applyConfirmationCanBeCancelled() {
        launch();
        View row = rowFor(ProfileTemplates.ANIMATION_TESTING_NAME);
        row.findViewById(R.id.profile_action_apply).performClick();
        Dialog dialog = latestDialog();
        assertTrue(dialog.isShowing());
        dialog.findViewById(R.id.apply_cancel).performClick();
        assertFalse(dialog.isShowing());
        assertEquals(1.0f, Settings.Global.getFloat(
                context.getContentResolver(), "window_animation_scale", -1f), 0.001f);
    }

    @Test
    public void successfulApplyShowsResult() {
        launch();
        View row = rowFor(ProfileTemplates.ANIMATION_TESTING_NAME);
        row.findViewById(R.id.profile_action_apply).performClick();
        latestDialog().findViewById(R.id.apply_confirm).performClick();

        Dialog result = latestDialog();
        assertTrue(result.isShowing());
        TextView title = result.findViewById(R.id.result_title);
        assertEquals(activity.getString(R.string.dg_apply_result_applied),
                title.getText().toString());
        TextView summary = result.findViewById(R.id.result_summary);
        assertEquals(activity.getString(R.string.dg_apply_summary, 3, 3),
                summary.getText().toString());
        assertEquals(0.5f, Settings.Global.getFloat(
                context.getContentResolver(), "window_animation_scale", -1f), 0.001f);
    }

    @Test
    public void partialApplyShowsFailedSetting() {
        ProfileStore store = store();
        try {
            EnvironmentConfig config = EnvironmentConfig.builder()
                    .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                    .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                    .build();
            store.createProfile(Profile.createNew("Partial Test", "", config));
        } finally {
            store.close();
        }
        launch();
        View row = rowFor("Partial Test");
        assertNotNull(row);
        row.findViewById(R.id.profile_action_apply).performClick();
        latestDialog().findViewById(R.id.apply_confirm).performClick();

        Dialog result = latestDialog();
        TextView title = result.findViewById(R.id.result_title);
        assertEquals(activity.getString(R.string.dg_apply_result_partial),
                title.getText().toString());
        assertNotNull(findText(result.findViewById(R.id.result_lines_container),
                activity.getString(R.string.dg_result_status_failed)));
        assertEquals(0.5f, Settings.Global.getFloat(
                context.getContentResolver(), "window_animation_scale", -1f), 0.001f);
    }

    @Test
    public void duplicateAndDeleteActions() {
        launch();
        View row = rowFor(ProfileTemplates.USB_DEVELOPMENT_NAME);
        row.findViewById(R.id.profile_action_duplicate).performClick();
        android.app.AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        EditText input = findEditText(dialog.getWindow().getDecorView());
        assertNotNull(input);
        input.setText("USB Copy");
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertNotNull(rowFor("USB Copy"));
        rowFor("USB Copy").findViewById(R.id.profile_action_delete).performClick();
        android.app.AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(rowFor("USB Copy"));
    }

    private static EditText findEditText(View root) {
        if (root instanceof EditText) {
            return (EditText) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = findEditText(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @Test
    public void sessionCardVisibilityAndNavigation() {
        seedBlockingSession();
        launch();
        View card = activity.findViewById(R.id.session_card_profiles);
        assertEquals(View.VISIBLE, card.getVisibility());
        activity.findViewById(R.id.session_profiles_manage).performClick();
        Intent next = shadowOf(activity).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(SessionActivity.class.getName(),
                next.getComponent().getClassName());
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
    public void profileRowsHaveNoSessionTimerAction() {
        launch();
        View row = rowFor(ProfileTemplates.USB_DEVELOPMENT_NAME);
        GridLayout actions = row.findViewById(R.id.profile_actions);
        for (int i = 0; i < actions.getChildCount(); i++) {
            View child = actions.getChildAt(i);
            if (child instanceof TextView) {
                assertFalse("Timer must not return to Profiles",
                        "Timer".contentEquals(((TextView) child).getText()));
            }
        }
    }
}

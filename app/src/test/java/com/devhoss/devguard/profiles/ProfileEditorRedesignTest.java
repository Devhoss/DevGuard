package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.devhoss.devguard.R;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;
import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.ui.DgTheme;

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

import java.util.List;

/** DG-01 editor: identity, tri-state controls, preview, discard and persistence. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ProfileEditorRedesignTest {

    private Application application;
    private Context context;
    private ActivityController<ProfileEditorActivity> controller;
    private ProfileEditorActivity activity;
    private ActivityController<ProfilesActivity> profilesController;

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
        Settings.Global.putFloat(
                context.getContentResolver(), "window_animation_scale", 1.0f);
        Settings.Global.putFloat(
                context.getContentResolver(), "transition_animation_scale", 1.0f);
        Settings.Global.putFloat(
                context.getContentResolver(), "animator_duration_scale", 1.0f);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
        }
        if (profilesController != null) {
            profilesController.destroy();
        }
        SessionUi.resetExecutorForTesting();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
        context.getSharedPreferences("devguard_state", Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    private Intent newIntent() {
        return new Intent(application, ProfileEditorActivity.class);
    }

    private Intent editIntent(String id) {
        return newIntent().putExtra(ProfileEditorActivity.EXTRA_PROFILE_ID, id);
    }

    private ProfileEditorActivity launch(Intent intent) {
        controller = Robolectric.buildActivity(ProfileEditorActivity.class, intent)
                .create().start().resume();
        activity = controller.get();
        shadowOf(Looper.getMainLooper()).idle();
        return activity;
    }

    private ProfileStore store() {
        return new ProfileStore(context);
    }

    private Profile createStored(String name, EnvironmentConfig config) {
        ProfileStore store = store();
        try {
            return store.createProfile(Profile.createNew(name, "", config));
        } finally {
            store.close();
        }
    }

    private static EnvironmentConfig config(Object... pairs) {
        EnvironmentConfig.Builder builder = EnvironmentConfig.builder();
        for (int i = 0; i < pairs.length; i += 2) {
            SettingId id = (SettingId) pairs[i];
            Object value = pairs[i + 1];
            builder.put(id, value instanceof Boolean
                    ? SettingValue.ofBoolean((Boolean) value)
                    : SettingValue.ofFloat((Float) value));
        }
        return builder.build();
    }

    private EditText nameField() {
        return activity.findViewById(R.id.editor_name);
    }

    private EditText descriptionField() {
        return activity.findViewById(R.id.editor_description);
    }

    private TextView segment(SettingId id, int index) {
        View found = findByTag(activity.findViewById(R.id.editor_root),
                "segment:" + id.name() + ":" + index);
        assertNotNull("Missing segment " + id + " #" + index, found);
        return (TextView) found;
    }

    private void clickSegment(SettingId id, int index) {
        segment(id, index).performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private boolean isActive(SettingId id, int index) {
        return segment(id, index).getCurrentTextColor() == DgTheme.ACCENT_INK;
    }

    private void clickSave() {
        activity.findViewById(R.id.btn_editor_save).performClick();
        shadowOf(Looper.getMainLooper()).idle();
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

    private String previewText() {
        return ((TextView) activity.findViewById(R.id.editor_preview)).getText().toString();
    }

    private int profileCount() {
        ProfileStore store = store();
        try {
            return store.countProfiles();
        } finally {
            store.close();
        }
    }

    private Profile stored(String id) {
        ProfileStore store = store();
        try {
            return store.getProfile(id);
        } finally {
            store.close();
        }
    }

    @Test
    public void createProfileWithValidValues() {
        launch(newIntent());
        nameField().setText("My Profile");
        descriptionField().setText("A description");
        clickSegment(SettingId.USB_DEBUGGING, 1);
        clickSegment(SettingId.WINDOW_ANIMATION_SCALE, 2); // 0.5x
        clickSave();

        assertTrue(activity.isFinishing());
        ProfileStore store = store();
        try {
            List<Profile> saved = store.listProfiles();
            assertEquals(1, saved.size());
            Profile profile = saved.get(0);
            assertEquals("My Profile", profile.name);
            assertEquals("A description", profile.description);
            assertEquals(SettingValue.ofBoolean(true).asBoolean(),
                    profile.config.value(SettingId.USB_DEBUGGING).asBoolean());
            assertEquals(0.5f,
                    profile.config.value(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.001f);
            assertNull(profile.config.value(SettingId.DEVELOPER_OPTIONS));
        } finally {
            store.close();
        }
    }

    @Test
    public void editPreservesIdAndCreationTime() {
        Profile original = createStored("Original",
                config(SettingId.USB_DEBUGGING, true));
        long createdAt = original.createdAt;

        launch(editIntent(original.id));
        assertEquals("Original", nameField().getText().toString());
        nameField().setText("Renamed");
        clickSegment(SettingId.USB_DEBUGGING, 0);
        clickSegment(SettingId.DEVELOPER_OPTIONS, 1);
        clickSave();

        assertTrue(activity.isFinishing());
        Profile updated = stored(original.id);
        assertNotNull(updated);
        assertEquals("Renamed", updated.name);
        assertEquals(createdAt, updated.createdAt);
        assertTrue(updated.updatedAt >= createdAt);
        assertNull(updated.config.value(SettingId.USB_DEBUGGING));
        assertTrue(updated.config.value(SettingId.DEVELOPER_OPTIONS).asBoolean());
    }

    @Test
    public void nameValidationHandlesEmptyDuplicateAndLength() {
        launch(newIntent());
        clickSave();
        TextView error = activity.findViewById(R.id.editor_name_error);
        assertEquals(View.VISIBLE, error.getVisibility());
        assertEquals(activity.getString(R.string.profile_name_empty), error.getText().toString());
        assertEquals(0, profileCount());

        nameField().setText("x".repeat(120));
        assertEquals(ProfileStore.MAX_NAME_LENGTH, nameField().getText().length());

        createStored("Taken", EnvironmentConfig.builder().build());
        nameField().setText("  taken  ");
        clickSave();
        assertEquals(activity.getString(R.string.profile_name_taken), error.getText().toString());
        assertEquals(1, profileCount());
        assertFalse(activity.isFinishing());
    }

    @Test
    public void nameIsTrimmedOnSave() {
        launch(newIntent());
        nameField().setText("  Trimmed  ");
        clickSave();

        ProfileStore store = store();
        try {
            assertEquals("Trimmed", store.listProfiles().get(0).name);
        } finally {
            store.close();
        }
    }

    @Test
    public void descriptionIsCappedAtLimit() {
        launch(newIntent());
        descriptionField().setText("d".repeat(260));
        assertEquals(ProfileStore.MAX_DESCRIPTION_LENGTH,
                descriptionField().getText().length());
    }

    @Test
    public void booleanSelectionsPreserveUnchanged() {
        Profile original = createStored("Booleans", config(
                SettingId.DEVELOPER_OPTIONS, false,
                SettingId.USB_DEBUGGING, true));
        launch(editIntent(original.id));

        assertTrue(isActive(SettingId.USB_DEBUGGING, 1));
        assertTrue(isActive(SettingId.DEVELOPER_OPTIONS, 2));
        assertTrue(isActive(SettingId.WIRELESS_DEBUGGING, 0));

        clickSegment(SettingId.DEVELOPER_OPTIONS, 1);
        clickSegment(SettingId.USB_DEBUGGING, 0);
        clickSave();

        Profile updated = stored(original.id);
        assertTrue(updated.config.value(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertNull(updated.config.value(SettingId.USB_DEBUGGING));
        assertNull(updated.config.value(SettingId.WIRELESS_DEBUGGING));
    }

    @Test
    public void animationPresetsAndCustomValueRoundTrip() {
        Profile original = createStored("Custom scale",
                config(SettingId.WINDOW_ANIMATION_SCALE, 0.75f));
        launch(editIntent(original.id));

        // Presets [0, 0.5, 1, 1.5, 2] plus the stored 0.75, sorted.
        assertEquals("0.75×", segment(SettingId.WINDOW_ANIMATION_SCALE, 3).getText());
        clickSegment(SettingId.WINDOW_ANIMATION_SCALE, 5); // 1.5x
        clickSegment(SettingId.TRANSITION_ANIMATION_SCALE, 0); // unchanged
        clickSave();

        Profile updated = stored(original.id);
        assertEquals(1.5f,
                updated.config.value(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.001f);
        assertNull(updated.config.value(SettingId.TRANSITION_ANIMATION_SCALE));
    }

    @Test
    @Config(sdk = 29)
    public void unsupportedSettingIsExplained() {
        launch(newIntent());
        View row = findByTag(activity.findViewById(R.id.editor_root),
                "field:" + SettingId.WIRELESS_DEBUGGING.name());
        assertNotNull(row);
        assertNotNull(findText(row, activity.getString(R.string.wifi_requires_android11)));

        clickSegment(SettingId.WIRELESS_DEBUGGING, 1);
        assertTrue(previewText().contains(activity.getString(R.string.preview_unsupported)));
    }

    @Test
    public void developerOptionsAndDebuggingStayIndependent() {
        launch(newIntent());
        nameField().setText("Independent");
        clickSegment(SettingId.USB_DEBUGGING, 1);
        clickSave();

        ProfileStore store = store();
        String id;
        try {
            Profile saved = store.listProfiles().get(0);
            id = saved.id;
            assertNull(saved.config.value(SettingId.DEVELOPER_OPTIONS));
        } finally {
            store.close();
        }

        launch(editIntent(id));
        clickSegment(SettingId.DEVELOPER_OPTIONS, 1);
        clickSave();

        Profile updated = stored(id);
        assertTrue(updated.config.value(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertTrue(updated.config.value(SettingId.USB_DEBUGGING).asBoolean());
    }

    @Test
    public void previewUpdatesWhenValuesChange() {
        launch(newIntent());
        assertEquals(activity.getString(R.string.preview_nothing_requested), previewText());

        clickSegment(SettingId.USB_DEBUGGING, 1);
        assertTrue(previewText().contains(activity.getString(R.string.usb_title)));
        assertTrue(previewText().contains(activity.getString(R.string.preview_will_change)));

        clickSegment(SettingId.USB_DEBUGGING, 0);
        assertEquals(activity.getString(R.string.preview_nothing_requested), previewText());
    }

    @Test
    public void saveDoesNotWriteAndroidSettings() {
        launch(newIntent());
        nameField().setText("Stored only");
        clickSegment(SettingId.WINDOW_ANIMATION_SCALE, 2); // 0.5x
        clickSave();

        assertEquals(1.0f, Settings.Global.getFloat(
                context.getContentResolver(), "window_animation_scale", -1f), 0.001f);
        ProfileStore store = store();
        try {
            assertEquals(0.5f, store.listProfiles().get(0).config
                    .value(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.001f);
        } finally {
            store.close();
        }
    }

    @Test
    public void cancelWithoutEditsFinishes() {
        launch(newIntent());
        activity.findViewById(R.id.btn_editor_cancel).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue(activity.isFinishing());
        assertNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void cancelWithEditsRequiresDiscardConfirmation() {
        launch(newIntent());
        nameField().setText("Dirty");

        activity.findViewById(R.id.btn_editor_cancel).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertFalse(activity.isFinishing());

        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(activity.isFinishing());

        activity.findViewById(R.id.btn_editor_cancel).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        ShadowAlertDialog.getLatestAlertDialog()
                .getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(activity.isFinishing());
    }

    @Test
    public void invalidSavePersistsNothing() {
        createStored("Taken", EnvironmentConfig.builder().build());
        launch(newIntent());
        nameField().setText("TAKEN");
        clickSave();

        assertEquals(1, profileCount());
        assertFalse(activity.isFinishing());
        TextView error = activity.findViewById(R.id.editor_name_error);
        assertEquals(activity.getString(R.string.profile_name_taken), error.getText().toString());
    }

    @Test
    public void repeatedSaveDoesNotDuplicate() {
        launch(newIntent());
        nameField().setText("Once");
        View save = activity.findViewById(R.id.btn_editor_save);
        save.performClick();
        save.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, profileCount());
    }

    @Test
    public void returningToProfilesRefreshesList() {
        profilesController = Robolectric.buildActivity(ProfilesActivity.class)
                .create().start().resume();
        ProfilesActivity profiles = profilesController.get();
        shadowOf(Looper.getMainLooper()).idle();

        profiles.findViewById(R.id.btn_new_profile).performClick();
        Intent next = shadowOf(profiles).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(ProfileEditorActivity.class.getName(),
                next.getComponent().getClassName());

        launch(next);
        nameField().setText("From Editor");
        clickSave();

        profilesController.pause().resume();
        shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(rowFor(profiles, "From Editor"));
    }

    private static View rowFor(ProfilesActivity profiles, String name) {
        LinearLayout list = profiles.findViewById(R.id.profiles_list);
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            TextView title = row.findViewById(R.id.profile_name);
            if (title != null && name.contentEquals(title.getText())) {
                return row;
            }
        }
        return null;
    }
}

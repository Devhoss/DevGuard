package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Dialog;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.ui.DgTheme;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

/** DG-01 Settings: theme, widget surface, rim, and the existing action rows. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SettingsRedesignTest {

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

    private Dialog openSettings() {
        activity.findViewById(R.id.btn_settings).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        return ShadowDialog.getLatestDialog();
    }

    private boolean isActive(TextView segment) {
        return segment.getCurrentTextColor() == DgTheme.ACCENT_INK;
    }

    @Test
    public void allThreeThemeModesShowCorrectSelection() {
        int[] modes = {ThemeHelper.MODE_SYSTEM, ThemeHelper.MODE_LIGHT, ThemeHelper.MODE_DARK};
        int[] segmentIds = {R.id.theme_system, R.id.theme_light, R.id.theme_dark};
        for (int i = 0; i < modes.length; i++) {
            ThemeHelper.setMode(context, modes[i]);
            launch();
            Dialog dialog = openSettings();
            for (int j = 0; j < segmentIds.length; j++) {
                TextView segment = dialog.findViewById(segmentIds[j]);
                assertEquals("mode " + modes[i] + " segment " + j,
                        i == j, isActive(segment));
            }
            controller.destroy();
            controller = null;
        }
    }

    @Test
    public void selectingThemePersistsExistingPreference() {
        ThemeHelper.setMode(context, ThemeHelper.MODE_SYSTEM);
        WidgetSurface.setMaterial(context, WidgetSurface.MATERIAL_CLEAR);
        WidgetSurface.setSpecularRim(context, false);
        launch();
        Dialog dialog = openSettings();
        dialog.findViewById(R.id.theme_dark).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(ThemeHelper.MODE_DARK, ThemeHelper.getMode(context));
        assertEquals(WidgetSurface.MATERIAL_CLEAR, WidgetSurface.getMaterial(context));
        assertFalse(WidgetSurface.hasSpecularRim(context));
        assertFalse(dialog.isShowing());
    }

    @Test
    public void themeShortcutOnDashboardStillWorks() {
        ThemeHelper.setMode(context, ThemeHelper.MODE_LIGHT);
        launch();
        activity.findViewById(R.id.btn_theme).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(ThemeHelper.MODE_DARK, ThemeHelper.getMode(context));
    }

    @Test
    public void widgetSurfaceSelectionPersists() {
        launch();
        Dialog dialog = openSettings();
        assertEquals(WidgetSurface.MATERIAL_DEFAULT, WidgetSurface.getMaterial(context));
        assertTrue(isActive(dialog.findViewById(R.id.widget_surface_default)));

        dialog.findViewById(R.id.widget_surface_clear).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(WidgetSurface.MATERIAL_CLEAR, WidgetSurface.getMaterial(context));
        assertTrue(isActive(dialog.findViewById(R.id.widget_surface_clear)));

        dialog.findViewById(R.id.widget_surface_default).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(WidgetSurface.MATERIAL_DEFAULT, WidgetSurface.getMaterial(context));
        assertTrue(isActive(dialog.findViewById(R.id.widget_surface_default)));
    }

    @Test
    public void specularRimSelectionPersists() {
        launch();
        Dialog dialog = openSettings();
        Switch rim = dialog.findViewById(R.id.sw_specular);
        assertTrue(rim.isChecked());

        rim.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(WidgetSurface.hasSpecularRim(context));

        rim.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(WidgetSurface.hasSpecularRim(context));
    }

    @Test
    public void adbActionLaunchesSetup() {
        launch();
        openSettings().findViewById(R.id.action_adb).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Intent next = shadowOf(activity).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(SetupActivity.class.getName(), next.getComponent().getClassName());
    }

    @Test
    public void tileActionUsesPlatformRequestPath() {
        launch();
        Dialog dialog = openSettings();
        dialog.findViewById(R.id.action_tile).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertFalse(dialog.isShowing());
        // The platform request path must not fall back to the manual instructions.
        assertNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void widgetActionsUseExistingPinFlow() {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        shadowOf(manager).setRequestPinAppWidgetSupported(true);
        launch();
        int[] rows = {
                R.id.action_widget_pill,
                R.id.action_widget_compact,
                R.id.action_widget_expanded};
        for (int row : rows) {
            Dialog dialog = openSettings();
            dialog.findViewById(row).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(activity.getString(R.string.widget_pin_prompt),
                    ShadowToast.getTextOfLatestToast());
            assertFalse(dialog.isShowing());
        }
    }

    @Test
    public void reopeningSettingsReflectsStoredValues() {
        ThemeHelper.setMode(context, ThemeHelper.MODE_DARK);
        WidgetSurface.setMaterial(context, WidgetSurface.MATERIAL_CLEAR);
        WidgetSurface.setSpecularRim(context, false);
        launch();

        Dialog dialog = openSettings();
        assertTrue(isActive(dialog.findViewById(R.id.theme_dark)));
        assertTrue(isActive(dialog.findViewById(R.id.widget_surface_clear)));
        assertFalse(((Switch) dialog.findViewById(R.id.sw_specular)).isChecked());
    }

    @Test
    public void openingSettingsChangesNothing() throws Exception {
        ThemeHelper.setMode(context, ThemeHelper.MODE_LIGHT);
        WidgetSurface.setMaterial(context, WidgetSurface.MATERIAL_CLEAR);
        WidgetSurface.setSpecularRim(context, false);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt("snapshot_marker", 7).commit();
        launch();
        openSettings();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(ThemeHelper.MODE_LIGHT, ThemeHelper.getMode(context));
        assertEquals(WidgetSurface.MATERIAL_CLEAR, WidgetSurface.getMaterial(context));
        assertFalse(WidgetSurface.hasSpecularRim(context));
        assertEquals(7, context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt("snapshot_marker", -1));
        assertFalse(DialView.isTickSoundEnabled(context));
    }

    @Test
    public void knobSoundDefaultsOff() {
        launch();
        assertFalse(DialView.isTickSoundEnabled(context));
        assertFalse(((DialView) activity.findViewById(R.id.home_dial)).isTickSoundOn());
        openSettings();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(DialView.isTickSoundEnabled(context));
    }

    @Test
    public void knobSoundToggleUpdatesHomeDialAndPersists() {
        launch();
        Dialog dialog = openSettings();
        Switch sound = dialog.findViewById(R.id.sw_knob_sound);
        assertFalse(sound.isChecked());

        sound.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(DialView.isTickSoundEnabled(context));
        assertTrue(((DialView) activity.findViewById(R.id.home_dial)).isTickSoundOn());

        sound.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(DialView.isTickSoundEnabled(context));
        assertFalse(((DialView) activity.findViewById(R.id.home_dial)).isTickSoundOn());
    }

    @Test
    public void knobSoundSurvivesRecreationAndReopen() {
        DialView.setTickSoundEnabled(context, true);
        launch();
        assertTrue(((DialView) activity.findViewById(R.id.home_dial)).isTickSoundOn());

        controller.recreate();
        activity = controller.get();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(((DialView) activity.findViewById(R.id.home_dial)).isTickSoundOn());

        Dialog dialog = openSettings();
        assertTrue(((Switch) dialog.findViewById(R.id.sw_knob_sound)).isChecked());
    }

    @Test
    public void segmentedControlsExposeRadioSemantics() {
        ThemeHelper.setMode(context, ThemeHelper.MODE_DARK);
        WidgetSurface.setMaterial(context, WidgetSurface.MATERIAL_CLEAR);
        launch();
        Dialog dialog = openSettings();

        RadioButton dark = dialog.findViewById(R.id.theme_dark);
        assertTrue(dark.getParent() instanceof RadioGroup);
        AccessibilityNodeInfo darkNode = dark.createAccessibilityNodeInfo();
        assertNotNull(darkNode);
        assertEquals("android.widget.RadioButton", darkNode.getClassName().toString());
        assertTrue(darkNode.isCheckable());
        assertTrue(darkNode.isChecked());
        assertEquals(R.id.theme_dark,
                ((RadioGroup) dark.getParent()).getCheckedRadioButtonId());
        assertFalse(dialog.findViewById(R.id.theme_system)
                .createAccessibilityNodeInfo().isChecked());

        RadioButton clear = dialog.findViewById(R.id.widget_surface_clear);
        assertTrue(clear.getParent() instanceof RadioGroup);
        AccessibilityNodeInfo clearNode = clear.createAccessibilityNodeInfo();
        assertTrue(clearNode.isCheckable());
        assertTrue(clearNode.isChecked());
        assertFalse(dialog.findViewById(R.id.widget_surface_default)
                .createAccessibilityNodeInfo().isChecked());
    }

    @Test
    public void backAndSwitchesExposeAccessibleLabels() {
        launch();
        Dialog dialog = openSettings();

        View back = dialog.findViewById(R.id.btn_settings_back);
        assertEquals(activity.getString(R.string.dg_action_back), back.getContentDescription());
        assertEquals(activity.getString(R.string.dg_action_back),
                back.createAccessibilityNodeInfo().getContentDescription().toString());

        Switch rim = dialog.findViewById(R.id.sw_specular);
        assertEquals(activity.getString(R.string.settings_specular_rim),
                rim.getContentDescription());
        AccessibilityNodeInfo rimNode = rim.createAccessibilityNodeInfo();
        assertEquals(activity.getString(R.string.settings_specular_rim),
                rimNode.getContentDescription().toString());
        assertTrue(rimNode.isCheckable());
        assertTrue(rimNode.isChecked());

        rim.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(rim.createAccessibilityNodeInfo().isChecked());
    }

    @Test
    public void soundDescriptionUsesMutedToken() {
        launch();
        Dialog dialog = openSettings();
        TextView description = dialog.findViewById(R.id.settings_sound_desc);
        assertEquals(DgTheme.get(context).muted, description.getCurrentTextColor());
        TextView label = dialog.findViewById(R.id.settings_sound_label);
        assertEquals(DgTheme.get(context).ink, label.getCurrentTextColor());
    }
}

package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.provider.Settings;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.robolectric.Shadows.shadowOf;

/**
 * Provider-level coverage for {@link DevSettings#readBooleanSetting} under Robolectric
 * Settings shadows: a stored 1 is true, a stored 0 is a real false, an invalid stored
 * integer is unknown, and a key with no stored row is unknown — never a guessed false.
 * This is the branch pure JVM tests cannot reach (no Settings provider on the JVM);
 * it is shadow evidence, not device evidence (see docs/TESTING.md).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class DevSettingsReadRobolectricTest {

    private static final String MISSING_KEY = "devguard_missing_read_test_key";

    private Context context;

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        context = app;
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
    }

    private void putGlobal(String key, int value) {
        Settings.Global.putInt(context.getContentResolver(), key, value);
    }

    @Test
    public void storedOneReadsTrue() {
        putGlobal(DevSettings.KEY_USB, 1);
        assertEquals(Boolean.TRUE,
                DevSettings.readBooleanSetting(context, DevSettings.KEY_USB));
    }

    @Test
    public void storedZeroReadsFalseNotUnknown() {
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 0);
        assertEquals(Boolean.FALSE,
                DevSettings.readBooleanSetting(context, DevSettings.KEY_DEV_OPTIONS));
    }

    @Test
    public void invalidStoredValuesReadUnknown() {
        putGlobal(DevSettings.KEY_WIRELESS, 7);
        assertNull(DevSettings.readBooleanSetting(context, DevSettings.KEY_WIRELESS));
        putGlobal(DevSettings.KEY_WIRELESS, -1);
        assertNull(DevSettings.readBooleanSetting(context, DevSettings.KEY_WIRELESS));
    }

    @Test
    public void missingSettingReadsUnknownNotFalse() {
        // No row was ever written for this key: the throwing getInt overload must
        // surface SettingNotFoundException internally and map to null, not false.
        assertNull(DevSettings.readBooleanSetting(context, MISSING_KEY));
    }

    @Test
    public void storedFloatReadsExactValue() {
        Settings.Global.putFloat(context.getContentResolver(),
                "window_animation_scale", 0.75f);
        assertEquals(Float.valueOf(0.75f),
                DevSettings.readFloatSetting(context, "window_animation_scale"));
    }

    @Test
    public void missingFloatSettingReadsUnknown() {
        assertNull(DevSettings.readFloatSetting(context, MISSING_KEY));
    }

    @Test
    public void floatWriteRoundTripsExactValue() {
        DevSettings.Result result = DevSettings.writeFloatSetting(
                context, "window_animation_scale", 0.75f);
        assertEquals(DevSettings.Result.OK, result);
        assertEquals(Float.valueOf(0.75f),
                DevSettings.readFloatSetting(context, "window_animation_scale"));
    }

    @Test
    public void floatWriteOfZeroRoundTrips() {
        DevSettings.Result result = DevSettings.writeFloatSetting(
                context, "transition_animation_scale", 0.0f);
        assertEquals(DevSettings.Result.OK, result);
        assertEquals(Float.valueOf(0.0f),
                DevSettings.readFloatSetting(context, "transition_animation_scale"));
    }

    @Test
    public void floatWriteWithoutPermissionReportsMissingAndWritesNothing() {
        Settings.Global.putFloat(context.getContentResolver(),
                "animator_duration_scale", 1.0f);
        shadowOf((Application) context)
                .denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        DevSettings.Result result = DevSettings.writeFloatSetting(
                context, "animator_duration_scale", 0.5f);
        assertEquals(DevSettings.Result.MISSING_PERMISSION, result);
        assertEquals(Float.valueOf(1.0f),
                DevSettings.readFloatSetting(context, "animator_duration_scale"));
    }

    @Test
    public void floatWriteRejectedByFaultsReportsRejectedAndWritesNothing() {
        Settings.Global.putFloat(context.getContentResolver(),
                "window_animation_scale", 1.0f);
        Faults.setRejectedKeys(new String[]{"window_animation_scale"});
        try {
            DevSettings.Result result = DevSettings.writeFloatSetting(
                    context, "window_animation_scale", 0.5f);
            assertEquals(DevSettings.Result.REJECTED, result);
        } finally {
            Faults.setRejectedKeys(null);
        }
        assertEquals(Float.valueOf(1.0f),
                DevSettings.readFloatSetting(context, "window_animation_scale"));
    }
}

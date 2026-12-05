package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.provider.Settings;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.robolectric.Shadows.shadowOf;

/**
 * Legacy contract tests on the JVM (Robolectric shadows, not a device): the Safe Mode
 * snapshot capture-if-absent rule, a Safe -> Development round trip, no-snapshot restore
 * behavior, and the refused-write PARTIAL path through the debug-only Faults seam.
 * Physical-device behavior remains covered by docs/TESTING.md's device pass.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class LegacyModeRobolectricTest {

    private Context context;

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        context = app;
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        SnapshotStore.forget(context);
        Faults.setRejectedKeys(null);
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 0);
        putGlobal(DevSettings.KEY_USB, 0);
        putGlobal(DevSettings.KEY_WIRELESS, 0);
    }

    @After
    public void tearDown() {
        Faults.setRejectedKeys(null);
    }

    private void putGlobal(String key, int value) {
        Settings.Global.putInt(context.getContentResolver(), key, value);
    }

    private int getGlobal(String key) {
        Integer value = Settings.Global.getInt(
                context.getContentResolver(), key, -999);
        return value;
    }

    @Test
    public void captureIfAbsentNeverOverwritesExistingSnapshot() {
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 1);
        putGlobal(DevSettings.KEY_USB, 1);
        putGlobal(DevSettings.KEY_WIRELESS, 1);
        Snapshot first = SnapshotStore.captureIfAbsent(context);
        assertTrue(first.devOptions);
        assertTrue(first.usb);
        assertEquals(Snapshot.WIRELESS_ON, first.wireless);

        putGlobal(DevSettings.KEY_DEV_OPTIONS, 0);
        putGlobal(DevSettings.KEY_USB, 0);
        putGlobal(DevSettings.KEY_WIRELESS, 0);
        Snapshot again = SnapshotStore.captureIfAbsent(context);

        assertEquals(first.timestamp, again.timestamp);
        assertTrue(again.devOptions);
        assertEquals(Snapshot.WIRELESS_ON, again.wireless);
    }

    @Test
    public void explicitCaptureReplacesSnapshotAndForgetRemovesIt() {
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 1);
        SnapshotStore.capture(context);
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 0);
        Snapshot replaced = SnapshotStore.capture(context);
        assertFalse(replaced.devOptions);

        SnapshotStore.forget(context);
        assertEquals(null, SnapshotStore.load(context));
    }

    @Test
    public void safeModeThenRestoreRoundTripsExactValues() {
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 1);
        putGlobal(DevSettings.KEY_USB, 1);
        putGlobal(DevSettings.KEY_WIRELESS, 0);

        ModeController.Outcome safe = ModeController.activateSafeMode(context);
        assertEquals(ModeController.Status.SUCCESS, safe.status);
        assertEquals(0, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(0, getGlobal(DevSettings.KEY_USB));
        assertEquals(0, getGlobal(DevSettings.KEY_WIRELESS));

        ModeController.Outcome restored = ModeController.restoreDevelopmentMode(context);
        assertEquals(ModeController.Status.SUCCESS, restored.status);
        assertEquals(1, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(1, getGlobal(DevSettings.KEY_USB));
        assertEquals(0, getGlobal(DevSettings.KEY_WIRELESS));
    }

    @Test
    public void safeModeActivatingTwiceKeepsOriginalSnapshot() {
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 1);
        putGlobal(DevSettings.KEY_USB, 1);
        putGlobal(DevSettings.KEY_WIRELESS, 0);
        ModeController.activateSafeMode(context);
        Snapshot snapshot = SnapshotStore.load(context);
        assertTrue(snapshot.usb);

        // Device changes underneath, then Safe Mode activates again: no recapture.
        putGlobal(DevSettings.KEY_USB, 1);
        ModeController.activateSafeMode(context);
        Snapshot after = SnapshotStore.load(context);
        assertEquals(snapshot.timestamp, after.timestamp);
        assertTrue(after.usb);
    }

    @Test
    public void restoreWithoutSnapshotEnablesDevOptionsOnly() {
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 0);
        putGlobal(DevSettings.KEY_USB, 0);
        putGlobal(DevSettings.KEY_WIRELESS, 0);

        ModeController.Outcome restored = ModeController.restoreDevelopmentMode(context);

        assertEquals(ModeController.Status.SUCCESS, restored.status);
        assertEquals(1, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(0, getGlobal(DevSettings.KEY_USB));
        assertEquals(0, getGlobal(DevSettings.KEY_WIRELESS));
    }

    @Test
    public void restoreWithWirelessOnButNoWifiIsPartial() {
        // Force the shadow connectivity service to report networks with no transports,
        // so ModeController's Wi-Fi-off partial branch is the one under test.
        ConnectivityManager connectivity = (ConnectivityManager) context
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network network : connectivity.getAllNetworks()) {
            shadowOf(connectivity).setNetworkCapabilities(
                    network, new NetworkCapabilities());
        }
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 1);
        putGlobal(DevSettings.KEY_USB, 1);
        putGlobal(DevSettings.KEY_WIRELESS, 1);
        SnapshotStore.capture(context);
        ModeController.activateSafeMode(context);

        ModeController.Outcome restored = ModeController.restoreDevelopmentMode(context);

        assertEquals(ModeController.Status.PARTIAL, restored.status);
        assertEquals(1, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(1, getGlobal(DevSettings.KEY_USB));
    }

    @Test
    public void refusedUsbWriteReportsPartialNotSuccess() {
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 1);
        putGlobal(DevSettings.KEY_USB, 1);
        putGlobal(DevSettings.KEY_WIRELESS, 0);
        SnapshotStore.capture(context);
        ModeController.activateSafeMode(context);

        Faults.setRejectedKeys(new String[]{DevSettings.KEY_USB});
        ModeController.Outcome restored = ModeController.restoreDevelopmentMode(context);

        assertEquals(ModeController.Status.PARTIAL, restored.status);
        assertEquals(1, getGlobal(DevSettings.KEY_DEV_OPTIONS));
        assertEquals(0, getGlobal(DevSettings.KEY_USB));
    }

    @Test
    public void safeModeRoundTripLeavesAnimationScalesUnchanged() {
        putGlobal(DevSettings.KEY_DEV_OPTIONS, 1);
        putGlobal(DevSettings.KEY_USB, 1);
        putGlobal(DevSettings.KEY_WIRELESS, 0);
        Settings.Global.putFloat(context.getContentResolver(),
                "window_animation_scale", 0.75f);
        Settings.Global.putFloat(context.getContentResolver(),
                "transition_animation_scale", 0.5f);
        Settings.Global.putFloat(context.getContentResolver(),
                "animator_duration_scale", 2.0f);

        assertEquals(ModeController.Status.SUCCESS,
                ModeController.activateSafeMode(context).status);
        assertEquals(ModeController.Status.SUCCESS,
                ModeController.restoreDevelopmentMode(context).status);

        assertEquals(0.75f, Settings.Global.getFloat(
                context.getContentResolver(), "window_animation_scale", -1f), 0.0f);
        assertEquals(0.5f, Settings.Global.getFloat(
                context.getContentResolver(), "transition_animation_scale", -1f), 0.0f);
        assertEquals(2.0f, Settings.Global.getFloat(
                context.getContentResolver(), "animator_duration_scale", -1f), 0.0f);
    }

    @Test
    public void themeModePersistsInSharedState() {
        ThemeHelper.setMode(context, ThemeHelper.MODE_DARK);
        assertEquals(ThemeHelper.MODE_DARK, ThemeHelper.getMode(context));
        ThemeHelper.setMode(context, ThemeHelper.MODE_SYSTEM);
        assertEquals(ThemeHelper.MODE_SYSTEM, ThemeHelper.getMode(context));
    }
}

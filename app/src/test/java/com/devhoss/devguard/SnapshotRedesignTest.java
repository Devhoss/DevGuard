package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.sessions.SchedulingMode;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;
import com.devhoss.devguard.ui.DgTheme;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;

import java.util.HashSet;
import java.util.Set;

/** DG-01 snapshot overlays: display, forget, restore results and dashboard refresh. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SnapshotRedesignTest {

    private static final String DB_NAME = "devguard.db";
    private static final String PREFS = "devguard_state";
    private static final String SNAPSHOT_KEY = "snapshot";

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
        Faults.setRejectedKeys(null);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 1);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_WIRELESS, 0);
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
        Faults.setRejectedKeys(null);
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

    private Dialog latestDialog() {
        return ShadowDialog.getLatestDialog();
    }

    private Dialog openSnapshotPanel() {
        activity.findViewById(R.id.snapshot_status).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        return latestDialog();
    }

    private static View findText(View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) {
            return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findText(group.getChildAt(i), text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static boolean containsText(View root, String part) {
        if (root instanceof TextView
                && ((TextView) root).getText().toString().contains(part)) {
            return true;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsText(group.getChildAt(i), part)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void saveSnapshot(boolean dev, boolean usb, int wireless, long timestamp) {
        SnapshotStore.save(context, new Snapshot(dev, usb, wireless, timestamp, 1));
    }

    private String footerText() {
        return ((TextView) activity.findViewById(R.id.snapshot_status)).getText().toString();
    }

    private String rawSnapshot() {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(SNAPSHOT_KEY, null);
    }

    private Dialog openReplaceConfirm(Dialog panel) {
        panel.findViewById(R.id.snapshot_save).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        return latestDialog();
    }

    @Test
    public void noSnapshotStateRendersDistinctly() {
        launch();
        assertEquals(activity.getString(R.string.dg_footer_snapshot_none), footerText());

        Dialog dialog = openSnapshotPanel();
        TextView title = dialog.findViewById(R.id.snapshot_title);
        assertEquals(activity.getString(R.string.dg_snapshot_none_title), title.getText().toString());
        TextView lcdTitle = dialog.findViewById(R.id.snapshot_lcd_title);
        assertEquals(activity.getString(R.string.dg_snapshot_lcd_none), lcdTitle.getText().toString());
        assertEquals(View.GONE, dialog.findViewById(R.id.snapshot_forget).getVisibility());
        assertEquals(View.VISIBLE, dialog.findViewById(R.id.snapshot_save).getVisibility());
        assertEquals(View.GONE, dialog.findViewById(R.id.snapshot_lcd_marks).getVisibility());
    }

    @Test
    public void validSnapshotRendersRealValuesAndMetadata() {
        long timestamp = 1795598442095L;
        saveSnapshot(true, false, Snapshot.WIRELESS_ON, timestamp);
        launch();
        Dialog dialog = openSnapshotPanel();

        TextView title = dialog.findViewById(R.id.snapshot_title);
        assertEquals(activity.getString(R.string.snapshot_version, 1), title.getText().toString());
        TextView version = dialog.findViewById(R.id.snapshot_lcd_version);
        assertEquals(activity.getString(R.string.dg_snapshot_short_version, 1),
                version.getText().toString());
        TextView meta = dialog.findViewById(R.id.snapshot_lcd_meta);
        assertEquals(Ui.timestamp(context, timestamp), meta.getText().toString());
        TextView marks = dialog.findViewById(R.id.snapshot_lcd_marks);
        assertEquals(activity.getString(R.string.dg_lcd_settings,
                "\u25A0", "\u25A1", "\u25A0"), marks.getText().toString());
        assertEquals(View.VISIBLE, dialog.findViewById(R.id.snapshot_forget).getVisibility());
    }

    @Test
    public void unknownCapturedValueIsShownAsUnknown() {
        saveSnapshot(false, true, Snapshot.WIRELESS_UNKNOWN, 42L);
        launch();
        Dialog dialog = openSnapshotPanel();
        TextView marks = dialog.findViewById(R.id.snapshot_lcd_marks);
        assertTrue(marks.getText().toString().contains("?"));
        assertTrue(marks.getText().toString().contains("\u25A1"));
    }

    @Test
    public void malformedSnapshotIsNotShownAsValid() {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(SNAPSHOT_KEY, "{broken").commit();
        launch();
        Dialog dialog = openSnapshotPanel();

        TextView title = dialog.findViewById(R.id.snapshot_title);
        assertEquals(activity.getString(R.string.dg_snapshot_unreadable_title),
                title.getText().toString());
        TextView lcdTitle = dialog.findViewById(R.id.snapshot_lcd_title);
        assertEquals(activity.getString(R.string.dg_snapshot_lcd_unreadable),
                lcdTitle.getText().toString());
        assertEquals(View.GONE, dialog.findViewById(R.id.snapshot_save).getVisibility());
        assertEquals(View.GONE, dialog.findViewById(R.id.snapshot_lcd_marks).getVisibility());
        assertEquals(View.VISIBLE, dialog.findViewById(R.id.snapshot_forget).getVisibility());
    }

    @Test
    public void forgetCancelLeavesSnapshotIntact() {
        saveSnapshot(true, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        openSnapshotPanel().findViewById(R.id.snapshot_forget).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Dialog confirm = latestDialog();
        confirm.findViewById(R.id.forget_cancel).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertNotNull(SnapshotStore.load(context));
        assertFalse(confirm.isShowing());
    }

    @Test
    public void forgetConfirmUsesExistingDeletionPath() {
        saveSnapshot(true, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        openSnapshotPanel().findViewById(R.id.snapshot_forget).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        latestDialog().findViewById(R.id.forget_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertNull(SnapshotStore.load(context));
        assertEquals(activity.getString(R.string.dg_footer_snapshot_none), footerText());
        assertNotNull(ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void restoreCancelChangesNothing() {
        saveSnapshot(true, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        activity.findViewById(R.id.snapshot_restore).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Dialog confirm = latestDialog();
        confirm.findViewById(R.id.restore_cancel).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertFalse(DevSettings.isUsbEnabled(context));
        assertNotNull(SnapshotStore.load(context));
        assertFalse(confirm.isShowing());
    }

    @Test
    public void restoreConfirmRunsControllerOnceAndShowsSuccess() {
        saveSnapshot(true, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        activity.findViewById(R.id.snapshot_restore).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Dialog confirm = latestDialog();
        TextView restore = confirm.findViewById(R.id.restore_confirm);
        restore.performClick();
        restore.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue(DevSettings.isUsbEnabled(context));
        Dialog result = latestDialog();
        assertSame(result, latestDialog());
        TextView label = result.findViewById(R.id.result_label);
        assertEquals(activity.getString(R.string.dg_snapshot_result_restored),
                label.getText().toString());
        TextView summary = result.findViewById(R.id.result_summary);
        assertEquals(activity.getString(R.string.dg_snapshot_result_summary_ok),
                summary.getText().toString());
    }

    @Test
    public void partialRestoreIsReportedHonestly() {
        ConnectivityManager connectivity = (ConnectivityManager) context
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network network : connectivity.getAllNetworks()) {
            shadowOf(connectivity).setNetworkCapabilities(
                    network, new NetworkCapabilities());
        }
        saveSnapshot(true, true, Snapshot.WIRELESS_ON, 1000L);
        launch();
        activity.findViewById(R.id.snapshot_restore).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        latestDialog().findViewById(R.id.restore_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Dialog result = latestDialog();
        TextView label = result.findViewById(R.id.result_label);
        assertEquals(activity.getString(R.string.dg_snapshot_result_partial),
                label.getText().toString());
        TextView summary = result.findViewById(R.id.result_summary);
        assertTrue(summary.getText().toString()
                .startsWith(activity.getString(R.string.dg_snapshot_result_summary_partial)));
    }

    @Test
    public void failedRestoreIsNeverPresentedAsSuccess() {
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 1);
        // Saved "off" cannot be reached because the write is refused.
        saveSnapshot(false, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        activity.findViewById(R.id.snapshot_restore).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Faults.setRejectedKeys(new String[]{DevSettings.KEY_DEV_OPTIONS});
        latestDialog().findViewById(R.id.restore_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Dialog result = latestDialog();
        TextView label = result.findViewById(R.id.result_label);
        assertEquals(activity.getString(R.string.dg_snapshot_result_failed),
                label.getText().toString());
        assertFalse(label.getText().toString()
                .equals(activity.getString(R.string.dg_snapshot_result_restored)));
    }

    @Test
    public void unknownRestoreOutcomeIsNotReportedAsSuccess() {
        saveSnapshot(true, true, Snapshot.WIRELESS_UNKNOWN, 1000L);
        launch();
        activity.findViewById(R.id.snapshot_restore).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        latestDialog().findViewById(R.id.restore_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Dialog result = latestDialog();
        LinearLayout lines = result.findViewById(R.id.result_lines);
        assertTrue(containsText(lines, activity.getString(R.string.dg_snapshot_left_alone)));
        assertTrue(containsText(lines, activity.getString(R.string.dg_snapshot_wifi_unknown)));

        TextView label = result.findViewById(R.id.result_label);
        assertNotEquals(activity.getString(R.string.dg_snapshot_result_restored),
                label.getText().toString());
        assertEquals(activity.getString(R.string.dg_snapshot_result_left_alone),
                label.getText().toString());
        View led = result.findViewById(R.id.result_led);
        assertNotEquals(DgTheme.ACCENT, led.getTag());
        assertEquals(DgTheme.WARN, led.getTag());
        TextView summary = result.findViewById(R.id.result_summary);
        assertTrue(summary.getText().toString().contains("INCOMPLETE"));
        assertTrue(summary.getText().toString().contains("LEFT ALONE"));
    }

    @Test
    public void snapshotRemainsAvailableAfterRestore() {
        saveSnapshot(true, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        activity.findViewById(R.id.snapshot_restore).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        latestDialog().findViewById(R.id.restore_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertNotNull(SnapshotStore.load(context));
    }

    @Test
    public void dashboardRefreshesAfterCaptureRestoreAndForget() {
        launch();
        assertEquals(activity.getString(R.string.dg_footer_snapshot_none), footerText());

        openSnapshotPanel().findViewById(R.id.snapshot_save).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(footerText().startsWith("SNAPSHOT v1"));

        activity.findViewById(R.id.snapshot_restore).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        latestDialog().findViewById(R.id.restore_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(footerText().startsWith("SNAPSHOT v1"));

        openSnapshotPanel().findViewById(R.id.snapshot_forget).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        latestDialog().findViewById(R.id.forget_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(activity.getString(R.string.dg_footer_snapshot_none), footerText());
    }

    @Test
    public void snapshotUiDoesNotDisturbTimedSession() {
        seedBlockingSession();
        launch();
        String before = ((TextView) activity.findViewById(R.id.btn_session_manage))
                .getText().toString();

        openSnapshotPanel().findViewById(R.id.snapshot_save).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        SessionStore store = new SessionStore(context);
        try {
            assertNotNull(store.findBlockingSessionId());
        } finally {
            store.close();
        }
        String after = ((TextView) activity.findViewById(R.id.btn_session_manage))
                .getText().toString();
        assertEquals(before, after);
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
                "p-snapshot-existing", "Existing", requested, recovery,
                now, now + 900_000L, 900_000L, 0L, 0L, SchedulingMode.EXACT);
        SessionStore store = new SessionStore(context);
        try {
            store.createSession(session);
        } finally {
            store.close();
        }
    }

    @Test
    public void legacySnapshotJsonContractIsIntact() throws Exception {
        long timestamp = 123456789L;
        saveSnapshot(true, false, Snapshot.WIRELESS_ON, timestamp);

        String raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(SNAPSHOT_KEY, null);
        assertNotNull(raw);
        JSONObject json = new JSONObject(raw);
        Set<String> keys = new HashSet<>();
        java.util.Iterator<String> names = json.keys();
        while (names.hasNext()) {
            keys.add(names.next());
        }
        assertEquals(Set.of("version", "timestamp", "devOptions", "usb", "wireless"), keys);
        assertEquals(1, json.getInt("version"));
        assertEquals(timestamp, json.getLong("timestamp"));
        assertTrue(json.getBoolean("devOptions"));
        assertFalse(json.getBoolean("usb"));
        assertEquals(Snapshot.WIRELESS_ON, json.getInt("wireless"));

        Snapshot loaded = SnapshotStore.load(context);
        assertNotNull(loaded);
        assertTrue(loaded.devOptions);
        assertFalse(loaded.usb);
        assertEquals(Snapshot.WIRELESS_ON, loaded.wireless);
    }

    @Test
    public void replaceActionDoesNotCaptureImmediately() {
        saveSnapshot(true, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        Dialog panel = openSnapshotPanel();
        TextView save = panel.findViewById(R.id.snapshot_save);
        assertEquals(activity.getString(R.string.dg_snapshot_replace_action),
                save.getText().toString());
        String before = rawSnapshot();
        openReplaceConfirm(panel);
        assertEquals(before, rawSnapshot());
    }

    @Test
    public void replaceCancelPreservesSnapshotByteForByte() {
        saveSnapshot(true, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        String before = rawSnapshot();
        Dialog replace = openReplaceConfirm(openSnapshotPanel());
        replace.findViewById(R.id.replace_cancel).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(before, rawSnapshot());
        assertNotNull(SnapshotStore.load(context));
    }

    @Test
    public void replaceConfirmCapturesCurrentValues() {
        saveSnapshot(true, false, Snapshot.WIRELESS_OFF, 1000L);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 1);
        launch();
        Dialog replace = openReplaceConfirm(openSnapshotPanel());
        replace.findViewById(R.id.replace_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        Snapshot replaced = SnapshotStore.load(context);
        assertNotNull(replaced);
        assertTrue(replaced.usb);
        assertTrue(replaced.timestamp > 1000L);
    }

    @Test
    public void repeatedReplaceConfirmCapturesOnce() {
        saveSnapshot(true, false, Snapshot.WIRELESS_OFF, 1000L);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 1);
        launch();
        Dialog replace = openReplaceConfirm(openSnapshotPanel());
        TextView confirm = replace.findViewById(R.id.replace_confirm);
        confirm.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Snapshot first = SnapshotStore.load(context);
        assertTrue(first.usb);

        // A second capture would record the now-off value; the guard must prevent it.
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        confirm.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Snapshot second = SnapshotStore.load(context);
        assertEquals(first.timestamp, second.timestamp);
        assertTrue(second.usb);
    }

    @Test
    public void safeModeReplaceWarningIsExplicit() {
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 0);
        saveSnapshot(true, true, Snapshot.WIRELESS_OFF, 1000L);
        launch();
        Dialog replace = openReplaceConfirm(openSnapshotPanel());
        TextView warning = replace.findViewById(R.id.replace_safe_warning);
        assertEquals(View.VISIBLE, warning.getVisibility());
        assertTrue(warning.getText().toString().contains("pre-Safe-Mode"));
    }

    @Test
    public void emptySnapshotStillCapturesDirectly() {
        launch();
        Dialog panel = openSnapshotPanel();
        panel.findViewById(R.id.snapshot_save).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(SnapshotStore.load(context));
    }

    @Test
    public void unreadableSnapshotCannotBeOverwritten() {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(SNAPSHOT_KEY, "{broken").commit();
        launch();
        Dialog panel = openSnapshotPanel();
        assertEquals(View.GONE, panel.findViewById(R.id.snapshot_save).getVisibility());
        assertEquals("{broken", rawSnapshot());
    }

    @Test
    public void dashboardDisclosesUnreadableSnapshot() {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(SNAPSHOT_KEY, "{broken").commit();
        launch();
        assertEquals(activity.getString(R.string.dg_footer_snapshot_unreadable), footerText());
        assertEquals(View.GONE, activity.findViewById(R.id.snapshot_restore).getVisibility());

        openSnapshotPanel().findViewById(R.id.snapshot_forget).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        latestDialog().findViewById(R.id.forget_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(activity.getString(R.string.dg_footer_snapshot_none), footerText());
        assertNull(rawSnapshot());
    }

    @Test
    @Config(sdk = 29)
    public void unsupportedWirelessRestoreUsesIncompletePresentation() {
        saveSnapshot(true, true, Snapshot.WIRELESS_ON, 1000L);
        launch();
        activity.findViewById(R.id.snapshot_restore).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Dialog confirm = latestDialog();
        assertTrue(containsText(confirm.findViewById(R.id.restore_lines),
                activity.getString(R.string.dg_snapshot_wifi_unsupported)));

        confirm.findViewById(R.id.restore_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Dialog result = latestDialog();
        TextView label = result.findViewById(R.id.result_label);
        assertEquals(activity.getString(R.string.dg_snapshot_result_left_alone),
                label.getText().toString());
        assertEquals(DgTheme.WARN, result.findViewById(R.id.result_led).getTag());
        assertTrue(containsText(result.findViewById(R.id.result_lines),
                activity.getString(R.string.dg_snapshot_left_alone)));
    }
}

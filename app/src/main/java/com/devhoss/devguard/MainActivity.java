package com.devhoss.devguard;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.StatusBarManager;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionActivity;
import com.devhoss.devguard.sessions.SessionController;
import com.devhoss.devguard.sessions.SessionRuntime;
import com.devhoss.devguard.sessions.SessionStatus;
import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.DgUi;
import com.devhoss.devguard.ui.DialView;
import com.devhoss.devguard.ui.RockerSwitchView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** DG-01 console: mode LCD, rocker bank, read-only timer instrument and the three device settings. */
public class MainActivity extends Activity {

    private RockerSwitchView swDev;
    private RockerSwitchView swUsb;
    private RockerSwitchView swWifi;
    private TextView modeTitle;
    private TextView modeAction;
    private TextView lcdAdbState;
    private TextView lcdSettingsState;
    private TextView lcdTimerState;
    private TextView timerValue;
    private TextView timerHint;
    private TextView sessionManage;
    private DialView homeDial;
    private TextView snapshotStatus;
    private TextView snapshotRestore;
    private LinearLayout permissionCard;

    private boolean binding;
    private boolean receiverRegistered;
    private boolean sessionActive;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            refresh();
        }
    };
    private final ContentObserver observer = new ContentObserver(handler) {
        @Override
        public void onChange(boolean selfChange) {
            // Coalesce the burst of changes a single write can produce.
            handler.removeCallbacks(refreshRunnable);
            handler.postDelayed(refreshRunnable, 120);
        }
    };
    private final BroadcastReceiver refreshReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
            loadSessionSummary();
        }
    };

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(R.style.AppTheme);
        DgTheme.applyToWindow(this);
        setContentView(R.layout.activity_main);

        bindViews();
        bindActions();
        refresh();
    }

    // Pre-API-33 registerReceiver has no exported-flag overload; the broadcast is
    // package-scoped (setPackage by RefreshCenter) either way.
    @SuppressWarnings("UnspecifiedRegisterReceiverFlag")
    @Override
    protected void onResume() {
        super.onResume();
        // Keep home-screen widgets truthful whenever the app comes back to the front.
        Widgets.updateAll(this);
        for (String key : DevSettings.ALL_KEYS) {
            getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(key), false, observer);
        }
        IntentFilter filter = new IntentFilter(RefreshCenter.ACTION_REFRESH);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(refreshReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(refreshReceiver, filter);
        }
        receiverRegistered = true;
        refresh();
        loadSessionSummary();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refreshRunnable);
        try {
            getContentResolver().unregisterContentObserver(observer);
        } catch (RuntimeException ignored) {
            // Observer was never registered.
        }
        if (receiverRegistered) {
            try {
                unregisterReceiver(refreshReceiver);
            } catch (RuntimeException ignored) {
                // Already unregistered.
            }
            receiverRegistered = false;
        }
    }

    private void bindViews() {
        swDev = findViewById(R.id.sw_dev);
        swUsb = findViewById(R.id.sw_usb);
        swWifi = findViewById(R.id.sw_wifi);
        modeTitle = findViewById(R.id.mode_title);
        modeAction = findViewById(R.id.mode_action);
        lcdAdbState = findViewById(R.id.lcd_adb_state);
        lcdSettingsState = findViewById(R.id.lcd_settings_state);
        lcdTimerState = findViewById(R.id.lcd_timer_state);
        timerValue = findViewById(R.id.timer_value);
        timerHint = findViewById(R.id.timer_hint);
        sessionManage = findViewById(R.id.btn_session_manage);
        homeDial = findViewById(R.id.home_dial);
        snapshotStatus = findViewById(R.id.snapshot_status);
        snapshotRestore = findViewById(R.id.snapshot_restore);
        permissionCard = findViewById(R.id.permission_card);

        DgUi.root(findViewById(R.id.root));
        DgUi.lcd(findViewById(R.id.lcd_screen));
        DgUi.panel(findViewById(R.id.switch_panel), true);
        DgUi.panel(findViewById(R.id.timer_panel), true);
        DgUi.panel(permissionCard);
        DgUi.iconButton(findViewById(R.id.btn_theme));
        DgUi.iconButton(findViewById(R.id.btn_settings));
        DgUi.hardButton(modeAction, false);
        DgUi.hardButton(findViewById(R.id.btn_copy_command), false);
        DgUi.hardButton(findViewById(R.id.btn_setup), true);

        DgTheme.Tokens t = DgTheme.get(this);
        int accentText = DgTheme.accentText(this);
        ((ImageButton) findViewById(R.id.btn_theme)).setImageTintList(
                ColorStateList.valueOf(t.ink));
        ((ImageButton) findViewById(R.id.btn_settings)).setImageTintList(
                ColorStateList.valueOf(t.ink));

        color(R.id.brand_title, t.ink);
        color(R.id.brand_subtitle, t.muted);
        color(R.id.lcd_mode_label, t.lcdInk);
        color(R.id.lcd_adb_state, t.lcdInk);
        color(R.id.mode_title, t.lcdInk);
        color(R.id.lcd_settings_state, t.lcdInk);
        color(R.id.lcd_timer_state, t.lcdInk);
        color(R.id.timer_label, t.muted);
        color(R.id.timer_value, t.ink);
        color(R.id.timer_hint, t.muted);
        color(R.id.btn_session_manage, accentText);
        color(R.id.snapshot_status, t.muted);
        color(R.id.snapshot_restore, accentText);
        color(R.id.btn_profiles, t.ink);
        color(R.id.permission_title, DgTheme.DANGER);
        color(R.id.permission_body, t.muted);

        swDev.setLabel(getString(R.string.dg_rocker_dev));
        swDev.setContentDescription(getString(R.string.dev_options_title));
        swUsb.setLabel(getString(R.string.dg_rocker_usb));
        swUsb.setContentDescription(getString(R.string.usb_title));
        swWifi.setLabel(getString(R.string.dg_rocker_wireless));
        swWifi.setContentDescription(getString(R.string.wifi_title));

        homeDial.setEnabled(false);
        homeDial.setContentDescription(getString(R.string.dg_timer_locked_desc));
    }

    private void color(int id, int color) {
        ((TextView) findViewById(id)).setTextColor(color);
    }

    private void bindActions() {
        findViewById(R.id.btn_settings).setOnClickListener(v -> showSettings());
        findViewById(R.id.btn_theme).setOnClickListener(v -> {
            int target = DgTheme.isDark(this) ? DgTheme.LIGHT : DgTheme.DARK;
            DgTheme.setMode(this, target);
            recreate();
        });

        RockerSwitchView.OnCheckedChangeListener listener =
                (buttonView, isChecked) -> {
                    if (binding) {
                        return;
                    }
                    String key;
                    if (buttonView.getId() == R.id.sw_dev) {
                        key = DevSettings.KEY_DEV_OPTIONS;
                    } else if (buttonView.getId() == R.id.sw_usb) {
                        key = DevSettings.KEY_USB;
                    } else {
                        key = DevSettings.KEY_WIRELESS;
                    }
                    applySetting(key, isChecked);
                };
        swDev.setOnCheckedChangeListener(listener);
        swUsb.setOnCheckedChangeListener(listener);
        swWifi.setOnCheckedChangeListener(listener);

        modeAction.setOnClickListener(v -> {
            if (!DevSettings.hasPermission(MainActivity.this)) {
                openSetup();
                return;
            }
            if (modeAction.getTag() != null) {
                return;
            }
            modeAction.setTag(Boolean.TRUE);
            modeAction.setAlpha(0.65f);
            ModeController.Outcome outcome =
                    DevSettings.currentMode(MainActivity.this) == DevSettings.Mode.DEVELOPMENT
                            ? ModeController.activateSafeMode(MainActivity.this)
                            : ModeController.restoreDevelopmentMode(MainActivity.this);
            modeAction.setAlpha(1f);
            modeAction.setTag(null);
            if (outcome.message != null) {
                Ui.toast(MainActivity.this, outcome.message);
            }
            refresh();
        });

        snapshotRestore.setOnClickListener(v -> {
            ModeController.Outcome outcome = ModeController.restoreDevelopmentMode(MainActivity.this);
            if (outcome.message != null) {
                Ui.toast(MainActivity.this, outcome.message);
            }
            refresh();
        });
        snapshotStatus.setOnClickListener(v -> showSnapshotDialog());
        sessionManage.setOnClickListener(v ->
                startActivity(new Intent(MainActivity.this, SessionActivity.class)));
        findViewById(R.id.btn_profiles).setOnClickListener(v ->
                startActivity(new Intent(MainActivity.this,
                        com.devhoss.devguard.profiles.ProfilesActivity.class)));
        findViewById(R.id.btn_copy_command).setOnClickListener(v -> copyCommand());
        findViewById(R.id.btn_setup).setOnClickListener(v -> openSetup());
    }

    private void applySetting(String key, boolean desired) {
        Actions.Outcome outcome = Actions.set(this, key, desired);
        if (outcome.message != null) {
            Ui.toast(this, outcome.message);
        }
        refresh();
    }

    /**
     * Read-only timed-session summary for the console. Reconciles on a background
     * thread first, then reads the blocking session from the store. The dial only
     * mirrors the shared controller; it never starts or changes a session.
     */
    private void loadSessionSummary() {
        if (timerValue == null) {
            return;
        }
        boolean queued = SessionUi.submit(() -> {
            boolean active = false;
            boolean attention = false;
            String remaining = null;
            String profile = null;
            float remainingMinutes = 0f;
            SessionController controller = SessionRuntime.controller(this);
            try {
                controller.reconcileOnLaunch();
                SessionStore store = new SessionStore(getApplicationContext());
                try {
                    String blockingId = store.findBlockingSessionId();
                    if (blockingId != null) {
                        active = true;
                        Session session = store.getSession(blockingId);
                        if (session == null) {
                            attention = true;
                        } else if (session.status == SessionStatus.ACTIVE
                                || session.status == SessionStatus.ACTIVE_PARTIAL) {
                            long ms = controller.remainingMs(session);
                            remaining = SessionUi.formatRemaining(ms);
                            remainingMinutes = ms / 60000f;
                            profile = session.profileName;
                        } else {
                            attention = true;
                            profile = session.profileName;
                        }
                    }
                } finally {
                    store.close();
                }
            } catch (RuntimeException ignored) {
                active = true;
                attention = true;
            } finally {
                controller.close();
            }
            final boolean isActive = active;
            final boolean needsAttention = attention;
            final String remainingText = remaining;
            final String profileName = profile;
            final float minutes = remainingMinutes;
            runOnUiThread(() -> {
                if (!isFinishing()) {
                    applySessionState(isActive, needsAttention, remainingText, profileName, minutes);
                }
            });
        });
        if (!queued) {
            applySessionState(true, true, null, null, 0f);
        }
    }

    private void applySessionState(
            boolean active, boolean attention, String remaining, String profile, float minutes) {
        if (isFinishing()) {
            return;
        }
        sessionActive = active;
        if (!active) {
            updateTimerLocked(DevSettings.currentMode(this) != DevSettings.Mode.DEVELOPMENT);
            return;
        }

        sessionManage.setVisibility(View.VISIBLE);
        homeDial.setEnabled(false);
        homeDial.setAlpha(1f);

        if (attention) {
            lcdTimerState.setText(R.string.dg_lcd_timer_check);
            timerValue.setText(R.string.dg_timer_check);
            timerHint.setText(R.string.dg_timer_attention);
            homeDial.setDetent(0, false);
            homeDial.setContentDescription(getString(R.string.dg_timer_attention));
            return;
        }

        String shown = remaining != null ? remaining : getString(R.string.dg_timer_check);
        lcdTimerState.setText(getString(R.string.dg_lcd_timer_remaining, shown));
        timerValue.setText(shown);
        timerHint.setText(getString(R.string.dg_timer_hint_active,
                profile != null ? profile : getString(R.string.session_screen_title)));

        int index = 0;
        for (int i = 1; i < DialView.MINUTES.length; i++) {
            if (minutes <= DialView.MINUTES[i]) {
                index = i;
                break;
            }
            index = i;
        }
        homeDial.setDetent(index, false);
        homeDial.setPointerAngle(DialView.angleForRemaining(minutes));
        homeDial.setContentDescription(getString(R.string.dg_timer_active_desc, shown));
    }

    private void updateTimerLocked(boolean safeMode) {
        sessionActive = false;
        lcdTimerState.setText(R.string.dg_lcd_timer_locked);
        timerValue.setText(R.string.dg_timer_locked);
        timerHint.setText(safeMode
                ? R.string.dg_timer_hint_safe : R.string.dg_timer_hint_locked);
        sessionManage.setVisibility(View.GONE);
        homeDial.setDetent(0, false);
        homeDial.setEnabled(false);
        homeDial.setContentDescription(getString(R.string.dg_timer_locked_desc));
    }

    private void refresh() {
        if (isFinishing() || swDev == null) {
            return;
        }
        boolean hasPermission = DevSettings.hasPermission(this);
        boolean dev = DevSettings.isDevOptionsEnabled(this);
        boolean usb = DevSettings.isUsbEnabled(this);
        boolean wifiSupported = DevSettings.supportsWireless();
        boolean wifi = wifiSupported && DevSettings.isWirelessEnabled(this);
        boolean developmentMode = dev;

        binding = true;
        swDev.setChecked(dev, false);
        swUsb.setChecked(usb, false);
        swWifi.setChecked(wifi, false);
        binding = false;

        swDev.setEnabled(hasPermission);
        swUsb.setEnabled(hasPermission);
        swWifi.setEnabled(hasPermission && wifiSupported);
        swWifi.setContentDescription(getString(
                wifiSupported ? R.string.wifi_title : R.string.wifi_requires_android11));

        lcdAdbState.setText(developmentMode
                ? R.string.dg_lcd_adb_ready : R.string.dg_lcd_adb_closed);
        modeTitle.setText(developmentMode ? R.string.dg_mode_dev : R.string.dg_mode_safe);

        String markDev = dev ? "■" : "□";
        String markUsb = usb ? "■" : "□";
        String markWifi = wifiSupported ? (wifi ? "■" : "□") : "--";
        lcdSettingsState.setText(getString(
                R.string.dg_lcd_settings, markDev, markUsb, markWifi));

        if (!hasPermission) {
            modeAction.setText(R.string.dg_action_setup);
        } else {
            modeAction.setText(developmentMode
                    ? R.string.dg_action_safe : R.string.dg_action_enter_dev);
        }
        DgUi.hardButton(modeAction, !hasPermission || !developmentMode);

        permissionCard.setVisibility(hasPermission ? View.GONE : View.VISIBLE);

        Snapshot snapshot = SnapshotStore.load(this);
        if (snapshot != null) {
            if (developmentMode) {
                snapshotStatus.setText(getString(R.string.dg_footer_snapshot,
                        snapshot.version, shortDate(snapshot.timestamp)));
                snapshotRestore.setVisibility(View.VISIBLE);
            } else {
                snapshotStatus.setText(getString(
                        R.string.dg_footer_snapshot_ready, snapshot.version));
                snapshotRestore.setVisibility(View.GONE);
            }
        } else {
            snapshotStatus.setText(R.string.dg_footer_snapshot_none);
            snapshotRestore.setVisibility(View.GONE);
        }

        if (!sessionActive) {
            updateTimerLocked(!developmentMode);
        }
    }

    private String shortDate(long millis) {
        String value = new SimpleDateFormat("MMM dd", Locale.getDefault())
                .format(new Date(millis));
        return value.toUpperCase(Locale.getDefault());
    }

    private void copyCommand() {
        if (AdbSetup.copyCommand(this)) {
            Ui.toast(this, getString(R.string.command_copied));
        }
    }

    private void openSetup() {
        startActivity(new Intent(this, SetupActivity.class));
    }

    private void showSettings() {
        View content = getLayoutInflater().inflate(R.layout.dialog_settings, null);
        final AlertDialog dialog = Ui.dialog(this).setView(content).create();

        TextView version = content.findViewById(R.id.settings_version);
        try {
            String versionName = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            version.setText(getString(R.string.settings_version, versionName));
        } catch (PackageManager.NameNotFoundException e) {
            version.setVisibility(View.GONE);
        }

        RadioGroup group = content.findViewById(R.id.theme_group);
        int mode = ThemeHelper.getMode(this);
        group.check(mode == ThemeHelper.MODE_LIGHT
                ? R.id.theme_light
                : mode == ThemeHelper.MODE_DARK ? R.id.theme_dark : R.id.theme_system);
        group.setOnCheckedChangeListener((radioGroup, checkedId) -> {
            int selected = checkedId == R.id.theme_light
                    ? ThemeHelper.MODE_LIGHT
                    : checkedId == R.id.theme_dark ? ThemeHelper.MODE_DARK
                    : ThemeHelper.MODE_SYSTEM;
            if (selected == ThemeHelper.getMode(MainActivity.this)) {
                return;
            }
            ThemeHelper.setMode(MainActivity.this, selected);
            dialog.dismiss();
            recreate();
        });

        RadioGroup surfaceGroup = content.findViewById(R.id.widget_surface_group);
        surfaceGroup.check(WidgetSurface.getMaterial(this) == WidgetSurface.MATERIAL_CLEAR
                ? R.id.widget_surface_clear : R.id.widget_surface_default);
        surfaceGroup.setOnCheckedChangeListener((radioGroup, checkedId) -> {
            int material = checkedId == R.id.widget_surface_clear
                    ? WidgetSurface.MATERIAL_CLEAR : WidgetSurface.MATERIAL_DEFAULT;
            if (material == WidgetSurface.getMaterial(MainActivity.this)) {
                return;
            }
            WidgetSurface.setMaterial(MainActivity.this, material);
            Widgets.updateAll(MainActivity.this);
        });

        Switch rim = content.findViewById(R.id.sw_specular);
        rim.setChecked(WidgetSurface.hasSpecularRim(this));
        rim.setOnCheckedChangeListener((buttonView, isChecked) -> {
            WidgetSurface.setSpecularRim(MainActivity.this, isChecked);
            Widgets.updateAll(MainActivity.this);
        });

        content.findViewById(R.id.action_adb).setOnClickListener(v -> {
            dialog.dismiss();
            openSetup();
        });
        content.findViewById(R.id.action_tile).setOnClickListener(v -> {
            dialog.dismiss();
            requestTile();
        });
        content.findViewById(R.id.action_widget_pill).setOnClickListener(v -> {
            dialog.dismiss();
            pinWidget(PillWidgetProvider.class);
        });
        content.findViewById(R.id.action_widget_compact).setOnClickListener(v -> {
            dialog.dismiss();
            pinWidget(CompactWidgetProvider.class);
        });
        content.findViewById(R.id.action_widget_expanded).setOnClickListener(v -> {
            dialog.dismiss();
            pinWidget(ExpandedWidgetProvider.class);
        });

        dialog.show();
    }

    private void showSnapshotDialog() {
        View content = getLayoutInflater().inflate(R.layout.dialog_snapshot, null);
        final AlertDialog dialog = Ui.dialog(this).setView(content).create();

        final Snapshot snapshot = SnapshotStore.load(this);
        TextView state = content.findViewById(R.id.dialog_snapshot_state);
        TextView detail = content.findViewById(R.id.dialog_snapshot_detail);
        View forget = content.findViewById(R.id.dialog_forget);

        if (snapshot != null) {
            state.setText(R.string.snapshot_saved);
            detail.setText(getString(R.string.snapshot_saved_at,
                    Ui.timestamp(this, snapshot.timestamp))
                    + " · " + getString(R.string.snapshot_version, snapshot.version));
            forget.setVisibility(View.VISIBLE);
        } else {
            state.setText(R.string.snapshot_none);
            detail.setText(R.string.snapshot_none_desc);
            forget.setVisibility(View.GONE);
        }

        content.findViewById(R.id.dialog_save).setOnClickListener(v -> {
            if (!DevSettings.hasPermission(MainActivity.this)) {
                dialog.dismiss();
                openSetup();
                return;
            }
            SnapshotStore.capture(MainActivity.this);
            Ui.toast(MainActivity.this, getString(R.string.snapshot_saved_toast));
            dialog.dismiss();
            refresh();
        });

        forget.setOnClickListener(v -> new AlertDialog.Builder(MainActivity.this, R.style.AppTheme_Dialog)
                .setTitle(R.string.snapshot_delete_confirm_title)
                .setMessage(R.string.snapshot_delete_confirm_body)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.snapshot_forget, (d, which) -> {
                    SnapshotStore.forget(MainActivity.this);
                    Ui.toast(MainActivity.this, getString(R.string.snapshot_forgotten_toast));
                    dialog.dismiss();
                    refresh();
                })
                .show());

        content.findViewById(R.id.dialog_close).setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    private void requestTile() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            StatusBarManager statusBar = getSystemService(StatusBarManager.class);
            if (statusBar != null) {
                try {
                    statusBar.requestAddTileService(
                            new ComponentName(this, SettingsTileService.class),
                            getString(R.string.tile_label),
                            Icon.createWithResource(this, R.drawable.ic_tile),
                            getMainExecutor(),
                            result -> {
                                if (result == null || result
                                        == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED) {
                                    showTileInstructions();
                                }
                            });
                    return;
                } catch (RuntimeException ignored) {
                    // Fall through to manual instructions.
                }
            }
        }
        showTileInstructions();
    }

    private void showTileInstructions() {
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.tile_manual_title)
                .setMessage(R.string.tile_manual_body)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void pinWidget(Class<?> provider) {
        AppWidgetManager manager = AppWidgetManager.getInstance(this);
        if (manager == null || !manager.isRequestPinAppWidgetSupported()) {
            Ui.toast(this, getString(R.string.settings_widget_unavailable));
            return;
        }
        try {
            boolean requested = manager.requestPinAppWidget(
                    new ComponentName(this, provider), null, null);
            if (requested) {
                Ui.toast(this, getString(R.string.widget_pin_prompt));
            } else {
                Ui.toast(this, getString(R.string.settings_widget_unavailable));
            }
        } catch (RuntimeException e) {
            Ui.toast(this, getString(R.string.settings_widget_unavailable));
        }
    }
}

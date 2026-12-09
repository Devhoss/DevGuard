package com.devhoss.devguard;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.StatusBarManager;
import android.appwidget.AppWidgetManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import com.devhoss.devguard.profiles.Profile;
import com.devhoss.devguard.profiles.ProfileStore;
import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.sessions.SchedulingMode;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionActivity;
import com.devhoss.devguard.sessions.SessionConflictException;
import com.devhoss.devguard.sessions.SessionController;
import com.devhoss.devguard.sessions.SessionRuntime;
import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.ui.DgOverlay;
import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.DgTypeface;
import com.devhoss.devguard.ui.DgUi;
import com.devhoss.devguard.ui.DialView;
import com.devhoss.devguard.ui.LcdCursor;
import com.devhoss.devguard.ui.PanelDrawable;
import com.devhoss.devguard.ui.RockerSwitchView;

import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * DG-01 console: mode LCD, rocker bank, interactive duration dial, saved-profile selection
 * and the three device settings. Sessions start through the existing {@link SessionController};
 * while one is active the dial becomes a read-only countdown representation.
 */
public class MainActivity extends Activity {

    private static final int REQUEST_EXACT_ALARM = 4101;
    private static final int REQUEST_NOTIFICATIONS = 4102;

    private RockerSwitchView swDev;
    private RockerSwitchView swUsb;
    private RockerSwitchView swWifi;
    private TextView modeTitle;
    private TextView modeAction;
    private TextView btnStartSession;
    private TextView brandSubtitle;
    private TextView lcdAdbState;
    private TextView lcdSettingsState;
    private TextView lcdTimerState;
    private TextView timerValue;
    private TextView timerHint;
    private TextView sessionManage;
    private DialView homeDial;
    private LcdCursor lcdCursor;
    private Dialog settingsDialog;
    private TextView snapshotStatus;
    private TextView snapshotRestore;
    private LinearLayout permissionCard;

    private ProfileStore profileStore;
    private List<Profile> profiles = Collections.emptyList();
    private Profile selectedProfile;
    private String pendingProfileId;
    private int selectedMinutes;
    private boolean sessionStartInFlight;
    private AlertDialog sessionConfirmDialog;
    private TextView schedExact;
    private TextView schedInexact;
    private TextView schedWarning;
    private TextView openExactSettings;
    private TextView inexactDisclosure;
    private TextView confirmStart;
    private boolean exactSelected = true;
    private int confirmMinutes;
    private Profile confirmProfile;

    private boolean binding;
    private boolean receiverRegistered;
    private boolean sessionActive;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable sessionDeadlineCallback;
    private boolean resumed;
    private boolean destroyed;
    /** Monotonic token: only the newest summary request may touch the UI. */
    private long sessionSummaryGeneration;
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

        profileStore = new ProfileStore(this);
        if (savedInstanceState != null) {
            pendingProfileId = savedInstanceState.getString("selected_profile_id");
            selectedMinutes = savedInstanceState.getInt("selected_minutes", 0);
        }

        bindViews();
        bindActions();
        setDialSelection(selectedMinutes);
        refresh();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("selected_profile_id",
                selectedProfile == null ? null : selectedProfile.id);
        outState.putInt("selected_minutes", selectedMinutes);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        invalidateSessionSummary();
        if (profileStore != null) {
            profileStore.close();
            profileStore = null;
        }
        super.onDestroy();
    }

    // Pre-API-33 registerReceiver has no exported-flag overload; the broadcast is
    // package-scoped (setPackage by RefreshCenter) either way.
    @SuppressWarnings("UnspecifiedRegisterReceiverFlag")
    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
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
        if (lcdCursor != null) {
            lcdCursor.start();
        }
        reloadProfiles();
        refresh();
        loadSessionSummary();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        invalidateSessionSummary();
        if (lcdCursor != null) {
            lcdCursor.stop();
        }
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
        lcdCursor = new LcdCursor(modeTitle, DgTheme.get(this).lcdInk);
        modeAction = findViewById(R.id.mode_action);
        btnStartSession = findViewById(R.id.btn_start_session);
        brandSubtitle = findViewById(R.id.brand_subtitle);
        lcdAdbState = findViewById(R.id.lcd_adb_state);
        lcdSettingsState = findViewById(R.id.lcd_settings_state);
        lcdTimerState = findViewById(R.id.lcd_timer_state);
        timerValue = findViewById(R.id.timer_value);
        timerHint = findViewById(R.id.timer_hint);
        sessionManage = findViewById(R.id.btn_session_manage);
        homeDial = findViewById(R.id.home_dial);
        homeDial.setTickSound(DialView.isTickSoundEnabled(this));
        homeDial.setTickUnavailableListener(() -> {
            // Never leave the switch claiming a sound that cannot load.
            DialView.setTickSoundEnabled(this, false);
            homeDial.setTickSound(false);
            if (settingsDialog != null && settingsDialog.isShowing()) {
                Switch sound = settingsDialog.findViewById(R.id.sw_knob_sound);
                if (sound != null) {
                    sound.setChecked(false);
                    styleDgSwitch(sound);
                }
                Ui.toast(this, getString(R.string.settings_knob_sound_unavailable));
            }
        });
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
        DgUi.hardButton(btnStartSession, false);
        DgUi.softButton(modeAction);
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

        homeDial.setEnabled(true);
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
        findViewById(R.id.profile_selector).setOnClickListener(v -> onProfileSelector());
        btnStartSession.setOnClickListener(v -> onPrimaryAction());
        homeDial.setListener((index, minutes, fromUser) -> {
            if (binding) {
                return;
            }
            selectedMinutes = minutes;
            updateTimerUi();
            updatePrimaryAction();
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

        snapshotRestore.setOnClickListener(v -> showRestoreSnapshotConfirm());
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
     * Read-only timed-session summary for the console. While a session is active the
     * dial only mirrors the shared controller's remaining time and never starts or
     * changes a session; when idle, the dial is the duration selector.
     */
    private void loadSessionSummary() {
        loadSessionSummary(true);
    }

    /**
     * @param reconcileFirst true on resume/refresh: the existing safe foreground
     *        reconciliation still runs, but the truthful card state is published
     *        before it starts so an already-overdue session is observable while its
     *        restoration is outstanding. False for the one-shot deadline update, which
     *        only re-reads persisted state and never competes with the alarm's restore.
     */
    private void loadSessionSummary(boolean reconcileFirst) {
        cancelSessionDeadlineUpdate();
        if (timerValue == null || !resumed || destroyed) {
            return;
        }
        final long requestGeneration = ++sessionSummaryGeneration;
        boolean queued = SessionUi.submit(() -> {
            SessionController controller = SessionRuntime.controller(this);
            try {
                SessionStore store = new SessionStore(getApplicationContext());
                try {
                    if (reconcileFirst) {
                        publishSessionSummary(controller, store, requestGeneration);
                        controller.reconcileOnLaunch();
                    }
                    publishSessionSummary(controller, store, requestGeneration);
                } finally {
                    store.close();
                }
            } catch (RuntimeException ignored) {
                runOnUiThread(() -> {
                    if (canPublishSessionSummary(requestGeneration)) {
                        applySessionState(true, true, null, null, null, 0f);
                    }
                });
            } finally {
                controller.close();
            }
        });
        if (!queued) {
            applySessionState(true, true, null, null, null, 0f);
        }
    }

    /**
     * UI updates and deadline scheduling are only valid for the resumed, live Activity
     * and the newest summary request; a background result that outlives either is
     * dropped instead of touching stale views or re-arming the deadline callback.
     */
    private boolean canPublishSessionSummary(long requestGeneration) {
        return resumed && !destroyed && !isFinishing()
                && requestGeneration == sessionSummaryGeneration;
    }

    /** Invalidates in-flight summary results and cancels the pending deadline update. */
    private void invalidateSessionSummary() {
        sessionSummaryGeneration++;
        cancelSessionDeadlineUpdate();
    }

    /** Reads the blocking session once and posts its truthful card state. */
    private void publishSessionSummary(
            SessionController controller, SessionStore store, long requestGeneration) {
        boolean active = false;
        boolean attention = false;
        SessionUi.DisplayState display = null;
        String remaining = null;
        String profile = null;
        float remainingMinutes = 0f;
        long remainingMs = 0L;
        String blockingId = store.findBlockingSessionId();
        if (blockingId != null) {
            active = true;
            Session session = store.getSession(blockingId);
            if (session == null) {
                attention = true;
            } else {
                remainingMs = controller.remainingMs(session);
                display = SessionUi.displayState(session.status, remainingMs);
                profile = session.profileName;
                if (display == SessionUi.DisplayState.RUNNING) {
                    remaining = SessionUi.formatRemaining(remainingMs);
                    remainingMinutes = remainingMs / 60000f;
                } else if (display != SessionUi.DisplayState.EXPIRED_PENDING
                        && display != SessionUi.DisplayState.RESTORING) {
                    attention = true;
                }
            }
        }
        final boolean isActive = active;
        final boolean needsAttention = attention;
        final SessionUi.DisplayState displayState = display;
        final String remainingText = remaining;
        final String profileName = profile;
        final float minutes = remainingMinutes;
        final long deadlineMs = remainingMs;
        runOnUiThread(() -> {
            if (!canPublishSessionSummary(requestGeneration)) {
                return;
            }
            if (isActive && displayState == SessionUi.DisplayState.RUNNING) {
                scheduleSessionDeadlineUpdate(deadlineMs);
            } else {
                cancelSessionDeadlineUpdate();
            }
            applySessionState(
                    isActive, needsAttention, displayState, remainingText, profileName, minutes);
        });
    }

    /**
     * One-shot card update at the deadline: no polling and no per-second database
     * work. It re-reads persisted state only (no reconciliation), so the pending state
     * stays observable while the alarm owns restoration; the refresh broadcast updates
     * the card once the session actually completes.
     */
    private void scheduleSessionDeadlineUpdate(long remainingMs) {
        cancelSessionDeadlineUpdate();
        if (remainingMs <= 0 || isFinishing()) {
            return;
        }
        sessionDeadlineCallback = () -> {
            sessionDeadlineCallback = null;
            loadSessionSummary(false);
        };
        handler.postDelayed(sessionDeadlineCallback, remainingMs + 250L);
    }

    private void cancelSessionDeadlineUpdate() {
        if (sessionDeadlineCallback != null) {
            handler.removeCallbacks(sessionDeadlineCallback);
            sessionDeadlineCallback = null;
        }
    }

    private void applySessionState(
            boolean active, boolean attention, SessionUi.DisplayState display,
            String remaining, String profile, float minutes) {
        if (isFinishing()) {
            return;
        }
        sessionActive = active;
        if (!active) {
            onSessionCleared();
            return;
        }

        sessionManage.setVisibility(View.GONE);
        homeDial.setEnabled(false);
        homeDial.setAlpha(1f);
        View selector = findViewById(R.id.profile_selector);
        selector.setEnabled(false);
        selector.setAlpha(0.7f);
        brandSubtitle.setText(getString(R.string.dg_profile_session,
                profile != null ? profile : getString(R.string.session_screen_title)));

        if (attention) {
            lcdTimerState.setText(R.string.dg_lcd_timer_check);
            timerValue.setText(R.string.dg_timer_check);
            timerHint.setText(R.string.dg_timer_attention);
            homeDial.setDetent(0, false);
            homeDial.setContentDescription(getString(R.string.dg_timer_attention));
            updatePrimaryAction();
            return;
        }

        // The countdown is over but restoration has not been verified: never show this
        // as a running or completed session.
        if (display == SessionUi.DisplayState.EXPIRED_PENDING) {
            lcdTimerState.setText(R.string.dg_lcd_timer_expired);
            timerValue.setText(R.string.dg_timer_pending);
            timerHint.setText(R.string.dg_timer_hint_pending);
            homeDial.setDetent(0, false);
            homeDial.setContentDescription(getString(R.string.dg_timer_expired_desc));
            updatePrimaryAction();
            return;
        }
        if (display == SessionUi.DisplayState.RESTORING) {
            lcdTimerState.setText(R.string.dg_lcd_timer_restoring);
            timerValue.setText(R.string.dg_timer_restoring);
            timerHint.setText(R.string.dg_timer_hint_restoring);
            homeDial.setDetent(0, false);
            homeDial.setContentDescription(getString(R.string.dg_timer_restoring_desc));
            updatePrimaryAction();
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
        updatePrimaryAction();
    }

    private void onSessionCleared() {
        sessionActive = false;
        View selector = findViewById(R.id.profile_selector);
        selector.setEnabled(true);
        selector.setAlpha(1f);
        homeDial.setEnabled(true);
        homeDial.setAlpha(1f);
        setDialSelection(selectedMinutes);
        updateProfileSelector();
        updateTimerUi();
        updatePrimaryAction();
    }

    private void setDialSelection(int minutes) {
        int index = indexForMinutes(minutes);
        binding = true;
        homeDial.setDetent(index, false);
        binding = false;
    }

    private int indexForMinutes(int minutes) {
        int best = 0;
        for (int i = 1; i < DialView.MINUTES.length; i++) {
            if (Math.abs(DialView.MINUTES[i] - minutes)
                    < Math.abs(DialView.MINUTES[best] - minutes)) {
                best = i;
            }
        }
        return best;
    }

    private String durationShort(int minutes) {
        switch (minutes) {
            case 15: return getString(R.string.dg_timer_15);
            case 30: return getString(R.string.dg_timer_30);
            case 60: return getString(R.string.dg_timer_60);
            case 120: return getString(R.string.dg_timer_120);
            default: return getString(R.string.dg_timer_off);
        }
    }

    private void updateTimerUi() {
        if (sessionActive) {
            return;
        }
        String label = durationShort(selectedMinutes);
        timerValue.setText(label);
        lcdTimerState.setText(selectedMinutes == 0
                ? getString(R.string.dg_lcd_timer_off)
                : getString(R.string.dg_lcd_timer_set, label));
        if (profiles.isEmpty()) {
            timerHint.setText(R.string.dg_timer_hint_create_profile);
        } else if (selectedProfile == null) {
            timerHint.setText(R.string.dg_timer_hint_select_profile);
        } else if (selectedMinutes == 0) {
            timerHint.setText(R.string.dg_timer_hint_duration);
        } else {
            timerHint.setText(R.string.dg_timer_hint_ready);
        }
    }

    private void updatePrimaryAction() {
        if (btnStartSession == null) {
            return;
        }
        boolean hasPermission = DevSettings.hasPermission(this);
        int text;
        boolean enabled = true;
        if (sessionActive) {
            text = R.string.dg_open_session_action;
        } else if (!hasPermission) {
            text = R.string.dg_action_setup;
        } else if (profiles.isEmpty()) {
            text = R.string.dg_open_profiles_action;
        } else if (selectedProfile == null) {
            text = R.string.dg_select_profile_action;
        } else if (sessionStartInFlight) {
            text = R.string.dg_starting_session;
            enabled = false;
        } else if (selectedMinutes <= 0) {
            text = R.string.dg_start_session;
            enabled = false;
        } else {
            text = R.string.dg_start_session;
        }
        btnStartSession.setText(text);
        btnStartSession.setEnabled(enabled);
        btnStartSession.setAlpha(enabled ? 1f : 0.55f);
        DgUi.hardButton(btnStartSession, sessionActive);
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
        if (lcdCursor != null) {
            lcdCursor.applyToText();
        }

        String markDev = dev ? "■" : "□";
        String markUsb = usb ? "■" : "□";
        String markWifi = wifiSupported ? (wifi ? "■" : "□") : "--";
        lcdSettingsState.setText(getString(
                R.string.dg_lcd_settings, markDev, markUsb, markWifi));

        modeAction.setVisibility(hasPermission ? View.VISIBLE : View.GONE);
        if (hasPermission) {
            modeAction.setText(developmentMode
                    ? R.string.dg_action_safe : R.string.dg_action_enter_dev);
            if (developmentMode) {
                DgUi.softButton(modeAction);
            } else {
                DgUi.hardButton(modeAction, true);
            }
        }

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
        } else if (SnapshotStore.hasUnreadable(this)) {
            // Stored but undecodable: never shown as absent or as a valid snapshot.
            snapshotStatus.setText(R.string.dg_footer_snapshot_unreadable);
            snapshotRestore.setVisibility(View.GONE);
        } else {
            snapshotStatus.setText(R.string.dg_footer_snapshot_none);
            snapshotRestore.setVisibility(View.GONE);
        }

        if (!sessionActive) {
            homeDial.setEnabled(true);
            updateTimerUi();
            updatePrimaryAction();
        }
    }

    private String shortDate(long millis) {
        String value = new SimpleDateFormat("MMM dd", Locale.getDefault())
                .format(new Date(millis));
        return value.toUpperCase(Locale.getDefault());
    }

    // ------------------------------------------------------------ profile and session launch

    private void reloadProfiles() {
        if (profileStore == null) {
            profileStore = new ProfileStore(this);
        }
        try {
            profiles = profileStore.listProfiles();
        } catch (RuntimeException e) {
            profiles = Collections.emptyList();
        }
        // A saved ID is authoritative only while it still resolves; a deleted or
        // unreadable profile clears it rather than leaving a stale selection.
        String savedId = ProfileSelection.load(this);
        if (savedId != null) {
            boolean present = false;
            for (Profile profile : profiles) {
                if (profile.id.equals(savedId)) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                ProfileSelection.clear(this);
                savedId = null;
            }
        }
        String wanted = selectedProfile != null ? selectedProfile.id
                : pendingProfileId != null ? pendingProfileId : savedId;
        selectedProfile = null;
        if (wanted != null) {
            for (Profile profile : profiles) {
                if (profile.id.equals(wanted)) {
                    selectedProfile = profile;
                    break;
                }
            }
        }
        if (selectedProfile == null && profiles.size() == 1) {
            selectedProfile = profiles.get(0);
        }
        pendingProfileId = null;
        updateProfileSelector();
        if (!sessionActive) {
            updateTimerUi();
        }
        updatePrimaryAction();
    }

    private void updateProfileSelector() {
        if (brandSubtitle == null || sessionActive) {
            return;
        }
        View selector = findViewById(R.id.profile_selector);
        if (profiles.isEmpty()) {
            brandSubtitle.setText(R.string.dg_profile_none);
            selector.setContentDescription(getString(R.string.dg_profile_no_profiles_desc));
        } else if (selectedProfile == null) {
            brandSubtitle.setText(R.string.dg_profile_select);
            selector.setContentDescription(getString(R.string.dg_profile_selector_none_desc));
        } else {
            brandSubtitle.setText(getString(
                    R.string.dg_profile_selected, selectedProfile.name));
            selector.setContentDescription(getString(
                    R.string.dg_profile_selector_desc, selectedProfile.name));
        }
    }

    private void onProfileSelector() {
        if (sessionActive) {
            startActivity(new Intent(this, SessionActivity.class));
            return;
        }
        if (profiles.isEmpty()) {
            openProfiles();
            return;
        }
        showProfilePicker();
    }

    private void showProfilePicker() {
        View content = getLayoutInflater().inflate(R.layout.dialog_profile_picker, null);
        content.setBackground(new PanelDrawable(this, false));
        tintAllText(content, DgTheme.get(this).ink);
        LinearLayout list = content.findViewById(R.id.profile_picker_list);
        TextView hint = content.findViewById(R.id.profile_picker_hint);
        hint.setVisibility(profiles.isEmpty() ? View.VISIBLE : View.GONE);
        hint.setTextColor(DgTheme.get(this).muted);
        DgUi.hardButton(content.findViewById(R.id.profile_picker_manage), true);

        final AlertDialog[] dialogHolder = new AlertDialog[1];
        for (Profile profile : profiles) {
            TextView row = new TextView(this);
            row.setText(profile.name);
            row.setTextSize(13);
            row.setTypeface(DgTypeface.monoBold(this));
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
            params.bottomMargin = Ui.dp(this, 8);
            row.setLayoutParams(params);
            if (selectedProfile != null && selectedProfile.id.equals(profile.id)) {
                DgUi.hardButton(row, true);
            } else {
                DgUi.softButton(row);
            }
            row.setContentDescription(profile.name);
            row.setOnClickListener(v -> {
                selectedProfile = profile;
                ProfileSelection.save(MainActivity.this, profile.id);
                updateProfileSelector();
                updateTimerUi();
                updatePrimaryAction();
                dialogHolder[0].dismiss();
            });
            list.addView(row);
        }

        AlertDialog dialog = Ui.dialog(this).setView(content).create();
        dialogHolder[0] = dialog;
        content.findViewById(R.id.profile_picker_manage).setOnClickListener(v -> {
            dialog.dismiss();
            openProfiles();
        });
        content.findViewById(R.id.profile_picker_cancel).setOnClickListener(v -> dialog.dismiss());
        dialog.show();
    }

    private void openProfiles() {
        startActivity(new Intent(this, com.devhoss.devguard.profiles.ProfilesActivity.class));
    }

    private void onPrimaryAction() {
        if (sessionStartInFlight) {
            return;
        }
        if (sessionActive) {
            startActivity(new Intent(this, SessionActivity.class));
            return;
        }
        if (!DevSettings.hasPermission(this)) {
            openSetup();
            return;
        }
        if (profiles.isEmpty()) {
            openProfiles();
            return;
        }
        if (selectedProfile == null) {
            showProfilePicker();
            return;
        }
        if (selectedMinutes <= 0) {
            Ui.toast(this, getString(R.string.dg_timer_hint_duration));
            return;
        }
        showStartSessionDialog();
    }

    private void showStartSessionDialog() {
        if (selectedProfile == null || selectedMinutes <= 0) {
            return;
        }
        confirmProfile = selectedProfile;
        confirmMinutes = selectedMinutes;
        View content = getLayoutInflater().inflate(R.layout.dialog_session_confirm, null);
        content.setBackground(new PanelDrawable(this, false));
        tintAllText(content, DgTheme.get(this).ink);

        ((TextView) content.findViewById(R.id.confirm_profile_name)).setText(confirmProfile.name);
        ((TextView) content.findViewById(R.id.confirm_duration))
                .setText(durationShort(confirmMinutes));

        schedExact = content.findViewById(R.id.sched_exact);
        schedInexact = content.findViewById(R.id.sched_inexact);
        schedWarning = content.findViewById(R.id.sched_warning);
        openExactSettings = content.findViewById(R.id.open_exact_settings);
        inexactDisclosure = content.findViewById(R.id.inexact_disclosure);
        confirmStart = content.findViewById(R.id.confirm_start);
        DgUi.hardButton(confirmStart, true);
        DgUi.softButton(content.findViewById(R.id.confirm_cancel));
        schedWarning.setTextColor(DgTheme.DANGER);
        openExactSettings.setTextColor(DgTheme.accentText(this));
        inexactDisclosure.setTextColor(DgTheme.get(this).muted);
        exactSelected = SessionUi.canScheduleExactAlarms(this);

        schedExact.setOnClickListener(v -> {
            exactSelected = true;
            updateStartDialogState();
        });
        schedInexact.setOnClickListener(v -> {
            exactSelected = false;
            updateStartDialogState();
        });
        openExactSettings.setOnClickListener(v -> openExactAlarmSettings());
        content.findViewById(R.id.confirm_cancel).setOnClickListener(v -> {
            if (sessionConfirmDialog != null) {
                sessionConfirmDialog.dismiss();
                sessionConfirmDialog = null;
            }
        });
        confirmStart.setOnClickListener(v -> {
            if (sessionStartInFlight) {
                return;
            }
            if (exactSelected && !SessionUi.canScheduleExactAlarms(this)) {
                return;
            }
            SchedulingMode mode = exactSelected ? SchedulingMode.EXACT : SchedulingMode.INEXACT;
            if (sessionConfirmDialog != null) {
                sessionConfirmDialog.dismiss();
                sessionConfirmDialog = null;
            }
            startSessionInBackground(confirmProfile, confirmMinutes * 60_000L, mode);
        });

        sessionConfirmDialog = Ui.dialog(this).setView(content).create();
        updateStartDialogState();
        sessionConfirmDialog.show();
    }

    private void updateStartDialogState() {
        if (schedExact == null) {
            return;
        }
        boolean exactAvailable = SessionUi.canScheduleExactAlarms(this);
        boolean blocked = exactSelected && !exactAvailable;
        if (exactSelected) {
            DgUi.hardButton(schedExact, true);
            DgUi.softButton(schedInexact);
        } else {
            DgUi.softButton(schedExact);
            DgUi.hardButton(schedInexact, true);
        }
        schedWarning.setVisibility(blocked ? View.VISIBLE : View.GONE);
        openExactSettings.setVisibility(blocked ? View.VISIBLE : View.GONE);
        inexactDisclosure.setVisibility(
                !exactSelected || blocked ? View.VISIBLE : View.GONE);
        confirmStart.setEnabled(!blocked);
        confirmStart.setAlpha(blocked ? 0.5f : 1f);
    }

    private void tintAllText(View view, int color) {
        if (view instanceof TextView) {
            ((TextView) view).setTextColor(color);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                tintAllText(group.getChildAt(i), color);
            }
        }
    }

    private void openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return;
        }
        Uri packageUri = Uri.parse("package:" + getPackageName());
        try {
            startActivityForResult(
                    new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri),
                    REQUEST_EXACT_ALARM);
        } catch (ActivityNotFoundException e) {
            try {
                startActivityForResult(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
                        REQUEST_EXACT_ALARM);
            } catch (ActivityNotFoundException ignored) {
                // No settings surface on this device; the exact choice stays blocked.
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_EXACT_ALARM
                && sessionConfirmDialog != null && sessionConfirmDialog.isShowing()) {
            updateStartDialogState();
        }
    }

    private void startSessionInBackground(Profile profile, long durationMs, SchedulingMode mode) {
        sessionStartInFlight = true;
        updatePrimaryAction();
        boolean queued = SessionUi.submit(() -> {
            Session started = null;
            RuntimeException failure = null;
            SessionController controller = SessionRuntime.controller(this);
            try {
                started = controller.startSession(profile, durationMs, mode);
            } catch (RuntimeException e) {
                failure = e;
            } finally {
                controller.close();
            }
            final Session startedSession = started;
            final RuntimeException error = failure;
            runOnUiThread(() -> {
                sessionStartInFlight = false;
                if (error == null) {
                    RefreshCenter.refreshAll(this);
                    Ui.toast(this, getString(R.string.session_started_toast));
                    selectedMinutes = 0;
                    setDialSelection(0);
                    updateTimerUi();
                    maybeRequestNotificationPermission();
                    startActivity(new Intent(this, SessionActivity.class));
                } else if (error instanceof SessionConflictException) {
                    showSessionConflictDialog();
                } else if (error instanceof SessionController.UnknownOriginalValueException) {
                    showStartFailure(getString(R.string.session_start_unknown_original,
                            com.devhoss.devguard.profiles.ProfileUi.label(this,
                                    ((SessionController.UnknownOriginalValueException) error)
                                            .settingId)));
                } else if (error instanceof SessionController.SessionDriftException) {
                    showStartFailure(getString(R.string.session_start_drift));
                } else if (error instanceof SessionController.SessionSchedulingException) {
                    showStartFailure(getString(R.string.session_start_scheduling_failed));
                } else {
                    String message = error.getMessage();
                    showStartFailure(message == null || message.isEmpty()
                            ? getString(R.string.session_op_failed) : message);
                }
                updatePrimaryAction();
            });
        });
        if (!queued) {
            sessionStartInFlight = false;
            showStartFailure(getString(R.string.session_op_failed));
            updatePrimaryAction();
        }
    }

    private void showStartFailure(String message) {
        showConsoleMessage(R.string.session_start_failed_title, message,
                android.R.string.ok, null, 0, null);
    }

    private void showSessionConflictDialog() {
        showConsoleMessage(R.string.session_start_conflict_title,
                getString(R.string.session_start_conflict_body),
                R.string.session_open_action,
                () -> startActivity(new Intent(this, SessionActivity.class)),
                0, null);
    }

    private void showConsoleMessage(
            int titleRes, CharSequence message,
            int positiveRes, Runnable positive,
            int negativeRes, Runnable negative) {
        DgTheme.Tokens t = DgTheme.get(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 16));
        content.setBackground(new PanelDrawable(this, false));

        TextView title = new TextView(this);
        title.setTextAppearance(R.style.DgText_Label);
        title.setText(titleRes);
        title.setTextColor(t.ink);
        content.addView(title);

        TextView body = new TextView(this);
        body.setTextAppearance(R.style.DgText_Hint);
        body.setText(message);
        body.setTextColor(t.muted);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyParams.topMargin = Ui.dp(this, 8);
        content.addView(body, bodyParams);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48));
        buttonsParams.topMargin = Ui.dp(this, 14);
        content.addView(buttons, buttonsParams);

        final AlertDialog[] holder = new AlertDialog[1];
        if (negativeRes != 0) {
            TextView no = new TextView(this);
            no.setTextAppearance(R.style.DgText_HardButton_Small);
            no.setText(negativeRes);
            no.setGravity(android.view.Gravity.CENTER);
            DgUi.softButton(no);
            no.setOnClickListener(v -> {
                holder[0].dismiss();
                if (negative != null) negative.run();
            });
            buttons.addView(no, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        TextView yes = new TextView(this);
        yes.setTextAppearance(R.style.DgText_HardButton_Small);
        yes.setText(positiveRes);
        yes.setGravity(android.view.Gravity.CENTER);
        DgUi.hardButton(yes, true);
        yes.setOnClickListener(v -> {
            holder[0].dismiss();
            if (positive != null) positive.run();
        });
        LinearLayout.LayoutParams yesParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.4f);
        if (negativeRes != 0) {
            yesParams.leftMargin = Ui.dp(this, 8);
        }
        buttons.addView(yes, yesParams);

        AlertDialog dialog = Ui.dialog(this).setView(content).create();
        holder[0] = dialog;
        dialog.show();
    }

    private void maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (SessionUi.notificationPermissionAsked(this)) {
            return;
        }
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.session_notif_rationale_title)
                .setMessage(R.string.session_notif_rationale_body)
                .setNegativeButton(R.string.session_notif_not_now,
                        (dialog, which) -> SessionUi.markNotificationPermissionAsked(this))
                .setPositiveButton(R.string.session_notif_enable,
                        (dialog, which) -> requestPermissions(
                                new String[]{Manifest.permission.POST_NOTIFICATIONS},
                                REQUEST_NOTIFICATIONS))
                .show();
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            SessionUi.markNotificationPermissionAsked(this);
        }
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
        View root = getLayoutInflater().inflate(
                R.layout.dialog_settings, new FrameLayout(this), false);
        Dialog dialog = DgOverlay.show(this, root);
        settingsDialog = dialog;
        LinearLayout content = root.findViewById(R.id.settings_panel);
        DgUi.panel(content);
        DgTheme.Tokens t = DgTheme.get(this);

        ImageButton settingsTheme = content.findViewById(R.id.btn_settings_theme);
        ImageButton settingsBack = content.findViewById(R.id.btn_settings_back);
        DgUi.iconButton(settingsTheme);
        DgUi.iconButton(settingsBack);
        settingsTheme.setImageTintList(ColorStateList.valueOf(t.ink));
        settingsBack.setImageTintList(ColorStateList.valueOf(t.ink));

        tintAllText(content, t.ink);
        ((TextView) content.findViewById(R.id.settings_brand_subtitle)).setTextColor(t.muted);
        ((TextView) content.findViewById(R.id.settings_title)).setTextColor(t.ink);
        ((TextView) content.findViewById(R.id.settings_version)).setTextColor(t.muted);
        ((TextView) content.findViewById(R.id.settings_appearance_label)).setTextColor(t.muted);
        ((TextView) content.findViewById(R.id.settings_widget_label)).setTextColor(t.muted);
        ((TextView) content.findViewById(R.id.settings_widgets_label)).setTextColor(t.muted);
        ((TextView) content.findViewById(R.id.settings_rim_desc)).setTextColor(t.muted);
        ((TextView) content.findViewById(R.id.settings_sound_desc)).setTextColor(t.muted);
        ((TextView) content.findViewById(R.id.settings_tile_state)).setTextColor(t.muted);
        ((TextView) content.findViewById(R.id.settings_local_note)).setTextColor(t.muted);
        int divider = (t.border & 0x00FFFFFF) | 0x55000000;
        content.findViewById(R.id.settings_widget_divider).setBackgroundColor(divider);
        content.findViewById(R.id.settings_actions_divider).setBackgroundColor(divider);
        content.findViewById(R.id.settings_sound_divider).setBackgroundColor(divider);

        TextView version = content.findViewById(R.id.settings_version);
        try {
            String versionName = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            version.setText(getString(R.string.dg_settings_version, versionName));
        } catch (PackageManager.NameNotFoundException e) {
            version.setVisibility(View.GONE);
        }

        RadioGroup themeGroup = content.findViewById(R.id.theme_group);
        RadioGroup surfaceGroup = content.findViewById(R.id.widget_surface_group);
        styleSegmentTrack(themeGroup);
        styleSegmentTrack(surfaceGroup);

        final TextView[] themeSegments = {
                content.findViewById(R.id.theme_system),
                content.findViewById(R.id.theme_light),
                content.findViewById(R.id.theme_dark)};
        final int[] themeValues = {
                ThemeHelper.MODE_SYSTEM, ThemeHelper.MODE_LIGHT, ThemeHelper.MODE_DARK};
        int themeMode = ThemeHelper.getMode(this);
        themeGroup.check(themeIdFor(themeMode));
        paintSegments(themeSegments, themeValues, themeMode);
        themeGroup.setOnCheckedChangeListener((group, checkedId) -> {
            int selected = themeModeFor(checkedId);
            paintSegments(themeSegments, themeValues, selected);
            if (selected == ThemeHelper.getMode(MainActivity.this)) {
                return;
            }
            ThemeHelper.setMode(MainActivity.this, selected);
            dialog.dismiss();
            recreate();
        });

        final TextView[] surfaceSegments = {
                content.findViewById(R.id.widget_surface_default),
                content.findViewById(R.id.widget_surface_clear)};
        final int[] surfaceValues = {
                WidgetSurface.MATERIAL_DEFAULT, WidgetSurface.MATERIAL_CLEAR};
        int surface = WidgetSurface.getMaterial(this);
        surfaceGroup.check(surface == WidgetSurface.MATERIAL_CLEAR
                ? R.id.widget_surface_clear : R.id.widget_surface_default);
        paintSegments(surfaceSegments, surfaceValues, surface);
        surfaceGroup.setOnCheckedChangeListener((group, checkedId) -> {
            int selected = checkedId == R.id.widget_surface_clear
                    ? WidgetSurface.MATERIAL_CLEAR : WidgetSurface.MATERIAL_DEFAULT;
            paintSegments(surfaceSegments, surfaceValues, selected);
            if (selected == WidgetSurface.getMaterial(MainActivity.this)) {
                return;
            }
            WidgetSurface.setMaterial(MainActivity.this, selected);
            Widgets.updateAll(MainActivity.this);
        });

        Switch knobSound = content.findViewById(R.id.sw_knob_sound);
        knobSound.setChecked(DialView.isTickSoundEnabled(this));
        styleDgSwitch(knobSound);
        knobSound.setOnCheckedChangeListener((buttonView, isChecked) -> {
            styleDgSwitch(knobSound);
            DialView.setTickSoundEnabled(MainActivity.this, isChecked);
            homeDial.setTickSound(isChecked);
        });

        Switch rim = content.findViewById(R.id.sw_specular);
        rim.setChecked(WidgetSurface.hasSpecularRim(this));
        styleDgSwitch(rim);
        rim.setOnCheckedChangeListener((buttonView, isChecked) -> {
            styleDgSwitch(rim);
            WidgetSurface.setSpecularRim(MainActivity.this, isChecked);
            Widgets.updateAll(MainActivity.this);
        });

        TextView adbState = content.findViewById(R.id.settings_adb_state);
        adbState.setText(DevSettings.hasPermission(this)
                ? R.string.settings_adb_state_granted
                : R.string.settings_adb_state_required);
        adbState.setTextColor(t.muted);
        content.findViewById(R.id.action_adb).setContentDescription(
                getString(R.string.settings_adb) + ". " + adbState.getText());
        content.findViewById(R.id.action_tile).setContentDescription(
                getString(R.string.settings_tile) + ". "
                        + getString(R.string.settings_tile_state));
        content.findViewById(R.id.action_widget_pill).setContentDescription(
                getString(R.string.settings_widget_pill));
        content.findViewById(R.id.action_widget_compact).setContentDescription(
                getString(R.string.settings_widget_compact));
        content.findViewById(R.id.action_widget_expanded).setContentDescription(
                getString(R.string.settings_widget_expanded));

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

        content.findViewById(R.id.btn_settings_back).setOnClickListener(v -> dialog.dismiss());
        content.findViewById(R.id.btn_settings_theme).setOnClickListener(v -> {
            int target = DgTheme.isDark(this) ? DgTheme.LIGHT : DgTheme.DARK;
            DgTheme.setMode(this, target);
            dialog.dismiss();
            recreate();
        });
    }

    private void styleSegmentTrack(LinearLayout track) {
        DgTheme.Tokens t = DgTheme.get(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.trackTop);
        bg.setCornerRadius(DgTheme.dp(this, 14));
        bg.setStroke(Math.max(1, (int) DgTheme.dp(this, 1)), t.border);
        track.setBackground(bg);
    }

    private static int themeIdFor(int mode) {
        if (mode == ThemeHelper.MODE_LIGHT) {
            return R.id.theme_light;
        }
        if (mode == ThemeHelper.MODE_DARK) {
            return R.id.theme_dark;
        }
        return R.id.theme_system;
    }

    private static int themeModeFor(int id) {
        if (id == R.id.theme_light) {
            return ThemeHelper.MODE_LIGHT;
        }
        if (id == R.id.theme_dark) {
            return ThemeHelper.MODE_DARK;
        }
        return ThemeHelper.MODE_SYSTEM;
    }

    private void paintSegments(TextView[] segments, int[] values, int selected) {
        for (int i = 0; i < segments.length; i++) {
            styleSegment(segments[i], values[i] == selected);
        }
    }

    private void styleSegment(TextView segment, boolean active) {
        DgTheme.Tokens t = DgTheme.get(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(DgTheme.dp(this, 10));
        if (active) {
            bg.setColor(DgTheme.ACCENT);
            segment.setTextColor(DgTheme.ACCENT_INK);
        } else {
            bg.setColor(Color.TRANSPARENT);
            segment.setTextColor(t.ink);
        }
        segment.setBackground(bg);
    }

    private void styleDgSwitch(Switch view) {
        DgTheme.Tokens t = DgTheme.get(this);
        boolean checked = view.isChecked();
        GradientDrawable track = new GradientDrawable();
        track.setCornerRadius(DgTheme.dp(this, 15));
        track.setColor(checked ? DgTheme.ACCENT : t.trackTop);
        track.setStroke(Math.max(1, (int) DgTheme.dp(this, 1)),
                checked ? DgTheme.ACCENT_EDGE : t.border);
        track.setSize((int) DgTheme.dp(this, 50), (int) DgTheme.dp(this, 30));
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(checked ? 0xFFFFFFFF : t.knobBottom);
        thumb.setSize((int) DgTheme.dp(this, 24), (int) DgTheme.dp(this, 24));
        view.setTrackDrawable(track);
        view.setThumbDrawable(thumb);
    }

    // ------------------------------------------------------------ snapshot overlays

    private static final int RESTORE_CHANGED = 0;
    private static final int RESTORE_SAME = 1;
    private static final int RESTORE_LEFT_ALONE = 2;

    private void showSnapshotDialog() {
        Snapshot snapshot = SnapshotStore.load(this);
        boolean unreadable = snapshot == null && SnapshotStore.hasUnreadable(this);
        View content = getLayoutInflater().inflate(
                R.layout.dialog_snapshot, new FrameLayout(this), false);
        Dialog dialog = DgOverlay.show(this, content);
        DgUi.panel(content);
        DgTheme.Tokens t = DgTheme.get(this);

        TextView label = content.findViewById(R.id.snapshot_label);
        TextView title = content.findViewById(R.id.snapshot_title);
        TextView modeState = content.findViewById(R.id.snapshot_mode_state);
        TextView body = content.findViewById(R.id.snapshot_body);
        LinearLayout lcd = content.findViewById(R.id.snapshot_lcd);
        TextView lcdTitle = content.findViewById(R.id.snapshot_lcd_title);
        TextView lcdVersion = content.findViewById(R.id.snapshot_lcd_version);
        TextView lcdMeta = content.findViewById(R.id.snapshot_lcd_meta);
        TextView lcdMarks = content.findViewById(R.id.snapshot_lcd_marks);
        TextView save = content.findViewById(R.id.snapshot_save);
        TextView forget = content.findViewById(R.id.snapshot_forget);
        TextView done = content.findViewById(R.id.snapshot_done);

        label.setTextColor(t.muted);
        title.setTextColor(t.ink);
        modeState.setTextColor(t.muted);
        body.setTextColor(t.muted);
        DgUi.lcd(lcd);
        lcdTitle.setTextColor(t.lcdInk);
        lcdVersion.setTextColor(t.lcdInk);
        lcdMeta.setTextColor(t.lcdInk);
        lcdMarks.setTextColor(t.lcdInk);
        content.findViewById(R.id.snapshot_lcd_divider).setBackgroundColor(
                (t.lcdInk & 0x00FFFFFF) | 0x55000000);
        DgUi.hardButton(save, true);
        DgUi.softButton(forget);
        DgUi.softButton(done);

        boolean safeMode = DevSettings.currentMode(this) == DevSettings.Mode.SAFE;
        modeState.setText(safeMode
                ? R.string.dg_snapshot_mode_safe : R.string.dg_snapshot_mode_dev);
        modeState.setTextColor(safeMode ? DgTheme.WARN : t.muted);

        if (snapshot != null) {
            title.setText(getString(R.string.snapshot_version, snapshot.version));
            body.setText(R.string.snapshot_dialog_body);
            lcdTitle.setText(R.string.dg_snapshot_lcd_saved);
            lcdVersion.setText(getString(R.string.dg_snapshot_short_version, snapshot.version));
            lcdMeta.setText(snapshotMeta(snapshot));
            lcdMarks.setText(getString(R.string.dg_lcd_settings,
                    mark(snapshot.devOptions), mark(snapshot.usb),
                    snapshotWirelessMark(snapshot)));
            DgUi.led(content.findViewById(R.id.snapshot_led), DgTheme.ACCENT);
            save.setVisibility(View.VISIBLE);
            save.setText(R.string.dg_snapshot_replace_action);
            save.setOnClickListener(v -> showReplaceSnapshotConfirm(dialog, snapshot));
            forget.setVisibility(View.VISIBLE);
            forget.setOnClickListener(v -> showForgetSnapshotConfirm(dialog));
        } else if (unreadable) {
            title.setText(R.string.dg_snapshot_unreadable_title);
            body.setText(R.string.dg_snapshot_unreadable_body);
            lcdTitle.setText(R.string.dg_snapshot_lcd_unreadable);
            lcdVersion.setText("");
            lcdMeta.setText(R.string.dg_snapshot_unreadable_meta);
            lcdMarks.setVisibility(View.GONE);
            DgUi.led(content.findViewById(R.id.snapshot_led), DgTheme.DANGER);
            save.setVisibility(View.GONE);
            forget.setVisibility(View.VISIBLE);
            forget.setOnClickListener(v -> showForgetSnapshotConfirm(dialog));
        } else {
            title.setText(R.string.dg_snapshot_none_title);
            body.setText(R.string.dg_snapshot_none_body);
            lcdTitle.setText(R.string.dg_snapshot_lcd_none);
            lcdVersion.setText("");
            lcdMeta.setText(R.string.dg_snapshot_none_meta);
            lcdMarks.setVisibility(View.GONE);
            DgUi.led(content.findViewById(R.id.snapshot_led), t.led);
            save.setVisibility(View.VISIBLE);
            save.setOnClickListener(v -> captureFromPanel(dialog));
            forget.setVisibility(View.GONE);
        }

        done.setOnClickListener(v -> dialog.dismiss());
    }

    /** Captures the live configuration from the snapshot panel. */
    private void captureFromPanel(Dialog dialog) {
        if (!DevSettings.hasPermission(this)) {
            dialog.dismiss();
            openSetup();
            return;
        }
        SnapshotStore.capture(this);
        Ui.toast(this, getString(R.string.snapshot_saved_toast));
        dialog.dismiss();
        refresh();
    }

    /**
     * Replacing a saved recovery point is destructive, so it always goes through an
     * explicit DG-01 confirmation on top of the snapshot panel.
     */
    private void showReplaceSnapshotConfirm(Dialog parent, Snapshot snapshot) {
        View content = getLayoutInflater().inflate(
                R.layout.dialog_snapshot_replace, new FrameLayout(this), false);
        Dialog dialog = DgOverlay.show(this, content);
        DgUi.panel(content);
        DgTheme.Tokens t = DgTheme.get(this);

        TextView title = content.findViewById(R.id.replace_title);
        TextView body = content.findViewById(R.id.replace_body);
        TextView safeWarning = content.findViewById(R.id.replace_safe_warning);
        LinearLayout lcd = content.findViewById(R.id.replace_lcd);
        TextView lcdTitle = content.findViewById(R.id.replace_lcd_title);
        TextView lcdMeta = content.findViewById(R.id.replace_lcd_meta);
        TextView confirm = content.findViewById(R.id.replace_confirm);
        TextView cancel = content.findViewById(R.id.replace_cancel);

        title.setTextColor(t.ink);
        body.setTextColor(t.muted);
        safeWarning.setTextColor(DgTheme.WARN);
        DgUi.lcd(lcd);
        lcdTitle.setTextColor(t.lcdInk);
        lcdMeta.setTextColor(t.lcdInk);
        content.findViewById(R.id.replace_lcd_divider).setBackgroundColor(
                (t.lcdInk & 0x00FFFFFF) | 0x55000000);
        DgUi.hardButton(confirm, true);
        DgUi.softButton(cancel);
        DgUi.led(content.findViewById(R.id.replace_led), DgTheme.DANGER);

        body.setText(getString(R.string.dg_snapshot_replace_body, snapshotMeta(snapshot)));
        lcdTitle.setText(getString(R.string.dg_snapshot_lcd_version, snapshot.version));
        lcdMeta.setText(getString(R.string.dg_snapshot_short_version, snapshot.version));

        boolean safeMode = DevSettings.currentMode(this) == DevSettings.Mode.SAFE;
        safeWarning.setVisibility(safeMode ? View.VISIBLE : View.GONE);

        confirm.setOnClickListener(v -> {
            if (!dialog.isShowing()) {
                return;
            }
            if (!DevSettings.hasPermission(this)) {
                // Same policy as the empty-snapshot path: never capture without it.
                dialog.dismiss();
                parent.dismiss();
                openSetup();
                return;
            }
            dialog.dismiss();
            parent.dismiss();
            SnapshotStore.capture(this);
            Ui.toast(this, getString(R.string.snapshot_saved_toast));
            refresh();
        });
        cancel.setOnClickListener(v -> dialog.dismiss());
    }

    private static String mark(boolean value) {
        return value ? "\u25A0" : "\u25A1";
    }

    private String snapshotWirelessMark(Snapshot snapshot) {
        if (!DevSettings.supportsWireless()) {
            return "--";
        }
        if (snapshot.wireless == Snapshot.WIRELESS_UNKNOWN) {
            return "?";
        }
        return mark(snapshot.wireless == Snapshot.WIRELESS_ON);
    }

    private String snapshotMeta(Snapshot snapshot) {
        return snapshot.timestamp > 0
                ? Ui.timestamp(this, snapshot.timestamp)
                : getString(R.string.dg_snapshot_timestamp_unknown);
    }

    private String booleanText(Boolean value) {
        if (value == null) {
            return getString(R.string.preview_current_unknown);
        }
        return getString(value ? R.string.state_on : R.string.state_off);
    }

    private void showForgetSnapshotConfirm(Dialog parent) {
        Snapshot snapshot = SnapshotStore.load(this);
        boolean unreadable = snapshot == null && SnapshotStore.hasUnreadable(this);
        if (snapshot == null && !unreadable) {
            parent.dismiss();
            refresh();
            return;
        }
        View content = getLayoutInflater().inflate(
                R.layout.dialog_snapshot_forget, new FrameLayout(this), false);
        Dialog dialog = DgOverlay.show(this, content);
        DgUi.panel(content);
        DgTheme.Tokens t = DgTheme.get(this);

        TextView title = content.findViewById(R.id.forget_title);
        TextView body = content.findViewById(R.id.forget_body);
        LinearLayout lcd = content.findViewById(R.id.forget_lcd);
        TextView lcdTitle = content.findViewById(R.id.forget_lcd_title);
        TextView lcdCount = content.findViewById(R.id.forget_lcd_count);
        TextView lcdMeta = content.findViewById(R.id.forget_lcd_meta);
        TextView lcdWarning = content.findViewById(R.id.forget_lcd_warning);
        TextView confirm = content.findViewById(R.id.forget_confirm);
        TextView cancel = content.findViewById(R.id.forget_cancel);

        title.setTextColor(t.ink);
        body.setTextColor(t.muted);
        DgUi.lcd(lcd);
        lcdTitle.setTextColor(t.lcdInk);
        lcdCount.setTextColor(t.lcdInk);
        lcdMeta.setTextColor(t.lcdInk);
        lcdWarning.setTextColor(t.lcdInk);
        content.findViewById(R.id.forget_lcd_divider).setBackgroundColor(
                (t.lcdInk & 0x00FFFFFF) | 0x55000000);
        DgUi.hardButton(confirm, false);
        DgUi.softButton(cancel);
        DgUi.led(content.findViewById(R.id.forget_led), DgTheme.DANGER);

        if (snapshot != null) {
            body.setText(getString(R.string.dg_snapshot_forget_body, snapshot.version));
            lcdTitle.setText(getString(R.string.dg_snapshot_lcd_version, snapshot.version));
            lcdCount.setText(getString(R.string.dg_snapshot_settings_count, 3));
            lcdMeta.setText(snapshotMeta(snapshot));
        } else {
            title.setText(R.string.dg_snapshot_forget_unreadable_title);
            body.setText(R.string.dg_snapshot_forget_unreadable_body);
            lcdTitle.setText(R.string.dg_snapshot_lcd_unreadable);
            lcdCount.setText("");
            lcdMeta.setText(R.string.dg_snapshot_unreadable_meta);
        }

        confirm.setOnClickListener(v -> {
            if (!dialog.isShowing()) {
                return;
            }
            dialog.dismiss();
            parent.dismiss();
            SnapshotStore.forget(this);
            Ui.toast(this, getString(R.string.snapshot_forgotten_toast));
            refresh();
        });
        cancel.setOnClickListener(v -> dialog.dismiss());
    }

    private void showRestoreSnapshotConfirm() {
        Snapshot snapshot = SnapshotStore.load(this);
        if (snapshot == null) {
            showSnapshotDialog();
            return;
        }
        View content = getLayoutInflater().inflate(
                R.layout.dialog_snapshot_restore, new FrameLayout(this), false);
        Dialog dialog = DgOverlay.show(this, content);
        DgUi.panel(content);
        DgTheme.Tokens t = DgTheme.get(this);

        TextView title = content.findViewById(R.id.restore_title);
        TextView body = content.findViewById(R.id.restore_body);
        LinearLayout lcd = content.findViewById(R.id.restore_lcd);
        LinearLayout lines = content.findViewById(R.id.restore_lines);
        TextView summary = content.findViewById(R.id.restore_summary);
        TextView confirm = content.findViewById(R.id.restore_confirm);
        TextView cancel = content.findViewById(R.id.restore_cancel);

        title.setTextColor(t.ink);
        body.setTextColor(t.muted);
        DgUi.lcd(lcd);
        summary.setTextColor(t.lcdInk);
        content.findViewById(R.id.restore_divider).setBackgroundColor(
                (t.lcdInk & 0x00FFFFFF) | 0x55000000);
        DgUi.hardButton(confirm, true);
        DgUi.softButton(cancel);
        DgUi.led(content.findViewById(R.id.restore_led), DgTheme.ACCENT);

        title.setText(getString(R.string.dg_snapshot_restore_title, snapshot.version));
        body.setText(getString(R.string.dg_snapshot_restore_body,
                snapshot.timestamp > 0
                        ? Ui.timestamp(this, snapshot.timestamp)
                        : getString(R.string.dg_snapshot_timestamp_unknown)));

        int changes = 0;
        int same = 0;
        int left = 0;
        int state = addRestoreLine(lines, getString(R.string.dev_options_title),
                DevSettings.isDevOptionsEnabled(this), snapshot.devOptions, null);
        if (state == RESTORE_CHANGED) changes++; else if (state == RESTORE_SAME) same++; else left++;
        state = addRestoreLine(lines, getString(R.string.usb_title),
                DevSettings.isUsbEnabled(this), snapshot.usb, null);
        if (state == RESTORE_CHANGED) changes++; else if (state == RESTORE_SAME) same++; else left++;
        if (!DevSettings.supportsWireless()) {
            state = addRestoreLine(lines, getString(R.string.wifi_title), null, null,
                    getString(R.string.dg_snapshot_wifi_unsupported));
        } else if (snapshot.wireless == Snapshot.WIRELESS_UNKNOWN) {
            state = addRestoreLine(lines, getString(R.string.wifi_title), null, null,
                    getString(R.string.dg_snapshot_wifi_unknown));
        } else {
            state = addRestoreLine(lines, getString(R.string.wifi_title),
                    DevSettings.isWirelessEnabled(this),
                    snapshot.wireless == Snapshot.WIRELESS_ON, null);
        }
        if (state == RESTORE_CHANGED) changes++; else if (state == RESTORE_SAME) same++; else left++;

        String summaryText = getString(R.string.dg_snapshot_restore_summary, changes, same);
        if (left > 0) {
            summaryText = getString(
                    R.string.dg_snapshot_summary_with_left, summaryText, left);
        }
        summary.setText(summaryText);

        confirm.setOnClickListener(v -> {
            if (!dialog.isShowing()) {
                return;
            }
            dialog.dismiss();
            ModeController.Outcome outcome = ModeController.restoreDevelopmentMode(this);
            refresh();
            showSnapshotResult(outcome, snapshot);
        });
        cancel.setOnClickListener(v -> dialog.dismiss());
    }

    private int addRestoreLine(
            LinearLayout container,
            String label,
            Boolean current,
            Boolean saved,
            String leftAloneReason) {
        DgTheme.Tokens t = DgTheme.get(this);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int pad = (int) DgTheme.dp(this, 2);
        row.setPadding(0, pad, 0, pad);
        TextView left = new TextView(this);
        left.setTypeface(DgTypeface.lcd(this));
        left.setTextSize(19);
        left.setTextColor(t.lcdInk);
        TextView right = new TextView(this);
        right.setTypeface(DgTypeface.lcd(this));
        right.setTextSize(19);
        right.setTextColor(t.lcdInk);
        int state;
        if (leftAloneReason != null) {
            left.setText(getString(
                    R.string.dg_snapshot_left_reason, label, leftAloneReason));
            right.setText(R.string.dg_snapshot_left_alone);
            right.setAlpha(0.55f);
            state = RESTORE_LEFT_ALONE;
        } else {
            boolean change = current == null || current.booleanValue() != saved;
            left.setText(getString(R.string.dg_snapshot_value_arrow,
                    label, booleanText(current), booleanText(saved)));
            right.setText(change ? R.string.dg_snapshot_change : R.string.dg_snapshot_same);
            if (!change) {
                right.setAlpha(0.55f);
            }
            state = change ? RESTORE_CHANGED : RESTORE_SAME;
        }
        row.addView(left, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(right);
        container.addView(row);
        return state;
    }

    private void showSnapshotResult(ModeController.Outcome outcome, Snapshot snapshot) {
        View content = getLayoutInflater().inflate(
                R.layout.dialog_snapshot_result, new FrameLayout(this), false);
        Dialog dialog = DgOverlay.showBottom(this, content);
        DgUi.panel(content);
        DgTheme.Tokens t = DgTheme.get(this);

        TextView label = content.findViewById(R.id.result_label);
        TextView title = content.findViewById(R.id.result_title);
        LinearLayout lcd = content.findViewById(R.id.result_lcd);
        TextView message = content.findViewById(R.id.result_message);
        LinearLayout lines = content.findViewById(R.id.result_lines);
        TextView summary = content.findViewById(R.id.result_summary);
        TextView done = content.findViewById(R.id.result_done);
        TextView meta = content.findViewById(R.id.result_meta);

        label.setTextColor(t.muted);
        title.setTextColor(t.ink);
        meta.setTextColor(t.muted);
        DgUi.lcd(lcd);
        message.setTextColor(t.lcdInk);
        summary.setTextColor(t.lcdInk);
        content.findViewById(R.id.result_divider).setBackgroundColor(
                (t.lcdInk & 0x00FFFFFF) | 0x55000000);
        content.findViewById(R.id.result_handle).setBackgroundColor(t.border);
        DgUi.hardButton(done, false);

        int left = 0;
        left += addResultLine(lines, getString(R.string.dev_options_title),
                snapshot.devOptions, DevSettings.isDevOptionsEnabled(this), null) == RESTORE_LEFT_ALONE ? 1 : 0;
        left += addResultLine(lines, getString(R.string.usb_title),
                snapshot.usb, DevSettings.isUsbEnabled(this), null) == RESTORE_LEFT_ALONE ? 1 : 0;
        if (!DevSettings.supportsWireless()) {
            left += addResultLine(lines, getString(R.string.wifi_title), null, null,
                    getString(R.string.dg_snapshot_wifi_unsupported)) == RESTORE_LEFT_ALONE ? 1 : 0;
        } else if (snapshot.wireless == Snapshot.WIRELESS_UNKNOWN) {
            left += addResultLine(lines, getString(R.string.wifi_title), null, null,
                    getString(R.string.dg_snapshot_wifi_unknown)) == RESTORE_LEFT_ALONE ? 1 : 0;
        } else {
            left += addResultLine(lines, getString(R.string.wifi_title),
                    snapshot.wireless == Snapshot.WIRELESS_ON,
                    DevSettings.isWirelessEnabled(this), null) == RESTORE_LEFT_ALONE ? 1 : 0;
        }

        // The controller outcome stays authoritative; the UI additionally classifies
        // completeness so a SUCCESS with intentionally skipped values is not called
        // a full restore.
        int labelRes;
        int summaryRes;
        int ledColor;
        switch (outcome.status) {
            case SUCCESS:
                if (left == 0) {
                    labelRes = R.string.dg_snapshot_result_restored;
                    summaryRes = R.string.dg_snapshot_result_summary_ok;
                    ledColor = DgTheme.ACCENT;
                } else {
                    labelRes = R.string.dg_snapshot_result_left_alone;
                    summaryRes = R.string.dg_snapshot_result_summary_left;
                    ledColor = DgTheme.WARN;
                }
                break;
            case PARTIAL:
                labelRes = R.string.dg_snapshot_result_partial;
                summaryRes = R.string.dg_snapshot_result_summary_partial;
                ledColor = DgTheme.WARN;
                break;
            case FAILURE:
            default:
                labelRes = R.string.dg_snapshot_result_failed;
                summaryRes = R.string.dg_snapshot_result_summary_failed;
                ledColor = DgTheme.DANGER;
                break;
        }
        label.setText(labelRes);
        title.setText(getString(R.string.snapshot_version, snapshot.version));
        message.setText(outcome.message != null
                ? outcome.message : getString(R.string.dg_snapshot_result_no_message));
        DgUi.led(content.findViewById(R.id.result_led), ledColor);

        String summaryText = getString(summaryRes);
        if (left > 0) {
            summaryText = getString(
                    R.string.dg_snapshot_summary_with_left, summaryText, left);
        }
        summary.setText(summaryText);
        meta.setText(snapshot.timestamp > 0
                ? getString(R.string.dg_snapshot_result_meta,
                        Ui.timestamp(this, snapshot.timestamp), snapshot.version)
                : getString(R.string.snapshot_version, snapshot.version));
        done.setOnClickListener(v -> dialog.dismiss());
    }

    private int addResultLine(
            LinearLayout container,
            String label,
            Boolean saved,
            Boolean current,
            String leftAloneReason) {
        DgTheme.Tokens t = DgTheme.get(this);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int pad = (int) DgTheme.dp(this, 2);
        row.setPadding(0, pad, 0, pad);
        TextView left = new TextView(this);
        left.setTypeface(DgTypeface.lcd(this));
        left.setTextSize(19);
        left.setTextColor(t.lcdInk);
        TextView right = new TextView(this);
        right.setTypeface(DgTypeface.lcd(this));
        right.setTextSize(19);
        right.setTextColor(t.lcdInk);
        int state;
        if (leftAloneReason != null) {
            left.setText(getString(
                    R.string.dg_snapshot_left_reason, label, leftAloneReason));
            right.setText(R.string.dg_snapshot_left_alone);
            right.setAlpha(0.55f);
            state = RESTORE_LEFT_ALONE;
        } else {
            left.setText(getString(R.string.dg_snapshot_value_arrow,
                    label, booleanText(current), booleanText(saved)));
            boolean match = current != null && current.booleanValue() == saved;
            right.setText(match
                    ? R.string.dg_snapshot_now_match : R.string.dg_snapshot_now_differs);
            if (!match) {
                right.setAlpha(1f);
            } else {
                right.setAlpha(0.55f);
            }
            state = match ? RESTORE_SAME : RESTORE_CHANGED;
        }
        row.addView(left, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(right);
        container.addView(row);
        return state;
    }

    private void requestTile() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            StatusBarManager statusBar = getSystemService(StatusBarManager.class);
            if (statusBar != null) {
                try {
                    statusBar.requestAddTileService(
                            new ComponentName(this, SettingsTileService.class),
                            getString(R.string.tile_label),
                            Icon.createWithResource(this, R.drawable.ic_qs_dev),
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

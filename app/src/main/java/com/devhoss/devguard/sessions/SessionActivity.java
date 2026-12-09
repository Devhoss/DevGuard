package com.devhoss.devguard.sessions;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.R;
import com.devhoss.devguard.RefreshCenter;
import com.devhoss.devguard.ThemeHelper;
import com.devhoss.devguard.Ui;
import com.devhoss.devguard.environment.AndroidSettingGateway;
import com.devhoss.devguard.profiles.ProfileUi;
import com.devhoss.devguard.settings.SettingValue;
import com.devhoss.devguard.ui.DgOverlay;
import com.devhoss.devguard.ui.DgProgressView;
import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.DgTypeface;
import com.devhoss.devguard.ui.DgUi;
import com.devhoss.devguard.ui.DialView;
import com.devhoss.devguard.ui.RockerSwitchView;

import java.util.Collections;
import java.util.List;

/**
 * Timed-session screen: shows the single blocking session exactly as persisted and
 * offers only the actions its status allows. All controller/database work runs on
 * {@link SessionUi}'s background executor; the controller remains authoritative for
 * lifecycle, recovery, and conflict handling. On resume the session is reconciled
 * first (a crashed restore resumes; an overdue active session restores), and the
 * screen then always re-reads persisted state — never cached view state.
 */
public class SessionActivity extends Activity {

    private View emptyCard;
    private TextView emptyTitleView;
    private TextView emptyBodyView;
    private View sessionCard;
    private TextView profileNameView;
    private TextView statusTitleView;
    private TextView remainingView;
    private TextView endsAtView;
    private TextView modeView;
    private TextView detailView;
    private View conflictsCard;
    private LinearLayout conflictsContainer;
    private TextView extendButton;
    private TextView endButton;
    private TextView retryButton;
    private TextView discardButton;
    private DialView sessionDial;
    private DgProgressView progressView;
    private RockerSwitchView swDev;
    private RockerSwitchView swUsb;
    private RockerSwitchView swWifi;
    private TextView timerValueView;
    private TextView timerHintView;
    private TextView footerNoteView;
    private ImageButton btnTheme;

    private Session cachedSession;
    private String cachedBlockingId;
    private boolean resumed;
    private boolean operationRunning;
    private String completionStatusName;
    private String completionProfileName;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int tickCount;
    private long anchorRemainingMs;
    private long anchorElapsedRealtime;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!resumed) {
                return;
            }
            // Per-second tick decrements the countdown from the last controller-computed
            // anchor (no DB/controller work on the UI thread); full reloads (which
            // rebuild conflict rows) run every 15 ticks so the screen stays interactive
            // and accessibility idle can settle.
            tickCount++;
            if (cachedSession != null
                    && (cachedSession.status == SessionStatus.ACTIVE
                            || cachedSession.status == SessionStatus.ACTIVE_PARTIAL)
                    && remainingView.getVisibility() == View.VISIBLE) {
                long remaining = anchorRemainingMs
                        - (SystemClock.elapsedRealtime() - anchorElapsedRealtime);
                if (SessionUi.displayState(cachedSession.status, remaining)
                        == SessionUi.DisplayState.EXPIRED_PENDING) {
                    // The clock reached zero, but restoration has not been verified:
                    // never keep presenting this as a running countdown.
                    showExpiredPending();
                } else {
                    updateCountdown(remaining);
                }
            }
            if (tickCount % 15 == 0) {
                refresh(false);
            }
            handler.postDelayed(this, 1000L);
        }
    };

    private void updateCountdown(long remainingMs) {
        String formatted = SessionUi.formatRemaining(remainingMs);
        remainingView.setText(formatted);
        remainingView.setContentDescription(getString(R.string.session_remaining, formatted));
        if (cachedSession != null && cachedSession.durationMs > 0) {
            progressView.setVisibility(View.VISIBLE);
            progressView.setProgress(remainingMs / (float) cachedSession.durationMs);
        }
        sessionDial.setPointerAngle(DialView.angleForRemaining(remainingMs / 60000f));
        sessionDial.setContentDescription(getString(
                R.string.dg_session_dial_remaining, formatted));
    }

    private static final class ScreenData {
        Session session;
        String blockingId;
        boolean failed;
        boolean malformedJournal;
        boolean unauditedDiscard;
        long remainingMsValue;
        List<SessionController.RecoveryEntry> conflicts = Collections.emptyList();
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(R.style.AppTheme);
        setContentView(R.layout.activity_session);
        DgTheme.applyToWindow(this);

        completionStatusName = getIntent().getStringExtra(
                SessionNotifications.EXTRA_STATUS_NAME);
        completionProfileName = getIntent().getStringExtra(
                SessionNotifications.EXTRA_PROFILE_NAME);
        emptyCard = findViewById(R.id.session_empty_card);
        emptyTitleView = findViewById(R.id.session_empty_title);
        emptyBodyView = findViewById(R.id.session_empty_body);
        sessionCard = findViewById(R.id.session_card);
        profileNameView = findViewById(R.id.session_profile_name);
        statusTitleView = findViewById(R.id.session_status_title);
        remainingView = findViewById(R.id.session_remaining);
        endsAtView = findViewById(R.id.session_ends_at);
        modeView = findViewById(R.id.session_mode);
        detailView = findViewById(R.id.session_detail);
        conflictsCard = findViewById(R.id.session_conflicts_card);
        conflictsContainer = findViewById(R.id.session_conflicts_container);
        extendButton = findViewById(R.id.btn_extend);
        endButton = findViewById(R.id.btn_end);
        retryButton = findViewById(R.id.btn_retry);
        discardButton = findViewById(R.id.btn_discard);
        sessionDial = findViewById(R.id.session_dial);
        progressView = findViewById(R.id.session_progress);
        swDev = findViewById(R.id.sw_dev);
        swUsb = findViewById(R.id.sw_usb);
        swWifi = findViewById(R.id.sw_wifi);
        timerValueView = findViewById(R.id.session_timer_value);
        timerHintView = findViewById(R.id.session_timer_hint);
        footerNoteView = findViewById(R.id.session_footer);
        btnTheme = findViewById(R.id.btn_theme);

        DgUi.root(findViewById(R.id.session_root));
        DgUi.lcd(findViewById(R.id.session_lcd_screen));
        DgUi.panel(findViewById(R.id.session_switch_panel), true);
        DgUi.panel(findViewById(R.id.session_timer_panel), true);
        DgUi.panel(conflictsCard);
        DgUi.panel(emptyCard);
        DgUi.iconButton(findViewById(R.id.btn_back));
        DgUi.iconButton(btnTheme);
        DgUi.hardButton(endButton, true);
        DgUi.softButton(extendButton);
        DgUi.hardButton(retryButton, true);
        DgUi.softButton(discardButton);

        DgTheme.Tokens t = DgTheme.get(this);
        ((ImageButton) findViewById(R.id.btn_back)).setImageTintList(
                android.content.res.ColorStateList.valueOf(t.ink));
        btnTheme.setImageTintList(android.content.res.ColorStateList.valueOf(t.ink));
        profileNameView.setTextColor(t.lcdInk);
        statusTitleView.setTextColor(t.lcdInk);
        remainingView.setTextColor(t.lcdInk);
        timerValueView.setTextColor(t.ink);
        timerHintView.setTextColor(t.muted);
        modeView.setTextColor(t.muted);
        detailView.setTextColor(t.muted);
        endsAtView.setTextColor(t.muted);
        footerNoteView.setTextColor(t.muted);
        emptyTitleView.setTextColor(t.ink);
        emptyBodyView.setTextColor(t.muted);
        ((TextView) findViewById(R.id.session_conflicts_section)).setTextColor(t.ink);
        ((TextView) findViewById(R.id.session_conflict_explain)).setTextColor(t.muted);

        swDev.setLabel(getString(R.string.dg_rocker_dev));
        swUsb.setLabel(getString(R.string.dg_rocker_usb));
        swWifi.setLabel(getString(R.string.dg_rocker_wireless));
        configureReadOnlyRocker(swDev, R.string.dev_options_title);
        configureReadOnlyRocker(swUsb, R.string.usb_title);
        configureReadOnlyRocker(swWifi, R.string.wifi_title);
        refreshRockers();

        sessionDial.setEnabled(false);
        progressView.applyTheme();

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        btnTheme.setOnClickListener(v -> {
            int target = DgTheme.isDark(this) ? DgTheme.LIGHT : DgTheme.DARK;
            DgTheme.setMode(this, target);
            recreate();
        });
        extendButton.setOnClickListener(v -> extendSession());
        endButton.setOnClickListener(v -> confirmEndNow());
        retryButton.setOnClickListener(v -> retryRestore());
        discardButton.setOnClickListener(v -> confirmDiscard());
    }

    private void configureReadOnlyRocker(RockerSwitchView rocker, int titleRes) {
        rocker.setContentDescription(getString(R.string.dg_read_only_desc, getString(titleRes)));
        rocker.setEnabled(false);
        rocker.setAlpha(1f);
    }

    private void refreshRockers() {
        boolean dev = DevSettings.isDevOptionsEnabled(this);
        boolean usb = DevSettings.isUsbEnabled(this);
        boolean wifiSupported = DevSettings.supportsWireless();
        boolean wifi = wifiSupported && DevSettings.isWirelessEnabled(this);
        swDev.setChecked(dev, false);
        swUsb.setChecked(usb, false);
        swWifi.setChecked(wifi, false);
        if (!wifiSupported) {
            swWifi.setContentDescription(getString(
                    R.string.dg_read_only_desc, getString(R.string.wifi_requires_android11)));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ThemeHelper.applySystemBarIcons(this);
        resumed = true;
        refresh(true);
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, 1000L);
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(ticker);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        super.onDestroy();
    }

    /** Reloads persisted state off the main thread; optionally reconciles first. */
    private void refresh(boolean reconcileFirst) {
        if (operationRunning) {
            return;
        }
        boolean queued = SessionUi.submit(() -> {
            ScreenData data;
            try {
                if (reconcileFirst) {
                    SessionController reconciler = SessionRuntime.controller(this);
                    try {
                        reconciler.reconcileOnLaunch();
                    } finally {
                        reconciler.close();
                    }
                }
                data = loadData();
            } catch (RuntimeException e) {
                data = new ScreenData();
                data.failed = true;
            }
            final ScreenData result = data;
            runOnUiThread(() -> applyData(result));
        });
        if (!queued) {
            runOnUiThread(() -> applyData(failedData()));
        }
    }

    private static ScreenData failedData() {
        ScreenData data = new ScreenData();
        data.failed = true;
        return data;
    }

    private ScreenData loadData() {
        ScreenData data = new ScreenData();
        // Operation-scoped controller: opened and closed inside this background task,
        // never shared with the UI lifecycle or other in-flight operations.
        SessionController controller = SessionRuntime.controller(this);
        try {
            data.blockingId = controller.blockingSessionId();
            if (data.blockingId == null) {
                return data;
            }
            data.session = controller.sessionOf(data.blockingId);
            if (data.session != null) {
                data.remainingMsValue = controller.remainingMs(data.session);
                data.malformedJournal = controller.hasMalformedJournal(data.blockingId);
                data.unauditedDiscard = data.session.status == SessionStatus.DISCARDED
                        && !controller.latestDiscardAccepted(data.blockingId);
                if (data.session.status == SessionStatus.COMPLETED_WITH_CONFLICTS
                        || data.session.status == SessionStatus.FAILED_INTERRUPTED) {
                    data.conflicts = controller.recoveryEntries(data.blockingId);
                }
            }
            return data;
        } finally {
            controller.close();
        }
    }

    private void applyData(ScreenData data) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        cachedSession = data.session;
        cachedBlockingId = data.blockingId;
        operationRunning = false;
        refreshRockers();

        if (data.failed) {
            emptyCard.setVisibility(View.GONE);
            sessionCard.setVisibility(View.VISIBLE);
            setInstrument("", getString(R.string.session_status_conflicts),
                    R.string.dg_session_timer_blocked,
                    R.string.dg_session_timer_blocked,
                    R.string.dg_session_hint_blocked);
            endsAtView.setVisibility(View.GONE);
            modeView.setVisibility(View.GONE);
            detailView.setText(R.string.session_op_failed);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, false);
            setDialInactive();
            setFooterText(R.string.dg_session_footer_review);
            return;
        }

        if (data.blockingId == null) {
            emptyCard.setVisibility(View.VISIBLE);
            if (completionStatusName != null) {
                int[] texts = completionTexts(completionStatusName);
                emptyTitleView.setText(texts[0]);
                emptyBodyView.setText(getString(texts[1],
                        completionProfileName == null ? "" : completionProfileName));
            } else {
                emptyTitleView.setText(R.string.session_none_title);
                emptyBodyView.setText(R.string.session_none_body);
            }
            sessionCard.setVisibility(View.GONE);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, false);
            return;
        }
        emptyCard.setVisibility(View.GONE);
        sessionCard.setVisibility(View.VISIBLE);

        if (data.session == null) {
            // Blocking but undecodable row: fail closed, offer only discard.
            setInstrument(getString(R.string.session_status_conflicts),
                    getString(R.string.session_status_conflicts),
                    R.string.dg_session_timer_blocked,
                    R.string.dg_session_timer_blocked,
                    R.string.dg_session_hint_blocked);
            endsAtView.setVisibility(View.GONE);
            modeView.setVisibility(View.GONE);
            detailView.setText(R.string.session_malformed_detail);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, true);
            setDialInactive();
            setFooterText(R.string.dg_session_footer_review);
            return;
        }

        Session session = data.session;

        boolean damagedJournal = data.malformedJournal
                && (session.status == SessionStatus.COMPLETED
                        || session.status == SessionStatus.FAILED);
        if (damagedJournal) {
            // Terminal session blocked only by unreadable journal data: no meaningful
            // retry or per-entry resolution exists — confirmed discard is the only way out.
            setInstrument(session.profileName,
                    getString(R.string.session_malformed_journal_title),
                    R.string.dg_session_timer_damaged,
                    R.string.dg_session_timer_damaged,
                    R.string.dg_session_hint_blocked);
            setEndsAt(session);
            modeView.setVisibility(View.GONE);
            detailView.setText(R.string.session_malformed_journal_detail);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, true);
            setDialInactive();
            setFooterText(R.string.dg_session_footer_review);
            return;
        }

        if (data.unauditedDiscard) {
            // Decodable DISCARDED row without an accepted discard audit event: the
            // store deliberately keeps it blocking. The only way out is confirming
            // Discard again, which appends the accepted event through the controller.
            setInstrument(session.profileName,
                    getString(R.string.session_discard_incomplete_title),
                    R.string.dg_session_timer_damaged,
                    R.string.dg_session_timer_damaged,
                    R.string.dg_session_hint_blocked);
            setEndsAt(session);
            modeView.setVisibility(View.GONE);
            detailView.setText(R.string.session_discard_incomplete_detail);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, true);
            setDialInactive();
            setFooterText(R.string.dg_session_footer_review);
            return;
        }

        boolean activeLike = session.status == SessionStatus.ACTIVE
                || session.status == SessionStatus.ACTIVE_PARTIAL;
        boolean countdown = activeLike || session.status == SessionStatus.PREPARING
                || session.status == SessionStatus.APPLYING
                || session.status == SessionStatus.RESTORING;
        boolean conflictStatus = session.status == SessionStatus.COMPLETED_WITH_CONFLICTS
                || session.status == SessionStatus.FAILED_INTERRUPTED;

        if (countdown) {
            setCountdownInstrument(session, data.remainingMsValue);
        } else if (session.status == SessionStatus.RESTORE_FAILED) {
            setInstrument(session.profileName, getString(statusTitle(session.status)),
                    R.string.dg_session_timer_retry,
                    R.string.dg_session_timer_retry,
                    R.string.dg_session_hint_retry);
            setDialInactive();
        } else if (conflictStatus) {
            setInstrument(session.profileName, getString(statusTitle(session.status)),
                    R.string.dg_session_timer_review,
                    R.string.dg_session_timer_review,
                    R.string.dg_session_hint_review);
            setDialInactive();
        } else {
            setInstrument(session.profileName, getString(statusTitle(session.status)),
                    R.string.dg_session_timer_blocked,
                    R.string.dg_session_timer_blocked,
                    R.string.dg_session_hint_blocked);
            setDialInactive();
        }

        setEndsAt(session);
        modeView.setVisibility(View.VISIBLE);
        modeView.setText(modeText(session));

        boolean expiredPending = SessionUi.displayState(session.status, data.remainingMsValue)
                == SessionUi.DisplayState.EXPIRED_PENDING;
        if (!expiredPending) {
            detailView.setText(detailText(session, conflictStatus && data.conflicts.isEmpty()));
            detailView.setVisibility(
                    session.status == SessionStatus.ACTIVE ? View.GONE : View.VISIBLE);
        }
        if (data.malformedJournal) {
            // recoveryEntries() cannot see malformed rows, so any listed conflicts
            // may be incomplete. Say so explicitly rather than implying the visible
            // list is whole; whole-session discard remains available below.
            detailView.append("\n" + getString(R.string.session_malformed_journal_detail));
        }
        conflictsCard.setVisibility(conflictStatus ? View.VISIBLE : View.GONE);
        if (conflictStatus) {
            buildConflictRows(data);
        }

        if (session.status == SessionStatus.RESTORING) {
            setFooterText(R.string.dg_session_footer_restoring);
        } else if (conflictStatus || session.status == SessionStatus.RESTORE_FAILED) {
            setFooterText(R.string.dg_session_footer_review);
        } else {
            setFooterText(R.string.dg_session_footer_restores);
        }

        // RESTORING exposes no actions: a receiver may already be restoring on its
        // own executor, and a competing restore/discard would race its transition.
        setActionsVisible(
                activeLike && !expiredPending,
                activeLike,
                session.status == SessionStatus.RESTORE_FAILED,
                session.status == SessionStatus.RESTORE_FAILED
                        || conflictStatus);
    }

    private void setInstrument(
            CharSequence profile, CharSequence status, int bigRes, int timerRes, int hintRes) {
        profileNameView.setText(profile);
        statusTitleView.setText(status);
        remainingView.setText(bigRes);
        remainingView.setVisibility(bigRes == 0 ? View.GONE : View.VISIBLE);
        timerValueView.setText(timerRes);
        timerHintView.setText(hintRes);
    }

    private void setCountdownInstrument(Session session, long remainingMs) {
        profileNameView.setText(session.profileName);
        anchorRemainingMs = remainingMs;
        anchorElapsedRealtime = SystemClock.elapsedRealtime();
        sessionDial.setEnabled(false);
        sessionDial.setAlpha(1f);
        sessionDial.setDetent(indexForRemaining(remainingMs / 60000f), false);
        if (SessionUi.displayState(session.status, remainingMs)
                == SessionUi.DisplayState.EXPIRED_PENDING) {
            showExpiredPending();
            return;
        }
        statusTitleView.setText(statusTitle(session.status));
        updateCountdown(remainingMs);

        if (session.status == SessionStatus.ACTIVE_PARTIAL) {
            timerValueView.setText(R.string.dg_session_timer_partial);
            timerHintView.setText(R.string.dg_session_hint_partial);
        } else if (session.status == SessionStatus.RESTORING) {
            timerValueView.setText(R.string.dg_session_timer_restoring);
            timerHintView.setText(R.string.dg_session_hint_restoring);
        } else if (session.status == SessionStatus.PREPARING
                || session.status == SessionStatus.APPLYING) {
            timerValueView.setText(R.string.dg_session_timer_restoring);
            timerHintView.setText(R.string.dg_session_hint_starting);
        } else {
            timerValueView.setText(R.string.dg_session_timer_run);
            timerHintView.setText(R.string.dg_session_hint_run);
        }
    }

    /**
     * Truthful state after the deadline passed but restoration has not been verified:
     * the temporary configuration may still be applied. The countdown stays at zero
     * with explicit pending wording; completion is only shown once the store reaches a
     * terminal verified state.
     */
    private void showExpiredPending() {
        String zero = SessionUi.formatRemaining(0L);
        statusTitleView.setText(R.string.session_status_expired);
        remainingView.setText(zero);
        remainingView.setContentDescription(getString(R.string.session_remaining, zero));
        remainingView.setVisibility(View.VISIBLE);
        timerValueView.setText(R.string.dg_session_timer_pending);
        timerHintView.setText(R.string.dg_session_hint_pending);
        detailView.setText(R.string.session_expired_detail);
        detailView.setVisibility(View.VISIBLE);
        progressView.setVisibility(View.VISIBLE);
        progressView.setProgress(0f);
        sessionDial.setPointerAngle(DialView.angleForRemaining(0f));
        sessionDial.setContentDescription(getString(R.string.session_expired_detail));
        // Extending an expired session would move a deadline that is already being
        // restored; the explicit End/restore action stays available.
        setActionsVisible(false, true, false, false);
    }

    private int indexForRemaining(float minutes) {
        int index = 0;
        for (int i = 1; i < DialView.MINUTES.length; i++) {
            if (minutes <= DialView.MINUTES[i]) {
                return i;
            }
            index = i;
        }
        return index;
    }

    private void setDialInactive() {
        sessionDial.setEnabled(false);
        sessionDial.setAlpha(0.55f);
        sessionDial.setDetent(0, false);
        sessionDial.setContentDescription(getString(R.string.dg_session_dial_inactive));
        progressView.setVisibility(View.GONE);
    }

    private void setEndsAt(Session session) {
        if (session == null) {
            endsAtView.setVisibility(View.GONE);
        } else {
            endsAtView.setVisibility(View.VISIBLE);
            endsAtView.setText(getString(R.string.session_ends_at,
                    Ui.timestamp(this, session.endsAtWallMs)));
        }
    }

    private void setFooterText(int res) {
        footerNoteView.setText(res);
    }

    private void setActionsVisible(boolean extend, boolean end, boolean retry, boolean discard) {
        extendButton.setVisibility(extend ? View.VISIBLE : View.GONE);
        endButton.setVisibility(end ? View.VISIBLE : View.GONE);
        retryButton.setVisibility(retry ? View.VISIBLE : View.GONE);
        discardButton.setVisibility(discard ? View.VISIBLE : View.GONE);
    }

    private void setActionsEnabled(boolean enabled) {
        TextView[] buttons = {extendButton, endButton, retryButton, discardButton};
        for (TextView button : buttons) {
            button.setEnabled(enabled);
            button.setAlpha(enabled ? 1f : 0.55f);
        }
    }

    private int statusTitle(SessionStatus status) {
        switch (status) {
            case ACTIVE:
                return R.string.session_status_active;
            case ACTIVE_PARTIAL:
                return R.string.session_status_active_partial;
            case PREPARING:
                return R.string.session_status_preparing;
            case APPLYING:
                return R.string.session_status_applying;
            case RESTORING:
                return R.string.session_status_restoring;
            case RESTORE_FAILED:
                return R.string.session_status_restore_failed;
            case COMPLETED_WITH_CONFLICTS:
                return R.string.session_status_conflicts;
            case FAILED_INTERRUPTED:
                return R.string.session_status_interrupted;
            default:
                return R.string.session_status_conflicts;
        }
    }

    private int modeText(Session session) {
        switch (SessionUi.modeDisplay(
                session.schedulingMode, SessionUi.canScheduleExactAlarms(this))) {
            case EXACT:
                return R.string.session_mode_exact;
            case EXACT_UNAVAILABLE:
                return R.string.session_mode_exact_revoked;
            case FALLBACK:
                return R.string.session_mode_exact_fallback;
            case INEXACT:
            default:
                return R.string.session_mode_inexact;
        }
    }

    private static int[] completionTexts(String statusName) {
        switch (statusName) {
            case "COMPLETED_WITH_CONFLICTS":
                return new int[]{R.string.session_notif_conflicts_title,
                        R.string.session_notif_conflicts_body};
            case "RESTORE_FAILED":
                return new int[]{R.string.session_notif_failed_title,
                        R.string.session_notif_failed_body};
            case "FAILED_INTERRUPTED":
                return new int[]{R.string.session_notif_interrupted_title,
                        R.string.session_notif_interrupted_body};
            case "COMPLETED":
            default:
                return new int[]{R.string.session_notif_completed_title,
                        R.string.session_notif_completed_body};
        }
    }

    private int detailText(Session session, boolean conflictsUnlisted) {
        switch (session.status) {
            case ACTIVE:
                return R.string.session_detail_active;
            case ACTIVE_PARTIAL:
                return R.string.session_detail_partial;
            case RESTORING:
                return R.string.session_detail_restoring;
            case RESTORE_FAILED:
                return R.string.session_detail_restore_failed;
            case COMPLETED_WITH_CONFLICTS:
                return conflictsUnlisted
                        ? R.string.session_detail_no_conflicts_listed
                        : R.string.session_detail_conflicts;
            case FAILED_INTERRUPTED:
                return conflictsUnlisted
                        ? R.string.session_detail_no_conflicts_listed
                        : R.string.session_detail_interrupted;
            default:
                return R.string.session_detail_active;
        }
    }

    private void buildConflictRows(ScreenData data) {
        conflictsContainer.removeAllViews();
        DgTheme.Tokens t = DgTheme.get(this);
        for (SessionController.RecoveryEntry entry : data.conflicts) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 12));

            TextView title = new TextView(this);
            title.setText(ProfileUi.label(this, entry.settingId));
            title.setTextColor(t.ink);
            title.setTextSize(11);
            title.setTypeface(DgTypeface.monoBold(this));
            row.addView(title);

            TextView detail = new TextView(this);
            detail.setText(getString(R.string.session_conflict_detail,
                    ProfileUi.formatValue(this, entry.intended),
                    ProfileUi.formatValue(this, entry.observed)));
            detail.setTextColor(t.muted);
            detail.setTextSize(11);
            detail.setTypeface(DgTypeface.mono(this));
            row.addView(detail);

            LinearLayout buttons = new LinearLayout(this);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            buttons.setPadding(0, Ui.dp(this, 8), 0, 0);

            TextView accept = conflictButton(
                    R.string.session_conflict_accept, entry, true);
            LinearLayout.LayoutParams acceptParams = new LinearLayout.LayoutParams(
                    0, Ui.dp(this, 48), 1f);
            acceptParams.setMarginEnd(Ui.dp(this, 6));
            accept.setVisibility(entry.acceptAllowed ? View.VISIBLE : View.GONE);
            buttons.addView(accept, acceptParams);

            TextView restore = conflictButton(
                    R.string.session_conflict_restore_original, entry, false);
            restore.setVisibility(entry.restoreAllowed ? View.VISIBLE : View.GONE);
            buttons.addView(restore, new LinearLayout.LayoutParams(
                    0, Ui.dp(this, 48), 1f));
            row.addView(buttons);
            conflictsContainer.addView(row);
        }
    }

    private TextView conflictButton(int textRes, SessionController.RecoveryEntry entry, boolean accept) {
        TextView button = new TextView(this);
        button.setText(textRes);
        button.setGravity(android.view.Gravity.CENTER);
        button.setClickable(true);
        button.setFocusable(true);
        button.setTextAppearance(R.style.DgText_HardButton_Small);
        if (accept) {
            DgUi.hardButton(button, true);
        } else {
            DgUi.softButton(button);
        }
        button.setTag(entry);
        button.setOnClickListener(v -> {
            SessionController.RecoveryEntry resolved =
                    (SessionController.RecoveryEntry) v.getTag();
            if (accept) {
                resolveConflict(resolved, true);
            } else {
                confirmRestoreOriginal(resolved);
            }
        });
        return button;
    }

    // ------------------------------------------------------------ operations

    private void extendSession() {
        String sessionId = cachedBlockingId;
        if (sessionId == null || operationRunning) {
            return;
        }
        operationRunning = true;
        setActionsEnabled(false);
        boolean queued = SessionUi.submit(() -> {
            SessionController.ExtendOutcome result = null;
            RuntimeException error = null;
            SessionController opController = SessionRuntime.controller(this);
            try {
                result = opController.extendSession(sessionId, 15L * 60_000L);
            } catch (RuntimeException e) {
                error = e;
            } finally {
                opController.close();
            }
            final SessionController.ExtendOutcome outcome = result;
            final RuntimeException failure = error;
            runOnUiThread(() -> {
                operationRunning = false;
                setActionsEnabled(true);
                if (failure != null || outcome == null) {
                    Ui.toast(this, getString(R.string.session_op_failed));
                } else if (!outcome.extended) {
                    Ui.toast(this, getString(R.string.session_extend_failed));
                } else if (!outcome.schedulingConfirmed) {
                    Ui.toast(this, getString(R.string.session_extend_unconfirmed));
                } else {
                    Ui.toast(this, getString(R.string.session_extended_toast));
                }
                refresh(false);
            });
        });
        if (!queued) {
            operationRunning = false;
            setActionsEnabled(true);
            Ui.toast(this, getString(R.string.session_op_failed));
        }
    }

    private void confirmEndNow() {
        if (operationRunning) {
            return;
        }
        View content = getLayoutInflater().inflate(
                R.layout.dialog_session_end, new FrameLayout(this), false);
        Dialog dialog = DgOverlay.show(this, content);
        DgUi.panel(content);
        DgTheme.Tokens t = DgTheme.get(this);

        ((TextView) content.findViewById(R.id.end_title)).setTextColor(t.ink);
        ((TextView) content.findViewById(R.id.end_body)).setTextColor(t.muted);
        LinearLayout lcd = content.findViewById(R.id.end_lcd);
        DgUi.lcd(lcd);
        for (int i = 0; i < lcd.getChildCount(); i++) {
            ((TextView) lcd.getChildAt(i)).setTextColor(t.lcdInk);
        }
        TextView confirm = content.findViewById(R.id.end_confirm);
        TextView cancel = content.findViewById(R.id.end_cancel);
        DgUi.hardButton(confirm, false);
        DgUi.softButton(cancel);
        DgUi.led(content.findViewById(R.id.end_led), DgTheme.DANGER);

        cancel.setOnClickListener(v -> dialog.dismiss());
        confirm.setOnClickListener(v -> {
            if (!dialog.isShowing()) {
                return;
            }
            dialog.dismiss();
            retryRestore();
        });
    }

    private void retryRestore() {
        String sessionId = cachedBlockingId;
        if (sessionId == null || operationRunning) {
            return;
        }
        operationRunning = true;
        setActionsEnabled(false);
        boolean queued = SessionUi.submit(() -> {
            Session settled = null;
            RuntimeException error = null;
            SessionController opController = SessionRuntime.controller(this);
            try {
                opController.restoreSession(sessionId);
                settled = opController.sessionOf(sessionId);
            } catch (RuntimeException e) {
                error = e;
            } finally {
                opController.close();
            }
            final Session result = settled;
            final RuntimeException failure = error;
            runOnUiThread(() -> {
                operationRunning = false;
                setActionsEnabled(true);
                RefreshCenter.refreshAll(this);
                if (failure != null) {
                    Ui.toast(this, getString(R.string.session_op_failed));
                } else if (result != null) {
                    SessionNotifications.maybeNotify(this, result);
                    if (result.status == SessionStatus.COMPLETED) {
                        Ui.toast(this, getString(R.string.session_restored_toast));
                    }
                }
                refresh(false);
            });
        });
        if (!queued) {
            operationRunning = false;
            setActionsEnabled(true);
            Ui.toast(this, getString(R.string.session_op_failed));
        }
    }

    private void confirmRestoreOriginal(SessionController.RecoveryEntry entry) {
        if (operationRunning) {
            return;
        }
        boolean queued = SessionUi.submit(() -> {
            SettingValue liveNow = new AndroidSettingGateway(getApplicationContext())
                    .read(entry.settingId);
            runOnUiThread(() -> showRestoreConfirm(entry, liveNow));
        });
        if (!queued) {
            Ui.toast(this, getString(R.string.session_op_failed));
        }
    }

    private void showRestoreConfirm(SessionController.RecoveryEntry entry, SettingValue liveNow) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.session_restore_confirm_title)
                .setMessage(getString(R.string.session_restore_confirm_body,
                        ProfileUi.label(this, entry.settingId),
                        ProfileUi.formatValue(this, liveNow),
                        ProfileUi.formatValue(this, entry.original)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.session_conflict_restore_original,
                        (dialog, which) -> resolveConflict(entry, false))
                .show();
    }

    private void resolveConflict(SessionController.RecoveryEntry entry, boolean accept) {
        if (operationRunning) {
            return;
        }
        operationRunning = true;
        setActionsEnabled(false);
        boolean queued = SessionUi.submit(() -> {
            boolean completed = false;
            SessionController.AcceptResult acceptResult = null;
            RuntimeException error = null;
            SessionController opController = SessionRuntime.controller(this);
            try {
                if (accept) {
                    acceptResult = opController.acceptCurrentTyped(
                            entry.sessionId, entry.operation, entry.operationId, entry.settingId);
                    completed = acceptResult == SessionController.AcceptResult.SESSION_COMPLETED;
                } else {
                    completed = opController.overwriteWithOriginal(
                            entry.sessionId, entry.operation, entry.operationId, entry.settingId);
                }
            } catch (RuntimeException e) {
                error = e;
            } finally {
                opController.close();
            }
            final RuntimeException failure = error;
            final boolean actionCompleted = completed;
            final SessionController.AcceptResult typedResult = acceptResult;
            runOnUiThread(() -> {
                operationRunning = false;
                setActionsEnabled(true);
                RefreshCenter.refreshAll(this);
                if (failure != null) {
                    Ui.toast(this, getString(R.string.session_op_failed));
                } else if (accept
                        && typedResult == SessionController.AcceptResult.REJECTED_UNREADABLE) {
                    Ui.toast(this, getString(R.string.session_accept_unreadable));
                } else if (!accept && !actionCompleted) {
                    // acceptCurrent()==false only means other conflicts remain; a false
                    // overwrite means this entry was NOT resolved and must say so.
                    Ui.toast(this, getString(R.string.session_restore_failed));
                }
                refresh(false);
            });
        });
        if (!queued) {
            operationRunning = false;
            setActionsEnabled(true);
            Ui.toast(this, getString(R.string.session_op_failed));
        }
    }

    private void confirmDiscard() {
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.session_discard_confirm_title)
                .setMessage(R.string.session_discard_confirm_body)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.session_discard_action, (dialog, which) -> discardRecovery())
                .show();
    }

    private void discardRecovery() {
        String sessionId = cachedBlockingId;
        if (sessionId == null || operationRunning) {
            return;
        }
        operationRunning = true;
        setActionsEnabled(false);
        boolean queued = SessionUi.submit(() -> {
            RuntimeException error = null;
            SessionController opController = SessionRuntime.controller(this);
            try {
                opController.discardRecovery(sessionId);
            } catch (RuntimeException e) {
                error = e;
            } finally {
                opController.close();
            }
            final RuntimeException failure = error;
            runOnUiThread(() -> {
                operationRunning = false;
                setActionsEnabled(true);
                RefreshCenter.refreshAll(this);
                if (failure != null) {
                    Ui.toast(this, getString(R.string.session_op_failed));
                }
                refresh(false);
            });
        });
        if (!queued) {
            operationRunning = false;
            setActionsEnabled(true);
            Ui.toast(this, getString(R.string.session_op_failed));
        }
    }
}

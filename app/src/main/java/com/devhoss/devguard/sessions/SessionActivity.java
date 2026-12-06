package com.devhoss.devguard.sessions;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.devhoss.devguard.R;
import com.devhoss.devguard.RefreshCenter;
import com.devhoss.devguard.ThemeHelper;
import com.devhoss.devguard.Ui;
import com.devhoss.devguard.environment.AndroidSettingGateway;
import com.devhoss.devguard.environment.EnvironmentController;
import com.devhoss.devguard.profiles.ProfileUi;
import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Timed-session screen: shows the single blocking session exactly as persisted and
 * offers only the actions its status allows. All controller/database work runs on
 * {@link SessionUi}'s background executor; the controller remains authoritative for
 * lifecycle, recovery, and conflict handling. On resume the session is reconciled
 * first (a crashed restore resumes; an overdue active session restores), and the
 * screen then always re-reads persisted state — never cached view state.
 */
public class SessionActivity extends Activity {

    private SessionStore store;
    private View emptyCard;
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

    private Session cachedSession;
    private String cachedBlockingId;
    private boolean resumed;
    private boolean operationRunning;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int tickCount;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!resumed) {
                return;
            }
            // Per-second tick updates only the countdown text from cached state;
            // full reloads (which rebuild conflict rows) run every 15 ticks so the
            // screen stays interactive and accessibility idle can settle.
            tickCount++;
            if (cachedSession != null
                    && (cachedSession.status == SessionStatus.ACTIVE
                            || cachedSession.status == SessionStatus.ACTIVE_PARTIAL)
                    && remainingView.getVisibility() == View.VISIBLE) {
                remainingView.setText(getString(R.string.session_remaining,
                        SessionUi.formatRemaining(remainingNow(cachedSession))));
            }
            if (tickCount % 15 == 0) {
                refresh(false);
            }
            handler.postDelayed(this, 1000L);
        }
    };

    private static final class ScreenData {
        Session session;
        String blockingId;
        List<SessionUi.ConflictEntry> conflicts = Collections.emptyList();
        Map<SettingId, SettingValue> live = Collections.emptyMap();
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
        ThemeHelper.applySystemBarIcons(this);

        store = new SessionStore(this);
        emptyCard = findViewById(R.id.session_empty_card);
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

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        extendButton.setOnClickListener(v -> extendSession());
        endButton.setOnClickListener(v -> confirmEndNow());
        retryButton.setOnClickListener(v -> retryRestore());
        discardButton.setOnClickListener(v -> confirmDiscard());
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
        if (store != null) {
            store.close();
        }
        super.onDestroy();
    }

    /** Reloads persisted state off the main thread; optionally reconciles first. */
    private void refresh(boolean reconcileFirst) {
        if (operationRunning) {
            return;
        }
        SessionUi.executor().execute(() -> {
            if (reconcileFirst) {
                SessionController controller = SessionRuntime.controller(this);
                try {
                    controller.reconcileOnLaunch();
                } finally {
                    controller.close();
                }
            }
            ScreenData data = loadData();
            runOnUiThread(() -> applyData(data));
        });
    }

    private ScreenData loadData() {
        ScreenData data = new ScreenData();
        data.blockingId = store.findBlockingSessionId();
        if (data.blockingId == null) {
            return data;
        }
        data.session = store.getSession(data.blockingId);
        if (data.session != null
                && (data.session.status == SessionStatus.COMPLETED_WITH_CONFLICTS
                        || data.session.status == SessionStatus.FAILED_INTERRUPTED)) {
            data.conflicts = SessionUi.conflictEntries(store, data.session);
            data.live = EnvironmentController.readCurrent(
                    new AndroidSettingGateway(getApplicationContext())).values();
        }
        return data;
    }

    private void applyData(ScreenData data) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        cachedSession = data.session;
        cachedBlockingId = data.blockingId;
        operationRunning = false;

        if (data.blockingId == null) {
            emptyCard.setVisibility(View.VISIBLE);
            sessionCard.setVisibility(View.GONE);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, false);
            return;
        }
        emptyCard.setVisibility(View.GONE);
        sessionCard.setVisibility(View.VISIBLE);

        if (data.session == null) {
            // Blocking but undecodable row: fail closed, offer only discard.
            profileNameView.setText(R.string.session_status_conflicts);
            statusTitleView.setText(R.string.session_status_conflicts);
            remainingView.setVisibility(View.GONE);
            endsAtView.setVisibility(View.GONE);
            modeView.setVisibility(View.GONE);
            detailView.setText(R.string.session_malformed_detail);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, true);
            return;
        }

        Session session = data.session;
        profileNameView.setText(session.profileName);
        statusTitleView.setText(statusTitle(session.status));
        boolean activeLike = session.status == SessionStatus.ACTIVE
                || session.status == SessionStatus.ACTIVE_PARTIAL;
        if (activeLike || session.status == SessionStatus.PREPARING
                || session.status == SessionStatus.APPLYING
                || session.status == SessionStatus.RESTORING) {
            remainingView.setVisibility(View.VISIBLE);
            remainingView.setText(getString(R.string.session_remaining,
                    SessionUi.formatRemaining(remainingNow(session))));
        } else {
            remainingView.setVisibility(View.GONE);
        }
        endsAtView.setVisibility(View.VISIBLE);
        endsAtView.setText(getString(R.string.session_ends_at,
                Ui.timestamp(this, session.endsAtWallMs)));
        modeView.setVisibility(View.VISIBLE);
        modeView.setText(modeText(session.schedulingMode));

        boolean conflictStatus = session.status == SessionStatus.COMPLETED_WITH_CONFLICTS
                || session.status == SessionStatus.FAILED_INTERRUPTED;
        detailView.setText(detailText(session, conflictStatus && data.conflicts.isEmpty()));
        conflictsCard.setVisibility(conflictStatus ? View.VISIBLE : View.GONE);
        if (conflictStatus) {
            buildConflictRows(data);
        }

        setActionsVisible(
                activeLike,
                activeLike,
                session.status == SessionStatus.RESTORING
                        || session.status == SessionStatus.RESTORE_FAILED,
                session.status == SessionStatus.RESTORING
                        || session.status == SessionStatus.RESTORE_FAILED
                        || conflictStatus);
    }

    private void setActionsVisible(boolean extend, boolean end, boolean retry, boolean discard) {
        extendButton.setVisibility(extend ? View.VISIBLE : View.GONE);
        endButton.setVisibility(end ? View.VISIBLE : View.GONE);
        retryButton.setVisibility(retry ? View.VISIBLE : View.GONE);
        discardButton.setVisibility(discard ? View.VISIBLE : View.GONE);
    }

    private void setActionsEnabled(boolean enabled) {
        extendButton.setEnabled(enabled);
        endButton.setEnabled(enabled);
        retryButton.setEnabled(enabled);
        discardButton.setEnabled(enabled);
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

    private int modeText(SchedulingMode mode) {
        switch (mode) {
            case EXACT:
                return R.string.session_mode_exact;
            case EXACT_FALLBACK:
                return R.string.session_mode_exact_fallback;
            case INEXACT:
            default:
                return R.string.session_mode_inexact;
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

    private long remainingNow(Session session) {
        return SessionUi.remainingMs(
                session,
                SystemClock.elapsedRealtime(),
                System.currentTimeMillis(),
                AndroidAlarmScheduler.bootCountOf(this));
    }

    private void buildConflictRows(ScreenData data) {
        conflictsContainer.removeAllViews();
        for (SessionUi.ConflictEntry entry : data.conflicts) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));

            TextView title = new TextView(this);
            title.setText(ProfileUi.label(this, entry.settingId));
            title.setTextColor(getColor(R.color.text_primary));
            title.setTextSize(14);
            title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
            row.addView(title);

            TextView detail = new TextView(this);
            SettingValue live = data.live.get(entry.settingId);
            detail.setText(getString(R.string.session_conflict_detail,
                    ProfileUi.formatValue(this, entry.sessionValue),
                    ProfileUi.formatValue(this, live)));
            detail.setTextColor(getColor(R.color.text_secondary));
            detail.setTextSize(13);
            row.addView(detail);

            LinearLayout buttons = new LinearLayout(this);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            buttons.setPadding(0, Ui.dp(this, 8), 0, 0);

            TextView accept = conflictButton(R.string.session_conflict_accept, entry, true);
            TextView restore = conflictButton(
                    R.string.session_conflict_restore_original, entry, false);
            LinearLayout.LayoutParams acceptParams = new LinearLayout.LayoutParams(
                    0, Ui.dp(this, 44), 1f);
            acceptParams.setMarginEnd(Ui.dp(this, 6));
            accept.setLayoutParams(acceptParams);
            restore.setLayoutParams(new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f));
            buttons.addView(accept);
            buttons.addView(restore);
            row.addView(buttons);
            conflictsContainer.addView(row);
        }
    }

    private TextView conflictButton(int textRes, SessionUi.ConflictEntry entry, boolean accept) {
        TextView button = new TextView(this);
        button.setText(textRes);
        button.setGravity(android.view.Gravity.CENTER);
        button.setClickable(true);
        button.setFocusable(true);
        button.setTextSize(13);
        button.setTypeface(button.getTypeface(), android.graphics.Typeface.BOLD);
        button.setTextColor(getColor(R.color.text_primary));
        button.setBackgroundResource(R.drawable.bg_button_secondary);
        button.setTag(entry);
        button.setOnClickListener(v -> {
            SessionUi.ConflictEntry resolved = (SessionUi.ConflictEntry) v.getTag();
            resolveConflict(resolved, accept);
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
        SessionUi.executor().execute(() -> {
            SessionController.ExtendOutcome outcome;
            SessionController controller = SessionRuntime.controller(this);
            try {
                outcome = controller.extendSession(sessionId, 15L * 60_000L);
            } finally {
                controller.close();
            }
            final SessionController.ExtendOutcome result = outcome;
            runOnUiThread(() -> {
                operationRunning = false;
                if (!result.extended) {
                    Ui.toast(this, getString(R.string.session_extend_failed));
                } else if (!result.schedulingConfirmed) {
                    Ui.toast(this, getString(R.string.session_extend_unconfirmed));
                } else {
                    Ui.toast(this, getString(R.string.session_extended_toast));
                }
                refresh(false);
            });
        });
    }

    private void confirmEndNow() {
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.session_end_confirm_title)
                .setMessage(R.string.session_end_confirm_body)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.session_end_action, (dialog, which) -> retryRestore())
                .show();
    }

    private void retryRestore() {
        String sessionId = cachedBlockingId;
        if (sessionId == null || operationRunning) {
            return;
        }
        operationRunning = true;
        setActionsEnabled(false);
        SessionUi.executor().execute(() -> {
            Session settled;
            SessionController controller = SessionRuntime.controller(this);
            try {
                controller.restoreSession(sessionId);
                settled = controller.sessionOf(sessionId);
            } finally {
                controller.close();
            }
            final Session result = settled;
            runOnUiThread(() -> {
                operationRunning = false;
                RefreshCenter.refreshAll(this);
                if (result != null) {
                    SessionNotifications.maybeNotify(this, result);
                }
                if (result != null && result.status == SessionStatus.COMPLETED) {
                    Ui.toast(this, getString(R.string.session_restored_toast));
                }
                refresh(false);
            });
        });
    }

    private void resolveConflict(SessionUi.ConflictEntry entry, boolean accept) {
        if (operationRunning) {
            return;
        }
        operationRunning = true;
        setActionsEnabled(false);
        SessionUi.executor().execute(() -> {
            boolean resolved;
            SessionController controller = SessionRuntime.controller(this);
            try {
                if (accept) {
                    resolved = controller.acceptCurrent(
                            entry.sessionId, entry.operation, entry.operationId, entry.settingId);
                } else {
                    resolved = controller.overwriteWithOriginal(
                            entry.sessionId, entry.operation, entry.operationId, entry.settingId);
                }
            } finally {
                controller.close();
            }
            runOnUiThread(() -> {
                operationRunning = false;
                RefreshCenter.refreshAll(this);
                refresh(false);
            });
        });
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
        SessionUi.executor().execute(() -> {
            SessionController controller = SessionRuntime.controller(this);
            try {
                controller.discardRecovery(sessionId);
            } finally {
                controller.close();
            }
            runOnUiThread(() -> {
                operationRunning = false;
                RefreshCenter.refreshAll(this);
                refresh(false);
            });
        });
    }
}

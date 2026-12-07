package com.devhoss.devguard.sessions;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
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
import com.devhoss.devguard.profiles.ProfileUi;
import com.devhoss.devguard.settings.SettingValue;
import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.DgUi;
import com.devhoss.devguard.ui.DialView;
import com.devhoss.devguard.ui.LcdDrawable;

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
                remainingView.setText(getString(R.string.session_remaining,
                        SessionUi.formatRemaining(remaining)));
                sessionDial.setPointerAngle(
                        DialView.angleForRemaining(remaining / 60000f));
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
        DgTheme.applyToWindow(this);
        setContentView(R.layout.activity_session);
        ThemeHelper.applySystemBarIcons(this);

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

        DgUi.root(findViewById(R.id.session_root));
        DgUi.panel(emptyCard);
        DgUi.panel(sessionCard);
        DgUi.panel(conflictsCard);
        DgTheme.Tokens tokens = DgTheme.get(this);
        profileNameView.setTextColor(tokens.ink);
        remainingView.setBackground(new LcdDrawable(this));
        remainingView.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        remainingView.setTextColor(tokens.lcdInk);
        remainingView.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        DgUi.hardButton(extendButton, false);
        DgUi.hardButton(endButton, true);
        DgUi.hardButton(retryButton, true);
        DgUi.hardButton(discardButton, false);
        discardButton.setTextColor(DgTheme.DANGER);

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

        if (data.failed) {
            emptyCard.setVisibility(View.GONE);
            sessionCard.setVisibility(View.VISIBLE);
            sessionDial.setVisibility(View.GONE);
            profileNameView.setText("");
            statusTitleView.setText("");
            remainingView.setVisibility(View.GONE);
            endsAtView.setVisibility(View.GONE);
            modeView.setVisibility(View.GONE);
            detailView.setText(R.string.session_op_failed);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, false);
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

        boolean damagedJournal = data.malformedJournal
                && (session.status == SessionStatus.COMPLETED
                        || session.status == SessionStatus.FAILED);
        if (damagedJournal) {
            // Terminal session blocked only by unreadable journal data: no meaningful
            // retry or per-entry resolution exists — confirmed discard is the only way out.
            profileNameView.setText(session.profileName);
            statusTitleView.setText(R.string.session_malformed_journal_title);
            remainingView.setVisibility(View.GONE);
            sessionDial.setVisibility(View.GONE);
            endsAtView.setVisibility(View.VISIBLE);
            endsAtView.setText(getString(R.string.session_ends_at,
                    Ui.timestamp(this, session.endsAtWallMs)));
            modeView.setVisibility(View.GONE);
            detailView.setText(R.string.session_malformed_journal_detail);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, true);
            return;
        }

        if (data.unauditedDiscard) {
            // Decodable DISCARDED row without an accepted discard audit event: the
            // store deliberately keeps it blocking. The only way out is confirming
            // Discard again, which appends the accepted event through the controller.
            profileNameView.setText(session.profileName);
            statusTitleView.setText(R.string.session_discard_incomplete_title);
            remainingView.setVisibility(View.GONE);
            sessionDial.setVisibility(View.GONE);
            endsAtView.setVisibility(View.VISIBLE);
            endsAtView.setText(getString(R.string.session_ends_at,
                    Ui.timestamp(this, session.endsAtWallMs)));
            modeView.setVisibility(View.GONE);
            detailView.setText(R.string.session_discard_incomplete_detail);
            conflictsCard.setVisibility(View.GONE);
            setActionsVisible(false, false, false, true);
            return;
        }

        profileNameView.setText(session.profileName);
        statusTitleView.setText(statusTitle(session.status));
        boolean activeLike = session.status == SessionStatus.ACTIVE
                || session.status == SessionStatus.ACTIVE_PARTIAL;
        if (activeLike || session.status == SessionStatus.PREPARING
                || session.status == SessionStatus.APPLYING
                || session.status == SessionStatus.RESTORING) {
            remainingView.setVisibility(View.VISIBLE);
            sessionDial.setVisibility(View.VISIBLE);
            anchorRemainingMs = data.remainingMsValue;
            anchorElapsedRealtime = SystemClock.elapsedRealtime();
            remainingView.setText(getString(R.string.session_remaining,
                    SessionUi.formatRemaining(data.remainingMsValue)));
            sessionDial.setPointerAngle(
                    DialView.angleForRemaining(data.remainingMsValue / 60000f));
        } else {
            remainingView.setVisibility(View.GONE);
            sessionDial.setVisibility(View.GONE);
        }
        endsAtView.setVisibility(View.VISIBLE);
        endsAtView.setText(getString(R.string.session_ends_at,
                Ui.timestamp(this, session.endsAtWallMs)));
        modeView.setVisibility(View.VISIBLE);
        modeView.setText(modeText(session));

        boolean conflictStatus = session.status == SessionStatus.COMPLETED_WITH_CONFLICTS
                || session.status == SessionStatus.FAILED_INTERRUPTED;
        detailView.setText(detailText(session, conflictStatus && data.conflicts.isEmpty()));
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

        // RESTORING exposes no actions: a receiver may already be restoring on its
        // own executor, and a competing restore/discard would race its transition.
        setActionsVisible(
                activeLike,
                activeLike,
                session.status == SessionStatus.RESTORE_FAILED,
                session.status == SessionStatus.RESTORE_FAILED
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
        for (SessionController.RecoveryEntry entry : data.conflicts) {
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
            detail.setText(getString(R.string.session_conflict_detail,
                    ProfileUi.formatValue(this, entry.intended),
                    ProfileUi.formatValue(this, entry.observed)));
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
            accept.setVisibility(entry.acceptAllowed ? View.VISIBLE : View.GONE);
            restore.setLayoutParams(new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f));
            restore.setVisibility(entry.restoreAllowed ? View.VISIBLE : View.GONE);
            buttons.addView(accept);
            buttons.addView(restore);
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
        button.setTextSize(13);
        button.setTypeface(button.getTypeface(), android.graphics.Typeface.BOLD);
        button.setTextColor(getColor(R.color.text_primary));
        DgUi.hardButton(button, false);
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

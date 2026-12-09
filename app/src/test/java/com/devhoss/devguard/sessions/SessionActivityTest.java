package com.devhoss.devguard.sessions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.R;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.profiles.Profile;
import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

/**
 * SessionActivity state rendering against the real controller/store: ACTIVE shows
 * extend+end, RESTORE_FAILED shows retry+discard, conflicts list their entries.
 * Runs with a direct executor seam so background refresh completes synchronously.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SessionActivityTest {

    private static final String DB_NAME = "devguard.db";

    private Context context;
    private SessionStore store;
    private SessionController controller;

    private static final class DirectExecutor extends java.util.concurrent.AbstractExecutorService {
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

    private static final class RejectingExecutor
            extends java.util.concurrent.AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            throw new java.util.concurrent.RejectedExecutionException("queue full (test)");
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

    private static TextView findTextButton(View root, String text) {
        if (root instanceof TextView && text.equals(((TextView) root).getText().toString())) {
            return (TextView) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView hit = findTextButton(group.getChildAt(i), text);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private float windowScale() {
        return Settings.Global.getFloat(context.getContentResolver(),
                "window_animation_scale", -1f);
    }

    private Session startConflictSession() {
        Session started = startActive();
        Settings.Global.putFloat(
                context.getContentResolver(), "window_animation_scale", 0.75f);
        Session settled = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, settled.status);
        return started;
    }

    private static EnvironmentConfig profileConfig() {
        return EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
    }

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        context = app;
        context.deleteDatabase(DB_NAME);
        SessionUi.setExecutorForTesting(new DirectExecutor());
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_WIRELESS, 0);
        Settings.Global.putFloat(context.getContentResolver(), "window_animation_scale", 1.0f);
        Settings.Global.putFloat(context.getContentResolver(), "transition_animation_scale", 1.0f);
        Settings.Global.putFloat(context.getContentResolver(), "animator_duration_scale", 1.0f);
        store = new SessionStore(context);
        controller = SessionRuntime.controller(context);
    }

    @After
    public void tearDown() {
        SessionUi.resetExecutorForTesting();
        controller.close();
        store.close();
        context.deleteDatabase(DB_NAME);
    }

    private Session startActive() {
        Profile profile = Profile.createNew("Temp", "", profileConfig());
        return controller.startSession(profile, 15L * 60_000L, SchedulingMode.EXACT);
    }

    private ActivityController<SessionActivity> launch() {
        ActivityController<SessionActivity> activityController =
                Robolectric.buildActivity(SessionActivity.class)
                        .create().start().resume();
        shadowOf(Looper.getMainLooper()).idle();
        return activityController;
    }

    @Test
    public void activeSessionShowsExtendAndEnd() {
        Session started = startActive();
        assertEquals(SessionStatus.ACTIVE, store.getSession(started.id).status);

        SessionActivity activity = launch().get();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_extend).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_end).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_retry).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.session_empty_card).getVisibility());
        assertEquals("Temp",
                ((android.widget.TextView) activity.findViewById(R.id.session_profile_name))
                        .getText().toString());
    }

    @Test
    public void restoreFailedShowsRetryAndDiscard() {
        Session started = startActive();
        shadowOf((Application) context)
                .denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        Session failed = controller.restoreSession(started.id);
        assertEquals(SessionStatus.RESTORE_FAILED, failed.status);
        shadowOf((Application) context)
                .grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);

        SessionActivity activity = launch().get();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_retry).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_extend).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_end).getVisibility());
    }

    @Test
    public void conflictsListResolutionEntries() {
        Session started = startActive();
        Settings.Global.putFloat(
                context.getContentResolver(), "window_animation_scale", 0.75f);
        Session settled = controller.restoreSession(started.id);
        assertEquals(SessionStatus.COMPLETED_WITH_CONFLICTS, settled.status);

        SessionActivity activity = launch().get();
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_conflicts_card).getVisibility());
        android.widget.LinearLayout container =
                activity.findViewById(R.id.session_conflicts_container);
        assertTrue("expected at least one conflict row", container.getChildCount() >= 1);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());
    }

    @Test
    public void restoringExposesNoActions() {
        Session started = startActive();
        assertTrue(store.transitionStatus(started.id,
                java.util.EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.RESTORING, System.currentTimeMillis()));

        SessionActivity activity = launch().get();
        assertEquals(View.GONE, activity.findViewById(R.id.btn_extend).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_end).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_retry).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_discard).getVisibility());
    }

    @Test
    public void overdueActiveSessionNeverShowsCompletionBeforeVerifiedRestore() {
        Profile profile = Profile.createNew("Temp", "", profileConfig());
        Session started = controller.startSession(profile, 2_000L, SchedulingMode.EXACT);
        SessionActivity activity = launch().get();

        // Let the on-screen countdown run past zero; restoration has not run yet.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3));

        assertEquals(SessionStatus.ACTIVE, store.getSession(started.id).status);
        assertEquals("0:00", ((TextView) activity.findViewById(R.id.session_remaining))
                .getText().toString());
        assertEquals(activity.getString(R.string.session_status_expired),
                ((TextView) activity.findViewById(R.id.session_status_title))
                        .getText().toString());
        assertEquals(activity.getString(R.string.dg_session_timer_pending),
                ((TextView) activity.findViewById(R.id.session_timer_value))
                        .getText().toString());
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_detail).getVisibility());

        // The delayed expiry alarm finally arrives: restore is verified first.
        Session before = store.getSession(started.id);
        controller.handleAlarmDelivery(
                started.id, before.alarmGeneration, before.endsAtWallMs, false);
        assertEquals(SessionStatus.COMPLETED, store.getSession(started.id).status);

        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(16));
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_empty_card).getVisibility());
    }

    @Test
    public void expiredSessionHidesExtendButKeepsSafeRestoreAction() {
        Profile profile = Profile.createNew("Temp", "", profileConfig());
        controller.startSession(profile, 2_000L, SchedulingMode.EXACT);
        SessionActivity activity = launch().get();

        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3));

        assertEquals(View.GONE, activity.findViewById(R.id.btn_extend).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_end).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_retry).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_discard).getVisibility());
    }

    @Test
    public void restoreOriginalCancelLeavesValueAndObligation() {
        Session started = startConflictSession();
        SessionActivity activity = launch().get();
        TextView restoreButton = findTextButton(
                activity.findViewById(R.id.session_conflicts_container), "Restore original");
        assertTrue(restoreButton != null);
        restoreButton.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog != null && dialog.isShowing());
        assertEquals(0.75f, windowScale(), 0.0f);
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0.75f, windowScale(), 0.0f);
        assertTrue(store.findBlockingSessionId() != null);
        assertEquals(started.id, store.findBlockingSessionId());
    }

    @Test
    public void restoreOriginalConfirmOverwritesWithOriginal() {
        startConflictSession();
        SessionActivity activity = launch().get();
        TextView restoreButton = findTextButton(
                activity.findViewById(R.id.session_conflicts_container), "Restore original");
        assertTrue(restoreButton != null);
        restoreButton.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog != null && dialog.isShowing());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1.0f, windowScale(), 0.0f);
        assertTrue(store.findBlockingSessionId() == null);
    }

    @Test
    public void restoreOriginalFailedOverwriteLeavesObligation() {
        startConflictSession();
        SessionActivity activity = launch().get();
        TextView restoreButton = findTextButton(
                activity.findViewById(R.id.session_conflicts_container), "Restore original");
        assertTrue(restoreButton != null);
        shadowOf((Application) context)
                .denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        restoreButton.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog != null && dialog.isShowing());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0.75f, windowScale(), 0.0f);
        assertTrue("obligation must remain after failed overwrite",
                store.findBlockingSessionId() != null);
    }

    @Test
    public void rejectedSubmissionRestoresButtonsAndLeavesSessionUnchanged() {
        Session started = startActive();
        ActivityController<SessionActivity> activityController = launch();
        SessionActivity activity = activityController.get();
        SessionUi.setExecutorForTesting(new RejectingExecutor());
        try {
            activity.findViewById(R.id.btn_end).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            android.app.Dialog dialog =
                    org.robolectric.shadows.ShadowDialog.getLatestDialog();
            assertTrue(dialog != null && dialog.isShowing());
            dialog.findViewById(R.id.end_confirm).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue("buttons must be re-enabled after rejection",
                    activity.findViewById(R.id.btn_end).isEnabled());
            assertEquals(SessionStatus.ACTIVE, store.getSession(started.id).status);
        } finally {
            SessionUi.setExecutorForTesting(new DirectExecutor());
        }
    }

    @Test
    public void completionIntentShowsCompletionState() {
        Intent intent = new Intent(context, SessionActivity.class);
        intent.putExtra(SessionNotifications.EXTRA_SESSION_ID, "finished-1");
        intent.putExtra(SessionNotifications.EXTRA_STATUS_NAME,
                SessionStatus.COMPLETED.name());
        intent.putExtra(SessionNotifications.EXTRA_PROFILE_NAME, "Temp");
        SessionActivity activity = Robolectric.buildActivity(SessionActivity.class, intent)
                .create().start().resume().get();
        shadowOf(Looper.getMainLooper()).idle();
        TextView title = activity.findViewById(R.id.session_empty_title);
        assertEquals(activity.getString(R.string.session_notif_completed_title),
                title.getText().toString());
    }

    @Test
    public void acceptHiddenWhenLiveValueUnknown() {
        startConflictSession();
        Settings.Global.putString(context.getContentResolver(),
                "window_animation_scale", null);
        SessionActivity activity = launch().get();
        TextView accept = findTextButton(
                activity.findViewById(R.id.session_conflicts_container), "Accept current");
        assertTrue("accept button must exist but be hidden", accept != null);
        assertEquals(View.GONE, accept.getVisibility());
        TextView restore = findTextButton(
                activity.findViewById(R.id.session_conflicts_container), "Restore original");
        assertTrue(restore != null);
        assertEquals(View.VISIBLE, restore.getVisibility());
    }

    private void corruptJournal(String sessionId) {
        android.database.sqlite.SQLiteDatabase raw =
                android.database.sqlite.SQLiteDatabase.openDatabase(
                        context.getDatabasePath(DB_NAME).getAbsolutePath(),
                        null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
        try {
            raw.execSQL("UPDATE session_writes SET intended_json = 'corrupt' "
                    + "WHERE session_id = ?", new Object[]{sessionId});
        } finally {
            raw.close();
        }
    }

    @Test
    public void conflictedSessionWithMalformedJournalWarnsAndStillBlocksAfterAccept() {
        Session started = startConflictSession();
        corruptJournal(started.id);

        SessionActivity activity = launch().get();
        TextView detail = activity.findViewById(R.id.session_detail);
        assertTrue(detail.getText().toString().contains(
                activity.getString(R.string.session_malformed_journal_detail)));
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_conflicts_card).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());

        TextView accept = findTextButton(
                activity.findViewById(R.id.session_conflicts_container), "Accept current");
        assertTrue(accept != null);
        accept.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("malformed journal rows must keep blocking after listed accept",
                started.id, store.findBlockingSessionId());

        activity.findViewById(R.id.btn_discard).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog != null && dialog.isShowing());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(store.findBlockingSessionId());
    }

    @Test
    public void failedInterruptedWithMalformedJournalWarns() {
        // Build a genuinely interrupted apply: PREPARING -> APPLYING with a lone
        // INTENT orphan, live value changed externally, then reconcile.
        EnvironmentConfig requested = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        EnvironmentConfig recovery = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(false))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
        long now = System.currentTimeMillis();
        Session interrupted = Session.prepareNew("p1", "Temp", requested, recovery,
                now, now + 900_000L, 900_000L,
                android.os.SystemClock.elapsedRealtime(),
                com.devhoss.devguard.sessions.AndroidAlarmScheduler.bootCountOf(context),
                SchedulingMode.EXACT);
        store.createSession(interrupted);
        store.appendWrite(SessionWrite.intent(interrupted.id, WriteOperation.APPLY,
                "crash-op-1", SettingId.WINDOW_ANIMATION_SCALE, null,
                SettingValue.ofFloat(1.0f), SettingValue.ofFloat(0.5f), now));
        assertTrue(store.transitionStatus(interrupted.id,
                java.util.EnumSet.of(SessionStatus.PREPARING),
                SessionStatus.APPLYING, now));
        Settings.Global.putFloat(
                context.getContentResolver(), "window_animation_scale", 0.75f);
        controller.reconcileOnLaunch();
        assertEquals(SessionStatus.FAILED_INTERRUPTED,
                store.getSession(interrupted.id).status);

        corruptJournal(interrupted.id);
        SessionActivity activity = launch().get();
        TextView detail = activity.findViewById(R.id.session_detail);
        assertTrue(detail.getText().toString().contains(
                activity.getString(R.string.session_malformed_journal_detail)));
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());
        assertEquals(interrupted.id, store.findBlockingSessionId());
    }

    @Test
    public void restoreFailedWithMalformedJournalWarnsButKeepsRetry() {
        Session started = startActive();
        shadowOf((Application) context)
                .denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        assertEquals(SessionStatus.RESTORE_FAILED,
                controller.restoreSession(started.id).status);
        shadowOf((Application) context)
                .grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        corruptJournal(started.id);

        SessionActivity activity = launch().get();
        TextView detail = activity.findViewById(R.id.session_detail);
        assertTrue(detail.getText().toString().contains(
                activity.getString(R.string.session_malformed_journal_detail)));
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_retry).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());
    }

    @Test
    public void unauditedDiscardedSessionShowsDiscardOnlyAndConfirmClears() {
        Session started = startActive();
        assertTrue(store.transitionStatus(started.id,
                java.util.EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.DISCARDED, System.currentTimeMillis()));
        assertEquals(started.id, store.findBlockingSessionId());

        SessionActivity activity = launch().get();
        TextView detail = activity.findViewById(R.id.session_detail);
        assertEquals(activity.getString(R.string.session_discard_incomplete_detail),
                detail.getText().toString());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_extend).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_end).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_retry).getVisibility());
        assertEquals(View.GONE,
                activity.findViewById(R.id.session_conflicts_card).getVisibility());

        activity.findViewById(R.id.btn_discard).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog != null && dialog.isShowing());
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(started.id, store.findBlockingSessionId());

        activity.findViewById(R.id.btn_discard).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog != null && dialog.isShowing());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(store.findBlockingSessionId());
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_empty_card).getVisibility());
    }

    @Test
    public void supersededDiscardEventShowsIncompleteState() {
        Session started = startActive();
        assertTrue(store.transitionStatus(started.id,
                java.util.EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.DISCARDED, System.currentTimeMillis()));
        store.appendResolution(new SessionWriteResolution(
                started.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.ACCEPTED, null,
                System.currentTimeMillis()));
        assertNull(store.findBlockingSessionId());
        store.appendResolution(new SessionWriteResolution(
                started.id, null, null, null,
                SessionWriteResolution.Resolution.DISCARD_SESSION,
                SessionWriteResolution.Outcome.FAILED_NO_CHANGE, null,
                System.currentTimeMillis() + 1));
        assertEquals(started.id, store.findBlockingSessionId());

        SessionActivity activity = launch().get();
        TextView detail = activity.findViewById(R.id.session_detail);
        assertEquals(activity.getString(R.string.session_discard_incomplete_detail),
                detail.getText().toString());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_retry).getVisibility());
    }

    @Test
    public void completedSessionWithMalformedJournalShowsDiscardOnlyAndConfirmClears() {
        Session started = startActive();
        assertEquals(SessionStatus.COMPLETED, controller.restoreSession(started.id).status);
        corruptJournal(started.id);
        assertEquals(started.id, store.findBlockingSessionId());

        SessionActivity activity = launch().get();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_retry).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_extend).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_end).getVisibility());
        assertEquals(View.GONE,
                activity.findViewById(R.id.session_conflicts_card).getVisibility());
        TextView detail = activity.findViewById(R.id.session_detail);
        assertEquals(activity.getString(R.string.session_malformed_journal_detail),
                detail.getText().toString());

        activity.findViewById(R.id.btn_discard).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog != null && dialog.isShowing());
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(started.id, store.findBlockingSessionId());

        activity.findViewById(R.id.btn_discard).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog != null && dialog.isShowing());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(store.findBlockingSessionId());
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_empty_card).getVisibility());
    }

    @Test
    public void failedSessionWithMalformedJournalShowsDiscardOnly() {
        Session started = startActive();
        assertTrue(store.transitionStatus(started.id,
                java.util.EnumSet.of(SessionStatus.ACTIVE),
                SessionStatus.FAILED, System.currentTimeMillis()));
        corruptJournal(started.id);
        assertEquals(started.id, store.findBlockingSessionId());

        SessionActivity activity = launch().get();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btn_discard).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.btn_retry).getVisibility());
        TextView detail = activity.findViewById(R.id.session_detail);
        assertEquals(activity.getString(R.string.session_malformed_journal_detail),
                detail.getText().toString());
    }

    @Test
    public void acceptUnreadableAfterListingShowsExplanationAndKeepsObligation() {
        startConflictSession();
        SessionActivity activity = launch().get();
        TextView accept = findTextButton(
                activity.findViewById(R.id.session_conflicts_container), "Accept current");
        assertTrue(accept != null);
        assertEquals(View.VISIBLE, accept.getVisibility());

        Settings.Global.putString(context.getContentResolver(),
                "window_animation_scale", null);
        accept.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(activity.getString(R.string.session_accept_unreadable),
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
        assertTrue(store.findBlockingSessionId() != null);
    }

    @Test
    public void noSessionShowsEmptyState() {
        SessionActivity activity = launch().get();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.session_empty_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.session_card).getVisibility());
    }

    @Test
    public void endConfirmationLedCentersOnTheTitleLine() {
        startActive();
        SessionActivity activity = launch().get();
        activity.findViewById(R.id.btn_end).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        android.app.Dialog dialog =
                org.robolectric.shadows.ShadowDialog.getLatestDialog();
        View led = dialog.findViewById(R.id.end_led);
        View title = dialog.findViewById(R.id.end_title);
        View label = dialog.findViewById(R.id.end_confirm_label);
        assertEquals(title.getTop() + title.getHeight() / 2f,
                led.getTop() + led.getHeight() / 2f, 1f);
        assertEquals(title.getLeft(), label.getLeft());
    }

    @Test
    public void endConfirmationCanBeCancelled() {
        Session started = startActive();
        SessionActivity activity = launch().get();
        activity.findViewById(R.id.btn_end).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        android.app.Dialog dialog =
                org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.findViewById(R.id.end_cancel).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(false, dialog.isShowing());
        assertEquals(SessionStatus.ACTIVE, store.getSession(started.id).status);
    }

    @Test
    public void endConfirmationRestoresSession() {
        Session started = startActive();
        SessionActivity activity = launch().get();
        activity.findViewById(R.id.btn_end).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        org.robolectric.shadows.ShadowDialog.getLatestDialog()
                .findViewById(R.id.end_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(SessionStatus.COMPLETED, store.getSession(started.id).status);
    }

    @Test
    public void repeatedEndConfirmationRestoresOnlyOnce() {
        Session started = startActive();
        SessionActivity activity = launch().get();
        activity.findViewById(R.id.btn_end).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        android.app.Dialog dialog =
                org.robolectric.shadows.ShadowDialog.getLatestDialog();
        android.widget.TextView confirm = dialog.findViewById(R.id.end_confirm);
        confirm.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        android.app.Dialog afterFirst =
                org.robolectric.shadows.ShadowDialog.getLatestDialog();
        confirm.performClick();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(afterFirst,
                org.robolectric.shadows.ShadowDialog.getLatestDialog());
        assertEquals(SessionStatus.COMPLETED, store.getSession(started.id).status);
    }
}

package com.devhoss.devguard.sessions;

import android.app.AlarmManager;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Presentation-layer helpers for timed-session screens: a shared bounded serial
 * executor (controller/database work never runs on the main thread), countdown
 * formatting, duration parsing, and exact-alarm availability. All lifecycle and
 * recovery interpretation lives in `SessionController`; this class only formats
 * and submits work.
 */
public final class SessionUi {

    private static final String TAG = "DevGuardSessionUi";
    private static final int MAX_QUEUED_TASKS = 64;

    private SessionUi() {
    }

    private static volatile ExecutorService executor = newSerialExecutor();

    private static ExecutorService newSerialExecutor() {
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "DevGuardSessionUi");
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_QUEUED_TASKS), factory);
    }

    /** Shared bounded serial executor for session controller/database work from Activities. */
    public static ExecutorService executor() {
        return executor;
    }

    /**
     * Submits work to the shared executor. Returns false (and logs) when the bounded
     * queue is full — callers must surface that failure instead of dropping the action
     * silently, and must restore any disabled UI state.
     */
    public static boolean submit(Runnable task) {
        try {
            executor.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            Log.e(TAG, "Session UI work rejected (queue full)", e);
            return false;
        }
    }

    /** Test seam: swaps in a direct (synchronous) executor. */
    public static void setExecutorForTesting(ExecutorService testExecutor) {
        executor = testExecutor;
    }

    private static final String PREFS_FILE = "devguard_state";
    private static final String KEY_NOTIFICATION_PERMISSION_ASKED =
            "session_notif_permission_asked";

    /** Whether the contextual notification-permission request already happened. */
    public static boolean notificationPermissionAsked(Context context) {
        return context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, false);
    }

    public static void markNotificationPermissionAsked(Context context) {
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, true).apply();
    }

    public static void resetExecutorForTesting() {
        ExecutorService previous = executor;
        executor = newSerialExecutor();
        previous.shutdownNow();
    }

    /** Countdown text: `24:13`, or `1:05:09` once an hour or more remains. */
    public static String formatRemaining(long remainingMs) {
        long totalSeconds = Math.max(0L, remainingMs) / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0) {
            return hours + ":" + pad2(minutes) + ":" + pad2(seconds);
        }
        return minutes + ":" + pad2(seconds);
    }

    private static String pad2(long value) {
        return value < 10 ? "0" + value : Long.toString(value);
    }

    /**
     * Truthful presentation state of a persisted session. The countdown reaching zero
     * is NOT completion: a session stays {@code ACTIVE} (temporary settings applied)
     * until the alarm, boot or launch reconciliation actually restores and verifies the
     * original configuration. Only a verified restore produces {@link #COMPLETED}.
     */
    public enum DisplayState {
        /** Time remains; the countdown is meaningful. */
        RUNNING,
        /** Deadline passed while non-terminal: restoration has not been verified. */
        EXPIRED_PENDING,
        /** Restoration is in progress (deadline may or may not have passed). */
        RESTORING,
        /** Verified restoration succeeded; no recovery obligation remains. */
        COMPLETED,
        /** Conflict, failure or unreadable state: the existing recovery UI applies. */
        ATTENTION
    }

    public static DisplayState displayState(SessionStatus status, long remainingMs) {
        switch (status) {
            case ACTIVE:
            case ACTIVE_PARTIAL:
                return remainingMs > 0 ? DisplayState.RUNNING : DisplayState.EXPIRED_PENDING;
            case RESTORING:
                return DisplayState.RESTORING;
            case COMPLETED:
                return DisplayState.COMPLETED;
            case PREPARING:
            case APPLYING:
                return DisplayState.RUNNING;
            default:
                return DisplayState.ATTENTION;
        }
    }

    /**
     * Resolves the start-dialog duration to milliseconds, or -1 when invalid.
     * Presets come from the radio group; custom is whole minutes in [1, 720].
     */
    public static long parseDurationMs(boolean customSelected, long presetMinutes,
                                       String customText) {
        if (!customSelected) {
            return presetMinutes > 0 ? presetMinutes * 60_000L : -1L;
        }
        if (customText == null) {
            return -1L;
        }
        String trimmed = customText.trim();
        if (trimmed.isEmpty()) {
            return -1L;
        }
        final long minutes;
        try {
            minutes = Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            return -1L;
        }
        if (minutes < 1L || minutes > 720L) {
            return -1L;
        }
        return minutes * 60_000L;
    }

    /** True when exact alarms can currently be scheduled (always pre-API-31). */
    public static boolean canScheduleExactAlarms(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        AlarmManager alarmManager = (AlarmManager)
                context.getApplicationContext().getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return false;
        }
        try {
            return alarmManager.canScheduleExactAlarms();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Truthful display mode for a persisted scheduling mode given current access. */
    public enum ModeDisplay {
        EXACT,
        EXACT_UNAVAILABLE,
        FALLBACK,
        INEXACT
    }

    /**
     * Derived display state: an explicitly selected INEXACT session is never upgraded;
     * a persisted EXACT session whose access was revoked in the meantime (exact alarms
     * removed by the system, inexact backup remaining) must not be labelled exact.
     */
    public static ModeDisplay modeDisplay(SchedulingMode persisted, boolean exactAvailable) {
        switch (persisted) {
            case EXACT:
                return exactAvailable ? ModeDisplay.EXACT : ModeDisplay.EXACT_UNAVAILABLE;
            case EXACT_FALLBACK:
                return ModeDisplay.FALLBACK;
            case INEXACT:
            default:
                return ModeDisplay.INEXACT;
        }
    }
}

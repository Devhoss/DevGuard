package com.devhoss.devguard.sessions;

import android.content.Context;
import android.content.Intent;

import com.devhoss.devguard.RefreshCenter;
import com.devhoss.devguard.profiles.SessionStore;

/**
 * Boot / package-replaced recovery and exact-alarm grant handling. The session
 * database is credential-protected storage: delivery begins after first unlock
 * following a reboot (no Direct Boot in v1), which can delay recovery until then.
 * No `LOCKED_BOOT_COMPLETED` registration by design.
 */
public final class SessionBootReceiver extends BaseSessionReceiver {

    /** Exact-alarm permission-granted broadcast (sent on grant, not on revocation). */
    static final String ACTION_EXACT_PERMISSION_GRANTED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED";

    @Override
    protected void handle(Context context, Intent intent) {
        String action = intent.getAction();
        boolean bootLike = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        boolean exactGranted = ACTION_EXACT_PERMISSION_GRANTED.equals(action);
        if (!bootLike && !exactGranted) {
            return;
        }
        SessionController controller = SessionRuntime.controller(context);
        try {
            if (bootLike) {
                // Capture the blocking identity BEFORE rescheduling: a clean completion
                // inside rescheduleAfterBoot() is no longer blocking afterwards, and
                // its notification would otherwise be lost.
                String preBlockingId = peekBlockingSessionId(context);
                controller.rescheduleAfterBoot();
                if (preBlockingId != null) {
                    Session after = controller.sessionOf(preBlockingId);
                    if (after != null
                            && SessionNotifications.maybeNotify(context, after)) {
                        RefreshCenter.refreshAll(context);
                    }
                }
            } else {
                controller.handleExactPermissionGranted();
            }
        } finally {
            controller.close();
        }
    }

    private static String peekBlockingSessionId(Context context) {
        SessionStore store = new SessionStore(context);
        try {
            return store.findBlockingSessionId();
        } finally {
            store.close();
        }
    }
}

package com.devhoss.devguard.sessions;

import android.content.Context;
import android.content.Intent;

import com.devhoss.devguard.RefreshCenter;

/**
 * Delivery point for the expiry exact/inexact pair and the restoration recovery
 * safeguard. All decisions (stale generation repair, early-delivery guard, restore
 * resumption) live in `SessionController.handleAlarmDelivery`; this receiver only
 * validates the envelope and forwards.
 */
public final class SessionAlarmReceiver extends BaseSessionReceiver {

    public static final String ACTION_EXPIRY_EXACT =
            "com.devhoss.devguard.action.SESSION_EXPIRY_EXACT";
    public static final String ACTION_EXPIRY_INEXACT =
            "com.devhoss.devguard.action.SESSION_EXPIRY_INEXACT";
    public static final String ACTION_RECOVERY =
            "com.devhoss.devguard.action.SESSION_RECOVERY";

    public static final String EXTRA_SESSION_ID = "session_id";
    public static final String EXTRA_GENERATION = "generation";
    public static final String EXTRA_ENDS_AT_WALL_MS = "ends_at_wall_ms";

    @Override
    protected void handle(Context context, Intent intent) {
        String action = intent.getAction();
        boolean recovery = ACTION_RECOVERY.equals(action);
        if (!recovery
                && !ACTION_EXPIRY_EXACT.equals(action)
                && !ACTION_EXPIRY_INEXACT.equals(action)) {
            return;
        }
        String sessionId = intent.getStringExtra(EXTRA_SESSION_ID);
        if (sessionId == null || sessionId.isEmpty()) {
            return;
        }
        int generation = intent.getIntExtra(EXTRA_GENERATION, -1);
        long tokenEndsAtWallMs = intent.getLongExtra(EXTRA_ENDS_AT_WALL_MS, -1L);
        SessionController controller = SessionRuntime.controller(context);
        try {
            controller.handleAlarmDelivery(sessionId, generation, tokenEndsAtWallMs, recovery);
            Session session = controller.sessionOf(sessionId);
            if (session != null) {
                SessionNotifications.maybeNotify(context, session);
                switch (session.status) {
                    case COMPLETED:
                    case COMPLETED_WITH_CONFLICTS:
                    case RESTORE_FAILED:
                    case FAILED_INTERRUPTED:
                        RefreshCenter.refreshAll(context);
                        break;
                    default:
                        break;
                }
            }
        } finally {
            controller.close();
        }
    }
}

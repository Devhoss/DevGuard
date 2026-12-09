package com.devhoss.devguard.sessions;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import com.devhoss.devguard.R;

/**
 * Completion/recovery notifications for timed sessions. Posted only for concluded
 * outcomes that need the user's attention (or confirmation of a clean finish);
 * never for scheduling progress. Posting without the notifications permission on
 * API 33+ simply does not display — session creation/restoration is unaffected.
 */
public final class SessionNotifications {

    public static final String EXTRA_SESSION_ID = "session_id";
    public static final String EXTRA_STATUS_NAME = "status_name";
    public static final String EXTRA_PROFILE_NAME = "profile_name";

    private static final String CHANNEL_ID = "timed_sessions";

    private SessionNotifications() {
    }

    public static void ensureChannel(Context context) {
        NotificationManager manager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.session_notif_channel),
                NotificationManager.IMPORTANCE_DEFAULT);
        manager.createNotificationChannel(channel);
    }

    /**
     * Posts the notification matching the session's concluded status, if any.
     * Returns true when a notification was posted.
     */
    public static boolean maybeNotify(Context context, Session session) {
        if (session == null) {
            return false;
        }
        final int titleRes;
        final int bodyRes;
        switch (session.status) {
            case COMPLETED:
                titleRes = R.string.session_notif_completed_title;
                bodyRes = R.string.session_notif_completed_body;
                break;
            case COMPLETED_WITH_CONFLICTS:
                titleRes = R.string.session_notif_conflicts_title;
                bodyRes = R.string.session_notif_conflicts_body;
                break;
            case RESTORE_FAILED:
                titleRes = R.string.session_notif_failed_title;
                bodyRes = R.string.session_notif_failed_body;
                break;
            case FAILED_INTERRUPTED:
                titleRes = R.string.session_notif_interrupted_title;
                bodyRes = R.string.session_notif_interrupted_body;
                break;
            default:
                return false;
        }
        Context app = context.getApplicationContext();
        ensureChannel(app);
        NotificationManager manager = (NotificationManager)
                app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return false;
        }
        Intent open = new Intent(app, SessionActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(EXTRA_SESSION_ID, session.id);
        open.putExtra(EXTRA_STATUS_NAME, session.status.name());
        open.putExtra(EXTRA_PROFILE_NAME, session.profileName);
        PendingIntent contentIntent = PendingIntent.getActivity(
                app, session.id.hashCode(), open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_brand_mark)
                .setContentTitle(app.getString(titleRes))
                .setContentText(app.getString(bodyRes, session.profileName))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .build();
        manager.notify(session.id.hashCode(), notification);
        return true;
    }
}

package com.devhoss.devguard.sessions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;

import com.devhoss.devguard.R;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNotificationManager;

import java.util.List;

/** Notification mapping: concluded statuses post, in-flight statuses never do. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SessionNotificationsTest {

    private Context context;
    private NotificationManager manager;
    private ShadowNotificationManager shadowManager;

    private static Session session(SessionStatus status) {
        EnvironmentConfig requested = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        EnvironmentConfig recovery = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
        return new Session(
                "session-1", "p1", "Temp", requested, recovery, null,
                1_000L, 61_000L, 60_000L, 0L, 7L, 0, 0, SchedulingMode.EXACT,
                status, null, null, 1_000L, 1_000L);
    }

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        manager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        shadowManager = shadowOf(manager);
        manager.cancelAll();
    }

    @Test
    public void completedSessionPostsRestoredNotification() {
        assertTrue(SessionNotifications.maybeNotify(context, session(SessionStatus.COMPLETED)));
        List<Notification> posted = shadowManager.getAllNotifications();
        assertEquals(1, posted.size());
        Notification notification = posted.get(0);
        assertEquals("Timed session finished",
                notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
        assertTrue(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
                .contains("Temp"));
        assertNotNull(manager.getNotificationChannel("timed_sessions"));
        // The status-bar glyph is the neutral brand mark, never a mode-specific glyph.
        assertNotNull(notification.getSmallIcon());
        assertEquals(R.drawable.ic_brand_mark, notification.getSmallIcon().getResId());
        // Repeated delivery for the same session replaces its own notification.
        assertTrue(SessionNotifications.maybeNotify(context, session(SessionStatus.COMPLETED)));
        assertEquals(1, shadowManager.getAllNotifications().size());
    }

    @Test
    public void conflictAndFailureStatusesPostAttentionNotifications() {
        assertTrue(SessionNotifications.maybeNotify(
                context, session(SessionStatus.COMPLETED_WITH_CONFLICTS)));
        assertTrue(SessionNotifications.maybeNotify(
                context, session(SessionStatus.RESTORE_FAILED)));
        Session interrupted = session(SessionStatus.FAILED_INTERRUPTED);
        assertTrue(SessionNotifications.maybeNotify(context, interrupted));
        // Same session id replaces its own notification.
        assertEquals(1, shadowManager.getAllNotifications().size());
    }

    @Test
    public void inFlightStatusesNeverPost() {
        assertFalse(SessionNotifications.maybeNotify(context, session(SessionStatus.ACTIVE)));
        assertFalse(SessionNotifications.maybeNotify(context, session(SessionStatus.PREPARING)));
        assertFalse(SessionNotifications.maybeNotify(context, session(SessionStatus.RESTORING)));
        assertFalse(SessionNotifications.maybeNotify(context, session(SessionStatus.FAILED)));
        assertFalse(SessionNotifications.maybeNotify(context, session(SessionStatus.DISCARDED)));
        assertFalse(SessionNotifications.maybeNotify(context, null));
        assertTrue(shadowManager.getAllNotifications().isEmpty());
    }
}

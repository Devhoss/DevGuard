package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.R;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.sessions.SchedulingMode;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionStatus;
import com.devhoss.devguard.sessions.SessionUi;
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

/** Profiles keeps session status/recovery information after session starts move to Home. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ProfilesSessionCardTest {

    private static final String DB_NAME = "devguard.db";

    private Context context;
    private org.robolectric.android.controller.ActivityController<ProfilesActivity>
            profilesController;

    private static final class QueueExecutor
            extends java.util.concurrent.AbstractExecutorService {
        final java.util.List<Runnable> queued = new java.util.ArrayList<>();

        @Override
        public void execute(Runnable command) {
            queued.add(command);
        }

        void runAll() {
            java.util.List<Runnable> drain = new java.util.ArrayList<>(queued);
            queued.clear();
            for (Runnable runnable : drain) {
                runnable.run();
            }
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

    private static final class DirectExecutor
            extends java.util.concurrent.AbstractExecutorService {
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

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        context = app;
        context.deleteDatabase(DB_NAME);
        SessionUi.setExecutorForTesting(new DirectExecutor());
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 1);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_WIRELESS, 0);
    }

    @After
    public void tearDown() {
        SessionUi.resetExecutorForTesting();
        context.deleteDatabase(DB_NAME);
    }

    private ProfilesActivity launchProfiles() {
        profilesController = Robolectric.buildActivity(ProfilesActivity.class)
                .create().start().resume();
        ProfilesActivity activity = profilesController.get();
        shadowOf(Looper.getMainLooper()).idle();
        return activity;
    }

    private Session seedBlockingSession(SessionStatus targetStatus) {
        EnvironmentConfig requested = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        EnvironmentConfig recovery = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
        long now = System.currentTimeMillis();
        Session session = Session.prepareNew(
                "p1", "Temp", requested, recovery, now, now + 900_000L, 900_000L,
                0L, 0L, SchedulingMode.EXACT);
        SessionStore store = new SessionStore(context);
        try {
            store.createSession(session);
            if (targetStatus != SessionStatus.PREPARING) {
                assertTrue(store.transitionStatus(session.id,
                        java.util.EnumSet.of(SessionStatus.PREPARING),
                        targetStatus, now));
            }
        } finally {
            store.close();
        }
        return session;
    }

    @Test
    public void sessionCardAppearsWhileActive() {
        seedBlockingSession(SessionStatus.PREPARING);
        ProfilesActivity activity = launchProfiles();
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_card_profiles).getVisibility());
        TextView summary = activity.findViewById(R.id.session_profiles_summary);
        assertTrue(summary.getText().toString().contains("Temp"));
    }

    @Test
    public void sessionCardAbsentWithoutBlocker() {
        ProfilesActivity activity = launchProfiles();
        assertEquals(View.GONE,
                activity.findViewById(R.id.session_card_profiles).getVisibility());
    }

    @Test
    public void malformedBlockerShowsReviewCard() {
        Session seeded = seedBlockingSession(SessionStatus.PREPARING);
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath(DB_NAME).getAbsolutePath(),
                null, SQLiteDatabase.OPEN_READWRITE);
        try {
            raw.execSQL("UPDATE sessions SET status = 'CORRUPT' WHERE id = ?",
                    new Object[]{seeded.id});
        } finally {
            raw.close();
        }
        ProfilesActivity activity = launchProfiles();
        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.session_card_profiles).getVisibility());
    }

    @Test
    public void rejectedBlockerReadFailsClosedWithCard() {
        ProfilesActivity activity = launchProfiles();
        assertEquals(View.GONE,
                activity.findViewById(R.id.session_card_profiles).getVisibility());
        SessionUi.setExecutorForTesting(new RejectingExecutor());
        try {
            profilesController.pause().resume();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(View.VISIBLE,
                    activity.findViewById(R.id.session_card_profiles).getVisibility());
            TextView detail = activity.findViewById(R.id.session_profiles_detail);
            assertEquals(activity.getString(R.string.session_op_failed),
                    detail.getText().toString());
        } finally {
            SessionUi.resetExecutorForTesting();
        }
    }

    @Test
    public void destroyWhileBlockerReadQueuedDoesNotCrashOrApply() {
        QueueExecutor queue = new QueueExecutor();
        SessionUi.setExecutorForTesting(queue);
        try {
            ProfilesActivity activity = launchProfiles();
            assertFalse(queue.queued.isEmpty());
            profilesController.destroy();
            queue.runAll();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(activity.isDestroyed());
        } finally {
            SessionUi.resetExecutorForTesting();
        }
    }

    @Test
    public void activePartialCardDistinguishesPartialApplication() {
        seedBlockingSession(SessionStatus.ACTIVE_PARTIAL);
        ProfilesActivity activity = launchProfiles();
        TextView summary = activity.findViewById(R.id.session_profiles_summary);
        assertTrue(summary.getText().toString().contains("partly applied"));
    }
}

package com.devhoss.devguard.sessions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;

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
    public void noSessionShowsEmptyState() {
        SessionActivity activity = launch().get();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.session_empty_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.session_card).getVisibility());
    }
}

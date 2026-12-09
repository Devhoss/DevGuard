package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.provider.Settings;

import com.devhoss.devguard.sessions.SessionUi;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

/**
 * Replacement capture must follow the same permission policy as the empty-snapshot
 * path: no WRITE_SECURE_SETTINGS means no capture and a route to Setup.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SnapshotReplacePermissionTest {

    private static final String DB_NAME = "devguard.db";
    private static final String PREFS = "devguard_state";

    private Application application;
    private Context context;
    private ActivityController<MainActivity> controller;
    private MainActivity activity;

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
        application = RuntimeEnvironment.getApplication();
        context = application;
        context.deleteDatabase(DB_NAME);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().clear().commit();
        SessionUi.setExecutorForTesting(new DirectExecutor());
        // Deliberately no WRITE_SECURE_SETTINGS: this class tests its absence.
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 1);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_WIRELESS, 0);
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        shadowOf(alarms).setCanScheduleExactAlarms(true);
        SnapshotStore.save(context, new Snapshot(true, true, Snapshot.WIRELESS_OFF, 1000L, 1));
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
        }
        SessionUi.resetExecutorForTesting();
        context.deleteDatabase(DB_NAME);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    @Test
    public void replaceWithoutPermissionKeepsSnapshotAndOpensSetup() {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        shadowOf(Looper.getMainLooper()).idle();

        activity.findViewById(R.id.snapshot_status).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Dialog panel = ShadowDialog.getLatestDialog();
        panel.findViewById(R.id.snapshot_save).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Dialog replace = ShadowDialog.getLatestDialog();

        String before = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("snapshot", null);
        replace.findViewById(R.id.replace_confirm).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        String after = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("snapshot", null);

        assertEquals(before, after);
        assertNotNull(SnapshotStore.load(context));
        assertFalse(replace.isShowing());
        Intent next = shadowOf(activity).getNextStartedActivity();
        assertNotNull(next);
        assertEquals(SetupActivity.class.getName(), next.getComponent().getClassName());
    }
}

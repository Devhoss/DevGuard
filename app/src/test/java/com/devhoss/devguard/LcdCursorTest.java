package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Application;
import android.content.Context;
import android.graphics.Color;
import android.os.Looper;
import android.provider.Settings;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.widget.TextView;

import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.LcdCursor;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.time.Duration;

/** LCD cursor: blink timing, reduced-motion hold, pause cleanup and Home integration. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class LcdCursorTest {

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
        context.deleteDatabase("devguard.db");
        context.getSharedPreferences("devguard_state", Context.MODE_PRIVATE)
                .edit().clear().commit();
        SessionUi.setExecutorForTesting(new DirectExecutor());
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 1);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 0);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_WIRELESS, 0);
        Settings.Global.putFloat(
                context.getContentResolver(), "animator_duration_scale", 1.0f);
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        shadowOf(alarms).setCanScheduleExactAlarms(true);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
        }
        SessionUi.resetExecutorForTesting();
        context.deleteDatabase("devguard.db");
        context.getSharedPreferences("devguard_state", Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    private MainActivity launch() {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        shadowOf(Looper.getMainLooper()).idle();
        return activity;
    }

    private int cursorColor() {
        TextView mode = activity.findViewById(R.id.mode_title);
        Spanned text = (Spanned) mode.getText();
        int end = text.length();
        ForegroundColorSpan[] spans = text.getSpans(
                end - 1, end, ForegroundColorSpan.class);
        return spans.length == 0 ? -1 : spans[spans.length - 1].getForegroundColor();
    }

    @Test
    public void cursorBlinksEveryHalfSecond() {
        int ink = DgTheme.get(context).lcdInk;
        TextView view = new TextView(context);
        view.setText("DEV MODE_");
        LcdCursor cursor = new LcdCursor(view, ink);
        cursor.start();
        assertTrue(cursor.isVisible());

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(499));
        assertTrue(cursor.isVisible());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));
        assertFalse(cursor.isVisible());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        assertTrue(cursor.isVisible());
    }

    @Test
    public void cursorStopsWhenStopped() {
        TextView view = new TextView(context);
        view.setText("SAFE_");
        LcdCursor cursor = new LcdCursor(view, DgTheme.get(context).lcdInk);
        cursor.start();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        boolean visible = cursor.isVisible();

        cursor.stop();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500));
        assertEquals(visible, cursor.isVisible());
        assertFalse(cursor.isRunning());
    }

    @Test
    public void homeLcdModeLineHasTheCursor() {
        launch();
        assertNotEquals(-1, cursorColor());
    }

    @Test
    public void reducedMotionKeepsCursorSteady() {
        Settings.Global.putFloat(
                context.getContentResolver(), "animator_duration_scale", 0f);
        launch();
        int ink = DgTheme.get(context).lcdInk;
        int before = cursorColor();
        assertEquals(ink, before);

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500));
        assertEquals(ink, cursorColor());
    }

    @Test
    public void cursorStopsWhenHomePauses() {
        launch();
        int before = cursorColor();
        controller.pause();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500));
        assertEquals(before, cursorColor());
    }
}

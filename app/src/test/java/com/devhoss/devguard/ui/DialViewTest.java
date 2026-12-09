package com.devhoss.devguard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.os.Looper;
import android.provider.Settings;
import android.view.MotionEvent;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** DG-01 dial: detent hysteresis, continuous pointer, settling and the sound gate. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class DialViewTest {

    private DialView dial;
    private Activity host;
    private final List<Integer> changes = new ArrayList<>();

    @Before
    public void setUp() {
        host = Robolectric.buildActivity(Activity.class).setup().get();
        dial = new DialView(host);
        dial.setListener((index, minutes, fromUser) -> changes.add(index));
        host.setContentView(dial);
        dial.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY));
        dial.layout(0, 0, 600, 600);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private MotionEvent event(int action, float angle) {
        float rad = (float) Math.toRadians(angle);
        float r = dial.getWidth() * 0.3f;
        float x = dial.getWidth() / 2f + (float) Math.sin(rad) * r;
        float y = dial.getHeight() / 2f - (float) Math.cos(rad) * r;
        return MotionEvent.obtain(0, 0, action, x, y, 0);
    }

    private void down(float angle) {
        dial.onTouchEvent(event(MotionEvent.ACTION_DOWN, angle));
    }

    private void move(float angle) {
        dial.onTouchEvent(event(MotionEvent.ACTION_MOVE, angle));
    }

    private void up(float angle) {
        dial.onTouchEvent(event(MotionEvent.ACTION_UP, angle));
    }

    @Test
    public void forwardRotationSelectsEachDetentInOrder() {
        down(-130f);
        for (float a : new float[]{-90f, -45f, 0f, 45f, 90f, 135f}) {
            move(a);
        }
        assertEquals(4, dial.getDetentIndex());
        assertEquals(List.of(1, 2, 3, 4), changes);
    }

    @Test
    public void reverseRotationSelectsEachDetentInOrder() {
        down(130f);
        changes.clear();
        for (float a : new float[]{90f, 45f, 0f, -45f, -90f, -130f}) {
            move(a);
        }
        assertEquals(0, dial.getDetentIndex());
        assertEquals(List.of(3, 2, 1, 0), changes);
    }

    @Test
    public void noisyMovementNearBoundaryDoesNotFlicker() {
        down(-70f);
        changes.clear();
        // Boundary between detents 1 and 2 is -33.75; stay inside the hysteresis band.
        for (float a : new float[]{-34f, -35f, -34f, -36f, -35f, -33.5f, -36f}) {
            move(a);
        }
        assertEquals(1, dial.getDetentIndex());
        assertTrue("no flicker: " + changes, changes.isEmpty());

        move(-27f);
        assertEquals(2, dial.getDetentIndex());
        assertEquals(List.of(2), changes);
    }

    @Test
    public void lowerDeadZoneIsContinuousAndBounded() {
        down(120f);
        assertEquals(4, dial.getDetentIndex());
        changes.clear();
        float previous = dial.getShownAngle();
        for (float a : new float[]{150f, 170f, 179f, -179f, -170f, -150f, -130f}) {
            move(a);
            float shown = dial.getShownAngle();
            assertTrue("pointer must stay normalised: " + shown,
                    shown >= -180f && shown <= 180f);
            float step = shown - previous;
            while (step > 180f) step -= 360f;
            while (step < -180f) step += 360f;
            assertTrue("pointer must not jump: " + previous + " -> " + shown,
                    Math.abs(step) < 90f);
            previous = shown;
        }
        assertTrue("dead-zone crossing must not oscillate: " + changes,
                changes.size() <= 1);
    }

    @Test
    public void releaseSettlesOnTheSelectedDetent() {
        down(-120f);
        move(-50f);
        move(-20f);
        up(-20f);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));

        assertEquals(2, dial.getDetentIndex());
        assertEquals("must settle on the 30-minute mark",
                0f, dial.getShownAngle(), 0.01f);
    }

    @Test
    public void feedbackFiresOncePerGenuineTransition() {
        down(-130f);
        changes.clear();
        move(-90f);
        move(-92f);
        move(-88f);
        move(-27f);
        move(-30f);
        move(40f);
        assertEquals(List.of(1, 2, 3), changes);
    }

    @Test
    public void appSoundSettingIsAuthoritativeOverTheGlobalTouchSound() {
        Settings.System.putInt(
                host.getContentResolver(), Settings.System.SOUND_EFFECTS_ENABLED, 0);
        dial.setTickSound(true);
        dial.handleTickLoaded(0);
        assertTrue("global touch-sound must not gate the app tick",
                dial.shouldPlayTick());

        boolean[] unavailable = {false};
        dial.setTickUnavailableListener(() -> unavailable[0] = true);
        dial.handleTickLoaded(-1);
        assertFalse(dial.shouldPlayTick());
        assertTrue("load failure must be surfaced", unavailable[0]);

        dial.setTickSound(false);
        assertFalse(dial.shouldPlayTick());
        assertEquals(0, Settings.System.getInt(
                host.getContentResolver(), Settings.System.SOUND_EFFECTS_ENABLED, 1));
    }
}

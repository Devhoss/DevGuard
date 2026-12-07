package com.devhoss.devguard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/** DialView behavior: detents, keyboard + accessibility stepping, state save/restore. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class DialViewTest {

    private DialView dial;
    private final List<String> events = new ArrayList<>();

    @Before
    public void setUp() {
        dial = new DialView(RuntimeEnvironment.getApplication());
        dial.setListener((index, minutes, fromUser) ->
                events.add(index + ":" + minutes + ":" + fromUser));
    }

    @Test
    public void programmaticSetDetentDoesNotFireListener() {
        dial.setDetent(2, false);
        assertEquals(2, dial.getDetentIndex());
        assertEquals(30, dial.getMinutes());
        assertTrue(events.isEmpty());
        assertEquals("Timer: 30 minutes", dial.getContentDescription().toString());
    }

    @Test
    public void keyboardArrowsStepDetentAsUser() {
        dial.setDetent(1, false);
        assertTrue(dial.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT,
                new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)));
        assertEquals(2, dial.getDetentIndex());
        assertEquals(List.of("2:30:true"), events);

        assertTrue(dial.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT,
                new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)));
        assertEquals(1, dial.getDetentIndex());
        assertEquals(List.of("2:30:true", "1:15:true"), events);
    }

    @Test
    public void accessibilityScrollStepsDetent() {
        dial.setDetent(0, false);
        assertTrue(dial.performAccessibilityAction(
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
        assertEquals(1, dial.getDetentIndex());
        assertTrue(dial.performAccessibilityAction(
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
        assertEquals(2, dial.getDetentIndex());
    }

    @Test
    public void savedStateRestoresDetent() {
        dial.setDetent(3, false);
        android.os.Parcelable saved = dial.onSaveInstanceState();
        DialView restored = new DialView(RuntimeEnvironment.getApplication());
        restored.onRestoreInstanceState(saved);
        assertEquals(3, restored.getDetentIndex());
        assertEquals(60, restored.getMinutes());
    }

    @Test
    public void angleForRemainingClampsToDialRange() {
        assertEquals(-135f, DialView.angleForRemaining(0f), 0.001f);
        assertEquals(-67.5f, DialView.angleForRemaining(15f), 0.001f);
        assertEquals(135f, DialView.angleForRemaining(999f), 0.001f);
    }
}

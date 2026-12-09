package com.devhoss.devguard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.accessibility.AccessibilityNodeInfo;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/** RockerSwitchView: listener discipline, theme refresh, accessibility state. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class RockerSwitchViewTest {

    private Context context;
    private RockerSwitchView rocker;
    private final List<Boolean> events = new ArrayList<>();

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication().getApplicationContext();
        context.getSharedPreferences("devguard_state", Context.MODE_PRIVATE)
                .edit().clear().commit();
        rocker = new RockerSwitchView(context);
        rocker.setLabel("DEV OPT");
        rocker.setOnCheckedChangeListener((view, checked) -> events.add(checked));
    }

    @Test
    public void programmaticSetCheckedDoesNotFireListener() {
        rocker.setChecked(true, false);
        assertTrue(rocker.isChecked());
        assertTrue(events.isEmpty());
        rocker.setChecked(false, false);
        assertTrue(events.isEmpty());
    }

    @Test
    public void performClickTogglesAndFiresListenerOncePerTap() {
        rocker.performClick();
        assertTrue(rocker.isChecked());
        assertEquals(List.of(true), events);
        rocker.performClick();
        assertFalse(rocker.isChecked());
        assertEquals(List.of(true, false), events);
    }

    @Test
    public void applyThemePreservesCheckedState() {
        rocker.setChecked(true, false);
        DgTheme.setMode(context, DgTheme.DARK);
        rocker.applyTheme();
        assertTrue(rocker.isChecked());
        DgTheme.setMode(context, DgTheme.LIGHT);
        rocker.applyTheme();
        assertTrue(rocker.isChecked());
    }

    @Test
    public void disabledRockerDoesNotToggleOrNotify() {
        rocker.setEnabled(false);
        assertFalse(rocker.performClick());
        assertFalse(rocker.isChecked());
        assertTrue(events.isEmpty());
    }

    @Test
    public void accessibilityNodeInfoReflectsSwitchState() {
        rocker.setChecked(true, false);
        AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
        rocker.onInitializeAccessibilityNodeInfo(info);
        assertEquals("android.widget.Switch", info.getClassName().toString());
        assertTrue(info.isCheckable());
        assertTrue(info.isChecked());
        info.recycle();
    }
}

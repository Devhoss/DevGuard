package com.devhoss.devguard.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.provider.Settings;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Motion.enabled mirrors the system animator-duration scale. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class MotionTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication().getApplicationContext();
    }

    @Test
    public void disabledWhenAnimatorScaleIsZero() {
        Settings.Global.putFloat(context.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
        assertFalse(Motion.enabled(context));
    }

    @Test
    public void enabledWhenAnimatorScaleIsPositive() {
        Settings.Global.putFloat(context.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        assertTrue(Motion.enabled(context));
    }
}

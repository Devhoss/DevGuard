package com.devhoss.devguard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.devhoss.devguard.ThemeHelper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** DgTheme must share the app's authoritative ThemeHelper preference (no second pref). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class DgThemeTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication().getApplicationContext();
        context.getSharedPreferences("devguard_state", Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    @Test
    public void modeDefaultsToSystem() {
        assertEquals(DgTheme.SYSTEM, DgTheme.getMode(context));
        assertEquals(ThemeHelper.MODE_SYSTEM, ThemeHelper.getMode(context));
    }

    @Test
    public void setModeDelegatesToThemeHelperPreference() {
        DgTheme.setMode(context, DgTheme.DARK);
        assertEquals(ThemeHelper.MODE_DARK, ThemeHelper.getMode(context));
        int raw = context.getSharedPreferences("devguard_state", Context.MODE_PRIVATE)
                .getInt("theme_mode", -1);
        assertEquals(2, raw);
        assertTrue(DgTheme.isDark(context));
    }

    @Test
    public void themeHelperWriteIsVisibleToDgTheme() {
        ThemeHelper.setMode(context, ThemeHelper.MODE_LIGHT);
        assertEquals(DgTheme.LIGHT, DgTheme.getMode(context));
        assertFalse(DgTheme.isDark(context));
        assertFalse(DgTheme.get(context).dark);
    }

    @Test
    public void darkAndLightTokensDiffer() {
        ThemeHelper.setMode(context, ThemeHelper.MODE_LIGHT);
        int lightBg = DgTheme.get(context).bgTop;
        ThemeHelper.setMode(context, ThemeHelper.MODE_DARK);
        assertTrue(DgTheme.get(context).dark);
        assertTrue(DgTheme.get(context).bgTop != lightBg);
    }
}

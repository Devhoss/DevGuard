package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import android.content.Context;
import android.service.quicksettings.Tile;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Quick Settings: the glyph, subtitle and state description always agree with the mode. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SettingsTileServiceTest {

    @Test
    public void devModeUsesDevGlyphAndCopy() {
        Context context = RuntimeEnvironment.getApplication();
        assertEquals(Tile.STATE_ACTIVE, SettingsTileService.stateFor(true));
        assertEquals(R.drawable.ic_qs_dev, SettingsTileService.iconFor(true));
        assertEquals("Development Mode",
                context.getString(SettingsTileService.subtitleFor(true)));
        assertEquals("Developer options on",
                context.getString(SettingsTileService.stateDescriptionFor(true)));
    }

    @Test
    public void safeModeUsesSafeGlyphAndCopy() {
        Context context = RuntimeEnvironment.getApplication();
        assertEquals(Tile.STATE_INACTIVE, SettingsTileService.stateFor(false));
        assertEquals(R.drawable.ic_qs_safe, SettingsTileService.iconFor(false));
        assertEquals("Safe Mode",
                context.getString(SettingsTileService.subtitleFor(false)));
        assertEquals("Developer options off",
                context.getString(SettingsTileService.stateDescriptionFor(false)));
    }

    @Test
    public void modesNeverShareGlyphOrCopy() {
        assertNotEquals(SettingsTileService.stateFor(true), SettingsTileService.stateFor(false));
        assertNotEquals(SettingsTileService.iconFor(true), SettingsTileService.iconFor(false));
        assertNotEquals(SettingsTileService.subtitleFor(true), SettingsTileService.subtitleFor(false));
        assertNotEquals(SettingsTileService.stateDescriptionFor(true),
                SettingsTileService.stateDescriptionFor(false));
    }
}

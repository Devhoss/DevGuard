package com.devhoss.devguard.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SettingRegistryTest {

    @Test
    public void registryContainsExactlyTheSixAllowlistedSettings() {
        assertEquals(6, SettingRegistry.all().size());
        assertEquals(SettingId.DEVELOPER_OPTIONS, SettingRegistry.all().get(0));
        assertEquals(SettingId.USB_DEBUGGING, SettingRegistry.all().get(1));
        assertEquals(SettingId.WIRELESS_DEBUGGING, SettingRegistry.all().get(2));
        assertEquals(SettingId.WINDOW_ANIMATION_SCALE, SettingRegistry.all().get(3));
        assertEquals(SettingId.TRANSITION_ANIMATION_SCALE, SettingRegistry.all().get(4));
        assertEquals(SettingId.ANIMATOR_DURATION_SCALE, SettingRegistry.all().get(5));
    }

    @Test
    public void androidKeysMatchPlatformSettingNames() {
        assertEquals("development_settings_enabled",
                SettingId.DEVELOPER_OPTIONS.androidKey());
        assertEquals("adb_enabled", SettingId.USB_DEBUGGING.androidKey());
        assertEquals("adb_wifi_enabled", SettingId.WIRELESS_DEBUGGING.androidKey());
        assertEquals("window_animation_scale",
                SettingId.WINDOW_ANIMATION_SCALE.androidKey());
        assertEquals("transition_animation_scale",
                SettingId.TRANSITION_ANIMATION_SCALE.androidKey());
        assertEquals("animator_duration_scale",
                SettingId.ANIMATOR_DURATION_SCALE.androidKey());
    }

    @Test
    public void unknownIdsAndKeysResolveToNull() {
        assertNull(SettingRegistry.fromStableId("adb_enabled"));
        assertNull(SettingRegistry.fromStableId("SOME_OTHER_SETTING"));
        assertNull(SettingRegistry.fromStableId(null));
        assertNull(SettingRegistry.fromAndroidKey("DEVELOPER_OPTIONS"));
        assertNull(SettingRegistry.fromAndroidKey("arbitrary_key_from_json"));
        assertNull(SettingRegistry.fromAndroidKey(null));
        assertEquals(SettingId.USB_DEBUGGING, SettingRegistry.fromAndroidKey("adb_enabled"));
    }

    @Test
    public void wirelessDebuggingRequiresApi30() {
        assertTrue(SettingId.DEVELOPER_OPTIONS.isSupportedAt(26));
        assertTrue(!SettingId.WIRELESS_DEBUGGING.isSupportedAt(29));
        assertTrue(SettingId.WIRELESS_DEBUGGING.isSupportedAt(30));
        assertTrue(SettingRegistry.isSupportedAt(SettingId.WINDOW_ANIMATION_SCALE, 26));
    }

    @Test
    public void typesAreBooleanForDebuggingAndFloatForScales() {
        assertEquals(SettingValue.Kind.BOOLEAN, SettingId.DEVELOPER_OPTIONS.type());
        assertEquals(SettingValue.Kind.BOOLEAN, SettingId.USB_DEBUGGING.type());
        assertEquals(SettingValue.Kind.BOOLEAN, SettingId.WIRELESS_DEBUGGING.type());
        assertEquals(SettingValue.Kind.FLOAT, SettingId.WINDOW_ANIMATION_SCALE.type());
        assertEquals(SettingValue.Kind.FLOAT, SettingId.TRANSITION_ANIMATION_SCALE.type());
        assertEquals(SettingValue.Kind.FLOAT, SettingId.ANIMATOR_DURATION_SCALE.type());
    }
}

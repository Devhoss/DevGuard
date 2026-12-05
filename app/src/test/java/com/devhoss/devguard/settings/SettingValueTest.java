package com.devhoss.devguard.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SettingValueTest {

    @Test
    public void booleanValueRoundTrips() {
        SettingValue on = SettingValue.ofBoolean(true);
        assertEquals(SettingValue.Kind.BOOLEAN, on.kind());
        assertTrue(on.asBoolean());
        assertFalse(SettingValue.ofBoolean(false).asBoolean());
    }

    @Test
    public void floatValueRoundTrips() {
        assertEquals(0.5f, SettingValue.ofFloat(0.5f).asFloat(), 0.0f);
        assertEquals(0.0f, SettingValue.ofFloat(0.0f).asFloat(), 0.0f);
        assertEquals(SettingValue.MAX_SCALE,
                SettingValue.ofFloat(SettingValue.MAX_SCALE).asFloat(), 0.0f);
    }

    @Test
    public void invalidScalesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> SettingValue.ofFloat(-0.1f));
        assertThrows(IllegalArgumentException.class,
                () -> SettingValue.ofFloat(SettingValue.MAX_SCALE + 0.1f));
        assertThrows(IllegalArgumentException.class, () -> SettingValue.ofFloat(Float.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> SettingValue.ofFloat(Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> SettingValue.ofFloat(Float.NEGATIVE_INFINITY));
    }

    @Test
    public void wrongKindAccessThrows() {
        assertThrows(IllegalStateException.class, () -> SettingValue.ofBoolean(true).asFloat());
        assertThrows(IllegalStateException.class, () -> SettingValue.ofFloat(1.0f).asBoolean());
    }

    @Test
    public void equalityIsExactAndTyped() {
        assertEquals(SettingValue.ofBoolean(true), SettingValue.ofBoolean(true));
        assertEquals(SettingValue.ofFloat(0.5f), SettingValue.ofFloat(0.5f));
        assertFalse(SettingValue.ofBoolean(true).equals(SettingValue.ofBoolean(false)));
        assertFalse(SettingValue.ofBoolean(true).equals(SettingValue.ofFloat(1.0f)));
        assertFalse(SettingValue.ofFloat(0.5f).equals(SettingValue.ofFloat(0.25f)));
    }

    @Test
    public void matchesUsesToleranceForFloatsOnly() {
        SettingValue scale = SettingValue.ofFloat(0.5f);
        assertTrue(scale.matches(SettingValue.ofFloat(0.5005f), 0.001f));
        assertFalse(scale.matches(SettingValue.ofFloat(0.51f), 0.001f));
        assertFalse(scale.matches(SettingValue.ofBoolean(true), 0.001f));
        assertTrue(SettingValue.ofBoolean(true)
                .matches(SettingValue.ofBoolean(true), 0.0f));
    }
}

package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * Pins the raw-value interpretation behind {@link DevSettings#readBooleanSetting}: only
 * 1 and 0 are booleans; every other stored integer is unknown (null), and a stored 0 is a
 * real false, distinguishable from that null. The missing-key branch (throwing
 * {@code getInt} overload mapped to null) is a thin adapter over this mapping; exercising
 * it needs a Settings provider (device or shadow), which this branch deliberately does
 * not pull in — Robolectric arrives with PR 3.
 */
public class DevSettingsBooleanTest {

    @Test
    public void oneIsTrue() {
        assertEquals(Boolean.TRUE, DevSettings.booleanSettingValue(1));
    }

    @Test
    public void zeroIsFalseNotUnknown() {
        Boolean value = DevSettings.booleanSettingValue(0);
        assertNotNull(value);
        assertEquals(Boolean.FALSE, value);
    }

    @Test
    public void positiveValuesOtherThanOneAreUnknown() {
        assertNull(DevSettings.booleanSettingValue(2));
        assertNull(DevSettings.booleanSettingValue(Integer.MAX_VALUE));
    }

    @Test
    public void negativeValuesAreUnknown() {
        assertNull(DevSettings.booleanSettingValue(-1));
        assertNull(DevSettings.booleanSettingValue(Integer.MIN_VALUE));
    }
}

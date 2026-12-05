package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import com.devhoss.devguard.settings.SettingValue;

import org.junit.Test;

/**
 * Pins non-preset animation-scale preservation: a stored or device-read value such as
 * 0.75 must survive an editor open/save round-trip bit-exactly instead of collapsing to
 * "Leave unchanged" (or to the nearest preset).
 */
public class ScaleOptionsTest {

    @Test
    public void noInitialValueOffersPresetsOnly() {
        float[] options = ScaleOptions.optionsFor(null);
        assertArrayEquals(ScaleOptions.PRESETS, options, 0.0f);
        assertEquals(0, ScaleOptions.selectionFor(options, null));
    }

    @Test
    public void presetValueReusesPresetSlot() {
        SettingValue initial = SettingValue.ofFloat(0.5f);
        float[] options = ScaleOptions.optionsFor(initial);
        assertEquals(ScaleOptions.PRESETS.length, options.length);
        assertEquals(2, ScaleOptions.selectionFor(options, initial));
        assertEquals(0.5f, ScaleOptions.valueAt(options, 2), 0.0f);
    }

    @Test
    public void nonPresetValue075SurvivesRoundTrip() {
        SettingValue initial = SettingValue.ofFloat(0.75f);
        float[] options = ScaleOptions.optionsFor(initial);
        assertArrayEquals(
                new float[]{0.0f, 0.5f, 0.75f, 1.0f, 1.5f, 2.0f}, options, 0.0f);
        int selection = ScaleOptions.selectionFor(options, initial);
        assertEquals(3, selection);
        assertEquals(
                Float.floatToIntBits(0.75f),
                Float.floatToIntBits(ScaleOptions.valueAt(options, selection)));
    }

    @Test
    public void arbitraryValueBelowPresetsIsInsertedInOrder() {
        SettingValue initial = SettingValue.ofFloat(0.25f);
        float[] options = ScaleOptions.optionsFor(initial);
        assertEquals(2, ScaleOptions.selectionFor(options, initial));
        assertEquals(0.25f, ScaleOptions.valueAt(options, 2), 0.0f);
    }

    @Test
    public void arbitraryValueAbovePresetsIsAppended() {
        SettingValue initial = SettingValue.ofFloat(3.0f);
        float[] options = ScaleOptions.optionsFor(initial);
        assertEquals(ScaleOptions.PRESETS.length + 1, options.length);
        int selection = ScaleOptions.selectionFor(options, initial);
        assertEquals(options.length, selection);
        assertEquals(3.0f, ScaleOptions.valueAt(options, selection), 0.0f);
    }

    @Test
    public void formatScaleShowsArbitraryValuesExactly() {
        assertEquals("0.75\u00D7", ProfileUi.formatScale(0.75f));
        assertEquals("0.5\u00D7", ProfileUi.formatScale(0.5f));
        assertEquals("2\u00D7", ProfileUi.formatScale(2.0f));
    }
}

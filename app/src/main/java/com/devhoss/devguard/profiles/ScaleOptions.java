package com.devhoss.devguard.profiles;

import com.devhoss.devguard.settings.SettingValue;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure spinner-option logic for animation-scale fields.
 *
 * <p>The editor offers the usual presets, but a profile (or a Save-current capture) may
 * legitimately hold any valid scale such as 0.75. That existing value is inserted into
 * the options in sorted position instead of being silently dropped to "Leave unchanged"
 * on save. Matching is bit-exact: preset-equal values reuse the preset slot, everything
 * else round-trips through its own slot unchanged.</p>
 */
final class ScaleOptions {

    static final float[] PRESETS = {0.0f, 0.5f, 1.0f, 1.5f, 2.0f};

    private ScaleOptions() {
    }

    /** Spinner values for one field: presets, plus the initial value if it is not one. */
    static float[] optionsFor(SettingValue initial) {
        List<Float> options = new ArrayList<>();
        for (float preset : PRESETS) {
            options.add(preset);
        }
        if (initial != null && initial.kind() == SettingValue.Kind.FLOAT) {
            float raw = initial.asFloat();
            if (!contains(options, raw)) {
                int insertAt = 0;
                while (insertAt < options.size()
                        && Float.compare(options.get(insertAt), raw) < 0) {
                    insertAt++;
                }
                options.add(insertAt, raw);
            }
        }
        float[] result = new float[options.size()];
        for (int i = 0; i < options.size(); i++) {
            result[i] = options.get(i);
        }
        return result;
    }

    /**
     * Spinner position for an initial value: 0 is "Leave unchanged", otherwise
     * {@code 1 + index} into {@link #optionsFor} values. Returns 0 only when the config
     * does not request the setting.
     */
    static int selectionFor(float[] options, SettingValue initial) {
        if (initial == null || initial.kind() != SettingValue.Kind.FLOAT) {
            return 0;
        }
        float raw = initial.asFloat();
        for (int i = 0; i < options.length; i++) {
            if (Float.compare(options[i], raw) == 0) {
                return i + 1;
            }
        }
        return 0;
    }

    /** The exact stored value for a spinner position greater than 0. */
    static float valueAt(float[] options, int position) {
        return options[position - 1];
    }

    private static boolean contains(List<Float> options, float raw) {
        for (float option : options) {
            if (Float.compare(option, raw) == 0) {
                return true;
            }
        }
        return false;
    }
}

package com.devhoss.devguard.ui;

import android.content.Context;
import android.provider.Settings;

/** Tiny helper: true unless the user turned animations off (Developer options / Remove animations). */
public final class Motion {
    private Motion() {}

    public static boolean enabled(Context c) {
        try {
            return Settings.Global.getFloat(c.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
        } catch (Throwable t) {
            return true;
        }
    }
}

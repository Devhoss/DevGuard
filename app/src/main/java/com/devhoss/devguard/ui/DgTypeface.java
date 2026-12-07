package com.devhoss.devguard.ui;

import android.content.Context;
import android.graphics.Typeface;

import com.devhoss.devguard.R;

/** Bundled DG-01 typefaces: Space Mono for silkscreen text, VT323 for LCD content. */
public final class DgTypeface {

    private static Typeface mono;
    private static Typeface monoBold;
    private static Typeface lcd;

    private DgTypeface() {
    }

    public static Typeface mono(Context context) {
        if (mono == null) {
            mono = context.getResources().getFont(R.font.space_mono_regular);
        }
        return mono;
    }

    public static Typeface monoBold(Context context) {
        if (monoBold == null) {
            monoBold = context.getResources().getFont(R.font.space_mono_bold);
        }
        return monoBold;
    }

    public static Typeface lcd(Context context) {
        if (lcd == null) {
            lcd = context.getResources().getFont(R.font.vt323);
        }
        return lcd;
    }
}

package com.devhoss.devguard.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.Window;

import com.devhoss.devguard.ThemeHelper;

/**
 * Single source of truth for the DG-01 look. Every surface in the app is custom-drawn from these
 * tokens, so no values-night resources are needed: SYSTEM follows uiMode, LIGHT/DARK force a mode.
 * After setMode(), call activity.recreate().
 */
public final class DgTheme {
    public static final int SYSTEM = 0, LIGHT = 1, DARK = 2;

    // Shared across both themes
    public static final int ACCENT = 0xFFFF5A1F;
    public static final int ACCENT_EDGE = 0xFFA83A0E;
    public static final int ACCENT_INK = 0xFF1A0A04;
    public static final int WARN = 0xFFFFB020;
    public static final int DANGER = 0xFFC2410C;

    public static final class Tokens {
        public boolean dark;
        public int bgTop, bgBottom, ink, muted;
        public int lcd, lcdInk;
        public int panelTop, panelBottom, border, highlight, shadow;
        public int led, trackTop, trackBottom, knobTop, knobBottom;
        public int buttonBg, buttonInk, buttonEdge;
    }

    private static final Tokens LIGHT_T = light(), DARK_T = dark();

    private static Tokens light() {
        Tokens t = new Tokens();
        t.dark = false;
        t.bgTop = 0xFFF4F1EA; t.bgBottom = 0xFFE0DBD0;
        t.ink = 0xFF22221F; t.muted = 0xFF6B675D;
        t.lcd = 0xFFBFCCA6; t.lcdInk = 0xFF1E2A18;
        t.panelTop = 0xFFF8F5EF; t.panelBottom = 0xFFECE7DD;
        t.border = 0xFFCDC6B6; t.highlight = 0xFFFFFFFF; t.shadow = 0x293C321E;
        t.led = 0xFFC9C3B5; t.trackTop = 0xFFCBC5B6; t.trackBottom = 0xFFDCD7CA;
        t.knobTop = 0xFF41413C; t.knobBottom = 0xFF1C1C19;
        t.buttonBg = 0xFF22221F; t.buttonInk = 0xFFF2EFE8; t.buttonEdge = 0xFF000000;
        return t;
    }

    private static Tokens dark() {
        Tokens t = new Tokens();
        t.dark = true;
        t.bgTop = 0xFF23262B; t.bgBottom = 0xFF0E1012;
        t.ink = 0xFFECE9E1; t.muted = 0xFF9A978C;
        t.lcd = 0xFF1D2A1C; t.lcdInk = 0xFF8FE06F;
        t.panelTop = 0xFF2B2E33; t.panelBottom = 0xFF212429;
        t.border = 0xFF3A3E45; t.highlight = 0x12FFFFFF; t.shadow = 0x80000000;
        t.led = 0xFF3A3D43; t.trackTop = 0xFF121417; t.trackBottom = 0xFF1A1D21;
        t.knobTop = 0xFF6D7076; t.knobBottom = 0xFF46494F;
        t.buttonBg = 0xFFECE9E1; t.buttonInk = 0xFF15171A; t.buttonEdge = 0xFF8E8B82;
        return t;
    }

    private DgTheme() {}

    // ---- resolution -------------------------------------------------------------------------

    /** Mode is owned by the app's existing ThemeHelper preference (devguard_state/theme_mode). */
    public static int getMode(Context c) {
        return ThemeHelper.getMode(c);
    }

    public static void setMode(Context c, int mode) {
        ThemeHelper.setMode(c, mode);
    }

    public static boolean isDark(Context c) {
        int m = getMode(c);
        if (m == DARK) return true;
        if (m == LIGHT) return false;
        int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    public static Tokens get(Context c) {
        return isDark(c) ? DARK_T : LIGHT_T;
    }

    // ---- helpers ----------------------------------------------------------------------------

    public static float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    /** Accent for text: the board orange fails contrast on cream, so light mode uses a darker edge. */
    public static int accentText(Context c) {
        return isDark(c) ? 0xFFFF8A5C : 0xFFA83A0E;
    }

    /** Screen background (vertical gradient approximation of the mockup's soft glow). */
    public static Drawable background(Context c) {
        Tokens t = get(c);
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{t.bgTop, t.bgBottom});
    }

    /** Call from onCreate (before or after setContentView) and again after recreate(). */
    public static void applyToWindow(Activity a) {
        Tokens t = get(a);
        Window w = a.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(t.bgBottom));
        w.setStatusBarColor(t.bgTop);
        w.setNavigationBarColor(t.bgBottom);
        View d = w.getDecorView();
        int f = d.getSystemUiVisibility();
        f = t.dark ? (f & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                   : (f | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        f = t.dark ? (f & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
                   : (f | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        d.setSystemUiVisibility(f);
    }
}

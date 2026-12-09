package com.devhoss.devguard.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

/**
 * The chunky bottom-edge button. Normal: face sits 5dp above its edge. Pressed: face drops 3dp
 * (edge shows only 2dp). Primary faces are ink/accent; secondary faces use the panel gradient.
 */
public final class HardButton {
    private HardButton() {}

    public static Drawable create(Context c, boolean accent) {
        DgTheme.Tokens t = DgTheme.get(c);
        int face = accent ? DgTheme.ACCENT : t.buttonBg;
        int edge = accent ? DgTheme.ACCENT_EDGE : t.buttonEdge;
        float r = DgTheme.dp(c, 18);
        int up = (int) DgTheme.dp(c, 5), down = (int) DgTheme.dp(c, 2), drop = (int) DgTheme.dp(c, 3);
        GradientDrawable faceDrawable = new GradientDrawable();
        faceDrawable.setColor(face);
        faceDrawable.setCornerRadius(r);

        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed},
                layers(faceDrawable, edge, r, drop, down));
        s.addState(new int[]{}, layers(faceDrawable, edge, r, 0, up));
        return s;
    }

    /** Panel-face hard button for secondary console actions (+15, select, cancel, restore). */
    public static Drawable createSecondary(Context c) {
        DgTheme.Tokens t = DgTheme.get(c);
        float r = DgTheme.dp(c, 18);
        int up = (int) DgTheme.dp(c, 5), down = (int) DgTheme.dp(c, 2), drop = (int) DgTheme.dp(c, 3);
        GradientDrawable face = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{t.panelTop, t.panelBottom});
        face.setCornerRadius(r);

        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed},
                layers(face, t.border, r, drop, down));
        s.addState(new int[]{}, layers(face, t.border, r, 0, up));
        return s;
    }

    public static int textColor(Context c, boolean accent) {
        return accent ? DgTheme.ACCENT_INK : DgTheme.get(c).buttonInk;
    }

    public static int secondaryTextColor(Context c) {
        return DgTheme.get(c).ink;
    }

    private static Drawable layers(int face, int edge, float r, int top, int bottom) {
        GradientDrawable f = new GradientDrawable();
        f.setColor(face);
        f.setCornerRadius(r);
        return layers(f, edge, r, top, bottom);
    }

    private static Drawable layers(Drawable face, int edge, float r, int top, int bottom) {
        GradientDrawable e = new GradientDrawable();
        e.setColor(edge);
        e.setCornerRadius(r);
        LayerDrawable l = new LayerDrawable(new Drawable[]{e, face});
        l.setLayerInset(1, 0, top, 0, bottom);
        return l;
    }
}

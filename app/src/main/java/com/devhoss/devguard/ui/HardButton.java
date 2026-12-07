package com.devhoss.devguard.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

/**
 * The chunky bottom-edge button. Normal: face sits 5dp above its edge. Pressed: face drops 3dp
 * (edge shows only 2dp). Usage:
 *   button.setBackground(HardButton.create(ctx, false));
 *   button.setTextColor(HardButton.textColor(ctx, false));
 * Pass accent=true for the orange primary action (Enter Dev Mode, Start session).
 */
public final class HardButton {
    private HardButton() {}

    public static Drawable create(Context c, boolean accent) {
        DgTheme.Tokens t = DgTheme.get(c);
        int face = accent ? DgTheme.ACCENT : t.buttonBg;
        int edge = accent ? DgTheme.ACCENT_EDGE : t.buttonEdge;
        float r = DgTheme.dp(c, 18);
        int up = (int) DgTheme.dp(c, 5), down = (int) DgTheme.dp(c, 2), drop = (int) DgTheme.dp(c, 3);

        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, layers(face, edge, r, drop, down));
        s.addState(new int[]{}, layers(face, edge, r, 0, up));
        return s;
    }

    public static int textColor(Context c, boolean accent) {
        return accent ? DgTheme.ACCENT_INK : DgTheme.get(c).buttonInk;
    }

    private static Drawable layers(int face, int edge, float r, int top, int bottom) {
        GradientDrawable e = new GradientDrawable();
        e.setColor(edge);
        e.setCornerRadius(r);
        GradientDrawable f = new GradientDrawable();
        f.setColor(face);
        f.setCornerRadius(r);
        LayerDrawable l = new LayerDrawable(new Drawable[]{e, f});
        l.setLayerInset(1, 0, top, 0, bottom);
        return l;
    }
}

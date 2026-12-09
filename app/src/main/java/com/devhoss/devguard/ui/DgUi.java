package com.devhoss.devguard.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.TextView;

/** Shared DG-01 surface styling for app screens (panels, hard buttons, LCD, icon keys). */
public final class DgUi {

    private DgUi() {
    }

    public static void root(View view) {
        view.setBackground(DgTheme.background(view.getContext()));
    }

    public static void panel(View view) {
        panel(view, false);
    }

    public static void panel(View view, boolean screws) {
        view.setBackground(new PanelDrawable(view.getContext(), screws));
        view.setElevation(DgTheme.dp(view.getContext(), 6));
    }

    public static void lcd(View view) {
        view.setBackground(new LcdDrawable(view.getContext()));
    }

    /** Badge-sized LCD with a slimmer bezel, for the setup step numbers. */
    public static void lcdBadge(View view) {
        view.setBackground(new LcdDrawable(view.getContext(), true));
    }

    /** The 44/48 dp square key used in headers and compact control rows. */
    public static void iconButton(View view) {
        Context c = view.getContext();
        DgTheme.Tokens t = DgTheme.get(c);
        GradientDrawable shape = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{t.panelTop, t.panelBottom});
        shape.setCornerRadius(DgTheme.dp(c, 12));
        shape.setStroke(Math.max(1, (int) DgTheme.dp(c, 1)), t.border);
        view.setBackground(shape);
        view.setElevation(DgTheme.dp(c, 3));
    }

    public static void hardButton(TextView view, boolean accent) {
        view.setBackground(HardButton.create(view.getContext(), accent));
        view.setTextColor(HardButton.textColor(view.getContext(), accent));
    }

    public static void led(View view, int color) {
        GradientDrawable led = new GradientDrawable();
        led.setShape(GradientDrawable.OVAL);
        led.setColor(color);
        view.setBackground(led);
        // Remember the colour so tests can assert the real indicator, not a label.
        view.setTag(color);
    }

    public static void softButton(TextView view) {
        view.setBackground(HardButton.createSecondary(view.getContext()));
        view.setTextColor(HardButton.secondaryTextColor(view.getContext()));
    }
}

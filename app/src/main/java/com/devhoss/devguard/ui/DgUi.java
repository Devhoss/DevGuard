package com.devhoss.devguard.ui;

import android.view.View;
import android.widget.TextView;

/** Shared DG-01 surface styling for app screens (panels, hard buttons, root gradient). */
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

    public static void hardButton(TextView view, boolean accent) {
        view.setBackground(HardButton.create(view.getContext(), accent));
        view.setTextColor(HardButton.textColor(view.getContext(), accent));
    }
}

package com.devhoss.devguard.ui;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.widget.TextView;

/**
 * Blinking terminal cursor for the LCD mode line. The DG-01 board shows the trailing
 * underscore of the mode text blinking on a 1s step cycle rather than travelling
 * sideways, so the cursor is a span over that character: the status text itself is
 * never changed. Motion.disabled holds it steadily visible.
 */
public final class LcdCursor {

    private static final long HALF_PERIOD_MS = 500L;

    private final TextView view;
    private final int inkColor;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean visible = true;
    private boolean running;

    private final Runnable blink = new Runnable() {
        @Override
        public void run() {
            visible = !visible;
            applyToText();
            if (running) {
                handler.postDelayed(this, HALF_PERIOD_MS);
            }
        }
    };

    public LcdCursor(TextView view, int inkColor) {
        this.view = view;
        this.inkColor = inkColor;
    }

    /** Starts blinking, or holds the cursor steady when motion is disabled. */
    public void start() {
        stop();
        if (!Motion.enabled(view.getContext())) {
            visible = true;
            applyToText();
            return;
        }
        running = true;
        handler.postDelayed(blink, HALF_PERIOD_MS);
    }

    public void stop() {
        running = false;
        handler.removeCallbacks(blink);
    }

    /** Re-applies the cursor to the current text; call after changing it. */
    public void applyToText() {
        CharSequence text = view.getText();
        if (text == null || text.length() == 0
                || text.charAt(text.length() - 1) != '_') {
            return;
        }
        // toString() drops the previous cursor span instead of copying it forward.
        SpannableString cursor = new SpannableString(text.toString());
        cursor.setSpan(
                new ForegroundColorSpan(visible ? inkColor : Color.TRANSPARENT),
                text.length() - 1,
                text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.setText(cursor);
    }

    public boolean isVisible() {
        return visible;
    }

    public boolean isRunning() {
        return running;
    }
}

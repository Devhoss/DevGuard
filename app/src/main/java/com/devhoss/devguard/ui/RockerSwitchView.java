package com.devhoss.devguard.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.OvershootInterpolator;
import android.widget.Checkable;

/**
 * Vertical rocker: LED on top (pulses while ON), a recessed track with a springy knob, then the
 * silkscreen label and ON/OFF text. Taps toggle it. The listener fires only for user toggles, so
 * setChecked() is safe to call from your state-sync code without feedback loops.
 */
public class RockerSwitchView extends View implements Checkable {

    public interface OnCheckedChangeListener {
        void onCheckedChanged(RockerSwitchView view, boolean isChecked);
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF(), k = new RectF();
    private final Path clip = new Path();
    private final Matrix m = new Matrix();
    private final float d;

    private DgTheme.Tokens t;
    private String label = "";
    private boolean checked;
    private float pos = 1f;      // 0 = ON (knob up) ... 1 = OFF (knob down)
    private float glow = 0.5f;   // 0..1 LED pulse phase
    private ValueAnimator move, pulse;
    private Shader trackShade, trackInset, knobShade;
    private OnCheckedChangeListener listener;

    public RockerSwitchView(Context c) { this(c, null); }
    public RockerSwitchView(Context c, AttributeSet a) { this(c, a, 0); }
    public RockerSwitchView(Context c, AttributeSet a, int s) {
        super(c, a, s);
        d = c.getResources().getDisplayMetrics().density;
        t = DgTheme.get(c);
        text.setTypeface(DgTypeface.monoBold(c));
        text.setTextAlign(Paint.Align.CENTER);
        float fontScale = d > 0
                ? c.getResources().getDisplayMetrics().scaledDensity / d
                : 1f;
        text.setTextSize(10f * d * fontScale);
        text.setLetterSpacing(0.1f);
        setClickable(true);
        setFocusable(true);
    }

    // ---- public API -------------------------------------------------------------------------

    public void setLabel(String l) { label = l == null ? "" : l; setContentDescription(l); invalidate(); }
    public void setOnCheckedChangeListener(OnCheckedChangeListener l) { listener = l; }

    @Override public boolean isChecked() { return checked; }
    @Override public void setChecked(boolean c) { setChecked(c, false); }
    @Override public void toggle() { setChecked(!checked, true); }

    public void setChecked(boolean c, boolean animate) {
        checked = c;
        float to = c ? 0f : 1f;
        if (move != null) move.cancel();
        if (animate && Motion.enabled(getContext())) {
            move = ValueAnimator.ofFloat(pos, to);
            move.setDuration(220);
            move.setInterpolator(new OvershootInterpolator(1.5f));
            move.addUpdateListener(a -> { pos = (Float) a.getAnimatedValue(); invalidate(); });
            move.start();
        } else {
            pos = to;
        }
        updatePulse();
        invalidate();
    }

    public void applyTheme() {
        t = DgTheme.get(getContext());
        // Cached track/knob gradients are token-derived: rebuild them now, not only
        // on the next size change, or a mid-life theme swap leaves stale colors.
        if (getWidth() > 0 && getHeight() > 0) {
            onSizeChanged(getWidth(), getHeight(), getWidth(), getHeight());
        }
        invalidate();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.55f);
    }

    @Override
    public boolean performClick() {
        if (!isEnabled()) {
            return false;
        }
        setChecked(!checked, true);
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        announceForAccessibility((label.isEmpty() ? "" : label + ": ")
                + (checked ? "On" : "Off"));
        if (listener != null) listener.onCheckedChanged(this, checked);
        return super.performClick();
    }

    @Override
    public void setPressed(boolean pressed) {
        super.setPressed(pressed);
        invalidate();
    }

    // ---- layout & drawing -------------------------------------------------------------------

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(resolveSize((int) (72 * d), wSpec), resolveSize((int) (152 * d), hSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float cx = w / 2f, top = 20 * d, tw = 52 * d, th = 96 * d;
        trackShade = new LinearGradient(0, top, 0, top + th, t.trackTop, t.trackBottom, Shader.TileMode.CLAMP);
        trackInset = new LinearGradient(0, top, 0, top + 7 * d, 0x4D000000, 0x00000000, Shader.TileMode.CLAMP);
        knobShade = new LinearGradient(0, 0, 0, 44 * d, t.knobTop, t.knobBottom, Shader.TileMode.CLAMP);
        r.set(cx - tw / 2f, top, cx + tw / 2f, top + th);
        clip.reset();
        clip.addRoundRect(r, 14 * d, 14 * d, Path.Direction.CW);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        applyTheme();
        onSizeChanged(getWidth(), getHeight(), 0, 0);   // rebuild shaders with current tokens
        updatePulse();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (pulse != null) pulse.cancel();
        if (move != null) move.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == View.VISIBLE) {
            updatePulse();
        } else if (pulse != null) {
            pulse.cancel();
            glow = 0.5f;
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f;
        float top = 20 * d, tw = 52 * d, th = 96 * d;

        // LED (kept fully inside the view: glow radius must not exceed ledY)
        float ledY = 11 * d, lr = 6 * d;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        if (checked) {
            p.setColor(DgTheme.ACCENT);
            p.setAlpha((int) (40 + 70 * glow));
            c.drawCircle(cx, ledY, lr + 2 * d + 2 * d * glow, p);
            p.setColor(DgTheme.ACCENT);
            p.setAlpha(110);
            c.drawCircle(cx, ledY, lr + 1.5f * d, p);
            p.setColor(DgTheme.ACCENT);
            c.drawCircle(cx, ledY, lr, p);
        } else {
            p.setColor(t.led);
            c.drawCircle(cx, ledY, lr, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(d);
            p.setColor(0x33000000);
            c.drawCircle(cx, ledY, lr - d / 2f, p);
            p.setStyle(Paint.Style.FILL);
        }

        // track + knob (they dip 3dp while pressed)
        c.save();
        if (isPressed()) c.translate(0, 3 * d);

        p.setColor(t.highlight);                                   // lower highlight
        r.offset(0, d);
        c.drawRoundRect(r, 14 * d, 14 * d, p);
        r.offset(0, -d);
        p.setShader(trackShade);
        c.drawRoundRect(r, 14 * d, 14 * d, p);
        p.setShader(trackInset);                                   // recessed shadow
        c.save();
        c.clipPath(clip);
        c.drawRect(r, p);
        c.restore();
        p.setShader(null);

        float knobTop = top + (6 * d) + pos * (40 * d);
        float kl = cx - tw / 2f + 4 * d, kw = 44 * d;
        k.set(kl, knobTop, kl + kw, knobTop + kw);

        p.setColor(0x33000000);                                    // soft shadow
        k.offset(0, 6 * d);
        c.drawRoundRect(k, 12 * d, 12 * d, p);
        k.offset(0, -3 * d);
        p.setColor(0xFF000000);                                    // hard edge
        c.drawRoundRect(k, 12 * d, 12 * d, p);
        k.offset(0, -3 * d);

        m.setTranslate(0, knobTop);
        knobShade.setLocalMatrix(m);
        p.setShader(knobShade);
        c.drawRoundRect(k, 12 * d, 12 * d, p);
        p.setShader(null);

        p.setColor(0x29FFFFFF);                                    // grip lines
        for (int i = 0; i < 3; i++) {
            float y = knobTop + (9 + i * 6) * d;
            c.drawRect(kl + 10 * d, y, kl + kw - 10 * d, y + 2 * d, p);
        }
        p.setColor(lerp(0xFF7C786C, DgTheme.ACCENT, 1f - pos));    // stripe warms to orange when ON
        c.drawRoundRect(kl + 10 * d, knobTop + 31 * d, kl + kw - 10 * d, knobTop + 35 * d, 2 * d, 2 * d, p);
        c.restore();

        // silkscreen
        float base = top + th + 17 * d;
        text.setColor(t.ink);
        c.drawText(label, cx, base, text);
        text.setColor(t.muted);
        c.drawText(checked ? "ON" : "OFF", cx, base + 14 * d, text);
    }

    private static int lerp(int a, int b, float f) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | ((int) (ar + (br - ar) * f) << 16)
                | ((int) (ag + (bg - ag) * f) << 8) | (int) (ab + (bb - ab) * f);
    }

    // ---- LED pulse --------------------------------------------------------------------------

    private void updatePulse() {
        boolean run = checked && isAttachedToWindow() && Motion.enabled(getContext());
        if (run) {
            if (pulse == null) {
                pulse = ValueAnimator.ofFloat(0f, 1f);
                pulse.setDuration(1200);
                pulse.setRepeatMode(ValueAnimator.REVERSE);
                pulse.setRepeatCount(ValueAnimator.INFINITE);
                pulse.addUpdateListener(a -> { glow = (Float) a.getAnimatedValue(); invalidate(); });
            }
            if (!pulse.isStarted()) pulse.start();
        } else if (pulse != null) {
            pulse.cancel();
            glow = 0.5f;
        }
    }

    // ---- accessibility ----------------------------------------------------------------------

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.Switch");
        info.setCheckable(true);
        info.setChecked(checked);
    }
}

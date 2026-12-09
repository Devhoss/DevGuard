package com.devhoss.devguard.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.accessibility.AccessibilityNodeInfo;

import com.devhoss.devguard.R;

import com.devhoss.devguard.R;

/**
 * The DG-01 timer knob. Drag it (or tap anywhere around it) and it follows your finger, ticks
 * through the detents OFF / 15 / 30 / 60 / 120 min, then snaps to the nearest mark with a small
 * overshoot. Geometry is drawn in a 200-unit design space and scaled to the view, so it matches the
 * mockup at any size (default 184dp).
 */
public class DialView extends View {

    public interface Listener {
        /** Called whenever the selected detent changes (live while dragging). */
        void onDetentChanged(int index, int minutes, boolean fromUser);
    }

    public static final int[] MINUTES = {0, 15, 30, 60, 120};
    private static final float[] ANGLES = {-135f, -67.5f, 0f, 67.5f, 135f};
    private static final float[] MINOR = {-101.25f, -33.75f, 33.75f, 101.25f};
    private static final String[] LABELS = {"OFF", "15", "30", "60", "120"};
    private static final float MIN_A = -135f, MAX_A = 135f;
    /** Extra degrees past a detent boundary before the selection follows. */
    private static final float HYSTERESIS = 6f;
    /** Pointer easing per touch event; high enough to stay under the finger. */
    private static final float POINTER_EASE = 0.65f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cap = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics fontMetrics = new Paint.FontMetrics();
    private final RectF rect = new RectF();

    private DgTheme.Tokens t;
    private Listener listener;
    private int detent = 0;
    private float shown = ANGLES[0];     // pointer angle currently on screen (degrees)
    private boolean dragging;
    private boolean attached;
    private ValueAnimator snap;
    private SoundPool pool;
    private int tickId;
    private boolean tickLoaded, tickWanted;
    private Runnable tickUnavailable;

    /** Notified on the main thread when the bundled tick cannot be loaded. */
    public void setTickUnavailableListener(Runnable listener) {
        tickUnavailable = listener;
    }

    public DialView(Context c) { this(c, null); }
    public DialView(Context c, AttributeSet a) { this(c, a, 0); }
    public DialView(Context c, AttributeSet a, int s) {
        super(c, a, s);
        t = DgTheme.get(c);
        text.setTypeface(DgTypeface.monoBold(c));
        text.setTextAlign(Paint.Align.CENTER);
        setClickable(true);
        setFocusable(true);
        describe();
    }

    // ---- public API -------------------------------------------------------------------------

    public void setListener(Listener l) { listener = l; }
    public int getDetentIndex() { return detent; }
    public int getMinutes() { return MINUTES[detent]; }

    /** Programmatic change (e.g. restoring a running session). Does not call the listener. */
    public void setDetent(int index, boolean animate) {
        detent = Math.max(0, Math.min(MINUTES.length - 1, index));
        describe();
        if (animate) snapTo(detent); else { cancelSnap(); shown = ANGLES[detent]; invalidate(); }
    }

    /** Smoothly place the pointer at any angle (used by the session screen to "unwind" the knob). */
    public void setPointerAngle(float degrees) {
        cancelSnap();
        shown = Math.max(MIN_A, Math.min(MAX_A, degrees));
        invalidate();
    }

    /** Maps remaining minutes (within the chosen session) to a pointer angle between OFF and the set mark. */
    public static float angleForRemaining(float remainingMin) {
        if (remainingMin <= 0) return ANGLES[0];
        for (int i = 1; i < MINUTES.length; i++) {
            if (remainingMin <= MINUTES[i]) {
                float f = (remainingMin - MINUTES[i - 1]) / (MINUTES[i] - MINUTES[i - 1]);
                return ANGLES[i - 1] + f * (ANGLES[i] - ANGLES[i - 1]);
            }
        }
        return ANGLES[ANGLES.length - 1];
    }

    /** Stable key for the knob-sound preference in the shared devguard_state file. */
    public static final String PREF_TICK_SOUND = "dial_tick_sound";
    private static final String PREFS = "devguard_state";

    /** Stored knob-sound preference. Off by default, matching the component contract. */
    public static boolean isTickSoundEnabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(PREF_TICK_SOUND, false);
    }

    /** Persists the knob-sound preference in the existing SharedPreferences file. */
    public static void setTickSoundEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_TICK_SOUND, enabled).apply();
    }

    /** Whether this dial instance currently wants tick sound. */
    public boolean isTickSoundOn() {
        return tickWanted;
    }

    /**
     * Optional tactile tick while dragging (off by default). The app-level switch is
     * authoritative for this custom sound: Android's global touch-sound preference is
     * neither read nor changed. Device volume and audio policy still apply.
     */
    public void setTickSound(boolean on) {
        tickWanted = on;
        if (on) initSound(); else releaseSound();
    }

    private void initSound() {
        if (pool != null || !tickWanted) return;
        Context c = getContext();
        pool = new SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .build();
        pool.setOnLoadCompleteListener((sp, id, status) -> handleTickLoaded(status));
        tickId = pool.load(c, R.raw.dial_tick, 1);
    }

    /** SoundPool load result; a failure must not leave the switch implying sound. */
    void handleTickLoaded(int status) {
        tickLoaded = status == 0;
        if (!tickLoaded && tickWanted && tickUnavailable != null) {
            tickUnavailable.run();
        }
    }

    /** True only when the app switch is on, the tick loaded, and the view is attached. */
    boolean shouldPlayTick() {
        return tickWanted && tickLoaded && pool != null && attached;
    }

    private void playTick(int index) {
        if (!shouldPlayTick()) return;
        pool.play(tickId, 0.6f, 0.6f, 1, 0, 0.9f + 0.06f * index);
    }

    private void releaseSound() {
        if (pool != null) { pool.release(); pool = null; }
        tickId = 0;
        tickLoaded = false;
    }

    public void applyTheme() {
        t = DgTheme.get(getContext());
        invalidate();
    }

    // ---- layout & drawing -------------------------------------------------------------------

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int d = (int) DgTheme.dp(getContext(), 184);
        int s = Math.min(resolveSize(d, wSpec), resolveSize(d, hSpec));
        setMeasuredDimension(s, s);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        applyTheme();
        if (tickWanted) initSound();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.55f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float u = w / 200f, cx = w / 2f, cy = h / 2f;
        cap.setShader(new RadialGradient(cx - 11.7f * u, cy - 15.6f * u, 70f * u,
                new int[]{0xFFFFA27A, 0xFFFF5A1F, 0xFFD9440F}, new float[]{0f, 0.6f, 1f},
                Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), cx = w / 2f, cy = getHeight() / 2f, u = w / 200f;

        // ticks
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(t.muted);
        paint.setStrokeWidth(3f * u);
        for (float a : ANGLES) {
            c.save(); c.rotate(a, cx, cy);
            c.drawLine(cx, cy - 70f * u, cx, cy - 58f * u, paint);
            c.restore();
        }
        paint.setStrokeWidth(2f * u);
        paint.setColor((t.muted & 0x00FFFFFF) | 0x80000000);
        for (float a : MINOR) {
            c.save(); c.rotate(a, cx, cy);
            c.drawLine(cx, cy - 66f * u, cx, cy - 60f * u, paint);
            c.restore();
        }

        // labels (selected one lights up in the accent color)
        float fontScale = getResources().getDisplayMetrics().density > 0
                ? getResources().getDisplayMetrics().scaledDensity
                        / getResources().getDisplayMetrics().density
                : 1f;
        text.setTextSize(11f * u * fontScale);
        text.getFontMetrics(fontMetrics);
        Paint.FontMetrics fm = fontMetrics;
        for (int i = 0; i < LABELS.length; i++) {
            double r = Math.toRadians(ANGLES[i]);
            float x = cx + (float) Math.sin(r) * 86f * u;
            float y = cy - (float) Math.cos(r) * 86f * u - (fm.ascent + fm.descent) / 2f;
            text.setColor(i == detent ? DgTheme.accentText(getContext()) : t.ink);
            c.drawText(LABELS[i], x, y, text);
        }

        // knob shadow + knurled edge (the texture rotates with the knob)
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x5978280A);
        c.drawCircle(cx, cy + 4f * u, 52f * u, paint);
        paint.setColor(0xFFE8481A);
        c.drawCircle(cx, cy, 52f * u, paint);
        rect.set(cx - 52f * u, cy - 52f * u, cx + 52f * u, cy + 52f * u);
        paint.setColor(0xFFFF6A2F);
        for (int k = 0; k < 60; k++) c.drawArc(rect, k * 6f + shown, 3f, true, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f * u);
        paint.setColor(0xFFC9400F);
        c.drawCircle(cx, cy, 51f * u, paint);

        // domed cap + rim light
        cap.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy, 39f * u, cap);
        rect.set(cx - 38f * u, cy - 38f * u, cx + 38f * u, cy + 38f * u);
        paint.setStrokeWidth(1.5f * u);
        paint.setColor(0x66FFFFFF);
        c.drawArc(rect, 200f, 140f, false, paint);

        // pointer
        c.save();
        c.rotate(shown, cx, cy);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x3CFFFFFF);                       // soft glow
        rect.set(cx - 4.5f * u, cy - 47f * u, cx + 4.5f * u, cy - 22.5f * u);
        c.drawRoundRect(rect, 4.5f * u, 4.5f * u, paint);
        paint.setColor(0xFFFFFFFF);
        rect.set(cx - 2.7f * u, cy - 45.5f * u, cx + 2.7f * u, cy - 23.8f * u);
        c.drawRoundRect(rect, 2.7f * u, 2.7f * u, paint);
        c.restore();
    }

    // ---- touch ------------------------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float dx = e.getX() - getWidth() / 2f, dy = e.getY() - getHeight() / 2f;
                if (Math.hypot(dx, dy) < getWidth() * 0.1f) return false;   // ignore dead-center taps
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                cancelSnap();
                dragging = true;
                // Grab directly under the finger, then ease from there.
                shown = angleOf(e);
                moveTo(e);
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (dragging) moveTo(e);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    snapTo(detent);
                    if (e.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                }
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    public boolean performClick() { return super.performClick(); }

    private float angleOf(MotionEvent e) {
        float dx = e.getX() - getWidth() / 2f, dy = e.getY() - getHeight() / 2f;
        return (float) Math.toDegrees(Math.atan2(dx, -dy));
    }

    /**
     * The pointer follows the finger through the bottom dead zone instead of being
     * clamped and jumping to the other end: the shortest angular path is continuous.
     */
    private void moveTo(MotionEvent e) {
        float a = angleOf(e);
        shown = normalizeAngle(shown + normalizeAngle(a - shown) * POINTER_EASE);
        select(detentForAngle(a), true);
        invalidate();
    }

    /** Wraps any angle into (-180, 180]; also used for shortest-path deltas. */
    private static float normalizeAngle(float angle) {
        float a = angle;
        while (a > 180f) a -= 360f;
        while (a < -180f) a += 360f;
        return a;
    }

    private static int nearest(float angle) {
        int best = 0;
        for (int i = 1; i < ANGLES.length; i++) {
            if (Math.abs(ANGLES[i] - angle) < Math.abs(ANGLES[best] - angle)) best = i;
        }
        return best;
    }

    /**
     * Nearest detent with hysteresis: a boundary must be crossed by
     * {@link #HYSTERESIS} degrees before the selection follows, so a finger resting
     * on a threshold cannot flicker between marks. Across the bottom gap the
     * boundary is the wrap point itself.
     */
    private int detentForAngle(float angle) {
        float a = normalizeAngle(angle);
        int candidate = nearest(a);
        if (candidate == detent) return detent;
        if (Math.abs(candidate - detent) > 1) {
            return 180f - Math.abs(a) >= HYSTERESIS ? candidate : detent;
        }
        float boundary = (ANGLES[detent] + ANGLES[candidate]) / 2f;
        return Math.abs(a - boundary) >= HYSTERESIS ? candidate : detent;
    }

    private void select(int index, boolean fromUser) {
        if (index == detent) return;
        detent = index;
        describe();
        if (fromUser) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            playTick(detent);
            announceForAccessibility(getContentDescription());
        }
        if (listener != null) listener.onDetentChanged(detent, MINUTES[detent], fromUser);
    }

    // ---- motion -----------------------------------------------------------------------------

    private void snapTo(int index) {
        cancelSnap();
        float to = ANGLES[index];
        float delta = normalizeAngle(to - shown);
        if (!Motion.enabled(getContext()) || Math.abs(delta) < 0.5f) {
            shown = to;
            invalidate();
            return;
        }
        final float from = shown;
        snap = ValueAnimator.ofFloat(0f, delta);
        snap.setDuration(220);
        snap.setInterpolator(new DecelerateInterpolator(1.6f));
        snap.addUpdateListener(a -> {
            shown = normalizeAngle(from + (Float) a.getAnimatedValue());
            invalidate();
        });
        snap.start();
    }

    /** Current pointer angle, for regression tests. */
    float getShownAngle() {
        return shown;
    }

    private void cancelSnap() {
        if (snap != null) { snap.cancel(); snap = null; }
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        cancelSnap();
        releaseSound();
        super.onDetachedFromWindow();
    }

    // ---- keyboard ---------------------------------------------------------------------------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!isEnabled()) {
            return super.onKeyDown(keyCode, event);
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                step(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_UP:
                step(-1);
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    // ---- state saving -----------------------------------------------------------------------

    private static final class SavedState extends BaseSavedState {
        final int detent;

        SavedState(Parcelable superState, int detent) {
            super(superState);
            this.detent = detent;
        }

        private SavedState(Parcel in) {
            super(in);
            detent = in.readInt();
        }

        @Override
        public void writeToParcel(Parcel out, int flags) {
            super.writeToParcel(out, flags);
            out.writeInt(detent);
        }

        public static final Creator<SavedState> CREATOR = new Creator<SavedState>() {
            @Override
            public SavedState createFromParcel(Parcel in) {
                return new SavedState(in);
            }

            @Override
            public SavedState[] newArray(int size) {
                return new SavedState[size];
            }
        };
    }

    @Override
    public Parcelable onSaveInstanceState() {
        return new SavedState(super.onSaveInstanceState(), detent);
    }

    @Override
    public void onRestoreInstanceState(Parcelable state) {
        if (!(state instanceof SavedState)) {
            super.onRestoreInstanceState(state);
            return;
        }
        SavedState saved = (SavedState) state;
        super.onRestoreInstanceState(saved.getSuperState());
        setDetent(saved.detent, false);
    }

    // ---- accessibility ----------------------------------------------------------------------

    private void describe() {
        int minutes = MINUTES[detent];
        setContentDescription(minutes == 0
                ? getContext().getString(R.string.dg_dial_desc_off)
                : getContext().getString(R.string.dg_dial_desc_minutes, minutes));
    }

    private void step(int delta) {
        int next = Math.max(0, Math.min(MINUTES.length - 1, detent + delta));
        if (next == detent) return;
        select(next, true);
        snapTo(next);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.SeekBar");
        info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, MINUTES.length - 1, detent));
        if (isEnabled()) {
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle args) {
        if (!isEnabled()) {
            return super.performAccessibilityAction(action, args);
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) { step(1); return true; }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) { step(-1); return true; }
        return super.performAccessibilityAction(action, args);
    }
}

package com.devhoss.devguard.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import com.devhoss.devguard.R;

/** LCD-style block progress meter used by the session console. */
public class DgProgressView extends View {

    private static final int BLOCKS = 20;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF block = new RectF();
    private final float density;
    private float progress = 1f;
    private int ink;

    public DgProgressView(Context context) {
        this(context, null);
    }

    public DgProgressView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public DgProgressView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        ink = DgTheme.get(context).lcdInk;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    public void setProgress(float value) {
        progress = Math.max(0f, Math.min(1f, value));
        setContentDescription(getContext().getString(
                R.string.dg_progress_remaining, Math.round(progress * 100f)));
        invalidate();
    }

    public float getProgress() {
        return progress;
    }

    public void applyTheme() {
        ink = DgTheme.get(getContext()).lcdInk;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int desired = (int) (16 * density);
        setMeasuredDimension(
                resolveSize((int) (300 * density), widthSpec),
                resolveSize(desired, heightSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float gap = 3 * density;
        float blockWidth = (getWidth() - gap * (BLOCKS - 1)) / BLOCKS;
        float top = 1 * density;
        float bottom = getHeight() - 1 * density;
        int filled = Math.round(progress * BLOCKS);
        for (int i = 0; i < BLOCKS; i++) {
            float left = i * (blockWidth + gap);
            block.set(left, top, left + blockWidth, bottom);
            paint.setColor(ink);
            paint.setAlpha(i < filled ? 255 : 45);
            canvas.drawRoundRect(block, 2 * density, 2 * density, paint);
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.ProgressBar");
        info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT,
                0f, 1f, progress));
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
        return super.performAccessibilityAction(action, arguments);
    }
}

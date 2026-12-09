package com.devhoss.devguard.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Background for the status LCD. Put your TextViews inside a view that uses this as background;
 * getPadding() already insets the content past the bezel. Use a monospace/pixel font for text and
 * t.lcdInk (DgTheme.get(ctx).lcdInk) as the text color.
 */
public class LcdDrawable extends Drawable {
    private static final int BEZEL = 0xFF2B2B27;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF outer = new RectF(), screen = new RectF();
    private final Path clip = new Path();
    private final float radius, bezel, pad, lineGap, shadowH;
    private DgTheme.Tokens t;
    private Shader inner, glare;

    public LcdDrawable(Context c) {
        this(c, false);
    }

    /**
     * @param compact smaller bezel and content insets for badge-sized LCDs (step numbers);
     *                the full-size treatment is unchanged when false.
     */
    public LcdDrawable(Context c, boolean compact) {
        t = DgTheme.get(c);
        radius = DgTheme.dp(c, compact ? 7 : 16);
        bezel = DgTheme.dp(c, compact ? 2 : 5);
        pad = bezel + DgTheme.dp(c, compact ? 2 : 10);
        lineGap = DgTheme.dp(c, compact ? 2 : 3);
        shadowH = DgTheme.dp(c, compact ? 4 : 14);
    }

    public void setTokens(DgTheme.Tokens tokens) {
        t = tokens;
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(Rect b) {
        outer.set(b);
        screen.set(b.left + bezel, b.top + bezel, b.right - bezel, b.bottom - bezel);
        clip.reset();
        float r = Math.max(0, radius - bezel);
        clip.addRoundRect(screen, r, r, Path.Direction.CW);
        inner = new LinearGradient(0, screen.top, 0, screen.top + shadowH,
                0x47000000, 0x00000000, Shader.TileMode.CLAMP);
        glare = new LinearGradient(screen.left, screen.top, screen.centerX(), screen.centerY(),
                0x33FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
    }

    @Override
    public void draw(Canvas c) {
        if (outer.isEmpty()) return;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(BEZEL);
        c.drawRoundRect(outer, radius, radius, p);

        c.save();
        c.clipPath(clip);
        p.setColor(t.lcd);
        c.drawRect(screen, p);

        p.setShader(inner);                       // recessed-glass shadow at the top
        c.drawRect(screen, p);
        p.setShader(null);

        p.setColor(0x0D000000);                   // scanlines
        p.setStrokeWidth(1f);
        for (float y = screen.top; y < screen.bottom; y += lineGap) {
            c.drawLine(screen.left, y, screen.right, y, p);
        }

        p.setShader(glare);                       // diagonal glare
        c.drawRect(screen, p);
        p.setShader(null);
        c.restore();
    }

    @Override
    public boolean getPadding(Rect padding) {
        int v = (int) pad;
        padding.set(v, v, v, v);
        return true;
    }

    @Override public void setAlpha(int alpha) { /* opaque by design */ }
    @Override public void setColorFilter(ColorFilter cf) { /* not supported */ }
    @Override public int getOpacity() { return PixelFormat.OPAQUE; }
}

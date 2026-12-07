package com.devhoss.devguard.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * The cream/charcoal hardware panel: soft vertical gradient, 1dp border, top sheen, a 2dp "lip"
 * under the bottom edge and optional corner screws. Set it as a view background and give the view
 * a few dp of elevation: getOutline() lets the system draw the soft drop shadow.
 */
public class PanelDrawable extends Drawable {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF full = new RectF(), body = new RectF(), tmp = new RectF();
    private final float radius, lip, stroke, screwR, screwX, screwY;
    private final boolean screws;
    private DgTheme.Tokens t;
    private Shader fill, sheen;

    public PanelDrawable(Context c, boolean screws) {
        this.t = DgTheme.get(c);
        this.screws = screws;
        radius = DgTheme.dp(c, 22);
        lip = DgTheme.dp(c, 2);
        stroke = DgTheme.dp(c, 1);
        screwR = DgTheme.dp(c, 3);
        screwX = DgTheme.dp(c, 13);
        screwY = DgTheme.dp(c, 12);
    }

    public void setTokens(DgTheme.Tokens tokens) {
        t = tokens;
        rebuild();
        invalidateSelf();
    }

    @Override
    protected void onBoundsChange(Rect b) {
        full.set(b);
        body.set(b.left, b.top, b.right, b.bottom - lip);
        rebuild();
    }

    private void rebuild() {
        if (body.isEmpty()) return;
        fill = new LinearGradient(0, body.top, 0, body.bottom, t.panelTop, t.panelBottom,
                Shader.TileMode.CLAMP);
        sheen = new LinearGradient(0, body.top, 0, body.top + body.height() * 0.35f,
                t.highlight, t.highlight & 0x00FFFFFF, Shader.TileMode.CLAMP);
    }

    @Override
    public void draw(Canvas c) {
        if (body.isEmpty()) return;
        // lip: the visible edge under the panel
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(t.border);
        c.drawRoundRect(full, radius, radius, p);

        // body
        p.setShader(fill);
        c.drawRoundRect(body, radius, radius, p);
        p.setShader(null);

        // border
        float h = stroke / 2f;
        tmp.set(body.left + h, body.top + h, body.right - h, body.bottom - h);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        p.setColor(t.border);
        c.drawRoundRect(tmp, radius - h, radius - h, p);

        // top sheen just inside the border
        tmp.set(body.left + stroke + h, body.top + stroke + h,
                body.right - stroke - h, body.bottom - stroke - h);
        p.setShader(sheen);
        c.drawRoundRect(tmp, radius - stroke, radius - stroke, p);
        p.setShader(null);

        if (screws) {
            screw(c, body.left + screwX, body.top + screwY);
            screw(c, body.right - screwX, body.top + screwY);
        }
    }

    private void screw(Canvas c, float x, float y) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(t.border);
        c.drawCircle(x, y, screwR, p);
        p.setColor(t.highlight);
        c.drawCircle(x - screwR * 0.3f, y - screwR * 0.3f, screwR * 0.45f, p);
    }

    @Override
    public void getOutline(Outline outline) {
        Rect b = getBounds();
        outline.setRoundRect(b.left, b.top, b.right, b.bottom - (int) lip, radius);
    }

    @Override public void setAlpha(int alpha) { /* opaque by design */ }
    @Override public void setColorFilter(ColorFilter cf) { /* not supported */ }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

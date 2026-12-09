package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.TypedArray;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Brand asset wiring: launcher icon, splash theme, tile glyphs, widgets and rim contract. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class BrandingIntegrationTest {

    @Test
    public void launcherIconIsAdaptiveWithAllLayers() {
        Context context = RuntimeEnvironment.getApplication();
        Drawable icon = context.getDrawable(R.mipmap.ic_launcher);
        assertNotNull(icon);
        assertTrue(icon instanceof AdaptiveIconDrawable);
        AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) icon;
        assertNotNull(adaptive.getBackground());
        assertNotNull(adaptive.getForeground());

        Drawable round = context.getDrawable(R.mipmap.ic_launcher_round);
        assertTrue(round instanceof AdaptiveIconDrawable);
    }

    @Test
    public void manifestPointsAtTheBrandedLauncherIcon() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        PackageManager manager = context.getPackageManager();
        android.content.pm.ApplicationInfo info = manager.getApplicationInfo(
                context.getPackageName(), 0);
        assertEquals(R.mipmap.ic_launcher, info.icon);
    }

    @Test
    public void splashThemeUsesBrandedIconAndBackground() {
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(R.style.Theme_DevGuard_Launch);
        TypedArray attrs = context.getTheme().obtainStyledAttributes(new int[]{
                android.R.attr.windowSplashScreenAnimatedIcon,
                android.R.attr.windowSplashScreenBackground});
        try {
            assertEquals(R.drawable.ic_splash, attrs.getResourceId(0, 0));
            assertEquals(context.getColor(R.color.splash_background),
                    attrs.getColor(1, 0));
        } finally {
            attrs.recycle();
        }
    }

    @Test
    public void tileGlyphsExistForBothStates() {
        Context context = RuntimeEnvironment.getApplication();
        assertNotNull(context.getDrawable(R.drawable.ic_qs_dev));
        assertNotNull(context.getDrawable(R.drawable.ic_qs_safe));
        assertNotNull(context.getDrawable(R.drawable.ic_brand_mark));
    }

    @Test
    public void widgetHeadersInflateWithTheirBrandMark() {
        Context context = RuntimeEnvironment.getApplication();
        for (int layout : new int[]{R.layout.widget_compact, R.layout.widget_expanded}) {
            View root = LayoutInflater.from(context)
                    .inflate(layout, new FrameLayout(context), false);
            ImageView mark = findMark(root);
            assertNotNull("widget is missing the brand mark", mark);
            assertNotNull("widget brand mark has no drawable", mark.getDrawable());
        }
    }

    private static ImageView findMark(View view) {
        if (view instanceof ImageView) {
            return (ImageView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView found = findMark(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @Test
    public void specularRimPreferenceStillSelectsItsLayers() {
        Context context = RuntimeEnvironment.getApplication();
        WidgetSurface.setMaterial(context, WidgetSurface.MATERIAL_DEFAULT);
        WidgetSurface.setSpecularRim(context, true);
        assertEquals(R.drawable.bg_widget_card_rim, WidgetSurface.backgroundFor(context));
        WidgetSurface.setSpecularRim(context, false);
        assertEquals(R.drawable.bg_widget_card, WidgetSurface.backgroundFor(context));

        WidgetSurface.setMaterial(context, WidgetSurface.MATERIAL_CLEAR);
        WidgetSurface.setSpecularRim(context, true);
        assertEquals(R.drawable.bg_widget_clear, WidgetSurface.backgroundFor(context));
        WidgetSurface.setSpecularRim(context, false);
        assertEquals(R.drawable.bg_widget_clear_flat, WidgetSurface.backgroundFor(context));
    }
}

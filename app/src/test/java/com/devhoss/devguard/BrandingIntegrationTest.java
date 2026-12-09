package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.TypedArray;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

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
    public void widgetsUseTheBrandControlLanguage() {
        Context context = RuntimeEnvironment.getApplication();

        View pill = inflate(R.layout.widget_pill);
        assertEquals("DEVGUARD", ((TextView) pill.findViewById(R.id.w_pill_brand))
                .getText().toString().toUpperCase());
        assertNull("the horizontal pill no longer carries an LED",
                pill.findViewById(R.id.w_pill_led));

        View tall = inflate(R.layout.widget_pill_tall);
        assertEquals("DEVGUARD", ((TextView) tall.findViewById(R.id.w_pill_brand))
                .getText().toString().toUpperCase());
        assertNotNull("the tall pill keeps its LED", tall.findViewById(R.id.w_pill_led));

        View compact = inflate(R.layout.widget_compact);
        assertEquals("DEVGUARD", ((TextView) compact.findViewById(R.id.w_brand))
                .getText().toString().toUpperCase());
        assertNotNull(compact.findViewById(R.id.w_led_dev));
        assertNotNull(compact.findViewById(R.id.w_led_usb));
        assertNotNull(compact.findViewById(R.id.w_led_wifi));
        assertNotNull("compact is missing its LCD strip",
                compact.findViewById(R.id.w_status_line).getBackground());

        View expanded = inflate(R.layout.widget_expanded);
        assertEquals("DEVGUARD", ((TextView) expanded.findViewById(R.id.w_brand))
                .getText().toString().toUpperCase());
        assertNotNull(expanded.findViewById(R.id.w_mode_chip));
        assertNotNull(expanded.findViewById(R.id.w_dev_value));
        assertNotNull(expanded.findViewById(R.id.w_usb_value));
        assertNotNull(expanded.findViewById(R.id.w_wifi_value));
    }

    private static View inflate(int layout) {
        Context context = RuntimeEnvironment.getApplication();
        return LayoutInflater.from(context)
                .inflate(layout, new FrameLayout(context), false);
    }

    @Test
    public void homeAndSettingsHeadersCarryTheMarkAndWordmark() {
        Context context = RuntimeEnvironment.getApplication();

        View home = LayoutInflater.from(context)
                .inflate(R.layout.activity_main, new FrameLayout(context), false);
        ImageView homeMark = home.findViewById(R.id.brand_mark);
        assertNotNull("home header is missing the brand mark", homeMark);
        assertNotNull("home brand mark has no drawable", homeMark.getDrawable());
        assertEquals(context.getString(R.string.app_name),
                ((TextView) home.findViewById(R.id.brand_title)).getText().toString());

        View settings = LayoutInflater.from(context)
                .inflate(R.layout.dialog_settings, new FrameLayout(context), false);
        ImageView settingsMark = settings.findViewById(R.id.settings_brand_mark);
        assertNotNull("settings header is missing the brand mark", settingsMark);
        assertNotNull("settings brand mark has no drawable", settingsMark.getDrawable());
        assertEquals(context.getString(R.string.app_name),
                ((TextView) settings.findViewById(R.id.settings_brand_title))
                        .getText().toString());
    }

    @Test
    public void secondaryScreensKeepWordmarkOnlyHeaders() {
        Context context = RuntimeEnvironment.getApplication();
        int[] layouts = {R.layout.activity_session, R.layout.activity_profiles,
                R.layout.activity_profile_editor, R.layout.activity_setup};
        int[] wordmarks = {R.id.session_brand_title, R.id.profiles_brand_title,
                R.id.editor_brand_title, R.id.setup_brand_title};
        for (int i = 0; i < layouts.length; i++) {
            View root = LayoutInflater.from(context)
                    .inflate(layouts[i], new FrameLayout(context), false);
            TextView wordmark = root.findViewById(wordmarks[i]);
            assertNotNull("screen " + layouts[i] + " is missing its wordmark", wordmark);
            assertEquals(context.getString(R.string.app_name), wordmark.getText().toString());
            assertNull("screen " + layouts[i] + " must stay wordmark-only",
                    root.findViewById(R.id.brand_mark));
            assertNull("screen " + layouts[i] + " must stay wordmark-only",
                    root.findViewById(R.id.settings_brand_mark));
        }
    }

    @Test
    public void userVisibleBrandTextDropsTheDesignIdentifier() {
        Context context = RuntimeEnvironment.getApplication();
        for (int id : new int[]{R.string.dg_brand_subtitle, R.string.dg_profiles_subtitle,
                R.string.dg_editor_subtitle, R.string.dg_session_subtitle}) {
            String value = context.getString(id);
            assertFalse("DG-01 leaked into " + context.getResources().getResourceEntryName(id),
                    value.contains("DG-01"));
        }
        String version = context.getString(R.string.dg_settings_version, "1.1.0");
        assertEquals("v1.1.0", version);
        assertFalse(version.contains("DG-01"));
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

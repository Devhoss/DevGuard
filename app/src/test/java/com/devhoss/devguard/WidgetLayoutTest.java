package com.devhoss.devguard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.SizeF;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/**
 * Widget geometry at the real cell sizes: the A53 reports 142/235 x 50dp for the Pills,
 * 235 x 134dp for Compact and 328 x 217dp for Expanded, against declared minima of
 * 110 x 40, 180 x 118 and 250 x 220. Every layout must fit without clipping.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class WidgetLayoutTest {

    private static Context context() {
        return RuntimeEnvironment.getApplication();
    }

    private static View inflate(int layout) {
        return LayoutInflater.from(context())
                .inflate(layout, new FrameLayout(context()), false);
    }

    private static View measure(View root, int widthDp, int heightDp) {
        float density = context().getResources().getDisplayMetrics().density;
        int width = Math.round(widthDp * density);
        int height = Math.round(heightDp * density);
        root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        return root;
    }

    private static View measure(int layout, int widthDp, int heightDp) {
        return measure(inflate(layout), widthDp, heightDp);
    }

    private static void assertNoEllipsis(TextView view) {
        assertNotNull(view.getLayout());
        assertEquals("text is ellipsized: " + view.getText(),
                0, view.getLayout().getEllipsisCount(0));
    }

    /** Bottom of a descendant in the ancestor's coordinates. */
    private static int bottomIn(View view, View ancestor) {
        int y = view.getBottom();
        android.view.ViewParent parent = view.getParent();
        while (parent instanceof View && parent != ancestor) {
            View current = (View) parent;
            y += current.getTop();
            parent = current.getParent();
        }
        return y;
    }

    private static void assertContained(View root) {
        int limit = root.getHeight() - root.getPaddingBottom();
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                assertDescendantContained(group.getChildAt(i), root, limit);
            }
        }
    }

    private static void assertDescendantContained(View view, View root, int limit) {
        if (view.getVisibility() != View.VISIBLE) {
            return;
        }
        int bottom = bottomIn(view, root);
        assertTrue("view " + view.getId() + " clipped: " + bottom + " > " + limit,
                bottom <= limit);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                assertDescendantContained(group.getChildAt(i), root, limit);
            }
        }
    }

    private static void configurePillForWidth(View pill, int widthDp) {
        ((TextView) pill.findViewById(R.id.w_pill_brand)).setTextSize(
                TypedValue.COMPLEX_UNIT_SP, Widgets.pillWordmarkSp(widthDp));
    }

    @Test
    public void pillWordmarkFitsAtTheMinimumWidth() {
        View pill = inflate(R.layout.widget_pill);
        configurePillForWidth(pill, 110);
        measure(pill, 110, 40);

        assertEquals(8f, Widgets.pillWordmarkSp(110), 0.01f);
        assertNoEllipsis((TextView) pill.findViewById(R.id.w_pill_brand));
        assertContained(pill);
    }

    @Test
    public void pillWordmarkFitsAtTheRealA53Widths() {
        for (int width : new int[]{142, 235}) {
            View pill = inflate(R.layout.widget_pill);
            configurePillForWidth(pill, width);
            measure(pill, width, 50);

            assertEquals(10f, Widgets.pillWordmarkSp(width), 0.01f);
            assertNoEllipsis((TextView) pill.findViewById(R.id.w_pill_brand));
            assertContained(pill);
        }
    }

    @Test
    public void horizontalPillHasNoStatusLed() {
        View pill = inflate(R.layout.widget_pill);
        assertNull("the horizontal Pill must not carry an LED",
                pill.findViewById(R.id.w_pill_led));

        assertNotNull("the tall Pill keeps its LED",
                inflate(R.layout.widget_pill_tall).findViewById(R.id.w_pill_led));
        assertNotNull("the short tall Pill keeps its LED",
                inflate(R.layout.widget_pill_tall_short).findViewById(R.id.w_pill_led));
    }

    @Test
    public void horizontalPillKeepsTheSwitchVisible() {
        Context context = context();
        int switchWidth = Math.round(44 * context.getResources().getDisplayMetrics().density);
        for (int width : new int[]{110, 142, 235}) {
            View pill = inflate(R.layout.widget_pill);
            configurePillForWidth(pill, width);
            measure(pill, width, 50);
            View switchView = pill.findViewById(R.id.w_pill_switch);
            assertEquals(switchWidth, switchView.getWidth());
            assertTrue("switch must stay inside the card",
                    rightIn(switchView, pill) <= pill.getWidth() - pill.getPaddingEnd());
            assertEquals("switch must stay vertically centred",
                    pill.getHeight() / 2, (switchView.getTop() + switchView.getBottom()) / 2, 1);
        }
    }

    @Test
    public void tallPillKeepsTheCompleteWordmarkAndLed() {
        for (int height : new int[]{165, 240}) {
            View tall = measure(R.layout.widget_pill_tall, 110, height);
            assertEquals(View.VISIBLE, tall.findViewById(R.id.w_pill_led).getVisibility());
            assertNoEllipsis((TextView) tall.findViewById(R.id.w_pill_brand));
            assertContained(tall);
        }
    }

    @Test
    public void compactFitsItsDeclaredMinimumAndTheA53Cell() {
        for (int[] size : new int[][]{{180, 118}, {235, 134}}) {
            View compact = measure(R.layout.widget_compact, size[0], size[1]);
            assertContained(compact);
            assertNoEllipsis((TextView) compact.findViewById(R.id.w_status_line));
            assertNoEllipsis((TextView) compact.findViewById(R.id.w_mode_action));

            View button = compact.findViewById(R.id.w_mode_action);
            assertTrue("action key must stay tappable",
                    button.getHeight() >= Math.round(40
                            * context().getResources().getDisplayMetrics().density));
        }
    }

    @Test
    public void expandedFitsItsDeclaredMinimumAndTheA53Cell() {
        for (int[] size : new int[][]{{250, 220}, {328, 217}}) {
            View expanded = measure(R.layout.widget_expanded, size[0], size[1]);
            assertContained(expanded);
            assertNoEllipsis((TextView) expanded.findViewById(R.id.w_brand));
            assertNoEllipsis((TextView) expanded.findViewById(R.id.w_mode_chip));
            for (int id : new int[]{R.id.w_dev_label, R.id.w_usb_label, R.id.w_wifi_label}) {
                assertNoEllipsis((TextView) expanded.findViewById(id));
            }
        }
    }


    private static int leftIn(View view, View ancestor) {
        int x = view.getLeft();
        android.view.ViewParent parent = view.getParent();
        while (parent instanceof View && parent != ancestor) {
            x += ((View) parent).getLeft();
            parent = parent.getParent();
        }
        return x;
    }

    private static int rightIn(View view, View ancestor) {
        return leftIn(view, ancestor) + view.getWidth();
    }

    @Test
    public void compactContentSharesOneHorizontalGrid() {
        float density = context().getResources().getDisplayMetrics().density;
        int inset = Math.round(12 * density);
        for (int[] size : new int[][]{{180, 118}, {235, 134}}) {
            View compact = measure(R.layout.widget_compact, size[0], size[1]);
            View header = (View) compact.findViewById(R.id.w_brand).getParent();
            View lcd = compact.findViewById(R.id.w_status_line);
            View action = compact.findViewById(R.id.w_mode_action);
            int right = compact.getWidth() - inset;

            assertEquals("header left", inset, leftIn(header, compact));
            assertEquals("LCD left", inset, leftIn(lcd, compact));
            assertEquals("action left", inset, leftIn(action, compact));
            assertEquals("header right", right, rightIn(header, compact));
            assertEquals("LCD right", right, rightIn(lcd, compact));
            assertEquals("action right", right, rightIn(action, compact));
            assertEquals("title on the grid", leftIn(header, compact),
                    leftIn(compact.findViewById(R.id.w_brand), compact));
            assertEquals("LEDs hug the right edge", right,
                    rightIn(compact.findViewById(R.id.w_led_wifi), compact));
        }
    }

    @Test
    public void expandedContentSharesOneHorizontalGrid() {
        float density = context().getResources().getDisplayMetrics().density;
        int inset = Math.round(12 * density);
        for (int[] size : new int[][]{{250, 220}, {328, 217}}) {
            View expanded = measure(R.layout.widget_expanded, size[0], size[1]);
            View header = (View) expanded.findViewById(R.id.w_brand).getParent();
            View chip = expanded.findViewById(R.id.w_mode_chip);
            View row = expanded.findViewById(R.id.w_dev_row);
            View action = expanded.findViewById(R.id.w_mode_action);
            int right = expanded.getWidth() - inset;

            assertEquals("header left", inset, leftIn(header, expanded));
            assertEquals("row left", inset, leftIn(row, expanded));
            assertEquals("action left", inset, leftIn(action, expanded));
            assertEquals("header right", right, rightIn(header, expanded));
            assertEquals("chip right", right, rightIn(chip, expanded));
            assertEquals("row right", right, rightIn(row, expanded));
            assertEquals("action right", right, rightIn(action, expanded));
        }
    }

    @Test
    public void expandedActionKeyStaysTappable() {
        Context context = context();
        int minimum = Math.round(40 * context.getResources().getDisplayMetrics().density);
        for (int[] size : new int[][]{{250, 220}, {328, 217}}) {
            View expanded = measure(R.layout.widget_expanded, size[0], size[1]);
            View button = expanded.findViewById(R.id.w_mode_action);
            assertTrue("expanded action key too short: " + button.getHeight(),
                    button.getHeight() >= minimum);
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void clearOffSwitchesUseTheSharedWarmThumb() {
        Context context = context();
        for (int id : new int[]{R.drawable.widget_pill_switch_off_clear,
                R.drawable.widget_pill_switch_off_clear_rim}) {
            Drawable drawable = context.getDrawable(id);
            Bitmap bitmap = Bitmap.createBitmap(88, 52, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            drawable.setBounds(0, 0, 88, 52);
            drawable.draw(canvas);
            int pixel = bitmap.getPixel(26, 26);
            assertEquals("thumb must be opaque in " + id, 0xFF, pixel >>> 24);
            int red = (pixel >> 16) & 0xFF;
            int green = (pixel >> 8) & 0xFF;
            int blue = pixel & 0xFF;
            assertFalse("thumb must not be pure white in " + id,
                    red == 0xFF && green == 0xFF && blue == 0xFF);
            assertTrue("thumb must stay warm in " + id, red >= green && green >= blue);
        }
    }


    @Test
    public void layoutSelectionFollowsTheReportedSize() {
        int pill = R.layout.widget_pill;
        int compact = R.layout.widget_compact;
        int expanded = R.layout.widget_expanded;

        // The sizes the A53 actually reports, rounded as the widgets receive them.
        assertEquals(R.layout.widget_pill, Widgets.layoutFor(pill, 143, 50));
        assertEquals(R.layout.widget_pill, Widgets.layoutFor(pill, 235, 50));
        assertEquals(R.layout.widget_pill_tall, Widgets.layoutFor(pill, 50, 229));
        assertEquals(R.layout.widget_pill_tall_short, Widgets.layoutFor(pill, 50, 139));

        assertEquals(R.layout.widget_compact, Widgets.layoutFor(compact, 235, 134));
        assertEquals(R.layout.widget_compact_tall, Widgets.layoutFor(compact, 134, 229));

        assertEquals(R.layout.widget_expanded, Widgets.layoutFor(expanded, 328, 217));
        assertEquals(R.layout.widget_expanded_tall, Widgets.layoutFor(expanded, 219, 319));
    }

    @Test
    public void layoutSelectionHandlesBoundarySizes() {
        int pill = R.layout.widget_pill;
        int compact = R.layout.widget_compact;
        int expanded = R.layout.widget_expanded;

        // Pill turns tall exactly when height * 2 reaches width * 3.
        assertEquals(R.layout.widget_pill, Widgets.layoutFor(pill, 110, 164));
        assertEquals(R.layout.widget_pill_tall, Widgets.layoutFor(pill, 110, 165));
        assertEquals(R.layout.widget_pill_tall_short, Widgets.layoutFor(pill, 50, 159));
        assertEquals(R.layout.widget_pill_tall, Widgets.layoutFor(pill, 50, 160));

        // Compact and Expanded switch above a 1.2 aspect ratio.
        assertEquals(R.layout.widget_compact, Widgets.layoutFor(compact, 134, 160));
        assertEquals(R.layout.widget_compact_tall, Widgets.layoutFor(compact, 134, 161));
        assertEquals(R.layout.widget_expanded, Widgets.layoutFor(expanded, 219, 262));
        assertEquals(R.layout.widget_expanded_tall, Widgets.layoutFor(expanded, 219, 263));

        // Unknown sizes keep the standard layout.
        assertEquals(R.layout.widget_compact, Widgets.layoutFor(compact, 0, 0));
    }

    @Test
    public void legacyCellSizeUsesBoundsAsBestEffort() {
        Context context = context();
        Bundle options = new Bundle();
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 235);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 134);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 134);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 229);

        RuntimeEnvironment.setQualifiers("+port");
        assertArrayEquals(new int[]{235, 134}, Widgets.legacyCellSize(context, options));
        RuntimeEnvironment.setQualifiers("+land");
        assertArrayEquals(new int[]{134, 229}, Widgets.legacyCellSize(context, options));
        RuntimeEnvironment.setQualifiers("+port");

        assertArrayEquals(new int[]{0, 0}, Widgets.legacyCellSize(context, null));

        Bundle onlyMin = new Bundle();
        onlyMin.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180);
        onlyMin.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 118);
        assertArrayEquals(new int[]{180, 118}, Widgets.legacyCellSize(context, onlyMin));
    }

    @Test
    public void exactSizesAreReadFromTheOptions() {
        Bundle options = new Bundle();
        ArrayList<SizeF> sizes = new ArrayList<>();
        sizes.add(new SizeF(235f, 134f));
        sizes.add(new SizeF(134f, 229f));
        options.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, sizes);
        assertEquals(sizes, Widgets.exactSizes(options));

        assertNull("absent list falls back", Widgets.exactSizes(new Bundle()));
        Bundle empty = new Bundle();
        empty.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES,
                new ArrayList<SizeF>());
        assertNull("empty list falls back", Widgets.exactSizes(empty));
        Bundle invalid = new Bundle();
        ArrayList<SizeF> zero = new ArrayList<>();
        zero.add(new SizeF(0f, 0f));
        invalid.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, zero);
        assertNull("zero sizes fall back", Widgets.exactSizes(invalid));
    }

    @Test
    @Config(sdk = 26)
    public void exactSizesAreIgnoredOnLegacyApis() {
        Context context = context();
        Bundle options = new Bundle();
        ArrayList<SizeF> sizes = new ArrayList<>();
        sizes.add(new SizeF(235f, 134f));
        options.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, sizes);
        assertNull(Widgets.exactSizes(options));

        // The legacy path still builds and applies a real widget.
        View compact = Widgets.build(context, R.layout.widget_compact, 235, 134)
                .apply(context, new FrameLayout(context));
        assertNotNull(compact.findViewById(R.id.w_status_line));
        assertNotNull(compact.findViewById(R.id.w_mode_action));
    }

    @Test
    public void sizedVariantsMatchEachSuppliedSize() {
        Context context = context();
        List<SizeF> sizes = List.of(new SizeF(235f, 134f), new SizeF(134f, 229f),
                new SizeF(180f, 118f));
        Map<SizeF, RemoteViews> variants = Widgets.sizedVariants(
                context, R.layout.widget_compact, sizes);

        assertEquals(sizes.size(), variants.size());
        for (Map.Entry<SizeF, RemoteViews> entry : variants.entrySet()) {
            View compact = entry.getValue().apply(context, new FrameLayout(context));
            measure(compact, Math.round(entry.getKey().getWidth()),
                    Math.round(entry.getKey().getHeight()));
            assertContained(compact);
            assertNotNull(compact.findViewById(R.id.w_brand));
            assertNotNull(compact.findViewById(R.id.w_status_line));
            assertNotNull(compact.findViewById(R.id.w_mode_action));

            boolean tall = Widgets.layoutFor(R.layout.widget_compact,
                    Math.round(entry.getKey().getWidth()),
                    Math.round(entry.getKey().getHeight())) == R.layout.widget_compact_tall;
            assertEquals(tall ? dp(60) : dp(34),
                    compact.findViewById(R.id.w_status_line).getHeight());
        }
    }

    @Test
    public void buildSelectsTheA53Variants() {
        Context context = context();

        View pill = Widgets.build(context, R.layout.widget_pill, 143, 50)
                .apply(context, new FrameLayout(context));
        assertNull("horizontal Pill has no LED", pill.findViewById(R.id.w_pill_led));

        View tall = Widgets.build(context, R.layout.widget_pill, 50, 229)
                .apply(context, new FrameLayout(context));
        assertNotNull(tall.findViewById(R.id.w_pill_led));
        assertEquals(dp(68),
                ((View) tall.findViewById(R.id.w_pill_brand).getParent()).getLayoutParams().height);

        View shortTall = Widgets.build(context, R.layout.widget_pill, 50, 139)
                .apply(context, new FrameLayout(context));
        assertNotNull(shortTall.findViewById(R.id.w_pill_led));
        assertEquals(dp(54), ((View) shortTall.findViewById(R.id.w_pill_brand)
                .getParent()).getLayoutParams().height);

        View compact = Widgets.build(context, R.layout.widget_compact, 235, 134)
                .apply(context, new FrameLayout(context));
        assertEquals(dp(34), compact.findViewById(R.id.w_status_line).getLayoutParams().height);
        View compactTall = Widgets.build(context, R.layout.widget_compact, 134, 229)
                .apply(context, new FrameLayout(context));
        assertEquals(dp(60), compactTall.findViewById(R.id.w_status_line).getLayoutParams().height);

        View expanded = Widgets.build(context, R.layout.widget_expanded, 328, 217)
                .apply(context, new FrameLayout(context));
        assertEquals(dp(36), expanded.findViewById(R.id.w_dev_row).getLayoutParams().height);
        View expandedTall = Widgets.build(context, R.layout.widget_expanded, 219, 319)
                .apply(context, new FrameLayout(context));
        assertEquals(dp(48), expandedTall.findViewById(R.id.w_dev_row).getLayoutParams().height);
        assertNotNull(expandedTall.findViewById(R.id.w_wifi_value));
    }

    private static int dp(float value) {
        return Math.round(value * context().getResources().getDisplayMetrics().density);
    }

    private static double contrast(int foreground, int background) {
        double first = luminance(foreground);
        double second = luminance(background);
        double lighter = Math.max(first, second);
        double darker = Math.min(first, second);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double luminance(int color) {
        int[] channel = {(color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF};
        double[] weight = {0.2126, 0.7152, 0.0722};
        double result = 0;
        for (int i = 0; i < 3; i++) {
            double value = channel[i] / 255.0;
            value = value <= 0.03928 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
            result += weight[i] * value;
        }
        return result;
    }

    @Test
    public void widgetPaletteFollowsTheHostNotTheForcedAppTheme() {
        Context application = context();
        RuntimeEnvironment.setQualifiers("+night");
        Configuration light = new Configuration(
                application.getResources().getConfiguration());
        light.uiMode = (light.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | Configuration.UI_MODE_NIGHT_NO;
        Context forcedLightAppearance = application.createConfigurationContext(light);

        FrameLayout host = new FrameLayout(application);
        View pill = Widgets.build(forcedLightAppearance, R.layout.widget_pill)
                .apply(application, host);
        TextView brand = pill.findViewById(R.id.w_pill_brand);
        assertEquals("widget text must follow the launcher, not the app override",
                application.getColor(R.color.widget_brand_text),
                brand.getCurrentTextColor());
        RuntimeEnvironment.setQualifiers("+notnight");
    }

    @Test
    public void tallVariantsFitTheirLandscapeCells() {
        for (int[] size : new int[][]{{134, 229}, {134, 180}}) {
            View compact = measure(R.layout.widget_compact_tall, size[0], size[1]);
            assertContained(compact);
            assertNoEllipsis((TextView) compact.findViewById(R.id.w_status_line));
            assertNoEllipsis((TextView) compact.findViewById(R.id.w_mode_action));
        }
        // The tall Expanded variant is only selected above a 1.2 aspect ratio.
        for (int[] size : new int[][]{{219, 319}, {219, 264}}) {
            View expanded = measure(R.layout.widget_expanded_tall, size[0], size[1]);
            assertContained(expanded);
            assertNoEllipsis((TextView) expanded.findViewById(R.id.w_mode_chip));
            for (int id : new int[]{R.id.w_dev_label, R.id.w_usb_label, R.id.w_wifi_label}) {
                assertNoEllipsis((TextView) expanded.findViewById(id));
            }
            View row = expanded.findViewById(R.id.w_dev_row);
            assertTrue("expanded row touch target too small: " + row.getHeight(),
                    row.getHeight() >= Math.round(44
                            * context().getResources().getDisplayMetrics().density));
        }
    }

    @Test
    public void shortTallPillFitsTheSmallestRotatedCell() {
        View tall = measure(R.layout.widget_pill_tall_short, 50, 139);
        assertContained(tall);
        assertNoEllipsis((TextView) tall.findViewById(R.id.w_pill_brand));
        assertEquals(View.VISIBLE, tall.findViewById(R.id.w_pill_led).getVisibility());
    }

    @Test
    public void layoutSelectionFollowsTheRealAspect() {
        assertTrue(Widgets.isTallColumn(134, 229));
        assertTrue(Widgets.isTallColumn(219, 319));
        assertTrue(Widgets.isTallColumn(100, 200));
        assertFalse(Widgets.isTallColumn(235, 134));
        assertFalse(Widgets.isTallColumn(328, 217));
        assertFalse(Widgets.isTallColumn(173, 170));

        assertTrue(Widgets.isShortTallPill(139));
        assertFalse(Widgets.isShortTallPill(229));
        assertFalse(Widgets.isShortTallPill(160));
        assertFalse(Widgets.isShortTallPill(0));
    }

    @Test
    public void expandedChipDropsTheCursorWhileTheCompactLcdKeepsIt() {
        Context context = context();
        assertEquals("DEV MODE", context.getString(Widgets.chipText(true)));
        assertEquals("SAFE", context.getString(Widgets.chipText(false)));
        assertFalse(context.getString(Widgets.chipText(true)).contains("_"));
        assertFalse(context.getString(Widgets.chipText(false)).contains("_"));

        assertEquals("DEV MODE_", context.getString(Widgets.modeText(true)));
        assertEquals("SAFE_", context.getString(Widgets.modeText(false)));
        assertTrue(context.getString(Widgets.modeText(true)).endsWith("_"));

        FrameLayout host = new FrameLayout(context);
        View expanded = Widgets.build(context, R.layout.widget_expanded).apply(context, host);
        assertFalse(((TextView) expanded.findViewById(R.id.w_mode_chip))
                .getText().toString().contains("_"));
    }

    @Test
    public void narrowCompactUsesTheShortActionLabel() {
        Context context = context();
        assertEquals(context.getString(R.string.widget_action_safe_short),
                context.getString(Widgets.actionText(true, true)));
        assertEquals(context.getString(R.string.widget_action_restore_short),
                context.getString(Widgets.actionText(false, true)));
        assertEquals(context.getString(R.string.action_safe),
                context.getString(Widgets.actionText(true, false)));
        assertEquals(context.getString(R.string.action_restore),
                context.getString(Widgets.actionText(false, false)));

        FrameLayout host = new FrameLayout(context);
        View compact = Widgets.build(context, R.layout.widget_compact_tall).apply(context, host);
        TextView action = compact.findViewById(R.id.w_mode_action);
        assertEquals(1, action.getMaxLines());
        assertEquals(context.getString(Widgets.actionText(
                        DevSettings.isDevOptionsEnabled(context), true)),
                action.getText().toString());
    }

    @Test
    public void lcdModeTextFollowsTheRealState() {
        Context context = context();
        assertEquals("DEV MODE_", context.getString(Widgets.modeText(true)));
        assertEquals("SAFE_", context.getString(Widgets.modeText(false)));
        assertNotEquals(Widgets.modeText(true), Widgets.modeText(false));
    }

    @Test
    public void lcdDrawableFollowsTheRimPreference() {
        Context context = context();
        WidgetSurface.setMaterial(context, WidgetSurface.MATERIAL_DEFAULT);

        WidgetSurface.setSpecularRim(context, true);
        assertEquals(R.drawable.bg_widget_lcd_rim, Widgets.lcdBackground(context));
        assertEquals(R.drawable.bg_widget_lcd_chip_rim, Widgets.lcdChipBackground(context));
        assertEquals(R.drawable.bg_widget_card_rim, WidgetSurface.backgroundFor(context));

        WidgetSurface.setSpecularRim(context, false);
        assertEquals(R.drawable.bg_widget_lcd, Widgets.lcdBackground(context));
        assertEquals(R.drawable.bg_widget_lcd_chip, Widgets.lcdChipBackground(context));
        assertEquals(R.drawable.bg_widget_card, WidgetSurface.backgroundFor(context));
    }

    @Test
    public void lcdDrawablesUseTheInsetInstrumentTreatment() {
        Context context = context();
        float density = context.getResources().getDisplayMetrics().density;

        // Full LCD: bezel, recessed surface, scanlines and a reflection are separate layers.
        for (int id : new int[]{R.drawable.bg_widget_lcd, R.drawable.bg_widget_lcd_rim}) {
            LayerDrawable lcd = (LayerDrawable) context.getDrawable(id);
            assertTrue("LCD " + id + " needs the layered inset treatment",
                    lcd.getNumberOfLayers() >= 5);
            assertEquals(16 * density,
                    ((GradientDrawable) lcd.getDrawable(0)).getCornerRadius(), 0.5f);
        }
        // Small mode chip: same treatment, tighter radius.
        for (int id : new int[]{R.drawable.bg_widget_lcd_chip,
                R.drawable.bg_widget_lcd_chip_rim}) {
            LayerDrawable chip = (LayerDrawable) context.getDrawable(id);
            assertTrue("chip " + id + " needs the layered inset treatment",
                    chip.getNumberOfLayers() >= 4);
            assertEquals(12 * density,
                    ((GradientDrawable) chip.getDrawable(0)).getCornerRadius(), 0.5f);
        }
        assertNotEquals(Widgets.lcdBackground(context), Widgets.lcdChipBackground(context));
    }

    @Test
    public void widgetTextUsesTheBundledAppFonts() {
        Context context = context();
        Resources resources = context.getResources();
        Typeface vt323 = resources.getFont(R.font.vt323);
        Typeface monoRegular = resources.getFont(R.font.space_mono_regular);
        Typeface monoBold = resources.getFont(R.font.space_mono_bold);

        View compact = inflate(R.layout.widget_compact);
        assertEquals(vt323, ((TextView) compact.findViewById(R.id.w_status_line)).getTypeface());
        assertEquals(monoBold, ((TextView) compact.findViewById(R.id.w_brand)).getTypeface());
        assertEquals(monoBold, ((TextView) compact.findViewById(R.id.w_mode_action)).getTypeface());

        View expanded = inflate(R.layout.widget_expanded);
        assertEquals(vt323, ((TextView) expanded.findViewById(R.id.w_mode_chip)).getTypeface());
        assertEquals(monoBold, ((TextView) expanded.findViewById(R.id.w_dev_label)).getTypeface());
        assertEquals(monoBold, ((TextView) expanded.findViewById(R.id.w_brand)).getTypeface());

        View pill = inflate(R.layout.widget_pill);
        assertEquals(monoBold, ((TextView) pill.findViewById(R.id.w_pill_brand)).getTypeface());
    }

    @Test
    public void toggleThumbUsesTheWarmIvoryPalette() {
        Context context = context();
        int top = context.getColor(R.color.widget_brand_thumb_top);
        int bottom = context.getColor(R.color.widget_brand_thumb_bottom);
        assertNotEquals("thumb must not be pure white", 0xFFFFFFFF, top);
        assertNotEquals("thumb must not be pure white", 0xFFFFFFFF, bottom);
        for (int color : new int[]{top, bottom}) {
            int red = (color >> 16) & 0xFF;
            int green = (color >> 8) & 0xFF;
            int blue = color & 0xFF;
            assertTrue("thumb must stay warm", red >= green && green >= blue);
        }
        assertNotNull(context.getDrawable(R.drawable.widget_thumb));
    }

    @Test
    public void widgetPaletteResolvesForDayAndNight() {
        Context context = context();
        RuntimeEnvironment.setQualifiers("+notnight");
        int dayText = context.getColor(R.color.widget_brand_text);
        int dayLcd = context.getColor(R.color.widget_brand_lcd);
        int dayInk = context.getColor(R.color.widget_brand_lcd_ink);
        int dayBezel = context.getColor(R.color.widget_brand_lcd_bezel);
        RuntimeEnvironment.setQualifiers("+night");
        int nightText = context.getColor(R.color.widget_brand_text);
        int nightLcd = context.getColor(R.color.widget_brand_lcd);
        int nightInk = context.getColor(R.color.widget_brand_lcd_ink);
        int nightBezel = context.getColor(R.color.widget_brand_lcd_bezel);

        assertEquals(0xFFBFCCA6, dayLcd);
        assertEquals(0xFF1D2A1C, nightLcd);
        assertNotEquals(dayText, nightText);
        assertNotEquals(dayInk, nightInk);
        assertNotEquals(dayBezel, nightBezel);
        assertTrue("day LCD contrast: " + contrast(dayInk, dayLcd),
                contrast(dayInk, dayLcd) >= 4.5);
        assertTrue("night LCD contrast: " + contrast(nightInk, nightLcd),
                contrast(nightInk, nightLcd) >= 4.5);
        RuntimeEnvironment.setQualifiers("+notnight");
    }

    @Test
    public void expandedControlsExposeIndividualToggleActions() {
        Context context = context();
        Application application = (Application) context;
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_DEV_OPTIONS, 1);
        Settings.Global.putInt(context.getContentResolver(), DevSettings.KEY_USB, 1);

        FrameLayout host = new FrameLayout(context);
        View expanded = Widgets.build(context, R.layout.widget_expanded).apply(context, host);

        for (int id : new int[]{R.id.w_dev_value, R.id.w_usb_value, R.id.w_wifi_value}) {
            View toggle = expanded.findViewById(id);
            assertNotNull(toggle);
            assertTrue("toggle " + id + " must be clickable", toggle.hasOnClickListeners());
            assertNotNull("toggle " + id + " needs an accessible name",
                    toggle.getContentDescription());
        }
        assertTrue(expanded.findViewById(R.id.w_dev_row).hasOnClickListeners());
        assertTrue(expanded.findViewById(R.id.w_usb_row).hasOnClickListeners());

        assertNotEquals(Widgets.REQ_DEV, Widgets.REQ_USB);
        assertNotEquals(Widgets.REQ_USB, Widgets.REQ_WIFI);
        assertNotEquals(Widgets.REQ_DEV, Widgets.REQ_WIFI);
    }
}

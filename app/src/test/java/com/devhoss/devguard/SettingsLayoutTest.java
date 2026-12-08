package com.devhoss.devguard;

import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * The Settings surface must stay inside the window and keep 48dp targets at the
 * supported widths and font scales. Inflates and measures the real layout.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SettingsLayoutTest {

    private static final int[] WIDTHS = {360, 390, 411};
    private static final float[] FONT_SCALES = {1.0f, 1.3f};

    @Test
    public void settingsFitEveryWidthAndFontScale() {
        Context context = RuntimeEnvironment.getApplication();
        for (int width : WIDTHS) {
            RuntimeEnvironment.setQualifiers("w" + width + "dp-h800dp-xhdpi");
            for (float fontScale : FONT_SCALES) {
                Configuration configuration =
                        new Configuration(context.getResources().getConfiguration());
                configuration.fontScale = fontScale;
                context.getResources().updateConfiguration(
                        configuration, context.getResources().getDisplayMetrics());
                int widthPx = (int) (width * context.getResources().getDisplayMetrics().density);

                View root = LayoutInflater.from(context)
                        .inflate(R.layout.dialog_settings, new FrameLayout(context), false);
                root.measure(
                        View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
                String where = "settings @" + width + "dp/" + fontScale;

                assertTrue(where + " measured too wide",
                        root.getMeasuredWidth() <= widthPx);
                assertNoHorizontalOverflow(root, widthPx, where);
                assertTouchTargets(root, context, where);
            }
        }
        RuntimeEnvironment.setQualifiers("w390dp-h800dp-xhdpi");
    }

    private static void assertNoHorizontalOverflow(View view, int widthPx, String where) {
        if (view.getVisibility() != View.VISIBLE) {
            return;
        }
        assertTrue(where + " overflows: " + view.getRight() + " > " + widthPx,
                view.getRight() <= widthPx);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                assertNoHorizontalOverflow(group.getChildAt(i), widthPx, where);
            }
        }
    }

    private static void assertTouchTargets(View view, Context context, String where) {
        if (view.getVisibility() == View.VISIBLE
                && view.isClickable() && view.getHeight() > 0) {
            int min = (int) (48 * context.getResources().getDisplayMetrics().density) - 1;
            assertTrue(where + " target shorter than 48dp: " + view.getHeight()
                            + " for " + context.getResources().getResourceEntryName(view.getId()),
                    view.getHeight() >= min);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                assertTouchTargets(group.getChildAt(i), context, where);
            }
        }
    }
}

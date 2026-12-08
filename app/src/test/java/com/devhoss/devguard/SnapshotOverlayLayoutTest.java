package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * The four snapshot overlays must stay inside the window and keep 48dp actions at the
 * supported widths and font scales. Inflates and measures the real layouts.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SnapshotOverlayLayoutTest {

    private static final int[] WIDTHS = {360, 390, 411};
    private static final float[] FONT_SCALES = {1.0f, 1.3f};
    private static final int[] LAYOUTS = {
            R.layout.dialog_snapshot,
            R.layout.dialog_snapshot_forget,
            R.layout.dialog_snapshot_restore,
            R.layout.dialog_snapshot_replace,
            R.layout.dialog_snapshot_result,
    };

    @Test
    public void overlaysFitEveryWidthAndFontScale() {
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

                for (int layout : LAYOUTS) {
                    View root = android.view.LayoutInflater.from(context)
                            .inflate(layout, new FrameLayout(context), false);
                    root.measure(
                            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
                    String where = context.getResources().getResourceEntryName(layout)
                            + " @" + width + "dp/" + fontScale;
                    assertTrue(where + " measured too wide",
                            root.getMeasuredWidth() <= widthPx);
                    assertNoHorizontalOverflow(root, widthPx, where);
                    assertActionHeights(root, context, where);
                }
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

    private static void assertActionHeights(View view, Context context, String where) {
        if (view instanceof TextView && view.isClickable() && view.getHeight() > 0) {
            int min = (int) (48 * context.getResources().getDisplayMetrics().density) - 1;
            assertTrue(where + " action shorter than 48dp: " + view.getHeight(),
                    view.getHeight() >= min);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                assertActionHeights(group.getChildAt(i), context, where);
            }
        }
    }
}

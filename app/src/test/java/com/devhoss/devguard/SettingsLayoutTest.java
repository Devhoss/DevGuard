package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ScrollView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * The Settings surface must fit the real DG-01 dialog width (screen minus the 20dp
 * gutter on each side), keep 48dp targets, and scroll inside a constrained viewport.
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
                float density = context.getResources().getDisplayMetrics().density;
                int screenWidth = (int) (width * density);
                int dialogWidth = screenWidth - 2 * (int) (20 * density);
                int viewport = (int) (600 * density);
                String where = "settings @" + width + "dp/" + fontScale;

                View root = LayoutInflater.from(context)
                        .inflate(R.layout.dialog_settings, new FrameLayout(context), false);
                root.measure(
                        View.MeasureSpec.makeMeasureSpec(dialogWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(viewport, View.MeasureSpec.EXACTLY));
                root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());

                assertTrue(where + " must be the real overlay width",
                        root.getMeasuredWidth() == dialogWidth);
                assertTrue(where + " must respect the dialog viewport",
                        root.getMeasuredHeight() == viewport);
                assertNoHorizontalOverflow(root, 0, dialogWidth, where);
                assertTouchTargets(root, context, where);

                ScrollView scroll = (ScrollView) root;
                View content = scroll.getChildAt(0);
                assertTrue(where + " content should exceed the viewport",
                        content.getMeasuredHeight() > viewport);
                int maxScroll = content.getMeasuredHeight() - viewport;
                scroll.scrollTo(0, maxScroll);
                assertTrue(where + " must be scrollable", scroll.getScrollY() > 0);

                View lastRow = root.findViewById(R.id.action_widget_expanded);
                int rowBottom = bottomIn(lastRow, scroll) - scroll.getScrollY();
                int rowTop = rowBottom - lastRow.getHeight();
                assertTrue(where + " last widget row starts above the viewport: " + rowTop,
                        rowTop >= 0);
                assertTrue(where + " last widget row unreachable: "
                                + rowBottom + " > " + viewport,
                        rowBottom <= viewport);

                View note = root.findViewById(R.id.settings_local_note);
                int noteBottom = bottomIn(note, scroll) - scroll.getScrollY();
                int noteTop = noteBottom - note.getHeight();
                assertTrue(where + " privacy note starts above the viewport: " + noteTop,
                        noteTop >= 0);
                assertTrue(where + " privacy note unreachable: "
                                + noteBottom + " > " + viewport,
                        noteBottom <= viewport);
            }
        }
        RuntimeEnvironment.setQualifiers("w390dp-h800dp-xhdpi");
    }

    /** Bottom of a descendant in the ancestor's content coordinates. */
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

    private static void assertNoHorizontalOverflow(
            View view, int parentLeft, int widthPx, String where) {
        if (view.getVisibility() != View.VISIBLE) {
            return;
        }
        int left = parentLeft + view.getLeft();
        int right = parentLeft + view.getRight();
        assertTrue(where + " overflows: " + right + " > " + widthPx, right <= widthPx);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                assertNoHorizontalOverflow(group.getChildAt(i), left, widthPx, where);
            }
        }
    }

    private static void assertTouchTargets(View view, Context context, String where) {
        if (view.getVisibility() == View.VISIBLE
                && view.isClickable() && view.getHeight() > 0) {
            int min = (int) (48 * context.getResources().getDisplayMetrics().density) - 1;
            assertTrue(where + " target shorter than 48dp: " + view.getHeight(),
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

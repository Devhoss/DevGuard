package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Rect;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Home scroll geometry: no blank tail after the footer, real scrolling when short. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class HomeLayoutTest {

    private View inflate(int widthDp, int heightDp) {
        Context context = RuntimeEnvironment.getApplication();
        float density = context.getResources().getDisplayMetrics().density;
        View root = LayoutInflater.from(context)
                .inflate(R.layout.activity_main, new FrameLayout(context), false);
        int width = (int) (widthDp * density);
        int height = (int) (heightDp * density);
        root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        return root;
    }

    private int maxScroll(ScrollView scroll) {
        View console = scroll.getChildAt(0);
        int viewport = scroll.getHeight()
                - scroll.getPaddingTop() - scroll.getPaddingBottom();
        return Math.max(0, console.getMeasuredHeight() - viewport);
    }

    @Test
    public void noBlankTailAfterTheFooter() {
        View root = inflate(390, 844);
        ScrollView scroll = (ScrollView) root;
        int viewport = scroll.getHeight()
                - scroll.getPaddingTop() - scroll.getPaddingBottom();
        int maxScroll = maxScroll(scroll);

        Rect footer = new Rect();
        scroll.offsetDescendantRectToMyCoords(
                root.findViewById(R.id.btn_profiles), footer);
        float density = root.getResources().getDisplayMetrics().density;
        int intendedTail = (int) (8 * density);
        // The whole remaining range may only be the intended 8dp breathing space.
        assertTrue("unnecessary blank scroll range: maxScroll=" + maxScroll
                        + " intendedTail=" + intendedTail + " footer=" + footer.bottom
                        + " viewport=" + viewport,
                maxScroll <= intendedTail);
        assertTrue("footer must be visible without scrolling", footer.bottom <= viewport);
    }

    @Test
    public void shortViewportStillScrollsToTheFooter() {
        View root = inflate(390, 500);
        ScrollView scroll = (ScrollView) root;
        int viewport = scroll.getHeight()
                - scroll.getPaddingTop() - scroll.getPaddingBottom();
        int maxScroll = maxScroll(scroll);
        assertTrue("content must exceed a short viewport", maxScroll > 0);

        scroll.scrollTo(0, maxScroll);
        Rect footer = new Rect();
        scroll.offsetDescendantRectToMyCoords(
                root.findViewById(R.id.btn_profiles), footer);
        assertTrue("footer must be reachable",
                footer.bottom - scroll.getScrollY() <= viewport);
        assertTrue("footer must start inside the viewport",
                footer.top - scroll.getScrollY() >= 0);
    }
}

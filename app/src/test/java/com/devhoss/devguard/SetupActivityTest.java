package com.devhoss.devguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.devhoss.devguard.ui.DgTheme;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowToast;

/** ADB onboarding: DG theme integration, both permission states and the real actions. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SetupActivityTest {

    private static final int[] WIDTHS = {360, 390, 411};

    private Application application;
    private ActivityController<SetupActivity> controller;
    private SetupActivity activity;

    @Before
    public void setUp() {
        application = RuntimeEnvironment.getApplication();
        ThemeHelper.setMode(application, ThemeHelper.MODE_LIGHT);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
        }
        ThemeHelper.setMode(application, ThemeHelper.MODE_SYSTEM);
    }

    private SetupActivity launch() {
        controller = Robolectric.buildActivity(SetupActivity.class).setup();
        activity = controller.get();
        return activity;
    }

    private void relaunch() {
        controller.destroy();
        controller = null;
        launch();
    }

    private void grant() {
        shadowOf(application).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    @Test
    public void setupUsesTheDgThemeTokens() {
        launch();
        Context context = activity;
        DgTheme.Tokens tokens = DgTheme.get(context);

        assertNotNull(activity.findViewById(R.id.setup_root).getBackground());
        assertNotNull(activity.findViewById(R.id.setup_state_card).getBackground());
        assertNotNull(activity.findViewById(R.id.setup_command_lcd).getBackground());
        assertEquals(tokens.ink,
                ((TextView) activity.findViewById(R.id.setup_brand_title)).getCurrentTextColor());
        assertEquals(tokens.muted,
                ((TextView) activity.findViewById(R.id.setup_brand_subtitle)).getCurrentTextColor());
        assertEquals(tokens.lcdInk,
                ((TextView) activity.findViewById(R.id.setup_command)).getCurrentTextColor());
        assertEquals(tokens.lcdInk,
                ((TextView) activity.findViewById(R.id.setup_step_1)).getCurrentTextColor());
    }

    @Test
    public void lightAndDarkAppearancesResolveTheirOwnTokens() {
        for (int mode : new int[]{ThemeHelper.MODE_LIGHT, ThemeHelper.MODE_DARK}) {
            ThemeHelper.setMode(application, mode);
            launch();
            DgTheme.Tokens tokens = DgTheme.get(activity);
            assertEquals("mode " + mode, tokens.ink,
                    ((TextView) activity.findViewById(R.id.setup_brand_title))
                            .getCurrentTextColor());
            assertEquals("mode " + mode, tokens.muted,
                    ((TextView) activity.findViewById(R.id.setup_no_adb_note))
                            .getCurrentTextColor());
            relaunch();
        }
    }

    @Test
    public void themeKeySwitchesToTheOtherAppearance() {
        launch();
        assertEquals(ThemeHelper.MODE_LIGHT, ThemeHelper.getMode(activity));
        activity.findViewById(R.id.btn_theme).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals(ThemeHelper.MODE_DARK, ThemeHelper.getMode(activity));
    }

    @Test
    public void missingPermissionShowsTheRequiredState() {
        launch();
        TextView title = activity.findViewById(R.id.setup_state_title);
        TextView body = activity.findViewById(R.id.setup_state_body);
        ImageView icon = activity.findViewById(R.id.setup_state_icon);

        assertEquals(activity.getString(R.string.setup_required), title.getText().toString());
        assertEquals(activity.getString(R.string.setup_required_body), body.getText().toString());
        assertEquals(DgTheme.DANGER, title.getCurrentTextColor());
        assertEquals(DgTheme.DANGER, icon.getImageTintList().getDefaultColor());
    }

    @Test
    public void grantedPermissionShowsTheGrantedState() {
        grant();
        launch();
        TextView title = activity.findViewById(R.id.setup_state_title);
        TextView body = activity.findViewById(R.id.setup_state_body);
        ImageView icon = activity.findViewById(R.id.setup_state_icon);

        assertEquals(activity.getString(R.string.setup_granted), title.getText().toString());
        assertEquals(activity.getString(R.string.setup_granted_body), body.getText().toString());
        assertEquals(DgTheme.ACCENT, icon.getImageTintList().getDefaultColor());
    }

    @Test
    public void onResumeRefreshesThePermissionState() {
        launch();
        assertEquals(activity.getString(R.string.setup_required),
                ((TextView) activity.findViewById(R.id.setup_state_title)).getText().toString());
        grant();
        controller.pause().resume();
        assertEquals(activity.getString(R.string.setup_granted),
                ((TextView) activity.findViewById(R.id.setup_state_title)).getText().toString());
    }

    @Test
    public void commandIsTheRealAdbGrant() {
        launch();
        String command = ((TextView) activity.findViewById(R.id.setup_command))
                .getText().toString();
        assertEquals(AdbSetup.command(activity), command);
        assertTrue(command.contains("WRITE_SECURE_SETTINGS"));
        assertTrue(command.contains(activity.getPackageName()));
    }

    @Test
    public void copyActionPutsTheCommandOnTheClipboard() {
        launch();
        activity.findViewById(R.id.btn_copy).performClick();

        ClipboardManager clipboard = (ClipboardManager)
                application.getSystemService(Context.CLIPBOARD_SERVICE);
        assertNotNull(clipboard.getPrimaryClip());
        assertEquals(AdbSetup.command(activity),
                clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        assertEquals(activity.getString(R.string.command_copied),
                ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void recheckReportsTheRealPermissionState() {
        launch();
        activity.findViewById(R.id.btn_recheck).performClick();
        assertEquals(activity.getString(R.string.setup_recheck_failed),
                ShadowToast.getTextOfLatestToast());

        grant();
        activity.findViewById(R.id.btn_recheck).performClick();
        assertEquals(activity.getString(R.string.setup_granted),
                ShadowToast.getTextOfLatestToast());
        assertEquals(activity.getString(R.string.setup_granted),
                ((TextView) activity.findViewById(R.id.setup_state_title)).getText().toString());
    }

    @Test
    public void actionsExposeAccessibleLabelsAndTouchTargets() {
        launch();
        assertLabel(R.id.btn_back, R.string.dg_action_back);
        assertLabel(R.id.btn_theme, R.string.dg_theme_toggle);
        assertLabel(R.id.btn_copy, R.string.setup_copy_command);

        int minimum = dp(activity, 44);
        for (int id : new int[]{R.id.btn_back, R.id.btn_theme, R.id.btn_copy}) {
            View view = activity.findViewById(id);
            assertTrue("touch target " + id + ": " + view.getMeasuredHeight(),
                    view.getLayoutParams().height >= minimum);
        }
        assertTrue(activity.findViewById(R.id.btn_recheck).getLayoutParams().height
                >= dp(activity, 48));
    }

    private void assertLabel(int id, int stringId) {
        View view = activity.findViewById(id);
        assertEquals(activity.getString(stringId), view.getContentDescription());
        assertNotNull(view.createAccessibilityNodeInfo().getContentDescription());
    }

    @Test
    public void backKeyFinishesTheScreen() {
        launch();
        activity.findViewById(R.id.btn_back).performClick();
        assertTrue(activity.isFinishing());
    }

    @Test
    public void layoutDoesNotClipAtCommonPhoneWidths() {
        launch();
        for (int width : WIDTHS) {
            View root = activity.getLayoutInflater().inflate(R.layout.activity_setup,
                    new FrameLayout(activity), false);
            ((TextView) root.findViewById(R.id.setup_command))
                    .setText(AdbSetup.command(activity));
            int widthPx = dp(activity, width);
            root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dp(activity, 800),
                            View.MeasureSpec.AT_MOST));
            root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
            assertNoHorizontalOverflow(root, 0, widthPx, "setup @" + width + "dp");

            TextView command = root.findViewById(R.id.setup_command);
            assertTrue("command must have height at " + width + "dp", command.getHeight() > 0);
            assertNotNull(command.getLayout());
            assertEquals("command must not ellipsize at " + width + "dp",
                    0, command.getLayout().getEllipsisCount(0));
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void stepBadgesRenderTheirNumbersAtCommonWidths() {
        launch();
        int badgeSize = dp(activity, 28);
        int[] ids = {R.id.setup_step_1, R.id.setup_step_2, R.id.setup_step_3};
        for (int width : WIDTHS) {
            // Measure the live screen so the styling applied by SetupActivity is under test.
            View root = activity.findViewById(R.id.setup_root);
            int widthPx = dp(activity, width);
            root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dp(activity, 800),
                            View.MeasureSpec.AT_MOST));
            root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());

            for (int i = 0; i < ids.length; i++) {
                TextView badge = root.findViewById(ids[i]);
                String where = "step " + (i + 1) + " @" + width + "dp";
                assertEquals(where, badgeSize, badge.getWidth());
                assertEquals(where, badgeSize, badge.getHeight());

                int contentWidth = badge.getWidth()
                        - badge.getPaddingLeft() - badge.getPaddingRight();
                int contentHeight = badge.getHeight()
                        - badge.getPaddingTop() - badge.getPaddingBottom();
                assertTrue(where + " content area too small: "
                                + contentWidth + "x" + contentHeight,
                        contentWidth >= dp(activity, 16) && contentHeight >= dp(activity, 16));

                assertEquals(where, String.valueOf(i + 1), badge.getText().toString());
                assertNotNull(where, badge.getLayout());
                assertEquals(where + " must not ellipsize",
                        0, badge.getLayout().getEllipsisCount(0));
                assertTrue(where + " text wider than the content area",
                        badge.getLayout().getLineWidth(0) <= contentWidth);
                // The line box carries font leading, so measure the painted digit itself.
                android.graphics.Rect glyph = new android.graphics.Rect();
                String number = badge.getText().toString();
                badge.getPaint().getTextBounds(number, 0, number.length(), glyph);
                assertTrue(where + " glyph wider than the content area: "
                                + glyph.width() + " > " + contentWidth,
                        glyph.width() <= contentWidth);
                assertTrue(where + " glyph taller than the content area: "
                                + glyph.height() + " > " + contentHeight,
                        glyph.height() <= contentHeight);
                assertTrue(where + " glyph is empty", glyph.height() > 0);
                assertEquals(where + " must be centred horizontally",
                        Gravity.CENTER_HORIZONTAL,
                        badge.getGravity() & Gravity.HORIZONTAL_GRAVITY_MASK);
                assertEquals(where + " must be centred vertically",
                        Gravity.CENTER_VERTICAL,
                        badge.getGravity() & Gravity.VERTICAL_GRAVITY_MASK);
                assertEquals(where, DgTheme.get(activity).lcdInk,
                        badge.getCurrentTextColor());
            }
        }
    }

    @Test
    public void fullSizeLcdKeepsItsLargerBezel() {
        launch();
        View badge = activity.findViewById(R.id.setup_step_1);
        View lcd = activity.findViewById(R.id.setup_command_lcd);
        android.graphics.Rect padding = new android.graphics.Rect();

        assertTrue(badge.getBackground().getPadding(padding));
        assertTrue("badge must use the compact inset: " + padding.left,
                padding.left < dp(activity, 8));

        assertTrue(lcd.getBackground().getPadding(padding));
        assertTrue("full LCD keeps its bezel inset: " + padding.left,
                padding.left >= dp(activity, 14));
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
}

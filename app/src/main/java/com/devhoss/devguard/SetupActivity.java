package com.devhoss.devguard;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.DgUi;

/** One-time ADB permission onboarding, styled with the DG-01 interface system. */
public class SetupActivity extends Activity {

    private ImageView stateIcon;
    private TextView stateTitle;
    private TextView stateBody;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(R.style.AppTheme);
        DgTheme.applyToWindow(this);
        setContentView(R.layout.activity_setup);

        stateIcon = findViewById(R.id.setup_state_icon);
        stateTitle = findViewById(R.id.setup_state_title);
        stateBody = findViewById(R.id.setup_state_body);

        DgUi.root(findViewById(R.id.setup_root));
        DgUi.panel(findViewById(R.id.setup_state_card), true);
        DgUi.panel(findViewById(R.id.setup_command_panel));
        DgUi.lcd(findViewById(R.id.setup_command_lcd));
        ImageButton back = findViewById(R.id.btn_back);
        ImageButton theme = findViewById(R.id.btn_theme);
        ImageButton copy = findViewById(R.id.btn_copy);
        DgUi.iconButton(back);
        DgUi.iconButton(theme);
        DgUi.iconButton(copy);
        DgUi.hardButton(findViewById(R.id.btn_recheck), true);
        for (int id : new int[]{R.id.setup_step_1, R.id.setup_step_2, R.id.setup_step_3}) {
            DgUi.lcdBadge(findViewById(id));
        }

        DgTheme.Tokens t = DgTheme.get(this);
        ColorStateList ink = ColorStateList.valueOf(t.ink);
        back.setImageTintList(ink);
        theme.setImageTintList(ink);
        copy.setImageTintList(ColorStateList.valueOf(t.lcdInk));
        color(R.id.setup_brand_title, t.ink);
        color(R.id.setup_brand_subtitle, t.muted);
        color(R.id.setup_state_body, t.muted);
        color(R.id.setup_command, t.lcdInk);
        color(R.id.setup_command_label, t.muted);
        color(R.id.setup_no_adb_note, t.muted);
        for (int id : new int[]{R.id.setup_step_1, R.id.setup_step_2, R.id.setup_step_3}) {
            color(id, t.lcdInk);
        }

        ((TextView) findViewById(R.id.setup_command)).setText(AdbSetup.command(this));

        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        theme.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                DgTheme.setMode(SetupActivity.this,
                        DgTheme.isDark(SetupActivity.this) ? DgTheme.LIGHT : DgTheme.DARK);
                recreate();
            }
        });
        View.OnClickListener copyListener = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (AdbSetup.copyCommand(SetupActivity.this)) {
                    Ui.toast(SetupActivity.this, getString(R.string.command_copied));
                }
            }
        };
        copy.setOnClickListener(copyListener);
        findViewById(R.id.btn_recheck).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (DevSettings.hasPermission(SetupActivity.this)) {
                    refreshState();
                    Ui.toast(SetupActivity.this, getString(R.string.setup_granted));
                } else {
                    Ui.toast(SetupActivity.this, getString(R.string.setup_recheck_failed));
                }
            }
        });

        refreshState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ThemeHelper.applySystemBarIcons(this);
        refreshState();
    }

    private void color(int id, int color) {
        ((TextView) findViewById(id)).setTextColor(color);
    }

    private void refreshState() {
        boolean granted = DevSettings.hasPermission(this);
        stateTitle.setText(granted ? R.string.setup_granted : R.string.setup_required);
        stateBody.setText(granted ? R.string.setup_granted_body : R.string.setup_required_body);
        stateIcon.setImageResource(granted ? R.drawable.ic_check : R.drawable.ic_warn);
        stateIcon.setImageTintList(ColorStateList.valueOf(
                granted ? DgTheme.ACCENT : DgTheme.DANGER));
        stateTitle.setTextColor(granted ? DgTheme.get(this).ink : DgTheme.DANGER);
    }
}

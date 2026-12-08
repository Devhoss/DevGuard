package com.devhoss.devguard.profiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.R;
import com.devhoss.devguard.RefreshCenter;
import com.devhoss.devguard.SetupActivity;
import com.devhoss.devguard.ThemeHelper;
import com.devhoss.devguard.Ui;
import com.devhoss.devguard.environment.AndroidSettingGateway;
import com.devhoss.devguard.environment.ConfigDiff;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.environment.EnvironmentController;
import com.devhoss.devguard.environment.OperationResult;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingValue;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionActivity;
import com.devhoss.devguard.sessions.SessionStatus;
import com.devhoss.devguard.sessions.SessionController;
import com.devhoss.devguard.sessions.SessionRuntime;
import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.ui.DgOverlay;
import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.DgTypeface;
import com.devhoss.devguard.ui.DgUi;
import com.devhoss.devguard.ui.PanelDrawable;

import java.util.List;
import java.util.Map;

/**
 * Profile manager: browse saved environments, save the current one, and apply a profile
 * only after showing exactly what will change on the device.
 */
public class ProfilesActivity extends Activity {

    private ProfileStore store;
    private AndroidSettingGateway gateway;
    private LinearLayout listContainer;
    private View sessionCardView;
    private TextView sessionSummaryView;
    private TextView sessionDetailView;
    private View emptyCard;
    private View quickPanel;
    private View permissionCard;
    private TextView countView;
    private TextView unreadableView;
    private TextView profilesEmptyUsed;
    private LinearLayout quickList;

    private boolean receiverRegistered;
    private int sessionCardGeneration;
    private final BroadcastReceiver refreshReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            reload();
        }
    };

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(R.style.AppTheme);
        DgTheme.applyToWindow(this);
        setContentView(R.layout.activity_profiles);

        store = new ProfileStore(this);
        gateway = new AndroidSettingGateway(this);
        store.seedStarterTemplatesIfEmpty();

        listContainer = findViewById(R.id.profiles_list);
        sessionCardView = findViewById(R.id.session_card_profiles);
        sessionSummaryView = findViewById(R.id.session_profiles_summary);
        sessionDetailView = findViewById(R.id.session_profiles_detail);
        emptyCard = findViewById(R.id.profiles_empty);
        quickPanel = findViewById(R.id.profiles_quick_panel);
        permissionCard = findViewById(R.id.permission_card);
        countView = findViewById(R.id.profiles_count);
        unreadableView = findViewById(R.id.profiles_unreadable);
        profilesEmptyUsed = findViewById(R.id.profiles_empty_used);
        quickList = findViewById(R.id.profiles_quick_list);

        DgUi.root(findViewById(R.id.profiles_root));
        DgUi.lcd(findViewById(R.id.profiles_empty_lcd));
        DgUi.panel(findViewById(R.id.profiles_quick_panel));
        DgUi.panel(sessionCardView);
        DgUi.panel(permissionCard);
        DgUi.iconButton(findViewById(R.id.btn_back));
        DgUi.iconButton(findViewById(R.id.btn_theme));
        DgUi.hardButton(findViewById(R.id.btn_new_profile), true);
        DgUi.softButton(findViewById(R.id.btn_save_current));
        DgUi.hardButton(findViewById(R.id.btn_profiles_setup), true);
        DgUi.hardButton(findViewById(R.id.session_profiles_manage), true);
        DgUi.softButton(findViewById(R.id.btn_restore_templates));

        DgTheme.Tokens t = DgTheme.get(this);
        ((ImageButton) findViewById(R.id.btn_theme)).setImageTintList(
                android.content.res.ColorStateList.valueOf(t.ink));
        ((ImageButton) findViewById(R.id.btn_back)).setImageTintList(
                android.content.res.ColorStateList.valueOf(t.ink));
        colorText(R.id.profiles_brand_title, t.ink);
        colorText(R.id.profiles_brand_subtitle, t.muted);
        colorText(R.id.profiles_section_title, t.ink);
        colorText(R.id.profiles_count, t.muted);
        colorText(R.id.profiles_unreadable, t.muted);
        colorText(R.id.profiles_empty_slots, t.lcdInk);
        colorText(R.id.profiles_empty_used, t.lcdInk);
        colorText(R.id.profiles_empty_title, t.lcdInk);
        colorText(R.id.profiles_empty_hint, t.lcdInk);
        colorText(R.id.profiles_quick_label, t.muted);
        colorText(R.id.profiles_empty_note, t.muted);
        colorText(R.id.permission_title, DgTheme.DANGER);
        colorText(R.id.permission_body, t.muted);
        colorText(R.id.session_profiles_summary, t.ink);
        colorText(R.id.session_profiles_detail, t.muted);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_theme).setOnClickListener(v -> {
            int target = DgTheme.isDark(this) ? DgTheme.LIGHT : DgTheme.DARK;
            DgTheme.setMode(this, target);
            recreate();
        });
        findViewById(R.id.btn_new_profile).setOnClickListener(v ->
                openEditor(null, null, null));
        findViewById(R.id.btn_save_current).setOnClickListener(v -> openSaveCurrent());
        findViewById(R.id.btn_restore_templates).setOnClickListener(v -> restoreTemplates());
        findViewById(R.id.btn_profiles_setup).setOnClickListener(v ->
                startActivity(new Intent(this, SetupActivity.class)));
        findViewById(R.id.session_profiles_manage).setOnClickListener(v ->
                startActivity(new Intent(this, SessionActivity.class)));

        reload();
    }

    private void colorText(int id, int color) {
        ((TextView) findViewById(id)).setTextColor(color);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ThemeHelper.applySystemBarIcons(this);
        IntentFilter filter = new IntentFilter(RefreshCenter.ACTION_REFRESH);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(refreshReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(refreshReceiver, filter);
        }
        receiverRegistered = true;
        reload();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (receiverRegistered) {
            try {
                unregisterReceiver(refreshReceiver);
            } catch (RuntimeException ignored) {
                // Never registered.
            }
            receiverRegistered = false;
        }
    }

    @Override
    protected void onDestroy() {
        if (store != null) {
            store.close();
        }
        super.onDestroy();
    }

    private void reload() {
        if (isFinishing() || listContainer == null) {
            return;
        }
        permissionCard.setVisibility(
                DevSettings.hasPermission(this) ? View.GONE : View.VISIBLE);
        List<Profile> profiles = store.listProfiles();
        // Raw rows, including unreadable ones: they still consume capacity.
        int savedCount = store.countProfiles();
        countView.setText(getString(R.string.profiles_count,
                savedCount, ProfileStore.MAX_PROFILES - savedCount));

        int unreadable = Math.max(0, savedCount - profiles.size());
        if (unreadable > 0) {
            unreadableView.setVisibility(View.VISIBLE);
            unreadableView.setText(getResources().getQuantityString(
                    R.plurals.dg_unreadable_entries, unreadable, unreadable));
        } else {
            unreadableView.setVisibility(View.GONE);
        }

        // The LCD appears when nothing is readable, but its slot count is the raw row
        // count and damaged rows are disclosed: they are never presented as free.
        emptyCard.setVisibility(profiles.isEmpty() ? View.VISIBLE : View.GONE);
        profilesEmptyUsed.setText(getString(R.string.dg_slots_used, savedCount));
        refreshQuickStart(savedCount);

        refreshSessionCard();

        listContainer.removeAllViews();
        Map<SettingId, SettingValue> current =
                EnvironmentController.readCurrent(gateway).values();
        LayoutInflater inflater = getLayoutInflater();
        for (Profile profile : profiles) {
            View row = inflater.inflate(R.layout.row_profile, listContainer, false);
            bindRow(row, profile, current);
            listContainer.addView(row);
        }
    }

    /**
     * Shows the starter panel while any starter is missing, even when other profiles
     * exist, so templates can be added one by one without leaving Profiles.
     */
    private void refreshQuickStart(int savedCount) {
        List<Profile> templates = ProfileTemplates.starterTemplates(System.currentTimeMillis());
        boolean anyMissing = false;
        for (Profile template : templates) {
            if (!store.nameExists(template.name, null)) {
                anyMissing = true;
                break;
            }
        }
        quickPanel.setVisibility(anyMissing ? View.VISIBLE : View.GONE);
        if (anyMissing) {
            buildQuickStart(templates, savedCount);
        }
    }

    private void buildQuickStart(List<Profile> templates, int savedCount) {
        quickList.removeAllViews();
        DgTheme.Tokens t = DgTheme.get(this);
        boolean limit = savedCount >= ProfileStore.MAX_PROFILES;
        for (Profile template : templates) {
            boolean exists = store.nameExists(template.name, null);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));

            LinearLayout copy = new LinearLayout(this);
            copy.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(this);
            title.setText(template.name);
            title.setTextColor(t.ink);
            title.setTextSize(12);
            title.setTypeface(DgTypeface.monoBold(this));
            copy.addView(title);
            TextView desc = new TextView(this);
            desc.setText(template.description);
            desc.setTextColor(t.muted);
            desc.setTextSize(10);
            desc.setTypeface(DgTypeface.mono(this));
            copy.addView(desc);
            row.addView(copy, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView add = new TextView(this);
            add.setTextAppearance(R.style.DgText_HardButton_Small);
            add.setGravity(android.view.Gravity.CENTER);
            add.setTag(template.name);
            if (exists) {
                add.setText(R.string.dg_template_saved);
                add.setEnabled(false);
                add.setAlpha(0.55f);
                DgUi.softButton(add);
            } else if (limit) {
                add.setText(R.string.dg_template_limit);
                add.setEnabled(false);
                add.setAlpha(0.55f);
                DgUi.softButton(add);
            } else {
                add.setText(R.string.dg_template_add);
                DgUi.softButton(add);
                add.setOnClickListener(v -> addTemplate(template));
            }
            LinearLayout.LayoutParams addParams = new LinearLayout.LayoutParams(
                    Ui.dp(this, 64), Ui.dp(this, 48));
            addParams.leftMargin = Ui.dp(this, 10);
            row.addView(add, addParams);
            quickList.addView(row);
        }
    }

    private void addTemplate(Profile template) {
        try {
            store.createProfile(template);
            Ui.toast(this, getString(R.string.profile_saved_toast));
            reload();
        } catch (ProfileNameConflictException e) {
            Ui.toast(this, getString(R.string.profile_name_taken));
            reload();
        } catch (ProfileLimitException e) {
            Ui.toast(this, getString(
                    R.string.profiles_limit_reached, ProfileStore.MAX_PROFILES));
        } catch (IllegalArgumentException e) {
            Ui.toast(this, getString(R.string.profile_name_empty));
        }
    }

    private void restoreTemplates() {
        // Templates seed exactly once at first initialization; they return only
        // through this explicit action. Restoration is all-or-nothing.
        try {
            store.restoreStarterTemplates();
            Ui.toast(this, getString(R.string.profiles_restored_toast));
            reload();
        } catch (ProfileLimitException e) {
            Ui.toast(this, getString(
                    R.string.profiles_limit_reached, ProfileStore.MAX_PROFILES));
        }
    }

    /** Immutable session-blocker snapshot read on the background executor. */
    private static final class SessionCardData {
        boolean blocked;
        boolean failed;
        boolean malformed;
        String profileName;
        SessionStatus status;
        long remainingMsValue;
        SessionUi.ModeDisplay modeDisplay;

        static SessionCardData failed() {
            SessionCardData data = new SessionCardData();
            data.failed = true;
            data.blocked = true;
            return data;
        }
    }

    /**
     * Reloads the session card from persisted state on the bounded background
     * executor. Timers fail closed (hidden) until a successful read proves no
     * obligation exists; a generation token drops stale results.
     */
    private void refreshSessionCard() {
        final int generation = ++sessionCardGeneration;
        boolean queued = SessionUi.submit(() -> {
            SessionCardData loaded;
            try {
                loaded = loadSessionCardData();
            } catch (RuntimeException e) {
                loaded = SessionCardData.failed();
            }
            final SessionCardData result = loaded;
            runOnUiThread(() -> applySessionCard(generation, result));
        });
        if (!queued) {
            runOnUiThread(() -> applySessionCard(generation, SessionCardData.failed()));
        }
    }

    private SessionCardData loadSessionCardData() {
        SessionCardData data = new SessionCardData();
        SessionController controller = SessionRuntime.controller(this);
        try {
            String blockingId = controller.blockingSessionId();
            if (blockingId == null) {
                return data;
            }
            data.blocked = true;
            Session session = controller.sessionOf(blockingId);
            if (session == null) {
                data.malformed = true;
                return data;
            }
            data.profileName = session.profileName;
            data.status = session.status;
            data.remainingMsValue = controller.remainingMs(session);
            data.modeDisplay = SessionUi.modeDisplay(
                    session.schedulingMode, SessionUi.canScheduleExactAlarms(this));
            return data;
        } finally {
            controller.close();
        }
    }

    private void applySessionCard(int generation, SessionCardData data) {
        if (generation != sessionCardGeneration || isFinishing() || isDestroyed()) {
            return;
        }
        if (!data.blocked && !data.failed) {
            sessionCardView.setVisibility(View.GONE);
        } else {
            sessionCardView.setVisibility(View.VISIBLE);
            if (data.failed) {
                sessionSummaryView.setText(getString(R.string.session_dashboard_attention,
                        getString(R.string.session_screen_title)));
                sessionDetailView.setText(R.string.session_op_failed);
            } else if (data.malformed) {
                sessionSummaryView.setText(getString(R.string.session_dashboard_attention,
                        getString(R.string.session_screen_title)));
                sessionDetailView.setText(R.string.session_profiles_blocked_review);
            } else if (data.status == SessionStatus.ACTIVE) {
                sessionSummaryView.setText(getString(R.string.session_dashboard_remaining,
                        data.profileName, SessionUi.formatRemaining(data.remainingMsValue)));
                sessionDetailView.setText(getString(R.string.session_profiles_blocked_active,
                        getString(modeTextRes(data.modeDisplay))));
            } else if (data.status == SessionStatus.ACTIVE_PARTIAL) {
                sessionSummaryView.setText(getString(R.string.session_dashboard_active_partial,
                        data.profileName, SessionUi.formatRemaining(data.remainingMsValue)));
                sessionDetailView.setText(getString(R.string.session_profiles_blocked_active,
                        getString(modeTextRes(data.modeDisplay))));
            } else {
                sessionSummaryView.setText(getString(R.string.session_dashboard_attention,
                        data.profileName));
                sessionDetailView.setText(R.string.session_profiles_blocked_review);
            }
        }
    }

    private static int modeTextRes(SessionUi.ModeDisplay display) {
        if (display == null) {
            return R.string.session_mode_inexact;
        }
        switch (display) {
            case EXACT:
                return R.string.session_mode_exact;
            case EXACT_UNAVAILABLE:
                return R.string.session_mode_exact_revoked;
            case FALLBACK:
                return R.string.session_mode_exact_fallback;
            case INEXACT:
            default:
                return R.string.session_mode_inexact;
        }
    }

    private void bindRow(
            View row, Profile profile, Map<SettingId, SettingValue> current) {
        DgUi.panel(row);
        TextView name = row.findViewById(R.id.profile_name);
        TextView state = row.findViewById(R.id.profile_state);
        TextView description = row.findViewById(R.id.profile_description);
        TextView detail = row.findViewById(R.id.profile_detail);

        name.setText(profile.name);

        int sdk = Build.VERSION.SDK_INT;
        ConfigDiff.MatchState matchState = ConfigDiff.matchState(
                profile.config, current, sdk, EnvironmentController.engineSupported());
        state.setText(shortStateLabel(matchState));
        int statusColor = statusColor(matchState);
        state.setTextColor(DgTheme.get(this).ink);
        DgUi.led(row.findViewById(R.id.profile_led), statusColor);

        if (profile.description.isEmpty()) {
            description.setVisibility(View.GONE);
        } else {
            description.setVisibility(View.VISIBLE);
            description.setText(profile.description);
        }
        detail.setText(detailText(profile, current, matchState));

        GridLayout actions = row.findViewById(R.id.profile_actions);
        boolean twoColumns = getResources().getConfiguration().screenWidthDp < 390
                || getResources().getConfiguration().fontScale > 1.15f;
        actions.setColumnCount(twoColumns ? 2 : 4);

        TextView apply = row.findViewById(R.id.profile_action_apply);
        TextView edit = row.findViewById(R.id.profile_action_edit);
        TextView duplicate = row.findViewById(R.id.profile_action_duplicate);
        TextView delete = row.findViewById(R.id.profile_action_delete);
        DgUi.hardButton(apply, false);
        DgUi.softButton(edit);
        DgUi.softButton(duplicate);
        DgUi.softButton(delete);
        delete.setTextColor(DgTheme.accentText(this));

        apply.setOnClickListener(v -> showApplyPreview(profile));
        edit.setOnClickListener(v -> openEditor(profile.id, null, null));
        duplicate.setOnClickListener(v -> showDuplicateDialog(profile));
        delete.setOnClickListener(v -> showDeleteConfirm(profile));
    }

    private String shortStateLabel(ConfigDiff.MatchState state) {
        switch (state) {
            case APPLIED:
                return getString(R.string.dg_state_applied);
            case PARTIALLY_APPLIED:
                return getString(R.string.dg_state_partial);
            case UNSUPPORTED:
                return getString(R.string.dg_state_unsupported);
            case CUSTOM:
            default:
                return getString(R.string.dg_state_custom);
        }
    }

    private int statusColor(ConfigDiff.MatchState state) {
        DgTheme.Tokens t = DgTheme.get(this);
        switch (state) {
            case APPLIED:
                return DgTheme.ACCENT;
            case PARTIALLY_APPLIED:
                return DgTheme.WARN;
            case UNSUPPORTED:
                return DgTheme.DANGER;
            case CUSTOM:
            default:
                return t.muted;
        }
    }

    private String detailText(
            Profile profile,
            Map<SettingId, SettingValue> current,
            ConfigDiff.MatchState matchState) {
        String text;
        switch (matchState) {
            case APPLIED:
                text = getString(R.string.profile_detail_applied);
                break;
            case PARTIALLY_APPLIED:
                text = getString(R.string.profile_detail_partly);
                break;
            case UNSUPPORTED:
                text = getString(R.string.profile_detail_unsupported);
                break;
            case CUSTOM:
            default:
                text = getString(R.string.profile_detail_custom);
                break;
        }
        if (matchState != ConfigDiff.MatchState.UNSUPPORTED
                && hasUnsupportedRequest(profile, current)) {
            text = text + " " + getString(R.string.profile_detail_some_unsupported);
        }
        return text;
    }

    private boolean hasUnsupportedRequest(
            Profile profile, Map<SettingId, SettingValue> current) {
        for (SettingId id : profile.config.requestedIds()) {
            if (!SettingRegistry.isSupportedAt(id, Build.VERSION.SDK_INT)
                    || !EnvironmentController.isEngineSupported(id)) {
                return true;
            }
        }
        return false;
    }

    private void openEditor(String profileId, String configJson, String nameHint) {
        Intent intent = new Intent(this, ProfileEditorActivity.class);
        if (profileId != null) {
            intent.putExtra(ProfileEditorActivity.EXTRA_PROFILE_ID, profileId);
        }
        if (configJson != null) {
            intent.putExtra(ProfileEditorActivity.EXTRA_CONFIG_JSON, configJson);
        }
        if (nameHint != null) {
            intent.putExtra(ProfileEditorActivity.EXTRA_NAME_HINT, nameHint);
        }
        startActivity(intent);
    }

    private void openSaveCurrent() {
        EnvironmentConfig recovery = EnvironmentController.readCurrent(gateway);
        EnvironmentConfig.Builder builder = EnvironmentConfig.builder();
        for (SettingId id : SettingRegistry.all()) {
            SettingValue value = recovery.value(id);
            if (value != null) {
                builder.put(id, value);
            }
        }
        String nameHint = uniqueSaveCurrentName();
        openEditor(null, builder.build().toJson().toString(), nameHint);
    }

    private String uniqueSaveCurrentName() {
        String base = getString(R.string.editor_save_current_title);
        if (!store.nameExists(base, null)) {
            return base;
        }
        for (int i = 2; ; i++) {
            String candidate = base + " " + i;
            if (!store.nameExists(candidate, null)) {
                return candidate;
            }
        }
    }

    private void showApplyPreview(Profile profile) {
        if (!DevSettings.hasPermission(this)) {
            new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                    .setTitle(R.string.setup_required)
                    .setMessage(R.string.setup_required_body)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.action_setup,
                            (dialog, which) -> startActivity(
                                    new Intent(ProfilesActivity.this, SetupActivity.class)))
                    .show();
            return;
        }

        Map<SettingId, SettingValue> current =
                EnvironmentController.readCurrent(gateway).values();
        List<ConfigDiff.Entry> diff = ConfigDiff.diff(profile.config, current);

        View content = getLayoutInflater().inflate(R.layout.dialog_apply_profile,
                new FrameLayout(this), false);
        content.setBackground(new PanelDrawable(this, false));
        DgTheme.Tokens t = DgTheme.get(this);
        tintAllText(content, t.ink);

        ((TextView) content.findViewById(R.id.apply_profile_name)).setText(profile.name);
        TextView review = content.findViewById(R.id.apply_review);
        LinearLayout lines = content.findViewById(R.id.apply_diff_container);
        boolean anyRequested = false;
        for (ConfigDiff.Entry entry : diff) {
            if (entry.requested == null) {
                continue;
            }
            anyRequested = true;
            TextView line = new TextView(this);
            line.setText(ProfileUi.previewLine(this, entry, Build.VERSION.SDK_INT));
            line.setTypeface(DgTypeface.mono(this));
            line.setTextSize(12);
            line.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
            switch (entry.state) {
                case WILL_CHANGE:
                    line.setTextColor(t.ink);
                    break;
                case CURRENT_UNKNOWN:
                    line.setTextColor(DgTheme.DANGER);
                    break;
                case ALREADY_MATCHES:
                default:
                    line.setTextColor(t.muted);
                    break;
            }
            lines.addView(line);
        }
        if (!anyRequested) {
            TextView line = new TextView(this);
            line.setText(R.string.preview_nothing_requested);
            line.setTextColor(t.muted);
            line.setTypeface(DgTypeface.mono(this));
            line.setTextSize(12);
            lines.addView(line);
        }
        if (review != null) {
            review.setTextColor(t.muted);
        }

        TextView cancel = content.findViewById(R.id.apply_cancel);
        TextView confirm = content.findViewById(R.id.apply_confirm);
        DgUi.softButton(cancel);
        DgUi.hardButton(confirm, false);
        Dialog dialog = DgOverlay.show(this, content);
        cancel.setOnClickListener(v -> dialog.dismiss());
        confirm.setOnClickListener(v -> {
            dialog.dismiss();
            applyProfile(profile);
        });
    }

    private void applyProfile(Profile profile) {
        OperationResult result = EnvironmentController.apply(
                gateway, profile.config, Build.VERSION.SDK_INT);
        RefreshCenter.refreshAll(this);
        reload();
        showResultDialog(profile, result);
    }

    private void showResultDialog(Profile profile, OperationResult result) {
        View content = getLayoutInflater().inflate(R.layout.dialog_apply_result,
                new FrameLayout(this), false);
        content.setBackground(new PanelDrawable(this, false));
        DgTheme.Tokens t = DgTheme.get(this);
        tintAllText(content, t.ink);

        int titleRes = result.status == OperationResult.Status.SUCCESS
                ? R.string.dg_apply_result_applied
                : result.status == OperationResult.Status.PARTIAL
                        ? R.string.dg_apply_result_partial
                        : R.string.dg_apply_result_failed;
        ((TextView) content.findViewById(R.id.result_title)).setText(titleRes);
        ((TextView) content.findViewById(R.id.result_profile_name)).setText(profile.name);

        DgUi.led(content.findViewById(R.id.result_led),
                result.status == OperationResult.Status.SUCCESS
                        ? DgTheme.ACCENT
                        : result.status == OperationResult.Status.PARTIAL
                                ? DgTheme.WARN
                                : DgTheme.DANGER);

        LinearLayout lcd = content.findViewById(R.id.result_lcd);
        DgUi.lcd(lcd);
        LinearLayout lines = content.findViewById(R.id.result_lines_container);
        int total = 0;
        int applied = 0;
        int matched = 0;
        for (OperationResult.SettingResult setting : result.settings) {
            if (setting.requested == null) {
                continue;
            }
            total++;
            if (setting.status == OperationResult.SettingStatus.APPLIED) {
                applied++;
            } else if (setting.status == OperationResult.SettingStatus.ALREADY_MATCHES) {
                matched++;
            }
            addResultLine(lines, setting, t);
        }

        content.findViewById(R.id.result_divider).setBackgroundColor(
                (t.lcdInk & 0x00FFFFFF) | 0x55000000);
        TextView summary = content.findViewById(R.id.result_summary);
        summary.setText(getString(R.string.dg_apply_summary, applied, matched, total));
        summary.setTextColor(t.lcdInk);

        TextView note = content.findViewById(R.id.result_note);
        note.setText(result.status == OperationResult.Status.SUCCESS
                ? R.string.dg_result_note_success : R.string.dg_result_note_partial);
        note.setTextColor(t.muted);

        TextView done = content.findViewById(R.id.result_done);
        DgUi.hardButton(done, false);
        Dialog dialog = DgOverlay.show(this, content);
        done.setOnClickListener(v -> dialog.dismiss());
    }

    private void addResultLine(
            LinearLayout container, OperationResult.SettingResult setting, DgTheme.Tokens t) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(Ui.dp(this, 5), Ui.dp(this, 2), Ui.dp(this, 5), Ui.dp(this, 2));

        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        TextView left = new TextView(this);
        left.setTypeface(DgTypeface.lcd(this));
        left.setTextSize(20);
        left.setText(getString(R.string.dg_result_line,
                ProfileUi.label(this, setting.id),
                ProfileUi.formatValue(this, setting.requested)));
        TextView right = new TextView(this);
        right.setTypeface(DgTypeface.lcd(this));
        right.setTextSize(20);
        right.setGravity(android.view.Gravity.END);
        right.setText(resultStatusText(setting.status));
        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        line.addView(left, leftParams);
        line.addView(right);

        boolean failed = setting.status == OperationResult.SettingStatus.FAILED
                || setting.status == OperationResult.SettingStatus.UNSUPPORTED
                || setting.status == OperationResult.SettingStatus.SKIPPED_INVALID;
        int ink = failed ? t.lcd : t.lcdInk;
        left.setTextColor(ink);
        right.setTextColor(ink);
        if (failed) {
            android.graphics.drawable.GradientDrawable invert =
                    new android.graphics.drawable.GradientDrawable();
            invert.setColor(t.lcdInk);
            invert.setCornerRadius(DgTheme.dp(this, 2));
            block.setBackground(invert);
        }
        block.addView(line);

        if (failed) {
            // The observed read-back, not a claim that the old value survived.
            TextView observed = new TextView(this);
            observed.setTypeface(DgTypeface.mono(this));
            observed.setTextSize(10);
            observed.setText(ProfileUi.failureDetail(this, setting.reason, setting.after));
            observed.setTextColor(t.lcd);
            block.addView(observed);
        }
        container.addView(block);
    }

    private int resultStatusText(OperationResult.SettingStatus status) {
        switch (status) {
            case APPLIED:
                return R.string.dg_result_status_ok;
            case ALREADY_MATCHES:
                return R.string.dg_result_status_already;
            case UNSUPPORTED:
                return R.string.dg_result_status_unsupported;
            case FAILED:
                return R.string.dg_result_status_failed;
            case SKIPPED_INVALID:
                return R.string.dg_result_status_skipped;
            case NOT_REQUESTED:
            default:
                return R.string.dg_result_status_skipped;
        }
    }

    private void tintAllText(View view, int color) {
        if (view instanceof TextView) {
            ((TextView) view).setTextColor(color);
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                tintAllText(group.getChildAt(i), color);
            }
        }
    }

    private void showDuplicateDialog(Profile profile) {
        EditText input = new EditText(this);
        input.setHint(R.string.profile_duplicate_name_hint);
        input.setSingleLine(true);
        input.setText(uniqueCopyName(profile.name));
        input.setSelection(input.getText().length());

        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.profile_duplicate_title)
                .setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.profile_duplicate, (dialog, which) -> {
                    String newName = input.getText().toString();
                    try {
                        if (store.duplicateProfile(profile.id, newName) != null) {
                            Ui.toast(this, getString(R.string.profile_duplicated_toast));
                            reload();
                        }
                    } catch (ProfileNameConflictException e) {
                        Ui.toast(this, getString(R.string.profile_name_taken));
                    } catch (ProfileLimitException e) {
                        Ui.toast(this, getString(
                                R.string.profiles_limit_reached, ProfileStore.MAX_PROFILES));
                    } catch (IllegalArgumentException e) {
                        Ui.toast(this, getString(R.string.profile_name_empty));
                    }
                })
                .show();
    }

    private String uniqueCopyName(String sourceName) {
        String base = sourceName + " copy";
        if (!store.nameExists(base, null)) {
            return base;
        }
        for (int i = 2; ; i++) {
            String candidate = base + " " + i;
            if (!store.nameExists(candidate, null)) {
                return candidate;
            }
        }
    }

    private void showDeleteConfirm(Profile profile) {
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.profile_delete_confirm_title)
                .setMessage(getString(
                        R.string.profile_delete_confirm_body, profile.name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.profile_delete, (dialog, which) -> {
                    if (store.deleteProfile(profile.id)) {
                        Ui.toast(this, getString(R.string.profile_deleted_toast));
                        reload();
                    }
                })
                .show();
    }

}

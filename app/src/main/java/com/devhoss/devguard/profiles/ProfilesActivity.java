package com.devhoss.devguard.profiles;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.ScrollView;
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
import com.devhoss.devguard.sessions.SchedulingMode;
import com.devhoss.devguard.sessions.Session;
import com.devhoss.devguard.sessions.SessionActivity;
import com.devhoss.devguard.sessions.SessionStatus;
import com.devhoss.devguard.sessions.SessionConflictException;
import com.devhoss.devguard.sessions.SessionController;
import com.devhoss.devguard.sessions.SessionRuntime;
import com.devhoss.devguard.sessions.SessionUi;
import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.DgUi;
import com.devhoss.devguard.ui.PanelDrawable;

import java.util.List;
import java.util.Map;

/**
 * Profile manager: browse saved environments, save the current one, and apply a profile
 * only after showing exactly what will change on the device.
 */
public class ProfilesActivity extends Activity {

    private static final int REQUEST_EXACT_ALARM = 1202;
    private static final int REQUEST_NOTIFICATIONS = 1203;

    private ProfileStore store;
    private AndroidSettingGateway gateway;
    private LinearLayout listContainer;
    private View sessionCardView;
    private TextView sessionSummaryView;
    private TextView sessionDetailView;
    private View emptyCard;
    private View permissionCard;
    private TextView countView;

    private boolean receiverRegistered;
    private AlertDialog sessionDialog;
    private RadioGroup sessionDurationGroup;
    private RadioGroup sessionSchedulingGroup;
    private EditText sessionCustomDuration;
    private TextView sessionExactWarning;
    private TextView sessionOpenExact;
    private TextView sessionInexactDisclosure;
    private TextView sessionDurationError;
    private TextView sessionStartButton;
    private boolean sessionStartInFlight;
    private View sessionDialogContent;
    private boolean timerBlocked = true;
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
        ThemeHelper.applySystemBarIcons(this);

        store = new ProfileStore(this);
        gateway = new AndroidSettingGateway(this);
        store.seedStarterTemplatesIfEmpty();

        listContainer = findViewById(R.id.profiles_list);
        sessionCardView = findViewById(R.id.session_card_profiles);
        sessionSummaryView = findViewById(R.id.session_profiles_summary);
        sessionDetailView = findViewById(R.id.session_profiles_detail);
        findViewById(R.id.session_profiles_manage).setOnClickListener(v ->
                startActivity(new Intent(this, SessionActivity.class)));
        emptyCard = findViewById(R.id.profiles_empty);
        permissionCard = findViewById(R.id.permission_card);
        countView = findViewById(R.id.profiles_count);
        DgUi.root(findViewById(R.id.profiles_root));
        DgUi.panel(sessionCardView);
        DgUi.panel(permissionCard);
        DgUi.hardButton(findViewById(R.id.btn_new_profile), true);
        DgUi.hardButton(findViewById(R.id.btn_save_current), false);
        DgUi.hardButton(findViewById(R.id.btn_restore_templates), true);
        DgUi.hardButton(findViewById(R.id.btn_profiles_setup), true);

        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_new_profile).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openEditor(null, null, null);
            }
        });
        findViewById(R.id.btn_save_current).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSaveCurrent();
            }
        });
        findViewById(R.id.btn_restore_templates).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // Templates seed exactly once at first initialization; they return
                // only through this explicit action. Restoration is all-or-nothing:
                // if it would exceed the profile limit the store inserts nothing.
                try {
                    store.restoreStarterTemplates();
                    Ui.toast(ProfilesActivity.this,
                            getString(R.string.profiles_restored_toast));
                    reload();
                } catch (ProfileLimitException e) {
                    Ui.toast(ProfilesActivity.this, getString(
                            R.string.profiles_limit_reached, ProfileStore.MAX_PROFILES));
                }
            }
        });
        findViewById(R.id.btn_profiles_setup).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ProfilesActivity.this, SetupActivity.class));
            }
        });

        reload();
    }

    // Pre-API-33 registerReceiver has no exported-flag overload; the broadcast is
    // package-scoped (setPackage by RefreshCenter) either way.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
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
        countView.setText(getString(R.string.profiles_count, profiles.size()));
        emptyCard.setVisibility(profiles.isEmpty() ? View.VISIBLE : View.GONE);

        refreshSessionCard();

        listContainer.removeAllViews();
        Map<SettingId, SettingValue> current =
                EnvironmentController.readCurrent(gateway).values();
        LayoutInflater inflater = getLayoutInflater();
        for (Profile profile : profiles) {
            View row = inflater.inflate(R.layout.row_profile, listContainer, false);
            bindRow(row, profile, current, timerBlocked);
            listContainer.addView(row);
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
        timerBlocked = true;
        applyTimerVisibility();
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
        timerBlocked = data.blocked || data.failed;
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
                sessionDetailView.setText(getString(R.string.session_profiles_blocked_active)
                        + " " + getString(modeTextRes(data.modeDisplay)));
            } else if (data.status == SessionStatus.ACTIVE_PARTIAL) {
                sessionSummaryView.setText(getString(R.string.session_dashboard_active_partial,
                        data.profileName, SessionUi.formatRemaining(data.remainingMsValue)));
                sessionDetailView.setText(getString(R.string.session_profiles_blocked_active)
                        + " " + getString(modeTextRes(data.modeDisplay)));
            } else {
                sessionSummaryView.setText(getString(R.string.session_dashboard_attention,
                        data.profileName));
                sessionDetailView.setText(R.string.session_profiles_blocked_review);
            }
        }
        applyTimerVisibility();
    }

    private void applyTimerVisibility() {
        if (listContainer == null) {
            return;
        }
        for (int i = 0; i < listContainer.getChildCount(); i++) {
            View timer = listContainer.getChildAt(i)
                    .findViewById(R.id.profile_action_timer);
            if (timer != null) {
                timer.setVisibility(timerBlocked ? View.GONE : View.VISIBLE);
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
            View row, Profile profile, Map<SettingId, SettingValue> current, boolean timerBlocked) {
        TextView name = row.findViewById(R.id.profile_name);
        TextView state = row.findViewById(R.id.profile_state);
        TextView description = row.findViewById(R.id.profile_description);
        TextView detail = row.findViewById(R.id.profile_detail);

        name.setText(profile.name);

        int sdk = Build.VERSION.SDK_INT;
        ConfigDiff.MatchState matchState = ConfigDiff.matchState(
                profile.config, current, sdk, EnvironmentController.engineSupported());
        state.setText(ProfileUi.stateLabel(this, matchState));
        state.setTextColor(getColor(matchState == ConfigDiff.MatchState.APPLIED
                ? R.color.accent_ink
                : matchState == ConfigDiff.MatchState.CUSTOM
                        ? R.color.text_secondary
                        : R.color.warn_ink));

        if (profile.description.isEmpty()) {
            description.setVisibility(View.GONE);
        } else {
            description.setVisibility(View.VISIBLE);
            description.setText(profile.description);
        }
        detail.setText(detailText(profile, current, matchState));
        row.setBackground(new PanelDrawable(this, false));
        row.setElevation(DgTheme.dp(this, 4));
        DgUi.hardButton(row.findViewById(R.id.profile_action_apply), true);
        DgUi.hardButton(row.findViewById(R.id.profile_action_timer), false);
        DgUi.hardButton(row.findViewById(R.id.profile_action_edit), false);
        DgUi.hardButton(row.findViewById(R.id.profile_action_duplicate), false);
        TextView deleteButton = row.findViewById(R.id.profile_action_delete);
        DgUi.hardButton(deleteButton, false);
        deleteButton.setTextColor(DgTheme.DANGER);

        row.findViewById(R.id.profile_action_apply).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showApplyPreview(profile);
                    }
                });
        row.findViewById(R.id.profile_action_timer).setVisibility(
                timerBlocked ? View.GONE : View.VISIBLE);
        row.findViewById(R.id.profile_action_timer).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showSessionStartDialog(profile);
                    }
                });
        row.findViewById(R.id.profile_action_edit).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openEditor(profile.id, null, null);
                    }
                });
        row.findViewById(R.id.profile_action_duplicate).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showDuplicateDialog(profile);
                    }
                });
        row.findViewById(R.id.profile_action_delete).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showDeleteConfirm(profile);
                    }
                });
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
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Ui.dp(this, 20);
        content.setPadding(padding, padding, padding, padding);
        boolean anyRequested = false;
        for (ConfigDiff.Entry entry : diff) {
            if (entry.requested == null) {
                continue;
            }
            anyRequested = true;
            TextView line = new TextView(this);
            line.setText(ProfileUi.previewLine(this, entry, Build.VERSION.SDK_INT));
            line.setTextColor(getColor(R.color.text_primary));
            line.setTextSize(14);
            line.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
            content.addView(line);
        }
        if (!anyRequested) {
            TextView line = new TextView(this);
            line.setText(R.string.preview_nothing_requested);
            line.setTextColor(getColor(R.color.text_primary));
            line.setTextSize(14);
            content.addView(line);
        }
        content.setBackground(new PanelDrawable(this, false));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(profile.name)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.profile_apply_confirm,
                        (dialog, which) -> applyProfile(profile))
                .show();
    }

    private void applyProfile(Profile profile) {
        OperationResult result = EnvironmentController.apply(
                gateway, profile.config, Build.VERSION.SDK_INT);
        RefreshCenter.refreshAll(this);
        reload();
        if (result.status == OperationResult.Status.SUCCESS) {
            if (profile.config.requestedIds().isEmpty()) {
                Ui.toast(this, getString(R.string.profiles_apply_no_changes));
            } else {
                Ui.toast(this, getString(R.string.profile_apply_success));
            }
            return;
        }
        showResultDialog(profile, result);
    }

    private void showResultDialog(Profile profile, OperationResult result) {
        StringBuilder body = new StringBuilder();
        body.append(getString(
                result.status == OperationResult.Status.PARTIAL
                        ? R.string.profile_apply_partial
                        : R.string.profile_apply_failure,
                profile.name));
        for (OperationResult.SettingResult setting : result.settings) {
            if (setting.requested == null || setting.isSatisfied()) {
                continue;
            }
            body.append('\n');
            body.append(ProfileUi.label(this, setting.id));
            body.append(": ");
            body.append(ProfileUi.reasonText(this, setting.reason));
        }
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.profile_apply_result_title)
                .setMessage(body.toString())
                .setPositiveButton(android.R.string.ok, null)
                .show();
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

    // ------------------------------------------------------------ timed sessions

    private void showSessionStartDialog(Profile profile) {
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

        View content = getLayoutInflater().inflate(R.layout.dialog_session_start, null);
        sessionDialogContent = content;
        ((TextView) content.findViewById(R.id.session_dialog_profile_name))
                .setText(profile.name);
        sessionDurationGroup = content.findViewById(R.id.session_duration_group);
        sessionSchedulingGroup = content.findViewById(R.id.session_scheduling_group);
        sessionCustomDuration = content.findViewById(R.id.session_duration_custom_minutes);
        sessionExactWarning = content.findViewById(R.id.session_exact_warning);
        sessionOpenExact = content.findViewById(R.id.session_open_exact_settings);
        sessionInexactDisclosure = content.findViewById(R.id.session_inexact_disclosure);
        sessionDurationError = content.findViewById(R.id.session_duration_error);
        sessionStartButton = content.findViewById(R.id.session_start_confirm);
        content.setBackground(new PanelDrawable(this, false));
        DgUi.hardButton(content.findViewById(R.id.session_dialog_cancel), false);
        DgUi.hardButton(sessionStartButton, true);
        DgUi.hardButton(content.findViewById(R.id.session_open_exact_settings), false);

        sessionDurationGroup.setOnCheckedChangeListener((group, checkedId) -> {
            sessionCustomDuration.setEnabled(checkedId == R.id.session_dur_custom);
            sessionDurationError.setVisibility(View.GONE);
            if (checkedId == R.id.session_dur_custom) {
                sessionCustomDuration.requestFocus();
            }
        });
        sessionSchedulingGroup.setOnCheckedChangeListener((group, checkedId) ->
                refreshSessionDialogState());
        sessionOpenExact.setOnClickListener(v -> openExactAlarmSettings());
        content.findViewById(R.id.session_dialog_cancel).setOnClickListener(v -> {
            if (sessionDialog != null) {
                sessionDialog.dismiss();
            }
        });
        sessionStartButton.setOnClickListener(v -> onSessionStartClicked(profile));

        sessionDialog = Ui.dialog(this).setView(content).create();
        refreshSessionDialogState();
        sessionDialog.show();
    }

    private void refreshSessionDialogState() {
        if (sessionSchedulingGroup == null) {
            return;
        }
        boolean exactChosen =
                sessionSchedulingGroup.getCheckedRadioButtonId() == R.id.session_sched_exact;
        boolean exactBlocked = exactChosen && !SessionUi.canScheduleExactAlarms(this);
        sessionExactWarning.setVisibility(exactBlocked ? View.VISIBLE : View.GONE);
        sessionOpenExact.setVisibility(exactBlocked ? View.VISIBLE : View.GONE);
        sessionInexactDisclosure.setVisibility(
                !exactChosen || exactBlocked ? View.VISIBLE : View.GONE);
        sessionStartButton.setEnabled(!exactBlocked);
        sessionStartButton.setAlpha(exactBlocked ? 0.5f : 1f);
    }

    private void openExactAlarmSettings() {
        Uri packageUri = Uri.parse("package:" + getPackageName());
        try {
            startActivityForResult(
                    new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri),
                    REQUEST_EXACT_ALARM);
        } catch (ActivityNotFoundException e) {
            try {
                startActivityForResult(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
                        REQUEST_EXACT_ALARM);
            } catch (ActivityNotFoundException ignored) {
                // No settings surface on this device; the exact choice stays blocked.
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_EXACT_ALARM
                && sessionDialog != null && sessionDialog.isShowing()) {
            // Returning from Settings never starts a session by itself; the user
            // presses Start again with the now-current exact-alarm availability.
            refreshSessionDialogState();
        }
    }

    private void onSessionStartClicked(Profile profile) {
        if (sessionStartInFlight) {
            return;
        }
        boolean custom =
                sessionDurationGroup.getCheckedRadioButtonId() == R.id.session_dur_custom;
        long presetMinutes = 15L;
        if (!custom) {
            View checked = sessionDialogContent.findViewById(
                    sessionDurationGroup.getCheckedRadioButtonId());
            if (checked != null && checked.getTag() != null) {
                presetMinutes = Long.parseLong(checked.getTag().toString());
            }
        }
        long durationMs = SessionUi.parseDurationMs(
                custom, presetMinutes, sessionCustomDuration.getText().toString());
        if (durationMs < 0) {
            sessionDurationError.setVisibility(View.VISIBLE);
            return;
        }
        boolean exact =
                sessionSchedulingGroup.getCheckedRadioButtonId() == R.id.session_sched_exact;
        SchedulingMode mode = exact ? SchedulingMode.EXACT : SchedulingMode.INEXACT;
        if (sessionDialog != null) {
            sessionDialog.dismiss();
            sessionDialog = null;
        }
        startSessionInBackground(profile, durationMs, mode);
    }

    private void startSessionInBackground(Profile profile, long durationMs, SchedulingMode mode) {
        sessionStartInFlight = true;
        boolean queued = SessionUi.submit(() -> {
            Session started = null;
            RuntimeException failure = null;
            SessionController controller = SessionRuntime.controller(this);
            try {
                started = controller.startSession(profile, durationMs, mode);
            } catch (RuntimeException e) {
                failure = e;
            } finally {
                controller.close();
            }
            final Session startedSession = started;
            final RuntimeException error = failure;
            runOnUiThread(() -> {
                sessionStartInFlight = false;
                if (error == null) {
                    onSessionStarted(startedSession);
                } else if (error instanceof SessionConflictException) {
                    showSessionConflictDialog();
                } else if (error instanceof SessionController.UnknownOriginalValueException) {
                    showStartFailure(getString(R.string.session_start_unknown_original,
                            ProfileUi.label(this,
                                    ((SessionController.UnknownOriginalValueException) error)
                                            .settingId)));
                } else if (error instanceof SessionController.SessionDriftException) {
                    showStartFailure(getString(R.string.session_start_drift));
                } else if (error instanceof SessionController.SessionSchedulingException) {
                    showStartFailure(getString(R.string.session_start_scheduling_failed));
                } else {
                    showStartFailure(error.getMessage());
                }
            });
        });
        if (!queued) {
            sessionStartInFlight = false;
            showStartFailure(getString(R.string.session_op_failed));
        }
    }

    private void onSessionStarted(Session session) {
        RefreshCenter.refreshAll(this);
        reload();
        Ui.toast(this, getString(R.string.session_started_toast));
        maybeRequestNotificationPermission();
        startActivity(new Intent(this, SessionActivity.class));
    }

    private void showStartFailure(String message) {
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.session_start_failed_title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void showSessionConflictDialog() {
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.session_start_conflict_title)
                .setMessage(R.string.session_start_conflict_body)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.session_open_action,
                        (dialog, which) -> startActivity(
                                new Intent(ProfilesActivity.this, SessionActivity.class)))
                .show();
    }

    /**
     * Contextual, once-only notification explanation shown before the system request:
     * the user explicitly enables session alerts or chooses Not now. Denial (either
     * choice) changes nothing about session creation, scheduling, or recovery.
     */
    private void maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (SessionUi.notificationPermissionAsked(this)) {
            return;
        }
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.session_notif_rationale_title)
                .setMessage(R.string.session_notif_rationale_body)
                .setNegativeButton(R.string.session_notif_not_now,
                        (dialog, which) -> SessionUi.markNotificationPermissionAsked(this))
                .setPositiveButton(R.string.session_notif_enable,
                        (dialog, which) -> requestPermissions(
                                new String[]{Manifest.permission.POST_NOTIFICATIONS},
                                REQUEST_NOTIFICATIONS))
                .show();
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            SessionUi.markNotificationPermissionAsked(this);
        }
    }
}

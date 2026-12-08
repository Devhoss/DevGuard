package com.devhoss.devguard.profiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.devhoss.devguard.R;
import com.devhoss.devguard.ThemeHelper;
import com.devhoss.devguard.Ui;
import com.devhoss.devguard.environment.AndroidSettingGateway;
import com.devhoss.devguard.environment.ConfigDiff;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.environment.EnvironmentController;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingValue;
import com.devhoss.devguard.ui.DgTheme;
import com.devhoss.devguard.ui.DgTypeface;
import com.devhoss.devguard.ui.DgUi;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Creates and edits one profile. Every setting is tri-state: leave unchanged, or an
 * explicit value. The preview always diffs the editor state against the live device, so
 * saving never surprises. Nothing here writes to Android settings.
 */
public class ProfileEditorActivity extends Activity {

    public static final String EXTRA_PROFILE_ID = "profile_id";
    public static final String EXTRA_CONFIG_JSON = "config_json";
    public static final String EXTRA_NAME_HINT = "name_hint";

    private static final String STATE_NAME = "editor_name";
    private static final String STATE_DESCRIPTION = "editor_description";
    private static final String STATE_SELECTION_PREFIX = "editor_selection_";
    private static final int SEGMENT_COLUMNS = 3;

    private ProfileStore store;
    private AndroidSettingGateway gateway;
    private Profile editing;
    private String initialConfigJson;
    private EditText nameEdit;
    private EditText descriptionEdit;
    private TextView previewView;
    private TextView subtitleView;
    private TextView nameErrorView;
    private final Map<SettingId, FieldControl> fields = new EnumMap<>(SettingId.class);
    private String initialName = "";
    private String initialDescription = "";
    private final Map<SettingId, Integer> initialSelections = new EnumMap<>(SettingId.class);
    private boolean saving;
    private boolean saved;

    /** One segmented field: an option list plus the selected index. */
    private final class FieldControl {
        final SettingId id;
        final List<Object> values = new ArrayList<>();
        final List<TextView> segments = new ArrayList<>();
        int selected;

        FieldControl(SettingId id) {
            this.id = id;
        }

        Object value() {
            return values.get(selected);
        }

        void select(int index) {
            selected = index;
            refreshVisuals();
            updatePreview();
        }

        void refreshVisuals() {
            for (int i = 0; i < segments.size(); i++) {
                styleSegment(segments.get(i), i == selected);
            }
        }
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(ThemeHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(R.style.AppTheme);
        DgTheme.applyToWindow(this);
        setContentView(R.layout.activity_profile_editor);

        store = new ProfileStore(this);
        gateway = new AndroidSettingGateway(this);

        nameEdit = findViewById(R.id.editor_name);
        descriptionEdit = findViewById(R.id.editor_description);
        previewView = findViewById(R.id.editor_preview);
        subtitleView = findViewById(R.id.editor_subtitle);
        nameErrorView = findViewById(R.id.editor_name_error);

        styleChrome();

        String profileId = getIntent().getStringExtra(EXTRA_PROFILE_ID);
        initialConfigJson = getIntent().getStringExtra(EXTRA_CONFIG_JSON);
        String nameHint = getIntent().getStringExtra(EXTRA_NAME_HINT);
        EnvironmentConfig initial;
        TextView title = findViewById(R.id.editor_title);

        if (profileId != null) {
            editing = store.getProfile(profileId);
            if (editing == null) {
                Ui.toast(this, getString(R.string.profile_missing));
                finish();
                return;
            }
            title.setText(R.string.editor_title_edit);
            nameEdit.setText(editing.name);
            descriptionEdit.setText(editing.description);
            initial = editing.config;
        } else {
            title.setText(initialConfigJson != null
                    ? R.string.editor_save_current_title
                    : R.string.editor_title_new);
            if (nameHint != null) {
                nameEdit.setText(nameHint);
            }
            EnvironmentConfig parsed = EnvironmentConfig.tryFromJson(
                    initialConfigJson == null ? "" : initialConfigJson);
            initial = parsed != null ? parsed : EnvironmentConfig.builder().build();
        }

        initialName = nameEdit.getText().toString();
        initialDescription = descriptionEdit.getText().toString();
        buildSettingRows(initial);
        for (Map.Entry<SettingId, FieldControl> entry : fields.entrySet()) {
            initialSelections.put(entry.getKey(), entry.getValue().selected);
        }
        restoreEditorState(savedInstanceState);
        updateSubtitle();

        nameEdit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                clearNameError();
                updateSubtitle();
            }
        });

        findViewById(R.id.btn_back).setOnClickListener(v -> attemptExit());
        findViewById(R.id.btn_editor_cancel).setOnClickListener(v -> attemptExit());
        findViewById(R.id.btn_editor_save).setOnClickListener(v -> save());
        findViewById(R.id.btn_theme).setOnClickListener(v -> {
            int target = DgTheme.isDark(this) ? DgTheme.LIGHT : DgTheme.DARK;
            DgTheme.setMode(this, target);
            recreate();
        });

        updatePreview();
    }

    /** Applies the DG-01 foundation to the static layout. */
    private void styleChrome() {
        DgTheme.Tokens t = DgTheme.get(this);
        DgUi.root(findViewById(R.id.editor_root));
        DgUi.panel(findViewById(R.id.editor_identity_panel));
        DgUi.panel(findViewById(R.id.editor_settings_panel));
        DgUi.panel(findViewById(R.id.editor_preview_panel));
        DgUi.lcd(findViewById(R.id.editor_preview_lcd));
        DgUi.iconButton(findViewById(R.id.btn_back));
        DgUi.iconButton(findViewById(R.id.btn_theme));
        DgUi.hardButton(findViewById(R.id.btn_editor_save), false);
        DgUi.softButton(findViewById(R.id.btn_editor_cancel));

        ((android.widget.ImageButton) findViewById(R.id.btn_back)).setImageTintList(
                android.content.res.ColorStateList.valueOf(t.ink));
        ((android.widget.ImageButton) findViewById(R.id.btn_theme)).setImageTintList(
                android.content.res.ColorStateList.valueOf(t.ink));

        colorText(R.id.editor_brand_title, t.ink);
        colorText(R.id.editor_brand_subtitle, t.muted);
        colorText(R.id.editor_title, t.ink);
        colorText(R.id.editor_subtitle, t.muted);
        colorText(R.id.editor_name_label, t.muted);
        colorText(R.id.editor_description_label, t.muted);
        colorText(R.id.editor_boolean_label, t.muted);
        colorText(R.id.editor_scale_label, t.muted);
        colorText(R.id.editor_preview_label, t.muted);
        colorText(R.id.editor_save_hint, t.muted);
        colorText(R.id.editor_preview, t.lcdInk);
        findViewById(R.id.editor_group_divider).setBackgroundColor(
                (t.border & 0x00FFFFFF) | 0x55000000);
        nameErrorView.setTextColor(DgTheme.DANGER);

        styleInput(nameEdit);
        styleInput(descriptionEdit);
    }

    private void colorText(int id, int color) {
        ((TextView) findViewById(id)).setTextColor(color);
    }

    private void styleInput(EditText input) {
        DgTheme.Tokens t = DgTheme.get(this);
        input.setTypeface(DgTypeface.mono(this));
        input.setTextColor(t.ink);
        input.setHintTextColor(t.muted);
        input.setBackground(inputBackground(t, false));
        input.setOnFocusChangeListener((v, hasFocus) ->
                input.setBackground(inputBackground(DgTheme.get(this), hasFocus)));
    }

    private GradientDrawable inputBackground(DgTheme.Tokens t, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.trackTop);
        bg.setCornerRadius(DgTheme.dp(this, 12));
        bg.setStroke(
                Math.max(1, (int) DgTheme.dp(this, focused ? 2 : 1)),
                focused ? DgTheme.ACCENT : t.border);
        return bg;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        // Unsaved edits must survive rotation and process death.
        outState.putString(STATE_NAME, nameEdit.getText().toString());
        outState.putString(STATE_DESCRIPTION, descriptionEdit.getText().toString());
        for (Map.Entry<SettingId, FieldControl> entry : fields.entrySet()) {
            outState.putInt(
                    STATE_SELECTION_PREFIX + entry.getKey().name(),
                    entry.getValue().selected);
        }
    }

    private void restoreEditorState(Bundle savedInstanceState) {
        if (savedInstanceState == null) {
            return;
        }
        String name = savedInstanceState.getString(STATE_NAME);
        if (name != null) {
            nameEdit.setText(name);
        }
        String description = savedInstanceState.getString(STATE_DESCRIPTION);
        if (description != null) {
            descriptionEdit.setText(description);
        }
        for (Map.Entry<SettingId, FieldControl> entry : fields.entrySet()) {
            int index = savedInstanceState.getInt(
                    STATE_SELECTION_PREFIX + entry.getKey().name(), -1);
            if (index >= 0 && index < entry.getValue().values.size()) {
                entry.getValue().selected = index;
                entry.getValue().refreshVisuals();
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (store != null) {
            store.close();
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        attemptExit();
    }

    private void buildSettingRows(EnvironmentConfig initial) {
        LinearLayout booleanContainer = findViewById(R.id.editor_boolean_settings);
        LinearLayout scaleContainer = findViewById(R.id.editor_scale_settings);
        booleanContainer.removeAllViews();
        scaleContainer.removeAllViews();
        fields.clear();

        boolean firstBoolean = true;
        boolean firstScale = true;
        for (SettingId id : SettingRegistry.all()) {
            boolean isBoolean = id.type() == SettingValue.Kind.BOOLEAN;
            LinearLayout container = isBoolean ? booleanContainer : scaleContainer;
            boolean first = isBoolean ? firstBoolean : firstScale;
            addSettingRow(container, id, initial.value(id), first);
            if (isBoolean) {
                firstBoolean = false;
            } else {
                firstScale = false;
            }
        }
    }

    private void addSettingRow(
            LinearLayout container, SettingId id, SettingValue initial, boolean first) {
        DgTheme.Tokens t = DgTheme.get(this);

        if (!first) {
            View divider = new View(this);
            divider.setBackgroundColor((t.border & 0x00FFFFFF) | 0x55000000);
            LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, (int) DgTheme.dp(this, 1)));
            dividerParams.topMargin = (int) DgTheme.dp(this, 10);
            container.addView(divider, dividerParams);
        }

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setTag("field:" + id.name());
        row.setPadding(0, (int) DgTheme.dp(this, 8), 0, (int) DgTheme.dp(this, 8));

        TextView label = new TextView(this);
        label.setTextAppearance(R.style.DgText_Label);
        label.setText(ProfileUi.label(this, id));
        label.setTextColor(t.ink);
        row.addView(label);

        if (!SettingRegistry.isSupportedAt(id, Build.VERSION.SDK_INT)) {
            TextView note = new TextView(this);
            note.setTextAppearance(R.style.DgText_Hint);
            note.setText(R.string.wifi_requires_android11);
            note.setTextColor(DgTheme.WARN);
            row.addView(note);
        }

        FieldControl control = new FieldControl(id);
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.editor_unchanged_short));
        control.values.add(null);
        int selection = 0;
        if (id.type() == SettingValue.Kind.BOOLEAN) {
            labels.add(getString(R.string.state_on));
            labels.add(getString(R.string.state_off));
            control.values.add(Boolean.TRUE);
            control.values.add(Boolean.FALSE);
            selection = booleanSelectionFor(initial);
        } else {
            // Existing non-preset values (for example 0.75 captured from the device)
            // stay as their own option so saving can never silently drop them.
            float[] options = ScaleOptions.optionsFor(initial);
            for (float scale : options) {
                labels.add(ProfileUi.formatScale(scale));
                control.values.add(scale);
            }
            selection = ScaleOptions.selectionFor(options, initial);
        }

        GridLayout grid = newSegmentGrid();
        for (int i = 0; i < labels.size(); i++) {
            TextView segment = createSegment(id, labels.get(i), i);
            final int index = i;
            segment.setOnClickListener(v -> control.select(index));
            grid.addView(segment, segmentParams());
            control.segments.add(segment);
        }
        control.selected = selection;
        control.refreshVisuals();

        LinearLayout.LayoutParams gridParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gridParams.topMargin = (int) DgTheme.dp(this, 6);
        row.addView(grid, gridParams);
        container.addView(row);
        fields.put(id, control);
    }

    private GridLayout newSegmentGrid() {
        DgTheme.Tokens t = DgTheme.get(this);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(SEGMENT_COLUMNS);
        int pad = (int) DgTheme.dp(this, 4);
        grid.setPadding(pad, pad, pad, pad);
        GradientDrawable track = new GradientDrawable();
        track.setColor(t.trackTop);
        track.setCornerRadius(DgTheme.dp(this, 14));
        track.setStroke(Math.max(1, (int) DgTheme.dp(this, 1)), t.border);
        grid.setBackground(track);
        return grid;
    }

    private TextView createSegment(SettingId id, String label, int index) {
        TextView segment = new TextView(this);
        segment.setTextAppearance(R.style.DgText_Label);
        segment.setText(label);
        segment.setTextSize(10);
        segment.setGravity(Gravity.CENTER);
        segment.setMaxLines(1);
        segment.setClickable(true);
        segment.setFocusable(true);
        segment.setContentDescription(ProfileUi.label(this, id) + " " + label);
        segment.setTag("segment:" + id.name() + ":" + index);
        segment.setAutoSizeTextTypeUniformWithConfiguration(8, 10, 1, 2);
        return segment;
    }

    private GridLayout.LayoutParams segmentParams() {
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = (int) DgTheme.dp(this, 48);
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        int margin = (int) DgTheme.dp(this, 2);
        params.setMargins(margin, margin, margin, margin);
        return params;
    }

    private void styleSegment(TextView segment, boolean active) {
        DgTheme.Tokens t = DgTheme.get(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(DgTheme.dp(this, 10));
        if (active) {
            bg.setColor(DgTheme.ACCENT);
            segment.setTextColor(DgTheme.ACCENT_INK);
        } else {
            bg.setColor(Color.TRANSPARENT);
            segment.setTextColor(t.ink);
        }
        segment.setBackground(bg);
    }

    private static int booleanSelectionFor(SettingValue value) {
        if (value == null) {
            return 0;
        }
        return value.asBoolean() ? 1 : 2;
    }

    private EnvironmentConfig buildConfig() {
        EnvironmentConfig.Builder builder = EnvironmentConfig.builder();
        for (Map.Entry<SettingId, FieldControl> entry : fields.entrySet()) {
            Object value = entry.getValue().value();
            if (value == null) {
                continue;
            }
            if (value instanceof Boolean) {
                builder.put(entry.getKey(), SettingValue.ofBoolean((Boolean) value));
            } else {
                builder.put(entry.getKey(), SettingValue.ofFloat((Float) value));
            }
        }
        return builder.build();
    }

    private void updatePreview() {
        if (previewView == null || fields.isEmpty()) {
            return;
        }
        EnvironmentConfig config = buildConfig();
        Map<SettingId, SettingValue> current =
                EnvironmentController.readCurrent(gateway).values();
        List<ConfigDiff.Entry> diff = ConfigDiff.diff(config, current);
        StringBuilder text = new StringBuilder();
        for (ConfigDiff.Entry entry : diff) {
            if (entry.requested == null) {
                continue;
            }
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(ProfileUi.previewLine(this, entry, Build.VERSION.SDK_INT));
        }
        if (text.length() == 0) {
            text.append(getString(R.string.preview_nothing_requested));
        }
        previewView.setText(text.toString());
    }

    private void updateSubtitle() {
        if (subtitleView == null) {
            return;
        }
        String name = nameEdit.getText().toString().trim();
        if (!name.isEmpty()) {
            subtitleView.setText(name);
        } else if (editing != null) {
            subtitleView.setText(editing.name);
        } else {
            subtitleView.setText(initialConfigJson != null
                    ? R.string.editor_subtitle_current
                    : R.string.editor_subtitle_new);
        }
    }

    private boolean isDirty() {
        if (!nameEdit.getText().toString().equals(initialName)
                || !descriptionEdit.getText().toString().equals(initialDescription)) {
            return true;
        }
        for (Map.Entry<SettingId, FieldControl> entry : fields.entrySet()) {
            int initial = initialSelections.getOrDefault(entry.getKey(), 0);
            if (entry.getValue().selected != initial) {
                return true;
            }
        }
        return false;
    }

    /** Leaves only after confirming a discard when there are unsaved edits. */
    private void attemptExit() {
        if (saved || !isDirty()) {
            finish();
            return;
        }
        hideKeyboard();
        new AlertDialog.Builder(this, R.style.AppTheme_Dialog)
                .setTitle(R.string.editor_discard_title)
                .setMessage(R.string.editor_discard_body)
                .setNegativeButton(R.string.editor_keep_editing, null)
                .setPositiveButton(R.string.editor_discard_confirm, (dialog, which) -> finish())
                .show();
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus == null) {
            return;
        }
        InputMethodManager imm =
                (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    private void showNameError(int messageRes) {
        nameErrorView.setText(messageRes);
        nameErrorView.setVisibility(View.VISIBLE);
        nameEdit.requestFocus();
    }

    private void clearNameError() {
        if (nameErrorView.getVisibility() != View.GONE) {
            nameErrorView.setVisibility(View.GONE);
        }
    }

    private void setSaveBusy(boolean busy) {
        TextView saveButton = findViewById(R.id.btn_editor_save);
        saveButton.setEnabled(!busy);
        saveButton.setAlpha(busy ? 0.6f : 1f);
    }

    private void save() {
        if (saving) {
            return;
        }
        String name = nameEdit.getText().toString();
        String description = descriptionEdit.getText().toString();
        if (name.trim().isEmpty()) {
            showNameError(R.string.profile_name_empty);
            return;
        }
        if (store.nameExists(name, editing != null ? editing.id : null)) {
            showNameError(R.string.profile_name_taken);
            return;
        }
        EnvironmentConfig config = buildConfig();
        saving = true;
        setSaveBusy(true);
        hideKeyboard();
        try {
            if (editing != null) {
                Profile updated = editing.withEdits(name, description, config);
                if (store.updateProfile(updated) == null) {
                    Ui.toast(this, getString(R.string.profile_missing));
                    saving = false;
                    setSaveBusy(false);
                    return;
                }
            } else {
                store.createProfile(Profile.createNew(name, description, config));
            }
        } catch (ProfileNameConflictException e) {
            showNameError(R.string.profile_name_taken);
            saving = false;
            setSaveBusy(false);
            return;
        } catch (ProfileLimitException e) {
            Ui.toast(this, getString(
                    R.string.profiles_limit_reached, ProfileStore.MAX_PROFILES));
            saving = false;
            setSaveBusy(false);
            return;
        } catch (IllegalArgumentException e) {
            if (name.trim().isEmpty()) {
                showNameError(R.string.profile_name_empty);
            } else {
                Ui.toast(this, e.getMessage());
            }
            saving = false;
            setSaveBusy(false);
            return;
        }
        saved = true;
        Ui.toast(this, getString(R.string.profile_saved_toast));
        finish();
    }
}

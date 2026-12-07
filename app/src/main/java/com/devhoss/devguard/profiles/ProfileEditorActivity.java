package com.devhoss.devguard.profiles;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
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
import com.devhoss.devguard.ui.DgUi;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Creates and edits one profile. Every setting is tri-state: leave unchanged, or an
 * explicit value. The preview at the bottom always diffs the editor state against the
 * live device, so saving never surprises.
 */
public class ProfileEditorActivity extends Activity {

    public static final String EXTRA_PROFILE_ID = "profile_id";
    public static final String EXTRA_CONFIG_JSON = "config_json";
    public static final String EXTRA_NAME_HINT = "name_hint";

    private static final String STATE_NAME = "editor_name";
    private static final String STATE_DESCRIPTION = "editor_description";
    private static final String STATE_SELECTION_PREFIX = "editor_selection_";

    private ProfileStore store;
    private AndroidSettingGateway gateway;
    private Profile editing;
    private EditText nameEdit;
    private EditText descriptionEdit;
    private TextView previewView;
    private final Map<SettingId, Spinner> spinners = new EnumMap<>(SettingId.class);
    private final Map<SettingId, float[]> scaleOptions = new EnumMap<>(SettingId.class);

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(ThemeHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(R.style.AppTheme);
        DgTheme.applyToWindow(this);
        setContentView(R.layout.activity_profile_editor);
        ThemeHelper.applySystemBarIcons(this);

        store = new ProfileStore(this);
        gateway = new AndroidSettingGateway(this);

        nameEdit = findViewById(R.id.editor_name);
        descriptionEdit = findViewById(R.id.editor_description);
        previewView = findViewById(R.id.editor_preview);
        DgUi.root(findViewById(R.id.editor_root));
        if (previewView.getParent() instanceof View) {
            DgUi.panel((View) previewView.getParent());
        }
        DgUi.hardButton(findViewById(R.id.btn_editor_save), true);
        DgUi.hardButton(findViewById(R.id.btn_editor_cancel), false);
        TextView title = findViewById(R.id.editor_title);

        String profileId = getIntent().getStringExtra(EXTRA_PROFILE_ID);
        String configJson = getIntent().getStringExtra(EXTRA_CONFIG_JSON);
        String nameHint = getIntent().getStringExtra(EXTRA_NAME_HINT);
        EnvironmentConfig initial;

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
            title.setText(configJson != null
                    ? R.string.editor_save_current_title
                    : R.string.editor_title_new);
            if (nameHint != null) {
                nameEdit.setText(nameHint);
            }
            EnvironmentConfig parsed =
                    EnvironmentConfig.tryFromJson(configJson == null ? "" : configJson);
            initial = parsed != null ? parsed : EnvironmentConfig.builder().build();
        }

        buildSettingRows(initial);

        AdapterView.OnItemSelectedListener refreshPreview =
                new AdapterView.OnItemSelectedListener() {
                    @Override
                    public void onItemSelected(
                            AdapterView<?> parent, View view, int position, long id) {
                        updatePreview();
                    }

                    @Override
                    public void onNothingSelected(AdapterView<?> parent) {
                        // Keep the last preview.
                    }
                };
        for (Spinner spinner : spinners.values()) {
            spinner.setOnItemSelectedListener(refreshPreview);
        }
        restoreEditorState(savedInstanceState);

        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_editor_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_editor_save).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });

        updatePreview();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        // Unsaved edits must survive rotation and process death: otherwise turning the
        // phone silently discards the name, description, and every spinner choice.
        outState.putString(STATE_NAME, nameEdit.getText().toString());
        outState.putString(STATE_DESCRIPTION, descriptionEdit.getText().toString());
        for (Map.Entry<SettingId, Spinner> entry : spinners.entrySet()) {
            outState.putInt(
                    STATE_SELECTION_PREFIX + entry.getKey().name(),
                    entry.getValue().getSelectedItemPosition());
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
        for (Map.Entry<SettingId, Spinner> entry : spinners.entrySet()) {
            int position = savedInstanceState.getInt(
                    STATE_SELECTION_PREFIX + entry.getKey().name(), -1);
            if (position >= 0
                    && position < entry.getValue().getAdapter().getCount()) {
                entry.getValue().setSelection(position);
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

    private void buildSettingRows(EnvironmentConfig initial) {
        LinearLayout container = findViewById(R.id.editor_settings);
        container.removeAllViews();
        spinners.clear();
        boolean first = true;
        for (SettingId id : SettingRegistry.all()) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (!first) {
                rowParams.topMargin = Ui.dp(this, 14);
            }
            first = false;
            row.setLayoutParams(rowParams);

            TextView label = new TextView(this);
            label.setText(ProfileUi.label(this, id));
            label.setTextColor(getColor(R.color.text_primary));
            label.setTextSize(15);
            label.setTypeface(label.getTypeface(), android.graphics.Typeface.BOLD);
            row.addView(label);

            if (!SettingRegistry.isSupportedAt(id, Build.VERSION.SDK_INT)) {
                TextView note = new TextView(this);
                note.setText(R.string.wifi_requires_android11);
                note.setTextColor(getColor(R.color.warn_ink));
                note.setTextSize(12);
                row.addView(note);
            }

            Spinner spinner = new Spinner(this);
            List<String> options = new ArrayList<>();
            options.add(getString(R.string.setting_leave_unchanged));
            int selection;
            if (id.type() == SettingValue.Kind.BOOLEAN) {
                options.add(getString(R.string.state_on));
                options.add(getString(R.string.state_off));
                selection = booleanSelectionFor(initial.value(id));
            } else {
                // Include any existing non-preset value (for example 0.75 captured from
                // the device) as its own option so saving can never silently drop it.
                float[] fieldOptions = ScaleOptions.optionsFor(initial.value(id));
                scaleOptions.put(id, fieldOptions);
                for (float scale : fieldOptions) {
                    options.add(ProfileUi.formatScale(scale));
                }
                selection = ScaleOptions.selectionFor(fieldOptions, initial.value(id));
            }
            ArrayAdapter<String> adapter = new ArrayAdapter<>(
                    this, android.R.layout.simple_spinner_item, options);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            spinner.setAdapter(adapter);
            spinner.setSelection(selection);
            row.addView(spinner);
            spinners.put(id, spinner);
            container.addView(row);
        }
    }

    private static int booleanSelectionFor(SettingValue value) {
        if (value == null) {
            return 0;
        }
        return value.asBoolean() ? 1 : 2;
    }

    private EnvironmentConfig buildConfig() {
        EnvironmentConfig.Builder builder = EnvironmentConfig.builder();
        for (SettingId id : SettingRegistry.all()) {
            Spinner spinner = spinners.get(id);
            if (spinner == null) {
                continue;
            }
            int position = spinner.getSelectedItemPosition();
            if (position <= 0) {
                continue;
            }
            if (id.type() == SettingValue.Kind.BOOLEAN) {
                builder.put(id, SettingValue.ofBoolean(position == 1));
            } else {
                float[] fieldOptions = scaleOptions.get(id);
                builder.put(id, SettingValue.ofFloat(
                        ScaleOptions.valueAt(fieldOptions, position)));
            }
        }
        return builder.build();
    }

    private void updatePreview() {
        if (previewView == null || spinners.isEmpty()) {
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
            text.append(ProfileUi.previewLine(
                    this, entry, Build.VERSION.SDK_INT));
        }
        if (text.length() == 0) {
            text.append(getString(R.string.preview_nothing_requested));
        }
        previewView.setText(text.toString());
    }

    private void save() {
        String name = nameEdit.getText().toString();
        String description = descriptionEdit.getText().toString();
        EnvironmentConfig config = buildConfig();
        try {
            if (editing != null) {
                Profile updated = editing.withEdits(name, description, config);
                if (store.updateProfile(updated) == null) {
                    Ui.toast(this, getString(R.string.profile_missing));
                    return;
                }
            } else {
                store.createProfile(Profile.createNew(name, description, config));
            }
        } catch (ProfileNameConflictException e) {
            Ui.toast(this, getString(R.string.profile_name_taken));
            return;
        } catch (ProfileLimitException e) {
            Ui.toast(this, getString(
                    R.string.profiles_limit_reached, ProfileStore.MAX_PROFILES));
            return;
        } catch (IllegalArgumentException e) {
            if (name.trim().isEmpty()) {
                Ui.toast(this, getString(R.string.profile_name_empty));
            } else {
                Ui.toast(this, e.getMessage());
            }
            return;
        }
        Ui.toast(this, getString(R.string.profile_saved_toast));
        finish();
    }
}

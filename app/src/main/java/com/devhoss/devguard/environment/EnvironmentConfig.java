package com.devhoss.devguard.environment;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingValue;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A versioned, typed developer-environment configuration.
 *
 * <p>Two meanings of "no value" exist in this domain and are modelled separately:</p>
 * <ul>
 *   <li><b>Profile configs:</b> a setting with no value means <i>leave the device value
 *       unchanged</i>. Partial profiles are therefore representable.</li>
 *   <li><b>Recovery configs:</b> a captured copy of the device state before a temporary
 *       change. Every setting must be classified as either <i>known</i> (a value was read)
 *       or <i>unknown</i> (unreadable or unavailable). Unknown is stored explicitly and
 *       must never be read as "leave unchanged" by accident, nor turned into an invented
 *       default.</li>
 * </ul>
 *
 * <p>Serialization is strict by design: unknown setting ids, unknown top-level keys,
 * wrongly-typed values, out-of-range scales, overlapping known/unknown entries, and
 * unsupported schema versions are all rejected. Stored JSON can therefore never carry an
 * arbitrary Android setting key.</p>
 */
public final class EnvironmentConfig {

    /** Bump only for an incompatible serialized shape. Readers reject newer versions. */
    public static final int CURRENT_SCHEMA_VERSION = 1;

    private static final String KEY_SCHEMA_VERSION = "schemaVersion";
    private static final String KEY_KIND = "kind";
    private static final String KEY_VALUES = "values";
    private static final String KEY_UNKNOWN = "unknown";

    private static final String KIND_PROFILE = "profile";
    private static final String KIND_RECOVERY = "recovery";

    private final int schemaVersion;
    private final boolean recovery;
    private final EnumMap<SettingId, SettingValue> values;
    private final EnumSet<SettingId> unknownSettings;

    private EnvironmentConfig(
            int schemaVersion,
            boolean recovery,
            EnumMap<SettingId, SettingValue> values,
            EnumSet<SettingId> unknownSettings) {
        this.schemaVersion = schemaVersion;
        this.recovery = recovery;
        this.values = new EnumMap<>(values);
        this.unknownSettings = unknownSettings.isEmpty()
                ? EnumSet.noneOf(SettingId.class)
                : EnumSet.copyOf(unknownSettings);
    }

    /** Starts a user profile config: absent settings mean "leave unchanged". */
    public static Builder builder() {
        return new Builder(false);
    }

    /** Starts a recovery config: every setting ends up known or explicitly unknown. */
    public static Builder recoveryBuilder() {
        return new Builder(true);
    }

    public int schemaVersion() {
        return schemaVersion;
    }

    public boolean isRecovery() {
        return recovery;
    }

    /** Requested (profile) or known (recovery) values. Unmodifiable. */
    public Map<SettingId, SettingValue> values() {
        return Collections.unmodifiableMap(values);
    }

    /** Settings whose original value was unknown/unavailable. Recovery configs only. */
    public Set<SettingId> unknownSettings() {
        return Collections.unmodifiableSet(unknownSettings);
    }

    public boolean isRequested(SettingId id) {
        return values.containsKey(id);
    }

    /** @return the value for a setting, or null when absent/unknown. */
    public SettingValue value(SettingId id) {
        return values.get(id);
    }

    public boolean isUnknown(SettingId id) {
        return unknownSettings.contains(id);
    }

    /** Requested ids in canonical registry order. */
    public Set<SettingId> requestedIds() {
        EnumSet<SettingId> requested = EnumSet.noneOf(SettingId.class);
        for (SettingId id : SettingRegistry.all()) {
            if (values.containsKey(id)) {
                requested.add(id);
            }
        }
        return Collections.unmodifiableSet(requested);
    }

    public Builder toBuilder() {
        Builder builder = new Builder(recovery);
        builder.values.putAll(values);
        builder.unknownSettings.addAll(unknownSettings);
        return builder;
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put(KEY_SCHEMA_VERSION, schemaVersion);
            json.put(KEY_KIND, recovery ? KIND_RECOVERY : KIND_PROFILE);
            JSONObject storedValues = new JSONObject();
            for (SettingId id : SettingRegistry.all()) {
                SettingValue value = values.get(id);
                if (value == null) {
                    continue;
                }
                if (value.kind() == SettingValue.Kind.BOOLEAN) {
                    storedValues.put(id.stableId(), value.asBoolean());
                } else {
                    // Stored as a double so JSON consumers see the scale, not float noise.
                    storedValues.put(id.stableId(), (double) value.asFloat());
                }
            }
            json.put(KEY_VALUES, storedValues);
            JSONArray unknown = new JSONArray();
            for (SettingId id : SettingRegistry.all()) {
                if (unknownSettings.contains(id)) {
                    unknown.put(id.stableId());
                }
            }
            json.put(KEY_UNKNOWN, unknown);
        } catch (JSONException e) {
            // Keys are compile-time constants and values are primitives: unreachable.
            throw new IllegalStateException("Could not serialize environment config", e);
        }
        return json;
    }

    /**
     * Strictly parses a stored config.
     *
     * @throws IllegalArgumentException on malformed JSON, an unsupported schema version,
     *                                  unknown keys or setting ids, wrongly-typed or
     *                                  out-of-range values, or inconsistent known/unknown
     *                                  classification.
     */
    public static EnvironmentConfig fromJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("Environment config is empty");
        }
        final JSONObject json;
        try {
            json = new JSONObject(raw);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Malformed environment config JSON", e);
        }
        rejectUnknownKeys(json);

        int version = requireSchemaVersion(json);
        boolean recovery = parseKind(json);

        Object rawValues = json.opt(KEY_VALUES);
        if (!(rawValues instanceof JSONObject)) {
            throw new IllegalArgumentException("Environment config has no values object");
        }
        JSONObject storedValues = (JSONObject) rawValues;

        Builder builder = new Builder(recovery);
        Iterator<String> keys = storedValues.keys();
        while (keys.hasNext()) {
            String stableId = keys.next();
            SettingId id = SettingRegistry.fromStableId(stableId);
            if (id == null) {
                throw new IllegalArgumentException("Unknown setting id: " + stableId);
            }
            builder.put(id, parseValue(id, storedValues.opt(stableId)));
        }
        parseUnknown(json, builder, recovery);
        try {
            return builder.build();
        } catch (IllegalStateException e) {
            // Classification errors discovered at build time are still malformed stored
            // data from the caller's point of view.
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /** @return the parsed config, or null when {@link #fromJson(String)} would reject it. */
    public static EnvironmentConfig tryFromJson(String raw) {
        try {
            return fromJson(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void rejectUnknownKeys(JSONObject json) {
        Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!KEY_SCHEMA_VERSION.equals(key) && !KEY_KIND.equals(key)
                    && !KEY_VALUES.equals(key) && !KEY_UNKNOWN.equals(key)) {
                throw new IllegalArgumentException("Unknown config key: " + key);
            }
        }
    }

    private static int requireSchemaVersion(JSONObject json) {
        Object rawVersion = json.opt(KEY_SCHEMA_VERSION);
        if (!(rawVersion instanceof Number)) {
            throw new IllegalArgumentException("Environment config has no schema version");
        }
        int version = ((Number) rawVersion).intValue();
        if (((Number) rawVersion).doubleValue() != version
                || version < 1 || version > CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported config schema version: " + version);
        }
        return version;
    }

    private static boolean parseKind(JSONObject json) {
        if (!json.has(KEY_KIND)) {
            // The kind declaration is required: without it, absent settings cannot be
            // interpreted safely as either "leave unchanged" or known/unknown.
            throw new IllegalArgumentException("Environment config is missing its kind");
        }
        Object rawKind = json.opt(KEY_KIND);
        if (KIND_PROFILE.equals(rawKind)) {
            return false;
        }
        if (KIND_RECOVERY.equals(rawKind)) {
            return true;
        }
        throw new IllegalArgumentException("Unknown config kind: " + rawKind);
    }

    private static SettingValue parseValue(SettingId id, Object raw) {
        if (id.type() == SettingValue.Kind.BOOLEAN) {
            if (!(raw instanceof Boolean)) {
                throw new IllegalArgumentException(
                        "Setting " + id.stableId() + " must be a JSON boolean");
            }
            return SettingValue.ofBoolean((Boolean) raw);
        }
        if (!(raw instanceof Number)) {
            throw new IllegalArgumentException(
                    "Setting " + id.stableId() + " must be a JSON number");
        }
        // ofFloat rejects NaN, infinity, and out-of-range scales.
        return SettingValue.ofFloat(((Number) raw).floatValue());
    }

    private static void parseUnknown(JSONObject json, Builder builder, boolean recovery) {
        if (!json.has(KEY_UNKNOWN)) {
            if (recovery) {
                throw new IllegalArgumentException(
                        "Recovery config must classify every setting as known or unknown");
            }
            return;
        }
        Object rawUnknown = json.opt(KEY_UNKNOWN);
        if (!(rawUnknown instanceof JSONArray)) {
            throw new IllegalArgumentException("Config unknown field must be an array");
        }
        JSONArray array = (JSONArray) rawUnknown;
        for (int i = 0; i < array.length(); i++) {
            Object entry = array.opt(i);
            if (!(entry instanceof String)) {
                throw new IllegalArgumentException("Unknown-setting entries must be strings");
            }
            SettingId id = SettingRegistry.fromStableId((String) entry);
            if (id == null) {
                throw new IllegalArgumentException("Unknown setting id: " + entry);
            }
            if (builder.values.containsKey(id)) {
                throw new IllegalArgumentException(
                        "Setting is both known and unknown: " + id.stableId());
            }
            if (!builder.unknownSettings.add(id)) {
                throw new IllegalArgumentException(
                        "Duplicate unknown setting: " + id.stableId());
            }
        }
        if (!recovery && !builder.unknownSettings.isEmpty()) {
            throw new IllegalArgumentException(
                    "Profile configs cannot declare unknown settings");
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof EnvironmentConfig)) {
            return false;
        }
        EnvironmentConfig that = (EnvironmentConfig) other;
        return schemaVersion == that.schemaVersion
                && recovery == that.recovery
                && values.equals(that.values)
                && unknownSettings.equals(that.unknownSettings);
    }

    @Override
    public int hashCode() {
        return Objects.hash(schemaVersion, recovery, values, unknownSettings);
    }

    @Override
    public String toString() {
        return "EnvironmentConfig{schemaVersion=" + schemaVersion
                + ", recovery=" + recovery
                + ", values=" + values
                + ", unknown=" + unknownSettings + "}";
    }

    /** Builds configs while keeping the known/unknown classification disjoint. */
    public static final class Builder {

        private final boolean recovery;
        private final EnumMap<SettingId, SettingValue> values =
                new EnumMap<>(SettingId.class);
        private final EnumSet<SettingId> unknownSettings =
                EnumSet.noneOf(SettingId.class);

        private Builder(boolean recovery) {
            this.recovery = recovery;
        }

        public Builder put(SettingId id, SettingValue value) {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(value, "value");
            if (value.kind() != id.type()) {
                throw new IllegalArgumentException(
                        "Setting " + id.stableId() + " expects " + id.type()
                                + " but got " + value.kind());
            }
            if (unknownSettings.contains(id)) {
                throw new IllegalStateException(
                        "Setting " + id.stableId() + " is already classified unknown");
            }
            values.put(id, value);
            return this;
        }

        /**
         * Classifies a setting's original value as unknown/unavailable. Recovery configs
         * only; profiles express absence by simply not putting the setting.
         */
        public Builder markUnknown(SettingId id) {
            Objects.requireNonNull(id, "id");
            if (!recovery) {
                throw new IllegalStateException(
                        "Unknown settings exist only in recovery configs");
            }
            if (values.containsKey(id)) {
                throw new IllegalStateException(
                        "Setting " + id.stableId() + " already has a known value");
            }
            unknownSettings.add(id);
            return this;
        }

        public EnvironmentConfig build() {
            if (recovery) {
                for (SettingId id : SettingRegistry.all()) {
                    if (!values.containsKey(id) && !unknownSettings.contains(id)) {
                        throw new IllegalStateException(
                                "Recovery config must classify " + id.stableId()
                                        + " as known or unknown");
                    }
                }
            }
            return new EnvironmentConfig(
                    CURRENT_SCHEMA_VERSION, recovery, values, unknownSettings);
        }
    }
}

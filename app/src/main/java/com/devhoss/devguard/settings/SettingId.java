package com.devhoss.devguard.settings;

/**
 * The fixed allowlist of settings DevGuard is allowed to model, persist, and apply.
 *
 * <p>Stored profile JSON names settings only by their stable id here. Deserialization
 * resolves ids through this enum and rejects anything unknown, so stored data can never
 * smuggle an arbitrary Android setting key into {@code Settings.Global}.</p>
 *
 * <p>Declaration order is the canonical registry order used for deterministic diffs,
 * serialization, and UI rows. The Android keys are the platform {@code Settings.Global}
 * names; they are spelled out here so this model stays free of Android dependencies and
 * can be unit-tested on the JVM.</p>
 */
public enum SettingId {

    DEVELOPER_OPTIONS("DEVELOPER_OPTIONS", "development_settings_enabled",
            SettingValue.Kind.BOOLEAN, 26),
    USB_DEBUGGING("USB_DEBUGGING", "adb_enabled",
            SettingValue.Kind.BOOLEAN, 26),
    // Wireless debugging exists from Android 11 (API 30) and has no public constant.
    WIRELESS_DEBUGGING("WIRELESS_DEBUGGING", "adb_wifi_enabled",
            SettingValue.Kind.BOOLEAN, 30),
    WINDOW_ANIMATION_SCALE("WINDOW_ANIMATION_SCALE", "window_animation_scale",
            SettingValue.Kind.FLOAT, 26),
    TRANSITION_ANIMATION_SCALE("TRANSITION_ANIMATION_SCALE", "transition_animation_scale",
            SettingValue.Kind.FLOAT, 26),
    ANIMATOR_DURATION_SCALE("ANIMATOR_DURATION_SCALE", "animator_duration_scale",
            SettingValue.Kind.FLOAT, 26);

    private final String stableId;
    private final String androidKey;
    private final SettingValue.Kind type;
    private final int minSdk;

    SettingId(String stableId, String androidKey, SettingValue.Kind type, int minSdk) {
        this.stableId = stableId;
        this.androidKey = androidKey;
        this.type = type;
        this.minSdk = minSdk;
    }

    /** The only name stored JSON may use for this setting. */
    public String stableId() {
        return stableId;
    }

    /** The {@code Settings.Global} key. Only the central settings gateway may use it. */
    public String androidKey() {
        return androidKey;
    }

    public SettingValue.Kind type() {
        return type;
    }

    /** First Android API level on which the platform exposes this setting. */
    public int minSdk() {
        return minSdk;
    }

    public boolean isSupportedAt(int sdkInt) {
        return sdkInt >= minSdk;
    }

    /** @return the setting for a stored stable id, or null when the id is not allowlisted. */
    public static SettingId fromStableId(String stableId) {
        if (stableId == null) {
            return null;
        }
        for (SettingId id : values()) {
            if (id.stableId.equals(stableId)) {
                return id;
            }
        }
        return null;
    }

    /** @return the setting for an Android key, or null when the key is not allowlisted. */
    public static SettingId fromAndroidKey(String androidKey) {
        if (androidKey == null) {
            return null;
        }
        for (SettingId id : values()) {
            if (id.androidKey.equals(androidKey)) {
                return id;
            }
        }
        return null;
    }
}

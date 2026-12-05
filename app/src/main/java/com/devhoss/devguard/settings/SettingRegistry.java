package com.devhoss.devguard.settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Read-only view over the fixed {@link SettingId} allowlist.
 *
 * <p>Everything that enumerates settings — diffs, application order, stored JSON, UI rows —
 * goes through this registry so the set and its order have exactly one definition.</p>
 */
public final class SettingRegistry {

    private static final List<SettingId> ALL = buildAll();

    private SettingRegistry() {
    }

    private static List<SettingId> buildAll() {
        List<SettingId> all = new ArrayList<>();
        Collections.addAll(all, SettingId.values());
        return Collections.unmodifiableList(all);
    }

    /** Every supported setting, in canonical order. */
    public static List<SettingId> all() {
        return ALL;
    }

    /** @return the setting for a stored stable id, or null when not allowlisted. */
    public static SettingId fromStableId(String stableId) {
        return SettingId.fromStableId(stableId);
    }

    /** @return the setting for an Android key, or null when not allowlisted. */
    public static SettingId fromAndroidKey(String androidKey) {
        return SettingId.fromAndroidKey(androidKey);
    }

    /** Platform support only. Whether the engine applies a setting is a separate question. */
    public static boolean isSupportedAt(SettingId id, int sdkInt) {
        return id != null && id.isSupportedAt(sdkInt);
    }
}

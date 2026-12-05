package com.devhoss.devguard.environment;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingValue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Compares a requested config against live device values and classifies how a profile
 * relates to the device right now.
 *
 * <p>A missing entry in the current-values map means the device value is unknown
 * (unreadable or unsupported), never "off". Float comparison uses a small tolerance
 * because Android does not round-trip scales bit-exactly.</p>
 */
public final class ConfigDiff {

    /** Float equality tolerance for diffs and read-back verification. */
    public static final float FLOAT_TOLERANCE = SettingValue.MATCH_TOLERANCE;

    public enum EntryState {
        /** The config does not request this setting; applying leaves it unchanged. */
        NOT_REQUESTED,
        /** The device already holds the requested value; no write is needed. */
        ALREADY_MATCHES,
        /** The device holds a different value; applying would write. */
        WILL_CHANGE,
        /** Requested, but the current device value could not be read. */
        CURRENT_UNKNOWN
    }

    public enum MatchState {
        /** Every requested, supported setting matches the device. */
        APPLIED,
        /** Some requested settings match; others differ or cannot be applied. */
        PARTIALLY_APPLIED,
        /** The device matches none of the requested, supported settings (or requests none). */
        CUSTOM,
        /** Nothing requested can be applied on this device / in this milestone. */
        UNSUPPORTED
    }

    public static final class Entry {
        public final SettingId id;
        public final SettingValue requested;
        public final SettingValue current;
        public final EntryState state;

        Entry(
                SettingId id,
                SettingValue requested,
                SettingValue current,
                EntryState state) {
            this.id = id;
            this.requested = requested;
            this.current = current;
            this.state = state;
        }
    }

    private ConfigDiff() {
    }

    /** Diffs every registry setting, in canonical order. */
    public static List<Entry> diff(
            EnvironmentConfig config, Map<SettingId, SettingValue> currentValues) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(currentValues, "currentValues");
        List<Entry> entries = new ArrayList<>();
        for (SettingId id : SettingRegistry.all()) {
            SettingValue requested = config.value(id);
            SettingValue current = currentValues.get(id);
            EntryState state;
            if (requested == null) {
                state = EntryState.NOT_REQUESTED;
            } else if (current == null) {
                state = EntryState.CURRENT_UNKNOWN;
            } else if (requested.matches(current, FLOAT_TOLERANCE)) {
                state = EntryState.ALREADY_MATCHES;
            } else {
                state = EntryState.WILL_CHANGE;
            }
            entries.add(new Entry(id, requested, current, state));
        }
        return entries;
    }

    /**
     * Classifies a config against the device for "Applied / Custom / ..." labelling.
     * A profile is APPLIED only when every requested setting the platform supports and
     * the engine applies currently matches; requested settings outside that set keep it
     * from ever being labelled applied.
     */
    public static MatchState matchState(
            EnvironmentConfig config,
            Map<SettingId, SettingValue> currentValues,
            int sdkInt,
            Set<SettingId> engineSupported) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(currentValues, "currentValues");
        Objects.requireNonNull(engineSupported, "engineSupported");

        int supportedRequested = 0;
        int unsupportedRequested = 0;
        int matches = 0;
        for (SettingId id : config.requestedIds()) {
            boolean applicable = SettingRegistry.isSupportedAt(id, sdkInt)
                    && engineSupported.contains(id);
            if (!applicable) {
                unsupportedRequested++;
                continue;
            }
            supportedRequested++;
            SettingValue current = currentValues.get(id);
            SettingValue requested = config.value(id);
            if (current != null && requested.matches(current, FLOAT_TOLERANCE)) {
                matches++;
            }
        }

        if (supportedRequested == 0) {
            return unsupportedRequested > 0 ? MatchState.UNSUPPORTED : MatchState.CUSTOM;
        }
        if (matches == supportedRequested && unsupportedRequested == 0) {
            return MatchState.APPLIED;
        }
        return matches > 0 ? MatchState.PARTIALLY_APPLIED : MatchState.CUSTOM;
    }
}

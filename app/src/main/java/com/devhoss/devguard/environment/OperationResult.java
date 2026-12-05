package com.devhoss.devguard.environment;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The honest outcome of one {@link EnvironmentController#apply} call.
 *
 * <p>Android setting writes are not a transaction, so there is deliberately no atomic
 * success claim: the overall status is derived from what the device actually reads after
 * the attempt, per setting. PARTIAL means some requested settings now match and some do
 * not; the per-setting results say which and why.</p>
 */
public final class OperationResult {

    public enum Status {
        SUCCESS,
        PARTIAL,
        FAILURE
    }

    public enum SettingStatus {
        /** Written and read back holding the requested value. */
        APPLIED,
        /** Already held the requested value; no write was needed. */
        ALREADY_MATCHES,
        /** The config did not request this setting. */
        NOT_REQUESTED,
        /** Cannot be applied here (platform or milestone); see the reason. */
        UNSUPPORTED,
        /** Application was attempted or required and the device does not match. */
        FAILED,
        /** The config itself was invalid; nothing was attempted. */
        SKIPPED_INVALID
    }

    public enum Reason {
        NONE,
        UNSUPPORTED_PLATFORM,
        ANIMATION_INTEGRATION_DEFERRED,
        MISSING_PERMISSION,
        REJECTED,
        NOT_CONFIRMED,
        NEEDS_DEVELOPER_OPTIONS,
        INVALID_CONFIGURATION
    }

    public static final class SettingResult {
        public final SettingId id;
        public final SettingStatus status;
        public final Reason reason;
        public final SettingValue requested;
        public final SettingValue before;
        public final SettingValue after;

        SettingResult(
                SettingId id,
                SettingStatus status,
                Reason reason,
                SettingValue requested,
                SettingValue before,
                SettingValue after) {
            this.id = id;
            this.status = status;
            this.reason = reason;
            this.requested = requested;
            this.before = before;
            this.after = after;
        }

        public boolean isSatisfied() {
            return status == SettingStatus.APPLIED || status == SettingStatus.ALREADY_MATCHES;
        }
    }

    public final Status status;
    public final List<SettingResult> settings;
    public final List<ConfigValidator.Problem> validationProblems;

    private final EnumMap<SettingId, SettingResult> byId;

    OperationResult(
            Status status,
            List<SettingResult> settings,
            List<ConfigValidator.Problem> validationProblems) {
        this.status = status;
        this.settings = Collections.unmodifiableList(new ArrayList<>(settings));
        this.validationProblems =
                Collections.unmodifiableList(new ArrayList<>(validationProblems));
        this.byId = new EnumMap<>(SettingId.class);
        for (SettingResult setting : settings) {
            byId.put(setting.id, setting);
        }
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }

    public SettingResult forId(SettingId id) {
        return byId.get(id);
    }

    /** Lowercase machine-readable overall status, for logs and diagnostics. */
    public String statusName() {
        return status.name();
    }

    /** Unmodifiable snapshot of a results map keyed by setting, for callers that prefer it. */
    public Map<SettingId, SettingResult> bySetting() {
        return Collections.unmodifiableMap(new EnumMap<>(byId));
    }
}

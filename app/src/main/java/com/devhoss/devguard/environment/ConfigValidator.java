package com.devhoss.devguard.environment;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingValue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Pure validation of a typed config before anything is diffed or written.
 *
 * <p>Value shape (kind, finite scale, range) is already guaranteed by
 * {@link SettingValue} construction and by strict deserialization, so those checks are
 * not repeated here. This validator owns the cross-setting and device-capability rules:
 * contradictory debugging requests are errors and stop application entirely, while
 * settings this device or this milestone cannot apply are warnings the controller turns
 * into explicit per-setting unsupported outcomes.</p>
 */
public final class ConfigValidator {

    public enum Severity {
        ERROR,
        WARNING
    }

    public enum Code {
        /** Debugging requested on while Developer Options is requested off in the same config. */
        CONTRADICTORY_DEBUGGING,
        /** Requested setting does not exist on this Android version. */
        UNSUPPORTED_PLATFORM,
        /** Animation scales are modelled but applied by a later milestone. */
        ANIMATION_INTEGRATION_DEFERRED,
        /** Recovery config carries an unknown original value; it will be left unchanged. */
        RECOVERY_UNKNOWN_LEFT_UNCHANGED
    }

    public static final class Problem {
        public final Severity severity;
        public final Code code;
        public final SettingId setting;
        public final String message;

        Problem(Severity severity, Code code, SettingId setting, String message) {
            this.severity = severity;
            this.code = code;
            this.setting = setting;
            this.message = message;
        }

        @Override
        public String toString() {
            return severity + " " + code + " " + setting + ": " + message;
        }
    }

    public static final class Result {
        public final List<Problem> problems;

        Result(List<Problem> problems) {
            this.problems = Collections.unmodifiableList(new ArrayList<>(problems));
        }

        public boolean hasErrors() {
            for (Problem problem : problems) {
                if (problem.severity == Severity.ERROR) {
                    return true;
                }
            }
            return false;
        }

        public boolean isClean() {
            return problems.isEmpty();
        }
    }

    private ConfigValidator() {
    }

    public static Result validate(EnvironmentConfig config, int sdkInt) {
        Objects.requireNonNull(config, "config");
        List<Problem> problems = new ArrayList<>();

        Boolean devOptions = requestedBoolean(config, SettingId.DEVELOPER_OPTIONS);
        if (devOptions != null && !devOptions) {
            requireNotContradictory(config, SettingId.USB_DEBUGGING, problems);
            requireNotContradictory(config, SettingId.WIRELESS_DEBUGGING, problems);
        }

        for (SettingId id : SettingRegistry.all()) {
            if (!config.isRequested(id)) {
                continue;
            }
            if (!SettingRegistry.isSupportedAt(id, sdkInt)) {
                problems.add(new Problem(Severity.WARNING, Code.UNSUPPORTED_PLATFORM, id,
                        id.stableId() + " is not available on this Android version"));
            } else if (id.type() == SettingValue.Kind.FLOAT) {
                problems.add(new Problem(
                        Severity.WARNING, Code.ANIMATION_INTEGRATION_DEFERRED, id,
                        id.stableId() + " is saved in profiles but applied by a later release"));
            }
        }

        if (config.isRecovery()) {
            for (SettingId id : SettingRegistry.all()) {
                if (config.isUnknown(id)) {
                    problems.add(new Problem(
                            Severity.WARNING, Code.RECOVERY_UNKNOWN_LEFT_UNCHANGED, id,
                            id.stableId() + " was unknown and will be left unchanged"));
                }
            }
        }

        return new Result(problems);
    }

    private static void requireNotContradictory(
            EnvironmentConfig config, SettingId debugging, List<Problem> problems) {
        Boolean requested = requestedBoolean(config, debugging);
        if (requested != null && requested) {
            problems.add(new Problem(Severity.ERROR, Code.CONTRADICTORY_DEBUGGING, debugging,
                    debugging.stableId()
                            + " cannot be turned on while Developer Options is turned off"));
        }
    }

    private static Boolean requestedBoolean(EnvironmentConfig config, SettingId id) {
        SettingValue value = config.value(id);
        if (value == null || value.kind() != SettingValue.Kind.BOOLEAN) {
            return null;
        }
        return value.asBoolean();
    }
}

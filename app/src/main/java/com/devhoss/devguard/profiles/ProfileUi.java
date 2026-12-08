package com.devhoss.devguard.profiles;

import android.content.Context;

import com.devhoss.devguard.R;
import com.devhoss.devguard.environment.ConfigDiff;
import com.devhoss.devguard.environment.OperationResult;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingValue;

import java.util.Locale;

/** Shared labels, value formatting, and honest outcome wording for profile screens. */
public final class ProfileUi {

    private ProfileUi() {
    }

    public static String label(Context context, SettingId id) {
        switch (id) {
            case DEVELOPER_OPTIONS:
                return context.getString(R.string.dev_options_title);
            case USB_DEBUGGING:
                return context.getString(R.string.usb_title);
            case WIRELESS_DEBUGGING:
                return context.getString(R.string.wifi_title);
            case WINDOW_ANIMATION_SCALE:
                return context.getString(R.string.window_animation_title);
            case TRANSITION_ANIMATION_SCALE:
                return context.getString(R.string.transition_animation_title);
            case ANIMATOR_DURATION_SCALE:
                return context.getString(R.string.animator_duration_title);
            default:
                return id.stableId();
        }
    }

    public static String formatValue(Context context, SettingValue value) {
        if (value == null) {
            return context.getString(R.string.preview_current_unknown);
        }
        if (value.kind() == SettingValue.Kind.BOOLEAN) {
            return context.getString(
                    value.asBoolean() ? R.string.state_on : R.string.state_off);
        }
        return formatScale(value.asFloat());
    }

    static String formatScale(float scale) {
        if (scale == Math.floor(scale)) {
            return String.format(Locale.US, "%d\u00D7", (int) scale);
        }
        if (scale * 10 == Math.floor(scale * 10)) {
            return String.format(Locale.US, "%.1f\u00D7", scale);
        }
        // Arbitrary stored scales (for example 0.75 from the device) keep their exact
        // value in the label instead of rounding to one decimal.
        return Float.toString(scale) + "\u00D7";
    }

    /** Observed read-back for a failed setting, or an explicit unknown marker. */
    public static String observedText(Context context, SettingValue after) {
        return after == null
                ? context.getString(R.string.dg_result_observed_unknown)
                : context.getString(
                        R.string.dg_result_observed, formatValue(context, after));
    }

    /**
     * Observed value plus the real reason for a failed setting. Never claims the old
     * value survived: a failed read-back can differ from the original.
     */
    public static String failureDetail(
            Context context, OperationResult.Reason reason, SettingValue after) {
        String observed = observedText(context, after);
        String reasonLabel = reasonText(context, reason);
        return reasonLabel.isEmpty() ? observed : observed + " \u00B7 " + reasonLabel;
    }

    public static String reasonText(Context context, OperationResult.Reason reason) {
        switch (reason) {
            case UNSUPPORTED_PLATFORM:
                return context.getString(R.string.reason_unsupported_platform);
            case PRECONDITION_MISMATCH:
                return context.getString(R.string.reason_precondition_mismatch);
            case MISSING_PERMISSION:
                return context.getString(R.string.reason_missing_permission);
            case REJECTED:
                return context.getString(R.string.reason_rejected);
            case NOT_CONFIRMED:
                return context.getString(R.string.reason_not_confirmed);
            case NEEDS_DEVELOPER_OPTIONS:
                return context.getString(R.string.reason_needs_dev_options);
            case INVALID_CONFIGURATION:
                return context.getString(R.string.reason_invalid_configuration);
            case NONE:
            default:
                return "";
        }
    }

    /**
     * One preview line for a requested setting: label, current → requested, and the
     * plain-language consequence. Unsupported settings say so instead of hiding.
     */
    static String previewLine(
            Context context, ConfigDiff.Entry entry, int sdkInt) {
        StringBuilder line = new StringBuilder();
        line.append(label(context, entry.id));
        line.append(": ");
        line.append(formatValue(context, entry.current));
        line.append(" \u2192 ");
        line.append(formatValue(context, entry.requested));
        line.append(" (");
        if (!SettingRegistry.isSupportedAt(entry.id, sdkInt)) {
            line.append(context.getString(R.string.preview_unsupported));
            line.append(" \u00B7 ");
            line.append(context.getString(R.string.reason_unsupported_platform));
        } else {
            switch (entry.state) {
                case ALREADY_MATCHES:
                    line.append(context.getString(R.string.preview_already_matches));
                    break;
                case CURRENT_UNKNOWN:
                    line.append(context.getString(R.string.preview_will_change));
                    line.append(" \u00B7 ");
                    line.append(context.getString(R.string.preview_current_unknown));
                    break;
                case WILL_CHANGE:
                default:
                    line.append(context.getString(R.string.preview_will_change));
                    break;
            }
        }
        line.append(")");
        return line.toString();
    }

    static String stateLabel(Context context, ConfigDiff.MatchState state) {
        switch (state) {
            case APPLIED:
                return context.getString(R.string.profile_state_applied);
            case PARTIALLY_APPLIED:
                return context.getString(R.string.profile_state_partially_applied);
            case UNSUPPORTED:
                return context.getString(R.string.profile_state_unsupported);
            case CUSTOM:
            default:
                return context.getString(R.string.profile_state_custom);
        }
    }
}

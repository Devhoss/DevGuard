package com.devhoss.devguard.environment;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingRegistry;
import com.devhoss.devguard.settings.SettingValue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Validates, diffs, applies, and verifies a typed {@link EnvironmentConfig}.
 *
 * <p>Contract:</p>
 * <ul>
 *   <li>Only requested settings are touched, and writes that would change nothing are
 *       skipped.</li>
 *   <li>Developer Options is enabled before debugging is enabled; debugging is disabled
 *       before Developer Options is disabled. Order is deterministic.</li>
 *   <li>Every write is read back afterwards. Outcomes describe the device's actual final
 *       state, never the hoped-for one.</li>
 *   <li>Unsupported, unknown, refused, and unconfirmed states stay explicit in
 *       {@link OperationResult}. There is no atomic transaction: partial application is
 *       reported as PARTIAL with the applied settings named.</li>
 *   <li>The legacy Safe Mode snapshot is never read or written here. Applying a profile
 *       cannot overwrite it.</li>
 * </ul>
 *
 * <p>Animation scales apply independently of the Developer Options master switch:
 * they are written and verified like every other setting, in registry order after
 * debugging settings (and before a disabling Developer Options).</p>
 */
public final class EnvironmentController {

    /** Every setting in the registry is writable through the gateway in this milestone. */
    private static final Set<SettingId> ENGINE_SUPPORTED = Collections.unmodifiableSet(
            EnumSet.of(
                    SettingId.DEVELOPER_OPTIONS,
                    SettingId.USB_DEBUGGING,
                    SettingId.WIRELESS_DEBUGGING,
                    SettingId.WINDOW_ANIMATION_SCALE,
                    SettingId.TRANSITION_ANIMATION_SCALE,
                    SettingId.ANIMATOR_DURATION_SCALE));

    private EnvironmentController() {
    }

    public static boolean isEngineSupported(SettingId id) {
        return ENGINE_SUPPORTED.contains(id);
    }

    public static Set<SettingId> engineSupported() {
        return ENGINE_SUPPORTED;
    }

    /**
     * Reads the current device configuration as a recovery config: every setting is
     * either a known value or explicitly unknown.
     */
    public static EnvironmentConfig readCurrent(SettingGateway gateway) {
        Objects.requireNonNull(gateway, "gateway");
        EnvironmentConfig.Builder builder = EnvironmentConfig.recoveryBuilder();
        for (SettingId id : SettingRegistry.all()) {
            SettingValue value = gateway.isSupported(id) ? gateway.read(id) : null;
            if (value == null) {
                builder.markUnknown(id);
            } else {
                builder.put(id, value);
            }
        }
        return builder.build();
    }

    /** Reads the device values for exactly the settings a config requests. */
    public static Map<SettingId, SettingValue> readRequested(
            SettingGateway gateway, EnvironmentConfig config) {
        Objects.requireNonNull(gateway, "gateway");
        Objects.requireNonNull(config, "config");
        Map<SettingId, SettingValue> current = new EnumMap<>(SettingId.class);
        for (SettingId id : config.requestedIds()) {
            if (gateway.isSupported(id)) {
                SettingValue value = gateway.read(id);
                if (value != null) {
                    current.put(id, value);
                }
            }
        }
        return current;
    }

    /**
     * Deterministic dependency-safe write order for the given ids.
     *
     * <p>Enabling Developer Options ranks first. When Developer Options is being turned
     * off it ranks last, after Wireless then USB debugging (mirroring Safe Mode). In all
     * other cases USB before Wireless. Animation scales keep registry order between
     * debugging and a disabling master switch.</p>
     */
    public static List<SettingId> applyOrder(
            List<SettingId> idsToWrite, EnvironmentConfig config) {
        Objects.requireNonNull(idsToWrite, "idsToWrite");
        Objects.requireNonNull(config, "config");
        List<SettingId> ordered = new ArrayList<>(idsToWrite);
        ordered.sort((left, right) -> {
            int byRank = Integer.compare(rank(left, config), rank(right, config));
            return byRank != 0
                    ? byRank
                    : Integer.compare(left.ordinal(), right.ordinal());
        });
        return ordered;
    }

    private static int rank(SettingId id, EnvironmentConfig config) {
        SettingValue devOptions = config.value(SettingId.DEVELOPER_OPTIONS);
        boolean disablingDevOptions = devOptions != null
                && devOptions.kind() == SettingValue.Kind.BOOLEAN
                && !devOptions.asBoolean();
        if (id == SettingId.DEVELOPER_OPTIONS) {
            return disablingDevOptions ? 4 : 0;
        }
        if (disablingDevOptions) {
            if (id == SettingId.WIRELESS_DEBUGGING) {
                return 1;
            }
            if (id == SettingId.USB_DEBUGGING) {
                return 2;
            }
            return 3;
        }
        if (id == SettingId.USB_DEBUGGING) {
            return 1;
        }
        if (id == SettingId.WIRELESS_DEBUGGING) {
            return 2;
        }
        return 3;
    }

    /**
     * Per-write journaling hooks for guarded applies (timed sessions). All methods are
     * no-ops by default; plain profile applies pass no listener. Callbacks run on the
     * applying thread in this order per setting: {@code onIntent} (persisted before
     * anything else), precondition re-read + check, the system write immediately after
     * a passing check (no journaling in between), verify read, then
     * {@code onWriteConfirmed}/{@code onWriteFailed}. Implementations must persist
     * synchronously; a throwing callback aborts the apply (fail-closed), leaving
     * INTENT orphans for reconciliation.
     */
    public interface WriteJournalListener {
        default void onIntent(SettingId id, SettingValue expected, SettingValue intended) {
        }

        default void onGuardSkipped(SettingId id, SettingValue observedLive) {
        }

        default void onSkippedMatch(SettingId id, SettingValue intended) {
        }

        /** A setting rejected in precheck (unsupported / no permission): no write attempted. */
        default void onPrecheckFailed(SettingId id, SettingValue intended, SettingValue observed) {
        }

        default void onWriteConfirmed(SettingId id, SettingValue intended, SettingValue after) {
        }

        default void onWriteFailed(SettingId id, SettingValue intended, SettingValue after) {
        }
    }

    public static OperationResult apply(
            SettingGateway gateway, EnvironmentConfig config, int sdkInt) {
        return applyInternal(gateway, config, sdkInt, null, null);
    }

    /**
     * Guarded apply for timed sessions: settings present in {@code expectedCurrent}
     * are re-read immediately before their write and skipped with
     * {@code FAILED/PRECONDITION_MISMATCH} when the live value no longer matches the
     * expected one (external change detected at the last possible moment). A null
     * expected value means "expect still-unknown". The residual race — a change
     * between the precondition read and the system write — cannot be closed:
     * Settings offers no compare-and-swap, and if the overwritten value equals the
     * intended one the overwrite may be undetectable afterwards.
     */
    public static OperationResult applyGuarded(
            SettingGateway gateway,
            EnvironmentConfig config,
            int sdkInt,
            Map<SettingId, SettingValue> expectedCurrent,
            WriteJournalListener journal) {
        return applyInternal(gateway, config, sdkInt, expectedCurrent, journal);
    }

    private static OperationResult applyInternal(
            SettingGateway gateway,
            EnvironmentConfig config,
            int sdkInt,
            Map<SettingId, SettingValue> expectedCurrent,
            WriteJournalListener journal) {
        Objects.requireNonNull(gateway, "gateway");
        Objects.requireNonNull(config, "config");

        Map<SettingId, SettingValue> before = readRequested(gateway, config);
        ConfigValidator.Result validation = ConfigValidator.validate(config, sdkInt);
        List<ConfigDiff.Entry> diff = ConfigDiff.diff(config, before);
        Map<SettingId, ConfigDiff.Entry> diffById = new EnumMap<>(SettingId.class);
        for (ConfigDiff.Entry entry : diff) {
            diffById.put(entry.id, entry);
        }

        List<OperationResult.SettingResult> results = new ArrayList<>();
        Map<SettingId, OperationResult.SettingResult> resultById =
                new EnumMap<>(SettingId.class);

        if (validation.hasErrors()) {
            for (SettingId id : SettingRegistry.all()) {
                SettingValue requested = config.value(id);
                OperationResult.SettingResult result;
                if (requested == null) {
                    result = notRequested(id, before.get(id));
                } else {
                    result = new OperationResult.SettingResult(
                            id,
                            OperationResult.SettingStatus.SKIPPED_INVALID,
                            OperationResult.Reason.INVALID_CONFIGURATION,
                            requested,
                            before.get(id),
                            before.get(id));
                }
                addResult(results, resultById, result);
            }
            return new OperationResult(
                    OperationResult.Status.FAILURE, results, validation.problems);
        }

        boolean permitted = gateway.hasPermission();

        // Effective Developer Options state for the debugging dependency rule. Starts at
        // the live device value (readRequested only reads requested ids, so fall back to
        // a direct read when Developer Options itself is not requested) and updates when
        // this apply writes it.
        Boolean effectiveDevOptions = readBooleanOrNull(before, SettingId.DEVELOPER_OPTIONS);
        if (effectiveDevOptions == null) {
            SettingValue live = gateway.isSupported(SettingId.DEVELOPER_OPTIONS)
                    ? gateway.read(SettingId.DEVELOPER_OPTIONS)
                    : null;
            effectiveDevOptions = live != null
                    && live.kind() == SettingValue.Kind.BOOLEAN ? live.asBoolean() : null;
        }

        List<SettingId> idsToWrite = new ArrayList<>();
        for (SettingId id : SettingRegistry.all()) {
            OperationResult.SettingResult precheck = precheck(
                    gateway, config, diffById.get(id), sdkInt, permitted, journal);
            if (precheck != null) {
                addResult(results, resultById, precheck);
            } else {
                idsToWrite.add(id);
            }
        }

        for (SettingId id : applyOrder(idsToWrite, config)) {
            SettingValue requested = config.value(id);
            OperationResult.SettingResult result;
            SettingValue liveNow = before.get(id);
            boolean guardFailed = false;
            if (journal != null) {
                SettingValue expectedValue = expectedCurrent == null
                        ? null
                        : expectedCurrent.get(id);
                journal.onIntent(id, expectedValue, requested);
                if (expectedCurrent != null && expectedCurrent.containsKey(id)) {
                    liveNow = gateway.isSupported(id) ? gateway.read(id) : null;
                    if (!valuesMatch(expectedValue, liveNow)) {
                        guardFailed = true;
                        journal.onGuardSkipped(id, liveNow);
                    }
                }
            }
            if (guardFailed) {
                result = new OperationResult.SettingResult(
                        id,
                        OperationResult.SettingStatus.FAILED,
                        OperationResult.Reason.PRECONDITION_MISMATCH,
                        requested,
                        before.get(id),
                        liveNow);
            } else if (isDebugging(id) && requested.asBoolean()
                    && !Boolean.TRUE.equals(effectiveDevOptions)) {
                result = new OperationResult.SettingResult(
                        id,
                        OperationResult.SettingStatus.FAILED,
                        OperationResult.Reason.NEEDS_DEVELOPER_OPTIONS,
                        requested,
                        before.get(id),
                        before.get(id));
                if (journal != null) {
                    journal.onWriteFailed(id, requested, liveNow);
                }
            } else {
                DevSettings.Result writeResult = gateway.write(id, requested);
                SettingValue after = gateway.isSupported(id) ? gateway.read(id) : null;
                if (id == SettingId.DEVELOPER_OPTIONS
                        && after != null
                        && after.kind() == SettingValue.Kind.BOOLEAN) {
                    effectiveDevOptions = after.asBoolean();
                }
                result = outcomeAfterWrite(
                        id, requested, before.get(id), after, writeResult);
                if (journal != null) {
                    if (result.status == OperationResult.SettingStatus.APPLIED) {
                        journal.onWriteConfirmed(id, requested, after);
                    } else {
                        journal.onWriteFailed(id, requested, after);
                    }
                }
            }
            resultById.put(id, result);
        }

        // Present results in canonical registry order regardless of write order.
        List<OperationResult.SettingResult> orderedResults = new ArrayList<>();
        for (SettingId id : SettingRegistry.all()) {
            OperationResult.SettingResult result = resultById.get(id);
            if (result != null) {
                orderedResults.add(result);
            }
        }

        return new OperationResult(
                overallStatus(config, resultById), orderedResults, validation.problems);
    }

    private static OperationResult.SettingResult precheck(
            SettingGateway gateway,
            EnvironmentConfig config,
            ConfigDiff.Entry entry,
            int sdkInt,
            boolean permitted,
            WriteJournalListener journal) {
        SettingId id = entry.id;
        SettingValue requested = entry.requested;
        if (requested == null) {
            return notRequested(id, entry.current);
        }
        if (!SettingRegistry.isSupportedAt(id, sdkInt)) {
            if (journal != null) {
                journal.onPrecheckFailed(id, requested, entry.current);
            }
            return new OperationResult.SettingResult(
                    id,
                    OperationResult.SettingStatus.UNSUPPORTED,
                    OperationResult.Reason.UNSUPPORTED_PLATFORM,
                    requested,
                    entry.current,
                    entry.current);
        }
        if (!isEngineSupported(id) || !gateway.isWritable(id)) {
            if (journal != null) {
                journal.onPrecheckFailed(id, requested, entry.current);
            }
            return new OperationResult.SettingResult(
                    id,
                    OperationResult.SettingStatus.UNSUPPORTED,
                    OperationResult.Reason.UNSUPPORTED_PLATFORM,
                    requested,
                    entry.current,
                    entry.current);
        }
        if (entry.state == ConfigDiff.EntryState.ALREADY_MATCHES) {
            if (journal != null) {
                journal.onSkippedMatch(id, requested);
            }
            return new OperationResult.SettingResult(
                    id,
                    OperationResult.SettingStatus.ALREADY_MATCHES,
                    OperationResult.Reason.NONE,
                    requested,
                    entry.current,
                    entry.current);
        }
        // CURRENT_UNKNOWN and WILL_CHANGE both proceed to a verified write attempt,
        // except that a missing permission is reported without touching the device.
        if (!permitted) {
            if (journal != null) {
                journal.onPrecheckFailed(id, requested, entry.current);
            }
            return new OperationResult.SettingResult(
                    id,
                    OperationResult.SettingStatus.FAILED,
                    OperationResult.Reason.MISSING_PERMISSION,
                    requested,
                    entry.current,
                    entry.current);
        }
        return null;
    }

    private static boolean valuesMatch(SettingValue expected, SettingValue live) {
        if (expected == null || live == null) {
            return expected == live;
        }
        return expected.matches(live, ConfigDiff.FLOAT_TOLERANCE);
    }

    private static OperationResult.SettingResult outcomeAfterWrite(
            SettingId id,
            SettingValue requested,
            SettingValue before,
            SettingValue after,
            DevSettings.Result writeResult) {
        if (after != null && requested.matches(after, ConfigDiff.FLOAT_TOLERANCE)) {
            return new OperationResult.SettingResult(
                    id,
                    OperationResult.SettingStatus.APPLIED,
                    OperationResult.Reason.NONE,
                    requested,
                    before,
                    after);
        }
        OperationResult.Reason reason;
        OperationResult.SettingStatus status = OperationResult.SettingStatus.FAILED;
        switch (writeResult) {
            case MISSING_PERMISSION:
                reason = OperationResult.Reason.MISSING_PERMISSION;
                break;
            case REJECTED:
                reason = OperationResult.Reason.REJECTED;
                break;
            case UNSUPPORTED:
                reason = OperationResult.Reason.UNSUPPORTED_PLATFORM;
                status = OperationResult.SettingStatus.UNSUPPORTED;
                break;
            case OK:
            case NOT_CONFIRMED:
            default:
                reason = OperationResult.Reason.NOT_CONFIRMED;
                break;
        }
        return new OperationResult.SettingResult(
                id, status, reason, requested, before, after);
    }

    private static OperationResult.Status overallStatus(
            EnvironmentConfig config,
            Map<SettingId, OperationResult.SettingResult> resultById) {
        int requestedCount = 0;
        int satisfiedCount = 0;
        for (SettingId id : config.requestedIds()) {
            requestedCount++;
            OperationResult.SettingResult result = resultById.get(id);
            if (result != null && result.isSatisfied()) {
                satisfiedCount++;
            }
        }
        if (requestedCount == 0 || satisfiedCount == requestedCount) {
            return OperationResult.Status.SUCCESS;
        }
        return satisfiedCount > 0
                ? OperationResult.Status.PARTIAL
                : OperationResult.Status.FAILURE;
    }

    private static boolean isDebugging(SettingId id) {
        return id == SettingId.USB_DEBUGGING || id == SettingId.WIRELESS_DEBUGGING;
    }

    private static Boolean readBooleanOrNull(
            Map<SettingId, SettingValue> values, SettingId id) {
        SettingValue value = values.get(id);
        if (value == null || value.kind() != SettingValue.Kind.BOOLEAN) {
            return null;
        }
        return value.asBoolean();
    }

    private static OperationResult.SettingResult notRequested(
            SettingId id, SettingValue current) {
        return new OperationResult.SettingResult(
                id,
                OperationResult.SettingStatus.NOT_REQUESTED,
                OperationResult.Reason.NONE,
                null,
                current,
                current);
    }

    private static void addResult(
            List<OperationResult.SettingResult> results,
            Map<SettingId, OperationResult.SettingResult> resultById,
            OperationResult.SettingResult result) {
        resultById.put(result.id, result);
        results.add(result);
    }
}

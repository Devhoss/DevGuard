package com.devhoss.devguard.sessions;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import java.util.Objects;

/**
 * One append-only user resolution referencing an original journal entry (or, with all
 * reference fields null, the whole session via {@code DISCARD_SESSION}). The original
 * journal row is never modified by a resolution; obligation checks consult these rows.
 */
public final class SessionWriteResolution {

    /** What the user chose for the referenced entry (or the whole session). */
    public enum Resolution {
        ACCEPT_CURRENT,
        RESTORE_ORIGINAL,
        DISCARD_SESSION
    }

    /** How the chosen resolution concluded. */
    public enum Outcome {
        ACCEPTED,
        DONE,
        FAILED_NO_CHANGE,
        FAILED_UNVERIFIED,
        GUARD_SKIPPED,
        SATISFIED_BY_OBSERVATION
    }

    public final String sessionId;
    /** Referenced journal operation; null for session-level resolutions. */
    public final WriteOperation refOperation;
    public final String refOperationId;
    public final SettingId settingId;
    public final Resolution resolution;
    public final Outcome outcome;
    public final SettingValue observed;
    public final long resolvedAtMs;

    public SessionWriteResolution(
            String sessionId,
            WriteOperation refOperation,
            String refOperationId,
            SettingId settingId,
            Resolution resolution,
            Outcome outcome,
            SettingValue observed,
            long resolvedAtMs) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.refOperation = refOperation;
        this.refOperationId = refOperationId;
        this.settingId = settingId;
        this.resolution = Objects.requireNonNull(resolution, "resolution");
        this.outcome = Objects.requireNonNull(outcome, "outcome");
        this.observed = observed;
        this.resolvedAtMs = resolvedAtMs;
    }

    /** True when this row closes the referenced entry's obligation. */
    public boolean isTerminalSuccess() {
        return outcome == Outcome.ACCEPTED
                || outcome == Outcome.DONE
                || outcome == Outcome.SATISFIED_BY_OBSERVATION;
    }

    @Override
    public String toString() {
        return "Resolution{" + refOperation + "/" + refOperationId + " " + settingId
                + " " + resolution + "/" + outcome + "}";
    }
}

package com.devhoss.devguard.sessions;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import java.util.Objects;

/**
 * One per-setting write attempt, journaled before the system write so a crash at any
 * point leaves recoverable provenance. Keyed by
 * {@code (sessionId, operation, operationId, settingId)}; a retry is a new
 * {@code operationId} whose {@code retryOfOperationId} references the interrupted
 * attempt it supersedes. Rows are never deleted or rewritten across operations —
 * only the owning attempt may advance its own phase from {@code INTENT} to terminal.
 */
public final class SessionWrite {

    public final String sessionId;
    public final WriteOperation operation;
    public final String operationId;
    public final SettingId settingId;
    /** Previous attempt this one retries, or null for a first attempt. */
    public final String retryOfOperationId;
    /** Precondition the guard checks immediately before writing; null = expect-unknown. */
    public final SettingValue expected;
    /** Target value this attempt writes. */
    public final SettingValue intended;
    public final WritePhase phase;
    /** Post-write observed value; null until a terminal phase records it. */
    public final SettingValue observed;
    public final long updatedAt;

    public SessionWrite(
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId,
            String retryOfOperationId,
            SettingValue expected,
            SettingValue intended,
            WritePhase phase,
            SettingValue observed,
            long updatedAt) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.operation = Objects.requireNonNull(operation, "operation");
        this.operationId = Objects.requireNonNull(operationId, "operationId");
        this.settingId = Objects.requireNonNull(settingId, "settingId");
        this.retryOfOperationId = retryOfOperationId;
        this.expected = expected;
        this.intended = Objects.requireNonNull(intended, "intended");
        this.phase = Objects.requireNonNull(phase, "phase");
        this.observed = observed;
        this.updatedAt = updatedAt;
    }

    /** A fresh attempt in {@code INTENT}, persisted before the guarded write. */
    public static SessionWrite intent(
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId,
            String retryOfOperationId,
            SettingValue expected,
            SettingValue intended,
            long nowMs) {
        return new SessionWrite(
                sessionId, operation, operationId, settingId, retryOfOperationId,
                expected, intended, WritePhase.INTENT, null, nowMs);
    }

    public SessionWrite withPhase(WritePhase newPhase, SettingValue newObserved, long nowMs) {
        return new SessionWrite(
                sessionId, operation, operationId, settingId, retryOfOperationId,
                expected, intended, newPhase, newObserved, nowMs);
    }

    /** True while this attempt never reached a terminal phase (crash orphan). */
    public boolean isOrphaned() {
        return phase == WritePhase.INTENT;
    }

    /** True when this attempt's outcome alone leaves an unresolved obligation. */
    public boolean isUnresolved() {
        return phase == WritePhase.INTENT || phase == WritePhase.FAILED_UNVERIFIED;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof SessionWrite)) {
            return false;
        }
        SessionWrite that = (SessionWrite) other;
        return updatedAt == that.updatedAt
                && sessionId.equals(that.sessionId)
                && operation == that.operation
                && operationId.equals(that.operationId)
                && settingId == that.settingId
                && Objects.equals(retryOfOperationId, that.retryOfOperationId)
                && Objects.equals(expected, that.expected)
                && intended.equals(that.intended)
                && phase == that.phase
                && Objects.equals(observed, that.observed);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                sessionId, operation, operationId, settingId, retryOfOperationId,
                expected, intended, phase, observed, updatedAt);
    }

    @Override
    public String toString() {
        return "SessionWrite{" + operation + "/" + operationId + " " + settingId
                + " " + phase + "}";
    }
}

package com.devhoss.devguard.sessions;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import java.util.Objects;

/**
 * One append-only reconciliation record against a journal entry. Rows are never
 * updated or deleted; the latest record per entry governs its handling, and history
 * (including repeated crash/resume cycles) remains reconstructible from the log.
 */
public final class SessionWriteReconciliation {

    public final String sessionId;
    public final WriteOperation operation;
    public final String operationId;
    public final SettingId settingId;
    public final ReconciliationClass classification;
    /** Successful retry that resolved this orphan; only for RESOLVED_BY_RETRY. */
    public final String retryOperationId;
    /** Live value observed at reconciliation time, when one was read. */
    public final SettingValue observed;
    public final long recordedAtMs;

    public SessionWriteReconciliation(
            String sessionId,
            WriteOperation operation,
            String operationId,
            SettingId settingId,
            ReconciliationClass classification,
            String retryOperationId,
            SettingValue observed,
            long recordedAtMs) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.operation = Objects.requireNonNull(operation, "operation");
        this.operationId = Objects.requireNonNull(operationId, "operationId");
        this.settingId = Objects.requireNonNull(settingId, "settingId");
        this.classification = Objects.requireNonNull(classification, "classification");
        this.retryOperationId = retryOperationId;
        this.observed = observed;
        this.recordedAtMs = recordedAtMs;
    }

    @Override
    public String toString() {
        return "Reconciliation{" + operation + "/" + operationId + " " + settingId
                + " " + classification + "}";
    }
}

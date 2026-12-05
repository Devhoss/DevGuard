package com.devhoss.devguard.sessions;

/**
 * Append-only reconciliation classifications for interrupted journal entries
 * (orphan {@code INTENT} rows) and their resolutions-by-retry.
 */
public enum ReconciliationClass {
    /** Device already at the attempt's intended value; satisfied without claiming the write. */
    SATISFIED_BY_OBSERVATION,
    /** Device still at the expected value; a fresh guarded attempt may safely resume. */
    RESUMABLE,
    /** Device matches neither expected nor intended; preserve and surface as conflict. */
    CONFLICT,
    /** A named retry attempt later reached verified DONE, resolving this orphan. */
    RESOLVED_BY_RETRY,
    /** Interrupted attempt proven not to have landed (device still at expected value). */
    NOT_APPLIED
}

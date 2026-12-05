package com.devhoss.devguard.sessions;

/**
 * Lifecycle states of a timed session. Timer expiry alone never clears a recovery
 * obligation: {@code COMPLETED_WITH_CONFLICTS} and {@code FAILED_INTERRUPTED} remain
 * blocking until every journal entry is resolved (see SessionStore obligation rules).
 */
public enum SessionStatus {
    PREPARING,
    APPLYING,
    ACTIVE,
    ACTIVE_PARTIAL,
    RESTORING,
    RESTORE_FAILED,
    COMPLETED,
    COMPLETED_WITH_CONFLICTS,
    FAILED,
    FAILED_INTERRUPTED,
    DISCARDED;

    /** True while this status alone blocks starting another session. */
    public boolean isBlocking() {
        return this != COMPLETED && this != FAILED && this != DISCARDED;
    }
}

package com.devhoss.devguard.sessions;

/**
 * Lifecycle of one per-setting write attempt. {@code INTENT} is persisted before the
 * guarded write; exactly one terminal phase follows it within the same attempt.
 * `FAILED_NO_CHANGE` is proven untouched-by-us; `FAILED_UNVERIFIED` is not — the
 * device may have changed (clamped, partially applied, unreadable aftermath) and the
 * entry stays an unresolved obligation until explicitly resolved.
 */
public enum WritePhase {
    INTENT,
    DONE,
    FAILED_NO_CHANGE,
    FAILED_UNVERIFIED,
    GUARD_SKIPPED,
    SKIPPED_MATCH;

    public boolean isTerminal() {
        return this != INTENT;
    }
}

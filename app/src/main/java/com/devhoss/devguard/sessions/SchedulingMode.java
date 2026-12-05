package com.devhoss.devguard.sessions;

/**
 * How the expiry alarm for a session was actually installed. {@code EXACT_FALLBACK}
 * means an exact alarm was planned but exact access was unavailable at confirm time,
 * so only the inexact backup is live and restoration may be delayed.
 */
public enum SchedulingMode {
    EXACT,
    INEXACT,
    EXACT_FALLBACK
}

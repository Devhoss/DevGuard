package com.devhoss.devguard.sessions;

/**
 * Alarm scheduling boundary for timed sessions. Production implementation (next PR)
 * drives `AlarmManager` with dual exact+inexact alarms per generation; tests use a
 * recording fake. Implementations must never cancel a superseded generation before
 * {@link #scheduleGeneration(Session)} for its replacement has returned installed.
 */
public interface SessionScheduler {

    /** What a scheduling attempt actually installed. */
    final class SchedulingResult {
        public final boolean inexactInstalled;
        public final boolean exactInstalled;

        public SchedulingResult(boolean inexactInstalled, boolean exactInstalled) {
            this.inexactInstalled = inexactInstalled;
            this.exactInstalled = exactInstalled;
        }
    }

    /** Schedules the exact+inexact pair for the session's current alarm generation. */
    SchedulingResult scheduleGeneration(Session session);

    /** Schedules the immediate recovery safeguard used during restoration. */
    void scheduleRecovery(Session session);

    /** Cancels both alarms of one superseded generation. */
    void cancelGeneration(String sessionId, int generation);

    /** Cancels every outstanding alarm for a session (all generations + recovery). */
    void cancelAll(String sessionId);
}

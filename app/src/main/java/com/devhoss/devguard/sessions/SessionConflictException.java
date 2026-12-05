package com.devhoss.devguard.sessions;

/** Thrown when a new session would violate the single-active-session obligation rule. */
public final class SessionConflictException extends RuntimeException {

    private final String blockingSessionId;

    public SessionConflictException(String blockingSessionId) {
        super(blockingSessionId == null
                ? "An unresolved recovery obligation blocks a new session"
                : "Session " + blockingSessionId + " has an unresolved recovery obligation");
        this.blockingSessionId = blockingSessionId;
    }

    /** The session whose status or journal entries block, or null if unknown. */
    public String blockingSessionId() {
        return blockingSessionId;
    }
}

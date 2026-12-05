package com.devhoss.devguard.sessions;

/** Which engine operation a journal entry belongs to. Entries never cross operations. */
public enum WriteOperation {
    APPLY,
    RESTORE,
    CONFLICT_OVERWRITE
}

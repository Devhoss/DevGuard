package com.devhoss.devguard.profiles;

/** Thrown when a profile is saved under a name another profile already uses. */
public final class ProfileNameConflictException extends RuntimeException {

    public ProfileNameConflictException(String name) {
        super("A profile named \"" + name + "\" already exists");
    }
}

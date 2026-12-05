package com.devhoss.devguard.profiles;

/** Thrown when creating or duplicating a profile would exceed the profile limit. */
public final class ProfileLimitException extends RuntimeException {

    public ProfileLimitException(int limit) {
        super("Profile limit of " + limit + " reached");
    }
}

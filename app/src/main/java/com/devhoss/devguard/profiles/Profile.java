package com.devhoss.devguard.profiles;

import com.devhoss.devguard.environment.EnvironmentConfig;

import java.util.Objects;
import java.util.UUID;

/** A named, reusable developer configuration stored locally on the device. */
public final class Profile {

    public final String id;
    public final String name;
    public final String description;
    public final EnvironmentConfig config;
    public final long createdAt;
    public final long updatedAt;

    public Profile(
            String id,
            String name,
            String description,
            EnvironmentConfig config,
            long createdAt,
            long updatedAt) {
        this.id = Objects.requireNonNull(id, "id");
        if (id.trim().isEmpty()) {
            throw new IllegalArgumentException("Profile id must not be blank");
        }
        this.name = ProfileStore.normalizeName(name);
        this.description = ProfileStore.normalizeDescription(description);
        this.config = Objects.requireNonNull(config, "config");
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /** Creates a new profile with a fresh id and the current timestamp. */
    public static Profile createNew(
            String name, String description, EnvironmentConfig config) {
        long now = System.currentTimeMillis();
        return new Profile(
                UUID.randomUUID().toString(), name, description, config, now, now);
    }

    /** Returns a copy with edited fields; id and createdAt are preserved. */
    public Profile withEdits(
            String newName, String newDescription, EnvironmentConfig newConfig) {
        return new Profile(
                id,
                newName,
                newDescription,
                newConfig,
                createdAt,
                System.currentTimeMillis());
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Profile)) {
            return false;
        }
        Profile that = (Profile) other;
        return createdAt == that.createdAt
                && updatedAt == that.updatedAt
                && id.equals(that.id)
                && name.equals(that.name)
                && description.equals(that.description)
                && config.equals(that.config);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name, description, config, createdAt, updatedAt);
    }

    @Override
    public String toString() {
        return "Profile{id=" + id + ", name=" + name + "}";
    }
}

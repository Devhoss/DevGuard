package com.devhoss.devguard.sessions;

import com.devhoss.devguard.environment.EnvironmentConfig;

import java.util.Objects;
import java.util.UUID;

/**
 * One timed session: a profile applied temporarily, with the pre-session device state
 * persisted before any system-setting write so restoration survives process death,
 * crashes, and reboots.
 *
 * <p>{@code requested} is the profile config as sampled at start. {@code recovery} is
 * the captured pre-session device state (recovery-kind config with explicit unknowns);
 * it is cleared only at verified completion. {@code applied} is the verified
 * post-apply state for changed settings, null until the apply reconciles.</p>
 */
public final class Session {

    public final String id;
    public final String profileId;
    public final String profileName;
    public final EnvironmentConfig requested;
    public final EnvironmentConfig recovery;
    public final EnvironmentConfig applied;
    public final long startedAtWallMs;
    public final long endsAtWallMs;
    public final long durationMs;
    public final long startedElapsedMs;
    public final long bootCount;
    public final int alarmGeneration;
    public final int scheduledGeneration;
    public final SchedulingMode schedulingMode;
    public final SessionStatus status;
    public final String resultJson;
    public final String lastError;
    public final long createdAt;
    public final long updatedAt;

    public Session(
            String id,
            String profileId,
            String profileName,
            EnvironmentConfig requested,
            EnvironmentConfig recovery,
            EnvironmentConfig applied,
            long startedAtWallMs,
            long endsAtWallMs,
            long durationMs,
            long startedElapsedMs,
            long bootCount,
            int alarmGeneration,
            int scheduledGeneration,
            SchedulingMode schedulingMode,
            SessionStatus status,
            String resultJson,
            String lastError,
            long createdAt,
            long updatedAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.profileId = profileId;
        this.profileName = Objects.requireNonNull(profileName, "profileName");
        this.requested = Objects.requireNonNull(requested, "requested");
        this.recovery = recovery;
        this.applied = applied;
        this.startedAtWallMs = startedAtWallMs;
        this.endsAtWallMs = endsAtWallMs;
        this.durationMs = durationMs;
        this.startedElapsedMs = startedElapsedMs;
        this.bootCount = bootCount;
        this.alarmGeneration = alarmGeneration;
        this.scheduledGeneration = scheduledGeneration;
        this.schedulingMode = Objects.requireNonNull(schedulingMode, "schedulingMode");
        this.status = Objects.requireNonNull(status, "status");
        this.resultJson = resultJson;
        this.lastError = lastError;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /** A fresh session in {@code PREPARING}, before any system-setting write. */
    public static Session prepareNew(
            String profileId,
            String profileName,
            EnvironmentConfig requested,
            EnvironmentConfig recovery,
            long startedAtWallMs,
            long endsAtWallMs,
            long durationMs,
            long startedElapsedMs,
            long bootCount,
            SchedulingMode schedulingMode) {
        long now = System.currentTimeMillis();
        return new Session(
                UUID.randomUUID().toString(),
                profileId,
                profileName,
                requested,
                recovery,
                null,
                startedAtWallMs,
                endsAtWallMs,
                durationMs,
                startedElapsedMs,
                bootCount,
                0,
                -1,
                schedulingMode,
                SessionStatus.PREPARING,
                null,
                null,
                now,
                now);
    }

    public Session withStatus(SessionStatus newStatus, long nowMs) {
        return new Session(
                id, profileId, profileName, requested, recovery, applied,
                startedAtWallMs, endsAtWallMs, durationMs, startedElapsedMs, bootCount,
                alarmGeneration, scheduledGeneration, schedulingMode,
                newStatus, resultJson, lastError, createdAt, nowMs);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Session)) {
            return false;
        }
        Session that = (Session) other;
        return startedAtWallMs == that.startedAtWallMs
                && endsAtWallMs == that.endsAtWallMs
                && durationMs == that.durationMs
                && startedElapsedMs == that.startedElapsedMs
                && bootCount == that.bootCount
                && alarmGeneration == that.alarmGeneration
                && scheduledGeneration == that.scheduledGeneration
                && createdAt == that.createdAt
                && updatedAt == that.updatedAt
                && id.equals(that.id)
                && Objects.equals(profileId, that.profileId)
                && profileName.equals(that.profileName)
                && requested.equals(that.requested)
                && Objects.equals(recovery, that.recovery)
                && Objects.equals(applied, that.applied)
                && schedulingMode == that.schedulingMode
                && status == that.status
                && Objects.equals(resultJson, that.resultJson)
                && Objects.equals(lastError, that.lastError);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                id, profileId, profileName, requested, recovery, applied,
                startedAtWallMs, endsAtWallMs, durationMs, startedElapsedMs, bootCount,
                alarmGeneration, scheduledGeneration, schedulingMode, status,
                resultJson, lastError, createdAt, updatedAt);
    }

    @Override
    public String toString() {
        return "Session{id=" + id + ", profile=" + profileName + ", status=" + status + "}";
    }
}

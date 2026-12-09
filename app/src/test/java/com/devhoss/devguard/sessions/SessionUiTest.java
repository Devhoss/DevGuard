package com.devhoss.devguard.sessions;

import static org.junit.Assert.assertEquals;

import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.Test;

/** Pure-logic coverage for SessionUi helpers (no Android runtime needed). */
public class SessionUiTest {

    private static Session session(long startWall, long endsWall, long startedElapsed,
                                   long bootCount) {
        EnvironmentConfig requested = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        EnvironmentConfig recovery = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f))
                .build();
        return new Session(
                "session-1", "p1", "Temp", requested, recovery, null,
                startWall, endsWall, endsWall - startWall,
                startedElapsed, bootCount, 0, 0, SchedulingMode.EXACT,
                SessionStatus.ACTIVE, null, null, startWall, startWall);
    }

    @Test
    public void presetDurationIgnoresCustomText() {
        assertEquals(15L * 60_000L, SessionUi.parseDurationMs(false, 15L, "garbage"));
        assertEquals(120L * 60_000L, SessionUi.parseDurationMs(false, 120L, null));
    }

    @Test
    public void customDurationParsesWholeMinutesInRange() {
        assertEquals(60_000L, SessionUi.parseDurationMs(true, 15L, "1"));
        assertEquals(45L * 60_000L, SessionUi.parseDurationMs(true, 15L, " 45 "));
        assertEquals(720L * 60_000L, SessionUi.parseDurationMs(true, 15L, "720"));
    }

    @Test
    public void customDurationRejectsInvalidInput() {
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, ""));
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, "   "));
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, null));
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, "0"));
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, "-5"));
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, "721"));
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, "1440"));
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, "1.5"));
        assertEquals(-1L, SessionUi.parseDurationMs(true, 15L, "abc"));
    }

    @Test
    public void formatRemainingRendersCountdown() {
        assertEquals("0:00", SessionUi.formatRemaining(0L));
        assertEquals("0:00", SessionUi.formatRemaining(-5_000L));
        assertEquals("0:59", SessionUi.formatRemaining(59_000L));
        assertEquals("24:13", SessionUi.formatRemaining((24L * 60 + 13) * 1000L));
        assertEquals("1:05:09", SessionUi.formatRemaining((3600L + 5 * 60 + 9) * 1000L));
    }

    @Test
    public void displayStateNeverReportsCompletionWhileNonTerminal() {
        assertEquals(SessionUi.DisplayState.RUNNING,
                SessionUi.displayState(SessionStatus.ACTIVE, 60_000L));
        assertEquals(SessionUi.DisplayState.RUNNING,
                SessionUi.displayState(SessionStatus.ACTIVE_PARTIAL, 1L));
        assertEquals(SessionUi.DisplayState.EXPIRED_PENDING,
                SessionUi.displayState(SessionStatus.ACTIVE, 0L));
        assertEquals(SessionUi.DisplayState.EXPIRED_PENDING,
                SessionUi.displayState(SessionStatus.ACTIVE, -1L));
        assertEquals(SessionUi.DisplayState.EXPIRED_PENDING,
                SessionUi.displayState(SessionStatus.ACTIVE_PARTIAL, -90_000L));
        assertEquals(SessionUi.DisplayState.RESTORING,
                SessionUi.displayState(SessionStatus.RESTORING, -90_000L));
        assertEquals(SessionUi.DisplayState.COMPLETED,
                SessionUi.displayState(SessionStatus.COMPLETED, -90_000L));
        assertEquals(SessionUi.DisplayState.ATTENTION,
                SessionUi.displayState(SessionStatus.COMPLETED_WITH_CONFLICTS, -90_000L));
        assertEquals(SessionUi.DisplayState.ATTENTION,
                SessionUi.displayState(SessionStatus.RESTORE_FAILED, -90_000L));
        assertEquals(SessionUi.DisplayState.ATTENTION,
                SessionUi.displayState(SessionStatus.FAILED_INTERRUPTED, -90_000L));
    }

    @Test
    public void modeDisplayNeverUpgradesExplicitInexact() {
        assertEquals(SessionUi.ModeDisplay.INEXACT,
                SessionUi.modeDisplay(SchedulingMode.INEXACT, true));
        assertEquals(SessionUi.ModeDisplay.INEXACT,
                SessionUi.modeDisplay(SchedulingMode.INEXACT, false));
    }

    @Test
    public void modeDisplayShowsRevokedWhenExactAccessLost() {
        assertEquals(SessionUi.ModeDisplay.EXACT,
                SessionUi.modeDisplay(SchedulingMode.EXACT, true));
        assertEquals(SessionUi.ModeDisplay.EXACT_UNAVAILABLE,
                SessionUi.modeDisplay(SchedulingMode.EXACT, false));
        assertEquals(SessionUi.ModeDisplay.FALLBACK,
                SessionUi.modeDisplay(SchedulingMode.EXACT_FALLBACK, true));
        assertEquals(SessionUi.ModeDisplay.FALLBACK,
                SessionUi.modeDisplay(SchedulingMode.EXACT_FALLBACK, false));
    }
}

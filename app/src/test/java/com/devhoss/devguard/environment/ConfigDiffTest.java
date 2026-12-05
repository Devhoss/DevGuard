package com.devhoss.devguard.environment;

import static org.junit.Assert.assertEquals;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public class ConfigDiffTest {

    private static Map<SettingId, SettingValue> current(
            boolean dev, boolean usb, boolean wireless) {
        Map<SettingId, SettingValue> current = new EnumMap<>(SettingId.class);
        current.put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(dev));
        current.put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(usb));
        current.put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(wireless));
        return current;
    }

    private static ConfigDiff.Entry entryFor(List<ConfigDiff.Entry> entries, SettingId id) {
        for (ConfigDiff.Entry entry : entries) {
            if (entry.id == id) {
                return entry;
            }
        }
        throw new AssertionError("No entry for " + id);
    }

    @Test
    public void diffClassifiesEachSetting() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        Map<SettingId, SettingValue> current = current(true, true, false);
        current.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));

        List<ConfigDiff.Entry> entries = ConfigDiff.diff(config, current);

        assertEquals(6, entries.size());
        assertEquals(ConfigDiff.EntryState.ALREADY_MATCHES,
                entryFor(entries, SettingId.DEVELOPER_OPTIONS).state);
        assertEquals(ConfigDiff.EntryState.WILL_CHANGE,
                entryFor(entries, SettingId.USB_DEBUGGING).state);
        assertEquals(ConfigDiff.EntryState.NOT_REQUESTED,
                entryFor(entries, SettingId.WIRELESS_DEBUGGING).state);
        assertEquals(ConfigDiff.EntryState.WILL_CHANGE,
                entryFor(entries, SettingId.WINDOW_ANIMATION_SCALE).state);
    }

    @Test
    public void missingCurrentValueIsUnknownNotOff() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        List<ConfigDiff.Entry> entries =
                ConfigDiff.diff(config, new EnumMap<>(SettingId.class));
        assertEquals(ConfigDiff.EntryState.CURRENT_UNKNOWN,
                entryFor(entries, SettingId.USB_DEBUGGING).state);
    }

    @Test
    public void floatWithinToleranceAlreadyMatches() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        Map<SettingId, SettingValue> current = new EnumMap<>(SettingId.class);
        current.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5005f));
        assertEquals(ConfigDiff.EntryState.ALREADY_MATCHES,
                entryFor(ConfigDiff.diff(config, current),
                        SettingId.WINDOW_ANIMATION_SCALE).state);
    }

    @Test
    public void recoveryUnknownIsNotRequested() {
        EnvironmentConfig config = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .markUnknown(SettingId.ANIMATOR_DURATION_SCALE)
                .build();
        List<ConfigDiff.Entry> entries = ConfigDiff.diff(config, current(true, true, false));
        assertEquals(ConfigDiff.EntryState.NOT_REQUESTED,
                entryFor(entries, SettingId.ANIMATOR_DURATION_SCALE).state);
    }

    @Test
    public void matchStateAppliedWhenEverythingMatches() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        assertEquals(ConfigDiff.MatchState.APPLIED, ConfigDiff.matchState(
                config, current(true, true, false), 35,
                EnvironmentController.engineSupported()));
    }

    @Test
    public void matchStatePartialWhenSomeMatch() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        assertEquals(ConfigDiff.MatchState.PARTIALLY_APPLIED, ConfigDiff.matchState(
                config, current(true, false, false), 35,
                EnvironmentController.engineSupported()));
    }

    @Test
    public void matchStateCustomWhenNothingMatches() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        assertEquals(ConfigDiff.MatchState.CUSTOM, ConfigDiff.matchState(
                config, current(false, false, false), 35,
                EnvironmentController.engineSupported()));
    }

    @Test
    public void matchStateAppliedWhenAnimationMatchesDevice() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        Map<SettingId, SettingValue> current = current(true, true, false);
        current.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f));
        assertEquals(ConfigDiff.MatchState.APPLIED, ConfigDiff.matchState(
                config, current, 35,
                EnvironmentController.engineSupported()));
    }

    @Test
    public void matchStatePartialWhenSupportedMatchButAnimationDiffers() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        Map<SettingId, SettingValue> current = current(true, true, false);
        current.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        assertEquals(ConfigDiff.MatchState.PARTIALLY_APPLIED, ConfigDiff.matchState(
                config, current, 35,
                EnvironmentController.engineSupported()));
    }

    @Test
    public void matchStateCustomForEmptyConfig() {
        assertEquals(ConfigDiff.MatchState.CUSTOM, ConfigDiff.matchState(
                EnvironmentConfig.builder().build(), current(true, true, false), 35,
                EnvironmentController.engineSupported()));
    }
}

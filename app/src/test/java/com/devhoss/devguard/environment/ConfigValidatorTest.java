package com.devhoss.devguard.environment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.Test;

public class ConfigValidatorTest {

    private static boolean hasCode(ConfigValidator.Result result, ConfigValidator.Code code) {
        for (ConfigValidator.Problem problem : result.problems) {
            if (problem.code == code) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void cleanConfigHasNoProblems() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        ConfigValidator.Result result = ConfigValidator.validate(config, 35);
        assertTrue(result.isClean());
        assertFalse(result.hasErrors());
    }

    @Test
    public void debuggingOnWithDevOptionsOffIsAnError() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(false))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        ConfigValidator.Result result = ConfigValidator.validate(config, 35);
        assertTrue(result.hasErrors());
        assertTrue(hasCode(result, ConfigValidator.Code.CONTRADICTORY_DEBUGGING));
    }

    @Test
    public void debuggingOffWithDevOptionsOffIsFine() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(false))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .build();
        assertFalse(ConfigValidator.validate(config, 35).hasErrors());
    }

    @Test
    public void debuggingOnWithoutDevOptionsValueIsNotAConfigError() {
        // The controller resolves this against live device state; the config alone is
        // not contradictory. (Partial profiles leave Developer Options unchanged.)
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        assertFalse(ConfigValidator.validate(config, 35).hasErrors());
    }

    @Test
    public void wirelessOnPreApi30IsUnsupportedWarningNotError() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        ConfigValidator.Result result = ConfigValidator.validate(config, 29);
        assertFalse(result.hasErrors());
        assertTrue(hasCode(result, ConfigValidator.Code.UNSUPPORTED_PLATFORM));
        assertFalse(hasCode(
                ConfigValidator.validate(config, 30), ConfigValidator.Code.UNSUPPORTED_PLATFORM));
    }

    @Test
    public void animationValuesWarnIntegrationDeferred() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        ConfigValidator.Result result = ConfigValidator.validate(config, 35);
        assertFalse(result.hasErrors());
        assertTrue(hasCode(result, ConfigValidator.Code.ANIMATION_INTEGRATION_DEFERRED));
    }

    @Test
    public void recoveryUnknownsWarnTheyWillBeLeftUnchanged() {
        EnvironmentConfig config = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .markUnknown(SettingId.ANIMATOR_DURATION_SCALE)
                .build();
        ConfigValidator.Result result = ConfigValidator.validate(config, 35);
        assertTrue(hasCode(result, ConfigValidator.Code.RECOVERY_UNKNOWN_LEFT_UNCHANGED));
    }
}

package com.devhoss.devguard.environment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.Test;

public class EnvironmentConfigTest {

    private static EnvironmentConfig fullProfile() {
        return EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(2.0f))
                .build();
    }

    @Test
    public void profileRoundTripsThroughJson() {
        EnvironmentConfig config = fullProfile();
        EnvironmentConfig parsed = EnvironmentConfig.fromJson(config.toJson().toString());
        assertEquals(config, parsed);
        assertEquals(EnvironmentConfig.CURRENT_SCHEMA_VERSION, parsed.schemaVersion());
        assertFalse(parsed.isRecovery());
        assertTrue(parsed.unknownSettings().isEmpty());
    }

    @Test
    public void absentProfileValueMeansLeaveUnchanged() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        assertTrue(config.isRequested(SettingId.USB_DEBUGGING));
        assertFalse(config.isRequested(SettingId.DEVELOPER_OPTIONS));
        assertNull(config.value(SettingId.DEVELOPER_OPTIONS));
        EnvironmentConfig parsed = EnvironmentConfig.fromJson(config.toJson().toString());
        assertEquals(config, parsed);
        assertEquals(1, parsed.requestedIds().size());
    }

    @Test
    public void emptyProfileRoundTrips() {
        EnvironmentConfig config = EnvironmentConfig.builder().build();
        assertEquals(config, EnvironmentConfig.fromJson(config.toJson().toString()));
    }

    @Test
    public void recoveryRoundTripsWithExplicitUnknowns() {
        EnvironmentConfig config = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(false))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .markUnknown(SettingId.WIRELESS_DEBUGGING)
                .markUnknown(SettingId.WINDOW_ANIMATION_SCALE)
                .markUnknown(SettingId.TRANSITION_ANIMATION_SCALE)
                .markUnknown(SettingId.ANIMATOR_DURATION_SCALE)
                .build();
        EnvironmentConfig parsed = EnvironmentConfig.fromJson(config.toJson().toString());
        assertEquals(config, parsed);
        assertTrue(parsed.isRecovery());
        assertTrue(parsed.isUnknown(SettingId.WIRELESS_DEBUGGING));
        assertFalse(parsed.isUnknown(SettingId.USB_DEBUGGING));
    }

    @Test
    public void recoveryMustClassifyEverySetting() {
        EnvironmentConfig.Builder builder = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true));
        assertThrows(IllegalStateException.class, builder::build);
    }

    @Test
    public void profileCannotMarkUnknown() {
        assertThrows(IllegalStateException.class,
                () -> EnvironmentConfig.builder().markUnknown(SettingId.USB_DEBUGGING));
    }

    @Test
    public void knownAndUnknownCannotOverlapInBuilder() {
        EnvironmentConfig.Builder builder = EnvironmentConfig.recoveryBuilder()
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true));
        assertThrows(IllegalStateException.class,
                () -> builder.markUnknown(SettingId.USB_DEBUGGING));
    }

    @Test
    public void builderRejectsWrongValueKind() {
        assertThrows(IllegalArgumentException.class,
                () -> EnvironmentConfig.builder()
                        .put(SettingId.USB_DEBUGGING, SettingValue.ofFloat(1.0f)));
        assertThrows(IllegalArgumentException.class,
                () -> EnvironmentConfig.builder()
                        .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofBoolean(true)));
    }

    @Test
    public void unknownSettingIdInJsonIsRejected() {
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\","
                + "\"values\":{\"adb_enabled\":true},\"unknown\":[]}");
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\","
                + "\"values\":{\"SOME_OTHER_SETTING\":true},\"unknown\":[]}");
    }

    @Test
    public void unknownTopLevelKeyIsRejected() {
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\",\"values\":{},"
                + "\"unknown\":[],\"androidKey\":\"adb_enabled\"}");
    }

    @Test
    public void wrongJsonTypesAreRejected() {
        // String where a boolean belongs.
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\","
                + "\"values\":{\"USB_DEBUGGING\":\"true\"},\"unknown\":[]}");
        // Boolean where a number belongs.
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\","
                + "\"values\":{\"WINDOW_ANIMATION_SCALE\":true},\"unknown\":[]}");
        // Number where a boolean belongs.
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\","
                + "\"values\":{\"USB_DEBUGGING\":1},\"unknown\":[]}");
    }

    @Test
    public void outOfRangeScaleInJsonIsRejected() {
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\","
                + "\"values\":{\"WINDOW_ANIMATION_SCALE\":-1},\"unknown\":[]}");
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\","
                + "\"values\":{\"WINDOW_ANIMATION_SCALE\":99},\"unknown\":[]}");
    }

    @Test
    public void unsupportedSchemaVersionsAreRejected() {
        assertRejected("{\"schemaVersion\":2,\"kind\":\"profile\",\"values\":{},\"unknown\":[]}");
        assertRejected("{\"schemaVersion\":0,\"kind\":\"profile\",\"values\":{},\"unknown\":[]}");
        assertRejected("{\"kind\":\"profile\",\"values\":{},\"unknown\":[]}");
    }

    @Test
    public void malformedJsonIsRejected() {
        assertRejected("not json");
        assertRejected("");
        assertRejected(null);
        assertNull(EnvironmentConfig.tryFromJson("not json"));
    }

    @Test
    public void profileWithUnknownEntriesIsRejected() {
        assertRejected("{\"schemaVersion\":1,\"kind\":\"profile\","
                + "\"values\":{},\"unknown\":[\"USB_DEBUGGING\"]}");
    }

    @Test
    public void overlappingKnownAndUnknownInJsonIsRejected() {
        assertRejected("{\"schemaVersion\":1,\"kind\":\"recovery\","
                + "\"values\":{\"USB_DEBUGGING\":true},"
                + "\"unknown\":[\"USB_DEBUGGING\"]}");
    }

    @Test
    public void duplicateUnknownEntriesInJsonAreRejected() {
        assertRejected("{\"schemaVersion\":1,\"kind\":\"recovery\","
                + "\"values\":{\"DEVELOPER_OPTIONS\":true,\"USB_DEBUGGING\":true,"
                + "\"WIRELESS_DEBUGGING\":true,\"WINDOW_ANIMATION_SCALE\":1,"
                + "\"TRANSITION_ANIMATION_SCALE\":1},"
                + "\"unknown\":[\"ANIMATOR_DURATION_SCALE\",\"ANIMATOR_DURATION_SCALE\"]}");
    }

    @Test
    public void incompleteRecoveryJsonIsRejected() {
        assertRejected("{\"schemaVersion\":1,\"kind\":\"recovery\","
                + "\"values\":{\"USB_DEBUGGING\":true},\"unknown\":[]}");
    }

    @Test
    public void missingKindIsRejectedForProfileJson() {
        assertRejected("{\"schemaVersion\":1,\"values\":{},\"unknown\":[]}");
    }

    @Test
    public void missingKindIsRejectedForRecoveryJson() {
        // Even a payload whose values/unknown classification is complete must not be
        // guessed into either kind: the declaration itself is required.
        assertRejected("{\"schemaVersion\":1,"
                + "\"values\":{\"DEVELOPER_OPTIONS\":true,\"USB_DEBUGGING\":true,"
                + "\"WIRELESS_DEBUGGING\":true,\"WINDOW_ANIMATION_SCALE\":1,"
                + "\"TRANSITION_ANIMATION_SCALE\":1},"
                + "\"unknown\":[\"ANIMATOR_DURATION_SCALE\"]}");
    }

    @Test
    public void integerScaleInJsonIsAcceptedAsFloat() {
        EnvironmentConfig config = EnvironmentConfig.fromJson(
                "{\"schemaVersion\":1,\"kind\":\"profile\","
                        + "\"values\":{\"WINDOW_ANIMATION_SCALE\":1},\"unknown\":[]}");
        assertEquals(SettingValue.ofFloat(1.0f),
                config.value(SettingId.WINDOW_ANIMATION_SCALE));
    }

    private static void assertRejected(String raw) {
        assertThrows(IllegalArgumentException.class, () -> EnvironmentConfig.fromJson(raw));
        assertNull(EnvironmentConfig.tryFromJson(raw));
    }
}

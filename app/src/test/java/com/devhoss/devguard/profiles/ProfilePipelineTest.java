package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.devhoss.devguard.DevSettings;
import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.environment.EnvironmentController;
import com.devhoss.devguard.environment.OperationResult;
import com.devhoss.devguard.environment.SettingGateway;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Cross-layer pipeline: seeded templates loaded back from SQLite storage, then applied
 * through the environment engine against a fake device. This is the integration seam
 * the profile UI sits on (PR 4), exercised without Android Views.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ProfilePipelineTest {

    private static final class FakeGateway implements SettingGateway {
        final Map<SettingId, SettingValue> values = new EnumMap<>(SettingId.class);
        final List<SettingId> writes = new ArrayList<>();

        FakeGateway with(SettingId id, boolean value) {
            values.put(id, SettingValue.ofBoolean(value));
            return this;
        }

        @Override
        public boolean hasPermission() {
            return true;
        }

        @Override
        public boolean isSupported(SettingId id) {
            return true;
        }

        @Override
        public boolean isWritable(SettingId id) {
            return EnvironmentController.isEngineSupported(id);
        }

        @Override
        public SettingValue read(SettingId id) {
            return values.get(id);
        }

        @Override
        public DevSettings.Result write(SettingId id, SettingValue value) {
            writes.add(id);
            values.put(id, value);
            return DevSettings.Result.OK;
        }
    }

    private Context context;
    private ProfileStore store;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
        store = new ProfileStore(context);
        store.seedStarterTemplatesIfEmpty();
    }

    @After
    public void tearDown() {
        store.close();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
    }

    private Profile templateByName(String name) {
        for (Profile profile : store.listProfiles()) {
            if (profile.name.equals(name)) {
                return profile;
            }
        }
        throw new AssertionError("Template missing: " + name);
    }

    @Test
    public void storedUsbTemplateAppliesAsVerifiedNoOpWhenDeviceMatches() {
        Profile profile = templateByName(ProfileTemplates.USB_DEVELOPMENT_NAME);
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, true)
                .with(SettingId.WIRELESS_DEBUGGING, false);

        OperationResult result = EnvironmentController.apply(gateway, profile.config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertTrue(gateway.writes.isEmpty());
    }

    @Test
    public void storedWirelessTemplateWritesInDependencyOrder() {
        Profile profile = templateByName(ProfileTemplates.WIRELESS_DEVELOPMENT_NAME);
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, false)
                .with(SettingId.USB_DEBUGGING, false)
                .with(SettingId.WIRELESS_DEBUGGING, false);

        OperationResult result = EnvironmentController.apply(gateway, profile.config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(
                List.of(SettingId.DEVELOPER_OPTIONS, SettingId.WIRELESS_DEBUGGING),
                gateway.writes);
        assertTrue(gateway.values.get(SettingId.WIRELESS_DEBUGGING).asBoolean());
    }

    @Test
    public void storedAnimationTemplateAppliesWithVerifiedReadBack() {
        Profile profile = templateByName(ProfileTemplates.ANIMATION_TESTING_NAME);
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, true)
                .with(SettingId.WIRELESS_DEBUGGING, false);
        gateway.values.put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        gateway.values.put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(1.0f));
        gateway.values.put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(1.0f));

        OperationResult result = EnvironmentController.apply(gateway, profile.config, 35);

        assertEquals(OperationResult.Status.SUCCESS, result.status);
        assertEquals(
                List.of(
                        SettingId.WINDOW_ANIMATION_SCALE,
                        SettingId.TRANSITION_ANIMATION_SCALE,
                        SettingId.ANIMATOR_DURATION_SCALE),
                gateway.writes);
        assertEquals(0.5f,
                gateway.values.get(SettingId.WINDOW_ANIMATION_SCALE).asFloat(), 0.0f);
        assertEquals(0.5f,
                gateway.values.get(SettingId.TRANSITION_ANIMATION_SCALE).asFloat(), 0.0f);
        assertEquals(0.5f,
                gateway.values.get(SettingId.ANIMATOR_DURATION_SCALE).asFloat(), 0.0f);
    }

    @Test
    public void contradictoryStoredProfileAppliesNothing() {
        EnvironmentConfig contradictory = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(false))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        Profile stored = store.createProfile(
                Profile.createNew("Contradictory", "", contradictory));
        FakeGateway gateway = new FakeGateway()
                .with(SettingId.DEVELOPER_OPTIONS, true)
                .with(SettingId.USB_DEBUGGING, false);

        OperationResult result = EnvironmentController.apply(
                gateway, store.getProfile(stored.id).config, 35);

        assertEquals(OperationResult.Status.FAILURE, result.status);
        assertEquals(OperationResult.SettingStatus.SKIPPED_INVALID,
                result.forId(SettingId.USB_DEBUGGING).status);
        assertTrue(gateway.writes.isEmpty());
    }
}

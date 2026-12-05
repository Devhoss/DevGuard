package com.devhoss.devguard.profiles;

import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import java.util.ArrayList;
import java.util.List;

/**
 * The starter profiles seeded on a fresh install (when the user has no profiles).
 *
 * <p>These are editable starting points, not enforced states. Animation Testing saves the
 * 0.5x scales the animation milestone will apply; until then the engine honestly reports
 * them as deferred. Wireless Development matters only from Android 11 (API 30); on older
 * releases the engine reports that one setting as unsupported.</p>
 */
public final class ProfileTemplates {

    public static final String USB_DEVELOPMENT_NAME = "USB Development";
    public static final String WIRELESS_DEVELOPMENT_NAME = "Wireless Development";
    public static final String ANIMATION_TESTING_NAME = "Animation Testing";

    private ProfileTemplates() {
    }

    public static List<Profile> starterTemplates(long nowMillis) {
        List<Profile> templates = new ArrayList<>();
        templates.add(usbDevelopment(nowMillis));
        templates.add(wirelessDevelopment(nowMillis));
        templates.add(animationTesting(nowMillis));
        return templates;
    }

    public static Profile usbDevelopment(long nowMillis) {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(false))
                .build();
        return new Profile(
                ProfileStore.newProfileId(),
                USB_DEVELOPMENT_NAME,
                "Developer Options and USB debugging on, wireless debugging off.",
                config,
                nowMillis,
                nowMillis);
    }

    public static Profile wirelessDevelopment(long nowMillis) {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(false))
                .put(SettingId.WIRELESS_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        return new Profile(
                ProfileStore.newProfileId(),
                WIRELESS_DEVELOPMENT_NAME,
                "Developer Options and wireless debugging on, USB debugging off.",
                config,
                nowMillis,
                nowMillis);
    }

    public static Profile animationTesting(long nowMillis) {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.WINDOW_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .put(SettingId.TRANSITION_ANIMATION_SCALE, SettingValue.ofFloat(0.5f))
                .put(SettingId.ANIMATOR_DURATION_SCALE, SettingValue.ofFloat(0.5f))
                .build();
        return new Profile(
                ProfileStore.newProfileId(),
                ANIMATION_TESTING_NAME,
                "All three animation scales at 0.5x; debugging settings unchanged.",
                config,
                nowMillis,
                nowMillis);
    }
}

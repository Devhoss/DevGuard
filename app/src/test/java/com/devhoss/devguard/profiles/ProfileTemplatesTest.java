package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.Test;

import java.util.List;

public class ProfileTemplatesTest {

    @Test
    public void usbDevelopmentTemplateValues() {
        Profile profile = ProfileTemplates.usbDevelopment(1000L);
        assertEquals(ProfileTemplates.USB_DEVELOPMENT_NAME, profile.name);
        assertEquals(1000L, profile.createdAt);
        assertTrue(profile.config.value(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertTrue(profile.config.value(SettingId.USB_DEBUGGING).asBoolean());
        assertFalse(profile.config.value(SettingId.WIRELESS_DEBUGGING).asBoolean());
        assertFalse(profile.config.isRequested(SettingId.WINDOW_ANIMATION_SCALE));
    }

    @Test
    public void wirelessDevelopmentTemplateValues() {
        Profile profile = ProfileTemplates.wirelessDevelopment(1000L);
        assertEquals(ProfileTemplates.WIRELESS_DEVELOPMENT_NAME, profile.name);
        assertTrue(profile.config.value(SettingId.DEVELOPER_OPTIONS).asBoolean());
        assertFalse(profile.config.value(SettingId.USB_DEBUGGING).asBoolean());
        assertTrue(profile.config.value(SettingId.WIRELESS_DEBUGGING).asBoolean());
    }

    @Test
    public void animationTestingTemplateValues() {
        Profile profile = ProfileTemplates.animationTesting(1000L);
        assertEquals(ProfileTemplates.ANIMATION_TESTING_NAME, profile.name);
        assertEquals(SettingValue.ofFloat(0.5f),
                profile.config.value(SettingId.WINDOW_ANIMATION_SCALE));
        assertEquals(SettingValue.ofFloat(0.5f),
                profile.config.value(SettingId.TRANSITION_ANIMATION_SCALE));
        assertEquals(SettingValue.ofFloat(0.5f),
                profile.config.value(SettingId.ANIMATOR_DURATION_SCALE));
        assertFalse(profile.config.isRequested(SettingId.DEVELOPER_OPTIONS));
        assertFalse(profile.config.isRequested(SettingId.USB_DEBUGGING));
        assertFalse(profile.config.isRequested(SettingId.WIRELESS_DEBUGGING));
    }

    @Test
    public void starterTemplatesAreExactlyThree() {
        List<Profile> templates = ProfileTemplates.starterTemplates(7L);
        assertEquals(3, templates.size());
        assertEquals(ProfileTemplates.USB_DEVELOPMENT_NAME, templates.get(0).name);
        assertEquals(ProfileTemplates.WIRELESS_DEVELOPMENT_NAME, templates.get(1).name);
        assertEquals(ProfileTemplates.ANIMATION_TESTING_NAME, templates.get(2).name);
    }

    @Test
    public void nameNormalizationTrimsAndValidates() {
        assertEquals("My Profile", ProfileStore.normalizeName("  My Profile  "));
        assertThrows(IllegalArgumentException.class,
                () -> ProfileStore.normalizeName("   "));
        assertThrows(IllegalArgumentException.class,
                () -> ProfileStore.normalizeName(null));
        String tooLong = "x".repeat(ProfileStore.MAX_NAME_LENGTH + 1);
        assertThrows(IllegalArgumentException.class,
                () -> ProfileStore.normalizeName(tooLong));
    }

    @Test
    public void descriptionNormalizationAllowsEmpty() {
        assertEquals("", ProfileStore.normalizeDescription(null));
        assertEquals("", ProfileStore.normalizeDescription("  "));
        assertEquals("notes", ProfileStore.normalizeDescription(" notes "));
    }

    @Test
    public void profileWithEditsPreservesIdentityAndCreation() {
        EnvironmentConfig config = EnvironmentConfig.builder()
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
        Profile original = new Profile("id-1", "Old", "desc", config, 1000L, 1000L);
        Profile edited = original.withEdits("New", "other", config);
        assertEquals("id-1", edited.id);
        assertEquals(1000L, edited.createdAt);
        assertEquals("New", edited.name);
    }
}

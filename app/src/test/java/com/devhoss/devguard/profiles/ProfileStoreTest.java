package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import com.devhoss.devguard.environment.EnvironmentConfig;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;

/**
 * Exercises the real SQLite-backed store on the JVM via Robolectric shadows:
 * creation, reopen persistence (the v1 schema path), CRUD, case-insensitive
 * uniqueness, the profile limit, malformed-row handling, seed-once initialization,
 * explicit template restore, and the schema 1 to 2 migration.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ProfileStoreTest {

    private Context context;
    private ProfileStore store;

    private static EnvironmentConfig sampleConfig() {
        return EnvironmentConfig.builder()
                .put(SettingId.DEVELOPER_OPTIONS, SettingValue.ofBoolean(true))
                .put(SettingId.USB_DEBUGGING, SettingValue.ofBoolean(true))
                .build();
    }

    private static Profile sampleProfile(String name) {
        return Profile.createNew(name, "a description", sampleConfig());
    }

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
        store = new ProfileStore(context);
    }

    @After
    public void tearDown() {
        store.close();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
    }

    @Test
    public void createAndReadRoundTrip() {
        Profile created = store.createProfile(sampleProfile("Dev"));
        Profile read = store.getProfile(created.id);
        assertEquals(created, read);
        assertEquals(1, store.countProfiles());
    }

    @Test
    public void reopeningStorePreservesProfiles() {
        Profile created = store.createProfile(sampleProfile("Dev"));
        store.close();
        store = new ProfileStore(context);
        assertEquals(created, store.getProfile(created.id));
    }

    @Test
    public void listIsOrderedByNameCaseInsensitively() {
        store.createProfile(sampleProfile("beta"));
        store.createProfile(sampleProfile("Alpha"));
        store.createProfile(sampleProfile("gamma"));
        List<Profile> profiles = store.listProfiles();
        assertEquals("Alpha", profiles.get(0).name);
        assertEquals("beta", profiles.get(1).name);
        assertEquals("gamma", profiles.get(2).name);
    }

    @Test
    public void duplicateNameDifferentCaseIsRejected() {
        store.createProfile(sampleProfile("Dev Profile"));
        assertThrows(ProfileNameConflictException.class,
                () -> store.createProfile(sampleProfile("dev profile")));
        assertEquals(1, store.countProfiles());
    }

    @Test
    public void updatePreservesIdAndCreatedAt() {
        Profile created = new Profile(
                ProfileStore.newProfileId(), "Dev", "", sampleConfig(), 1000L, 1000L);
        store.createProfile(created);
        Profile updated = store.updateProfile(created.withEdits(
                "Dev Renamed", "new desc", sampleConfig()));
        assertEquals(created.id, updated.id);
        assertEquals(1000L, updated.createdAt);
        assertTrue(updated.updatedAt > 1000L);
        assertEquals("Dev Renamed", store.getProfile(created.id).name);
    }

    @Test
    public void updateAllowsOwnNameInDifferentCaseButNotAnotherProfiles() {
        Profile first = store.createProfile(sampleProfile("First"));
        Profile second = store.createProfile(sampleProfile("Second"));
        Profile renamed = store.updateProfile(
                second.withEdits("SECOND", "", sampleConfig()));
        assertNotNull(renamed);
        assertThrows(ProfileNameConflictException.class,
                () -> store.updateProfile(second.withEdits("first", "", sampleConfig())));
        assertEquals(first.id, store.getProfile(first.id).id);
    }

    @Test
    public void updateOfMissingProfileReturnsNull() {
        Profile ghost = sampleProfile("Ghost");
        assertNull(store.updateProfile(ghost));
    }

    @Test
    public void deleteRemovesProfileOnce() {
        Profile created = store.createProfile(sampleProfile("Dev"));
        assertTrue(store.deleteProfile(created.id));
        assertFalse(store.deleteProfile(created.id));
        assertNull(store.getProfile(created.id));
    }

    @Test
    public void duplicateCopiesConfigUnderNewIdAndName() {
        Profile source = store.createProfile(sampleProfile("Source"));
        Profile copy = store.duplicateProfile(source.id, "Source Copy");
        assertNotNull(copy);
        assertFalse(copy.id.equals(source.id));
        assertEquals("Source Copy", copy.name);
        assertEquals(source.config, copy.config);
        assertEquals(source.description, copy.description);
        assertEquals(2, store.countProfiles());
    }

    @Test
    public void duplicateOfMissingProfileReturnsNull() {
        assertNull(store.duplicateProfile("no-such-id", "Copy"));
    }

    @Test
    public void profileLimitIsEnforced() {
        for (int i = 0; i < ProfileStore.MAX_PROFILES; i++) {
            store.createProfile(sampleProfile(String.format("P%02d", i)));
        }
        assertThrows(ProfileLimitException.class,
                () -> store.createProfile(sampleProfile("One Too Many")));
        assertEquals(ProfileStore.MAX_PROFILES, store.countProfiles());
    }

    @Test
    public void nameExistsIsCaseInsensitiveAndExcludesSelf() {
        Profile created = store.createProfile(sampleProfile("Dev"));
        assertTrue(store.nameExists("dev", null));
        assertTrue(store.nameExists("DEV", null));
        assertFalse(store.nameExists("dev", created.id));
        assertFalse(store.nameExists("Other", null));
    }

    @Test
    public void malformedRowIsSkippedOnReadButStillCounted() {
        store.createProfile(sampleProfile("Good"));
        SQLiteDatabase db = context.openOrCreateDatabase(
                ProfileStore.DATABASE_NAME, Context.MODE_PRIVATE, null);
        ContentValues values = new ContentValues();
        values.put("id", "broken-id");
        values.put("name", "Broken");
        values.put("description", "");
        values.put("config_json", "not json at all");
        values.put("schema_version", 1);
        values.put("created_at", 1L);
        values.put("updated_at", 1L);
        db.insertOrThrow("profiles", null, values);
        db.close();

        List<Profile> profiles = store.listProfiles();
        assertEquals(1, profiles.size());
        assertEquals("Good", profiles.get(0).name);
        assertNull(store.getProfile("broken-id"));
        assertEquals(2, store.countProfiles());
    }

    @Test
    public void seedsTemplatesOnlyWhenNoProfilesExist() {
        store.seedStarterTemplatesIfEmpty();
        assertEquals(3, store.countProfiles());
        store.seedStarterTemplatesIfEmpty();
        assertEquals(3, store.countProfiles());
        List<Profile> profiles = store.listProfiles();
        assertEquals(ProfileTemplates.ANIMATION_TESTING_NAME, profiles.get(0).name);
        assertEquals(ProfileTemplates.USB_DEVELOPMENT_NAME, profiles.get(1).name);
        assertEquals(ProfileTemplates.WIRELESS_DEVELOPMENT_NAME, profiles.get(2).name);
    }

    @Test
    public void noSeedingWhenUserAlreadyHasAProfile() {
        store.createProfile(sampleProfile("Mine"));
        store.seedStarterTemplatesIfEmpty();
        assertEquals(1, store.countProfiles());
        // Deleting the user's own profile afterwards must not trigger seeding either:
        // initialization already happened behind the metadata flag.
        Profile mine = store.listProfiles().get(0);
        store.deleteProfile(mine.id);
        store.seedStarterTemplatesIfEmpty();
        assertEquals(0, store.countProfiles());
    }

    @Test
    public void seedingHappensOnlyOnceEvenAfterDeletingAllProfiles() {
        store.seedStarterTemplatesIfEmpty();
        assertEquals(3, store.countProfiles());
        for (Profile profile : store.listProfiles()) {
            store.deleteProfile(profile.id);
        }
        assertEquals(0, store.countProfiles());

        // Same store instance: no resurrection.
        store.seedStarterTemplatesIfEmpty();
        assertEquals(0, store.countProfiles());

        // Reopened store (app restart): still no resurrection.
        store.close();
        store = new ProfileStore(context);
        store.seedStarterTemplatesIfEmpty();
        assertEquals(0, store.countProfiles());
    }

    @Test
    public void restoreStarterTemplatesAfterDeletingAllRestoresThem() {
        store.seedStarterTemplatesIfEmpty();
        for (Profile profile : store.listProfiles()) {
            store.deleteProfile(profile.id);
        }

        int restored = store.restoreStarterTemplates();

        assertEquals(3, restored);
        assertEquals(3, store.countProfiles());
        // A second explicit restore is a no-op: every template name is taken again.
        assertEquals(0, store.restoreStarterTemplates());
        assertEquals(3, store.countProfiles());
    }

    @Test
    public void restoreStarterTemplatesOnlyInsertsMissingOnes() {
        store.seedStarterTemplatesIfEmpty();
        for (Profile profile : store.listProfiles()) {
            if (profile.name.equals(ProfileTemplates.USB_DEVELOPMENT_NAME)) {
                store.deleteProfile(profile.id);
            }
        }
        assertEquals(2, store.countProfiles());

        assertEquals(1, store.restoreStarterTemplates());

        assertEquals(3, store.countProfiles());
        boolean usbBack = store.listProfiles().stream()
                .anyMatch(p -> p.name.equals(ProfileTemplates.USB_DEVELOPMENT_NAME));
        assertTrue(usbBack);
    }

    @Test
    public void restoreStarterTemplatesWorksWithoutPriorSeeding() {
        store.createProfile(sampleProfile("Mine"));
        assertEquals(3, store.restoreStarterTemplates());
        assertEquals(4, store.countProfiles());
        // Restoring also marks initialization done: deleting everything afterwards
        // still cannot auto-seed.
        for (Profile profile : store.listProfiles()) {
            store.deleteProfile(profile.id);
        }
        store.seedStarterTemplatesIfEmpty();
        assertEquals(0, store.countProfiles());
    }

    @Test
    public void restoreStarterTemplatesFailsAtomicallyWhenItWouldExceedLimit() {
        for (int i = 0; i < ProfileStore.MAX_PROFILES - 1; i++) {
            store.createProfile(sampleProfile(String.format("Custom %02d", i)));
        }
        assertEquals(19, store.countProfiles());

        // 19 existing profiles + 3 missing templates would exceed the limit: the
        // restore must fail atomically and leave the database unchanged.
        assertThrows(ProfileLimitException.class, () -> store.restoreStarterTemplates());
        assertEquals(19, store.countProfiles());
        assertTrue(store.listProfiles().stream()
                .noneMatch(p -> p.name.equals(ProfileTemplates.USB_DEVELOPMENT_NAME)
                        || p.name.equals(ProfileTemplates.WIRELESS_DEVELOPMENT_NAME)
                        || p.name.equals(ProfileTemplates.ANIMATION_TESTING_NAME)));

        // Still atomic at 18 existing (18 + 3 > 20), then exactly fits at 17.
        store.deleteProfile(store.listProfiles().get(0).id);
        assertThrows(ProfileLimitException.class, () -> store.restoreStarterTemplates());
        assertEquals(18, store.countProfiles());
        store.deleteProfile(store.listProfiles().get(0).id);
        assertEquals(3, store.restoreStarterTemplates());
        assertEquals(ProfileStore.MAX_PROFILES, store.countProfiles());
    }

    @Test
    public void migrationFromSchema1PreservesProfilesAndMarksTemplatesSeeded() {
        String configJson = sampleConfig().toJson().toString();
        store.close();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);

        // Build a genuine schema-1 database file with one legacy profile in it.
        SQLiteDatabase db = context.openOrCreateDatabase(
                ProfileStore.DATABASE_NAME, Context.MODE_PRIVATE, null);
        db.execSQL("CREATE TABLE profiles (id TEXT PRIMARY KEY, name TEXT NOT NULL, "
                + "description TEXT NOT NULL DEFAULT '', config_json TEXT NOT NULL, "
                + "schema_version INTEGER NOT NULL, created_at INTEGER NOT NULL, "
                + "updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE UNIQUE INDEX profiles_name_lower "
                + "ON profiles(name COLLATE NOCASE)");
        ContentValues values = new ContentValues();
        values.put("id", "v1-id");
        values.put("name", "Legacy");
        values.put("description", "");
        values.put("config_json", configJson);
        values.put("schema_version", 1);
        values.put("created_at", 1L);
        values.put("updated_at", 1L);
        db.insertOrThrow("profiles", null, values);
        db.setVersion(1);
        db.close();

        store = new ProfileStore(context);
        Profile legacy = store.getProfile("v1-id");
        assertNotNull(legacy);
        assertEquals("Legacy", legacy.name);

        // The 1->2 migration backfills the seeded flag for existing installs, so
        // deleting the last profile afterwards must not resurrect templates on its
        // own; only the explicit restore brings them back.
        assertTrue(store.deleteProfile("v1-id"));
        store.seedStarterTemplatesIfEmpty();
        assertEquals(0, store.countProfiles());
        assertEquals(3, store.restoreStarterTemplates());
        assertEquals(3, store.countProfiles());
    }
}

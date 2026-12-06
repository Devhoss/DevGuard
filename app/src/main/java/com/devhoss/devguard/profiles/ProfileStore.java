package com.devhoss.devguard.profiles;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.devhoss.devguard.environment.EnvironmentConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Local SQLite storage for user profiles: the {@code devguard.db} database, schema
 * version 2. This store is independent of the legacy Safe Mode snapshot, which stays in
 * the {@code devguard_state} SharedPreferences file and is never touched here.
 *
 * <p>Rules enforced here, in a transaction with the write:</p>
 * <ul>
 *   <li>Profile names are unique case-insensitively (checked in the store and backed by
 *       a unique NOCASE index).</li>
 *   <li>At most {@link #MAX_PROFILES} profiles exist.</li>
 *   <li>Starter templates seed exactly once, behind a metadata flag. Deleting every
 *       profile stays deleted until the user explicitly restores the templates.</li>
 *   <li>Configs are stored only as strict, versioned {@link EnvironmentConfig} JSON;
 *       arbitrary Android setting keys can never be persisted.</li>
 * </ul>
 *
 * <p>A stored row whose config JSON no longer parses is skipped on read rather than
 * crashing every profile screen; the row still counts toward the limit and seeding
 * decisions, which use the raw row count.</p>
 *
 * <p>All operations are synchronized on the store instance. Callers own the lifecycle:
 * create one store, close it when done.</p>
 */
public final class ProfileStore implements AutoCloseable {

    /** Hard upper bound in this milestone. Centralized so it is easy to revisit. */
    public static final int MAX_PROFILES = 20;

    public static final int MAX_NAME_LENGTH = 80;
    public static final int MAX_DESCRIPTION_LENGTH = 200;

    static final String DATABASE_NAME = "devguard.db";
    static final int DATABASE_VERSION = 3;

    private static final String TABLE_PROFILES = "profiles";
    private static final String TABLE_METADATA = "metadata";
    private static final String KEY_STARTER_TEMPLATES_SEEDED = "starter_templates_seeded";
    private static final String SEEDED_YES = "1";

    private final ProfileDbHelper helper;

    public ProfileStore(Context context) {
        Objects.requireNonNull(context, "context");
        this.helper = new ProfileDbHelper(context.getApplicationContext());
    }

    static String newProfileId() {
        return UUID.randomUUID().toString();
    }

    public static String normalizeName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Profile name must not be empty");
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Profile name must not be empty");
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "Profile name must be at most " + MAX_NAME_LENGTH + " characters");
        }
        return trimmed;
    }

    public static String normalizeDescription(String description) {
        if (description == null) {
            return "";
        }
        String trimmed = description.trim();
        if (trimmed.length() > MAX_DESCRIPTION_LENGTH) {
            throw new IllegalArgumentException(
                    "Profile description must be at most "
                            + MAX_DESCRIPTION_LENGTH + " characters");
        }
        return trimmed;
    }

    /** All readable profiles, ordered by name (case-insensitive), then creation time. */
    public synchronized List<Profile> listProfiles() {
        SQLiteDatabase db = helper.getReadableDatabase();
        List<Profile> profiles = new ArrayList<>();
        Cursor cursor = db.query(
                TABLE_PROFILES,
                null,
                null,
                null,
                null,
                null,
                "name COLLATE NOCASE ASC, created_at ASC");
        try {
            while (cursor.moveToNext()) {
                Profile profile = readProfile(cursor);
                if (profile != null) {
                    profiles.add(profile);
                }
            }
        } finally {
            cursor.close();
        }
        return profiles;
    }

    /** @return the profile, or null when absent or its stored config is unreadable. */
    public synchronized Profile getProfile(String id) {
        if (id == null) {
            return null;
        }
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.query(
                TABLE_PROFILES, null, "id = ?", new String[]{id}, null, null, null);
        try {
            return cursor.moveToFirst() ? readProfile(cursor) : null;
        } finally {
            cursor.close();
        }
    }

    /** Raw row count, including any row whose config no longer parses. */
    public synchronized int countProfiles() {
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor cursor = db.query(
                TABLE_PROFILES, new String[]{"COUNT(*)"}, null, null, null, null, null);
        try {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        } finally {
            cursor.close();
        }
    }

    /** Case-insensitive name lookup. Pass the profile's own id to exclude itself. */
    public synchronized boolean nameExists(String name, String excludeId) {
        String normalized = normalizeName(name);
        return nameExistsInDb(helper.getReadableDatabase(), normalized, excludeId);
    }

    private static boolean nameExistsInDb(
            SQLiteDatabase db, String name, String excludeId) {
        String selection = "lower(name) = lower(?)";
        String[] args;
        if (excludeId != null) {
            selection += " AND id != ?";
            args = new String[]{name, excludeId};
        } else {
            args = new String[]{name};
        }
        Cursor cursor = db.query(
                TABLE_PROFILES, new String[]{"COUNT(*)"}, selection, args, null, null, null);
        try {
            return cursor.moveToFirst() && cursor.getInt(0) > 0;
        } finally {
            cursor.close();
        }
    }

    /**
     * Stores a new profile.
     *
     * @throws ProfileNameConflictException when the name is already taken (any case)
     * @throws ProfileLimitException        when the profile limit is already reached
     */
    public synchronized Profile createProfile(Profile profile) {
        Objects.requireNonNull(profile, "profile");
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            requireNameAvailable(db, profile.name, null);
            requireCapacity(db);
            insertProfile(db, profile);
            db.setTransactionSuccessful();
            return profile;
        } catch (SQLiteConstraintException e) {
            throw new ProfileNameConflictException(profile.name);
        } finally {
            db.endTransaction();
        }
    }

    /**
     * Replaces the stored profile with the same id, stamping a fresh updatedAt.
     *
     * @return the stored copy, or null when no profile has that id
     * @throws ProfileNameConflictException when another profile owns the new name
     */
    public synchronized Profile updateProfile(Profile profile) {
        Objects.requireNonNull(profile, "profile");
        Profile updated = profile.withEdits(
                profile.name, profile.description, profile.config);
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            if (getProfileIdOrNull(db, updated.id) == null) {
                return null;
            }
            requireNameAvailable(db, updated.name, updated.id);
            ContentValues values = toContentValues(updated);
            int rows = db.update(
                    TABLE_PROFILES, values, "id = ?", new String[]{updated.id});
            if (rows == 0) {
                return null;
            }
            db.setTransactionSuccessful();
            return updated;
        } catch (SQLiteConstraintException e) {
            throw new ProfileNameConflictException(updated.name);
        } finally {
            db.endTransaction();
        }
    }

    /**
     * Copies a profile under a new name with a fresh id and timestamps.
     *
     * @return the copy, or null when the source profile does not exist
     * @throws ProfileNameConflictException when the new name is already taken
     * @throws ProfileLimitException        when the profile limit is already reached
     */
    public synchronized Profile duplicateProfile(String sourceId, String newName) {
        Objects.requireNonNull(sourceId, "sourceId");
        String normalizedName = normalizeName(newName);
        Profile source = getProfile(sourceId);
        if (source == null) {
            return null;
        }
        Profile copy = Profile.createNew(normalizedName, source.description, source.config);
        return createProfile(copy);
    }

    /** @return true when a row was deleted. */
    public synchronized boolean deleteProfile(String id) {
        if (id == null) {
            return false;
        }
        SQLiteDatabase db = helper.getWritableDatabase();
        return db.delete(TABLE_PROFILES, "id = ?", new String[]{id}) > 0;
    }

    /**
     * Seeds the three starter templates exactly once: only on first initialization,
     * before the user has any profiles, and never again afterwards. Deleting every
     * profile therefore stays deleted across restarts; templates return only through
     * the explicit {@link #restoreStarterTemplates()} action. Called lazily by the UI
     * before listing.
     */
    public synchronized void seedStarterTemplatesIfEmpty() {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            if (isStarterSeeded(db)) {
                db.setTransactionSuccessful();
                return;
            }
            if (countRows(db) > 0) {
                // Profiles already exist (created before seeding ever ran): templates
                // must never appear later just because the user deletes their own.
                setMetadata(db, KEY_STARTER_TEMPLATES_SEEDED, SEEDED_YES);
                db.setTransactionSuccessful();
                return;
            }
            long now = System.currentTimeMillis();
            for (Profile template : ProfileTemplates.starterTemplates(now)) {
                insertProfile(db, template);
            }
            setMetadata(db, KEY_STARTER_TEMPLATES_SEEDED, SEEDED_YES);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /**
     * Explicitly restores starter templates the user is missing, by name. Unlike
     * automatic seeding this runs only on request and inserts just the templates whose
     * names are not currently taken.
     *
     * @return how many templates were inserted
     * @throws ProfileLimitException when restoring every missing template would exceed
     *                               {@link #MAX_PROFILES}; nothing is inserted then, so
     *                               restoration is all-or-nothing rather than partial
     */
    public synchronized int restoreStarterTemplates() {
        SQLiteDatabase db = helper.getWritableDatabase();
        db.beginTransaction();
        try {
            long now = System.currentTimeMillis();
            List<Profile> missing = new ArrayList<>();
            for (Profile template : ProfileTemplates.starterTemplates(now)) {
                if (!nameExistsInDb(db, template.name, null)) {
                    missing.add(template);
                }
            }
            // Capacity is checked inside the same transaction as the inserts, so the
            // limit can never be exceeded by racing or partial restoration.
            if (countRows(db) + missing.size() > MAX_PROFILES) {
                throw new ProfileLimitException(MAX_PROFILES);
            }
            for (Profile template : missing) {
                insertProfile(db, template);
            }
            setMetadata(db, KEY_STARTER_TEMPLATES_SEEDED, SEEDED_YES);
            db.setTransactionSuccessful();
            return missing.size();
        } finally {
            db.endTransaction();
        }
    }

    private static boolean isStarterSeeded(SQLiteDatabase db) {
        return SEEDED_YES.equals(getMetadata(db, KEY_STARTER_TEMPLATES_SEEDED));
    }

    private static String getMetadata(SQLiteDatabase db, String key) {
        Cursor cursor = db.query(
                TABLE_METADATA,
                new String[]{"value"},
                "key = ?",
                new String[]{key},
                null,
                null,
                null);
        try {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        } finally {
            cursor.close();
        }
    }

    private static void setMetadata(SQLiteDatabase db, String key, String value) {
        ContentValues values = new ContentValues();
        values.put("key", key);
        values.put("value", value);
        db.insertWithOnConflict(
                TABLE_METADATA, null, values, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Override
    public void close() {
        helper.close();
    }

    private void requireNameAvailable(SQLiteDatabase db, String name, String excludeId) {
        if (nameExistsInDb(db, name, excludeId)) {
            throw new ProfileNameConflictException(name);
        }
    }

    private void requireCapacity(SQLiteDatabase db) {
        if (countRows(db) >= MAX_PROFILES) {
            throw new ProfileLimitException(MAX_PROFILES);
        }
    }

    private static int countRows(SQLiteDatabase db) {
        Cursor cursor = db.query(
                TABLE_PROFILES, new String[]{"COUNT(*)"}, null, null, null, null, null);
        try {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        } finally {
            cursor.close();
        }
    }

    private static String getProfileIdOrNull(SQLiteDatabase db, String id) {
        Cursor cursor = db.query(
                TABLE_PROFILES,
                new String[]{"id"},
                "id = ?",
                new String[]{id},
                null,
                null,
                null);
        try {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        } finally {
            cursor.close();
        }
    }

    private static void insertProfile(SQLiteDatabase db, Profile profile) {
        long rowId = db.insertOrThrow(TABLE_PROFILES, null, toContentValues(profile));
        if (rowId < 0) {
            throw new ProfileNameConflictException(profile.name);
        }
    }

    private static ContentValues toContentValues(Profile profile) {
        ContentValues values = new ContentValues();
        values.put("id", profile.id);
        values.put("name", profile.name);
        values.put("description", profile.description);
        values.put("config_json", profile.config.toJson().toString());
        values.put("schema_version", profile.config.schemaVersion());
        values.put("created_at", profile.createdAt);
        values.put("updated_at", profile.updatedAt);
        return values;
    }

    private static Profile readProfile(Cursor cursor) {
        String id = cursor.getString(cursor.getColumnIndexOrThrow("id"));
        String name = cursor.getString(cursor.getColumnIndexOrThrow("name"));
        String description = cursor.getString(cursor.getColumnIndexOrThrow("description"));
        String configJson = cursor.getString(cursor.getColumnIndexOrThrow("config_json"));
        long createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"));
        long updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"));
        EnvironmentConfig config = EnvironmentConfig.tryFromJson(configJson);
        if (config == null || isBlank(name)) {
            return null;
        }
        try {
            return new Profile(
                    id,
                    name,
                    description == null ? "" : description,
                    config,
                    createdAt,
                    updatedAt);
        } catch (IllegalArgumentException e) {
            // A row written by a newer or corrupted build must not crash every read.
            return null;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /**
     * Schema v3: {@code profiles} + {@code metadata} (v2), plus the timed-session tables
     * {@code sessions}, {@code session_writes}, {@code session_write_reconciliations},
     * and {@code session_write_resolutions} (v3). Migrations are explicit steps in
     * {@link #onUpgrade}; there is deliberately no silent drop-and-recreate path, because
     * silently deleting user profiles or session recovery data on upgrade is the failure
     * this avoids. Future versions add their step (oldVersion &lt; N) here and bump
     * DATABASE_VERSION.
     */
    static final class ProfileDbHelper extends SQLiteOpenHelper {

        ProfileDbHelper(Context context) {
            super(context, DATABASE_NAME, null, DATABASE_VERSION);
            // WAL lets UI reads proceed while a receiver thread writes session state.
            setWriteAheadLoggingEnabled(true);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL(
                    "CREATE TABLE profiles ("
                            + "id TEXT PRIMARY KEY, "
                            + "name TEXT NOT NULL, "
                            + "description TEXT NOT NULL DEFAULT '', "
                            + "config_json TEXT NOT NULL, "
                            + "schema_version INTEGER NOT NULL, "
                            + "created_at INTEGER NOT NULL, "
                            + "updated_at INTEGER NOT NULL"
                            + ")");
            // Database-level backstop for the store's case-insensitive uniqueness rule.
            // COLLATE NOCASE in the index (rather than an expression index on lower())
            // keeps the schema usable by every SQLite version DevGuard may meet.
            db.execSQL(
                    "CREATE UNIQUE INDEX profiles_name_lower "
                            + "ON profiles(name COLLATE NOCASE)");
            db.execSQL(
                    "CREATE TABLE metadata ("
                            + "key TEXT PRIMARY KEY, "
                            + "value TEXT NOT NULL"
                            + ")");
            createSessionTables(db);
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (newVersion <= oldVersion) {
                throw new IllegalStateException(
                        "No migration path from schema " + oldVersion + " to " + newVersion);
            }
            if (oldVersion < 2) {
                // v1 -> v2: metadata table behind seed-once initialization. An install
                // that already has profiles counts as seeded, so deleting every profile
                // after upgrading cannot resurrect the templates.
                db.execSQL(
                        "CREATE TABLE metadata ("
                                + "key TEXT PRIMARY KEY, "
                                + "value TEXT NOT NULL"
                                + ")");
                if (countRows(db) > 0) {
                    setMetadata(db, KEY_STARTER_TEMPLATES_SEEDED, SEEDED_YES);
                }
            }
            if (oldVersion < 3) {
                // v2 -> v3: timed-session tables. Existing profiles are untouched.
                createSessionTables(db);
            }
        }

        private static void createSessionTables(SQLiteDatabase db) {
            db.execSQL(
                    "CREATE TABLE sessions ("
                            + "id TEXT PRIMARY KEY, "
                            + "profile_id TEXT, "
                            + "profile_name TEXT NOT NULL, "
                            + "requested_json TEXT NOT NULL, "
                            + "recovery_json TEXT, "
                            + "applied_json TEXT, "
                            + "started_at_wall_ms INTEGER NOT NULL, "
                            + "ends_at_wall_ms INTEGER NOT NULL, "
                            + "duration_ms INTEGER NOT NULL, "
                            + "started_elapsed_ms INTEGER NOT NULL, "
                            + "boot_count INTEGER NOT NULL, "
                            + "alarm_generation INTEGER NOT NULL, "
                            + "scheduled_generation INTEGER NOT NULL, "
                            + "scheduling_mode TEXT NOT NULL, "
                            + "status TEXT NOT NULL, "
                            + "result_json TEXT, "
                            + "last_error TEXT, "
                            + "created_at INTEGER NOT NULL, "
                            + "updated_at INTEGER NOT NULL"
                            + ")");
            db.execSQL(
                    "CREATE TABLE session_writes ("
                            + "session_id TEXT NOT NULL, "
                            + "operation TEXT NOT NULL, "
                            + "operation_id TEXT NOT NULL, "
                            + "setting_id TEXT NOT NULL, "
                            + "retry_of_operation_id TEXT, "
                            + "expected_json TEXT, "
                            + "intended_json TEXT NOT NULL, "
                            + "phase TEXT NOT NULL, "
                            + "observed_json TEXT, "
                            + "updated_at INTEGER NOT NULL, "
                            + "PRIMARY KEY (session_id, operation, operation_id, setting_id)"
                            + ")");
            db.execSQL(
                    "CREATE TABLE session_write_reconciliations ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "event_seq INTEGER NOT NULL, "
                            + "session_id TEXT NOT NULL, "
                            + "operation TEXT NOT NULL, "
                            + "operation_id TEXT NOT NULL, "
                            + "setting_id TEXT NOT NULL, "
                            + "classification TEXT NOT NULL, "
                            + "retry_operation_id TEXT, "
                            + "observed_json TEXT, "
                            + "recorded_at_ms INTEGER NOT NULL"
                            + ")");
            db.execSQL(
                    "CREATE TABLE session_write_resolutions ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "event_seq INTEGER NOT NULL, "
                            + "session_id TEXT NOT NULL, "
                            + "ref_operation TEXT, "
                            + "ref_operation_id TEXT, "
                            + "setting_id TEXT, "
                            + "resolution TEXT NOT NULL, "
                            + "outcome TEXT NOT NULL, "
                            + "observed_json TEXT, "
                            + "resolved_at_ms INTEGER NOT NULL"
                            + ")");
        }
    }
}

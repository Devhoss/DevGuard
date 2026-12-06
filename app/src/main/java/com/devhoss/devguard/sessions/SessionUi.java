package com.devhoss.devguard.sessions;

import android.app.AlarmManager;
import android.content.Context;
import android.os.Build;

import com.devhoss.devguard.profiles.SessionStore;
import com.devhoss.devguard.settings.SettingId;
import com.devhoss.devguard.settings.SettingValue;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Presentation-layer helpers for timed-session screens: a shared background executor
 * (controller/database work never runs on the main thread), the controller's
 * remaining-time maths mirrored for display, duration parsing, exact-alarm
 * availability, and unresolved-conflict listing. No lifecycle decisions live here —
 * `SessionController` remains authoritative; these only read and format.
 */
public final class SessionUi {

    private SessionUi() {
    }

    private static volatile ExecutorService executor = newSerialExecutor();

    private static ExecutorService newSerialExecutor() {
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "DevGuardSessionUi");
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newSingleThreadExecutor(factory);
    }

    /** Shared serial executor for session controller/database work from Activities. */
    public static ExecutorService executor() {
        return executor;
    }

    /** Test seam: swaps in a direct (synchronous) executor. */
    public static void setExecutorForTesting(ExecutorService testExecutor) {
        executor = testExecutor;
    }

    private static final String PREFS_FILE = "devguard_state";
    private static final String KEY_NOTIFICATION_PERMISSION_ASKED =
            "session_notif_permission_asked";

    /** Whether the contextual notification-permission request already happened. */
    public static boolean notificationPermissionAsked(Context context) {
        return context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .getBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, false);
    }

    public static void markNotificationPermissionAsked(Context context) {
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, true).apply();
    }

    public static void resetExecutorForTesting() {
        ExecutorService previous = executor;
        executor = newSerialExecutor();
        previous.shutdownNow();
    }

    /**
     * Remaining time with the controller's exact rule: same-boot sessions measure
     * against the elapsed-realtime anchor (wall-clock immune), cross-boot sessions
     * measure against the wall deadline. May return negative once expired.
     */
    public static long remainingMs(Session session, long elapsedNowMs, long wallNowMs,
                                   long bootCountNow) {
        if (bootCountNow == session.bootCount) {
            long endsElapsed = session.startedElapsedMs
                    + (session.endsAtWallMs - session.startedAtWallMs);
            return endsElapsed - elapsedNowMs;
        }
        return session.endsAtWallMs - wallNowMs;
    }

    /** Countdown text: `24:13`, or `1:05:09` once an hour or more remains. */
    public static String formatRemaining(long remainingMs) {
        long totalSeconds = Math.max(0L, remainingMs) / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0) {
            return hours + ":" + pad2(minutes) + ":" + pad2(seconds);
        }
        return minutes + ":" + pad2(seconds);
    }

    private static String pad2(long value) {
        return value < 10 ? "0" + value : Long.toString(value);
    }

    /**
     * Resolves the start-dialog duration to milliseconds, or -1 when invalid.
     * Presets come from the radio group; custom is whole minutes in [1, 1440].
     */
    public static long parseDurationMs(boolean customSelected, long presetMinutes,
                                       String customText) {
        if (!customSelected) {
            return presetMinutes > 0 ? presetMinutes * 60_000L : -1L;
        }
        if (customText == null) {
            return -1L;
        }
        String trimmed = customText.trim();
        if (trimmed.isEmpty()) {
            return -1L;
        }
        final long minutes;
        try {
            minutes = Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            return -1L;
        }
        if (minutes < 1L || minutes > 1440L) {
            return -1L;
        }
        return minutes * 60_000L;
    }

    /** True when exact alarms can currently be scheduled (always pre-API-31). */
    public static boolean canScheduleExactAlarms(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        AlarmManager alarmManager = (AlarmManager)
                context.getApplicationContext().getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return false;
        }
        try {
            return alarmManager.canScheduleExactAlarms();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Unresolved journal entries needing user resolution, deduplicated to the newest
     * attempt per (operation, setting). Uses the store's latest-event semantics:
     * an entry is unresolved when its latest event is unresolved, or (with no events)
     * its phase is INTENT/FAILED_UNVERIFIED. Malformed rows are hidden by the store's
     * list decoding; callers must handle "blocking but nothing listed" honestly.
     */
    private static List<SessionWrite> journalUnresolved(SessionStore store, String sessionId) {
        Map<String, SessionWrite> newestByKey = new LinkedHashMap<>();
        for (SessionWrite write : store.listWrites(sessionId)) {
            Boolean latest = store.latestEventResolved(
                    sessionId, write.operation, write.operationId, write.settingId);
            boolean unresolved = latest == null
                    ? write.phase == WritePhase.INTENT
                            || write.phase == WritePhase.FAILED_UNVERIFIED
                            // Guard refused because the live value changed outside the
                            // session: terminal in the journal, but the session stays
                            // blocking until the user resolves this entry explicitly.
                            || write.phase == WritePhase.GUARD_SKIPPED
                    : !latest;
            if (!unresolved) {
                continue;
            }
            String key = write.operation.name() + "/" + write.settingId.name();
            SessionWrite existing = newestByKey.get(key);
            if (existing == null || write.updatedAt > existing.updatedAt) {
                newestByKey.put(key, write);
            }
        }
        List<SessionWrite> result = new ArrayList<>(newestByKey.values());
        result.sort(Comparator.comparingInt(write -> write.settingId.ordinal()));
        return result;
    }

    /** One setting-level decision the user must make to finish a session. */
    public static final class ConflictEntry {
        public final String sessionId;
        public final SettingId settingId;
        public final WriteOperation operation;
        public final String operationId;
        /** Value the session applied or wanted (display only; never trusted for writes). */
        public final SettingValue sessionValue;

        ConflictEntry(String sessionId, SettingId settingId, WriteOperation operation,
                      String operationId, SettingValue sessionValue) {
            this.sessionId = sessionId;
            this.settingId = settingId;
            this.operation = operation;
            this.operationId = operationId;
            this.sessionValue = sessionValue;
        }
    }

    /**
     * Every entry the user must resolve for this session, merging the journal view
     * (orphans, guard refusals, failed-unverified) with the restore attempt's persisted
     * result entries (CONFLICT/AMBIGUOUS), which carry no journal write of their own.
     * Entries the user already resolved (latest event resolved) are omitted.
     */
    public static List<ConflictEntry> conflictEntries(SessionStore store, Session session) {
        Map<String, ConflictEntry> byKey = new LinkedHashMap<>();
        for (SessionWrite write : journalUnresolved(store, session.id)) {
            byKey.put(key(write.operation, write.operationId, write.settingId),
                    new ConflictEntry(session.id, write.settingId, write.operation,
                            write.operationId, write.intended));
        }
        for (ConflictEntry entry : resultJsonConflicts(session)) {
            String key = key(entry.operation, entry.operationId, entry.settingId);
            if (byKey.containsKey(key)) {
                continue;
            }
            Boolean latest = store.latestEventResolved(
                    session.id, entry.operation, entry.operationId, entry.settingId);
            if (Boolean.TRUE.equals(latest)) {
                continue;
            }
            byKey.put(key, entry);
        }
        List<ConflictEntry> result = new ArrayList<>(byKey.values());
        result.sort(Comparator.comparingInt(entry -> entry.settingId.ordinal()));
        return result;
    }

    private static String key(WriteOperation operation, String operationId, SettingId settingId) {
        return operation.name() + "/" + operationId + "/" + settingId.name();
    }

    private static List<ConflictEntry> resultJsonConflicts(Session session) {
        List<ConflictEntry> out = new ArrayList<>();
        if (session.resultJson == null) {
            return out;
        }
        try {
            JSONArray entries = new JSONObject(session.resultJson).optJSONArray("entries");
            if (entries == null) {
                return out;
            }
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String outcome = item.optString("outcome");
                if (!"CONFLICT".equals(outcome) && !"AMBIGUOUS".equals(outcome)) {
                    continue;
                }
                SettingId settingId = SettingId.fromStableId(item.optString("setting"));
                if (settingId == null || item.isNull("operationId")) {
                    continue;
                }
                String operationId = item.optString("operationId", null);
                if (operationId == null) {
                    continue;
                }
                out.add(new ConflictEntry(session.id, settingId, WriteOperation.APPLY,
                        operationId, decodeValue(item, "appliedAfter", settingId)));
            }
        } catch (JSONException ignored) {
            return out;
        }
        return out;
    }

    private static SettingValue decodeValue(JSONObject item, String key, SettingId settingId) {
        if (!item.has(key) || item.isNull(key)) {
            return null;
        }
        try {
            if (settingId.type() == SettingValue.Kind.BOOLEAN) {
                return SettingValue.ofBoolean(item.getBoolean(key));
            }
            return SettingValue.ofFloat((float) item.getDouble(key));
        } catch (JSONException e) {
            return null;
        }
    }
}

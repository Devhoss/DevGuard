package com.devhoss.devguard.sessions;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

import com.devhoss.devguard.profiles.SessionStore;

import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Production `SessionScheduler` on `AlarmManager`.
 *
 * <p>Every generation installs an inexact wake-up alarm first (the guaranteed floor),
 * then an exact one when the session mode requests it and access is available at
 * schedule time. Exact denial — including a `SecurityException` racing the permission
 * check — degrades to inexact-only without crashing; if the inexact leg itself cannot
 * be installed, any exact alarm just installed for that generation is cancelled again
 * so no partial generation leaks. PendingIntent identity is action + data URI encoding
 * (session id, kind, generation) + explicit component, so cancellation never depends
 * on extras or in-memory bookkeeping.</p>
 *
 * <p>Triggers are elapsed-realtime based within a boot (wall-clock changes cannot
 * shorten or extend a session); after a reboot the remaining time is reconstructed
 * from the persisted wall deadline, which is the only cross-boot reference available.
 * A manual wall-clock change while powered off therefore remains an accepted
 * limitation (documented in docs/TESTING.md).</p>
 */
public final class AndroidAlarmScheduler implements SessionScheduler {

    /**
     * Minimal AlarmManager surface used by this scheduler. Production delegates to the
     * system AlarmManager; tests substitute a recording/fault-injecting fake without
     * needing Robolectric shadow quirks.
     */
    interface AlarmOps {
        void setAndAllowWhileIdle(int type, long triggerAtMs, PendingIntent operation);

        void setExactAndAllowWhileIdle(int type, long triggerAtMs, PendingIntent operation);

        void cancel(PendingIntent operation);

        boolean canScheduleExactAlarms();
    }

    private static final class SystemAlarmOps implements AlarmOps {
        private final AlarmManager alarmManager;

        SystemAlarmOps(AlarmManager alarmManager) {
            this.alarmManager = alarmManager;
        }

        @Override
        public void setAndAllowWhileIdle(int type, long triggerAtMs, PendingIntent operation) {
            alarmManager.setAndAllowWhileIdle(type, triggerAtMs, operation);
        }

        @Override
        public void setExactAndAllowWhileIdle(int type, long triggerAtMs, PendingIntent operation) {
            alarmManager.setExactAndAllowWhileIdle(type, triggerAtMs, operation);
        }

        @Override
        public void cancel(PendingIntent operation) {
            alarmManager.cancel(operation);
        }

        @Override
        public boolean canScheduleExactAlarms() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                return true;
            }
            return alarmManager.canScheduleExactAlarms();
        }
    }

    private final Context context;
    private final SessionStore store;
    private final Clock clock;
    private final LongSupplier elapsedRealtimeMs;
    private final LongSupplier bootCount;
    private final AlarmOps alarmOps;

    public AndroidAlarmScheduler(
            Context context,
            SessionStore store,
            Clock clock,
            LongSupplier elapsedRealtimeMs,
            LongSupplier bootCount) {
        this(context, store, clock, elapsedRealtimeMs, bootCount,
                new SystemAlarmOps(
                        (AlarmManager) context.getApplicationContext()
                                .getSystemService(Context.ALARM_SERVICE)));
    }

    AndroidAlarmScheduler(
            Context context,
            SessionStore store,
            Clock clock,
            LongSupplier elapsedRealtimeMs,
            LongSupplier bootCount,
            AlarmOps alarmOps) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.clock = clock;
        this.elapsedRealtimeMs = elapsedRealtimeMs;
        this.bootCount = bootCount;
        this.alarmOps = alarmOps;
    }

    /** Production wiring: system clock, elapsed realtime, and the BOOT_COUNT setting. */
    public static AndroidAlarmScheduler create(Context context, SessionStore store) {
        Context app = context.getApplicationContext();
        return new AndroidAlarmScheduler(
                app,
                store,
                Clock.systemUTC(),
                SystemClock::elapsedRealtime,
                () -> bootCountOf(app));
    }

    public static long bootCountOf(Context context) {
        try {
            return Settings.Global.getInt(
                    context.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    @Override
    public SchedulingResult scheduleGeneration(Session session) {
        long trigger = triggerAtElapsed(session);
        boolean inexactInstalled = false;
        boolean exactInstalled = false;
        try {
            alarmOps.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    trigger,
                    expiryPendingIntent(session.id, session.alarmGeneration, false, session.endsAtWallMs));
            inexactInstalled = true;
        } catch (RuntimeException e) {
            inexactInstalled = false;
        }
        if (session.schedulingMode != SchedulingMode.INEXACT && canScheduleExact()) {
            try {
                alarmOps.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        trigger,
                        expiryPendingIntent(session.id, session.alarmGeneration, true, session.endsAtWallMs));
                exactInstalled = true;
            } catch (RuntimeException e) {
                exactInstalled = false;
            }
        }
        if (!inexactInstalled && exactInstalled) {
            // Partial installation without the guaranteed floor: remove the exact leg
            // again so this failed generation leaves nothing untracked behind.
            alarmOps.cancel(
                    expiryPendingIntent(session.id, session.alarmGeneration, true, session.endsAtWallMs));
            exactInstalled = false;
        }
        return new SchedulingResult(inexactInstalled, exactInstalled);
    }

    @Override
    public void scheduleRecovery(Session session) {
        try {
            alarmOps.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    elapsedRealtimeMs.getAsLong() + 1_000L,
                    recoveryPendingIntent(session.id, session.endsAtWallMs));
        } catch (RuntimeException ignored) {
            // Safeguard only: persisted RESTORING state + remaining alarms still recover.
        }
    }

    @Override
    public void cancelGeneration(String sessionId, int generation) {
        if (generation < 0) {
            return;
        }
        alarmOps.cancel(expiryPendingIntent(sessionId, generation, true, 0L));
        alarmOps.cancel(expiryPendingIntent(sessionId, generation, false, 0L));
    }

    @Override
    public void cancelAll(String sessionId) {
        // Generations are monotonic from zero, so cancelling the full persisted range
        // also removes any superseded generation whose cancellation was lost to process
        // death between confirmScheduling() and cancelGeneration(previous). The range
        // comes from the raw generation columns, so it also works when the session row
        // itself fails decoding. This runs only at terminal cancellation, so
        // replacement-first ordering is preserved.
        int upperGeneration = -1;
        for (int generation : store.alarmGenerationsOf(sessionId)) {
            upperGeneration = Math.max(upperGeneration, generation);
        }
        for (int generation = 0; generation <= upperGeneration; generation++) {
            cancelGeneration(sessionId, generation);
        }
        alarmOps.cancel(recoveryPendingIntent(sessionId, 0L));
    }

    private boolean canScheduleExact() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || alarmOps.canScheduleExactAlarms();
    }

    /** Remaining-duration trigger, mirroring SessionController.remainingMs semantics. */
    long triggerAtElapsed(Session session) {
        long nowElapsed = elapsedRealtimeMs.getAsLong();
        long remaining;
        if (bootCount.getAsLong() == session.bootCount) {
            long endsElapsed = session.startedElapsedMs
                    + (session.endsAtWallMs - session.startedAtWallMs);
            remaining = endsElapsed - nowElapsed;
        } else {
            remaining = session.endsAtWallMs - clock.millis();
        }
        if (remaining < 0) {
            remaining = 0;
        }
        return nowElapsed + remaining;
    }

    private PendingIntent expiryPendingIntent(
            String sessionId, int generation, boolean exact, long endsAtWallMs) {
        Intent intent = new Intent(
                        exact
                                ? SessionAlarmReceiver.ACTION_EXPIRY_EXACT
                                : SessionAlarmReceiver.ACTION_EXPIRY_INEXACT)
                .setComponent(new ComponentName(context, SessionAlarmReceiver.class))
                .setData(Uri.parse(
                        "devguard-session://" + sessionId + "/"
                                + (exact ? "exact" : "inexact") + "/" + generation));
        intent.putExtra(SessionAlarmReceiver.EXTRA_SESSION_ID, sessionId);
        intent.putExtra(SessionAlarmReceiver.EXTRA_GENERATION, generation);
        intent.putExtra(SessionAlarmReceiver.EXTRA_ENDS_AT_WALL_MS, endsAtWallMs);
        return PendingIntent.getBroadcast(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent recoveryPendingIntent(String sessionId, long endsAtWallMs) {
        Intent intent = new Intent(SessionAlarmReceiver.ACTION_RECOVERY)
                .setComponent(new ComponentName(context, SessionAlarmReceiver.class))
                .setData(Uri.parse("devguard-session://" + sessionId + "/recovery/0"));
        intent.putExtra(SessionAlarmReceiver.EXTRA_SESSION_ID, sessionId);
        intent.putExtra(SessionAlarmReceiver.EXTRA_ENDS_AT_WALL_MS, endsAtWallMs);
        return PendingIntent.getBroadcast(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}

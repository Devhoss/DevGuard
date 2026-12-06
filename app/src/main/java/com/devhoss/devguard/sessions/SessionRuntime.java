package com.devhoss.devguard.sessions;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;

import com.devhoss.devguard.environment.AndroidSettingGateway;
import com.devhoss.devguard.profiles.SessionStore;

import java.time.Clock;

/**
 * Production wiring for the session stack: one place that constructs the controller
 * with the real gateway, store, and AlarmManager scheduler. Receivers call this per
 * delivery and close the returned controller when handling completes.
 */
public final class SessionRuntime {

    private SessionRuntime() {
    }

    public static SessionController controller(Context context) {
        Context app = context.getApplicationContext();
        SessionStore store = new SessionStore(app);
        AndroidAlarmScheduler scheduler = AndroidAlarmScheduler.create(app, store);
        return new SessionController(
                new AndroidSettingGateway(app),
                store,
                scheduler,
                Clock.systemUTC(),
                SystemClock::elapsedRealtime,
                () -> AndroidAlarmScheduler.bootCountOf(app),
                () -> Build.VERSION.SDK_INT);
    }
}

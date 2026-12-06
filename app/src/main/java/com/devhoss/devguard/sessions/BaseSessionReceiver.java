package com.devhoss.devguard.sessions;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared receiver plumbing: work runs on a single-owned serial executor off the main
 * thread via `goAsync()`, and the pending result is always finished (including on
 * failure) so the process is not held beyond the broadcast.
 */
abstract class BaseSessionReceiver extends BroadcastReceiver {

    private static final String TAG = "DevGuardSession";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public final void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        PendingResult pendingResult = goAsync();
        Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                handle(appContext, intent);
            } catch (RuntimeException e) {
                Log.e(TAG, "Session receiver handling failed", e);
            } finally {
                pendingResult.finish();
            }
        });
    }

    protected abstract void handle(Context context, Intent intent);
}

package com.devhoss.devguard.sessions;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Shared receiver plumbing: work runs on a bounded, app-owned serial executor off
 * the main thread via `goAsync()`, and the pending result is always finished
 * (including on handler failure and on executor rejection) so a broadcast is never
 * left pending. Rejected work is dropped loudly — persisted session state remains
 * recoverable through launch/boot reconciliation.
 */
abstract class BaseSessionReceiver extends BroadcastReceiver {

    private static final String TAG = "DevGuardSession";
    private static final int MAX_QUEUED_TASKS = 64;

    private static volatile ExecutorService executor = newBoundedExecutor();

    private static ExecutorService newBoundedExecutor() {
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "DevGuardSessionReceiver");
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_QUEUED_TASKS), factory);
    }

    /** Test seam: installs a substitute executor (direct or rejecting). */
    static void setExecutorForTesting(ExecutorService testExecutor) {
        executor = testExecutor;
    }

    static void resetExecutorForTesting() {
        ExecutorService previous = executor;
        executor = newBoundedExecutor();
        previous.shutdownNow();
    }

    @Override
    public final void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        PendingResult pendingResult = goAsync();
        Context appContext = context.getApplicationContext();
        Runnable task = () -> {
            try {
                handle(appContext, intent);
            } catch (RuntimeException e) {
                Log.e(TAG, "Session receiver handling failed", e);
            } finally {
                pendingResult.finish();
            }
        };
        try {
            executor.execute(task);
        } catch (RejectedExecutionException e) {
            // Queue full: never run DB/controller work on the main thread and never
            // leave the broadcast pending. Durable state reconciles on next delivery.
            Log.e(TAG, "Session receiver work rejected (queue full)", e);
            pendingResult.finish();
        }
    }

    protected abstract void handle(Context context, Intent intent);
}

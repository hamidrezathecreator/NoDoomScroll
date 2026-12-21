package org.nodoomscroll;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import java.time.ZoneId;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Handles the notification's emergency actions in the :enforcement process. */
public class EmergencyReceiver extends BroadcastReceiver {
    private static final ThreadPoolExecutor work = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1), task -> new Thread(task, "NoDoomScroll-emergency"));

    @Override
    public void onReceive(Context context, Intent intent) {
        PendingResult result = goAsync();
        Runnable job = () -> {
            try {
                handle(context, intent);
                BlockerService.refresh(); // show the wait/session on the block screen without waiting for the next tick
            } catch (Throwable failure) { // uncaught on this thread would end the whole process
                Diagnostics.record(context, org.nodoomscroll.core.DiagnosticLog.Event.REQUEST_FAILED, failure);
            } finally {
                result.finish();
            }
        };
        try {
            work.execute(job);
        } catch (RejectedExecutionException busy) {
            result.finish();
        }
    }

    private static void handle(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) return;
        Core core = Core.get(context);
        synchronized (core) {
            var engine = core.engine;
            var now = core.now();
            var zone = ZoneId.systemDefault();
            String app = intent.getStringExtra("app");
            if (EmergencyNotify.ACTION_WAIT.equals(action)) {
                if (app != null && !app.equals(engine.waitingApp())) {
                    try {
                        engine.beginWait(app, SystemClock.elapsedRealtime(), now, zone);
                        core.count(app, "requests", 1);
                    } catch (IllegalStateException unavailable) {
                        // no budget, app limit reached, or cooling down
                    }
                }
            } else if (EmergencyNotify.ACTION_START.equals(action)) {
                int minutes = intent.getIntExtra("minutes", 0);
                String request = intent.getStringExtra("request");
                if (app != null && request != null && engine.startSession(request, app, minutes,
                        SystemClock.elapsedRealtime(), now, zone, core.boot())) {
                    core.count(app, "sessions", 1);
                    core.save();
                    EmergencyNotify.cancel(context);
                }
            }
        }
    }
}

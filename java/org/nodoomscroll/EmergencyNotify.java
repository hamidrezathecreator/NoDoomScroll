package org.nodoomscroll;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.nodoomscroll.core.Engine.Decision;

/**
 * Notification shortcut while an app is blocked. It never skips the emergency wait or the budget:
 * the action starts the same wait, then offers the same 1, 2 or 5 minute choices.
 */
final class EmergencyNotify {
    private static final String CHANNEL = "emergency";
    private static final int ID = 2;
    static final String ACTION_WAIT = "org.nodoomscroll.EMERGENCY_WAIT";
    static final String ACTION_START = "org.nodoomscroll.EMERGENCY_START";
    private static String lastKey = "";
    private static String readyRequest = "";

    private EmergencyNotify() { }

    /** Called from the service tick with the core lock held. Posts, updates or cancels the notification. */
    static void sync(Context context, Core core, String app, Decision why, Instant now) {
        try {
            var engine = core.engine;
            if (app == null || why != Decision.BLOCKED_OUTSIDE_WINDOW || engine.cooldownRemaining(now) > 0) {
                cancel(context);
                return;
            }
            long elapsed = SystemClock.elapsedRealtime();
            String waiting = engine.waitingApp();
            long waitEnd = engine.waitEndElapsed();
            String state;
            List<Integer> choices = null;
            if (app.equals(waiting) && waitEnd > elapsed) {
                state = "wait:" + waitEnd;
            } else if (app.equals(waiting) && waitEnd > 0 && waitEnd <= elapsed) {
                choices = engine.choices(app, now, ZoneId.systemDefault());
                if (choices.isEmpty()) {
                    cancel(context);
                    return;
                }
                state = "ready:" + choices;
            } else {
                state = "idle";
            }
            String key = app + "|" + state;
            if (key.equals(lastKey)) return;
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) {
                cancel(context);
                return;
            }
            if (state.startsWith("ready:")) readyRequest = UUID.randomUUID().toString();
            lastKey = key;
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Emergency access",
                    NotificationManager.IMPORTANCE_LOW));
            String name = label(context, app);
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
            PendingIntent open = launch == null
                    ? PendingIntent.getBroadcast(context, 99, new Intent(), PendingIntent.FLAG_IMMUTABLE)
                    : PendingIntent.getActivity(context, 21, launch,
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setOngoing(true).setOnlyAlertOnce(true)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setContentIntent(open);
            if (state.startsWith("wait:")) {
                b.setContentTitle(name + " is blocked").setContentText("Emergency access wait")
                        .setUsesChronometer(true).setChronometerCountDown(true)
                        .setWhen(System.currentTimeMillis() + Math.max(0, waitEnd - elapsed));
            } else if (choices != null) {
                b.setContentTitle("Emergency access ready").setContentText("Open " + name + " for:");
                for (int minutes : choices) {
                    b.addAction(new Notification.Action.Builder(android.R.drawable.ic_lock_lock,
                            "Open " + minutes + " min",
                            PendingIntent.getBroadcast(context, 100 + minutes,
                                    new Intent(context, EmergencyReceiver.class).setAction(ACTION_START)
                                            .putExtra("app", app).putExtra("minutes", minutes)
                                            .putExtra("request", readyRequest),
                                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
                }
            } else {
                b.setContentTitle(name + " is blocked").setContentText("Emergency access starts a short wait.")
                        .addAction(new Notification.Action.Builder(android.R.drawable.ic_lock_lock,
                                "Emergency access",
                                PendingIntent.getBroadcast(context, 100,
                                        new Intent(context, EmergencyReceiver.class).setAction(ACTION_WAIT)
                                                .putExtra("app", app),
                                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
            }
            nm.notify(ID, b.build());
        } catch (RuntimeException failure) {
            android.util.Log.w("NoDoomScroll", "Emergency notification failed", failure);
        }
    }

    static void cancel(Context context) {
        if (lastKey.isEmpty()) return;
        lastKey = "";
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(ID);
        } catch (RuntimeException ignored) { }
    }

    private static String label(Context context, String pkg) {
        try {
            var pm = context.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception x) {
            return "This app";
        }
    }
}

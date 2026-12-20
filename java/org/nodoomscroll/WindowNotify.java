package org.nodoomscroll;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import org.nodoomscroll.core.Engine.Decision;
import org.nodoomscroll.core.WindowReminder;

final class WindowNotify {
    private static long checkedAt;
    private static final String CHANNEL = "access_reminders";

    static void sync(Context context, Core core, Instant now) {
        long elapsed = SystemClock.elapsedRealtime();
        if (elapsed - checkedAt < 10_000) return;
        checkedAt = elapsed;
        if (!context.getSharedPreferences("setup", Context.MODE_PRIVATE).getBoolean("reminders", true)
                || core.engine.faulted || !core.engine.settings.on()) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        var zone = ZoneId.systemDefault();
        int boot = core.boot();
        SharedPreferences saved = context.getSharedPreferences("window_reminders", Context.MODE_PRIVATE);
        var sent = new LinkedHashSet<>(saved.getStringSet("sent", java.util.Collections.emptySet()));
        sent.removeIf(key -> {
            try { return Long.parseLong(key.split(":")[0]) <= now.getEpochSecond(); }
            catch (RuntimeException failure) { return true; }
        });
        for (String app : new java.util.TreeSet<>(core.engine.settings.apps())) {
            if (core.engine.decide(app, now, zone, boot) != Decision.ALLOWED_SCHEDULED) continue;
            var closes = core.engine.closesAt(app, now, zone);
            Instant end = closes == null ? null : closes.atZone(zone).toInstant();
            Instant start = core.engine.windowStartsAt(app, now, zone);
            WindowReminder.Phase phase = WindowReminder.phase(start, end, now);
            if (phase == null) continue;
            String key = end.getEpochSecond() + ":" + start.getEpochSecond() + ":" + phase;
            if (sent.contains(key)) continue;
            try {
                post(context, phase == WindowReminder.Phase.HALFWAY ? "Halfway through your access window"
                                : "Your access window is closing",
                        phase == WindowReminder.Phase.HALFWAY ? "Take a moment to check in. Use the rest with intention."
                                : "Less than a minute left. Time to wrap up.");
                sent.add(key);
            } catch (SecurityException denied) {
                return;
            }
        }
        while (sent.size() > 64) sent.remove(sent.iterator().next());
        if (!sent.equals(saved.getStringSet("sent", java.util.Collections.emptySet())))
            saved.edit().putStringSet("sent", sent).apply();
    }

    static void post(Context context, String title, String message) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Access window reminders",
                NotificationManager.IMPORTANCE_DEFAULT));
        var launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        var builder = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(context.getResources().getIdentifier("nds_notification", "drawable", context.getPackageName()))
                .setContentTitle(title).setContentText(message)
                .setStyle(new Notification.BigTextStyle().bigText(message))
                .setCategory(Notification.CATEGORY_REMINDER).setAutoCancel(true)
                .setTimeoutAfter(60_000);
        if (launch != null) builder.setContentIntent(PendingIntent.getActivity(context, 30, launch,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        manager.notify(3, builder.build());
    }
}

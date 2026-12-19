package org.nodoomscroll;

import android.app.*;
import android.content.*;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings.Secure;

/** Health checks, plus the boot and update receiver. */
public class Health extends BroadcastReceiver {
    static boolean enabled(Context c) {
        String on = Secure.getString(c.getContentResolver(), Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return on != null && on.contains(c.getPackageName() + "/");
    }

    private static final String CHECK = "org.nodoomscroll.CHECK";

    /** Clears the warning and arms an hourly check. Force stop removes the alarm. */
    static void connected(Context c) {
        ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(1);
        schedule(c);
    }

    private static void schedule(Context c) {
        PendingIntent check = PendingIntent.getBroadcast(c, 1,
                new Intent(c, Health.class).setAction(CHECK), PendingIntent.FLAG_IMMUTABLE);
        ((AlarmManager) c.getSystemService(Context.ALARM_SERVICE)).setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_HOUR,
                AlarmManager.INTERVAL_HOUR, check);
    }

    /** API 36+. False where the API is missing. */
    static boolean advancedProtection(Context c) {
        try {
            Class<?> type = Class.forName("android.security.advancedprotection.AdvancedProtectionManager");
            Object manager = c.getSystemService("advanced_protection");
            return manager != null && (Boolean) type.getMethod("isAdvancedProtectionEnabled").invoke(manager);
        } catch (Exception x) {
            return false;
        }
    }

    static void warn(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("health", "Protection health",
                NotificationManager.IMPORTANCE_HIGH));
        Intent fix = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
        nm.notify(1, new Notification.Builder(c, "health")
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("NoDoomScroll is not protecting you")
                .setContentText("Tap to check the accessibility service.")
                .setContentIntent(PendingIntent.getActivity(c, 0, fix, PendingIntent.FLAG_IMMUTABLE))
                .build()); // silently dropped if notifications are denied
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        Core core = Core.get(c);
        synchronized (core) {
            core.now(); // reconcile clock and time zone
            core.save();
        }
        schedule(c);
        PendingResult result = goAsync(); // give the system a moment to bind the service
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            synchronized (core) {
                if (core.engine.settings.on() && (!enabled(c) || !core.connected || core.engine.faulted)) warn(c);
            }
            result.finish();
        }, 8000);
    }
}

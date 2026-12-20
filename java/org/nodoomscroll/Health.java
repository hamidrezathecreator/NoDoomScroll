package org.nodoomscroll;

import android.app.*;
import android.content.*;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings.Secure;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.nodoomscroll.core.ServiceStatus;
import org.nodoomscroll.core.DiagnosticLog.Event;

/** Health checks, plus the boot and update receiver. */
public class Health extends BroadcastReceiver {
    static final ServiceStatus status = new ServiceStatus();
    private static final ThreadPoolExecutor checks = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1), task -> new Thread(task, "NoDoomScroll-health"));

    static boolean enabled(Context c) {
        String on = Secure.getString(c.getContentResolver(), Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (on == null) return false;
        ComponentName expected = new ComponentName(c, BlockerService.class);
        for (String item : on.split(":")) {
            if (expected.equals(ComponentName.unflattenFromString(item))) return true;
        }
        return false;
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
        PendingResult result = goAsync();
        Handler deadline = new Handler(Looper.getMainLooper());
        AtomicBoolean finished = new AtomicBoolean();
        Runnable finish = () -> {
            if (finished.compareAndSet(false, true)) result.finish();
        };
        deadline.postDelayed(finish, 8000);
        Runnable check = () -> {
            if (finished.get()) return;
            try {
                schedule(c);
                Core core = Core.get(c);
                synchronized (core) {
                    core.now();
                    core.save();
                    if ((core.engine.settings.on() || core.engine.isLocked(core.now(), java.time.ZoneId.systemDefault()))
                            && (!status.snapshot(SystemClock.elapsedRealtime(), enabled(c)).healthy()
                            || core.engine.faulted)) warn(c);
                }
            } catch (RuntimeException failure) {
                Diagnostics.record(c, Event.HEALTH_FAILED, failure);
                android.util.Log.e("NoDoomScroll", "health check failed", failure);
            } finally {
                deadline.removeCallbacks(finish);
                finish.run();
            }
        };
        try {
            checks.execute(check);
        } catch (RejectedExecutionException failure) {
            deadline.removeCallbacks(finish);
            finish.run();
            android.util.Log.w("NoDoomScroll", "health check already pending");
        }
    }
}

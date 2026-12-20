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

    /**
     * Switches the accessibility service on without the person opening Settings. Android only allows this
     * for an app that holds WRITE_SECURE_SETTINGS, which is granted once over adb:
     * adb shell pm grant org.nodoomscroll android.permission.WRITE_SECURE_SETTINGS
     * Without that grant this does nothing and the person enables the service by hand, as before.
     */
    static boolean autoEnable(Context c) {
        try {
            if (enabled(c)) return true;
            if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
            String flat = new ComponentName(c, BlockerService.class).flattenToString();
            ContentResolver resolver = c.getContentResolver();
            String on = Secure.getString(resolver, Secure.ENABLED_ACCESSIBILITY_SERVICES);
            boolean wrote = Secure.putString(resolver, Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    on == null || on.isEmpty() ? flat : on + ":" + flat);
            Secure.putInt(resolver, "accessibility_enabled", 1);
            return wrote && enabled(c);
        } catch (RuntimeException failure) { // SecurityException if the grant was revoked
            android.util.Log.w("NoDoomScroll", "auto-enable not possible", failure);
            return false;
        }
    }

    private static final String CHECK = "org.nodoomscroll.CHECK";
    private static final long INTERVAL = AlarmManager.INTERVAL_FIFTEEN_MINUTES;
    private static long ensured;

    /** Clears the warning and arms the periodic check. Force stop removes the alarm. */
    static void connected(Context c) {
        ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(1);
        schedule(c);
    }

    private static PendingIntent checkIntent(Context c, int flags) {
        return PendingIntent.getBroadcast(c, 1, new Intent(c, Health.class).setAction(CHECK),
                flags | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Wakes the phone, inexactly, so a service that Android dropped is noticed while the phone idles. */
    private static void schedule(Context c) {
        ((AlarmManager) c.getSystemService(Context.ALARM_SERVICE)).setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + INTERVAL, INTERVAL,
                checkIntent(c, 0));
    }

    /**
     * Arms the check if it is missing, for example after a force stop, without pushing an armed alarm
     * back. Called whenever the app asks for health, at most every ten minutes.
     */
    static synchronized void ensureScheduled(Context c) {
        long now = SystemClock.elapsedRealtime();
        if (ensured != 0 && now - ensured < 600_000) return;
        ensured = now;
        if (checkIntent(c, PendingIntent.FLAG_NO_CREATE) == null) schedule(c);
    }

    /**
     * Whether protection is really running. A phone that slept has an old heartbeat although the service
     * is fine, and just after boot the service may not have connected yet. A bad reading therefore gets a
     * short chance to correct itself, and the service is asked for a fresh look, before anyone is warned.
     * Never call this while holding the core lock: the service needs that lock to answer.
     */
    static boolean responding(Context c, long waitMillis) {
        long end = SystemClock.elapsedRealtime() + waitMillis;
        boolean asked = false;
        while (true) {
            long now = SystemClock.elapsedRealtime();
            boolean on = enabled(c);
            ServiceStatus.Snapshot reading = status.snapshot(now, on);
            if (reading.healthy()) return true;
            if (!on || now >= end) return false; // switched off, or still bad after waiting
            if (reading.connected() && !asked) {
                BlockerService.refresh();
                asked = true;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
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
                boolean wanted, faulted;
                synchronized (core) {
                    core.now();
                    core.save();
                    wanted = core.engine.settings.on()
                            || core.engine.isLocked(core.now(), java.time.ZoneId.systemDefault());
                    faulted = core.engine.faulted;
                }
                if (wanted) {
                    autoEnable(c); // after a reboot or update, bring the service back if the phone lets us
                    if (faulted || !responding(c, 6000)) warn(c);
                    else ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(1);
                }
            } catch (RuntimeException | LinkageError failure) {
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

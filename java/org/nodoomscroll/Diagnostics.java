package org.nodoomscroll;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import org.nodoomscroll.core.DiagnosticLog;
import org.nodoomscroll.core.DiagnosticLog.Event;

final class Diagnostics {
    private static DiagnosticLog log;

    private static DiagnosticLog log(Context context) {
        if (log == null) log = new DiagnosticLog(context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
                .getString("events", ""));
        return log;
    }

    static synchronized void record(Context context, Event event, Throwable failure) {
        try {
            DiagnosticLog events = log(context);
            if (events.record(System.currentTimeMillis(), event, failure)) {
                context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE).edit()
                        .putString("events", events.text()).apply();
            }
        } catch (RuntimeException ignored) { }
    }

    static synchronized String report(Context context) {
        String version = "unknown";
        try {
            version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        boolean enabled = Health.enabled(context);
        var status = Health.status.snapshot(SystemClock.elapsedRealtime(), enabled);
        return "NoDoomScroll diagnostic report\nApp: " + version
                + "\nAndroid API: " + Build.VERSION.SDK_INT
                + "\nDevice: " + Build.MANUFACTURER + " " + Build.MODEL
                + "\nAccessibility enabled: " + enabled
                + "\nService connected: " + status.connected()
                + "\nEnforcement: " + status.state()
                + "\nLast successful check age (ms): " + status.age()
                + "\nRecent events (UTC, max " + DiagnosticLog.LIMIT + "):\n" + log(context).text()
                + "\nNo screen content, app lists, schedules, or usage history included.";
    }
}

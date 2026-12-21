package org.nodoomscroll;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.provider.Settings.Global;
import android.telecom.TelecomManager;
import java.time.*;
import java.util.*;
import org.nodoomscroll.core.*;

/** The one engine in the :enforcement process. Synchronize on it for every use. */
final class Core {
    private static Core instance;

    static synchronized Core get(Context c) {
        if (instance == null) instance = new Core(c.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final Set<String> exempt;
    private String pruned = "";
    private String dialer;
    final Store store;
    final Engine engine;
    private final TrustedClock clock = new TrustedClock();

    private Core(Context c) {
        context = c;
        store = new Store(c);
        exempt = exempt();
        engine = new Engine(exempt);
        try {
            byte[] blob = store.load();
            if (blob != null) Codec.load(blob, engine, clock);
            // Android deletes a corrupt database; that must not silently turn protection off.
            else if (!backup().isEmpty()) throw new IllegalStateException("state lost");
        } catch (Exception x) {
            Diagnostics.record(context, DiagnosticLog.Event.STATE_LOAD_FAILED, x);
            engine.faulted = true;
            engine.settings = new org.nodoomscroll.core.Settings(true, lastKnown(), Collections.emptyMap(), 0, 0, 0);
        }
    }

    private Set<String> backup() {
        return context.getSharedPreferences("backup", Context.MODE_PRIVATE).getStringSet("apps", Collections.emptySet());
    }

    private Set<String> lastKnown() {
        Set<String> out = new HashSet<>(backup());
        try {
            out.addAll(store.lastApps());
        } catch (RuntimeException ignored) { }
        return out;
    }

    void refreshExempt() {
        Set<String> now = exempt();
        exempt.clear();
        exempt.addAll(now);
    }

    boolean isCallUi(String app) {
        return app != null && (app.equals(dialer) || app.equals("com.android.incallui")
                || app.equals("com.samsung.android.incallui") || app.equals("com.android.phone")
                || app.equals("com.android.server.telecom"));
    }

    private Set<String> exempt() {
        Set<String> out = new HashSet<>(Arrays.asList(context.getPackageName(), "com.android.systemui",
                "com.android.settings"));
        var home = context.getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
        if (home != null) out.add(home.activityInfo.packageName);
        TelecomManager telecom = (TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
        dialer = telecom == null ? null : telecom.getDefaultDialerPackage();
        if (dialer != null) out.add(dialer);
        out.add("com.android.incallui");
        out.add("com.samsung.android.incallui");
        out.add("com.android.phone");
        out.add("com.android.server.telecom");
        String keyboard = android.provider.Settings.Secure.getString(context.getContentResolver(), "default_input_method");
        if (keyboard != null) out.add(keyboard.split("/")[0]);
        return out;
    }

    private static String zone0() { return ZoneId.systemDefault().getId(); }

    /** Boot count is constant for the lifetime of this process. */
    private int bootCount = -1;

    int boot() {
        if (bootCount < 0) bootCount = Global.getInt(context.getContentResolver(), Global.BOOT_COUNT, 0);
        return bootCount;
    }

    /** A copy of the never-blockable packages, taken while holding this core's lock. */
    Set<String> exemptSnapshot() { return new HashSet<>(exempt); }

    Instant now() {
        Instant now = Instant.ofEpochMilli(clock.now(System.currentTimeMillis(), SystemClock.elapsedRealtime(),
                boot(), Global.getInt(context.getContentResolver(), Global.AUTO_TIME, 0) == 1));
        var prefs = context.getSharedPreferences("zone", Context.MODE_PRIVATE);
        String zone = ZoneId.systemDefault().getId(), old = prefs.getString("zone", zone0());
        if (!old.equals(zone)) {
            engine.zoneChanged(ZoneId.of(old), now);
            prefs.edit().putString("zone", zone).apply();
        } else if (!prefs.contains("zone")) {
            prefs.edit().putString("zone", zone).apply();
        }
        return now;
    }

    void save() {
        // Never overwrite damaged state with defaults.
        if (engine.faulted) return;
        try {
            store.save(Codec.save(engine, clock), engine.settings.apps());
        } catch (RuntimeException failure) {
            Diagnostics.record(context, DiagnosticLog.Event.STATE_SAVE_FAILED, failure);
            throw failure;
        }
        context.getSharedPreferences("backup", Context.MODE_PRIVATE).edit()
                .putStringSet("apps", engine.settings.on() || engine.isLocked(now(), ZoneId.systemDefault())
                        ? engine.settings.apps() : Collections.emptySet()).apply();
    }

    int blockedToday(String app) {
        return store.value(now().atZone(ZoneId.systemDefault()).toLocalDate().toString(), app, "blocked");
    }

    /** Sum of one metric (leave, blocked, sessions, ...) across all apps today. */
    int todayTotal(String metric) {
        return store.sum(now().atZone(ZoneId.systemDefault()).toLocalDate().toString(), metric);
    }

    /** Consecutive days ending today with no emergency session, bounded by activation and 90 days. */
    int emergencyFreeDays() {
        if (engine.activatedAt() == null) return 0;
        var zone = ZoneId.systemDefault();
        var today = now().atZone(zone).toLocalDate();
        var start = engine.activatedAt().atZone(zone).toLocalDate();
        if (!today.toString().equals(streakDay)) {
            // The streak ending yesterday only changes once a day, so it is cached per day.
            int limit = (int) Math.min(90, Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(start, today) + 1));
            streakBase = limit <= 1 ? 0 : Streaks.current(today.minusDays(1), limit - 1,
                    day -> store.sum(day.toString(), "sessions") == 0);
            streakDay = today.toString();
        }
        return store.sum(today.toString(), "sessions") == 0 ? streakBase + 1 : 0;
    }

    private String streakDay = "";
    private int streakBase;

    /** Records the time a protected or substitute app was opened, for "longest gap" facts. */
    void opened(String app) {
        try {
            long ts = now().toEpochMilli();
            store.open(ts, app);
            String day = now().atZone(ZoneId.systemDefault()).toLocalDate().toString();
            if (!day.equals(opensPruned)) {
                store.pruneOpens(ts - 90L * 86_400_000L);
                opensPruned = day;
            }
        } catch (RuntimeException failure) {
            Diagnostics.record(context, DiagnosticLog.Event.STATS_FAILED, failure);
        }
    }

    private String opensPruned = "";

    void count(String app, String metric, long add) {
        String day = now().atZone(ZoneId.systemDefault()).toLocalDate().toString();
        try {
            store.count(day, app, metric, add);
            if (!day.equals(pruned)) store.prune(day);
        } catch (RuntimeException failure) {
            Diagnostics.record(context, DiagnosticLog.Event.STATS_FAILED, failure);
            throw failure;
        }
        pruned = day;
    }
}

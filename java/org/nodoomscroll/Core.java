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

    private Set<String> exempt() {
        Set<String> out = new HashSet<>(Arrays.asList(context.getPackageName(), "com.android.systemui",
                "com.android.settings"));
        var home = context.getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
        if (home != null) out.add(home.activityInfo.packageName);
        TelecomManager telecom = (TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
        if (telecom != null && telecom.getDefaultDialerPackage() != null) out.add(telecom.getDefaultDialerPackage());
        String keyboard = android.provider.Settings.Secure.getString(context.getContentResolver(), "default_input_method");
        if (keyboard != null) out.add(keyboard.split("/")[0]);
        return out;
    }

    private static String zone0() { return ZoneId.systemDefault().getId(); }

    int boot() { return Global.getInt(context.getContentResolver(), Global.BOOT_COUNT, 0); }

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
                .putStringSet("apps", engine.settings.on() || engine.restrictedUntil(now()) != null
                        ? engine.settings.apps() : Collections.emptySet()).apply();
    }

    int blockedToday(String app) {
        return store.value(now().atZone(ZoneId.systemDefault()).toLocalDate().toString(), app, "blocked");
    }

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

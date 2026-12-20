package org.nodoomscroll;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import java.time.ZoneId;
import java.util.ArrayList;
import org.nodoomscroll.core.Settings;
import org.nodoomscroll.core.Window;
import org.nodoomscroll.core.DiagnosticLog.Event;
import android.os.SystemClock;

/** Non-exported: the UI process sends change requests and reads state. */
public class Bridge extends ContentProvider {
    @Override
    public Bundle call(String method, String arg, Bundle in) {
        try {
            return dispatch(method, arg, in);
        } catch (RuntimeException failure) {
            Diagnostics.record(getContext(), Event.REQUEST_FAILED, failure);
            throw failure;
        }
    }

    private Bundle dispatch(String method, String arg, Bundle in) {
        if (method.equals("health")) return health();
        if (method.equals("diagnostics")) {
            Bundle out = health();
            out.putString("report", Diagnostics.report(getContext()));
            return out;
        }
        Core core = Core.get(getContext());
        Bundle out = new Bundle();
        if (in == null) in = new Bundle();
        if (method.equals("apps")) loadApps(core, out);
        synchronized (core) {
            var engine = core.engine;
            var now = core.now(); // read once; each read costs a settings lookup
            String error = "";
            if ((method.equals("change") || method.equals("groupProtect")) && engine.faulted) {
                error = "Stored settings are damaged. Protection changes could not be saved.";
            } else if (method.equals("groups")) {
                try {
                    String groups = AppGroups.edit(prefs().getString("groups", "{}"), arg);
                    if (!prefs().edit().putString("groups", groups).commit()) throw new IllegalStateException("Could not save groups");
                } catch (IllegalArgumentException failure) {
                    error = failure.getMessage();
                }
            } else if (method.equals("groupProtect")) {
                try {
                    var members = AppGroups.decode(prefs().getString("groups", "{}")).get(arg);
                    if (members == null) throw new IllegalArgumentException("Group no longer exists");
                    engine.requestGroup(members, in.getInt("value") == 1, now);
                    core.save();
                } catch (IllegalArgumentException failure) {
                    error = failure.getMessage();
                }
            } else if (method.equals("theme")) {
                if (Appearance.valid(arg)) {
                    if (!prefs().edit().putString("theme", arg).commit()) throw new IllegalStateException("Could not save theme");
                } else error = "Unknown theme";
            } else if (method.equals("reminders")) {
                if (!prefs().edit().putBoolean("reminders", in.getInt("value", 1) == 1).commit())
                    throw new IllegalStateException("Could not save reminders");
            } else if (method.equals("change")) {
                try { // a refused change must come back as a message, not as a crash in the UI process
                    var kind = Settings.Kind.valueOf(arg);
                    Window w = kind == Settings.Kind.WINDOW ? new Window(in.getInt("start"),
                            in.getInt("end"), in.getInt("days"), in.getInt("enabled", 1) == 1) : null;
                    engine.request(new Settings.Change(kind, in.getString("app"), in.getInt("value"), w), now);
                    core.save();
                } catch (IllegalArgumentException x) {
                    error = String.valueOf(x.getMessage());
                }
            } else if (method.equals("restrict")) { // focus lock: tightening, so it applies at once and cannot be undone
                try {
                    engine.restrictFor(in.getInt("value"), now);
                    core.save();
                } catch (IllegalArgumentException x) {
                    error = String.valueOf(x.getMessage());
                }
            } else if (method.equals("stoic")) { // cosmetic preference: no delay, nothing to tighten or loosen
                prefs().edit().putBoolean("stoic", in.getInt("value", 1) == 1).apply();
            } else if (method.equals("cancel")) {
                engine.cancel(arg);
                core.save();
            } else if (method.equals("baseline") && prefs().getString("baseline", "").isEmpty()) { // arg: start or skip
                prefs().edit().putString("baseline", arg.equals("start")
                        ? now.toString() : "skipped").apply();
            } else if (method.equals("apps") || method.equals("stats")) {
                out.putStringArrayList("stats", core.store.rows());
            }
            out.putString("error", error);
            out.putString("theme", prefs().getString("theme", "dark"));
            out.putString("groupsJson", prefs().getString("groups", "{}"));
            out.putBoolean("reminders", prefs().getBoolean("reminders", true));
            var limits = new ArrayList<String>();
            for (var entry : engine.settings.limits().entrySet()) {
                limits.add(entry.getKey() + "\t" + entry.getValue() + "\t"
                        + engine.limitRemaining(entry.getKey(), now, ZoneId.systemDefault()));
            }
            out.putStringArrayList("appLimits", limits);
            var windows = new ArrayList<String>();
            for (var e : engine.settings.windows().entrySet()) {
                var w = e.getValue();
                windows.add(e.getKey() + "," + w.start() + "," + w.end() + "," + w.days() + "," + (w.enabled() ? 1 : 0));
            }
            out.putStringArrayList("windows", windows);
            out.putStringArrayList("pendingKeys", new ArrayList<>(engine.pending.keySet()));
            String began = prefs().getString("baseline", "");
            out.putString("baseline", began);
            if (began.startsWith("2"))
                out.putInt("baselineDay", 1 + (int) java.time.Duration.between(
                        java.time.Instant.parse(began), now).toDays());
            out.putBoolean("advanced", Health.advancedProtection(getContext()));
            out.putAll(health());
            out.putBoolean("protected", out.getBoolean("healthy")
                    && (engine.settings.on() || engine.restrictedUntil(now) != null)
                    && !engine.faulted && !out.getBoolean("advanced"));
            out.putBoolean("faulted", engine.faulted);
            out.putStringArrayList("selected", new ArrayList<>(engine.settings.apps()));
            out.putInt("remaining", engine.remaining(now, ZoneId.systemDefault()));
            out.putInt("pending", engine.pending.size());
            var zone = ZoneId.systemDefault();
            var clock = java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm");
            var waiting = new ArrayList<String>();
            for (String key : engine.pending.keySet())
                waiting.add(key + "\t" + clock.format(engine.pendingAt(key).atZone(zone)) + "\t"
                        + engine.pendingAt(key).getEpochSecond());
            out.putStringArrayList("pendingList", waiting);
            var here = now.atZone(zone);
            out.putInt("budget", engine.settings.budget());
            out.putInt("reset", engine.settings.reset());
            out.putInt("level", engine.settings.level());
            out.putBoolean("on", engine.settings.on());
            out.putBoolean("stoic", prefs().getBoolean("stoic", true));
            out.putInt("nowMinute", here.getHour() * 60 + here.getMinute());
            out.putString("today", here.toLocalDate().toString());
            out.putBoolean("enabled", Health.enabled(getContext()));
            var closes = engine.closesAt(now, zone);
            out.putString("closes", closes == null ? "" : clock.format(closes));
            // Deadlines as epoch seconds on trusted time, so the UI can count down without asking again.
            out.putLong("nowEpoch", now.getEpochSecond());
            out.putLong("closesEpoch", closes == null ? 0 : closes.atZone(zone).toEpochSecond());
            var lock = engine.restrictedUntil(now);
            out.putLong("restrictEnd", lock == null ? 0 : lock.getEpochSecond());
            var session = engine.sessionEndsAt(now, core.boot());
            out.putLong("sessionEnd", session == null ? 0 : session.getEpochSecond());
            var next = engine.nextOpen(now, zone);
            String opens = next == null ? "" : clock.format(next); // the UI counts down to it
            out.putString("next", opens);
            out.putLong("nextEpoch", next == null ? 0 : next.atZone(zone).toEpochSecond());
            var trial = engine.trialEnds();
            out.putLong("trialEpoch", trial != null && now.isBefore(trial) ? trial.getEpochSecond() : 0);
            out.putString("trial", trial != null && now.isBefore(trial) ? clock.format(trial.atZone(zone)) : "");
            out.putString("activated", trial == null ? ""
                    : trial.minus(java.time.Duration.ofHours(72)).atZone(zone).toLocalDate().toString());
            out.putBoolean("notifications", ((android.app.NotificationManager) getContext()
                    .getSystemService(Context.NOTIFICATION_SERVICE)).areNotificationsEnabled());
            StatusWidget.capture(getContext(), core);
        }
        return out;
    }

    private Bundle health() {
        long observed = SystemClock.elapsedRealtime();
        boolean enabled = Health.enabled(getContext());
        var status = Health.status.snapshot(observed, enabled);
        Bundle out = new Bundle();
        out.putBoolean("enabled", enabled);
        out.putBoolean("connected", status.connected());
        out.putBoolean("healthy", status.healthy());
        out.putString("serviceState", status.state());
        out.putLong("heartbeatAge", status.age());
        out.putLong("healthObserved", observed);
        return out;
    }

    private void loadApps(Core core, Bundle out) {
        var pm = getContext().getPackageManager();
        var list = new ArrayList<String>();
        for (var resolved : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            synchronized (core) {
                if (core.engine.isExempt(resolved.activityInfo.packageName)) continue;
            }
            list.add(resolved.activityInfo.packageName + "\t" + resolved.loadLabel(pm) + "\t" + icon(pm, resolved));
        }
        out.putStringArrayList("apps", list);
        var browsers = new ArrayList<String>();
        var web = new Intent(Intent.ACTION_VIEW, Uri.parse("https://"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        for (var resolved : pm.queryIntentActivities(web, android.content.pm.PackageManager.MATCH_ALL)) {
            synchronized (core) {
                if (core.engine.isExempt(resolved.activityInfo.packageName)) continue;
            }
            if (!browsers.contains(resolved.activityInfo.packageName)) browsers.add(resolved.activityInfo.packageName);
        }
        out.putStringArrayList("browsers", browsers);
    }

    /** Cached PNG in the shared cache directory, or empty. Written to a temp file first, so a crash cannot leave half an icon. */
    private String icon(android.content.pm.PackageManager pm, android.content.pm.ResolveInfo r) {
        var file = new java.io.File(getContext().getCacheDir(), r.activityInfo.packageName + ".png");
        if (file.length() > 0) return file.getPath();
        var temp = new java.io.File(file.getPath() + ".tmp");
        android.graphics.Bitmap bitmap = null;
        try (var stream = new java.io.FileOutputStream(temp)) {
            bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888);
            var drawable = r.loadIcon(pm);
            drawable.setBounds(0, 0, 96, 96);
            drawable.draw(new android.graphics.Canvas(bitmap));
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream);
        } catch (java.io.IOException | RuntimeException x) {
            temp.delete();
            return "";
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
        return temp.renameTo(file) ? file.getPath() : "";
    }

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences("setup", Context.MODE_PRIVATE);
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}

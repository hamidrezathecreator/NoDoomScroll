package org.nodoomscroll;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import java.time.ZoneId;
import java.util.ArrayList;
import org.nodoomscroll.core.Settings;
import org.nodoomscroll.core.Window;

/** Non-exported: the UI process sends change requests and reads state. */
public class Bridge extends ContentProvider {
    @Override
    public Bundle call(String method, String arg, Bundle in) {
        Core core = Core.get(getContext());
        Bundle out = new Bundle();
        if (in == null) in = new Bundle();
        synchronized (core) {
            var engine = core.engine;
            String error = "";
            if (method.equals("change") && !engine.faulted) {
                try { // a refused change must come back as a message, not as a crash in the UI process
                    var kind = Settings.Kind.valueOf(arg);
                    Window w = kind == Settings.Kind.WINDOW ? new Window(in.getInt("start"),
                            in.getInt("end"), in.getInt("days"), in.getInt("enabled", 1) == 1) : null;
                    engine.request(new Settings.Change(kind, in.getString("app"), in.getInt("value"), w), core.now());
                    core.save();
                } catch (IllegalArgumentException x) {
                    error = String.valueOf(x.getMessage());
                }
            } else if (method.equals("cancel")) {
                engine.cancel(arg);
                core.save();
            } else if (method.equals("baseline") && prefs().getString("baseline", "").isEmpty()) { // arg: start or skip
                prefs().edit().putString("baseline", arg.equals("start")
                        ? core.now().toString() : "skipped").apply();
            } else if (method.equals("apps")) { // the slow part, so only this call does it
                var pm = getContext().getPackageManager();
                var list = new ArrayList<String>();
                for (var r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER), 0))
                    if (!engine.isExempt(r.activityInfo.packageName)) list.add(r.activityInfo.packageName + "\t" + r.loadLabel(pm) + "\t" + icon(pm, r));
                out.putStringArrayList("apps", list);
                var browsers = new ArrayList<String>();
                // A URI without a host matches only apps that accept any web address, which is what a
                // browser does. A URI with a host also matches every app that claims links to one site.
                var web = new Intent(Intent.ACTION_VIEW, Uri.parse("https://"))
                        .addCategory(Intent.CATEGORY_BROWSABLE);
                for (var r : pm.queryIntentActivities(web, android.content.pm.PackageManager.MATCH_ALL))
                    if (!engine.isExempt(r.activityInfo.packageName) && !browsers.contains(r.activityInfo.packageName))
                        browsers.add(r.activityInfo.packageName);
                out.putStringArrayList("browsers", browsers);
                out.putStringArrayList("stats", core.store.rows()); // only the screens that need it ask
            } else if (method.equals("stats")) {
                out.putStringArrayList("stats", core.store.rows());
            }
            out.putString("error", error);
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
                        java.time.Instant.parse(began), core.now()).toDays());
            out.putBoolean("advanced", Health.advancedProtection(getContext()));
            out.putBoolean("protected", core.connected && engine.settings.on() && !engine.faulted);
            out.putBoolean("connected", core.connected);
            out.putBoolean("faulted", engine.faulted);
            out.putStringArrayList("selected", new ArrayList<>(engine.settings.apps()));
            out.putInt("remaining", engine.remaining(core.now(), ZoneId.systemDefault()));
            out.putInt("pending", engine.pending.size());
            var zone = ZoneId.systemDefault();
            var clock = java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm");
            var waiting = new ArrayList<String>();
            for (String key : engine.pending.keySet())
                waiting.add(key + "\t" + clock.format(engine.pendingAt(key).atZone(zone)));
            out.putStringArrayList("pendingList", waiting);
            var here = core.now().atZone(zone);
            out.putInt("budget", engine.settings.budget());
            out.putInt("reset", engine.settings.reset());
            out.putInt("level", engine.settings.level());
            out.putBoolean("on", engine.settings.on());
            out.putInt("nowMinute", here.getHour() * 60 + here.getMinute());
            out.putString("today", here.toLocalDate().toString());
            out.putBoolean("enabled", Health.enabled(getContext()));
            var closes = engine.closesAt(core.now(), zone);
            out.putString("closes", closes == null ? "" : clock.format(closes));
            var next = engine.nextOpen(core.now(), zone);
            String opens = "";
            if (next != null) {
                long m = java.time.Duration.between(here.toLocalDateTime(), next).toMinutes();
                opens = clock.format(next) + " (in " + (m >= 60 ? m / 60 + " h " : "") + m % 60 + " min)";
            }
            out.putString("next", opens);
            var trial = engine.trialEnds();
            out.putString("trial", trial != null && core.now().isBefore(trial) ? clock.format(trial.atZone(zone)) : "");
            out.putString("activated", trial == null ? ""
                    : trial.minus(java.time.Duration.ofHours(72)).atZone(zone).toLocalDate().toString());
            out.putBoolean("notifications", ((android.app.NotificationManager) getContext()
                    .getSystemService(Context.NOTIFICATION_SERVICE)).areNotificationsEnabled());
        }
        return out;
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

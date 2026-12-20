package org.nodoomscroll;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.SystemClock;
import android.widget.RemoteViews;

public class StatusWidget extends AppWidgetProvider {
    static void capture(Context context, Core core) {
        try {
            captureSnapshot(context, core);
        } catch (RuntimeException failure) {
            android.util.Log.w("NoDoomScroll", "Widget snapshot could not update", failure);
        }
    }

    private static void captureSnapshot(Context context, Core core) {
        if (AppWidgetManager.getInstance(context).getAppWidgetIds(new ComponentName(context, StatusWidget.class)).length == 0)
            return;
        var now = core.now();
        boolean healthy = Health.status.snapshot(SystemClock.elapsedRealtime(), Health.enabled(context)).healthy();
        boolean active = healthy && !core.engine.faulted && !Health.advancedProtection(context)
                && (core.engine.settings.on() || core.engine.restrictedUntil(now) != null);
        context.getSharedPreferences("widget", Context.MODE_PRIVATE).edit()
                .putBoolean("active", active).putLong("checked", SystemClock.elapsedRealtime())
                .putLong("wall", System.currentTimeMillis()).putInt("boot", core.boot())
                .putInt("remaining", core.engine.remaining(now, java.time.ZoneId.systemDefault())).apply();
        update(context);
    }

    private static int resource(Context context, String name, String type) {
        return context.getResources().getIdentifier(name, type, context.getPackageName());
    }

    static void update(Context context) {
        try {
            render(context);
        } catch (RuntimeException failure) {
            android.util.Log.w("NoDoomScroll", "Widget could not update", failure);
        }
    }

    private static void render(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, StatusWidget.class));
        if (ids.length == 0) return;
        var saved = context.getSharedPreferences("widget", Context.MODE_PRIVATE);
        boolean sameBoot = saved.getInt("boot", -1) == android.provider.Settings.Global.getInt(
                context.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 0);
        boolean known = saved.contains("checked") && sameBoot;
        boolean healthy = Health.status.snapshot(SystemClock.elapsedRealtime(), Health.enabled(context)).healthy();
        RemoteViews views = new RemoteViews(context.getPackageName(), resource(context, "nds_widget", "layout"));
        String title = known && healthy && saved.getBoolean("active", false)
                ? "Last check: protection active" : "Protection needs checking";
        views.setTextViewText(resource(context, "nds_widget_status", "id"), title);
        String checked = known ? java.time.Instant.ofEpochMilli(saved.getLong("wall", 0))
                .atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm"))
                : "Not checked since restart";
        views.setTextViewText(resource(context, "nds_widget_detail", "id"), checked + (known
                ? " · Emergency budget: " + saved.getInt("remaining", 0) + " min at check" : ""));
        views.setChronometer(resource(context, "nds_widget_age", "id"),
                known ? saved.getLong("checked", SystemClock.elapsedRealtime()) : SystemClock.elapsedRealtime(),
                "Check age: %s", known);
        views.setInt(resource(context, "nds_widget_root", "id"), "setBackgroundColor", Color.parseColor(Appearance.color(context, 1)));
        for (String name : new String[] {"nds_widget_status", "nds_widget_detail", "nds_widget_age", "nds_widget_open"}) {
            views.setTextColor(resource(context, name, "id"), Color.parseColor(Appearance.color(context, 3)));
        }
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (launch != null) views.setOnClickPendingIntent(resource(context, "nds_widget_root", "id"),
                PendingIntent.getActivity(context, 20, launch, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        manager.updateAppWidget(ids, views);
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) { update(context); }
}

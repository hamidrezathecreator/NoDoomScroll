package org.nodoomscroll;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.nodoomscroll.core.Engine.Decision;

/** Home-screen widget: window state and countdown, emergency minutes ring, and today's wins. */
public class StatusWidget extends AppWidgetProvider {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("EEE HH:mm");
    private static final long DAY_MS = 86_400_000L;
    private static final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor(
            task -> new Thread(task, "NoDoomScroll-widget"));
    private static final java.util.concurrent.atomic.AtomicBoolean renderQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean refreshQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean captureQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private static long capturedAt;
    private static org.nodoomscroll.core.Settings capturedSettings;

    /** Called with the engine lock held (service check or state request). Stores a snapshot and renders it. */
    static void capture(Context context, Core core) {
        long elapsed = SystemClock.elapsedRealtime();
        if (capturedSettings == core.engine.settings && elapsed - capturedAt < 15_000) return;
        try {
            captureSnapshot(context, core);
            capturedAt = elapsed;
            capturedSettings = core.engine.settings;
            update(context);
        } catch (Throwable failure) {
            android.util.Log.w("NoDoomScroll", "Widget snapshot could not update", failure);
        }
    }

    /** Refreshes the widget off the request thread so state replies are never delayed by it. */
    static void captureLater(Context context) {
        if (!captureQueued.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        try {
            worker.execute(() -> {
                captureQueued.set(false);
                try {
                    Core core = Core.get(app);
                    synchronized (core) { capture(app, core); }
                } catch (Throwable failure) {
                    android.util.Log.w("NoDoomScroll", "Widget capture could not complete", failure);
                }
            });
        } catch (RuntimeException failure) {
            captureQueued.set(false);
            android.util.Log.w("NoDoomScroll", "Widget capture could not queue", failure);
        }
    }

    private static void captureSnapshot(Context context, Core core) {
        if (AppWidgetManager.getInstance(context).getAppWidgetIds(new ComponentName(context, StatusWidget.class)).length == 0)
            return;
        var zone = ZoneId.systemDefault();
        var engine = core.engine;
        var now = core.now();
        long elapsed = SystemClock.elapsedRealtime();
        boolean healthy = Health.status.snapshot(elapsed, Health.enabled(context)).healthy();
        boolean active = healthy && !engine.faulted && !Health.advancedProtection(context)
                && (engine.settings.on() || engine.isLocked(now, zone));
        String kind = "off", label = "Protection off", when = "", at = "", reward = "";
        long deadlineWall = 0, deadlineElapsed = 0;
        if (active) {
            Instant lock = engine.isLocked(now, zone) ? engine.lockEnd(now, zone) : null;
            if (lock != null) {
                kind = "locked";
                label = "Focus lock";
                if (lock == Instant.MAX) {
                    at = "Until you turn it off";
                } else {
                    when = "Unlocks in";
                    deadlineWall = lock.toEpochMilli();
                    at = CLOCK.format(lock.atZone(zone));
                }
            } else {
                int total = engine.settings.apps().size(), open = 0;
                for (String app : engine.settings.apps()) {
                    Decision d = engine.decide(app, now, zone, core.boot());
                    if (d == Decision.ALLOWED_SCHEDULED || d == Decision.ALLOWED_EMERGENCY) open++;
                }
                if (open == 0) {
                    kind = "blocked";
                    label = "Blocked";
                    LocalDateTime next = engine.nextOpen(now, zone);
                    if (next != null) {
                        when = "Opens in";
                        deadlineWall = next.atZone(zone).toInstant().toEpochMilli();
                        at = appName(context, engine.nextApp(now, zone)) + CLOCK.format(next);
                    }
                } else {
                    kind = open == total ? "open" : "partial";
                    label = open == total ? "Open now" : "Partly open";
                    LocalDateTime closes = engine.closesAt(now, zone);
                    if (closes != null) {
                        when = "Closes in";
                        deadlineWall = closes.atZone(zone).toInstant().toEpochMilli();
                        at = appName(context, engine.closesApp()) + CLOCK.format(closes);
                    }
                }
            }
            if (deadlineWall > 0) deadlineElapsed = elapsed + Math.max(0, deadlineWall - now.toEpochMilli());
            int leave = core.todayTotal("leave");
            int sessions = core.todayTotal("sessions");
            int streak = core.emergencyFreeDays();
            if (sessions == 0 && streak > 0)
                reward = "\u2713 " + streak + (streak == 1 ? " day" : " days") + " emergency-free";
            else if (leave > 0) reward = "\u2713 You walked away " + leave + "\u00D7 today";
            else reward = "\u2713 Protected today";
        }
        int remaining = engine.remaining(now, zone);
        int budget = engine.settings.budget();
        var poolText = new StringBuilder();
        for (var pool : engine.settings.pools().values()) {
            if (poolText.length() > 0) poolText.append(" \u00B7 ");
            poolText.append(pool.name()).append(" ").append(engine.remainingPool(pool.name(), now, zone)).append(" min");
        }
        context.getSharedPreferences("widget", Context.MODE_PRIVATE).edit()
                .putBoolean("protected", active).putString("kind", kind).putString("label", label)
                .putString("when", when).putString("at", at).putLong("deadlineWall", deadlineWall)
                .putLong("deadlineElapsed", deadlineElapsed).putInt("boot", core.boot())
                .putInt("remaining", remaining).putInt("total", budget)
                .putString("pools", poolText.toString()).putString("reward", reward).apply();
    }

    /** "Instagram - " or "" for shared schedules. */
    private static String appName(Context context, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        try {
            var pm = context.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)) + " \u00B7 ";
        } catch (Exception x) {
            return "";
        }
    }

    private static int resource(Context context, String name, String type) {
        return context.getResources().getIdentifier(name, type, context.getPackageName());
    }

    private static int color(Context context, int token) {
        return Color.parseColor(Appearance.color(context, token));
    }

    static void update(Context context) {
        if (!renderQueued.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        worker.execute(() -> {
            renderQueued.set(false);
            try {
                render(app);
            } catch (Throwable failure) {
                android.util.Log.w("NoDoomScroll", "Widget could not update", failure);
            }
        });
    }

    private static void render(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, StatusWidget.class));
        if (ids.length == 0) return;
        SharedPreferences saved = context.getSharedPreferences("widget", Context.MODE_PRIVATE);
        long elapsed = SystemClock.elapsedRealtime();
        boolean healthy = Health.status.snapshot(elapsed, Health.enabled(context)).healthy();
        boolean active = healthy && saved.getBoolean("protected", false);
        String theme = context.getSharedPreferences("setup", Context.MODE_PRIVATE).getString("theme", "dark");
        if (!Appearance.valid(theme)) theme = "dark";
        String kind = saved.getString("kind", "off");
        int text = color(context, 3), muted = color(context, 4), accent = color(context, 5), success = color(context, 7),
                warning = color(context, 8), error = color(context, 9), raised = color(context, 2);
        RemoteViews views = new RemoteViews(context.getPackageName(), resource(context, "nds_widget", "layout"));
        views.setInt(resource(context, "nds_widget_root", "id"), "setBackgroundResource",
                resource(context, "nds_widget_bg_" + theme, "drawable"));
        views.setTextViewText(resource(context, "nds_widget_title", "id"), "NoDoomScroll");
        views.setTextColor(resource(context, "nds_widget_title", "id"), muted);
        int statusId = resource(context, "nds_widget_status", "id");
        views.setTextViewText(statusId, active ? "\u25CF Protected" : "\u25B2 Not protected");
        views.setTextColor(statusId, active ? success : error);

        int windowId = resource(context, "nds_widget_window", "id");
        int whenId = resource(context, "nds_widget_when", "id");
        int timerId = resource(context, "nds_widget_timer", "id");
        int atId = resource(context, "nds_widget_at", "id");
        boolean sameBoot = saved.getInt("boot", -1) == android.provider.Settings.Global.getInt(
                context.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 0);
        long deadlineElapsed = saved.getLong("deadlineElapsed", 0);
        long remaining = deadlineElapsed - elapsed;
        String at = saved.getString("at", "");
        boolean live = active && sameBoot && deadlineElapsed > 0 && remaining > 0 && remaining <= DAY_MS;
        if (active) {
            views.setTextViewText(windowId, saved.getString("label", "Blocked"));
            views.setTextColor(windowId, text);
            views.setTextViewText(whenId, saved.getString("when", ""));
            views.setTextColor(whenId, muted);
            if (live) {
                views.setViewVisibility(timerId, View.VISIBLE);
                views.setChronometer(timerId, deadlineElapsed, null, true);
                views.setChronometerCountDown(timerId, true);
                views.setTextColor(timerId, "locked".equals(kind) ? warning
                        : ("open".equals(kind) || "partial".equals(kind)) ? success : text);
                views.setTextViewText(atId, at);
            } else {
                views.setViewVisibility(timerId, View.GONE);
                String staticText = deadlineElapsed > 0 && sameBoot
                        ? (remaining > 0 ? "in " + duration(remaining) + (at.isEmpty() ? "" : " \u00B7 " + at) : "")
                        : at;
                views.setTextViewText(atId, staticText);
            }
            views.setTextColor(atId, muted);
        } else {
            views.setTextViewText(windowId, "Protection off");
            views.setTextColor(windowId, muted);
            views.setTextViewText(whenId, "");
            views.setViewVisibility(timerId, View.GONE);
            views.setTextViewText(atId, "Open NoDoomScroll");
            views.setTextColor(atId, muted);
        }
        int remainingMin = saved.getInt("remaining", 0), total = saved.getInt("total", 0);
        float fraction = total > 0 ? Math.max(0f, Math.min(1f, remainingMin / (float) total)) : 0f;
        int ringPx = Math.min(200, Math.round(76 * context.getResources().getDisplayMetrics().density));
        views.setImageViewBitmap(resource(context, "nds_widget_ring", "id"),
                ringBitmap(ringPx, fraction, raised, active ? accent : muted));
        int budgetId = resource(context, "nds_widget_budget", "id");
        views.setTextViewText(budgetId, String.valueOf(remainingMin));
        views.setTextColor(budgetId, active ? text : muted);
        int budgetLabelId = resource(context, "nds_widget_budget_label", "id");
        views.setTextViewText(budgetLabelId, total == 0 ? "no emergency" : "min left");
        views.setTextColor(budgetLabelId, muted);
        int poolsId = resource(context, "nds_widget_pools", "id");
        String pools = saved.getString("pools", "");
        views.setTextViewText(poolsId, pools);
        views.setTextColor(poolsId, muted);
        views.setViewVisibility(poolsId, pools == null || pools.isEmpty() ? View.GONE : View.VISIBLE);
        int rewardId = resource(context, "nds_widget_reward", "id");
        String reward = active ? saved.getString("reward", "") : "";
        views.setTextViewText(rewardId, reward);
        views.setTextColor(rewardId, success);
        views.setViewVisibility(rewardId, reward == null || reward.isEmpty() ? View.GONE : View.VISIBLE);
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (launch != null) views.setOnClickPendingIntent(resource(context, "nds_widget_root", "id"),
                PendingIntent.getActivity(context, 20, launch, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        manager.updateAppWidget(ids, views);
    }

    /** Compact remaining time for deadlines more than a day away or after a reboot. */
    private static String duration(long ms) {
        long s = Math.max(1, ms / 1000);
        long d = s / 86400, h = s % 86400 / 3600, m = s % 3600 / 60;
        if (d > 0) return d + "d " + h + "h";
        if (h > 0) return h + "h " + m + "m";
        return Math.max(1, m) + "m";
    }

    /** Ring showing the fraction of emergency minutes left. Kept small so the RemoteViews bitmap stays light. */
    private static Bitmap ringBitmap(int size, float fraction, int track, int accent) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        float stroke = size * 0.085f;
        float radius = (size - stroke) / 2f;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(track);
        canvas.drawCircle(size / 2f, size / 2f, radius, paint);
        if (fraction > 0f) {
            paint.setColor(accent);
            canvas.drawArc(new RectF(stroke / 2f, stroke / 2f, size - stroke / 2f, size - stroke / 2f),
                    -90f, 360f * fraction, false, paint);
        }
        return bmp;
    }

    private void refresh(Context context) {
        update(context);
        if (!refreshQueued.compareAndSet(false, true)) return;
        PendingResult pending = goAsync();
        var finished = new java.util.concurrent.atomic.AtomicBoolean();
        android.os.Handler deadline = new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable finish = () -> { if (finished.compareAndSet(false, true)) pending.finish(); };
        deadline.postDelayed(finish, 8000);
        Context app = context.getApplicationContext();
        worker.execute(() -> {
            try {
                Core core = Core.get(app);
                synchronized (core) { captureSnapshot(app, core); }
                render(app);
            } catch (Throwable failure) {
                android.util.Log.w("NoDoomScroll", "Widget refresh could not complete", failure);
            } finally {
                refreshQueued.set(false);
                deadline.removeCallbacks(finish);
                finish.run();
            }
        });
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) { refresh(context); }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        refresh(context);
    }

    @Override public void onEnabled(Context context) { update(context); }
}

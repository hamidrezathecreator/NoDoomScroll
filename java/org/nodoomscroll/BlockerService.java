package org.nodoomscroll;

import android.accessibilityservice.AccessibilityService;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import java.time.*;
import java.util.*;
import org.nodoomscroll.core.Engine.Decision;
import org.nodoomscroll.core.Gate;
import org.nodoomscroll.core.DiagnosticLog.Event;

public class BlockerService extends AccessibilityService {
    /** Recorded next to protected apps so shifted use is visible (spec 6A). Never blocked for it. */
    private static final Set<String> SUBSTITUTES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("com.google.android.youtube",
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.instagram.android",
            "com.facebook.katana", "com.snapchat.android", "com.twitter.android", "com.reddit.frontpage",
            "com.android.chrome", "org.mozilla.firefox", "com.sec.android.app.sbrowser",
            "com.brave.browser", "com.microsoft.emmx", "com.opera.browser")));
    private long lastExempt;
    private HandlerThread enforcementThread;
    private Handler handler;
    private HandlerThread windowThread;
    private Handler windowHandler;
    private final java.util.concurrent.ConcurrentHashMap<Integer, String> windowPackages = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile WindowSnapshot windowSnapshot;
    private record WindowSnapshot(Set<String> visible, String pipApp, Rect pipBounds, String focused, long observed) { }
    private volatile boolean running;
    private volatile long session;
    /** One window read at a time. It reopens by itself if a read is lost, so enforcement cannot go quiet. */
    private final Gate windowGate = new Gate(10_000);
    private volatile long connectedAt;
    /** The connected service, so a health check can ask it for a fresh look. Null while disconnected. */
    private static volatile BlockerService live;
    private Core core;
    private LinearLayout overlay, actions;
    private TextView info, countdown, facts;
    private final Quotes quotes = new Quotes();
    private View pipCover;
    private String blocked, foreground;
    private long since, lastSave, waitEnd;
    private long usageSince = -1, widgetUpdated;
    private final Set<String> usageApps = new HashSet<>();
    private final org.nodoomscroll.core.SessionReminder reminders = new org.nodoomscroll.core.SessionReminder();
    private String overlayTheme;
    private Decision overlayDecision;
    private boolean requesting;
    private boolean cooldownShown;
    private Typeface regularFace, semiBoldFace;

    /**
     * One loop per connection. A loop left over from an earlier connection ends itself the first time
     * it runs, so reconnecting never leaves two loops evaluating side by side.
     */
    private final class Tick implements Runnable {
        private final long token;

        Tick(long token) {
            this.token = token;
        }

        @Override
        public void run() {
            if (!running || !Health.status.current(token)) return;
            handler.postDelayed(this, 1000);
            safely(() -> {
                if (core == null) core = Core.get(BlockerService.this);
                if (!running || !Health.status.current(token)) return;
                // The check runs when the window read finishes. Only while a read is still in flight is
                // the last snapshot checked here, so one left over from before a sleep is never judged.
                if (!requestWindows()) check(token);
            });
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        enforcementThread = new HandlerThread("NoDoomScroll-enforcement");
        enforcementThread.start();
        handler = new Handler(enforcementThread.getLooper());
        windowThread = new HandlerThread("NoDoomScroll-windows");
        windowThread.start();
        windowHandler = new Handler(windowThread.getLooper());
    }

    @Override
    protected void onServiceConnected() {
        // An exception out of any callback here gets the service dropped by Android, so none may escape.
        try {
            super.onServiceConnected();
            // A second connection on the same instance replaces the first instead of being ignored.
            // Its new session number ends every loop and read of the old one.
            windowGate.reset();
            windowSnapshot = null;
            windowPackages.clear();
            long now = SystemClock.elapsedRealtime();
            connectedAt = now;
            long token = Health.status.connect(now);
            session = token;
            running = true;
            live = this;
            handler.post(() -> {
                Diagnostics.record(this, Event.CONNECTED, null);
                safely(() -> Health.connected(this));
            });
            handler.post(new Tick(token));
        } catch (RuntimeException failure) {
            Diagnostics.record(this, Event.EVALUATION_FAILED, failure);
            android.util.Log.e("NoDoomScroll", "service connect failed", failure);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && event.getPackageName() != null && event.getWindowId() >= 0)
                windowPackages.put(event.getWindowId(), event.getPackageName().toString());
            requestWindows();
        } catch (RuntimeException failure) {
            Diagnostics.record(this, Event.EVALUATION_FAILED, failure);
        }
    }

    /**
     * Android calls this when something else takes over feedback. The connection is intact, so it is
     * neither a failure nor a reason to uncover a blocked app. The windows are simply read again.
     */
    @Override
    public void onInterrupt() {
        handler.post(() -> {
            Diagnostics.record(this, Event.INTERRUPTED, null);
            requestWindows();
        });
    }

    /** Asks the connected service, if any, to read the windows again now. */
    static void refresh() {
        BlockerService service = live;
        if (service == null) return;
        try {
            service.requestWindows();
        } catch (RuntimeException ignored) { }
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        try {
            stop(false);
        } catch (RuntimeException failure) {
            android.util.Log.e("NoDoomScroll", "unbind cleanup failed", failure);
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        try {
            stop(true);
        } catch (RuntimeException failure) {
            android.util.Log.e("NoDoomScroll", "destroy cleanup failed", failure);
        }
        super.onDestroy();
    }

    private void stop(boolean destroy) {
        running = false;
        long stopped = session;
        Health.status.disconnect(stopped);
        if (live == this) live = null;
        windowGate.reset();
        windowSnapshot = null;
        windowPackages.clear();
        windowHandler.removeCallbacksAndMessages(null);
        handler.removeCallbacksAndMessages(null);
        handler.post(() -> {
            try {
                if (!Health.status.latest(stopped) || running) return;
                StatusWidget.update(this);
                if (stopped > 0) Diagnostics.record(this, Event.DISCONNECTED, null);
                if (core != null) {
                    synchronized (core) {
                        if (Health.status.latest(stopped)) safely(this::cancelWait);
                        safely(() -> accountUsage(core.now()));
                        usageApps.clear();
                        safely(() -> track(null));
                        safely(core::save);
                        if (Health.status.latest(stopped) && !running && core.engine.settings.on()) {
                            safely(() -> Health.warn(this));
                        }
                    }
                }
            } catch (RuntimeException | LinkageError failure) { // uncaught here would end the whole process
                android.util.Log.e("NoDoomScroll", "disconnect cleanup failed", failure);
            } finally {
                if (Health.status.latest(stopped) && !running) {
                    hide();
                    removePip();
                }
                if (destroy) {
                    enforcementThread.quitSafely();
                    windowThread.quitSafely();
                }
            }
        });
    }

    private void check(long token) {
        if (!running || !Health.status.current(token)) return;
        // Right after connecting the first window read is still on its way. That is starting up, not a failure.
        if (windowSnapshot == null && SystemClock.elapsedRealtime() - connectedAt < 3000) return;
        try {
            if (evaluate()) {
                if (Health.status.succeeded(token, SystemClock.elapsedRealtime())) {
                    Diagnostics.record(this, Event.RECOVERED, null);
                    safely(() -> Health.connected(this));
                }
                if (SystemClock.elapsedRealtime() - widgetUpdated >= 15_000) {
                    synchronized (core) { StatusWidget.capture(this, core); }
                    widgetUpdated = SystemClock.elapsedRealtime();
                }
            } else if (running && Health.status.current(token)) {
                Health.status.failed(token);
                Diagnostics.record(this, Event.WINDOWS_UNAVAILABLE, null);
            }
        } catch (RuntimeException | LinkageError failure) {
            Health.status.failed(token);
            Diagnostics.record(this, Event.EVALUATION_FAILED, failure);
            android.util.Log.e("NoDoomScroll", "enforcement check failed", failure);
        }
    }

    private void safely(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | LinkageError x) { // the message only; never screen content
            Health.status.failed(session);
            Diagnostics.record(this, Event.EVALUATION_FAILED, x);
            android.util.Log.e("NoDoomScroll", "enforcement step failed", x);
        }
    }

    private boolean evaluate() {
        synchronized (core) {
            try {
                WindowNotify.sync(this, core, core.now());
            } catch (RuntimeException failure) {
                android.util.Log.w("NoDoomScroll", "Window reminder could not update", failure);
            }
        }
        if (!getSystemService(PowerManager.class).isInteractive()) {
            synchronized (core) {
                accountUsage(core.now());
                boolean used = !usageApps.isEmpty();
                usageApps.clear();
                cancelWait();
                hide(); // rebuilt on wake if still blocked
                removePip();
                track(null);
                if (used) core.save();
                return true;
            }
        }
        WindowSnapshot snapshot = windowSnapshot;
        if (snapshot == null || SystemClock.elapsedRealtime() - snapshot.observed() > 5000) {
            synchronized (core) {
                accountUsage(core.now());
                usageApps.clear();
                cancelWait();
                hide();
                removePip();
                track(null);
            }
            return false;
        }
        Set<String> visible = new LinkedHashSet<>(snapshot.visible());
        String pipApp = snapshot.pipApp();
        Rect pipBounds = snapshot.pipBounds();
        if (!running) return false;
        synchronized (core) {
            Instant now = core.now();
            accountUsage(now);
            boolean accrued = !usageApps.isEmpty();
            usageApps.clear();
            if (SystemClock.elapsedRealtime() - lastExempt > 30_000) {
                core.refreshExempt();
                lastExempt = SystemClock.elapsedRealtime();
            }
            if (core.isCallUi(snapshot.focused())) {
                usageApps.clear();
                cancelWait();
                hide();
                removePip();
                track(null);
                return true;
            }
            coverPip(pipApp, pipBounds);
            // Our overlay can hide the blocked window from the list.
            if (visible.isEmpty() && blocked != null) visible.add(blocked);
            if (visible.isEmpty()) {
                track(null);
                return true;
            }

            String target = null, shown = null;
            Decision why = null;
            for (String app : visible) {
                Decision d = core.engine.decide(app, now, ZoneId.systemDefault(), core.boot());
                if (core.engine.settings.apps().contains(app)
                        || (SUBSTITUTES.contains(app) && !core.engine.isExempt(app))) shown = app;
                if (isBlocked(d)) {
                    target = app;
                    why = d;
                } else if (core.engine.settings.apps().contains(app)) {
                    usageApps.add(app);
                    remind(app, now);
                }
            }
            if (pipApp != null && !isBlocked(core.engine.decide(pipApp, now, ZoneId.systemDefault(), core.boot()))
                    && core.engine.settings.apps().contains(pipApp)) {
                usageApps.add(pipApp);
                remind(pipApp, now);
            }
            if (target != null) usageApps.clear();
            track(target == null ? shown : null);
            boolean cooling = why == Decision.BLOCKED_OUTSIDE_WINDOW && core.engine.cooldownRemaining(now) > 0;
            if (target == null) {
                cancelWait();
                hide();
            } else if (!target.equals(blocked) || why != overlayDecision || cooling != cooldownShown
                    || !Objects.equals(overlayTheme,
                    getSharedPreferences("setup", MODE_PRIVATE).getString("theme", "dark"))) {
                cancelWait();
                hide();
                show(target, why);
            } else {
                refreshCountdown();
            }
            EmergencyNotify.sync(this, core, target, why, now);
            // A wait started from the notification shows on the block screen too.
            if (target != null && target.equals(blocked) && waitEnd == 0 && target.equals(core.engine.waitingApp())
                    && core.engine.waitEndElapsed() > 0) {
                waitEnd = core.engine.waitEndElapsed();
                requesting = true;
                if (actions != null) actions.removeAllViews();
            }
            if (target != null && target.equals(blocked) && waitEnd > 0) {
                long left = (waitEnd - SystemClock.elapsedRealtime() + 999) / 1000;
                if (left > 0) info.setText(String.format(Locale.getDefault(), "Wait %d:%02d", left / 60, left % 60));
                else offerDurations();
            } else if (target != null && target.equals(blocked) && cooldownShown) {
                int left = core.engine.cooldownRemaining(now);
                if (left > 0 && info != null)
                    info.setText(String.format(Locale.getDefault(), "Emergency access in %d:%02d", left / 60, left % 60));
            }
            if ((why == Decision.BLOCKED_APP_LIMIT && accrued)
                    || SystemClock.elapsedRealtime() - lastSave > (usageApps.isEmpty() ? 30_000 : 5000)) {
                core.save();
                lastSave = SystemClock.elapsedRealtime();
            }
            return true;
        }
    }

    /** Queues a window read unless one is already in progress. True if one was queued. */
    private boolean requestWindows() {
        if (!running) return false;
        long ticket = windowGate.enter(SystemClock.elapsedRealtime());
        if (ticket == 0) return false;
        long token = session;
        boolean queued = windowHandler.postDelayed(() -> {
            try {
                Set<String> visible = new LinkedHashSet<>();
                Set<Integer> present = new HashSet<>();
                String pipApp = null, focused = null;
                Rect bounds = new Rect();
                List<AccessibilityWindowInfo> windows = getWindows();
                try {
                    for (AccessibilityWindowInfo window : windows) {
                        int type = window.getType();
                        if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                                || type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                        present.add(window.getId());
                        String name = windowPackages.get(window.getId());
                        if (name == null) {
                            AccessibilityNodeInfo root = window.getRoot();
                            if (root == null) continue;
                            try {
                                CharSequence packageName = root.getPackageName();
                                if (packageName != null) name = packageName.toString();
                            } finally {
                                root.recycle();
                            }
                        }
                        if (name == null) continue;
                        if (window.isFocused()) focused = name;
                        if (type != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                        if (window.isInPictureInPictureMode()) {
                            pipApp = name;
                            window.getBoundsInScreen(bounds);
                        } else visible.add(name);
                    }
                } finally {
                    for (AccessibilityWindowInfo window : windows) window.recycle();
                }
                windowPackages.keySet().retainAll(present);
                if (running && Health.status.current(token)) {
                    windowSnapshot = new WindowSnapshot(visible, pipApp, bounds, focused, SystemClock.elapsedRealtime());
                    handler.post(() -> {
                        if (core != null) safely(() -> check(token));
                    });
                }
            } catch (RuntimeException | LinkageError failure) {
                if (Health.status.current(token)) {
                    windowSnapshot = null;
                    Health.status.failed(token);
                }
                Diagnostics.record(this, Event.WINDOWS_UNAVAILABLE, failure);
            } finally {
                windowGate.leave(ticket);
            }
        }, 100);
        if (!queued) windowGate.leave(ticket); // the thread is stopping
        return queued;
    }

    private void coverPip(String app, Rect r) {
        Decision d = app == null ? null
                : core.engine.decide(app, core.now(), ZoneId.systemDefault(), core.boot());
        WindowManager wm = getSystemService(WindowManager.class);
        if (!isBlocked(d)) {
            removePip();
            return;
        }
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(r.width(), r.height(), r.left, r.top,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.OPAQUE);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        if (pipCover == null) {
            View cover = new View(this);
            cover.setBackgroundColor(Color.BLACK);
            try {
                wm.addView(cover, p);
                pipCover = cover;
            } catch (RuntimeException failure) {
                Diagnostics.record(this, Event.PIP_FAILED, failure);
                performGlobalAction(GLOBAL_ACTION_HOME);
                throw failure;
            }
        } else {
            try {
                wm.updateViewLayout(pipCover, p);
            } catch (RuntimeException failure) {
                removePip();
                Diagnostics.record(this, Event.PIP_FAILED, failure);
                performGlobalAction(GLOBAL_ACTION_HOME);
                throw failure;
            }
        }
    }

    private static boolean isBlocked(Decision decision) {
        return decision == Decision.BLOCKED_OUTSIDE_WINDOW || decision == Decision.BLOCKED_BUDGET_EXHAUSTED
                || decision == Decision.BLOCKED_APP_LIMIT;
    }

    private void accountUsage(Instant now) {
        long elapsed = SystemClock.elapsedRealtime();
        if (usageSince >= 0) {
            long millis = Math.max(0, Math.min(2000, elapsed - usageSince));
            for (String app : usageApps) core.engine.recordUsage(app, millis, now, ZoneId.systemDefault());
        }
        usageSince = elapsed;
    }

    private void remind(String app, Instant now) {
        if (!getSharedPreferences("setup", MODE_PRIVATE).getBoolean("reminders", true)) return;
        Instant end = core.engine.accessEndsAt(app, now, ZoneId.systemDefault(), core.boot());
        if (!reminders.shouldRemind(app, now, end)) return;
        try {
            var zone = ZoneId.systemDefault();
            var closes = core.engine.closesAt(app, now, zone);
            if (core.engine.decide(app, now, zone, core.boot()) != Decision.ALLOWED_SCHEDULED
                    || closes == null || end.isBefore(closes.atZone(zone).toInstant().minusSeconds(5)))
                WindowNotify.post(this, "Access is ending soon", "Less than a minute left. Time to wrap up.");
        } catch (RuntimeException failure) {
            android.util.Log.w("NoDoomScroll", "Reminder notification could not display", failure);
        }
        long token = session;
        new Handler(Looper.getMainLooper()).post(() -> {
            try { // this runs on the main thread: an exception here would end the process and the connection
                if (running && Health.status.current(token)) Toast.makeText(this,
                        "Access ends in under a minute. Time to wrap up.", Toast.LENGTH_LONG).show();
            } catch (RuntimeException failure) {
                android.util.Log.w("NoDoomScroll", "Reminder toast could not display", failure);
            }
        });
    }

    private void removePip() {
        View cover = pipCover;
        pipCover = null;
        if (cover == null) return;
        try {
            getSystemService(WindowManager.class).removeView(cover);
        } catch (RuntimeException ignored) { } // already gone
    }

    /** Openings and foreground time of protected apps that are not blocked. */
    private void track(String app) {
        long t = SystemClock.elapsedRealtime();
        if (Objects.equals(app, foreground)) {
            if (app != null && t - since >= 5000) { core.count(app, "millis", t - since); since = t; }
            return;
        }
        if (foreground != null) core.count(foreground, "millis", t - since);
        if (app != null) { core.count(app, "opens", 1); core.opened(app); }
        foreground = app;
        since = t;
    }

    /**
     * Builds the block screen and attaches it. Nothing is recorded as blocked until it is on screen, and
     * if it cannot be attached the user is sent Home, so a failure never leaves the app usable and
     * never leaves this class thinking a screen exists.
     */
    private void show(String app, Decision why) {
        LinearLayout view;
        try {
            view = build(app, why);
            getSystemService(WindowManager.class).addView(view, new WindowManager.LayoutParams(-1, -1,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.OPAQUE));
        } catch (RuntimeException x) {
            Diagnostics.record(this, Event.OVERLAY_FAILED, x);
            android.util.Log.e("NoDoomScroll", "block screen failed", x);
            overlay = null;
            info = null;
            countdown = null;
            facts = null;
            actions = null;
            blocked = null;
            performGlobalAction(GLOBAL_ACTION_HOME);
            throw x;
        }
        overlay = view;
        overlayDecision = why;
        overlayTheme = getSharedPreferences("setup", MODE_PRIVATE).getString("theme", "dark");
        blocked = app;
        core.count(app, "blocked", 1); // after drawing, so the database work cannot delay the screen
        int times = core.blockedToday(app);
        factsText = "Blocked " + times + (times == 1 ? " time" : " times") + " today";
        refreshCountdown();
    }

    private String factsText = "";

    /** Time until access returns, ticking once a second while the block screen is up. */
    private void refreshCountdown() {
        if (countdown == null || facts == null) return;
        var zone = ZoneId.systemDefault();
        var now = core.now();
        var next = blocked == null ? null : core.engine.nextOpen(blocked, now, zone);
        var lock = core.engine.lockEnd(now, zone);
        boolean lockedForever = lock == Instant.MAX;
        boolean damaged = core.engine.faulted;
        boolean capped = blocked != null && core.engine.limitRemaining(blocked, now, zone) == 0;
        if (damaged || capped || (next == null && !lockedForever)) {
            countdown.setText("");
        } else if (lockedForever) {
            countdown.setText("Locked");
        } else {
            long secs = Math.max(0, Duration.between(now.atZone(zone).toLocalDateTime(), next).getSeconds());
            countdown.setText((lock != null ? "Unlocks in " : "Opens in ") + clock(secs));
        }
        StringBuilder f = new StringBuilder(factsText);
        if (!damaged) {
            if (next != null) f.append("\nAccess at ").append(
                    java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm").format(next));
            f.append("\nEmergency budget left: ").append(blocked == null
                    ? core.engine.remaining(now, zone) : core.engine.remainingFor(blocked, now, zone)).append(" min");
            if (capped) f.append("\nDaily app limit reached. Resets at ").append(String.format(Locale.ROOT,
                    "%02d:%02d", core.engine.settings.reset() / 60, core.engine.settings.reset() % 60));
            else if (blocked != null && core.engine.settings.limits().containsKey(blocked)) {
                f.append("\nDaily app allowance left: ").append(clock(
                        (core.engine.limitRemaining(blocked, now, zone) + 999) / 1000));
            }
        }
        facts.setText(f.toString());
    }

    private static String clock(long s) {
        long d = s / 86400, h = s % 86400 / 3600, m = s % 3600 / 60, x = s % 60;
        if (d > 0) return String.format(Locale.getDefault(), "%dd %dh %02dm", d, h, m);
        if (h > 0) return String.format(Locale.getDefault(), "%dh %02dm %02ds", h, m, x);
        if (m > 0) return String.format(Locale.getDefault(), "%dm %02ds", m, x);
        return x + "s";
    }

    private LinearLayout build(String app, Decision why) {
        LinearLayout root = new LinearLayout(this) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent e) {
                return e.getKeyCode() == KeyEvent.KEYCODE_BACK || super.dispatchKeyEvent(e);
            }
        };
        root.setAccessibilityPaneTitle("NoDoomScroll");
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Color.parseColor(Appearance.color(this, 0)));
        root.setPadding(dp(24), dp(48), dp(24), dp(32));
        var zone = ZoneId.systemDefault();
        var now = core.now();
        boolean damaged = core.engine.faulted;
        boolean locked = core.engine.isLocked(now, zone);
        int cooldown = core.engine.cooldownRemaining(now);
        cooldownShown = !damaged && why == Decision.BLOCKED_OUTSIDE_WINDOW && cooldown > 0;
        LinearLayout body = column();
        body.setGravity(Gravity.CENTER); // short content sits in the middle; long content scrolls
        ScrollView scroll = new ScrollView(this); // keeps the buttons reachable at large font sizes
        scroll.setFillViewport(true);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        text(body, "NoDoomScroll", 13, "#A3A8B5");
        gap(body, 32);
        if (getSharedPreferences("setup", MODE_PRIVATE).getBoolean("stoic", true)) { // Settings > Stoic quotes
            Quotes.Quote quote = quotes.pick(this);
            int length = quote.text().length();
            TextView q = text(body, "\u201C" + quote.text() + "\u201D", length < 60 ? 28 : length < 110 ? 24 : 21, "#F4F5F7");
            q.setTypeface(inter("Regular"));
            q.setLineSpacing(0, 1.3f);
            q.setPadding(dp(4), 0, dp(4), 0);
            q.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_BALANCED); // no one-word last lines
            gap(body, 16);
            if (!quote.by().isEmpty()) text(body, "\u2014 " + quote.by(), 16, "#C4C8D2").setPadding(0, 0, 0, 0);
            if (!quote.source().isEmpty()) text(body, quote.source(), 13, "#A3A8B5").setPadding(0, dp(2), 0, 0);
        } else {
            TextView q = text(body, "Why are you here?", 28, "#F4F5F7");
            q.setLineSpacing(0, 1.2f);
        }
        gap(body, 24);
        String name = app;
        try {
            var pm = getPackageManager();
            var appInfo = pm.getApplicationInfo(app, 0);
            name = pm.getApplicationLabel(appInfo).toString();
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(pm.getApplicationIcon(appInfo));
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); // decoration; the name follows
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(48), dp(48));
            ip.topMargin = dp(8);
            body.addView(icon, ip);
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        String reason = damaged
                ? name + " stays blocked because NoDoomScroll\u2019s stored settings are damaged. Open NoDoomScroll for how to fix this."
                : locked
                ? name + " is locked by your focus timer."
                : why == Decision.BLOCKED_APP_LIMIT
                ? name + " has reached its daily app limit."
                : why == Decision.BLOCKED_BUDGET_EXHAUSTED
                ? name + " is blocked outside your access windows, and today\u2019s emergency budget is used up."
                : name + " is blocked outside your access windows.";
        TextView why1 = text(body, reason, 16, "#F4F5F7");
        why1.setLineSpacing(0, 1.25f);
        why1.setPadding(dp(4), dp(12), dp(4), dp(8));
        countdown = text(body, "", 26, "#FFB84D");
        countdown.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        facts = text(body, "", 14, "#A3A8B5");
        facts.setLineSpacing(0, 1.25f);

        info = text(root, "", 18, "#FFB84D");
        info.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE); // a countdown every second would flood a screen reader
        if (cooldownShown) info.setText(String.format(Locale.getDefault(), "Emergency access in %d:%02d",
                cooldown / 60, cooldown % 60));
        button(root, "Leave", "#FF5A36", "#0E0F13", () -> {
            String leaving = blocked;
            safely(this::cancelWait);
            if (performGlobalAction(GLOBAL_ACTION_HOME)) {
                hide();
                removePip();
            } else {
                info.setText("Could not open Home. Try your device's Home control.");
            }
            core.count(leaving, "leave", 1);
        });
        actions = column();
        root.addView(actions);
        if (!damaged && why == Decision.BLOCKED_OUTSIDE_WINDOW && cooldown == 0) button(actions, "Emergency access", null, "#A3A8B5", () -> {
            int seconds;
            try {
                seconds = core.engine.beginWait(blocked, SystemClock.elapsedRealtime(), core.now(), zone);
            } catch (IllegalStateException unavailable) {
                if (info != null) info.setText("Emergency access is not available right now.");
                return;
            }
            requesting = true;
            waitEnd = SystemClock.elapsedRealtime() + seconds * 1000L;
            core.count(blocked, "requests", 1);
            actions.removeAllViews();
        });
        return root;
    }

    private void offerDurations() {
        waitEnd = 0;
        info.setText("");
        var sheet = new android.graphics.drawable.GradientDrawable();
        sheet.setColor(Color.parseColor(Appearance.color(this, 1)));
        float r = dp(20);
        sheet.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        actions.setBackground(sheet);
        actions.setPadding(dp(16), dp(8), dp(16), dp(16));
        text(actions, "Choose how long", 18, "#F4F5F7");
        String request = UUID.randomUUID().toString();
        for (int minutes : core.engine.choices(blocked, core.now(), ZoneId.systemDefault())) {
            button(actions, minutes + " min", "#22252D", "#F4F5F7", () -> {
                if (core.engine.startSession(request, blocked, minutes, SystemClock.elapsedRealtime(),
                        core.now(), ZoneId.systemDefault(), core.boot())) {
                    core.count(blocked, "sessions", 1);
                    core.save();
                    requesting = false;
                    hide();
                } else if (info != null) {
                    info.setText("Emergency access is not available right now.");
                }
            });
        }
        actions.setTranslationY(dp(120)); // the system "remove animations" setting skips this
        actions.animate().translationY(0).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator());
    }

    private void cancelWait() {
        if (!requesting) return;
        requesting = false;
        waitEnd = 0;
        core.engine.cancelWait();
        core.count(blocked, "cancelled", 1);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    /** The font the UI unpacked into app storage, loaded once; the system font if it is not there yet. */
    private Typeface inter(String weight) {
        boolean bold = weight.equals("SemiBold");
        Typeface cached = bold ? semiBoldFace : regularFace;
        if (cached != null) return cached;
        var file = new java.io.File(getFilesDir(), "app/ui/fonts/Inter-" + weight + ".otf");
        if (!file.exists()) return Typeface.DEFAULT; // not cached, so it is picked up once the UI has run
        try {
            cached = Typeface.createFromFile(file);
        } catch (RuntimeException x) {
            return Typeface.DEFAULT;
        }
        if (bold) semiBoldFace = cached; else regularFace = cached;
        return cached;
    }

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        return v;
    }

    /** Empty vertical space, in dp. */
    private void gap(LinearLayout parent, int height) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height)));
    }

    private TextView text(LinearLayout parent, String s, int sp, String color) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTypeface(inter(sp >= 18 ? "SemiBold" : "Regular"));
        v.setFontFeatureSettings("tnum");
        v.setTextSize(sp);
        v.setTextColor(Color.parseColor(Appearance.replace(this, color)));
        v.setGravity(Gravity.CENTER);
        v.setPadding(0, dp(8), 0, dp(8));
        parent.addView(v);
        return v;
    }

    private void button(LinearLayout parent, String label, String fill, String color, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTypeface(inter("SemiBold"));
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(Color.parseColor(color.equals("#0E0F13") ? Appearance.color(this, 6)
                : Appearance.replace(this, color)));
        var shape = new android.graphics.drawable.GradientDrawable();
        shape.setCornerRadius(dp(14));
        shape.setColor(fill == null ? Color.TRANSPARENT : Color.parseColor(Appearance.replace(this, fill)));
        b.setBackground(shape);
        b.setOnClickListener(v -> {
            synchronized (core) {
                if (running && overlay != null && b.isAttachedToWindow() && b.getRootView() == overlay) safely(action);
            }
        });
        var p = new LinearLayout.LayoutParams(-1, dp(52));
        p.topMargin = dp(8);
        parent.addView(b, p);
    }

    private void hide() {
        EmergencyNotify.cancel(this);
        View view = overlay;
        overlay = null;
        blocked = null;
        waitEnd = 0;
        requesting = false;
        cooldownShown = false;
        info = null;
        countdown = null;
        facts = null;
        actions = null;
        if (view == null) return;
        try {
            getSystemService(WindowManager.class).removeView(view);
        } catch (RuntimeException ignored) { } // never attached, or already gone
    }
}

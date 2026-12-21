package org.nodoomscroll;

import android.accessibilityservice.AccessibilityService;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final long WINDOW_READ_DELAY_MS = 80;
    /** Window snapshots older than this are stale unless a fresh read is actively on its way. */
    private static final long SNAPSHOT_FRESH_MS = 5_000;
    /** How long a slow read may keep the current block screen before visibility is treated as lost. */
    private static final long SNAPSHOT_GRACE_MS = 12_000;
    private static final long START_GRACE_MS = 3_000;
    private static final DateTimeFormatter ACCESS_AT = DateTimeFormatter.ofPattern("EEE HH:mm");

    private long lastExempt;
    private HandlerThread enforcementThread;
    private Handler handler;
    private HandlerThread windowThread;
    private Handler windowHandler;
    private Handler mainHandler;
    private PowerManager power;
    private final ConcurrentHashMap<Integer, String> windowPackages = new ConcurrentHashMap<>();
    private volatile WindowSnapshot windowSnapshot;
    private record WindowSnapshot(Set<String> visible, String pipApp, Rect pipBounds, String focused, long observed) { }
    private volatile boolean running;
    private volatile long session;
    /** One window read at a time. It reopens by itself if a read is lost, so enforcement cannot go quiet. */
    private final Gate windowGate = new Gate(10_000);
    /** An event arrived while a read was already in progress, so one more read is owed when it finishes. */
    private final AtomicBoolean windowPending = new AtomicBoolean();
    private volatile long connectedAt;
    /** The connected service, so a health check can ask it for a fresh look. Null while disconnected. */
    private static volatile BlockerService live;

    // Enforcement-thread state. All access is on enforcementThread (plus stop() which only posts work).
    private Core core;
    private final Set<String> usageApps = new HashSet<>();
    private long usageSince = -1, lastSave, widgetUpdated;
    private String foreground;
    private long since;
    private long desiredShowSerial, desiredShowId, desiredAttemptId, countedAttemptId;
    private String desiredApp;
    private Decision desiredDecision;
    private String desiredTheme;
    private boolean desiredCooling, desiredLocked, desiredDamaged, desiredPipBlocked;
    private String desiredFactsBase = "";
    private Quotes.Quote desiredQuote;
    private long ignoreSnapshotsBefore;
    private String lastStartedRequest = "";
    private final org.nodoomscroll.core.SessionReminder reminders = new org.nodoomscroll.core.SessionReminder();

    // Main-thread UI state. Views and WindowManager are only touched on the main thread.
    private long uiToken;
    private long uiShowId;
    private String uiBlocked;
    private Decision uiDecision;
    private String uiTheme;
    private boolean uiCooling, uiLocked, uiDamaged;
    private LinearLayout overlay, actions;
    private TextView info, countdown, facts;
    private View pipCover;
    private String uiActionsState = "";
    private String uiChoicesKey = "";
    private String uiRequestId = "";
    private boolean uiChoicesClicked, uiWaitPending;
    private String uiMessage = "";
    private final Quotes quotes = new Quotes();
    private Typeface regularFace, semiBoldFace;

    /** Plain data passed from the enforcement thread to the main thread. Never contains engine state. */
    private static final class UiPlan {
        long token;
        String app; // null means no block screen
        Decision decision;
        String theme;
        boolean cooling, locked, damaged;
        long showId, attemptId;
        Quotes.Quote quote;
        String factsBase = "", countdown = "", facts = "";
        int cooldownLeft;
        long waitLeft;
        boolean waitReady;
        List<Integer> choices;
        boolean emergencyVisible;
        boolean pipBlocked;
        Rect pipBounds;
        String pipApp;
    }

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
            if (handler != null) handler.postDelayed(this, 1000);
            safely(token, () -> {
                if (core == null) core = Core.get(BlockerService.this);
                if (!running || !Health.status.current(token)) return;
                if (power != null && !power.isInteractive()) {
                    check(token); // cleans up the screen-off state without scanning windows
                    return;
                }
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
        mainHandler = new Handler(Looper.getMainLooper());
        power = getSystemService(PowerManager.class);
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
            windowPending.set(false);
            long now = SystemClock.elapsedRealtime();
            connectedAt = now;
            long token = Health.status.connect(now);
            session = token;
            running = true;
            live = this;
            beginUiSession(token); // already on the main thread
            handler.post(() -> {
                if (!running || !Health.status.current(token)) return;
                resetSessionState();
                Diagnostics.record(this, Event.CONNECTED, null);
                safely(token, () -> Health.connected(this));
                handler.post(new Tick(token));
            });
        } catch (Throwable failure) {
            Diagnostics.record(this, Event.EVALUATION_FAILED, failure);
            android.util.Log.e("NoDoomScroll", "service connect failed", failure);
        }
    }

    private void resetSessionState() {
        usageApps.clear();
        usageSince = -1;
        lastSave = 0;
        widgetUpdated = 0;
        foreground = null;
        since = 0;
        lastExempt = 0;
        desiredShowSerial = desiredShowId = desiredAttemptId = countedAttemptId = 0;
        desiredApp = null;
        desiredDecision = null;
        desiredTheme = null;
        desiredCooling = desiredLocked = desiredDamaged = desiredPipBlocked = false;
        desiredFactsBase = "";
        desiredQuote = null;
        ignoreSnapshotsBefore = 0;
        lastStartedRequest = "";
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && event.getPackageName() != null && event.getWindowId() >= 0)
                windowPackages.put(event.getWindowId(), event.getPackageName().toString());
            requestWindows();
        } catch (Throwable failure) {
            Diagnostics.record(this, Event.EVALUATION_FAILED, failure);
        }
    }

    /**
     * Android calls this when something else takes over feedback. The connection is intact, so it is
     * neither a failure nor a reason to uncover a blocked app. The windows are simply read again.
     */
    @Override
    public void onInterrupt() {
        if (handler == null) return;
        long token = session;
        handler.post(() -> safely(token, () -> {
            Diagnostics.record(this, Event.INTERRUPTED, null);
            if (power == null || power.isInteractive()) requestWindows();
        }));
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
        } catch (Throwable failure) {
            android.util.Log.e("NoDoomScroll", "unbind cleanup failed", failure);
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        try {
            stop(true);
        } catch (Throwable failure) {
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
        windowPending.set(false);
        if (windowHandler != null) windowHandler.removeCallbacksAndMessages(null);
        if (mainHandler != null) mainHandler.post(() -> safelyUi(() -> endUiSession(stopped)));
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
            handler.post(() -> {
                try {
                    if (!Health.status.latest(stopped) || running) return;
                    StatusWidget.update(this);
                    if (stopped > 0) Diagnostics.record(this, Event.DISCONNECTED, null);
                    if (core != null) {
                        synchronized (core) {
                            if (Health.status.latest(stopped)) safely(stopped, this::cancelWaitLocked);
                            safely(stopped, () -> accountUsage(core.now()));
                            usageApps.clear();
                            safely(stopped, () -> track(null));
                            safely(stopped, core::save);
                            if (Health.status.latest(stopped) && !running && core.engine.settings.on()
                                    && !Health.quiet()) {
                                safely(stopped, () -> Health.warn(this));
                            }
                        }
                    }
                } catch (Throwable failure) { // uncaught here would end the whole process
                    android.util.Log.e("NoDoomScroll", "disconnect cleanup failed", failure);
                } finally {
                    if (Health.status.latest(stopped) && !running) {
                        EmergencyNotify.cancel(this);
                        postHidePlan(stopped);
                    }
                    if (destroy) {
                        enforcementThread.quitSafely();
                        windowThread.quitSafely();
                    }
                }
            });
        }
    }

    private void safely(long token, Runnable work) {
        try {
            work.run();
        } catch (Throwable x) { // the message only; never screen content; an Error must not kill the process
            Health.status.failed(token);
            Diagnostics.record(this, Event.EVALUATION_FAILED, x);
            android.util.Log.e("NoDoomScroll", "enforcement step failed", x);
        }
    }

    /** Main-thread boundary: no failure in a view callback or posted plan may end the service process. */
    private void safelyUi(Runnable work) {
        try {
            work.run();
        } catch (Throwable x) {
            Diagnostics.record(this, Event.EVALUATION_FAILED, x);
            android.util.Log.e("NoDoomScroll", "UI step failed", x);
        }
    }

    private void check(long token) {
        if (!running || !Health.status.current(token)) return;
        // Right after connecting the first window read is still on its way. That is starting up, not a failure.
        if (windowSnapshot == null && SystemClock.elapsedRealtime() - connectedAt < START_GRACE_MS) return;
        try {
            if (evaluate(token)) {
                if (Health.status.succeeded(token, SystemClock.elapsedRealtime())) {
                    Diagnostics.record(this, Event.RECOVERED, null);
                    safely(token, () -> Health.connected(this));
                }
                if (SystemClock.elapsedRealtime() - widgetUpdated >= 15_000) {
                    synchronized (core) { StatusWidget.capture(this, core); }
                    widgetUpdated = SystemClock.elapsedRealtime();
                }
            } else if (running && Health.status.current(token)) {
                Health.status.failed(token);
                Diagnostics.record(this, Event.WINDOWS_UNAVAILABLE, null);
            }
        } catch (Throwable failure) {
            Health.status.failed(token);
            Diagnostics.record(this, Event.EVALUATION_FAILED, failure);
            android.util.Log.e("NoDoomScroll", "enforcement check failed", failure);
        }
    }

    private boolean evaluate(long token) {
        if (!running || !Health.status.current(token)) return false;
        synchronized (core) {
            try {
                WindowNotify.sync(this, core, core.now());
            } catch (RuntimeException failure) {
                android.util.Log.w("NoDoomScroll", "Window reminder could not update", failure);
            }
        }
        long elapsed = SystemClock.elapsedRealtime();
        if (power != null && !power.isInteractive()) {
            synchronized (core) {
                Instant now = core.now();
                accountUsage(now);
                boolean used = !usageApps.isEmpty();
                usageApps.clear();
                cancelWaitLocked();
                track(null);
                EmergencyNotify.cancel(this);
                postHidePlanIfNeeded(token);
                if (used) core.save();
            }
            return true;
        }
        WindowSnapshot snapshot = windowSnapshot;
        long age = snapshot == null ? Long.MAX_VALUE : elapsed - snapshot.observed();
        if (snapshot == null && elapsed - connectedAt < START_GRACE_MS) return true;
        if (snapshot != null && age > SNAPSHOT_FRESH_MS && windowGate.busy(elapsed) && age <= SNAPSHOT_GRACE_MS) {
            // A fresh read is still in progress. Keep the current block screen up rather than
            // uncovering a blocked app or reporting a false failure just because a scan is slow.
            return true;
        }
        if (snapshot == null || age > SNAPSHOT_FRESH_MS) {
            if (snapshot == null && windowGate.busy(elapsed) && elapsed - connectedAt <= SNAPSHOT_GRACE_MS) {
                // Still waiting for the first read; do not report healthy before windows were seen.
                return false;
            }
            synchronized (core) {
                Instant now = core.now();
                accountUsage(now);
                usageApps.clear();
                cancelWaitLocked();
                track(null);
                EmergencyNotify.cancel(this);
                postHidePlanIfNeeded(token);
            }
            return false;
        }
        if (snapshot.observed() < ignoreSnapshotsBefore) {
            // This scan started before Leave or a session start. Wait for the next, newer scan.
            return true;
        }
        Set<String> visible = new LinkedHashSet<>(snapshot.visible());
        String pipApp = snapshot.pipApp();
        Rect pipBounds = snapshot.pipBounds();
        if (!running || !Health.status.current(token)) return false;
        synchronized (core) {
            Instant now = core.now();
            ZoneId zone = ZoneId.systemDefault();
            int boot = core.boot();
            accountUsage(now);
            boolean accrued = !usageApps.isEmpty();
            usageApps.clear();
            if (elapsed - lastExempt > 30_000) {
                core.refreshExempt();
                lastExempt = elapsed;
            }
            if (core.isCallUi(snapshot.focused())) {
                usageApps.clear();
                cancelWaitLocked();
                track(null);
                EmergencyNotify.cancel(this);
                postHidePlanIfNeeded(token);
                return true;
            }
            Decision pipDecision = pipApp == null ? null : core.engine.decide(pipApp, now, zone, boot);
            boolean pipBlocked = isBlocked(pipDecision);
            // Our overlay can hide the blocked window from the list.
            if (visible.isEmpty() && desiredApp != null) visible.add(desiredApp);
            String target = null, shown = null;
            Decision why = null;
            for (String app : visible) {
                Decision d = core.engine.decide(app, now, zone, boot);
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
            if (pipApp != null && !pipBlocked && core.engine.settings.apps().contains(pipApp)) {
                usageApps.add(pipApp);
                remind(pipApp, now);
            }
            if (target != null) usageApps.clear();
            track(target == null ? shown : null);

            String theme = getSharedPreferences("setup", MODE_PRIVATE).getString("theme", "dark");
            boolean cooling = why == Decision.BLOCKED_OUTSIDE_WINDOW && core.engine.cooldownRemaining(now) > 0;
            boolean locked = core.engine.isLocked(now, zone);
            boolean damaged = core.engine.faulted;
            boolean hadUi = desiredApp != null || desiredPipBlocked;
            if (target == null) {
                cancelWaitLocked();
                if (desiredApp != null) {
                    desiredApp = null;
                    desiredShowId = 0;
                    desiredDecision = null;
                    desiredQuote = null;
                    desiredFactsBase = "";
                }
            } else if (!target.equals(desiredApp)) {
                cancelWaitLocked();
                desiredAttemptId++;
                desiredShowId = ++desiredShowSerial;
                desiredApp = target;
                desiredDecision = why;
                desiredTheme = theme;
                desiredCooling = cooling;
                desiredLocked = locked;
                desiredDamaged = damaged;
                desiredQuote = quotes.pick(this);
                desiredFactsBase = factsBase(safeBlockedToday(target) + 1);
            } else if (why != desiredDecision || cooling != desiredCooling
                    || !Objects.equals(theme, desiredTheme) || locked != desiredLocked || damaged != desiredDamaged) {
                cancelWaitLocked();
                desiredShowId = ++desiredShowSerial;
                desiredDecision = why;
                desiredTheme = theme;
                desiredCooling = cooling;
                desiredLocked = locked;
                desiredDamaged = damaged;
                desiredQuote = quotes.pick(this);
                desiredFactsBase = factsBase(safeBlockedToday(target)
                        + (countedAttemptId == desiredAttemptId ? 0 : 1));
            }
            long waitLeft = 0;
            boolean waitReady = false;
            List<Integer> choices = null;
            if (target != null && target.equals(core.engine.waitingApp())) {
                long leftMs = core.engine.waitEndElapsed() - elapsed;
                if (leftMs > 0) waitLeft = (leftMs + 999) / 1000;
                else {
                    choices = core.engine.choices(target, now, zone);
                    if (!choices.isEmpty()) waitReady = true;
                    else core.engine.cancelWait(); // nothing left to grant; let the next attempt start cleanly
                }
            }
            int cooldownLeft = target != null && why == Decision.BLOCKED_OUTSIDE_WINDOW
                    ? core.engine.cooldownRemaining(now) : 0;
            boolean emergencyVisible = target != null && !damaged && why == Decision.BLOCKED_OUTSIDE_WINDOW
                    && cooldownLeft == 0 && waitLeft == 0 && !waitReady;
            desiredPipBlocked = pipBlocked;
            UiPlan plan = new UiPlan();
            plan.token = token;
            plan.app = target;
            plan.decision = why;
            plan.theme = theme;
            plan.cooling = cooling;
            plan.locked = locked;
            plan.damaged = damaged;
            plan.showId = target == null ? 0 : desiredShowId;
            plan.attemptId = target == null ? 0 : desiredAttemptId;
            plan.quote = target == null ? null : desiredQuote;
            plan.factsBase = target == null ? "" : desiredFactsBase;
            plan.countdown = target == null ? "" : countdownText(target, now, zone);
            plan.facts = target == null ? "" : factsText(target, plan.factsBase, now, zone);
            plan.cooldownLeft = cooldownLeft;
            plan.waitLeft = waitLeft;
            plan.waitReady = waitReady;
            plan.choices = choices;
            plan.emergencyVisible = emergencyVisible;
            plan.pipBlocked = pipBlocked;
            plan.pipBounds = pipBlocked ? new Rect(pipBounds) : null;
            plan.pipApp = pipBlocked ? pipApp : null;
            if (!running || !Health.status.current(token)) return false;
            if (target != null || hadUi || pipBlocked) postPlan(plan);
            EmergencyNotify.sync(this, core, target, why, now);
            if ((why == Decision.BLOCKED_APP_LIMIT && accrued)
                    || elapsed - lastSave > (usageApps.isEmpty() ? 30_000 : 5000)) {
                core.save();
                lastSave = elapsed;
            }
        }
        return true;
    }

    private int safeBlockedToday(String app) {
        try {
            return core.blockedToday(app);
        } catch (RuntimeException failure) {
            Diagnostics.record(this, Event.STATS_FAILED, failure);
            return 0;
        }
    }

    private static String factsBase(int times) {
        return "Blocked " + times + (times == 1 ? " time" : " times") + " today";
    }

    /** Time until access returns, ticking once a second while the block screen is up. */
    private String countdownText(String blocked, Instant now, ZoneId zone) {
        var next = core.engine.nextOpen(blocked, now, zone);
        var lock = core.engine.lockEnd(now, zone);
        boolean lockedForever = lock == Instant.MAX;
        boolean damaged = core.engine.faulted;
        boolean capped = core.engine.limitRemaining(blocked, now, zone) == 0;
        if (damaged || capped || (next == null && !lockedForever)) return "";
        if (lockedForever) return "Locked";
        long secs = Math.max(0, Duration.between(now.atZone(zone).toLocalDateTime(), next).getSeconds());
        return (lock != null ? "Unlocks in " : "Opens in ") + clock(secs);
    }

    private String factsText(String blocked, String base, Instant now, ZoneId zone) {
        StringBuilder f = new StringBuilder(base);
        if (!core.engine.faulted) {
            var next = core.engine.nextOpen(blocked, now, zone);
            if (next != null) f.append("\nAccess at ").append(ACCESS_AT.format(next));
            f.append("\nEmergency budget left: ").append(core.engine.remainingFor(blocked, now, zone)).append(" min");
            boolean capped = core.engine.limitRemaining(blocked, now, zone) == 0;
            if (capped) f.append("\nDaily app limit reached. Resets at ").append(String.format(Locale.ROOT,
                    "%02d:%02d", core.engine.settings.reset() / 60, core.engine.settings.reset() % 60));
            else if (core.engine.settings.limits().containsKey(blocked)) {
                f.append("\nDaily app allowance left: ").append(clock(
                        (core.engine.limitRemaining(blocked, now, zone) + 999) / 1000));
            }
        }
        return f.toString();
    }

    private static String clock(long s) {
        long d = s / 86400, h = s % 86400 / 3600, m = s % 3600 / 60, x = s % 60;
        if (d > 0) return String.format(Locale.getDefault(), "%dd %dh %02dm", d, h, m);
        if (h > 0) return String.format(Locale.getDefault(), "%dh %02dm %02ds", h, m, x);
        if (m > 0) return String.format(Locale.getDefault(), "%dm %02ds", m, x);
        return x + "s";
    }

    /** Queues a window read unless one is already in progress. True if one was queued. */
    private boolean requestWindows() {
        if (!running) return false;
        long ticket = windowGate.enter(SystemClock.elapsedRealtime());
        if (ticket == 0) {
            windowPending.set(true);
            return false;
        }
        long token = session;
        boolean queued = windowHandler.postDelayed(() -> readWindows(token, ticket), WINDOW_READ_DELAY_MS);
        if (!queued) windowGate.leave(ticket); // the thread is stopping
        return queued;
    }

    private void readWindows(long token, long ticket) {
        try {
            Set<String> visible = new LinkedHashSet<>();
            Set<Integer> present = new HashSet<>();
            String pipApp = null, focused = null;
            Rect bounds = new Rect();
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows == null) windows = Collections.emptyList();
            try {
                for (AccessibilityWindowInfo window : windows) {
                    int type = window.getType();
                    if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                            || type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                    present.add(window.getId());
                    // Only application windows can be blocked. Skipping system windows here avoids
                    // synchronous root lookups against SystemUI on every scan.
                    if (type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        if (window.isFocused()) {
                            String cached = windowPackages.get(window.getId());
                            if (cached != null) focused = cached;
                        }
                        continue;
                    }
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
                        if (name == null) continue;
                        windowPackages.put(window.getId(), name); // remember it so the next scan is fast
                    }
                    if (window.isFocused()) focused = name;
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
                windowSnapshot = new WindowSnapshot(visible, pipApp, new Rect(bounds), focused, SystemClock.elapsedRealtime());
                if (handler != null) handler.post(() -> {
                    if (core != null) safely(token, () -> check(token));
                });
            }
        } catch (Throwable failure) {
            if (Health.status.current(token)) {
                windowSnapshot = null;
                Health.status.failed(token);
            }
            Diagnostics.record(this, Event.WINDOWS_UNAVAILABLE, failure);
        } finally {
            windowGate.leave(ticket);
            if (running && Health.status.current(token) && windowPending.getAndSet(false)) {
                if (windowHandler != null) windowHandler.postDelayed(this::requestWindows, WINDOW_READ_DELAY_MS);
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
        if (mainHandler == null) return;
        mainHandler.post(() -> safelyUi(() -> {
            if (running && Health.status.current(token))
                Toast.makeText(this, "Access ends in under a minute. Time to wrap up.", Toast.LENGTH_LONG).show();
        }));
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

    // ---- main-thread UI ----------------------------------------------------

    private void beginUiSession(long token) {
        uiToken = token;
        hideOverlayNow();
        removePipNow();
        uiMessage = "";
        uiChoicesClicked = false;
        uiWaitPending = false;
    }

    private void endUiSession(long token) {
        if (uiToken != token) return;
        hideOverlayNow();
        removePipNow();
        uiToken = -1; // late plans from the old session can no longer show anything
        uiMessage = "";
        uiChoicesClicked = false;
        uiWaitPending = false;
    }

    private void postPlan(UiPlan plan) {
        if (mainHandler == null) return;
        mainHandler.post(() -> safelyUi(() -> applyPlan(plan)));
    }

    private void postHidePlan(long token) {
        UiPlan plan = new UiPlan();
        plan.token = token;
        plan.app = null;
        plan.pipBlocked = false;
        postPlan(plan);
    }

    /** Posts a hide only when something is actually shown, so idle ticks do not churn the UI thread. */
    private void postHidePlanIfNeeded(long token) {
        if (desiredApp == null && !desiredPipBlocked) return;
        desiredApp = null;
        desiredShowId = 0;
        desiredDecision = null;
        desiredQuote = null;
        desiredFactsBase = "";
        desiredPipBlocked = false;
        postHidePlan(token);
    }

    private void postMessage(long token, long showId, String message) {
        if (mainHandler == null) return;
        mainHandler.post(() -> safelyUi(() -> showMessage(token, showId, message)));
    }

    private void applyPlan(UiPlan p) {
        if (p.token != uiToken) return;
        applyPip(p);
        if (p.app == null) {
            hideOverlayNow();
            return;
        }
        if (overlay == null || p.showId != uiShowId || !Objects.equals(uiBlocked, p.app)) {
            if (!rebuildOverlay(p)) return;
        }
        uiDecision = p.decision;
        uiTheme = p.theme;
        uiCooling = p.cooling;
        uiLocked = p.locked;
        uiDamaged = p.damaged;
        setLabel(countdown, p.countdown);
        setLabel(facts, p.facts);
        applyEmergencyState(p);
    }

    private static void setLabel(TextView view, String text) {
        if (view == null) return;
        CharSequence current = view.getText();
        if (text == null ? current == null || current.length() == 0 : text.contentEquals(current)) return;
        view.setText(text == null ? "" : text);
    }

    private void applyPip(UiPlan p) {
        if (!p.pipBlocked || p.pipApp == null || p.pipBounds == null) {
            removePipNow();
            return;
        }
        Rect r = p.pipBounds;
        if (r.width() <= 0 || r.height() <= 0) {
            removePipNow();
            return;
        }
        WindowManager wm = getSystemService(WindowManager.class);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(r.width(), r.height(), r.left, r.top,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        if (pipCover == null) {
            View cover = new View(this);
            cover.setBackgroundColor(Color.BLACK);
            try {
                wm.addView(cover, lp);
                pipCover = cover;
            } catch (RuntimeException failure) {
                Diagnostics.record(this, Event.PIP_FAILED, failure);
                try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (RuntimeException ignored) { }
                Health.status.failed(p.token);
            }
        } else {
            try {
                wm.updateViewLayout(pipCover, lp);
            } catch (RuntimeException failure) {
                removePipNow();
                Diagnostics.record(this, Event.PIP_FAILED, failure);
                try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (RuntimeException ignored) { }
                Health.status.failed(p.token);
            }
        }
    }

    private void removePipNow() {
        View cover = pipCover;
        pipCover = null;
        if (cover == null) return;
        try {
            getSystemService(WindowManager.class).removeView(cover);
        } catch (RuntimeException ignored) { } // already gone
    }

    private boolean rebuildOverlay(UiPlan p) {
        hideOverlayNow();
        LinearLayout view = null;
        try {
            view = build(p);
            getSystemService(WindowManager.class).addView(view, new WindowManager.LayoutParams(-1, -1,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.OPAQUE));
        } catch (Throwable x) {
            if (view != null) {
                try { getSystemService(WindowManager.class).removeView(view); } catch (RuntimeException ignored) { }
            }
            Diagnostics.record(this, Event.OVERLAY_FAILED, x);
            android.util.Log.e("NoDoomScroll", "block screen failed", x);
            clearOverlayFields();
            try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (RuntimeException ignored) { }
            long token = p.token, showId = p.showId;
            if (handler != null) handler.post(() -> safely(token, () -> onOverlayFailed(token, showId)));
            return false;
        }
        overlay = view;
        uiShowId = p.showId;
        uiBlocked = p.app;
        uiDecision = p.decision;
        uiTheme = p.theme;
        uiCooling = p.cooling;
        uiLocked = p.locked;
        uiDamaged = p.damaged;
        uiActionsState = "";
        uiChoicesKey = "";
        uiRequestId = "";
        uiChoicesClicked = false;
        uiWaitPending = false;
        uiMessage = "";
        long token = p.token, showId = p.showId, attemptId = p.attemptId;
        String app = p.app;
        if (handler != null) handler.post(() -> safely(token, () -> onOverlayAttached(token, showId, attemptId, app)));
        return true;
    }

    private void onOverlayAttached(long token, long showId, long attemptId, String app) {
        if (!running || !Health.status.current(token)) return;
        if (desiredApp == null || !desiredApp.equals(app) || desiredAttemptId != attemptId) return;
        if (countedAttemptId == attemptId) return;
        countedAttemptId = attemptId;
        synchronized (core) {
            try {
                core.count(app, "blocked", 1);
            } catch (RuntimeException failure) {
                Diagnostics.record(this, Event.STATS_FAILED, failure);
            }
        }
    }

    private void onOverlayFailed(long token, long showId) {
        if (!running || !Health.status.current(token)) return;
        Health.status.failed(token);
        if (showId == desiredShowId) {
            desiredApp = null;
            desiredShowId = 0;
            desiredDecision = null;
            desiredQuote = null;
            desiredFactsBase = "";
        }
    }

    private void clearOverlayFields() {
        overlay = null;
        actions = null;
        info = null;
        countdown = null;
        facts = null;
        uiShowId = 0;
        uiBlocked = null;
        uiDecision = null;
        uiTheme = null;
        uiCooling = uiLocked = uiDamaged = false;
        uiActionsState = "";
        uiChoicesKey = "";
        uiRequestId = "";
        uiChoicesClicked = false;
        uiWaitPending = false;
        uiMessage = "";
    }

    private void hideOverlayNow() {
        View view = overlay;
        clearOverlayFields();
        if (view == null) return;
        try {
            getSystemService(WindowManager.class).removeView(view);
        } catch (RuntimeException ignored) { } // never attached, or already gone
    }

    /** Runs on the main thread; posts a user action to the enforcement thread without ever blocking here. */
    private void sendAction(long token, long showId, Runnable action) {
        if (handler == null) return;
        handler.post(() -> safely(token, () -> {
            if (!running || !Health.status.current(token)) return;
            if (desiredApp == null || desiredShowId != showId) return;
            action.run();
        }));
    }

    private void cancelWaitLocked() {
        if (core == null) return;
        String waiting = core.engine.waitingApp();
        if (waiting == null) return;
        core.engine.cancelWait();
        String app = desiredApp != null ? desiredApp : waiting;
        try {
            core.count(app, "cancelled", 1);
        } catch (RuntimeException failure) {
            Diagnostics.record(this, Event.STATS_FAILED, failure);
        }
    }

    private void leaveCurrent(long token, long showId) {
        if (!running || !Health.status.current(token) || desiredApp == null || desiredShowId != showId) return;
        if (core == null) return;
        String leaving = desiredApp;
        long nowElapsed = SystemClock.elapsedRealtime();
        synchronized (core) { cancelWaitLocked(); }
        boolean home;
        try {
            home = performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (RuntimeException failure) {
            home = false;
        }
        if (home) {
            synchronized (core) {
                try {
                    core.count(leaving, "leave", 1);
                } catch (RuntimeException failure) {
                    Diagnostics.record(this, Event.STATS_FAILED, failure);
                }
            }
            // Leave a short gap so a scan that still sees the old app before Home settles is ignored.
            ignoreSnapshotsBefore = nowElapsed + 600;
            desiredApp = null;
            desiredShowId = 0;
            desiredDecision = null;
            desiredQuote = null;
            desiredFactsBase = "";
            desiredPipBlocked = false;
            EmergencyNotify.cancel(this);
            postHidePlan(token);
            requestWindows();
        } else {
            postMessage(token, showId, "Could not open Home. Try your device's Home control.");
        }
    }

    private void beginWaitCurrent(long token, long showId) {
        if (!running || !Health.status.current(token) || desiredApp == null || desiredShowId != showId) return;
        if (core == null) return;
        String app = desiredApp;
        String message = null;
        synchronized (core) {
            try {
                if (!app.equals(core.engine.waitingApp())) {
                    core.engine.beginWait(app, SystemClock.elapsedRealtime(), core.now(), ZoneId.systemDefault());
                    core.count(app, "requests", 1);
                }
            } catch (IllegalStateException unavailable) {
                message = "Emergency access is not available right now.";
            } catch (RuntimeException failure) {
                Diagnostics.record(this, Event.EVALUATION_FAILED, failure);
                message = "Emergency access is not available right now.";
            }
        }
        if (message != null) {
            postMessage(token, showId, message);
            return;
        }
        check(token);
        requestWindows();
    }

    private void startSessionCurrent(long token, long showId, int minutes, String requestId) {
        if (!running || !Health.status.current(token) || desiredApp == null || desiredShowId != showId) return;
        if (core == null || requestId.equals(lastStartedRequest)) return;
        String app = desiredApp;
        boolean started = false;
        String message = null;
        synchronized (core) {
            try {
                if (core.engine.startSession(requestId, app, minutes, SystemClock.elapsedRealtime(),
                        core.now(), ZoneId.systemDefault(), core.boot())) {
                    lastStartedRequest = requestId;
                    try {
                        core.count(app, "sessions", 1);
                    } catch (RuntimeException failure) {
                        Diagnostics.record(this, Event.STATS_FAILED, failure);
                    }
                    try {
                        core.save();
                    } catch (RuntimeException failure) {
                        Diagnostics.record(this, Event.STATE_SAVE_FAILED, failure);
                    }
                    started = true;
                } else {
                    message = "Emergency access is not available right now.";
                }
            } catch (RuntimeException failure) {
                Diagnostics.record(this, Event.EVALUATION_FAILED, failure);
                message = "Emergency access is not available right now.";
            }
        }
        if (!started) {
            if (message != null) postMessage(token, showId, message);
            return;
        }
        ignoreSnapshotsBefore = SystemClock.elapsedRealtime();
        desiredApp = null;
        desiredShowId = 0;
        desiredDecision = null;
        desiredQuote = null;
        desiredFactsBase = "";
        desiredPipBlocked = false;
        EmergencyNotify.cancel(this);
        postHidePlan(token);
        requestWindows();
    }

    private void showMessage(long token, long showId, String message) {
        if (token != uiToken || showId != uiShowId) return;
        uiMessage = message == null ? "" : message;
        uiWaitPending = false;
        uiChoicesClicked = false;
        if (info != null && !"wait".equals(uiActionsState) && !uiCooling)
            setLabel(info, uiMessage);
    }

    private void applyEmergencyState(UiPlan p) {
        if (actions == null || info == null) return;
        if (p.waitLeft > 0) {
            if (!"wait".equals(uiActionsState)) {
                actions.removeAllViews();
                resetActionsStyle();
                uiActionsState = "wait";
                uiChoicesKey = "";
                uiRequestId = "";
                uiChoicesClicked = false;
                uiWaitPending = false;
            }
            uiMessage = "";
            long left = p.waitLeft;
            setLabel(info, String.format(Locale.getDefault(), "Wait %d:%02d", left / 60, left % 60));
            return;
        }
        if (p.waitReady && p.choices != null && !p.choices.isEmpty()) {
            String key = p.choices.toString();
            if (!key.equals(uiChoicesKey) || !uiActionsState.startsWith("choices")) {
                actions.removeAllViews();
                uiChoicesKey = key;
                uiRequestId = UUID.randomUUID().toString();
                uiActionsState = "choices:" + key;
                uiChoicesClicked = false;
                uiWaitPending = false;
                uiMessage = "";
                var sheet = new android.graphics.drawable.GradientDrawable();
                sheet.setColor(Color.parseColor(Appearance.color(this, 1)));
                float r = dp(20);
                sheet.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
                actions.setBackground(sheet);
                actions.setPadding(dp(16), dp(8), dp(16), dp(16));
                actions.setTranslationY(0);
                text(actions, "Choose how long", 18, "#F4F5F7");
                final String request = uiRequestId;
                for (int minutes : p.choices) {
                    button(actions, minutes + " min", "#22252D", "#F4F5F7", () -> {
                        if (uiChoicesClicked) return;
                        uiChoicesClicked = true;
                        sendAction(p.token, p.showId, () -> startSessionCurrent(p.token, p.showId, minutes, request));
                    });
                }
                actions.setTranslationY(dp(120)); // the system "remove animations" setting skips this
                actions.animate().translationY(0).setDuration(200)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator());
            }
            setLabel(info, uiMessage == null ? "" : uiMessage);
            return;
        }
        if (p.cooldownLeft > 0) {
            if ("emergency".equals(uiActionsState) || uiActionsState.startsWith("choices")) {
                actions.removeAllViews();
                resetActionsStyle();
                uiActionsState = "none";
            }
            uiChoicesKey = "";
            uiRequestId = "";
            uiChoicesClicked = false;
            uiWaitPending = false;
            setLabel(info, String.format(Locale.getDefault(), "Emergency access in %d:%02d",
                    p.cooldownLeft / 60, p.cooldownLeft % 60));
            return;
        }
        if (p.emergencyVisible) {
            uiWaitPending = false;
            if (!"emergency".equals(uiActionsState)) {
                actions.removeAllViews();
                resetActionsStyle();
                uiActionsState = "emergency";
                uiChoicesKey = "";
                uiRequestId = "";
                uiChoicesClicked = false;
                button(actions, "Emergency access", null, "#A3A8B5", () -> {
                    if (uiWaitPending) return;
                    uiWaitPending = true;
                    sendAction(p.token, p.showId, () -> beginWaitCurrent(p.token, p.showId));
                });
            }
            setLabel(info, uiMessage == null ? "" : uiMessage);
            return;
        }
        if (!"none".equals(uiActionsState)) {
            actions.removeAllViews();
            resetActionsStyle();
            uiActionsState = "none";
        }
        uiChoicesKey = "";
        uiRequestId = "";
        uiChoicesClicked = false;
        uiWaitPending = false;
        setLabel(info, uiMessage == null ? "" : uiMessage);
    }

    private void resetActionsStyle() {
        if (actions == null) return;
        actions.setBackground(null);
        actions.setPadding(0, 0, 0, 0);
        actions.setTranslationY(0);
    }

    private LinearLayout build(UiPlan p) {
        String app = p.app;
        Decision why = p.decision;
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
        boolean damaged = p.damaged;
        boolean locked = p.locked;
        LinearLayout body = column();
        body.setGravity(Gravity.CENTER); // short content sits in the middle; long content scrolls
        ScrollView scroll = new ScrollView(this); // keeps the buttons reachable at large font sizes
        scroll.setFillViewport(true);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        text(body, "NoDoomScroll", 13, "#A3A8B5");
        gap(body, 32);
        if (getSharedPreferences("setup", MODE_PRIVATE).getBoolean("stoic", true)) { // Settings > Stoic quotes
            Quotes.Quote quote = p.quote != null ? p.quote : quotes.pick(this);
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
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignored) { } // missing package/icon: the reason still names it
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
        final long token = p.token, showId = p.showId;
        button(root, "Leave", "#FF5A36", "#0E0F13",
                () -> sendAction(token, showId, () -> leaveCurrent(token, showId)));
        actions = column();
        root.addView(actions);
        return root;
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

    private void button(LinearLayout parent, String label, String fill, String color, Runnable onClick) {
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
            if (overlay == null || b.getRootView() != overlay) return;
            safelyUi(onClick);
        });
        var p = new LinearLayout.LayoutParams(-1, dp(52));
        p.topMargin = dp(8);
        parent.addView(b, p);
    }
}

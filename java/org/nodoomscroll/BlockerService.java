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

public class BlockerService extends AccessibilityService {
    /** Recorded next to protected apps so shifted use is visible (spec 6A). Never blocked for it. */
    private static final Set<String> SUBSTITUTES = Set.of("com.google.android.youtube",
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.instagram.android",
            "com.facebook.katana", "com.snapchat.android", "com.twitter.android", "com.reddit.frontpage",
            "com.android.chrome", "org.mozilla.firefox", "com.sec.android.app.sbrowser",
            "com.brave.browser", "com.microsoft.emmx", "com.opera.browser");
    private long lastExempt;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Core core;
    private LinearLayout overlay, actions;
    private TextView info, countdown, facts;
    private final Quotes quotes = new Quotes();
    private long lastEval;
    private boolean evalQueued;
    private View pipCover;
    private String blocked, foreground;
    private long since, lastSave, waitEnd;
    private Typeface regularFace, semiBoldFace;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            handler.postDelayed(this, 1000); // first, so one failure cannot stop enforcement
            safely(BlockerService.this::evaluate);
        }
    };

    @Override
    protected void onServiceConnected() {
        core = Core.get(this);
        core.connected = true;
        Health.connected(this);
        handler.post(tick);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (core == null) return;
        long gap = SystemClock.uptimeMillis() - lastEval;
        if (gap >= 120) {
            safely(this::evaluate);
        } else if (!evalQueued) { // a burst of window events is one check, not dozens
            evalQueued = true;
            handler.postDelayed(() -> { evalQueued = false; safely(this::evaluate); }, 120 - gap);
        }
    }

    @Override
    public void onInterrupt() { }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        if (core != null) {
            core.connected = false;
            if (core.engine.settings.on()) Health.warn(this);
        }
        hide();
        removePip();
        super.onDestroy();
    }

    private void safely(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException x) { // the message only; never screen content
            android.util.Log.e("NoDoomScroll", "enforcement step failed", x);
        }
    }

    private void evaluate() {
        synchronized (core) {
            lastEval = SystemClock.uptimeMillis();
            if (SystemClock.elapsedRealtime() - lastExempt > 30_000) { // keyboard or launcher may change
                core.refreshExempt();
                lastExempt = SystemClock.elapsedRealtime();
            }
            if (!getSystemService(PowerManager.class).isInteractive()) {
                cancelWait();
                hide(); // rebuilt on wake if still blocked
                removePip();
                track(null);
                return;
            }
            Set<String> visible = new LinkedHashSet<>();
            String pipApp = null;
            Rect pipBounds = new Rect();
            for (AccessibilityWindowInfo w : getWindows()) {
                try {
                    if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root == null) continue;
                    CharSequence name = root.getPackageName(); // the package name only, nothing else is read
                    root.recycle(); // required below API 33; harmless after
                    if (name == null) continue;
                    if (w.isInPictureInPictureMode()) { // covered separately, never full screen
                        pipApp = name.toString();
                        w.getBoundsInScreen(pipBounds);
                    } else {
                        visible.add(name.toString());
                    }
                } finally {
                    w.recycle();
                }
            }
            coverPip(pipApp, pipBounds);
            // Our overlay can hide the blocked window from the list.
            if (visible.isEmpty() && blocked != null) visible.add(blocked);
            if (visible.isEmpty()) return;

            Instant now = core.now();
            String target = null, shown = null;
            Decision why = null;
            for (String app : visible) {
                Decision d = core.engine.decide(app, now, ZoneId.systemDefault(), core.boot());
                if (core.engine.settings.apps().contains(app)
                        || (SUBSTITUTES.contains(app) && !core.engine.isExempt(app))) shown = app;
                if (d == Decision.BLOCKED_OUTSIDE_WINDOW || d == Decision.BLOCKED_BUDGET_EXHAUSTED) {
                    target = app;
                    why = d;
                    break;
                }
            }
            track(target == null ? shown : null);
            if (target == null) {
                cancelWait();
                hide();
            } else if (!target.equals(blocked)) {
                cancelWait();
                hide();
                show(target, why);
            } else {
                refreshCountdown();
            }
            if (target != null && target.equals(blocked) && waitEnd > 0) {
                long left = (waitEnd - SystemClock.elapsedRealtime() + 999) / 1000;
                if (left > 0) info.setText(String.format(Locale.getDefault(), "Wait %d:%02d", left / 60, left % 60));
                else offerDurations();
            }
            if (SystemClock.elapsedRealtime() - lastSave > 30_000) {
                core.save();
                lastSave = SystemClock.elapsedRealtime();
            }
        }
    }

    private void coverPip(String app, Rect r) {
        Decision d = app == null ? null
                : core.engine.decide(app, core.now(), ZoneId.systemDefault(), core.boot());
        WindowManager wm = getSystemService(WindowManager.class);
        if (d != Decision.BLOCKED_OUTSIDE_WINDOW && d != Decision.BLOCKED_BUDGET_EXHAUSTED) {
            removePip();
            return;
        }
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(r.width(), r.height(), r.left, r.top,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.OPAQUE);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        if (pipCover == null) {
            pipCover = new View(this);
            pipCover.setBackgroundColor(Color.BLACK);
            wm.addView(pipCover, p);
        } else {
            wm.updateViewLayout(pipCover, p);
        }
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
        if (app != null) core.count(app, "opens", 1);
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
            android.util.Log.e("NoDoomScroll", "block screen failed", x);
            overlay = null;
            info = null;
            countdown = null;
            facts = null;
            actions = null;
            blocked = null;
            performGlobalAction(GLOBAL_ACTION_HOME);
            return;
        }
        overlay = view;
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
        var next = core.engine.nextOpen(now, zone);
        var lock = core.engine.restrictedUntil(now);
        boolean damaged = core.engine.faulted;
        if (damaged || next == null) {
            countdown.setText("");
        } else {
            long secs = Math.max(0, Duration.between(now.atZone(zone).toLocalDateTime(), next).getSeconds());
            countdown.setText((lock != null ? "Unlocks in " : "Opens in ") + clock(secs));
        }
        StringBuilder f = new StringBuilder(factsText);
        if (!damaged) {
            if (next != null) f.append("\nAccess at ").append(
                    java.time.format.DateTimeFormatter.ofPattern("EEE HH:mm").format(next));
            f.append("\nEmergency budget left: ").append(core.engine.remaining(now, zone)).append(" min");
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
        root.setBackgroundColor(Color.parseColor("#0E0F13"));
        root.setPadding(dp(24), dp(48), dp(24), dp(32));
        var zone = ZoneId.systemDefault();
        var now = core.now();
        boolean damaged = core.engine.faulted;
        boolean locked = core.engine.restrictedUntil(now) != null;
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
        button(root, "Leave", "#FF5A36", "#0E0F13", () -> {
            core.count(blocked, "leave", 1);
            cancelWait();
            performGlobalAction(GLOBAL_ACTION_HOME);
        });
        actions = column();
        root.addView(actions);
        if (!damaged && why == Decision.BLOCKED_OUTSIDE_WINDOW) button(actions, "Emergency access", null, "#A3A8B5", () -> {
            int seconds = core.engine.beginWait(blocked, SystemClock.elapsedRealtime(), core.now(), zone);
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
        sheet.setColor(Color.parseColor("#181A20"));
        float r = dp(20);
        sheet.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        actions.setBackground(sheet);
        actions.setPadding(dp(16), dp(8), dp(16), dp(16));
        text(actions, "Choose how long", 18, "#F4F5F7");
        String request = UUID.randomUUID().toString();
        for (int minutes : core.engine.choices(core.now(), ZoneId.systemDefault())) {
            button(actions, minutes + " min", "#22252D", "#F4F5F7", () -> {
                if (core.engine.startSession(request, blocked, minutes, SystemClock.elapsedRealtime(),
                        core.now(), ZoneId.systemDefault(), core.boot())) {
                    core.count(blocked, "sessions", 1);
                    core.save();
                    hide();
                }
            });
        }
        actions.setTranslationY(dp(120)); // the system "remove animations" setting skips this
        actions.animate().translationY(0).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator());
    }

    private void cancelWait() {
        if (waitEnd == 0) return;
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
        v.setTextColor(Color.parseColor(color));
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
        b.setTextColor(Color.parseColor(color));
        var shape = new android.graphics.drawable.GradientDrawable();
        shape.setCornerRadius(dp(14));
        shape.setColor(fill == null ? Color.TRANSPARENT : Color.parseColor(fill));
        b.setBackground(shape);
        b.setOnClickListener(v -> { synchronized (core) { safely(action); } });
        var p = new LinearLayout.LayoutParams(-1, dp(52));
        p.topMargin = dp(8);
        parent.addView(b, p);
    }

    private void hide() {
        View view = overlay;
        overlay = null;
        blocked = null;
        waitEnd = 0;
        if (view == null) return;
        try {
            getSystemService(WindowManager.class).removeView(view);
        } catch (RuntimeException ignored) { } // never attached, or already gone
    }
}

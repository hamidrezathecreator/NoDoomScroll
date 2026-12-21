package org.nodoomscroll.core;

import java.time.*;
import java.util.*;

/** All access decisions. Not thread safe: call from one thread. Times passed in are trusted time. */
public class Engine {
    public enum Decision {
        ALLOWED_NOT_PROTECTED, ALLOWED_SCHEDULED, ALLOWED_EMERGENCY,
        BLOCKED_OUTSIDE_WINDOW, BLOCKED_BUDGET_EXHAUSTED, BLOCKED_APP_LIMIT
    }

    static final Duration DELAY = Duration.ofHours(24), TRIAL = Duration.ofHours(72);
    static final int[] WAITS = {10, 120, 300};

    record Pending(Settings.Change change, Instant at) {}

    public Settings settings = Settings.initial();
    public final Map<String, Pending> pending = new LinkedHashMap<>();
    public boolean faulted;
    private final Set<String> exempt;

    Instant firstActivation, zoneUntil, restrictUntil;
    ZoneId oldZone;
    LocalDate budgetDay;
    // Per-pool spent/sessions; key "" is the global (unpooled) budget.
    final Map<String, Integer> spent = new HashMap<>();
    final Map<String, Integer> sessions = new HashMap<>();
    final Map<String, Long> appMillis = new HashMap<>();
    String sessionApp, lastRequest, waitApp;
    Instant sessionEnd;
    int sessionBoot, waitSeconds;
    long waitStart;

    public Engine(Set<String> exempt) { this.exempt = exempt; }

    public boolean isExempt(String app) { return exempt.contains(app); }

    // ---- settings ----

    public void request(Settings.Change c, Instant now) {
        tick(now);
        if (c.kind() == Settings.Kind.PROTECT && exempt.contains(c.app()))
            throw new IllegalArgumentException("never blockable");
        Settings next = settings.apply(c);
        pending.remove(c.key());
        boolean free = firstActivation == null || now.isBefore(firstActivation.plus(TRIAL));
        if (!free && settings.loosenedBy(next)) {
            pending.put(c.key(), new Pending(c, now.plus(DELAY)));
            return;
        }
        settings = next;
        if (settings.on() && firstActivation == null) firstActivation = now;
    }

    /** Read-only, for display. */
    public Instant pendingAt(String key) { return pending.get(key).at(); }
    public Instant trialEnds() { return firstActivation == null ? null : firstActivation.plus(TRIAL); }
    public Instant activatedAt() { return firstActivation; }

    public void cancel(String key) { pending.remove(key); }

    public void requestGroup(Set<String> apps, boolean protect, Instant now) {
        for (String app : apps) {
            if (app == null || app.isEmpty() || exempt.contains(app))
                throw new IllegalArgumentException("Group contains an essential or invalid app");
        }
        for (String app : apps) request(new Settings.Change(protect ? Settings.Kind.PROTECT : Settings.Kind.UNPROTECT,
                app, 0, null), now);
    }

    public void tick(Instant now) {
        for (var it = pending.values().iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (!now.isBefore(p.at())) {
                settings = settings.apply(p.change());
                it.remove();
            }
        }
    }

    public void zoneChanged(ZoneId from, Instant now) {
        // Keep the earliest zone if it changes again within 24 hours.
        if (zoneUntil == null || !now.isBefore(zoneUntil)) oldZone = from;
        zoneUntil = now.plus(DELAY);
    }

    // ---- decisions ----

    public Decision decide(String app, Instant now, ZoneId zone, int boot) {
        if (exempt.contains(app)) return Decision.ALLOWED_NOT_PROTECTED;
        if (faulted) // settings holds the last known protected apps
            return settings.apps().contains(app)
                    ? Decision.BLOCKED_BUDGET_EXHAUSTED : Decision.ALLOWED_NOT_PROTECTED;
        tick(now);
        boolean locked = isLocked(now, zone);
        if (!settings.apps().contains(app) || (!settings.on() && !locked)) return Decision.ALLOWED_NOT_PROTECTED;
        if (limitRemaining(app, now, zone) == 0) return Decision.BLOCKED_APP_LIMIT;
        boolean scheduled = !locked && open(now, zone, app)
                && (zoneUntil == null || !now.isBefore(zoneUntil) || open(now, oldZone, app));
        if (scheduled) return Decision.ALLOWED_SCHEDULED;
        if (app.equals(sessionApp) && boot == sessionBoot && now.isBefore(sessionEnd))
            return Decision.ALLOWED_EMERGENCY;
        return remainingFor(app, now, zone) > 0
                ? Decision.BLOCKED_OUTSIDE_WINDOW : Decision.BLOCKED_BUDGET_EXHAUSTED;
    }

    // Week bitmap per scope: shared (key null) plus one per scoped app. Rebuilt when settings change.
    private Settings weekFor;
    private final Map<String, BitSet> weeks = new HashMap<>();
    private Set<String> scopedApps;

    private BitSet weekFor(String app) {
        if (weekFor != settings) {
            weeks.clear();
            weekFor = settings;
            scopedApps = new HashSet<>();
            for (Window window : settings.windows().values()) scopedApps.addAll(window.apps());
        }
        boolean own = app != null && scopedApps.contains(app);
        return weeks.computeIfAbsent(own ? app : null, this::buildWeek);
    }

    private BitSet buildWeek(String app) {
        var bits = new BitSet(7 * 1440);
        for (Window window : settings.windows().values()) {
            if (!(app == null ? window.apps().isEmpty() : window.apps().contains(app))) continue;
            Settings.addWindow(bits, window);
        }
        return bits;
    }

    private Settings lockWeekFor;
    private BitSet lockWeek;

    /** Week bitmap of scheduled lock coverage, rebuilt only when settings change. */
    private BitSet lockWeek() {
        if (lockWeekFor != settings) {
            lockWeekFor = settings;
            lockWeek = new BitSet(7 * 1440);
            for (Window w : settings.locks().values()) Settings.addWindow(lockWeek, w);
        }
        return lockWeek;
    }

    private boolean openAt(LocalDateTime t, String app) {
        return weekFor(app).get((t.getDayOfWeek().getValue() - 1) * 1440 + t.getHour() * 60 + t.getMinute());
    }

    /**
     * Next time access opens for `app`, searching 8 days; null if none. While a lock runs, the search
     * starts when it ends.
     */
    public LocalDateTime nextOpen(String app, Instant now, ZoneId zone) {
        Instant lock = lockEnd(now, zone);
        if (lock == Instant.MAX) return null; // locked indefinitely
        Instant from = lock == null ? now : lock;
        var exact = LocalDateTime.ofInstant(from, zone).withNano(0);
        var t = exact.withSecond(0);
        if (from != now && openAt(t, app)) return exact; // the lock ends inside an open window
        int minutes = nextBoundary(app, t, true);
        return minutes < 0 ? null : t.plusMinutes(minutes);
    }

    /** Next time any protected app opens; the earliest across all of them. */
    public LocalDateTime nextOpen(Instant now, ZoneId zone) {
        if (settings.apps().isEmpty()) return nextOpen("", now, zone);
        LocalDateTime soonest = null;
        for (String app : settings.apps()) {
            LocalDateTime at = nextOpen(app, now, zone);
            if (at != null && (soonest == null || at.isBefore(soonest))) soonest = at;
        }
        return soonest;
    }

    /** The app whose next window opens first, or "" when none is protected. */
    public String nextApp(Instant now, ZoneId zone) {
        String who = null;
        LocalDateTime soonest = null;
        for (String app : settings.apps()) {
            LocalDateTime at = nextOpen(app, now, zone);
            if (at != null && (soonest == null || at.isBefore(soonest))) { soonest = at; who = app; }
        }
        return who == null ? "" : who;
    }

    /** If access is open now for `app`, the first minute it is not (searching 8 days). */
    public LocalDateTime closesAt(String app, Instant now, ZoneId zone) {
        if (!open(now, zone, app) || isLocked(now, zone)) return null;
        var t = LocalDateTime.ofInstant(now, zone).withSecond(0).withNano(0);
        int minutes = nextBoundary(app, t, false);
        return minutes < 0 ? null : t.plusMinutes(minutes);
    }

    private int nextBoundary(String app, LocalDateTime minute, boolean open) {
        BitSet week = weekFor(app);
        int length = 7 * 1440;
        int index = (minute.getDayOfWeek().getValue() - 1) * 1440 + minute.getHour() * 60 + minute.getMinute();
        int next = open ? week.nextSetBit(index + 1) : week.nextClearBit(index + 1);
        if (next >= 0 && next < length) return next - index;
        next = open ? week.nextSetBit(0) : week.nextClearBit(0);
        return next >= 0 && next < length ? length - index + next : -1;
    }

    public Instant windowStartsAt(String app, Instant now, ZoneId zone) {
        if (!open(now, zone, app) || isLocked(now, zone)) return null;
        var minute = LocalDateTime.ofInstant(now, zone).withSecond(0).withNano(0);
        BitSet week = weekFor(app);
        int index = (minute.getDayOfWeek().getValue() - 1) * 1440 + minute.getHour() * 60 + minute.getMinute();
        int previous = week.previousClearBit(index - 1);
        if (previous >= 0) return minute.minusMinutes(index - previous - 1).atZone(zone).toInstant();
        previous = week.previousClearBit(7 * 1440 - 1);
        return previous < 0 ? null : minute.minusMinutes(index + 7 * 1440 - previous - 1).atZone(zone).toInstant();
    }

    /** Earliest close across protected apps that are open now; null if none. */
    public LocalDateTime closesAt(Instant now, ZoneId zone) {
        LocalDateTime soonest = null;
        String who = "";
        for (String app : settings.apps().isEmpty() ? Collections.singletonList("") : settings.apps()) {
            LocalDateTime at = closesAt(app, now, zone);
            if (at != null && (soonest == null || at.isBefore(soonest))) { soonest = at; who = app; }
        }
        closingApp = who;
        return soonest;
    }

    /** Set by the last closesAt(now, zone) call: the app whose window closes first ("" if shared/none). */
    private String closingApp = "";

    public String closesApp() { return closingApp; }

    private boolean open(Instant now, ZoneId zone, String app) {
        return openAt(LocalDateTime.ofInstant(now, zone), app);
    }

    // ---- focus lock (manual + scheduled) ----

    /** Blocks every protected app from now until now + minutes, whatever the windows say. It only ever grows. */
    public void restrictFor(int minutes, Instant now) {
        tick(now);
        if (minutes < 1 || minutes > 1440) throw new IllegalArgumentException("choose 1 minute to 24 hours");
        if (settings.apps().isEmpty()) throw new IllegalArgumentException("protect at least one app first");
        Instant end = now.plus(Duration.ofMinutes(minutes));
        if (restrictUntil == null || end.isAfter(restrictUntil)) restrictUntil = end;
    }

    /** The end of the running manual focus lock, or null. */
    public Instant restrictedUntil(Instant now) {
        return restrictUntil != null && now.isBefore(restrictUntil) ? restrictUntil : null;
    }

    /** The end of the next contiguous scheduled lock (touching locks merge), or null. Instant.MAX if never. */
    private Instant scheduledLockEnd(Instant now, ZoneId zone) {
        if (settings.locks().isEmpty()) return null;
        var t = LocalDateTime.ofInstant(now, zone).withSecond(0).withNano(0);
        int index = (t.getDayOfWeek().getValue() - 1) * 1440 + t.getHour() * 60 + t.getMinute();
        BitSet week = lockWeek();
        if (!week.get(index)) return null;
        // Walk forward while covered; wrap at week end (a full-week lock never ends).
        int length = 7 * 1440;
        int next = week.nextClearBit(index + 1);
        if (next >= length) {
            int first = week.nextClearBit(0);
            if (first >= length) return Instant.MAX; // covers the whole week
            next = length + first;
        }
        return t.plusMinutes(next - index).atZone(zone).toInstant();
    }

    private boolean lockAt(LocalDateTime t) {
        return lockWeek().get((t.getDayOfWeek().getValue() - 1) * 1440 + t.getHour() * 60 + t.getMinute());
    }

    /** Whether a lock (manual or scheduled) is active now. */
    public boolean isLocked(Instant now, ZoneId zone) {
        return restrictedUntil(now) != null || scheduledLockEnd(now, zone) != null;
    }

    /** The end of the active lock (manual or scheduled), or null. */
    public Instant lockEnd(Instant now, ZoneId zone) {
        Instant manual = restrictedUntil(now);
        Instant sched = scheduledLockEnd(now, zone);
        if (manual == null) return sched;
        if (sched == null) return manual;
        return manual.isAfter(sched) ? manual : sched;
    }

    /** The end of the running emergency session on this boot, or null. */
    public Instant sessionEndsAt(Instant now, int boot) {
        return sessionApp != null && boot == sessionBoot && sessionEnd != null && now.isBefore(sessionEnd)
                ? sessionEnd : null;
    }

    // ---- budget pools, limits and wait ----

    /** The pool key for an app: the pool name it belongs to, or "" for the global budget. */
    private String poolOf(String app) {
        for (var entry : settings.pools().entrySet()) {
            if (entry.getValue().apps().contains(app)) return entry.getKey();
        }
        return "";
    }

    private void rollDay(Instant now, ZoneId zone) {
        LocalDate day = LocalDateTime.ofInstant(now, zone).minusMinutes(settings.reset()).toLocalDate();
        if (budgetDay == null || day.isAfter(budgetDay)) { // only ever moves forward
            budgetDay = day;
            spent.clear();
            sessions.clear();
            appMillis.clear();
        }
    }

    /** Remaining global emergency minutes (unpooled budget). */
    public int remaining(Instant now, ZoneId zone) {
        return remainingPool("", now, zone);
    }

    /** Remaining emergency minutes in a pool ("" is the global budget). */
    public int remainingPool(String pool, Instant now, ZoneId zone) {
        rollDay(now, zone);
        int total = pool.isEmpty() ? settings.budget()
                : settings.pools().containsKey(pool) ? settings.pools().get(pool).budget() : settings.budget();
        return Math.max(0, total - spent.getOrDefault(pool, 0));
    }

    /** Remaining emergency minutes for the app's pool (or global). */
    public int remainingFor(String app, Instant now, ZoneId zone) {
        return remainingPool(poolOf(app), now, zone);
    }

    public void recordUsage(String app, long millis, Instant now, ZoneId zone) {
        if (millis < 0) throw new IllegalArgumentException("negative usage");
        rollDay(now, zone);
        if (settings.apps().contains(app)) {
            Instant resetAt = budgetDay.atStartOfDay().plusMinutes(settings.reset()).atZone(zone).toInstant();
            millis = Math.min(millis, Math.max(0, Duration.between(resetAt, now).toMillis()));
            long used = appMillis.getOrDefault(app, 0L);
            appMillis.put(app, used + Math.min(millis, 86_400_000L - used));
        }
    }

    public long limitRemaining(String app, Instant now, ZoneId zone) {
        rollDay(now, zone);
        Integer limit = settings.limits().get(app);
        return limit == null ? Long.MAX_VALUE : Math.max(0, limit * 60_000L - appMillis.getOrDefault(app, 0L));
    }

    /** Remaining cooldown after the last emergency session, in seconds; 0 while a session runs or when none. */
    public int cooldownRemaining(Instant now) {
        if (settings.cooldown() == 0 || sessionEnd == null || now.isBefore(sessionEnd)) return 0;
        Instant end = sessionEnd.plus(Duration.ofMinutes(settings.cooldown()));
        if (!now.isBefore(end)) return 0;
        long left = Duration.between(now, end).getSeconds();
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1, left));
    }

    public Instant accessEndsAt(String app, Instant now, ZoneId zone, int boot) {
        Decision decision = decide(app, now, zone, boot);
        Instant end = decision == Decision.ALLOWED_EMERGENCY ? sessionEndsAt(now, boot) : null;
        if (decision == Decision.ALLOWED_SCHEDULED) {
            var closes = closesAt(app, now, zone);
            if (closes != null) end = closes.atZone(zone).toInstant();
            if (oldZone != null && zoneUntil != null && now.isBefore(zoneUntil)) {
                var oldClose = closesAt(app, now, oldZone);
                Instant oldEnd = oldClose == null ? null : oldClose.atZone(oldZone).toInstant();
                if (oldEnd != null && (end == null || oldEnd.isBefore(end))) end = oldEnd;
            }
        }
        if (decision != Decision.ALLOWED_EMERGENCY && decision != Decision.ALLOWED_SCHEDULED) return null;
        long left = limitRemaining(app, now, zone);
        Instant limit = left == Long.MAX_VALUE ? null : now.plusMillis(left);
        return limit != null && (end == null || limit.isBefore(end)) ? limit : end;
    }

    public List<Integer> choices(Instant now, ZoneId zone) {
        return choices(remaining(now, zone));
    }

    public List<Integer> choices(String app, Instant now, ZoneId zone) {
        long cap = limitRemaining(app, now, zone);
        int left = remainingFor(app, now, zone);
        if (cap != Long.MAX_VALUE) left = Math.min(left, (int) ((cap + 59_999) / 60_000));
        return choices(left);
    }

    private List<Integer> choices(int left) {
        var out = new ArrayList<Integer>();
        for (int m : new int[] {1, 2, 5}) if (m <= left) out.add(m);
        if (left > 0 && left < 5 && !out.contains(left)) out.add(left);
        return out;
    }

    /** elapsed is elapsedRealtime in milliseconds. Returns the wait in seconds. */
    public int beginWait(String app, long elapsed, Instant now, ZoneId zone) {
        if (faulted || remainingFor(app, now, zone) == 0 || limitRemaining(app, now, zone) == 0)
            throw new IllegalStateException("no emergency access");
        if (cooldownRemaining(now) > 0) throw new IllegalStateException("emergency access is cooling down");
        waitApp = app;
        waitStart = elapsed;
        int level = settings.level() + sessions.getOrDefault(poolOf(app), 0);
        return waitSeconds = WAITS[Math.min(2, level)];
    }

    public void cancelWait() { waitApp = null; }

    /** The app a wait is running for, or null. */
    public String waitingApp() { return waitApp; }

    /** elapsedRealtime millis when the running wait ends, or 0 when no wait is running. */
    public long waitEndElapsed() { return waitApp == null ? 0 : waitStart + waitSeconds * 1000L; }

    public boolean startSession(String requestId, String app, int minutes, long elapsed,
                                Instant now, ZoneId zone, int boot) {
        if (requestId.equals(lastRequest)) return true; // retry: already charged
        if (faulted || !app.equals(waitApp) || elapsed - waitStart < waitSeconds * 1000L
                || !choices(app, now, zone).contains(minutes) || limitRemaining(app, now, zone) == 0
                || cooldownRemaining(now) > 0) return false;
        String key = poolOf(app);
        spent.merge(key, minutes, Integer::sum);
        sessions.merge(key, 1, Integer::sum);
        sessionApp = app;
        sessionEnd = now.plus(Duration.ofMinutes(minutes));
        sessionBoot = boot;
        lastRequest = requestId;
        waitApp = null;
        return true;
    }
}

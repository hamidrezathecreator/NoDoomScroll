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
    int spent, sessions;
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
        boolean locked = restrictedUntil(now) != null;
        if (!settings.apps().contains(app) || (!settings.on() && !locked)) return Decision.ALLOWED_NOT_PROTECTED;
        if (limitRemaining(app, now, zone) == 0) return Decision.BLOCKED_APP_LIMIT;
        boolean scheduled = !locked && open(now, zone)
                && (zoneUntil == null || !now.isBefore(zoneUntil) || open(now, oldZone));
        if (scheduled) return Decision.ALLOWED_SCHEDULED;
        if (app.equals(sessionApp) && boot == sessionBoot && now.isBefore(sessionEnd))
            return Decision.ALLOWED_EMERGENCY;
        return remaining(now, zone) > 0
                ? Decision.BLOCKED_OUTSIDE_WINDOW : Decision.BLOCKED_BUDGET_EXHAUSTED;
    }

    private static final LocalDateTime MONDAY = LocalDateTime.of(2024, 1, 1, 0, 0);
    private Settings weekFor;
    private BitSet week;

    /** Every minute of the week covered by a window, rebuilt only when the settings change. */
    private BitSet week() {
        if (weekFor != settings) {
            var bits = new BitSet(7 * 1440);
            for (int i = 0; i < 7 * 1440; i++) {
                var t = MONDAY.plusMinutes(i);
                if (settings.windows().values().stream().anyMatch(w -> w.contains(t))) bits.set(i);
            }
            week = bits;
            weekFor = settings;
        }
        return week;
    }

    private boolean openAt(LocalDateTime t) {
        return week().get((t.getDayOfWeek().getValue() - 1) * 1440 + t.getHour() * 60 + t.getMinute());
    }

    /**
     * Next time access opens, searching 8 days; null if none. While a focus lock runs, the search starts
     * when it ends.
     */
    public LocalDateTime nextOpen(Instant now, ZoneId zone) {
        Instant from = restrictedUntil(now) == null ? now : restrictUntil;
        var exact = LocalDateTime.ofInstant(from, zone).withNano(0);
        var t = exact.withSecond(0);
        if (from != now && openAt(t)) return exact; // the lock ends inside an open window
        for (int i = 1; i <= 8 * 1440; i++) {
            var at = t.plusMinutes(i);
            if (openAt(at)) return at;
        }
        return null;
    }

    /** If access is open now, the first minute it is not (searching 8 days); null if not open or never closes. */
    public LocalDateTime closesAt(Instant now, ZoneId zone) {
        if (!open(now, zone) || restrictedUntil(now) != null) return null;
        var t = LocalDateTime.ofInstant(now, zone).withSecond(0).withNano(0);
        for (int i = 1; i <= 8 * 1440; i++) {
            var at = t.plusMinutes(i);
            if (!openAt(at)) return at;
        }
        return null;
    }

    private boolean open(Instant now, ZoneId zone) {
        return openAt(LocalDateTime.ofInstant(now, zone));
    }

    // ---- focus lock ----

    /** Blocks every protected app from now until now + minutes, whatever the windows say. It only ever grows. */
    public void restrictFor(int minutes, Instant now) {
        tick(now);
        if (minutes < 1 || minutes > 1440) throw new IllegalArgumentException("choose 1 minute to 24 hours");
        if (settings.apps().isEmpty()) throw new IllegalArgumentException("protect at least one app first");
        Instant end = now.plus(Duration.ofMinutes(minutes));
        if (restrictUntil == null || end.isAfter(restrictUntil)) restrictUntil = end;
    }

    /** The end of a running focus lock, or null. */
    public Instant restrictedUntil(Instant now) {
        return restrictUntil != null && now.isBefore(restrictUntil) ? restrictUntil : null;
    }

    /** The end of the running emergency session on this boot, or null. */
    public Instant sessionEndsAt(Instant now, int boot) {
        return sessionApp != null && boot == sessionBoot && sessionEnd != null && now.isBefore(sessionEnd)
                ? sessionEnd : null;
    }

    // ---- budget and wait ----

    public int remaining(Instant now, ZoneId zone) {
        LocalDate day = LocalDateTime.ofInstant(now, zone).minusMinutes(settings.reset()).toLocalDate();
        if (budgetDay == null || day.isAfter(budgetDay)) { // only ever moves forward
            budgetDay = day;
            spent = 0;
            sessions = 0;
            appMillis.clear();
        }
        return Math.max(0, settings.budget() - spent);
    }

    public void recordUsage(String app, long millis, Instant now, ZoneId zone) {
        if (millis < 0) throw new IllegalArgumentException("negative usage");
        remaining(now, zone);
        if (settings.apps().contains(app)) {
            Instant resetAt = budgetDay.atStartOfDay().plusMinutes(settings.reset()).atZone(zone).toInstant();
            millis = Math.min(millis, Math.max(0, Duration.between(resetAt, now).toMillis()));
            long used = appMillis.getOrDefault(app, 0L);
            appMillis.put(app, used + Math.min(millis, 86_400_000L - used));
        }
    }

    public long limitRemaining(String app, Instant now, ZoneId zone) {
        remaining(now, zone);
        Integer limit = settings.limits().get(app);
        return limit == null ? Long.MAX_VALUE : Math.max(0, limit * 60_000L - appMillis.getOrDefault(app, 0L));
    }

    public Instant accessEndsAt(String app, Instant now, ZoneId zone, int boot) {
        Decision decision = decide(app, now, zone, boot);
        Instant end = decision == Decision.ALLOWED_EMERGENCY ? sessionEndsAt(now, boot) : null;
        if (decision == Decision.ALLOWED_SCHEDULED) {
            var closes = closesAt(now, zone);
            if (closes != null) end = closes.atZone(zone).toInstant();
            if (oldZone != null && zoneUntil != null && now.isBefore(zoneUntil)) {
                var oldClose = closesAt(now, oldZone);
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
        int left = remaining(now, zone);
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
        if (faulted || remaining(now, zone) == 0 || limitRemaining(app, now, zone) == 0)
            throw new IllegalStateException("no emergency access");
        waitApp = app;
        waitStart = elapsed;
        return waitSeconds = WAITS[Math.min(2, settings.level() + sessions)];
    }

    public void cancelWait() { waitApp = null; }

    public boolean startSession(String requestId, String app, int minutes, long elapsed,
                                Instant now, ZoneId zone, int boot) {
        if (requestId.equals(lastRequest)) return true; // retry: already charged
        if (faulted || !app.equals(waitApp) || elapsed - waitStart < waitSeconds * 1000L
                || !choices(app, now, zone).contains(minutes) || limitRemaining(app, now, zone) == 0) return false;
        spent += minutes;
        sessions++;
        sessionApp = app;
        sessionEnd = now.plus(Duration.ofMinutes(minutes));
        sessionBoot = boot;
        lastRequest = requestId;
        waitApp = null;
        return true;
    }
}

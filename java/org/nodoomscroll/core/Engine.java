package org.nodoomscroll.core;

import java.time.*;
import java.util.*;

/** All access decisions. Not thread safe: call from one thread. Times passed in are trusted time. */
public class Engine {
    public enum Decision {
        ALLOWED_NOT_PROTECTED, ALLOWED_SCHEDULED, ALLOWED_EMERGENCY,
        BLOCKED_OUTSIDE_WINDOW, BLOCKED_BUDGET_EXHAUSTED
    }

    static final Duration DELAY = Duration.ofHours(24), TRIAL = Duration.ofHours(72);
    static final int[] WAITS = {10, 120, 300};

    record Pending(Settings.Change change, Instant at) {}

    public Settings settings = Settings.initial();
    public final Map<String, Pending> pending = new LinkedHashMap<>();
    public boolean faulted;
    private final Set<String> exempt;

    Instant firstActivation, zoneUntil;
    ZoneId oldZone;
    LocalDate budgetDay;
    int spent, sessions;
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
        if (!settings.on() || !settings.apps().contains(app)) return Decision.ALLOWED_NOT_PROTECTED;
        boolean scheduled = open(now, zone)
                && (zoneUntil == null || !now.isBefore(zoneUntil) || open(now, oldZone));
        if (scheduled) return Decision.ALLOWED_SCHEDULED;
        if (app.equals(sessionApp) && boot == sessionBoot && now.isBefore(sessionEnd))
            return Decision.ALLOWED_EMERGENCY;
        return remaining(now, zone) > 0
                ? Decision.BLOCKED_OUTSIDE_WINDOW : Decision.BLOCKED_BUDGET_EXHAUSTED;
    }

    /** Next time a window is open, searching 8 days; null if none. */
    public LocalDateTime nextOpen(Instant now, ZoneId zone) {
        var t = LocalDateTime.ofInstant(now, zone).withSecond(0).withNano(0);
        for (int i = 1; i <= 8 * 1440; i++) {
            var at = t.plusMinutes(i);
            if (settings.windows().values().stream().anyMatch(w -> w.contains(at))) return at;
        }
        return null;
    }

    /** If a window is open now, the first minute it is not (searching 8 days); null if not open or never closes. */
    public LocalDateTime closesAt(Instant now, ZoneId zone) {
        if (!open(now, zone)) return null;
        var t = LocalDateTime.ofInstant(now, zone).withSecond(0).withNano(0);
        for (int i = 1; i <= 8 * 1440; i++) {
            var at = t.plusMinutes(i);
            if (settings.windows().values().stream().noneMatch(w -> w.contains(at))) return at;
        }
        return null;
    }

    private boolean open(Instant now, ZoneId zone) {
        var t = LocalDateTime.ofInstant(now, zone);
        return settings.windows().values().stream().anyMatch(w -> w.contains(t));
    }

    // ---- budget and wait ----

    public int remaining(Instant now, ZoneId zone) {
        LocalDate day = LocalDateTime.ofInstant(now, zone).minusMinutes(settings.reset()).toLocalDate();
        if (budgetDay == null || day.isAfter(budgetDay)) { // only ever moves forward
            budgetDay = day;
            spent = 0;
            sessions = 0;
        }
        return Math.max(0, settings.budget() - spent);
    }

    public List<Integer> choices(Instant now, ZoneId zone) {
        int left = remaining(now, zone);
        var out = new ArrayList<Integer>();
        for (int m : new int[] {1, 2, 5}) if (m <= left) out.add(m);
        if (left > 0 && left < 5 && !out.contains(left)) out.add(left);
        return out;
    }

    /** elapsed is elapsedRealtime in milliseconds. Returns the wait in seconds. */
    public int beginWait(String app, long elapsed, Instant now, ZoneId zone) {
        if (faulted || remaining(now, zone) == 0) throw new IllegalStateException("no emergency access");
        waitApp = app;
        waitStart = elapsed;
        return waitSeconds = WAITS[Math.min(2, settings.level() + sessions)];
    }

    public void cancelWait() { waitApp = null; }

    public boolean startSession(String requestId, String app, int minutes, long elapsed,
                                Instant now, ZoneId zone, int boot) {
        if (requestId.equals(lastRequest)) return true; // retry: already charged
        if (faulted || !app.equals(waitApp) || elapsed - waitStart < waitSeconds * 1000L
                || !choices(now, zone).contains(minutes)) return false;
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

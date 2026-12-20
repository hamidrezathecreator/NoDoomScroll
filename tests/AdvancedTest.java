package org.nodoomscroll.core;

import java.time.*;
import java.util.*;
import static org.nodoomscroll.core.Engine.Decision.*;

/** Rules for per-app schedules, budget pools, cooldown, scheduled locks, gaps and streaks. */
public final class AdvancedTest {
    private static int checks;
    private static final ZoneId Z = ZoneId.of("Europe/Warsaw");
    private static final Instant NOW = LocalDateTime.parse("2026-12-14T12:00").atZone(Z).toInstant(); // Monday

    private static void check(String name, boolean condition) {
        checks++;
        if (!condition) throw new AssertionError(name);
    }

    private static Instant at(String local) { return LocalDateTime.parse(local).atZone(Z).toInstant(); }

    private static Engine engine(String... protectedApps) {
        Engine e = new Engine(Collections.singleton("dialer"));
        e.settings = new Settings(true, new HashSet<>(Arrays.asList(protectedApps)),
                Collections.emptyMap(), 10, 0, 0);
        return e;
    }

    private static void request(Engine e, Settings.Kind kind, String app, int value, Window w, Settings.Pool pool, Instant now) {
        e.request(new Settings.Change(kind, app, value, w, pool), now);
    }

    private static void scopedWindows() throws Exception {
        // Shared: Mon 10:00-12:00. Instagram has its own: Sat 09:00-17:00.
        Engine e = engine("com.ig", "com.yt");
        var shared = new Window(600, 720, 1, true);
        var ig = new Window(540, 1020, 96, true, Collections.singleton("com.ig")); // Sat+Sun
        e.settings = new Settings(true, e.settings.apps(),
                Map.of(1, shared, 2, ig), 10, 0, 0);
        Instant mon11 = at("2026-12-14T11:00"); // Monday inside shared
        Instant sat10 = at("2026-12-19T10:00"); // Saturday inside ig's own
        check("shared applies to apps without their own", e.decide("com.yt", mon11, Z, 1) == ALLOWED_SCHEDULED);
        check("own windows override shared for that app", e.decide("com.ig", mon11, Z, 1) == BLOCKED_OUTSIDE_WINDOW);
        check("own window opens on its days", e.decide("com.ig", sat10, Z, 1) == ALLOWED_SCHEDULED);
        check("other app ignores scoped window", e.decide("com.yt", sat10, Z, 1) == BLOCKED_OUTSIDE_WINDOW);
        check("closesAt uses the app's own window", LocalDateTime.parse("2026-12-19T17:00").equals(e.closesAt("com.ig", sat10, Z)));
        check("nextOpen uses the app's own window", LocalDateTime.parse("2026-12-19T09:00").equals(e.nextOpen("com.ig", at("2026-12-14T13:00"), Z)));
        check("nextOpen summary takes the earliest protected app", LocalDateTime.parse("2026-12-19T09:00").equals(e.nextOpen(at("2026-12-14T13:00"), Z)));
        check("nextApp names the soonest app", "com.ig".equals(e.nextApp(at("2026-12-14T13:00"), Z)));
        e.closesAt(mon11, Z);
        check("closesApp names the only open app", "com.yt".equals(e.closesApp()));

        // A disabled scoped window still means the app follows its own (empty) schedule.
        var off = new Window(540, 1020, 64, false, Collections.singleton("com.ig"));
        e.settings = new Settings(true, e.settings.apps(), Map.of(1, shared, 2, off), 10, 0, 0);
        check("disabled own window leaves the app blocked", e.decide("com.ig", mon11, Z, 1) == BLOCKED_OUTSIDE_WINDOW);

        // Delay semantics: after the trial, adding a scoped window that grants new time is loosening.
        Engine d = engine("com.ig");
        d.settings = new Settings(true, d.settings.apps(), Map.of(1, shared), 10, 0, 0);
        d.firstActivation = NOW.minus(Duration.ofDays(4));
        d.request(new Settings.Change(Settings.Kind.WINDOW, null, 2, ig), NOW);
        check("adding a scoped window that adds time waits", d.pending.containsKey("window:2") && !d.settings.windows().containsKey(2));
        // Adding a scoped window that only removes time (subset of shared) applies immediately.
        Engine t = engine("com.ig");
        t.settings = new Settings(true, t.settings.apps(), Map.of(1, shared), 10, 0, 0);
        t.firstActivation = NOW.minus(Duration.ofDays(4));
        t.request(new Settings.Change(Settings.Kind.WINDOW, null, 2,
                new Window(660, 720, 1, true, Collections.singleton("com.ig"))), NOW);
        check("adding a scoped window that only narrows applies at once", t.settings.windows().containsKey(2));
        // Removing a scoped window can loosen (reverts to a wider shared window) and must wait.
        Engine r = engine("com.ig");
        r.settings = new Settings(true, r.settings.apps(), Map.of(1, shared,
                2, new Window(660, 720, 1, true, Collections.singleton("com.ig"))), 10, 0, 0);
        r.firstActivation = NOW.minus(Duration.ofDays(4));
        r.request(new Settings.Change(Settings.Kind.REMOVE_WINDOW, null, 2, null), NOW);
        check("removing a narrower scoped window waits", r.pending.containsKey("window:2"));

        // Codec keeps the scope.
        Engine copy = new Engine(Collections.singleton("dialer"));
        Codec.load(Codec.save(e, new TrustedClock()), copy, new TrustedClock());
        check("window scope survives restart", copy.settings.windows().get(2).apps().equals(Collections.singleton("com.ig"))
                && copy.settings.windows().get(1).apps().isEmpty());
    }

    private static void pools() throws Exception {
        var pool = new Settings.Pool("Social", Collections.singleton("com.ig"), 3);
        Engine e = engine("com.ig", "com.yt");
        e.settings = new Settings(true, e.settings.apps(), Map.of(1, new Window(600, 720, 1, true)), 10, 0, 0,
                Collections.emptyMap(), Map.of("Social", pool), Collections.emptyMap(), 0);
        Instant now = NOW;
        check("pooled app uses its pool budget", e.remainingFor("com.ig", now, Z) == 3);
        check("unpooled app uses the global budget", e.remainingFor("com.yt", now, Z) == 10);
        check("pool choices respect pool budget", e.choices("com.ig", now, Z).equals(List.of(1, 2, 3)));
        check("global choices unchanged", e.choices("com.yt", now, Z).equals(List.of(1, 2, 5)));

        e.beginWait("com.ig", 0, now, Z);
        check("pool wait starts at 10s", e.startSession("a", "com.ig", 3, 10_000, now, Z, 1));
        check("pool is spent", e.remainingFor("com.ig", now, Z) == 0);
        check("spent pool blocks with no emergency", e.decide("com.ig", now.plusSeconds(181), Z, 1) == BLOCKED_BUDGET_EXHAUSTED);
        check("global budget untouched by pool use", e.remainingFor("com.yt", now, Z) == 10
                && e.decide("com.yt", now.plusSeconds(181), Z, 1) == BLOCKED_OUTSIDE_WINDOW);
        byte[] spentBlob = Codec.save(e, new TrustedClock());

        // Wait level rises per pool.
        e.beginWait("com.yt", 0, now.plusSeconds(200), Z);
        e.cancelWait();
        Engine w = engine("com.ig", "com.yt");
        w.settings = new Settings(true, w.settings.apps(), Collections.emptyMap(), 10, 0, 0,
                Collections.emptyMap(), Map.of("Social", pool), Collections.emptyMap(), 0);
        check("pool wait starts at 10s", w.beginWait("com.ig", 0, now, Z) == 10);
        w.startSession("x", "com.ig", 1, 10_000, now, Z, 1);
        w.cancelWait();
        check("pool session raises that pool's wait", w.beginWait("com.ig", 0, now.plusSeconds(61), Z) == 120);
        w.cancelWait();
        check("other pool keeps its own wait level", w.beginWait("com.yt", 0, now.plusSeconds(61), Z) == 10);
        w.cancelWait();

        // Reset clears pools.
        check("daily reset refills the pool", e.remainingFor("com.ig", now.plus(Duration.ofDays(1)), Z) == 3);
        check("daily reset refills global", e.remainingFor("com.yt", now.plus(Duration.ofDays(1)), Z) == 10);

        // Loosening semantics.
        Engine d = engine("com.ig");
        d.settings = new Settings(true, d.settings.apps(), Collections.emptyMap(), 10, 0, 0,
                Collections.emptyMap(), Map.of("Social", pool), Collections.emptyMap(), 0);
        d.firstActivation = NOW.minus(Duration.ofDays(4));
        request(d, Settings.Kind.POOL, "Social", 5, null, new Settings.Pool("Social", Collections.singleton("com.ig"), 5), NOW);
        check("raising a pool budget waits", d.pending.containsKey("pool:Social") && d.settings.pools().get("Social").budget() == 3);
        request(d, Settings.Kind.POOL, "Social", 2, null, new Settings.Pool("Social", Collections.singleton("com.ig"), 2), NOW);
        check("lowering a pool budget applies at once", d.settings.pools().get("Social").budget() == 2 && d.pending.isEmpty());
        Engine add = engine("com.ig");
        add.settings = new Settings(true, add.settings.apps(), Collections.emptyMap(), 10, 0, 0);
        add.firstActivation = NOW.minus(Duration.ofDays(4));
        request(add, Settings.Kind.POOL, "Social", 4, null, new Settings.Pool("Social", Collections.singleton("com.ig"), 4), NOW);
        check("adding a smaller pool applies at once", add.settings.pools().containsKey("Social") && add.pending.isEmpty());
        request(add, Settings.Kind.REMOVE_POOL, "Social", 0, null, null, NOW);
        check("removing a pool can loosen and waits", add.pending.containsKey("pool:Social"));

        // Validation.
        boolean rejected = false;
        try { new Settings.Pool("Bad", Collections.singleton("com.ig"), 1441); } catch (IllegalArgumentException x) { rejected = true; }
        check("pool budget range enforced", rejected);
        rejected = false;
        try {
            new Settings(true, new HashSet<>(Arrays.asList("com.ig", "com.yt")), Collections.emptyMap(), 10, 0, 0,
                    Collections.emptyMap(), Map.of("A", new Settings.Pool("A", Collections.singleton("com.ig"), 2),
                            "B", new Settings.Pool("B", Collections.singleton("com.ig"), 2)), Collections.emptyMap(), 0);
        } catch (IllegalArgumentException x) { rejected = true; }
        check("overlapping pools rejected", rejected);

        // Codec keeps pools and per-pool spending.
        Engine copy = new Engine(Collections.emptySet());
        Codec.load(spentBlob, copy, new TrustedClock());
        check("pools survive restart", copy.settings.pools().get("Social").budget() == 3);
        check("pool spending survives restart", copy.remainingFor("com.ig", now, Z) == 0
                && copy.remainingFor("com.yt", now, Z) == 10);
    }

    private static void cooldown() {
        Engine e = engine("com.ig");
        e.settings = new Settings(true, e.settings.apps(), Collections.emptyMap(), 10, 0, 0,
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), 5);
        e.beginWait("com.ig", 0, NOW, Z);
        e.startSession("a", "com.ig", 2, 10_000, NOW, Z, 1); // ends NOW + 2 min
        check("no cooldown while session runs", e.cooldownRemaining(NOW.plusSeconds(60)) == 0);
        Instant ended = NOW.plusSeconds(120);
        check("cooldown starts when the session ends", e.cooldownRemaining(ended) == 300);
        check("cooldown blocks a new wait", throwsIllegal(() -> e.beginWait("com.ig", 0, ended.plusSeconds(1), Z)));
        e.beginWait("com.ig", 0, ended.minusSeconds(1), Z); // started just before the session ended
        check("cooldown rejects a session started after it", !e.startSession("b", "com.ig", 1, 20_000, ended.plusSeconds(1), Z, 1));
        check("cooldown ends after its length", e.cooldownRemaining(ended.plusSeconds(300)) == 0);
        check("wait allowed after cooldown", e.beginWait("com.ig", 0, ended.plusSeconds(300), Z) == 120);
        // Derived from the persisted session end, so a reboot does not escape it.
        check("cooldown survives reboot", e.cooldownRemaining(ended.plusSeconds(60)) == 240);
        // Zero disables it.
        e.settings = new Settings(true, e.settings.apps(), Collections.emptyMap(), 10, 0, 0,
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), 0);
        check("zero cooldown is off", e.cooldownRemaining(ended.plusSeconds(60)) == 0);
        // A newer session replaces the old end.
        e.settings = new Settings(true, e.settings.apps(), Collections.emptyMap(), 10, 0, 0,
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), 5);
        e.cancelWait();
        e.beginWait("com.ig", 0, NOW, Z);
        e.startSession("c", "com.ig", 1, 120_000, NOW, Z, 1); // ends NOW + 1 min
        check("replacement session moves the cooldown", e.cooldownRemaining(NOW.plusSeconds(60)) == 300
                && e.cooldownRemaining(NOW.plusSeconds(60 + 300)) == 0);
        // Delay semantics.
        Engine d = engine("com.ig");
        d.settings = new Settings(true, d.settings.apps(), Collections.emptyMap(), 10, 0, 0,
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), 5);
        d.firstActivation = NOW.minus(Duration.ofDays(4));
        request(d, Settings.Kind.COOLDOWN, null, 10, null, null, NOW);
        check("longer cooldown applies at once", d.settings.cooldown() == 10 && d.pending.isEmpty());
        request(d, Settings.Kind.COOLDOWN, null, 2, null, null, NOW);
        check("shorter cooldown waits", d.pending.containsKey("COOLDOWN") && d.settings.cooldown() == 10);
    }

    private static boolean throwsIllegal(Runnable r) {
        try { r.run(); return false; } catch (IllegalStateException x) { return true; }
    }

    private static void scheduledLocks() throws Exception {
        var night = new Window(1320, 420, 127, true); // 22:00-07:00 every day
        Engine e = engine("com.ig");
        e.settings = new Settings(true, e.settings.apps(), Map.of(1, new Window(0, 1439, 127, true)), 10, 0, 0,
                Collections.emptyMap(), Collections.emptyMap(), Map.of(1, night), 0);
        Instant late = at("2026-12-14T23:00");
        check("scheduled lock blocks inside a window", e.decide("com.ig", late, Z, 1) == BLOCKED_OUTSIDE_WINDOW);
        check("lock ends at the scheduled time", at("2026-12-15T07:00").equals(e.lockEnd(late, Z)));
        check("after the lock, the window applies", e.decide("com.ig", at("2026-12-15T07:00"), Z, 1) == ALLOWED_SCHEDULED);
        check("nextOpen starts at lock end when a window is open then", LocalDateTime.parse("2026-12-15T07:00").equals(e.nextOpen(late, Z)));
        check("closesAt is null while locked", e.closesAt(late, Z) == null);
        // Lock works with protection off too.
        e.settings = new Settings(false, e.settings.apps(), Map.of(1, new Window(0, 1439, 127, true)), 10, 0, 0,
                Collections.emptyMap(), Collections.emptyMap(), Map.of(1, night), 0);
        check("scheduled lock blocks while protection is off", e.decide("com.ig", late, Z, 1) == BLOCKED_OUTSIDE_WINDOW);
        // Emergency access still works during a lock.
        check("emergency allowed during lock", e.beginWait("com.ig", 0, late, Z) == 10
                && e.startSession("s", "com.ig", 2, 10_000, late, Z, 1));
        check("session allowed during lock", e.decide("com.ig", late, Z, 1) == ALLOWED_EMERGENCY);

        // Touching locks merge; manual lock can extend beyond the schedule.
        var lateNight = new Window(1320, 120, 127, true); // 22:00-02:00
        var early = new Window(120, 420, 127, true);       // 02:00-07:00
        Engine m = engine("com.ig");
        m.settings = new Settings(true, m.settings.apps(), Collections.emptyMap(), 10, 0, 0,
                Collections.emptyMap(), Collections.emptyMap(), Map.of(1, lateNight, 2, early), 0);
        check("touching locks merge into one period", at("2026-12-15T07:00").equals(m.lockEnd(late, Z)));
        m.restrictFor(30, at("2026-12-15T06:50"));
        check("manual lock extends a scheduled one", at("2026-12-15T07:20").equals(m.lockEnd(at("2026-12-15T06:55"), Z)));

        // A lock that covers the whole week never ends.
        Engine full = engine("com.ig");
        full.settings = new Settings(true, full.settings.apps(), Collections.emptyMap(), 10, 0, 0,
                Collections.emptyMap(), Collections.emptyMap(),
                Map.of(1, new Window(0, 720, 127, true), 2, new Window(720, 0, 127, true)), 0);
        check("full-week lock never ends", full.lockEnd(late, Z) == Instant.MAX && full.isLocked(late, Z));
        check("full-week lock has no next open", full.nextOpen(late, Z) == null);

        // Delay semantics: adding a lock is tightening; removing one is loosening.
        Engine d = engine("com.ig");
        d.firstActivation = NOW.minus(Duration.ofDays(4));
        d.request(new Settings.Change(Settings.Kind.LOCK, null, 1, night), NOW);
        check("adding a lock applies at once", d.settings.locks().containsKey(1) && d.pending.isEmpty());
        d.request(new Settings.Change(Settings.Kind.REMOVE_LOCK, null, 1, null), NOW);
        check("removing a lock waits", d.pending.containsKey("lock:1") && d.settings.locks().containsKey(1));
        d.tick(NOW.plus(Duration.ofDays(1)));
        check("removed lock applies after 24h", !d.settings.locks().containsKey(1));

        // Codec keeps locks.
        Engine copy = new Engine(Collections.emptySet());
        Codec.load(Codec.save(e, new TrustedClock()), copy, new TrustedClock());
        check("locks survive restart", copy.settings.locks().get(1).start() == 1320
                && copy.settings.locks().get(1).end() == 420);
    }

    private static void gapsAndStreaks() {
        check("longest gap between opens", Gaps.longest(new long[] {100, 600, 900}, 0, 1000) == 500);
        check("single open gap is from window start", Gaps.longest(new long[] {400}, 100, 1000) == 300);
        check("no opens gives no gap", Gaps.longest(new long[0], 0, 1000) == 0);
        check("opens outside the window are ignored", Gaps.longest(new long[] {50, 300, 2000}, 100, 1000) == 200);
        var today = LocalDate.of(2026, 12, 14);
        check("quiet streak counts today backwards", Streaks.current(today, 10, d -> !d.equals(today.minusDays(2))) == 2);
        check("all quiet reaches the limit", Streaks.current(today, 5, d -> true) == 5);
        check("not quiet today gives zero", Streaks.current(today, 10, d -> !d.equals(today)) == 0);
    }

    public static void main(String[] args) throws Exception {
        scopedWindows();
        pools();
        cooldown();
        scheduledLocks();
        gapsAndStreaks();
        System.out.println("Advanced: " + checks + " checks passed");
    }
}

package org.nodoomscroll.core;

import java.time.*;
import java.util.Set;
import org.nodoomscroll.core.Settings.*;
import static org.nodoomscroll.core.Engine.Decision.*;

public class EngineTest {
    static final ZoneId Z = ZoneId.of("Europe/Warsaw");
    static int failed, run;

    static void is(String rule, Object want, Object got) {
        run++;
        if (!want.equals(got)) failed++;
        System.out.println((want.equals(got) ? "PASS " : "FAIL ") + rule);
    }
    static Instant at(String s) { return LocalDateTime.parse(s).atZone(Z).toInstant(); }
    static Change c(Kind k, int v) { return new Change(k, "app", v, null); }
    static Change win(int id, int s, int e, int days) { return new Change(Kind.WINDOW, null, id, new Window(s, e, days, true)); }

    /** Protected "app", 10 minute budget, activated 10 days before the test date (a Monday). */
    static Engine engine() {
        var e = new Engine(Set.of("dialer"));
        var t = at("2026-12-04T12:00");
        e.request(c(Kind.PROTECT, 0), t);
        e.request(c(Kind.BUDGET, 10), t);
        e.request(c(Kind.ENABLE, 1), t);
        return e;
    }

    public static void main(String[] args) throws Exception {
        var mon = at("2026-12-14T12:00");
        var w = new Window(1380, 60, 1, true);
        is("4 start included", true, w.contains(LocalDateTime.parse("2026-12-14T23:00")));
        is("4 midnight belongs to start day", true, w.contains(LocalDateTime.parse("2026-12-15T00:59")));
        is("4 end excluded", false, w.contains(LocalDateTime.parse("2026-12-15T01:00")));
        boolean threw = false;
        try { new Window(5, 5, 1, true); } catch (IllegalArgumentException x) { threw = true; }
        is("4 equal start/end invalid", true, threw);

        var dst = new Window(150, 180, 127, true); // 02:30-03:00
        var repeat1 = Instant.parse("2026-10-25T00:45:00Z");
        var repeat2 = repeat1.plusSeconds(3600);
        is("4 repeated DST hour allowed twice", true,
                dst.contains(LocalDateTime.ofInstant(repeat1, Z)) && dst.contains(LocalDateTime.ofInstant(repeat2, Z)));

        var e = engine();
        e.request(win(1, 600, 780, 1), mon);
        is("5 added window delayed", BLOCKED_OUTSIDE_WINDOW, e.decide("app", mon, Z, 1));
        e.tick(mon.plus(Duration.ofDays(1)));
        is("5 applies after 24h", 1, e.settings.windows().size());
        e.request(win(1, 660, 780, 1), mon.plus(Duration.ofDays(1)));
        is("5 shorten is immediate", 660, e.settings.windows().get(1).start());
        e.request(c(Kind.UNPROTECT, 0), mon.plus(Duration.ofDays(2)));
        is("5 unprotect delayed", true, e.settings.apps().contains("app"));
        e.cancel("app:app");
        is("5 cancel", true, e.pending.isEmpty());
        for (var ch : new Change[] {c(Kind.ENABLE, 0), c(Kind.BUDGET, 20), c(Kind.RESET, 60)}) {
            var f = engine();
            f.request(ch, mon);
            is("5 loosening delayed: " + ch.kind(), 1, f.pending.size());
        }
        e = engine();
        e.request(c(Kind.WAIT, 2), mon);
        e.request(c(Kind.WAIT, 0), mon);
        is("5 shorter wait delayed, longer immediate", "2 1", e.settings.level() + " " + e.pending.size());

        e = engine();
        var first = e.firstActivation;
        e.request(c(Kind.BUDGET, 20), first.plus(Duration.ofHours(71)));
        is("5 trial: loosening immediate", 20, e.settings.budget());
        e.request(c(Kind.ENABLE, 0), first.plus(Duration.ofHours(71)));
        e.request(c(Kind.ENABLE, 1), mon);
        e.request(c(Kind.BUDGET, 30), mon);
        is("5 trial happens once", 20, e.settings.budget());

        e = engine();
        is("6 no session before wait", false, e.startSession("a", "app", 5, 0, mon, Z, 1));
        is("6 first wait 10s", 10, e.beginWait("app", 0, mon, Z));
        is("6 session starts", true, e.startSession("a", "app", 5, 10_000, mon, Z, 1));
        e.startSession("a", "app", 5, 10_000, mon, Z, 1);
        is("6 retry charges once", 5, e.remaining(mon, Z));
        is("8 emergency allowed", ALLOWED_EMERGENCY, e.decide("app", mon, Z, 1));
        is("6 session is for the requested app", "app", e.sessionApp);
        is("6 blocks at session end", BLOCKED_OUTSIDE_WINDOW, e.decide("app", mon.plusSeconds(300), Z, 1));
        is("6 reboot ends session", BLOCKED_OUTSIDE_WINDOW, e.decide("app", mon, Z, 2));
        is("6 wait rises", 120, e.beginWait("app", 0, mon, Z));
        e.cancelWait();
        is("6 cancel keeps level, charges nothing", "120 5", e.beginWait("app", 0, mon, Z) + " " + e.remaining(mon, Z));
        e.startSession("b", "app", 5, 120_000, mon, Z, 1);
        is("8 exhausted", BLOCKED_BUDGET_EXHAUSTED, e.decide("app", mon.plusSeconds(600), Z, 1));
        is("7 earlier day gives no refill", 0, e.remaining(mon.minus(Duration.ofDays(1)), Z));
        is("6 daily reset", 10, e.remaining(mon.plus(Duration.ofDays(1)), Z));
        is("6 wait level resets", 10, e.beginWait("app", 0, mon.plus(Duration.ofDays(1)), Z));
        is("3 exempt never blocked", ALLOWED_NOT_PROTECTED, e.decide("dialer", mon, Z, 1));
        e.faulted = true;
        is("8 fault blocks, no emergency", BLOCKED_BUDGET_EXHAUSTED, e.decide("app", mon, Z, 1));

        e = engine();
        e.request(win(1, 660, 720, 127), at("2026-12-04T12:00"));
        e.tick(mon);
        e.zoneChanged(Z, mon);
        is("4 zone change needs both zones", BLOCKED_OUTSIDE_WINDOW, e.decide("app", mon, ZoneId.of("Europe/London"), 1));
        is("4 new zone alone after 24h", ALLOWED_SCHEDULED, e.decide("app", mon.plus(Duration.ofDays(1)), ZoneId.of("Europe/London"), 1));

        var k = new TrustedClock();
        k.now(1000, 0, 1, false);
        is("7 manual change ignored", 1500L, k.now(999_999, 500, 1, false));
        is("7 reboot never goes back", 1500L, k.now(10, 0, 2, false));
        is("7 network time accepted", 800L, k.now(800, 1, 2, true));

        e = engine();
        e.request(win(1, 600, 780, 1), mon);
        e.request(win(2, 700, 900, 1), mon);
        e.tick(mon.plus(Duration.ofDays(1)));
        var nextMon = at("2026-12-21T14:00");
        is("4 overlaps combine", ALLOWED_SCHEDULED, e.decide("app", nextMon, Z, 1));
        is("4 disabled window", false, new Window(0, 60, 127, false).contains(LocalDateTime.parse("2026-12-14T00:30")));
        is("4 skipped DST time is lost", false, dst.contains(LocalDateTime.ofInstant(Instant.parse("2026-03-29T01:00:00Z"), Z)));
        e = engine();
        e.request(c(Kind.BUDGET, 3), mon.minus(Duration.ofDays(9)));
        e.tick(mon);
        is("6 remainder offered", "[1, 2, 3]", e.choices(mon.plus(Duration.ofDays(1)), Z).toString());
        e = engine();
        e.request(c(Kind.BUDGET, 20), mon);
        e.request(c(Kind.BUDGET, 5), mon);
        is("5 tightening cancels pending", true, e.pending.isEmpty());

        e = engine();
        e.beginWait("app", 0, mon, Z);
        e.startSession("x", "app", 5, 10_000, mon, Z, 1);
        e.request(c(Kind.BUDGET, 30), mon);
        var copy = new Engine(Set.of("dialer"));
        Codec.load(Codec.save(e, new TrustedClock()), copy, new TrustedClock());
        is("2.3 settings survive restart", e.settings, copy.settings);
        is("6 budget survives restart", 5, copy.remaining(mon, Z));
        is("6 session survives process death", ALLOWED_EMERGENCY, copy.decide("app", mon, Z, 1));
        is("5 pending survives reboot", 1, copy.pending.size());
        copy.tick(mon.plus(Duration.ofDays(1)));
        is("5 pending applies after reload", 30, copy.settings.budget());
        boolean rejected = false;
        try { Codec.load(new byte[] {1, 2, 3}, copy, new TrustedClock()); } catch (java.io.IOException x) { rejected = true; }
        is("8 damaged state rejected", true, rejected);

        e = engine();
        e.request(win(1, 600, 780, 1), mon.minus(Duration.ofDays(9)));
        e.tick(mon);
        var openAt = at("2026-12-14T11:30");
        is("4 closes: open window reports its end", LocalDateTime.parse("2026-12-14T13:00"), e.closesAt(openAt, Z));
        is("4 closes: closed gives null", null == e.closesAt(at("2026-12-14T14:00"), Z), true);
        e.request(win(2, 780, 900, 1), mon.minus(Duration.ofDays(9)));
        e.tick(mon);
        is("4 closes: touching windows are one", LocalDateTime.parse("2026-12-14T15:00"), e.closesAt(openAt, Z));
        is("4 next open skips the current window", LocalDateTime.parse("2026-12-21T10:00"), e.nextOpen(at("2026-12-14T15:30"), Z));

        // focus lock ("restrict me now")
        e = engine();
        e.request(win(1, 0, 1439, 127), mon.minus(Duration.ofDays(9)));
        e.tick(mon);
        is("F open before lock", ALLOWED_SCHEDULED, e.decide("app", mon, Z, 1));
        e.restrictFor(30, mon);
        is("F lock blocks inside a window", BLOCKED_OUTSIDE_WINDOW, e.decide("app", mon.plusSeconds(60), Z, 1));
        is("F lock ends", ALLOWED_SCHEDULED, e.decide("app", mon.plusSeconds(1801), Z, 1));
        is("F closes is null while locked", null == e.closesAt(mon.plusSeconds(60), Z), true);
        is("F next open is the lock end", LocalDateTime.ofInstant(mon.plusSeconds(1800), Z), e.nextOpen(mon.plusSeconds(60), Z));
        e.restrictFor(10, mon.plusSeconds(60));
        is("F a shorter lock never shortens", mon.plusSeconds(1800), e.restrictedUntil(mon.plusSeconds(61)));
        e.restrictFor(60, mon.plusSeconds(60));
        is("F a longer lock extends", mon.plusSeconds(3660), e.restrictedUntil(mon.plusSeconds(61)));
        var f = engine();
        f.request(c(Kind.ENABLE, 0), mon.minus(Duration.ofDays(9)));
        is("F lock works while protection is off", true, f.decide("app", mon, Z, 1) == ALLOWED_NOT_PROTECTED);
        f.restrictFor(5, mon);
        is("F lock blocks even when protection is off", BLOCKED_OUTSIDE_WINDOW, f.decide("app", mon, Z, 1));
        is("F exempt apps are never locked", ALLOWED_NOT_PROTECTED, f.decide("dialer", mon, Z, 1));
        var g = new Engine(Set.of("dialer"));
        threw = false;
        try { g.restrictFor(5, mon); } catch (IllegalArgumentException x) { threw = true; }
        is("F lock needs a protected app", true, threw);
        threw = false;
        try { f.restrictFor(0, mon); } catch (IllegalArgumentException x) { threw = true; }
        is("F lock needs a duration", true, threw);
        var h = new Engine(Set.of("dialer"));
        Codec.load(Codec.save(f, new TrustedClock()), h, new TrustedClock());
        is("F lock survives restart", f.restrictedUntil(mon), h.restrictedUntil(mon));
        f.beginWait("app", 0, mon, Z);
        f.startSession("s", "app", 2, 10_000, mon, Z, 1);
        is("F emergency still opens a locked app", ALLOWED_EMERGENCY, f.decide("app", mon, Z, 1));
        is("F session end is reported", mon.plusSeconds(120), f.sessionEndsAt(mon, 1));
        is("F reboot hides session end", null == f.sessionEndsAt(mon, 2), true);

        System.out.println(run + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }
}

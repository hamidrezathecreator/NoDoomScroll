package org.nodoomscroll.core;

import java.time.*;
import java.util.*;
import static org.nodoomscroll.core.Settings.Kind.*;
import static org.nodoomscroll.core.Engine.Decision.*;

public final class FeatureTest {
    private static int checks;
    private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");
    private static final ZoneId ZONE = ZoneOffset.UTC;

    private static void check(String name, boolean condition) {
        checks++;
        if (!condition) throw new AssertionError(name);
    }

    private static void rejects(String name, Runnable action) {
        boolean rejected = false;
        try { action.run(); } catch (IllegalArgumentException expected) { rejected = true; }
        check(name, rejected);
    }

    private static void change(Engine engine, Settings.Kind kind, String app, int value, Instant now) {
        engine.request(new Settings.Change(kind, app, value, null), now);
    }

    private static Engine engine() {
        Engine engine = new Engine(Collections.singleton("com.phone.dialer"));
        engine.settings = new Settings(true, new HashSet<>(Arrays.asList("com.test.social", "com.test.video")),
                Collections.singletonMap(1, new Window(0, 1439, 127, true)), 10, 240, 0);
        return engine;
    }

    private static void limits() throws Exception {
        Engine engine = engine();
        change(engine, APP_LIMIT, "com.test.social", 2, NOW);
        check("new limit allows scheduled use", engine.decide("com.test.social", NOW, ZONE, 1) == ALLOWED_SCHEDULED);
        engine.recordUsage("com.test.social", 119_000, NOW, ZONE);
        check("limit keeps millisecond precision", engine.limitRemaining("com.test.social", NOW, ZONE) == 1000);
        check("reminder deadline uses app limit", NOW.plusSeconds(1).equals(engine.accessEndsAt("com.test.social", NOW, ZONE, 1)));
        engine.recordUsage("com.test.social", 1000, NOW.plusSeconds(1), ZONE);
        check("limit blocks exactly at allowance", engine.decide("com.test.social", NOW.plusSeconds(1), ZONE, 1) == BLOCKED_APP_LIMIT);
        check("limits are independent", engine.decide("com.test.video", NOW, ZONE, 1) == ALLOWED_SCHEDULED);
        check("missing limit is unlimited", engine.limitRemaining("com.test.video", NOW, ZONE) == Long.MAX_VALUE);
        check("exempt apps always allowed", engine.decide("com.phone.dialer", NOW, ZONE, 1) == ALLOWED_NOT_PROTECTED);
        engine.recordUsage("com.unknown.app", 1000, NOW, ZONE);
        check("unprotected apps are not counted", !engine.appMillis.containsKey("com.unknown.app"));
        Engine restored = new Engine(Collections.emptySet());
        Codec.load(Codec.save(engine, new TrustedClock()), restored, new TrustedClock());
        check("daily usage survives process restart", restored.limitRemaining("com.test.social", NOW, ZONE) == 0);
        check("daily cap survives process restart", restored.settings.limits().equals(engine.settings.limits()));
        check("earlier day cannot refill", restored.limitRemaining("com.test.social", NOW.minusSeconds(86400), ZONE) == 0);
        Instant beforeReset = Instant.parse("2026-12-21T03:59:59Z");
        check("cap remains until configured reset", restored.limitRemaining("com.test.social", beforeReset, ZONE) == 0);
        check("cap resets with daily budget", restored.limitRemaining("com.test.social", beforeReset.plusSeconds(1), ZONE) == 120_000);
        restored.recordUsage("com.test.social", 1000, beforeReset.plusMillis(1500), ZONE);
        check("sample crossing reset charges only new day", restored.limitRemaining("com.test.social", beforeReset.plusMillis(1500), ZONE) == 119_500);
        change(engine, ENABLE, null, 0, NOW);
        check("disabled protection does not enforce cap", engine.decide("com.test.social", NOW, ZONE, 1) == ALLOWED_NOT_PROTECTED);
        engine.restrictFor(5, NOW);
        check("focus lock enforces cap even while off", engine.decide("com.test.social", NOW, ZONE, 1) == BLOCKED_APP_LIMIT);
        rejects("negative cap rejected", () -> change(engine, APP_LIMIT, "com.test.video", -1, NOW));
        rejects("excessive cap rejected", () -> change(engine, APP_LIMIT, "com.test.video", 1441, NOW));
        rejects("negative usage rejected", () -> engine.recordUsage("com.test.social", -1, NOW, ZONE));
        change(engine, APP_LIMIT, "com.test.video", 0, NOW);
        check("zero means no access", engine.decide("com.test.video", NOW, ZONE, 1) == BLOCKED_APP_LIMIT);

        Engine emergency = engine();
        emergency.settings = new Settings(true, emergency.settings.apps(), Collections.emptyMap(), 10, 0, 0);
        change(emergency, APP_LIMIT, "com.test.social", 1, NOW);
        emergency.beginWait("com.test.social", 0, NOW, ZONE);
        check("emergency choices respect cap", emergency.choices("com.test.social", NOW, ZONE).equals(Collections.singletonList(1)));
        check("emergency session starts below cap", emergency.startSession("one", "com.test.social", 1, 10_000, NOW, ZONE, 1));
        check("emergency reminder uses earliest deadline", NOW.plusSeconds(60).equals(emergency.accessEndsAt("com.test.social", NOW, ZONE, 1)));
        emergency.recordUsage("com.test.social", 60_000, NOW.plusSeconds(60), ZONE);
        check("emergency does not bypass cap", emergency.decide("com.test.social", NOW.plusSeconds(60), ZONE, 1) == BLOCKED_APP_LIMIT);
        check("capped app has no access deadline", emergency.accessEndsAt("com.test.social", NOW.plusSeconds(60), ZONE, 1) == null);
    }

    private static void delays() throws Exception {
        Engine engine = engine();
        engine.firstActivation = NOW.minus(Duration.ofDays(4));
        change(engine, APP_LIMIT, "com.test.social", 10, NOW);
        check("adding a cap is immediate", engine.settings.limits().get("com.test.social") == 10 && engine.pending.isEmpty());
        change(engine, APP_LIMIT, "com.test.social", 20, NOW);
        check("raising a cap waits", engine.settings.limits().get("com.test.social") == 10 && engine.pending.containsKey("limit:com.test.social"));
        Engine restored = new Engine(Collections.emptySet());
        Codec.load(Codec.save(engine, new TrustedClock()), restored, new TrustedClock());
        check("pending cap survives restart", restored.pending.containsKey("limit:com.test.social"));
        restored.tick(NOW.plus(Duration.ofHours(24)));
        check("raised cap applies after delay", restored.settings.limits().get("com.test.social") == 20);
        change(engine, APP_LIMIT, "com.test.social", 5, NOW);
        check("lowering cap cancels pending increase", engine.settings.limits().get("com.test.social") == 5 && engine.pending.isEmpty());
        change(engine, REMOVE_LIMIT, "com.test.social", 0, NOW);
        check("removing cap waits", engine.settings.limits().containsKey("com.test.social") && engine.pending.containsKey("limit:com.test.social"));
        engine.tick(NOW.plus(Duration.ofHours(24)));
        check("cap removal applies after delay", !engine.settings.limits().containsKey("com.test.social"));
        Engine trial = engine();
        trial.firstActivation = NOW;
        change(trial, APP_LIMIT, "com.test.social", 1, NOW);
        change(trial, REMOVE_LIMIT, "com.test.social", 0, NOW);
        check("trial permits immediate cap removal", trial.settings.limits().isEmpty() && trial.pending.isEmpty());
    }

    private static void groups() {
        Set<String> members = new HashSet<>(Arrays.asList("com.test.social", "com.test.video"));
        var groups = AppGroups.edited(Collections.emptyMap(), "Social", members, null);
        members.clear();
        check("groups copy member sets", groups.get("Social").size() == 2);
        var withGames = AppGroups.edited(groups, "Games", Collections.singleton("com.test.game"), null);
        check("successive group edits preserve other groups", withGames.size() == 2 && withGames.containsKey("Social"));
        rejects("duplicate group names rejected", () -> AppGroups.edited(groups, "Social", Collections.singleton("com.test.game"), null));
        var renamed = AppGroups.edited(withGames, "Videos", groups.get("Social"), "Social");
        check("rename preserves members and other groups", !renamed.containsKey("Social") && renamed.containsKey("Videos") && renamed.containsKey("Games"));
        var deleted = AppGroups.edited(renamed, "Videos", null, "Videos");
        check("delete removes only selected group", deleted.size() == 1 && deleted.containsKey("Games"));
        rejects("missing edited group rejected", () -> AppGroups.edited(groups, "New", members, "Missing"));
        rejects("empty names rejected", () -> AppGroups.edited(groups, " ", Collections.singleton("com.test.game"), null));
        rejects("control characters rejected", () -> AppGroups.edited(groups, "Bad\nname", Collections.singleton("com.test.game"), null));
        rejects("empty groups rejected", () -> AppGroups.edited(groups, "Empty", Collections.emptySet(), null));
        rejects("invalid packages rejected", () -> AppGroups.edited(groups, "Bad", Collections.singleton("bad package"), null));
        Set<String> many = new HashSet<>();
        for (int index = 0; index < 201; index++) many.add("com.test.app" + index);
        rejects("group size bounded", () -> AppGroups.edited(groups, "Many", many, null));
        Map<String, Set<String>> tooMany = new HashMap<>();
        for (int index = 0; index < 41; index++) tooMany.put("Group " + index, Collections.singleton("com.test.app"));
        rejects("number of groups bounded", () -> AppGroups.validated(tooMany));
        Engine engine = engine();
        engine.firstActivation = NOW.minus(Duration.ofDays(4));
        engine.requestGroup(groups.get("Social"), false, NOW);
        check("bulk unprotect respects delay for each member", engine.pending.size() == 2 && engine.settings.apps().size() == 2);
        engine.requestGroup(groups.get("Social"), true, NOW);
        check("bulk protect cancels pending unprotection", engine.pending.isEmpty() && engine.settings.apps().size() == 2);
        rejects("essential app rejects whole group", () -> engine.requestGroup(new HashSet<>(Arrays.asList("com.test.new", "com.phone.dialer")), true, NOW));
        check("rejected bulk change is atomic", !engine.settings.apps().contains("com.test.new"));
    }

    private static void reminders() {
        SessionReminder reminder = new SessionReminder();
        check("no reminder without deadline", !reminder.shouldRemind("app", NOW, null));
        check("no early reminder", !reminder.shouldRemind("app", NOW, NOW.plusSeconds(61)));
        check("remind in final minute", reminder.shouldRemind("app", NOW, NOW.plusSeconds(60)));
        check("do not repeat each tick", !reminder.shouldRemind("app", NOW.plusSeconds(1), NOW.plusSeconds(60)));
        check("tolerate sampling jitter", !reminder.shouldRemind("app", NOW.plusSeconds(2), NOW.plusSeconds(62)));
        check("independent app gets reminder", reminder.shouldRemind("other", NOW, NOW.plusSeconds(60)));
        check("new deadline gets reminder", reminder.shouldRemind("app", NOW.plusSeconds(120), NOW.plusSeconds(150)));
        check("expired session never reminds", !reminder.shouldRemind("app", NOW.plusSeconds(150), NOW.plusSeconds(150)));
        Engine engine = engine();
        Instant beforeClose = Instant.parse("2026-12-20T23:58:00Z");
        check("window reminder uses closing time", beforeClose.plusSeconds(60).equals(engine.accessEndsAt("com.test.social", beforeClose, ZONE, 1)));
        Instant end = NOW.plusSeconds(600);
        check("window halfway not early", WindowReminder.phase(NOW, end, NOW.plusSeconds(299)) == null);
        check("window halfway threshold", WindowReminder.phase(NOW, end, NOW.plusSeconds(300)) == WindowReminder.Phase.HALFWAY);
        check("halfway has a delivery tolerance", WindowReminder.phase(NOW, end, NOW.plusSeconds(329)) == WindowReminder.Phase.HALFWAY);
        check("late start does not send old halfway alert", WindowReminder.phase(NOW, end, NOW.plusSeconds(400)) == null);
        check("closing minute notification", WindowReminder.phase(NOW, end, NOW.plusSeconds(540)) == WindowReminder.Phase.ENDING);
        check("expired window does not notify", WindowReminder.phase(NOW, end, end) == null);
        check("future window does not notify", WindowReminder.phase(NOW, end, NOW.minusSeconds(1)) == null);
        check("missing window does not notify", WindowReminder.phase(null, end, NOW) == null);
        check("short window only gives closing reminder", WindowReminder.phase(NOW, NOW.plusSeconds(120), NOW.plusSeconds(60)) == WindowReminder.Phase.ENDING);
    }

    private static void scheduleIndex() {
        Map<Integer, Window> windows = new HashMap<>();
        windows.put(1, new Window(1320, 120, 64, true));
        windows.put(2, new Window(60, 180, 1, true));
        windows.put(3, new Window(600, 720, 127, true, Collections.singleton("com.test.social")));
        windows.put(4, new Window(900, 1000, 127, false, Collections.singleton("com.test.disabled")));
        Engine engine = engine();
        engine.settings = new Settings(true, new HashSet<>(Arrays.asList("com.test.social", "com.test.video", "com.test.disabled")),
                windows, 10, 0, 0);
        LocalDateTime monday = LocalDateTime.parse("2026-12-14T00:00");
        for (String app : engine.settings.apps()) {
            boolean own = windows.values().stream().anyMatch(window -> window.apps().contains(app));
            boolean matches = true;
            for (int minute = 0; minute < 7 * 1440; minute++) {
                LocalDateTime time = monday.plusMinutes(minute);
                boolean expected = windows.values().stream().anyMatch(window ->
                        (own ? window.apps().contains(app) : window.apps().isEmpty()) && window.contains(time));
                boolean actual = engine.decide(app, time.toInstant(ZoneOffset.UTC), ZONE, 1) == ALLOWED_SCHEDULED;
                matches &= expected == actual;
            }
            check("indexed schedule matches window rules for full week: " + app, matches);
        }
        Instant mondayStart = monday.toInstant(ZoneOffset.UTC);
        check("overnight start wraps Sunday to Monday", engine.windowStartsAt("com.test.video", mondayStart, ZONE)
                .equals(mondayStart.minusSeconds(7200)));
        check("overlapping windows share one close", engine.closesAt("com.test.video", mondayStart, ZONE)
                .equals(monday.plusHours(3)));
        check("next opening wraps across the weekly boundary", engine.nextOpen("com.test.video", mondayStart.plusSeconds(10800), ZONE)
                .equals(monday.plusDays(6).plusHours(22)));
        engine.settings = new Settings(true, engine.settings.apps(), Collections.emptyMap(), 10, 0, 0);
        check("schedule cache invalidates after change", engine.nextOpen("com.test.video", mondayStart, ZONE) == null);
        var continuous = new HashMap<Integer, Window>();
        continuous.put(1, new Window(0, 720, 127, true));
        continuous.put(2, new Window(720, 0, 127, true));
        engine.settings = new Settings(true, engine.settings.apps(), continuous, 10, 0, 0);
        check("continuous access has no closing boundary", engine.closesAt("com.test.video", mondayStart, ZONE) == null);
        check("continuous access has no fabricated halfway point", engine.windowStartsAt("com.test.video", mondayStart, ZONE) == null);
    }

    public static void main(String[] args) throws Exception {
        limits();
        delays();
        groups();
        reminders();
        scheduleIndex();
        System.out.println("Features: " + checks + " checks passed");
    }
}

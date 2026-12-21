package org.nodoomscroll.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import org.nodoomscroll.core.DiagnosticLog.Event;

public final class ReliabilityTest {
    private static int checks;

    private static void check(String name, boolean condition) {
        checks++;
        if (!condition) throw new AssertionError(name);
    }

    private static void status() {
        ServiceStatus status = new ServiceStatus();
        check("disabled is not healthy", !status.snapshot(0, false).healthy());
        check("enabled is not connected", status.snapshot(0, true).state().equals("disconnected"));
        long first = status.connect(0);
        check("connection needs a successful check", !status.snapshot(0, true).healthy());
        check("startup can stall", status.snapshot(10_001, true).state().equals("stalled"));
        check("first success is a recovery", status.succeeded(first, 10_001));
        check("successful check is healthy", status.snapshot(10_001, true).healthy());
        check("heartbeat expires", !status.snapshot(20_002, true).healthy());
        check("stale success recovers", status.succeeded(first, 20_003));
        status.failed(first);
        check("failure invalidates a recent heartbeat", status.snapshot(20_004, true).state().equals("error"));
        check("failure recovers", status.succeeded(first, 20_005));
        check("normal heartbeat is not another recovery", !status.succeeded(first, 20_006));
        check("disabled overrides successful heartbeat", !status.snapshot(20_006, false).healthy());
        long second = status.connect(20_007);
        check("new session starts unverified", !status.snapshot(20_007, true).healthy());
        check("old cleanup cannot disconnect new session", !status.disconnect(first));
        check("old success cannot revive a session", !status.succeeded(first, 20_008));
        status.failed(first);
        check("old failure cannot damage new session", status.snapshot(20_008, true).state().equals("starting"));
        status.succeeded(second, 20_009);
        check("new session succeeds", status.snapshot(20_009, true).healthy());
        check("disconnect invalidates heartbeat immediately", status.disconnect(second)
                && !status.snapshot(20_010, true).healthy());
        check("late check cannot reconnect service", !status.succeeded(second, 20_011));
    }

    private static void gate() {
        Gate gate = new Gate(10_000);
        long first = gate.enter(0);
        check("gate admits the first caller", first != 0);
        check("gate refuses a second caller while busy", gate.enter(5_000) == 0 && gate.busy(5_000));
        gate.leave(first);
        check("gate reopens when the job finishes", !gate.busy(5_001));
        long second = gate.enter(5_001);
        check("gate admits again with a new ticket", second != 0 && second != first);
        check("a lost job reopens the gate after the expiry", gate.enter(5_001 + 10_000) != 0);

        Gate lostRead = new Gate(10_000);
        long lost = lostRead.enter(0);
        long replacement = lostRead.enter(10_000);
        check("replacement runs once the lost job has expired", replacement != 0 && replacement != lost);
        lostRead.leave(lost);
        check("a late finisher cannot release a newer holder", lostRead.busy(10_001));
        lostRead.leave(replacement);
        check("the holder releases its own hold", !lostRead.busy(10_002));

        Gate reset = new Gate(10_000);
        long before = reset.enter(0);
        reset.reset();
        check("reset drops the hold", !reset.busy(1));
        long after = reset.enter(1);
        reset.leave(before);
        check("tickets from before a reset release nothing", after != 0 && reset.busy(2));
        reset.leave(0);
        check("ticket zero releases nothing", reset.busy(3));
    }

    private static void diagnostics() {
        DiagnosticLog log = new DiagnosticLog("broken\nnot-a-date CONNECTED -\n"
                + "2026-12-20T00:00:00Z UNKNOWN private\n2026-12-20T00:00:00Z CONNECTED screen content");
        check("malformed diagnostic storage is ignored", log.text().isEmpty());
        log.record(0, Event.EVALUATION_FAILED, new IllegalStateException("secret screen text and package"));
        check("exception messages are excluded", !log.text().contains("secret")
                && log.text().contains("IllegalStateException"));
        check("repeated failures coalesce", !log.record(1, Event.EVALUATION_FAILED, new IllegalStateException()));
        for (int index = 0; index < 100; index++) {
            log.record(index + 2, index % 2 == 0 ? Event.CONNECTED : Event.DISCONNECTED, null);
        }
        check("log is bounded", log.text().split("\n").length == DiagnosticLog.LIMIT);
        check("diagnostics survive restart", new DiagnosticLog(log.text()).text().equals(log.text()));
    }

    private static void rejected(byte[] blob, Engine target, TrustedClock clock) throws Exception {
        byte[] before = Codec.save(target, clock);
        boolean failed = false;
        try {
            Codec.load(blob, target, clock);
        } catch (IOException expected) {
            failed = true;
        }
        check("invalid state is rejected", failed);
        check("failed load is atomic", Arrays.equals(before, Codec.save(target, clock)));
    }

    /** Builds a valid historical (v1/v2/v3) state blob with the exact legacy layout. */
    private static byte[] legacy(int version, boolean on, int budget, int reset,
                                 Map<String, Integer> limits, Map<String, Long> appMillis) throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        var o = new java.io.DataOutputStream(bytes);
        o.writeInt(version);
        o.writeBoolean(on);
        o.writeInt(0); // apps
        o.writeInt(0); // windows
        o.writeInt(budget); o.writeInt(reset); o.writeInt(0); // level
        o.writeInt(0); // pending
        text(o, null); // firstActivation
        text(o, null); // zoneUntil
        text(o, null); // oldZone
        text(o, null); // budgetDay
        text(o, null); // sessionApp
        text(o, null); // lastRequest
        text(o, null); // sessionEnd
        o.writeInt(0); o.writeInt(0); o.writeInt(0); // spent, sessions, sessionBoot
        o.writeLong(0); o.writeLong(0); o.writeInt(0); // wall, elapsed, boot
        if (version >= 2) text(o, null); // restrictUntil
        if (version >= 3) {
            o.writeInt(limits.size());
            for (var e : limits.entrySet()) { o.writeUTF(e.getKey()); o.writeInt(e.getValue()); }
            o.writeInt(appMillis.size());
            for (var e : appMillis.entrySet()) { o.writeUTF(e.getKey()); o.writeLong(e.getValue()); }
        }
        return bytes.toByteArray();
    }

    private static void text(java.io.DataOutputStream o, String s) throws java.io.IOException {
        o.writeBoolean(s != null);
        if (s != null) o.writeUTF(s);
    }

    private static void persistence() throws Exception {
        Engine engine = new Engine(Collections.singleton("dialer"));
        Instant now = Instant.parse("2026-12-20T10:00:00Z");
        engine.request(new Settings.Change(Settings.Kind.PROTECT, "app", 0, null), now);
        engine.request(new Settings.Change(Settings.Kind.BUDGET, null, 10, null), now);
        engine.request(new Settings.Change(Settings.Kind.ENABLE, null, 1, null), now);
        engine.request(new Settings.Change(Settings.Kind.APP_LIMIT, "app", 5, null), now);
        engine.recordUsage("app", 1000, now, java.time.ZoneOffset.UTC);
        engine.restrictFor(30, now);
        TrustedClock clock = new TrustedClock();
        clock.now(now.toEpochMilli(), 100, 1, false);
        byte[] saved = Codec.save(engine, clock);
        for (int length = 0; length < saved.length; length++) {
            rejected(Arrays.copyOf(saved, length), engine, clock);
        }
        rejected(Arrays.copyOf(saved, saved.length + 1), engine, clock);
        byte[] negativeCount = saved.clone();
        ByteBuffer.wrap(negativeCount).putInt(5, -1);
        rejected(negativeCount, engine, clock);
        byte[] excessiveCount = saved.clone();
        ByteBuffer.wrap(excessiveCount).putInt(5, 100_000);
        rejected(excessiveCount, engine, clock);
        Engine restored = new Engine(Collections.singleton("dialer"));
        Codec.load(saved, restored, new TrustedClock());
        check("settings survive reload", engine.settings.equals(restored.settings));
        check("focus lock survives reload", engine.restrictedUntil(now).equals(restored.restrictedUntil(now)));
        check("exemptions survive reload", restored.isExempt("dialer"));
        check("wait starts", restored.beginWait("app", 0, now, java.time.ZoneOffset.UTC) > 0);
        Codec.load(saved, restored, new TrustedClock());
        check("reload cancels in-memory waits", restored.waitApp == null);
        byte[] initial = Codec.save(new Engine(Collections.emptySet()), new TrustedClock());
        byte[] versionTwo = legacy(2, false, 0, 0, Collections.emptyMap(), Collections.emptyMap());
        Codec.load(versionTwo, restored, new TrustedClock());
        check("version two remains readable", restored.settings.limits().isEmpty() && restored.appMillis.isEmpty());
        byte[] legacy = legacy(1, false, 0, 0, Collections.emptyMap(), Collections.emptyMap());
        Codec.load(legacy, restored, new TrustedClock());
        check("version one remains readable", !restored.settings.on() && restored.restrictUntil == null);
        byte[] versionThree = legacy(3, true, 10, 5, Collections.singletonMap("app", 5), Collections.singletonMap("app", 1000L));
        Codec.load(versionThree, restored, new TrustedClock());
        check("version three limits and usage load", restored.settings.limits().get("app") == 5
                && restored.appMillis.get("app") == 1000L);
        byte[] invalidBudget = initial.clone();
        ByteBuffer.wrap(invalidBudget).putInt(13, 1441);
        rejected(invalidBudget, restored, new TrustedClock());
        HashSet<String> apps = new HashSet<>();
        apps.add("app");
        Settings settings = new Settings(true, apps, new HashMap<>(), 0, 0, 0);
        apps.clear();
        check("settings own their collections", settings.apps().contains("app"));
    }

    private static void components() {
        String pkg = "org.nodoomscroll", cls = "org.nodoomscroll.BlockerService";
        String flat = pkg + "/" + cls;
        check("empty setting has no component", !ComponentList.contains(null, pkg, cls)
                && !ComponentList.contains("", pkg, cls));
        check("component added to empty setting", ComponentList.add(null, pkg, cls).equals(flat));
        check("component added after others", ComponentList.add("a/.B", pkg, cls).equals("a/.B:" + flat));
        check("short form is recognized", ComponentList.contains("a/.B:" + pkg + "/.BlockerService", pkg, cls));
        check("adding twice keeps one entry", ComponentList.add(flat + ":a/.B", pkg, cls).equals(flat + ":a/.B"));
        check("removing keeps other services", ComponentList.remove("a/.B:" + flat + ":c/.D", pkg, cls)
                .equals("a/.B:c/.D"));
        check("removing last component leaves empty setting", ComponentList.remove(flat, pkg, cls).isEmpty());
        check("similar package is not removed", ComponentList.remove("org.nodoomscroll.other/" + cls, pkg, cls)
                .equals("org.nodoomscroll.other/" + cls));
    }

    public static void main(String[] args) throws Exception {
        status();
        gate();
        diagnostics();
        persistence();
        components();
        System.out.println("Reliability: " + checks + " checks passed");
    }
}

package org.nodoomscroll.core;

import java.io.*;
import java.time.*;
import java.util.*;

/** Whole engine and clock state as one blob, so a save is all or nothing. Waits are not saved. */
public final class Codec {
    private static final int VERSION = 4;

    public static byte[] save(Engine e, TrustedClock k) {
        try {
            var bytes = new ByteArrayOutputStream();
            var o = new DataOutputStream(bytes);
            o.writeInt(VERSION);
            Settings s = e.settings;
            o.writeBoolean(s.on());
            o.writeInt(s.apps().size());
            for (String a : s.apps()) o.writeUTF(a);
            o.writeInt(s.windows().size());
            for (var w : s.windows().entrySet()) { o.writeInt(w.getKey()); window(o, w.getValue()); }
            o.writeInt(s.budget()); o.writeInt(s.reset()); o.writeInt(s.level()); o.writeInt(s.cooldown());
            o.writeInt(e.pending.size());
            for (var p : e.pending.values()) {
                var c = p.change();
                o.writeUTF(c.kind().name()); text(o, c.app()); o.writeInt(c.value());
                o.writeBoolean(c.window() != null);
                if (c.window() != null) window(o, c.window());
                o.writeBoolean(c.pool() != null);
                if (c.pool() != null) { text(o, c.pool().name()); apps(o, c.pool().apps()); o.writeInt(c.pool().budget()); }
                text(o, p.at().toString());
            }
            for (Object v : new Object[] {e.firstActivation, e.zoneUntil, e.oldZone, e.budgetDay,
                    e.sessionApp, e.lastRequest, e.sessionEnd}) text(o, v == null ? null : v.toString());
            // Per-pool spent/sessions: key "" is global.
            o.writeInt(e.spent.size());
            for (var entry : e.spent.entrySet()) { text(o, entry.getKey()); o.writeInt(entry.getValue()); }
            o.writeInt(e.sessions.size());
            for (var entry : e.sessions.entrySet()) { text(o, entry.getKey()); o.writeInt(entry.getValue()); }
            o.writeInt(e.sessionBoot);
            o.writeLong(k.wall); o.writeLong(k.elapsed); o.writeInt(k.boot);
            text(o, e.restrictUntil == null ? null : e.restrictUntil.toString());
            o.writeInt(s.limits().size());
            for (var entry : s.limits().entrySet()) { o.writeUTF(entry.getKey()); o.writeInt(entry.getValue()); }
            // Window scope: window id -> apps it applies to (empty = shared).
            int scoped = 0;
            for (var w : s.windows().values()) if (!w.apps().isEmpty()) scoped++;
            o.writeInt(scoped);
            for (var w : s.windows().entrySet()) {
                if (w.getValue().apps().isEmpty()) continue;
                o.writeInt(w.getKey()); apps(o, w.getValue().apps());
            }
            o.writeInt(s.pools().size());
            for (var p : s.pools().values()) { text(o, p.name()); apps(o, p.apps()); o.writeInt(p.budget()); }
            o.writeInt(s.locks().size());
            for (var w : s.locks().entrySet()) { o.writeInt(w.getKey()); window(o, w.getValue()); }
            o.writeInt(e.appMillis.size());
            for (var entry : e.appMillis.entrySet()) { o.writeUTF(entry.getKey()); o.writeLong(entry.getValue()); }
            return bytes.toByteArray();
        } catch (IOException x) {
            throw new UncheckedIOException(x);
        }
    }

    /** Throws if the blob is damaged; the caller then sets faulted and keeps the last known apps. */
    public static void load(byte[] blob, Engine e, TrustedClock k) throws IOException {
        if (blob == null || blob.length > 4 * 1024 * 1024) throw new IOException("invalid state size");
        Engine decoded = new Engine(Collections.emptySet());
        TrustedClock clock = new TrustedClock();
        try {
            decode(blob, decoded, clock);
        } catch (RuntimeException failure) {
            throw new IOException("invalid state", failure);
        }
        e.settings = decoded.settings;
        e.pending.clear();
        e.pending.putAll(decoded.pending);
        e.firstActivation = decoded.firstActivation;
        e.zoneUntil = decoded.zoneUntil;
        e.oldZone = decoded.oldZone;
        e.budgetDay = decoded.budgetDay;
        e.sessionApp = decoded.sessionApp;
        e.lastRequest = decoded.lastRequest;
        e.sessionEnd = decoded.sessionEnd;
        e.spent.clear();
        e.spent.putAll(decoded.spent);
        e.sessions.clear();
        e.sessions.putAll(decoded.sessions);
        e.sessionBoot = decoded.sessionBoot;
        e.restrictUntil = decoded.restrictUntil;
        e.appMillis.clear();
        e.appMillis.putAll(decoded.appMillis);
        e.waitApp = null;
        e.waitSeconds = 0;
        e.waitStart = 0;
        k.wall = clock.wall;
        k.elapsed = clock.elapsed;
        k.boot = clock.boot;
    }

    private static void apps(DataOutputStream o, Set<String> apps) throws IOException {
        o.writeInt(apps.size());
        for (String a : apps) o.writeUTF(a);
    }

    private static Set<String> apps(DataInputStream i) throws IOException {
        int n = count(i);
        var out = new LinkedHashSet<String>();
        for (int c = 0; c < n; c++) {
            if (!out.add(i.readUTF())) throw new IOException("duplicate app");
        }
        return out;
    }

    private static int count(DataInputStream input) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > 10_000) throw new IOException("invalid entry count");
        return count;
    }

    private static void decode(byte[] blob, Engine e, TrustedClock k) throws IOException {
        var i = new DataInputStream(new ByteArrayInputStream(blob));
        int version = i.readInt();
        if (version < 1 || version > VERSION) throw new IOException("unknown version");
        boolean on = i.readBoolean();
        var apps = new HashSet<String>();
        for (int remaining = count(i); remaining > 0; remaining--) {
            if (!apps.add(i.readUTF())) throw new IOException("duplicate app");
        }
        var windows = new HashMap<Integer, Window>();
        for (int remaining = count(i); remaining > 0; remaining--) {
            if (windows.put(i.readInt(), window(i)) != null) throw new IOException("duplicate window");
        }
        int budget = i.readInt(), reset = i.readInt(), level = i.readInt();
        int cooldown = version >= 4 ? i.readInt() : 0;
        e.settings = new Settings(on, apps, windows, budget, reset, level);
        e.pending.clear();
        for (int remaining = count(i); remaining > 0; remaining--) {
            var kind = Settings.Kind.valueOf(i.readUTF());
            String app = text(i);
            int value = i.readInt();
            var c = new Settings.Change(kind, app, value, i.readBoolean() ? window(i) : null,
                    i.readBoolean() ? new Settings.Pool(text(i), apps(i), i.readInt()) : null);
            e.settings.apply(c);
            if (e.pending.put(c.key(), new Engine.Pending(c, Instant.parse(text(i)))) != null) {
                throw new IOException("duplicate pending change");
            }
        }
        String s;
        e.firstActivation = (s = text(i)) == null ? null : Instant.parse(s);
        e.zoneUntil = (s = text(i)) == null ? null : Instant.parse(s);
        e.oldZone = (s = text(i)) == null ? null : ZoneId.of(s);
        e.budgetDay = (s = text(i)) == null ? null : LocalDate.parse(s);
        e.sessionApp = text(i);
        e.lastRequest = text(i);
        e.sessionEnd = (s = text(i)) == null ? null : Instant.parse(s);
        int legacySpent = 0, legacySessions = 0, sessionBoot;
        if (version >= 4) {
            e.spent.clear();
            for (int remaining = count(i); remaining > 0; remaining--)
                e.spent.put(text(i), i.readInt());
            e.sessions.clear();
            for (int remaining = count(i); remaining > 0; remaining--)
                e.sessions.put(text(i), i.readInt());
            sessionBoot = i.readInt();
        } else {
            legacySpent = i.readInt(); legacySessions = i.readInt(); sessionBoot = i.readInt();
            e.spent.clear(); e.spent.put("", legacySpent);
            e.sessions.clear(); e.sessions.put("", legacySessions);
        }
        k.wall = i.readLong(); k.elapsed = i.readLong(); k.boot = i.readInt();
        e.restrictUntil = version >= 2 && (s = text(i)) != null ? Instant.parse(s) : null;
        Map<String, Integer> limits = new HashMap<>();
        if (version >= 3) {
            for (int remaining = count(i); remaining > 0; remaining--) {
                if (limits.put(i.readUTF(), i.readInt()) != null) throw new IOException("duplicate limit");
            }
        }
        Map<Integer, Set<String>> scope = new HashMap<>();
        if (version >= 4) {
            for (int remaining = count(i); remaining > 0; remaining--) {
                if (scope.put(i.readInt(), apps(i)) != null) throw new IOException("duplicate window scope");
            }
        }
        Map<String, Settings.Pool> pools = new HashMap<>();
        if (version >= 4) {
            for (int remaining = count(i); remaining > 0; remaining--) {
                String name = text(i);
                pools.put(name, new Settings.Pool(name, apps(i), i.readInt()));
            }
        }
        Map<Integer, Window> locks = new HashMap<>();
        if (version >= 4) {
            for (int remaining = count(i); remaining > 0; remaining--) {
                if (locks.put(i.readInt(), window(i)) != null) throw new IOException("duplicate lock");
            }
        }
        Map<String, Long> appMillis = new HashMap<>();
        if (version >= 3) {
            for (int remaining = count(i); remaining > 0; remaining--) {
                String app = i.readUTF();
                long used = i.readLong();
                if (app.isEmpty() || used < 0 || used > 86_400_000L || appMillis.put(app, used) != null)
                    throw new IOException("invalid app usage");
            }
        }
        // Rebuild windows with their scopes applied.
        var scopedWindows = new HashMap<Integer, Window>();
        for (var entry : windows.entrySet()) {
            Window w = entry.getValue();
            scopedWindows.put(entry.getKey(), new Window(w.start(), w.end(), w.days(), w.enabled(),
                    scope.getOrDefault(entry.getKey(), Collections.emptySet())));
        }
        e.settings = new Settings(on, apps, scopedWindows, budget, reset, level, limits, pools, locks, cooldown);
        e.sessionBoot = sessionBoot;
        e.appMillis.clear();
        e.appMillis.putAll(appMillis);
        if (i.available() != 0 || legacySpent < 0 || legacySpent > 1440 || legacySessions < 0 || k.elapsed < 0
                || k.boot < -1 || (e.oldZone == null) != (e.zoneUntil == null)
                || (e.sessionApp == null) != (e.sessionEnd == null)
                || (e.sessionApp == null) != (e.lastRequest == null)) {
            throw new IOException("inconsistent state");
        }
        for (int spent : e.spent.values()) if (spent < 0 || spent > 1440) throw new IOException("invalid spent");
        for (int sessions : e.sessions.values()) if (sessions < 0) throw new IOException("invalid sessions");
    }

    private static void window(DataOutputStream o, Window w) throws IOException {
        o.writeInt(w.start()); o.writeInt(w.end()); o.writeInt(w.days()); o.writeBoolean(w.enabled());
    }

    private static Window window(DataInputStream i) throws IOException {
        return new Window(i.readInt(), i.readInt(), i.readInt(), i.readBoolean());
    }

    private static void text(DataOutputStream o, String s) throws IOException {
        o.writeBoolean(s != null);
        if (s != null) o.writeUTF(s);
    }
    private static String text(DataInputStream i) throws IOException {
        return i.readBoolean() ? i.readUTF() : null;
    }
}

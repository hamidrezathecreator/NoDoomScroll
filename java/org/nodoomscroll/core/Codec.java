package org.nodoomscroll.core;

import java.io.*;
import java.time.*;
import java.util.*;

/** Whole engine and clock state as one blob, so a save is all or nothing. Waits are not saved. */
public final class Codec {
    private static final int VERSION = 3;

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
            o.writeInt(s.budget()); o.writeInt(s.reset()); o.writeInt(s.level());
            o.writeInt(e.pending.size());
            for (var p : e.pending.values()) {
                var c = p.change();
                o.writeUTF(c.kind().name()); text(o, c.app()); o.writeInt(c.value());
                o.writeBoolean(c.window() != null);
                if (c.window() != null) window(o, c.window());
                text(o, p.at().toString());
            }
            for (Object v : new Object[] {e.firstActivation, e.zoneUntil, e.oldZone, e.budgetDay,
                    e.sessionApp, e.lastRequest, e.sessionEnd}) text(o, v == null ? null : v.toString());
            o.writeInt(e.spent); o.writeInt(e.sessions); o.writeInt(e.sessionBoot);
            o.writeLong(k.wall); o.writeLong(k.elapsed); o.writeInt(k.boot);
            text(o, e.restrictUntil == null ? null : e.restrictUntil.toString());
            o.writeInt(s.limits().size());
            for (var entry : s.limits().entrySet()) { o.writeUTF(entry.getKey()); o.writeInt(entry.getValue()); }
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
        e.spent = decoded.spent;
        e.sessions = decoded.sessions;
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
        e.settings = new Settings(on, Collections.unmodifiableSet(apps), Collections.unmodifiableMap(windows),
                i.readInt(), i.readInt(), i.readInt());
        e.pending.clear();
        for (int remaining = count(i); remaining > 0; remaining--) {
            var kind = Settings.Kind.valueOf(i.readUTF());
            String app = text(i);
            int value = i.readInt();
            var c = new Settings.Change(kind, app, value, i.readBoolean() ? window(i) : null);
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
        e.spent = i.readInt(); e.sessions = i.readInt(); e.sessionBoot = i.readInt();
        k.wall = i.readLong(); k.elapsed = i.readLong(); k.boot = i.readInt();
        e.restrictUntil = version >= 2 && (s = text(i)) != null ? Instant.parse(s) : null;
        if (version >= 3) {
            var limits = new HashMap<String, Integer>();
            for (int remaining = count(i); remaining > 0; remaining--) {
                if (limits.put(i.readUTF(), i.readInt()) != null) throw new IOException("duplicate limit");
            }
            var settings = e.settings;
            e.settings = new Settings(settings.on(), settings.apps(), settings.windows(),
                    settings.budget(), settings.reset(), settings.level(), limits);
            for (int remaining = count(i); remaining > 0; remaining--) {
                String app = i.readUTF();
                long used = i.readLong();
                if (app.isEmpty() || used < 0 || used > 86_400_000L || e.appMillis.put(app, used) != null)
                    throw new IOException("invalid app usage");
            }
        }
        if (i.available() != 0 || e.spent < 0 || e.spent > 1440 || e.sessions < 0 || k.elapsed < 0
                || k.boot < -1 || (e.oldZone == null) != (e.zoneUntil == null)
                || (e.sessionApp == null) != (e.sessionEnd == null)
                || (e.sessionApp == null) != (e.lastRequest == null)) {
            throw new IOException("inconsistent state");
        }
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

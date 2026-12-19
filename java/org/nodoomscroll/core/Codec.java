package org.nodoomscroll.core;

import java.io.*;
import java.time.*;
import java.util.*;

/** Whole engine and clock state as one blob, so a save is all or nothing. Waits are not saved. */
public final class Codec {
    private static final int VERSION = 2; // 1 (no focus lock) is still read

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
            return bytes.toByteArray();
        } catch (IOException x) {
            throw new UncheckedIOException(x);
        }
    }

    /** Throws if the blob is damaged; the caller then sets faulted and keeps the last known apps. */
    public static void load(byte[] blob, Engine e, TrustedClock k) throws IOException {
        var i = new DataInputStream(new ByteArrayInputStream(blob));
        int version = i.readInt();
        if (version != 1 && version != VERSION) throw new IOException("unknown version");
        boolean on = i.readBoolean();
        var apps = new HashSet<String>();
        for (int n = i.readInt(); n > 0; n--) apps.add(i.readUTF());
        var windows = new HashMap<Integer, Window>();
        for (int n = i.readInt(); n > 0; n--) windows.put(i.readInt(), window(i));
        e.settings = new Settings(on, Set.copyOf(apps), Map.copyOf(windows), i.readInt(), i.readInt(), i.readInt());
        e.pending.clear();
        for (int n = i.readInt(); n > 0; n--) {
            var kind = Settings.Kind.valueOf(i.readUTF());
            String app = text(i);
            int value = i.readInt();
            var c = new Settings.Change(kind, app, value, i.readBoolean() ? window(i) : null);
            e.pending.put(c.key(), new Engine.Pending(c, Instant.parse(text(i))));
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

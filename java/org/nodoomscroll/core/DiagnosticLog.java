package org.nodoomscroll.core;

import java.time.Instant;
import java.util.ArrayDeque;

public final class DiagnosticLog {
    public static final int LIMIT = 64;
    public enum Event {
        CONNECTED, DISCONNECTED, INTERRUPTED, RECOVERED, EVALUATION_FAILED,
        WINDOWS_UNAVAILABLE, OVERLAY_FAILED, PIP_FAILED, STATE_LOAD_FAILED,
        STATE_SAVE_FAILED, STATS_FAILED, HEALTH_FAILED, REQUEST_FAILED
    }

    private final ArrayDeque<String> entries = new ArrayDeque<>();
    private String lastEvent = "";

    public DiagnosticLog(String stored) {
        if (stored == null) return;
        for (String line : stored.split("\n")) {
            String[] fields = line.split(" ");
            if (fields.length != 3) continue;
            try {
                Instant.parse(fields[0]);
                Event.valueOf(fields[1]);
                if (!fields[2].matches("[A-Za-z0-9_$-]{1,80}")) continue;
                append(line);
            } catch (RuntimeException ignored) { }
        }
    }

    public synchronized boolean record(long millis, Event event, Throwable failure) {
        String type = failure == null ? "-" : failure.getClass().getSimpleName();
        if (!type.matches("[A-Za-z0-9_$-]{1,80}")) type = "Exception";
        String key = event.name() + " " + type;
        if (key.equals(lastEvent)) return false;
        lastEvent = key;
        append(Instant.ofEpochMilli(millis) + " " + key);
        return true;
    }

    private void append(String line) {
        entries.addLast(line);
        while (entries.size() > LIMIT) entries.removeFirst();
    }

    public synchronized String text() {
        return String.join("\n", entries);
    }
}

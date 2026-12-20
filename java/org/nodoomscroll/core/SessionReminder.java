package org.nodoomscroll.core;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

public final class SessionReminder {
    private final Map<String, Instant> warned = new HashMap<>();

    public boolean shouldRemind(String app, Instant now, Instant end) {
        if (end == null || !end.isAfter(now) || end.isAfter(now.plusSeconds(60))) return false;
        Instant previous = warned.get(app);
        if (previous != null && Math.abs(java.time.Duration.between(previous, end).getSeconds()) <= 5) return false;
        warned.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
        warned.put(app, end);
        return true;
    }
}

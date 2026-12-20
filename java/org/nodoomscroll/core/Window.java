package org.nodoomscroll.core;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Minutes are since local midnight. days: bit 0 = Monday, the day the window starts. */
public record Window(int start, int end, int days, boolean enabled, Set<String> apps) {
    /** A shared window (applies to every protected app without its own windows). */
    public Window(int start, int end, int days, boolean enabled) {
        this(start, end, days, enabled, Collections.emptySet());
    }

    public Window {
        if (start == end || start < 0 || end < 0 || start >= 1440 || end >= 1440)
            throw new IllegalArgumentException("bad window");
        if (apps == null) throw new IllegalArgumentException("missing app scope");
        apps = Collections.unmodifiableSet(new LinkedHashSet<>(apps));
    }

    /** True when this window is scoped to the given app, or when it is shared (applies to everyone). */
    public boolean appliesTo(String app) {
        return apps.isEmpty() || apps.contains(app);
    }

    public boolean contains(LocalDateTime t) {
        if (!enabled) return false;
        int m = t.getHour() * 60 + t.getMinute(), d = t.getDayOfWeek().getValue() - 1;
        if (start < end) return on(d) && m >= start && m < end;
        return (on(d) && m >= start) || (on((d + 6) % 7) && m < end);
    }

    private boolean on(int d) { return (days & 1 << d) != 0; }
}

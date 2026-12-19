package org.nodoomscroll.core;

import java.time.LocalDateTime;

/** Minutes are since local midnight. days: bit 0 = Monday, the day the window starts. */
public record Window(int start, int end, int days, boolean enabled) {
    public Window {
        if (start == end || start < 0 || end < 0 || start >= 1440 || end >= 1440)
            throw new IllegalArgumentException("bad window");
    }

    public boolean contains(LocalDateTime t) {
        if (!enabled) return false;
        int m = t.getHour() * 60 + t.getMinute(), d = t.getDayOfWeek().getValue() - 1;
        if (start < end) return on(d) && m >= start && m < end;
        return (on(d) && m >= start) || (on((d + 6) % 7) && m < end);
    }

    private boolean on(int d) { return (days & 1 << d) != 0; }
}

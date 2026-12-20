package org.nodoomscroll.core;

import java.time.Duration;
import java.time.Instant;

public final class WindowReminder {
    public enum Phase { HALFWAY, ENDING }

    public static Phase phase(Instant start, Instant end, Instant now) {
        if (start == null || end == null || !start.isBefore(end) || now.isBefore(start) || !now.isBefore(end)) return null;
        long duration = Duration.between(start, end).getSeconds();
        long remaining = Duration.between(now, end).getSeconds();
        if (remaining <= 60) return Phase.ENDING;
        long sinceHalfway = Duration.between(start.plusSeconds(duration / 2), now).getSeconds();
        return duration >= 120 && sinceHalfway >= 0 && sinceHalfway < 30 ? Phase.HALFWAY : null;
    }
}

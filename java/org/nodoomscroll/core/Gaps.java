package org.nodoomscroll.core;

/** Longest gap between app opens inside a time window. Pure, so it can be tested. */
public final class Gaps {
    private Gaps() { }

    /** Longest gap in milliseconds between consecutive opens in [start, end]; sorted ascending. 0 if no opens. */
    public static long longest(long[] sorted, long start, long end) {
        if (sorted == null || sorted.length == 0) return 0;
        long best = 0, prev = start;
        boolean any = false;
        for (long ts : sorted) {
            if (ts < start || ts > end) continue;
            if (ts - prev > best) best = ts - prev;
            prev = ts;
            any = true;
        }
        return any ? best : 0;
    }
}

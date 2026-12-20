package org.nodoomscroll.core;

import java.time.LocalDate;
import java.util.function.Predicate;

/** Calm, factual streaks: consecutive quiet days ending today. Pure, so it can be tested. */
public final class Streaks {
    private Streaks() { }

    /** Number of consecutive days ending today (inclusive) that are quiet, looking back at most `limit` days. */
    public static int current(LocalDate today, int limit, Predicate<LocalDate> quiet) {
        int n = 0;
        for (int i = 0; i < limit; i++) {
            if (!quiet.test(today.minusDays(i))) break;
            n++;
        }
        return n;
    }
}

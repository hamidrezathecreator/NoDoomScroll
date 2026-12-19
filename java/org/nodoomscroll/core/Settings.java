package org.nodoomscroll.core;

import java.util.*;

public record Settings(boolean on, Set<String> apps, Map<Integer, Window> windows,
                       int budget, int reset, int level) {
    public static Settings initial() {
        return new Settings(false, Set.of(), Map.of(), 0, 0, 0);
    }

    public enum Kind { ENABLE, PROTECT, UNPROTECT, WINDOW, REMOVE_WINDOW, BUDGET, RESET, WAIT }

    public record Change(Kind kind, String app, int value, Window window) {
        /** A newer request with the same key replaces a pending one. */
        String key() {
            return switch (kind) {
                case PROTECT, UNPROTECT -> "app:" + app;
                case WINDOW, REMOVE_WINDOW -> "window:" + value;
                default -> kind.name();
            };
        }
    }

    Settings apply(Change c) {
        var a = new HashSet<>(apps);
        var w = new HashMap<>(windows);
        boolean o = on;
        int b = budget, r = reset, l = level;
        switch (c.kind()) {
            case ENABLE -> o = c.value() != 0;
            case PROTECT -> a.add(c.app());
            case UNPROTECT -> a.remove(c.app());
            case WINDOW -> w.put(c.value(), c.window());
            case REMOVE_WINDOW -> w.remove(c.value());
            case BUDGET -> b = range(c.value(), 0, 1440);
            case RESET -> r = range(c.value(), 0, 1439);
            case WAIT -> l = range(c.value(), 0, 2);
        }
        return new Settings(o, Set.copyOf(a), Map.copyOf(w), b, r, l);
    }

    private static int range(int v, int lo, int hi) {
        if (v < lo || v > hi) throw new IllegalArgumentException("out of range: " + v);
        return v;
    }

    /** Every minute of the week covered by any window. */
    private BitSet allowed() {
        var bits = new BitSet();
        var monday = java.time.LocalDateTime.of(2024, 1, 1, 0, 0);
        for (int i = 0; i < 7 * 1440; i++) {
            var t = monday.plusMinutes(i);
            if (windows.values().stream().anyMatch(x -> x.contains(t))) bits.set(i);
        }
        return bits;
    }

    boolean loosenedBy(Settings n) {
        BitSet added = n.allowed();
        added.andNot(allowed());
        return (on && !n.on) || !n.apps.containsAll(apps) || !added.isEmpty()
                || n.budget > budget || n.reset != reset || n.level < level;
    }
}

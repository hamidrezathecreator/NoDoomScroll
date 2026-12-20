package org.nodoomscroll.core;

import java.util.*;

public record Settings(boolean on, Set<String> apps, Map<Integer, Window> windows,
                       int budget, int reset, int level, Map<String, Integer> limits) {
    public Settings(boolean on, Set<String> apps, Map<Integer, Window> windows,
                    int budget, int reset, int level) {
        this(on, apps, windows, budget, reset, level, Collections.emptyMap());
    }

    public Settings {
        range(budget, 0, 1440);
        range(reset, 0, 1439);
        range(level, 0, 2);
        for (String app : apps) {
            if (app == null || app.isEmpty()) throw new IllegalArgumentException("invalid app");
        }
        for (var entry : windows.entrySet()) {
            Objects.requireNonNull(entry.getKey());
            Objects.requireNonNull(entry.getValue());
        }
        apps = Collections.unmodifiableSet(new HashSet<>(apps));
        windows = Collections.unmodifiableMap(new HashMap<>(windows));
        for (var entry : limits.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isEmpty()) throw new IllegalArgumentException("invalid app");
            range(entry.getValue(), 0, 1440);
        }
        limits = Collections.unmodifiableMap(new HashMap<>(limits));
    }

    public static Settings initial() {
        return new Settings(false, Collections.emptySet(), Collections.emptyMap(), 0, 0, 0);
    }

    public enum Kind { ENABLE, PROTECT, UNPROTECT, WINDOW, REMOVE_WINDOW, BUDGET, RESET, WAIT, APP_LIMIT, REMOVE_LIMIT }

    public record Change(Kind kind, String app, int value, Window window) {
        /** A newer request with the same key replaces a pending one. */
        String key() {
            return switch (kind) {
                case PROTECT, UNPROTECT -> "app:" + app;
                case WINDOW, REMOVE_WINDOW -> "window:" + value;
                case APP_LIMIT, REMOVE_LIMIT -> "limit:" + app;
                default -> kind.name();
            };
        }
    }

    Settings apply(Change c) {
        var a = new HashSet<>(apps);
        var w = new HashMap<>(windows);
        var limits = new HashMap<>(this.limits);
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
            case APP_LIMIT -> limits.put(Objects.requireNonNull(c.app()), range(c.value(), 0, 1440));
            case REMOVE_LIMIT -> limits.remove(Objects.requireNonNull(c.app()));
        }
        return new Settings(o, a, w, b, r, l, limits);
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
        boolean expanded = false;
        if (!windows.equals(n.windows)) {
            BitSet added = n.allowed();
            added.andNot(allowed());
            expanded = !added.isEmpty();
        }
        return (on && !n.on) || !n.apps.containsAll(apps) || expanded
                || n.budget > budget || n.reset != reset || n.level < level
                || limits.entrySet().stream().anyMatch(entry -> !n.limits.containsKey(entry.getKey())
                    || n.limits.get(entry.getKey()) > entry.getValue());
    }
}

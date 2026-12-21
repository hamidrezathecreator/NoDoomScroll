package org.nodoomscroll.core;

import java.util.*;

public record Settings(boolean on, Set<String> apps, Map<Integer, Window> windows,
                       int budget, int reset, int level, Map<String, Integer> limits,
                       Map<String, Pool> pools, Map<Integer, Window> locks, int cooldown) {

    /** Pool: a named subset of protected apps with its own emergency budget. */
    public record Pool(String name, Set<String> apps, int budget) {
        public Pool {
            if (name == null || name.trim().isEmpty() || name.length() > 40
                    || name.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Use a pool name of 1 to 40 characters");
            if (apps == null || apps.isEmpty() || apps.size() > 200)
                throw new IllegalArgumentException("Choose between 1 and 200 apps per pool");
            for (String app : apps) {
                if (app == null || !app.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))
                    throw new IllegalArgumentException("Invalid app package");
            }
            if (budget < 0 || budget > 1440) throw new IllegalArgumentException("Pool budget out of range");
            apps = Collections.unmodifiableSet(new LinkedHashSet<>(apps));
        }
    }

    public Settings(boolean on, Set<String> apps, Map<Integer, Window> windows,
                    int budget, int reset, int level) {
        this(on, apps, windows, budget, reset, level, Collections.emptyMap());
    }

    public Settings(boolean on, Set<String> apps, Map<Integer, Window> windows,
                    int budget, int reset, int level, Map<String, Integer> limits) {
        this(on, apps, windows, budget, reset, level, limits, Collections.emptyMap(),
                Collections.emptyMap(), 0);
    }

    public Settings {
        range(budget, 0, 1440);
        range(reset, 0, 1439);
        range(level, 0, 2);
        range(cooldown, 0, 60);
        for (String app : apps) {
            if (app == null || app.isEmpty()) throw new IllegalArgumentException("invalid app");
        }
        for (var entry : windows.entrySet()) {
            Objects.requireNonNull(entry.getKey());
            Objects.requireNonNull(entry.getValue());
        }
        for (var entry : locks.entrySet()) {
            Objects.requireNonNull(entry.getKey());
            Objects.requireNonNull(entry.getValue());
        }
        apps = Collections.unmodifiableSet(new HashSet<>(apps));
        windows = Collections.unmodifiableMap(new HashMap<>(windows));
        locks = Collections.unmodifiableMap(new HashMap<>(locks));
        for (var entry : limits.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isEmpty()) throw new IllegalArgumentException("invalid app");
            range(entry.getValue(), 0, 1440);
        }
        limits = Collections.unmodifiableMap(new HashMap<>(limits));
        // Pools must be disjoint and their members valid.
        Set<String> claimed = new HashSet<>();
        Map<String, Pool> poolCopy = new LinkedHashMap<>();
        if (pools.size() > 10) throw new IllegalArgumentException("Choose at most 10 budget pools");
        for (var entry : pools.entrySet()) {
            Pool pool = Objects.requireNonNull(entry.getValue());
            if (!pool.name().equals(entry.getKey())) throw new IllegalArgumentException("Pool name mismatch");
            for (String app : pool.apps()) {
                if (!claimed.add(app))
                    throw new IllegalArgumentException("An app can belong to only one budget pool");
            }
            poolCopy.put(entry.getKey(), new Pool(pool.name(), pool.apps(), pool.budget()));
        }
        pools = Collections.unmodifiableMap(poolCopy);
    }

    public static Settings initial() {
        return new Settings(false, Collections.emptySet(), Collections.emptyMap(), 0, 0, 0);
    }

    public enum Kind {
        ENABLE, PROTECT, UNPROTECT, WINDOW, REMOVE_WINDOW, BUDGET, RESET, WAIT, APP_LIMIT, REMOVE_LIMIT,
        POOL, REMOVE_POOL, LOCK, REMOVE_LOCK, COOLDOWN
    }

    public record Change(Kind kind, String app, int value, Window window, Pool pool) {
        public Change(Kind kind, String app, int value, Window window) {
            this(kind, app, value, window, null);
        }

        /** A newer request with the same key replaces a pending one. */
        String key() {
            return switch (kind) {
                case PROTECT, UNPROTECT -> "app:" + app;
                case WINDOW, REMOVE_WINDOW -> "window:" + value;
                case APP_LIMIT, REMOVE_LIMIT -> "limit:" + app;
                case POOL, REMOVE_POOL -> "pool:" + app;
                case LOCK, REMOVE_LOCK -> "lock:" + value;
                default -> kind.name();
            };
        }
    }

    Settings apply(Change c) {
        var a = new HashSet<>(apps);
        var w = new HashMap<>(windows);
        var limits = new HashMap<>(this.limits);
        var pools = new LinkedHashMap<>(this.pools);
        var locks = new LinkedHashMap<>(this.locks);
        boolean o = on;
        int b = budget, r = reset, l = level, cd = cooldown;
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
            case LOCK -> locks.put(c.value(), c.window());
            case REMOVE_LOCK -> locks.remove(c.value());
            case COOLDOWN -> cd = range(c.value(), 0, 60);
            case POOL -> {
                Pool pool = Objects.requireNonNull(c.pool(), "missing pool");
                if (!pool.name().equals(c.app())) throw new IllegalArgumentException("Pool name mismatch");
                pools.put(c.app(), pool);
            }
            case REMOVE_POOL -> pools.remove(c.app());
        }
        return new Settings(o, a, w, b, r, l, limits, pools, locks, cd);
    }

    private static int range(int v, int lo, int hi) {
        if (v < lo || v > hi) throw new IllegalArgumentException("out of range: " + v);
        return v;
    }

    /** Every minute of the week covered by the windows that apply to `app` (own windows override shared). */
    private BitSet allowedFor(String app) {
        var bits = new BitSet(7 * 1440);
        boolean own = app != null && windows.values().stream().anyMatch(w -> w.apps().contains(app));
        for (Window w : windows.values()) {
            if (own ? w.apps().contains(app) : w.apps().isEmpty()) addWindow(bits, w);
        }
        return bits;
    }

    /** Sets every minute covered by one enabled window in a Monday-based week bitmap. */
    static void addWindow(BitSet bits, Window w) {
        if (!w.enabled()) return;
        for (int day = 0; day < 7; day++) {
            if ((w.days() & (1 << day)) == 0) continue;
            int start = day * 1440 + w.start();
            if (w.end() > w.start()) {
                bits.set(start, day * 1440 + w.end());
            } else {
                bits.set(start, (day + 1) * 1440);
                int nextDay = (day + 1) % 7 * 1440;
                bits.set(nextDay, nextDay + w.end());
            }
        }
    }

    boolean loosenedBy(Settings n) {
        boolean expanded = false;
        if (!windows.equals(n.windows)) {
            Set<String> scoped = new HashSet<>();
            for (var w : windows.values()) scoped.addAll(w.apps());
            for (var w : n.windows.values()) scoped.addAll(w.apps());
            scoped.add(null); // shared windows, for apps without their own
            for (String app : scoped) {
                BitSet added = n.allowedFor(app);
                added.andNot(allowedFor(app));
                if (!added.isEmpty()) { expanded = true; break; }
            }
        }
        boolean lockExpanded = false;
        if (!locks.equals(n.locks)) {
            // Minutes that were locked and are no longer locked = loosening.
            BitSet freed = lockAllowed(this);
            freed.andNot(lockAllowed(n));
            lockExpanded = !freed.isEmpty();
        }
        // Any protected app getting a larger effective allowance is loosening.
        boolean budgetExpanded;
        if (apps.isEmpty()) budgetExpanded = n.budget > budget;
        else budgetExpanded = apps.stream().anyMatch(app -> n.apps.contains(app)
                && effectiveBudget(n, app) > effectiveBudget(this, app));
        return (on && !n.on) || !n.apps.containsAll(apps) || expanded || lockExpanded || budgetExpanded
                || n.reset != reset || n.level < level || n.cooldown < cooldown
                || limits.entrySet().stream().anyMatch(entry -> !n.limits.containsKey(entry.getKey())
                    || n.limits.get(entry.getKey()) > entry.getValue());
    }

    private static int effectiveBudget(Settings s, String app) {
        for (var pool : s.pools().values()) if (pool.apps().contains(app)) return pool.budget();
        return s.budget();
    }

    private BitSet lockAllowed(Settings s) {
        var bits = new BitSet(7 * 1440);
        for (Window w : s.locks.values()) addWindow(bits, w);
        return bits;
    }
}

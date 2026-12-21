package org.nodoomscroll.core;

/** Pure helpers for Android's colon-separated enabled-accessibility-services setting. */
public final class ComponentList {
    private ComponentList() { }

    private static boolean matches(String item, String pkg, String cls) {
        if (item == null || item.isEmpty()) return false;
        int slash = item.indexOf('/');
        if (slash <= 0 || slash == item.length() - 1) return false;
        String packageName = item.substring(0, slash);
        String className = item.substring(slash + 1);
        if (!packageName.equals(pkg)) return false;
        if (className.startsWith(".")) className = packageName + className;
        return className.equals(cls);
    }

    public static boolean contains(String setting, String pkg, String cls) {
        if (setting == null || setting.isEmpty()) return false;
        for (String item : setting.split(":")) if (matches(item, pkg, cls)) return true;
        return false;
    }

    /** Adds the component in its full pkg/class form unless an equivalent entry is already present. */
    public static String add(String setting, String pkg, String cls) {
        String flat = pkg + "/" + cls;
        if (setting == null || setting.isEmpty()) return flat;
        if (contains(setting, pkg, cls)) return setting;
        return setting + ":" + flat;
    }

    /** Removes every equivalent entry while preserving other services. */
    public static String remove(String setting, String pkg, String cls) {
        if (setting == null || setting.isEmpty()) return "";
        StringBuilder kept = new StringBuilder();
        for (String item : setting.split(":")) {
            if (item.isEmpty() || matches(item, pkg, cls)) continue;
            if (kept.length() > 0) kept.append(':');
            kept.append(item);
        }
        return kept.toString();
    }
}

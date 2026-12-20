package org.nodoomscroll.core;

import java.util.*;

public final class AppGroups {
    public static Map<String, Set<String>> validated(Map<String, Set<String>> input) {
        if (input.size() > 40) throw new IllegalArgumentException("Choose at most 40 groups");
        Map<String, Set<String>> groups = new TreeMap<>();
        for (var entry : input.entrySet()) {
            String name = entry.getKey();
            Set<String> members = entry.getValue();
            if (name == null || name.trim().isEmpty() || name.length() > 40 || name.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Use a group name of 1 to 40 characters");
            if (members == null || members.isEmpty() || members.size() > 200)
                throw new IllegalArgumentException("Choose between 1 and 200 apps per group");
            for (String app : members) {
                if (app == null || !app.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))
                    throw new IllegalArgumentException("Invalid app package");
            }
            groups.put(name, Collections.unmodifiableSet(new TreeSet<>(members)));
        }
        return Collections.unmodifiableMap(groups);
    }

    public static Map<String, Set<String>> edited(Map<String, Set<String>> saved, String name,
                                                 Set<String> members, String original) {
        Map<String, Set<String>> groups = new TreeMap<>(saved);
        if (original != null && !groups.containsKey(original)) throw new IllegalArgumentException("Group no longer exists");
        if (!Objects.equals(name, original) && groups.containsKey(name)) throw new IllegalArgumentException("That group name is already used");
        if (original != null) groups.remove(original);
        if (members != null) groups.put(name, members);
        return validated(groups);
    }
}

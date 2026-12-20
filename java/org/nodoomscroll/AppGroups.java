package org.nodoomscroll;

import java.util.*;
import org.json.*;

final class AppGroups {
    static String edit(String saved, String change) {
        if (change == null || change.length() > 200_000) throw new IllegalArgumentException("Group is too large");
        try {
            JSONObject edit = new JSONObject(change);
            String original = edit.isNull("original") ? null : edit.getString("original");
            String name = edit.getString("name");
            Set<String> members = null;
            if (!edit.isNull("members")) {
                members = new HashSet<>();
                JSONArray apps = edit.getJSONArray("members");
                for (int index = 0; index < apps.length(); index++) members.add(apps.getString(index));
            }
            var updated = org.nodoomscroll.core.AppGroups.edited(decode(saved), name, members, original);
            JSONObject result = new JSONObject();
            for (var entry : updated.entrySet()) result.put(entry.getKey(), new JSONArray(entry.getValue()));
            return result.toString();
        } catch (JSONException failure) {
            throw new IllegalArgumentException("Invalid group edit", failure);
        }
    }

    static Map<String, Set<String>> decode(String text) {
        if (text == null || text.length() > 200_000) throw new IllegalArgumentException("Groups are too large");
        try {
            JSONObject input = new JSONObject(text);
            if (input.length() > 40) throw new IllegalArgumentException("Choose at most 40 groups");
            Map<String, Set<String>> groups = new TreeMap<>();
            Iterator<String> names = input.keys();
            while (names.hasNext()) {
                String name = names.next();
                JSONArray members = input.getJSONArray(name);
                if (members.length() > 200) throw new IllegalArgumentException("Choose at most 200 apps per group");
                Set<String> apps = new HashSet<>();
                for (int index = 0; index < members.length(); index++) {
                    String app = members.getString(index);
                    apps.add(app);
                }
                groups.put(name, apps);
            }
            return org.nodoomscroll.core.AppGroups.validated(groups);
        } catch (JSONException failure) {
            throw new IllegalArgumentException("Invalid group data", failure);
        }
    }
}

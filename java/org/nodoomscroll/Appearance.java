package org.nodoomscroll;

import android.content.Context;

final class Appearance {
    static final String[] NAMES = {"dark", "light", "forest", "ocean", "amoled"};
    // Token order matches ui/theme.py: bg surface raised text muted accent on_accent success warning error
    private static final String[][] COLORS = {
        {"#0E0F13", "#181A20", "#22252D", "#F4F5F7", "#A3A8B5", "#FF5A36", "#0E0F13", "#3DD68C", "#FFB84D", "#FF6B78"},
        {"#F6F6F4", "#FFFFFF", "#ECECE8", "#15171C", "#565B66", "#B83216", "#FFFFFF", "#13784A", "#8A5300", "#B4232F"},
        {"#091610", "#112219", "#193023", "#F0F7F1", "#B4C9BC", "#7DE3A5", "#091610", "#7DE3A5", "#FFD083", "#FFA6AE"},
        {"#091320", "#102033", "#192D43", "#F1F6FC", "#B6C8DD", "#84C5FF", "#091320", "#7DE3A5", "#FFD083", "#FFA6AE"},
        {"#000000", "#080808", "#171717", "#FFFFFF", "#B8B8B8", "#FF967B", "#000000", "#7DE3A5", "#FFD083", "#FFA6AE"}
    };

    static boolean valid(String name) {
        for (String candidate : NAMES) if (candidate.equals(name)) return true;
        return false;
    }

    static String color(Context context, int token) {
        String theme = context.getSharedPreferences("setup", Context.MODE_PRIVATE).getString("theme", "dark");
        for (int index = 0; index < NAMES.length; index++) if (NAMES[index].equals(theme)) return COLORS[index][token];
        return COLORS[0][token];
    }

    static String replace(Context context, String color) {
        String[] original = COLORS[0];
        if (color.equals("#C4C8D2")) return color(context, 4);
        for (int index = 0; index < original.length; index++) {
            if (original[index].equals(color)) return color(context, index);
        }
        return color;
    }
}

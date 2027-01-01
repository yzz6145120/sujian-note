package com.sujian.note;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * Recents —— 最近使用的颜色（1.11.0）。
 * 存 SharedPreferences（sujian.ui / recent_colors，逗号分隔 HEX，最多 8 个，最新在前）。
 * 每次给画笔 / 荧光笔选色（预设或调色器）都会记一笔，菜单与工具弹层里单独一行「最近」可直接点选。
 */
public final class Recents {
    private Recents() {}

    private static final String PREFS = "sujian.ui";
    private static final String KEY = "recent_colors";
    public static final int MAX = 8;

    public static List<String> list(Context c) {
        ArrayList<String> out = new ArrayList<>();
        if (c == null) return out;
        String s = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "");
        if (s == null || s.isEmpty()) return out;
        for (String p : s.split(",")) {
            String h = p.trim();
            if (Ink.isValidHex(h)) {
                String n = Ink.normalizeHex(h);
                if (!out.contains(n)) out.add(n);
            }
        }
        return out;
    }

    public static void add(Context c, String hex) {
        if (c == null || !Ink.isValidHex(hex)) return;
        String h = Ink.normalizeHex(hex);
        List<String> cur = list(c);
        cur.remove(h);
        cur.add(0, h);
        while (cur.size() > MAX) cur.remove(cur.size() - 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cur.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(cur.get(i));
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, sb.toString()).apply();
    }
}

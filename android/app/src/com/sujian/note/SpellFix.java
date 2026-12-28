package com.sujian.note;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;

/**
 * SpellFix —— 英文单词拼写检查 / 纠错（纯 Java，无 Android 依赖，可脱离设备单测）。
 *
 * 手写识别模型（PP-OCRv4）对英文单词常把 l / I / 1、O / 0、S / 5、B / 8 弄混，或把 rn / m、vv / w 认反，
 * 也可能漏字多字。这里对识别出的每一段拉丁字母 / 数字 token 做一次拼写检查：
 *   1) token 本身在词典里（忽略大小写）→ 原样输出；
 *   2) 含数字且数字能按「形近字」换成字母后成为词（he1lo → hello、l0ve → love）→ 采用；
 *   3) 纯字母：先试形近替换（i ↔ l、rn ↔ m、vv ↔ w，代价低、证据强），有候选且最优明显更好就采用；
 *   4) 再试一次通用编辑距离 1（替换 / 删 / 插 / 相邻转置），只有候选唯一时才采用（避免把专有名词、生僻词改错）。
 * 中文、符号、单个字母、纯数字、长度 > 20 的串一律不动；大小写按原 token 的风格还原（全大写 / 首字母大写 / 小写）。
 * 词典随 APK 放在 assets/ocr/en_words.txt（常用词 10000 + 英式拼写与科学学科补充词，按词频排序）。
 */
public final class SpellFix {
    private static final String WORDS_ASSET = "ocr/en_words.txt";

    private static final Object LOCK = new Object();
    /** 词 → 词频排名（越小越常用）。null 表示尚未加载。 */
    private static Map<String, Integer> words;
    /** 全部词的合法前缀集合（供 OCR 词典约束解码用）。null 表示尚未加载。 */
    private static HashSet<String> prefixes;

    private SpellFix() {
    }

    // ---------- 词典加载 ----------

    /** 从 assets 加载词表（与 HandwritingOcr.ensureEngine 一起在后台预热）。返回是否可用。 */
    public static boolean ensure(Context ctx) {
        synchronized (LOCK) {
            if (words != null) return !words.isEmpty();
        }
        if (ctx == null) return false;
        try {
            InputStream is = ctx.getApplicationContext().getAssets().open(WORDS_ASSET);
            try {
                return load(is);
            } finally {
                try {
                    is.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            synchronized (LOCK) {
                if (words == null) words = new HashMap<>();
            }
            return false;
        }
    }

    /** 从输入流加载词表（每行一个词，按词频从高到低；也供本地单测直接注入）。 */
    public static boolean load(InputStream is) throws Exception {
        HashMap<String, Integer> map = new HashMap<>(16384);
        BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        try {
            String line;
            int rank = 0;
            while ((line = br.readLine()) != null) {
                line = line.trim().toLowerCase(Locale.ROOT);
                if (!isWord(line)) continue;
                if (!map.containsKey(line)) map.put(line, rank++);
            }
        } finally {
            try {
                br.close();
            } catch (Throwable ignored) {
            }
        }
        // 前缀集合：OCR 词典约束解码（beam search）按前缀剪枝，只允许拼出词表里有的词
        HashSet<String> pref = new HashSet<>(131072);
        for (String w : map.keySet()) {
            for (int i = 1; i <= w.length(); i++) pref.add(w.substring(0, i));
        }
        synchronized (LOCK) {
            words = map;
            prefixes = pref;
        }
        return !map.isEmpty();
    }

    /** 词表是否已加载（约束解码用）。 */
    public static boolean dictReady() {
        synchronized (LOCK) {
            return words != null && !words.isEmpty() && prefixes != null;
        }
    }

    /** 小写前缀是否可能是词表里某个词的开头（约束解码剪枝）。 */
    public static boolean isPrefix(String lower) {
        HashSet<String> p;
        synchronized (LOCK) {
            p = prefixes;
        }
        return p != null && p.contains(lower);
    }

    /** 小写串是否正好是一个词表词。 */
    public static boolean isKnownWord(String lower) {
        Map<String, Integer> d;
        synchronized (LOCK) {
            d = words;
        }
        return d != null && d.containsKey(lower);
    }

    /**
     * 文本里是否有「不像词」的拉丁 token（字母数字混排，或长度 ≥2 却不在词表中）。
     * 供 OCR 低置信时决定是否用词典约束解码重排。
     */
    public static boolean hasUnknownToken(String text) {
        if (text == null || text.isEmpty()) return false;
        Map<String, Integer> d;
        synchronized (LOCK) {
            d = words;
        }
        if (d == null || d.isEmpty()) return false;
        int n = text.length(), i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (!isTokenChar(c)) { i++; continue; }
            int j = i + 1;
            boolean digit = (c >= '0' && c <= '9');
            while (j < n && isTokenChar(text.charAt(j))) {
                char cj = text.charAt(j);
                if (cj >= '0' && cj <= '9') digit = true;
                j++;
            }
            String tok = text.substring(i, j);
            if (digit) return true;
            if (tok.length() >= 2 && !d.containsKey(tok.toLowerCase(Locale.ROOT))) return true;
            i = j;
        }
        return false;
    }

    // ---------- 对外入口 ----------

    /** 对一段识别文本做拼写检查：只改「疑似 OCR 认错的英文单词」，其余原样返回。 */
    public static String correct(String text) {
        return correctWithLog(text, null);
    }

    /**
     * 同 {@link #correct(String)}，并把每一处修改记到 log（形如 "he1lo → hello"，供压感监视 HUD 显示识别过程）；
     * log 为 null 时不记录。
     */
    public static String correctWithLog(String text, java.util.List<String> log) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        Map<String, Integer> dict;
        synchronized (LOCK) {
            dict = words;
        }
        if (dict == null || dict.isEmpty()) return text;
        StringBuilder out = new StringBuilder(text.length() + 4);
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (isTokenChar(c)) {
                int j = i + 1;
                while (j < n && isTokenChar(text.charAt(j))) j++;
                String tok = text.substring(i, j);
                String fixed = fixToken(tok, dict);
                if (log != null && !fixed.equals(tok)) log.add(tok + " → " + fixed);
                out.append(fixed);
                i = j;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    // ---------- 单 token 纠错 ----------

    private static String fixToken(String tok, Map<String, Integer> dict) {
        int len = tok.length();
        if (len < 2) return tok;
        boolean hasDigit = false, hasAlpha = false;
        for (int i = 0; i < len; i++) {
            char c = tok.charAt(i);
            if (c >= '0' && c <= '9') hasDigit = true;
            else if (isAlpha(c)) hasAlpha = true;
        }
        if (!hasAlpha) return tok;                       // 纯数字（含 2nd? 有字母）、日期、公式里的数字：不动
        if (hasDigit && len > 16) return tok;

        String lower = tok.toLowerCase(Locale.ROOT);
        if (!hasDigit && dict.containsKey(lower)) return tok;   // 本身就是词

        String fixed;
        if (hasDigit) {
            fixed = fixDigits(lower, dict, 0, new StringBuilder(), 0);
            if (fixed == null) fixed = dropDigit(lower, dict);
            if (fixed == null) return tok;
        } else {
            if (len < 3 || len > 20) return tok;         // 两字母缩写、超长词不动
            fixed = fixLetters(lower, dict, len);
            if (fixed == null) return tok;
        }
        return matchCase(tok, fixed);
    }

    // ---------- 数字 → 字母（形近） ----------

    /** 数字字符可换成的字母候选（按形近程度从高到低）。 */
    private static final String[] DIGIT_ALTS = {
            "o",        // 0
            "li",       // 1
            "z",        // 2
            "e",        // 3
            "a",        // 4
            "s",        // 5
            "g",        // 6
            "t",        // 7
            "b",        // 8
            "g",        // 9
    };

    private static String fixDigits(String s, Map<String, Integer> dict, int idx, StringBuilder cur, int digitsLeft) {
        if (idx == s.length()) {
            return dict.containsKey(cur.toString()) ? cur.toString() : null;
        }
        char c = s.charAt(idx);
        if (c < '0' || c > '9') {
            cur.append(c);
            String r = fixDigits(s, dict, idx + 1, cur, digitsLeft);
            cur.setLength(cur.length() - 1);
            return r;
        }
        if (digitsLeft >= 3) return null;
        String alt = DIGIT_ALTS[c - '0'];
        for (int k = 0; k < alt.length(); k++) {
            cur.append(alt.charAt(k));
            String r = fixDigits(s, dict, idx + 1, cur, digitsLeft + 1);
            cur.setLength(cur.length() - 1);
            if (r != null) return r;
        }
        return null;
    }

    /** 数字位其实是多认出来的字母（na1me → name）：把某一位数字直接去掉，若成词则采用（取最常用）。 */
    private static String dropDigit(String s, Map<String, Integer> dict) {
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') continue;
            String w = s.substring(0, i) + s.substring(i + 1);
            if (w.length() < 3) continue;
            Integer rank = dict.get(w);
            if (rank != null && rank < bestRank) {
                bestRank = rank;
                best = w;
            }
        }
        return best;
    }

    // ---------- 纯字母：形近替换 + 通用编辑距离 1 ----------

    private static String fixLetters(String lower, Map<String, Integer> dict, int len) {
        // 1) 形近证据（代价低）：单字符 i ↔ l，两字符合并 / 拆开 rn ↔ m、vv ↔ w（含反向）
        Picker strong = new Picker(dict);
        for (int i = 0; i < len; i++) {
            char c = lower.charAt(i);
            if (c == 'i') strong.add(lower, i, 'l', 0.12f);
            else if (c == 'l') strong.add(lower, i, 'i', 0.12f);
        }
        // rn → m
        for (int p = lower.indexOf("rn"); p >= 0; p = lower.indexOf("rn", p + 1)) {
            strong.offer(lower.substring(0, p) + 'm' + lower.substring(p + 2), 0.16f);
        }
        // vv → w
        for (int p = lower.indexOf("vv"); p >= 0; p = lower.indexOf("vv", p + 1)) {
            strong.offer(lower.substring(0, p) + 'w' + lower.substring(p + 2), 0.16f);
        }
        // m → rn、w → vv（拆字）
        for (int i = 0; i < len && len <= 18; i++) {
            char c = lower.charAt(i);
            if (c == 'm') strong.offer(lower.substring(0, i) + "rn" + lower.substring(i + 1), 0.16f);
            else if (c == 'w') strong.offer(lower.substring(0, i) + "vv" + lower.substring(i + 1), 0.16f);
        }
        String r = strong.result(0.50f);
        if (r != null) return r;

        // 2) 通用编辑距离 1：只有候选唯一时才采用
        HashMap<String, Float> cands = new HashMap<>();
        // 替换
        for (int i = 0; i < len; i++) {
            char o = lower.charAt(i);
            for (char c = 'a'; c <= 'z'; c++) {
                if (c == o) continue;
                String w = lower.substring(0, i) + c + lower.substring(i + 1);
                if (dict.containsKey(w)) cands.put(w, 0.90f);
            }
        }
        // 删除
        if (len >= 4) {
            for (int i = 0; i < len; i++) {
                String w = lower.substring(0, i) + lower.substring(i + 1);
                if (dict.containsKey(w)) cands.put(w, 0.88f);
            }
        }
        // 插入
        if (len <= 18) {
            for (int i = 0; i <= len; i++) {
                for (char c = 'a'; c <= 'z'; c++) {
                    String w = lower.substring(0, i) + c + lower.substring(i);
                    if (dict.containsKey(w)) cands.put(w, 0.92f);
                }
            }
        }
        // 相邻转置
        for (int i = 0; i + 1 < len; i++) {
            char a = lower.charAt(i), b = lower.charAt(i + 1);
            if (a == b) continue;
            String w = lower.substring(0, i) + b + a + lower.substring(i + 2);
            if (dict.containsKey(w)) {
                Float old = cands.get(w);
                if (old == null || old > 0.75f) cands.put(w, 0.75f);
            }
        }
        if (cands.size() != 1) return null;
        return cands.keySet().iterator().next();
    }

    /** 强证据候选收集：同一 cost 档里按词频选最优，且要明显胜过次优才采用。 */
    private static final class Picker {
        private final Map<String, Integer> dict;
        private String best;
        private float bestCost = Float.MAX_VALUE;
        private int bestRank = Integer.MAX_VALUE;
        private String second;
        private float secondCost = Float.MAX_VALUE;

        Picker(Map<String, Integer> dict) {
            this.dict = dict;
        }

        /** 把 s 的第 pos 位替换为 ch，若成为词典词则记候选。 */
        void add(String s, int pos, char ch, float cost) {
            String w = s.substring(0, pos) + ch + s.substring(pos + 1);
            offer(w, cost);
        }

        void offer(String w, float cost) {
            Integer rank = dict.get(w);
            if (rank == null) return;
            if (w.equals(best)) {
                if (cost < bestCost) bestCost = cost;
                if (rank < bestRank) bestRank = rank;
                return;
            }
            boolean better = cost < bestCost - 0.001f
                    || (Math.abs(cost - bestCost) <= 0.001f && rank < bestRank);
            if (better) {
                if (!w.equals(second)) {
                    second = best;
                    secondCost = bestCost;
                }
                best = w;
                bestCost = cost;
                bestRank = rank;
            } else if (!w.equals(second) && cost < secondCost) {
                second = w;
                secondCost = cost;
            }
        }

        String result(float maxCost) {
            if (best == null || bestCost > maxCost) return null;
            if (second != null && secondCost - bestCost < 0.10f) return null;
            return best;
        }
    }

    // ---------- 工具 ----------

    /** 按原 token 的大小写风格还原纠错结果。 */
    private static String matchCase(String original, String fixed) {
        boolean upper = false, lower = false;
        for (int i = 0; i < original.length(); i++) {
            char c = original.charAt(i);
            if (c >= 'A' && c <= 'Z') upper = true;
            else if (c >= 'a' && c <= 'z') lower = true;
        }
        if (upper && !lower) return fixed.toUpperCase(Locale.ROOT);
        // 首字母大写（或数字+字母混合且首字母大写）
        char f = original.charAt(0);
        if (f >= 'A' && f <= 'Z') {
            return Character.toUpperCase(fixed.charAt(0)) + fixed.substring(1);
        }
        return fixed;
    }

    private static boolean isAlpha(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isTokenChar(char c) {
        return isAlpha(c) || (c >= '0' && c <= '9');
    }

    private static boolean isWord(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 'a' || c > 'z') return false;
        }
        return true;
    }
}

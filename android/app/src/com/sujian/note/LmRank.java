package com.sujian.note;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * LmRank —— 中英语言模型重排与纠错（纯 Java，无第三方依赖，可脱离设备单测）。
 *
 * 数据来自 ColorOS 便签 17.1.0 的 .ldb 语言资源（逆向 + 格式还原见 unpack/REPORT.md 第 11 节），
 * 随 APK 放在 assets/ocr 下（gzip）：
 * - lm_zh_ngram.bin.gz / lm_en_ngram.bin.gz：字符 n-gram 计数，A 型二进制
 *   （u32 BE 条数 + N×[u16 BE 键长 + UTF-8 键 + u32 BE 计数]）；键长 ≤ 7，U+2423 ␣ 表示空格；
 * - lm_zh_lexicon.bin.gz：每行一个中文词（≥2 字，21 万词；构建时无损保留）；
 * - lm_zh_correction.bin.gz：每行「错词 正确词」（只保留常用字 Top-3000 的条目，约 4 万对）；
 * - lm_en_lexicon.bin.gz：A 型，英文单词 → 语料频次（10 万词，小写归并后 7.6 万）。
 *
 * 打分复刻 libsjk.so PostReco::rank（解码每步用）：
 *   rank(text) = ln P(末字符 | 前文)：前文最长 6 字符从长到短找第一个有计数的上下文，
 *   每退一级乘 0.4；P = 0.4^k · (cnt(suf+ch)+0.5)/(cnt(suf)+0.5)；
 *   全部缺失落一元（标点用 punct 总量、其余用非标点总量），对数下限 -112。
 * 与解码置信度融合：score = (1-w)·ln P_token + w·rank(text)，w = 0.10（中）/ 0.125（英）。
 *
 * 内存：ngram / 词表都按「排序后打包进 char[] 池 + 偏移表」存放（不建 HashMap/HashSet），
 * 中英合计约 12MB；首次加载在后台线程（warmUp）完成。
 */
final class LmRank {
    private static final String ZH_NGRAM = "ocr/lm_zh_ngram.bin.gz";
    private static final String ZH_LEX = "ocr/lm_zh_lexicon.bin.gz";
    private static final String ZH_CORR = "ocr/lm_zh_correction.bin.gz";
    private static final String EN_NGRAM = "ocr/lm_en_ngram.bin.gz";
    private static final String EN_LEX = "ocr/lm_en_lexicon.bin.gz";

    /** 与 ColorOS 配置一致：zh_CN.conf Language-Model-Weight 0.10；en_US.conf 0.125。 */
    static final float W_ZH = 0.10f;
    static final float W_EN = 0.125f;

    static final float BACKOFF = 0.4f;
    static final float SMOOTH = 0.5f;
    static final float MIN_LOG = -112f;

    /**
     * 官方 PostReco::isPunctuation 字符集合（libsjk.so .rodata 0x124da0，94 个字符，去重 90）。
     * 用码点数组构造，避免源码转义与编码问题。
     */
    private static final String PUNCT = buildPunct();

    private static String buildPunct() {
        int[] cp = {
            39,33,34,35,36,37,38,92,40,41,42,43,44,45,46,47,58,59,60,61,62,63,64,91,93,94,95,96,123,
            124,125,126,65282,65283,65284,65285,65286,65287,65288,65289,65290,65291,65292,65293,65295,
            65306,65307,65308,65309,65310,65312,65339,65340,65341,65342,65343,65344,65371,65372,65373,
            65374,65375,65376,65378,65379,65380,12288,12289,12291,12296,12297,12298,12299,12300,12301,
            12302,12303,12304,12305,12308,12309,12310,12311,12312,12313,12314,12315,12316,12317,12318
        };
        StringBuilder sb = new StringBuilder(cp.length);
        for (int c : cp) sb.append((char) c);
        return sb.toString();
    }

    private static final Object LOCK = new Object();
    private static boolean warming;
    private static volatile String lastError = "";

    private static CharLm zhLm;
    private static CountTable zhLex;          // 值为 1 的成员表
    private static Map<String, String> zhCorr;
    private static int zhCorrMaxLen;
    private static CharLm enLm;
    private static CountTable enLex;           // 小写单词 → 最大词频

    private LmRank() {
    }

    // ---------- 加载入口 ----------

    /** 后台预热（HandwritingOcr 引擎加载时调用）。 */
    static void warmUp(final Context ctx) {
        if (ctx == null) return;
        if (isZhReady() && isEnReady()) return;
        final Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            if (warming) return;
            warming = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ensureZh(app);
                } catch (Throwable t) {
                    lastError = "zh " + shortErr(t);
                }
                try {
                    ensureEn(app);
                } catch (Throwable t) {
                    lastError = "en " + shortErr(t);
                } finally {
                    synchronized (LOCK) {
                        warming = false;
                    }
                }
            }
        }, "sujian-lm-warmup");
        t.setDaemon(true);
        t.start();
    }

    static boolean isZhReady() {
        synchronized (LOCK) {
            return zhLm != null && zhLex != null && zhCorr != null;
        }
    }

    static boolean isEnReady() {
        synchronized (LOCK) {
            return enLm != null && enLex != null;
        }
    }

    static String lastError() {
        return lastError == null ? "" : lastError;
    }

    private static void ensureZh(Context ctx) throws Exception {
        synchronized (LOCK) {
            if (zhLm != null && zhLex != null && zhCorr != null) return;
        }
        // 解压只读流、不整块进内存；解析在锁外完成，避免阻塞其它线程
        loadZh(open(ctx, ZH_NGRAM), open(ctx, ZH_LEX), open(ctx, ZH_CORR));
    }

    /** 从三个流加载中文语言包（也供宿主机单测直接注入文件流）。 */
    static void loadZh(InputStream ngramIn, InputStream lexIn, InputStream corrIn) throws Exception {
        CharLm lm = new CharLm(CountTable.fromBinaryGz(ngramIn, false));
        CountTable lex = CountTable.fromLinesGz(lexIn);
        Map<String, String> corr = new HashMap<>(65536);
        int maxLen = 0;
        BufferedReader br = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(new BufferedInputStream(corrIn, 64 * 1024)), StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                int sp = line.indexOf(' ');
                if (sp <= 0 || sp >= line.length() - 1) continue;
                String a = line.substring(0, sp), b = line.substring(sp + 1);
                corr.put(a, b);
                if (a.length() > maxLen) maxLen = a.length();
            }
        } finally {
            try {
                br.close();
            } catch (Throwable ignored) {
            }
        }
        if (lm.t.size() < 1000 || lex.size() < 1000 || corr.isEmpty()) throw new IOException("中文语言包缺失或损坏");
        synchronized (LOCK) {
            zhLm = lm;
            zhLex = lex;
            zhCorr = corr;
            zhCorrMaxLen = maxLen;
        }
    }

    private static void ensureEn(Context ctx) throws Exception {
        synchronized (LOCK) {
            if (enLm != null && enLex != null) return;
        }
        loadEn(open(ctx, EN_NGRAM), open(ctx, EN_LEX));
    }

    /** 从两个流加载英文语言包（也供宿主机单测）。 */
    static void loadEn(InputStream ngramIn, InputStream lexIn) throws Exception {
        CharLm lm = new CharLm(CountTable.fromBinaryGz(ngramIn, false));
        CountTable lex = CountTable.fromBinaryGz(lexIn, true);
        if (lm.t.size() < 1000 || lex.size() < 1000) throw new IOException("英文语言包缺失或损坏");
        synchronized (LOCK) {
            enLm = lm;
            enLex = lex;
        }
    }

    static void resetForTest() {
        synchronized (LOCK) {
            zhLm = null;
            zhLex = null;
            zhCorr = null;
            zhCorrMaxLen = 0;
            enLm = null;
            enLex = null;
        }
    }

    private static InputStream open(Context ctx, String name) throws IOException {
        return ctx.getApplicationContext().getAssets().open(name);
    }

    private static String shortErr(Throwable t) {
        String m = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    // ---------- 对外查询 ----------

    /** 中文 rank：ln P(末字符 | 前文)。语言包未就绪时返回 0（不影响解码）。 */
    static float rankZh(String text) {
        CharLm lm;
        synchronized (LOCK) {
            lm = zhLm;
        }
        return lm == null ? 0f : lm.rank(text);
    }

    /** 英文 rank：同上（英文 ngram 里空格记作 U+2423，调用方传入普通文本即可；大小写统一按小写打分）。 */
    static float rankEn(String text) {
        CharLm lm;
        synchronized (LOCK) {
            lm = enLm;
        }
        return lm == null ? 0f : lm.rank(text == null ? "" : text.toLowerCase(java.util.Locale.ROOT));
    }

    /** 英文单词是否在 7.6 万词表里（小写）。 */
    static boolean enKnown(String lower) {
        CountTable t;
        synchronized (LOCK) {
            t = enLex;
        }
        return t != null && t.get(lower) > 0;
    }

    /** 小写前缀是否可能是词表里某个词的开头（beam 前缀剪枝）。 */
    static boolean enIsPrefix(String lower) {
        CountTable t;
        synchronized (LOCK) {
            t = enLex;
        }
        return t == null || t.hasPrefix(lower);
    }

    /** 英文词频（0 = 不在词表）。 */
    static int enFreq(String lower) {
        CountTable t;
        synchronized (LOCK) {
            t = enLex;
        }
        return t == null ? 0 : t.get(lower);
    }

    /**
     * 中文词表覆盖率：文本里被 2–4 字词表词覆盖的字数 / 总字数。
     * 用于「笔画模型结果 vs 位图结果」择优（如 我们一起去 覆盖 5/5，我门一起去 覆盖 1/5）。
     */
    static float zhWordCoverage(String s) {
        CountTable lex;
        synchronized (LOCK) {
            lex = zhLex;
        }
        if (lex == null || s == null || s.isEmpty()) return 0f;
        int n = s.length();
        int[] dp = new int[n + 1];
        for (int i = 0; i < n; i++) {
            if (dp[i] > dp[i + 1]) dp[i + 1] = dp[i];
            if (!isCjkChar(s.charAt(i))) continue;
            int maxL = Math.min(4, n - i);
            for (int l = 2; l <= maxL; l++) {
                if (lex.get(s.substring(i, i + l)) > 0) {
                    if (dp[i] + l > dp[i + l]) dp[i + l] = dp[i] + l;
                }
            }
        }
        return dp[n] / (float) n;
    }

    private static boolean isCjkChar(char c) {
        return c >= 0x4E00 && c <= 0x9FFF;
    }

    /**
     * 中文纠错：按纠错表贪心扫描（每个位置优先匹配最长错词），
     * 且只有「替换后在当前前文下 LM 分更高」才替换，避免把「便签」这类正常词改掉。
     *
     * @param fixes 可为 null；发生替换时追加 "错 → 对"
     */
    static String correctZh(String text, List<String> fixes) {
        Map<String, String> corr;
        CharLm lm;
        int maxLen;
        synchronized (LOCK) {
            corr = zhCorr;
            lm = zhLm;
            maxLen = zhCorrMaxLen;
        }
        if (corr == null || text == null || text.length() < 2) return text;
        StringBuilder out = new StringBuilder(text.length());
        int i = 0, n = text.length();
        while (i < n) {
            boolean hit = false;
            int lim = Math.min(maxLen, n - i);
            for (int l = lim; l >= 2; l--) {
                String w = text.substring(i, i + l);
                String r = corr.get(w);
                if (r == null) continue;
                boolean better = true;
                if (lm != null) {
                    String before = out.toString();
                    int pl = before.length();
                    int ctxLen = Math.min(6, pl);
                    float oldScore = lm.rank(before.substring(pl - ctxLen) + w);
                    float newScore = lm.rank(before.substring(pl - ctxLen) + r);
                    better = newScore >= oldScore - 0.001f;
                }
                if (!better) continue;
                if (fixes != null) fixes.add(w + " → " + r);
                out.append(r);
                i += l;
                hit = true;
                break;
            }
            if (!hit) {
                out.append(text.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    // ---------- 字符 n-gram LM ----------

    static final class CharLm {
        private final CountTable t;
        private final double total; // 非标点单字计数总和
        private final double punct; // 标点单字计数总和

        CharLm(CountTable table) {
            this.t = table;
            double tot = 0, pun = 0;
            int n = table.size();
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < n; i++) {
                int len = table.keyLen(i);
                if (len != 1) continue;
                table.keyAt(i, sb);
                char c = sb.charAt(0);
                int v = table.valAt(i);
                if (PUNCT.indexOf(c) >= 0) pun += v;
                else tot += v;
            }
            this.total = tot;
            this.punct = pun;
        }

        /** 复刻 PostReco::rank：ln P(末字符 | 前文)；下限 -112。 */
        float rank(String text) {
            if (text == null || text.isEmpty()) return MIN_LOG;
            int n = text.length();
            char ch = text.charAt(n - 1);
            int ctxEnd = n - 1;
            int maxK = Math.min(6, ctxEnd);
            double back = 1.0;
            String chStr = String.valueOf(ch);
            for (int k = maxK; k >= 0; k--) {
                String suf = k == 0 ? "" : text.substring(ctxEnd - k, ctxEnd);
                int joint = t.get(suf + chStr);
                if (joint > 0) {
                    double p = back * (joint + SMOOTH) / (t.get(suf) + SMOOTH);
                    return (float) Math.max(MIN_LOG, Math.log(Math.max(p, 1e-49)));
                }
                back *= BACKOFF;
            }
            double p;
            if (PUNCT.indexOf(ch) >= 0) {
                p = back * (t.get(chStr) + SMOOTH) / (punct + SMOOTH);
            } else {
                p = back * (t.get(chStr) + SMOOTH) / (total + SMOOTH);
            }
            return (float) Math.max(MIN_LOG, Math.log(Math.max(p, 1e-49)));
        }
    }

    // ---------- 紧凑排序表 ----------

    /**
     * 排序打包的字符串表：char[] 池 + 偏移 + int 值，二分查找。
     * 相比 HashMap 省一半以上内存，查找 O(log n)（键长 ≤ 7，比较很快）。
     */
    static final class CountTable {
        private final char[] pool;
        private final int[] off;
        private final int[] val;
        private final int n;

        private CountTable(char[] pool, int[] off, int[] val, int n) {
            this.pool = pool;
            this.off = off;
            this.val = val;
            this.n = n;
        }

        int size() {
            return n;
        }

        int keyLen(int i) {
            return off[i + 1] - off[i];
        }

        void keyAt(int i, StringBuilder sb) {
            sb.setLength(0);
            sb.append(pool, off[i], off[i + 1] - off[i]);
        }

        int valAt(int i) {
            return val[i];
        }

        int get(String key) {
            int lo = 0, hi = n - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int c = cmp(mid, key);
                if (c < 0) lo = mid + 1;
                else if (c > 0) hi = mid - 1;
                else return val[mid];
            }
            return 0;
        }

        boolean hasPrefix(String p) {
            int lo = 0, hi = n;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (cmp(mid, p) < 0) lo = mid + 1;
                else hi = mid;
            }
            if (lo >= n) return false;
            int s = off[lo], len = off[lo + 1] - s;
            if (len < p.length()) return false;
            for (int i = 0; i < p.length(); i++) {
                if (pool[s + i] != p.charAt(i)) return false;
            }
            return true;
        }

        private int cmp(int idx, String key) {
            int s = off[idx], len = off[idx + 1] - s, kl = key.length();
            int m = Math.min(len, kl);
            for (int i = 0; i < m; i++) {
                char a = pool[s + i], b = key.charAt(i);
                if (a != b) return a - b;
            }
            return len - kl;
        }

        /**
         * 读 A 型二进制（gzip）：u32 BE N + N×[u16 BE 字节长 + UTF-8 键 + u32 BE 值]。
         * lowerAggregate=true 时键转小写并合并（取最大计数），用于英文词表。
         */
        static CountTable fromBinaryGz(InputStream raw, boolean lowerAggregate) throws IOException {
            DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw), 64 * 1024));
            try {
                long cnt = in.readInt() & 0xFFFFFFFFL;
                if (cnt <= 0 || cnt > 5_000_000L) throw new IOException("bad table size " + cnt);
                String[] keys;
                int[] vals;
                if (lowerAggregate) {
                    HashMap<String, Integer> map = new HashMap<>((int) (cnt * 1.4) + 16);
                    for (long i = 0; i < cnt; i++) {
                        int len = in.readUnsignedShort();
                        byte[] b = new byte[len];
                        in.readFully(b);
                        int v = in.readInt();
                        String k = new String(b, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                        Integer old = map.get(k);
                        if (old == null || v > old) map.put(k, v);
                    }
                    int sz = map.size();
                    keys = new String[sz];
                    vals = new int[sz];
                    int j = 0;
                    for (Map.Entry<String, Integer> e : map.entrySet()) {
                        keys[j] = e.getKey();
                        vals[j] = e.getValue();
                        j++;
                    }
                } else {
                    keys = new String[(int) cnt];
                    vals = new int[(int) cnt];
                    for (int i = 0; i < cnt; i++) {
                        int len = in.readUnsignedShort();
                        byte[] b = new byte[len];
                        in.readFully(b);
                        vals[i] = in.readInt();
                        keys[i] = new String(b, StandardCharsets.UTF_8);
                    }
                }
                return pack(keys, vals);
            } catch (EOFException e) {
                throw new IOException("语言表提前结束");
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }

        /** 读文本行表（每行一个键，值记 1）。 */
        static CountTable fromLinesGz(InputStream raw) throws IOException {
            List<String> list = new ArrayList<>(220000);
            BufferedReader br = new BufferedReader(new InputStreamReader(new GZIPInputStream(raw), StandardCharsets.UTF_8), 64 * 1024);
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    if (!line.isEmpty()) list.add(line);
                }
            } finally {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
            String[] keys = list.toArray(new String[0]);
            int[] vals = new int[keys.length];
            java.util.Arrays.fill(vals, 1);
            return pack(keys, vals);
        }

        private static CountTable pack(String[] keys, int[] vals) {
            int n = keys.length;
            sort(keys, vals, 0, n - 1);
            // 去重（排序后相邻重复键保留最大值）
            int u = 0;
            for (int i = 0; i < n; i++) {
                if (u > 0 && keys[i].equals(keys[u - 1])) {
                    if (vals[i] > vals[u - 1]) vals[u - 1] = vals[i];
                } else {
                    keys[u] = keys[i];
                    vals[u] = vals[i];
                    u++;
                }
            }
            n = u;
            int total = 0;
            for (int i = 0; i < n; i++) total += keys[i].length();
            char[] pool = new char[total];
            int[] off = new int[n + 1];
            int[] val = new int[n];
            int p = 0;
            for (int i = 0; i < n; i++) {
                off[i] = p;
                String k = keys[i];
                k.getChars(0, k.length(), pool, p);
                p += k.length();
                val[i] = vals[i];
            }
            off[n] = p;
            return new CountTable(pool, off, val, n);
        }

        /** 原地快排（键 + 并行值），三数取中 + 小数组插入排序。 */
        private static void sort(String[] k, int[] v, int lo, int hi) {
            while (lo < hi) {
                if (hi - lo < 24) {
                    for (int i = lo + 1; i <= hi; i++) {
                        String kv = k[i];
                        int vv = v[i];
                        int j = i - 1;
                        while (j >= lo && k[j].compareTo(kv) > 0) {
                            k[j + 1] = k[j];
                            v[j + 1] = v[j];
                            j--;
                        }
                        k[j + 1] = kv;
                        v[j + 1] = vv;
                    }
                    return;
                }
                int mid = (lo + hi) >>> 1;
                if (k[mid].compareTo(k[lo]) < 0) swap(k, v, lo, mid);
                if (k[hi].compareTo(k[lo]) < 0) swap(k, v, lo, hi);
                if (k[hi].compareTo(k[mid]) < 0) swap(k, v, mid, hi);
                String pivot = k[mid];
                swap(k, v, mid, hi - 1);
                int i = lo, j = hi - 1;
                for (;;) {
                    while (k[++i].compareTo(pivot) < 0) {
                    }
                    while (k[--j].compareTo(pivot) > 0) {
                    }
                    if (i >= j) break;
                    swap(k, v, i, j);
                }
                swap(k, v, i, hi - 1);
                if (i - lo < hi - i) {
                    sort(k, v, lo, i - 1);
                    lo = i + 1;
                } else {
                    sort(k, v, i + 1, hi);
                    hi = i - 1;
                }
            }
        }

        private static void swap(String[] k, int[] v, int a, int b) {
            String tk = k[a];
            k[a] = k[b];
            k[b] = tk;
            int tv = v[a];
            v[a] = v[b];
            v[b] = tv;
        }
    }
}

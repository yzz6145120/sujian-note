package com.sujian.note;

import android.content.Context;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ZhInkOcr —— 中文手写「笔画序列」识别（设备本地推理）。
 *
 * 模型来自 ColorOS 便签 17.1.0 的 zh.hdb（解密后放 assets/ocr）：
 * - zh_1_encoder.ort：输入 [1, T, 3] = [dx/scale, dy/scale, penUp]，差分**不跨笔画重置**
 *   （与官方 libsjk.so FUN_0040dd18 一致：只有整条 trace 第一个点增量为 0，之后每笔首点是
 *   上一笔末点→本笔首点的跳变；每笔末点 penUp = 1）；
 * - zh_1_decoder.ort：自回归输出 15405 类（0 = &lt;eol&gt;，其余为单字/符号，含 ␣ 空格），
 *   每步输入上一 token、encoder 两路特征、隐状态与 attention past；
 * - zh_dictionary.txt：类别号 → 字符；
 * - zh_aligner.ort（可选）：输入 trace 特征 + 已解码 token 序列 [1, M] int32，
 *   输出 [1, T/4, M] 注意力矩阵，用于把每个字对齐回笔画时间区间（逐字诊断 / 后续重选）。
 *
 * 解码：整行笔画直接送入，不需要先切字；按「笔画尺寸中位数 × 0.55 / 0.80 / 1.10」三档尺度
 * 各跑一次 LM + beam 搜索（beam 8、每步 top-8），打分用官方 PostReco::rank 融合公式
 *   comb = (1-w)·ln P_token + w·rank(前缀+新字符)，w = 0.10（zh_CN.conf Language-Model-Weight）。
 * 取「联合分 / (字数+1)」最高的一档；识别后再按 zh_correction 纠错表做上下文守卫替换。
 *
 * 全程本机完成，不联网、不写盘。必须在工作线程调用；不抛异常，失败返回空结果。
 */
final class ZhInkOcr {
    static final String ENC_ASSET = "ocr/zh_1_encoder.ort";
    static final String DEC_ASSET = "ocr/zh_1_decoder.ort";
    static final String DICT_ASSET = "ocr/zh_dictionary.txt";
    static final String ALIGN_ASSET = "ocr/zh_aligner.ort";

    /** 置信度正常阈值：低于它照常采用但标「低置信」。 */
    static final float OK_CONF = 0.75f;
    /** 采用阈值：低于它的中文行结果不替换（保留 PP-OCR 结果或手写原样）。 */
    static final float MIN_CONF = 0.25f;

    private static final int MAX_LEN = 40;
    private static final int BEAM_W = 8;
    private static final int BEAM_TOPK = 8;

    /** 尺度候选：相对「单笔最大边长的中位数」。 */
    private static final float[] SCALE_MULTS = {0.55f, 0.80f, 1.10f};

    private static final Object LOCK = new Object();
    /** 串行化模型加载，避免后台 warmUp 与首次识别同时各建一份 ONNX 会话（内存翻倍）。 */
    private static final Object LOAD_LOCK = new Object();
    private static OrtEnvironment env;
    private static OrtSession enc;
    private static OrtSession dec;
    private static OrtSession aligner;
    private static boolean alignerTried;
    private static String[] dict;
    /** 字符 → 类别号（反查用，避免每行线性扫描 1.5 万类）。 */
    private static int[] charIds;
    private static boolean warming;
    private static volatile String lastError = "";

    private ZhInkOcr() {
    }

    /** 一行（整行）的中文笔画识别结果。 */
    static final class LineResult {
        String text = "";
        float conf;
        boolean low;
        String note = "";
        int chars;
        /** 逐字对齐到点序列的区间（闭区间下标，对应送入模型的 T 个点）；未对齐时 null。 */
        int[] charStarts;
        int[] charEnds;
    }

    // ---------- 引擎加载 ----------

    static void warmUp(final Context ctx) {
        if (ctx == null) return;
        if (isReady()) return;
        final Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            if (enc != null || warming) return;
            warming = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ensureEngine(app);
                } catch (Throwable t) {
                    lastError = shortErr(t);
                } finally {
                    synchronized (LOCK) {
                        warming = false;
                    }
                }
            }
        }, "sujian-zhink-warmup");
        t.setDaemon(true);
        t.start();
    }

    static boolean isReady() {
        synchronized (LOCK) {
            return enc != null && dec != null && dict != null;
        }
    }

    private static void ensureEngine(Context ctx) throws Exception {
        synchronized (LOAD_LOCK) {
            synchronized (LOCK) {
                if (enc != null && dec != null && dict != null) return;
            }
            loadEngine(ctx);
        }
    }

    private static void loadEngine(Context ctx) throws Exception {
        byte[] encBytes = readAsset(ctx, ENC_ASSET);
        byte[] decBytes = readAsset(ctx, DEC_ASSET);
        String[] d = readDict(ctx, DICT_ASSET);
        if (encBytes == null || encBytes.length < 1024) throw new Exception("中文笔画模型缺失或损坏");
        if (decBytes == null || decBytes.length < 1024) throw new Exception("中文解码模型缺失或损坏");
        if (d == null || d.length < 1000) throw new Exception("中文识别词典缺失或损坏");
        OrtEnvironment e = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
        try {
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        } catch (Throwable ignored) {
        }
        int threads = Math.max(1, Math.min(2, Runtime.getRuntime().availableProcessors() / 2));
        try {
            opts.setIntraOpNumThreads(threads);
        } catch (Throwable ignored) {
        }
        OrtSession s1 = e.createSession(encBytes, opts);
        OrtSession s2 = e.createSession(decBytes, opts);
        int[] ids = new int[65536];
        for (int i = 1; i < d.length; i++) {
            String t = d[i];
            if (t != null && t.length() == 1) ids[t.charAt(0)] = i;
        }
        synchronized (LOCK) {
            env = e;
            enc = s1;
            dec = s2;
            dict = d;
            charIds = ids;
        }
        // aligner 是可选增强：加载失败不影响识别
        try {
            ensureAligner(ctx);
        } catch (Throwable ignored) {
        }
    }

    private static boolean ensureAligner(Context ctx) {
        synchronized (LOCK) {
            if (aligner != null) return true;
            if (alignerTried) return false;
            alignerTried = true;
        }
        try {
            byte[] b = readAsset(ctx, ALIGN_ASSET);
            if (b == null || b.length < 1024) return false;
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            try {
                opts.setIntraOpNumThreads(1);
            } catch (Throwable ignored) {
            }
            OrtSession s = OrtEnvironment.getEnvironment().createSession(b, opts);
            synchronized (LOCK) {
                aligner = s;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static byte[] readAsset(Context ctx, String name) throws Exception {
        InputStream is = ctx.getApplicationContext().getAssets().open(name);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(4 * 1024 * 1024);
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try {
                is.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String[] readDict(Context ctx, String name) throws Exception {
        InputStream is = ctx.getApplicationContext().getAssets().open(name);
        BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        try {
            Map<Integer, String> map = new HashMap<>();
            int max = 0;
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                int tab = line.lastIndexOf('\t');
                if (tab <= 0) continue;
                int id;
                try {
                    id = Integer.parseInt(line.substring(tab + 1).trim());
                } catch (NumberFormatException ex) {
                    continue;
                }
                map.put(id, line.substring(0, tab));
                if (id > max) max = id;
            }
            if (map.isEmpty()) return null;
            String[] out = new String[max + 1];
            for (int i = 0; i <= max; i++) {
                String s = map.get(i);
                out[i] = s == null ? "" : s;
            }
            return out;
        } finally {
            try {
                br.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------- 行识别 ----------

    /**
     * 识别一行中文笔画（整行送模型，不切字）。
     *
     * @param strokes 帧内全部普通笔迹的点列（位图像素坐标，x, y, p 三元组；按落笔先后排列）
     * @param box     该行在墨迹位图中的框 {x0, y0, x1, y1}
     */
    static LineResult recognizeLine(Context ctx, float[][] strokes, int[] box) {
        LineResult out = new LineResult();
        if (ctx == null || strokes == null || strokes.length == 0 || box == null) return out;
        try {
            ensureEngine(ctx);
            lastError = "";
            int bw = box[2] - box[0] + 1, bh = box[3] - box[1] + 1;
            if (bw < 4 || bh < 4) return out;
            float margin = Math.max(4f, bh * 0.30f);
            float lx0 = box[0] - margin, lx1 = box[2] + margin;
            float ly0 = box[1] - margin, ly1 = box[3] + margin;
            List<float[]> picked = new ArrayList<>();
            float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            for (int i = 0; i < strokes.length; i++) {
                float[] s = strokes[i];
                if (s == null || s.length < 6) continue;
                float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y0 = Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
                int pn = s.length / 3;
                for (int k = 0; k < pn; k++) {
                    float x = s[k * 3], y = s[k * 3 + 1];
                    if (x < x0) x0 = x;
                    if (x > x1) x1 = x;
                    if (y < y0) y0 = y;
                    if (y > y1) y1 = y;
                }
                float cx = (x0 + x1) * 0.5f, cy = (y0 + y1) * 0.5f;
                if (cx < lx0 || cx > lx1 || cy < ly0 || cy > ly1) continue;
                picked.add(s);
                if (y0 < minY) minY = y0;
                if (y1 > maxY) maxY = y1;
            }
            if (picked.isEmpty()) return out;
            float[][] all = picked.toArray(new float[picked.size()][]);
            int T = 0;
            float[] sizes = new float[all.length];
            for (int i = 0; i < all.length; i++) {
                float[] s = all[i];
                int pn = s.length / 3;
                T += pn;
                float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y0 = Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
                for (int k = 0; k < pn; k++) {
                    float x = s[k * 3], y = s[k * 3 + 1];
                    if (x < x0) x0 = x;
                    if (x > x1) x1 = x;
                    if (y < y0) y0 = y;
                    if (y > y1) y1 = y;
                }
                sizes[i] = Math.max(x1 - x0, y1 - y0);
            }
            if (T < 2) return out;
            // 尺度基准：单笔最大边长的中位数（近似官方按笔画统计的分位数，避免整行宽度撑爆尺度）
            Arrays.sort(sizes);
            float base = sizes[sizes.length / 2];
            if (!(base > 1f) || Float.isInfinite(base)) {
                base = Math.max(bw, bh);
            }
            float w = LmRank.W_ZH;
            boolean useLm = LmRank.isZhReady();
            Decoded best = null;
            float bestMult = 1f;
            long ts = System.currentTimeMillis();
            for (int m = 0; m < SCALE_MULTS.length; m++) {
                Decoded d = beamDecode(all, base * SCALE_MULTS[m], w, useLm);
                if (d != null && !d.text.isEmpty()) {
                    if (best == null || d.avgScore > best.avgScore) {
                        best = d;
                        bestMult = SCALE_MULTS[m];
                    }
                }
                // 时间预算：已有可用结果且已花超过 1.5s 就不再试剩余尺度，避免一行拖慢整页
                if (best != null && d != null && !d.text.isEmpty()
                        && System.currentTimeMillis() - ts > 1500) break;
            }
            if (best == null || best.text.isEmpty()) return out;
            String text = best.text.replace('\u2423', ' ').trim();
            if (text.isEmpty()) return out;
            String note = null;
            if (useLm) {
                List<String> fixes = new ArrayList<>();
                String fixed = LmRank.correctZh(text, fixes);
                if (!fixed.equals(text)) {
                    note = "纠错 " + join(fixes);
                    text = fixed;
                }
            }
            out.text = text;
            out.conf = best.conf;
            out.low = out.conf < OK_CONF;
            out.chars = text.length();
            out.note = note == null ? "" : note;
            // 逐字对齐（可选）：仅当 token 数 == 输出字符数时有效
            if (best.tokenIds != null && text.length() == best.emit) {
                try {
                    int[] starts = new int[best.emit];
                    int[] ends = new int[best.emit];
                    if (align(all, base * bestMult, best.tokenIds, T, starts, ends)) {
                        out.charStarts = starts;
                        out.charEnds = ends;
                    }
                } catch (Throwable ignored) {
                }
            }
            return out;
        } catch (Throwable t) {
            out.text = "";
            lastError = shortErr(t);
            return out;
        }
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    static String lastError() {
        return lastError == null ? "" : lastError;
    }

    /** 该字符是否在中文模型词典里（用于判断候选质量）。 */
    static boolean isKnownChar(char c) {
        int[] map;
        synchronized (LOCK) {
            map = charIds;
        }
        if (map == null) return false;
        return c < map.length && map[c] > 0;
    }

    private static String shortErr(Throwable t) {
        String m = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    // ---------- beam 解码 ----------

    private static final class Decoded {
        String text = "";
        int[] tokenIds;
        float conf;       // exp(平均 token 对数概率)
        float avgScore;   // 联合分 / (字数+1)
        int emit;
    }

    private static final class BNode {
        final StringBuilder sb;
        final float score;    // 联合分累加（含结束符）
        final double emitLog; // token log 概率累加
        final int emit;
        final int tok;
        final float[] state;
        final float[] past;

        BNode(StringBuilder sb, float score, double emitLog, int emit, int tok, float[] state, float[] past) {
            this.sb = sb;
            this.score = score;
            this.emitLog = emitLog;
            this.emit = emit;
            this.tok = tok;
            this.state = state;
            this.past = past;
        }
    }

    private static Decoded beamDecode(float[][] strokes, float scale, float w, boolean useLm) {
        OnnxTensor po = null, ctxT = null;
        try {
            EncOut eo = encode(strokes, scale);
            po = eo.po;
            ctxT = eo.ctx;
            List<BNode> beams = new ArrayList<>();
            beams.add(new BNode(new StringBuilder(), 0f, 0d, 0, 0, eo.dense.clone(), new float[eo.tp]));
            List<BNode> finished = new ArrayList<>();
            for (int step = 0; step < MAX_LEN && !beams.isEmpty(); step++) {
                List<BNode> next = new ArrayList<>();
                for (int bi = 0; bi < beams.size(); bi++) {
                    BNode b = beams.get(bi);
                    Step s;
                    try {
                        s = decodeStep(eo, b.state, b.past, b.tok);
                    } catch (Throwable t) {
                        continue;
                    }
                    float[] p = s.prob;
                    int[] idx = new int[BEAM_TOPK];
                    for (int k = 0; k < BEAM_TOPK; k++) idx[k] = -1;
                    for (int c = 0; c < p.length; c++) {
                        float pc = p[c];
                        if (pc <= 0f) continue;
                        if (idx[BEAM_TOPK - 1] >= 0 && pc <= p[idx[BEAM_TOPK - 1]]) continue;
                        int pos = BEAM_TOPK - 1;
                        while (pos > 0 && (idx[pos - 1] < 0 || pc > p[idx[pos - 1]])) {
                            idx[pos] = idx[pos - 1];
                            pos--;
                        }
                        idx[pos] = c;
                    }
                    for (int k = 0; k < BEAM_TOPK; k++) {
                        int c = idx[k];
                        if (c < 0) continue;
                        float pc = p[c];
                        if (pc < 1e-5f) continue;
                        float lpc = (float) Math.log(pc);
                        if (c == 0) {
                            finished.add(new BNode(b.sb, b.score + (1f - w) * lpc, b.emitLog, b.emit, c, s.state, s.past));
                            continue;
                        }
                        String cs = tokenOf(c);
                        if (cs.length() != 1) continue;
                        if (b.emit >= MAX_LEN) continue;
                        float comb;
                        if (useLm) {
                            comb = (1f - w) * lpc + w * LmRank.rankZh(b.sb.toString() + cs);
                        } else {
                            comb = lpc;
                        }
                        next.add(new BNode(new StringBuilder(b.sb).append(cs), b.score + comb, b.emitLog + lpc,
                                b.emit + 1, c, s.state, s.past));
                    }
                }
                if (next.isEmpty()) break;
                Collections.sort(next, new Comparator<BNode>() {
                    @Override
                    public int compare(BNode a, BNode b) {
                        return Float.compare(b.score, a.score);
                    }
                });
                // 剪枝：每个后续 token 的联合分 ≤ 0，当前总分已追不上最优完成项的 beam 不必再展开
                float bestFin = -Float.MAX_VALUE;
                for (int i = 0; i < finished.size(); i++) {
                    BNode f = finished.get(i);
                    if (f.emit > 0 && f.score > bestFin) bestFin = f.score;
                }
                if (bestFin > -Float.MAX_VALUE / 2) {
                    while (!next.isEmpty() && next.get(next.size() - 1).score <= bestFin) {
                        next.remove(next.size() - 1);
                    }
                    if (next.isEmpty()) break;
                }
                if (next.size() > BEAM_W) next = new ArrayList<>(next.subList(0, BEAM_W));
                beams = next;
            }
            BNode best = null;
            for (int i = 0; i < finished.size(); i++) {
                BNode f = finished.get(i);
                if (f.emit <= 0) continue;
                if (best == null || f.score > best.score) best = f;
            }
            if (best == null) {
                // 没吐出结束符：取未完成 beam 里分最高的（截断在 MAX_LEN）
                for (int i = 0; i < beams.size(); i++) {
                    BNode f = beams.get(i);
                    if (f.emit <= 0) continue;
                    if (best == null || f.score > best.score) best = f;
                }
            }
            if (best == null) return null;
            Decoded d = new Decoded();
            d.text = best.sb.toString();
            d.emit = best.emit;
            d.tokenIds = tokensOf(best.sb);
            double avgLog = best.emit > 0 ? best.emitLog / best.emit : 0d;
            d.conf = (float) Math.exp(avgLog);
            d.avgScore = best.score / (best.emit + 1);
            return d;
        } catch (Throwable t) {
            return null;
        } finally {
            closeQuietly(po);
            closeQuietly(ctxT);
        }
    }

    private static int[] tokensOf(StringBuilder sb) {
        int n = sb.length();
        int[] ids = new int[n];
        int[] map;
        synchronized (LOCK) {
            map = charIds;
        }
        if (map == null) return ids;
        for (int i = 0; i < n; i++) {
            char ch = sb.charAt(i);
            ids[i] = ch < map.length ? map[ch] : 0;
        }
        return ids;
    }

    private static String[] dictRef() {
        synchronized (LOCK) {
            return dict;
        }
    }

    // ---------- 逐字对齐 ----------

    /**
     * 用 aligner 计算每个 token 对应的点区间（闭区间）。
     * 输出 alignment = [1, T/4, M]（每个时间步对 M 个 token 的注意力）；取每个 token 的峰值时间步，
     * 相邻 token 峰值中点作为分界。
     */
    private static boolean align(float[][] strokes, float scale, int[] tokenIds, int T, int[] starts, int[] ends) {
        OrtSession al;
        synchronized (LOCK) {
            al = aligner;
        }
        if (al == null || tokenIds == null || tokenIds.length == 0) return false;
        OnnxTensor in1 = null, in2 = null;
        OrtSession.Result res = null;
        try {
            float[] feats = buildFeats(strokes, scale);
            in1 = OnnxTensor.createTensor(env, FloatBuffer.wrap(feats), new long[]{1, T, 3});
            in2 = OnnxTensor.createTensor(env, IntBuffer.wrap(tokenIds), new long[]{1, tokenIds.length});
            Map<String, OnnxTensor> in = new HashMap<>(2);
            in.put("input_1", in1);
            in.put("input_2", in2);
            res = al.run(in);
            float[][][] a = (float[][][]) optValue(res, "alignment").getValue();
            float[][] mat = a[0];
            int steps = mat.length, m = tokenIds.length;
            if (steps <= 0 || m <= 0) return false;
            int[] peak = new int[m];
            for (int j = 0; j < m; j++) {
                int bestT = 0;
                float bestV = -1f;
                for (int t = 0; t < steps; t++) {
                    float v = mat[t][j];
                    if (v > bestV) {
                        bestV = v;
                        bestT = t;
                    }
                }
                peak[j] = bestT;
            }
            // 峰值单调化（取前缀最大值），避免抖动造成区间倒挂
            for (int j = 1; j < m; j++) {
                if (peak[j] < peak[j - 1]) peak[j] = peak[j - 1];
            }
            int[] bound = new int[m + 1];
            bound[0] = 0;
            for (int j = 1; j < m; j++) {
                int midStep = (peak[j - 1] + peak[j]) / 2;
                bound[j] = Math.min(T, (midStep + 1) * 4);
            }
            bound[m] = T;
            for (int j = 0; j < m; j++) {
                starts[j] = bound[j];
                ends[j] = Math.max(bound[j], bound[j + 1] - 1);
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            closeQuietly(in1);
            closeQuietly(in2);
            closeQuietly(res);
        }
    }

    // ---------- 编码 / 解码单步 ----------

    private static final class EncOut {
        OnnxTensor po;
        OnnxTensor ctx;
        float[] dense;
        int tp;
    }

    private static final class Step {
        float[] prob;
        float[] state;
        float[] past;
    }

    /** [dx/scale, dy/scale, penUp]，差分跨笔画不重置（官方 FUN_0040dd18 行为）。 */
    private static float[] buildFeats(float[][] strokes, float scale) {
        int T = 0;
        for (int i = 0; i < strokes.length; i++) T += strokes[i].length / 3;
        float[] feats = new float[T * 3];
        int p = 0;
        float px = 0f, py = 0f;
        for (int i = 0; i < strokes.length; i++) {
            float[] s = strokes[i];
            int pn = s.length / 3;
            for (int k = 0; k < pn; k++) {
                float x = s[k * 3], y = s[k * 3 + 1];
                if (p > 0) {
                    feats[p] = (x - px) / scale;
                    feats[p + 1] = (y - py) / scale;
                }
                feats[p + 2] = (k == pn - 1) ? 1f : 0f;
                px = x;
                py = y;
                p += 3;
            }
        }
        return feats;
    }

    private static EncOut encode(float[][] strokes, float scale) throws Exception {
        float[] feats = buildFeats(strokes, scale);
        int T = feats.length / 3;
        OnnxTensor in = null;
        OrtSession.Result res = null;
        try {
            in = OnnxTensor.createTensor(env, FloatBuffer.wrap(feats), new long[]{1, T, 3});
            res = enc.run(Collections.singletonMap("input_1", in));
            float[][][] poA = (float[][][]) optValue(res, "average_pooling1d_1").getValue();
            float[][][] ctxA = (float[][][]) optValue(res, "ctx_2").getValue();
            float[][] denseA = (float[][]) optValue(res, "dense").getValue();
            int tp = poA[0].length;
            int feat = poA[0][0].length;
            float[] poFlat = new float[tp * feat];
            float[] ctxFlat = new float[tp * feat];
            for (int t = 0; t < tp; t++) {
                System.arraycopy(poA[0][t], 0, poFlat, t * feat, feat);
                System.arraycopy(ctxA[0][t], 0, ctxFlat, t * feat, feat);
            }
            EncOut eo = new EncOut();
            eo.tp = tp;
            eo.dense = denseA[0].clone();
            eo.po = OnnxTensor.createTensor(env, FloatBuffer.wrap(poFlat), new long[]{1, tp, feat});
            eo.ctx = OnnxTensor.createTensor(env, FloatBuffer.wrap(ctxFlat), new long[]{1, tp, feat});
            return eo;
        } finally {
            closeQuietly(in);
            closeQuietly(res);
        }
    }

    private static Step decodeStep(EncOut eo, float[] state, float[] past, int tok) throws Exception {
        OnnxTensor tTok = null, tState = null, tPast = null;
        OrtSession.Result res = null;
        try {
            tTok = OnnxTensor.createTensor(env, FloatBuffer.wrap(new float[]{tok}), new long[]{1, 1});
            tState = OnnxTensor.createTensor(env, FloatBuffer.wrap(state), new long[]{1, state.length});
            tPast = OnnxTensor.createTensor(env, FloatBuffer.wrap(past), new long[]{1, eo.tp});
            Map<String, OnnxTensor> in = new HashMap<>(5);
            in.put("input_2", tTok);
            in.put("input_3", eo.po);
            in.put("input_4", eo.ctx);
            in.put("input_5", tState);
            in.put("input_6", tPast);
            res = dec.run(in);
            float[][] conf = (float[][]) optValue(res, "confidences").getValue();
            float[][] ns = (float[][]) optValue(res, "next_state").getValue();
            float[][] np = (float[][]) optValue(res, "next_alpha_past").getValue();
            Step s = new Step();
            s.prob = conf[0].clone();
            s.state = ns[0].clone();
            s.past = np[0].clone();
            return s;
        } finally {
            closeQuietly(tTok);
            closeQuietly(tState);
            closeQuietly(tPast);
            closeQuietly(res);
        }
    }

    // ---------- 工具 ----------

    private static String tokenOf(int idx) {
        String[] d;
        synchronized (LOCK) {
            d = dict;
        }
        if (d == null || idx < 0 || idx >= d.length) return "";
        return d[idx] == null ? "" : d[idx];
    }

    private static String fmt2(float v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }

    private static ai.onnxruntime.OnnxValue optValue(OrtSession.Result res, String name) {
        java.util.Optional<ai.onnxruntime.OnnxValue> o = res.get(name);
        if (o == null || !o.isPresent()) throw new IllegalStateException("missing output " + name);
        return o.get();
    }
}

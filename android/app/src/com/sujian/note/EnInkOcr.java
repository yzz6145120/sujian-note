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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * EnInkOcr —— 英文手写「笔画序列」识别（设备本地推理）。
 *
 * 与 {@link HandwritingOcr} 的位图识别（PP-OCRv4）互补：英文行改由「点序列」模型识别，
 * 引擎是 ONNX Runtime，模型随 APK 放在 assets/ocr 下（en_US_1_encoder.ort / en_US_1_decoder.ort /
 * en_US_dictionary.txt，159 个字符类，含大小写字母、数字、常用符号，不含空格）。
 *
 * 模型结构（encoder → 自回归注意力 decoder）：
 * - 输入 [1, T, 3]：按笔迹先后顺序的点增量 [dx/scale, dy/scale, penUp]，差分不跨笔画重置
 *   （只有整条 trace 首点增量为 0，之后每笔首点是上一笔末点→本笔首点的跳变），每笔末点 penUp = 1；
 *   T 为该词（或该段）的点数。
 * - encoder 输出 [1, T/4, 256] 两个上下文特征 + [1, 128] 初始隐状态；
 * - decoder 每步输入上一 token、encoder 两路特征、隐状态、attention past，输出 159 类概率（softmax，和为 1）
 *   与下一步隐状态 / past；token 0 为结束符。
 *
 * 由于词典没有空格类，英文行先按笔画水平间隙切词，逐词识别后以空格拼接；识别时：
 * - 多尺度（按词外接框尺寸的 1.0 / 0.5 / 0.3 倍归一化）贪心解码，取平均对数概率最高者；
 * - 贪心结果不是词表里的词时，再用 SpellFix 词表做前缀约束的 beam search（只允许拼出内置词表里的词）。
 *
 * 全程本机完成，不联网、不写盘。必须在工作线程调用；单行识别不抛异常，失败返回空结果。
 */
final class EnInkOcr {
    static final String ENC_ASSET = "ocr/en_US_1_encoder.ort";
    static final String DEC_ASSET = "ocr/en_US_1_decoder.ort";
    static final String DICT_ASSET = "ocr/en_US_dictionary.txt";

    /** 置信度正常阈值：低于它照常采用但标「低置信」。 */
    static final float OK_CONF = 0.75f;
    /** 采用阈值：低于它的英文行结果不替换（保留 PP-OCR 结果或手写原样）。 */
    static final float MIN_CONF = 0.40f;

    /** 单次识别的最大词长（token 数）与 beam 宽度 / 每步展开类别数。 */
    private static final int MAX_LEN = 24;
    private static final int BEAM_W = 6;
    private static final int BEAM_TOPK = 6;
    private static final float MAX_WORD_GAP_RATIO = 0.55f;

    private static final Object LOCK = new Object();
    private static OrtEnvironment env;
    private static OrtSession enc;
    private static OrtSession dec;
    private static String[] dict;
    private static boolean warming;
    /** 最近一次引擎加载 / 识别失败的简短原因（给 HUD 诊断用，空串 = 无错）。 */
    private static volatile String lastError = "";

    private EnInkOcr() {
    }

    /** 一个词的识别结果。 */
    static final class WordResult {
        String text = "";
        float conf;
        String raw = "";
        String note;
    }

    /** 一行（可含多个词）的识别结果。 */
    static final class LineResult {
        String text = "";
        float conf;
        boolean low;
        String note = "";
        int words;
    }

    // ---------- 引擎加载 ----------

    /** 后台预热：与 HandwritingOcr 一起加载，第一次英文行不用等模型加载。 */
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
        }, "sujian-enink-warmup");
        t.setDaemon(true);
        t.start();
    }

    static boolean isReady() {
        synchronized (LOCK) {
            return enc != null && dec != null && dict != null;
        }
    }

    private static void ensureEngine(Context ctx) throws Exception {
        synchronized (LOCK) {
            if (enc != null && dec != null && dict != null) return;
            byte[] encBytes = readAsset(ctx, ENC_ASSET);
            byte[] decBytes = readAsset(ctx, DEC_ASSET);
            String[] d = readDict(ctx, DICT_ASSET);
            if (encBytes == null || encBytes.length < 1024) throw new Exception("英文笔画模型缺失或损坏");
            if (decBytes == null || decBytes.length < 1024) throw new Exception("英文解码模型缺失或损坏");
            if (d == null || d.length < 100) throw new Exception("英文识别词典缺失或损坏");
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
            env = e;
            enc = s1;
            dec = s2;
            dict = d;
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

    /** 词典每行「字符\t类别号」；返回按类别号排好的数组（下标 0 = 结束符 &lt;eol&gt;）。 */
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
     * 识别一行的英文笔画。
     *
     * @param strokes 帧内全部普通笔迹的点列（位图像素坐标，x, y, p 三元组；按落笔先后排列）
     * @param box     该行在墨迹位图中的框 {x0, y0, x1, y1}
     * @return 识别结果；没有英文笔画或失败时 text 为空串
     */
    static LineResult recognizeLine(Context ctx, float[][] strokes, int[] box) {
        LineResult out = new LineResult();
        if (ctx == null || strokes == null || strokes.length == 0 || box == null) return out;
        try {
            ensureEngine(ctx);
            lastError = "";
            // 1) 取落在本行框内的笔画（按笔画包围盒中心判定，外扩 0.30 行高）
            int bw = box[2] - box[0] + 1, bh = box[3] - box[1] + 1;
            if (bw < 4 || bh < 4) return out;
            float margin = Math.max(4f, bh * 0.30f);
            float lx0 = box[0] - margin, lx1 = box[2] + margin;
            float ly0 = box[1] - margin, ly1 = box[3] + margin;
            List<float[]> picked = new ArrayList<>();
            List<float[]> pbox = new ArrayList<>();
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
                pbox.add(new float[]{x0, y0, x1, y1});
                if (y0 < minY) minY = y0;
                if (y1 > maxY) maxY = y1;
            }
            if (picked.isEmpty()) return out;
            float lineH = Math.max(1f, maxY - minY);

            // 2) 按水平间隙切词：按左边界排序，相邻词间隙 >= 0.55 行高 视为词间断
            final int n = picked.size();
            Integer[] order = new Integer[n];
            for (int i = 0; i < n; i++) order[i] = i;
            final List<float[]> fb = pbox;
            java.util.Arrays.sort(order,
                    new Comparator<Integer>() {
                        @Override
                        public int compare(Integer a, Integer b) {
                            int c = Float.compare(fb.get(a)[0], fb.get(b)[0]);
                            return c != 0 ? c : Float.compare(fb.get(a)[1], fb.get(b)[1]);
                        }
                    });
            float gapMin = Math.max(6f, lineH * MAX_WORD_GAP_RATIO);
            List<List<Integer>> clusters = new ArrayList<>();
            List<Integer> cur = null;
            float curRight = -Float.MAX_VALUE;
            for (int k = 0; k < n; k++) {
                int idx = order[k];
                float[] b = pbox.get(idx);
                if (cur == null || b[0] - curRight >= gapMin) {
                    cur = new ArrayList<>();
                    clusters.add(cur);
                    curRight = b[2];
                } else if (b[2] > curRight) {
                    curRight = b[2];
                }
                cur.add(idx);
            }
            if (clusters.size() > 24) clusters = clusters.subList(0, 24);

            // 3) 逐词识别（词内保持落笔先后顺序），再以空格拼接
            StringBuilder sb = new StringBuilder();
            double confSum = 0;
            int confN = 0;
            StringBuilder note = new StringBuilder();
            int okWords = 0;
            for (int c = 0; c < clusters.size(); c++) {
                List<Integer> cl = clusters.get(c);
                // 词内笔画恢复落笔先后顺序（上面按 x 排序只为聚类）
                Collections.sort(cl);
                float[][] ws = new float[cl.size()][];
                for (int j = 0; j < cl.size(); j++) ws[j] = picked.get(cl.get(j));
                WordResult w = recognizeWord(ws);
                if (w == null || w.text.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(w.text);
                int len = Math.max(1, w.text.length());
                confSum += w.conf * len;
                confN += len;
                okWords++;
                if (note.length() > 0) note.append(' ');
                note.append(w.text).append(' ').append(fmt2(w.conf));
                if (w.note != null && !w.note.isEmpty()) note.append("(").append(w.note).append(')');
            }
            if (sb.length() == 0) return out;
            out.text = sb.toString();
            out.conf = confN > 0 ? (float) (confSum / confN) : 0f;
            out.low = out.conf < OK_CONF;
            out.words = okWords;
            out.note = note.toString();
            return out;
        } catch (Throwable t) {
            out.text = "";
            lastError = shortErr(t);
            return out;
        }
    }

    static String lastError() {
        return lastError == null ? "" : lastError;
    }

    private static String shortErr(Throwable t) {
        String m = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    // ---------- 词识别 ----------

    private static final class Greedy {
        String text = "";
        float score = -Float.MAX_VALUE; // 平均对数概率
        float conf;
        boolean done;
    }

    /** 识别一个词的笔画（保持落笔先后顺序）。 */
    private static WordResult recognizeWord(float[][] word) {
        WordResult out = new WordResult();
        if (word == null || word.length == 0) return out;
        float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y0 = Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        int total = 0;
        for (int i = 0; i < word.length; i++) {
            float[] s = word[i];
            int pn = s.length / 3;
            total += pn;
            for (int k = 0; k < pn; k++) {
                float x = s[k * 3], y = s[k * 3 + 1];
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
            }
        }
        if (total < 2) return out;
        float base = Math.max(x1 - x0, y1 - y0) + 1f;
        if (!(base > 0f) || Float.isInfinite(base)) base = 1f;

        // 1) 多尺度贪心：模型对归一化尺度有一定容忍度，取平均对数概率最高的那一档
        float[] mults = {1f, 0.5f, 0.3f};
        Greedy best = null;
        float[] bestMult = null;
        for (int m = 0; m < mults.length; m++) {
            float scale = base * mults[m];
            Greedy g = greedyWord(word, scale);
            if (best == null || g.score > best.score) {
                best = g;
                bestMult = new float[]{mults[m], scale};
            }
        }
        if (best == null || best.text.isEmpty()) return out;
        String text = best.text;
        float conf = best.conf;
        String note = null;

        // 2) 贪心结果不是词表词（或语言模型平均分明显偏低）：LM + 词表前缀约束 beam search 再试一次
        boolean lettersOnly = isLettersOnly(text);
        boolean lmReady = LmRank.isEnReady();
        boolean lexReady = lmReady || SpellFix.dictReady();
        boolean badWord = lexReady && !isKnownEn(text.toLowerCase(Locale.ROOT));
        if (!badWord && lmReady && lettersOnly && avgLmRank(text) < -3.2f) badWord = true;
        if (lettersOnly && lexReady && badWord) {
            BeamResult hr = beamWord(word, base * bestMult[0]);
            if (hr != null && !hr.text.isEmpty()) {
                float margin = 0.35f; // 允许 LM+词表约束后的联合平均分比贪心低一点
                if (hr.score >= best.score - margin) {
                    String bt = applyCase(text, hr.text);
                    if (!bt.equalsIgnoreCase(text)) note = "词典 " + clip(text) + "→" + clip(bt) + " " + fmt2(hr.conf);
                    text = bt;
                    conf = hr.conf;
                }
            }
        }
        out.text = text;
        out.raw = best.text;
        out.conf = conf;
        out.note = note;
        return out;
    }

    /** 贪心解码一档尺度。 */
    private static Greedy greedyWord(float[][] word, float scale) {
        Greedy g = new Greedy();
        OnnxTensor po = null, ctxT = null;
        try {
            EncOut eo = encode(word, scale);
            po = eo.po;
            ctxT = eo.ctx;
            float[] state = eo.dense.clone();
            float[] past = new float[eo.tp];
            int tok = 0;
            StringBuilder sb = new StringBuilder();
            double sumLog = 0;
            int cnt = 0;
            for (int step = 0; step < MAX_LEN; step++) {
                Step s = decodeStep(eo, state, past, tok);
                float[] p = s.prob;
                int k = 0;
                float bestP = p[0];
                for (int i = 1; i < p.length; i++) {
                    if (p[i] > bestP) {
                        bestP = p[i];
                        k = i;
                    }
                }
                if (k == 0) break;
                String cs = tokenOf(k);
                if (cs.isEmpty()) break;
                if ("\u2423".equals(cs)) cs = " ";
                sumLog += Math.log(Math.max(bestP, 1e-6f));
                cnt++;
                sb.append(cs);
                tok = k;
                state = s.state;
                past = s.past;
            }
            g.text = sb.toString();
            if (cnt > 0) {
                g.score = (float) (sumLog / cnt);
                g.conf = (float) Math.exp(g.score);
            } else {
                g.score = -Float.MAX_VALUE;
                g.conf = 0f;
            }
            g.done = cnt > 0 && g.conf >= 0.70f;
        } catch (Throwable t) {
            g.text = "";
            g.score = -Float.MAX_VALUE;
        } finally {
            closeQuietly(po);
            closeQuietly(ctxT);
        }
        return g;
    }

    // ---------- 词典约束 beam search ----------

    private static final class BeamResult {
        String text = "";
        float score; // 平均对数概率（不含结束符）
        float conf;
    }

    private static final class BNode {
        final StringBuilder sb;
        final float score;   // 全步（含结束符、含 LM 权重的联合分）累加：用于排序
        final double emitLog; // 非结束符 token 的 log 概率累加：用于算置信度
        final float combSum;  // 非结束符 token 的联合分累加（(1-w)logP + w·rank）
        final int emit;
        final int tok;
        final float[] state;
        final float[] past;

        BNode(StringBuilder sb, float score, double emitLog, float combSum, int emit, int tok, float[] state, float[] past) {
            this.sb = sb;
            this.score = score;
            this.emitLog = emitLog;
            this.combSum = combSum;
            this.emit = emit;
            this.tok = tok;
            this.state = state;
            this.past = past;
        }
    }

    private static BeamResult beamWord(float[][] word, float scale) {
        OnnxTensor po = null, ctxT = null;
        try {
            EncOut eo = encode(word, scale);
            po = eo.po;
            ctxT = eo.ctx;
            float w = LmRank.W_EN;
            boolean useLm = LmRank.isEnReady();
            boolean useLex = useLm || SpellFix.dictReady();
            List<BNode> beams = new ArrayList<>();
            beams.add(new BNode(new StringBuilder(), 0f, 0d, 0f, 0, 0, eo.dense.clone(), new float[eo.tp]));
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
                    // 每步取概率最高的 BEAM_TOPK 个类别（含结束符 0）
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
                            finished.add(new BNode(b.sb, b.score + (1f - w) * lpc, b.emitLog, b.combSum, b.emit, c, s.state, s.past));
                            continue;
                        }
                        String cs = tokenOf(c);
                        if (cs.length() != 1) continue;
                        char ch = cs.charAt(0);
                        if (ch == ' ' || ch == '\u2423') continue;
                        String cur = b.sb.toString();
                        boolean alpha = isLettersOnly(cur);
                        if (alpha) {
                            char lc = Character.toLowerCase(ch);
                            if (lc >= 'a' && lc <= 'z') {
                                String nw = cur + lc;
                                if (nw.length() > 20) continue;
                                if (useLex && !isPrefixEn(nw)) continue;
                                next.add(lmNode(b, ch, cur, lpc, c, s, w, useLm));
                            }
                            // 非字母字符（数字、符号）：不再受词表约束，直接展开
                            else {
                                next.add(lmNode(b, ch, cur, lpc, c, s, w, useLm));
                            }
                        } else {
                            if (cur.length() >= 20) continue;
                            next.add(lmNode(b, ch, cur, lpc, c, s, w, useLm));
                        }
                    }
                }
                Collections.sort(next, new Comparator<BNode>() {
                    @Override
                    public int compare(BNode a, BNode b) {
                        return Float.compare(b.score, a.score);
                    }
                });
                if (next.size() > BEAM_W) next = new ArrayList<>(next.subList(0, BEAM_W));
                beams = next;
            }
            // 3) 选优：优先「整词是词表里的词」的完成项，其次按总分
            BeamResult best = null, any = null;
            for (int i = 0; i < finished.size(); i++) {
                BNode f = finished.get(i);
                if (f.emit <= 0) continue;
                String t = f.sb.toString();
                float avg = f.emit > 0 ? (float) (f.emitLog / f.emit) : 0f;
                float combAvg = f.emit > 0 ? f.combSum / f.emit : 0f;
                if (any == null || f.score > any.score) {
                    any = new BeamResult();
                    any.text = t;
                    any.score = combAvg;
                    any.conf = (float) Math.exp(avg);
                }
                if (isLettersOnly(t) && isKnownEn(t.toLowerCase(Locale.ROOT))) {
                    if (best == null || f.score > best.score) {
                        best = new BeamResult();
                        best.text = t;
                        best.score = combAvg;
                        best.conf = (float) Math.exp(avg);
                    }
                }
            }
            return best != null ? best : any;
        } catch (Throwable t) {
            return null;
        } finally {
            closeQuietly(po);
            closeQuietly(ctxT);
        }
    }

    /** 扩展一个 token：联合分 = (1-w)·logP_token + w·rank(前缀+新字符)。 */
    private static BNode lmNode(BNode b, char ch, String cur, float lpc, int c, Step s, float w, boolean useLm) {
        float comb;
        if (useLm) {
            float lm = LmRank.rankEn(cur + ch);
            comb = (1f - w) * lpc + w * lm;
        } else {
            comb = lpc;
        }
        return new BNode(new StringBuilder(b.sb).append(ch), b.score + comb, b.emitLog + lpc, b.combSum + comb,
                b.emit + 1, c, s.state, s.past);
    }

    private static boolean isKnownEn(String lower) {
        if (LmRank.isEnReady()) return LmRank.enKnown(lower);
        return SpellFix.dictReady() && SpellFix.isKnownWord(lower);
    }

    private static boolean isPrefixEn(String lower) {
        if (LmRank.isEnReady()) return LmRank.enIsPrefix(lower);
        return !SpellFix.dictReady() || SpellFix.isPrefix(lower);
    }

    /** 贪心结果的平均 LM 分（每字符 rank 平均）；语言包未就绪返回 0。 */
    private static float avgLmRank(String text) {
        if (!LmRank.isEnReady() || text == null || text.isEmpty()) return 0f;
        float sum = 0f;
        for (int i = 0; i < text.length(); i++) sum += LmRank.rankEn(text.substring(0, i + 1));
        return sum / text.length();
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

    /**
     * 构造 [dx/scale, dy/scale, penUp] 特征并跑 encoder。
     *
     * 差分不跨笔画重置（与官方 libsjk.so FUN_0040dd18 一致）：只有整条 trace 的第一个点 dx=dy=0，
     * 之后每笔首点写的是「上一笔末点 → 本笔首点」的跳变；penUp 仍在每笔末点置 1。
     */
    private static EncOut encode(float[][] word, float scale) throws Exception {
        int T = 0;
        for (int i = 0; i < word.length; i++) T += word[i].length / 3;
        float[] feats = new float[T * 3];
        int p = 0;
        float px = 0f, py = 0f;
        for (int i = 0; i < word.length; i++) {
            float[] s = word[i];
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

    /** 跑一步 decoder：输入上一 token、隐状态、past，得到概率与新的隐状态 / past。 */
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

    private static boolean isLettersOnly(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) return false;
        }
        return true;
    }

    private static String applyCase(String raw, String fixed) {
        if (fixed == null || fixed.isEmpty()) return fixed;
        boolean up = false, lo = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= 'A' && c <= 'Z') up = true;
            else if (c >= 'a' && c <= 'z') lo = true;
        }
        if (up && !lo) return fixed.toUpperCase(Locale.ROOT);
        if (raw.length() > 0 && raw.charAt(0) >= 'A' && raw.charAt(0) <= 'Z') {
            return Character.toUpperCase(fixed.charAt(0)) + fixed.substring(1);
        }
        return fixed;
    }

    private static String fmt2(float v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private static String clip(String s) {
        if (s == null) return "";
        return s.length() > 20 ? s.substring(0, 20) + "…" : s;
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

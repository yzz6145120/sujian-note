package com.sujian.note;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;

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

/**
 * HandwritingOcr —— 手写识别（设备本地推理）。
 *
 * 引擎：ONNX Runtime（Android）跑 PP-OCRv4 中文单行识别模型，模型与词典随 APK 放在 assets/ocr 下。
 * 全程在本机完成，不联网、不写盘、不需要任何账号：整页墨迹位图 → 行切分 → 逐行缩到 48px 高 → 推理 → CTC 解码。
 * 必须在工作线程调用（整页多行时可能耗时数百毫秒到数秒）。
 *
 * 两档参数（{@link Params}）：
 * - 标准档（NORMAL）：工整手写 / 中文，紧贴裁剪、谷底接近全空才切高行；
 * - 连笔档（CURSIVE，用户可在菜单开启）：放宽行合并间隔、不按谷底切高行、第一遍就带白边、
 *   补白更宽、阈值更松、整行认不出时按词间空白切词逐词识别。
 * 两档都会做：紧贴裁剪失败后补白边重试；整行认不出时按词切分逐词回退；
 * 低置信英文行走词典约束解码（beam search，只允许拼出内置词表里的词，前缀剪枝）。
 *
 * 附带的原始笔迹还会走「笔画序列」模型（整行不切字，直接编码笔迹点序列）：
 * - 中文行：{@link ZhInkOcr}（encoder/decoder 自回归 + zh ngram LM 融合 beam + 纠错表），
 *   位图结果低置信 / 质量差时再认并与位图择优；
 * - 英文行：{@link EnInkOcr}（en_US 模型 + 英文 LM/词表融合 beam），行为不变。
 */
public final class HandwritingOcr {
    private static final String MODEL_ASSET = "ocr/ch_PP-OCRv4_rec.onnx";
    private static final String DICT_ASSET = "ocr/ppocr_keys_v1.txt";
    private static final String INPUT_NAME = "x";

    /** 识别模型输入高度（PP-OCRv4 rec 固定 48）。 */
    private static final int REC_H = 48;
    /** 模型输入宽度上限（与高度成比例缩放后的上限）。 */
    private static final int MAX_TENSOR_W = 2048;
    /** 亮度低于此值视为墨迹。 */
    private static final int INK_THRESHOLD = 150;
    /** 采用阈值：低于此值视为没认出（保留手写原样）。 */
    private static final float MIN_LINE_CONF = 0.55f;
    /** 正常置信度阈值：介于 MIN_LINE_CONF 与 OK_LINE_CONF 之间照常替换，但 HUD 标注「低置信」。 */
    private static final float OK_LINE_CONF = 0.75f;

    /** 词典约束解码 beam 宽度与每步候选类别数。 */
    private static final int BEAM_W = 28;
    private static final int BEAM_TOPK = 6;
    private static final int BEAM_MAX_WORD = 18;

    private static final Object INIT_LOCK = new Object();
    private static OrtEnvironment env;
    private static OrtSession session;
    private static String[] dict;
    private static boolean warming;

    private HandwritingOcr() {
    }

    /** 识别参数档：标准档 / 连笔（草书）档。 */
    public static final class Params {
        /** 行合并间隔（× 行高）：相邻墨迹带空隙小于它则并成同一行。 */
        public final float mergeGapRatio;
        /** 是否允许把过高的段按谷底切开（两行粘在一起时用）。 */
        public final boolean cutTall;
        /** 切高行时谷底墨迹 / 平均墨迹 的上限：只有谷底接近全空才切，避免把连笔行切碎。 */
        public final float tallGate;
        /** 第一遍裁剪时四周加的白边（× 字高）；0 = 紧贴裁剪。 */
        public final float firstPadRatio;
        /** 认不出时补白边的宽度（× 字高）。 */
        public final float padRatio;
        /** 采用阈值（行置信度下限）。 */
        public final float minConf;
        /** 整行认不出时是否按词间空白切词逐词识别。 */
        public final boolean wordFallback;
        /** 是否启用词典约束解码（beam search）。 */
        public final boolean dictBeam;
        /** 是否连笔档（给 HUD / 日志用）。 */
        public final boolean cursive;

        Params(float mergeGapRatio, boolean cutTall, float tallGate, float firstPadRatio,
               float padRatio, float minConf, boolean wordFallback, boolean dictBeam, boolean cursive) {
            this.mergeGapRatio = mergeGapRatio;
            this.cutTall = cutTall;
            this.tallGate = tallGate;
            this.firstPadRatio = firstPadRatio;
            this.padRatio = padRatio;
            this.minConf = minConf;
            this.wordFallback = wordFallback;
            this.dictBeam = dictBeam;
            this.cursive = cursive;
        }

        /** 标准档：工整手写 / 中文。 */
        public static final Params NORMAL = new Params(
                0.45f, true, 0.10f, 0f, 0.22f, MIN_LINE_CONF, true, true, false);
        /** 连笔档：行合并更宽、不切高、首遍带白边、阈值更松。 */
        public static final Params CURSIVE = new Params(
                0.60f, false, 0.10f, 0.10f, 0.30f, 0.50f, true, true, true);
    }

    /** 识别出的一行：文字 + 在墨迹位图中的紧贴墨迹包围盒（px）。 */
    public static final class Line {
        public final String text;
        public final int x0, y0, x1, y1;
        /** 该行识别置信度（0–1）。 */
        public final float conf;
        /** 置信度低于正常阈值（照常替换，但属于低置信结果）。 */
        public final boolean low;

        Line(String text, int x0, int y0, int x1, int y1, float conf, boolean low) {
            this.text = text;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
            this.conf = conf;
            this.low = low;
        }
    }

    /** 识别结果：成功带 text（可能为空串）；失败带中文 error 文案。 */
    public static final class Result {
        public final boolean ok;
        public final String text;
        public final String error;
        /** 识别出的行数。 */
        public final int lines;
        /** 逐行结果（含墨迹包围盒），按从上到下顺序。 */
        public final List<Line> lineList;
        /** 整次识别耗时（毫秒，含模型加载）。 */
        public final long ms;
        /** 拼写纠正记录（形如 "he1lo → hello"），按出现顺序；没有纠正时为空列表。 */
        public final List<String> fixes;
        /** 逐段识别过程（形如 "#1 0.82 hello · 词典 helo→hello 0.71"），供压感监视 HUD 展示。 */
        public final List<String> trace;

        private Result(boolean ok, String text, String error, List<Line> lineList, long ms,
                       List<String> fixes, List<String> trace) {
            this.ok = ok;
            this.text = text;
            this.error = error;
            this.lineList = lineList == null ? Collections.<Line>emptyList() : lineList;
            this.lines = this.lineList.size();
            this.ms = ms;
            this.fixes = fixes == null ? Collections.<String>emptyList() : fixes;
            this.trace = trace == null ? Collections.<String>emptyList() : trace;
        }

        static Result ok(String text, List<Line> lineList, long ms, List<String> fixes, List<String> trace) {
            return new Result(true, text == null ? "" : text, null, lineList, ms, fixes, trace);
        }

        static Result fail(String error, long ms) {
            return new Result(false, null, error == null || error.isEmpty() ? "未知错误" : error, null, ms, null, null);
        }
    }

    // ---------- 入口 ----------

    /** 标准档识别（等同 {@code recognize(ctx, ink, false)}）。 */
    public static Result recognize(Context ctx, Bitmap ink) {
        return recognize(ctx, ink, false);
    }

    /**
     * 识别一张「白底黑字」的墨迹位图（由 NoteView.renderOcrInk() 生成）。
     * cursive = true 用连笔（草书）宽容档参数。必须在工作线程调用；从不抛异常，所有失败都包成 Result.fail。
     */
    public static Result recognize(Context ctx, Bitmap ink, boolean cursive) {
        return recognize(ctx, ink, cursive, null, 0f, 0f, 1f);
    }

    /**
     * 同上，并附带生成这张位图的原始笔迹：英文行会用「笔画序列」模型（{@link EnInkOcr}）再认一遍并与位图结果择优。
     *
     * @param strokes    生成位图的普通笔迹（世界坐标，可为 null = 只用位图识别）
     * @param frameX0    位图左上角对应的世界 x（OcrFrame.x0）
     * @param frameY0    位图左上角对应的世界 y（OcrFrame.y0）
     * @param frameScale 世界 → 位图像素的缩放（OcrFrame.scale）
     */
    public static Result recognize(Context ctx, Bitmap ink, boolean cursive, List<Ink.Stroke> strokes,
                                   float frameX0, float frameY0, float frameScale) {
        if (ctx == null || ink == null || ink.isRecycled()) return Result.fail("画布为空，无法识别", 0);
        long t0 = System.currentTimeMillis();
        try {
            ensureEngine(ctx);
            return runOcr(ctx, ink, t0, cursive ? Params.CURSIVE : Params.NORMAL,
                    toPxStrokes(strokes, frameX0, frameY0, frameScale));
        } catch (OutOfMemoryError e) {
            return Result.fail("内存不足：手稿内容太多，换小一点的页面再试", System.currentTimeMillis() - t0);
        } catch (Throwable t) {
            return Result.fail("本地识别出错：" + brief(t), System.currentTimeMillis() - t0);
        }
    }

    /** 后台预热：提前把模型和 ONNX 会话加载好，第一次侧键识别不用再等模型加载。 */
    public static void warmUp(final Context ctx) {
        if (ctx == null) return;
        if (isReady()) return;
        final Context app = ctx.getApplicationContext();
        synchronized (INIT_LOCK) {
            if (session != null || warming) return;
            warming = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ensureEngine(app);
                } catch (Throwable ignored) {
                } finally {
                    synchronized (INIT_LOCK) {
                        warming = false;
                    }
                }
            }
        }, "sujian-ocr-warmup");
        t.setDaemon(true);
        t.start();
    }

    /** 引擎是否已经加载好（模型在内存中）。 */
    public static boolean isReady() {
        synchronized (INIT_LOCK) {
            return session != null;
        }
    }

    // ---------- 引擎加载 ----------

    private static void ensureEngine(Context ctx) throws Exception {
        synchronized (INIT_LOCK) {
            if (session != null) return;
            byte[] model = readAsset(ctx, MODEL_ASSET);
            String[] d = readDict(ctx, DICT_ASSET);
            if (model == null || model.length < 1024) throw new Exception("模型文件缺失或损坏");
            if (d == null || d.length < 1000) throw new Exception("识别词典缺失或损坏");
            OrtEnvironment e = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            try {
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            } catch (Throwable ignored) {
            }
            int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
            try {
                opts.setIntraOpNumThreads(threads);
            } catch (Throwable ignored) {
            }
            OrtSession s = e.createSession(model, opts);
            env = e;
            dict = d;
            session = s;
            // 英文拼写检查词表（约 1 万常用词 + 学科补充词，80KB）：与模型一起加载好；
            // 词典约束解码的前缀集合也在 SpellFix.load 里一并建好
            try {
                SpellFix.ensure(ctx);
            } catch (Throwable ignored) {
            }
            // 英文笔画模型（en_US encoder/decoder）后台加载：英文行识别用，不阻塞首次位图识别
            try {
                EnInkOcr.warmUp(ctx);
            } catch (Throwable ignored) {
            }
            // 语言模型（zh ngram/lexicon/correction 与 en）后台加载：中文纠错、中英 beam 重排用
            try {
                LmRank.warmUp(ctx);
            } catch (Throwable ignored) {
            }
            // 中文笔画模型（zh_1 encoder/decoder/aligner）后台加载：中文行再认与位图结果择优
            try {
                ZhInkOcr.warmUp(ctx);
            } catch (Throwable ignored) {
            }
        }
    }

    private static byte[] readAsset(Context ctx, String name) throws Exception {
        InputStream is = ctx.getApplicationContext().getAssets().open(name);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(12 * 1024 * 1024);
            byte[] buf = new byte[64 * 1024];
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
            List<String> list = new ArrayList<>(7000);
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                list.add(line);
            }
            return list.toArray(new String[0]);
        } finally {
            try {
                br.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------- 识别主流程 ----------

    /** 把世界坐标笔迹换算到位图像素坐标（x, y, p 三元组，保持落笔先后顺序）。 */
    private static float[][] toPxStrokes(List<Ink.Stroke> strokes, float x0, float y0, float scale) {
        if (strokes == null || strokes.isEmpty() || !(scale > 0f)) return null;
        List<float[]> out = new ArrayList<>();
        for (Ink.Stroke st : strokes) {
            if (st == null || st.type != Ink.TYPE_PEN || st.n <= 0 || st.pts == null) continue;
            int n = Math.min(st.n, st.pts.length / 3);
            if (n <= 0) continue;
            float[] a = new float[n * 3];
            for (int i = 0; i < n; i++) {
                a[i * 3] = (st.pts[i * 3] - x0) * scale;
                a[i * 3 + 1] = (st.pts[i * 3 + 1] - y0) * scale;
                a[i * 3 + 2] = st.pts[i * 3 + 2];
            }
            out.add(a);
        }
        return out.isEmpty() ? null : out.toArray(new float[0][]);
    }

    /** 英文行：笔画序列模型重认后与位图结果择优（中文行、纯数字/符号行不动）。 */
    private static Rec mergeEn(Context ctx, Rec pp, int[] box, float[][] strokesPx) {
        EnInkOcr.LineResult er = EnInkOcr.recognizeLine(ctx, strokesPx, box);
        if (er == null || er.text.isEmpty() || er.conf < EnInkOcr.MIN_CONF) {
            String why = (er == null || er.text.isEmpty())
                    ? ("失败 " + EnInkOcr.lastError()) : ("低 " + fmt2(er.conf) + " " + clip(er.text));
            pp.note = (pp.note == null || pp.note.isEmpty()) ? ("EN " + why) : (pp.note + " · EN " + why);
            return pp;
        }
        if (pp.has()) {
            // 位图结果已经含中文：不替换
            if (hasCjk(pp.text)) return pp;
            boolean latin = true;
            boolean letter = false;
            for (int i = 0; i < pp.text.length(); i++) {
                char c = pp.text.charAt(i);
                if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) letter = true;
                else if (c >= 0x2E80 || c == ' ' || (c >= '0' && c <= '9')) {
                    if (c >= 0x2E80) latin = false;
                } else latin = false;
            }
            if (!latin || !letter) return pp;
        }
        if (!pp.has()) {
            // 位图没认出来：笔画模型结果要么够可信，要么是词表里的词才采用
            if (er.conf < 0.55f && SpellFix.dictReady() && SpellFix.hasUnknownToken(er.text)) return pp;
            Rec r = new Rec();
            r.text = er.text;
            r.raw = er.text;
            r.conf = er.conf;
            r.low = er.conf < 0.75f;
            r.note = "EN " + fmt2(er.conf) + (pp.raw.isEmpty() ? "" : " ← 位图 " + clip(pp.raw) + "@" + fmt2(pp.conf));
            return r;
        }
        // 英文行两者都有结果：英文质量优先，其次比置信度
        boolean ppGood = isGoodEnglish(pp.text);
        boolean erGood = isGoodEnglish(er.text);
        boolean take;
        if (erGood != ppGood) {
            // 一方是词表里的英文、另一方不是：认得像英文的那一方占优（允许 0.10 置信度差距）
            take = erGood && er.conf >= pp.conf - 0.10f;
        } else if (ppGood) {
            // 双方都是能拼通的英文：笔画模型置信度明显更高才替换（避免把位图认对的词改成近似词）
            take = er.conf >= pp.conf + 0.02f;
        } else {
            take = er.conf >= pp.conf;
        }
        if (take) {
            Rec r = new Rec();
            r.text = er.text;
            r.raw = er.text;
            r.conf = er.conf;
            r.low = er.conf < 0.75f;
            r.note = "EN " + fmt2(er.conf) + " · 位图 " + clip(pp.text) + " " + fmt2(pp.conf);
            return r;
        }
        pp.note = (pp.note == null || pp.note.isEmpty() ? "" : pp.note + " · ")
                + "EN未采用 " + fmt2(er.conf) + " " + clip(er.text);
        return pp;
    }

    /**
     * 中文行：笔画序列模型（{@link ZhInkOcr}）再认后与位图结果择优。
     * 位图结果已经「高置信 + 词表覆盖好」时跳过以省时间；否则按「中文质量（词典认识度 + 2–4 字词覆盖率）」先比，
     * 质量相近再比置信度。笔画模型置信度低于 {@link ZhInkOcr#MIN_CONF} 时不采用。
     */
    private static Rec mergeZh(Context ctx, Rec pp, int[] box, float[][] strokesPx) {
        ZhInkOcr.LineResult zr = ZhInkOcr.recognizeLine(ctx, strokesPx, box);
        if (zr == null || zr.text.isEmpty() || zr.conf < ZhInkOcr.MIN_CONF) {
            String why = (zr == null || zr.text.isEmpty())
                    ? ("失败 " + ZhInkOcr.lastError()) : ("低 " + fmt2(zr.conf) + " " + clip(zr.text));
            pp.note = (pp.note == null || pp.note.isEmpty()) ? ("ZH " + why) : (pp.note + " · ZH " + why);
            return pp;
        }
        String ztext = zr.text;
        String extra = zr.note == null || zr.note.isEmpty() ? "" : " · " + zr.note;
        if (!pp.has()) {
            // 位图没认出来：笔画模型要么够可信，要么中文质量足够好才采用
            float q = zhQuality(ztext);
            if (zr.conf < 0.55f && q < 0.40f) {
                pp.note = (pp.note == null || pp.note.isEmpty() ? "" : pp.note + " · ")
                        + "ZH未采用 " + fmt2(zr.conf) + " " + clip(ztext) + extra;
                return pp;
            }
            Rec r = new Rec();
            r.text = ztext;
            r.raw = ztext;
            r.conf = zr.conf;
            r.low = zr.conf < OK_LINE_CONF;
            r.note = "ZH " + fmt2(zr.conf) + (pp.raw.isEmpty() ? "" : " ← 位图 " + clip(pp.raw) + "@" + fmt2(pp.conf)) + extra;
            return r;
        }
        // 位图有结果（且不是纯英文行才走到这里）：先比中文质量，再比置信度
        float qp = zhQuality(pp.text);
        float qz = zhQuality(ztext);
        boolean take;
        if (qz > qp + 0.10f) take = zr.conf >= 0.35f;
        else if (qp > qz + 0.10f) take = false;
        else take = zr.conf >= pp.conf + 0.05f;
        if (take) {
            Rec r = new Rec();
            r.text = ztext;
            r.raw = ztext;
            r.conf = zr.conf;
            r.low = zr.conf < OK_LINE_CONF;
            r.note = "ZH " + fmt2(zr.conf) + " · 位图 " + clip(pp.text) + " " + fmt2(pp.conf) + extra;
            return r;
        }
        pp.note = (pp.note == null || pp.note.isEmpty() ? "" : pp.note + " · ")
                + "ZH未采用 " + fmt2(zr.conf) + " " + clip(ztext) + extra;
        return pp;
    }

    /** 中文结果质量（0–1）：汉字被模型词典认识的比例（0.5）+ 2–4 字词覆盖率（0.5）。 */
    private static float zhQuality(String s) {
        if (s == null || s.isEmpty()) return 0f;
        int cjk = 0, known = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x2E80) continue;
            cjk++;
            if (ZhInkOcr.isKnownChar(c)) known++;
        }
        if (cjk == 0) return 0f;
        float knownRatio = known / (float) cjk;
        float cov = LmRank.isZhReady() ? LmRank.zhWordCoverage(s) : 0.5f;
        return 0.5f * knownRatio + 0.5f * cov;
    }

    /** 该行是否值得再跑中文笔画模型：位图结果缺失 / 低置信 / 中文质量差才跑（高置信结果直接保留，省时间）。 */
    private static boolean needZhCheck(Rec r) {
        if (!r.has()) return true;
        if (!hasCjk(r.text)) return false;
        if (r.low || r.conf < 0.78f) return true;
        if (!ZhInkOcr.isKnownChar(r.text.charAt(0)) && r.text.charAt(0) >= 0x2E80) return true;
        return LmRank.isZhReady() && zhQuality(r.text) < 0.25f;
    }

    /** 是否全是内置词表里的英文单词（空格分隔；含数字、符号、未知词或空串都算 false）。 */
    private static boolean isGoodEnglish(String s) {
        if (s == null || s.isEmpty() || !SpellFix.dictReady()) return false;
        int n = s.length();
        boolean any = false;
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == ' ') {
                i++;
                continue;
            }
            int j = i;
            while (j < n) {
                char ch = s.charAt(j);
                if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')) j++;
                else break;
            }
            if (j == i) return false;
            if (!SpellFix.isKnownWord(s.substring(i, j).toLowerCase(java.util.Locale.ROOT))) return false;
            any = true;
            i = j;
        }
        return any;
    }

    private static Result runOcr(Context ctx, Bitmap ink, long t0, Params p, float[][] strokesPx) throws Exception {
        final int W = ink.getWidth();
        final int H = ink.getHeight();
        if (W < 4 || H < 4) return Result.fail("画布太小，无法识别", System.currentTimeMillis() - t0);

        // 1) 二值化：亮度 < INK_THRESHOLD 记为墨迹，同时统计行投影
        byte[] mask = new byte[W * H];
        int[] rowInk = new int[H];
        int[] pix = new int[W * H];
        ink.getPixels(pix, 0, W, 0, 0, W, H);
        for (int y = 0; y < H; y++) {
            int base = y * W;
            int cnt = 0;
            for (int x = 0; x < W; x++) {
                int c = pix[base + x];
                int lum = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 151 + (c & 255) * 28) >> 8;
                if (lum < INK_THRESHOLD) {
                    mask[base + x] = 1;
                    cnt++;
                }
            }
            rowInk[y] = cnt;
        }
        pix = null;

        // 2) 行投影 → 文本行（连笔档参数更宽容）
        List<int[]> lines = splitLines(mask, rowInk, W, H, p);
        if (lines.isEmpty()) return Result.ok("", null, System.currentTimeMillis() - t0, null, null);

        // 3) 逐行裁剪 → 缩放 → 推理 → CTC 解码（含补白重试、词典重排、词级回退）
        final int m = lines.size();
        Rec[] recs = new Rec[m];
        List<String> trace = new ArrayList<>();
        for (int i = 0; i < m; i++) {
            int[] b = lines.get(i);
            recs[i] = recBoxes(ink, b[0], b[1], b[2], b[3], mask, W, H, p);
            trace.add(traceOf(i + 1, recs[i]));
        }
        // 3b) 笔画序列模型再认：中文行走 ZhInkOcr、英文行走 EnInkOcr，各自与位图结果择优
        if (strokesPx != null && strokesPx.length > 0) {
            for (int i = 0; i < m; i++) {
                int[] b = lines.get(i);
                Rec cur = recs[i];
                boolean cjk = hasCjk(cur.text) || hasCjk(cur.raw);
                boolean latin = cur.has() && isLatinLine(cur.text);
                if (cjk) {
                    if (needZhCheck(cur)) cur = mergeZh(ctx, cur, b, strokesPx);
                } else if (latin) {
                    cur = mergeEn(ctx, cur, b, strokesPx);
                } else {
                    // 位图没认出或结果是数字/符号：先试中文笔画模型，仍不像中文再按英文再认
                    if (needZhCheck(cur)) cur = mergeZh(ctx, cur, b, strokesPx);
                    if (!hasCjk(cur.text) && !hasCjk(cur.raw) && (!cur.has() || isLatinLine(cur.text))) {
                        cur = mergeEn(ctx, cur, b, strokesPx);
                    }
                }
                recs[i] = cur;
                // 即使保留位图结果（同一对象被写入 ZH/EN 诊断 note），也要刷新这一行的过程描述
                trace.set(i, traceOf(i + 1, recs[i]));
            }
        }

        // 4) 「二」「三」「王」「言」这类由多条平行横画组成的字，行投影会把每条横切成独立的矮行，
        //    单把一横缩到 48 高拿去识别一定认不出。这里把连续「没认出、且横向明显重叠」的行拼回
        //    一个字（优先拼最长的一段）再识别一遍；拼出来还不认就放弃，保留手写原样。
        StringBuilder out = new StringBuilder();
        List<Line> recognized = new ArrayList<>();
        List<String> fixes = new ArrayList<>();
        boolean[] used = new boolean[m];
        for (int i = 0; i < m; i++) {
            if (used[i]) continue;
            if (!recs[i].text.isEmpty()) {
                used[i] = true;
                int[] tb = tightBox(lines.get(i), mask, W, H);
                addLine(out, recognized, recs[i].text, tb, recs[i].conf, recs[i].low, fixes);
                continue;
            }
            int k = i;
            while (k + 1 < m && !used[k + 1] && recs[k + 1].text.isEmpty()
                    && overlapX(lines.get(k), lines.get(k + 1)) >= 0.45f) {
                k++;
            }
            boolean done = false;
            for (int j = k; j >= i + 1 && !done; j--) {
                int[] tb = tightBox(unionBox(lines, i, j), mask, W, H);
                Rec r = recBoxes(ink, tb[0], tb[1], tb[2], tb[3], mask, W, H, p);
                if (!r.text.isEmpty()) {
                    for (int t = i; t <= j; t++) used[t] = true;
                    addLine(out, recognized, r.text, tb, r.conf, r.low, fixes);
                    trace.add("#" + (i + 1) + "-" + (j + 1) + " 拼回 " + fmt2(r.conf) + " " + r.text);
                    done = true;
                }
            }
            if (!done) used[i] = true;
        }
        return Result.ok(out.toString(), recognized, System.currentTimeMillis() - t0, fixes, trace);
    }

    private static void addLine(StringBuilder out, List<Line> recognized, String text, int[] box,
                                float conf, boolean low, List<String> fixes) {
        // 拼写检查：英文单词里的形近误认（l/1、O/0 等）与常见错拼在这里纠正后再输出；中文原样不动
        text = SpellFix.correctWithLog(text, fixes);
        // 物理符号后处理（1.11.0）：m2→m²、10-3→10⁻³、25oC→25°C、5Q→5 Ω、5us→5 μs、3x4→3×4、+-→±、->→→ …
        text = PhysFix.correct(text, fixes);
        if (out.length() > 0) out.append('\n');
        out.append(text);
        recognized.add(new Line(text, box[0], box[1], box[2], box[3], conf, low));
    }

    /** 一行识别过程的可读描述（给 HUD 用）：编号、置信度、是否低置信、文字（或未通过阈值的原始候选）、过程说明。 */
    private static String traceOf(int idx, Rec r) {
        StringBuilder sb = new StringBuilder();
        sb.append('#').append(idx).append(' ');
        sb.append(fmt2(r.conf));
        if (r.low && r.has()) sb.append("低");
        sb.append(' ');
        if (r.has()) sb.append(r.text);
        else if (!r.raw.isEmpty()) sb.append("× ").append(r.raw);
        else sb.append("未识别");
        if (r.note != null && !r.note.isEmpty()) sb.append(" · ").append(r.note);
        return sb.toString();
    }

    private static String fmt2(float v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private static String clip(String s) {
        if (s == null) return "";
        return s.length() > 24 ? s.substring(0, 24) + "…" : s;
    }

    /** 两行框在水平方向的重叠比例（重叠宽 / 较窄一行的宽）。 */
    private static float overlapX(int[] a, int[] b) {
        int l = Math.max(a[0], b[0]), r = Math.min(a[2], b[2]);
        int ov = r - l + 1;
        if (ov <= 0) return 0f;
        int wa = a[2] - a[0] + 1, wb = b[2] - b[0] + 1;
        return ov / (float) Math.max(1, Math.min(wa, wb));
    }

    private static int[] unionBox(List<int[]> lines, int from, int to) {
        int[] b = lines.get(from);
        int x0 = b[0], y0 = b[1], x1 = b[2], y1 = b[3];
        for (int i = from + 1; i <= to; i++) {
            int[] c = lines.get(i);
            if (c[0] < x0) x0 = c[0];
            if (c[1] < y0) y0 = c[1];
            if (c[2] > x1) x1 = c[2];
            if (c[3] > y1) y1 = c[3];
        }
        return new int[]{x0, y0, x1, y1};
    }

    /** 收窄到该框内的真实墨迹范围（行框本身含留白；框里没墨迹则原样返回）。 */
    private static int[] tightBox(int[] b, byte[] mask, int W, int H) {
        int x0 = Math.max(0, b[0]), y0 = Math.max(0, b[1]);
        int x1 = Math.min(W - 1, b[2]), y1 = Math.min(H - 1, b[3]);
        int tx0 = x1, ty0 = y1, tx1 = x0, ty1 = y0;
        for (int yy = y0; yy <= y1; yy++) {
            int base = yy * W;
            for (int xx = x0; xx <= x1; xx++) {
                if (mask[base + xx] != 0) {
                    if (xx < tx0) tx0 = xx;
                    if (xx > tx1) tx1 = xx;
                    if (yy < ty0) ty0 = yy;
                    if (yy > ty1) ty1 = yy;
                }
            }
        }
        if (tx1 < tx0 || ty1 < ty0) return new int[]{b[0], b[1], b[2], b[3]};
        return new int[]{tx0, ty0, tx1, ty1};
    }

    /**
     * 单次识别的结果。
     * text 非空 = 通过采用阈值的结果；text 为空时 raw/conf 是模型原始最佳候选（给 HUD 显示为什么被拦）。
     */
    private static final class Rec {
        String text = "";
        float conf;
        String raw = "";
        String note;
        boolean low;

        boolean has() {
            return !text.isEmpty();
        }
    }

    /** 识别一个行框：过宽时先切段，逐段 recBox 后拼接；整段认不出时按词间空白切词逐词回退。 */
    private static Rec recBoxes(Bitmap ink, int x0, int y0, int x1, int y1,
                                byte[] mask, int W, int H, Params p) throws Exception {
        List<int[]> chunks = splitWide(x0, y0, x1, y1, mask, W, H);
        StringBuilder sb = new StringBuilder();
        float confSum = 0f;
        int confN = 0;
        boolean anyLow = false;
        boolean anyOk = false;
        float bestFailConf = 0f;
        String bestFailRaw = "";
        StringBuilder notes = new StringBuilder();
        int failN = 0;
        for (int j = 0; j < chunks.size(); j++) {
            int[] c = chunks.get(j);
            Rec r = recBox(ink, c[0], c[1], c[2], c[3], p);
            if (!r.has() && p.wordFallback) {
                Rec w = wordFallback(ink, c[0], c[1], c[2], c[3], mask, W, H, p);
                if (w.has()) {
                    String pre = "整行×" + (r.raw.isEmpty() ? "无" : clip(r.raw) + "@" + fmt2(r.conf)) + " → ";
                    if (r.note != null && !r.note.isEmpty()) pre = r.note + " · " + pre;
                    w.note = pre + w.note;
                    r = w;
                }
            }
            if (r.has()) {
                anyOk = true;
                int len = Math.max(1, r.text.length());
                confSum += r.conf * len;
                confN += len;
                sb.append(r.text);
                if (r.low) anyLow = true;
            } else {
                failN++;
                if (r.conf >= bestFailConf && !r.raw.isEmpty()) {
                    bestFailConf = r.conf;
                    bestFailRaw = r.raw;
                }
            }
            if (r.note != null && !r.note.isEmpty()) {
                if (notes.length() > 0) notes.append(" · ");
                notes.append(r.note);
            }
        }
        // 切段后有段落认不出：把整行压到一张张量里再试一次，认出来且不差就采用（避免只认到半截词）
        if (chunks.size() > 1 && failN > 0) {
            Rec whole = recBox(ink, x0, y0, x1, y1, p);
            if (whole.has() && (sb.length() == 0 || whole.conf >= 0.50f)) {
                whole.note = (notes.length() > 0 ? notes + " · " : "") + "整行兜底 " + fmt2(whole.conf);
                return whole;
            }
        }
        Rec out = new Rec();
        out.note = notes.length() > 0 ? notes.toString() : null;
        if (anyOk) {
            out.text = sb.toString().trim();
            out.raw = out.text;
            out.conf = confN > 0 ? confSum / confN : 0f;
            out.low = anyLow || out.conf < OK_LINE_CONF;
            return out;
        }
        out.raw = bestFailRaw;
        out.conf = bestFailConf;
        return out;
    }

    /** 行投影切行：连续有墨迹的行合成一段，按 mergeGap 合并小空隙（点、短横、连笔断点），偏高的段按参数决定是否切。 */
    private static List<int[]> splitLines(byte[] mask, int[] rowInk, int W, int H, Params p) {
        List<int[]> bands = new ArrayList<>();
        int y = 0;
        while (y < H) {
            while (y < H && rowInk[y] == 0) y++;
            if (y >= H) break;
            int s = y;
            while (y < H && rowInk[y] > 0) y++;
            bands.add(new int[]{s, y - 1});
        }
        List<int[]> out = new ArrayList<>();
        if (bands.isEmpty()) return out;

        // 行高估计：所有分段（高度 >= 4）的中位数，对偶发合并/小点不敏感
        List<Integer> hs = new ArrayList<>();
        for (int i = 0; i < bands.size(); i++) {
            int h = bands.get(i)[1] - bands.get(i)[0] + 1;
            if (h >= 4) hs.add(h);
        }
        Collections.sort(hs);
        int lineH = hs.isEmpty() ? 1 : hs.get(hs.size() / 2);
        if (lineH < 8) {
            int mx = 0;
            for (int i = 0; i < bands.size(); i++) {
                mx = Math.max(mx, bands.get(i)[1] - bands.get(i)[0] + 1);
            }
            lineH = Math.max(1, mx);
        }
        int mergeGap = Math.max(5, Math.round(lineH * p.mergeGapRatio));

        List<int[]> merged = new ArrayList<>();
        int[] cur = null;
        for (int i = 0; i < bands.size(); i++) {
            int[] b = bands.get(i);
            if (cur == null) {
                cur = new int[]{b[0], b[1]};
            } else if (b[0] - cur[1] - 1 <= mergeGap) {
                cur[1] = b[1];
            } else {
                merged.add(cur);
                cur = new int[]{b[0], b[1]};
            }
        }
        if (cur != null) merged.add(cur);

        // 偏高的段（两三行行距很窄粘在一起）按谷底切开：连笔档不切；标准档只在谷底接近全空时切
        List<int[]> rows = new ArrayList<>();
        for (int i = 0; i < merged.size(); i++) {
            int[] b = merged.get(i);
            if (p.cutTall) splitTall(rows, b[0], b[1], rowInk, lineH, p.tallGate);
            else rows.add(new int[]{b[0], b[1]});
        }

        // 每行求左右边界，跳过太矮的噪声段
        List<int[]> result = new ArrayList<>();
        int minLineH = Math.max(6, Math.round(lineH * 0.3f));
        float padRatio = Math.max(0.28f, p.padRatio);
        for (int i = 0; i < rows.size(); i++) {
            int top = rows.get(i)[0], bot = rows.get(i)[1];
            if (bot - top + 1 < minLineH) continue;
            int bx0 = W, bx1 = -1;
            for (int yy = top; yy <= bot; yy++) {
                int base = yy * W;
                for (int xx = 0; xx < W; xx++) {
                    if (mask[base + xx] != 0) {
                        if (xx < bx0) bx0 = xx;
                        if (xx > bx1) bx1 = xx;
                    }
                }
            }
            if (bx1 < bx0) continue;
            int pad = Math.max(6, Math.round((bot - top + 1) * padRatio));
            int x0 = Math.max(0, bx0 - pad);
            int y0 = Math.max(0, top - pad);
            int x1 = Math.min(W - 1, bx1 + pad);
            int y1 = Math.min(H - 1, bot + pad);
            result.add(new int[]{x0, y0, x1, y1});
        }
        return result;
    }

    /**
     * 把高度明显超过一行（> 1.45 行高）的段在「墨迹最少的行」处切开；
     * 只有谷底墨迹接近全空（best <= 平均墨迹 × gate）才算两行粘在一起，
     * 否则（连笔行本身很高、上下伸展大）保留整段，避免把一行连笔切碎。
     */
    private static void splitTall(List<int[]> out, int top, int bot, int[] rowInk, int lineH, float gate) {
        int h = bot - top + 1;
        if (h <= lineH * 1.45f) {
            out.add(new int[]{top, bot});
            return;
        }
        int lo = top + Math.max(2, Math.round(lineH * 0.55f));
        int hi = top + Math.round(lineH * 1.45f);
        if (hi > bot - 2) hi = bot - 2;
        if (lo > hi) {
            out.add(new int[]{top, bot});
            return;
        }
        int cut = lo, best = rowInk[lo];
        for (int y = lo; y <= hi; y++) {
            if (rowInk[y] < best) {
                best = rowInk[y];
                cut = y;
            }
        }
        long sum = 0;
        for (int y = top; y <= bot; y++) sum += rowInk[y];
        double avg = sum / (double) h;
        if (best > avg * gate) {
            out.add(new int[]{top, bot});
            return;
        }
        splitTall(out, top, cut - 1, rowInk, lineH, gate);
        splitTall(out, cut, bot, rowInk, lineH, gate);
    }

    /**
     * 把过宽的行切段：判据是「缩到 48 高之后模型输入宽度会不会超过 MAX_TENSOR_W」，而不是位图像素宽。
     * 位图是按屏幕密度渲染的（2–2.5 倍），一行普通英文单词的位图宽度就可能有 1500–2000px，
     * 若按像素宽切，会把单词拦腰截断（曾经 hello 只认出 he）。
     * 切点优先选窗口内真正的空白列（列墨迹为 0）的中部，避免切在字母上。
     */
    private static List<int[]> splitWide(int x0, int y0, int x1, int y1, byte[] mask, int W, int H) {
        List<int[]> out = new ArrayList<>();
        int w = x1 - x0 + 1, h = Math.max(1, y1 - y0 + 1);
        float norm = REC_H * (float) w / h;
        if (norm <= MAX_TENSOR_W) {
            out.add(new int[]{x0, y0, x1, y1});
            return out;
        }
        int n = (int) Math.ceil(norm / (MAX_TENSOR_W * 0.85f));
        if (n < 2) n = 2;
        int[] colInk = new int[w];
        for (int xx = 0; xx < w; xx++) {
            int cnt = 0;
            for (int yy = y0; yy <= y1; yy++) {
                if (mask[yy * W + x0 + xx] != 0) cnt++;
            }
            colInk[xx] = cnt;
        }
        int[] cuts = new int[n + 1];
        cuts[0] = x0;
        cuts[n] = x1 + 1;
        int win = Math.max(8, Math.min(160, Math.round(h * 0.6f)));
        for (int k = 1; k < n; k++) {
            int target = x0 + Math.round(w * k / (float) n);
            int best = target;
            int bestInk = Integer.MAX_VALUE;
            int a = Math.max(cuts[k - 1] + 8, target - win);
            int b = Math.min(x1 - 8, target + win);
            for (int xx = a; xx <= b; xx++) {
                int ink = colInk[xx - x0];
                if (ink < bestInk || (ink == bestInk && ink == 0 && Math.abs(xx - target) < Math.abs(best - target))) {
                    bestInk = ink;
                    best = xx;
                }
            }
            cuts[k] = best;
        }
        for (int k = 0; k < n; k++) {
            int a = Math.max(x0, cuts[k] - 4);
            int b = Math.min(x1, cuts[k + 1] - 1 + 4);
            if (b > a) out.add(new int[]{a, y0, b, y1});
        }
        return out;
    }

    /**
     * 识别单个行框：按参数先试第一遍（标准档紧贴裁剪 / 连笔档先带一圈白边），
     * 认不出或只是低置信时，再依次补一圈更宽的白边重试（取置信度最高的结果）。
     * 补白边的原因：「三」这类几条横组成的字、以及连笔的环 / 上伸顶到边的字，紧贴裁剪时四周一点留白都没有，模型很容易认不出。
     */
    private static Rec recBox(Bitmap ink, int x0, int y0, int x1, int y1, Params p) throws Exception {
        int h = y1 - y0 + 1;
        int first = p.firstPadRatio > 0f ? Math.max(2, Math.round(h * p.firstPadRatio)) : 0;
        int base = Math.max(4, Math.round(h * p.padRatio));
        int big = Math.max(base + 2, Math.round(h * p.padRatio * 1.6f));

        Rec firstRec = recCrop(ink, x0, y0, x1, y1, first, p);
        if (firstRec.has() && !firstRec.low) return firstRec;

        Rec best = firstRec;
        int bestPad = first;
        int[] extra = {base, big};
        for (int i = 0; i < extra.length; i++) {
            int pad = extra[i];
            if (pad <= first) continue;
            if (i == 1 && pad <= extra[0]) continue;
            Rec r = recCrop(ink, x0, y0, x1, y1, pad, p);
            boolean better;
            if (r.has() != best.has()) better = r.has();
            else better = r.conf > best.conf;
            if (better) {
                best = r;
                bestPad = pad;
                if (r.has() && !r.low) break;
            }
        }
        if (bestPad > first && best.has()) {
            String tag = "补白" + bestPad + "px";
            best.note = (best.note == null || best.note.isEmpty()) ? tag : best.note + " · " + tag;
        }
        return best;
    }

    /** 整行认不出时的回退：按列投影里的词间空白切成若干段，逐段识别后拼起来（至少两段才做）。 */
    private static Rec wordFallback(Bitmap ink, int x0, int y0, int x1, int y1,
                                    byte[] mask, int W, int H, Params p) throws Exception {
        Rec out = new Rec();
        int ax = Math.max(0, x0), bx = Math.min(W - 1, x1);
        int ay = Math.max(0, y0), by = Math.min(H - 1, y1);
        if (bx - ax + 1 < 24 || by - ay + 1 < 8) return out;
        // 纵向紧贴墨迹范围
        int ty0 = H, ty1 = -1;
        for (int yy = ay; yy <= by; yy++) {
            int base = yy * W;
            for (int xx = ax; xx <= bx; xx++) {
                if (mask[base + xx] != 0) {
                    if (yy < ty0) ty0 = yy;
                    if (yy > ty1) ty1 = yy;
                    break;
                }
            }
        }
        if (ty1 < ty0) return out;
        int lh = ty1 - ty0 + 1;
        // 词间空白阈值：连笔单词内部是连着的，词与词之间才有明显空白
        int gapMin = Math.max(4, Math.round(lh * 0.30f));
        List<int[]> segs = new ArrayList<>();
        int segStart = -1, blankRun = 0;
        for (int xx = ax; xx <= bx; xx++) {
            boolean hasInk = false;
            for (int yy = ty0; yy <= ty1; yy++) {
                if (mask[yy * W + xx] != 0) {
                    hasInk = true;
                    break;
                }
            }
            if (hasInk) {
                if (segStart < 0) segStart = xx;
                blankRun = 0;
            } else if (segStart >= 0) {
                blankRun++;
                if (blankRun >= gapMin) {
                    segs.add(new int[]{segStart, xx - blankRun});
                    segStart = -1;
                    blankRun = 0;
                }
            }
        }
        if (segStart >= 0) segs.add(new int[]{segStart, bx});
        if (segs.size() < 2 || segs.size() > 32) return out;

        StringBuilder sb = new StringBuilder();
        float confSum = 0f;
        int confN = 0;
        int okN = 0;
        boolean anyLow = false;
        boolean cjk = false;
        for (int i = 0; i < segs.size(); i++) {
            int[] s = segs.get(i);
            int sx0 = Math.max(ax, s[0]);
            int sx1 = Math.min(bx, s[1]);
            if (sx1 - sx0 + 1 < 2) continue;
            // 该段自己的纵向紧贴范围（各行字母高矮不一，用整行范围会带入太多空白）
            int sy0 = ty1 + 1, sy1 = ty0 - 1;
            for (int yy = ty0; yy <= ty1; yy++) {
                int base = yy * W;
                for (int xx = sx0; xx <= sx1; xx++) {
                    if (mask[base + xx] != 0) {
                        if (yy < sy0) sy0 = yy;
                        if (yy > sy1) sy1 = yy;
                        break;
                    }
                }
            }
            if (sy1 < sy0) continue;
            Rec r = recBox(ink, sx0, sy0, sx1, sy1, p);
            if (!r.has()) continue;
            okN++;
            int len = Math.max(1, r.text.length());
            confSum += r.conf * len;
            confN += len;
            if (r.low) anyLow = true;
            boolean segCjk = hasCjk(r.text);
            if (sb.length() > 0 && !cjk && !segCjk) sb.append(' ');
            sb.append(r.text);
            if (segCjk) cjk = true;
        }
        if (sb.length() == 0) return out;
        out.text = sb.toString();
        out.raw = out.text;
        out.conf = confN > 0 ? confSum / confN : 0f;
        out.low = anyLow || out.conf < OK_LINE_CONF;
        out.note = "词回退 " + okN + "/" + segs.size() + "段";
        return out;
    }

    private static boolean hasCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x2E80) return true;
        }
        return false;
    }

    /** 裁剪行框（pad > 0 时四周加白边）→ 缩到 48 高 → 归一化 → 推理 → CTC 解码（+ 低置信英文词典约束重排）。 */
    private static Rec recCrop(Bitmap ink, int x0, int y0, int x1, int y1, int pad, Params p) throws Exception {
        int w = x1 - x0 + 1, h = y1 - y0 + 1;
        Bitmap crop = null;
        try {
            crop = Bitmap.createBitmap(ink, x0, y0, w, h);
            if (pad > 0) {
                Bitmap bg = Bitmap.createBitmap(w + pad * 2, h + pad * 2, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bg);
                c.drawColor(0xFFFFFFFF);
                c.drawBitmap(crop, pad, pad, null);
                crop.recycle();
                crop = bg;
                w = crop.getWidth();
                h = crop.getHeight();
            }
            int W = Math.round(REC_H * (float) w / h);
            if (W < 16) W = 16;
            W = Math.min(MAX_TENSOR_W, (W + 7) / 8 * 8);

            // 盒式平均下采样（不是双线性抽点）：细笔画（细笔 + 低压力）缩到 48 高时如果只抽样，
            // 宽 3px 的竖线落在 13px 的采样格子里大概率整条丢失，识别直接空；这里按目标像素覆盖的
            // 源像素求平均墨迹覆盖率，再把覆盖率 ×2.5 提亮，细线也能留下一条够黑的线。
            final int plane = REC_H * W;
            float[] acc = new float[plane];
            int[] cnt = new int[plane];
            int[] px = new int[w * h];
            crop.getPixels(px, 0, w, 0, 0, w, h);
            for (int y = 0; y < h; y++) {
                int dy = (int) ((long) y * REC_H / h);
                if (dy >= REC_H) dy = REC_H - 1;
                int base = y * w;
                int dbase = dy * W;
                for (int x = 0; x < w; x++) {
                    int c = px[base + x];
                    int lum = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 151 + (c & 255) * 28) >> 8;
                    int dx = (int) ((long) x * W / w);
                    if (dx >= W) dx = W - 1;
                    acc[dbase + dx] += lum;
                    cnt[dbase + dx]++;
                }
            }
            float[] data = new float[plane * 3];
            for (int i = 0; i < plane; i++) {
                float v = cnt[i] > 0 ? acc[i] / cnt[i] : 255f;
                float cov = 1f - v / 255f;
                if (cov < 0f) cov = 0f;
                cov *= 2.5f;
                if (cov > 1f) cov = 1f;
                float g = 255f * (1f - cov);
                // 模型按 BGR 训练：通道 0=B、1=G、2=R；灰度图三通道相同
                float nv = (g / 255f - 0.5f) / 0.5f;
                data[i] = nv;
                data[plane + i] = nv;
                data[2 * plane + i] = nv;
            }

            long[] shape = new long[]{1, 3, REC_H, W};
            try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape);
                 OrtSession.Result res = session.run(Collections.singletonMap(INPUT_NAME, tensor))) {
                float[][][] out = (float[][][]) res.get(0).getValue();
                if (out == null || out.length == 0) return new Rec();
                float[][] seq = out[0];
                if (seq == null || seq.length == 0 || seq[0] == null || seq[0].length == 0) return new Rec();
                return decode(seq, p);
            }
        } finally {
            if (crop != null) {
                try {
                    crop.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 对模型输出（T × C 概率矩阵）做 CTC 贪心解码；低置信 / 有不像词的英文 token 时再跑词典约束 beam 重排。 */
    private static Rec decode(float[][] seq, Params p) {
        final int T = seq.length;
        final int C = seq[0].length;
        StringBuilder sb = new StringBuilder();
        int prev = -1;
        double probSum = 0;
        int probCnt = 0;
        double greedyLog = 0;
        boolean needTop = p.dictBeam && SpellFix.dictReady();
        int[] topIdx = needTop ? new int[T * BEAM_TOPK] : null;
        float[] topP = needTop ? new float[T * BEAM_TOPK] : null;

        for (int t = 0; t < T; t++) {
            float[] rowP = seq[t];
            int best = 0;
            float bestP = rowP[0];
            if (needTop) {
                int base = t * BEAM_TOPK;
                for (int k = 0; k < C; k++) {
                    float pc = rowP[k];
                    if (k == 0) continue;
                    if (pc > bestP) {
                        bestP = pc;
                        best = k;
                    }
                    if (pc > topP[base + BEAM_TOPK - 1]) {
                        int pos = BEAM_TOPK - 1;
                        while (pos > 0 && pc > topP[base + pos - 1]) {
                            topP[base + pos] = topP[base + pos - 1];
                            topIdx[base + pos] = topIdx[base + pos - 1];
                            pos--;
                        }
                        topP[base + pos] = pc;
                        topIdx[base + pos] = k;
                    }
                }
            } else {
                for (int c = 1; c < C; c++) {
                    float pc = rowP[c];
                    if (pc > bestP) {
                        bestP = pc;
                        best = c;
                    }
                }
            }
            greedyLog += Math.log(Math.max(bestP, 1e-6f));
            if (best != 0) {
                probSum += bestP;
                probCnt++;
            }
            // CTC：跳过 blank 和相邻重复
            if (best != 0 && best != prev) sb.append(charOf(best));
            prev = best;
        }
        if (probCnt == 0) return new Rec();

        String raw = sb.toString();
        float avg = (float) (probSum / probCnt);
        Rec r = new Rec();
        r.raw = raw;
        r.conf = avg;
        String bestText = raw;
        float bestConf = avg;
        String note = null;
        boolean greedyOk = avg >= p.minConf;
        boolean accept = greedyOk;   // 是否收下：贪心通过阈值，或词典重排找到了更像词的读法

        // 词典约束解码：只对英文行、且贪心结果低置信或含「不像词」的 token 时启用
        if (needTop && isLatinLine(raw)
                && (!greedyOk || avg < OK_LINE_CONF || SpellFix.hasUnknownToken(raw))) {
            BeamHit hit = beamDecode(seq, topIdx, topP, T, (float) greedyLog);
            if (hit != null) {
                String bt = applyCase(raw, hit.text);
                boolean changed = !bt.equalsIgnoreCase(raw);
                if (!changed) {
                    if (hit.alt != null && !hit.alt.equalsIgnoreCase(raw)) {
                        note = "次选 " + clip(applyCase(raw, hit.alt));
                    }
                    if (greedyOk && hit.conf > bestConf) bestConf = hit.conf;
                } else if (hit.conf >= Math.max(0.45f, p.minConf * 0.85f)
                        && (!greedyOk || SpellFix.hasUnknownToken(raw))) {
                    // 词典重排给出了更像词的读法：模型对那几个字母的置信度可能偏低，但仍比「认成不成词的串」可信
                    note = "词典 " + clip(raw) + "→" + clip(bt) + " " + fmt2(hit.conf);
                    bestText = bt;
                    bestConf = hit.conf;
                    accept = true;
                } else if (hit.alt != null && !hit.alt.equalsIgnoreCase(raw)) {
                    note = "候选 " + clip(hit.text) + " " + fmt2(hit.conf);
                }
            }
        }

        if (bestText.isEmpty()) {
            r.conf = avg;
            return r;
        }
        if (!accept) {
            // 阈值不足且没有可信的词典读法：保留手写，HUD 显示原始候选与置信度
            r.raw = bestText;
            r.conf = bestConf;
            r.note = (note == null ? "" : note + " · ") + "置信不足";
            return r;
        }
        r.text = bestText;
        r.raw = bestText;
        r.conf = bestConf;
        r.low = bestConf < OK_LINE_CONF;
        if (note != null) r.note = note;
        else if (r.low) r.note = "低置信";
        return r;
    }

    /** 是否是一整行「拉丁字母 / 数字 / 空格」（中文行不走词典约束解码）。 */
    private static boolean isLatinLine(String s) {
        if (s == null || s.isEmpty() || s.length() > 120) return false;
        boolean letter = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) letter = true;
            else if (c >= '0' && c <= '9' || c == ' ') {
                // ok
            } else return false;
        }
        return letter;
    }

    /** 按模型原始输出的大小写风格还原词典重排结果（全大写 → 全大写；首字母大写 → 首字母大写）。 */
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

    // ---------- 词典约束 beam search ----------

    private static final class BeamHit {
        final String text;
        final float conf;
        final String alt;

        BeamHit(String text, float conf, String alt) {
            this.text = text;
            this.conf = conf;
            this.alt = alt;
        }
    }

    private static final class Beam {
        final String finished; // 已完成的词（含词间空格）
        final String word;     // 当前词（小写），必为词表中某个词的前缀
        final int last;        // 上一步类别（-1 = blank / 未知），用于 CTC 折叠
        final float score;     // 全程 log 概率累加
        final float emitLog;   // 已发射字母的 log 概率累加（算置信度）
        final int emitN;

        Beam(String finished, String word, int last, float score, float emitLog, int emitN) {
            this.finished = finished;
            this.word = word;
            this.last = last;
            this.score = score;
            this.emitLog = emitLog;
            this.emitN = emitN;
        }

        String key() {
            return finished + '\u0001' + word + '\u0001' + last;
        }
    }

    /**
     * 词典约束的 CTC beam search：每一步只在「非 blank 的 top-K 类别」里展开，
     * 字母必须让当前词保持为词表前缀（SpellFix.isPrefix 剪枝），空格只在当前词成词时允许。
     * 最后只在「最后一个词成词（或刚结束一个词）」的 beam 里选总 log 概率最高的。
     * 返回 null 表示没有合法结果，或合法结果比贪心解码差太多（不只信词典、强行改词）。
     */
    private static BeamHit beamDecode(float[][] seq, int[] topIdx, float[] topP, int T, float greedyLog) {
        final int K = BEAM_TOPK;
        List<Beam> beams = new ArrayList<>(BEAM_W);
        beams.add(new Beam("", "", -1, 0f, 0f, 0));
        for (int t = 0; t < T && !beams.isEmpty(); t++) {
            float[] rowP = seq[t];
            float l0 = (float) Math.log(Math.max(rowP[0], 1e-6f));
            int base = t * K;
            HashMap<String, Beam> next = new HashMap<>(BEAM_W * 4);
            for (int bi = 0; bi < beams.size(); bi++) {
                Beam b = beams.get(bi);
                // 1) blank
                putBeam(next, new Beam(b.finished, b.word, -1, b.score + l0, b.emitLog, b.emitN));
                // 2) 重复上一类（CTC 折叠，不增加字符）
                if (b.last > 0) {
                    float pl = rowP[b.last];
                    if (pl > 1e-7f) {
                        putBeam(next, new Beam(b.finished, b.word, b.last,
                                b.score + (float) Math.log(pl), b.emitLog, b.emitN));
                    }
                }
                // 3) 本步的 top-K 非 blank 类别
                for (int k = 0; k < K; k++) {
                    int idx = topIdx[base + k];
                    if (idx <= 0 || idx == b.last) continue;
                    float pr = topP[base + k];
                    if (pr < 1e-5f) continue;
                    String cs = charOf(idx);
                    if (cs.length() != 1) continue;
                    char ch = cs.charAt(0);
                    float lpr = (float) Math.log(pr);
                    if (ch == ' ') {
                        if (b.word.isEmpty() || !SpellFix.isKnownWord(b.word)) continue;
                        String fin = b.finished.isEmpty() ? b.word : b.finished + " " + b.word;
                        putBeam(next, new Beam(fin, "", idx, b.score + lpr, b.emitLog, b.emitN));
                    } else if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')) {
                        if (b.word.length() >= BEAM_MAX_WORD) continue;
                        char lc = Character.toLowerCase(ch);
                        String nw = b.word + lc;
                        if (!SpellFix.isPrefix(nw)) continue;
                        putBeam(next, new Beam(b.finished, nw, idx, b.score + lpr, b.emitLog + lpr, b.emitN + 1));
                    }
                }
            }
            if (next.isEmpty()) { beams = new ArrayList<>(); break; }
            List<Beam> list = new ArrayList<>(next.values());
            Collections.sort(list, new Comparator<Beam>() {
                @Override
                public int compare(Beam a, Beam b) {
                    return Float.compare(b.score, a.score);
                }
            });
            if (list.size() > BEAM_W) list = new ArrayList<>(list.subList(0, BEAM_W));
            beams = list;
        }

        String best = null, second = null;
        float bestScore = -Float.MAX_VALUE;
        float bestConf = 0f;
        for (int i = 0; i < beams.size(); i++) {
            Beam b = beams.get(i);
            String w;
            if (b.word.isEmpty()) {
                if (b.finished.isEmpty()) continue;
                w = b.finished;
            } else {
                if (!SpellFix.isKnownWord(b.word)) continue;
                w = b.finished.isEmpty() ? b.word : b.finished + " " + b.word;
            }
            if (best == null) {
                best = w;
                bestScore = b.score;
                bestConf = b.emitN > 0 ? (float) Math.exp(b.emitLog / b.emitN) : 0f;
            } else if (second == null && !w.equals(best)) {
                second = w;
            }
        }
        if (best == null) return null;
        // 词典约束后的总 log 概率不能比贪心差太多：最多允许每个字符付出一点代价（2.5 + 1.2 × 长度）
        float margin = 2.5f + 1.2f * Math.max(1, best.length());
        if (bestScore < greedyLog - margin) return null;
        return new BeamHit(best, bestConf, second);
    }

    private static void putBeam(HashMap<String, Beam> map, Beam b) {
        String k = b.key();
        Beam old = map.get(k);
        if (old == null || b.score > old.score) map.put(k, b);
    }

    /** 类别下标 → 字符：0 是 CTC blank，1..dict.length 是词典，最后一个类别是空格。 */
    private static String charOf(int idx) {
        if (idx >= 1 && idx <= dict.length) {
            String s = dict[idx - 1];
            return s == null ? "" : s;
        }
        return " ";
    }

    private static String brief(Throwable t) {
        String m = t.getMessage();
        if (m != null && !m.isEmpty()) return m.length() > 80 ? m.substring(0, 80) + "…" : m;
        return t.getClass().getSimpleName();
    }
}

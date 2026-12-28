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
import java.util.List;

/**
 * HandwritingOcr —— 手写识别（Beta，设备本地推理）。
 *
 * 引擎：ONNX Runtime（Android）跑 PP-OCRv4 中文单行识别模型，模型与词典随 APK 放在 assets/ocr 下。
 * 全程在本机完成，不联网、不写盘、不需要任何账号：整页墨迹位图 → 行切分 → 逐行缩到 48px 高 → 推理 → CTC 解码。
 * 必须在工作线程调用（整页多行时可能耗时数百毫秒到数秒）。
 */
public final class HandwritingOcr {
    private static final String MODEL_ASSET = "ocr/ch_PP-OCRv4_rec.onnx";
    private static final String DICT_ASSET = "ocr/ppocr_keys_v1.txt";
    private static final String INPUT_NAME = "x";

    /** 识别模型输入高度（PP-OCRv4 rec 固定 48）。 */
    private static final int REC_H = 48;
    /** 单次推理的输入宽度上限：过长的行按空白处切成几段分别识别。 */
    private static final int MAX_LINE_W = 1400;
    /** 模型输入宽度上限（与高度成比例缩放后的上限）。 */
    private static final int MAX_TENSOR_W = 2048;
    /** 亮度低于此值视为墨迹。 */
    private static final int INK_THRESHOLD = 150;
    /** 整行平均置信度低于此值视为噪声（画图、涂改等）丢弃。 */
    private static final float MIN_LINE_CONF = 0.75f;

    private static final Object INIT_LOCK = new Object();
    private static OrtEnvironment env;
    private static OrtSession session;
    private static String[] dict;
    private static boolean warming;

    private HandwritingOcr() {
    }

    /** 识别出的一行：文字 + 在墨迹位图中的紧贴墨迹包围盒（px）。 */
    public static final class Line {
        public final String text;
        public final int x0, y0, x1, y1;

        Line(String text, int x0, int y0, int x1, int y1) {
            this.text = text;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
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

        private Result(boolean ok, String text, String error, List<Line> lineList, long ms) {
            this.ok = ok;
            this.text = text;
            this.error = error;
            this.lineList = lineList == null ? Collections.<Line>emptyList() : lineList;
            this.lines = this.lineList.size();
            this.ms = ms;
        }

        static Result ok(String text, List<Line> lineList, long ms) {
            return new Result(true, text == null ? "" : text, null, lineList, ms);
        }

        static Result fail(String error, long ms) {
            return new Result(false, null, error == null || error.isEmpty() ? "未知错误" : error, null, ms);
        }
    }

    // ---------- 入口 ----------

    /**
     * 识别一张「白底黑字」的墨迹位图（由 NoteView.renderOcrInk() 生成）。
     * 必须在工作线程调用；从不抛异常，所有失败都包成 Result.fail。
     */
    public static Result recognize(Context ctx, Bitmap ink) {
        if (ctx == null || ink == null || ink.isRecycled()) return Result.fail("画布为空，无法识别", 0);
        long t0 = System.currentTimeMillis();
        try {
            ensureEngine(ctx);
            return runOcr(ink, t0);
        } catch (OutOfMemoryError e) {
            return Result.fail("内存不足：手稿内容太多，换小一点的页面再试", System.currentTimeMillis() - t0);
        } catch (Throwable t) {
            return Result.fail("本地识别出错：" + brief(t), System.currentTimeMillis() - t0);
        }
    }

    /** 后台预热：提前把模型和 ONNX 会话加载好，第一次停笔美化不用再等模型加载。 */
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

    private static Result runOcr(Bitmap ink, long t0) throws Exception {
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

        // 2) 行投影 → 文本行
        List<int[]> lines = splitLines(mask, rowInk, W, H);
        if (lines.isEmpty()) return Result.ok("", null, System.currentTimeMillis() - t0);

        // 3) 逐行裁剪 → 缩放 → 推理 → CTC 解码
        final int m = lines.size();
        Rec[] recs = new Rec[m];
        for (int i = 0; i < m; i++) {
            int[] b = lines.get(i);
            recs[i] = recBoxes(ink, b[0], b[1], b[2], b[3], mask, W, H);
        }

        // 4) 「二」「三」「王」「言」这类由多条平行横画组成的字，行投影会把每条横切成独立的矮行，
        //    单把一横缩到 48 高拿去识别一定认不出。这里把连续「没认出、且横向明显重叠」的行拼回
        //    一个字（优先拼最长的一段）再识别一遍；拼出来还不认就放弃，保留手写原样。
        StringBuilder out = new StringBuilder();
        List<Line> recognized = new ArrayList<>();
        boolean[] used = new boolean[m];
        for (int i = 0; i < m; i++) {
            if (used[i]) continue;
            if (!recs[i].text.isEmpty()) {
                used[i] = true;
                addLine(out, recognized, recs[i].text, tightBox(lines.get(i), mask, W, H));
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
                Rec r = recBoxes(ink, tb[0], tb[1], tb[2], tb[3], mask, W, H);
                if (!r.text.isEmpty()) {
                    for (int t = i; t <= j; t++) used[t] = true;
                    addLine(out, recognized, r.text, tb);
                    done = true;
                }
            }
            if (!done) used[i] = true;
        }
        return Result.ok(out.toString(), recognized, System.currentTimeMillis() - t0);
    }

    private static void addLine(StringBuilder out, List<Line> recognized, String text, int[] box) {
        if (out.length() > 0) out.append('\n');
        out.append(text);
        recognized.add(new Line(text, box[0], box[1], box[2], box[3]));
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

    /** 收窄到该框内的真实墨迹范围（行框本身含 0.28 行高的留白；框里没墨迹则原样返回）。 */
    private static int[] tightBox(int[] b, byte[] mask, int W, int H) {
        int x0 = b[0], y0 = b[1], x1 = b[2], y1 = b[3];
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
        if (tx1 < tx0 || ty1 < ty0) return new int[]{x0, y0, x1, y1};
        return new int[]{tx0, ty0, tx1, ty1};
    }

    /** 单次识别结果的文字与平均置信度（文字为空表示没认出或置信度不足）。 */
    private static final class Rec {
        final String text;
        final float conf;

        Rec(String text, float conf) {
            this.text = text == null ? "" : text;
            this.conf = conf;
        }
    }

    /** 识别一个行框：过宽时先切段，逐段 recBox 后拼接。 */
    private static Rec recBoxes(Bitmap ink, int x0, int y0, int x1, int y1, byte[] mask, int W, int H) throws Exception {
        List<int[]> chunks = splitWide(x0, y0, x1, y1, mask, W, H);
        StringBuilder sb = new StringBuilder();
        float confSum = 0f;
        int confN = 0;
        for (int j = 0; j < chunks.size(); j++) {
            int[] c = chunks.get(j);
            Rec r = recBox(ink, c[0], c[1], c[2], c[3]);
            confSum += r.conf;
            confN++;
            if (!r.text.isEmpty()) sb.append(r.text);
        }
        String t = sb.toString().trim();
        float conf = confN > 0 ? confSum / confN : 0f;
        return new Rec(t, conf);
    }

    /** 行投影切行：连续有墨迹的行合成一段，按字典顺序合并被「点、短横」切开的小段，偏高的段再按谷底切开。 */
    private static List<int[]> splitLines(byte[] mask, int[] rowInk, int W, int H) {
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
        int mergeGap = Math.max(5, Math.round(lineH * 0.30f));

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

        // 偏高的段（两三行行距很窄粘在一起）按谷底切开
        List<int[]> rows = new ArrayList<>();
        for (int i = 0; i < merged.size(); i++) {
            int[] b = merged.get(i);
            splitTall(rows, b[0], b[1], rowInk, lineH);
        }

        // 每行求左右边界，跳过太矮的噪声段
        List<int[]> result = new ArrayList<>();
        int minLineH = Math.max(6, Math.round(lineH * 0.3f));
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
            int pad = Math.max(6, Math.round((bot - top + 1) * 0.28f));
            int x0 = Math.max(0, bx0 - pad);
            int y0 = Math.max(0, top - pad);
            int x1 = Math.min(W - 1, bx1 + pad);
            int y1 = Math.min(H - 1, bot + pad);
            result.add(new int[]{x0, y0, x1, y1});
        }
        return result;
    }

    /** 把高度明显超过一行（> 1.45 行高）的段在「墨迹最少的行」处切开；没有明显谷底（如大标题）则保留整段。 */
    private static void splitTall(List<int[]> out, int top, int bot, int[] rowInk, int lineH) {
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
        if (best > avg * 0.28) {
            out.add(new int[]{top, bot});
            return;
        }
        splitTall(out, top, cut - 1, rowInk, lineH);
        splitTall(out, cut, bot, rowInk, lineH);
    }

    /** 把过宽的行在「墨迹最少的列」处切开，切成宽度 ≤ MAX_LINE_W 的几段。 */
    private static List<int[]> splitWide(int x0, int y0, int x1, int y1, byte[] mask, int W, int H) {
        List<int[]> out = new ArrayList<>();
        int w = x1 - x0 + 1;
        if (w <= MAX_LINE_W) {
            out.add(new int[]{x0, y0, x1, y1});
            return out;
        }
        int n = (int) Math.ceil(w / (float) MAX_LINE_W);
        int[] cuts = new int[n + 1];
        cuts[0] = x0;
        cuts[n] = x1 + 1;
        int win = Math.max(8, Math.min(120, (y1 - y0 + 1) / 2));
        for (int k = 1; k < n; k++) {
            int target = x0 + Math.round(w * k / (float) n);
            int best = target;
            int bestInk = Integer.MAX_VALUE;
            int a = Math.max(cuts[k - 1] + 8, target - win);
            int b = Math.min(x1 - 8, target + win);
            for (int xx = a; xx <= b; xx++) {
                int ink = 0;
                for (int yy = y0; yy <= y1; yy++) {
                    if (mask[yy * W + xx] != 0) ink++;
                }
                if (ink < bestInk) {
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
     * 识别单个行框：紧贴墨迹裁剪 → 缩到 48 高 → 推理 → CTC 解码。
     * 紧贴裁剪认不出时（置信度不足 / 空串），四周补一圈白边（约 0.22 倍字高）再识别一次：
     * 「三」这类几条横组成的字紧贴裁剪时四周一点留白都没有，模型几乎必然认不出；补白后置信度 0.9+。
     */
    private static Rec recBox(Bitmap ink, int x0, int y0, int x1, int y1) throws Exception {
        Rec r = recCrop(ink, x0, y0, x1, y1, 0);
        if (!r.text.isEmpty()) return r;
        int pad = Math.max(4, Math.round((y1 - y0 + 1) * 0.22f));
        Rec r2 = recCrop(ink, x0, y0, x1, y1, pad);
        if (!r2.text.isEmpty()) return r2;
        return r2.conf > r.conf ? r2 : r;
    }

    /** 裁剪行框（pad > 0 时四周加白边）→ 缩到 48 高 → 归一化 → 推理 → CTC 解码。 */
    private static Rec recCrop(Bitmap ink, int x0, int y0, int x1, int y1, int pad) throws Exception {
        int w = x1 - x0 + 1, h = y1 - y0 + 1;
        Bitmap crop = null;
        Bitmap scaled = null;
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
            scaled = Bitmap.createScaledBitmap(crop, W, REC_H, true);
            int[] px = new int[W * REC_H];
            scaled.getPixels(px, 0, W, 0, 0, W, REC_H);

            final int plane = REC_H * W;
            float[] data = new float[plane * 3];
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                // 模型按 BGR 训练：通道 0=B、1=G、2=R；灰度图三通道相同
                data[i] = ((c & 255) / 255f - 0.5f) / 0.5f;
                data[plane + i] = (((c >> 8) & 255) / 255f - 0.5f) / 0.5f;
                data[2 * plane + i] = (((c >> 16) & 255) / 255f - 0.5f) / 0.5f;
            }

            long[] shape = new long[]{1, 3, REC_H, W};
            try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape);
                 OrtSession.Result res = session.run(Collections.singletonMap(INPUT_NAME, tensor))) {
                float[][][] out = (float[][][]) res.get(0).getValue();
                if (out == null || out.length == 0) return new Rec("", 0f);
                float[][] seq = out[0];
                StringBuilder sb = new StringBuilder();
                int prev = -1;
                double probSum = 0;
                int probCnt = 0;
                for (int t = 0; t < seq.length; t++) {
                    float[] rowP = seq[t];
                    int best = 0;
                    float bestP = rowP[0];
                    for (int c = 1; c < rowP.length; c++) {
                        if (rowP[c] > bestP) {
                            bestP = rowP[c];
                            best = c;
                        }
                    }
                    if (best != 0) {
                        probSum += bestP;
                        probCnt++;
                    }
                    // CTC：跳过 blank 和相邻重复
                    if (best != 0 && best != prev) {
                        sb.append(charOf(best));
                    }
                    prev = best;
                }
                if (probCnt == 0) return new Rec("", 0f);
                float avg = (float) (probSum / probCnt);
                String text = sb.toString();
                if (avg < MIN_LINE_CONF) return new Rec("", avg);
                return new Rec(text, avg);
            }
        } finally {
            if (scaled != null && scaled != crop) {
                try {
                    scaled.recycle();
                } catch (Throwable ignored) {
                }
            }
            if (crop != null) {
                try {
                    crop.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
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

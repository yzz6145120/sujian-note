package com.sujian.note;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import java.util.ArrayList;
import java.util.List;

/**
 * BatchOcr —— 整本 / 整库批量识别（1.11.0）。
 *
 * 对手稿库里每一份有手写（TYPE_PEN）的手稿：
 *   1) 把全部普通手写笔迹渲染成白底黑字墨迹位图（与编辑器侧键识别同一套预处理）；
 *   2) 调 HandwritingOcr 本地离线识别（不联网，逐份处理，识别完释放位图）；
 *   3) 置信度 ≥ thr 的行按位置替换成楷体文本对象（与「识别手写」一致：删掉被覆盖的手写、原位插入 TYPE_TEXT，
 *      字号按笔宽折算）；若该手稿开了「识别后保留手写」，则改为重建一层隐形文字（hidden TYPE_TEXT）。
 * 写回时更新 updatedAt 并重画缩略图。时间较长，调用方应在后台线程执行并显示进度。
 */
public final class BatchOcr {
    private BatchOcr() {}

    public static final float DEFAULT_THR = 0.65f;
    private static final float FS_PER_STROKE_W = 19f;

    public static final class Stats {
        public int total;       // 扫描的手稿数
        public int processed;   // 含手写、送识别的份数
        public int converted;   // 有文字写入的份数
        public int lines;       // 写入的文本行数
        public int failed;      // 识别出错 / 写回失败的份数
    }

    public interface Progress {
        void onProgress(int done, int total, String title);
    }

    /** 扫描整个手稿库并批量识别；可在任意后台线程调用。 */
    public static Stats run(Context ctx, NoteStore store, float density, float thr, Progress cb) {
        Stats st = new Stats();
        List<NoteStore.Meta> all = store.list();
        st.total = all.size();
        int done = 0;
        for (NoteStore.Meta m : all) {
            if (cb != null) cb.onProgress(done, st.total, m.title);
            NoteStore.NoteData d = store.read(m.id);
            if (d != null) {
                try {
                    int n = processOne(ctx, d, density, thr);
                    if (n > 0) {
                        d.id = m.id;
                        d.updatedAt = System.currentTimeMillis();
                        store.write(d);
                        st.converted++;
                        st.lines += n;
                    }
                } catch (Throwable t) {
                    st.failed++;
                }
            } else {
                st.failed++;
            }
            done++;
        }
        if (cb != null) cb.onProgress(st.total, st.total, "");
        return st;
    }

    /** 识别一份手稿（原地改 d.strokes，不写盘）；返回写入的文本行数，0 表示未改动。 */
    public static int processOne(Context ctx, NoteStore.NoteData d, float density, float thr) {
        if (d == null || d.strokes == null || d.strokes.isEmpty()) return 0;
        ArrayList<Ink.Stroke> pens = new ArrayList<>();
        float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
        float[] sb = new float[4];
        for (Ink.Stroke s : d.strokes) {
            if (s == null || s.hidden || s.type != Ink.TYPE_PEN || s.n <= 0) continue;
            pens.add(s);
            Ink.pointBBox(s, sb);
            if (sb[0] < x0) x0 = sb[0];
            if (sb[1] < y0) y0 = sb[1];
            if (sb[2] > x1) x1 = sb[2];
            if (sb[3] > y1) y1 = sb[3];
        }
        if (pens.isEmpty()) return 0;
        // 整本批量：一次送全部手写（长边 ≤2000px，最多 9MP；超大笔记本自然缩到极限）
        NoteView.OcrFrame frame = renderFrame(pens, x0 - 16f, y0 - 16f, x1 + 16f, y1 + 16f, density);
        if (frame == null) return 0;
        HandwritingOcr.Result r;
        try {
            r = HandwritingOcr.recognize(ctx, frame.bmp, d.cursiveOcr, pens, frame.x0, frame.y0, frame.scale);
        } finally {
            try {
                frame.bmp.recycle();
            } catch (Throwable ignored) {
            }
        }
        if (r == null || !r.ok || r.lines <= 0 || r.lineList == null) return 0;

        int n = r.lineList.size();
        float[] lx0 = new float[n], ly0 = new float[n], lx1 = new float[n], ly1 = new float[n];
        String[] ltext = new String[n];
        int valid = 0;
        for (int i = 0; i < n; i++) {
            HandwritingOcr.Line ln = r.lineList.get(i);
            if (ln == null || ln.text == null) continue;
            String txt = ln.text.trim();
            if (txt.isEmpty() || ln.conf < thr) continue;
            lx0[valid] = frame.x0 + ln.x0 / frame.scale;
            ly0[valid] = frame.y0 + ln.y0 / frame.scale;
            lx1[valid] = frame.x0 + (ln.x1 + 1) / frame.scale;
            ly1[valid] = frame.y0 + (ln.y1 + 1) / frame.scale;
            ltext[valid] = txt;
            valid++;
        }
        if (valid == 0) return 0;

        // 每行：主色（Boyer–Moore 投票）与平均笔宽
        int[] lineColors = new int[valid];
        int[] lineVotes = new int[valid];
        float[] lineWSum = new float[valid];
        int[] lineWCnt = new int[valid];
        for (int k = 0; k < valid; k++) lineColors[k] = -1;
        // 行 -> 覆盖的普通笔迹索引
        ArrayList<ArrayList<Integer>> covered = new ArrayList<>();
        for (int k = 0; k < valid; k++) covered.add(new ArrayList<Integer>());
        for (int i = 0; i < d.strokes.size(); i++) {
            Ink.Stroke st = d.strokes.get(i);
            if (st == null || st.hidden || st.type != Ink.TYPE_PEN || st.n <= 0) continue;
            Ink.pointBBox(st, sb);
            float cx = (sb[0] + sb[2]) * 0.5f, cy = (sb[1] + sb[3]) * 0.5f;
            int hit = -1;
            for (int k = 0; k < valid; k++) {
                float h = Math.max(1f, ly1[k] - ly0[k]);
                float m = h * 0.18f;
                if (cx >= lx0[k] - m && cx <= lx1[k] + m && cy >= ly0[k] - m && cy <= ly1[k] + m) {
                    hit = k;
                    break;
                }
            }
            if (hit < 0) continue;
            covered.get(hit).add(i);
            for (int q = 0; q < st.n; q++) {
                lineWSum[hit] += Ink.widthAt(Ink.TYPE_PEN, st.size, st.w, st.pts[q * 3 + 2]);
                lineWCnt[hit]++;
            }
            int col = st.color & 0xFFFFFF;
            if (lineColors[hit] == -1) {
                lineColors[hit] = col;
                lineVotes[hit] = 1;
            } else if (lineColors[hit] == col) {
                lineVotes[hit]++;
            } else if (--lineVotes[hit] == 0) {
                lineColors[hit] = col;
                lineVotes[hit] = 1;
            }
        }
        boolean anyCovered = false;
        for (ArrayList<Integer> c : covered) {
            if (!c.isEmpty()) {
                anyCovered = true;
                break;
            }
        }
        if (!anyCovered) return 0;

        ArrayList<Ink.Stroke> out = new ArrayList<>(d.strokes.size() + valid);
        if (d.ocrKeepInk) {
            // 保留手写：去掉旧的隐形文字层，按本次结果重建
            for (Ink.Stroke s : d.strokes) {
                if (s == null) continue;
                if (s.type == Ink.TYPE_TEXT && s.hidden) continue;
                out.add(s);
            }
        } else {
            boolean[] kill = new boolean[d.strokes.size()];
            for (ArrayList<Integer> c : covered) {
                for (int idx : c) kill[idx] = true;
            }
            for (int i = 0; i < d.strokes.size(); i++) {
                if (!kill[i]) out.add(d.strokes.get(i));
            }
        }
        for (int k = 0; k < valid; k++) {
            int color = lineColors[k] >= 0 ? (0xFF000000 | lineColors[k]) : Ink.parseColor(Ink.PEN_COLORS[0]);
            float avgW = lineWCnt[k] > 0 ? lineWSum[k] / lineWCnt[k] : Ink.widthAt(Ink.TYPE_PEN, 1, 0.6f);
            float fs = avgW * FS_PER_STROKE_W;
            if (fs < 14f) fs = 14f;
            if (fs > 220f) fs = 220f;
            Ink.Stroke t = Ink.makeTextStrokeSized(ltext[k], lx0[k], ly0[k],
                    lx1[k] - lx0[k], ly1[k] - ly0[k], fs, color);
            if (d.ocrKeepInk) t.hidden = true;
            out.add(t);
        }
        d.strokes = out;
        return valid;
    }

    /** 白底黑字墨迹位图 + 位图↔世界换算（与编辑器 renderOcrInkForLocked 同一套参数）。 */
    static NoteView.OcrFrame renderFrame(List<Ink.Stroke> only, float x0, float y0, float x1, float y1, float density) {
        float bw = Math.max(1f, x1 - x0), bh = Math.max(1f, y1 - y0);
        float s = Math.min(2f * density, 2000f / Math.max(bw, bh));
        if (!(s > 0f) || Float.isInfinite(s)) s = 1f;
        int W = Math.max(1, Math.round(bw * s));
        int H = Math.max(1, Math.round(bh * s));
        if ((long) W * H > 9000000L) {
            float f = (float) Math.sqrt(9000000.0 / ((double) W * H));
            W = Math.max(1, Math.round(W * f));
            H = Math.max(1, Math.round(H * f));
            s *= f;
        }
        Bitmap bmp;
        try {
            bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            return null;
        }
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);
        c.save();
        c.scale(s, s);
        c.translate(-x0, -y0);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF000000);
        for (Ink.Stroke st : only) {
            if (st != null && st.type == Ink.TYPE_PEN && st.n > 0) Ink.drawStroke(c, st, p);
        }
        c.restore();
        NoteView.OcrFrame f = new NoteView.OcrFrame();
        f.bmp = bmp;
        f.x0 = x0;
        f.y0 = y0;
        f.scale = s;
        return f;
    }
}

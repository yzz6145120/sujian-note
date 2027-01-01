package com.sujian.note;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ink —— 素笺的笔迹模型、几何、渲染与序列化。
 * 所有几何量以「世界单位」计（100% 缩放时 1 世界单位 = 1 css px = density 物理像素）。
 */
public final class Ink {
    private Ink() {}

    // ---------- 预设与常量 ----------
    /** 画笔 5 色：黑 / 红 / 蓝 / 绿 / 黄（另可自定义调色，随笔保存 1 个）。 */
    public static final String[] PEN_COLORS = {"#1f1e1b", "#c8432b", "#27486b", "#4c8a52", "#d9a521"};
    /** 荧光笔 5 色：黑 / 红 / 蓝 / 绿 / 黄（荧光亮色系）。 */
    public static final String[] HL_COLORS = {"#4a463f", "#ff8272", "#57b6ec", "#8fe07a", "#ffd84d"};
    /** 调色器里的快选基色（与 5 色一致，其余靠滑块/HEX 自调）。 */
    public static final String[] EXT_COLORS = {
            "#1f1e1b", "#c8432b", "#27486b", "#4c8a52", "#d9a521"
    };

    public static final float[] PEN_W = {2.2f, 4.4f, 8.8f};     // 画笔基准宽（世界单位）
    public static final float[] HL_W = {12f, 22f, 34f};          // 荧光笔宽
    public static final float[] ER_R = {6f, 11f, 18f};           // 橡皮半径（原 12/22/36 缩小 50%）

    public static final float HL_ALPHA = 0.52f;
    /** 笔锋：压感驱动宽度 + 非对称起收笔（起笔短促、收笔出锋）；最小值随落/抬笔压力自适应。 */
    public static final float TAPER_ENTRY_MIN = 0.55f;
    public static final float TAPER_ENTRY_PRESS = 0.35f;
    public static final float TAPER_ENTRY_POW = 0.85f;
    public static final float TAPER_EXIT_MIN = 0.15f;
    public static final float TAPER_EXIT_PRESS = 0.35f;
    public static final float TAPER_EXIT_POW = 1.45f;
    public static final int TAPER_NONE = 0;
    public static final int TAPER_ON = 1;
    public static final int TAPER_START = 2;
    public static final int TAPER_END = 4;
    public static final int TAPER_FULL = 7;
    /** tp 位：铅笔 / 颗粒纹理笔（1.11.0）。 */
    public static final int TP_PENCIL = 8;

    public static final int TYPE_PEN = 0;
    public static final int TYPE_HL = 1;
    /** 文本对象（识别替换后生成）：pts = {x, y, 字号}，x/y 是 drawText 的基线锚点，text 存文字内容。 */
    public static final int TYPE_TEXT = 2;
    /** 图片对象（1.11.0）：pts = {中心x, 中心y, 宽}，text 存 media 文件名，rot 绕中心旋转，高按位图宽高比。 */
    public static final int TYPE_IMAGE = 3;
    /** 识别替换用的手写楷体（霞鹜文楷 Lite，SIL OFL 1.1）。 */
    public static final String TEXT_FONT_ASSET = "fonts/LXGWWenKaiLite-Regular.ttf";

    // 背景纸：点阵 / 横格线 / 空白 + 背景色
    public static final int PAPER_DOT = 0;
    public static final int PAPER_RULED = 1;
    public static final int PAPER_PLAIN = 2;
    public static final int PAPER_GRID = 3;     // 方格
    public static final int PAPER_MI = 4;       // 米字格
    public static final int PAPER_CORNELL = 5;  // 康奈尔（横格 + 左提示栏）
    public static final int PAPER_STAFF = 6;    // 五线谱
    public static final int PAPER_STYLE_MAX = 6;
    public static final String PAPER_DEFAULT = "#f6f1e6";
    /** 常用纸色预设（浅色系，保证墨迹与荧光笔都清晰）。 */
    public static final String[] PAPER_PRESETS = {
            "#f6f1e6", "#fbf7ee", "#fffdf8", "#eef4f1",
            "#faf0ec", "#fbf6de", "#eaf2e3", "#edf2f8"
    };
    public static final String[] PAPER_LABELS = {
            "宣纸", "米白", "纯白", "淡青",
            "淡粉", "淡黄", "护眼绿", "灰蓝"
    };
    public static final float LINE_SPACING = 46f;
    public static final float LINE_MIN_SCREEN_DP = 9f;
    public static final int LINE_COLOR_LIGHT = 0x385b5448;
    public static final int LINE_COLOR_DARK = 0x40ffffff;

    // 纸面 / 点阵 / 缩放
    public static final float DOT_SPACING = 28f;
    public static final int DOT_COLOR = 0x33483a26;
    public static final int DOT_COLOR_DARK = 0x44ffffff;
    public static final float DOT_MIN_SCREEN_DP = 8.5f;
    public static final float DOT_R_MIN = 0.8f;
    public static final float DOT_R_MAX = 1.5f;
    public static final float ZOOM_MIN = 0.15f;
    public static final float ZOOM_MAX = 6f;

    // 采样与手势阈值（dp）
    public static final float SAMPLE_MIN_DP = 0.35f;
    public static final float CLOSE_MIN_PTS = 8;
    public static final float CLOSE_MIN_BOX_DP = 48f;
    public static final float CLOSE_PERIM_DP = 150f;
    public static final float CLOSE_NEAR_DP = 26f;
    public static final int CLOSE_HOLD_MS = 520;
    public static final int CLOSE_RING_MS = 55;
    public static final float CLOSE_MOVE_CANCEL_DP = 14f;
    public static final int CLOSE_COOLDOWN_MS = 120;

    public static final int DBL_TAP_MS = 360;
    public static final float DBL_TAP_DP = 28f;
    public static final float SEL_DRAG_DP = 3f;
    public static final float LASSO_TAP_MOVE_DP = 6f;
    public static final int LASSO_TAP_MS = 240;
    public static final float PAN_DP = 5f;
    public static final float PINCH_DP = 8f;
    public static final int TWO_TAP_MS = 380;

    public static final float COPY_OFFSET = 22f;
    public static final int HISTORY_MAX = 50;

    public static final float EXPORT_PAD = 40f;
    public static final float EXPORT_MAX_PX = 3600f;

    public static final float PEN_P_MIN = 0.02f;

    // ---------- id 生成 ----------
    private static final AtomicLong ID_SEQ = new AtomicLong(System.currentTimeMillis() * 1000L);

    public static long newId() {
        return ID_SEQ.incrementAndGet();
    }

    // ---------- 笔迹 ----------
    public static final class Stroke {
        public long id;
        public int type;     // 0 笔 / 1 荧光笔
        public int color;    // ARGB
        public int size;     // 0..2
        public int tp;       // 位掩码：1 笔锋开, 2 起笔收细, 4 收笔收细
        public float[] pts;  // x, y, p 三元组（世界坐标 + 0..1 压感）；TYPE_TEXT 时为 {x, y, 字号}
        public int n;        // 点数
        public String text;  // TYPE_TEXT 的文字内容（其余类型为 null）
        /** 文本对象旋转角（弧度，绕锚点 pts[0],pts[1] 顺时针）；其余类型为 0。 */
        public float rot;
        /** 文字层：true = 仅用于检索 / 纯文字稿导出，不绘制、不参与导出包围盒（识别保留手写模式用）。 */
        public boolean hidden;
        /** 基准整宽覆盖（世界单位，1.11.0 无级粗细）；<= 0 表示沿用 size 档位预设（PEN_W / HL_W）。 */
        public float w;

        // 渲染缓存（世界坐标路径；修改笔迹后需 invalidate）
        public transient Path path;
        public transient boolean pathValid;
        public transient float capX0, capY0, capR0, capX1, capY1, capR1;

        public void addPoint(float x, float y, float p) {
            if (pts == null) pts = new float[192];
            int need = (n + 1) * 3;
            if (need > pts.length) {
                float[] grown = new float[Math.max(need, pts.length * 2)];
                System.arraycopy(pts, 0, grown, 0, n * 3);
                pts = grown;
            }
            pts[n * 3] = x;
            pts[n * 3 + 1] = y;
            pts[n * 3 + 2] = p;
            n++;
        }

        public float x(int i) { return pts[i * 3]; }
        public float y(int i) { return pts[i * 3 + 1]; }
        public float p(int i) { return pts[i * 3 + 2]; }

        public Stroke copy() {
            Stroke c = new Stroke();
            c.id = id;
            c.type = type;
            c.color = color;
            c.size = size;
            c.tp = tp;
            c.n = n;
            c.text = text;
            c.rot = rot;
            c.hidden = hidden;
            c.w = w;
            if (pts != null) {
                c.pts = new float[Math.max(3, n * 3)];
                System.arraycopy(pts, 0, c.pts, 0, Math.min(pts.length, n * 3));
            } else {
                c.pts = new float[0];
            }
            return c;
        }
    }

    public static void invalidate(Stroke s) {
        s.path = null;
        s.pathValid = false;
    }

    // ---------- 媒体（图片对象引用的本地文件，存在 filesDir/media/） ----------
    /** 媒体读取钩子：由 NoteStore 实现（按文件名取位图 / 原始字节）。 */
    public interface MediaLoader {
        Bitmap bitmap(String name);
        byte[] bytes(String name);
    }

    private static volatile MediaLoader mediaLoader;

    public static void setMediaLoader(MediaLoader l) {
        mediaLoader = l;
    }

    public static Bitmap mediaBitmap(String name) {
        MediaLoader l = mediaLoader;
        if (l == null || name == null || name.isEmpty()) return null;
        try {
            return l.bitmap(name);
        } catch (Throwable t) {
            return null;
        }
    }

    public static byte[] mediaBytes(String name) {
        MediaLoader l = mediaLoader;
        if (l == null || name == null || name.isEmpty()) return null;
        try {
            return l.bytes(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Paint imagePaint;

    private static Paint imagePaint() {
        if (imagePaint == null) imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        return imagePaint;
    }

    /** 图片对象宽度（世界单位）：pts[2]，缺省 240。 */
    public static float imageWidth(Stroke s) {
        if (s == null || s.pts == null || s.pts.length < 3 || !(s.pts[2] > 1f)) return 240f;
        return s.pts[2];
    }

    /** 图片对象高度：按位图宽高比，位图缺失时按 4:3 占位。 */
    public static float imageHeight(Stroke s) {
        float w = imageWidth(s);
        Bitmap b = s == null ? null : mediaBitmap(s.text);
        if (b != null && b.getWidth() > 0) return w * b.getHeight() / b.getWidth();
        return w * 0.75f;
    }

    /** 图片对象的轴对齐包围盒（已含旋转）[l, t, r, b]。 */
    public static void imageBox(Stroke s, float[] out) {
        if (s == null || s.pts == null || s.pts.length < 3) {
            out[0] = out[1] = out[2] = out[3] = 0f;
            return;
        }
        float cx = s.pts[0], cy = s.pts[1], hw = imageWidth(s) * 0.5f, hh = imageHeight(s) * 0.5f;
        if (s.rot == 0f) {
            out[0] = cx - hw;
            out[1] = cy - hh;
            out[2] = cx + hw;
            out[3] = cy + hh;
            return;
        }
        float cos = (float) Math.cos(s.rot), sin = (float) Math.sin(s.rot);
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE, maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            float dx = (i == 0 || i == 3) ? -hw : hw;
            float dy = i < 2 ? -hh : hh;
            float nx = cx + dx * cos - dy * sin;
            float ny = cy + dx * sin + dy * cos;
            if (nx < minx) minx = nx;
            if (nx > maxx) maxx = nx;
            if (ny < miny) miny = ny;
            if (ny > maxy) maxy = ny;
        }
        out[0] = minx;
        out[1] = miny;
        out[2] = maxx;
        out[3] = maxy;
    }

    /** 点是否落在图片矩形内（已考虑旋转，外扩 pad）。 */
    public static boolean imageHit(Stroke s, float x, float y, float pad) {
        if (s == null || s.pts == null || s.pts.length < 3) return false;
        float cx = s.pts[0], cy = s.pts[1];
        float hw = imageWidth(s) * 0.5f + pad, hh = imageHeight(s) * 0.5f + pad;
        float dx = x - cx, dy = y - cy;
        if (s.rot != 0f) {
            float cos = (float) Math.cos(-s.rot), sin = (float) Math.sin(-s.rot);
            float rx = dx * cos - dy * sin, ry = dx * sin + dy * cos;
            dx = rx;
            dy = ry;
        }
        return dx >= -hw && dx <= hw && dy >= -hh && dy <= hh;
    }

    private static void drawImage(Canvas c, Stroke s) {
        if (s.pts == null || s.pts.length < 3) return;
        float w = imageWidth(s), h = imageHeight(s);
        Bitmap b = mediaBitmap(s.text);
        c.save();
        c.translate(s.pts[0], s.pts[1]);
        if (s.rot != 0f) c.rotate((float) Math.toDegrees(s.rot));
        RectF dst = new RectF(-w * 0.5f, -h * 0.5f, w * 0.5f, h * 0.5f);
        if (b != null) {
            c.drawBitmap(b, null, dst, imagePaint());
        } else {
            // 位图缺失（未随备份带入 / 文件损坏）：画占位框 + 对角叉，仍可移动缩放删除
            Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
            pp.setStyle(Paint.Style.STROKE);
            pp.setStrokeWidth(Math.max(1f, w * 0.012f));
            pp.setColor(0x885a5448);
            c.drawRect(dst, pp);
            c.drawLine(dst.left, dst.top, dst.right, dst.bottom, pp);
            c.drawLine(dst.left, dst.bottom, dst.right, dst.top, pp);
        }
        c.restore();
    }

    // ---------- 铅笔 / 颗粒纹理笔（tp & TP_PENCIL） ----------
    /**
     * 铅笔纹理：先以较淡的半透明底画出笔身，再用确定性伪随机沿笔迹撒细颗粒（横向偏移 + 深浅变化），
     * 不需要位图纹理，缩放不糊、导出（PNG / PDF / 缩略图）与画布一致。
     */
    private static void drawPencil(Canvas c, Stroke s, Paint paint) {
        Path p = pathOf(s);
        // 独立 Paint：画布线程 / 导出线程可能同时绘制，不共用静态实例
        Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
        pp.setStyle(Paint.Style.FILL);
        pp.setColor(paint.getColor());
        pp.setAlpha(150);
        if (s.n == 1) {
            c.drawCircle(s.capX0, s.capY0, s.capR0, pp);
        } else {
            c.drawPath(p, pp);
            c.drawCircle(s.capX0, s.capY0, s.capR0, pp);
            c.drawCircle(s.capX1, s.capY1, s.capR1, pp);
        }
        // 弧长采样撒颗粒
        int n = s.n;
        if (n < 2) return;
        float total = 0f;
        for (int i = 1; i < n; i++) {
            total += dist(s.x(i - 1), s.y(i - 1), s.x(i), s.y(i));
        }
        if (total < 0.5f) return;
        int cnt = (int) (total / 1.35f) + 2;
        if (cnt > 1400) cnt = 1400;
        int seg = 0;
        float acc = 0f;
        long seed = s.id * 0x9E3779B97F4A7C15L ^ 0x5DEECE66DL;
        for (int k = 0; k < cnt; k++) {
            float d = total * (k + 0.5f) / cnt;
            while (seg < n - 2 && acc + dist(s.x(seg), s.y(seg), s.x(seg + 1), s.y(seg + 1)) < d) {
                acc += dist(s.x(seg), s.y(seg), s.x(seg + 1), s.y(seg + 1));
                seg++;
            }
            float x0 = s.x(seg), y0 = s.y(seg), x1 = s.x(seg + 1), y1 = s.y(seg + 1);
            float segLen = dist(x0, y0, x1, y1);
            float t = segLen > 1e-5f ? (d - acc) / segLen : 0f;
            if (t < 0f) t = 0f;
            if (t > 1f) t = 1f;
            float px = x0 + (x1 - x0) * t, py = y0 + (y1 - y0) * t;
            float nx = segLen > 1e-5f ? -(y1 - y0) / segLen : 0f;
            float ny = segLen > 1e-5f ? (x1 - x0) / segLen : 1f;
            float hw = widthAt(s, s.p(seg) + (s.p(seg + 1) - s.p(seg)) * t) * 0.5f;
            long h = seed ^ ((long) k + 1L) * 0xBF58476D1CE4E5B9L;
            h ^= (h >>> 27);
            h *= 0x94D049BB133111EBL;
            h ^= (h >>> 31);
            float u = ((h & 0xFFFF) / 65535f) * 2f - 1f;
            float v = (((h >>> 16) & 0xFFFF) / 65535f);
            float off = u * hw * 1.15f;
            float rad = Math.max(0.25f, hw * (0.16f + 0.34f * v));
            pp.setAlpha((int) (46 + v * 118f));
            c.drawCircle(px + nx * off, py + ny * off, rad, pp);
        }
    }

    // ---------- 手写楷体文本（TYPE_TEXT） ----------
    private static Typeface textTypeface;
    private static Paint textMeasurePaint;

    /** 加载手写楷体（幂等，失败时退回系统衬线体；应用启动时尽早调用）。 */
    public static boolean initTextFont(Context ctx) {
        if (textTypeface != null) return true;
        if (ctx == null) return false;
        synchronized (Ink.class) {
            if (textTypeface != null) return true;
            try {
                Typeface tf = Typeface.createFromAsset(ctx.getApplicationContext().getAssets(), TEXT_FONT_ASSET);
                if (tf != null) {
                    textTypeface = tf;
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    p.setTypeface(tf);
                    textMeasurePaint = p;
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static boolean hasTextFont() {
        return textTypeface != null;
    }

    private static Paint textPaint() {
        Paint p = textMeasurePaint;
        if (p == null) {
            p = new Paint(Paint.ANTI_ALIAS_FLAG);
            textMeasurePaint = p;
        }
        p.setTypeface(textTypeface != null ? textTypeface : Typeface.SERIF);
        return p;
    }

    /** TYPE_TEXT 的字号（pts[2]）。 */
    public static float textSizeOf(Stroke s) {
        if (s == null || s.pts == null || s.n < 1 || s.pts.length < 3) return 24f;
        float fs = s.pts[2];
        return fs > 1f ? fs : 24f;
    }

    /** TYPE_TEXT 的墨迹包围盒 [l, t, r, b]（世界坐标，已考虑旋转角）；空文本返回 0 框。 */
    public static void textBox(Stroke s, float[] out) {
        out[0] = out[1] = out[2] = out[3] = 0f;
        if (s == null || s.text == null || s.text.isEmpty() || s.pts == null || s.n < 1 || s.pts.length < 3) return;
        float fs = textSizeOf(s);
        Paint p = textPaint();
        p.setTextSize(fs);
        float x = s.pts[0], y = s.pts[1];
        float l, t, r, b;
        Rect rc = new Rect();
        p.getTextBounds(s.text, 0, s.text.length(), rc);
        if (rc.width() <= 0 || rc.height() <= 0) {
            float w = p.measureText(s.text);
            Paint.FontMetrics fm = p.getFontMetrics();
            l = x; t = y + fm.ascent; r = x + w; b = y + fm.descent;
        } else {
            l = x + rc.left; t = y + rc.top; r = x + rc.right; b = y + rc.bottom;
        }
        if (s.rot != 0f) {
            float cos = (float) Math.cos(s.rot), sin = (float) Math.sin(s.rot);
            float[] cx = {l, r, r, l};
            float[] cy = {t, t, b, b};
            float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE, maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                float dx = cx[i] - x, dy = cy[i] - y;
                float nx = x + dx * cos - dy * sin;
                float ny = y + dx * sin + dy * cos;
                if (nx < minx) minx = nx;
                if (nx > maxx) maxx = nx;
                if (ny < miny) miny = ny;
                if (ny > maxy) maxy = ny;
            }
            out[0] = minx; out[1] = miny; out[2] = maxx; out[3] = maxy;
            return;
        }
        out[0] = l;
        out[1] = t;
        out[2] = r;
        out[3] = b;
    }

    /**
     * 生成一个 TYPE_TEXT 文本对象：让字形墨迹框落在 (left, top, left+boxW, top+boxH) 内。
     * 字号按「高度贴合」取，字太宽时按宽度上限收一点并保持垂直居中；不能识别时也要给出合理锚点。
     */
    public static Stroke makeTextStroke(String text, float left, float top, float boxW, float boxH, int color) {
        Stroke s = new Stroke();
        s.id = newId();
        s.type = TYPE_TEXT;
        s.color = color | 0xFF000000;
        s.tp = 0;
        s.size = 0;
        s.text = text == null ? "" : text;
        if (boxW < 1f) boxW = 1f;
        if (boxH < 1f) boxH = 1f;
        Paint p = textPaint();
        p.setTextSize(100f);
        Rect r = new Rect();
        p.getTextBounds(s.text, 0, s.text.length(), r);
        float h100 = r.height() > 0 ? r.height() : 80f;
        float w100 = r.width() > 0 ? r.width() : Math.max(1f, p.measureText(s.text));
        float fs = 100f * boxH / h100;
        float maxFs = 100f * boxW / w100;
        // 宽度不是硬约束：中文手写往往比印刷体宽，最多容忍超出 8%，真太长才缩
        if (fs > maxFs * 1.08f) fs = maxFs * 1.08f;
        if (fs < 6f) fs = 6f;
        float k = fs / 100f;
        float inkH = h100 * k;
        float inkTop = top + (boxH - inkH) * 0.5f;
        float dx = left - r.left * k;
        float baseY = inkTop - r.top * k;
        s.pts = new float[]{dx, baseY, fs};
        s.n = 1;
        return s;
    }

    /**
     * 生成一个 TYPE_TEXT 文本对象，字号由调用方给定（识别替换时按手写笔的粗细换算），
     * 墨迹左边缘落在 left、纵向在 (top, top+boxH) 内居中。
     */
    public static Stroke makeTextStrokeSized(String text, float left, float top, float boxW, float boxH,
                                             float fs, int color) {
        Stroke s = new Stroke();
        s.id = newId();
        s.type = TYPE_TEXT;
        s.color = color | 0xFF000000;
        s.tp = 0;
        s.size = 0;
        s.text = text == null ? "" : text;
        if (!(fs > 1f)) fs = 24f;
        if (boxH < 1f) boxH = 1f;
        Paint p = textPaint();
        p.setTextSize(fs);
        Rect r = new Rect();
        p.getTextBounds(s.text, 0, s.text.length(), r);
        float inkH = r.height() > 0 ? r.height() : fs * 0.8f;
        float inkTop = top + (boxH - inkH) * 0.5f;
        float dx = left - r.left;
        float baseY = inkTop - r.top;
        s.pts = new float[]{dx, baseY, fs};
        s.n = 1;
        return s;
    }

    /**
     * 按已有文本对象的字号与基线生成新文本对象：让「识别完一句后在后面接着写」的新字
     * 与前面的字同字号、同一条基线（不随这次手写的大小 / 高低浮动）。墨迹左边缘落在 left。
     */
    public static Stroke makeTextStrokeAligned(String text, float left, float baseY, float fs, int color) {
        Stroke s = new Stroke();
        s.id = newId();
        s.type = TYPE_TEXT;
        s.color = color | 0xFF000000;
        s.tp = 0;
        s.size = 0;
        s.text = text == null ? "" : text;
        if (!(fs > 1f)) fs = 24f;
        Paint p = textPaint();
        p.setTextSize(fs);
        Rect r = new Rect();
        p.getTextBounds(s.text, 0, s.text.length(), r);
        s.pts = new float[]{left - r.left, baseY, fs};
        s.n = 1;
        return s;
    }

    /** 修改文本对象内容（空串由调用方决定是否删除对象）；改完需 invalidate。 */
    public static void setStrokeText(Stroke s, String text) {
        if (s == null) return;
        s.text = text == null ? "" : text;
        invalidate(s);
    }

    /** 给定字号下这段文字的排版宽度（advance，drawText 起笔到下一个字起笔的距离）。 */
    public static float textAdvance(String text, float fs) {
        if (text == null || text.isEmpty()) return 0f;
        Paint p = textPaint();
        p.setTextSize(fs > 1f ? fs : 24f);
        return p.measureText(text);
    }

    /** 把 right 接在 left 后面；两个 ASCII 字母/数字相邻时补一个空格（拼接已有文字对象用）。 */
    public static String concatText(String left, String right) {
        String a = left == null ? "" : left;
        String b = right == null ? "" : right;
        if (a.length() > 0 && b.length() > 0 && asciiAlnum(a.charAt(a.length() - 1)) && asciiAlnum(b.charAt(0))) {
            return a + " " + b;
        }
        return a + b;
    }

    private static boolean asciiAlnum(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /**
     * 把全部文本对象（识别替换 / 手动编辑后的楷体文字）整理成纯文字稿：
     * 按基线 y 分行（基线差 ≤ 0.55 字号视为同一行），行内按 x 从左到右拼接，行间用 \n 分隔。
     * 中英文混排时，两个 ASCII 字母/数字相邻处补一个空格；没有文本对象返回空串。
     */
    public static String plainText(List<Stroke> strokes) {
        if (strokes == null || strokes.isEmpty()) return "";
        final ArrayList<Stroke> ts = new ArrayList<>();
        for (Stroke s : strokes) {
            if (s != null && s.type == TYPE_TEXT && s.text != null && !s.text.trim().isEmpty()
                    && s.pts != null && s.n >= 1 && s.pts.length >= 3) ts.add(s);
        }
        if (ts.isEmpty()) return "";
        Collections.sort(ts, new Comparator<Stroke>() {
            @Override
            public int compare(Stroke a, Stroke b) {
                return Float.compare(a.pts[1], b.pts[1]);
            }
        });
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < ts.size()) {
            Stroke first = ts.get(i);
            float refY = first.pts[1];
            float refFs = textSizeOf(first);
            ArrayList<Stroke> line = new ArrayList<>();
            int j = i;
            while (j < ts.size()) {
                Stroke s = ts.get(j);
                float fs = Math.max(refFs, textSizeOf(s));
                if (s.pts[1] - refY > fs * 0.55f) break;
                line.add(s);
                j++;
            }
            Collections.sort(line, new Comparator<Stroke>() {
                @Override
                public int compare(Stroke a, Stroke b) {
                    return Float.compare(a.pts[0], b.pts[0]);
                }
            });
            if (out.length() > 0) out.append('\n');
            StringBuilder lb = new StringBuilder();
            for (Stroke s : line) {
                String t = s.text.trim();
                if (t.isEmpty()) continue;
                if (lb.length() > 0 && asciiAlnum(lb.charAt(lb.length() - 1)) && asciiAlnum(t.charAt(0))) {
                    lb.append(' ');
                }
                lb.append(t);
            }
            out.append(lb);
            i = j;
        }
        return out.toString();
    }

    // ---------- 颜色工具 ----------
    public static int clampSize(int s) {
        if (s < 0) return 0;
        if (s > 2) return 2;
        return s;
    }

    public static int parseColor(String hex) {
        if (hex == null) return 0xFF1F1E1B;
        String h = hex.trim();
        if (h.startsWith("#")) h = h.substring(1);
        try {
            if (h.length() == 6) return 0xFF000000 | Integer.parseInt(h, 16);
            if (h.length() == 8) return (int) Long.parseLong(h, 16);
            if (h.length() == 3) {
                int r = Integer.parseInt(h.substring(0, 1), 16);
                int g = Integer.parseInt(h.substring(1, 2), 16);
                int b = Integer.parseInt(h.substring(2, 3), 16);
                return 0xFF000000 | ((r * 17) << 16) | ((g * 17) << 8) | (b * 17);
            }
        } catch (NumberFormatException ignored) {
        }
        return 0xFF1F1E1B;
    }

    public static String toHex(int color) {
        return String.format(Locale.US, "#%06x", color & 0xFFFFFF);
    }

    public static boolean isValidHex(String s) {
        if (s == null) return false;
        String h = s.trim();
        if (h.startsWith("#")) h = h.substring(1);
        if (h.length() != 6) return false;
        for (int i = 0; i < 6; i++) {
            char c = h.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    public static String normalizeHex(String s) {
        String h = s == null ? "" : s.trim();
        if (h.startsWith("#")) h = h.substring(1);
        return "#" + h.toLowerCase(Locale.US);
    }

    public static int clampPaperStyle(int s) {
        if (s >= PAPER_DOT && s <= PAPER_STYLE_MAX) return s;
        return PAPER_DOT;
    }

    /** 背景色字符串归一化：非法值回退为默认宣纸色。 */
    public static String normPaperColor(String hex) {
        if (!isValidHex(hex)) return PAPER_DEFAULT;
        return normalizeHex(hex);
    }

    /** 背景色 ARGB（不透明）。 */
    public static int paperArgb(String hex) {
        return parseColor(normPaperColor(hex)) | 0xFF000000;
    }

    public static boolean isDarkPaper(int bg) {
        int r = (bg >> 16) & 0xFF, g = (bg >> 8) & 0xFF, b = bg & 0xFF;
        double lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0;
        return lum < 0.46;
    }

    private static int ch(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    /** 纸面顶部色（略亮于底色）；默认宣纸保持原有渐变观感。 */
    public static int paperTopColor(int bg) {
        if ((bg & 0xFFFFFF) == 0xF6F1E6) return 0xFFFAF7EF;
        int r = (bg >> 16) & 0xFF, g = (bg >> 8) & 0xFF, b = bg & 0xFF;
        return 0xFF000000 | (ch(Math.round(r + (255 - r) * 0.36f)) << 16)
                | (ch(Math.round(g + (255 - g) * 0.36f)) << 8)
                | ch(Math.round(b + (255 - b) * 0.36f));
    }

    /** 纸面底部色（略暗于底色）。 */
    public static int paperBottomColor(int bg) {
        if ((bg & 0xFFFFFF) == 0xF6F1E6) return 0xFFEFE8DA;
        int r = (bg >> 16) & 0xFF, g = (bg >> 8) & 0xFF, b = bg & 0xFF;
        return 0xFF000000 | (ch(Math.round(r * 0.965f)) << 16)
                | (ch(Math.round(g * 0.965f)) << 8)
                | ch(Math.round(b * 0.965f));
    }

    /** 点阵点在当前纸色上的颜色。 */
    public static int paperDotColor(int bg) {
        return isDarkPaper(bg) ? DOT_COLOR_DARK : DOT_COLOR;
    }

    /** 横格线在当前纸色上的颜色。 */
    public static int paperLineColor(int bg) {
        return isDarkPaper(bg) ? LINE_COLOR_DARK : LINE_COLOR_LIGHT;
    }

    public static String argbHex(int argb) {
        return String.format(Locale.US, "#%06x", argb & 0xFFFFFF);
    }

    public static String argbHexAlpha(int argb) {
        return String.format(Locale.US, "#%02x%02x%02x%02x", (argb >>> 24) & 0xFF,
                (argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF);
    }

    public static String hexWithAlpha(int rgb, float alpha) {
        int a = ch(Math.round(alpha * 255f));
        return String.format(Locale.US, "#%02x%02x%02x%02x", a,
                (rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
    }

    /** 颜色中文名（预设与常用扩展色），未知返回大写 HEX。 */
    public static String colorLabel(String hex) {
        String h = normalizeHex(hex);
        if ("#1f1e1b".equals(h) || "#4a463f".equals(h)) return "黑";
        if ("#c8432b".equals(h) || "#ff8272".equals(h)) return "红";
        if ("#27486b".equals(h) || "#57b6ec".equals(h)) return "蓝";
        if ("#4c8a52".equals(h) || "#8fe07a".equals(h)) return "绿";
        if ("#d9a521".equals(h) || "#ffd84d".equals(h)) return "黄";
        // 旧版预设色名（兼容历史手稿）
        if ("#ff9dbb".equals(h)) return "樱粉";
        if ("#5b544a".equals(h)) return "墨灰";
        if ("#e07a3f".equals(h)) return "橘红";
        if ("#1e7f78".equals(h)) return "青";
        if ("#5b4b9a".equals(h)) return "紫";
        if ("#b24a7a".equals(h)) return "玫红";
        if ("#8b5e3c".equals(h)) return "棕";
        if ("#2f6fb2".equals(h)) return "天蓝";
        return h.toUpperCase(Locale.US);
    }

    /** 某种笔的预设色板（5 色：黑红蓝绿黄）；自定义色单独保存为 custom。 */
    public static String[] palette(boolean pen) {
        String[] presets = pen ? PEN_COLORS : HL_COLORS;
        return presets.clone();
    }

    /** 同一种笔色板里的「上一个颜色」（循环）；当前色不在色板（自定义色）时回到最后一个预设色。 */
    public static String prevPaletteColor(boolean pen, String cur) {
        String[] all = palette(pen);
        String[] presets = pen ? PEN_COLORS : HL_COLORS;
        String c = cur == null ? "" : cur.trim();
        int idx = -1;
        for (int i = 0; i < all.length; i++) {
            if (all[i].equalsIgnoreCase(c)) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return presets[presets.length - 1];
        return all[(idx - 1 + all.length) % all.length];
    }

    // ---------- 宽度公式 ----------
    /** 当前点画笔半径/半宽计算用：返回整宽。 */
    public static float widthAt(int type, int size, float p) {
        return widthAt(type, size, 0f, p);
    }

    /** 整宽（带无级粗细覆盖 ow：>0.5 时覆盖 size 档位预设）。 */
    public static float widthAt(int type, int size, float ow, float p) {
        if (type == TYPE_HL) return ow > 0.5f ? ow : HL_W[clampSize(size)];
        float base = ow > 0.5f ? ow : PEN_W[clampSize(size)];
        return base * pressureGain(clampP(p));
    }

    /** 按笔迹自身（含 s.w 无级粗细）求整宽。 */
    public static float widthAt(Stroke s, float p) {
        return widthAt(s.type, s.size, s.w, p);
    }

    /** 压感→宽度增益：p=0 约 0.22 倍、p=1 约 1.14 倍，中段线性放大压感差异。 */
    public static float pressureGain(float p) {
        float pp = clampP(p);
        return 0.22f + 0.92f * (float) Math.pow(pp, 1.18f);
    }

    public static float clampP(float p) {
        if (p < PEN_P_MIN) return PEN_P_MIN;
        if (p > 1f) return 1f;
        return p;
    }

    // ---------- 路径构建（变宽多边形 + 端帽） ----------
    /**
     * 把点序列构建成变宽多边形路径（世界坐标）。端帽（圆）信息写入 caps[6] = {x0,y0,r0,x1,y1,r1}。
     * 单点笔画：out 为空路径，仅 caps 有值。
     */
    /** 计算每个点的半宽（世界单位，含压感与收锋），写入 out（长度 >= n）。 */
    public static void halfWidths(float[] pts, int n, int type, int size, int tp, float[] out) {
        halfWidths(pts, n, type, size, 0f, tp, out);
    }

    /** 计算每个点的半宽（世界单位，含压感与收锋）；ow > 0.5 时用无级粗细覆盖档位预设。 */
    public static void halfWidths(float[] pts, int n, int type, int size, float ow, int tp, float[] out) {
        if (n <= 0 || pts == null || out == null) return;
        if (type == TYPE_HL) {
            float hw = (ow > 0.5f ? ow : HL_W[clampSize(size)]) * 0.5f;
            for (int i = 0; i < n; i++) out[i] = hw;
        } else {
            float base = ow > 0.5f ? ow : PEN_W[clampSize(size)];
            for (int i = 0; i < n; i++) {
                out[i] = base * pressureGain(pts[i * 3 + 2]) * 0.5f;
            }
            // 轻量 1-2-1 平滑，压掉压力采样噪点但不抹平有意的提按变化
            if (n >= 3) {
                float prevOld = out[0];
                for (int i = 1; i < n - 1; i++) {
                    float curOld = out[i];
                    out[i] = 0.25f * prevOld + 0.5f * curOld + 0.25f * out[i + 1];
                    prevOld = curOld;
                }
            }
            if ((tp & TAPER_ON) != 0 && n > 1) {
                float[] cum = new float[n];
                float total = 0f;
                for (int i = 1; i < n; i++) {
                    float dx = pts[i * 3] - pts[(i - 1) * 3];
                    float dy = pts[i * 3 + 1] - pts[(i - 1) * 3 + 1];
                    total += (float) Math.sqrt(dx * dx + dy * dy);
                    cum[i] = total;
                }
                // 点按 / 极短笔画不套笔锋，避免把顿点压成细针
                if (total > 0.001f && total > base * 1.6f) {
                    // 起笔短促（几乎保持压力宽度，仅轻收一下），收笔出锋（约 26% 长度上限），不再对称夹细两端
                    float startLen = Math.min(total * 0.10f, base * 0.9f + 1.5f);
                    float endLen = Math.min(total * 0.26f, base * 2.2f + 5f);
                    float p0 = clampP(pts[2]);
                    float p1 = clampP(pts[(n - 1) * 3 + 2]);
                    float sLo = TAPER_ENTRY_MIN + TAPER_ENTRY_PRESS * p0;
                    float eLo = TAPER_EXIT_MIN + TAPER_EXIT_PRESS * p1;
                    for (int i = 0; i < n; i++) {
                        float ds = cum[i];
                        float de = total - ds;
                        float f = 1f;
                        if ((tp & TAPER_START) != 0 && ds < startLen) {
                            float u = ds / startLen;
                            f *= sLo + (1f - sLo) * (float) Math.pow(u, TAPER_ENTRY_POW);
                        }
                        if ((tp & TAPER_END) != 0 && de < endLen) {
                            float u = de / endLen;
                            f *= eLo + (1f - eLo) * (1f - (float) Math.pow(1f - u, TAPER_EXIT_POW));
                        }
                        out[i] *= f;
                    }
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (out[i] < 0.2f) out[i] = 0.2f;
        }
    }

    /**
     * 生成变宽轮廓所需的采样：把稀疏采样点按弧长细分成较密的点（步长约 1.8 世界单位，上限 600 点），
     * 并带入每点的半宽；返回 {xs, ys, halfWidths}。荧光笔与单点走原始点。
     * caps（长度 6）写入首尾端帽的 {x0,y0,r0,x1,y1,r1}，半径取原始首尾点半宽。
     */
    private static float[][] ribbon(float[] pts, int n, int type, int size, int tp, float[] caps) {
        return ribbon(pts, n, type, size, 0f, tp, caps);
    }

    private static float[][] ribbon(float[] pts, int n, int type, int size, float ow, int tp, float[] caps) {
        float[] w = new float[n];
        halfWidths(pts, n, type, size, ow, tp, w);
        if (caps != null) {
            caps[0] = pts[0];
            caps[1] = pts[1];
            caps[2] = w[0];
            caps[3] = pts[(n - 1) * 3];
            caps[4] = pts[(n - 1) * 3 + 1];
            caps[5] = w[n - 1];
        }
        if (n == 1) {
            return new float[][]{
                    new float[]{pts[0]}, new float[]{pts[1]}, new float[]{w[0]}
            };
        }
        if (type == TYPE_HL) {
            float[] xs = new float[n];
            float[] ys = new float[n];
            for (int i = 0; i < n; i++) {
                xs[i] = pts[i * 3];
                ys[i] = pts[i * 3 + 1];
            }
            return new float[][]{xs, ys, w};
        }
        float[] cum = new float[n];
        float total = 0f;
        for (int i = 1; i < n; i++) {
            float dx = pts[i * 3] - pts[(i - 1) * 3];
            float dy = pts[i * 3 + 1] - pts[(i - 1) * 3 + 1];
            total += (float) Math.sqrt(dx * dx + dy * dy);
            cum[i] = total;
        }
        int m = n;
        if (total > 0.0001f) {
            int want = (int) Math.ceil(total / 1.8f) + 1;
            if (want > m) m = want;
            if (m > 600 && n <= 600) m = 600;
        }
        if (m <= n) {
            float[] xs = new float[n];
            float[] ys = new float[n];
            for (int i = 0; i < n; i++) {
                xs[i] = pts[i * 3];
                ys[i] = pts[i * 3 + 1];
            }
            return new float[][]{xs, ys, w};
        }
        float[] xs = new float[m];
        float[] ys = new float[m];
        float[] hw = new float[m];
        int seg = 0;
        for (int k = 0; k < m; k++) {
            float dist = total * k / (float) (m - 1);
            while (seg < n - 2 && cum[seg + 1] < dist) seg++;
            float segLen = cum[seg + 1] - cum[seg];
            float t = segLen > 1e-6f ? (dist - cum[seg]) / segLen : 0f;
            if (t < 0f) t = 0f;
            if (t > 1f) t = 1f;
            xs[k] = pts[seg * 3] + (pts[(seg + 1) * 3] - pts[seg * 3]) * t;
            ys[k] = pts[seg * 3 + 1] + (pts[(seg + 1) * 3 + 1] - pts[seg * 3 + 1]) * t;
            hw[k] = w[seg] + (w[seg + 1] - w[seg]) * t;
        }
        return new float[][]{xs, ys, hw};
    }

    public static void buildPath(Path out, float[] pts, int n, int type, int size, int tp, float[] caps) {
        buildPath(out, pts, n, type, size, 0f, tp, caps);
    }

    public static void buildPath(Path out, float[] pts, int n, int type, int size, float ow, int tp, float[] caps) {
        out.rewind();
        if (n <= 0 || pts == null) {
            if (caps != null) {
                for (int i = 0; i < 6; i++) caps[i] = 0f;
            }
            return;
        }
        float[][] d = ribbon(pts, n, type, size, ow, tp, caps);
        if (n == 1) return;
        float[] xs = d[0];
        float[] ys = d[1];
        float[] w = d[2];
        int m = xs.length;
        float[] lx = new float[m];
        float[] ly = new float[m];
        float[] rx = new float[m];
        float[] ry = new float[m];
        for (int i = 0; i < m; i++) {
            float x = xs[i];
            float y = ys[i];
            int i0 = Math.max(0, i - 1);
            int i1 = Math.min(m - 1, i + 1);
            float dx = xs[i1] - xs[i0];
            float dy = ys[i1] - ys[i0];
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len < 1e-6f) {
                dx = 1f;
                dy = 0f;
                len = 1f;
            }
            float nx = -dy / len;
            float ny = dx / len;
            lx[i] = x + nx * w[i];
            ly[i] = y + ny * w[i];
            rx[i] = x - nx * w[i];
            ry[i] = y - ny * w[i];
        }
        out.moveTo(lx[0], ly[0]);
        for (int i = 1; i < m; i++) out.lineTo(lx[i], ly[i]);
        for (int i = m - 1; i >= 0; i--) out.lineTo(rx[i], ry[i]);
        out.close();
    }

    /** 取（或构建并缓存）笔画的渲染路径。 */
    public static Path pathOf(Stroke s) {
        if (s.pathValid && s.path != null) return s.path;
        Path p = new Path();
        float[] caps = new float[6];
        buildPath(p, s.pts, s.n, s.type, s.size, s.w, s.tp, caps);
        s.path = p;
        s.capX0 = caps[0];
        s.capY0 = caps[1];
        s.capR0 = caps[2];
        s.capX1 = caps[3];
        s.capY1 = caps[4];
        s.capR1 = caps[5];
        s.pathValid = true;
        return p;
    }

    /** 在已设定好坐标变换的画布上绘制一笔（paint 需为 FILL 且颜色已设）。 */
    public static void drawStroke(Canvas c, Stroke s, Paint paint) {
        paint.setStyle(Paint.Style.FILL);
        if (s.type == TYPE_IMAGE) {
            if (s.hidden) return;
            drawImage(c, s);
            return;
        }
        if (s.type == TYPE_TEXT) {
            if (s.hidden || s.text == null || s.text.isEmpty() || s.pts == null || s.n < 1 || s.pts.length < 3) return;
            paint.setTypeface(textTypeface != null ? textTypeface : Typeface.SERIF);
            paint.setTextSize(textSizeOf(s));
            paint.setAntiAlias(true);
            if (s.rot != 0f) {
                c.save();
                c.rotate((float) Math.toDegrees(s.rot), s.pts[0], s.pts[1]);
                c.drawText(s.text, s.pts[0], s.pts[1], paint);
                c.restore();
            } else {
                c.drawText(s.text, s.pts[0], s.pts[1], paint);
            }
            return;
        }
        if (s.n <= 0) return;
        if (s.type == TYPE_PEN && (s.tp & TP_PENCIL) != 0) {
            drawPencil(c, s, paint);
            return;
        }
        Path p = pathOf(s);
        if (s.n == 1) {
            c.drawCircle(s.capX0, s.capY0, s.capR0, paint);
            return;
        }
        c.drawPath(p, paint);
        c.drawCircle(s.capX0, s.capY0, s.capR0, paint);
        c.drawCircle(s.capX1, s.capY1, s.capR1, paint);
    }

    // ---------- SVG 矢量导出 ----------
    private static String svgN(float v) {
        double r = Math.round(v * 100.0) / 100.0;
        if (r == Math.rint(r)) return Long.toString((long) r);
        String s = String.format(Locale.US, "%.2f", r);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String xmlEscape(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&apos;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    /**
     * 一笔的 SVG path d（世界坐标，变宽多边形轮廓），与 buildPath 几何完全一致。
     * 单点等无法构成轮廓时返回 null（改用圆点表达）。
     */
    public static String svgPathData(float[] pts, int n, int type, int size, int tp) {
        return svgPathData(pts, n, type, size, 0f, tp);
    }

    public static String svgPathData(float[] pts, int n, int type, int size, float ow, int tp) {
        if (n < 2 || pts == null) return null;
        float[][] d = ribbon(pts, n, type, size, ow, tp, null);
        float[] xs = d[0];
        float[] ys = d[1];
        float[] w = d[2];
        int m = xs.length;
        float[] lx = new float[m];
        float[] ly = new float[m];
        float[] rx = new float[m];
        float[] ry = new float[m];
        for (int i = 0; i < m; i++) {
            float x = xs[i];
            float y = ys[i];
            int i0 = Math.max(0, i - 1);
            int i1 = Math.min(m - 1, i + 1);
            float dx = xs[i1] - xs[i0];
            float dy = ys[i1] - ys[i0];
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len < 1e-6f) {
                dx = 1f;
                dy = 0f;
                len = 1f;
            }
            float nx = -dy / len;
            float ny = dx / len;
            lx[i] = x + nx * w[i];
            ly[i] = y + ny * w[i];
            rx[i] = x - nx * w[i];
            ry[i] = y - ny * w[i];
        }
        StringBuilder sb = new StringBuilder(m * 24 + 16);
        sb.append('M').append(svgN(lx[0])).append(' ').append(svgN(ly[0]));
        for (int i = 1; i < m; i++) sb.append('L').append(svgN(lx[i])).append(' ').append(svgN(ly[i]));
        for (int i = m - 1; i >= 0; i--) sb.append('L').append(svgN(rx[i])).append(' ').append(svgN(ry[i]));
        sb.append('Z');
        return sb.toString();
    }

    /** 把一笔写成 SVG 元素（轮廓 path + 两端圆帽；单点笔迹写成 circle）。 */
    private static void appendSvgStroke(StringBuilder sb, Stroke s) {
        if (s == null || s.n <= 0 || s.pts == null) return;
        String col = toHex(s.color);
        boolean pencil = s.type == TYPE_PEN && (s.tp & TP_PENCIL) != 0;
        String op = pencil ? " fill-opacity=\"0.62\"" : "";
        float[] w = new float[s.n];
        halfWidths(s.pts, s.n, s.type, s.size, s.w, s.tp, w);
        if (s.n == 1) {
            sb.append("<circle cx=\"").append(svgN(s.pts[0])).append("\" cy=\"").append(svgN(s.pts[1]))
                    .append("\" r=\"").append(svgN(w[0])).append("\" fill=\"").append(col).append("\"").append(op).append("/>\n");
            return;
        }
        String d = svgPathData(s.pts, s.n, s.type, s.size, s.w, s.tp);
        if (d != null) {
            sb.append("<path d=\"").append(d).append("\" fill=\"").append(col).append("\"").append(op).append("/>\n");
        }
        sb.append("<circle cx=\"").append(svgN(s.pts[0])).append("\" cy=\"").append(svgN(s.pts[1]))
                .append("\" r=\"").append(svgN(w[0])).append("\" fill=\"").append(col).append("\"").append(op).append("/>\n");
        int li = (s.n - 1) * 3;
        sb.append("<circle cx=\"").append(svgN(s.pts[li])).append("\" cy=\"").append(svgN(s.pts[li + 1]))
                .append("\" r=\"").append(svgN(w[s.n - 1])).append("\" fill=\"").append(col).append("\"").append(op).append("/>\n");
    }

    private static String mediaMime(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        return "image/png";
    }

    /** 图片对象的 SVG 表达：位图以 base64 data URI 内嵌，按图片框平移 + 旋转。 */
    private static void appendSvgImage(StringBuilder sb, Stroke s) {
        if (s.pts == null || s.pts.length < 3) return;
        byte[] data = mediaBytes(s.text);
        if (data == null || data.length == 0) return;
        float w = imageWidth(s), h = imageHeight(s);
        sb.append("<image x=\"").append(svgN(-w * 0.5f)).append("\" y=\"").append(svgN(-h * 0.5f))
                .append("\" width=\"").append(svgN(w)).append("\" height=\"").append(svgN(h))
                .append("\" preserveAspectRatio=\"none\" transform=\"translate(").append(svgN(s.pts[0])).append(' ')
                .append(svgN(s.pts[1])).append(')');
        if (s.rot != 0f) sb.append(" rotate(").append(svgN((float) Math.toDegrees(s.rot))).append(')');
        sb.append("\" href=\"data:").append(mediaMime(s.text)).append(";base64,")
                .append(Base64.encodeToString(data, Base64.NO_WRAP)).append("\"/>\n");
    }

    /**
     * 把手稿全部笔迹导出为 SVG 字符串。
     * 矢量：变宽轮廓 + 圆端帽；纸色渐变底 + 点阵图案；荧光笔在下层（正片叠底半透明），墨迹在上层。
     * 画布为笔迹包围盒 + EXPORT_PAD 留白，viewBox 使 1 单位 = 1 世界单位（可任意缩放不失真）。无笔迹返回 null。
     */
    public static String buildSvg(ArrayList<Stroke> strokes, String title) {
        return buildSvg(strokes, title, PAPER_DOT, PAPER_DEFAULT);
    }

    /**
     * 按指定纸面样式（点阵 / 横格线 / 空白）与背景色导出 SVG（按笔迹包围盒 + 留白）。
     */
    public static String buildSvg(ArrayList<Stroke> strokes, String title, int paperStyle, String paperColor) {
        if (strokes == null || strokes.isEmpty()) return null;
        float[] bb = contentBBox(strokes);
        if (bb == null) return null;
        return buildSvgFrame(strokes, title, paperStyle, paperColor,
                bb[0] - EXPORT_PAD, bb[1] - EXPORT_PAD, bb[2] + EXPORT_PAD, bb[3] + EXPORT_PAD);
    }

    /**
     * 按指定世界矩形导出整页 SVG：x0,y0,x1,y1 为世界坐标（装入点阵/横线的对齐坐标），
     * viewBox 使 1 单位 = 1 世界单位（可任意缩放不失真）。无笔迹返回 null。
     */
    public static String buildSvgFrame(ArrayList<Stroke> strokes, String title, int paperStyle, String paperColor,
                                       float x0, float y0, float x1, float y1) {
        if (strokes == null || strokes.isEmpty()) return null;
        final int style = clampPaperStyle(paperStyle);
        final int pbg = paperArgb(paperColor);
        float w = Math.max(1f, x1 - x0);
        float h = Math.max(1f, y1 - y0);
        int kx0 = (int) Math.ceil(x0 / DOT_SPACING);
        int kx1 = (int) Math.floor(x1 / DOT_SPACING);
        int ky0 = (int) Math.ceil(y0 / DOT_SPACING);
        int ky1 = (int) Math.floor(y1 / DOT_SPACING);
        boolean hasDots = style == PAPER_DOT && kx1 >= kx0 && ky1 >= ky0;
        int ly0 = (int) Math.floor(y0 / LINE_SPACING);
        boolean hasLines = style == PAPER_RULED;
        boolean hasTemplate = style == PAPER_GRID || style == PAPER_MI || style == PAPER_CORNELL || style == PAPER_STAFF;
        StringBuilder sb = new StringBuilder(4096 + strokes.size() * 900);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(svgN(w))
                .append("\" height=\"").append(svgN(h)).append("\" viewBox=\"0 0 ")
                .append(svgN(w)).append(' ').append(svgN(h)).append("\">\n");
        if (title != null && !title.trim().isEmpty()) {
            sb.append("<title>").append(xmlEscape(title.trim())).append("</title>\n");
        }
        sb.append("<defs>\n");
        sb.append("<linearGradient id=\"paper\" x1=\"0\" y1=\"0\" x2=\"0\" y2=\"1\">")
                .append("<stop offset=\"0\" stop-color=\"").append(toHex(paperTopColor(pbg))).append("\"/>")
                .append("<stop offset=\"0.55\" stop-color=\"").append(toHex(pbg)).append("\"/>")
                .append("<stop offset=\"1\" stop-color=\"").append(toHex(paperBottomColor(pbg))).append("\"/></linearGradient>\n");
        if (hasDots) {
            sb.append("<pattern id=\"dots\" width=\"").append(svgN(DOT_SPACING)).append("\" height=\"")
                    .append(svgN(DOT_SPACING)).append("\" patternUnits=\"userSpaceOnUse\" x=\"")
                    .append(svgN(kx0 * DOT_SPACING - DOT_SPACING * 0.5f)).append("\" y=\"")
                    .append(svgN(ky0 * DOT_SPACING - DOT_SPACING * 0.5f)).append("\">")
                    .append("<circle cx=\"").append(svgN(DOT_SPACING * 0.5f)).append("\" cy=\"")
                    .append(svgN(DOT_SPACING * 0.5f))
                    .append("\" r=\"1.15\" fill=\"#").append(String.format(Locale.US, "%06x", paperDotColor(pbg) & 0xFFFFFF))
                    .append("\" fill-opacity=\"").append(svgN(((paperDotColor(pbg) >>> 24) & 0xFF) / 255f))
                    .append("\"/></pattern>\n");
        }
        if (hasLines) {
            int lc = paperLineColor(pbg);
            sb.append("<pattern id=\"ruled\" width=\"16\" height=\"").append(svgN(LINE_SPACING))
                    .append("\" patternUnits=\"userSpaceOnUse\" x=\"0\" y=\"").append(svgN(ly0 * LINE_SPACING)).append("\">")
                    .append("<line x1=\"0\" y1=\"").append(svgN(LINE_SPACING)).append("\" x2=\"16\" y2=\"")
                    .append(svgN(LINE_SPACING)).append("\" stroke=\"").append(toHex(lc & 0xFFFFFF))
                    .append("\" stroke-opacity=\"").append(svgN(((lc >>> 24) & 0xFF) / 255f))
                    .append("\" stroke-width=\"1.2\"/></pattern>\n");
        }
        sb.append("</defs>\n");
        sb.append("<g transform=\"translate(").append(svgN(-x0)).append(' ').append(svgN(-y0)).append(")\">\n");
        sb.append("<rect x=\"").append(svgN(x0)).append("\" y=\"").append(svgN(y0))
                .append("\" width=\"").append(svgN(w)).append("\" height=\"").append(svgN(h))
                .append("\" fill=\"url(#paper)\"/>\n");
        if (hasDots) {
            sb.append("<rect x=\"").append(svgN(x0)).append("\" y=\"").append(svgN(y0))
                    .append("\" width=\"").append(svgN(w)).append("\" height=\"").append(svgN(h))
                    .append("\" fill=\"url(#dots)\"/>\n");
        }
        if (hasLines) {
            sb.append("<rect x=\"").append(svgN(x0)).append("\" y=\"").append(svgN(y0))
                    .append("\" width=\"").append(svgN(w)).append("\" height=\"").append(svgN(h))
                    .append("\" fill=\"url(#ruled)\"/>\n");
        }
        if (hasTemplate) {
            String pd = Paper.svgPath(style, x0, y0, x1, y1, 1.2f);
            if (!pd.isEmpty()) {
                int lc = paperLineColor(pbg);
                sb.append("<path d=\"").append(pd).append("\" fill=\"none\" stroke=\"")
                        .append(toHex(lc & 0xFFFFFF)).append("\" stroke-opacity=\"")
                        .append(svgN(((lc >>> 24) & 0xFF) / 255f)).append("\" stroke-width=\"1.05\"/>\n");
            }
        }
        // 荧光笔层（先画，正片叠底 + 半透明）
        sb.append("<g style=\"mix-blend-mode:multiply\" fill-opacity=\"").append(svgN(HL_ALPHA)).append("\">\n");
        for (Stroke s : strokes) {
            if (s != null && !s.hidden && s.type == TYPE_HL) appendSvgStroke(sb, s);
        }
        sb.append("</g>\n");
        // 墨迹层
        sb.append("<g>\n");
        for (Stroke s : strokes) {
            if (s == null || s.hidden) continue;
            if (s.type == TYPE_TEXT) appendSvgText(sb, s);
            else if (s.type == TYPE_IMAGE) appendSvgImage(sb, s);
            else if (s.type != TYPE_HL) appendSvgStroke(sb, s);
        }
        sb.append("</g>\n");
        sb.append("</g>\n</svg>\n");
        return sb.toString();
    }

    /**
     * 文本对象的 SVG 表达：用手写楷体把整行字取成字形轮廓，再把轮廓（含孔洞，nonzero 填充）转成 path，
     * 不依赖查看 SVG 的设备是否装了该字体。
     */
    private static void appendSvgText(StringBuilder sb, Stroke s) {
        if (s.text == null || s.text.isEmpty() || s.pts == null || s.n < 1 || s.pts.length < 3) return;
        try {
            Path p = new Path();
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setTypeface(textTypeface != null ? textTypeface : Typeface.SERIF);
            tp.setTextSize(textSizeOf(s));
            tp.getTextPath(s.text, 0, s.text.length(), s.pts[0], s.pts[1], p);
            float[] approx = p.approximate(0.3f);
            if (approx == null || approx.length < 6) return;
            boolean rotated = s.rot != 0f;
            if (rotated) {
                sb.append("<g transform=\"rotate(").append(svgN((float) Math.toDegrees(s.rot))).append(' ')
                        .append(svgN(s.pts[0])).append(' ').append(svgN(s.pts[1])).append(")\">\n");
            }
            StringBuilder d = new StringBuilder(approx.length * 6);
            float prev = -1f;
            for (int i = 0; i + 2 < approx.length; i += 3) {
                float frac = approx[i];
                float x = approx[i + 1];
                float y = approx[i + 2];
                if (i == 0 || frac <= prev) d.append('M');
                else d.append('L');
                d.append(svgN(x)).append(' ').append(svgN(y));
                prev = frac;
            }
            sb.append("<path d=\"").append(d).append("\" fill=\"#")
                    .append(String.format(Locale.US, "%06x", s.color & 0xFFFFFF))
                    .append("\" fill-rule=\"nonzero\"/>\n");
            if (rotated) sb.append("</g>\n");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把手稿渲染成导出位图：按笔迹包围盒 + EXPORT_PAD 裁切，2× density，长边 ≤ EXPORT_MAX_PX。
     * 背景遵循纸面样式（点阵 / 横格线 / 空白）与背景色。无笔迹返回 null。
     */
    public static Bitmap renderExport(ArrayList<Stroke> strokes, int paperStyle, String paperColor,
                                      float density, boolean powerSave) {
        if (strokes == null || strokes.isEmpty()) return null;
        float[] bb = contentBBox(strokes);
        if (bb == null) return null;
        return renderExportFrame(strokes, paperStyle, paperColor, density, powerSave,
                bb[0] - EXPORT_PAD, bb[1] - EXPORT_PAD, bb[2] + EXPORT_PAD, bb[3] + EXPORT_PAD);
    }

    /**
     * 按指定世界矩形渲染整页导出位图（x0,y0,x1,y1 为世界坐标）：
     * 2× density，长边 ≤ EXPORT_MAX_PX，面积 ≤ 16MP；纸面底纹与荧光正片叠底同画布。
     */
    public static Bitmap renderExportFrame(ArrayList<Stroke> strokes, int paperStyle, String paperColor,
                                           float density, boolean powerSave,
                                           float x0, float y0, float x1, float y1) {
        if (strokes == null || strokes.isEmpty()) return null;
        float bw = Math.max(1f, x1 - x0);
        float bh = Math.max(1f, y1 - y0);
        float s = 2f * density;
        float longEdge = Math.max(bw, bh) * s;
        if (longEdge > EXPORT_MAX_PX) s *= EXPORT_MAX_PX / longEdge;
        int W = Math.max(1, Math.round(bw * s));
        int H = Math.max(1, Math.round(bh * s));
        if ((long) W * H > 16000000L) {
            float f = (float) Math.sqrt(16000000.0 / ((double) W * H));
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
        final int style = clampPaperStyle(paperStyle);
        final int pbg = paperArgb(paperColor);
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0f, 0f, 0f, H,
                new int[]{paperTopColor(pbg), pbg, paperBottomColor(pbg)},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, W, H, bg);

        if (!powerSave && style == PAPER_DOT) {
            Paint dp = new Paint(Paint.ANTI_ALIAS_FLAG);
            dp.setColor(paperDotColor(pbg));
            dp.setStyle(Paint.Style.STROKE);
            dp.setStrokeCap(Paint.Cap.ROUND);
            dp.setStrokeWidth(1.15f * s * 2f);
            int kx0 = (int) Math.ceil(x0 / DOT_SPACING);
            int kx1 = (int) Math.floor(x1 / DOT_SPACING);
            int ky0 = (int) Math.ceil(y0 / DOT_SPACING);
            int ky1 = (int) Math.floor(y1 / DOT_SPACING);
            int cnt = Math.max(0, kx1 - kx0 + 1) * Math.max(0, ky1 - ky0 + 1);
            if (cnt > 0) {
                float[] pts = new float[cnt * 2];
                int idx = 0;
                for (int ky = ky0; ky <= ky1; ky++) {
                    for (int kx = kx0; kx <= kx1; kx++) {
                        pts[idx++] = (kx * DOT_SPACING - x0) * s;
                        pts[idx++] = (ky * DOT_SPACING - y0) * s;
                    }
                }
                c.drawPoints(pts, 0, idx, dp);
            }
        } else if (!powerSave && style == PAPER_RULED) {
            Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
            lp.setColor(paperLineColor(pbg));
            lp.setStyle(Paint.Style.STROKE);
            lp.setStrokeWidth(1.05f * s);
            int ky0 = (int) Math.ceil(y0 / LINE_SPACING);
            int ky1 = (int) Math.floor(y1 / LINE_SPACING);
            for (int ky = ky0; ky <= ky1; ky++) {
                float sy = (ky * LINE_SPACING - y0) * s;
                c.drawLine(0f, sy, W, sy, lp);
            }
        }

        if (!powerSave && (style == PAPER_GRID || style == PAPER_MI || style == PAPER_CORNELL || style == PAPER_STAFF)) {
            float[] seg = Paper.segments(style, x0, y0, x1, y1, 4.5f);
            if (seg.length > 0) {
                Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
                tp.setColor(paperLineColor(pbg));
                tp.setStyle(Paint.Style.STROKE);
                tp.setStrokeWidth(1.05f * s);
                float[] fa = new float[seg.length];
                for (int i = 0; i + 3 < seg.length; i += 4) {
                    fa[i] = (seg[i] - x0) * s;
                    fa[i + 1] = (seg[i + 1] - y0) * s;
                    fa[i + 2] = (seg[i + 2] - x0) * s;
                    fa[i + 3] = (seg[i + 3] - y0) * s;
                }
                c.drawLines(fa, 0, fa.length, tp);
            }
        }

        c.save();
        // 先缩放再平移（平移量是世界单位）：屏幕坐标 = (世界坐标 - (x0,y0)) * s
        c.scale(s, s);
        c.translate(-x0, -y0);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        // 荧光笔（正片叠底 + 半透明）
        p.setColor(0xFFFFFFFF);
        p.setAlpha(Math.round(HL_ALPHA * 255f));
        p.setBlendMode(android.graphics.BlendMode.MULTIPLY);
        for (Stroke st : strokes) {
            if (st == null || st.hidden || st.type != TYPE_HL || st.n <= 0) continue;
            p.setColor(st.color | 0xFF000000);
            p.setAlpha(Math.round(HL_ALPHA * 255f));
            drawStroke(c, st, p);
        }
        // 墨迹（含识别替换后的文本对象）
        p.setBlendMode(android.graphics.BlendMode.SRC_OVER);
        p.setAlpha(255);
        for (Stroke st : strokes) {
            if (st == null || st.hidden || st.type == TYPE_HL || st.n <= 0) continue;
            if (st.type != TYPE_PEN && st.type != TYPE_TEXT && st.type != TYPE_IMAGE) continue;
            p.setColor(st.color | 0xFF000000);
            drawStroke(c, st, p);
        }
        c.restore();
        return bmp;
    }

    // ---------- 几何 ----------
    /** 笔画包围盒（含笔宽半宽），out[4] = {minx, miny, maxx, maxy}。 */
    public static void bboxOf(Stroke s, float[] out) {
        if (s.type == TYPE_TEXT) {
            textBox(s, out);
            return;
        }
        if (s.type == TYPE_IMAGE) {
            imageBox(s, out);
            return;
        }
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        for (int i = 0; i < s.n; i++) {
            float x = s.pts[i * 3];
            float y = s.pts[i * 3 + 1];
            float hw = widthAt(s.type, s.size, s.w, s.pts[i * 3 + 2]) * 0.5f;
            if (x - hw < minx) minx = x - hw;
            if (x + hw > maxx) maxx = x + hw;
            if (y - hw < miny) miny = y - hw;
            if (y + hw > maxy) maxy = y + hw;
        }
        if (s.n == 0) {
            minx = miny = maxx = maxy = 0f;
        }
        out[0] = minx;
        out[1] = miny;
        out[2] = maxx;
        out[3] = maxy;
    }

    /** 点中心包围盒（不含笔宽）。 */
    public static void pointBBox(Stroke s, float[] out) {
        if (s.type == TYPE_TEXT) {
            textBox(s, out);
            return;
        }
        if (s.type == TYPE_IMAGE) {
            imageBox(s, out);
            return;
        }
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        for (int i = 0; i < s.n; i++) {
            float x = s.pts[i * 3];
            float y = s.pts[i * 3 + 1];
            if (x < minx) minx = x;
            if (x > maxx) maxx = x;
            if (y < miny) miny = y;
            if (y > maxy) maxy = y;
        }
        if (s.n == 0) {
            minx = miny = maxx = maxy = 0f;
        }
        out[0] = minx;
        out[1] = miny;
        out[2] = maxx;
        out[3] = maxy;
    }

    /** 全部笔迹（含笔宽）的并集包围盒；空返回 null。 */
    public static float[] contentBBox(List<Stroke> list) {
        if (list == null || list.isEmpty()) return null;
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        float[] b = new float[4];
        boolean any = false;
        for (Stroke s : list) {
            if (s.n <= 0 || s.hidden) continue;
            bboxOf(s, b);
            any = true;
            if (b[0] < minx) minx = b[0];
            if (b[1] < miny) miny = b[1];
            if (b[2] > maxx) maxx = b[2];
            if (b[3] > maxy) maxy = b[3];
        }
        if (!any) return null;
        return new float[]{minx, miny, maxx, maxy};
    }

    /**
     * 生成「整页画布」世界矩形：以全部笔迹包围盒（+EXPORT_PAD）为中心，
     * 至少铺满 minW × minH（世界单位，通常取屏幕在 100% 缩放下的视口尺寸）。
     * 用于没有实时视口的场景（手稿库卡片分享 / 批量导出），避免导出成紧贴笔迹的裁剪图。
     */
    public static float[] pageFrame(List<Stroke> list, float minW, float minH) {
        if (list == null || list.isEmpty()) return null;
        float[] bb = contentBBox(list);
        if (bb == null) return null;
        float x0 = bb[0] - EXPORT_PAD;
        float y0 = bb[1] - EXPORT_PAD;
        float x1 = bb[2] + EXPORT_PAD;
        float y1 = bb[3] + EXPORT_PAD;
        float w = Math.max(Math.max(1f, minW), x1 - x0);
        float h = Math.max(Math.max(1f, minH), y1 - y0);
        float cx = (x0 + x1) * 0.5f;
        float cy = (y0 + y1) * 0.5f;
        return new float[]{cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f};
    }

    /** 一组笔画（或选区）的点中心并集包围盒；空返回 null。 */
    public static float[] pointsBBox(List<Stroke> list, java.util.Set<Long> ids) {
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        boolean any = false;
        float[] b = new float[4];
        for (Stroke s : list) {
            if (ids != null && !ids.contains(s.id)) continue;
            if (s.n <= 0) continue;
            pointBBox(s, b);
            any = true;
            if (b[0] < minx) minx = b[0];
            if (b[1] < miny) miny = b[1];
            if (b[2] > maxx) maxx = b[2];
            if (b[3] > maxy) maxy = b[3];
        }
        if (!any) return null;
        return new float[]{minx, miny, maxx, maxy};
    }

    public static boolean pointInPoly(float x, float y, float[] xs, float[] ys, int m) {
        boolean in = false;
        for (int i = 0, j = m - 1; i < m; j = i++) {
            float xi = xs[i], yi = ys[i], xj = xs[j], yj = ys[j];
            if (((yi > y) != (yj > y)) && (x < (xj - xi) * (y - yi) / (yj - yi) + xi)) {
                in = !in;
            }
        }
        return in;
    }

    /** 套索命中判定：笔迹中心在圈内，或 ≥60% 的点在圈内。 */
    public static boolean hitLasso(Stroke s, float[] xs, float[] ys, int m) {
        if (s.n <= 0 || m < 3) return false;
        if (s.type == TYPE_IMAGE && s.pts != null && s.pts.length >= 3) {
            // 图片：中心或四角任一点落在圈内即命中
            float hw = imageWidth(s) * 0.5f, hh = imageHeight(s) * 0.5f;
            float cos = (float) Math.cos(s.rot), sin = (float) Math.sin(s.rot);
            for (int i = 0; i < 5; i++) {
                float dx = i == 0 ? 0f : ((i == 1 || i == 4) ? -hw : hw);
                float dy = i == 0 ? 0f : (i <= 2 ? -hh : hh);
                float px = s.pts[0] + dx * cos - dy * sin;
                float py = s.pts[1] + dx * sin + dy * cos;
                if (pointInPoly(px, py, xs, ys, m)) return true;
            }
            return false;
        }
        float[] b = new float[4];
        pointBBox(s, b);
        float cx = (b[0] + b[2]) * 0.5f;
        float cy = (b[1] + b[3]) * 0.5f;
        if (pointInPoly(cx, cy, xs, ys, m)) return true;
        int inside = 0;
        for (int i = 0; i < s.n; i++) {
            if (pointInPoly(s.pts[i * 3], s.pts[i * 3 + 1], xs, ys, m)) inside++;
        }
        return inside > 0 && inside * 10 >= s.n * 6;
    }

    public static float dist(float x0, float y0, float x1, float y1) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    // ---------- 橡皮 ----------
    /**
     * 局部擦除：把被胶囊（sampled 橡皮路径）扫过的点剔除并拆段，返回拆出的新笔画。
     * 未被碰到返回 null；整笔被擦掉返回空列表。
     */
    public static List<Stroke> eraseCapsule(Stroke s, float[] cx, float[] cy, int cn, float r) {
        if (s == null || s.n <= 0 || cn <= 0) return null;
        // 文本对象不做逐字擦除：橡皮碰到整行就整行去掉（可撤销）
        if (s.type == TYPE_TEXT) return textTouched(s, cx, cy, cn, r) ? new ArrayList<Stroke>() : null;
        // 图片对象：碰到任意一处即整张删除（可撤销）
        if (s.type == TYPE_IMAGE) {
            for (int k = 0; k < cn; k++) {
                if (imageHit(s, cx[k], cy[k], r)) return new ArrayList<Stroke>();
            }
            return null;
        }
        boolean[] kill = new boolean[s.n];
        float r2 = r * r;
        boolean any = false;
        for (int i = 0; i < s.n; i++) {
            float x = s.pts[i * 3];
            float y = s.pts[i * 3 + 1];
            for (int k = 0; k < cn; k++) {
                float dx = x - cx[k];
                float dy = y - cy[k];
                if (dx * dx + dy * dy <= r2) {
                    kill[i] = true;
                    any = true;
                    break;
                }
            }
        }
        if (!any) return null;
        ArrayList<Stroke> out = new ArrayList<>();
        int i = 0;
        while (i < s.n) {
            if (kill[i]) {
                i++;
                continue;
            }
            int j = i;
            while (j < s.n && !kill[j]) j++;
            int len = j - i;
            boolean keep = len >= 2 || (s.n == 1 && len == 1);
            if (keep) {
                Stroke c = new Stroke();
                c.id = newId();
                c.type = s.type;
                c.color = s.color;
                c.size = s.size;
                c.tp = s.tp;
                c.w = s.w;
                c.n = len;
                c.pts = new float[len * 3];
                System.arraycopy(s.pts, i * 3, c.pts, 0, len * 3);
                out.add(c);
            }
            i = j;
        }
        return out;
    }

    /** 整笔擦除判定：任意点落入胶囊（或笔身宽半宽内）即命中。 */
    public static boolean touchCapsule(Stroke s, float[] cx, float[] cy, int cn, float r) {
        if (s == null || s.n <= 0 || cn <= 0) return false;
        if (s.type == TYPE_TEXT) return textTouched(s, cx, cy, cn, r);
        if (s.type == TYPE_IMAGE) {
            for (int k = 0; k < cn; k++) {
                if (imageHit(s, cx[k], cy[k], r)) return true;
            }
            return false;
        }
        for (int i = 0; i < s.n; i++) {
            float x = s.pts[i * 3];
            float y = s.pts[i * 3 + 1];
            float hw = widthAt(s.type, s.size, s.w, s.pts[i * 3 + 2]) * 0.5f;
            float rr = r + hw * 0.5f;
            float rr2 = rr * rr;
            for (int k = 0; k < cn; k++) {
                float dx = x - cx[k];
                float dy = y - cy[k];
                if (dx * dx + dy * dy <= rr2) return true;
            }
        }
        return false;
    }

    /** 橡皮胶囊是否碰到文本对象的墨迹框（框外扩 r）。 */
    private static boolean textTouched(Stroke s, float[] cx, float[] cy, int cn, float r) {
        float[] b = new float[4];
        textBox(s, b);
        if (b[2] < b[0]) return false;
        float l = b[0] - r, t = b[1] - r, rr = b[2] + r, bb = b[3] + r;
        for (int k = 0; k < cn; k++) {
            if (cx[k] >= l && cx[k] <= rr && cy[k] >= t && cy[k] <= bb) return true;
        }
        return false;
    }

    // ---------- 变换 ----------
    public static void translate(Stroke s, float dx, float dy) {
        for (int i = 0; i < s.n; i++) {
            s.pts[i * 3] += dx;
            s.pts[i * 3 + 1] += dy;
        }
        invalidate(s);
    }

    public static Stroke copyStroke(Stroke s, float dx, float dy) {
        Stroke c = s.copy();
        c.id = newId();
        for (int i = 0; i < c.n; i++) {
            c.pts[i * 3] += dx;
            c.pts[i * 3 + 1] += dy;
        }
        c.path = null;
        c.pathValid = false;
        return c;
    }

    // ---------- JSON（v2 紧凑格式） ----------
    public static JSONObject strokeToJson(Stroke s) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("i", s.id);
        o.put("t", s.type);
        o.put("c", toHex(s.color));
        o.put("s", s.size);
        o.put("tp", s.tp);
        JSONArray p = new JSONArray();
        for (int i = 0; i < s.n; i++) {
            p.put(Math.round(s.pts[i * 3] * 100f));
            p.put(Math.round(s.pts[i * 3 + 1] * 100f));
            p.put(Math.round(s.pts[i * 3 + 2] * 1000f));
        }
        o.put("p", p);
        if (s.type == TYPE_TEXT || s.type == TYPE_IMAGE) o.put("x", s.text == null ? "" : s.text);
        if (s.rot != 0f) o.put("r", Math.round(s.rot * 10000f) / 10000.0);
        if (s.hidden) o.put("h", true);
        if (s.w > 0.05f) o.put("w", Math.round(s.w * 100f) / 100.0);
        return o;
    }

    public static Stroke strokeFromJson(JSONObject o) {
        Stroke s = new Stroke();
        s.id = o.optLong("i", newId());
        int tt = o.optInt("t", 0);
        s.type = tt == 1 ? TYPE_HL : (tt == 2 ? TYPE_TEXT : (tt == 3 ? TYPE_IMAGE : TYPE_PEN));
        s.color = parseColor(o.optString("c", "#1f1e1b"));
        s.size = clampSize(o.optInt("s", 0));
        s.tp = o.optInt("tp", 0);
        if (s.type == TYPE_TEXT || s.type == TYPE_IMAGE) s.text = o.optString("x", "");
        s.rot = (float) o.optDouble("r", 0);
        s.hidden = o.optBoolean("h", false);
        s.w = (float) o.optDouble("w", 0);
        JSONArray p = o.optJSONArray("p");
        if (p != null) {
            int triples = p.length() / 3;
            s.n = triples;
            s.pts = new float[Math.max(3, triples * 3)];
            for (int i = 0; i < triples; i++) {
                s.pts[i * 3] = (float) p.optDouble(i * 3, 0) / 100f;
                s.pts[i * 3 + 1] = (float) p.optDouble(i * 3 + 1, 0) / 100f;
                s.pts[i * 3 + 2] = (float) p.optDouble(i * 3 + 2, 500) / 1000f;
            }
        } else {
            s.pts = new float[0];
            s.n = 0;
        }
        return s;
    }

    public static JSONArray strokesToJson(List<Stroke> list) throws JSONException {
        JSONArray arr = new JSONArray();
        for (Stroke s : list) arr.put(strokeToJson(s));
        return arr;
    }

    public static String strokesToJsonString(List<Stroke> list) {
        try {
            return strokesToJson(list).toString();
        } catch (Exception e) {
            return "[]";
        }
    }

    public static ArrayList<Stroke> strokesFromJson(JSONArray arr) {
        ArrayList<Stroke> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(strokeFromJson(o));
        }
        return out;
    }

    public static ArrayList<Stroke> strokesFromJsonString(String s) {
        try {
            return strokesFromJson(new JSONArray(s));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    // ---------- 缩略图 ----------
    /**
     * 把手稿笔迹等比缩放进缩略图；最多放大 2.2 倍。
     */
    public static Bitmap renderThumbnail(List<Stroke> strokes, int w, int h) {
        return renderThumbnail(strokes, w, h, PAPER_DOT, PAPER_DEFAULT);
    }

    /** 带纸面样式（点阵 / 横格线 / 空白）与背景色的缩略图。 */
    public static Bitmap renderThumbnail(List<Stroke> strokes, int w, int h, int paperStyle, String paperColor) {
        Bitmap bmp = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        int style = clampPaperStyle(paperStyle);
        int pbg = paperArgb(paperColor);
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{paperTopColor(pbg), pbg, paperBottomColor(pbg)},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, bg);
        float[] bb = contentBBox(strokes);
        float sc = 1f, tx = 0f, ty = 0f;
        if (bb != null) {
            float bw = Math.max(1f, bb[2] - bb[0]);
            float bh = Math.max(1f, bb[3] - bb[1]);
            float pad = Math.min(w, h) * 0.08f;
            sc = Math.min((w - 2f * pad) / bw, (h - 2f * pad) / bh);
            if (sc > 2.2f) sc = 2.2f;
            if (sc < 0.002f) sc = 0.002f;
            float cx = (bb[0] + bb[2]) * 0.5f;
            float cy = (bb[1] + bb[3]) * 0.5f;
            tx = w * 0.5f - cx * sc;
            ty = h * 0.5f - cy * sc;
        }
        if (style != PAPER_PLAIN) {
            Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (style == PAPER_DOT) {
                if (DOT_SPACING * sc >= 4f) {
                    pp.setColor(paperDotColor(pbg));
                    pp.setStyle(Paint.Style.STROKE);
                    pp.setStrokeCap(Paint.Cap.ROUND);
                    pp.setStrokeWidth(1.1f);
                    float wx0 = (0f - tx) / sc, wx1 = (w - tx) / sc;
                    float wy0 = (0f - ty) / sc, wy1 = (h - ty) / sc;
                    for (int ky = (int) Math.ceil(wy0 / DOT_SPACING); ky * DOT_SPACING <= wy1; ky++) {
                        for (int kx = (int) Math.ceil(wx0 / DOT_SPACING); kx * DOT_SPACING <= wx1; kx++) {
                            c.drawPoint(kx * DOT_SPACING * sc + tx, ky * DOT_SPACING * sc + ty, pp);
                        }
                    }
                }
            } else if (style == PAPER_RULED) {
                pp.setColor(paperLineColor(pbg));
                pp.setStyle(Paint.Style.STROKE);
                pp.setStrokeWidth(1f);
                float wy0 = (0f - ty) / sc, wy1 = (h - ty) / sc;
                for (int ky = (int) Math.ceil(wy0 / LINE_SPACING); ky * LINE_SPACING <= wy1; ky++) {
                    float sy = ky * LINE_SPACING * sc + ty;
                    c.drawLine(0f, sy, w, sy, pp);
                }
            }
        }
        if (style == PAPER_GRID || style == PAPER_MI || style == PAPER_CORNELL || style == PAPER_STAFF) {
            float wx0 = (0f - tx) / sc, wx1 = (w - tx) / sc;
            float wy0 = (0f - ty) / sc, wy1 = (h - ty) / sc;
            float[] seg = Paper.segments(style, wx0, wy0, wx1, wy1, 3f / Math.max(sc, 0.0001f));
            if (seg.length > 0) {
                Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
                pp.setColor(paperLineColor(pbg));
                pp.setStyle(Paint.Style.STROKE);
                pp.setStrokeWidth(1f);
                for (int i = 0; i + 3 < seg.length; i += 4) {
                    c.drawLine(seg[i] * sc + tx, seg[i + 1] * sc + ty, seg[i + 2] * sc + tx, seg[i + 3] * sc + ty, pp);
                }
            }
        }
        if (bb != null && strokes != null) {
            c.save();
            c.translate(tx, ty);
            c.scale(sc, sc);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (Stroke s : strokes) {
                if (s == null || s.hidden) continue;
                if (s.type == TYPE_HL) {
                    p.setColor(s.color | 0xFF000000);
                    p.setAlpha(Math.round(HL_ALPHA * 255f));
                } else {
                    p.setColor(s.color | 0xFF000000);
                    p.setAlpha(255);
                }
                drawStroke(c, s, p);
            }
            c.restore();
        }
        return bmp;
    }
}

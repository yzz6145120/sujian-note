package com.sujian.note;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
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
    public static final String[] PEN_COLORS = {"#1f1e1b", "#c8432b", "#27486b"};
    public static final String[] HL_COLORS = {"#ffd84d", "#8fe07a", "#ff9dbb"};
    public static final String[] EXT_COLORS = {
            "#1f1e1b", "#5b544a", "#c8432b", "#e07a3f", "#d9a521", "#4c8a52",
            "#1e7f78", "#27486b", "#5b4b9a", "#b24a7a", "#8b5e3c", "#2f6fb2"
    };

    public static final float[] PEN_W = {2.2f, 4.4f, 8.8f};     // 画笔基准宽（世界单位）
    public static final float[] HL_W = {12f, 22f, 34f};          // 荧光笔宽
    public static final float[] ER_R = {12f, 22f, 36f};          // 橡皮半径

    public static final float HL_ALPHA = 0.52f;
    public static final float TAPER_LO = 0.07f;
    public static final int TAPER_NONE = 0;
    public static final int TAPER_ON = 1;
    public static final int TAPER_START = 2;
    public static final int TAPER_END = 4;
    public static final int TAPER_FULL = 7;

    public static final int TYPE_PEN = 0;
    public static final int TYPE_HL = 1;

    // 纸面 / 点阵 / 缩放
    public static final float DOT_SPACING = 28f;
    public static final int DOT_COLOR = 0x33483a26;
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
        public float[] pts;  // x, y, p 三元组（世界坐标 + 0..1 压感）
        public int n;        // 点数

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

    // ---------- 宽度公式 ----------
    /** 当前点画笔半径/半宽计算用：返回整宽。 */
    public static float widthAt(int type, int size, float p) {
        if (type == TYPE_HL) return HL_W[clampSize(size)];
        float pp = clampP(p);
        return PEN_W[clampSize(size)] * (0.33f + 1.05f * (float) Math.pow(pp, 1.08f));
    }

    public static float clampP(float p) {
        if (p < PEN_P_MIN) return PEN_P_MIN;
        if (p > 1f) return 1f;
        return p;
    }

    private static float smooth(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        return t * t * (3f - 2f * t);
    }

    // ---------- 路径构建（变宽多边形 + 端帽） ----------
    /**
     * 把点序列构建成变宽多边形路径（世界坐标）。端帽（圆）信息写入 caps[6] = {x0,y0,r0,x1,y1,r1}。
     * 单点笔画：out 为空路径，仅 caps 有值。
     */
    public static void buildPath(Path out, float[] pts, int n, int type, int size, int tp, float[] caps) {
        out.rewind();
        if (n <= 0 || pts == null) {
            if (caps != null) {
                for (int i = 0; i < 6; i++) caps[i] = 0f;
            }
            return;
        }
        float[] w = new float[n];
        if (type == TYPE_HL) {
            float hw = HL_W[clampSize(size)] * 0.5f;
            for (int i = 0; i < n; i++) w[i] = hw;
        } else {
            float base = PEN_W[clampSize(size)];
            for (int i = 0; i < n; i++) {
                float p = pts[i * 3 + 2];
                if (p < PEN_P_MIN) p = PEN_P_MIN;
                if (p > 1f) p = 1f;
                w[i] = base * (0.33f + 1.05f * (float) Math.pow(p, 1.08f)) * 0.5f;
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
                if (total > 0.001f) {
                    float taperLen = Math.min(base * 4.6f + 11f, total * 0.46f);
                    if (taperLen > 0.0001f) {
                        for (int i = 0; i < n; i++) {
                            float ds = cum[i];
                            float de = total - cum[i];
                            float f = 1f;
                            if ((tp & TAPER_START) != 0 && ds < taperLen) {
                                f *= TAPER_LO + (1f - TAPER_LO) * smooth(ds / taperLen);
                            }
                            if ((tp & TAPER_END) != 0 && de < taperLen) {
                                f *= TAPER_LO + (1f - TAPER_LO) * smooth(de / taperLen);
                            }
                            w[i] *= f;
                        }
                    }
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (w[i] < 0.2f) w[i] = 0.2f;
        }
        if (caps != null) {
            caps[0] = pts[0];
            caps[1] = pts[1];
            caps[2] = w[0];
            caps[3] = pts[(n - 1) * 3];
            caps[4] = pts[(n - 1) * 3 + 1];
            caps[5] = w[Math.max(0, n - 1)];
        }
        if (n == 1) return;

        float[] lx = new float[n];
        float[] ly = new float[n];
        float[] rx = new float[n];
        float[] ry = new float[n];
        for (int i = 0; i < n; i++) {
            float x = pts[i * 3];
            float y = pts[i * 3 + 1];
            int i0 = Math.max(0, i - 1);
            int i1 = Math.min(n - 1, i + 1);
            float dx = pts[i1 * 3] - pts[i0 * 3];
            float dy = pts[i1 * 3 + 1] - pts[i0 * 3 + 1];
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
        for (int i = 1; i < n; i++) out.lineTo(lx[i], ly[i]);
        for (int i = n - 1; i >= 0; i--) out.lineTo(rx[i], ry[i]);
        out.close();
    }

    /** 取（或构建并缓存）笔画的渲染路径。 */
    public static Path pathOf(Stroke s) {
        if (s.pathValid && s.path != null) return s.path;
        Path p = new Path();
        float[] caps = new float[6];
        buildPath(p, s.pts, s.n, s.type, s.size, s.tp, caps);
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
        if (s.n <= 0) return;
        Path p = pathOf(s);
        if (s.n == 1) {
            c.drawCircle(s.capX0, s.capY0, s.capR0, paint);
            return;
        }
        c.drawPath(p, paint);
        c.drawCircle(s.capX0, s.capY0, s.capR0, paint);
        c.drawCircle(s.capX1, s.capY1, s.capR1, paint);
    }

    // ---------- 几何 ----------
    /** 笔画包围盒（含笔宽半宽），out[4] = {minx, miny, maxx, maxy}。 */
    public static void bboxOf(Stroke s, float[] out) {
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        for (int i = 0; i < s.n; i++) {
            float x = s.pts[i * 3];
            float y = s.pts[i * 3 + 1];
            float hw = widthAt(s.type, s.size, s.pts[i * 3 + 2]) * 0.5f;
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
            if (s.n <= 0) continue;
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
        for (int i = 0; i < s.n; i++) {
            float x = s.pts[i * 3];
            float y = s.pts[i * 3 + 1];
            float hw = widthAt(s.type, s.size, s.pts[i * 3 + 2]) * 0.5f;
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
        return o;
    }

    public static Stroke strokeFromJson(JSONObject o) {
        Stroke s = new Stroke();
        s.id = o.optLong("i", newId());
        s.type = o.optInt("t", 0) == 1 ? TYPE_HL : TYPE_PEN;
        s.color = parseColor(o.optString("c", "#1f1e1b"));
        s.size = clampSize(o.optInt("s", 0));
        s.tp = o.optInt("tp", 0);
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
        Bitmap bmp = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint bg = new Paint();
        bg.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xFFFDFAF1, 0xFFF6F0E2, 0xFFEFE8DA},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, bg);
        float[] bb = contentBBox(strokes);
        if (bb != null) {
            float bw = Math.max(1f, bb[2] - bb[0]);
            float bh = Math.max(1f, bb[3] - bb[1]);
            float pad = Math.min(w, h) * 0.08f;
            float sc = Math.min((w - 2f * pad) / bw, (h - 2f * pad) / bh);
            if (sc > 2.2f) sc = 2.2f;
            if (sc < 0.002f) sc = 0.002f;
            float cx = (bb[0] + bb[2]) * 0.5f;
            float cy = (bb[1] + bb[3]) * 0.5f;
            c.save();
            c.translate(w * 0.5f - cx * sc, h * 0.5f - cy * sc);
            c.scale(sc, sc);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (Stroke s : strokes) {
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

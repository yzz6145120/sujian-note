package com.sujian.note;

import java.util.Locale;

/**
 * 纸张底纹几何（纯 Java，无 Android 依赖）：把「方格 / 米字格 / 康奈尔 / 五线谱」等模板
 * 展开成一组线段（x1,y1,x2,y2 四元组，世界坐标），供画布、位图导出、SVG、缩略图共用。
 * 已有三种（点阵 / 横格线 / 空白）仍按原逻辑绘制，不经过这里。
 */
public final class Paper {
    private Paper() {
    }

    public static final float GRID_SPACING = 36f;
    public static final float MI_CELL = 96f;
    public static final float CORNELL_PAGE = 720f;
    public static final float CORNELL_CUE = 144f;
    public static final float STAFF_PERIOD = 96f;
    public static final float STAFF_GAP = 14f;   // 五线谱内相邻两线间距
    public static final int STAFF_LINES = 5;

    /** 该样式的基础间距（用于缩放后过密时整体跳过）。 */
    public static float baseSpacing(int style) {
        switch (style) {
            case Ink.PAPER_GRID:
                return GRID_SPACING;
            case Ink.PAPER_MI:
                return MI_CELL * 0.5f;
            case Ink.PAPER_CORNELL:
                return Ink.LINE_SPACING;
            case Ink.PAPER_STAFF:
                return STAFF_GAP;
            default:
                return 0f;
        }
    }

    /**
     * 把某个模板样式在世界矩形 (x0,y0)-(x1,y1) 内的线段展开成四元组数组。
     * minGap：最小可视间距（世界单位），基础间距比它小就整体不画（缩得太小时避免刷屏）。
     * 返回长度可能为 0 的数组。
     */
    public static float[] segments(int style, float x0, float y0, float x1, float y1, float minGap) {
        if (x1 <= x0 || y1 <= y0) return new float[0];
        float sp = baseSpacing(style);
        if (sp <= 0f || sp < minGap) return new float[0];
        switch (style) {
            case Ink.PAPER_GRID:
                return grid(x0, y0, x1, y1, GRID_SPACING);
            case Ink.PAPER_MI:
                return mi(x0, y0, x1, y1);
            case Ink.PAPER_CORNELL:
                return cornell(x0, y0, x1, y1);
            case Ink.PAPER_STAFF:
                return staff(x0, y0, x1, y1);
            default:
                return new float[0];
        }
    }

    private static float[] grid(float x0, float y0, float x1, float y1, float step) {
        int kx0 = (int) Math.ceil(x0 / step), kx1 = (int) Math.floor(x1 / step);
        int ky0 = (int) Math.ceil(y0 / step), ky1 = (int) Math.floor(y1 / step);
        if ((long) (kx1 - kx0 + 1) * (ky1 - ky0 + 1) > 6000L) return new float[0];
        int nv = Math.max(0, kx1 - kx0 + 1), nh = Math.max(0, ky1 - ky0 + 1);
        float[] out = new float[(nv + nh) * 4];
        int idx = 0;
        for (int kx = kx0; kx <= kx1; kx++) {
            float x = kx * step;
            out[idx++] = x;
            out[idx++] = y0;
            out[idx++] = x;
            out[idx++] = y1;
        }
        for (int ky = ky0; ky <= ky1; ky++) {
            float y = ky * step;
            out[idx++] = x0;
            out[idx++] = y;
            out[idx++] = x1;
            out[idx++] = y;
        }
        return out;
    }

    private static float[] mi(float x0, float y0, float x1, float y1) {
        int kx0 = (int) Math.ceil(x0 / MI_CELL), kx1 = (int) Math.floor(x1 / MI_CELL);
        int ky0 = (int) Math.ceil(y0 / MI_CELL), ky1 = (int) Math.floor(y1 / MI_CELL);
        int nx = Math.max(0, kx1 - kx0 + 1), ny = Math.max(0, ky1 - ky0 + 1);
        if ((long) nx * ny > 1600L) return new float[0];
        // 每格：四边（与相邻格共用 → 只画上/左/右/下边界）+ 两条对角线 + 中心横竖虚线（实线表达）
        // 总线段：竖边 (nx+1) 条 + 横边 (ny+1) 条 + 每格 4 条内部线
        int cap = (nx + 1 + (ny + 1) + nx * ny * 4) * 4;
        float[] out = new float[Math.max(16, cap)];
        int idx = 0;
        for (int kx = kx0; kx <= kx1 + 1; kx++) {
            float x = kx * MI_CELL;
            out = ensure(out, idx + 4);
            out[idx++] = x; out[idx++] = y0; out[idx++] = x; out[idx++] = y1;
        }
        for (int ky = ky0; ky <= ky1 + 1; ky++) {
            float y = ky * MI_CELL;
            out = ensure(out, idx + 4);
            out[idx++] = x0; out[idx++] = y; out[idx++] = x1; out[idx++] = y;
        }
        for (int ky = ky0; ky <= ky1; ky++) {
            for (int kx = kx0; kx <= kx1; kx++) {
                float l = kx * MI_CELL, t = ky * MI_CELL, r = l + MI_CELL, b = t + MI_CELL;
                float cx = (l + r) * 0.5f, cy = (t + b) * 0.5f;
                out = ensure(out, idx + 16);
                // 对角线
                out[idx++] = l; out[idx++] = t; out[idx++] = r; out[idx++] = b;
                out[idx++] = r; out[idx++] = t; out[idx++] = l; out[idx++] = b;
                // 中心十字
                out[idx++] = cx; out[idx++] = t; out[idx++] = cx; out[idx++] = b;
                out[idx++] = l; out[idx++] = cy; out[idx++] = r; out[idx++] = cy;
            }
        }
        return trim(out, idx);
    }

    private static float[] cornell(float x0, float y0, float x1, float y1) {
        int ky0 = (int) Math.ceil(y0 / Ink.LINE_SPACING), ky1 = (int) Math.floor(y1 / Ink.LINE_SPACING);
        int kx0 = (int) Math.ceil(x0 / CORNELL_PAGE), kx1 = (int) Math.floor(x1 / CORNELL_PAGE);
        if ((long) (ky1 - ky0 + 1) * (kx1 - kx0 + 1) > 20000L) return new float[0];
        int nh = Math.max(0, ky1 - ky0 + 1), nv = Math.max(0, kx1 - kx0 + 1);
        float[] out = new float[Math.max(16, (nh + nv * 2) * 4)];
        int idx = 0;
        for (int ky = ky0; ky <= ky1; ky++) {
            float y = ky * Ink.LINE_SPACING;
            out = ensure(out, idx + 4);
            out[idx++] = x0; out[idx++] = y; out[idx++] = x1; out[idx++] = y;
        }
        for (int kx = kx0; kx <= kx1; kx++) {
            // 页边界竖线
            float x = kx * CORNELL_PAGE;
            out = ensure(out, idx + 8);
            out[idx++] = x; out[idx++] = y0; out[idx++] = x; out[idx++] = y1;
            // 左侧提示栏竖线
            float xc = x + CORNELL_CUE;
            out[idx++] = xc; out[idx++] = y0; out[idx++] = xc; out[idx++] = y1;
        }
        return trim(out, idx);
    }

    private static float[] staff(float x0, float y0, float x1, float y1) {
        int kb0 = (int) Math.ceil(y0 / STAFF_PERIOD), kb1 = (int) Math.floor(y1 / STAFF_PERIOD);
        if ((long) (kb1 - kb0 + 1) > 4000L) return new float[0];
        int blocks = Math.max(0, kb1 - kb0 + 1);
        float[] out = new float[Math.max(16, blocks * STAFF_LINES * 4)];
        int idx = 0;
        for (int kb = kb0; kb <= kb1; kb++) {
            float base = kb * STAFF_PERIOD;
            for (int i = 0; i < STAFF_LINES; i++) {
                float y = base + i * STAFF_GAP;
                out = ensure(out, idx + 4);
                out[idx++] = x0; out[idx++] = y; out[idx++] = x1; out[idx++] = y;
            }
        }
        return trim(out, idx);
    }

    private static float[] ensure(float[] a, int need) {
        if (need <= a.length) return a;
        float[] b = new float[Math.max(need, a.length * 2)];
        System.arraycopy(a, 0, b, 0, Math.min(a.length, need));
        return b;
    }

    private static float[] trim(float[] a, int len) {
        if (len == a.length) return a;
        float[] b = new float[len];
        System.arraycopy(a, 0, b, 0, len);
        return b;
    }

    /** 供纯 JVM 单测：把线段拼成 SVG path d（M/L 子路径）。 */
    public static String svgPath(int style, float x0, float y0, float x1, float y1, float minGap) {
        float[] seg = segments(style, x0, y0, x1, y1, minGap);
        if (seg.length == 0) return "";
        StringBuilder sb = new StringBuilder(seg.length * 12);
        for (int i = 0; i + 3 < seg.length; i += 4) {
            sb.append('M').append(n(seg[i])).append(' ').append(n(seg[i + 1]))
                    .append('L').append(n(seg[i + 2])).append(' ').append(n(seg[i + 3]));
        }
        return sb.toString();
    }

    private static String n(float v) {
        float r = Math.round(v * 100f) / 100f;
        if (r == Math.rint(r)) return Long.toString((long) r);
        String s = String.format(Locale.US, "%.2f", r);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    public static String label(int style) {
        switch (style) {
            case Ink.PAPER_DOT: return "点阵纸";
            case Ink.PAPER_RULED: return "横格线";
            case Ink.PAPER_PLAIN: return "空白";
            case Ink.PAPER_GRID: return "方格";
            case Ink.PAPER_MI: return "米字格";
            case Ink.PAPER_CORNELL: return "康奈尔";
            case Ink.PAPER_STAFF: return "五线谱";
            default: return "点阵纸";
        }
    }
}

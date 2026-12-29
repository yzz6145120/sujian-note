package com.sujian.note;

import java.util.Arrays;

/**
 * 异常笔画过滤 —— 把误触长线 / 离群杂点挡在手写识别之外（移植自 ColorOS 便签 17.1.0 手写引擎的
 * {@code RemoveAbnormalStroke} 思路：{@code kspark::ConectedBlockSplitProc::RemoveAbnormalStroke}、
 * {@code kspark::PPLinesHelper::RemoveAbnormalStroke}）。
 *
 * 引擎在切行 / 识别前按整行笔画的平均外接框求基准 {@code ref = max(avgW, avgH)}，再剔除：
 * <ul>
 *   <li>高 &gt; 7×ref，或 高 &gt; 5×ref 且 宽 &gt; 5×ref（比例严重失调）；</li>
 *   <li>宽或高 &gt; 10×ref（横贯整行的长线）；</li>
 *   <li>高 &gt; 3.75×行高（远超一行的大笔画）；</li>
 *   <li>与其它笔画中心的最近距离 &gt; 10×ref（离群孤立点 / 孤立短线）。</li>
 * </ul>
 * 与引擎的差异：基准改用各笔 {@code max(宽, 高)} 的中位数（比滚动平均更抗首笔异常带偏）；
 * 少于 {@link #MIN_STROKES} 笔不过滤；若过滤后一笔不剩则全部保留（宁可不滤，避免整行丢失）。
 * 纯几何、无 Android 依赖，可脱离设备在 JVM 上单测。
 */
public final class AbnormalStrokeFilter {
    /** 高 &gt; 7×ref：过高。 */
    public static final float HEIGHT_ABS_RATIO = 7.0f;
    /** 高 &gt; 5×ref 且 宽 &gt; 5×ref：整体过大。 */
    public static final float SIZE_ABS_RATIO = 5.0f;
    /** 宽或高 &gt; 10×ref：超长线。 */
    public static final float ANY_ABS_RATIO = 10.0f;
    /** 与最近其它笔画中心距 &gt; 10×ref：离群。 */
    public static final float ISOLATED_RATIO = 10.0f;
    /** 高 &gt; 3.75×行高：远超一行。 */
    public static final float LINE_HEIGHT_RATIO = 3.75f;
    /** 少于这么多笔不做过滤（无法估计基准，也避免误伤单字 / 单笔）。 */
    public static final int MIN_STROKES = 3;

    private AbnormalStrokeFilter() {
    }

    /** 过滤结果：每条输入笔画是否保留 + 统计信息。 */
    public static final class Result {
        /** 与输入一一对应：true = 保留，false = 判为异常笔画。 */
        public final boolean[] keep;
        /** 保留的笔画数。 */
        public final int kept;
        /** 被滤除的笔画数。 */
        public final int removed;
        /** 本行基准尺寸 ref（0 = 未计算，直接全保留）。 */
        public final float ref;
        /** 其中因尺寸超限被滤除的笔数。 */
        public final int oversized;
        /** 其中因离群被滤除的笔数。 */
        public final int isolated;

        Result(boolean[] keep, int kept, int removed, float ref, int oversized, int isolated) {
            this.keep = keep;
            this.kept = kept;
            this.removed = removed;
            this.ref = ref;
            this.oversized = oversized;
            this.isolated = isolated;
        }
    }

    /**
     * 过滤异常笔画。
     *
     * @param boxes          每笔的外接框 {x0, y0, x1, y1}（任意同一坐标系，世界单位或像素均可）
     * @param expectedLineH  期望行高（同坐标系；≤0 表示不用「3.75×行高」这条判据）
     */
    public static Result filter(float[][] boxes, float expectedLineH) {
        int n = boxes == null ? 0 : boxes.length;
        boolean[] keep = new boolean[n];
        Arrays.fill(keep, true);
        if (n < MIN_STROKES) return summarize(boxes, keep, 0f, 0, 0);

        float[] w = new float[n];
        float[] h = new float[n];
        float[] cx = new float[n];
        float[] cy = new float[n];
        boolean[] valid = new boolean[n];
        int validN = 0;
        float[] sizes = new float[n];
        for (int i = 0; i < n; i++) {
            float[] b = boxes[i];
            if (b == null || b.length < 4) continue;
            float wi = b[2] - b[0];
            float hi = b[3] - b[1];
            if (Float.isNaN(wi) || Float.isNaN(hi) || Float.isInfinite(wi) || Float.isInfinite(hi)) continue;
            if (wi < 0f) wi = 0f;
            if (hi < 0f) hi = 0f;
            valid[i] = true;
            validN++;
            w[i] = wi;
            h[i] = hi;
            cx[i] = (b[0] + b[2]) * 0.5f;
            cy[i] = (b[1] + b[3]) * 0.5f;
            sizes[i] = Math.max(wi, hi);
        }
        if (validN < MIN_STROKES) return summarize(boxes, keep, 0f, 0, 0);

        // 基准 ref：各笔 max(宽,高) 的中位数（对个别异常笔画不敏感）
        float[] sorted = Arrays.copyOf(sizes, validN);
        Arrays.sort(sorted);
        float ref = sorted[validN / 2];
        if (!(ref > 0f)) return summarize(boxes, keep, 0f, 0, 0);

        int removed = 0, oversized = 0, isolated = 0;
        for (int i = 0; i < n; i++) {
            if (!valid[i]) continue;
            boolean bad = false;
            boolean bySize = false;
            if (h[i] > HEIGHT_ABS_RATIO * ref) {
                bad = true;
                bySize = true;
            } else if (h[i] > SIZE_ABS_RATIO * ref && w[i] > SIZE_ABS_RATIO * ref) {
                bad = true;
                bySize = true;
            } else if (w[i] > ANY_ABS_RATIO * ref || h[i] > ANY_ABS_RATIO * ref) {
                bad = true;
                bySize = true;
            } else if (expectedLineH > 0f && h[i] > LINE_HEIGHT_RATIO * expectedLineH) {
                bad = true;
                bySize = true;
            }
            if (!bad) {
                // 离群：与其它所有笔画中心的最近距离都超过 10×ref
                float dmin = Float.MAX_VALUE;
                for (int j = 0; j < n; j++) {
                    if (j == i || !valid[j]) continue;
                    float dx = cx[i] - cx[j];
                    float dy = cy[i] - cy[j];
                    float d = (float) Math.sqrt(dx * dx + dy * dy);
                    if (d < dmin) dmin = d;
                    if (dmin <= ISOLATED_RATIO * ref) break;
                }
                if (dmin > ISOLATED_RATIO * ref) {
                    bad = true;
                    isolated++;
                }
            } else {
                oversized++;
            }
            if (bad) {
                keep[i] = false;
                removed++;
            }
        }
        // 兜底：全被滤掉说明基准估计出错（或整行都是异常），宁可全保留也不让这行凭空消失
        if (removed >= validN) {
            Arrays.fill(keep, true);
            return summarize(boxes, keep, ref, 0, 0);
        }
        return summarize(boxes, keep, ref, oversized, isolated);
    }

    private static Result summarize(float[][] boxes, boolean[] keep, float ref, int oversized, int isolated) {
        int kept = 0;
        for (int i = 0; i < keep.length; i++) if (keep[i]) kept++;
        return new Result(keep, kept, keep.length - kept, ref, oversized, isolated);
    }
}

package com.sujian.note;

/**
 * ShapeSnap —— 图形规整（纯几何，无 Android 依赖）：
 * 停笔后判断这一笔是不是手绘的几何图形（直线 / 矩形 / 圆椭圆 / 三角形），
 * 是就返回一份干净的规整笔迹（点列 {x, y, 压感}，压感统一 0.5），否则返回 null 保留原笔迹。
 * 判定都带「容错 + 覆盖率」双门槛，避免把普通汉字笔画/涂鸦误判。
 */
public final class ShapeSnap {
    private ShapeSnap() {
    }

    public static final int KIND_LINE = 1;
    public static final int KIND_RECT = 2;
    public static final int KIND_ELLIPSE = 3;
    public static final int KIND_TRIANGLE = 4;
    public static final int KIND_CIRCLE = 5;

    /** 规整结果：pts 为 {x,y,p} 三元组数组（新笔迹），kind 为图形种类。 */
    public static final class Snap {
        public final float[] pts;
        public final int kind;

        Snap(float[] pts, int kind) {
            this.pts = pts;
            this.kind = kind;
        }

        public String label() {
            switch (kind) {
                case KIND_LINE:
                    return "直线";
                case KIND_RECT:
                    return "矩形";
                case KIND_ELLIPSE:
                    return "椭圆";
                case KIND_TRIANGLE:
                    return "三角形";
                case KIND_CIRCLE:
                    return "圆";
                default:
                    return "";
            }
        }
    }

    /** 短于这个长度的笔画不参与规整（点、短横、笔画碎段）。 */
    private static final float MIN_LEN = 26f;
    /** 规整后每个点的压感（不参与压感变宽，宽度均匀干净）。 */
    private static final float FLAT_P = 0.5f;

    /**
     * 尝试把一笔原始点列（{x,y,p}，n 个点）规整成几何图形。返回 null 表示不是可规整的图形。
     */
    public static Snap detect(float[] pts, int n) {
        if (pts == null || n < 4 || pts.length < n * 3) return null;
        // 1) 去掉相距过近的重复采样点（轻点、抖动会带来成串重合点）
        float[] x = new float[n];
        float[] y = new float[n];
        int m = 0;
        for (int i = 0; i < n; i++) {
            float px = pts[i * 3];
            float py = pts[i * 3 + 1];
            if (m > 0) {
                float dx = px - x[m - 1], dy = py - y[m - 1];
                if (dx * dx + dy * dy < 0.09f) continue;
            }
            x[m] = px;
            y[m] = py;
            m++;
        }
        if (m < 4) return null;

        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE, maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        float len = 0f;
        for (int i = 0; i < m; i++) {
            if (x[i] < minx) minx = x[i];
            if (x[i] > maxx) maxx = x[i];
            if (y[i] < miny) miny = y[i];
            if (y[i] > maxy) maxy = y[i];
            if (i > 0) len += dist(x[i], y[i], x[i - 1], y[i - 1]);
        }
        float w = maxx - minx, h = maxy - miny;
        float diag = (float) Math.sqrt(w * w + h * h);
        if (len < MIN_LEN || diag < 12f) return null;

        // 2) 闭合判断：首尾相距 ≤ 0.22 对角线，且总长至少绕了两倍对角线（排除来回描的直线）
        boolean closed = dist(x[0], y[0], x[m - 1], y[m - 1]) <= 0.22f * diag + 2f && len >= 2.0f * diag;
        if (closed) {
            Snap s = fitRect(x, y, m, minx, miny, maxx, maxy);
            if (s != null) return s;
            s = fitEllipse(x, y, m, minx, miny, maxx, maxy);
            if (s != null) return s;
            return fitTriangle(x, y, m, diag);
        }
        return fitLine(x, y, m, len);
    }

    // ---------- 直线 ----------
    private static Snap fitLine(float[] x, float[] y, int m, float len) {
        float x0 = x[0], y0 = y[0], x1 = x[m - 1], y1 = y[m - 1];
        float chord = dist(x0, y0, x1, y1);
        if (chord < MIN_LEN) return null;
        // 所有点到弦的最大偏离
        float maxDev = 0f;
        for (int i = 1; i < m - 1; i++) {
            float d = distToSegment(x[i], y[i], x0, y0, x1, y1);
            if (d > maxDev) maxDev = d;
        }
        if (maxDev > Math.max(2.6f, 0.028f * len)) return null;
        // 有拐弯 / 来回描线（RDP 保留多于 2 个顶点）不算直线
        int[] keep = rdp(x, y, m, Math.max(2.0f, 0.022f * len));
        if (keep.length > 2) return null;
        // 接近水平 / 垂直就吸附成正横 / 正竖
        float dx = x1 - x0, dy = y1 - y0;
        float adx = Math.abs(dx), ady = Math.abs(dy);
        if (ady <= 0.0875f * adx) {
            float my = (y0 + y1) * 0.5f;
            // 用所有点的 y 均值更稳（噪声互相抵消）
            float sum = 0f;
            for (int i = 0; i < m; i++) sum += y[i];
            my = sum / m;
            y0 = y1 = my;
        } else if (adx <= 0.0875f * ady) {
            float sum = 0f;
            for (int i = 0; i < m; i++) sum += x[i];
            float mx = sum / m;
            x0 = x1 = mx;
        }
        return new Snap(new float[]{x0, y0, FLAT_P, x1, y1, FLAT_P}, KIND_LINE);
    }

    // ---------- 矩形（轴对齐，按外接框判定） ----------
    private static Snap fitRect(float[] x, float[] y, int m, float l, float t, float r, float b) {
        float w = r - l, h = b - t;
        if (w < 14f || h < 14f) return null;
        float shortSide = Math.min(w, h), longSide = Math.max(w, h);
        if (shortSide < 0.14f * longSide) return null; // 太扁：更像来回描的线
        float tol = Math.max(2.0f, 0.045f * shortSide);
        int near = 0;
        // 四边覆盖率：每条边上「贴着边」的点的跨度
        float tmin = Float.MAX_VALUE, tmax = -Float.MAX_VALUE; // top 边上的 x 跨度
        float bmin = Float.MAX_VALUE, bmax = -Float.MAX_VALUE;
        float lmin = Float.MAX_VALUE, lmax = -Float.MAX_VALUE; // left 边上的 y 跨度
        float rmin = Float.MAX_VALUE, rmax = -Float.MAX_VALUE;
        for (int i = 0; i < m; i++) {
            float px = x[i], py = y[i];
            float dl = Math.abs(px - l), dr = Math.abs(px - r), dt = Math.abs(py - t), db = Math.abs(py - b);
            float d = Math.min(Math.min(dl, dr), Math.min(dt, db));
            if (d <= tol) near++;
            if (dt <= tol) {
                if (px < tmin) tmin = px;
                if (px > tmax) tmax = px;
            }
            if (db <= tol) {
                if (px < bmin) bmin = px;
                if (px > bmax) bmax = px;
            }
            if (dl <= tol) {
                if (py < lmin) lmin = py;
                if (py > lmax) lmax = py;
            }
            if (dr <= tol) {
                if (py < rmin) rmin = py;
                if (py > rmax) rmax = py;
            }
        }
        if (near < 0.88f * m) return null;
        float needX = 0.70f * w, needY = 0.70f * h;
        if (tmax - tmin < needX || bmax - bmin < needX || lmax - lmin < needY || rmax - rmin < needY) return null;
        // 四个角都要走到
        float ct = tol * 1.8f;
        boolean c1 = false, c2 = false, c3 = false, c4 = false;
        for (int i = 0; i < m; i++) {
            float px = x[i], py = y[i];
            if (Math.abs(px - l) <= ct && Math.abs(py - t) <= ct) c1 = true;
            if (Math.abs(px - r) <= ct && Math.abs(py - t) <= ct) c2 = true;
            if (Math.abs(px - r) <= ct && Math.abs(py - b) <= ct) c3 = true;
            if (Math.abs(px - l) <= ct && Math.abs(py - b) <= ct) c4 = true;
        }
        if (!(c1 && c2 && c3 && c4)) return null;
        // 起点选离原落笔点最近的角，第二点选它的两个相邻角里离原第二点更近的那个
        float[][] corners = {{l, t}, {r, t}, {r, b}, {l, b}};
        int start = 0;
        float best = Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            float d = dist(x[0], y[0], corners[i][0], corners[i][1]);
            if (d < best) {
                best = d;
                start = i;
            }
        }
        int cw = (start + 1) % 4, ccw = (start + 3) % 4;
        float dCw = dist(x[1], y[1], corners[cw][0], corners[cw][1]);
        float dCcw = dist(x[1], y[1], corners[ccw][0], corners[ccw][1]);
        int step = dCw <= dCcw ? 1 : 3;
        float[] out = new float[15];
        for (int k = 0; k < 5; k++) {
            float[] c = corners[(start + step * k + 8) % 4];
            out[k * 3] = c[0];
            out[k * 3 + 1] = c[1];
            out[k * 3 + 2] = FLAT_P;
        }
        return new Snap(out, KIND_RECT);
    }

    // ---------- 圆 / 椭圆 ----------
    private static Snap fitEllipse(float[] x, float[] y, int m, float l, float t, float r, float b) {
        float cx = (l + r) * 0.5f, cy = (t + b) * 0.5f;
        float rx = (r - l) * 0.5f, ry = (b - t) * 0.5f;
        if (rx < 8f || ry < 8f) return null;
        float ratio = Math.max(rx, ry) / Math.min(rx, ry);
        if (ratio > 2.4f) return null; // 太扁不算椭圆
        int ok = 0;
        float sumErr = 0f, maxErr = 0f;
        for (int i = 0; i < m; i++) {
            float u = (x[i] - cx) / rx, v = (y[i] - cy) / ry;
            float e = (float) Math.sqrt(u * u + v * v);
            float err = Math.abs(e - 1f);
            sumErr += err;
            if (err > maxErr) maxErr = err;
            if (err <= 0.16f) ok++;
        }
        if (ok < 0.90f * m) return null;
        if (sumErr / m > 0.085f || maxErr > 0.30f) return null;
        boolean circle = Math.abs(rx - ry) <= 0.10f * Math.max(rx, ry);
        if (circle) {
            float rr = (rx + ry) * 0.5f;
            rx = ry = rr;
        }
        float a0 = (float) Math.atan2((y[0] - cy) / ry, (x[0] - cx) / rx);
        final int K = 72;
        // 首尾同点（K 段、K+1 个点），避免闭合处留一道缝
        float[] out = new float[(K + 1) * 3];
        for (int k = 0; k <= K; k++) {
            double a = a0 + k * (2.0 * Math.PI / K);
            out[k * 3] = (k == K) ? out[0] : cx + rx * (float) Math.cos(a);
            out[k * 3 + 1] = (k == K) ? out[1] : cy + ry * (float) Math.sin(a);
            out[k * 3 + 2] = FLAT_P;
        }
        return new Snap(out, circle ? KIND_CIRCLE : KIND_ELLIPSE);
    }

    // ---------- 三角形（闭合轮廓 RDP 后剩 3 个角） ----------
    private static Snap fitTriangle(float[] x, float[] y, int m, float diag) {
        // 把首点补到末尾，让 RDP 把闭合轮廓当成环处理
        float[] cx = new float[m + 1];
        float[] cy = new float[m + 1];
        System.arraycopy(x, 0, cx, 0, m);
        System.arraycopy(y, 0, cy, 0, m);
        cx[m] = x[0];
        cy[m] = y[0];
        int[] idx = rdp(cx, cy, m + 1, Math.max(3.2f, 0.055f * diag));
        int[] v;
        if (idx.length == 4) {
            // 从某个角起笔：起点角 → A → B → 回到起点
            v = new int[]{idx[0], idx[1], idx[2]};
        } else if (idx.length == 5) {
            // 从某条边中间起笔：起点（边中）不计入顶点，中间三个才是角
            v = new int[]{idx[1], idx[2], idx[3]};
        } else {
            return null;
        }
        float ax = x[v[0]], ay = y[v[0]];
        float bx = x[v[1]], by = y[v[1]];
        float ccx = x[v[2]], ccy = y[v[2]];
        float ab = dist(ax, ay, bx, by), bc = dist(bx, by, ccx, ccy), ca = dist(ccx, ccy, ax, ay);
        if (ab < 0.18f * diag || bc < 0.18f * diag || ca < 0.18f * diag) return null;
        // 面积（叉积一半）要足够大，排除三点近乎共线
        float area = Math.abs((bx - ax) * (ccy - ay) - (ccx - ax) * (by - ay)) * 0.5f;
        if (area < 0.10f * diag * diag) return null;
        // 内角不要太尖/太钝
        if (!angleOk(ax, ay, bx, by, ccx, ccy)) return null;
        if (!angleOk(bx, by, ax, ay, ccx, ccy)) return null;
        if (!angleOk(ccx, ccy, ax, ay, bx, by)) return null;
        // 所有点到三边的最小距离
        float tol = Math.max(2.4f, 0.045f * diag);
        int near = 0;
        for (int i = 0; i < m; i++) {
            float d = Math.min(Math.min(distToSegment(x[i], y[i], ax, ay, bx, by),
                    distToSegment(x[i], y[i], bx, by, ccx, ccy)),
                    distToSegment(x[i], y[i], ccx, ccy, ax, ay));
            if (d <= tol) near++;
        }
        if (near < 0.90f * m) return null;
        return new Snap(new float[]{
                ax, ay, FLAT_P, bx, by, FLAT_P, ccx, ccy, FLAT_P, ax, ay, FLAT_P
        }, KIND_TRIANGLE);
    }

    private static boolean angleOk(float px, float py, float qx, float qy, float rx, float ry) {
        float ux = qx - px, uy = qy - py, vx = rx - px, vy = ry - py;
        float dot = ux * vx + uy * vy;
        float cross = Math.abs(ux * vy - uy * vx);
        double deg = Math.toDegrees(Math.atan2(cross, dot));
        return deg >= 22.0 && deg <= 140.0;
    }

    // ---------- 折线简化（Ramer–Douglas–Peucker，迭代版，返回保留点的下标） ----------
    private static int[] rdp(float[] x, float[] y, int n, float eps) {
        boolean[] keep = new boolean[n];
        keep[0] = true;
        keep[n - 1] = true;
        int[] stack = new int[Math.max(16, n * 4 + 16)];
        int sp = 0;
        stack[sp++] = 0;
        stack[sp++] = n - 1;
        while (sp >= 2) {
            int b = stack[--sp];
            int a = stack[--sp];
            if (b - a < 2) continue;
            float maxD = -1f;
            int idx = -1;
            for (int i = a + 1; i < b; i++) {
                float d = distToSegment(x[i], y[i], x[a], y[a], x[b], y[b]);
                if (d > maxD) {
                    maxD = d;
                    idx = i;
                }
            }
            if (idx > 0 && maxD > eps) {
                keep[idx] = true;
                if (sp + 4 <= stack.length) {
                    stack[sp++] = a;
                    stack[sp++] = idx;
                    stack[sp++] = idx;
                    stack[sp++] = b;
                }
            }
        }
        int cnt = 0;
        for (int i = 0; i < n; i++) if (keep[i]) cnt++;
        int[] out = new int[cnt];
        int k = 0;
        for (int i = 0; i < n; i++) if (keep[i]) out[k++] = i;
        return out;
    }

    private static float dist(float x0, float y0, float x1, float y1) {
        float dx = x1 - x0, dy = y1 - y0;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** 点到线段的距离。 */
    private static float distToSegment(float px, float py, float x0, float y0, float x1, float y1) {
        float dx = x1 - x0, dy = y1 - y0;
        float len2 = dx * dx + dy * dy;
        if (len2 < 1e-9f) return dist(px, py, x0, y0);
        float u = ((px - x0) * dx + (py - y0) * dy) / len2;
        if (u < 0f) u = 0f;
        else if (u > 1f) u = 1f;
        float qx = x0 + dx * u, qy = y0 + dy * u;
        return dist(px, py, qx, qy);
    }
}

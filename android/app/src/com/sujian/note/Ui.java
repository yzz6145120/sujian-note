package com.sujian.note;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

/** Ui —— dp、圆角/渐变/玻璃材质、字体与简单小控件。 */
public final class Ui {
    private Ui() {}

    public static final int BG_DARK = 0xFF141412;
    public static final int TEXT_MAIN = 0xFFF6F1E6;
    public static final int TEXT_SUB = 0xFF9A958A;
    public static final int ACCENT = 0xFFF06A4A;
    public static final int ACCENT_DEEP = 0xFFD9482B;
    public static final int INK = 0xFF1F1E1B;

    public static float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    public static int dpi(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable rr(int fill, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(radius);
        return g;
    }

    public static GradientDrawable rrStroke(int fill, float radius, int strokeColor, float strokeW) {
        GradientDrawable g = rr(fill, radius);
        if (strokeW > 0 && (strokeColor >>> 24) != 0) {
            g.setStroke(Math.max(1, Math.round(strokeW)), strokeColor);
        }
        return g;
    }

    public static GradientDrawable grad(int top, int bottom, float radius, int strokeColor, float strokeW) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        g.setCornerRadius(radius);
        if (strokeW > 0 && (strokeColor >>> 24) != 0) {
            g.setStroke(Math.max(1, Math.round(strokeW)), strokeColor);
        }
        return g;
    }

    public static GradientDrawable roundTop(int top, int bottom, float radiusTop) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        g.setCornerRadii(new float[]{radiusTop, radiusTop, radiusTop, radiusTop, 0, 0, 0, 0});
        return g;
    }

    /** 深色玻璃胶囊/面板： #f72c2b26 → #fa1b1a17 + 细白描边 + 全圆角。 */
    public static GradientDrawable glass(Context c, float radiusDp) {
        return grad(0xF72C2B26, 0xFA1B1A17, dp(c, radiusDp), 0x2EFFFFFF, dp(c, 1f));
    }

    public static GradientDrawable glassCapsule(Context c) {
        return glass(c, 999f);
    }

    public static GradientDrawable accent(Context c) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFFF06A4A, 0xFFD9482B});
        g.setCornerRadius(dp(c, 999f));
        return g;
    }

    public static GradientDrawable oval(int fill, int strokeColor, float strokeW) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        if (strokeW > 0) g.setStroke(Math.max(1, Math.round(strokeW)), strokeColor);
        return g;
    }

    public static ColorStateList tint(int color) {
        return ColorStateList.valueOf(color);
    }

    /** 载入矢量图标并按 tint 着色（独立 mutate，避免污染同资源的其它实例）。 */
    public static Drawable icon(Context c, int res, int color) {
        Drawable d = c.getDrawable(res);
        if (d == null) return null;
        d = d.mutate();
        d.setTint(color);
        return d;
    }

    public static Typeface serif() {
        return Typeface.create("serif", Typeface.NORMAL);
    }

    public static Typeface serifBold() {
        return Typeface.create("serif", Typeface.BOLD);
    }

    public static Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    public static Typeface sans() {
        return Typeface.create("sans-serif", Typeface.NORMAL);
    }

    /** HUD 里的 5dp 压力条。 */
    public static final class Bar extends View {
        public float value;
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        public Bar(Context c) {
            super(c);
            bg.setColor(0x2EFFFFFF);
            fg.setColor(ACCENT);
        }

        public void setValue(float v) {
            if (v < 0f) v = 0f;
            if (v > 1f) v = 1f;
            if (Math.abs(v - value) < 0.003f) return;
            value = v;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            float rad = h * 0.5f;
            r.set(0, 0, w, h);
            canvas.drawRoundRect(r, rad, rad, bg);
            if (value > 0.002f) {
                float fw = Math.max(h, w * value);
                r.set(0, 0, fw, h);
                float rr = Math.min(rad, fw * 0.5f);
                canvas.drawRoundRect(r, rr, rr, fg);
            }
        }
    }
}

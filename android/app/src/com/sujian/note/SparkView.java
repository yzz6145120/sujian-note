package com.sujian.note;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** SparkView —— HUD 48 点压感波形。 */
public class SparkView extends View {
    private final float[] data = new float[48];
    private int len;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;

    public SparkView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.3f * density);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setColor(0xFFF06A4A);
        base.setStyle(Paint.Style.STROKE);
        base.setStrokeWidth(Math.max(1f, density));
        base.setColor(0x24FFFFFF);
    }

    /** 传入按时间顺序（旧→新）的采样，长度 n。 */
    public void setData(float[] samples, int n) {
        int m = Math.min(Math.min(n, samples.length), data.length);
        if (m > 0) System.arraycopy(samples, 0, data, 0, m);
        len = m;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float midY = h * 0.5f;
        c.drawLine(0, midY, w, midY, base);
        if (len < 2) return;
        float padY = 2f * density;
        float top = padY;
        float bot = h - padY;
        float stepX = w / (float) (data.length - 1);
        path.rewind();
        for (int i = 0; i < len; i++) {
            float x = w - (len - 1 - i) * stepX;
            float v = data[i];
            if (v < 0f) v = 0f;
            if (v > 1f) v = 1f;
            float y = bot - (bot - top) * v;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        c.drawPath(path, line);
    }
}

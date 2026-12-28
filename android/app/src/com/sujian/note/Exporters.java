package com.sujian.note;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.pdf.PdfDocument;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Exporters —— 导出格式定义与编码：位图（PNG / JPG / WebP）与 PDF（A4 页面，可多页合并）。
 * 仅使用系统 API（Bitmap.compress、PdfDocument），零第三方依赖。
 */
public final class Exporters {
    public static final int FMT_PNG = 0;
    public static final int FMT_JPG = 1;
    public static final int FMT_WEBP = 2;
    public static final int FMT_SVG = 3;
    public static final int FMT_PDF = 4;
    public static final int FMT_JSON = 5;
    /** 纯文字稿（只导出识别替换 / 手动编辑后的文字，按行排序）。 */
    public static final int FMT_TXT = 6;
    public static final int FMT_COUNT = 7;

    public static final int QUALITY_JPG = 92;
    public static final int QUALITY_WEBP = 90;

    /** PDF 页面长边（pt，A4 ≈ 842pt）；短边按画布比例折算，页面与内容等比例无白边。 */
    public static final int PDF_LONG_EDGE_PT = 842;
    /** 写入 PDF 前把位图长边限制在此像素内，控制多页合并的内存与文件体积。 */
    public static final int PDF_MAX_BITMAP_PX = 2400;

    private Exporters() {
    }

    public static String nameOf(int fmt) {
        switch (fmt) {
            case FMT_PNG:
                return "PNG";
            case FMT_JPG:
                return "JPG";
            case FMT_WEBP:
                return "WebP";
            case FMT_SVG:
                return "SVG";
            case FMT_PDF:
                return "PDF";
            case FMT_JSON:
                return "JSON";
            case FMT_TXT:
                return "TXT";
            default:
                return "文件";
        }
    }

    public static String extOf(int fmt) {
        switch (fmt) {
            case FMT_PNG:
                return "png";
            case FMT_JPG:
                return "jpg";
            case FMT_WEBP:
                return "webp";
            case FMT_SVG:
                return "svg";
            case FMT_PDF:
                return "pdf";
            case FMT_JSON:
                return "json";
            case FMT_TXT:
                return "txt";
            default:
                return "bin";
        }
    }

    public static String mimeOf(int fmt) {
        switch (fmt) {
            case FMT_PNG:
                return "image/png";
            case FMT_JPG:
                return "image/jpeg";
            case FMT_WEBP:
                return "image/webp";
            case FMT_SVG:
                return "image/svg+xml";
            case FMT_PDF:
                return "application/pdf";
            case FMT_JSON:
                return "application/json";
            case FMT_TXT:
                return "text/plain";
            default:
                return "application/octet-stream";
        }
    }

    public static boolean isBitmap(int fmt) {
        return fmt == FMT_PNG || fmt == FMT_JPG || fmt == FMT_WEBP;
    }

    /** 当前系统支持的 WebP 无损/有损枚举（API 30+ 才有 WEBP_LOSSY）。 */
    @SuppressWarnings("deprecation")
    private static Bitmap.CompressFormat webpFormat() {
        if (Build.VERSION.SDK_INT >= 30) return Bitmap.CompressFormat.WEBP_LOSSY;
        return Bitmap.CompressFormat.WEBP;
    }

    /**
     * 把位图编码为指定格式的字节（PNG / JPG / WebP）。失败返回 null。
     * JPG/WebP 使用有损质量参数，PNG 忽略 quality。
     */
    public static byte[] encodeBitmap(Bitmap bmp, int fmt, int quality) {
        if (bmp == null || !isBitmap(fmt)) return null;
        Bitmap.CompressFormat cf;
        if (fmt == FMT_PNG) cf = Bitmap.CompressFormat.PNG;
        else if (fmt == FMT_JPG) cf = Bitmap.CompressFormat.JPEG;
        else cf = webpFormat();
        int q = Math.max(0, Math.min(100, quality));
        if (fmt == FMT_PNG) q = 100;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            if (!bmp.compress(cf, q, bos)) return null;
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 向 PdfDocument 追加一页：页面按位图比例适配 A4 长边（横图横页 / 竖图竖页，无白边），
     * 位图长边超过 PDF_MAX_BITMAP_PX 时先等比缩小以节省内存。失败返回 false。
     */
    public static boolean appendPdfPage(PdfDocument doc, Bitmap src, int pageNumber) {
        if (doc == null || src == null || src.isRecycled()) return false;
        Bitmap b = src;
        boolean scaled = false;
        try {
            int bw = src.getWidth();
            int bh = src.getHeight();
            if (bw <= 0 || bh <= 0) return false;
            int mx = Math.max(bw, bh);
            if (mx > PDF_MAX_BITMAP_PX) {
                float f = PDF_MAX_BITMAP_PX / (float) mx;
                int nw = Math.max(1, Math.round(bw * f));
                int nh = Math.max(1, Math.round(bh * f));
                b = Bitmap.createScaledBitmap(src, nw, nh, true);
                if (b == null) return false;
                scaled = true;
                bw = b.getWidth();
                bh = b.getHeight();
            }
            int pw;
            int ph;
            if (bw >= bh) {
                pw = PDF_LONG_EDGE_PT;
                ph = Math.max(1, Math.round(PDF_LONG_EDGE_PT * (bh / (float) bw)));
            } else {
                ph = PDF_LONG_EDGE_PT;
                pw = Math.max(1, Math.round(PDF_LONG_EDGE_PT * (bw / (float) bh)));
            }
            PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pw, ph, Math.max(1, pageNumber)).create();
            PdfDocument.Page page = doc.startPage(info);
            Canvas c = page.getCanvas();
            c.drawColor(Color.WHITE);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(b, null, new Rect(0, 0, pw, ph), p);
            doc.finishPage(page);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (scaled) {
                try {
                    b.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 把若干张整页画布位图合成为一份 PDF 字节流（每张一页，A4 比例）。无有效页返回 null。
     */
    public static byte[] buildPdf(List<Bitmap> pages, String title) {
        if (pages == null || pages.isEmpty()) return null;
        PdfDocument doc = new PdfDocument();
        try {
            int n = 0;
            for (Bitmap b : pages) {
                if (b != null && !b.isRecycled() && appendPdfPage(doc, b, n + 1)) n++;
            }
            if (n == 0) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            doc.writeTo(bos);
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                doc.close();
            } catch (Throwable ignored) {
            }
        }
    }
}

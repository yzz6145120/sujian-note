package com.sujian.note;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * HandwritingOcr —— 手写识别（Beta）：把整页位图交给百度智能云「手写文字识别」接口，取回纯文本。
 * 仅用系统 API（HttpURLConnection / org.json / android.util.Base64），零第三方依赖。
 * 凭证与 access_token 只存在本机 SharedPreferences；只有用户主动点「识别手写」时才会联网。
 */
public final class HandwritingOcr {
    private static final String PREFS = "sujian_ocr";
    private static final String K_AK = "ak";
    private static final String K_SK = "sk";
    private static final String K_TOKEN = "token";
    private static final String K_EXPIRE = "token_expire";

    private static final String TOKEN_URL = "https://aip.baidubce.com/oauth/2.0/token";
    private static final String OCR_URL = "https://aip.baidubce.com/rest/2.0/ocr/v1/handwriting";

    /** 上传图片长边上限（px）：满足接口 ≤4096 的约束，同时把 base64 体积压在 4MB 以内。 */
    private static final int MAX_EDGE = 2048;
    private static final int JPEG_QUALITY = 88;
    private static final int MAX_IMAGE_BYTES = 4 * 1024 * 1024;
    /** token 提前 60 秒视为过期。 */
    private static final long TOKEN_SKEW_MS = 60000L;

    private HandwritingOcr() {
    }

    /** 识别结果：成功带 text（可能为空串），失败带中文 error 文案。 */
    public static final class Result {
        public final boolean ok;
        public final String text;
        public final String error;

        private Result(boolean ok, String text, String error) {
            this.ok = ok;
            this.text = text;
            this.error = error;
        }

        static Result ok(String text) {
            return new Result(true, text == null ? "" : text, null);
        }

        static Result fail(String error) {
            return new Result(false, null, error == null || error.isEmpty() ? "未知错误" : error);
        }
    }

    private static final class OcrApiException extends Exception {
        final int code;

        OcrApiException(int code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    // ---------- 凭证 ----------

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String apiKey(Context c) {
        return prefs(c).getString(K_AK, "");
    }

    public static String secretKey(Context c) {
        return prefs(c).getString(K_SK, "");
    }

    public static boolean hasCredentials(Context c) {
        return !apiKey(c).isEmpty() && !secretKey(c).isEmpty();
    }

    /** 保存凭证并丢弃旧的 access_token（换凭证后必须重新取）。 */
    public static void setCredentials(Context c, String ak, String sk) {
        prefs(c).edit().putString(K_AK, ak).putString(K_SK, sk).remove(K_TOKEN).remove(K_EXPIRE).apply();
    }

    // ---------- 识别入口 ----------

    /**
     * 同步识别一张整页位图；必须在工作线程调用（内部有网络请求）。
     * 从不抛异常：所有失败都包成 Result.fail，文案可直接给用户看。
     */
    public static Result recognize(Context ctx, Bitmap page) {
        if (ctx == null || page == null || page.isRecycled()) return Result.fail("画布为空，无法识别");
        String ak = apiKey(ctx);
        String sk = secretKey(ctx);
        if (ak.isEmpty() || sk.isEmpty()) return Result.fail("尚未配置识别凭证（API Key / Secret Key）");

        byte[] jpg = prepareImage(page);
        if (jpg == null) return Result.fail("当前页渲染失败");
        if (jpg.length > MAX_IMAGE_BYTES) return Result.fail("当前页内容过多，图片超过 4MB，写少一点再试");

        String b64 = Base64.encodeToString(jpg, Base64.NO_WRAP);
        try {
            String token = token(ctx, ak, sk, false);
            try {
                return Result.ok(requestText(token, b64));
            } catch (OcrApiException e) {
                // 110 / 111：access_token 失效或过期，强制刷新后重试一次
                if (e.code == 110 || e.code == 111) {
                    token = token(ctx, ak, sk, true);
                    return Result.ok(requestText(token, b64));
                }
                throw e;
            }
        } catch (OcrApiException e) {
            return Result.fail(e.getMessage());
        } catch (IOException e) {
            return Result.fail("网络不可用或超时：" + brief(e));
        } catch (Throwable t) {
            return Result.fail("识别出错：" + brief(t));
        }
    }

    // ---------- 图片准备 ----------

    /** 整页位图 → 长边 ≤ MAX_EDGE 的 JPEG 字节；失败返回 null。不修改、不回收传入的位图。 */
    public static byte[] prepareImage(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) return null;
        int longEdge = Math.max(w, h);
        Bitmap b = src;
        boolean scaled = false;
        try {
            if (longEdge > MAX_EDGE) {
                float f = MAX_EDGE / (float) longEdge;
                int nw = Math.max(1, Math.round(w * f));
                int nh = Math.max(1, Math.round(h * f));
                b = Bitmap.createScaledBitmap(src, nw, nh, true);
                if (b == null) return null;
                scaled = b != src;
            }
            byte[] out = Exporters.encodeBitmap(b, Exporters.FMT_JPG, JPEG_QUALITY);
            if (out != null && out.length > MAX_IMAGE_BYTES) {
                out = Exporters.encodeBitmap(b, Exporters.FMT_JPG, 70);
            }
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            if (scaled) {
                try {
                    b.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ---------- 网络 ----------

    /** 取 access_token：优先用本机缓存（未过期），refresh=true 时强制向服务端重新申请。 */
    private static String token(Context ctx, String ak, String sk, boolean refresh) throws IOException, OcrApiException {
        SharedPreferences p = prefs(ctx);
        long now = System.currentTimeMillis();
        if (!refresh) {
            String cached = p.getString(K_TOKEN, "");
            if (!cached.isEmpty() && now < p.getLong(K_EXPIRE, 0L) - TOKEN_SKEW_MS) return cached;
        }
        String url = TOKEN_URL + "?grant_type=client_credentials&client_id=" + enc(ak) + "&client_secret=" + enc(sk);
        JSONObject j = parseJson(http("GET", url, null, null));
        String t = j.optString("access_token", "");
        if (t.isEmpty()) {
            String desc = j.optString("error_description", j.optString("error", ""));
            throw new OcrApiException(-1, "获取访问令牌失败：请检查 API Key / Secret Key 是否正确"
                    + (desc.isEmpty() ? "" : "（" + desc + "）"));
        }
        long exp = now + j.optLong("expires_in", 2592000L) * 1000L;
        p.edit().putString(K_TOKEN, t).putLong(K_EXPIRE, exp).apply();
        return t;
    }

    /** 调手写文字识别接口，返回拼好的文本（按行）。错误码转成中文 OcrApiException。 */
    private static String requestText(String token, String b64) throws IOException, OcrApiException {
        String form = "image=" + enc(b64) + "&detect_direction=true&recognize_granularity=big";
        String resp = http("POST", OCR_URL + "?access_token=" + enc(token), form, "application/x-www-form-urlencoded");
        JSONObject j = parseJson(resp);
        if (j.has("error_code")) {
            int code = j.optInt("error_code", -1);
            throw new OcrApiException(code, describeError(code, j.optString("error_msg", "")));
        }
        JSONArray arr = j.optJSONArray("words_result");
        StringBuilder sb = new StringBuilder();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String w = o.optString("words", "");
                if (w.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(w);
            }
        }
        return sb.toString();
    }

    private static JSONObject parseJson(String s) throws IOException {
        try {
            return new JSONObject(s);
        } catch (Throwable t) {
            throw new IOException("响应不是有效 JSON");
        }
    }

    private static String http(String method, String urlStr, String body, String contentType) throws IOException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(30000);
            c.setRequestMethod(method);
            c.setUseCaches(false);
            if (body != null) {
                byte[] data = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", contentType);
                c.setFixedLengthStreamingMode(data.length);
                OutputStream os = c.getOutputStream();
                try {
                    os.write(data);
                    os.flush();
                } finally {
                    try {
                        os.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = readAll(is);
            if (code >= 400) throw new IOException("HTTP " + code);
            return text;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try {
                is.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s == null ? "" : s;
        }
    }

    private static String brief(Throwable t) {
        String m = t.getMessage();
        if (m != null && !m.isEmpty()) return m.length() > 80 ? m.substring(0, 80) + "…" : m;
        return t.getClass().getSimpleName();
    }

    /** 百度 OCR 常见错误码 → 可以直接给用户看的中文提示。 */
    private static String describeError(int code, String msg) {
        switch (code) {
            case 17:
                return "今天的免费识别额度用完了，明天再试，或去百度智能云开通／购买";
            case 18:
                return "请求过于频繁（QPS 超限），等几秒再试";
            case 6:
                return "该应用没有手写文字识别权限：去百度智能云 → 文字识别 → 应用列表勾选「手写文字识别」";
            case 4:
                return "请求额度已用完或接口受限，去百度智能云控制台看一下";
            case 110:
            case 111:
                return "访问令牌已失效：检查 API Key / Secret Key 是否正确，或稍后重试";
            case 216200:
            case 216201:
            case 216202:
                return "图片格式或尺寸不符合接口要求：把背景换成「空白」（无底纹）再试";
            case 282810:
                return "图片质量太低，识别不出内容：把字写大一点或换空白背景再试";
            default:
                return "百度 OCR 返回错误 " + code + (msg.isEmpty() ? "" : "：" + msg);
        }
    }
}

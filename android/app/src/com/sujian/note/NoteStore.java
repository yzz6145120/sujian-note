package com.sujian.note;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * NoteStore —— 本地手稿库：filesDir/notes/&lt;id&gt;.json，原子写入（tmp → fsync → rename）。
 */
public final class NoteStore implements Ink.MediaLoader {
    public static final int VERSION = 2;
    public static final int THUMB_W = 480;
    public static final int THUMB_H = 278;
    public static final int MAX_TITLE = 24;
    public static final int MAX_FOLDER = 16;

    /** 笔侧键识别转换「低置信不转换」阈值：低于它的识别行保留手写、不替换。 */
    public static final float AUTO_CONF_MIN = 0.50f;
    public static final float AUTO_CONF_MAX = 0.95f;
    public static final float AUTO_CONF_STEP = 0.05f;
    public static final float AUTO_CONF_DEFAULT = 0.75f;

    /** 规范化阈值：吸附到 0.05 步长并夹在 [0.50, 0.95]；非法值回落到默认 0.75。 */
    public static float clampAutoConf(float v) {
        if (Float.isNaN(v) || v <= 0f) return AUTO_CONF_DEFAULT;
        float x = Math.round(v / AUTO_CONF_STEP) * AUTO_CONF_STEP;
        if (x < AUTO_CONF_MIN) x = AUTO_CONF_MIN;
        if (x > AUTO_CONF_MAX) x = AUTO_CONF_MAX;
        return x;
    }

    private final File dir;
    private final File trashDir;
    private final File foldersFile;
    private final File mediaDir;
    private final LinkedHashMap<String, Bitmap> mediaCache = new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 14;
        }
    };
    private int seq = 0;

    /** 无级粗细规范化：<= 0.05 视为未设置（用档位预设），否则夹到 [lo, hi]。 */
    public static float clampWidth(float w, float lo, float hi) {
        if (!(w > 0.05f)) return 0f;
        if (w < lo) w = lo;
        if (w > hi) w = hi;
        return w;
    }

    public static final class Meta {
        public String id = "";
        public String title = "";
        public long updatedAt;
        public int count;
        /** 所属文件夹 id；"" = 未分类（根目录）。 */
        public String folder = "";
        /** 置顶 / 星标。 */
        public boolean pinned = false;
    }

    /** 手稿文件夹（仅分组元数据；手稿本身仍平铺在 notes/ 下）。 */
    public static final class Folder {
        public String id = "";
        public String name = "";
        public long createdAt;
    }

    public static final class NoteData {
        public String id = "";
        public String title = "";
        public long updatedAt;
        /** 所属文件夹 id；"" = 未分类（根目录）。 */
        public String folder = "";
        /** 置顶 / 星标。 */
        public boolean pinned = false;
        public ArrayList<Ink.Stroke> strokes = new ArrayList<>();

        public String tool = "pen";

        public String penColor = Ink.PEN_COLORS[0];
        public String penCustom = null;
        public int penSize = 1;
        public boolean penTaper = true;
        /** 画笔无级粗细（基准整宽，世界单位）；<= 0 用 size 档位预设（1.11.0）。 */
        public float penWidth = 0f;
        /** 铅笔 / 颗粒纹理笔（1.11.0）。 */
        public boolean penPencil = false;

        public String hlColor = Ink.HL_COLORS[0];
        public String hlCustom = null;
        public int hlSize = 0;
        /** 荧光笔无级粗细；<= 0 用 size 档位预设（1.11.0）。 */
        public float hlWidth = 0f;

        public boolean eraserWhole = false;
        public int eraserSize = 0;

        public boolean powerSave = false;
        public boolean hudVisible = true;
        /** 停笔后图形规整（直线/矩形/圆椭圆/三角形）。 */
        public boolean shapeSnap = true;
        /** 笔侧键识别转换：写完一句后单击笔侧键，把最近写完的一句识别并替换为楷体文字（不按则默认不转换）。 */
        public boolean btnOcr = true;
        /** 连笔 / 草书识别（宽容档参数：放松切行、不切高行、补白更宽、阈值更松、词级回退）。 */
        public boolean cursiveOcr = false;
        /** 笔侧键识别转换：置信度低于此阈值的行不转换（保留手写）。 */
        public float autoConfThreshold = AUTO_CONF_DEFAULT;
        /** 识别后保留手写：只加隐形文字层（可搜索 / 导出 TXT），不替换笔迹。 */
        public boolean ocrKeepInk = false;

        // 背景：0 点阵纸 / 1 横格线 / 2 空白 + 背景色（HEX）
        public int paperStyle = Ink.PAPER_RULED;
        public String paperColor = Ink.PAPER_DEFAULT;

        public float vs = 0f;
        public float vtx = 0f;
        public float vty = 0f;
        public boolean fitted = false;
    }

    public NoteStore(Context ctx) {
        dir = new File(ctx.getFilesDir(), "notes");
        if (!dir.exists()) dir.mkdirs();
        trashDir = new File(ctx.getFilesDir(), "trash");
        if (!trashDir.exists()) trashDir.mkdirs();
        foldersFile = new File(ctx.getFilesDir(), "folders.json");
        mediaDir = new File(ctx.getFilesDir(), "media");
        if (!mediaDir.exists()) mediaDir.mkdirs();
        Ink.initTextFont(ctx); // 缩略图里的文本对象需要手写楷体
        Ink.setMediaLoader(this); // 图片对象（TYPE_IMAGE）的位图 / 字节读取
    }

    // ---------- 基础 ----------
    private File jsonFile(String id) {
        return new File(dir, id + ".json");
    }

    private File thumbFile(String id) {
        return new File(dir, id + ".thumb.png");
    }

    private String genId() {
        String id;
        do {
            id = "n" + Long.toString(System.currentTimeMillis(), 36)
                    + Integer.toString(seq++ % 36, 36)
                    + Integer.toString((int) (Math.random() * 1296), 36);
        } while (jsonFile(id).exists());
        return id;
    }

    public static String trimTitle(String s) {
        if (s == null) return "未命名";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        if (t.isEmpty()) return "未命名";
        if (t.length() > MAX_TITLE) t = t.substring(0, MAX_TITLE).trim();
        return t;
    }

    public static String trimFolderName(String s) {
        if (s == null) return "新建文件夹";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        if (t.isEmpty()) return "新建文件夹";
        if (t.length() > MAX_FOLDER) t = t.substring(0, MAX_FOLDER).trim();
        return t;
    }

    public static String formatTime(long ms) {
        Calendar now = Calendar.getInstance();
        Calendar t = Calendar.getInstance();
        t.setTimeInMillis(ms);
        String hm = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(ms));
        boolean sameDay = now.get(Calendar.YEAR) == t.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR);
        if (sameDay) return "今天 " + hm;
        return new SimpleDateFormat("MM-dd", Locale.US).format(new Date(ms)) + " " + hm;
    }

    // ---------- 创建 / 列表 / 读写 ----------
    /** 新建空手稿：标题「手稿 N」（N = 已有最大编号 +1），写入空文件。 */
    public Meta create(float density) {
        return create(density, "");
    }

    /** 新建空手稿并放入指定文件夹（folderId 为空或不存在则放未分类）。 */
    public Meta create(float density, String folderId) {
        NoteData d = new NoteData();
        d.id = genId();
        d.title = nextTitle();
        d.updatedAt = System.currentTimeMillis();
        d.vs = density;
        d.vtx = 120f * density;
        d.vty = 96f * density;
        d.fitted = false;
        String f = folderId == null ? "" : folderId;
        if (!f.isEmpty() && !folderExists(f)) f = "";
        d.folder = f;
        write(d);
        return metaOf(d);
    }

    private String nextTitle() {
        int max = 0;
        for (Meta m : list()) {
            String t = m.title;
            if (t != null && t.startsWith("手稿")) {
                String rest = t.substring(2).trim();
                try {
                    int v = Integer.parseInt(rest);
                    if (v > max) max = v;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return "手稿 " + (max + 1);
    }

    public List<Meta> list() {
        ArrayList<Meta> out = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                String name = f.getName();
                if (!name.endsWith(".json") || f.length() == 0) continue;
                String s = readText(f);
                if (s == null) continue;
                try {
                    JSONObject o = new JSONObject(s);
                    Meta m = new Meta();
                    m.id = name.substring(0, name.length() - 5);
                    m.title = trimTitle(o.optString("title", "未命名"));
                    m.updatedAt = o.optLong("updatedAt", f.lastModified());
                    m.folder = o.optString("folder", "");
                    if (m.folder == null) m.folder = "";
                    m.pinned = o.optBoolean("pinned", false);
                    JSONArray strokes = o.optJSONArray("strokes");
                    m.count = strokes == null ? 0 : strokes.length();
                    out.add(m);
                } catch (Exception ignored) {
                }
            }
        }
        Collections.sort(out, new Comparator<Meta>() {
            @Override
            public int compare(Meta a, Meta b) {
                if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
                return Long.compare(b.updatedAt, a.updatedAt);
            }
        });
        return out;
    }

    /** 手稿库排序：0 = 最近更新（置顶仍排最前），1 = 按名称，2 = 按笔迹数（多 → 少）。 */
    public static void sortMetas(List<Meta> list, final int mode) {
        if (list == null || mode == 0) return;
        Collections.sort(list, new Comparator<Meta>() {
            @Override
            public int compare(Meta a, Meta b) {
                if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
                if (mode == 1) {
                    String ta = a.title == null ? "" : a.title;
                    String tb = b.title == null ? "" : b.title;
                    int c = ta.compareToIgnoreCase(tb);
                    return c != 0 ? c : Long.compare(b.updatedAt, a.updatedAt);
                }
                int c = Integer.compare(b.count, a.count);
                return c != 0 ? c : Long.compare(b.updatedAt, a.updatedAt);
            }
        });
    }

    private Meta metaOf(NoteData d) {
        Meta m = new Meta();
        m.id = d.id;
        m.title = d.title;
        m.updatedAt = d.updatedAt;
        m.count = d.strokes == null ? 0 : d.strokes.size();
        m.folder = d.folder == null ? "" : d.folder;
        m.pinned = d.pinned;
        return m;
    }

    public NoteData read(String id) {
        if (id == null) return null;
        File f = jsonFile(id);
        if (!f.exists()) return null;
        String s = readText(f);
        if (s == null) return null;
        try {
            NoteData d = fromJson(new JSONObject(s));
            d.id = id;
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    private String readText(File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    // ---------- 序列化 ----------
    public static JSONObject toJson(NoteData d) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("v", VERSION);
        o.put("title", d.title == null ? "" : d.title);
        o.put("updatedAt", d.updatedAt);
        o.put("folder", d.folder == null ? "" : d.folder);
        o.put("pinned", d.pinned);
        o.put("strokes", Ink.strokesToJson(d.strokes == null ? new ArrayList<Ink.Stroke>() : d.strokes));
        o.put("tool", d.tool == null ? "pen" : d.tool);

        JSONObject pen = new JSONObject();
        pen.put("color", d.penColor == null ? Ink.PEN_COLORS[0] : d.penColor);
        pen.put("custom", d.penCustom == null ? JSONObject.NULL : d.penCustom);
        pen.put("size", Ink.clampSize(d.penSize));
        pen.put("taper", d.penTaper);
        if (d.penPencil) pen.put("pencil", true);
        if (d.penWidth > 0.05f) pen.put("w", Math.round(d.penWidth * 100f) / 100.0);
        o.put("pen", pen);

        JSONObject hl = new JSONObject();
        hl.put("color", d.hlColor == null ? Ink.HL_COLORS[0] : d.hlColor);
        hl.put("custom", d.hlCustom == null ? JSONObject.NULL : d.hlCustom);
        hl.put("size", Ink.clampSize(d.hlSize));
        if (d.hlWidth > 0.05f) hl.put("w", Math.round(d.hlWidth * 100f) / 100.0);
        o.put("hl", hl);

        JSONObject er = new JSONObject();
        er.put("whole", d.eraserWhole);
        er.put("size", Ink.clampSize(d.eraserSize));
        o.put("eraser", er);

        o.put("powerSave", d.powerSave);
        o.put("hudVisible", d.hudVisible);
        o.put("shapeSnap", d.shapeSnap);
        o.put("btnOcr", d.btnOcr);
        o.put("cursiveOcr", d.cursiveOcr);
        o.put("ocrKeepInk", d.ocrKeepInk);
        o.put("autoConfThreshold", Math.round(clampAutoConf(d.autoConfThreshold) * 100f) / 100.0);

        JSONObject paper = new JSONObject();
        paper.put("style", Ink.clampPaperStyle(d.paperStyle));
        paper.put("color", Ink.normPaperColor(d.paperColor));
        o.put("paper", paper);

        JSONObject v = new JSONObject();
        v.put("vs", Math.round(d.vs * 1000f) / 1000.0);
        v.put("vtx", Math.round(d.vtx * 100f) / 100.0);
        v.put("vty", Math.round(d.vty * 100f) / 100.0);
        v.put("fitted", d.fitted);
        o.put("view", v);
        return o;
    }

    public static NoteData fromJson(JSONObject o) {
        NoteData d = new NoteData();
        d.title = trimTitle(o.optString("title", "未命名"));
        d.updatedAt = o.optLong("updatedAt", System.currentTimeMillis());
        d.folder = o.optString("folder", "");
        if (d.folder == null) d.folder = "";
        d.pinned = o.optBoolean("pinned", false);
        d.strokes = Ink.strokesFromJson(o.optJSONArray("strokes"));
        d.tool = o.optString("tool", "pen");

        JSONObject pen = o.optJSONObject("pen");
        if (pen != null) {
            d.penColor = pen.optString("color", Ink.PEN_COLORS[0]);
            String c = pen.isNull("custom") ? null : pen.optString("custom", null);
            d.penCustom = (c == null || c.isEmpty()) ? null : c;
            d.penSize = Ink.clampSize(pen.optInt("size", 1));
            d.penTaper = pen.optBoolean("taper", true);
            d.penPencil = pen.optBoolean("pencil", false);
            d.penWidth = clampWidth((float) pen.optDouble("w", 0), 1f, 24f);
        }
        JSONObject hl = o.optJSONObject("hl");
        if (hl != null) {
            d.hlColor = hl.optString("color", Ink.HL_COLORS[0]);
            String c = hl.isNull("custom") ? null : hl.optString("custom", null);
            d.hlCustom = (c == null || c.isEmpty()) ? null : c;
            d.hlSize = Ink.clampSize(hl.optInt("size", 0));
            d.hlWidth = clampWidth((float) hl.optDouble("w", 0), 4f, 64f);
        }
        JSONObject er = o.optJSONObject("eraser");
        if (er != null) {
            d.eraserWhole = er.optBoolean("whole", false);
            d.eraserSize = Ink.clampSize(er.optInt("size", 0));
        }
        d.powerSave = o.optBoolean("powerSave", false);
        d.hudVisible = o.optBoolean("hudVisible", true);
        d.shapeSnap = o.optBoolean("shapeSnap", true);
        d.btnOcr = o.optBoolean("btnOcr", true);
        d.cursiveOcr = o.optBoolean("cursiveOcr", false);
        d.ocrKeepInk = o.optBoolean("ocrKeepInk", false);
        d.autoConfThreshold = clampAutoConf((float) o.optDouble("autoConfThreshold", AUTO_CONF_DEFAULT));
        JSONObject paper = o.optJSONObject("paper");
        if (paper != null) {
            d.paperStyle = Ink.clampPaperStyle(paper.optInt("style", Ink.PAPER_RULED));
            d.paperColor = Ink.normPaperColor(paper.optString("color", Ink.PAPER_DEFAULT));
        }
        JSONObject v = o.optJSONObject("view");
        if (v != null) {
            d.vs = (float) v.optDouble("vs", 0);
            d.vtx = (float) v.optDouble("vtx", 0);
            d.vty = (float) v.optDouble("vty", 0);
            d.fitted = v.optBoolean("fitted", false);
        }
        return d;
    }

    // ---------- 写入（原子 + 缩略图） ----------
    public void write(NoteData d) {
        if (!writeJsonOnly(d)) return;
        // 缩略图（失败不影响主文件）
        try {
            Bitmap th = Ink.renderThumbnail(d.strokes == null ? new ArrayList<Ink.Stroke>() : d.strokes,
                    THUMB_W, THUMB_H, d.paperStyle, d.paperColor);
            File ttmp = new File(dir, d.id + ".thumb.tmp");
            File tdst = thumbFile(d.id);
            FileOutputStream fos = new FileOutputStream(ttmp);
            try {
                th.compress(Bitmap.CompressFormat.PNG, 90, fos);
                fos.flush();
            } finally {
                fos.close();
                th.recycle();
            }
            if (tdst.exists()) tdst.delete();
            if (!ttmp.renameTo(tdst)) {
                copyFile(ttmp, tdst);
                ttmp.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 只原子写手稿 JSON（不动 updatedAt、不重画缩略图）：移动文件夹、改归属等元数据操作用。 */
    private boolean writeJsonOnly(NoteData d) {
        if (d == null || d.id == null || d.id.isEmpty()) return false;
        File tmp = new File(dir, d.id + ".json.tmp");
        File dst = jsonFile(d.id);
        try {
            String json = toJson(d).toString();
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(json.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                try {
                    fos.getFD().sync();
                } catch (Exception ignored) {
                }
            } finally {
                fos.close();
            }
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) {
                copyFile(tmp, dst);
                tmp.delete();
            }
            return true;
        } catch (Exception ignored) {
            try {
                if (tmp.exists()) tmp.delete();
            } catch (Exception ignored2) {
            }
            return false;
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            out.flush();
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
            try {
                out.close();
            } catch (Exception ignored) {
            }
        }
    }

    // ---------- 无损导出 / 导入（.json = 原始手稿 JSON，完整保留笔迹点列与全部设置；兼容旧 .sujian） ----------
    /** 读取某份手稿的原始 JSON 文本；原样导出，不经二次解析，保证逐字节无损。 */
    public String exportJson(String id) {
        if (id == null) return null;
        File f = jsonFile(id);
        if (!f.exists() || f.length() == 0) return null;
        return readText(f);
    }

    /**
     * 导入一份无损导出的手稿（支持素笺原始 JSON 或带 note 字段的封装 JSON）。
     * 分配全新 id，保留标题、全部笔迹、压感、工具设置与视图设置；写入后自动生成缩略图。
     */
    public Meta importJson(String raw, float density) {
        return importJson(raw, density, "");
    }

    /** 导入手稿并放入指定文件夹（folderId 为空或不存在则放未分类）。 */
    public Meta importJson(String raw, float density, String folderId) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.isEmpty() || !t.startsWith("{")) return null;
        try {
            JSONObject root = new JSONObject(t);
            JSONObject note = root.optJSONObject("note");
            if (note == null) note = root;
            if (!note.has("strokes")) return null;
            NoteData d = fromJson(note);
            d.id = genId();
            d.updatedAt = System.currentTimeMillis();
            String f = folderId == null ? "" : folderId;
            if (!f.isEmpty() && !folderExists(f)) f = "";
            d.folder = f;
            if (d.title == null || d.title.trim().isEmpty()) d.title = "未命名";
            if (d.vs <= 0f) {
                d.vs = density > 0f ? density : 1f;
                d.vtx = 120f * d.vs;
                d.vty = 96f * d.vs;
                d.fitted = false;
            }
            write(d);
            return metaOf(d);
        } catch (Throwable t2) {
            return null;
        }
    }

    // ---------- 操作 ----------
    public Meta duplicate(String id) {
        NoteData d = read(id);
        if (d == null) return null;
        NoteData n = new NoteData();
        n.id = genId();
        n.title = trimTitle(d.title + " 副本");
        n.updatedAt = System.currentTimeMillis();
        n.folder = d.folder == null ? "" : d.folder;
        n.pinned = d.pinned;
        n.strokes = new ArrayList<>();
        for (Ink.Stroke s : d.strokes) n.strokes.add(s.copy());
        n.tool = d.tool;
        n.penColor = d.penColor;
        n.penCustom = d.penCustom;
        n.penSize = d.penSize;
        n.penTaper = d.penTaper;
        n.hlColor = d.hlColor;
        n.hlCustom = d.hlCustom;
        n.hlSize = d.hlSize;
        n.eraserWhole = d.eraserWhole;
        n.eraserSize = d.eraserSize;
        n.powerSave = d.powerSave;
        n.hudVisible = d.hudVisible;
        n.shapeSnap = d.shapeSnap;
        n.btnOcr = d.btnOcr;
        n.cursiveOcr = d.cursiveOcr;
        n.ocrKeepInk = d.ocrKeepInk;
        n.autoConfThreshold = clampAutoConf(d.autoConfThreshold);
        n.paperStyle = d.paperStyle;
        n.paperColor = d.paperColor;
        n.vs = d.vs;
        n.vtx = d.vtx;
        n.vty = d.vty;
        n.fitted = d.fitted;
        write(n);
        return metaOf(n);
    }

    public Meta rename(String id, String title) {
        NoteData d = read(id);
        if (d == null) return null;
        d.title = trimTitle(title);
        long keep = d.updatedAt;
        write(d);
        d.updatedAt = keep;
        return metaOf(d);
    }

    /** 删除手稿 → 先移入回收站（trash/），可在库的回收站里恢复。 */
    public void delete(String id) {
        if (id == null || id.isEmpty()) return;
        if (!trashDir.exists()) trashDir.mkdirs();
        File j = new File(dir, id + ".json");
        File tj = new File(trashDir, id + ".json");
        if (j.exists()) {
            if (tj.exists()) tj.delete();
            if (!j.renameTo(tj)) {
                try {
                    copyFile(j, tj);
                    j.delete();
                } catch (Exception ignored) {
                }
            }
        }
        File th = new File(dir, id + ".thumb.png");
        File tth = new File(trashDir, id + ".thumb.png");
        if (th.exists()) {
            if (tth.exists()) tth.delete();
            if (!th.renameTo(tth)) {
                try {
                    copyFile(th, tth);
                    th.delete();
                } catch (Exception ignored) {
                }
            }
        }
        for (String e : new String[]{".json.tmp", ".thumb.tmp"}) {
            File f = new File(dir, id + e);
            if (f.exists()) f.delete();
        }
    }

    /** 回收站手稿列表（按进入回收站的时间倒序；updatedAt 取文件修改时间）。 */
    public List<Meta> listTrash() {
        ArrayList<Meta> out = new ArrayList<>();
        File[] files = trashDir == null ? null : trashDir.listFiles();
        if (files != null) {
            for (File f : files) {
                String name = f.getName();
                if (!name.endsWith(".json") || f.length() == 0) continue;
                String s = readText(f);
                if (s == null) continue;
                try {
                    JSONObject o = new JSONObject(s);
                    Meta m = new Meta();
                    m.id = name.substring(0, name.length() - 5);
                    m.title = trimTitle(o.optString("title", "未命名"));
                    m.updatedAt = f.lastModified();
                    m.folder = o.optString("folder", "");
                    if (m.folder == null) m.folder = "";
                    m.pinned = o.optBoolean("pinned", false);
                    JSONArray strokes = o.optJSONArray("strokes");
                    m.count = strokes == null ? 0 : strokes.length();
                    out.add(m);
                } catch (Exception ignored) {
                }
            }
        }
        Collections.sort(out, new Comparator<Meta>() {
            @Override
            public int compare(Meta a, Meta b) {
                return Long.compare(b.updatedAt, a.updatedAt);
            }
        });
        return out;
    }

    public int trashCount() {
        File[] files = trashDir == null ? null : trashDir.listFiles();
        int n = 0;
        if (files != null) {
            for (File f : files) {
                if (f.getName().endsWith(".json") && f.length() > 0) n++;
            }
        }
        return n;
    }

    /** 从回收站恢复手稿；原 id 占用时改名恢复为新 id。返回恢复后的 Meta，失败返回 null。 */
    public Meta restoreFromTrash(String id) {
        if (id == null || id.isEmpty()) return null;
        File tj = new File(trashDir, id + ".json");
        if (!tj.exists()) return null;
        String s = readText(tj);
        if (s == null) return null;
        String targetId = id;
        while (jsonFile(targetId).exists()) targetId = genId();
        File dst = jsonFile(targetId);
        boolean ok = tj.renameTo(dst);
        if (!ok) {
            try {
                copyFile(tj, dst);
                tj.delete();
                ok = true;
            } catch (Exception ignored) {
            }
        }
        if (!ok) return null;
        File tth = new File(trashDir, id + ".thumb.png");
        File th = thumbFile(targetId);
        if (tth.exists()) {
            if (th.exists()) th.delete();
            if (!tth.renameTo(th)) {
                try {
                    copyFile(tth, th);
                    tth.delete();
                } catch (Exception ignored) {
                }
            }
        }
        NoteData d = read(targetId);
        if (d == null) return null;
        // 还原到已不存在的文件夹时退回未分类
        if (d.folder != null && !d.folder.isEmpty() && !folderExists(d.folder)) {
            d.folder = "";
            writeJsonOnly(d);
        }
        return metaOf(d);
    }

    /** 彻底删除回收站里的一份手稿。 */
    public void deleteForever(String id) {
        if (id == null || id.isEmpty()) return;
        for (String e : new String[]{".json", ".thumb.png"}) {
            File f = new File(trashDir, id + e);
            if (f.exists()) f.delete();
        }
    }

    /** 清空回收站。 */
    public void emptyTrash() {
        File[] files = trashDir == null ? null : trashDir.listFiles();
        if (files != null) {
            for (File f : files) f.delete();
        }
    }

    /** 置顶 / 取消置顶（不改 updatedAt，不重画缩略图）。 */
    public boolean setPinned(String id, boolean pinned) {
        if (id == null || id.isEmpty()) return false;
        NoteData d = read(id);
        if (d == null) return false;
        if (d.pinned == pinned) return true;
        d.pinned = pinned;
        return writeJsonOnly(d);
    }

    /** 读取缩略图；不存在时按当前笔迹即时渲染并落盘。 */
    public Bitmap readThumb(String id) {
        Bitmap b = null;
        File tf = thumbFile(id);
        if (tf.exists() && tf.length() > 0) {
            try {
                b = BitmapFactory.decodeFile(tf.getAbsolutePath());
            } catch (Throwable ignored) {
            }
        }
        if (b != null) return b;
        NoteData d = read(id);
        if (d == null) return null;
        try {
            b = Ink.renderThumbnail(d.strokes, THUMB_W, THUMB_H, d.paperStyle, d.paperColor);
            File ttmp = new File(dir, id + ".thumb.tmp");
            FileOutputStream fos = new FileOutputStream(ttmp);
            try {
                b.compress(Bitmap.CompressFormat.PNG, 90, fos);
                fos.flush();
            } finally {
                fos.close();
            }
            if (tf.exists()) tf.delete();
            if (!ttmp.renameTo(tf)) {
                ttmp.delete();
            }
        } catch (Throwable ignored) {
        }
        return b;
    }

    // ---------- 文件夹 ----------
    /** 列出全部文件夹（按创建时间升序）。 */
    public List<Folder> listFolders() {
        ArrayList<Folder> out = new ArrayList<>();
        if (foldersFile == null || !foldersFile.exists() || foldersFile.length() == 0) return out;
        String s = readText(foldersFile);
        if (s == null) return out;
        try {
            JSONObject root = new JSONObject(s);
            JSONArray arr = root.optJSONArray("folders");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Folder f = new Folder();
                    f.id = o.optString("id", "");
                    if (f.id.isEmpty()) continue;
                    f.name = trimFolderName(o.optString("name", "文件夹"));
                    f.createdAt = o.optLong("createdAt", 0L);
                    out.add(f);
                }
            }
        } catch (Exception ignored) {
        }
        Collections.sort(out, new Comparator<Folder>() {
            @Override
            public int compare(Folder a, Folder b) {
                int c = Long.compare(a.createdAt, b.createdAt);
                return c != 0 ? c : a.id.compareTo(b.id);
            }
        });
        return out;
    }

    private void saveFolders(List<Folder> fs) {
        File tmp = new File(foldersFile.getParentFile(), foldersFile.getName() + ".tmp");
        try {
            JSONObject root = new JSONObject();
            root.put("v", 1);
            JSONArray arr = new JSONArray();
            for (Folder f : fs) {
                JSONObject o = new JSONObject();
                o.put("id", f.id);
                o.put("name", f.name);
                o.put("createdAt", f.createdAt);
                arr.put(o);
            }
            root.put("folders", arr);
            String json = root.toString();
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(json.getBytes(StandardCharsets.UTF_8));
                fos.flush();
                try {
                    fos.getFD().sync();
                } catch (Exception ignored) {
                }
            } finally {
                fos.close();
            }
            if (foldersFile.exists()) foldersFile.delete();
            if (!tmp.renameTo(foldersFile)) {
                copyFile(tmp, foldersFile);
                tmp.delete();
            }
        } catch (Exception ignored) {
            try {
                if (tmp.exists()) tmp.delete();
            } catch (Exception ignored2) {
            }
        }
    }

    public boolean folderExists(String id) {
        if (id == null || id.isEmpty()) return false;
        for (Folder f : listFolders()) {
            if (id.equals(f.id)) return true;
        }
        return false;
    }

    private String genFolderId() {
        String id;
        do {
            id = "f" + Long.toString(System.currentTimeMillis(), 36)
                    + Integer.toString((int) (Math.random() * 46656), 36);
        } while (folderExists(id));
        return id;
    }

    private static boolean folderNameExists(List<Folder> fs, String nm, String exceptId) {
        for (Folder f : fs) {
            if (f.id.equals(exceptId)) continue;
            if (f.name.equals(nm)) return true;
        }
        return false;
    }

    /** 同名自动加序号（「笔记 2」「笔记 3」…），长度不超过 MAX_FOLDER。 */
    private static String uniqueFolderName(List<Folder> fs, String name, String exceptId) {
        String nm = trimFolderName(name);
        if (!folderNameExists(fs, nm, exceptId)) return nm;
        String base = nm;
        int idx = 2;
        while (true) {
            String suffix = " " + idx;
            int maxBase = Math.max(1, MAX_FOLDER - suffix.length());
            nm = (base.length() > maxBase ? base.substring(0, maxBase).trim() : base) + suffix;
            if (!folderNameExists(fs, nm, exceptId)) return nm;
            idx++;
        }
    }

    /** 新建文件夹（重名自动加序号）。 */
    public Folder createFolder(String name) {
        List<Folder> fs = listFolders();
        Folder f = new Folder();
        f.id = genFolderId();
        f.name = uniqueFolderName(fs, name, null);
        f.createdAt = System.currentTimeMillis();
        fs.add(f);
        saveFolders(fs);
        return f;
    }

    /** 重命名文件夹（重名自动加序号）。 */
    public Folder renameFolder(String id, String name) {
        if (id == null || id.isEmpty()) return null;
        List<Folder> fs = listFolders();
        Folder hit = null;
        for (Folder f : fs) {
            if (f.id.equals(id)) {
                hit = f;
                break;
            }
        }
        if (hit == null) return null;
        hit.name = uniqueFolderName(fs, name, id);
        saveFolders(fs);
        return hit;
    }

    /** 删除文件夹：里面手稿保留并移到未分类（根目录），不删任何手稿。 */
    public boolean deleteFolder(String id) {
        if (id == null || id.isEmpty()) return false;
        List<Folder> fs = listFolders();
        boolean found = false;
        for (int i = fs.size() - 1; i >= 0; i--) {
            if (fs.get(i).id.equals(id)) {
                fs.remove(i);
                found = true;
            }
        }
        if (!found) return false;
        for (Meta m : list()) {
            if (id.equals(m.folder)) moveNote(m.id, "");
        }
        saveFolders(fs);
        return true;
    }

    /** 把手稿移到指定文件夹（folderId 空 = 未分类）；目标不存在或本就在该文件夹返回 false。 */
    public boolean moveNote(String id, String folderId) {
        if (id == null || id.isEmpty()) return false;
        String target = folderId == null ? "" : folderId;
        if (!target.isEmpty() && !folderExists(target)) return false;
        NoteData d = read(id);
        if (d == null) return false;
        String cur = d.folder == null ? "" : d.folder;
        if (target.equals(cur)) return false;
        d.folder = target;
        return writeJsonOnly(d);
    }

    /** 批量移动手稿；返回实际改变了归属的手稿数。 */
    public int moveNotes(Collection<String> ids, String folderId) {
        if (ids == null || ids.isEmpty()) return 0;
        String target = folderId == null ? "" : folderId;
        if (!target.isEmpty() && !folderExists(target)) return 0;
        int n = 0;
        for (String id : ids) {
            if (moveNote(id, target)) n++;
        }
        return n;
    }

    // ---------- 整库备份 / 恢复（zip，走 SAF 流，不需要存储权限） ----------
    public static final class RestoreStats {
        public int notes;
        public int skipped;
        public int failed;
        public int folders;
        public int media;
    }

    private static void putZip(ZipOutputStream zos, String name, byte[] data) throws Exception {
        ZipEntry e = new ZipEntry(name);
        e.setTime(0L);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    /** 把整个手稿库打包成 zip 写到 out（manifest + folders.json + notes/*.json + notes/*.thumb.png）。不关闭 out。 */
    public int writeBackup(OutputStream out) throws Exception {
        ZipOutputStream zos = new ZipOutputStream(out);
        File[] files = dir.listFiles();
        int count = 0;
        ArrayList<File> jsons = new ArrayList<>();
        ArrayList<File> thumbs = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                String n = f.getName();
                if (n.endsWith(".json") && f.length() > 0) {
                    jsons.add(f);
                    count++;
                } else if (n.endsWith(".thumb.png") && f.length() > 0) {
                    thumbs.add(f);
                }
            }
        }
        JSONObject mf = new JSONObject();
        mf.put("app", "sujian");
        mf.put("kind", "library-backup");
        mf.put("v", 1);
        mf.put("exportedAt", System.currentTimeMillis());
        mf.put("notes", count);
        putZip(zos, "manifest.json", mf.toString().getBytes(StandardCharsets.UTF_8));
        if (foldersFile.exists() && foldersFile.length() > 0) {
            String ft = readText(foldersFile);
            if (ft != null) putZip(zos, "folders.json", ft.getBytes(StandardCharsets.UTF_8));
        }
        for (File f : jsons) {
            String txt = readText(f);
            if (txt != null) putZip(zos, "notes/" + f.getName(), txt.getBytes(StandardCharsets.UTF_8));
        }
        for (File f : thumbs) {
            try {
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
                in.close();
                putZip(zos, "notes/" + f.getName(), bos.toByteArray());
            } catch (Exception ignored) {
            }
        }
        // 图片对象引用的媒体文件（1.11.0）：media/<文件名>
        File[] mfs = mediaDir.listFiles();
        if (mfs != null) {
            for (File f : mfs) {
                if (!f.isFile() || f.length() <= 0 || !safeMediaName(f.getName())) continue;
                try {
                    FileInputStream in = new FileInputStream(f);
                    try {
                        ZipEntry e = new ZipEntry("media/" + f.getName());
                        e.setTime(0L);
                        zos.putNextEntry(e);
                        byte[] buf = new byte[16384];
                        int r;
                        while ((r = in.read(buf)) > 0) zos.write(buf, 0, r);
                        zos.closeEntry();
                    } finally {
                        in.close();
                    }
                } catch (Exception ignored) {
                }
            }
        }
        zos.finish();
        zos.flush();
        return count;
    }

    private static boolean safeBackupId(String id) {
        if (id == null || id.isEmpty() || id.length() > 64) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    /**
     * 从整库备份 zip 恢复（合并式，不删现有数据）：
     * 同 id 手稿按 updatedAt 取新，备份里的不会覆盖设备上更新的版本；缺的文件夹会补建。
     * 不关闭 in。缩略图不恢复，打开列表时按需重画。
     */
    public RestoreStats restoreBackup(InputStream in, float density) {
        RestoreStats st = new RestoreStats();
        ZipInputStream zis = new ZipInputStream(in);
        try {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                String name = e.getName();
                if (e.isDirectory() || name == null || name.contains("..")) {
                    zis.closeEntry();
                    continue;
                }
                if ("folders.json".equals(name)) {
                    String s = readAllText(zis, 4 * 1024 * 1024);
                    if (s != null) restoreFolders(s, st);
                } else if (name.startsWith("notes/") && name.endsWith(".json")) {
                    String base = name.substring("notes/".length(), name.length() - ".json".length());
                    if (safeBackupId(base)) {
                        String s = readAllText(zis, 64 * 1024 * 1024);
                        if (s != null) restoreOneNote(base, s, st);
                        else st.failed++;
                    }
                } else if (name.startsWith("media/")) {
                    String base = name.substring("media/".length());
                    if (safeMediaName(base)) restoreMedia(base, zis, st);
                }
                zis.closeEntry();
            }
        } catch (Exception ignored) {
        }
        return st;
    }

    private static String readAllText(InputStream in, long max) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            long total = 0;
            while ((r = in.read(buf)) > 0) {
                total += r;
                if (total > max) return null;
                bos.write(buf, 0, r);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return null;
        }
    }

    private void restoreFolders(String json, RestoreStats st) {
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("folders");
            if (arr == null) return;
            List<Folder> fs = listFolders();
            boolean changed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isEmpty() || folderExists(id)) continue;
                Folder nf = new Folder();
                nf.id = id;
                nf.name = uniqueFolderName(fs, o.optString("name", "文件夹"), null);
                nf.createdAt = o.optLong("createdAt", System.currentTimeMillis());
                fs.add(nf);
                st.folders++;
                changed = true;
            }
            if (changed) saveFolders(fs);
        } catch (Exception ignored) {
        }
    }

    private void restoreOneNote(String id, String raw, RestoreStats st) {
        try {
            String t = raw.trim();
            if (!t.startsWith("{")) {
                st.failed++;
                return;
            }
            JSONObject o = new JSONObject(t);
            if (!o.has("strokes")) {
                st.failed++;
                return;
            }
            NoteData d = fromJson(o);
            long upd = o.optLong("updatedAt", System.currentTimeMillis());
            NoteData cur = read(id);
            if (cur != null && cur.updatedAt >= upd) {
                st.skipped++;
                return;
            }
            d.id = id;
            d.updatedAt = upd;
            if (d.title == null || d.title.trim().isEmpty()) d.title = "未命名";
            if (d.folder != null && !d.folder.isEmpty() && !folderExists(d.folder)) d.folder = "";
            if (writeJsonOnly(d)) {
                File th = thumbFile(id);
                if (th.exists()) th.delete();
                st.notes++;
            } else {
                st.failed++;
            }
        } catch (Exception ex) {
            st.failed++;
        }
    }

    // ---------- 媒体文件（图片对象，filesDir/media） ----------
    private static boolean safeMediaName(String n) {
        if (n == null || n.isEmpty() || n.length() > 80) return false;
        int dot = n.lastIndexOf('.');
        if (dot <= 0 || dot == n.length() - 1) return false;
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.';
            if (!ok) return false;
        }
        return !n.contains("..");
    }

    private File mediaFile(String name) {
        if (!safeMediaName(name)) return null;
        return new File(mediaDir, name);
    }

    /** 把一张图片存进 media 目录，返回文件名（形如 img_<时间>_<随机>.<ext>）；流由调用方关闭。 */
    public String saveMedia(InputStream in, String ext) throws Exception {
        String e = ext == null ? "png" : ext.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
        if (!(e.equals("png") || e.equals("jpg") || e.equals("jpeg") || e.equals("webp") || e.equals("gif"))) e = "png";
        String name = "img_" + Long.toString(System.currentTimeMillis(), 36) + "_"
                + Integer.toString((int) (Math.random() * 1679616), 36) + "." + e;
        File tmp = new File(mediaDir, name + ".tmp");
        File dst = new File(mediaDir, name);
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[16384];
            int r;
            long total = 0;
            while ((r = in.read(buf)) > 0) {
                total += r;
                if (total > 48L * 1024 * 1024) throw new Exception("图片过大");
                fos.write(buf, 0, r);
            }
            fos.flush();
            try {
                fos.getFD().sync();
            } catch (Exception ignored) {
            }
        } finally {
            fos.close();
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            copyFile(tmp, dst);
            tmp.delete();
        }
        return name;
    }

    /** 从 SAF Uri 导入一张图片到 media 目录；失败返回 null。 */
    public String importImageUri(Context ctx, Uri uri, String mime) {
        InputStream in = null;
        try {
            String ext = "png";
            if (mime != null) {
                String m = mime.toLowerCase(Locale.US);
                if (m.contains("jpeg") || m.contains("jpg")) ext = "jpg";
                else if (m.contains("webp")) ext = "webp";
                else if (m.contains("gif")) ext = "gif";
            }
            in = ctx.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            return saveMedia(in, ext);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Override
    public synchronized Bitmap bitmap(String name) {
        if (!safeMediaName(name)) return null;
        Bitmap b = mediaCache.get(name);
        if (b != null && !b.isRecycled()) return b;
        File f = new File(mediaDir, name);
        if (!f.exists() || f.length() <= 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap d = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (d != null) mediaCache.put(name, d);
            return d;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public byte[] bytes(String name) {
        File f = mediaFile(name);
        if (f == null || !f.exists() || f.length() <= 0 || f.length() > 48L * 1024 * 1024) return null;
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream((int) f.length());
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
                return bos.toByteArray();
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private void restoreMedia(String name, InputStream in, RestoreStats st) {
        try {
            File dst = new File(mediaDir, name);
            if (dst.exists() && dst.length() > 0) return; // 已有同名媒体不覆盖
            File tmp = new File(mediaDir, name + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[16384];
                int r;
                long total = 0;
                while ((r = in.read(buf)) > 0) {
                    total += r;
                    if (total > 48L * 1024 * 1024) break;
                    fos.write(buf, 0, r);
                }
            } finally {
                fos.close();
            }
            if (tmp.length() > 0) {
                if (!tmp.renameTo(dst)) {
                    copyFile(tmp, dst);
                    tmp.delete();
                }
                st.media++;
            } else {
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- 全文搜索 ----------
    /** 手稿是否匹配关键词（标题 / 任意文本对象（含隐形文字层）/ 整段文字稿，忽略大小写）。 */
    public boolean textMatches(String id, String q) {
        if (q == null) return true;
        String k = q.trim().toLowerCase(Locale.US);
        if (k.isEmpty()) return true;
        NoteData d = read(id);
        if (d == null) return false;
        if (d.title != null && d.title.toLowerCase(Locale.US).contains(k)) return true;
        if (d.strokes != null) {
            for (Ink.Stroke s : d.strokes) {
                if (s != null && s.type == Ink.TYPE_TEXT && s.text != null
                        && s.text.toLowerCase(Locale.US).contains(k)) return true;
            }
            String pt = Ink.plainText(d.strokes);
            if (pt != null && pt.toLowerCase(Locale.US).contains(k)) return true;
        }
        return false;
    }

    // ---------- 旧版存档迁移 ----------
    /**
     * 旧版本地存档（shared preferences "sujian.state"）首次启动自动迁移成第一份手稿文件。
     */
    public void migrateLegacy(Context ctx) {
        try {
            File[] existing = dir.listFiles();
            if (existing != null) {
                for (File f : existing) {
                    if (f.getName().endsWith(".json") && f.length() > 0) return;
                }
            }
            SharedPreferences sp = ctx.getSharedPreferences("sujian.state", Context.MODE_PRIVATE);
            Map<String, ?> all = sp.getAll();
            if (all == null || all.isEmpty()) return;
            for (Map.Entry<String, ?> e : all.entrySet()) {
                Object v = e.getValue();
                if (!(v instanceof String)) continue;
                String s = (String) v;
                if (s == null) continue;
                String t = s.trim();
                if (!t.startsWith("{")) continue;
                try {
                    JSONObject o = new JSONObject(t);
                    if (!o.has("strokes")) continue;
                    NoteData d = new NoteData();
                    d.id = genId();
                    d.title = trimTitle(o.optString("title", "手稿 1"));
                    d.updatedAt = o.optLong("updatedAt", System.currentTimeMillis());
                    d.strokes = Ink.strokesFromJson(o.optJSONArray("strokes"));
                    write(d);
                    sp.edit().remove(e.getKey()).apply();
                    return;
                } catch (Exception ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
}

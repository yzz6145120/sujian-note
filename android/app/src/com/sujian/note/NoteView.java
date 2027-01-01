package com.sujian.note;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * NoteView —— 无限画布的 SurfaceView：独立渲染线程 + 共用锁 + 相机 + 输入状态机 +
 * 历史栈 + 防抖保存 + 压感 HUD 采样 + 导出位图。
 */
public class NoteView extends SurfaceView implements SurfaceHolder.Callback, Runnable {

    public interface Listener {
        void onContentChanged();

        void onToolChanged();

        void onViewChanged();

        void onToast(String msg);

        /** 选择模式下双击文本对象 / 点选区条「编辑文字」：请界面弹出输入框修改。 */
        void onEditText(long id, String text);
    }

    public static final int TOOL_PEN = 0;
    public static final int TOOL_HL = 1;
    public static final int TOOL_ERASER = 2;
    public static final int TOOL_SELECT = 3;

    private static final int WAVE_N = 48;
    private static final int MAXP = 12;
    private static final int ACCENT = 0xFFF06A4A;

    // ---------- 环境 ----------
    private final Context ctx;
    private final NoteStore store;
    private final Listener listener;
    private final float density;
    private final SurfaceHolder holder;
    private final Handler mainH = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private Thread thread;
    private boolean running, surfaceReady, dirty;
    private int sw, sh;

    // ---------- 状态（lock 保护） ----------
    public String noteId = "";
    public String noteTitle = "";
    /** 当前手稿所属文件夹 id（保存时原样写回，避免覆盖掉移动文件夹的结果）。 */
    private String noteFolder = "";
    public long updatedAt;
    private ArrayList<Ink.Stroke> strokes = new ArrayList<>();
    private int tool = TOOL_PEN;
    private String penColor = Ink.PEN_COLORS[0], penCustom = null;
    private int penSize = 1;
    private float penW = 0f;       // 画笔无级粗细（>0 覆盖 penSize 档位），1.11.0
    private boolean penPencil = false; // 铅笔 / 颗粒纹理笔，1.11.0
    private boolean penTaper = true;
    private String hlColor = Ink.HL_COLORS[0], hlCustom = null;
    private int hlSize = 0;
    private float hlW = 0f;        // 荧光笔无级粗细（>0 覆盖 hlSize 档位），1.11.0
    private boolean eraserWhole = false;
    private int eraserSize = 0;
    private boolean powerSave = false;
    private boolean hudVisible = true;
    private int paperStyle = Ink.PAPER_RULED;
    private String paperColor = Ink.PAPER_DEFAULT;
    private boolean shapeSnap = true;      // 停笔图形规整
    private boolean btnOcr = true;         // 笔侧键单击：识别并转换最近写完的一句（默认开）
    private boolean cursiveOcr = false;    // 连笔 / 草书识别（宽容档参数）
    private boolean ocrKeepInk = false;    // 识别后保留手写：只加隐形文字层（可搜索 / 导出 TXT），不替换笔迹
    private float autoConfThreshold = NoteStore.AUTO_CONF_DEFAULT; // 侧键识别：低于此置信度不转换、保留手写

    // ---------- 相机（lock 保护） ----------
    private float vs, vtx, vty;
    private final float vsMin, vsMax;
    private boolean fitted;
    private int lastZoomPct = -1;
    private boolean lastFitted = false;

    // ---------- 历史 / 选区 ----------
    private final ArrayList<String> undoStack = new ArrayList<>();
    private final ArrayList<String> redoStack = new ArrayList<>();
    private final HashSet<Long> selIds = new HashSet<>();
    private String pendingSnap; // 橡皮/拖动等「多步连续动作」在第一次真正改动前拍下的快照

    // ---------- 书写（lock 保护） ----------
    private Ink.Stroke live;
    private boolean penDown;
    private int penPointerId = -1;
    private boolean penEraseMode;
    private float lastSx, lastSy, pSmooth;

    // 手写笔侧键（按钮）：按住书写=临时橡皮；悬空单击=识别并转换最近写完的一句（不再切工具 / 换色）
    private static final String TAG = "SujianStylus";
    private static final long BTN_LONG_MS = 600;  // 超过视为长按，不当作点击
    private static final long BTN_DEDUPE_MS = 70; // 同一次按键的重复上报去重
    // OPPO Pencil 3 的 BLE HID 按键上报 Linux KEY_F21 → Android 16+ KEYCODE_F21 = 334
    private static final int KC_F21 = 334;
    private static final int KC_F22 = 335;
    private static final int KC_F23 = 336;
    private static final int KC_F24 = 337;
    private boolean btnTempErase;   // 当前笔迹由侧键触发临时橡皮
    private boolean btnConsumed;    // 本次按键已用于擦除，抬起时不当作点击
    private boolean btnKeyDown;
    private long btnKeyDownTime;
    private long btnLastRawTime;
    private long btnKeySeenTime;
    private boolean hoverBtnState;
    private long hoverBtnDownTime;
    // 悬停位置（橡皮落点指示环）
    private boolean hoverActive;
    private float hoverSx, hoverSy;
    private int hoverTool;
    private int lastInkTool = TOOL_PEN;
    private final Path livePath = new Path();
    private final float[] liveCaps = new float[6];

    // 闭合圈
    private boolean closureCand;
    private long closureSince;
    private float closureSx, closureSy;
    private long cooldownUntil;

    // 橡皮
    private boolean erasing;
    private float eraseLastWx, eraseLastWy;
    private long lastEraseDownTime;
    private float lastEraseDownSx, lastEraseDownSy;

    // 选择
    private boolean selDragPending, selDragActive;
    private float selDownSx, selDownSy;
    private float selDx, selDy;
    // 选区缩放（拖四角手柄）：以对角为锚点的等比缩放
    private boolean selScaleActive;
    private int selScaleCorner = -1;
    private float selScaleAx, selScaleAy;
    private float selScaleDownSx, selScaleDownSy, selScaleStartDist = 1f, selScaleFactor = 1f;
    // 选区旋转（拖顶部圆形手柄）：绕选区中心旋转
    private boolean selRotActive;
    private float selRotCx, selRotCy, selRotStartAng, selRotDelta;
    private final HashMap<Long, Float> selRotOrig = new HashMap<>();
    private final HashMap<Long, float[]> selOrig = new HashMap<>();
    // 跨手稿剪贴板（矢量笔迹 JSON）：系统剪贴板 + 进程内兜底
    private static final String CLIP_PREFIX = "SUJIAN-STROKES:";
    private static String clipStrokes;
    private boolean lassoActive;
    private float[] lassoXs = new float[128], lassoYs = new float[128];
    private int lassoN;
    private long lassoStartTime;
    private float lassoDownSx, lassoDownSy, lassoCurSx, lassoCurSy;
    private long lastSelDownTime;
    private float lastSelDownSx, lastSelDownSy;

    // 手指
    private final boolean[] fActive = new boolean[MAXP];
    private final float[] fDownSx = new float[MAXP], fDownSy = new float[MAXP];
    private final float[] fMoveSx = new float[MAXP], fMoveSy = new float[MAXP];
    private int fCount;
    private boolean fBlocked;
    private int fMode; // 0 none, 1 single, 2 two
    private int fIdA = -1, fIdB = -1;
    private boolean panActive;
    private float panWx, panWy;
    private boolean pinchActive;
    private float pinchStartVs, pinchStartDist, pinchFocusWx, pinchFocusWy, pinchMidSx, pinchMidSy;
    private boolean twoTapCand, twoTapCancelled;
    private long twoTapTime;

    // 笔侧键识别转换（写完一句后单击笔侧键 → OCR 并替换最新一句）
    /** 识别出来的文字字号 / 手写实际笔画宽度（世界单位）：中号笔常见宽度约 2.9 → 字号约 55。 */
    private static final float FS_PER_STROKE_W = 19f;
    private boolean autoRunning;
    private int autoSeq;
    private long lastInkStrokeId = -1;
    /** 侧键识别范围水线：只认 id > ocrWatermark 的普通笔迹（上次成功转换之前写的内容一律不识别）。 */
    private long ocrWatermark = 0;
    /** 最近一次成功转换前的水线：撤销 / 重做时回退到这里，让恢复的手写能再被识别。 */
    private long ocrPrevWatermark = 0;
    private ExecutorService autoOcrExec;
    private final Runnable autoBeautifyRunnable = new Runnable() {
        @Override
        public void run() {
            onAutoBeautifyFire();
        }
    };

    // 保存
    private boolean unsaved;
    private final ExecutorService saveExec;
    private final Runnable saveRunnable;

    // ---------- 绘制资源（仅渲染线程，lock 内） ----------
    private final Paint paperPaint = new Paint();
    private final Paint highlightPaint = new Paint();
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selHandleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selHandleStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint liveInkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint liveHlPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hlCompositePaint = new Paint();
    private final Paint selPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // 橡皮悬停/擦除指示环
    private final Paint cursorFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorDashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private boolean paperValid;
    private int paperW, paperH, paperKey;
    private boolean dotsValid;
    private int dotsW, dotsH, dotsStyle, dotsColorKey;
    private float dotsVs, dotsVtx, dotsVty;
    private float[] dotPts;
    private int dotCount;
    private Bitmap inkLayer, hlLayer;
    private Canvas inkCanvas, hlCanvas;
    private boolean layersDirty = true;

    // ---------- HUD（跨线程读取） ----------
    public volatile float hudPenP, hudTouchP;
    public volatile int hudEvtRate, hudFps;
    private final float[] penWave = new float[WAVE_N];
    private final float[] touchWave = new float[WAVE_N];
    private int penWaveHead, touchWaveHead;
    private volatile int penWaveLen, touchWaveLen;
    // 按键 / 侧键信号监视（HUD 显示 + logcat 排查）
    public volatile String hudKeySig = "—";
    public volatile int hudKeyCount;
    public volatile String hudBtnSig = "—";
    public volatile int hudBtnCount;
    public volatile int hudSigSeq;
    // 停笔识别过程（HUD「识别 OCR」区块显示；识别线程 / 主线程都会写）
    public volatile String hudOcrStage = "待机";   // 当前 / 最近阶段：待机 / 等待停笔 / 识别中 / 完成 / 未识别 / 跳过 / 出错 / 已取消
    public volatile String hudOcrInfo = "";        // 阶段细节（新写范围、位图、耗时、替换行数、错误等）
    public volatile String hudOcrText = "";        // 最近一次识别出的文字（换行并成空格，超长截断）
    public volatile String hudOcrFix = "";         // 最近一次拼写纠正（形如 "he1lo → hello"，最多 3 条）
    public volatile String hudOcrTrace = "";       // 逐段识别过程（每行 "编号 置信度 文字 · 过程说明"，行间换行）
    public volatile long hudOcrDueAt;              // 等待停笔的到点时刻（uptimeMillis；0 = 不在等待）
    public volatile int hudOcrCount;               // 已完成的识别次数
    private static final int HUD_OCR_TEXT_MAX = 120;
    private int lastTouchBtnState;
    /** 本次落笔的 MotionEvent 是否携带侧键按下状态（用于在 KeyEvent 抬起丢失时用触控事件兜底松开）。 */
    private boolean penSawBtnState;
    private long fpsWindow;
    private int frameCount, evtCount;

    private Vibrator vib;

    public NoteView(Context ctx, NoteStore store, Listener listener) {
        super(ctx);
        this.ctx = ctx;
        this.store = store;
        this.listener = listener;
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.vs = density;
        this.vsMin = Ink.ZOOM_MIN * density;
        this.vsMax = Ink.ZOOM_MAX * density;
        Ink.initTextFont(ctx); // 手写楷体（识别替换用），尽早加载
        HandwritingOcr.warmUp(ctx); // 后台预热本地识别引擎，第一次侧键识别不用等模型加载
        this.holder = getHolder();
        this.holder.addCallback(this);
        this.saveExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "sujian-save");
            t.setDaemon(true);
            return t;
        });
        this.saveRunnable = new Runnable() {
            @Override
            public void run() {
                NoteStore.NoteData d = null;
                synchronized (lock) {
                    if (!unsaved) return;
                    unsaved = false;
                    d = snapshotLocked();
                }
                final NoteStore.NoteData dd = d;
                try {
                    saveExec.execute(() -> store.write(dd));
                } catch (Exception ignored) {
                }
            }
        };

        setFocusable(true);
        paperPaint.setStyle(Paint.Style.FILL);
        highlightPaint.setStyle(Paint.Style.FILL);
        dotPaint.setStyle(Paint.Style.STROKE);
        dotPaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStyle(Paint.Style.STROKE);
        selHandleFill.setStyle(Paint.Style.FILL);
        selHandleFill.setColor(0xFFFFFDF8);
        selHandleStroke.setStyle(Paint.Style.STROKE);
        selHandleStroke.setColor(ACCENT);
        selHandleStroke.setStrokeWidth(2f * density);

        strokePaint.setStyle(Paint.Style.FILL);
        liveInkPaint.setStyle(Paint.Style.FILL);
        liveHlPaint.setStyle(Paint.Style.FILL);
        liveHlPaint.setBlendMode(BlendMode.MULTIPLY);
        liveHlPaint.setAlpha(Math.round(Ink.HL_ALPHA * 255f));
        hlCompositePaint.setBlendMode(BlendMode.MULTIPLY);

        selPaint.setStyle(Paint.Style.STROKE);
        selPaint.setColor(ACCENT);
        selPaint.setStrokeWidth(1.6f * density);
        selPaint.setPathEffect(new DashPathEffect(new float[]{5f * density, 4f * density}, 0f));

        lassoPaint.setStyle(Paint.Style.STROKE);
        lassoPaint.setColor(ACCENT);
        lassoPaint.setStrokeCap(Paint.Cap.ROUND);
        lassoPaint.setStrokeJoin(Paint.Join.ROUND);
        lassoPaint.setPathEffect(new DashPathEffect(new float[]{7f * density, 5f * density}, 0f));

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setColor(ACCENT);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);

        ringBgPaint.setStyle(Paint.Style.STROKE);
        ringBgPaint.setColor(0x553A352C);

        pillPaint.setStyle(Paint.Style.FILL);
        pillPaint.setColor(0xEB1B1A17);
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        pillStrokePaint.setColor(0x30FFFFFF);
        ringTextPaint.setColor(0xFFF6F1E6);
        ringTextPaint.setTextAlign(Paint.Align.CENTER);

        cursorFillPaint.setStyle(Paint.Style.FILL);
        cursorHaloPaint.setStyle(Paint.Style.STROKE);
        cursorHaloPaint.setColor(0xE6FFFDF8);
        cursorHaloPaint.setStrokeWidth(3.2f * density);
        cursorStrokePaint.setStyle(Paint.Style.STROKE);
        cursorStrokePaint.setStrokeWidth(1.8f * density);
        cursorDashPaint.setStyle(Paint.Style.STROKE);
        cursorDashPaint.setStrokeWidth(1.8f * density);
        cursorDashPaint.setPathEffect(new DashPathEffect(new float[]{5.5f * density, 4f * density}, 0f));
        cursorDotPaint.setStyle(Paint.Style.FILL);
    }

    // =====================================================================
    //  Surface + 渲染线程
    // =====================================================================
    @Override
    public void surfaceCreated(SurfaceHolder h) {
        synchronized (lock) {
            surfaceReady = true;
            dirty = true;
            if (!running) {
                running = true;
                thread = new Thread(this, "sujian-render");
                thread.start();
            }
            lock.notifyAll();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder h, int format, int width, int height) {
        synchronized (lock) {
            int oldW = sw, oldH = sh;
            sw = width;
            sh = height;
            if (oldW > 0 && oldH > 0 && (oldW != width || oldH != height) && width > 0 && height > 0) {
                if (fitted) {
                    // 横竖屏切换：适应视图模式下重新适配
                    zoomFitLocked();
                } else {
                    // 保持视口中心对应的世界坐标不变
                    float cwx = (oldW * 0.5f - vtx) / vs;
                    float cwy = (oldH * 0.5f - vty) / vs;
                    vtx = width * 0.5f - cwx * vs;
                    vty = height * 0.5f - cwy * vs;
                    camerasChangedLocked();
                }
            }
            layersDirty = true;
            dotsValid = false;
            paperValid = false;
            dirty = true;
            lock.notifyAll();
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder h) {
        Thread t;
        synchronized (lock) {
            surfaceReady = false;
            running = false;
            lock.notifyAll();
            t = thread;
            thread = null;
        }
        if (t != null) {
            try {
                t.join(800);
            } catch (InterruptedException ignored) {
            }
        }
        synchronized (lock) {
            releaseLayersLocked();
        }
    }

    @Override
    public void run() {
        while (true) {
            Canvas c = null;
            synchronized (lock) {
                while (running && (!surfaceReady || (!dirty && !needsTickLocked()))) {
                    try {
                        lock.wait(needsTickLocked() ? 8 : 120);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (!running) return;
                if (!surfaceReady) continue;
                dirty = false;
                long now = SystemClock.uptimeMillis();
                tickLocked(now);
                frameCount++;
                try {
                    c = holder.lockHardwareCanvas();
                } catch (Throwable t) {
                    c = null;
                }
                if (c != null) {
                    try {
                        drawLocked(c, now);
                    } catch (Throwable t) {
                        // 一帧失败不崩溃
                    }
                }
            }
            if (c != null) {
                try {
                    holder.unlockCanvasAndPost(c);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private boolean needsTickLocked() {
        return closureCand && penDown;
    }

    private void tickLocked(long now) {
        if (now - fpsWindow >= 1000L) {
            if (fpsWindow != 0) {
                long dt = Math.max(1L, now - fpsWindow);
                hudFps = Math.round(frameCount * 1000f / dt);
                hudEvtRate = Math.round(evtCount * 1000f / dt);
            }
            fpsWindow = now;
            frameCount = 0;
            evtCount = 0;
        }
        if (closureCand) {
            if (!penDown) {
                closureCand = false;
            } else {
                long held = now - closureSince;
                if (held >= Ink.CLOSE_HOLD_MS) {
                    triggerClosureLocked(now);
                } else {
                    dirty = true;
                }
            }
        }
    }

    // =====================================================================
    //  绘制
    // =====================================================================
    private int paperBgLocked() {
        return Ink.paperArgb(paperColor);
    }

    private void ensurePaperLocked(int w, int h) {
        int bg = paperBgLocked();
        if (paperValid && paperW == w && paperH == h && paperKey == bg) return;
        paperPaint.setShader(new LinearGradient(0f, 0f, 0f, h,
                new int[]{Ink.paperTopColor(bg), bg, Ink.paperBottomColor(bg)},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        int glow = Ink.isDarkPaper(bg) ? 0x14FFFFFF : 0x30FFFFFF;
        highlightPaint.setShader(new RadialGradient(w * 0.10f, -h * 0.08f, Math.max(w, h) * 0.78f,
                new int[]{glow, glow & 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        paperW = w;
        paperH = h;
        paperKey = bg;
        paperValid = true;
        dotsValid = false;
    }

    /** 横格线：世界坐标每 LINE_SPACING 一条水平线，线宽固定屏幕 1dp 左右，随缩放对齐纸面。 */
    private void drawRuledLinesLocked(Canvas c, int w, int h) {
        float spacing = Ink.LINE_SPACING * vs;
        if (spacing < Ink.LINE_MIN_SCREEN_DP * density || spacing <= 0.01f) return;
        int bg = paperBgLocked();
        linePaint.setColor(Ink.paperLineColor(bg));
        linePaint.setStrokeWidth(1.05f * density);
        float wy0 = (0f - vty) / vs, wy1 = (h - vty) / vs;
        int ky0 = (int) Math.ceil(wy0 / Ink.LINE_SPACING);
        int ky1 = (int) Math.floor(wy1 / Ink.LINE_SPACING);
        for (int ky = ky0; ky <= ky1; ky++) {
            float sy = ky * Ink.LINE_SPACING * vs + vty;
            c.drawLine(0f, sy, w, sy, linePaint);
        }
    }

    /** 方格 / 米字格 / 康奈尔 / 五线谱：世界坐标底纹，随相机平移缩放（共用 Paper 几何，导出同源）。 */
    private void drawPaperTemplateLocked(Canvas c, int w, int h) {
        if (vs <= 0f) return;
        float wx0 = (0f - vtx) / vs, wx1 = (w - vtx) / vs;
        float wy0 = (0f - vty) / vs, wy1 = (h - vty) / vs;
        float[] seg = Paper.segments(paperStyle, wx0, wy0, wx1, wy1, 6f * density / vs);
        if (seg.length == 0) return;
        int bg = paperBgLocked();
        linePaint.setColor(Ink.paperLineColor(bg));
        linePaint.setStrokeWidth(1.05f * density);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(Ink.paperLineColor(bg));
        p.setStrokeWidth(1.05f * density);
        for (int i = 0; i + 3 < seg.length; i += 4) {
            c.drawLine(seg[i] * vs + vtx, seg[i + 1] * vs + vty, seg[i + 2] * vs + vtx, seg[i + 3] * vs + vty, p);
        }
    }

    private void ensureDotsLocked(int w, int h) {
        int bg = paperBgLocked();
        if (dotsValid && dotsW == w && dotsH == h && dotsVs == vs && dotsVtx == vtx && dotsVty == vty
                && dotsStyle == paperStyle && dotsColorKey == bg) return;
        dotsW = w;
        dotsH = h;
        dotsVs = vs;
        dotsVtx = vtx;
        dotsVty = vty;
        dotsStyle = paperStyle;
        dotsColorKey = bg;
        dotsValid = true;
        dotCount = 0;
        if (paperStyle != Ink.PAPER_DOT) return;
        float spacing = Ink.DOT_SPACING * vs;
        if (spacing < Ink.DOT_MIN_SCREEN_DP * density || spacing <= 0.01f) return;
        float wx0 = (0f - vtx) / vs, wx1 = (w - vtx) / vs;
        float wy0 = (0f - vty) / vs, wy1 = (h - vty) / vs;
        int kx0 = (int) Math.ceil(wx0 / Ink.DOT_SPACING);
        int kx1 = (int) Math.floor(wx1 / Ink.DOT_SPACING);
        int ky0 = (int) Math.ceil(wy0 / Ink.DOT_SPACING);
        int ky1 = (int) Math.floor(wy1 / Ink.DOT_SPACING);
        int nx = kx1 - kx0 + 1;
        int ny = ky1 - ky0 + 1;
        if (nx <= 0 || ny <= 0) return;
        int cnt = nx * ny;
        if (dotPts == null || dotPts.length < cnt * 2) dotPts = new float[cnt * 2 + 256];
        float z = vs / density;
        float t = (float) ((Math.log(Math.max(0.0001f, z)) - Math.log(Ink.ZOOM_MIN))
                / (Math.log(Ink.ZOOM_MAX) - Math.log(Ink.ZOOM_MIN)));
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        float rPx = (Ink.DOT_R_MIN + (Ink.DOT_R_MAX - Ink.DOT_R_MIN) * t) * density;
        dotPaint.setStrokeWidth(rPx * 2f);
        dotPaint.setColor(Ink.paperDotColor(bg));
        int idx = 0;
        for (int ky = ky0; ky <= ky1; ky++) {
            float sy = ky * Ink.DOT_SPACING * vs + vty;
            for (int kx = kx0; kx <= kx1; kx++) {
                dotPts[idx++] = kx * Ink.DOT_SPACING * vs + vtx;
                dotPts[idx++] = sy;
            }
        }
        dotCount = cnt;
    }

    private void ensureLayersLocked(int w, int h) {
        if (inkLayer != null && inkLayer.getWidth() == w && inkLayer.getHeight() == h) return;
        releaseLayersLocked();
        try {
            inkLayer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            hlLayer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            inkCanvas = new Canvas(inkLayer);
            hlCanvas = new Canvas(hlLayer);
        } catch (Throwable t) {
            inkLayer = null;
            hlLayer = null;
            inkCanvas = null;
            hlCanvas = null;
        }
        layersDirty = true;
    }

    private void releaseLayersLocked() {
        if (inkLayer != null) {
            try {
                inkLayer.recycle();
            } catch (Throwable ignored) {
            }
        }
        if (hlLayer != null) {
            try {
                hlLayer.recycle();
            } catch (Throwable ignored) {
            }
        }
        inkLayer = null;
        hlLayer = null;
        inkCanvas = null;
        hlCanvas = null;
        layersDirty = true;
    }

    private void rebuildLayersLocked() {
        if (inkCanvas == null || hlCanvas == null) return;
        inkCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        hlCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        inkCanvas.save();
        hlCanvas.save();
        inkCanvas.translate(vtx, vty);
        inkCanvas.scale(vs, vs);
        hlCanvas.translate(vtx, vty);
        hlCanvas.scale(vs, vs);
        strokePaint.setStyle(Paint.Style.FILL);
        strokePaint.setBlendMode(BlendMode.SRC_OVER);
        for (int i = 0; i < strokes.size(); i++) {
            Ink.Stroke s = strokes.get(i);
            if (s.n <= 0) continue;
            strokePaint.setColor(s.color | 0xFF000000);
            if (s.type == Ink.TYPE_HL) Ink.drawStroke(hlCanvas, s, strokePaint);
            else Ink.drawStroke(inkCanvas, s, strokePaint);
        }
        inkCanvas.restore();
        hlCanvas.restore();
        layersDirty = false;
    }

    private void drawLiveLocked(Canvas c, Ink.Stroke s, Paint p) {
        Ink.buildPath(livePath, s.pts, s.n, s.type, s.size, s.w, s.tp, liveCaps);
        if (s.n >= 2) c.drawPath(livePath, p);
        c.drawCircle(liveCaps[0], liveCaps[1], liveCaps[2], p);
        if (s.n >= 2) c.drawCircle(liveCaps[3], liveCaps[4], liveCaps[5], p);
    }

    private void drawLocked(Canvas c, long now) {
        int w = sw, h = sh;
        if (w <= 0 || h <= 0) return;
        ensurePaperLocked(w, h);
        c.drawRect(0f, 0f, w, h, paperPaint);
        if (!powerSave) c.drawRect(0f, 0f, w, h, highlightPaint);
        if (paperStyle == Ink.PAPER_RULED) {
            if (!powerSave) drawRuledLinesLocked(c, w, h);
        } else if (paperStyle == Ink.PAPER_DOT) {
            ensureDotsLocked(w, h);
            if (!powerSave && dotCount > 0 && dotPts != null) {
                c.drawPoints(dotPts, 0, dotCount * 2, dotPaint);
            }
        } else if (paperStyle >= Ink.PAPER_GRID) {
            if (!powerSave) drawPaperTemplateLocked(c, w, h);
        }
        ensureLayersLocked(w, h);
        if (layersDirty) rebuildLayersLocked();
        if (hlLayer != null) {
            hlCompositePaint.setAlpha(Math.round(Ink.HL_ALPHA * 255f));
            c.drawBitmap(hlLayer, 0f, 0f, hlCompositePaint);
        }
        if (inkLayer != null) {
            c.drawBitmap(inkLayer, 0f, 0f, null);
        }

        // 正在写的一笔
        Ink.Stroke liveNow = live;
        if (liveNow != null && liveNow.n > 0) {
            c.save();
            c.translate(vtx, vty);
            c.scale(vs, vs);
            if (liveNow.type == Ink.TYPE_HL) {
                liveHlPaint.setColor(liveNow.color | 0xFF000000);
                drawLiveLocked(c, liveNow, liveHlPaint);
            } else {
                liveInkPaint.setColor(liveNow.color | 0xFF000000);
                drawLiveLocked(c, liveNow, liveInkPaint);
            }
            c.restore();
        }

        // 选区包围盒
        if (!selIds.isEmpty()) drawSelectionBoxLocked(c);
        if (lassoActive) drawLassoLocked(c);
        if (closureCand && penDown) drawClosureRingLocked(c, now);
        drawEraseCursorLocked(c);
    }

    /** 橡皮悬停 / 擦除时的落点指示环：半径 = 当前橡皮真实作用半径（世界半径 × 缩放）。 */
    private void drawEraseCursorLocked(Canvas c) {
        boolean eraserArmed = tool == TOOL_ERASER || penEraseMode || btnTempErase
                || (btnKeyDown && tool != TOOL_SELECT);
        if (!eraserArmed) return;
        float cx, cy;
        boolean active;
        if (penDown && erasing) {
            cx = eraseLastWx * vs + vtx;
            cy = eraseLastWy * vs + vty;
            active = true;
        } else if (!penDown && hoverActive
                && (hoverTool == MotionEvent.TOOL_TYPE_STYLUS || hoverTool == MotionEvent.TOOL_TYPE_ERASER)) {
            cx = hoverSx;
            cy = hoverSy;
            active = false;
        } else {
            return;
        }
        float r = Ink.ER_R[Ink.clampSize(eraserSize)] * vs;
        float minR = 7f * density;
        if (r < minR) r = minR;
        cursorFillPaint.setColor(active ? 0x2EF06A4A : 0x14F06A4A);
        c.drawCircle(cx, cy, r, cursorFillPaint);
        c.drawCircle(cx, cy, r, cursorHaloPaint);
        Paint ring = eraserWhole ? cursorDashPaint : cursorStrokePaint;
        ring.setColor(active ? 0xFFF06A4A : 0xFF3A352C);
        c.drawCircle(cx, cy, r, ring);
        if (!eraserWhole) {
            cursorDotPaint.setColor(active ? 0xCCF06A4A : 0x993A352C);
            c.drawCircle(cx, cy, 1.5f * density, cursorDotPaint);
        }
    }

    private final float[] selBoxScratch = new float[4];

    /** 选区包围盒屏幕坐标 [l,t,r,b]（含 5dp 内边距）；无选区返回 false。需持有 lock。 */
    private boolean fillSelBoxScreenLocked(float[] out) {
        if (selIds.isEmpty()) return false;
        float[] bb = Ink.pointsBBox(strokes, selIds);
        if (bb == null) return false;
        float pad = 5f * density;
        out[0] = bb[0] * vs + vtx - pad;
        out[1] = bb[1] * vs + vty - pad;
        out[2] = bb[2] * vs + vtx + pad;
        out[3] = bb[3] * vs + vty + pad;
        return true;
    }

    private void drawSelectionBoxLocked(Canvas c) {
        if (selIds.isEmpty() || sw <= 0 || sh <= 0) return;
        if (!fillSelBoxScreenLocked(selBoxScratch)) return;
        float l = selBoxScratch[0], t = selBoxScratch[1], r = selBoxScratch[2], b = selBoxScratch[3];
        float rad = 7f * density;
        c.drawRoundRect(new RectF(l, t, r, b), rad, rad, selPaint);
        // 四角缩放手柄（拖动等比缩放选区；对角为锚点）
        float[] hx = {l, r, r, l};
        float[] hy = {t, t, b, b};
        float hr = 6f * density;
        for (int i = 0; i < 4; i++) {
            float rr = (selScaleActive && selScaleCorner == i) ? hr * 1.35f : hr;
            c.drawCircle(hx[i], hy[i], rr, selHandleFill);
            c.drawCircle(hx[i], hy[i], rr, selHandleStroke);
        }
        // 顶部圆形旋转手柄（连线到上边中点）
        float rcx = (l + r) * 0.5f, rcy = t - 30f * density;
        c.drawLine(rcx, t, rcx, rcy, selHandleStroke);
        float rr = selRotActive ? hr * 1.45f : hr * 1.15f;
        c.drawCircle(rcx, rcy, rr, selHandleFill);
        c.drawCircle(rcx, rcy, rr, selHandleStroke);
    }

    /** 命中选区四角缩放手柄返回 0..3（TL,TR,BR,BL），旋转手柄返回 4，否则 -1。需持有 lock。 */
    private int handleAtLocked(float sx, float sy) {
        if (selIds.isEmpty()) return -1;
        if (!fillSelBoxScreenLocked(selBoxScratch)) return -1;
        float l = selBoxScratch[0], t = selBoxScratch[1], r = selBoxScratch[2], b = selBoxScratch[3];
        float hit = 20f * density;
        float rcx = (l + r) * 0.5f, rcy = t - 30f * density;
        if (Ink.dist(sx, sy, rcx, rcy) <= hit) return 4;
        float[] hx = {l, r, r, l};
        float[] hy = {t, t, b, b};
        int best = -1;
        float bestD = hit;
        for (int i = 0; i < 4; i++) {
            float dd = Ink.dist(sx, sy, hx[i], hy[i]);
            if (dd <= bestD) {
                bestD = dd;
                best = i;
            }
        }
        return best;
    }

    private void drawLassoLocked(Canvas c) {
        if (lassoN <= 0) return;
        c.save();
        c.translate(vtx, vty);
        c.scale(vs, vs);
        lassoPaint.setStrokeWidth(1.8f * density / vs);
        Path p = new Path();
        p.moveTo(lassoXs[0], lassoYs[0]);
        for (int i = 1; i < lassoN; i++) p.lineTo(lassoXs[i], lassoYs[i]);
        p.lineTo((lassoCurSx - vtx) / vs, (lassoCurSy - vty) / vs);
        c.drawPath(p, lassoPaint);
        c.restore();
    }

    private void drawClosureRingLocked(Canvas c, long now) {
        long held = now - closureSince;
        if (held < Ink.CLOSE_RING_MS) return;
        float prog = held / (float) Ink.CLOSE_HOLD_MS;
        if (prog > 1f) prog = 1f;
        float cx = closureSx, cy = closureSy;
        float r = 26f * density;
        ringBgPaint.setStrokeWidth(3f * density);
        c.drawCircle(cx, cy, r, ringBgPaint);
        ringPaint.setStrokeWidth(3.2f * density);
        c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * prog, false, ringPaint);

        String tip = "保持圈选";
        ringTextPaint.setTextSize(11.5f * density);
        float tw = ringTextPaint.measureText(tip);
        float ph = 24f * density;
        float pw = tw + 22f * density;
        float px = cx - pw * 0.5f;
        float py = cy + r + 14f * density;
        RectF pr = new RectF(px, py, px + pw, py + ph);
        float rad = ph * 0.5f;
        c.drawRoundRect(pr, rad, rad, pillPaint);
        pillStrokePaint.setStrokeWidth(1f * density);
        c.drawRoundRect(pr, rad, rad, pillStrokePaint);
        Paint.FontMetrics fm = ringTextPaint.getFontMetrics();
        float baseline = py + ph * 0.5f - (fm.ascent + fm.descent) * 0.5f;
        c.drawText(tip, cx, baseline, ringTextPaint);
    }

    // =====================================================================
    //  坐标
    // =====================================================================
    private float toWorldX(float sx) {
        return (sx - vtx) / vs;
    }

    private float toWorldY(float sy) {
        return (sy - vty) / vs;
    }

    private float clampVs(float v) {
        if (v < vsMin) return vsMin;
        if (v > vsMax) return vsMax;
        return v;
    }

    // =====================================================================
    //  触摸输入
    // =====================================================================
    private static boolean isPenType(int tt) {
        return tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER;
    }

    /** 当前事件是否按着手写笔侧键（主/副/第三键任一）。 */
    private static boolean hasStylusButton(MotionEvent ev) {
        int bs = ev.getButtonState();
        return (bs & (MotionEvent.BUTTON_STYLUS_PRIMARY
                | MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0;
    }

    private static String keyLabel(int kc) {
        if (kc == KeyEvent.KEYCODE_STYLUS_BUTTON_PRIMARY) return "STYLUS1";
        if (kc == KeyEvent.KEYCODE_STYLUS_BUTTON_SECONDARY) return "STYLUS2";
        if (kc == KeyEvent.KEYCODE_STYLUS_BUTTON_TERTIARY) return "STYLUS3";
        if (kc == KC_F21) return "F21";
        if (kc == KC_F22) return "F22";
        if (kc == KC_F23) return "F23";
        if (kc == KC_F24) return "F24";
        return null;
    }

    /** 记录任意到达 Activity 的 KeyEvent（仅显示/排查，不消费）。 */
    public void noteKeySignal(KeyEvent ev) {
        int kc = ev.getKeyCode();
        int act = ev.getAction();
        String arrow = act == KeyEvent.ACTION_DOWN ? "↓" : (act == KeyEvent.ACTION_UP ? "↑" : "?");
        String nm = keyLabel(kc);
        String s = (nm != null ? nm : String.valueOf(kc)) + arrow;
        if (ev.getRepeatCount() > 0) s += "×" + (ev.getRepeatCount() + 1);
        hudKeySig = s;
        hudKeyCount = hudKeyCount + 1;
        hudSigSeq++;
        Log.i(TAG, "KEY code=" + kc + " act=" + act + " repeat=" + ev.getRepeatCount()
                + " scan=" + ev.getScanCode() + " dev=" + ev.getDeviceId()
                + " meta=0x" + Integer.toHexString(ev.getMetaState())
                + " flags=0x" + Integer.toHexString(ev.getFlags())
                + " src=0x" + Integer.toHexString(ev.getSource()));
    }

    /** 侧键是否处于按住状态（MotionEvent buttonState 或 KEYCODE_STYLUS_BUTTON_* / F21 按下）。需持有 lock。 */
    private boolean btnHeldLocked(MotionEvent ev) {
        // 笔的 MotionEvent 若携带侧键状态，则以触控流为准，避免 KeyEvent 抬起丢失后一直卡在按下
        return hasStylusButton(ev) || (btnKeyDown && !penSawBtnState);
    }

    /** 记录带按键状态的 MotionEvent（侧键按住书写 / 悬停按键 / 笔橡皮）。 */
    private void noteBtnSignal(String sig) {
        hudBtnSig = sig;
        hudBtnCount = hudBtnCount + 1;
        hudSigSeq++;
        Log.d(TAG, "BTN " + sig);
    }

    /**
     * 侧键是否以 KeyEvent 形式上报：
     * Android 14+ 悬空按键走 KEYCODE_STYLUS_BUTTON_*（308/309/310）；
     * OPPO Pencil 3 等 BLE 笔按键走 Linux KEY_F21 → Android 16+ KEYCODE_F21 = 334（F22~F24 一并兼容）。
     */
    public static boolean isStylusButtonKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_PRIMARY
                || keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_SECONDARY
                || keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_TERTIARY
                || keyCode == KC_F21 || keyCode == KC_F22 || keyCode == KC_F23 || keyCode == KC_F24;
    }

    /** 由 Activity.dispatchKeyEvent 转发：侧键按下/松开（悬空单击=识别并转换、按住书写=临时橡皮）。 */
    public boolean onStylusButtonKey(int keyCode, KeyEvent ev) {
        if (!isStylusButtonKey(keyCode)) return false;
        int act = ev.getAction();
        long now = ev.getEventTime();
        synchronized (lock) {
            Log.i(TAG, "key action=" + act + " code=" + keyCode + " label=" + keyLabel(keyCode)
                    + " repeat=" + ev.getRepeatCount() + " tool=" + tool + " penDown=" + penDown);
            btnKeySeenTime = now;
            if (act == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0) {
                    btnKeyDown = true;
                    btnKeyDownTime = now;
                    btnConsumed = false;
                    if (penDown) {
                        // 笔尖正在画板上时按住侧键：收尾当前笔迹并立刻转为临时橡皮（按住画到哪擦到哪）
                        btnConsumed = true;
                        if (!erasing && (tool == TOOL_PEN || tool == TOOL_HL)) {
                            enterButtonEraseLocked(lastSx, lastSy, now);
                            Log.d(TAG, "button down mid-stroke -> temp eraser");
                        }
                    }
                }
            } else if (act == KeyEvent.ACTION_UP) {
                if (btnKeyDown) {
                    btnKeyDown = false;
                    long held = now - btnKeyDownTime;
                    if (btnTempErase) {
                        // 松开侧键：结束临时橡皮，本次落笔剩余接触不再书写/擦除
                        btnTempErase = false;
                        penEraseMode = false;
                        if (erasing) {
                            erasing = false;
                            pendingSnap = null;
                            notifyContentLocked();
                        }
                        live = null;
                        penDown = false;
                        penPointerId = -1;
                        fireTool();
                        hapticLocked(2);
                    } else if (!btnConsumed && held < BTN_LONG_MS) {
                        handleBtnClickLocked(now);
                    }
                    btnConsumed = false;
                }
            }
            dirty = true;
            lock.notifyAll();
        }
        return true;
    }

    /** 统一记录手写笔 / 鼠标悬停位置（橡皮指示环用）。需持有 lock。 */
    private void updateHoverLocked(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_HOVER_ENTER || act == MotionEvent.ACTION_HOVER_MOVE) {
            if (ev.getPointerCount() <= 0) return;
            hoverActive = true;
            hoverSx = ev.getX(0);
            hoverSy = ev.getY(0);
            hoverTool = ev.getToolType(0);
            dirty = true;
            lock.notifyAll();
        } else if (act == MotionEvent.ACTION_HOVER_EXIT) {
            if (hoverActive) {
                hoverActive = false;
                dirty = true;
                lock.notifyAll();
            }
        }
    }

    @Override
    public boolean onHoverEvent(MotionEvent ev) {
        synchronized (lock) {
            updateHoverLocked(ev);
        }
        return true;
    }

    /**
     * 手写笔 / 鼠标悬停事件入口（Activity.dispatchGenericMotionEvent 转发，避免被上层界面容器截走）：
     * 记录悬停位置用于橡皮指示环；悬停时侧键状态变化也纳入点击判定。
     */
    public boolean onStylusHover(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_HOVER_ENTER || act == MotionEvent.ACTION_HOVER_EXIT) {
            synchronized (lock) {
                updateHoverLocked(ev);
            }
            return true;
        }
        if (act == MotionEvent.ACTION_HOVER_MOVE) {
            boolean btn = hasStylusButton(ev);
            long now = ev.getEventTime();
            synchronized (lock) {
                updateHoverLocked(ev);
                if (btn != hoverBtnState) {
                    hoverBtnState = btn;
                    Log.i(TAG, "hover button " + (btn ? "down" : "up") + " btnState=" + ev.getButtonState()
                            + " tool=" + tool);
                    noteBtnSignal("悬空" + (btn ? "↓" : "↑") + " bs" + Integer.toHexString(ev.getButtonState())
                            + " tt" + ev.getToolType(0));
                    if (btn) {
                        hoverBtnDownTime = now;
                    } else {
                        if (btnKeyDown) {
                            // 侧键 KeyEvent 抬起丢失：悬停按键态已显示松开，主动结束按住态与临时橡皮
                            long held = now - btnKeyDownTime;
                            btnKeyDown = false;
                            boolean temp = btnTempErase || (penEraseMode && tool != TOOL_ERASER);
                            if (!penDown && (temp || erasing)) {
                                btnTempErase = false;
                                if (tool != TOOL_ERASER) penEraseMode = false;
                                if (erasing) {
                                    erasing = false;
                                    pendingSnap = null;
                                    notifyContentLocked();
                                }
                                live = null;
                                penPointerId = -1;
                                if (temp) fireTool();
                                hapticLocked(2);
                            } else if (!btnConsumed && held < BTN_LONG_MS) {
                                handleBtnClickLocked(now);
                            }
                            btnConsumed = false;
                        } else if (!btnConsumed && !penDown && now - hoverBtnDownTime < BTN_LONG_MS
                                && now - btnKeySeenTime > 600) {
                            // KeyEvent 通道已处理过的同一次按压（或正在书写/擦除）不再重复触发点击
                            handleBtnClickLocked(now);
                        }
                    }
                    dirty = true;
                    lock.notifyAll();
                }
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_HOVER_ENTER || act == MotionEvent.ACTION_HOVER_MOVE
                || act == MotionEvent.ACTION_HOVER_EXIT) {
            return onStylusHover(ev);
        }
        return super.onGenericMotionEvent(ev);
    }

    /** 侧键单击（悬空、未用于擦除、非长按）：识别并转换最近写完的一句（需持有 lock）。 */
    private void handleBtnClickLocked(long now) {
        if (btnLastRawTime != 0 && now - btnLastRawTime < BTN_DEDUPE_MS) return;
        btnLastRawTime = now;
        triggerBtnOcrLocked();
    }

    /** 单击笔侧键：把最近写完的一句交给本地识别并替换成楷体（置信度低于阈值则保留手写）。需持有 lock。 */
    private void triggerBtnOcrLocked() {
        if (!btnOcr) {
            toastLocked("笔侧键识别转换已关闭（菜单可重新开启）");
            return;
        }
        if (penDown || erasing || btnTempErase) return;
        if (!hasFreshInkLocked()) {
            toastLocked("先写一句话，再单击笔侧键识别转换（只认上次转换之后新写的字）");
            return;
        }
        hapticLocked(6);
        onAutoBeautifyFire();
    }

    /** 是否存在「上次成功转换之后新写的」普通笔迹（需持有 lock）。 */
    private boolean hasFreshInkLocked() {
        for (Ink.Stroke st : strokes) {
            if (st != null && st.type == Ink.TYPE_PEN && st.n > 0 && st.id > ocrWatermark) return true;
        }
        return false;
    }

    /** 书写途中按住侧键：收尾当前正在写的笔迹并切入「临时橡皮」，从当前笔尖位置开始擦（需持有 lock）。 */
    private void enterButtonEraseLocked(float sx, float sy, long now) {
        if (erasing) return;
        if (live != null && live.n >= 2) {
            pushHistoryLocked();
            strokes.add(live);
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
        }
        live = null;
        closureCand = false;
        btnTempErase = true;
        penEraseMode = true;
        erasing = true;
        eraseLastWx = toWorldX(sx);
        eraseLastWy = toWorldY(sy);
        pendingSnap = Ink.strokesToJsonString(strokes);
        eraseAtPoint(eraseLastWx, eraseLastWy);
        hapticLocked(3);
        fireTool();
        dirty = true;
        lock.notifyAll();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) return;
        synchronized (lock) {
            boolean dirtyNow = penDown || erasing || btnKeyDown || hoverActive || btnTempErase;
            boolean wasTemp = btnTempErase || (penEraseMode && tool != TOOL_ERASER);
            penDown = false;
            penPointerId = -1;
            erasing = false;
            btnKeyDown = false;
            btnTempErase = false;
            penEraseMode = false;
            btnConsumed = false;
            penSawBtnState = false;
            hoverActive = false;
            hoverBtnState = false;
            live = null;
            pendingSnap = null;
            if (wasTemp) fireTool();
            if (dirtyNow) {
                dirty = true;
                lock.notifyAll();
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int bsNow = ev.getButtonState();
        if (bsNow != lastTouchBtnState || (bsNow != 0 && ev.getActionMasked() == MotionEvent.ACTION_DOWN)) {
            lastTouchBtnState = bsNow;
            noteBtnSignal("触控 bs" + Integer.toHexString(bsNow) + " tt" + ev.getToolType(0)
                    + " " + ev.getActionMasked());
        }
        synchronized (lock) {
            evtCount++;
            int action = ev.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    onDown(ev, 0);
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    onDown(ev, ev.getActionIndex());
                    break;
                case MotionEvent.ACTION_MOVE:
                    onMove(ev);
                    break;
                case MotionEvent.ACTION_UP:
                    onUp(ev, 0);
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                    onUp(ev, ev.getActionIndex());
                    break;
                case MotionEvent.ACTION_CANCEL:
                    onCancel();
                    break;
                default:
                    break;
            }
            dirty = true;
            lock.notifyAll();
        }
        return true;
    }

    private void onDown(MotionEvent ev, int idx) {
        int tt = ev.getToolType(idx);
        int pid = ev.getPointerId(idx);
        float sx = ev.getX(idx), sy = ev.getY(idx);
        float p = ev.getPressure(idx);
        long now = ev.getEventTime();
        if (isPenType(tt)) {
            if (fCount > 0) cancelFingerGesture();
            requestUnbufferedDispatch(ev);
            hoverActive = false;
            penDown = true;
            penPointerId = pid;
            penSawBtnState = hasStylusButton(ev);
            boolean btn = btnHeldLocked(ev);
            if (btn) btnConsumed = true;
            btnTempErase = btn && tt != MotionEvent.TOOL_TYPE_ERASER && tool != TOOL_ERASER;
            penEraseMode = (tt == MotionEvent.TOOL_TYPE_ERASER) || tool == TOOL_ERASER || btn;
            if (btn) {
                Log.d(TAG, "touch down with button tt=" + tt + " tool=" + tool
                        + " btnState=" + ev.getButtonState());
            }
            stylusDown(tt, sx, sy, p, now);
        } else {
            if (penDown) return; // 手掌抑制
            fingerDown(pid, sx, sy, p, now);
        }
    }

    private void stylusDown(int toolType, float sx, float sy, float pRaw, long now) {
        cancelAutoBeautifyLocked();
        if (penEraseMode) {
            // 橡皮工具下笔尖双击：直接回到画笔（不把第二下当作擦除）
            if (tool == TOOL_ERASER) {
                if (lastEraseDownTime != 0 && now - lastEraseDownTime < Ink.DBL_TAP_MS
                        && Ink.dist(sx, sy, lastEraseDownSx, lastEraseDownSy) < Ink.DBL_TAP_DP * density) {
                    lastEraseDownTime = 0;
                    erasing = false;
                    pendingSnap = null;
                    setToolLocked(TOOL_PEN);
                    markUnsavedLocked();
                    scheduleSaveLocked();
                    toastLocked("笔尖双击 · 回到画笔");
                    hapticLocked(8);
                    penDown = false;
                    penPointerId = -1;
                    dirty = true;
                    lock.notifyAll();
                    return;
                }
                lastEraseDownTime = now;
                lastEraseDownSx = sx;
                lastEraseDownSy = sy;
            }
            erasing = true;
            eraseLastWx = toWorldX(sx);
            eraseLastWy = toWorldY(sy);
            pendingSnap = Ink.strokesToJsonString(strokes);
            eraseAtPoint(eraseLastWx, eraseLastWy);
            hapticLocked(3);
            return;
        }
        if (tool == TOOL_SELECT) {
            int handle = handleAtLocked(sx, sy);
            if (handle == 4) {
                lastSelDownTime = 0;
                beginSelRotateLocked(sx, sy);
                return;
            }
            if (handle >= 0) {
                lastSelDownTime = 0;
                beginSelScaleLocked(handle, sx, sy);
                return;
            }
            float wxd = toWorldX(sx), wyd = toWorldY(sy);
            if (lastSelDownTime != 0 && now - lastSelDownTime < Ink.DBL_TAP_MS
                    && Ink.dist(sx, sy, lastSelDownSx, lastSelDownSy) < Ink.DBL_TAP_DP * density) {
                lastSelDownTime = 0;
                // 双击落在文本对象上 → 编辑文字；否则照旧回到画笔
                final Ink.Stroke ts = textAtLocked(wxd, wyd);
                if (ts != null && ts.text != null) {
                    cancelSelInteractionLocked();
                    final long tid = ts.id;
                    final String ttxt = ts.text;
                    toastLocked("双击文字 · 编辑");
                    mainH.post(new Runnable() {
                        @Override
                        public void run() {
                            if (listener != null) listener.onEditText(tid, ttxt);
                        }
                    });
                    hapticLocked(6);
                    penDown = false;
                    penPointerId = -1;
                    dirty = true;
                    lock.notifyAll();
                    return;
                }
                cancelSelInteractionLocked();
                setToolLocked(TOOL_PEN);
                markUnsavedLocked();
                scheduleSaveLocked();
                toastLocked("笔尖双击 · 回到画笔");
                hapticLocked(8);
                penDown = false;
                penPointerId = -1;
                return;
            }
            lastSelDownTime = now;
            lastSelDownSx = sx;
            lastSelDownSy = sy;
            float wx = wxd, wy = wyd;
            if (!selIds.isEmpty() && insideSelBoxLocked(sx, sy)) {
                selDragPending = true;
                selDragActive = false;
                selDownSx = sx;
                selDownSy = sy;
                selOrig.clear();
                for (Ink.Stroke s : strokes) {
                    if (selIds.contains(s.id)) selOrig.put(s.id, s.pts.clone());
                }
            } else {
                lassoActive = true;
                lassoN = 0;
                lassoAdd(wx, wy);
                lassoStartTime = now;
                lassoDownSx = sx;
                lassoDownSy = sy;
                lassoCurSx = sx;
                lassoCurSy = sy;
            }
            return;
        }
        // 画笔 / 荧光笔
        float p = pRaw <= 0.001f ? 0.5f : Ink.clampP(pRaw);
        Ink.Stroke s = new Ink.Stroke();
        s.id = Ink.newId();
        s.type = (tool == TOOL_HL) ? Ink.TYPE_HL : Ink.TYPE_PEN;
        s.color = Ink.parseColor(tool == TOOL_HL ? hlColor : penColor);
        s.size = tool == TOOL_HL ? Ink.clampSize(hlSize) : Ink.clampSize(penSize);
        s.w = tool == TOOL_HL ? hlW : penW;
        s.tp = ((s.type == Ink.TYPE_PEN && penTaper) ? Ink.TAPER_FULL : Ink.TAPER_NONE)
                | ((s.type == Ink.TYPE_PEN && penPencil) ? Ink.TP_PENCIL : 0);
        live = s;
        pSmooth = p;
        closureCand = false;
        float wx = toWorldX(sx), wy = toWorldY(sy);
        lastSx = sx;
        lastSy = sy;
        liveAddPointLocked(wx, wy, p, sx, sy, now);
        hapticLocked(2);
    }

    private void liveAddPointLocked(float wx, float wy, float p, float sx, float sy, long now) {
        if (live == null) return;
        live.addPoint(wx, wy, p);
        hudPenP = p;
        pushWave(penWave, p, true);
        if (live.type == Ink.TYPE_PEN && tool == TOOL_PEN && live.n >= (int) Ink.CLOSE_MIN_PTS) {
            checkClosureLocked(sx, sy, now);
        }
    }

    private void checkClosureLocked(float sx, float sy, long now) {
        if (now < cooldownUntil) {
            closureCand = false;
            return;
        }
        Ink.Stroke s = live;
        if (s == null || s.n < 8) return;
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        double perim = 0;
        float px = 0, py = 0;
        for (int i = 0; i < s.n; i++) {
            float x = s.pts[i * 3], y = s.pts[i * 3 + 1];
            if (x < minx) minx = x;
            if (x > maxx) maxx = x;
            if (y < miny) miny = y;
            if (y > maxy) maxy = y;
            if (i > 0) {
                float dx = x - px, dy = y - py;
                perim += Math.sqrt(dx * dx + dy * dy);
            }
            px = x;
            py = y;
        }
        float dpw = density / vs;
        float dStart = Ink.dist(px, py, s.pts[0], s.pts[1]);
        boolean ok = (maxx - minx) >= Ink.CLOSE_MIN_BOX_DP * dpw
                && (maxy - miny) >= Ink.CLOSE_MIN_BOX_DP * dpw
                && perim >= Ink.CLOSE_PERIM_DP * dpw
                && dStart <= Ink.CLOSE_NEAR_DP * dpw;
        if (ok) {
            if (!closureCand) {
                closureCand = true;
                closureSince = now;
                closureSx = sx;
                closureSy = sy;
            }
        } else if (closureCand) {
            closureCand = false;
        }
    }

    private void onMove(MotionEvent ev) {
        if (penDown) {
            int pi = ev.findPointerIndex(penPointerId);
            if (pi < 0) return;
            boolean btn = btnHeldLocked(ev);
            if (btnTempErase && !btn) {
                // 侧键松开：结束临时橡皮（本次抬笔前不再书写）
                btnTempErase = false;
                if (penSawBtnState) btnKeyDown = false;
                if (tool != TOOL_ERASER && erasing) {
                    erasing = false;
                    penEraseMode = false;
                    pendingSnap = null;
                    notifyContentLocked();
                    penDown = false;
                    penPointerId = -1;
                    fireTool();
                    hapticLocked(2);
                    dirty = true;
                    lock.notifyAll();
                    return;
                }
                if (tool == TOOL_ERASER) penEraseMode = true;
            } else if (!btnTempErase && !erasing && btn
                    && (tool == TOOL_PEN || tool == TOOL_HL)) {
                // 落笔途中按下侧键：先收笔入栈，再转为临时橡皮
                btnConsumed = true;
                enterButtonEraseLocked(ev.getX(pi), ev.getY(pi), ev.getEventTime());
                Log.d(TAG, "button pressed mid-stroke -> temp eraser");
            }
            int hs = ev.getHistorySize();
            for (int h = 0; h < hs; h++) {
                float p = ev.getHistoricalPressure(pi, h);
                if (p <= 0.001f) p = 0.5f;
                stylusMoveSample(ev.getHistoricalX(pi, h), ev.getHistoricalY(pi, h), p, ev.getHistoricalEventTime(h));
            }
            float p = ev.getPressure(pi);
            if (p <= 0.001f) p = 0.5f;
            stylusMoveSample(ev.getX(pi), ev.getY(pi), p, ev.getEventTime());
        } else {
            int pc = ev.getPointerCount();
            for (int i = 0; i < pc; i++) {
                if (isPenType(ev.getToolType(i))) continue;
                int pid = ev.getPointerId(i);
                fingerMove(pid, ev.getX(i), ev.getY(i), ev.getPressure(i), ev.getEventTime());
            }
        }
    }

    private void stylusMoveSample(float sx, float sy, float pRaw, long time) {
        if (!penDown) return;
        if (erasing) {
            float wx = toWorldX(sx), wy = toWorldY(sy);
            eraseSegment(eraseLastWx, eraseLastWy, wx, wy);
            eraseLastWx = wx;
            eraseLastWy = wy;
            return;
        }
        if (tool == TOOL_SELECT) {
            if (selRotActive) {
                float csx = selRotCx * vs + vtx, csy = selRotCy * vs + vty;
                float ang = (float) Math.atan2(sy - csy, sx - csx);
                float d = ang - selRotStartAng;
                while (d > (float) Math.PI) d -= (float) (Math.PI * 2);
                while (d < -(float) Math.PI) d += (float) (Math.PI * 2);
                if (Math.abs(d - selRotDelta) > 0.0005f) {
                    selRotDelta = d;
                    applySelRotateLocked(d);
                }
                return;
            }
            if (selScaleActive) {
                float asx = selScaleAx * vs + vtx, asy = selScaleAy * vs + vty;
                float f = Ink.dist(sx, sy, asx, asy) / Math.max(1f, selScaleStartDist);
                if (f < 0.08f) f = 0.08f;
                if (f > 20f) f = 20f;
                if (Math.abs(f - selScaleFactor) > 0.0005f) {
                    selScaleFactor = f;
                    applySelScaleLocked(f);
                }
                return;
            }
            if (selDragPending || selDragActive) {
                if (!selDragActive && Ink.dist(sx, sy, selDownSx, selDownSy) > Ink.SEL_DRAG_DP * density) {
                    selDragActive = true;
                    selDragPending = false;
                    pendingSnap = Ink.strokesToJsonString(strokes);
                    hapticLocked(3);
                }
                if (selDragActive) {
                    float ndx = (sx - selDownSx) / vs;
                    float ndy = (sy - selDownSy) / vs;
                    if (ndx != selDx || ndy != selDy) {
                        selDx = ndx;
                        selDy = ndy;
                        applySelTranslationLocked(selDx, selDy);
                    }
                }
            } else if (lassoActive) {
                float wx = toWorldX(sx), wy = toWorldY(sy);
                float minStep = 1.5f * density / vs;
                if (lassoN == 0 || Ink.dist(wx, wy, lassoXs[lassoN - 1], lassoYs[lassoN - 1]) > minStep) {
                    lassoAdd(wx, wy);
                }
                lassoCurSx = sx;
                lassoCurSy = sy;
            }
            return;
        }
        if (live == null) return;
        if (Ink.dist(sx, sy, lastSx, lastSy) < Ink.SAMPLE_MIN_DP * density) return;
        float p = pRaw <= 0.001f ? pSmooth : Ink.clampP(pRaw);
        // 压感平滑：加力跟手快、收力稍缓，既保留提按细节又不过冲抖动
        pSmooth += (p - pSmooth) * (p > pSmooth ? 0.55f : 0.38f);
        float wx = toWorldX(sx), wy = toWorldY(sy);
        lastSx = sx;
        lastSy = sy;
        liveAddPointLocked(wx, wy, pSmooth, sx, sy, time);
        if (closureCand && Ink.dist(sx, sy, closureSx, closureSy) > Ink.CLOSE_MOVE_CANCEL_DP * density) {
            closureCand = false;
        }
    }

    private void onUp(MotionEvent ev, int idx) {
        int tt = ev.getToolType(idx);
        int pid = ev.getPointerId(idx);
        long now = ev.getEventTime();
        if (penDown && pid == penPointerId) {
            float p = ev.getPressure(idx);
            if (p <= 0.001f) p = pSmooth > 0 ? pSmooth : 0.5f;
            boolean wasTemp = btnTempErase || (penEraseMode && tool != TOOL_ERASER);
            stylusMoveSample(ev.getX(idx), ev.getY(idx), p, now);
            stylusUpLocked(now);
            penDown = false;
            penPointerId = -1;
            penSawBtnState = false;
            btnTempErase = false;
            if (tool != TOOL_ERASER) penEraseMode = false;
            if (wasTemp) fireTool();
        } else if (!isPenType(tt)) {
            fingerUp(pid, now);
        }
    }

    private void stylusUpLocked(long now) {
        if (erasing) {
            erasing = false;
            btnTempErase = false;
            penEraseMode = false;
            pendingSnap = null;
            notifyContentLocked();
            return;
        }
        if (tool == TOOL_SELECT) {
            if (selRotActive) {
                boolean changed = Math.abs(selRotDelta) > 0.01f;
                selRotActive = false;
                selRotDelta = 0f;
                selOrig.clear();
                selRotOrig.clear();
                if (changed) {
                    commitPendingHistoryLocked();
                    markUnsavedLocked();
                    scheduleSaveLocked();
                    toastLocked("已旋转选区");
                } else {
                    pendingSnap = null;
                }
                notifyContentLocked();
                dirty = true;
                lock.notifyAll();
                return;
            }
            if (selScaleActive) {
                boolean changed = Math.abs(selScaleFactor - 1f) > 0.001f;
                selScaleActive = false;
                selScaleCorner = -1;
                selOrig.clear();
                selScaleFactor = 1f;
                if (changed) {
                    commitPendingHistoryLocked();
                    markUnsavedLocked();
                    scheduleSaveLocked();
                    toastLocked("已缩放选区");
                } else {
                    pendingSnap = null;
                }
                notifyContentLocked();
                dirty = true;
                lock.notifyAll();
            } else if (selDragActive) {
                selDragActive = false;
                selDragPending = false;
                selOrig.clear();
                selDx = 0f;
                selDy = 0f;
                commitPendingHistoryLocked();
                markUnsavedLocked();
                scheduleSaveLocked();
                notifyContentLocked();
            } else if (selDragPending) {
                selDragPending = false;
            } else if (lassoActive) {
                lassoActive = false;
                finishLassoLocked(now);
            }
            return;
        }
        // 抬笔时结束闭合候补：未保持到触发时间（520ms）就抬笔，说明用户只是照常收笔，
        // 这一笔必须正常保留入栈，不能因为「曾接近起点」而丢弃。
        closureCand = false;
        if (live != null) {
            if (live.n >= 1) {
                cooldownUntil = now + Ink.CLOSE_COOLDOWN_MS;
                // 图形规整：普通画笔笔画停笔时尝试拟合为直线 / 矩形 / 圆椭圆 / 三角形
                if (shapeSnap && live.type == Ink.TYPE_PEN && tool == TOOL_PEN) {
                    ShapeSnap.Snap snap = ShapeSnap.detect(live.pts, live.n);
                    if (snap != null) {
                        live.pts = snap.pts;
                        live.n = snap.pts.length / 3;
                        live.tp = Ink.TAPER_NONE;
                        Ink.invalidate(live);
                        if (snap.kind != ShapeSnap.KIND_LINE) {
                            toastLocked("已规整为" + snap.label() + " · 可撤销");
                        }
                    }
                }
                pushHistoryLocked();
                strokes.add(live);
                lastInkStrokeId = (live.type == Ink.TYPE_PEN) ? live.id : -1;
                layersDirty = true;
                markUnsavedLocked();
                scheduleSaveLocked();
                notifyContentLocked();
                armBtnOcrLocked();
            }
            live = null;
        }
    }

    private void onCancel() {
        cancelAutoBeautifyLocked();
        boolean wasTemp = btnTempErase || (penEraseMode && tool != TOOL_ERASER);
        btnTempErase = false;
        penEraseMode = false;
        penSawBtnState = false;
        erasing = false;
        if (wasTemp) fireTool();
        if (penDown) {
            if (selDragActive || selDragPending || selScaleActive || selRotActive) {
                restoreSelOriginalLocked();
            }
            live = null;
            closureCand = false;
            selDragPending = false;
            selDragActive = false;
            selScaleActive = false;
            selScaleCorner = -1;
            selScaleFactor = 1f;
            selRotActive = false;
            selRotDelta = 0f;
            selRotOrig.clear();
            lassoActive = false;
            selOrig.clear();
            pendingSnap = null;
            selDx = 0f;
            selDy = 0f;
            penDown = false;
            penPointerId = -1;
        }
        resetFingersLocked();
    }

    // =====================================================================
    //  橡皮
    // =====================================================================
    private void eraseAtPoint(float wx, float wy) {
        float r = Ink.ER_R[Ink.clampSize(eraserSize)];
        eraseCapsule(new float[]{wx}, new float[]{wy}, 1, r);
    }

    private void eraseSegment(float x0, float y0, float x1, float y1) {
        float r = Ink.ER_R[Ink.clampSize(eraserSize)];
        float step = Math.max(1.2f, Math.min(4f, r * 0.22f));
        float d = (float) Math.hypot(x1 - x0, y1 - y0);
        if (d < 0.0001f) return;
        int cn = Math.max(1, (int) Math.ceil(d / step));
        float[] cx = new float[cn + 1];
        float[] cy = new float[cn + 1];
        for (int i = 0; i <= cn; i++) {
            float t = i / (float) cn;
            cx[i] = x0 + (x1 - x0) * t;
            cy[i] = y0 + (y1 - y0) * t;
        }
        eraseCapsule(cx, cy, cn + 1, r);
    }

    private void eraseCapsule(float[] cx, float[] cy, int cn, float r) {
        boolean changed = false;
        if (eraserWhole) {
            for (int i = strokes.size() - 1; i >= 0; i--) {
                if (strokes.get(i).hidden) continue;
                if (Ink.touchCapsule(strokes.get(i), cx, cy, cn, r)) {
                    strokes.remove(i);
                    changed = true;
                }
            }
        } else {
            ArrayList<Ink.Stroke> out = new ArrayList<>(strokes.size() + 4);
            for (Ink.Stroke s : strokes) {
                if (s.hidden) { out.add(s); continue; }
                List<Ink.Stroke> parts = Ink.eraseCapsule(s, cx, cy, cn, r);
                if (parts == null) {
                    out.add(s);
                } else {
                    out.addAll(parts);
                    changed = true;
                }
            }
            if (changed) {
                strokes.clear();
                strokes.addAll(out);
            }
        }
        if (changed) {
            commitPendingHistoryLocked();
            selIds.clear();
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
        }
    }

    // =====================================================================
    //  选择（套索 / 拖动 / 改色 / 复制 / 删除）
    // =====================================================================
    private void lassoAdd(float wx, float wy) {
        if (lassoN >= lassoXs.length) {
            int cap = lassoXs.length * 2;
            float[] nx = new float[cap], ny = new float[cap];
            System.arraycopy(lassoXs, 0, nx, 0, lassoN);
            System.arraycopy(lassoYs, 0, ny, 0, lassoN);
            lassoXs = nx;
            lassoYs = ny;
        }
        lassoXs[lassoN] = wx;
        lassoYs[lassoN] = wy;
        lassoN++;
    }

    private boolean insideSelBoxLocked(float sx, float sy) {
        float[] bb = Ink.pointsBBox(strokes, selIds);
        if (bb == null) return false;
        float pad = 10f * density;
        float l = bb[0] * vs + vtx - pad;
        float t = bb[1] * vs + vty - pad;
        float r = bb[2] * vs + vtx + pad;
        float b = bb[3] * vs + vty + pad;
        return sx >= l && sx <= r && sy >= t && sy <= b;
    }

    private void finishLassoLocked(long now) {
        boolean tiny = lassoN < 3
                || (Ink.dist(lassoCurSx, lassoCurSy, lassoDownSx, lassoDownSy) < Ink.LASSO_TAP_MOVE_DP * density
                && now - lassoStartTime < Ink.LASSO_TAP_MS);
        if (tiny) {
            if (!selIds.isEmpty()) {
                selIds.clear();
                toastLocked("已取消选区");
                notifyContentLocked();
            }
            return;
        }
        selectByPolygonLocked(lassoXs, lassoYs, lassoN);
    }

    private void selectByPolygonLocked(float[] xs, float[] ys, int m) {
        selIds.clear();
        int cnt = 0;
        for (Ink.Stroke s : strokes) {
            if (s.hidden) continue;
            if (Ink.hitLasso(s, xs, ys, m)) {
                selIds.add(s.id);
                cnt++;
            }
        }
        if (cnt > 0) {
            toastLocked("已选中 " + cnt + " 笔");
            hapticLocked(8);
        } else {
            toastLocked("圈内没有笔迹");
        }
        notifyContentLocked();
    }

    private void triggerClosureLocked(long now) {
        closureCand = false;
        cooldownUntil = now + Ink.CLOSE_COOLDOWN_MS;
        Ink.Stroke l = live;
        live = null;
        penDown = false;
        penPointerId = -1;
        if (l == null || l.n < 3) return;
        setToolLocked(TOOL_SELECT);
        float[] xs = new float[l.n], ys = new float[l.n];
        for (int i = 0; i < l.n; i++) {
            xs[i] = l.pts[i * 3];
            ys[i] = l.pts[i * 3 + 1];
        }
        selIds.clear();
        int cnt = 0;
        for (Ink.Stroke s : strokes) {
            if (s.hidden) continue;
            if (Ink.hitLasso(s, xs, ys, l.n)) {
                selIds.add(s.id);
                cnt++;
            }
        }
        if (cnt > 0) toastLocked("已选中 " + cnt + " 笔");
        else toastLocked("圈内没有笔迹");
        hapticLocked(10);
        markUnsavedLocked();
        scheduleSaveLocked();
        notifyContentLocked();
    }

    private void applySelTranslationLocked(float dx, float dy) {
        for (Ink.Stroke s : strokes) {
            if (!selIds.contains(s.id)) continue;
            float[] o = selOrig.get(s.id);
            if (o == null) continue;
            int len = Math.min(o.length, s.pts.length);
            for (int i = 0; i + 2 < len; i += 3) {
                s.pts[i] = o[i] + dx;
                s.pts[i + 1] = o[i + 1] + dy;
                s.pts[i + 2] = o[i + 2];
            }
            Ink.invalidate(s);
        }
        layersDirty = true;
    }

    private void restoreSelOriginalLocked() {
        for (Ink.Stroke s : strokes) {
            if (!selIds.contains(s.id)) continue;
            float[] o = selOrig.get(s.id);
            if (o == null) continue;
            int len = Math.min(o.length, s.pts.length);
            System.arraycopy(o, 0, s.pts, 0, len);
            Float r0 = selRotOrig.get(s.id);
            if (r0 != null) s.rot = r0;
            Ink.invalidate(s);
        }
        layersDirty = true;
        selDx = 0f;
        selDy = 0f;
    }

    private void cancelSelInteractionLocked() {
        selDragPending = false;
        selDragActive = false;
        selScaleActive = false;
        selScaleCorner = -1;
        selScaleFactor = 1f;
        selRotActive = false;
        selRotDelta = 0f;
        selRotOrig.clear();
        selOrig.clear();
        selDx = 0f;
        selDy = 0f;
        lassoActive = false;
    }

    // ----- 选区缩放 -----
    private void beginSelScaleLocked(int corner, float sx, float sy) {
        float[] b = new float[4];
        if (!fillSelBoxScreenLocked(b)) return;
        float ax, ay;
        switch (corner) {
            case 0: ax = b[2]; ay = b[3]; break;  // 左上 → 锚右下
            case 1: ax = b[0]; ay = b[3]; break;  // 右上 → 锚左下
            case 2: ax = b[0]; ay = b[1]; break;  // 右下 → 锚左上
            default: ax = b[2]; ay = b[1]; break; // 左下 → 锚右上
        }
        selScaleActive = true;
        selScaleCorner = corner;
        selScaleAx = toWorldX(ax);
        selScaleAy = toWorldY(ay);
        selScaleDownSx = sx;
        selScaleDownSy = sy;
        selScaleStartDist = Math.max(2f * density, Ink.dist(sx, sy, ax, ay));
        selScaleFactor = 1f;
        selOrig.clear();
        for (Ink.Stroke s : strokes) {
            if (selIds.contains(s.id)) selOrig.put(s.id, s.pts.clone());
        }
        selDragPending = false;
        selDragActive = false;
        pendingSnap = Ink.strokesToJsonString(strokes);
        hapticLocked(3);
    }

    /** 以 (selScaleAx, selScaleAy) 为锚点，把选区内所有点按比例 f 等比缩放。需持有 lock。 */
    private void applySelScaleLocked(float f) {
        for (Ink.Stroke s : strokes) {
            if (!selIds.contains(s.id)) continue;
            float[] o = selOrig.get(s.id);
            if (o == null) continue;
            for (int k = 0; k < s.n; k++) {
                int i = k * 3;
                s.pts[i] = selScaleAx + (o[i] - selScaleAx) * f;
                s.pts[i + 1] = selScaleAy + (o[i + 1] - selScaleAy) * f;
                s.pts[i + 2] = o[i + 2];
            }
            // 文本对象：字号一起缩放（pts[2] 是字号）；图片对象：宽度一起缩放（pts[2] 是宽）
            if (s.type == Ink.TYPE_TEXT && s.n > 0) s.pts[2] = o[2] * f;
            if (s.type == Ink.TYPE_IMAGE && s.n > 0) s.pts[2] = o[2] * f;
            Ink.invalidate(s);
        }
        layersDirty = true;
    }

    // ----- 选区旋转 -----
    private void beginSelRotateLocked(float sx, float sy) {
        float[] b = new float[4];
        if (!fillSelBoxScreenLocked(b)) return;
        selRotCx = toWorldX((b[0] + b[2]) * 0.5f);
        selRotCy = toWorldY((b[1] + b[3]) * 0.5f);
        float csx = selRotCx * vs + vtx, csy = selRotCy * vs + vty;
        selRotStartAng = (float) Math.atan2(sy - csy, sx - csx);
        selRotDelta = 0f;
        selRotActive = true;
        selOrig.clear();
        selRotOrig.clear();
        for (Ink.Stroke s : strokes) {
            if (selIds.contains(s.id)) {
                selOrig.put(s.id, s.pts.clone());
                selRotOrig.put(s.id, s.rot);
            }
        }
        selDragPending = false;
        selDragActive = false;
        selScaleActive = false;
        pendingSnap = Ink.strokesToJsonString(strokes);
        hapticLocked(3);
    }

    /** 绕 (selRotCx, selRotCy) 把选区旋转 delta 弧度（基于按下时的原始点列，避免累积误差）。 */
    private void applySelRotateLocked(float delta) {
        float cos = (float) Math.cos(delta), sin = (float) Math.sin(delta);
        for (Ink.Stroke s : strokes) {
            if (!selIds.contains(s.id)) continue;
            float[] o = selOrig.get(s.id);
            if (o == null) continue;
            int len = Math.min(o.length, s.pts.length);
            for (int i = 0; i + 2 < len; i += 3) {
                float dx = o[i] - selRotCx, dy = o[i + 1] - selRotCy;
                s.pts[i] = selRotCx + dx * cos - dy * sin;
                s.pts[i + 1] = selRotCy + dx * sin + dy * cos;
                s.pts[i + 2] = o[i + 2];
            }
            if (s.type == Ink.TYPE_TEXT || s.type == Ink.TYPE_IMAGE) {
                Float r0 = selRotOrig.get(s.id);
                s.rot = (r0 == null ? 0f : r0) + delta;
            }
            Ink.invalidate(s);
        }
        layersDirty = true;
    }

    /** 以选区中心为基准旋转（供菜单 / 快捷按钮调用，一次 15°，可撤销）。 */
    public void rotateSelectionBy(float deg) {
        if (Math.abs(deg) < 0.01f) return;
        float delta = (float) Math.toRadians(deg);
        synchronized (lock) {
            if (selIds.isEmpty()) return;
            float[] bb = Ink.pointsBBox(strokes, selIds);
            if (bb == null) return;
            float cx = (bb[0] + bb[2]) * 0.5f, cy = (bb[1] + bb[3]) * 0.5f;
            float cos = (float) Math.cos(delta), sin = (float) Math.sin(delta);
            pushHistoryLocked();
            for (Ink.Stroke s : strokes) {
                if (!selIds.contains(s.id)) continue;
                for (int k = 0; k < s.n; k++) {
                    int i = k * 3;
                    float dx = s.pts[i] - cx, dy = s.pts[i + 1] - cy;
                    s.pts[i] = cx + dx * cos - dy * sin;
                    s.pts[i + 1] = cy + dx * sin + dy * cos;
                }
                if (s.type == Ink.TYPE_TEXT || s.type == Ink.TYPE_IMAGE) s.rot += delta;
                Ink.invalidate(s);
            }
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
            toastLocked("选区旋转 " + Math.round(deg) + "°");
        }
        hapticLocked(6);
    }

    /** 以选区包围盒中心为基准等比缩放（供菜单 / 快捷按钮调用，可撤销）。 */
    public void scaleSelectionBy(float factor) {
        if (factor <= 0.01f) return;
        synchronized (lock) {
            if (selIds.isEmpty()) return;
            float[] bb = Ink.pointsBBox(strokes, selIds);
            if (bb == null) return;
            float cx = (bb[0] + bb[2]) * 0.5f;
            float cy = (bb[1] + bb[3]) * 0.5f;
            pushHistoryLocked();
            for (Ink.Stroke s : strokes) {
                if (!selIds.contains(s.id)) continue;
                for (int k = 0; k < s.n; k++) {
                    int i = k * 3;
                    s.pts[i] = cx + (s.pts[i] - cx) * factor;
                    s.pts[i + 1] = cy + (s.pts[i + 1] - cy) * factor;
                }
                if (s.type == Ink.TYPE_TEXT && s.n > 0) s.pts[2] = s.pts[2] * factor;
                if (s.type == Ink.TYPE_IMAGE && s.n > 0) s.pts[2] = s.pts[2] * factor;
                Ink.invalidate(s);
            }
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
            toastLocked("选区缩放至 " + Math.round(factor * 100f) + "%");
        }
        hapticLocked(6);
    }


    // =====================================================================
    //  手指：平移 / 缩放 / 双指轻触撤销 / 手掌抑制
    // =====================================================================
    private void fingerDown(int pid, float sx, float sy, float p, long now) {
        if (pid < 0 || pid >= MAXP) return;
        if (fBlocked) return;
        if (fCount >= 2) return;
        fActive[pid] = true;
        fDownSx[pid] = sx;
        fDownSy[pid] = sy;
        fMoveSx[pid] = sx;
        fMoveSy[pid] = sy;
        fCount++;
        hudTouchP = p;
        pushWave(touchWave, p, false);
        if (fCount == 1) {
            fMode = 1;
            panActive = false;
        } else if (fCount == 2) {
            fMode = 2;
            panActive = false;
            pinchActive = false;
            twoTapCand = true;
            twoTapCancelled = false;
            twoTapTime = now;
            fIdA = -1;
            fIdB = -1;
            for (int i = 0; i < MAXP; i++) {
                if (fActive[i]) {
                    if (fIdA < 0) fIdA = i;
                    else fIdB = i;
                }
            }
            if (fIdA >= 0 && fIdB >= 0) {
                float ax = fMoveSx[fIdA], ay = fMoveSy[fIdA];
                float bx = fMoveSx[fIdB], by = fMoveSy[fIdB];
                pinchStartDist = Math.max(1f, Ink.dist(ax, ay, bx, by));
                pinchMidSx = (ax + bx) * 0.5f;
                pinchMidSy = (ay + by) * 0.5f;
                pinchFocusWx = toWorldX(pinchMidSx);
                pinchFocusWy = toWorldY(pinchMidSy);
                pinchStartVs = vs;
            }
        }
    }

    private void fingerMove(int pid, float sx, float sy, float p, long now) {
        if (pid < 0 || pid >= MAXP || !fActive[pid] || fBlocked) return;
        fMoveSx[pid] = sx;
        fMoveSy[pid] = sy;
        if (fCount == 1) {
            if (!panActive) {
                if (Ink.dist(sx, sy, fDownSx[pid], fDownSy[pid]) > Ink.PAN_DP * density) {
                    panActive = true;
                    panWx = toWorldX(sx);
                    panWy = toWorldY(sy);
                }
            } else {
                vtx = sx - panWx * vs;
                vty = sy - panWy * vs;
                fitted = false;
                camerasChangedLocked();
            }
        } else if (fCount == 2 && fIdA >= 0 && fIdB >= 0) {
            float ax = fMoveSx[fIdA], ay = fMoveSy[fIdA];
            float bx = fMoveSx[fIdB], by = fMoveSy[fIdB];
            float ta = Ink.PINCH_DP * density;
            float dA = Ink.dist(ax, ay, fDownSx[fIdA], fDownSy[fIdA]);
            float dB = Ink.dist(bx, by, fDownSx[fIdB], fDownSy[fIdB]);
            if (dA > ta || dB > ta) twoTapCancelled = true;
            float d = Math.max(1f, Ink.dist(ax, ay, bx, by));
            float mx = (ax + bx) * 0.5f;
            float my = (ay + by) * 0.5f;
            if (!pinchActive) {
                if (twoTapCancelled
                        || Math.abs(d - pinchStartDist) > Ink.PINCH_DP * density
                        || Ink.dist(mx, my, pinchMidSx, pinchMidSy) > Ink.PINCH_DP * density) {
                    pinchActive = true;
                    twoTapCancelled = true;
                }
            }
            if (pinchActive) {
                float nvs = clampVs(pinchStartVs * (d / pinchStartDist));
                vs = nvs;
                vtx = mx - pinchFocusWx * vs;
                vty = my - pinchFocusWy * vs;
                fitted = false;
                camerasChangedLocked();
            }
        }
        dirty = true;
    }

    private void fingerUp(int pid, long now) {
        if (pid < 0 || pid >= MAXP) return;
        if (!fActive[pid]) return;
        fActive[pid] = false;
        fCount--;
        if (fCount == 0) {
            if (fMode == 2 && twoTapCand && !twoTapCancelled && !pinchActive && (now - twoTapTime) <= Ink.TWO_TAP_MS) {
                undoFromGestureLocked();
            }
            fMode = 0;
            panActive = false;
            pinchActive = false;
            twoTapCand = false;
            twoTapCancelled = false;
            fBlocked = false;
            fIdA = -1;
            fIdB = -1;
        } else {
            // 手势结束后剩余的指头在全部抬起前不产生动作
            fBlocked = true;
            panActive = false;
            pinchActive = false;
            twoTapCand = false;
        }
    }

    private void cancelFingerGesture() {
        boolean any = false;
        for (int i = 0; i < MAXP; i++) {
            if (fActive[i]) {
                any = true;
                break;
            }
        }
        if (!any) return;
        fBlocked = true;
        fMode = 0;
        panActive = false;
        pinchActive = false;
        twoTapCand = false;
        twoTapCancelled = true;
        fIdA = -1;
        fIdB = -1;
    }

    private void resetFingersLocked() {
        for (int i = 0; i < MAXP; i++) fActive[i] = false;
        fCount = 0;
        fBlocked = false;
        fMode = 0;
        panActive = false;
        pinchActive = false;
        twoTapCand = false;
        twoTapCancelled = false;
        fIdA = -1;
        fIdB = -1;
    }

    // =====================================================================
    //  相机 / 视图
    // =====================================================================
    private void camerasChangedLocked() {
        layersDirty = true;
        dotsValid = false;
        int pct = Math.round(vs / density * 100f);
        if (pct != lastZoomPct || fitted != lastFitted) {
            lastZoomPct = pct;
            lastFitted = fitted;
            fireView();
        }
    }

    private void zoomByLocked(float f) {
        if (sw <= 0 || sh <= 0) {
            vs = clampVs(vs * f);
            return;
        }
        float cx = sw * 0.5f, cy = sh * 0.5f;
        float wx = toWorldX(cx), wy = toWorldY(cy);
        vs = clampVs(vs * f);
        vtx = cx - wx * vs;
        vty = cy - wy * vs;
        fitted = false;
        camerasChangedLocked();
    }

    private void zoomResetLocked() {
        if (sw <= 0 || sh <= 0) {
            vs = density;
            fitted = false;
            camerasChangedLocked();
            return;
        }
        float cx = sw * 0.5f, cy = sh * 0.5f;
        float wx = toWorldX(cx), wy = toWorldY(cy);
        vs = density;
        vtx = cx - wx * vs;
        vty = cy - wy * vs;
        fitted = false;
        camerasChangedLocked();
    }

    private void zoomFitLocked() {
        float[] bb = Ink.contentBBox(strokes);
        if (bb == null) {
            zoomResetLocked();
            return;
        }
        if (sw <= 0 || sh <= 0) {
            fitted = true;
            return;
        }
        float m = 44f * density;
        float aw = Math.max(1f, sw - 2f * m);
        float ah = Math.max(1f, sh - 2f * m);
        float bw = Math.max(1e-3f, bb[2] - bb[0]);
        float bh = Math.max(1e-3f, bb[3] - bb[1]);
        float nvs = clampVs(Math.min(aw / bw, ah / bh));
        float bcx = (bb[0] + bb[2]) * 0.5f;
        float bcy = (bb[1] + bb[3]) * 0.5f;
        vs = nvs;
        vtx = sw * 0.5f - bcx * nvs;
        vty = sh * 0.5f - bcy * nvs;
        fitted = true;
        camerasChangedLocked();
    }

    // =====================================================================
    //  历史
    // =====================================================================
    private void pushHistoryLocked() {
        undoStack.add(Ink.strokesToJsonString(strokes));
        if (undoStack.size() > Ink.HISTORY_MAX) undoStack.remove(0);
        redoStack.clear();
    }

    /** 把 pendingSnap（动作前的快照）正式压入撤销栈；无快照则忽略。 */
    private void commitPendingHistoryLocked() {
        if (pendingSnap == null) return;
        undoStack.add(pendingSnap);
        if (undoStack.size() > Ink.HISTORY_MAX) undoStack.remove(0);
        redoStack.clear();
        pendingSnap = null;
    }

    private void applySnapshotLocked(String snap) {
        cancelAutoBeautifyLocked();
        ArrayList<Ink.Stroke> restored = Ink.strokesFromJsonString(snap);
        strokes = restored;
        if (ocrPrevWatermark > 0) ocrWatermark = ocrPrevWatermark; // 撤销转换后恢复的手写重新算「刚写的」
        lastInkStrokeId = -1;
        for (int i = strokes.size() - 1; i >= 0; i--) {
            Ink.Stroke st = strokes.get(i);
            if (st != null && st.type == Ink.TYPE_PEN && st.n > 0 && st.id > ocrWatermark) {
                lastInkStrokeId = st.id;
                break;
            }
        }
        selIds.clear();
        selOrig.clear();
        selDragPending = false;
        selDragActive = false;
        selScaleActive = false;
        selScaleCorner = -1;
        selScaleFactor = 1f;
        selRotActive = false;
        selRotDelta = 0f;
        selRotOrig.clear();
        lassoActive = false;
        live = null;
        closureCand = false;
        layersDirty = true;
        markUnsavedLocked();
        scheduleSaveLocked();
        notifyContentLocked();
    }

    private void undoFromGestureLocked() {
        if (undoStack.isEmpty()) {
            toastLocked("没有可撤销的操作");
            return;
        }
        redoStack.add(Ink.strokesToJsonString(strokes));
        String snap = undoStack.remove(undoStack.size() - 1);
        applySnapshotLocked(snap);
        hapticLocked(8);
    }

    private void undoLocked() {
        if (undoStack.isEmpty()) {
            toastLocked("没有可撤销的操作");
            return;
        }
        redoStack.add(Ink.strokesToJsonString(strokes));
        String snap = undoStack.remove(undoStack.size() - 1);
        applySnapshotLocked(snap);
        hapticLocked(8);
    }

    private void redoLocked() {
        if (redoStack.isEmpty()) {
            toastLocked("没有可重做的操作");
            return;
        }
        undoStack.add(Ink.strokesToJsonString(strokes));
        if (undoStack.size() > Ink.HISTORY_MAX) undoStack.remove(0);
        String snap = redoStack.remove(redoStack.size() - 1);
        applySnapshotLocked(snap);
        hapticLocked(8);
    }

    // =====================================================================
    //  保存
    // =====================================================================
    private void markUnsavedLocked() {
        unsaved = true;
        updatedAt = System.currentTimeMillis();
    }

    private void scheduleSaveLocked() {
        mainH.removeCallbacks(saveRunnable);
        mainH.postDelayed(saveRunnable, 280L);
    }

    private NoteStore.NoteData snapshotLocked() {
        NoteStore.NoteData d = new NoteStore.NoteData();
        d.id = noteId;
        d.title = noteTitle;
        d.folder = noteFolder == null ? "" : noteFolder;
        d.updatedAt = updatedAt;
        d.strokes = new ArrayList<>(strokes.size());
        for (Ink.Stroke s : strokes) d.strokes.add(s.copy());
        d.tool = toolName(tool);
        d.penColor = penColor;
        d.penCustom = penCustom;
        d.penSize = penSize;
        d.penTaper = penTaper;
        d.penWidth = penW;
        d.penPencil = penPencil;
        d.hlColor = hlColor;
        d.hlCustom = hlCustom;
        d.hlSize = hlSize;
        d.hlWidth = hlW;
        d.eraserWhole = eraserWhole;
        d.eraserSize = eraserSize;
        d.powerSave = powerSave;
        d.hudVisible = hudVisible;
        d.shapeSnap = shapeSnap;
        d.btnOcr = btnOcr;
        d.cursiveOcr = cursiveOcr;
        d.ocrKeepInk = ocrKeepInk;
        d.autoConfThreshold = autoConfThreshold;
        d.paperStyle = paperStyle;
        d.paperColor = paperColor;
        d.vs = vs;
        d.vtx = vtx;
        d.vty = vty;
        d.fitted = fitted;
        return d;
    }

    /** 立即把未保存改动落盘（切列表 / 切手稿 / onPause / onDestroy）。 */
    public void flushSave() {
        NoteStore.NoteData d = null;
        synchronized (lock) {
            if (unsaved) {
                unsaved = false;
                d = snapshotLocked();
            }
        }
        mainH.removeCallbacks(saveRunnable);
        if (d != null) {
            final NoteStore.NoteData dd = d;
            try {
                Future<?> f = saveExec.submit(() -> store.write(dd));
                f.get(3000, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
            }
        }
    }

    public void shutdown() {
        flushSave();
        mainH.removeCallbacks(autoBeautifyRunnable);
        synchronized (lock) {
            autoSeq++;
            if (autoOcrExec != null) {
                try {
                    autoOcrExec.shutdownNow();
                } catch (Exception ignored) {
                }
            }
        }
        try {
            saveExec.shutdownNow();
        } catch (Exception ignored) {
        }
    }

    // =====================================================================
    //  回调派发（总是 post 到主线程）
    // =====================================================================
    private void notifyContentLocked() {
        mainH.post(() -> {
            if (listener != null) listener.onContentChanged();
        });
    }

    private void fireView() {
        mainH.post(() -> {
            if (listener != null) listener.onViewChanged();
        });
    }

    private void fireTool() {
        mainH.post(() -> {
            if (listener != null) listener.onToolChanged();
        });
    }

    private void toastLocked(final String msg) {
        mainH.post(() -> {
            if (listener != null) listener.onToast(msg);
        });
    }

    private void hapticLocked(int ms) {
        try {
            if (vib == null) vib = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createOneShot(Math.max(1, ms), 90));
            }
        } catch (Throwable ignored) {
        }
    }

    // =====================================================================
    //  对外 API
    // =====================================================================
    public static String toolName(int t) {
        switch (t) {
            case TOOL_HL:
                return "highlighter";
            case TOOL_ERASER:
                return "eraser";
            case TOOL_SELECT:
                return "select";
            default:
                return "pen";
        }
    }

    public static int toolFromName(String name) {
        if (name == null) return TOOL_PEN;
        if ("highlighter".equals(name)) return TOOL_HL;
        if ("eraser".equals(name)) return TOOL_ERASER;
        if ("select".equals(name)) return TOOL_SELECT;
        return TOOL_PEN;
    }

    private static boolean inPalette(String[] palette, String hex) {
        if (hex == null) return false;
        for (String p : palette) {
            if (p.equalsIgnoreCase(hex)) return true;
        }
        return false;
    }

    /** 载入手稿全部状态。 */
    public void loadNote(NoteStore.NoteData n) {
        synchronized (lock) {
            noteId = n.id == null ? "" : n.id;
            noteTitle = n.title == null ? "" : n.title;
            noteFolder = n.folder == null ? "" : n.folder;
            updatedAt = n.updatedAt > 0 ? n.updatedAt : System.currentTimeMillis();
            strokes = new ArrayList<>(n.strokes == null ? new ArrayList<Ink.Stroke>() : n.strokes);
            tool = toolFromName(n.tool);
            penColor = n.penColor != null ? n.penColor : Ink.PEN_COLORS[0];
            penCustom = n.penCustom;
            // 旧版多色板里保存的非 5 色预设色，迁移为自定义色，色板里仍可点选
            if (penCustom == null && !inPalette(Ink.PEN_COLORS, penColor)) penCustom = penColor;
            penSize = Ink.clampSize(n.penSize);
            penW = NoteStore.clampWidth(n.penWidth, 1f, 24f);
            penPencil = n.penPencil;
            penTaper = n.penTaper;
            hlColor = n.hlColor != null ? n.hlColor : Ink.HL_COLORS[0];
            hlCustom = n.hlCustom;
            if (hlCustom == null && !inPalette(Ink.HL_COLORS, hlColor)) hlCustom = hlColor;
            hlSize = Ink.clampSize(n.hlSize);
            hlW = NoteStore.clampWidth(n.hlWidth, 4f, 64f);
            eraserWhole = n.eraserWhole;
            eraserSize = Ink.clampSize(n.eraserSize);
            powerSave = n.powerSave;
            hudVisible = n.hudVisible;
            shapeSnap = n.shapeSnap;
            btnOcr = n.btnOcr;
            cursiveOcr = n.cursiveOcr;
            ocrKeepInk = n.ocrKeepInk;
            autoConfThreshold = NoteStore.clampAutoConf(n.autoConfThreshold);
            lastInkStrokeId = -1;
            ocrWatermark = Ink.newId();  // 载入手稿时已有笔迹全部算「旧内容」，只识别之后新写的
            ocrPrevWatermark = 0;
            cancelAutoBeautifyLocked();
            hudOcrCount = 0;
            hudOcrIdleLocked();
            paperStyle = Ink.clampPaperStyle(n.paperStyle);
            paperColor = Ink.normPaperColor(n.paperColor);
            if (n.vs > 0f && n.vs >= vsMin && n.vs <= vsMax) {
                vs = n.vs;
                vtx = n.vtx;
                vty = n.vty;
            } else {
                vs = density;
                vtx = 120f * density;
                vty = 96f * density;
            }
            fitted = n.fitted;
            undoStack.clear();
            redoStack.clear();
            selIds.clear();
            selOrig.clear();
            live = null;
            penDown = false;
            penPointerId = -1;
            penEraseMode = false;
            btnTempErase = false;
            btnConsumed = false;
            btnKeyDown = false;
            btnLastRawTime = 0;
            hoverBtnState = false;
            hoverActive = false;
            lastTouchBtnState = 0;
            hudKeySig = "—";
            hudKeyCount = 0;
            hudBtnSig = "—";
            hudBtnCount = 0;
            hudSigSeq++;
            lastInkTool = (tool == TOOL_HL) ? TOOL_HL : TOOL_PEN;
            erasing = false;
            closureCand = false;
            cooldownUntil = 0;
            pendingSnap = null;
            cancelSelInteractionLocked();
            resetFingersLocked();
            layersDirty = true;
            dotsValid = false;
            paperValid = false;
            unsaved = false;
            lastSelDownTime = 0;
            lastEraseDownTime = 0;
            lastZoomPct = -1;
            lastFitted = !fitted;
            mainH.removeCallbacks(saveRunnable);
            dirty = true;
            lock.notifyAll();
        }
        fireTool();
        fireView();
        notifyContentLocked();
    }

    private void setToolLocked(int t) {
        if (tool == t) return;
        if (tool == TOOL_SELECT && t != TOOL_SELECT) {
            selIds.clear();
            cancelSelInteractionLocked();
        }
        tool = t;
        if (t != TOOL_SELECT) lastSelDownTime = 0;
        if (t != TOOL_ERASER) lastEraseDownTime = 0;
        if (t == TOOL_PEN || t == TOOL_HL) lastInkTool = t;
        fireTool();
    }

    public void setTool(int t) {
        synchronized (lock) {
            setToolLocked(t);
            markUnsavedLocked();
            scheduleSaveLocked();
            dirty = true;
            lock.notifyAll();
        }
    }

    public int getTool() {
        return tool;
    }

    /** 工具坞高亮用：临时橡皮（按住侧键 / 笔尾橡皮）擦除期间显示橡皮，松手恢复画笔。 */
    public int getDockTool() {
        if (tool != TOOL_ERASER && (btnTempErase || penEraseMode)) return TOOL_ERASER;
        return tool;
    }

    public String getToolName() {
        return toolName(tool);
    }

    public void setPenColor(String hex, boolean custom) {
        synchronized (lock) {
            penColor = hex;
            if (custom) penCustom = hex;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
        Recents.add(ctx, hex);
    }

    public void setHlColor(String hex, boolean custom) {
        synchronized (lock) {
            hlColor = hex;
            if (custom) hlCustom = hex;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
        Recents.add(ctx, hex);
    }

    public void setPenSize(int i) {
        synchronized (lock) {
            penSize = Ink.clampSize(i);
            penW = 0f; // 回到档位预设
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    /** 画笔无级粗细（基准整宽，世界单位，1.0–24.0）。 */
    public void setPenWidth(float w) {
        synchronized (lock) {
            penW = NoteStore.clampWidth(w, 1f, 24f);
            if (penW > 0f) {
                // 档位指示跟随最近预设，便于界面显示
                int best = 0;
                float bd = Math.abs(Ink.PEN_W[0] - penW);
                for (int i = 1; i < Ink.PEN_W.length; i++) {
                    float dd = Math.abs(Ink.PEN_W[i] - penW);
                    if (dd < bd) { bd = dd; best = i; }
                }
                penSize = best;
            }
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    /** 当前生效的画笔基准宽（无级覆盖优先，否则档位预设）。 */
    public float getPenWidth() {
        synchronized (lock) {
            return penW > 0.05f ? penW : Ink.PEN_W[Ink.clampSize(penSize)];
        }
    }

    public boolean isPenWidthCustom() {
        synchronized (lock) {
            return penW > 0.05f;
        }
    }

    public void setPenPencil(boolean on) {
        synchronized (lock) {
            penPencil = on;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public boolean isPenPencil() {
        synchronized (lock) {
            return penPencil;
        }
    }

    public void setPenTaper(boolean on) {
        synchronized (lock) {
            penTaper = on;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public void setHlSize(int i) {
        synchronized (lock) {
            hlSize = Ink.clampSize(i);
            hlW = 0f;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    /** 荧光笔无级粗细（整宽，世界单位，4.0–64.0）。 */
    public void setHlWidth(float w) {
        synchronized (lock) {
            hlW = NoteStore.clampWidth(w, 4f, 64f);
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public float getHlWidth() {
        synchronized (lock) {
            return hlW > 0.05f ? hlW : Ink.HL_W[Ink.clampSize(hlSize)];
        }
    }

    public boolean isHlWidthCustom() {
        synchronized (lock) {
            return hlW > 0.05f;
        }
    }

    public void setEraserSize(int i) {
        synchronized (lock) {
            eraserSize = Ink.clampSize(i);
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public void setEraserWhole(boolean whole) {
        synchronized (lock) {
            eraserWhole = whole;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public void setPowerSave(boolean on) {
        synchronized (lock) {
            powerSave = on;
            markUnsavedLocked();
            scheduleSaveLocked();
            dotsValid = false;
            dirty = true;
            lock.notifyAll();
        }
    }

    public void setHudVisible(boolean on) {
        synchronized (lock) {
            hudVisible = on;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    /** 背景样式：0 点阵纸 / 1 横格线 / 2 空白。 */
    public void setPaperStyle(int style) {
        int s = Ink.clampPaperStyle(style);
        synchronized (lock) {
            if (paperStyle == s) return;
            paperStyle = s;
            paperValid = false;
            dotsValid = false;
            markUnsavedLocked();
            scheduleSaveLocked();
            dirty = true;
            lock.notifyAll();
        }
    }

    public int getPaperStyle() {
        synchronized (lock) {
            return paperStyle;
        }
    }

    /** 背景色（HEX）。 */
    public void setPaperColor(String hex) {
        String c = Ink.normPaperColor(hex);
        synchronized (lock) {
            if (c.equalsIgnoreCase(paperColor)) return;
            paperColor = c;
            paperValid = false;
            dotsValid = false;
            markUnsavedLocked();
            scheduleSaveLocked();
            dirty = true;
            lock.notifyAll();
        }
    }

    public String getPaperColor() {
        synchronized (lock) {
            return paperColor;
        }
    }

    public void setTitle(String t) {
        synchronized (lock) {
            noteTitle = t;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public String getTitle() {
        return noteTitle;
    }

    public String getPenColor() {
        return penColor;
    }

    public String getPenCustom() {
        return penCustom;
    }

    public int getPenSize() {
        return penSize;
    }

    public boolean isPenTaper() {
        return penTaper;
    }

    public String getHlColor() {
        return hlColor;
    }

    public String getHlCustom() {
        return hlCustom;
    }

    public int getHlSize() {
        return hlSize;
    }

    public boolean isEraserWhole() {
        return eraserWhole;
    }

    public int getEraserSize() {
        return eraserSize;
    }

    public boolean isPowerSave() {
        return powerSave;
    }

    public boolean isHudVisible() {
        return hudVisible;
    }

    public int strokeCount() {
        synchronized (lock) {
            return strokes.size();
        }
    }

    public boolean canUndo() {
        synchronized (lock) {
            return !undoStack.isEmpty();
        }
    }

    public boolean canRedo() {
        synchronized (lock) {
            return !redoStack.isEmpty();
        }
    }

    public void undo() {
        synchronized (lock) {
            undoLocked();
            dirty = true;
            lock.notifyAll();
        }
    }

    public void redo() {
        synchronized (lock) {
            redoLocked();
            dirty = true;
            lock.notifyAll();
        }
    }

    public void zoomIn() {
        synchronized (lock) {
            zoomByLocked(1.25f);
            dirty = true;
            lock.notifyAll();
        }
    }

    public void zoomOut() {
        synchronized (lock) {
            zoomByLocked(0.8f);
            dirty = true;
            lock.notifyAll();
        }
    }

    public void zoomReset() {
        synchronized (lock) {
            zoomResetLocked();
            dirty = true;
            lock.notifyAll();
        }
    }

    public void zoomFit() {
        synchronized (lock) {
            zoomFitLocked();
            dirty = true;
            lock.notifyAll();
        }
    }

    public float zoomPercent() {
        synchronized (lock) {
            return vs / density * 100f;
        }
    }

    public boolean isFitted() {
        synchronized (lock) {
            return fitted;
        }
    }

    public void clearCanvas() {
        synchronized (lock) {
            if (strokes.isEmpty() && live == null) {
                toastLocked("画布已是空的");
                return;
            }
            cancelAutoBeautifyLocked();
            pushHistoryLocked();
            strokes.clear();
            ocrWatermark = Ink.newId();  // 清空后旧笔迹不再存在，重新开始一轮「刚写的字」
            ocrPrevWatermark = 0;
            lastInkStrokeId = -1;
            selIds.clear();
            live = null;
            closureCand = false;
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
        }
        hapticLocked(8);
    }

    // ---------- 选区操作 ----------
    public int selectedCount() {
        synchronized (lock) {
            return selIds.size();
        }
    }

    public boolean selectionHasPen() {
        synchronized (lock) {
            for (Ink.Stroke s : strokes) {
                if (selIds.contains(s.id) && (s.type == Ink.TYPE_PEN || s.type == Ink.TYPE_TEXT)) return true;
            }
            return false;
        }
    }

    public boolean selectionHasHl() {
        synchronized (lock) {
            for (Ink.Stroke s : strokes) {
                if (selIds.contains(s.id) && s.type == Ink.TYPE_HL) return true;
            }
            return false;
        }
    }

    /** 选区包围盒在当前视图里的屏幕坐标 [l, t, r, b]（含与绘制一致的 5dp 内边距）；无选区返回 false。 */
    public boolean selScreenRect(float[] out) {
        synchronized (lock) {
            if (selIds.isEmpty()) return false;
            float[] bb = Ink.pointsBBox(strokes, selIds);
            if (bb == null) return false;
            float pad = 5f * density;
            out[0] = bb[0] * vs + vtx - pad;
            out[1] = bb[1] * vs + vty - pad;
            out[2] = bb[2] * vs + vtx + pad;
            out[3] = bb[3] * vs + vty + pad;
            return true;
        }
    }

    public void clearSelection() {
        synchronized (lock) {
            if (selIds.isEmpty()) return;
            selIds.clear();
            cancelSelInteractionLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
        }
    }

    public void deleteSelection() {
        int cnt;
        synchronized (lock) {
            cnt = selIds.size();
            if (cnt == 0) return;
            cancelAutoBeautifyLocked();
            pushHistoryLocked();
            ArrayList<Ink.Stroke> keep = new ArrayList<>(strokes.size());
            for (Ink.Stroke s : strokes) {
                if (!selIds.contains(s.id)) keep.add(s);
            }
            strokes = keep;
            selIds.clear();
            cancelSelInteractionLocked();
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
        }
        hapticLocked(8);
        toastLocked("已删除 " + cnt + " 笔 · 可撤销");
    }

    public void duplicateSelection() {
        int cnt;
        synchronized (lock) {
            cnt = selIds.size();
            if (cnt == 0) return;
            pushHistoryLocked();
            ArrayList<Ink.Stroke> copies = new ArrayList<>();
            for (Ink.Stroke s : strokes) {
                if (selIds.contains(s.id)) copies.add(Ink.copyStroke(s, Ink.COPY_OFFSET, Ink.COPY_OFFSET));
            }
            strokes.addAll(copies);
            selIds.clear();
            for (Ink.Stroke c : copies) selIds.add(c.id);
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
        }
        hapticLocked(6);
        toastLocked("已复制 " + cnt + " 笔");
    }

    /** 在当前视口中心插入一个键盘输入的文字对象（字号 46 世界单位，颜色随当前画笔），并选中它方便拖动。 */
    public void insertText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        synchronized (lock) {
            Ink.initTextFont(ctx);
            String txt = text.replace("\r", "").replace("\n", " ");
            float fs = 46f;
            float cwx = toWorldX(sw * 0.5f), cwy = toWorldY(sh * 0.5f);
            float w = Ink.textAdvance(txt, fs);
            float[] tb = new float[4];
            Ink.Stroke probe = Ink.makeTextStrokeAligned(txt, 0f, 0f, fs, Ink.parseColor(penColor));
            Ink.textBox(probe, tb);
            float inkH = Math.max(1f, tb[3] - tb[1]);
            float left = cwx - w * 0.5f;
            float baseY = cwy - inkH * 0.5f - tb[1];
            pushHistoryLocked();
            Ink.Stroke t = Ink.makeTextStrokeAligned(txt, left, baseY, fs, Ink.parseColor(penColor));
            strokes.add(t);
            selIds.clear();
            selIds.add(t.id);
            cancelSelInteractionLocked();
            tool = TOOL_SELECT;
            live = null;
            closureCand = false;
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            fireTool();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
        }
        hapticLocked(6);
        toastLocked("已插入文字 · 可拖动 / 缩放手柄 / 顶部手柄旋转 · 双击改字");
    }

    /** 在当前视口中心插入一张图片对象（name 指向 filesDir/media 里的文件），并选中它。 */
    public void insertImage(String name) {
        if (name == null || name.isEmpty()) return;
        float w = 320f, h;
        Bitmap b = Ink.mediaBitmap(name);
        if (b != null && b.getWidth() > 0) {
            h = w * b.getHeight() / b.getWidth();
            if (h > 420f) {
                float k = 420f / h;
                w *= k;
                h = 420f;
            }
        } else {
            h = w * 0.75f;
        }
        synchronized (lock) {
            float cwx = toWorldX(sw * 0.5f), cwy = toWorldY(sh * 0.5f);
            Ink.Stroke s = new Ink.Stroke();
            s.id = Ink.newId();
            s.type = Ink.TYPE_IMAGE;
            s.color = 0xFF1F1E1B;
            s.text = name;
            s.n = 1;
            s.pts = new float[]{cwx, cwy, w};
            pushHistoryLocked();
            strokes.add(s);
            selIds.clear();
            selIds.add(s.id);
            cancelSelInteractionLocked();
            tool = TOOL_SELECT;
            live = null;
            closureCand = false;
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            fireTool();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
        }
        hapticLocked(6);
        toastLocked("已插入图片 · 拖动 / 缩放手柄 / 顶部手柄旋转 · 橡皮擦除");
    }

    /**
     * 框选识别：只把选区范围内的普通手写笔迹渲染成墨迹位图做本地识别，
     * 识别出的行原位替换成楷体（开启「识别后保留手写」时只加隐形文字层）。一步撤销。
     */
    public void ocrSelection() {
        final OcrFrame frame;
        final ArrayList<Ink.Stroke> cand = new ArrayList<>();
        final boolean cursive;
        synchronized (lock) {
            if (selIds.isEmpty()) {
                toastLocked("先用套索圈选要识别的手写");
                return;
            }
            float[] bb = Ink.pointsBBox(strokes, selIds);
            if (bb == null) {
                toastLocked("选区为空");
                return;
            }
            float pad = 16f;
            float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
            float[] sb = new float[4];
            float ex0 = bb[0] - 8f, ey0 = bb[1] - 8f, ex1 = bb[2] + 8f, ey1 = bb[3] + 8f;
            for (Ink.Stroke st : strokes) {
                if (st == null || st.hidden || st.type != Ink.TYPE_PEN || st.n <= 0) continue;
                Ink.pointBBox(st, sb);
                float cx = (sb[0] + sb[2]) * 0.5f, cy = (sb[1] + sb[3]) * 0.5f;
                if (cx < ex0 || cx > ex1 || cy < ey0 || cy > ey1) continue;
                cand.add(st);
                if (sb[0] < x0) x0 = sb[0];
                if (sb[1] < y0) y0 = sb[1];
                if (sb[2] > x1) x1 = sb[2];
                if (sb[3] > y1) y1 = sb[3];
            }
            if (cand.isEmpty()) {
                toastLocked("选区内没有可识别的手写笔迹");
                return;
            }
            frame = renderOcrInkForLocked(cand, x0 - pad, y0 - pad, x1 + pad, y1 + pad);
            if (frame == null) {
                toastLocked("渲染墨迹位图失败");
                return;
            }
            cursive = cursiveOcr;
            autoSeq++;
            toastLocked("框选识别 · 识别中…");
        }
        try {
            ensureAutoOcrExec().submit(new Runnable() {
                @Override
                public void run() {
                    final HandwritingOcr.Result r = HandwritingOcr.recognize(ctx, frame.bmp, cursive, cand, frame.x0, frame.y0, frame.scale);
                    try {
                        frame.bmp.recycle();
                    } catch (Throwable ignored) {
                    }
                    mainH.post(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (lock) {
                                if (!r.ok) {
                                    toastLocked("框选识别失败：" + r.error);
                                    return;
                                }
                                if (r.lines <= 0) {
                                    toastLocked("框选识别 · 没有认出文字（保留手写）");
                                    return;
                                }
                                ArrayList<HandwritingOcr.Line> pass = new ArrayList<>();
                                for (HandwritingOcr.Line ln : r.lineList) {
                                    if (ln != null && ln.text != null && !ln.text.trim().isEmpty() && ln.conf >= 0.60f) pass.add(ln);
                                }
                                if (pass.isEmpty()) {
                                    toastLocked("框选识别 · 置信不足，保留手写");
                                    return;
                                }
                                int n = applyOcrList(frame, pass, 0L);
                                toastLocked(n > 0 ? ("框选识别 · " + n + " 行 → 楷体 · 可撤销") : "框选识别 · 未能替换");
                            }
                        }
                    });
                }
            });
        } catch (Throwable t) {
            toastLocked("框选识别失败：无法提交任务");
            try {
                frame.bmp.recycle();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 把当前选区复制到剪贴板（矢量 JSON，可跨手稿粘贴）。 */
    public int copySelection() {
        int cnt;
        synchronized (lock) {
            ArrayList<Ink.Stroke> part = new ArrayList<>();
            for (Ink.Stroke s : strokes) {
                if (selIds.contains(s.id) && !s.hidden) part.add(s);
            }
            cnt = part.size();
            if (cnt == 0) return 0;
            clipStrokes = Ink.strokesToJsonString(part);
        }
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("素笺笔迹", CLIP_PREFIX + clipStrokes));
        } catch (Throwable ignored) {
        }
        toastLocked("已复制 " + cnt + " 笔 · 可到其他手稿粘贴");
        return cnt;
    }

    /** 粘贴剪贴板里的笔迹（偏移 +22，选中新笔迹，算一步撤销）。返回粘贴笔数。 */
    public int pasteFromClipboard() {
        String json = clipStrokes;
        if (json == null || json.isEmpty()) {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                        && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(ctx);
                    if (cs != null) {
                        String s = cs.toString();
                        int k = s.indexOf(CLIP_PREFIX);
                        if (k >= 0) json = s.substring(k + CLIP_PREFIX.length());
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (json == null || json.isEmpty()) {
            toastLocked("剪贴板里没有笔迹 · 先选中再复制");
            return 0;
        }
        int cnt;
        synchronized (lock) {
            cancelAutoBeautifyLocked();
            ArrayList<Ink.Stroke> part = Ink.strokesFromJsonString(json);
            if (part.isEmpty()) return 0;
            pushHistoryLocked();
            ArrayList<Ink.Stroke> added = new ArrayList<>();
            for (Ink.Stroke o : part) {
                Ink.Stroke c = o.copy();
                c.id = Ink.newId();
                for (int i = 0; i < c.n; i++) {
                    c.pts[i * 3] += Ink.COPY_OFFSET;
                    c.pts[i * 3 + 1] += Ink.COPY_OFFSET;
                }
                c.path = null;
                c.pathValid = false;
                strokes.add(c);
                added.add(c);
            }
            cnt = added.size();
            selIds.clear();
            for (Ink.Stroke c : added) selIds.add(c.id);
            cancelSelInteractionLocked();
            tool = TOOL_SELECT;
            live = null;
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            fireTool();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
        }
        hapticLocked(6);
        toastLocked("已粘贴 " + cnt + " 笔");
        return cnt;
    }

    /** 给选区内指定类型笔迹改色（可撤销）。 */
    public void recolorSelection(String hex, boolean penToo, boolean hlToo) {
        int color = Ink.parseColor(hex) | 0xFF000000;
        synchronized (lock) {
            boolean any = false;
            for (Ink.Stroke s : strokes) {
                if (!selIds.contains(s.id)) continue;
                if (((s.type == Ink.TYPE_PEN || s.type == Ink.TYPE_TEXT) && penToo) || (s.type == Ink.TYPE_HL && hlToo)) {
                    if ((s.color | 0xFF000000) != color) {
                        any = true;
                        break;
                    }
                }
            }
            if (!any) return;
            pushHistoryLocked();
            int cnt = 0;
            for (Ink.Stroke s : strokes) {
                if (!selIds.contains(s.id)) continue;
                if (((s.type == Ink.TYPE_PEN || s.type == Ink.TYPE_TEXT) && penToo) || (s.type == Ink.TYPE_HL && hlToo)) {
                    s.color = color;
                    Ink.invalidate(s);
                    cnt++;
                }
            }
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
            if (cnt > 0) toastLocked("已为 " + cnt + " 笔改色");
        }
    }

    // ---------- 导出 ----------
    /** 导出当前手稿为 SVG 字符串（矢量轮廓 + 端帽 + 纸色/点阵）；无笔迹返回 null。 */
    /** 当前画布整页的世界矩形：可见画布视口 ∪ 全部笔迹包围盒（+留白）；都为空返回 null。 */
    private float[] canvasExportFrameLocked() {
        float x0 = Float.NaN, y0 = 0f, x1 = 0f, y1 = 0f;
        if (sw > 0 && sh > 0 && vs > 0f) {
            x0 = -vtx / vs;
            y0 = -vty / vs;
            x1 = (sw - vtx) / vs;
            y1 = (sh - vty) / vs;
        }
        float[] bb = Ink.contentBBox(strokes);
        if (bb != null) {
            float bx0 = bb[0] - Ink.EXPORT_PAD;
            float by0 = bb[1] - Ink.EXPORT_PAD;
            float bx1 = bb[2] + Ink.EXPORT_PAD;
            float by1 = bb[3] + Ink.EXPORT_PAD;
            if (Float.isNaN(x0)) {
                x0 = bx0;
                y0 = by0;
                x1 = bx1;
                y1 = by1;
            } else {
                x0 = Math.min(x0, bx0);
                y0 = Math.min(y0, by0);
                x1 = Math.max(x1, bx1);
                y1 = Math.max(y1, by1);
            }
        }
        if (Float.isNaN(x0)) return null;
        return new float[]{x0, y0, x1, y1};
    }

    /** 整页画布 SVG：可见画布整页 ∪ 全部笔迹（不再只导出紧贴笔迹的裁剪框）。 */
    public String renderSvg(String title) {
        synchronized (lock) {
            if (strokes.isEmpty()) return null;
            float[] fr = canvasExportFrameLocked();
            if (fr == null) return null;
            return Ink.buildSvgFrame(strokes, title, paperStyle, paperColor, fr[0], fr[1], fr[2], fr[3]);
        }
    }

    /** 整页画布 PNG：可见画布整页 ∪ 全部笔迹，2× 密度渲染，长边 ≤ 3600px。返回 null 表示无笔迹。 */
    public Bitmap renderExport() {
        synchronized (lock) {
            if (strokes.isEmpty()) return null;
            float[] fr = canvasExportFrameLocked();
            if (fr == null) return null;
            return Ink.renderExportFrame(strokes, paperStyle, paperColor, density, powerSave,
                    fr[0], fr[1], fr[2], fr[3]);
        }
    }

    /** OCR 墨迹位图 + 位图坐标与世界的换算：px = (world - x0) * scale。 */
    public static final class OcrFrame {
        public Bitmap bmp;
        public float x0, y0, scale;
    }

    /**
     * 识别完成后直接替代：删掉每行识别区域里的手写笔迹，原位换成手写楷体文本对象（TYPE_TEXT）。
     * 整次替换算一步撤销（撤销即恢复手写）；返回替换的行数。
     */
    public int applyOcrText(OcrFrame frame, HandwritingOcr.Result res) {
        if (res == null || !res.ok) return 0;
        return applyOcrList(frame, res.lineList, 0L);
    }

    /** 只替换给定的这几行识别结果；minStrokeId > 0 时只删 id 更大的「新写」笔迹，旧笔迹一律不动。 */
    private int applyOcrList(OcrFrame frame, List<HandwritingOcr.Line> lineList, long minStrokeId) {
        if (frame == null || lineList == null || lineList.isEmpty()) return 0;
        int placed;
        synchronized (lock) {
            if (strokes.isEmpty() || frame.scale <= 0f) return 0;
            Ink.initTextFont(ctx);
            if (ocrKeepInk) return applyOcrHiddenLocked(frame, lineList, minStrokeId);
            final int n = lineList.size();
            float[] lx0 = new float[n], ly0 = new float[n], lx1 = new float[n], ly1 = new float[n];
            String[] ltext = new String[n];
            int valid = 0;
            for (int i = 0; i < n; i++) {
                HandwritingOcr.Line ln = lineList.get(i);
                if (ln == null || ln.text == null) continue;
                String txt = ln.text.trim();
                if (txt.isEmpty()) continue;
                lx0[valid] = frame.x0 + ln.x0 / frame.scale;
                ly0[valid] = frame.y0 + ln.y0 / frame.scale;
                lx1[valid] = frame.x0 + (ln.x1 + 1) / frame.scale;
                ly1[valid] = frame.y0 + (ln.y1 + 1) / frame.scale;
                ltext[valid] = txt;
                valid++;
            }
            if (valid == 0) return 0;

            // 1) 找出被识别区域覆盖的普通笔迹：笔画包围盒中心落在某行的墨迹框里（上下外扩 18% 行高）
            boolean[] kill = new boolean[strokes.size()];
            int[] lineColors = new int[valid];
            int[] lineVotes = new int[valid];
            // 每行被替换笔迹的「实际笔画粗细」累计（世界单位）：用来决定识别出来的文字字号
            float[] lineWSum = new float[valid];
            int[] lineWCnt = new int[valid];
            for (int k = 0; k < valid; k++) lineColors[k] = -1;
            int removed = 0;
            float[] sb = new float[4];
            for (int i = 0; i < strokes.size(); i++) {
                Ink.Stroke st = strokes.get(i);
                if (st == null || st.type != Ink.TYPE_PEN || st.n <= 0) continue;
                if (minStrokeId > 0 && st.id <= minStrokeId) continue; // 前面的内容绝不删
                Ink.pointBBox(st, sb);
                float cx = (sb[0] + sb[2]) * 0.5f;
                float cy = (sb[1] + sb[3]) * 0.5f;
                int hit = -1;
                for (int k = 0; k < valid; k++) {
                    float h = Math.max(1f, ly1[k] - ly0[k]);
                    float m = h * 0.18f;
                    if (cx >= lx0[k] - m && cx <= lx1[k] + m && cy >= ly0[k] - m && cy <= ly1[k] + m) {
                        hit = k;
                        break;
                    }
                }
                if (hit < 0) continue;
                kill[i] = true;
                removed++;
                // 累计实际笔画宽度（笔宽档位 × 压感增益，按采样点求平均）
                if (st.pts != null && st.n > 0) {
                    int pn = Math.min(st.n, st.pts.length / 3);
                    for (int q = 0; q < pn; q++) {
                        lineWSum[hit] += Ink.widthAt(Ink.TYPE_PEN, st.size, st.w, st.pts[q * 3 + 2]);
                        lineWCnt[hit]++;
                    }
                }
                // Boyer–Moore 投票取该行的主色（通常是黑色）
                int col = st.color & 0xFFFFFF;
                if (lineColors[hit] == -1) {
                    lineColors[hit] = col;
                    lineVotes[hit] = 1;
                } else if (lineColors[hit] == col) {
                    lineVotes[hit]++;
                } else if (--lineVotes[hit] == 0) {
                    lineColors[hit] = col;
                    lineVotes[hit] = 1;
                }
            }
            if (removed == 0) return 0;

            cancelAutoBeautifyLocked();
            pushHistoryLocked();
            // 2) 删掉旧的手写笔迹
            ArrayList<Ink.Stroke> kept = new ArrayList<>(strokes.size() + valid);
            for (int i = 0; i < strokes.size(); i++) {
                if (!kill[i]) kept.add(strokes.get(i));
            }
            strokes = kept;
            // 3) 原位放入手写楷体文本（每个识别行一个文本对象）；
            //    若这行紧挨着页面上已有的楷体文本（同一行、左右相邻），就并入已有对象：
            //    沿用它的字号和基线，文字接在末尾 / 开头，后面接着写时字号一致、不会上下浮动。
            for (int k = 0; k < valid; k++) {
                if (mergeIntoTextLocked(lx0[k], ly0[k], lx1[k], ly1[k], ltext[k])) continue;
                int color = lineColors[k] >= 0 ? (0xFF000000 | lineColors[k]) : Ink.parseColor(Ink.PEN_COLORS[0]);
                Ink.Stroke rowRef = sameRowTextLocked(lx0[k], ly0[k], lx1[k], ly1[k]);
                Ink.Stroke t;
                if (rowRef != null) {
                    // 同一行已有楷体文字（只是隔得远一些没并入）：沿用它的字号和基线，写多少段都一样大、在同一行
                    t = Ink.makeTextStrokeAligned(ltext[k], lx0[k], rowRef.pts[1], Ink.textSizeOf(rowRef), color);
                } else {
                    // 字号跟着手写笔的粗细走：粗笔 → 大一点的字，细笔 → 小一点的字
                    float avgW = lineWCnt[k] > 0
                            ? lineWSum[k] / lineWCnt[k]
                            : Ink.widthAt(Ink.TYPE_PEN, 1, 0.6f);
                    float fs = avgW * FS_PER_STROKE_W;
                    if (fs < 14f) fs = 14f;
                    if (fs > 220f) fs = 220f;
                    t = Ink.makeTextStrokeSized(ltext[k], lx0[k], ly0[k],
                            lx1[k] - lx0[k], ly1[k] - ly0[k], fs, color);
                }
                strokes.add(t);
            }
            placed = valid;
            selIds.clear();
            selOrig.clear();
            live = null;
            closureCand = false;
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
        }
        hapticLocked(8);
        return placed;
    }

    /**
     * 保留手写模式（ocrKeepInk）：不删任何手写笔迹，只为识别出的每一行加一个隐形文字层
     * （TYPE_TEXT + hidden）：看不见、不选中、不影响导出图，但能全文搜索和导出纯文字稿 TXT。
     * 返回新增的文字层行数。
     */
    private int applyOcrHiddenLocked(NoteView.OcrFrame frame, List<HandwritingOcr.Line> lineList, long minStrokeId) {
        final int n = lineList.size();
        float[][] box = new float[n][4];
        String[] txt = new String[n];
        int valid = 0;
        for (int i = 0; i < n; i++) {
            HandwritingOcr.Line ln = lineList.get(i);
            if (ln == null || ln.text == null) continue;
            String t = ln.text.trim();
            if (t.isEmpty()) continue;
            box[valid][0] = frame.x0 + ln.x0 / frame.scale;
            box[valid][1] = frame.y0 + ln.y0 / frame.scale;
            box[valid][2] = frame.x0 + (ln.x1 + 1) / frame.scale;
            box[valid][3] = frame.y0 + (ln.y1 + 1) / frame.scale;
            txt[valid] = t;
            valid++;
        }
        if (valid == 0) return 0;
        int[] lineColors = new int[valid];
        float[] lineWSum = new float[valid];
        int[] lineWCnt = new int[valid];
        for (int k = 0; k < valid; k++) lineColors[k] = -1;
        float[] sb = new float[4];
        for (int i = 0; i < strokes.size(); i++) {
            Ink.Stroke st = strokes.get(i);
            if (st == null || st.hidden || st.type != Ink.TYPE_PEN || st.n <= 0) continue;
            if (minStrokeId > 0 && st.id <= minStrokeId) continue;
            Ink.pointBBox(st, sb);
            float cx = (sb[0] + sb[2]) * 0.5f, cy = (sb[1] + sb[3]) * 0.5f;
            int hit = -1;
            for (int k = 0; k < valid; k++) {
                float h = Math.max(1f, box[k][3] - box[k][1]);
                float m = h * 0.18f;
                if (cx >= box[k][0] - m && cx <= box[k][2] + m && cy >= box[k][1] - m && cy <= box[k][3] + m) {
                    hit = k;
                    break;
                }
            }
            if (hit < 0) continue;
            if (st.pts != null && st.n > 0) {
                int pn = Math.min(st.n, st.pts.length / 3);
                for (int q = 0; q < pn; q++) {
                    lineWSum[hit] += Ink.widthAt(Ink.TYPE_PEN, st.size, st.w, st.pts[q * 3 + 2]);
                    lineWCnt[hit]++;
                }
            }
            int col = st.color & 0xFFFFFF;
            if (lineColors[hit] == -1) lineColors[hit] = col;
            else if (lineColors[hit] != col) lineColors[hit] = col;
        }
        cancelAutoBeautifyLocked();
        pushHistoryLocked();
        for (int k = 0; k < valid; k++) {
            int color = lineColors[k] >= 0 ? (0xFF000000 | lineColors[k]) : Ink.parseColor(Ink.PEN_COLORS[0]);
            float avgW = lineWCnt[k] > 0 ? lineWSum[k] / lineWCnt[k] : Ink.widthAt(Ink.TYPE_PEN, 1, 0.6f);
            float fs = avgW * FS_PER_STROKE_W;
            if (fs < 14f) fs = 14f;
            if (fs > 220f) fs = 220f;
            Ink.Stroke t = Ink.makeTextStrokeSized(txt[k], box[k][0], box[k][1],
                    box[k][2] - box[k][0], box[k][3] - box[k][1], fs, color);
            t.hidden = true;
            strokes.add(t);
        }
        layersDirty = true;
        markUnsavedLocked();
        scheduleSaveLocked();
        notifyContentLocked();
        dirty = true;
        lock.notifyAll();
        hapticLocked(8);
        return valid;
    }

    /** 两个框的纵向中心差是否算「同一行」：按较高的一方算容差，避免把上下相邻行错当成同一行。 */
    private static boolean sameRowY(float tcy, float th, float ncy, float nh) {
        float ref = Math.max(th, nh);
        return Math.abs(tcy - ncy) <= ref * 0.65f;
    }

    /**
     * 找出「同一行」里离新文字最近的已有楷体文本对象；没有返回 null。需持有 lock。
     * 只用于沿用字号与基线（不并入），所以水平方向不限距离。
     */
    private Ink.Stroke sameRowTextLocked(float nx0, float ny0, float nx1, float ny1) {
        float ncy = (ny0 + ny1) * 0.5f;
        float nh = Math.max(1f, ny1 - ny0);
        Ink.Stroke best = null;
        float bestDy = Float.MAX_VALUE;
        float bestGap = Float.MAX_VALUE;
        float[] tb = new float[4];
        for (int i = 0; i < strokes.size(); i++) {
            Ink.Stroke te = strokes.get(i);
            if (te == null || te.type != Ink.TYPE_TEXT || te.text == null || te.text.trim().isEmpty()) continue;
            if (te.pts == null || te.n < 1 || te.pts.length < 3) continue;
            Ink.textBox(te, tb);
            float th = tb[3] - tb[1];
            if (!(th > 2f) || !(tb[2] > tb[0])) continue;
            float tcy = (tb[1] + tb[3]) * 0.5f;
            if (!sameRowY(tcy, th, ncy, nh)) continue;
            float gap;
            if (nx0 >= tb[2]) gap = nx0 - tb[2];
            else if (tb[0] >= nx1) gap = tb[0] - nx1;
            else gap = 0f;
            float dy = Math.abs(tcy - ncy);
            if (dy < bestDy - 0.01f || (Math.abs(dy - bestDy) <= 0.01f && gap < bestGap)) {
                best = te;
                bestDy = dy;
                bestGap = gap;
            }
        }
        return best;
    }

    /**
     * 把刚识别出的一段文字并入「同一行、左右相邻」的已有楷体文本对象，沿用它的字号与基线。
     * 返回 true 表示已并入（调用方不再新建文本对象）。需持有 lock。
     */
    private boolean mergeIntoTextLocked(float nx0, float ny0, float nx1, float ny1, String txt) {
        if (txt == null || txt.isEmpty()) return false;
        float ncy = (ny0 + ny1) * 0.5f;
        float nh = Math.max(1f, ny1 - ny0);
        Ink.Stroke best = null;
        boolean bestRight = true;
        float bestGap = Float.MAX_VALUE;
        float[] tb = new float[4];
        for (int i = 0; i < strokes.size(); i++) {
            Ink.Stroke te = strokes.get(i);
            if (te == null || te.type != Ink.TYPE_TEXT || te.text == null || te.text.trim().isEmpty()) continue;
            if (te.pts == null || te.n < 1 || te.pts.length < 3) continue;
            Ink.textBox(te, tb);
            float th = tb[3] - tb[1];
            if (!(th > 2f) || !(tb[2] > tb[0])) continue;
            float tcy = (tb[1] + tb[3]) * 0.5f;
            if (!sameRowY(tcy, th, ncy, nh)) continue;
            float ref = Math.max(th, nh);
            float gapR = nx0 - tb[2];                           // 新文字在已有文字右边
            float gapL = tb[0] - nx1;                           // 新文字在左边
            // 接着写时常常会留一点空隙（甚至半个字的空）；上限放宽到约 2.2 倍字高，
            // 超过这个距离就当另起一段（仍需沿用同一行的字号基线，见 sameRowTextLocked）。
            float maxGap = ref * 2.2f;
            float tol = ref * 0.65f;                            // 允许略微压边重叠
            boolean right;
            float gap;
            if (gapR >= -tol && gapR <= maxGap && gapR <= gapL) {
                right = true;
                gap = Math.max(0f, gapR);
            } else if (gapL >= -tol && gapL <= maxGap) {
                right = false;
                gap = Math.max(0f, gapL);
            } else {
                continue;
            }
            if (gap < bestGap) {
                bestGap = gap;
                best = te;
                bestRight = right;
            }
        }
        if (best == null) return false;
        String old = best.text;
        if (bestRight) {
            Ink.setStrokeText(best, Ink.concatText(old, txt));
        } else {
            String nt = Ink.concatText(txt, old);
            float fs = Ink.textSizeOf(best);
            String prefix = nt.substring(0, nt.length() - old.length());
            best.pts[0] -= Ink.textAdvance(prefix, fs);
            Ink.setStrokeText(best, nt);
        }
        return true;
    }

    // ---------- 文本对象编辑 / 图形规整 / 笔侧键识别转换 ----------

    /** 找出世界坐标 (wx, wy) 命中的最上层文本对象（墨迹框外扩 8dp）；没有返回 null。需持有 lock。 */
    private Ink.Stroke textAtLocked(float wx, float wy) {
        float pad = 8f * density / Math.max(0.01f, vs);
        float[] b = new float[4];
        for (int i = strokes.size() - 1; i >= 0; i--) {
            Ink.Stroke st = strokes.get(i);
            if (st == null || st.hidden || st.type != Ink.TYPE_TEXT || st.text == null || st.text.isEmpty()) continue;
            Ink.textBox(st, b);
            if (wx >= b[0] - pad && wx <= b[2] + pad && wy >= b[1] - pad && wy <= b[3] + pad) return st;
        }
        return null;
    }

    /** 选区里有没有文本对象。 */
    public boolean selectionHasText() {
        synchronized (lock) {
            for (Ink.Stroke st : strokes) {
                if (st != null && selIds.contains(st.id) && st.type == Ink.TYPE_TEXT) return true;
            }
            return false;
        }
    }

    /** 把选区里第一个文本对象交给界面弹编辑框（没有就忽略）。 */
    public void emitEditSelectedText() {
        final long id;
        final String text;
        synchronized (lock) {
            Ink.Stroke hit = null;
            for (Ink.Stroke st : strokes) {
                if (st != null && selIds.contains(st.id) && st.type == Ink.TYPE_TEXT && st.text != null) {
                    hit = st;
                    break;
                }
            }
            if (hit == null) return;
            id = hit.id;
            text = hit.text;
        }
        mainH.post(new Runnable() {
            @Override
            public void run() {
                if (listener != null) listener.onEditText(id, text);
            }
        });
    }

    /** 修改指定文本对象的内容（空串 = 删除该对象）。可撤销；成功返回 true。 */
    public boolean updateText(long id, String newText) {
        boolean ok = false;
        boolean removed = false;
        synchronized (lock) {
            int idx = -1;
            for (int i = 0; i < strokes.size(); i++) {
                Ink.Stroke st = strokes.get(i);
                if (st != null && st.id == id && st.type == Ink.TYPE_TEXT) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) return false;
            String t = newText == null ? "" : newText.replace('\n', ' ').replace('\r', ' ').trim();
            Ink.Stroke st = strokes.get(idx);
            String old = st.text == null ? "" : st.text;
            if (t.equals(old)) return true;
            cancelAutoBeautifyLocked();
            pushHistoryLocked();
            if (t.isEmpty()) {
                strokes.remove(idx);
                selIds.remove(id);
                removed = true;
            } else {
                Ink.setStrokeText(st, t);
            }
            layersDirty = true;
            markUnsavedLocked();
            scheduleSaveLocked();
            notifyContentLocked();
            dirty = true;
            lock.notifyAll();
            ok = true;
        }
        if (ok) {
            hapticLocked(6);
            toastLocked(removed ? "已删除文字 · 可撤销" : "已更新文字 · 可撤销");
        }
        return ok;
    }

    /** 纯文字稿：把全部文本对象按行整理成纯文本；没有文字返回空串。 */
    public String exportPlainText() {
        synchronized (lock) {
            return Ink.plainText(strokes);
        }
    }

    /** 识别后保留手写：只生成隐形文字层（供搜索 / TXT 导出），不替换笔迹。 */
    public boolean isOcrKeepInk() {
        synchronized (lock) {
            return ocrKeepInk;
        }
    }

    public void setOcrKeepInk(boolean on) {
        synchronized (lock) {
            ocrKeepInk = on;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public boolean isShapeSnap() {
        synchronized (lock) {
            return shapeSnap;
        }
    }

    public void setShapeSnap(boolean on) {
        synchronized (lock) {
            shapeSnap = on;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public boolean isBtnOcr() {
        synchronized (lock) {
            return btnOcr;
        }
    }

    public void setBtnOcr(boolean on) {
        synchronized (lock) {
            btnOcr = on;
            cancelAutoBeautifyLocked();
            hudOcrIdleLocked();
            markUnsavedLocked();
            scheduleSaveLocked();
        }
        toastLocked(on ? "笔侧键识别转换已开启：单击笔侧键 → 只识别刚写的字并转换为楷体（置信 ≥ "
                + fmtThr(autoConfThreshold) + " 才替换，低置信保留手写）"
                : "笔侧键识别转换已关闭：写完不自动转换，单击侧键也不再识别");
    }

    /** 笔侧键识别转换：低置信不转换的阈值（0.50–0.95，默认 0.75）。 */
    public float getAutoConfThreshold() {
        synchronized (lock) {
            return autoConfThreshold;
        }
    }

    /** 设置低置信阈值（自动吸附到 0.05 步长）；低于它的识别行不转换、保留手写。 */
    public void setAutoConfThreshold(float thr) {
        thr = NoteStore.clampAutoConf(thr);
        synchronized (lock) {
            if (Math.abs(thr - autoConfThreshold) < 0.001f) return;
            autoConfThreshold = thr;
            if (!autoRunning && (hudOcrDueAt == 0)
                    && ("待机".equals(hudOcrStage) || "完成".equals(hudOcrStage) || "低置信".equals(hudOcrStage))) {
                hudOcrInfo = btnOcr
                        ? "写完一句后单击笔侧键 → 识别并转换 · 置信≥" + fmtThr(thr) + " 才转换"
                        : "笔侧键识别转换 · 关";
            }
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    /** 置信度阈值显示（两位小数，恒用英文小数点）。 */
    private static String fmtThr(float v) {
        return String.format(Locale.US, "%.2f", v);
    }

    public boolean isCursiveOcr() {
        synchronized (lock) {
            return cursiveOcr;
        }
    }

    public void setCursiveOcr(boolean on) {
        synchronized (lock) {
            cursiveOcr = on;
            markUnsavedLocked();
            scheduleSaveLocked();
            if (hudOcrDueAt == 0 && ("待机".equals(hudOcrStage) || "完成".equals(hudOcrStage))) {
                hudOcrInfo = (on ? "连笔档（宽容切行 / 不切高）" : "标准档");
            }
        }
        toastLocked(on ? "连笔 / 草书识别已开启：放宽切行、不切高行、补白更宽、阈值更松、认不出时按词重试"
                : "连笔 / 草书识别已关闭：恢复标准档（工整手写 / 中文更准）");
    }

    public boolean isAutoBeautifyBusy() {
        synchronized (lock) {
            return autoRunning;
        }
    }

    /** 取消已排队的识别重试并作废正在跑的结果。 */
    public void cancelAutoBeautify() {
        synchronized (lock) {
            cancelAutoBeautifyLocked();
        }
    }

    /** 取消排队并作废正在跑的自动识别结果。需持有 lock。 */
    private void cancelAutoBeautifyLocked() {
        mainH.removeCallbacks(autoBeautifyRunnable);
        autoSeq++;
        hudOcrDueAt = 0;
        if ("等待停笔".equals(hudOcrStage)) {
            hudOcrStage = "待机";
            hudOcrInfo = btnOcr ? "写完一句后单击笔侧键 → 识别并转换" : "笔侧键识别转换 · 关";
        }
    }

    private void armBtnOcrLocked() {
        mainH.removeCallbacks(autoBeautifyRunnable);
        autoSeq++;
        hudOcrDueAt = 0;
        if (autoRunning) return;
        if (!btnOcr) {
            hudOcrStage = "待机";
            hudOcrInfo = "笔侧键识别转换 · 关";
        } else if (!hasFreshInkLocked()) {
            hudOcrStage = "待机";
            hudOcrInfo = "写完一句后单击笔侧键 → 识别并转换";
        } else {
            hudOcrStage = "待机";
            hudOcrInfo = "刚写的字 · 单击笔侧键识别并转换（只认新写的）· 置信≥" + fmtThr(autoConfThreshold);
        }
    }

    /** 停笔识别回到空闲状态（同时刷新 HUD 字段）。需持有 lock。 */
    private void hudOcrIdleLocked() {
        hudOcrDueAt = 0;
        hudOcrStage = "待机";
        hudOcrInfo = btnOcr ? "单击笔侧键 → 只识别刚写的字 · 置信≥" + fmtThr(autoConfThreshold) + " 才转换" : "笔侧键识别转换 · 关";
        hudOcrText = "";
        hudOcrFix = "";
        hudOcrTrace = "";
    }

    private ExecutorService ensureAutoOcrExec() {
        synchronized (lock) {
            if (autoOcrExec == null) autoOcrExec = Executors.newSingleThreadExecutor();
            return autoOcrExec;
        }
    }

    /** 笔侧键单击触发（或等待引擎 120ms 重试）：只把「上次转换后新写的」笔迹渲染成墨迹位图，后台本地识别。 */
    private void onAutoBeautifyFire() {
        final OcrFrame frame;
        final long seq;
        final boolean cursive;
        final List<Ink.Stroke> candOut;
        synchronized (lock) {
            if (!btnOcr) {
                hudOcrDueAt = 0;
                return;
            }
            if (penDown) {
                hudOcrDueAt = 0;
                return;
            }
            if (autoRunning) {
                hudOcrDueAt = SystemClock.uptimeMillis() + 120L;
                hudOcrStage = "等待引擎";
                hudOcrInfo = "上一次识别未结束 · 120ms 后重试";
                mainH.postDelayed(autoBeautifyRunnable, 120L);
                return;
            }
            seq = autoSeq;
            // 识别范围 = 上次成功转换以来「刚写的那些字」，不再按锚点取一整行。
            // Stroke.id 单调递增（Ink.newId），载入手稿时把水线设为当时的最大 id，
            // 所以前面的手写、已转换的楷体字都不会被收进来识别。
            float[] sb = new float[4];
            ArrayList<Ink.Stroke> freshStrokes = new ArrayList<>();
            ArrayList<float[]> freshBoxes = new ArrayList<>();
            float fy0 = Float.MAX_VALUE, fy1 = -Float.MAX_VALUE;
            for (Ink.Stroke st : strokes) {
                if (st == null || st.type != Ink.TYPE_PEN || st.n <= 0 || st.id <= ocrWatermark) continue;
                Ink.pointBBox(st, sb);
                freshStrokes.add(st);
                freshBoxes.add(new float[]{sb[0], sb[1], sb[2], sb[3]});
                if (sb[1] < fy0) fy0 = sb[1];
                if (sb[3] > fy1) fy1 = sb[3];
            }
            if (freshStrokes.isEmpty()) {
                hudOcrDueAt = 0;
                hudOcrStage = "跳过";
                hudOcrInfo = "没有新写的手写字（上次转换之前的笔迹不识别）";
                return;
            }
            float fh = Math.max(12f, fy1 - fy0);
            float fcy = (fy0 + fy1) * 0.5f;
            // 带高只用来参考附近已识别楷体字的高度、以及异常笔画过滤的行高基准，不再用来框选候选。
            float band = Math.max(fh * 0.85f, 72f * density / Math.max(0.01f, vs));
            float[] tb = new float[4];
            float bestDy = Float.MAX_VALUE;
            for (Ink.Stroke st : strokes) {
                if (st == null || st.type != Ink.TYPE_TEXT || st.text == null || st.text.isEmpty()) continue;
                Ink.textBox(st, tb);
                float th = tb[3] - tb[1];
                if (!(th > 4f)) continue;
                float dy = Math.abs((tb[1] + tb[3]) * 0.5f - fcy);
                if (dy > band * 2f) continue;
                if (dy < bestDy) {
                    bestDy = dy;
                    band = Math.max(band, th * 1.3f);
                }
            }
            // 只有「刚写的」这批笔画参与异常过滤 / 位图渲染 / 笔画序列识别。
            AbnormalStrokeFilter.Result af = AbnormalStrokeFilter.filter(
                    freshBoxes.toArray(new float[0][]), band * 1.6f);
            ArrayList<Ink.Stroke> cand = new ArrayList<>();
            float x0 = Float.MAX_VALUE, y0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, y1 = -Float.MAX_VALUE;
            for (int i = 0; i < freshStrokes.size(); i++) {
                if (!af.keep[i]) continue;
                float[] bb = freshBoxes.get(i);
                cand.add(freshStrokes.get(i));
                if (bb[0] < x0) x0 = bb[0];
                if (bb[1] < y0) y0 = bb[1];
                if (bb[2] > x1) x1 = bb[2];
                if (bb[3] > y1) y1 = bb[3];
            }
            if (cand.isEmpty()) {
                hudOcrDueAt = 0;
                hudOcrStage = "跳过";
                hudOcrInfo = af.removed > 0
                        ? "刚写的字都是异常笔画（已滤除 " + af.removed + " 笔）"
                        : "没有新写的手写字";
                return;
            }
            float pad = 16f;
            frame = renderOcrInkForLocked(cand, x0 - pad, y0 - pad, x1 + pad, y1 + pad);
            if (frame == null) {
                hudOcrDueAt = 0;
                hudOcrStage = "跳过";
                hudOcrInfo = "渲染墨迹位图失败";
                return;
            }
            candOut = cand;
            autoRunning = true;
            cursive = cursiveOcr;
            hudOcrDueAt = 0;
            hudOcrStage = "识别中";
            hudOcrInfo = "新写范围 " + Math.round(x1 - x0) + "×" + Math.round(y1 - y0)
                    + " · 新写 " + cand.size() + " 笔"
                    + (af.removed > 0 ? "（滤除异常 " + af.removed + " 笔）" : "")
                    + " · 位图 " + frame.bmp.getWidth() + "×" + frame.bmp.getHeight()
                    + (cursive ? " · 连笔档" : " · 标准档");
            Log.d(TAG, "autoBeautify start frame=" + frame.bmp.getWidth() + "x" + frame.bmp.getHeight()
                    + " fresh=" + cand.size() + " watermark=" + ocrWatermark
                    + " removedAbnormal=" + af.removed);
        }
        try {
            ensureAutoOcrExec().submit(new Runnable() {
                @Override
                public void run() {
                    final HandwritingOcr.Result r = HandwritingOcr.recognize(ctx, frame.bmp, cursive, candOut, frame.x0, frame.y0, frame.scale);
                    try {
                        frame.bmp.recycle();
                    } catch (Throwable ignored) {
                    }
                    mainH.post(new Runnable() {
                        @Override
                        public void run() {
                            finishAutoBeautify(frame, r, seq);
                        }
                    });
                }
            });
        } catch (Throwable t) {
            synchronized (lock) {
                autoRunning = false;
                hudOcrStage = "出错";
                hudOcrInfo = "提交识别任务失败：" + t.getClass().getSimpleName();
            }
            try {
                frame.bmp.recycle();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 自动识别的结果回到主线程：内容没变才替换（只替换刚写的那批笔迹）。 */
    private void finishAutoBeautify(OcrFrame frame, HandwritingOcr.Result res, long seq) {
        synchronized (lock) {
            autoRunning = false;
            if (!btnOcr) return;
            if (seq != autoSeq) {
                if (hudOcrDueAt == 0 && "识别中".equals(hudOcrStage)) {
                    hudOcrStage = "已取消";
                    hudOcrInfo = "期间又有新笔迹 / 撤销，本次结果作废";
                }
                return;
            }
            hudOcrDueAt = 0;
            if (!res.ok) {
                hudOcrStage = "出错";
                hudOcrInfo = res.error;
                hudOcrText = "";
                hudOcrFix = "";
                hudOcrTrace = "";
                toastLocked("识别转换失败：" + res.error);
                return;
            }
            hudOcrCount++;
            hudOcrText = hudClipText(res.text);
            hudOcrFix = hudJoinFixes(res.fixes);
            hudOcrTrace = hudJoinTrace(res.trace);
            if (res.lines <= 0) {
                hudOcrStage = "未识别";
                hudOcrInfo = "用时 " + res.ms + "ms · 无文字（置信不足或只有涂画），保留手写";
                return;
            }
            // 位图里只有「刚写的」笔迹，识别出的每一行都对应刚写的字，不再按锚点行过滤。
            // 低置信不自动转换：候选行里置信度低于阈值的行保留手写，只转换达到阈值的行
            final float thr = autoConfThreshold;
            List<HandwritingOcr.Line> candidates = res.lineList;
            ArrayList<HandwritingOcr.Line> pass = new ArrayList<>();
            int lowN = 0;
            float lowMin = 2f, lowMax = -1f;
            for (HandwritingOcr.Line ln : candidates) {
                if (ln == null || ln.text == null || ln.text.trim().isEmpty()) continue;
                if (ln.conf < thr) {
                    lowN++;
                    if (ln.conf < lowMin) lowMin = ln.conf;
                    if (ln.conf > lowMax) lowMax = ln.conf;
                } else {
                    pass.add(ln);
                }
            }
            if (pass.isEmpty()) {
                if (lowN > 0) {
                    hudOcrStage = "低置信";
                    hudOcrInfo = "用时 " + res.ms + "ms · 置信 " + fmtThr(lowMin) + " < 阈值 " + fmtThr(thr)
                            + " · 未转换，保留手写";
                    toastLocked("侧键识别 · 低置信 " + fmtThr(lowMin) + " < 阈值 " + fmtThr(thr) + "，未转换 · 保留手写");
                } else {
                    hudOcrStage = "完成";
                    hudOcrInfo = "用时 " + res.ms + "ms · 识别 " + res.lines + " 行 · 未能替换";
                }
                Log.d(TAG, "autoBeautify skip low=" + lowN + " thr=" + fmtThr(thr));
                return;
            }
            int n = applyOcrList(frame, pass, ocrWatermark);
            if (n > 0) {
                lastInkStrokeId = -1;
                // 全部达标才结算这一批；有低置信行保留手写时水线不动，再按侧键可连同新写的字一起重试
                if (lowN == 0) {
                    ocrPrevWatermark = ocrWatermark;
                    ocrWatermark = Ink.newId();
                }
            }
            Log.d(TAG, "autoBeautify done ms=" + res.ms + " lines=" + res.lines + " n=" + n + " blocked=" + lowN);
            if (n > 0) {
                if (lowN > 0) {
                    hudOcrStage = "低置信";
                    hudOcrInfo = "用时 " + res.ms + "ms · " + res.lines + " 行 → 替换 " + n + " 行 · 低置信 " + lowN
                            + " 行保留手写（" + fmtThr(lowMin) + " < " + fmtThr(thr) + "）· 可再按侧键重试";
                    toastLocked("侧键识别 · " + n + " 行 → 楷体 · 低置信 " + lowN + " 行保留手写 · 可撤销");
                } else {
                    hudOcrStage = "完成";
                    hudOcrInfo = "用时 " + res.ms + "ms · " + res.lines + " 行 → 替换 " + n + " 行 · 阈值 " + fmtThr(thr);
                    toastLocked("侧键识别 · " + n + " 行 → 楷体 · 可撤销");
                }
            } else {
                hudOcrStage = "完成";
                hudOcrInfo = "用时 " + res.ms + "ms · 识别 " + res.lines + " 行 · 未能替换";
            }
        }
    }

    /** HUD 用：识别文字压成一行并截断。 */
    private static String hudClipText(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.length() > HUD_OCR_TEXT_MAX) s = s.substring(0, HUD_OCR_TEXT_MAX) + "…";
        return s;
    }

    /** HUD 用：拼写纠正记录拼成一行（最多 3 条）。 */
    private static String hudJoinFixes(List<String> fixes) {
        if (fixes == null || fixes.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int n = Math.min(3, fixes.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(" · ");
            sb.append(fixes.get(i));
        }
        if (fixes.size() > 3) sb.append(" · …+" + (fixes.size() - 3));
        String s = sb.toString();
        return s.length() > 72 ? s.substring(0, 72) + "…" : s;
    }

    /** HUD 用：逐段识别过程拼成多行文本（最多 4 行，每行截断）。 */
    private static String hudJoinTrace(List<String> trace) {
        if (trace == null || trace.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int n = Math.min(4, trace.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append('\n');
            String t = trace.get(i);
            if (t == null) continue;
            if (t.length() > 64) t = t.substring(0, 64) + "…";
            sb.append(t);
        }
        if (trace.size() > 4) sb.append("\n…+" + (trace.size() - 4) + " 行");
        return sb.toString();
    }

    /** 把指定的一批笔迹按给定世界矩形渲染成白底黑字墨迹位图（识别转换用）。需持有 lock。 */
    private OcrFrame renderOcrInkForLocked(List<Ink.Stroke> only, float x0, float y0, float x1, float y1) {
        float bw = Math.max(1f, x1 - x0), bh = Math.max(1f, y1 - y0);
        float s = Math.min(2f * density, 2000f / Math.max(bw, bh));
        if (!(s > 0f) || Float.isInfinite(s)) s = 1f;
        int W = Math.max(1, Math.round(bw * s));
        int H = Math.max(1, Math.round(bh * s));
        if ((long) W * H > 9000000L) {
            float f = (float) Math.sqrt(9000000.0 / ((double) W * H));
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
        c.drawColor(Color.WHITE);
        c.save();
        c.scale(s, s);
        c.translate(-x0, -y0);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF000000);
        for (Ink.Stroke st : only) {
            if (st != null && st.type == Ink.TYPE_PEN && st.n > 0) Ink.drawStroke(c, st, p);
        }
        c.restore();
        OcrFrame f = new OcrFrame();
        f.bmp = bmp;
        f.x0 = x0;
        f.y0 = y0;
        f.scale = s;
        return f;
    }

    // ---------- HUD 波形 ----------
    private void pushWave(float[] arr, float v, boolean pen) {
        if (v < 0f) v = 0f;
        if (v > 1f) v = 1f;
        if (pen) {
            penWave[penWaveHead] = v;
            penWaveHead = (penWaveHead + 1) % WAVE_N;
            if (penWaveLen < WAVE_N) penWaveLen = penWaveLen + 1;
        } else {
            touchWave[touchWaveHead] = v;
            touchWaveHead = (touchWaveHead + 1) % WAVE_N;
            if (touchWaveLen < WAVE_N) touchWaveLen = touchWaveLen + 1;
        }
    }

    /** 复制出按时间顺序排列的波形采样；返回实际长度。 */
    public int getWave(boolean pen, float[] out) {
        synchronized (lock) {
            float[] arr = pen ? penWave : touchWave;
            int head = pen ? penWaveHead : touchWaveHead;
            int len = pen ? penWaveLen : touchWaveLen;
            int n = Math.min(len, out.length);
            for (int i = 0; i < n; i++) {
                int idx = (head - n + i + WAVE_N * 4) % WAVE_N;
                out[i] = arr[idx];
            }
            return n;
        }
    }
}

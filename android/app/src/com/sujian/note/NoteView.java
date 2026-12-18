package com.sujian.note;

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
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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
    public long updatedAt;
    private ArrayList<Ink.Stroke> strokes = new ArrayList<>();
    private int tool = TOOL_PEN;
    private String penColor = Ink.PEN_COLORS[0], penCustom = null;
    private int penSize = 0;
    private boolean penTaper = true;
    private String hlColor = Ink.HL_COLORS[0], hlCustom = null;
    private int hlSize = 0;
    private boolean eraserWhole = false;
    private int eraserSize = 0;
    private boolean powerSave = false;
    private boolean hudVisible = true;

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

    // 选择
    private boolean selDragPending, selDragActive;
    private float selDownSx, selDownSy;
    private float selDx, selDy;
    private final HashMap<Long, float[]> selOrig = new HashMap<>();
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

    // 保存
    private boolean unsaved;
    private final ExecutorService saveExec;
    private final Runnable saveRunnable;

    // ---------- 绘制资源（仅渲染线程，lock 内） ----------
    private final Paint paperPaint = new Paint();
    private final Paint highlightPaint = new Paint();
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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

    private boolean paperValid;
    private int paperW, paperH;
    private boolean dotsValid;
    private int dotsW, dotsH;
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
            sw = width;
            sh = height;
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
    private void ensurePaperLocked(int w, int h) {
        if (paperValid && paperW == w && paperH == h) return;
        paperPaint.setShader(new LinearGradient(0f, 0f, 0f, h,
                new int[]{0xFFFAF7EF, 0xFFF6F1E6, 0xFFEFE8DA},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        highlightPaint.setShader(new RadialGradient(w * 0.10f, -h * 0.08f, Math.max(w, h) * 0.78f,
                new int[]{0x30FFFFFF, 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        paperW = w;
        paperH = h;
        paperValid = true;
        dotsValid = false;
    }

    private void ensureDotsLocked(int w, int h) {
        if (dotsValid && dotsW == w && dotsH == h && dotsVs == vs && dotsVtx == vtx && dotsVty == vty) return;
        dotsW = w;
        dotsH = h;
        dotsVs = vs;
        dotsVtx = vtx;
        dotsVty = vty;
        dotsValid = true;
        dotCount = 0;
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
        dotPaint.setColor(Ink.DOT_COLOR);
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
        Ink.buildPath(livePath, s.pts, s.n, s.type, s.size, s.tp, liveCaps);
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
        ensureDotsLocked(w, h);
        if (!powerSave && dotCount > 0 && dotPts != null) {
            c.drawPoints(dotPts, 0, dotCount * 2, dotPaint);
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
    }

    private void drawSelectionBoxLocked(Canvas c) {
        if (selIds.isEmpty() || sw <= 0 || sh <= 0) return;
        float[] bb = Ink.pointsBBox(strokes, selIds);
        if (bb == null) return;
        float pad = 5f * density;
        float l = bb[0] * vs + vtx - pad;
        float t = bb[1] * vs + vty - pad;
        float r = bb[2] * vs + vtx + pad;
        float b = bb[3] * vs + vty + pad;
        float rad = 7f * density;
        c.drawRoundRect(new RectF(l, t, r, b), rad, rad, selPaint);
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

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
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
            penDown = true;
            penPointerId = pid;
            penEraseMode = (tt == MotionEvent.TOOL_TYPE_ERASER) || tool == TOOL_ERASER;
            stylusDown(tt, sx, sy, p, now);
        } else {
            if (penDown) return; // 手掌抑制
            fingerDown(pid, sx, sy, p, now);
        }
    }

    private void stylusDown(int toolType, float sx, float sy, float pRaw, long now) {
        if (penEraseMode) {
            erasing = true;
            eraseLastWx = toWorldX(sx);
            eraseLastWy = toWorldY(sy);
            pendingSnap = Ink.strokesToJsonString(strokes);
            eraseAtPoint(eraseLastWx, eraseLastWy);
            hapticLocked(3);
            return;
        }
        if (tool == TOOL_SELECT) {
            if (lastSelDownTime != 0 && now - lastSelDownTime < Ink.DBL_TAP_MS
                    && Ink.dist(sx, sy, lastSelDownSx, lastSelDownSy) < Ink.DBL_TAP_DP * density) {
                lastSelDownTime = 0;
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
            float wx = toWorldX(sx), wy = toWorldY(sy);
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
        s.tp = (s.type == Ink.TYPE_PEN && penTaper) ? Ink.TAPER_FULL : Ink.TAPER_NONE;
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
            if (pi >= 0) {
                int hs = ev.getHistorySize();
                for (int h = 0; h < hs; h++) {
                    float p = ev.getHistoricalPressure(pi, h);
                    if (p <= 0.001f) p = 0.5f;
                    stylusMoveSample(ev.getHistoricalX(pi, h), ev.getHistoricalY(pi, h), p, ev.getHistoricalEventTime(h));
                }
                float p = ev.getPressure(pi);
                if (p <= 0.001f) p = 0.5f;
                stylusMoveSample(ev.getX(pi), ev.getY(pi), p, ev.getEventTime());
            }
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
        pSmooth = 0.3f * p + 0.7f * pSmooth;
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
            stylusMoveSample(ev.getX(idx), ev.getY(idx), p, now);
            stylusUpLocked(now);
            penDown = false;
            penPointerId = -1;
        } else if (!isPenType(tt)) {
            fingerUp(pid, now);
        }
    }

    private void stylusUpLocked(long now) {
        if (erasing) {
            erasing = false;
            pendingSnap = null;
            notifyContentLocked();
            return;
        }
        if (tool == TOOL_SELECT) {
            if (selDragActive) {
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
        boolean wasClosure = closureCand;
        closureCand = false;
        if (live != null) {
            if (live.n >= 1 && !wasClosure) {
                cooldownUntil = now + Ink.CLOSE_COOLDOWN_MS;
                pushHistoryLocked();
                strokes.add(live);
                layersDirty = true;
                live = null;
                markUnsavedLocked();
                scheduleSaveLocked();
                notifyContentLocked();
            } else {
                live = null;
            }
        }
    }

    private void onCancel() {
        if (penDown) {
            if (erasing) {
                erasing = false;
            }
            if (selDragActive || selDragPending) {
                restoreSelOriginalLocked();
            }
            live = null;
            closureCand = false;
            selDragPending = false;
            selDragActive = false;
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
                if (Ink.touchCapsule(strokes.get(i), cx, cy, cn, r)) {
                    strokes.remove(i);
                    changed = true;
                }
            }
        } else {
            ArrayList<Ink.Stroke> out = new ArrayList<>(strokes.size() + 4);
            for (Ink.Stroke s : strokes) {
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
            Ink.invalidate(s);
        }
        layersDirty = true;
        selDx = 0f;
        selDy = 0f;
    }

    private void cancelSelInteractionLocked() {
        selDragPending = false;
        selDragActive = false;
        selOrig.clear();
        selDx = 0f;
        selDy = 0f;
        lassoActive = false;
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
        ArrayList<Ink.Stroke> restored = Ink.strokesFromJsonString(snap);
        strokes = restored;
        selIds.clear();
        selOrig.clear();
        selDragPending = false;
        selDragActive = false;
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
        d.updatedAt = updatedAt;
        d.strokes = new ArrayList<>(strokes.size());
        for (Ink.Stroke s : strokes) d.strokes.add(s.copy());
        d.tool = toolName(tool);
        d.penColor = penColor;
        d.penCustom = penCustom;
        d.penSize = penSize;
        d.penTaper = penTaper;
        d.hlColor = hlColor;
        d.hlCustom = hlCustom;
        d.hlSize = hlSize;
        d.eraserWhole = eraserWhole;
        d.eraserSize = eraserSize;
        d.powerSave = powerSave;
        d.hudVisible = hudVisible;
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

    /** 载入手稿全部状态。 */
    public void loadNote(NoteStore.NoteData n) {
        synchronized (lock) {
            noteId = n.id == null ? "" : n.id;
            noteTitle = n.title == null ? "" : n.title;
            updatedAt = n.updatedAt > 0 ? n.updatedAt : System.currentTimeMillis();
            strokes = new ArrayList<>(n.strokes == null ? new ArrayList<Ink.Stroke>() : n.strokes);
            tool = toolFromName(n.tool);
            penColor = n.penColor != null ? n.penColor : Ink.PEN_COLORS[0];
            penCustom = n.penCustom;
            penSize = Ink.clampSize(n.penSize);
            penTaper = n.penTaper;
            hlColor = n.hlColor != null ? n.hlColor : Ink.HL_COLORS[0];
            hlCustom = n.hlCustom;
            hlSize = Ink.clampSize(n.hlSize);
            eraserWhole = n.eraserWhole;
            eraserSize = Ink.clampSize(n.eraserSize);
            powerSave = n.powerSave;
            hudVisible = n.hudVisible;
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
    }

    public void setHlColor(String hex, boolean custom) {
        synchronized (lock) {
            hlColor = hex;
            if (custom) hlCustom = hex;
            markUnsavedLocked();
            scheduleSaveLocked();
        }
    }

    public void setPenSize(int i) {
        synchronized (lock) {
            penSize = Ink.clampSize(i);
            markUnsavedLocked();
            scheduleSaveLocked();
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
            markUnsavedLocked();
            scheduleSaveLocked();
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
            pushHistoryLocked();
            strokes.clear();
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
                if (selIds.contains(s.id) && s.type == Ink.TYPE_PEN) return true;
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

    /** 给选区内指定类型笔迹改色（可撤销）。 */
    public void recolorSelection(String hex, boolean penToo, boolean hlToo) {
        int color = Ink.parseColor(hex) | 0xFF000000;
        synchronized (lock) {
            boolean any = false;
            for (Ink.Stroke s : strokes) {
                if (!selIds.contains(s.id)) continue;
                if ((s.type == Ink.TYPE_PEN && penToo) || (s.type == Ink.TYPE_HL && hlToo)) {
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
                if ((s.type == Ink.TYPE_PEN && penToo) || (s.type == Ink.TYPE_HL && hlToo)) {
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
    /** 按笔迹包围盒 + 40 留白裁切，2× 密度渲染，长边 ≤ 3600px。返回 null 表示无笔迹。 */
    public Bitmap renderExport() {
        synchronized (lock) {
            float[] bb = Ink.contentBBox(strokes);
            if (bb == null || strokes.isEmpty()) return null;
            float x0 = bb[0] - Ink.EXPORT_PAD;
            float y0 = bb[1] - Ink.EXPORT_PAD;
            float x1 = bb[2] + Ink.EXPORT_PAD;
            float y1 = bb[3] + Ink.EXPORT_PAD;
            float bw = Math.max(1f, x1 - x0);
            float bh = Math.max(1f, y1 - y0);
            float s = 2f * density;
            float longEdge = Math.max(bw, bh) * s;
            if (longEdge > Ink.EXPORT_MAX_PX) s *= Ink.EXPORT_MAX_PX / longEdge;
            int W = Math.max(1, Math.round(bw * s));
            int H = Math.max(1, Math.round(bh * s));
            if ((long) W * H > 16000000L) {
                float f = (float) Math.sqrt(16000000.0 / ((double) W * H));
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
            Paint bg = new Paint();
            bg.setShader(new LinearGradient(0f, 0f, 0f, H,
                    new int[]{0xFFFAF7EF, 0xFFF6F1E6, 0xFFEFE8DA},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0f, 0f, W, H, bg);

            if (!powerSave) {
                Paint dp = new Paint(Paint.ANTI_ALIAS_FLAG);
                dp.setColor(Ink.DOT_COLOR);
                dp.setStyle(Paint.Style.STROKE);
                dp.setStrokeCap(Paint.Cap.ROUND);
                dp.setStrokeWidth(1.15f * s * 2f);
                int kx0 = (int) Math.ceil(x0 / Ink.DOT_SPACING);
                int kx1 = (int) Math.floor(x1 / Ink.DOT_SPACING);
                int ky0 = (int) Math.ceil(y0 / Ink.DOT_SPACING);
                int ky1 = (int) Math.floor(y1 / Ink.DOT_SPACING);
                int cnt = Math.max(0, kx1 - kx0 + 1) * Math.max(0, ky1 - ky0 + 1);
                if (cnt > 0) {
                    float[] pts = new float[cnt * 2];
                    int idx = 0;
                    for (int ky = ky0; ky <= ky1; ky++) {
                        for (int kx = kx0; kx <= kx1; kx++) {
                            pts[idx++] = (kx * Ink.DOT_SPACING - x0) * s;
                            pts[idx++] = (ky * Ink.DOT_SPACING - y0) * s;
                        }
                    }
                    c.drawPoints(pts, 0, idx, dp);
                }
            }

            c.save();
            c.translate(-x0, -y0);
            c.scale(s, s);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.FILL);
            // 荧光笔（正片叠底 + 0.52）
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(Ink.HL_ALPHA * 255f));
            p.setBlendMode(BlendMode.MULTIPLY);
            for (Ink.Stroke st : strokes) {
                if (st.type != Ink.TYPE_HL || st.n <= 0) continue;
                p.setColor(st.color | 0xFF000000);
                p.setAlpha(Math.round(Ink.HL_ALPHA * 255f));
                Ink.drawStroke(c, st, p);
            }
            // 墨迹
            p.setBlendMode(BlendMode.SRC_OVER);
            p.setAlpha(255);
            for (Ink.Stroke st : strokes) {
                if (st.type != Ink.TYPE_PEN || st.n <= 0) continue;
                p.setColor(st.color | 0xFF000000);
                Ink.drawStroke(c, st, p);
            }
            c.restore();
            return bmp;
        }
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

package com.sujian.note;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * MainActivity —— 窗口/刷新率、手稿库、编辑器外壳与全部悬浮控件、整合菜单、对话框、导出、快捷键。
 */
public class MainActivity extends Activity implements NoteView.Listener {

    private static final int TOOL_PEN = NoteView.TOOL_PEN;
    private static final int TOOL_HL = NoteView.TOOL_HL;
    private static final int TOOL_ERASER = NoteView.TOOL_ERASER;
    private static final int TOOL_SELECT = NoteView.TOOL_SELECT;

    private static final int[] TOOL_RES = {
            R.drawable.ic_pen, R.drawable.ic_highlighter, R.drawable.ic_eraser, R.drawable.ic_lasso
    };
    private static final String[] TOOL_LABEL = {"画笔", "荧光笔", "橡皮", "选择"};

    private float d;
    private NoteStore store;
    private NoteView nv;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // 模式
    private boolean inEditor = false;
    private boolean hiddenMode = false;
    private boolean menuOpen = false;
    private boolean hiddenToastShown = false;

    // 当前手稿
    private String curId = null;
    private String curTitle = "";

    // 根与库
    private FrameLayout root;
    private FrameLayout libraryOverlay;
    private FlowGrid grid;
    private TextView libCount;
    private LinearLayout emptyGuide;

    // 编辑器外壳
    private FrameLayout chrome;
    private LinearLayout topBar;
    private TextView titleTv;
    private ImageView undoBtn, redoBtn;
    private LinearLayout dock;
    private final FrameLayout[] toolBtns = new FrameLayout[4];
    private final ImageView[] toolIcons = new ImageView[4];
    private TextView zoomPill;
    private LinearLayout emptyHint;
    private LinearLayout hudPanel;
    private TextView hudPenVal, hudTouchVal, hudEvtTv, hudFpsTv, hudHzTv;
    private SparkView sparkPen, sparkTouch;
    private Ui.Bar barPen, barTouch;
    private FrameLayout handle;
    private TextView toastTv;
    private Runnable toastHideRun;

    // 菜单
    private FrameLayout menuScrim;
    private FrameLayout menuPanel;
    private LinearLayout menuBox;

    // HUD 刷新
    private final float[] waveScratch = new float[48];
    private boolean hudLoopRunning = false;
    private final Runnable hudTick = new Runnable() {
        @Override
        public void run() {
            if (!hudLoopRunning) return;
            if (!inEditor || hiddenMode || hudPanel == null || hudPanel.getVisibility() != View.VISIBLE) {
                hudLoopRunning = false;
                return;
            }
            updateHudViews();
            ui.postDelayed(this, 50L);
        }
    };

    // 刷新率
    private int maxModeId = -1, lowModeId = -1;
    private float maxHz = 60f, curHz = 60f;

    // ---------- 小接口 ----------
    private interface StrCb {
        void on(String s);
    }

    private interface IntCb {
        void on(int idx);
    }

    // =====================================================================
    //  生命周期
    // =====================================================================
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        d = getResources().getDisplayMetrics().density;
        setupWindow();
        initModes();
        store = new NoteStore(this);
        store.migrateLegacy(this);
        buildRoot();
        showLibrary();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersive();
    }

    @Override
    protected void onPause() {
        if (inEditor && nv != null) nv.flushSave();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopHudLoop();
        if (nv != null) nv.shutdown();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    private void setupWindow() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        w.setAttributes(lp);
        applyImmersive();
    }

    @SuppressWarnings("deprecation")
    private void applyImmersive() {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            View decor = w.getDecorView();
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @SuppressWarnings("deprecation")
    private void initModes() {
        try {
            Display disp;
            if (Build.VERSION.SDK_INT >= 30) {
                disp = getDisplay();
            } else {
                disp = null;
            }
            if (disp == null) disp = getWindowManager().getDefaultDisplay();
            Display.Mode[] modes = disp.getSupportedModes();
            if (modes == null || modes.length == 0) return;
            int bestArea = 0;
            for (Display.Mode m : modes) {
                int a = m.getPhysicalWidth() * m.getPhysicalHeight();
                if (a > bestArea) bestArea = a;
            }
            float bestHz = -1f;
            float lowHz = 0f;
            for (Display.Mode m : modes) {
                if (m.getPhysicalWidth() * m.getPhysicalHeight() != bestArea) continue;
                float hz = m.getRefreshRate();
                if (hz > bestHz) {
                    bestHz = hz;
                    maxHz = hz;
                    maxModeId = m.getModeId();
                }
                if (Math.abs(hz - 60f) < 1.5f && (lowModeId == -1 || hz > lowHz)) {
                    lowHz = hz;
                    lowModeId = m.getModeId();
                }
            }
            if (maxModeId == -1) {
                maxHz = 60f;
                maxModeId = modes[0].getModeId();
            }
            if (lowModeId == -1) lowModeId = maxModeId;
        } catch (Throwable t) {
            maxHz = 60f;
            maxModeId = -1;
            lowModeId = -1;
        }
    }

    private void applyRefresh(boolean low) {
        try {
            int id = low ? lowModeId : maxModeId;
            if (id != -1) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.preferredDisplayModeId = id;
                getWindow().setAttributes(lp);
            }
            curHz = low ? 60f : maxHz;
        } catch (Throwable ignored) {
            curHz = 60f;
        }
    }

    // =====================================================================
    //  根视图构建
    // =====================================================================
    private void buildRoot() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG_DARK);

        nv = new NoteView(this, store, this);
        nv.setVisibility(View.GONE);
        root.addView(nv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildChrome();
        buildMenu();
        buildToast();

        root.addView(chrome, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(menuScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(menuPanel, menuLp());

        buildLibrary();
        // Toast 永远位于最上层
        root.addView(toastTv, toastLp());

        setContentView(root);
        chrome.setVisibility(View.GONE);
        menuScrim.setVisibility(View.GONE);
        menuPanel.setVisibility(View.GONE);
    }

    private FrameLayout.LayoutParams menuLp() {
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(Ui.dpi(this, 294f), ViewGroup.LayoutParams.MATCH_PARENT);
        plp.topMargin = Ui.dpi(this, 10f);
        plp.bottomMargin = Ui.dpi(this, 10f);
        plp.rightMargin = Ui.dpi(this, 10f);
        plp.gravity = Gravity.END;
        return plp;
    }

    private FrameLayout.LayoutParams toastLp() {
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tlp.bottomMargin = Ui.dpi(this, 64f);
        return tlp;
    }

    // =====================================================================
    //  手稿库
    // =====================================================================
    @SuppressWarnings("deprecation")
    private void buildLibrary() {
        libraryOverlay = new FrameLayout(this);
        libraryOverlay.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF25241F, 0xFF111110}));
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        root.addView(libraryOverlay, llp);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipToPadding(false);
        sv.setPadding(Ui.dpi(this, 24f), Ui.dpi(this, 100f), Ui.dpi(this, 24f), Ui.dpi(this, 36f));
        libraryOverlay.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        grid = new FlowGrid(this, Ui.dp(this, 14f), Ui.dpi(this, 196f));
        sv.addView(grid, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 头部
        LinearLayout hl = new LinearLayout(this);
        hl.setOrientation(LinearLayout.VERTICAL);
        hl.setPadding(Ui.dpi(this, 28f), Ui.dpi(this, 20f), 0, 0);
        FrameLayout.LayoutParams hllp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START);
        libraryOverlay.addView(hl, hllp);

        TextView lt = new TextView(this);
        lt.setText("素笺");
        lt.setTextSize(30f);
        lt.setTypeface(Ui.serifBold());
        lt.setTextColor(Ui.TEXT_MAIN);
        lt.setLetterSpacing(0.06f);
        hl.addView(lt);

        libCount = new TextView(this);
        libCount.setTextSize(11.5f);
        libCount.setTextColor(Ui.TEXT_SUB);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dpi(this, 4f);
        hl.addView(libCount, clp);

        // ＋ 新建手稿
        LinearLayout nb = new LinearLayout(this);
        nb.setOrientation(LinearLayout.HORIZONTAL);
        nb.setGravity(Gravity.CENTER);
        nb.setBackground(Ui.accent(this));
        nb.setPadding(Ui.dpi(this, 18f), 0, Ui.dpi(this, 18f), 0);
        TextView nbt = new TextView(this);
        nbt.setText("＋ 新建手稿");
        nbt.setTextSize(13f);
        nbt.setTypeface(Ui.medium());
        nbt.setTextColor(Color.WHITE);
        nb.addView(nbt);
        nb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                createNote();
            }
        });
        FrameLayout.LayoutParams nblp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 40f), Gravity.END);
        nblp.topMargin = Ui.dpi(this, 22f);
        nblp.rightMargin = Ui.dpi(this, 28f);
        libraryOverlay.addView(nb, nblp);

        // 空库引导
        emptyGuide = new LinearLayout(this);
        emptyGuide.setOrientation(LinearLayout.VERTICAL);
        emptyGuide.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.CENTER;
        libraryOverlay.addView(emptyGuide, elp);

        TextView et = new TextView(this);
        et.setText("还没有手稿");
        et.setTextSize(26f);
        et.setTypeface(Ui.serifBold());
        et.setTextColor(Ui.TEXT_MAIN);
        emptyGuide.addView(et);

        TextView ed = new TextView(this);
        ed.setText("落笔即是纸。新建一本手稿，开始你的书写。");
        ed.setTextSize(13f);
        ed.setTextColor(Ui.TEXT_SUB);
        LinearLayout.LayoutParams edlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        edlp.topMargin = Ui.dpi(this, 10f);
        emptyGuide.addView(ed, edlp);

        TextView eb = new TextView(this);
        eb.setText("新建第一本");
        eb.setTextSize(13f);
        eb.setTypeface(Ui.medium());
        eb.setTextColor(Color.WHITE);
        eb.setBackground(Ui.accent(this));
        eb.setPadding(Ui.dpi(this, 24f), Ui.dpi(this, 11f), Ui.dpi(this, 24f), Ui.dpi(this, 11f));
        LinearLayout.LayoutParams eblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eblp.topMargin = Ui.dpi(this, 22f);
        emptyGuide.addView(eb, eblp);
        eb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                createNote();
            }
        });
        emptyGuide.setVisibility(View.GONE);
    }

    private void showLibrary() {
        inEditor = false;
        hiddenMode = false;
        if (menuOpen) closeMenu(false);
        stopHudLoop();
        chrome.setVisibility(View.GONE);
        nv.setVisibility(View.GONE);
        libraryOverlay.setVisibility(View.VISIBLE);
        applyRefresh(false);
        refreshLibrary();
    }

    private void refreshLibrary() {
        List<NoteStore.Meta> list = store.list();
        libCount.setText(list.size() + " 份手稿 · 本地保存");
        grid.removeAllViews();
        if (list.isEmpty()) {
            grid.setVisibility(View.GONE);
            emptyGuide.setVisibility(View.VISIBLE);
            return;
        }
        grid.setVisibility(View.VISIBLE);
        emptyGuide.setVisibility(View.GONE);
        int gap = Ui.dpi(this, 14f);
        int minCard = Ui.dpi(this, 196f);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int avail = Math.max(minCard, screenW - 2 * Ui.dpi(this, 24f));
        int cols = Math.max(1, (avail + gap) / (minCard + gap));
        int cardW = (avail - (cols - 1) * gap) / cols;
        for (NoteStore.Meta m : list) {
            grid.addView(makeCard(m, cardW));
        }
    }

    private View makeCard(final NoteStore.Meta m, int cardWpx) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setLayoutParams(new ViewGroup.LayoutParams(cardWpx, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setBackground(Ui.grad(0xFFFFFDF8, 0xFFF0EADE, 18f * d, 0x1F1F1E1B, 1f * d));
        card.setClipToOutline(true);
        card.setElevation(2f * d);

        FrameLayout thumb = new FrameLayout(this);
        thumb.setBackground(Ui.roundTop(0xFFFBF7EE, 0xFFF3ECDD, 18f * d));
        thumb.setClipToOutline(true);
        int thumbH = Math.round(cardWpx * 0.58f);
        card.addView(thumb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH));

        if (m.count == 0) {
            TextView et = new TextView(this);
            et.setText("空白页 · 等待落笔");
            et.setTextSize(12f);
            et.setTextColor(0xFF8A8375);
            et.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            thumb.addView(et, elp);
        } else {
            Bitmap bmp = null;
            try {
                bmp = store.readThumb(m.id);
            } catch (Throwable ignored) {
            }
            if (bmp != null) {
                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(bmp);
                thumb.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                TextView et = new TextView(this);
                et.setText("空白页 · 等待落笔");
                et.setTextSize(12f);
                et.setTextColor(0xFF8A8375);
                et.setGravity(Gravity.CENTER);
                thumb.addView(et, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            }
        }

        FrameLayout more = new FrameLayout(this);
        more.setBackground(Ui.oval(0x8C1F1E1B, 0x33FFFFFF, 1f * d));
        ImageView mi = new ImageView(this);
        mi.setImageDrawable(Ui.icon(this, R.drawable.ic_more, 0xFFFFFFFF));
        more.addView(mi, new FrameLayout.LayoutParams(Ui.dpi(this, 14f), Ui.dpi(this, 14f), Gravity.CENTER));
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(Ui.dpi(this, 26f), Ui.dpi(this, 26f), Gravity.TOP | Gravity.END);
        mlp.topMargin = Ui.dpi(this, 8f);
        mlp.rightMargin = Ui.dpi(this, 8f);
        thumb.addView(more, mlp);
        more.setClickable(true);
        more.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCardActions(m);
            }
        });

        TextView tt = new TextView(this);
        tt.setText(m.title);
        tt.setTextSize(15f);
        tt.setTypeface(Ui.medium());
        tt.setTextColor(0xFF1F1E1B);
        tt.setMaxLines(1);
        tt.setEllipsize(TextUtils.TruncateAt.END);
        tt.setPadding(Ui.dpi(this, 12f), Ui.dpi(this, 10f), Ui.dpi(this, 12f), 0);
        card.addView(tt);

        TextView st = new TextView(this);
        st.setText(NoteStore.formatTime(m.updatedAt) + " · " + m.count + " 笔");
        st.setTextSize(11.5f);
        st.setTextColor(0xFF7A7366);
        st.setPadding(Ui.dpi(this, 12f), Ui.dpi(this, 3f), Ui.dpi(this, 12f), Ui.dpi(this, 12f));
        card.addView(st);

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openEditor(m.id);
            }
        });
        card.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showCardActions(m);
                return true;
            }
        });
        return card;
    }

    private void createNote() {
        NoteStore.Meta m = store.create(d);
        if (m == null) {
            toast("新建手稿失败");
            return;
        }
        openEditor(m.id);
    }

    private void showCardActions(final NoteStore.Meta m) {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView t = text(m.title, 16f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.serifBold());
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(t);
        TextView sub = text(NoteStore.formatTime(m.updatedAt) + " · " + m.count + " 笔", 11f, Ui.TEXT_SUB);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dpi(this, 3f);
        slp.bottomMargin = Ui.dpi(this, 10f);
        box.addView(sub, slp);

        box.addView(actionRow(R.drawable.ic_pen, 0xFFF6F1E6, "重命名", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                showRenameDialog(m.title, new StrCb() {
                    @Override
                    public void on(String s) {
                        NoteStore.Meta r = store.rename(m.id, s);
                        refreshLibrary();
                        toast("已重命名为「" + (r != null ? r.title : s) + "」");
                    }
                });
            }
        }));
        box.addView(actionRow(R.drawable.ic_copy, 0xFFF6F1E6, "复制一份", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                NoteStore.Meta r = store.duplicate(m.id);
                refreshLibrary();
                toast(r == null ? "复制失败" : "已复制为「" + r.title + "」");
            }
        }));
        box.addView(actionRow(R.drawable.ic_trash, 0xFFE0563F, "删除", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                confirmDelete(m);
            }
        }));
        presentPanel(dl, box, 300f);
    }

    private void confirmDelete(final NoteStore.Meta m) {
        showConfirm("删除手稿", "「" + m.title + "」将被永久删除，无法恢复。", "删除", true, new Runnable() {
            @Override
            public void run() {
                store.delete(m.id);
                refreshLibrary();
                toast("已删除「" + m.title + "」");
            }
        });
    }

    // =====================================================================
    //  编辑器打开/关闭
    // =====================================================================
    private void openEditor(String id) {
        NoteStore.NoteData nd = store.read(id);
        if (nd == null) {
            toast("手稿读取失败");
            refreshLibrary();
            return;
        }
        curId = nd.id;
        curTitle = nd.title;
        inEditor = true;
        hiddenMode = false;
        menuOpen = false;
        menuScrim.setVisibility(View.GONE);
        menuPanel.setVisibility(View.GONE);
        libraryOverlay.setVisibility(View.GONE);
        nv.setVisibility(View.VISIBLE);
        titleTv.setText(curTitle);
        nv.loadNote(nd);
        applyRefresh(nd.powerSave);
        updateChromeForState();
    }

    private void exitEditor() {
        if (!inEditor) return;
        if (menuOpen) closeMenu(false);
        if (hiddenMode) hiddenMode = false;
        nv.flushSave();
        inEditor = false;
        stopHudLoop();
        nv.setVisibility(View.GONE);
        chrome.setVisibility(View.GONE);
        libraryOverlay.setVisibility(View.VISIBLE);
        applyRefresh(false);
        refreshLibrary();
    }

    // =====================================================================
    //  编辑器外壳
    // =====================================================================
    private ImageView iconView(int res, int tint, float sizeDp) {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(Ui.icon(this, res, tint));
        return iv;
    }

    private FrameLayout iconButton(int res, int tint, float boxDp, float iconDp, final Runnable onClick) {
        FrameLayout f = new FrameLayout(this);
        ImageView iv = iconView(res, tint, iconDp);
        f.addView(iv, new FrameLayout.LayoutParams(Ui.dpi(this, iconDp), Ui.dpi(this, iconDp), Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(this, boxDp), Ui.dpi(this, boxDp)));
        f.setClickable(true);
        f.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return f;
    }

    private void buildChrome() {
        chrome = new FrameLayout(this);

        // ---------- 顶栏 ----------
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams tblp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 40f));
        tblp.leftMargin = Ui.dpi(this, 12f);
        tblp.rightMargin = Ui.dpi(this, 12f);
        tblp.topMargin = Ui.dpi(this, 10f);
        chrome.addView(topBar, tblp);

        // 左胶囊
        LinearLayout topLeft = new LinearLayout(this);
        topLeft.setOrientation(LinearLayout.HORIZONTAL);
        topLeft.setGravity(Gravity.CENTER_VERTICAL);
        topLeft.setBackground(Ui.glassCapsule(this));
        topLeft.setPadding(Ui.dpi(this, 5f), 0, Ui.dpi(this, 10f), 0);
        topLeft.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 40f)));

        FrameLayout backBtn = iconButton(R.drawable.ic_back, Ui.TEXT_MAIN, 30f, 18f, new Runnable() {
            @Override
            public void run() {
                exitEditor();
            }
        });
        topLeft.addView(backBtn);

        titleTv = new TextView(this);
        titleTv.setTextSize(12f);
        titleTv.setTypeface(Ui.medium());
        titleTv.setTextColor(Ui.TEXT_MAIN);
        titleTv.setMaxWidth(Ui.dpi(this, 200f));
        titleTv.setMaxLines(1);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setPadding(Ui.dpi(this, 2f), Ui.dpi(this, 6f), Ui.dpi(this, 6f), Ui.dpi(this, 6f));
        titleTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renameCurrent();
            }
        });
        topLeft.addView(titleTv);
        topBar.addView(topLeft);

        Space sp = new Space(this);
        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        topBar.addView(sp);

        // 右胶囊
        LinearLayout topRight = new LinearLayout(this);
        topRight.setOrientation(LinearLayout.HORIZONTAL);
        topRight.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout capsule = new LinearLayout(this);
        capsule.setOrientation(LinearLayout.HORIZONTAL);
        capsule.setGravity(Gravity.CENTER_VERTICAL);
        capsule.setBackground(Ui.glassCapsule(this));
        capsule.setPadding(Ui.dpi(this, 5f), 0, Ui.dpi(this, 5f), 0);
        capsule.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 40f)));

        undoBtn = iconView(R.drawable.ic_undo, Ui.TEXT_MAIN, 18f);
        FrameLayout ub = wrapIcon(undoBtn, 30f, new Runnable() {
            @Override
            public void run() {
                nv.undo();
            }
        });
        capsule.addView(ub);

        redoBtn = iconView(R.drawable.ic_redo, Ui.TEXT_MAIN, 18f);
        FrameLayout rb = wrapIcon(redoBtn, 30f, new Runnable() {
            @Override
            public void run() {
                nv.redo();
            }
        });
        capsule.addView(rb);

        FrameLayout hb = iconButton(R.drawable.ic_hide, Ui.TEXT_MAIN, 30f, 18f, new Runnable() {
            @Override
            public void run() {
                enterHidden();
            }
        });
        capsule.addView(hb);
        topRight.addView(capsule);

        // ⋯ 朱红渐变圆钮 32dp
        FrameLayout moreBtn = new FrameLayout(this);
        moreBtn.setBackground(Ui.accent(this));
        ImageView mi = iconView(R.drawable.ic_more, 0xFFFFFFFF, 18f);
        moreBtn.addView(mi, new FrameLayout.LayoutParams(Ui.dpi(this, 18f), Ui.dpi(this, 18f), Gravity.CENTER));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(Ui.dpi(this, 32f), Ui.dpi(this, 32f));
        mlp.leftMargin = Ui.dpi(this, 8f);
        moreBtn.setLayoutParams(mlp);
        moreBtn.setClickable(true);
        moreBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (menuOpen) closeMenu(true);
                else openMenu();
            }
        });
        topRight.addView(moreBtn);

        topBar.addView(topRight);

        // ---------- 底部工具坞 ----------
        dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setBackground(Ui.glassCapsule(this));
        dock.setPadding(Ui.dpi(this, 6f), Ui.dpi(this, 6f), Ui.dpi(this, 6f), Ui.dpi(this, 6f));
        for (int i = 0; i < 4; i++) {
            final int ti = i;
            FrameLayout b = new FrameLayout(this);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dpi(this, 36f), Ui.dpi(this, 36f));
            b.setLayoutParams(blp);
            ImageView iv = iconView(TOOL_RES[i], Ui.TEXT_MAIN, 20f);
            iv.setLayoutParams(new FrameLayout.LayoutParams(Ui.dpi(this, 20f), Ui.dpi(this, 20f), Gravity.CENTER));
            b.addView(iv);
            b.setClickable(true);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onToolClick(ti);
                }
            });
            toolBtns[i] = b;
            toolIcons[i] = iv;
            dock.addView(b);
        }
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        dlp.bottomMargin = Ui.dpi(this, 14f);
        chrome.addView(dock, dlp);

        // ---------- 左下缩放胶囊 ----------
        zoomPill = new TextView(this);
        zoomPill.setTextSize(11.5f);
        zoomPill.setTypeface(Ui.medium());
        zoomPill.setTextColor(Ui.TEXT_MAIN);
        zoomPill.setBackground(Ui.glassCapsule(this));
        zoomPill.setPadding(Ui.dpi(this, 14f), Ui.dpi(this, 6f), Ui.dpi(this, 14f), Ui.dpi(this, 6f));
        zoomPill.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams zlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        zlp.gravity = Gravity.BOTTOM | Gravity.START;
        zlp.leftMargin = Ui.dpi(this, 12f);
        zlp.bottomMargin = Ui.dpi(this, 16f);
        chrome.addView(zoomPill, zlp);
        zoomPill.setVisibility(View.GONE);
        zoomPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                nv.zoomReset();
            }
        });

        // ---------- 空态提示 ----------
        emptyHint = new LinearLayout(this);
        emptyHint.setOrientation(LinearLayout.VERTICAL);
        emptyHint.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView eh1 = new TextView(this);
        eh1.setText("落笔即是纸");
        eh1.setTextSize(28f);
        eh1.setTypeface(Ui.serif());
        eh1.setTextColor(0x801F1E1B);
        eh1.setLetterSpacing(0.1f);
        emptyHint.addView(eh1);
        TextView eh2 = new TextView(this);
        eh2.setText("用笔书写 · 单指拖动画布 · 双指轻触撤销 · 双指捏合缩放");
        eh2.setTextSize(12.5f);
        eh2.setTextColor(0x991F1E1B);
        LinearLayout.LayoutParams e2lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        e2lp.topMargin = Ui.dpi(this, 8f);
        emptyHint.addView(eh2, e2lp);
        FrameLayout.LayoutParams ehlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ehlp.gravity = Gravity.CENTER;
        chrome.addView(emptyHint, ehlp);
        emptyHint.setVisibility(View.GONE);

        // ---------- 压感 HUD ----------
        buildHud();

        // ---------- 沉浸模式右缘把手 ----------
        handle = new FrameLayout(this);
        View bar = new View(this);
        bar.setBackground(Ui.rr(0x772F2A22, 2f * d));
        FrameLayout.LayoutParams blp2 = new FrameLayout.LayoutParams(Ui.dpi(this, 4f), Ui.dpi(this, 36f), Gravity.END | Gravity.CENTER_VERTICAL);
        handle.addView(bar, blp2);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(Ui.dpi(this, 38f), Ui.dpi(this, 84f));
        hlp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        chrome.addView(handle, hlp);
        handle.setClickable(true);
        handle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitHidden();
            }
        });
        handle.setVisibility(View.GONE);
    }

    private FrameLayout wrapIcon(ImageView iv, float boxDp, final Runnable onClick) {
        FrameLayout f = new FrameLayout(this);
        iv.setLayoutParams(new FrameLayout.LayoutParams(Ui.dpi(this, 18f), Ui.dpi(this, 18f), Gravity.CENTER));
        f.addView(iv);
        f.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(this, boxDp), Ui.dpi(this, boxDp)));
        f.setClickable(true);
        f.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return f;
    }

    private void buildHud() {
        hudPanel = new LinearLayout(this);
        hudPanel.setOrientation(LinearLayout.VERTICAL);
        hudPanel.setBackground(Ui.glass(this, 14f));
        hudPanel.setPadding(Ui.dpi(this, 10f), Ui.dpi(this, 9f), Ui.dpi(this, 10f), Ui.dpi(this, 9f));

        LinearLayout r0 = new LinearLayout(this);
        r0.setOrientation(LinearLayout.HORIZONTAL);
        r0.setGravity(Gravity.CENTER_VERTICAL);
        TextView ht = text("压感监视 · LIVE", 10f, 0xFFCFC9BD);
        ht.setTypeface(Ui.medium());
        ht.setLetterSpacing(0.08f);
        ht.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r0.addView(ht);
        View dot = new View(this);
        dot.setBackground(Ui.oval(Ui.ACCENT, 0, 0));
        r0.addView(dot, new LinearLayout.LayoutParams(Ui.dpi(this, 6f), Ui.dpi(this, 6f)));
        hudPanel.addView(r0);

        // 笔尖 PEN
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1lp.topMargin = Ui.dpi(this, 8f);
        hudPanel.addView(r1, r1lp);
        TextView l1 = text("笔尖 PEN", 9.5f, Ui.TEXT_SUB);
        l1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(l1);
        hudPenVal = text("0.00", 11f, Ui.TEXT_MAIN);
        hudPenVal.setTypeface(android.graphics.Typeface.MONOSPACE);
        r1.addView(hudPenVal);

        barPen = new Ui.Bar(this);
        LinearLayout.LayoutParams blp1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 5f));
        blp1.topMargin = Ui.dpi(this, 4f);
        hudPanel.addView(barPen, blp1);

        sparkPen = new SparkView(this);
        LinearLayout.LayoutParams slp1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 26f));
        slp1.topMargin = Ui.dpi(this, 4f);
        hudPanel.addView(sparkPen, slp1);

        // 触点 TOUCH
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = Ui.dpi(this, 8f);
        hudPanel.addView(r2, r2lp);
        TextView l2 = text("触点 TOUCH", 9.5f, Ui.TEXT_SUB);
        l2.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r2.addView(l2);
        hudTouchVal = text("0.00", 11f, Ui.TEXT_MAIN);
        hudTouchVal.setTypeface(android.graphics.Typeface.MONOSPACE);
        r2.addView(hudTouchVal);

        barTouch = new Ui.Bar(this);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 5f));
        blp2.topMargin = Ui.dpi(this, 4f);
        hudPanel.addView(barTouch, blp2);

        sparkTouch = new SparkView(this);
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 26f));
        slp2.topMargin = Ui.dpi(this, 4f);
        hudPanel.addView(sparkTouch, slp2);

        // 底部三列
        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = Ui.dpi(this, 8f);
        hudPanel.addView(stats, stlp);
        hudEvtTv = text("事件 0/s", 9f, Ui.TEXT_SUB);
        hudEvtTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stats.addView(hudEvtTv);
        hudFpsTv = text("帧率 0 FPS", 9f, Ui.TEXT_SUB);
        hudFpsTv.setGravity(Gravity.CENTER_HORIZONTAL);
        hudFpsTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stats.addView(hudFpsTv);
        hudHzTv = text("刷新率 144Hz", 9f, Ui.TEXT_SUB);
        hudHzTv.setGravity(Gravity.END);
        hudHzTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stats.addView(hudHzTv);

        FrameLayout.LayoutParams hudlp = new FrameLayout.LayoutParams(Ui.dpi(this, 210f), ViewGroup.LayoutParams.WRAP_CONTENT);
        hudlp.gravity = Gravity.TOP | Gravity.END;
        hudlp.topMargin = Ui.dpi(this, 58f);
        hudlp.rightMargin = Ui.dpi(this, 12f);
        chrome.addView(hudPanel, hudlp);
        hudPanel.setVisibility(View.GONE);
    }

    private void buildToast() {
        toastTv = new TextView(this);
        toastTv.setTextSize(12f);
        toastTv.setTextColor(Ui.TEXT_MAIN);
        toastTv.setBackground(Ui.glassCapsule(this));
        toastTv.setPadding(Ui.dpi(this, 16f), Ui.dpi(this, 9f), Ui.dpi(this, 16f), Ui.dpi(this, 9f));
        toastTv.setGravity(Gravity.CENTER);
        toastTv.setElevation(8f * d);
        toastTv.setVisibility(View.GONE);
        toastTv.setAlpha(0f);
    }

    // =====================================================================
    //  状态刷新
    // =====================================================================
    private void updateTopButtons() {
        if (undoBtn == null) return;
        undoBtn.setAlpha(nv.canUndo() ? 1f : 0.35f);
        redoBtn.setAlpha(nv.canRedo() ? 1f : 0.35f);
    }

    private void updateDock() {
        if (dock == null) return;
        int tool = nv.getTool();
        for (int i = 0; i < 4; i++) {
            boolean sel = i == tool;
            toolIcons[i].setImageDrawable(Ui.icon(this, TOOL_RES[i], sel ? Ui.ACCENT : Ui.TEXT_MAIN));
            if (sel) {
                toolBtns[i].setBackground(Ui.rr(0x2EF06A4A, 10f * d));
            } else {
                toolBtns[i].setBackground(null);
            }
        }
    }

    private void updateZoomPill() {
        if (zoomPill == null) return;
        int p = Math.round(nv.zoomPercent());
        boolean fit = nv.isFitted();
        boolean show = inEditor && !hiddenMode && (p != 100 || fit);
        zoomPill.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) zoomPill.setText(fit ? (p + "% · 适应") : (p + "%"));
    }

    private void updateEmptyHint() {
        if (emptyHint == null) return;
        boolean show = inEditor && !hiddenMode && nv.strokeCount() == 0;
        emptyHint.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void updateHudVisibility() {
        if (hudPanel == null) return;
        boolean show = inEditor && !hiddenMode && nv.isHudVisible();
        hudPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) startHudLoop();
        else stopHudLoop();
    }

    private void updateChromeForState() {
        if (!inEditor) {
            chrome.setVisibility(View.GONE);
            stopHudLoop();
            return;
        }
        chrome.setVisibility(View.VISIBLE);
        int vis = hiddenMode ? View.GONE : View.VISIBLE;
        topBar.setVisibility(vis);
        dock.setVisibility(vis);
        handle.setVisibility(hiddenMode ? View.VISIBLE : View.GONE);
        updateTopButtons();
        updateDock();
        updateZoomPill();
        updateEmptyHint();
        updateHudVisibility();
    }

    private void startHudLoop() {
        if (hudLoopRunning) return;
        hudLoopRunning = true;
        ui.removeCallbacks(hudTick);
        ui.post(hudTick);
    }

    private void stopHudLoop() {
        hudLoopRunning = false;
        ui.removeCallbacks(hudTick);
    }

    private void updateHudViews() {
        if (nv == null || hudPanel == null) return;
        float pp = nv.hudPenP;
        float tp = nv.hudTouchP;
        hudPenVal.setText(String.format(Locale.US, "%.2f", pp));
        hudTouchVal.setText(String.format(Locale.US, "%.2f", tp));
        barPen.setValue(pp);
        barTouch.setValue(tp);
        int n = nv.getWave(true, waveScratch);
        sparkPen.setData(waveScratch, n);
        n = nv.getWave(false, waveScratch);
        sparkTouch.setData(waveScratch, n);
        hudEvtTv.setText("事件 " + nv.hudEvtRate + "/s");
        hudFpsTv.setText("帧率 " + nv.hudFps + " FPS");
        hudHzTv.setText(String.format(Locale.US, "刷新率 %.0fHz", curHz));
    }

    private void onToolClick(int t) {
        if (nv.getTool() == t) return;
        nv.setTool(t);
        updateDock();
        if (menuOpen) rebuildMenu();
    }

    // =====================================================================
    //  NoteView.Listener
    // =====================================================================
    @Override
    public void onContentChanged() {
        if (!inEditor) return;
        updateTopButtons();
        updateEmptyHint();
        if (menuOpen) rebuildMenu();
    }

    @Override
    public void onToolChanged() {
        if (!inEditor) return;
        updateDock();
        if (menuOpen) rebuildMenu();
    }

    @Override
    public void onViewChanged() {
        if (!inEditor) return;
        updateZoomPill();
        if (menuOpen) rebuildMenu();
    }

    @Override
    public void onToast(String msg) {
        toast(msg);
    }

    // =====================================================================
    //  沉浸 / 隐藏界面
    // =====================================================================
    private void enterHidden() {
        if (!inEditor || hiddenMode) return;
        if (menuOpen) closeMenu(false);
        hiddenMode = true;
        updateChromeForState();
        if (!hiddenToastShown) {
            hiddenToastShown = true;
            toast("界面已隐藏 · 点右侧小把手恢复");
        }
    }

    private void exitHidden() {
        if (!hiddenMode) return;
        hiddenMode = false;
        updateChromeForState();
    }

    // =====================================================================
    //  Toast
    // =====================================================================
    private void toast(final String msg) {
        if (msg == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    toast(msg);
                }
            });
            return;
        }
        if (toastTv == null) return;
        toastTv.animate().cancel();
        if (toastHideRun != null) ui.removeCallbacks(toastHideRun);
        toastTv.setText(msg);
        toastTv.setVisibility(View.VISIBLE);
        toastTv.setAlpha(0f);
        toastTv.animate().alpha(1f).setDuration(140L).start();
        toastHideRun = new Runnable() {
            @Override
            public void run() {
                toastTv.animate().alpha(0f).setDuration(260L).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        toastTv.setVisibility(View.GONE);
                    }
                }).start();
            }
        };
        ui.postDelayed(toastHideRun, 1900L);
    }

    // =====================================================================
    //  重命名 / 确认 / 说明 对话框
    // =====================================================================
    private LinearLayout panelBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dpi(this, 18f), Ui.dpi(this, 16f), Ui.dpi(this, 18f), Ui.dpi(this, 14f));
        box.setBackground(Ui.glass(this, 20f));
        return box;
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private void presentPanel(Dialog dl, View content, float widthDp) {
        dl.setContentView(content);
        Window w = dl.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Ui.dpi(this, widthDp), WindowManager.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.55f;
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setAttributes(lp);
        }
        dl.show();
    }

    private void hideKb(View v) {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && v != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    private LinearLayout dialogButtons(final Dialog dl, String okLabel, final Runnable onOk) {
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dpi(this, 14f);
        btns.setLayoutParams(blp);

        TextView cancel = text("取消", 13f, 0xFFCFC9BD);
        cancel.setTypeface(Ui.medium());
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(Ui.dpi(this, 18f), Ui.dpi(this, 9f), Ui.dpi(this, 18f), Ui.dpi(this, 9f));
        cancel.setBackground(Ui.rrStroke(0x1FFFFFFF, 999f * d, 0x33FFFFFF, 1f * d));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKb(v);
                dl.dismiss();
            }
        });
        btns.addView(cancel);

        TextView ok = text(okLabel, 13f, Color.WHITE);
        ok.setTypeface(Ui.medium());
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(Ui.dpi(this, 22f), Ui.dpi(this, 9f), Ui.dpi(this, 22f), Ui.dpi(this, 9f));
        ok.setBackground(Ui.accent(this));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = Ui.dpi(this, 10f);
        ok.setLayoutParams(olp);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKb(v);
                dl.dismiss();
                onOk.run();
            }
        });
        btns.addView(ok);
        return btns;
    }

    private void showRenameDialog(String initial, final StrCb cb) {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView title = text("重命名手稿", 16f, Ui.TEXT_MAIN);
        title.setTypeface(Ui.serifBold());
        box.addView(title);

        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setText(initial == null ? "" : initial);
        et.setSelection(et.getText().length());
        et.setTextSize(14f);
        et.setTextColor(Ui.TEXT_MAIN);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(NoteStore.MAX_TITLE)});
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setBackground(Ui.rrStroke(0x1FFFFFFF, 10f * d, 0x33FFFFFF, 1f * d));
        et.setPadding(Ui.dpi(this, 12f), Ui.dpi(this, 9f), Ui.dpi(this, 12f), Ui.dpi(this, 9f));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dpi(this, 12f);
        box.addView(et, elp);

        box.addView(dialogButtons(dl, "确定", new Runnable() {
            @Override
            public void run() {
                String t = NoteStore.trimTitle(et.getText().toString());
                cb.on(t);
            }
        }));
        presentPanel(dl, box, 340f);
        try {
            dl.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } catch (Throwable ignored) {
        }
        et.requestFocus();
    }

    private void showConfirm(String title, String msg, String okLabel, final boolean danger, final Runnable onOk) {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView t = text(title, 16f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.serifBold());
        box.addView(t);
        TextView m = text(msg, 12.5f, 0xFFCFC9BD);
        m.setLineSpacing(Ui.dp(this, 3f), 1f);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = Ui.dpi(this, 8f);
        box.addView(m, mlp);
        /** 删除类操作按钮用红底 */
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dpi(this, 16f);
        btns.setLayoutParams(blp);

        TextView cancel = text("取消", 13f, 0xFFCFC9BD);
        cancel.setTypeface(Ui.medium());
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(Ui.dpi(this, 18f), Ui.dpi(this, 9f), Ui.dpi(this, 18f), Ui.dpi(this, 9f));
        cancel.setBackground(Ui.rrStroke(0x1FFFFFFF, 999f * d, 0x33FFFFFF, 1f * d));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dl.dismiss();
            }
        });
        btns.addView(cancel);

        TextView ok = text(okLabel, 13f, Color.WHITE);
        ok.setTypeface(Ui.medium());
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(Ui.dpi(this, 22f), Ui.dpi(this, 9f), Ui.dpi(this, 22f), Ui.dpi(this, 9f));
        if (danger) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFFE0563F, 0xFFC23B26});
            g.setCornerRadius(Ui.dp(this, 999f));
            ok.setBackground(g);
        } else {
            ok.setBackground(Ui.accent(this));
        }
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = Ui.dpi(this, 10f);
        ok.setLayoutParams(olp);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dl.dismiss();
                onOk.run();
            }
        });
        btns.addView(ok);
        box.addView(btns);
        presentPanel(dl, box, 330f);
    }

    private void showHelp() {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView title = text("手势与操作", 16f, Ui.TEXT_MAIN);
        title.setTypeface(Ui.serifBold());
        box.addView(title);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 400f));
        slp.topMargin = Ui.dpi(this, 10f);
        box.addView(sv, slp);

        TextView body = text("", 12.5f, 0xFFCFC9BD);
        body.setLineSpacing(Ui.dp(this, 4f), 1f);
        body.setText("【手写笔】\n"
                + "· 落笔即书写，抬笔成笔迹；压感变宽、可选笔锋\n"
                + "· 用笔画一个闭合圈并停住约半秒 → 自动切到选择并圈选圈内笔迹\n"
                + "· 选择模式下笔尖双击 → 回到画笔\n"
                + "· 选择模式：在选区包围盒内落笔拖动 = 移动选区；在选区外落笔拖出套索 = 圈选\n"
                + "· 屏幕转动手写笔橡皮 = 直接擦除\n\n"
                + "【橡皮】\n"
                + "· 局部擦除：擦过的地方切开笔迹，保留两侧\n"
                + "· 整笔擦除：碰到任意一点即删除整笔\n\n"
                + "【手指】\n"
                + "· 单指拖动 → 平移画布\n"
                + "· 双指捏合 / 拖动 → 缩放与平移（以指间中点为锚）\n"
                + "· 双指轻触 → 撤销；单指轻点不触发任何动作\n"
                + "· 手写笔书写时，手掌与手指全部忽略\n\n"
                + "【菜单 ⋯】\n"
                + "工具 / 颜色（含自定义取色）/ 粗细 / 笔锋 / 橡皮模式 / 选区操作 / 缩放与适应 /\n"
                + "压感监视 / 省电 / 重命名 / 导出 PNG / 清空 / 返回文件列表 / 隐藏界面\n\n"
                + "【隐藏界面】\n"
                + "· 点顶栏闭眼图标或菜单「隐藏全部界面」→ 只留屏幕右缘小把手\n"
                + "· 点小把手、返回键或 Esc 恢复\n\n"
                + "【快捷键（外接键盘）】\n"
                + "· Ctrl/⌘+Z 撤销 · Ctrl/⌘+Shift+Z 或 Ctrl+Y 重做\n"
                + "· P 画笔 · H 荧光笔 · E 橡皮 · V/S 选择\n"
                + "· 1/2/4 三档粗细 · [ ] 减/加档 · T 切笔锋\n"
                + "· 0 回到 100% · F 适应 · +/− 缩放\n"
                + "· Esc 关闭菜单 / 退出沉浸 / 取消选区");
        sv.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dpi(this, 12f);
        btns.setLayoutParams(blp);
        TextView ok = text("知道了", 13f, Color.WHITE);
        ok.setTypeface(Ui.medium());
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(Ui.dpi(this, 24f), Ui.dpi(this, 9f), Ui.dpi(this, 24f), Ui.dpi(this, 9f));
        ok.setBackground(Ui.accent(this));
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dl.dismiss();
            }
        });
        btns.addView(ok);
        box.addView(btns);
        presentPanel(dl, box, 420f);
    }

    // =====================================================================
    //  整合菜单 ⋯
    // =====================================================================
    private void buildMenu() {
        menuScrim = new FrameLayout(this);
        menuScrim.setBackgroundColor(0x66000000);
        menuScrim.setClickable(true);
        menuScrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeMenu(true);
            }
        });
        menuScrim.setVisibility(View.GONE);

        menuPanel = new FrameLayout(this);
        menuPanel.setBackground(Ui.glass(this, 20f));
        menuPanel.setClipToOutline(true);
        menuPanel.setElevation(10f * d);
        menuScroll = new ScrollView(this);
        menuScroll.setVerticalScrollBarEnabled(false);
        menuScroll.setPadding(Ui.dpi(this, 16f), Ui.dpi(this, 14f), Ui.dpi(this, 16f), Ui.dpi(this, 12f));
        menuBox = new LinearLayout(this);
        menuBox.setOrientation(LinearLayout.VERTICAL);
        menuScroll.addView(menuBox, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        menuPanel.addView(menuScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        menuPanel.setVisibility(View.GONE);
        menuScroll = (ScrollView) menuPanel.getChildAt(0);
    }

    private ScrollView menuScroll;

    private void openMenu() {
        if (!inEditor) return;
        menuOpen = true;
        rebuildMenu();
        menuScrim.setVisibility(View.VISIBLE);
        menuScrim.setAlpha(0f);
        menuScrim.animate().alpha(1f).setDuration(150L).start();
        menuPanel.setVisibility(View.VISIBLE);
        float w = Ui.dp(this, 306f);
        menuPanel.setTranslationX(w);
        menuPanel.animate().translationX(0f).setDuration(220L).setInterpolator(new DecelerateInterpolator()).start();
    }

    private void closeMenu(boolean animate) {
        if (!menuOpen && !animate) {
            menuScrim.setVisibility(View.GONE);
            menuPanel.setVisibility(View.GONE);
            return;
        }
        if (!menuOpen) return;
        menuOpen = false;
        if (animate) {
            menuScrim.animate().alpha(0f).setDuration(140L).withEndAction(new Runnable() {
                @Override
                public void run() {
                    menuScrim.setVisibility(View.GONE);
                }
            }).start();
            menuPanel.animate().translationX(Ui.dp(this, 306f)).setDuration(180L)
                    .setInterpolator(new AccelerateInterpolator())
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            menuPanel.setVisibility(View.GONE);
                        }
                    }).start();
        } else {
            menuScrim.animate().cancel();
            menuPanel.animate().cancel();
            menuScrim.setVisibility(View.GONE);
            menuPanel.setVisibility(View.GONE);
        }
    }

    private TextView sectionLabel(String s) {
        TextView t = text(s, 10.5f, Ui.TEXT_SUB);
        t.setTypeface(Ui.medium());
        t.setLetterSpacing(0.08f);
        t.setPadding(0, Ui.dpi(this, 14f), 0, Ui.dpi(this, 7f));
        return t;
    }

    private LinearLayout actionRow(int iconRes, int iconTint, String label, final Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dpi(this, 11f), 0, Ui.dpi(this, 11f));
        ImageView iv = iconView(iconRes, iconTint, 18f);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(this, 18f), Ui.dpi(this, 18f));
        ilp.rightMargin = Ui.dpi(this, 12f);
        row.addView(iv, ilp);
        TextView tv = text(label, 13.5f, iconTint);
        row.addView(tv);
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return row;
    }

    private LinearLayout itemRow(int iconRes, String title, String sub, final Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dpi(this, 9f), 0, Ui.dpi(this, 9f));
        ImageView iv = iconView(iconRes, 0xFFCFC9BD, 18f);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(this, 18f), Ui.dpi(this, 18f));
        ilp.rightMargin = Ui.dpi(this, 12f);
        row.addView(iv, ilp);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tv = text(title, 13f, Ui.TEXT_MAIN);
        tv.setTypeface(Ui.medium());
        col.addView(tv);
        if (sub != null) {
            TextView st = text(sub, 10.5f, Ui.TEXT_SUB);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = Ui.dpi(this, 1f);
            col.addView(st, slp);
        }
        row.addView(col);
        row.setClickable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return row;
    }

    private FrameLayout swatch(String hex, boolean selected, float sizeDp, final Runnable onClick) {
        FrameLayout f = new FrameLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dpi(this, sizeDp + 12f), Ui.dpi(this, sizeDp + 12f));
        f.setLayoutParams(lp);
        f.setBackground(selected ? Ui.oval(0x00000000, Ui.ACCENT, 2f * d) : Ui.oval(0x00000000, 0x33FFFFFF, 1f * d));
        int pad = Ui.dpi(this, selected ? 4.5f : 3f);
        View c = new View(this);
        c.setBackground(Ui.oval(Ink.parseColor(hex), 0, 0));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        clp.setMargins(pad, pad, pad, pad);
        f.addView(c, clp);
        f.setClickable(true);
        f.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return f;
    }

    private FrameLayout plusSwatch(float sizeDp, final Runnable onClick) {
        FrameLayout f = new FrameLayout(this);
        f.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(this, sizeDp + 12f), Ui.dpi(this, sizeDp + 12f)));
        f.setBackground(Ui.oval(0x14FFFFFF, 0x55FFFFFF, 1f * d));
        TextView t = text("＋", 15f, Ui.TEXT_MAIN);
        t.setGravity(Gravity.CENTER);
        f.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        f.setClickable(true);
        f.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return f;
    }

    private LinearLayout segmented(String[] labels, int selectedIdx, final IntCb cb) {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Ui.rr(0x14FFFFFF, 12f * d));
        seg.setPadding(Ui.dpi(this, 3f), Ui.dpi(this, 3f), Ui.dpi(this, 3f), Ui.dpi(this, 3f));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean sel = i == selectedIdx;
            TextView tv = text(labels[i], 11.5f, sel ? Ui.ACCENT : 0xFFCFC9BD);
            tv.setTypeface(Ui.medium());
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Ui.dpi(this, 7f), 0, Ui.dpi(this, 7f));
            tv.setBackground(sel ? Ui.rr(0x2EF06A4A, 10f * d) : null);
            tv.setClickable(true);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    cb.on(idx);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = Ui.dpi(this, 3f);
            seg.addView(tv, lp);
        }
        return seg;
    }

    private LinearLayout pillBtn(int iconRes, String label, boolean danger, final Runnable onClick) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dpi(this, 8f), Ui.dpi(this, 9f), Ui.dpi(this, 8f), Ui.dpi(this, 9f));
        b.setBackground(danger ? Ui.rrStroke(0x26E0563F, 12f * d, 0x66E0563F, 1f * d)
                : Ui.rrStroke(0x14FFFFFF, 12f * d, 0x33FFFFFF, 1f * d));
        if (iconRes != 0) {
            ImageView iv = iconView(iconRes, danger ? 0xFFE0563F : Ui.TEXT_MAIN, 15f);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(this, 15f), Ui.dpi(this, 15f));
            ilp.rightMargin = Ui.dpi(this, 5f);
            b.addView(iv, ilp);
        }
        TextView tv = text(label, 12.5f, danger ? 0xFFE0563F : Ui.TEXT_MAIN);
        tv.setTypeface(Ui.medium());
        b.addView(tv);
        b.setClickable(true);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return b;
    }

    private void rebuildMenu() {
        if (menuBox == null || !menuOpen) return;
        menuBox.removeAllViews();
        final int tool = nv.getTool();

        // 1) 标题行
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text("功能", 18f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.serifBold());
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdr.addView(t);
        hdr.addView(iconButton(R.drawable.ic_close, Ui.TEXT_MAIN, 28f, 16f, new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
            }
        }));
        menuBox.addView(hdr);

        // 2) 工具
        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dpi(this, 8f);
        for (int i = 0; i < 4; i++) {
            final int ti = i;
            boolean sel = tool == i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(0, Ui.dpi(this, 9f), 0, Ui.dpi(this, 8f));
            cell.setBackground(sel ? Ui.rr(0x26F06A4A, 12f * d) : null);
            ImageView iv = iconView(TOOL_RES[i], sel ? Ui.ACCENT : Ui.TEXT_MAIN, 22f);
            cell.addView(iv, new LinearLayout.LayoutParams(Ui.dpi(this, 22f), Ui.dpi(this, 22f)));
            TextView tv = text(TOOL_LABEL[i], 10.5f, sel ? Ui.ACCENT : 0xFFCFC9BD);
            LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp2.topMargin = Ui.dpi(this, 5f);
            cell.addView(tv, clp2);
            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) cellLp.leftMargin = Ui.dpi(this, 5f);
            cell.setLayoutParams(cellLp);
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    nv.setTool(ti);
                    updateDock();
                    rebuildMenu();
                }
            });
            tools.addView(cell);
        }
        menuBox.addView(tools, tlp);

        // 3) 颜色
        if (tool == TOOL_PEN || tool == TOOL_HL) {
            final boolean penTool = tool == TOOL_PEN;
            menuBox.addView(sectionLabel("颜色"));
            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dpi(this, 2f), Ui.dpi(this, 8f), Ui.dpi(this, 2f));
            final String cur = penTool ? nv.getPenColor() : nv.getHlColor();
            String[] presets = penTool ? Ink.PEN_COLORS : Ink.HL_COLORS;
            for (int i = 0; i < presets.length; i++) {
                final String hex = presets[i];
                row.addView(swatch(hex, hex.equalsIgnoreCase(cur), 30f, new Runnable() {
                    @Override
                    public void run() {
                        if (penTool) nv.setPenColor(hex, false);
                        else nv.setHlColor(hex, false);
                        rebuildMenu();
                    }
                }));
            }
            for (int i = 0; i < Ink.EXT_COLORS.length; i++) {
                final String hex = Ink.EXT_COLORS[i];
                row.addView(swatch(hex, hex.equalsIgnoreCase(cur), 24f, new Runnable() {
                    @Override
                    public void run() {
                        if (penTool) nv.setPenColor(hex, false);
                        else nv.setHlColor(hex, false);
                        rebuildMenu();
                    }
                }));
            }
            row.addView(plusSwatch(24f, new Runnable() {
                @Override
                public void run() {
                    ColorPickerDialog.show(MainActivity.this, cur, new ColorPickerDialog.OnPick() {
                        @Override
                        public void onPick(String hex) {
                            if (penTool) nv.setPenColor(hex, true);
                            else nv.setHlColor(hex, true);
                            if (menuOpen) rebuildMenu();
                        }
                    });
                }
            }));
            hsv.addView(row, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            menuBox.addView(hsv);
        } else if (tool == TOOL_SELECT && nv.selectedCount() > 0) {
            final boolean hasPen = nv.selectionHasPen();
            final boolean hasHl = nv.selectionHasHl();
            if (hasPen || hasHl) {
                menuBox.addView(sectionLabel("选区颜色"));
                if (hasPen) addPaletteRow(true, hasPen && hasHl);
                if (hasHl) addPaletteRow(false, hasPen && hasHl);
            }
        }

        // 4) 粗细 / 橡皮 / 选区操作
        if (tool == TOOL_PEN || tool == TOOL_HL) {
            final boolean pen = tool == TOOL_PEN;
            final int curSize = pen ? nv.getPenSize() : nv.getHlSize();
            menuBox.addView(sectionLabel("粗细"));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            float[] ws = pen ? Ink.PEN_W : Ink.HL_W;
            for (int i = 0; i < 3; i++) {
                final int si = i;
                boolean sel = curSize == i;
                FrameLayout b = new FrameLayout(this);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dpi(this, 46f), Ui.dpi(this, 46f));
                if (i > 0) blp.leftMargin = Ui.dpi(this, 8f);
                b.setLayoutParams(blp);
                b.setBackground(sel ? Ui.oval(0x26F06A4A, Ui.ACCENT, 1.5f * d) : Ui.oval(0x14FFFFFF, 0x33FFFFFF, 1f * d));
                float dia = pen ? (4f + ws[i] * 2.1f) : (ws[i] * 0.7f);
                if (dia > 28f) dia = 28f;
                View dot = new View(this);
                dot.setBackground(Ui.oval(0xFFF6F1E6, 0, 0));
                b.addView(dot, new FrameLayout.LayoutParams(Ui.dpi(this, dia), Ui.dpi(this, dia), Gravity.CENTER));
                b.setClickable(true);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (pen) nv.setPenSize(si);
                        else nv.setHlSize(si);
                        rebuildMenu();
                    }
                });
                row.addView(b);
            }
            menuBox.addView(row);
            if (pen) {
                LinearLayout seg = segmented(new String[]{"笔锋 · 开", "笔锋 · 关"}, nv.isPenTaper() ? 0 : 1, new IntCb() {
                    @Override
                    public void on(int idx) {
                        nv.setPenTaper(idx == 0);
                        rebuildMenu();
                    }
                });
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.topMargin = Ui.dpi(this, 10f);
                menuBox.addView(seg, slp);
            }
        } else if (tool == TOOL_ERASER) {
            final int curSize = nv.getEraserSize();
            menuBox.addView(sectionLabel("橡皮大小"));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < 3; i++) {
                final int si = i;
                boolean sel = curSize == i;
                FrameLayout b = new FrameLayout(this);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dpi(this, 46f), Ui.dpi(this, 46f));
                if (i > 0) blp.leftMargin = Ui.dpi(this, 8f);
                b.setLayoutParams(blp);
                b.setBackground(sel ? Ui.oval(0x26F06A4A, Ui.ACCENT, 1.5f * d) : Ui.oval(0x14FFFFFF, 0x33FFFFFF, 1f * d));
                float dia = Math.min(28f, Ink.ER_R[i] * 0.62f);
                View dot = new View(this);
                dot.setBackground(Ui.oval(0xFFF6F1E6, 0, 0));
                b.addView(dot, new FrameLayout.LayoutParams(Ui.dpi(this, dia), Ui.dpi(this, dia), Gravity.CENTER));
                b.setClickable(true);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        nv.setEraserSize(si);
                        rebuildMenu();
                    }
                });
                row.addView(b);
            }
            menuBox.addView(row);
            LinearLayout seg = segmented(new String[]{"局部擦除", "整笔擦除"}, nv.isEraserWhole() ? 1 : 0, new IntCb() {
                @Override
                public void on(int idx) {
                    nv.setEraserWhole(idx == 1);
                    rebuildMenu();
                }
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = Ui.dpi(this, 10f);
            menuBox.addView(seg, slp);
        } else {
            // 选择
            final int sc = nv.selectedCount();
            menuBox.addView(sectionLabel("选区操作"));
            if (sc > 0) {
                TextView info = text("已选 " + sc + " 笔 · 用笔尖可直接拖动选区", 11.5f, 0xFFCFC9BD);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.bottomMargin = Ui.dpi(this, 8f);
                menuBox.addView(info, ilp);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout cp = pillBtn(R.drawable.ic_copy, "复制一份", false, new Runnable() {
                    @Override
                    public void run() {
                        nv.duplicateSelection();
                        rebuildMenu();
                    }
                });
                LinearLayout.LayoutParams cplp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cplp.rightMargin = Ui.dpi(this, 6f);
                row.addView(cp, cplp);
                LinearLayout dl = pillBtn(R.drawable.ic_trash, "删除", true, new Runnable() {
                    @Override
                    public void run() {
                        nv.deleteSelection();
                        rebuildMenu();
                    }
                });
                LinearLayout.LayoutParams dplp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                dplp.leftMargin = Ui.dpi(this, 6f);
                row.addView(dl, dplp);
                menuBox.addView(row);
            } else {
                TextView info = text("用笔画闭合圈并停住约半秒，或用笔尖套索圈选笔迹", 11.5f, Ui.TEXT_SUB);
                info.setLineSpacing(Ui.dp(this, 2f), 1f);
                menuBox.addView(info);
            }
        }

        // 5) 视图
        menuBox.addView(sectionLabel("视图"));
        LinearLayout vr = new LinearLayout(this);
        vr.setOrientation(LinearLayout.HORIZONTAL);
        final int pct = Math.round(nv.zoomPercent());
        final boolean fit = nv.isFitted();
        String[] vLabels = {"−", pct + "%", "+", fit ? "适应 ✓" : "适应"};
        for (int i = 0; i < 4; i++) {
            final int vi = i;
            boolean hi = (i == 3 && fit);
            TextView b = text(vLabels[i], 12.5f, hi ? Ui.ACCENT : Ui.TEXT_MAIN);
            b.setTypeface(Ui.medium());
            b.setGravity(Gravity.CENTER);
            b.setPadding(0, Ui.dpi(this, 8f), 0, Ui.dpi(this, 8f));
            b.setBackground(hi ? Ui.rrStroke(0x2EF06A4A, 10f * d, 0x66F06A4A, 1f * d)
                    : Ui.rrStroke(0x14FFFFFF, 10f * d, 0x2EFFFFFF, 1f * d));
            b.setClickable(true);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (vi == 0) nv.zoomOut();
                    else if (vi == 1) nv.zoomReset();
                    else if (vi == 2) nv.zoomIn();
                    else nv.zoomFit();
                    updateZoomPill();
                    rebuildMenu();
                }
            });
            LinearLayout.LayoutParams vplp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) vplp.leftMargin = Ui.dpi(this, 5f);
            vr.addView(b, vplp);
        }
        menuBox.addView(vr);

        LinearLayout tr = new LinearLayout(this);
        tr.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trlp.topMargin = Ui.dpi(this, 8f);
        final boolean hudOn = nv.isHudVisible();
        final boolean psOn = nv.isPowerSave();
        TextView hudBtn = text("压感监视 " + (hudOn ? "开" : "关"), 12f, hudOn ? Ui.ACCENT : 0xFFCFC9BD);
        hudBtn.setTypeface(Ui.medium());
        hudBtn.setGravity(Gravity.CENTER);
        hudBtn.setPadding(0, Ui.dpi(this, 8f), 0, Ui.dpi(this, 8f));
        hudBtn.setBackground(hudOn ? Ui.rrStroke(0x2EF06A4A, 10f * d, 0x66F06A4A, 1f * d)
                : Ui.rrStroke(0x14FFFFFF, 10f * d, 0x2EFFFFFF, 1f * d));
        hudBtn.setClickable(true);
        hudBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                nv.setHudVisible(!hudOn);
                updateHudVisibility();
                rebuildMenu();
            }
        });
        LinearLayout.LayoutParams hl1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hl1.rightMargin = Ui.dpi(this, 4f);
        tr.addView(hudBtn, hl1);

        TextView psBtn = text("省电 " + (psOn ? "开" : "关"), 12f, psOn ? Ui.ACCENT : 0xFFCFC9BD);
        psBtn.setTypeface(Ui.medium());
        psBtn.setGravity(Gravity.CENTER);
        psBtn.setPadding(0, Ui.dpi(this, 8f), 0, Ui.dpi(this, 8f));
        psBtn.setBackground(psOn ? Ui.rrStroke(0x2EF06A4A, 10f * d, 0x66F06A4A, 1f * d)
                : Ui.rrStroke(0x14FFFFFF, 10f * d, 0x2EFFFFFF, 1f * d));
        psBtn.setClickable(true);
        psBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean on = !nv.isPowerSave();
                nv.setPowerSave(on);
                applyRefresh(on);
                rebuildMenu();
            }
        });
        LinearLayout.LayoutParams hl2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hl2.leftMargin = Ui.dpi(this, 4f);
        tr.addView(psBtn, hl2);
        menuBox.addView(tr, trlp);

        // 6) 手稿
        menuBox.addView(sectionLabel("手稿"));
        menuBox.addView(itemRow(R.drawable.ic_pen, "重命名", null, new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                renameCurrent();
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_download, "导出 PNG", "裁切到笔迹范围", new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                exportPng();
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_help, "手势与操作说明", null, new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                showHelp();
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_trash, "清空画布", "可撤销", new Runnable() {
            @Override
            public void run() {
                if (nv.strokeCount() == 0) {
                    toast("画布已是空的");
                    return;
                }
                showConfirm("清空画布", "将移除当前手稿的全部笔迹，可用撤销恢复。", "清空", true, new Runnable() {
                    @Override
                    public void run() {
                        nv.clearCanvas();
                        toast("已清空画布 · 可撤销");
                        if (menuOpen) rebuildMenu();
                    }
                });
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_back, "返回文件列表", null, new Runnable() {
            @Override
            public void run() {
                closeMenu(false);
                exitEditor();
            }
        }));

        // 7) 界面
        menuBox.addView(sectionLabel("界面"));
        menuBox.addView(itemRow(R.drawable.ic_hide, "隐藏全部界面", "沉浸书写 · 点右侧小把手恢复", new Runnable() {
            @Override
            public void run() {
                closeMenu(false);
                enterHidden();
            }
        }));

        // 8) 落款
        TextView ft = text("素笺 1.1.0 · 本地保存 · 不联网", 10f, 0xFF7D776C);
        ft.setGravity(Gravity.CENTER);
        ft.setPadding(0, Ui.dpi(this, 16f), 0, Ui.dpi(this, 6f));
        menuBox.addView(ft);
    }

    /** 选区颜色里的一个色板（画笔或荧光笔）。 */
    private void addPaletteRow(final boolean forPen, boolean withLabel) {
        if (withLabel) {
            TextView l = text(forPen ? "画笔" : "荧光笔", 10f, 0xFF9A958A);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = Ui.dpi(this, 2f);
            menuBox.addView(l, llp);
        }
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dpi(this, 2f), Ui.dpi(this, 8f), Ui.dpi(this, 2f));
        String[] presets = forPen ? Ink.PEN_COLORS : Ink.HL_COLORS;
        for (int i = 0; i < presets.length; i++) {
            final String hex = presets[i];
            row.addView(swatch(hex, false, 24f, new Runnable() {
                @Override
                public void run() {
                    nv.recolorSelection(hex, forPen, !forPen);
                    rebuildMenu();
                }
            }));
        }
        for (int i = 0; i < Ink.EXT_COLORS.length; i++) {
            final String hex = Ink.EXT_COLORS[i];
            row.addView(swatch(hex, false, 22f, new Runnable() {
                @Override
                public void run() {
                    nv.recolorSelection(hex, forPen, !forPen);
                    rebuildMenu();
                }
            }));
        }
        row.addView(plusSwatch(22f, new Runnable() {
            @Override
            public void run() {
                ColorPickerDialog.show(MainActivity.this, forPen ? nv.getPenColor() : nv.getHlColor(), new ColorPickerDialog.OnPick() {
                    @Override
                    public void onPick(String hex) {
                        nv.recolorSelection(hex, forPen, !forPen);
                        if (menuOpen) rebuildMenu();
                    }
                });
            }
        }));
        hsv.addView(row, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        menuBox.addView(hsv);
    }

    // =====================================================================
    //  重命名 / 导出
    // =====================================================================
    private void renameCurrent() {
        if (!inEditor) return;
        showRenameDialog(curTitle, new StrCb() {
            @Override
            public void on(String s) {
                String t = NoteStore.trimTitle(s);
                curTitle = t;
                nv.setTitle(t);
                titleTv.setText(t);
                toast("已重命名");
            }
        });
    }

    private void exportPng() {
        if (nv.strokeCount() == 0) {
            toast("画布为空，无法导出");
            return;
        }
        final Bitmap bmp;
        try {
            bmp = nv.renderExport();
        } catch (Throwable t) {
            toast("导出失败");
            return;
        }
        if (bmp == null) {
            toast("导出失败");
            return;
        }
        final String title = curTitle;
        final int bw = bmp.getWidth();
        final int bh = bmp.getHeight();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String msg = writeExport(bmp, title, bw, bh);
                try {
                    bmp.recycle();
                } catch (Throwable ignored) {
                }
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(msg);
                    }
                });
            }
        }, "sujian-export").start();
    }

    private String writeExport(Bitmap bmp, String title, int bw, int bh) {
        Uri uri = null;
        try {
            String name = safeName(title) + "-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".png";
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/素笺");
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return "导出失败：无法创建文件";
            OutputStream os = getContentResolver().openOutputStream(uri);
            if (os == null) {
                getContentResolver().delete(uri, null, null);
                return "导出失败：无法写入";
            }
            boolean ok;
            try {
                ok = bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                os.flush();
            } finally {
                try {
                    os.close();
                } catch (Throwable ignored) {
                }
            }
            if (!ok) {
                getContentResolver().delete(uri, null, null);
                return "导出失败：编码失败";
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            return "已导出 PNG · " + bw + "×" + bh + " → Pictures/素笺";
        } catch (Throwable t) {
            if (uri != null) {
                try {
                    getContentResolver().delete(uri, null, null);
                } catch (Throwable ignored) {
                }
            }
            return "导出失败：" + t.getClass().getSimpleName();
        }
    }

    private String safeName(String s) {
        if (s == null || s.trim().isEmpty()) s = "未命名";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '/' || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|' || c < 32) {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? "未命名" : out;
    }

    // =====================================================================
    //  按键：返回键 / 快捷键
    // =====================================================================
    @Override
    public void onBackPressed() {
        if (inEditor) {
            if (menuOpen) {
                closeMenu(true);
                return;
            }
            if (hiddenMode) {
                exitHidden();
                return;
            }
            if (nv.selectedCount() > 0) {
                nv.clearSelection();
                return;
            }
            exitEditor();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (inEditor) {
            if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (menuOpen) closeMenu(true);
                else if (hiddenMode) exitHidden();
                else if (nv.selectedCount() > 0) nv.clearSelection();
                return true;
            }
            if (menuOpen) return super.onKeyDown(keyCode, event);
            boolean ctrl = event.isCtrlPressed() || event.isMetaPressed();
            if (ctrl) {
                if (keyCode == KeyEvent.KEYCODE_Z) {
                    if (event.isShiftPressed()) nv.redo();
                    else nv.undo();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_Y) {
                    nv.redo();
                    return true;
                }
            } else {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_P:
                        onToolClick(TOOL_PEN);
                        return true;
                    case KeyEvent.KEYCODE_H:
                        onToolClick(TOOL_HL);
                        return true;
                    case KeyEvent.KEYCODE_E:
                        onToolClick(TOOL_ERASER);
                        return true;
                    case KeyEvent.KEYCODE_V:
                    case KeyEvent.KEYCODE_S:
                        onToolClick(TOOL_SELECT);
                        return true;
                    case KeyEvent.KEYCODE_1:
                        setSizeKey(0);
                        return true;
                    case KeyEvent.KEYCODE_2:
                        setSizeKey(1);
                        return true;
                    case KeyEvent.KEYCODE_4:
                        setSizeKey(2);
                        return true;
                    case KeyEvent.KEYCODE_LEFT_BRACKET:
                        sizeStep(-1);
                        return true;
                    case KeyEvent.KEYCODE_RIGHT_BRACKET:
                        sizeStep(1);
                        return true;
                    case KeyEvent.KEYCODE_T:
                        nv.setPenTaper(!nv.isPenTaper());
                        toast("笔锋 " + (nv.isPenTaper() ? "开" : "关"));
                        return true;
                    case KeyEvent.KEYCODE_0:
                        nv.zoomReset();
                        return true;
                    case KeyEvent.KEYCODE_F:
                        nv.zoomFit();
                        return true;
                    case KeyEvent.KEYCODE_PLUS:
                    case KeyEvent.KEYCODE_EQUALS:
                    case KeyEvent.KEYCODE_NUMPAD_ADD:
                        nv.zoomIn();
                        return true;
                    case KeyEvent.KEYCODE_MINUS:
                    case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                        nv.zoomOut();
                        return true;
                    default:
                        break;
                }
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void setSizeKey(int v) {
        int tool = nv.getTool();
        if (tool == TOOL_PEN) nv.setPenSize(v);
        else if (tool == TOOL_HL) nv.setHlSize(v);
        else if (tool == TOOL_ERASER) nv.setEraserSize(v);
        else return;
        if (menuOpen) rebuildMenu();
    }

    private void sizeStep(int dir) {
        int tool = nv.getTool();
        if (tool == TOOL_PEN) nv.setPenSize(nv.getPenSize() + dir);
        else if (tool == TOOL_HL) nv.setHlSize(nv.getHlSize() + dir);
        else if (tool == TOOL_ERASER) nv.setEraserSize(nv.getEraserSize() + dir);
        else return;
        if (menuOpen) rebuildMenu();
    }

    // =====================================================================
    //  FlowGrid：自适应列数的手稿卡片网格
    // =====================================================================
    private static final class FlowGrid extends ViewGroup {
        private final float gap;
        private final int minCardW;
        private int cols = 1;
        private int cardW = 0;

        FlowGrid(Context c, float gap, int minCardW) {
            super(c);
            this.gap = gap;
            this.minCardW = minCardW;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            if (w <= 0) w = minCardW + 2 * (int) gap;
            cols = Math.max(1, (int) ((w + gap) / (minCardW + gap)));
            cardW = (int) ((w - (cols - 1) * gap) / cols);
            int childWSpec = MeasureSpec.makeMeasureSpec(cardW, MeasureSpec.EXACTLY);
            int childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            int y = 0;
            int col = 0;
            int rowH = 0;
            int n = getChildCount();
            for (int i = 0; i < n; i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                ch.measure(childWSpec, childHSpec);
                if (col == 0) rowH = 0;
                if (ch.getMeasuredHeight() > rowH) rowH = ch.getMeasuredHeight();
                col++;
                if (col >= cols) {
                    y += rowH + (int) gap;
                    col = 0;
                }
            }
            if (col > 0) y += rowH + (int) gap;
            int totalH = Math.max(0, y - (int) gap);
            setMeasuredDimension(w, resolveSize(totalH, heightSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int n = getChildCount();
            int y = 0;
            int rowStart = 0;
            while (rowStart < n) {
                int rowEnd = Math.min(n, rowStart + cols);
                int rh = 0;
                for (int k = rowStart; k < rowEnd; k++) {
                    rh = Math.max(rh, getChildAt(k).getMeasuredHeight());
                }
                for (int k = rowStart; k < rowEnd; k++) {
                    View ch = getChildAt(k);
                    int c = k - rowStart;
                    int cx = (int) (c * (cardW + gap));
                    ch.layout(cx, y, cx + ch.getMeasuredWidth(), y + ch.getMeasuredHeight());
                }
                y += rh + (int) gap;
                rowStart = rowEnd;
            }
        }
    }
}

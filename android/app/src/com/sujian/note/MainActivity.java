package com.sujian.note;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.util.DisplayMetrics;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Space;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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

    // 导出/分享来源
    private static final int MODE_CURRENT = 0;
    private static final int MODE_NOTE = 1;
    private static final int MODE_BATCH = 2;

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
    private ScrollView libScroll;
    private TextView libCount;
    private LinearLayout emptyGuide;
    // 手稿库批量管理
    private LinearLayout libTopNormal;
    private TextView libDoneBtn;
    private LinearLayout libBatchBar;
    private HorizontalScrollView libFolderScroll;
    private LinearLayout libFolderBar;
    private TextView emptyTitleTv, emptyDescTv, emptyBtnTv;
    /** 当前文件夹筛选：null = 全部手稿；"" = 未分类；其它 = 文件夹 id。 */
    private String libFolder = null;
    private String libQuery = null;
    private boolean batchOcrRunning = false;
    private boolean libSelectMode = false;
    private final LinkedHashSet<String> libSel = new LinkedHashSet<>();
    private static final int REQ_IMPORT = 4201;
    private static final int REQ_BACKUP_EXPORT = 4202;
    private static final int REQ_BACKUP_IMPORT = 4203;
    private static final int REQ_PICK_IMAGE = 4204;
    private static final String[] SORT_LABELS = {"最近更新", "按名称", "按笔迹数"};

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
    private TextView hudKeyTv, hudKeySubTv, hudBtnTv, hudBtnSubTv;
    private TextView hudOcrStageTv, hudOcrInfoTv, hudOcrTextTv, hudOcrFixTv, hudOcrTraceTv;
    private String hudOcrCache = "";
    private SparkView sparkPen, sparkTouch;
    private Ui.Bar barPen, barTouch;
    private FrameLayout handle;
    private TextView toastTv;
    private Runnable toastHideRun;

    // 工具二级菜单（点顶部工具键弹出）
    private View toolPopupScrim;
    private LinearLayout toolPopupBox;
    private boolean toolPopupOpen = false;
    private int toolPopupFor = -1;

    // 选区快捷操作条（贴在选区包围盒旁边）
    private LinearLayout selBar;
    private final float[] selRectScratch = new float[4];
    private final Runnable selBarTick = new Runnable() {
        @Override
        public void run() {
            updateSelectionBar();
        }
    };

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
        applyResponsiveLayout();
        applyImmersive();
        showLibrary();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        d = getResources().getDisplayMetrics().density;
        if (menuOpen) closeMenu(false);
        closeToolPopup(false);
        applyResponsiveLayout();
        applyImmersive();
    }

    /** 当前屏幕宽度的 dp 值。 */
    private float screenWidthDp() {
        return getResources().getDisplayMetrics().widthPixels / d;
    }

    private float menuWidthDp() {
        return Math.min(294f, Math.max(240f, screenWidthDp() - 40f));
    }

    private float popupWidthDp() {
        return Math.min(480f, Math.max(260f, screenWidthDp() - 24f));
    }

    /** 横竖屏切换 / 启动后：按当前屏幕宽度收紧顶栏标题、工具弹层、右侧菜单宽度并重排手稿库。 */
    private void applyResponsiveLayout() {
        int sdp = Math.round(screenWidthDp());
        if (titleTv != null) {
            titleTv.setMaxWidth(Ui.dpi(this, Math.min(200f, Math.max(90f, sdp * 0.22f))));
        }
        if (toolPopupBox != null) {
            ViewGroup.LayoutParams lp = toolPopupBox.getLayoutParams();
            int w = Ui.dpi(this, popupWidthDp());
            if (lp.width != w) {
                lp.width = w;
                toolPopupBox.setLayoutParams(lp);
            }
        }
        if (menuPanel != null) {
            ViewGroup.LayoutParams lp = menuPanel.getLayoutParams();
            int w = Ui.dpi(this, menuWidthDp());
            if (lp.width != w) {
                lp.width = w;
                menuPanel.setLayoutParams(lp);
            }
        }
        if (!inEditor && libScroll != null) refreshLibrary();
        if (inEditor) updateSelectionBar();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersive();
        if (inEditor) updateSelectionBar();
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(selBarTick);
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
    }

    @SuppressWarnings("deprecation")
    private void applyImmersive() {
        try {
            Window w = getWindow();
            if (w == null) return;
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
        } catch (Throwable ignored) {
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
        // 右侧「功能」面板贴紧屏幕右上角（无外边距）；竖屏时按屏宽收紧
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(Ui.dpi(this, menuWidthDp()), ViewGroup.LayoutParams.MATCH_PARENT);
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

        libScroll = new ScrollView(this);
        libScroll.setVerticalScrollBarEnabled(false);
        libScroll.setClipToPadding(false);
        libScroll.setPadding(Ui.dpi(this, 24f), Ui.dpi(this, 142f), Ui.dpi(this, 24f), Ui.dpi(this, 36f));
        libraryOverlay.addView(libScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 文件夹筛选条：横向滚动，位于标题下方（全部 / 未分类 / 各文件夹 / ＋ 文件夹）
        libFolderScroll = new HorizontalScrollView(this);
        libFolderScroll.setHorizontalScrollBarEnabled(false);
        libFolderScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        libFolderScroll.setClipToPadding(false);
        libFolderScroll.setPadding(Ui.dpi(this, 24f), 0, Ui.dpi(this, 24f), 0);
        libFolderBar = new LinearLayout(this);
        libFolderBar.setOrientation(LinearLayout.HORIZONTAL);
        libFolderBar.setGravity(Gravity.CENTER_VERTICAL);
        libFolderScroll.addView(libFolderBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 34f)));
        FrameLayout.LayoutParams fblp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 34f), Gravity.TOP);
        fblp.topMargin = Ui.dpi(this, 92f);
        libraryOverlay.addView(libFolderScroll, fblp);

        grid = new FlowGrid(this, Ui.dp(this, 14f), Ui.dpi(this, 196f));
        libScroll.addView(grid, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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

        // 右上角：导入 / 选择 / ＋ 新建手稿（批量模式下隐藏，改为「完成」）
        libTopNormal = new LinearLayout(this);
        libTopNormal.setOrientation(LinearLayout.HORIZONTAL);
        libTopNormal.setGravity(Gravity.CENTER_VERTICAL);

        TextView impBtn = libPill("导入", false, new Runnable() {
            @Override
            public void run() {
                pickImportFiles();
            }
        });
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 40f));
        ilp.rightMargin = Ui.dpi(this, 10f);
        libTopNormal.addView(impBtn, ilp);

        TextView selBtn = libPill("选择", false, new Runnable() {
            @Override
            public void run() {
                if (store.list().isEmpty()) {
                    toast("还没有手稿可供选择");
                    return;
                }
                enterLibSelect(null);
            }
        });
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 40f));
        slp2.rightMargin = Ui.dpi(this, 10f);
        libTopNormal.addView(selBtn, slp2);

        TextView nbt = libPill("＋ 新建手稿", true, new Runnable() {
            @Override
            public void run() {
                createNote();
            }
        });
        libTopNormal.addView(nbt, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 40f)));

        FrameLayout.LayoutParams nblp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        nblp.topMargin = Ui.dpi(this, 22f);
        nblp.rightMargin = Ui.dpi(this, 28f);
        libraryOverlay.addView(libTopNormal, nblp);

        libDoneBtn = libPill("完成", true, new Runnable() {
            @Override
            public void run() {
                exitLibSelect();
            }
        });
        FrameLayout.LayoutParams dblp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 40f), Gravity.TOP | Gravity.END);
        dblp.topMargin = Ui.dpi(this, 22f);
        dblp.rightMargin = Ui.dpi(this, 28f);
        libraryOverlay.addView(libDoneBtn, dblp);
        libDoneBtn.setVisibility(View.GONE);

        // 空库引导
        emptyGuide = new LinearLayout(this);
        emptyGuide.setOrientation(LinearLayout.VERTICAL);
        emptyGuide.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.CENTER;
        libraryOverlay.addView(emptyGuide, elp);

        emptyTitleTv = new TextView(this);
        emptyTitleTv.setText("还没有手稿");
        emptyTitleTv.setTextSize(26f);
        emptyTitleTv.setTypeface(Ui.serifBold());
        emptyTitleTv.setTextColor(Ui.TEXT_MAIN);
        emptyTitleTv.setGravity(Gravity.CENTER_HORIZONTAL);
        emptyGuide.addView(emptyTitleTv);

        emptyDescTv = new TextView(this);
        emptyDescTv.setText("落笔即是纸。新建一本手稿，开始你的书写。");
        emptyDescTv.setTextSize(13f);
        emptyDescTv.setTextColor(Ui.TEXT_SUB);
        emptyDescTv.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams edlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        edlp.topMargin = Ui.dpi(this, 10f);
        emptyGuide.addView(emptyDescTv, edlp);

        emptyBtnTv = new TextView(this);
        emptyBtnTv.setText("新建第一本");
        emptyBtnTv.setTextSize(13f);
        emptyBtnTv.setTypeface(Ui.medium());
        emptyBtnTv.setTextColor(Color.WHITE);
        emptyBtnTv.setBackground(Ui.accent(this));
        emptyBtnTv.setPadding(Ui.dpi(this, 24f), Ui.dpi(this, 11f), Ui.dpi(this, 24f), Ui.dpi(this, 11f));
        LinearLayout.LayoutParams eblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eblp.topMargin = Ui.dpi(this, 22f);
        emptyGuide.addView(emptyBtnTv, eblp);
        emptyBtnTv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                createNote();
            }
        });
        emptyGuide.setVisibility(View.GONE);

        // 底部批量操作条：全选 / 无损导出 / 复制 / 删除 / 取消
        libBatchBar = new LinearLayout(this);
        libBatchBar.setOrientation(LinearLayout.HORIZONTAL);
        libBatchBar.setGravity(Gravity.CENTER_VERTICAL);
        libBatchBar.setBackground(Ui.glass(this, 22f));
        libBatchBar.setPadding(Ui.dpi(this, 6f), Ui.dpi(this, 4f), Ui.dpi(this, 6f), Ui.dpi(this, 4f));
        libBatchBar.setElevation(14f * d);
        libBatchBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams bblp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bblp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        bblp.bottomMargin = Ui.dpi(this, 22f);
        libraryOverlay.addView(libBatchBar, bblp);
    }

    private TextView libPill(String label, boolean primary, final Runnable onClick) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(13f);
        b.setTypeface(Ui.medium());
        b.setTextColor(primary ? Color.WHITE : Ui.TEXT_MAIN);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dpi(this, 18f), 0, Ui.dpi(this, 18f), 0);
        b.setBackground(primary ? Ui.accent(this)
                : Ui.rrStroke(0x14FFFFFF, 999f * d, 0x33FFFFFF, 1f * d));
        b.setClickable(true);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return b;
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
        List<NoteStore.Meta> all = store.list();
        List<NoteStore.Folder> folders = store.listFolders();
        Set<String> folderIds = new HashSet<>();
        for (NoteStore.Folder f : folders) folderIds.add(f.id);
        // 指向已不存在文件夹的归属视为未分类
        for (NoteStore.Meta m : all) {
            if (m.folder != null && !m.folder.isEmpty() && !folderIds.contains(m.folder)) m.folder = "";
        }
        if (libFolder != null && !libFolder.isEmpty() && !folderIds.contains(libFolder)) libFolder = null;
        List<NoteStore.Meta> list = new ArrayList<>();
        if (libFolder == null) {
            list.addAll(all);
        } else {
            for (NoteStore.Meta m : all) {
                String mf = m.folder == null ? "" : m.folder;
                if (mf.equals(libFolder)) list.add(m);
            }
        }
        final String q = libQuery == null ? "" : libQuery.trim();
        if (!q.isEmpty()) {
            List<NoteStore.Meta> filtered = new ArrayList<>();
            for (NoteStore.Meta m : list) {
                if (store.textMatches(m.id, q)) filtered.add(m);
            }
            list = filtered;
        }
        int sortMode = getSharedPreferences("sujian.ui", MODE_PRIVATE).getInt("lib_sort", 0);
        NoteStore.sortMetas(list, sortMode);
        if (libSelectMode) {
            Set<String> valid = new HashSet<>();
            for (NoteStore.Meta m : list) valid.add(m.id);
            libSel.retainAll(valid);
            if (list.isEmpty()) {
                libSelectMode = false;
                libSel.clear();
            }
        }
        String folderName = null;
        if (libFolder != null && !libFolder.isEmpty()) folderName = folderNameOf(folders, libFolder);
        if (libCount != null) {
            if (libSelectMode) {
                libCount.setText("已选 " + libSel.size() + " / " + list.size() + " 份 · 批量管理");
            } else if (!q.isEmpty()) {
                libCount.setText("搜索「" + q + "」· " + list.size() + " 份匹配 · 标题与文字内容");
            } else if (libFolder == null) {
                libCount.setText(all.size() + " 份手稿" + (folders.isEmpty() ? "" : " · " + folders.size() + " 个文件夹") + " · 本地保存");
            } else {
                libCount.setText("文件夹 · " + (libFolder.isEmpty() ? "未分类" : (folderName != null ? folderName : "未分类"))
                        + " · " + list.size() + " 份手稿");
            }
        }
        if (libTopNormal != null) libTopNormal.setVisibility(libSelectMode ? View.GONE : View.VISIBLE);
        if (libDoneBtn != null) libDoneBtn.setVisibility(libSelectMode ? View.VISIBLE : View.GONE);
        if (libBatchBar != null) libBatchBar.setVisibility(libSelectMode && !list.isEmpty() ? View.VISIBLE : View.GONE);
        if (libScroll != null) libScroll.setPadding(Ui.dpi(this, 24f), Ui.dpi(this, 142f),
                Ui.dpi(this, 24f), libSelectMode ? Ui.dpi(this, 104f) : Ui.dpi(this, 36f));
        if (libSelectMode) rebuildLibBatchBar();
        rebuildLibFolderBar(all, folders);
        grid.removeAllViews();
        if (list.isEmpty()) {
            grid.setVisibility(View.GONE);
            emptyGuide.setVisibility(View.VISIBLE);
            if (!q.isEmpty()) {
                emptyTitleTv.setText("没有匹配「" + q + "」的手稿");
                emptyDescTv.setText("搜索范围：标题 + 识别 / 插入的文字（含隐形文字层）。可以点上方「搜索：… ✕」清除，或先做一次批量识别。");
                emptyBtnTv.setText("新建手稿");
            } else if (libFolder != null && !libFolder.isEmpty()) {
                String nm = folderName == null ? "文件夹" : folderName;
                emptyTitleTv.setText("「" + nm + "」还是空的");
                emptyDescTv.setText("在这里新建的手稿会放进这个文件夹，也可以把别处的手稿移过来。");
                emptyBtnTv.setText("在这里新建");
            } else if (all.isEmpty()) {
                emptyTitleTv.setText("还没有手稿");
                emptyDescTv.setText("落笔即是纸。新建一本手稿，开始你的书写。");
                emptyBtnTv.setText("新建第一本");
            } else {
                emptyTitleTv.setText("未分类里还没有手稿");
                emptyDescTv.setText("其他手稿都在文件夹里；也可以把别处的手稿移到未分类。");
                emptyBtnTv.setText("新建未分类手稿");
            }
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
            grid.addView(makeCard(m, cardW, folders));
        }
    }

    private static String folderNameOf(List<NoteStore.Folder> folders, String id) {
        if (id == null || id.isEmpty() || folders == null) return null;
        for (NoteStore.Folder f : folders) {
            if (id.equals(f.id)) return f.name;
        }
        return null;
    }

    /** 当前文件夹视图下可见的手稿（全选 / 批量操作用）。 */
    private List<NoteStore.Meta> visibleNotes() {
        List<NoteStore.Meta> all = store.list();
        Set<String> ids = new HashSet<>();
        for (NoteStore.Folder f : store.listFolders()) ids.add(f.id);
        List<NoteStore.Meta> out = new ArrayList<>();
        for (NoteStore.Meta m : all) {
            String mf = (m.folder == null || !ids.contains(m.folder)) ? "" : m.folder;
            if (libFolder == null || libFolder.equals(mf)) out.add(m);
        }
        return out;
    }

    /** 当前视图新建 / 导入手稿应落入的文件夹（全部或未分类视图都放未分类）。 */
    private String targetFolderForNew() {
        return (libFolder != null && !libFolder.isEmpty()) ? libFolder : "";
    }

    // ---------- 文件夹筛选条与管理 ----------
    private void rebuildLibFolderBar(List<NoteStore.Meta> all, List<NoteStore.Folder> folders) {
        if (libFolderBar == null) return;
        libFolderBar.removeAllViews();
        final boolean hasQ = libQuery != null && !libQuery.trim().isEmpty();
        libFolderBar.addView(folderChip(hasQ ? ("搜索：" + libQuery.trim() + " ✕") : "搜索", hasQ, new Runnable() {
            @Override
            public void run() {
                if (libQuery != null && !libQuery.trim().isEmpty()) {
                    libQuery = null;
                    refreshLibrary();
                    return;
                }
                showInputDialog("搜索手稿", "", 40, new StrCb() {
                    @Override
                    public void on(String txt) {
                        String t = txt == null ? "" : txt.trim();
                        libQuery = t.isEmpty() ? null : t;
                        refreshLibrary();
                        toast(libQuery == null ? "已清除搜索" : "搜索 · " + libQuery);
                    }
                });
            }
        }, null));
        final int nAll = all.size();
        int nRoot = 0;
        for (NoteStore.Meta m : all) {
            if (m.folder == null || m.folder.isEmpty()) nRoot++;
        }
        libFolderBar.addView(folderChip("全部 " + nAll, libFolder == null, new Runnable() {
            @Override
            public void run() {
                libFolder = null;
                refreshLibrary();
            }
        }, null));
        libFolderBar.addView(folderChip("未分类 " + nRoot, libFolder != null && libFolder.isEmpty(), new Runnable() {
            @Override
            public void run() {
                libFolder = "";
                refreshLibrary();
            }
        }, null));
        for (final NoteStore.Folder f : folders) {
            int cnt = 0;
            for (NoteStore.Meta m : all) {
                if (f.id.equals(m.folder)) cnt++;
            }
            libFolderBar.addView(folderChip(f.name + " " + cnt, f.id.equals(libFolder), new Runnable() {
                @Override
                public void run() {
                    libFolder = f.id;
                    refreshLibrary();
                }
            }, new Runnable() {
                @Override
                public void run() {
                    showFolderActions(f);
                }
            }));
        }
        libFolderBar.addView(folderChip("＋ 文件夹", false, new Runnable() {
            @Override
            public void run() {
                showNewFolderDialog();
            }
        }, null));
        final int sortMode = getSharedPreferences("sujian.ui", MODE_PRIVATE).getInt("lib_sort", 0);
        libFolderBar.addView(folderChip("排序 · " + SORT_LABELS[Math.max(0, Math.min(SORT_LABELS.length - 1, sortMode))], false, new Runnable() {
            @Override
            public void run() {
                int next = (getSharedPreferences("sujian.ui", MODE_PRIVATE).getInt("lib_sort", 0) + 1) % SORT_LABELS.length;
                getSharedPreferences("sujian.ui", MODE_PRIVATE).edit().putInt("lib_sort", next).apply();
                toast("排序 · " + SORT_LABELS[next]);
                refreshLibrary();
            }
        }, null));
        libFolderBar.addView(folderChip("回收站 " + store.trashCount(), false, new Runnable() {
            @Override
            public void run() {
                showTrashDialog();
            }
        }, null));
        libFolderBar.addView(folderChip("批量识别", false, new Runnable() {
            @Override
            public void run() {
                confirmBatchOcr();
            }
        }, null));
    }

    // ---------- 整库批量识别（1.11.0） ----------
    private void confirmBatchOcr() {
        if (store.list().isEmpty()) {
            toast("还没有手稿");
            return;
        }
        showConfirm("批量识别本库", "对手稿库里的全部手写做本地离线识别（不联网）：识别出的行替换成楷体文字，之后就能在库里按文字搜索。手稿多时需要一点时间，识别完自动刷新列表。"
                + (batchOcrRunning ? "\n（当前已有一次批量识别在跑，请等它结束）" : ""), "开始识别", false, new Runnable() {
            @Override
            public void run() {
                runBatchOcr();
            }
        });
    }

    private void runBatchOcr() {
        if (batchOcrRunning) {
            toast("批量识别正在进行…");
            return;
        }
        batchOcrRunning = true;
        toast("批量识别开始（本地离线）…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final BatchOcr.Stats st = BatchOcr.run(MainActivity.this, store, d, BatchOcr.DEFAULT_THR, new BatchOcr.Progress() {
                    @Override
                    public void onProgress(final int done, final int total, final String title) {
                        if (total <= 0 || done >= total) return;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                toast("批量识别 " + (done + 1) + " / " + total + " · " + title);
                            }
                        });
                    }
                });
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        batchOcrRunning = false;
                        refreshLibrary();
                        StringBuilder sb = new StringBuilder("批量识别完成 · 识别 " + st.converted + " / " + st.total + " 份 · 写入 " + st.lines + " 行文字");
                        if (st.failed > 0) sb.append(" · 失败 " + st.failed);
                        toast(sb.toString());
                    }
                });
            }
        }, "sujian-batch-ocr").start();
    }

    // ---------- 回收站 ----------
    private void showTrashDialog() {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final LinearLayout box = panelBox();
        TextView t = text("回收站", 16f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.serifBold());
        box.addView(t);
        List<NoteStore.Meta> tr = store.listTrash();
        TextView sub = text(tr.isEmpty() ? "回收站是空的" : "共 " + tr.size() + " 份 · 点按恢复 · 长按彻底删除", 11f, Ui.TEXT_SUB);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dpi(this, 3f);
        slp.bottomMargin = Ui.dpi(this, 10f);
        box.addView(sub, slp);
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col);
        for (final NoteStore.Meta m : tr) {
            LinearLayout row = itemRow(R.drawable.ic_back, m.title, NoteStore.formatTime(m.updatedAt) + " · " + m.count + " 笔 · 点按恢复", new Runnable() {
                @Override
                public void run() {
                    dl.dismiss();
                    NoteStore.Meta r = store.restoreFromTrash(m.id);
                    refreshLibrary();
                    toast(r == null ? "恢复失败" : "已恢复「" + r.title + "」");
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    dl.dismiss();
                    showConfirm("彻底删除", "「" + m.title + "」将从回收站永久删除，无法恢复。", "彻底删除", true, new Runnable() {
                        @Override
                        public void run() {
                            store.deleteForever(m.id);
                            refreshLibrary();
                            toast("已彻底删除");
                        }
                    });
                    return true;
                }
            });
            col.addView(row);
        }
        if (!tr.isEmpty()) {
            box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, Math.min(300f, 64f * tr.size()))));
            box.addView(actionRow(R.drawable.ic_trash, 0xFFE0563F, "清空回收站", new Runnable() {
                @Override
                public void run() {
                    dl.dismiss();
                    showConfirm("清空回收站", "回收站里的 " + store.trashCount() + " 份手稿将被永久删除，无法恢复。", "清空", true, new Runnable() {
                        @Override
                        public void run() {
                            store.emptyTrash();
                            refreshLibrary();
                            toast("回收站已清空");
                        }
                    });
                }
            }));
        }
        box.addView(actionRow(R.drawable.ic_close, Ui.TEXT_SUB, "关闭", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
            }
        }));
        presentPanel(dl, box, 320f);
    }

    private TextView folderChip(String label, boolean selected, final Runnable onClick, final Runnable onLongClick) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(12f);
        b.setTypeface(Ui.medium());
        b.setTextColor(selected ? Color.WHITE : Ui.TEXT_MAIN);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMaxWidth(Ui.dpi(this, 150f));
        b.setPadding(Ui.dpi(this, 13f), 0, Ui.dpi(this, 13f), 0);
        b.setBackground(selected ? Ui.accent(this)
                : Ui.rrStroke(0x14FFFFFF, 999f * d, 0x33FFFFFF, 1f * d));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(this, 30f));
        lp.rightMargin = Ui.dpi(this, 8f);
        b.setLayoutParams(lp);
        b.setClickable(true);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        if (onLongClick != null) {
            b.setLongClickable(true);
            b.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    onLongClick.run();
                    return true;
                }
            });
        }
        return b;
    }

    private void showNewFolderDialog() {
        showInputDialog("新建文件夹", "", NoteStore.MAX_FOLDER, new StrCb() {
            @Override
            public void on(String s) {
                NoteStore.Folder f = store.createFolder(s);
                libFolder = f.id;
                refreshLibrary();
                toast("已新建文件夹「" + f.name + "」");
            }
        });
    }

    private void showRenameFolderDialog(final NoteStore.Folder f) {
        showInputDialog("重命名文件夹", f.name, NoteStore.MAX_FOLDER, new StrCb() {
            @Override
            public void on(String s) {
                NoteStore.Folder r = store.renameFolder(f.id, s);
                refreshLibrary();
                toast("已重命名为「" + (r != null ? r.name : s) + "」");
            }
        });
    }

    private void showFolderActions(final NoteStore.Folder f) {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView t = text(f.name, 16f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.serifBold());
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(t);
        final int cnt = countInFolder(f.id);
        TextView sub = text(cnt + " 份手稿 · 长按文件夹标签可再次管理", 11f, Ui.TEXT_SUB);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dpi(this, 3f);
        slp.bottomMargin = Ui.dpi(this, 10f);
        box.addView(sub, slp);
        box.addView(actionRow(R.drawable.ic_folder, 0xFFF6F1E6, "打开此文件夹", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                libFolder = f.id;
                refreshLibrary();
            }
        }));
        box.addView(actionRow(R.drawable.ic_pen, 0xFFF6F1E6, "重命名", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                showRenameFolderDialog(f);
            }
        }));
        box.addView(actionRow(R.drawable.ic_trash, 0xFFE0563F, "删除文件夹", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                showConfirm("删除文件夹", "「" + f.name + "」将被删除"
                        + (cnt > 0 ? "，里面的 " + cnt + " 份手稿会保留并移到「未分类」。" : "。"), "删除", true, new Runnable() {
                    @Override
                    public void run() {
                        store.deleteFolder(f.id);
                        if (f.id.equals(libFolder)) libFolder = null;
                        refreshLibrary();
                        toast("已删除文件夹「" + f.name + "」");
                    }
                });
            }
        }));
        presentPanel(dl, box, 300f);
    }

    private int countInFolder(String folderId) {
        int n = 0;
        for (NoteStore.Meta m : store.list()) {
            if (folderId != null && folderId.equals(m.folder)) n++;
        }
        return n;
    }

    /** 移动到文件夹选择面板：未分类 + 各文件夹 + 新建文件夹（点选即移动）。 */
    private void showMovePicker(final List<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView t = text(ids.size() > 1 ? "移动 " + ids.size() + " 份手稿" : "移动到文件夹", 16f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.serifBold());
        box.addView(t);
        String cur = "";
        if (ids.size() == 1) {
            NoteStore.NoteData nd = store.read(ids.get(0));
            if (nd != null && nd.folder != null) cur = nd.folder;
        }
        final String curFolder = cur;
        final List<NoteStore.Folder> folders = store.listFolders();
        TextView sub = text("选择目标文件夹（点选即移动）", 11f, Ui.TEXT_SUB);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dpi(this, 3f);
        slp.bottomMargin = Ui.dpi(this, 8f);
        box.addView(sub, slp);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int rows = folders.size() + 2;
        int hDp = (int) Math.min(300f, rows * 44f + 6f);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, hDp)));

        list.addView(moveRow("未分类（根目录）", curFolder.isEmpty(), new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                doMoveNotes(ids, "", "未分类");
            }
        }));
        for (final NoteStore.Folder f : folders) {
            list.addView(moveRow(f.name, f.id.equals(curFolder), new Runnable() {
                @Override
                public void run() {
                    dl.dismiss();
                    doMoveNotes(ids, f.id, "「" + f.name + "」");
                }
            }));
        }
        list.addView(moveRow("＋ 新建文件夹…", false, new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                showInputDialog("新建文件夹", "", NoteStore.MAX_FOLDER, new StrCb() {
                    @Override
                    public void on(String s) {
                        NoteStore.Folder f = store.createFolder(s);
                        doMoveNotes(ids, f.id, "「" + f.name + "」");
                    }
                });
            }
        }));
        presentPanel(dl, box, 330f);
    }

    private LinearLayout moveRow(String label, boolean current, final Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dpi(this, 11f), 0, Ui.dpi(this, 11f));
        ImageView iv = iconView(current ? R.drawable.ic_check : R.drawable.ic_folder,
                current ? 0xFFF06A4A : 0xFFCFC9BD, 16f);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(this, 16f), Ui.dpi(this, 16f));
        ilp.rightMargin = Ui.dpi(this, 10f);
        row.addView(iv, ilp);
        TextView tv = text(label, 13.5f, current ? 0xFFF6F1E6 : 0xFFCFC9BD);
        tv.setMaxLines(1);
        tv.setEllipsize(TextUtils.TruncateAt.END);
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

    private void doMoveNotes(List<String> ids, String folderId, String targetLabel) {
        int n = store.moveNotes(ids, folderId);
        if (libSelectMode) {
            libSelectMode = false;
            libSel.clear();
        }
        refreshLibrary();
        if (n > 0) toast("已移动 " + n + " 份手稿到" + targetLabel);
        else toast("手稿已经在该文件夹里");
    }

    // =====================================================================
    //  手稿库批量管理
    // =====================================================================
    private void enterLibSelect(String initialId) {
        libSelectMode = true;
        libSel.clear();
        if (initialId != null) libSel.add(initialId);
        refreshLibrary();
    }

    private void exitLibSelect() {
        if (!libSelectMode) return;
        libSelectMode = false;
        libSel.clear();
        refreshLibrary();
    }

    private void toggleLibSelected(String id) {
        if (libSel.contains(id)) libSel.remove(id);
        else libSel.add(id);
        refreshLibrary();
    }

    private void rebuildLibBatchBar() {
        if (libBatchBar == null) return;
        libBatchBar.removeAllViews();
        final List<NoteStore.Meta> list = visibleNotes();
        final boolean all = !list.isEmpty() && libSel.size() >= list.size();
        libBatchBar.addView(selAction(R.drawable.ic_check, all ? "取消全选" : "全选", new Runnable() {
            @Override
            public void run() {
                if (all) {
                    libSel.clear();
                } else {
                    for (NoteStore.Meta m : list) libSel.add(m.id);
                }
                refreshLibrary();
            }
        }));
        libBatchBar.addView(selDivider());
        libBatchBar.addView(selAction(R.drawable.ic_download, "导出…", new Runnable() {
            @Override
            public void run() {
                batchExportSelected();
            }
        }));
        libBatchBar.addView(selAction(R.drawable.ic_copy, "复制", new Runnable() {
            @Override
            public void run() {
                batchDuplicateSelected();
            }
        }));
        libBatchBar.addView(selAction(R.drawable.ic_folder, "移动", new Runnable() {
            @Override
            public void run() {
                batchMoveSelected();
            }
        }));
        libBatchBar.addView(selAction(R.drawable.ic_trash, "删除", new Runnable() {
            @Override
            public void run() {
                batchDeleteSelected();
            }
        }));
        libBatchBar.addView(selDivider());
        libBatchBar.addView(selAction(R.drawable.ic_close, "取消", new Runnable() {
            @Override
            public void run() {
                exitLibSelect();
            }
        }));
    }

    private void batchDuplicateSelected() {
        if (libSel.isEmpty()) {
            toast("请先选择手稿");
            return;
        }
        ArrayList<String> ids = new ArrayList<>(libSel);
        int n = 0;
        for (String id : ids) {
            if (store.duplicate(id) != null) n++;
        }
        libSelectMode = false;
        libSel.clear();
        refreshLibrary();
        toast(n > 0 ? "已批量复制 " + n + " 份手稿" : "复制失败");
    }

    private void batchMoveSelected() {
        if (libSel.isEmpty()) {
            toast("请先选择手稿");
            return;
        }
        showMovePicker(new ArrayList<>(libSel));
    }

    private void batchDeleteSelected() {
        if (libSel.isEmpty()) {
            toast("请先选择手稿");
            return;
        }
        final ArrayList<String> ids = new ArrayList<>(libSel);
        final int n = ids.size();
        showConfirm("批量删除手稿", "选中的 " + n + " 份手稿将被永久删除，无法恢复。", "删除", true, new Runnable() {
            @Override
            public void run() {
                for (String id : ids) store.delete(id);
                libSelectMode = false;
                libSel.clear();
                refreshLibrary();
                toast("已批量删除 " + n + " 份手稿");
            }
        });
    }

    private void batchExportSelected() {
        if (libSel.isEmpty()) {
            toast("请先选择手稿");
            return;
        }
        showExportPicker(MODE_BATCH, null, new ArrayList<>(libSel));
    }

    private View makeCard(final NoteStore.Meta m, int cardWpx, List<NoteStore.Folder> folders) {
        final boolean selected = libSelectMode && libSel.contains(m.id);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setLayoutParams(new ViewGroup.LayoutParams(cardWpx, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setBackground(selected
                ? Ui.grad(0xFFFFFDF8, 0xFFFFE8E1, 18f * d, 0xFFF06A4A, 2.4f * d)
                : Ui.grad(0xFFFFFDF8, 0xFFF0EADE, 18f * d, 0x1F1F1E1B, 1f * d));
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
                if (libSelectMode) toggleLibSelected(m.id);
                else showCardActions(m);
            }
        });
        if (libSelectMode) {
            more.setVisibility(View.GONE);
            FrameLayout badge = new FrameLayout(this);
            if (selected) {
                badge.setBackground(Ui.accent(this));
                ImageView ck = new ImageView(this);
                ck.setImageDrawable(Ui.icon(this, R.drawable.ic_check, Color.WHITE));
                badge.addView(ck, new FrameLayout.LayoutParams(Ui.dpi(this, 15f), Ui.dpi(this, 15f), Gravity.CENTER));
            } else {
                badge.setBackground(Ui.oval(0x661F1E1B, 0xCCFFFFFF, 1.5f * d));
            }
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dpi(this, 26f), Ui.dpi(this, 26f), Gravity.TOP | Gravity.START);
            blp.topMargin = Ui.dpi(this, 8f);
            blp.leftMargin = Ui.dpi(this, 8f);
            thumb.addView(badge, blp);
        }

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
        String loc = "";
        if (libFolder == null && m.folder != null && !m.folder.isEmpty()) {
            String fn = folderNameOf(folders, m.folder);
            if (fn != null) loc = " · " + fn;
        }
        st.setText((m.pinned ? "置顶 · " : "") + NoteStore.formatTime(m.updatedAt) + " · " + m.count + " 笔" + loc);
        st.setTextSize(11.5f);
        st.setMaxLines(1);
        st.setEllipsize(TextUtils.TruncateAt.END);
        st.setTextColor(0xFF7A7366);
        st.setPadding(Ui.dpi(this, 12f), Ui.dpi(this, 3f), Ui.dpi(this, 12f), Ui.dpi(this, 12f));
        card.addView(st);

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (libSelectMode) toggleLibSelected(m.id);
                else openEditor(m.id);
            }
        });
        card.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                if (libSelectMode) toggleLibSelected(m.id);
                else enterLibSelect(m.id);
                return true;
            }
        });
        return card;
    }

    private void createNote() {
        NoteStore.Meta m = store.create(d, targetFolderForNew());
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

        final Runnable pinRun = new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                store.setPinned(m.id, !m.pinned);
                refreshLibrary();
                toast(m.pinned ? "已取消置顶" : "已置顶「" + m.title + "」");
            }
        };
        // 注意：m.pinned 是打开面板时的状态，handler 里按旧值取反
        box.addView(actionRow(R.drawable.ic_leaf, m.pinned ? 0xFFF06A4A : 0xFFF6F1E6, m.pinned ? "取消置顶" : "置顶 / 星标", pinRun));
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
        box.addView(actionRow(R.drawable.ic_folder, 0xFFF6F1E6, "移动到文件夹…", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                showMovePicker(Collections.singletonList(m.id));
            }
        }));
        box.addView(actionRow(R.drawable.ic_download, 0xFFF6F1E6, "导出…", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                showExportPicker(MODE_NOTE, m.id, null);
            }
        }));
        box.addView(actionRow(R.drawable.ic_share, 0xFFF6F1E6, "分享到微信…", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
                showSharePicker(m.id);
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
        showConfirm("删除手稿", "「" + m.title + "」将移入回收站，可在手稿库「回收站」里恢复。", "移入回收站", true, new Runnable() {
            @Override
            public void run() {
                store.delete(m.id);
                refreshLibrary();
                toast("已移入回收站 · 可恢复");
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
        closeToolPopup(false);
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
        closeToolPopup(false);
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

        // 工具二级菜单的透明遮罩：放在最底层，点空白处关闭，不影响顶栏/工具坞/弹层本身
        toolPopupScrim = new View(this);
        toolPopupScrim.setBackgroundColor(0x1A000000);
        toolPopupScrim.setClickable(true);
        toolPopupScrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeToolPopup(false);
            }
        });
        toolPopupScrim.setVisibility(View.GONE);
        chrome.addView(toolPopupScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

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
        dlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        dlp.topMargin = Ui.dpi(this, 10f);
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

        // ---------- 选区快捷操作条（跟随选区包围盒，出现在选区旁） ----------
        selBar = new LinearLayout(this);
        selBar.setOrientation(LinearLayout.HORIZONTAL);
        selBar.setGravity(Gravity.CENTER_VERTICAL);
        selBar.setBackground(Ui.glass(this, 22f));
        selBar.setPadding(Ui.dpi(this, 6f), Ui.dpi(this, 4f), Ui.dpi(this, 6f), Ui.dpi(this, 4f));
        selBar.setElevation(12f * d);
        selBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams sblp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.gravity = Gravity.TOP | Gravity.START;
        chrome.addView(selBar, sblp);

        // ---------- 工具二级菜单（紧贴顶部工具坞下方，屏幕最上方） ----------
        toolPopupBox = new LinearLayout(this);
        toolPopupBox.setOrientation(LinearLayout.VERTICAL);
        toolPopupBox.setBackground(Ui.glass(this, 18f));
        toolPopupBox.setPadding(Ui.dpi(this, 14f), Ui.dpi(this, 10f), Ui.dpi(this, 14f), Ui.dpi(this, 12f));
        toolPopupBox.setElevation(12f * d);
        FrameLayout.LayoutParams tplp = new FrameLayout.LayoutParams(Ui.dpi(this, popupWidthDp()), ViewGroup.LayoutParams.WRAP_CONTENT);
        tplp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        tplp.topMargin = Ui.dpi(this, 66f);
        chrome.addView(toolPopupBox, tplp);
        toolPopupBox.setVisibility(View.GONE);
    }

    // =====================================================================
    //  选区快捷操作条：预设改色 / 复制 / 删除 / 取消
    // =====================================================================
    private void rebuildSelBar() {
        if (selBar == null || nv == null) return;
        selBar.removeAllViews();
        if (nv.selectedCount() <= 0) return;
        boolean hasPen = nv.selectionHasPen();
        boolean hasHl = nv.selectionHasHl();
        if (hasPen) {
            for (final String hex : Ink.PEN_COLORS) {
                selBar.addView(miniSwatch(hex, new Runnable() {
                    @Override
                    public void run() {
                        nv.recolorSelection(hex, true, false);
                    }
                }));
            }
            final String pc = nv.getPenCustom();
            if (pc != null && !pc.isEmpty()) {
                selBar.addView(miniSwatch(pc, new Runnable() {
                    @Override
                    public void run() {
                        nv.recolorSelection(pc, true, false);
                    }
                }));
            }
        }
        if (hasHl) {
            if (hasPen) selBar.addView(selDivider());
            for (final String hex : Ink.HL_COLORS) {
                selBar.addView(miniSwatch(hex, new Runnable() {
                    @Override
                    public void run() {
                        nv.recolorSelection(hex, false, true);
                    }
                }));
            }
            final String hc = nv.getHlCustom();
            if (hc != null && !hc.isEmpty()) {
                selBar.addView(miniSwatch(hc, new Runnable() {
                    @Override
                    public void run() {
                        nv.recolorSelection(hc, false, true);
                    }
                }));
            }
        }
        if (nv.selectionHasText()) {
            selBar.addView(selDivider());
            selBar.addView(selAction(R.drawable.ic_pen, "编辑文字", new Runnable() {
                @Override
                public void run() {
                    nv.emitEditSelectedText();
                }
            }));
        }
        selBar.addView(selDivider());
        selBar.addView(selAction(R.drawable.ic_copy, "复制", new Runnable() {
            @Override
            public void run() {
                nv.duplicateSelection();
            }
        }));
        selBar.addView(selAction(R.drawable.ic_fit, "旋转", new Runnable() {
            @Override
            public void run() {
                nv.rotateSelectionBy(15f);
            }
        }));
        selBar.addView(selAction(R.drawable.ic_trash, "删除", new Runnable() {
            @Override
            public void run() {
                nv.deleteSelection();
            }
        }));
        selBar.addView(iconButton(R.drawable.ic_close, Ui.TEXT_SUB, 30f, 15f, new Runnable() {
            @Override
            public void run() {
                nv.clearSelection();
            }
        }));
    }

    private View miniSwatch(final String hex, final Runnable onClick) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(this, 30f), Ui.dpi(this, 36f)));
        View dot = new View(this);
        int c = Ink.parseColor(hex) | 0xFF000000;
        dot.setBackground(Ui.oval(c, 0x66FFFFFF, 1.2f * d));
        wrap.addView(dot, new FrameLayout.LayoutParams(Ui.dpi(this, 20f), Ui.dpi(this, 20f), Gravity.CENTER));
        wrap.setClickable(true);
        wrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return wrap;
    }

    private View selDivider() {
        View v = new View(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dpi(this, 1f), Ui.dpi(this, 20f));
        lp.leftMargin = Ui.dpi(this, 4f);
        lp.rightMargin = Ui.dpi(this, 4f);
        v.setLayoutParams(lp);
        v.setBackgroundColor(0x33FFFFFF);
        return v;
    }

    private View selAction(int iconRes, String label, final Runnable onClick) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(Ui.dpi(this, 6f), 0, Ui.dpi(this, 8f), 0);
        ImageView iv = iconView(iconRes, Ui.TEXT_MAIN, 16f);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(this, 16f), Ui.dpi(this, 16f));
        ilp.rightMargin = Ui.dpi(this, 4f);
        item.addView(iv, ilp);
        TextView tv = text(label, 11.5f, Ui.TEXT_MAIN);
        tv.setTypeface(Ui.medium());
        item.addView(tv);
        item.setClickable(true);
        item.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onClick.run();
            }
        });
        return item;
    }

    /** 每 50ms 跟随选区包围盒重排快捷条；无选区/隐藏界面时自动隐藏并停表。 */
    private void updateSelectionBar() {
        if (selBar == null || nv == null) return;
        ui.removeCallbacks(selBarTick);
        if (!inEditor || hiddenMode || toolPopupOpen || nv.selectedCount() <= 0 || !nv.selScreenRect(selRectScratch)) {
            if (selBar.getVisibility() == View.VISIBLE) selBar.setVisibility(View.GONE);
            return;
        }
        int rw = root.getWidth(), rh = root.getHeight();
        if (rw <= 0 || rh <= 0) {
            ui.postDelayed(selBarTick, 60L);
            return;
        }
        float l = selRectScratch[0], t = selRectScratch[1], r = selRectScratch[2], b = selRectScratch[3];
        if (r < 0 || l > rw || b < 0 || t > rh) {
            if (selBar.getVisibility() == View.VISIBLE) selBar.setVisibility(View.GONE);
            return;
        }
        if (selBar.getVisibility() != View.VISIBLE) {
            rebuildSelBar();
            selBar.setVisibility(View.VISIBLE);
        }
        int bw = selBar.getMeasuredWidth(), bh = selBar.getMeasuredHeight();
        if (bw <= 0 || bh <= 0) {
            int ws = View.MeasureSpec.makeMeasureSpec(rw, View.MeasureSpec.AT_MOST);
            int hs = View.MeasureSpec.makeMeasureSpec(rh, View.MeasureSpec.AT_MOST);
            selBar.measure(ws, hs);
            bw = selBar.getMeasuredWidth();
            bh = selBar.getMeasuredHeight();
        }
        if (bw <= 0 || bh <= 0) {
            ui.postDelayed(selBarTick, 60L);
            return;
        }
        int margin = Ui.dpi(this, 12f);
        int safeTop = Ui.dpi(this, 60f);
        int gap = Ui.dpi(this, 10f);
        int left = Math.round((l + r) * 0.5f - bw * 0.5f);
        if (left < margin) left = margin;
        if (left > rw - bw - margin) left = rw - bw - margin;
        if (left < 0) left = 0;
        int top = Math.round(t) - bh - gap;
        if (top < safeTop) top = Math.round(b) + gap;
        if (top < safeTop) top = safeTop;
        if (top > rh - bh - margin) top = rh - bh - margin;
        if (top < 0) top = 0;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) selBar.getLayoutParams();
        if (lp.leftMargin != left || lp.topMargin != top) {
            lp.leftMargin = left;
            lp.topMargin = top;
            selBar.setLayoutParams(lp);
        }
        ui.postDelayed(selBarTick, 50L);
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

        // 按键 KEY（任意到达 Activity 的 KeyEvent）
        LinearLayout rk = new LinearLayout(this);
        rk.setOrientation(LinearLayout.HORIZONTAL);
        rk.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rklp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rklp.topMargin = Ui.dpi(this, 8f);
        hudPanel.addView(rk, rklp);
        TextView lk = text("按键 KEY", 9.5f, Ui.TEXT_SUB);
        lk.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rk.addView(lk);
        hudKeyTv = text("—", 10.5f, Ui.TEXT_MAIN);
        hudKeyTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        hudKeyTv.setGravity(Gravity.END);
        hudKeyTv.setMaxLines(1);
        hudKeyTv.setEllipsize(TextUtils.TruncateAt.END);
        hudKeyTv.setMaxWidth(Ui.dpi(this, 126f));
        rk.addView(hudKeyTv);
        hudKeySubTv = text("共 0 次", 8.5f, 0xFF8A857A);
        LinearLayout.LayoutParams kslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kslp.topMargin = Ui.dpi(this, 1f);
        hudPanel.addView(hudKeySubTv, kslp);

        // 侧键 BTN（MotionEvent buttonState / hover 按键 / 笔橡皮）
        LinearLayout rb = new LinearLayout(this);
        rb.setOrientation(LinearLayout.HORIZONTAL);
        rb.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.topMargin = Ui.dpi(this, 6f);
        hudPanel.addView(rb, rblp);
        TextView lb = text("侧键 BTN", 9.5f, Ui.TEXT_SUB);
        lb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rb.addView(lb);
        hudBtnTv = text("—", 10.5f, Ui.TEXT_MAIN);
        hudBtnTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        hudBtnTv.setGravity(Gravity.END);
        hudBtnTv.setMaxLines(1);
        hudBtnTv.setEllipsize(TextUtils.TruncateAt.END);
        hudBtnTv.setMaxWidth(Ui.dpi(this, 126f));
        rb.addView(hudBtnTv);
        hudBtnSubTv = text("共 0 次", 8.5f, 0xFF8A857A);
        LinearLayout.LayoutParams bslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bslp.topMargin = Ui.dpi(this, 1f);
        hudPanel.addView(hudBtnSubTv, bslp);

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

        // 识别 OCR（笔侧键识别转换的过程：单击侧键 → 渲染 → 识别中 → 识别文字 / 拼写纠正 / 替换结果）
        View ocrDiv = new View(this);
        ocrDiv.setBackgroundColor(0x281F1E1B);
        LinearLayout.LayoutParams ocrDlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dpi(this, 1f)));
        ocrDlp.topMargin = Ui.dpi(this, 8f);
        hudPanel.addView(ocrDiv, ocrDlp);

        LinearLayout ro = new LinearLayout(this);
        ro.setOrientation(LinearLayout.HORIZONTAL);
        ro.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rolp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rolp.topMargin = Ui.dpi(this, 8f);
        hudPanel.addView(ro, rolp);
        TextView lo = text("识别 OCR", 9.5f, Ui.TEXT_SUB);
        lo.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ro.addView(lo);
        hudOcrStageTv = text("待机", 10f, Ui.TEXT_MAIN);
        hudOcrStageTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        hudOcrStageTv.setGravity(Gravity.END);
        hudOcrStageTv.setMaxLines(1);
        hudOcrStageTv.setEllipsize(TextUtils.TruncateAt.END);
        hudOcrStageTv.setMaxWidth(Ui.dpi(this, 130f));
        ro.addView(hudOcrStageTv);

        hudOcrInfoTv = text("单击笔侧键 → 只识别刚写的字", 8.5f, 0xFF8A857A);
        hudOcrInfoTv.setMaxLines(2);
        hudOcrInfoTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams oilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        oilp.topMargin = Ui.dpi(this, 2f);
        hudPanel.addView(hudOcrInfoTv, oilp);

        hudOcrTextTv = text("", 9f, Ui.TEXT_MAIN);
        hudOcrTextTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        hudOcrTextTv.setMaxLines(2);
        hudOcrTextTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams otlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        otlp.topMargin = Ui.dpi(this, 3f);
        hudPanel.addView(hudOcrTextTv, otlp);
        hudOcrTextTv.setVisibility(View.GONE);

        hudOcrFixTv = text("", 8.5f, Ui.ACCENT);
        hudOcrFixTv.setMaxLines(1);
        hudOcrFixTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams oflp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        oflp.topMargin = Ui.dpi(this, 2f);
        hudPanel.addView(hudOcrFixTv, oflp);
        hudOcrFixTv.setVisibility(View.GONE);

        hudOcrTraceTv = text("", 8f, 0xFF8A857A);
        hudOcrTraceTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        hudOcrTraceTv.setMaxLines(5);
        hudOcrTraceTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams otlp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        otlp2.topMargin = Ui.dpi(this, 3f);
        hudPanel.addView(hudOcrTraceTv, otlp2);
        hudOcrTraceTv.setVisibility(View.GONE);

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
        int tool = nv.getDockTool();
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
        boolean show = inEditor && !hiddenMode && !toolPopupOpen && nv.isHudVisible();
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
        updateSelectionBar();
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
        if (hudKeyTv != null) {
            hudKeyTv.setText(nv.hudKeySig);
            hudKeySubTv.setText("共 " + nv.hudKeyCount + " 次 · keyCode↓/↑");
            hudBtnTv.setText(nv.hudBtnSig);
            hudBtnSubTv.setText("共 " + nv.hudBtnCount + " 次 · bs/tt");
        }
        updateHudOcr();
    }

    /** 压感监视面板「识别 OCR」区块：待机 / 识别中 / 最近一次的文字、拼写纠正与耗时。 */
    private void updateHudOcr() {
        if (hudOcrStageTv == null || nv == null) return;
        long due = nv.hudOcrDueAt;
        String stage;
        boolean waiting = due > 0;
        if (waiting) {
            long left = due - SystemClock.uptimeMillis();
            if (left < 0) left = 0;
            stage = "等待 " + String.format(Locale.US, "%.2fs", left / 1000f);
        } else {
            stage = nv.hudOcrStage;
        }
        String info = nv.hudOcrInfo;
        String text = nv.hudOcrText;
        String fix = nv.hudOcrFix;
        String trace = nv.hudOcrTrace;
        int cnt = nv.hudOcrCount;
        // 每 50ms 刷一次，内容没变就不动 TextView，省得反复 requestLayout
        String cacheKey = stage + "|" + info + "|" + text + "|" + fix + "|" + trace + "|" + (cnt > 0 ? 1 : 0);
        if (cacheKey.equals(hudOcrCache)) return;
        hudOcrCache = cacheKey;
        hudOcrStageTv.setText(stage);
        boolean hot = waiting || "识别中".equals(stage) || "等待引擎".equals(stage);
        boolean fail = "出错".equals(stage) || "未识别".equals(stage) || "跳过".equals(stage) || "低置信".equals(stage);
        hudOcrStageTv.setTextColor(hot ? Ui.ACCENT : (fail ? 0xFF9A958A : Ui.TEXT_MAIN));
        hudOcrInfoTv.setText(info);
        if (text == null || text.isEmpty()) {
            hudOcrTextTv.setVisibility(View.GONE);
        } else {
            hudOcrTextTv.setVisibility(View.VISIBLE);
            hudOcrTextTv.setText("→ " + text);
        }
        if (fix == null || fix.isEmpty()) {
            hudOcrFixTv.setVisibility(View.GONE);
        } else {
            hudOcrFixTv.setVisibility(View.VISIBLE);
            hudOcrFixTv.setText("拼写 " + fix);
        }
        if (trace == null || trace.isEmpty()) {
            hudOcrTraceTv.setVisibility(View.GONE);
        } else {
            hudOcrTraceTv.setVisibility(View.VISIBLE);
            hudOcrTraceTv.setText(trace);
        }
    }

    // =====================================================================
    //  工具坞 / 工具二级菜单
    // =====================================================================
    private void selectTool(int t) {
        if (nv.getTool() != t) nv.setTool(t);
        updateDock();
        if (toolPopupOpen) {
            toolPopupFor = t;
            rebuildToolPopup();
        }
        if (menuOpen) rebuildMenu();
    }

    private void onToolClick(int t) {
        if (nv.getTool() != t) {
            // 第一次点击：直接切换为该功能，不弹二级菜单
            if (toolPopupOpen) closeToolPopup(false);
            nv.setTool(t);
            updateDock();
            if (menuOpen) rebuildMenu();
            return;
        }
        // 再次点击当前已选中的工具键：展开 / 收起二级菜单
        if (toolPopupOpen && toolPopupFor == t) {
            closeToolPopup(false);
        } else {
            openToolPopup(t);
        }
    }

    private void openToolPopup(int tool) {
        if (!inEditor || hiddenMode || toolPopupBox == null) return;
        toolPopupFor = tool;
        toolPopupOpen = true;
        rebuildToolPopup();
        toolPopupScrim.setVisibility(View.VISIBLE);
        toolPopupBox.animate().cancel();
        toolPopupBox.setVisibility(View.VISIBLE);
        toolPopupBox.setAlpha(0f);
        toolPopupBox.setTranslationY(-Ui.dp(this, 8f));
        toolPopupBox.animate().alpha(1f).translationY(0f).setDuration(140L).start();
        // 弹层打开时让出顶部空间：暂时隐藏压感 HUD 与选区快捷条，避免竖屏下互相遮挡
        updateHudVisibility();
        updateSelectionBar();
    }

    private void closeToolPopup(boolean animate) {
        if (!toolPopupOpen || toolPopupBox == null) {
            toolPopupOpen = false;
            toolPopupFor = -1;
            return;
        }
        toolPopupOpen = false;
        toolPopupFor = -1;
        toolPopupBox.animate().cancel();
        toolPopupScrim.setVisibility(View.GONE);
        if (animate) {
            toolPopupBox.animate().alpha(0f).translationY(-Ui.dp(this, 6f)).setDuration(110L)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (!toolPopupOpen) toolPopupBox.setVisibility(View.GONE);
                        }
                    }).start();
        } else {
            if (toolPopupBox.getAnimation() != null) toolPopupBox.clearAnimation();
            toolPopupBox.setVisibility(View.GONE);
        }
        updateHudVisibility();
        updateSelectionBar();
    }

    /** 弹层内任一设置变化后：刷新工具坞高亮、弹层内容与（若打开的）主菜单。 */
    private void toolPopupChanged() {
        updateDock();
        if (toolPopupOpen) rebuildToolPopup();
        if (menuOpen) rebuildMenu();
    }

    private void rebuildToolPopup() {
        if (toolPopupBox == null || !toolPopupOpen) return;
        toolPopupBox.removeAllViews();
        final int tool = toolPopupFor;
        if (tool < 0 || tool > 3) return;

        // 标题行
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        ImageView hi = iconView(TOOL_RES[tool], Ui.ACCENT, 18f);
        LinearLayout.LayoutParams hilp = new LinearLayout.LayoutParams(Ui.dpi(this, 18f), Ui.dpi(this, 18f));
        hilp.rightMargin = Ui.dpi(this, 8f);
        hdr.addView(hi, hilp);
        TextView ht = text(TOOL_LABEL[tool] + " · 设置", 14f, Ui.TEXT_MAIN);
        ht.setTypeface(Ui.serifBold());
        ht.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdr.addView(ht);
        hdr.addView(iconButton(R.drawable.ic_close, Ui.TEXT_MAIN, 26f, 15f, new Runnable() {
            @Override
            public void run() {
                closeToolPopup(false);
            }
        }));
        toolPopupBox.addView(hdr);

        if (tool == TOOL_PEN || tool == TOOL_HL) {
            final boolean penTool = tool == TOOL_PEN;
            toolPopupBox.addView(sectionLabel("颜色"));
            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dpi(this, 2f), Ui.dpi(this, 8f), Ui.dpi(this, 2f));
            final String cur = penTool ? nv.getPenColor() : nv.getHlColor();
            addColorPalette(row, penTool, cur, true, 28f, 23f, new ColorApply() {
                @Override
                public void apply(String hex, boolean custom) {
                    if (penTool) nv.setPenColor(hex, custom);
                    else nv.setHlColor(hex, custom);
                    toolPopupChanged();
                }
            });
            hsv.addView(row, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            toolPopupBox.addView(hsv);
            LinearLayout recRow = recentColorsRow(penTool, true);
            if (recRow != null) toolPopupBox.addView(recRow);

            toolPopupBox.addView(sectionLabel("粗细"));
            LinearLayout row2 = new LinearLayout(this);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            row2.setGravity(Gravity.CENTER_VERTICAL);
            final boolean customW0 = penTool ? nv.isPenWidthCustom() : nv.isHlWidthCustom();
            final int curSize = customW0 ? -1 : (penTool ? nv.getPenSize() : nv.getHlSize());
            float[] ws = penTool ? Ink.PEN_W : Ink.HL_W;
            for (int i = 0; i < 3; i++) {
                final int si = i;
                boolean sel = curSize == i;
                FrameLayout b = new FrameLayout(this);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dpi(this, 44f), Ui.dpi(this, 44f));
                if (i > 0) blp.leftMargin = Ui.dpi(this, 8f);
                b.setLayoutParams(blp);
                b.setBackground(sel ? Ui.oval(0x26F06A4A, Ui.ACCENT, 1.5f * d) : Ui.oval(0x14FFFFFF, 0x33FFFFFF, 1f * d));
                float dia = penTool ? (4f + ws[i] * 2.1f) : (ws[i] * 0.7f);
                if (dia > 26f) dia = 26f;
                View dot = new View(this);
                dot.setBackground(Ui.oval(0xFFF6F1E6, 0, 0));
                b.addView(dot, new FrameLayout.LayoutParams(Ui.dpi(this, dia), Ui.dpi(this, dia), Gravity.CENTER));
                b.setClickable(true);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (penTool) nv.setPenSize(si);
                        else nv.setHlSize(si);
                        toolPopupChanged();
                    }
                });
                row2.addView(b);
            }
            toolPopupBox.addView(row2);
            toolPopupBox.addView(widthSliderRow(penTool));

            if (penTool) {
                LinearLayout seg = segmented(new String[]{"笔锋 · 开", "笔锋 · 关"}, nv.isPenTaper() ? 0 : 1, new IntCb() {
                    @Override
                    public void on(int idx) {
                        nv.setPenTaper(idx == 0);
                        toolPopupChanged();
                    }
                });
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.topMargin = Ui.dpi(this, 10f);
                toolPopupBox.addView(seg, slp);
                LinearLayout pencilSeg = segmented(new String[]{"铅笔纹理 · 开", "铅笔纹理 · 关"}, nv.isPenPencil() ? 0 : 1, new IntCb() {
                    @Override
                    public void on(int idx) {
                        nv.setPenPencil(idx == 0);
                        toast(idx == 0 ? "铅笔纹理 · 开：颗粒质感，压感与笔锋照常" : "铅笔纹理 · 关");
                        toolPopupChanged();
                    }
                });
                LinearLayout.LayoutParams pnlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pnlp.topMargin = Ui.dpi(this, 6f);
                toolPopupBox.addView(pencilSeg, pnlp);
            }
            TextView tip = text(penTool
                            ? "按住笔侧键书写 = 临时橡皮 · 悬空单击侧键 = 只识别刚写的字并转换，不按默认不转换"
                            : "叠在墨迹上自动正片叠底，不遮字 · 按住笔侧键也可临时橡皮 · 悬空单击侧键识别并转换",
                    10f, 0xFF9A958A);
            LinearLayout.LayoutParams tiplp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tiplp.topMargin = Ui.dpi(this, 9f);
            toolPopupBox.addView(tip, tiplp);
        } else if (tool == TOOL_ERASER) {
            toolPopupBox.addView(sectionLabel("橡皮大小"));
            LinearLayout row2 = new LinearLayout(this);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            row2.setGravity(Gravity.CENTER_VERTICAL);
            final int curSize = nv.getEraserSize();
            for (int i = 0; i < 3; i++) {
                final int si = i;
                boolean sel = curSize == i;
                FrameLayout b = new FrameLayout(this);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dpi(this, 44f), Ui.dpi(this, 44f));
                if (i > 0) blp.leftMargin = Ui.dpi(this, 8f);
                b.setLayoutParams(blp);
                b.setBackground(sel ? Ui.oval(0x26F06A4A, Ui.ACCENT, 1.5f * d) : Ui.oval(0x14FFFFFF, 0x33FFFFFF, 1f * d));
                float dia = Math.min(26f, Ink.ER_R[i] * 1.24f);
                View dot = new View(this);
                dot.setBackground(Ui.oval(0xFFF6F1E6, 0, 0));
                b.addView(dot, new FrameLayout.LayoutParams(Ui.dpi(this, dia), Ui.dpi(this, dia), Gravity.CENTER));
                b.setClickable(true);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        nv.setEraserSize(si);
                        toolPopupChanged();
                    }
                });
                row2.addView(b);
            }
            toolPopupBox.addView(row2);
            LinearLayout seg = segmented(new String[]{"局部擦除", "整笔擦除"}, nv.isEraserWhole() ? 1 : 0, new IntCb() {
                @Override
                public void on(int idx) {
                    nv.setEraserWhole(idx == 1);
                    toolPopupChanged();
                }
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = Ui.dpi(this, 10f);
            toolPopupBox.addView(seg, slp);
            TextView tip = text("局部擦除：擦过处切开笔迹、保留两侧 · 整笔擦除：碰到即删整笔", 10f, 0xFF9A958A);
            LinearLayout.LayoutParams tiplp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tiplp.topMargin = Ui.dpi(this, 9f);
            toolPopupBox.addView(tip, tiplp);
        } else {
            toolPopupBox.addView(sectionLabel("选区操作"));
            final int sc = nv.selectedCount();
            if (sc > 0) {
                TextView info = text("已选 " + sc + " 笔 · 拖动选区移动 · 拖四角手柄等比缩放", 11.5f, 0xFFCFC9BD);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.bottomMargin = Ui.dpi(this, 8f);
                toolPopupBox.addView(info, ilp);
                LinearLayout srow = new LinearLayout(this);
                srow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                srlp.bottomMargin = Ui.dpi(this, 8f);
                LinearLayout sm = pillBtn(R.drawable.ic_minus, "缩小", false, new Runnable() {
                    @Override
                    public void run() {
                        nv.scaleSelectionBy(0.8f);
                        toolPopupChanged();
                    }
                });
                LinearLayout.LayoutParams smlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                smlp.rightMargin = Ui.dpi(this, 6f);
                srow.addView(sm, smlp);
                LinearLayout sp = pillBtn(R.drawable.ic_plus, "放大", false, new Runnable() {
                    @Override
                    public void run() {
                        nv.scaleSelectionBy(1.25f);
                        toolPopupChanged();
                    }
                });
                LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                splp.leftMargin = Ui.dpi(this, 6f);
                srow.addView(sp, splp);
                toolPopupBox.addView(srow, srlp);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout cp = pillBtn(R.drawable.ic_copy, "复制一份", false, new Runnable() {
                    @Override
                    public void run() {
                        nv.duplicateSelection();
                        toolPopupChanged();
                    }
                });
                LinearLayout.LayoutParams cplp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cplp.rightMargin = Ui.dpi(this, 6f);
                row.addView(cp, cplp);
                LinearLayout dl = pillBtn(R.drawable.ic_trash, "删除", true, new Runnable() {
                    @Override
                    public void run() {
                        nv.deleteSelection();
                        toolPopupChanged();
                    }
                });
                LinearLayout.LayoutParams dplp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                dplp.leftMargin = Ui.dpi(this, 6f);
                row.addView(dl, dplp);
                toolPopupBox.addView(row);

                final boolean hasPen = nv.selectionHasPen();
                final boolean hasHl = nv.selectionHasHl();
                if (hasPen || hasHl) {
                    toolPopupBox.addView(sectionLabel("选区颜色"));
                    if (hasPen) popupPalette(true, hasPen && hasHl);
                    if (hasHl) popupPalette(false, hasPen && hasHl);
                }
            } else {
                TextView info = text("用笔画一个闭合圈并停住约半秒，或直接用笔尖拖出套索圈选笔迹。", 11.5f, Ui.TEXT_SUB);
                info.setLineSpacing(Ui.dp(this, 2f), 1f);
                toolPopupBox.addView(info);
            }
            LinearLayout br = new LinearLayout(this);
            br.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams brlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            brlp.topMargin = Ui.dpi(this, 12f);
            LinearLayout back = pillBtn(R.drawable.ic_pen, "回到画笔", false, new Runnable() {
                @Override
                public void run() {
                    nv.setTool(TOOL_PEN);
                    closeToolPopup(false);
                    updateDock();
                    if (menuOpen) rebuildMenu();
                }
            });
            LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            blp2.rightMargin = Ui.dpi(this, 6f);
            br.addView(back, blp2);
            toolPopupBox.addView(br);
        }
    }

    /** 弹层里的选区色板（与侧栏菜单同一套颜色）。 */
    private void popupPalette(final boolean forPen, boolean withLabel) {
        if (withLabel) {
            TextView l = text(forPen ? "画笔" : "荧光笔", 10f, 0xFF9A958A);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = Ui.dpi(this, 2f);
            toolPopupBox.addView(l, llp);
        }
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dpi(this, 2f), Ui.dpi(this, 8f), Ui.dpi(this, 2f));
        final String cur = forPen ? nv.getPenColor() : nv.getHlColor();
        addColorPalette(row, forPen, cur, false, 23f, 21f, new ColorApply() {
            @Override
            public void apply(String hex, boolean custom) {
                nv.recolorSelection(hex, forPen, !forPen);
                if (custom) {
                    if (forPen) nv.setPenColor(hex, true);
                    else nv.setHlColor(hex, true);
                }
                toolPopupChanged();
            }
        });
        hsv.addView(row, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        toolPopupBox.addView(hsv);
    }

    // =====================================================================
    //  NoteView.Listener
    // =====================================================================
    @Override
    public void onContentChanged() {
        if (!inEditor) return;
        updateTopButtons();
        updateEmptyHint();
        if (nv.selectedCount() > 0) rebuildSelBar();
        updateSelectionBar();
        if (toolPopupOpen) {
            toolPopupFor = nv.getTool();
            rebuildToolPopup();
        }
        if (menuOpen) rebuildMenu();
    }

    @Override
    public void onToolChanged() {
        if (!inEditor) return;
        updateDock();
        updateSelectionBar();
        if (toolPopupOpen) {
            toolPopupFor = nv.getTool();
            rebuildToolPopup();
        }
        if (menuOpen) rebuildMenu();
    }

    @Override
    public void onViewChanged() {
        if (!inEditor) return;
        updateZoomPill();
        updateSelectionBar();
        if (menuOpen) rebuildMenu();
    }

    @Override
    public void onToast(String msg) {
        toast(msg);
    }

    @Override
    public void onEditText(long id, String text) {
        if (!inEditor) return;
        showEditTextDialog(id, text);
    }

    /** 编辑文本对象：双击文本对象或选区条「编辑文字」。改完原位更新；清空保存 = 删除（都可撤销）。 */
    private void showEditTextDialog(final long id, String initial) {
        if (nv == null) return;
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView title = text("编辑文字", 16f, Ui.TEXT_MAIN);
        title.setTypeface(Ui.serifBold());
        box.addView(title);
        TextView hint = text("保存后原位更新；清空内容再保存会删除这段文字（都可撤销）", 11.5f, Ui.TEXT_SUB);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dpi(this, 3f);
        box.addView(hint, hlp);

        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setText(initial == null ? "" : initial);
        et.setSelection(et.getText().length());
        et.setTextSize(15f);
        et.setTextColor(Ui.TEXT_MAIN);
        et.setHintTextColor(0xFF7D776C);
        et.setHint("输入文字");
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setBackground(Ui.rrStroke(0x1FFFFFFF, 10f * d, 0x33FFFFFF, 1f * d));
        et.setPadding(Ui.dpi(this, 12f), Ui.dpi(this, 9f), Ui.dpi(this, 12f), Ui.dpi(this, 9f));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dpi(this, 12f);
        box.addView(et, elp);

        box.addView(dialogButtons(dl, "保存", new Runnable() {
            @Override
            public void run() {
                String t = et.getText().toString().trim();
                if (nv != null) nv.updateText(id, t);
            }
        }));
        presentPanel(dl, box, 360f);
        try {
            dl.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } catch (Throwable ignored) {
        }
        et.requestFocus();
    }

    // =====================================================================
    //  沉浸 / 隐藏界面
    // =====================================================================
    private void enterHidden() {
        if (!inEditor || hiddenMode) return;
        if (menuOpen) closeMenu(false);
        closeToolPopup(false);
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
            int swPx = getResources().getDisplayMetrics().widthPixels;
            int wpx = Math.min(Ui.dpi(this, widthDp), swPx - Ui.dpi(this, 24f));
            if (wpx < Ui.dpi(this, 220f)) wpx = Ui.dpi(this, 220f);
            w.setLayout(wpx, WindowManager.LayoutParams.WRAP_CONTENT);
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
        showInputDialog("重命名手稿", initial, NoteStore.MAX_TITLE, new StrCb() {
            @Override
            public void on(String s) {
                cb.on(NoteStore.trimTitle(s));
            }
        });
    }

    /** 通用单行输入对话框（重命名手稿 / 新建、重命名文件夹共用）。 */
    private void showInputDialog(String titleText, String initial, int maxLen, final StrCb cb) {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView title = text(titleText, 16f, Ui.TEXT_MAIN);
        title.setTypeface(Ui.serifBold());
        box.addView(title);

        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setText(initial == null ? "" : initial);
        et.setSelection(et.getText().length());
        et.setTextSize(14f);
        et.setTextColor(Ui.TEXT_MAIN);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLen)});
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setBackground(Ui.rrStroke(0x1FFFFFFF, 10f * d, 0x33FFFFFF, 1f * d));
        et.setPadding(Ui.dpi(this, 12f), Ui.dpi(this, 9f), Ui.dpi(this, 12f), Ui.dpi(this, 9f));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dpi(this, 12f);
        box.addView(et, elp);

        box.addView(dialogButtons(dl, "确定", new Runnable() {
            @Override
            public void run() {
                cb.on(et.getText().toString().trim());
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
                + "· 落笔即书写，抬笔成笔迹；压感控制粗细，可选笔锋（起笔短促、收笔出锋，端部随压力自适应）\n"
                + "· 用笔画一个闭合圈并停住约半秒（看到进度环）→ 自动切到选择并圈选圈内笔迹\n"
                + "· 若不想触发圈选：在进度环走完前直接抬笔或移开笔尖即可，这一笔照常保留，不会丢失\n"
                + "· 选择模式 / 橡皮模式下笔尖双击 → 回到画笔\n"
                + "· 选择模式：在选区包围盒内落笔拖动 = 移动选区；在选区外落笔拖出套索 = 圈选\n"
                + "· 选中后拖选区四角的圆形手柄 = 以对角为锚点等比缩放；工具面板 / 菜单里也可「缩小 80% / 放大 125%」\n"
                + "· 选中后选区旁出现快捷条：预设改色 / 复制 / 删除 / 取消\n"
                + "· 屏幕转动手写笔橡皮 = 直接擦除\n\n"
                + "【手写笔侧键（笔身按钮）】\n"
                + "· 按住侧键落笔 / 书写中途按下 → 临时橡皮，松开侧键即停（不改工具栏）\n"
                + "· 写完一句后悬空单击侧键 → 识别最近写完的一句并转换为楷体（低置信按阈值保留手写）\n"
                + "· 不按侧键则默认不转换：写完一句手写保持原样，不再停笔自动识别\n"
                + "· 侧键不再切换橡皮 / 画笔，也不再双击换色\n"
                + "· OPPO Pencil 3 按键走 KEY_F21（Android 16+ keyCode 334），已兼容 STYLUS_BUTTON_* 与 F21~F24\n"
                + "· 压感监视面板实时显示收到的信号：「按键 KEY」= 任意 KeyEvent 的 keyCode↓/↑，\n"
                + "  「侧键 BTN」= MotionEvent 的 buttonState(bs) / 工具类型(tt) 与悬空按键事件\n"
                + "· 压感监视面板「识别 OCR」区块显示侧键识别的识别过程：单击侧键 → 识别中（新写范围 / 新写笔数 / 位图尺寸 / 标准档或连笔档）→ 完成（用时 / 识别行数 / 替换行数 / 低置信行数）；下面依次是最近一次识别出的文字（→ 开头）、拼写纠正记录（拼写 he1lo → hello）与逐段过程（#1 0.82 hello · 词典 helo→hello 0.71；× 表示没通过阈值，· 后面是补白 / 词典重排 / 词回退等说明）\n\n"
                + "【顶部工具坞与二级菜单】\n"
                + "· 顶部中央 4 个工具键：画笔 / 荧光笔 / 橡皮 / 选择\n"
                + "· 单击未选中的工具键 → 直接切换到该工具（不弹菜单）\n"
                + "· 再次单击当前已选中的工具键 → 在上方展开二级菜单：\n"
                + "  画笔 = 颜色(5 色：黑红蓝绿黄 + 自定义调色) / 粗细 / 笔锋开关\n"
                + "  荧光笔 = 颜色(5 色 + 自定义调色) / 粗细 · 橡皮 = 大小 / 局部·整笔擦除\n"
                + "  选择 = 选区操作（编辑文字/复制/删除/改色/回到画笔）\n"
                + "· 弹层打开时再点同一工具键、点空白处、按返回键或 Esc 关闭；点其他工具键直接切换并收起\n\n"
                + "【橡皮】\n"
                + "· 选中橡皮后，笔尖悬停处会显示圆形落点指示环（直径 = 实际擦除范围；整笔擦除为虚线环）\n"
                + "· 按住侧键悬空或按住侧键书写时，指示环会实时跟随擦除位置，工具坞橡皮图标同步高亮，松手即恢复\n"
                + "· 局部擦除：擦过的地方切开笔迹，保留两侧（实线环）\n"
                + "· 整笔擦除：碰到任意一点即删除整笔（虚线环）\n\n"
                + "【手指】\n"
                + "· 单指拖动 → 平移画布\n"
                + "· 双指捏合 / 拖动 → 缩放与平移（以指间中点为锚）\n"
                + "· 双指轻触 → 撤销；单指轻点不触发任何动作\n"
                + "· 手写笔书写时，手掌与手指全部忽略\n\n"
                + "【菜单 ⋯】\n"
                + "工具 / 颜色（含自定义取色）/ 粗细 / 笔锋 / 橡皮模式 / 选区操作 / 纸张·背景 / 缩放与适应 /\n"
                + "压感监视 / 省电 / 重命名 / 导出 / 分享到微信 / 笔侧键识别转换 / 清空 / 返回文件列表 / 隐藏界面\n\n"
                + "【手稿库与文件夹】\n"
                + "· 手稿库标题下方是文件夹筛选条：全部 / 未分类 / 各文件夹（带手稿数）/ ＋ 文件夹\n"
                + "· 点「＋ 文件夹」新建文件夹（自动进入该文件夹）；点任意文件夹标签只看里面的手稿；点「全部」看全部手稿并显示所属文件夹\n"
                + "· 长按文件夹标签 → 打开此文件夹 / 重命名 / 删除文件夹（删除文件夹只删分组，里面的手稿会保留并移到「未分类」）\n"
                + "· 在某个文件夹里新建手稿 / 导入备份时，新手稿自动放进该文件夹；在「全部」或「未分类」下新建则放未分类\n"
                + "· 卡片右上角「⋯」→「移动到文件夹…」可把单份手稿移到任意文件夹或新建文件夹；长按卡片 / 点「选择」进入批量管理后也可批量「移动」\n"
                + "· 在文件夹里按返回键先回到「全部手稿」，再按一次才退出应用\n\n"
                + "【导出格式】\n"
                + "· 菜单「导出…」、手稿卡片「导出…」或手稿库批量「导出…」选择格式：\n"
                + "  PNG（无损位图）/ JPG（有损小体积）/ WebP（高压缩比）→ 图片/素笺\n"
                + "  SVG（矢量）/ PDF（A4 页面文档）/ 无损 JSON（可重新导入）→ 下载/素笺\n"
                + "· 均为整页画布（含纸张底纹、背景色与全部笔迹），PNG/JPG/WebP 2× 分辨率、长边 ≤3600px\n"
                + "· 手稿库多选批量导出 PDF 时，自动合并为一个多页 PDF；空白手稿自动跳过\n\n"
                + "【纸张 · 背景】\n"
                + "· 新建手稿默认横格线 + 中号画笔；菜单「纸张 · 背景」可选：点阵纸 / 横格线 / 空白（无底纹）\n"
                + "· 背景色提供 8 种浅色预设（宣纸 / 米白 / 纯白 / 淡青 / 淡粉 / 淡黄 / 护眼绿 / 灰蓝）+ 自定义取色\n"
                + "· 背景随每份手稿单独保存；画布、缩略图与所有导出格式均保持一致\n\n"
                + "【分享到微信】\n"
                + "· 菜单 ⋯ 或手稿卡片菜单 →「分享到微信…」→ 选择格式：PNG / JPG / WebP / SVG / PDF / 无损 JSON\n"
                + "· 分享内容为整页画布（含纸张底纹与背景色）或对应源文件，不是截图或笔迹裁剪图\n"
                + "· 分享文件以手稿标题命名（如「我的笔记.png」），不加时间戳\n"
                + "· 分享文件以手稿标题命名（如「我的笔记.png」），不加时间戳\n"
                + "· 已安装微信时直接进入微信发送界面；未安装时弹出系统分享选择器\n"
                + "· 导出文件暂存于应用缓存并通过临时授权共享，不额外申请存储权限\n\n"
                + "【文字对象编辑 / 纯文字稿】\n"
                + "· 选择模式下（或套索圈中后）双击文字对象 → 弹出输入框直接改字；改完原位更新，清空保存 = 删除，都可撤销\n"
                + "· 选中文字后快捷条会出现「编辑文字」（与双击等效）；文字同样支持拖动、四角缩放、改色、复制、删除\n"
                + "· 导出… →「纯文字稿 (.txt)」：只导出文字对象，按视觉行从上到下、行内从左到右拼好，写入 下载/素笺\n"
                + "· 手写稿想变成文字稿：写完一句后单击笔侧键把手写替换为楷体（或逐个替换），再按需双击改错字，最后导出 .txt\n\n"
                + "【笔侧键识别转换（单击触发 · 本地识别）】\n"
                + "· 写完一句后单击笔侧键 → 识别最近写完的这一句并原位替换为手写楷体（霞鹜文楷）；不按侧键则默认不转换，手写保持原样（不再停笔自动识别）\n"
                + "· 菜单 →「笔侧键识别转换」可开关该功能（默认开）；侧键不再切换画笔/橡皮，双击也不再换色\n"
                + "· 菜单 →「连笔 / 草书识别」：写连笔字反复认不出时打开，切换到宽容档（行合并间隔 0.60 行高、不按谷底切高行、第一遍就带白边、补白 0.30 字高、阈值 0.50、认不出时按词间空白切词逐词识别）；默认关闭，工整手写 / 中文在标准档更准；两档都会做补白重试、词级回退与英文词典约束重排\n"
                + "· 低置信不转换：菜单 →「低置信不转换阈值」滑块可调 0.50–0.95（步长 0.05，默认 0.75）；侧键识别出的行置信度低于该阈值时保留手写、不替换，HUD 与提示显示「低置信 x.xx < 阈值 y.yy · 未转换」，识别出的候选文字仍显示在 HUD 里供参考\n"
                + "· 低于 0.55（连笔档 0.50）的结果仍直接视为未识别（不会给出候选文字）；阈值调到 0.50 时相当于全部照常转换（原行为）\n"
                + "· 引擎是设备本地的 PP-OCRv4 模型，离线识别、不联网、不登录、模型随安装包自带；只认普通笔迹（不看纸纹、不算荧光笔）\n"
                + "· 只识别「上次成功转换之后刚写的那些字」：笔迹 id 单调递增，载入手稿时记下水线，单击侧键时只收集水线之后的普通笔迹，不再按锚点取一整行；前面的手写、已转换的楷体字一律不参与识别、也不被删除\n"
                + "· 一次转换成功后水线推进，接着写下一句再单击即可继续转换；若有低置信行保留手写，水线不动，再按侧键可连同新写的字一起重试；撤销转换后恢复的手写重新算「刚写的」\n"
                + "· 在已识别文字后面接着写：新字直接接在原有文字后面（或有空隙时单独成段），但沿用那一行的字号与基线，不会大小不一、不会上下浮动\n"                + "· 识别出来的文字大小按「手写笔的粗细」来定：用粗笔写的行替换成较大的楷体、细笔写的行替换成较小的楷体（按这行笔画的实际宽度换算，中号笔约 55 号字；粗笔大约是细笔的两倍）；接着写已识别文字所在的同一行时，仍沿用那一行已有的字号与基线\n"
                + "· 英文单词拼写检查：识别出的英文会按内置词表（常用词 + 物理/化学/生物/数学学科词 + 英式拼写）纠正形近误认，如 he1lo → hello、l0ve → love、rnorning → morning、recieve → receive；本来就在词表里的词不动，中文 / 数字 / 公式符号不动，表里查不到的专有名词和生僻词保留原样\n"
                + "· 只替换刚写的那批笔迹覆盖到的墨迹框，旧笔迹不删；认不出 / 在画图时静默保留手写，不弹错误\n"
                + "· 每次替换单独一步撤销（撤销即恢复该行手写）；识别中又落笔会自动作废这次识别\n"
                + "· 按横向文本行切分：一行太长会自动切成几段；竖排、表格、画图区域识别不了\n"
                + "· 公式中的 Δ / α / 上下标和潦草连笔容易认错，认不出时把字写大、写开一点再试\n\n"
                + "【图形规整】\n"
                + "· 默认开启（画笔工具的二级菜单 / 菜单 → 粗细区可切「图形规整 · 开/关」）\n"
                + "· 用普通画笔一笔画出的 直线 / 矩形 / 圆椭圆 / 三角形，停笔抬起的瞬间自动变成规整图形（粗细均匀）\n"
                + "· 接近水平/垂直的直线会吸附成正横/正竖；矩形/圆/三角形规整后轻提示，直线静默变直；撤销即回到书写前\n"
                + "· 只认一笔画完的闭合轮廓；荧光笔、连笔字、随手画的小钩、涂鸦不会被动\n\n"
                + "【横竖屏】\n"
                + "· 支持横屏与竖屏自动旋转（sensor），画布保持视口中心，适应视图模式下重新适配\n\n"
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
        closeToolPopup(false);
        menuOpen = true;
        rebuildMenu();
        menuScrim.setVisibility(View.VISIBLE);
        menuScrim.setAlpha(0f);
        menuScrim.animate().alpha(1f).setDuration(150L).start();
        menuPanel.setVisibility(View.VISIBLE);
        float w = Ui.dp(this, menuWidthDp() + 12f);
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
            menuPanel.animate().translationX(Ui.dp(this, menuWidthDp() + 12f)).setDuration(180L)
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

    private interface ColorApply {
        void apply(String hex, boolean custom);
    }

    /**
     * 一种笔的色板：5 个预设（黑红蓝绿黄）+ 已保存的自定义色（若有且不与预设重复）+ 调色「＋」。
     * markCur 为 true 时高亮当前色；apply 回调收到 (颜色, 是否自定义调色)。
     */
    private void addColorPalette(LinearLayout row, final boolean pen, String cur, boolean markCur,
                                 float presetDp, float customDp, final ColorApply apply) {
        String[] presets = pen ? Ink.PEN_COLORS : Ink.HL_COLORS;
        for (final String hex : presets) {
            row.addView(swatch(hex, markCur && hex.equalsIgnoreCase(cur), presetDp, new Runnable() {
                @Override
                public void run() {
                    apply.apply(hex, false);
                }
            }));
        }
        final String custom = pen ? nv.getPenCustom() : nv.getHlCustom();
        boolean dup = false;
        if (custom != null && !custom.isEmpty()) {
            for (String p : presets) {
                if (p.equalsIgnoreCase(custom)) {
                    dup = true;
                    break;
                }
            }
        }
        if (custom != null && !custom.isEmpty() && !dup) {
            row.addView(swatch(custom, markCur && custom.equalsIgnoreCase(cur), customDp, new Runnable() {
                @Override
                public void run() {
                    apply.apply(custom, true);
                }
            }));
        }
        row.addView(plusSwatch(customDp, new Runnable() {
            @Override
            public void run() {
                ColorPickerDialog.show(MainActivity.this, cur == null ? "#000000" : cur, new ColorPickerDialog.OnPick() {
                    @Override
                    public void onPick(String hex) {
                        apply.apply(hex, true);
                    }
                });
            }
        }));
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

    /** 菜单里的背景色预设行（8 个浅色纸色 + 自定义取色）。 */
    private HorizontalScrollView paperColorRow() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dpi(this, 2f), Ui.dpi(this, 8f), Ui.dpi(this, 2f));
        final String cur = nv.getPaperColor();
        for (int i = 0; i < Ink.PAPER_PRESETS.length; i++) {
            final String hex = Ink.PAPER_PRESETS[i];
            final String label = Ink.PAPER_LABELS[i];
            row.addView(swatch(hex, hex.equalsIgnoreCase(cur), 26f, new Runnable() {
                @Override
                public void run() {
                    nv.setPaperColor(hex);
                    toast("背景色 · " + label);
                    if (menuOpen) rebuildMenu();
                }
            }));
        }
        row.addView(plusSwatch(24f, new Runnable() {
            @Override
            public void run() {
                ColorPickerDialog.show(MainActivity.this, cur, new ColorPickerDialog.OnPick() {
                    @Override
                    public void onPick(String hex) {
                        nv.setPaperColor(hex);
                        toast("背景色 · " + hex.toUpperCase(Locale.US));
                        if (menuOpen) rebuildMenu();
                    }
                });
            }
        }));
        hsv.addView(row, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return hsv;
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
            addColorPalette(row, penTool, cur, true, 30f, 24f, new ColorApply() {
                @Override
                public void apply(String hex, boolean custom) {
                    if (penTool) nv.setPenColor(hex, custom);
                    else nv.setHlColor(hex, custom);
                    if (menuOpen) rebuildMenu();
                }
            });
            hsv.addView(row, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            menuBox.addView(hsv);
            LinearLayout recRow = recentColorsRow(penTool, true);
            if (recRow != null) {
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = Ui.dpi(this, 3f);
                menuBox.addView(recRow, rlp);
            }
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
            final boolean customW1 = pen ? nv.isPenWidthCustom() : nv.isHlWidthCustom();
            final int curSize = customW1 ? -1 : (pen ? nv.getPenSize() : nv.getHlSize());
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
            menuBox.addView(widthSliderRow(pen));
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
                LinearLayout pencilSeg = segmented(new String[]{"铅笔纹理 · 开", "铅笔纹理 · 关"}, nv.isPenPencil() ? 0 : 1, new IntCb() {
                    @Override
                    public void on(int idx) {
                        nv.setPenPencil(idx == 0);
                        toast(idx == 0 ? "铅笔纹理 · 开：颗粒质感，压感与笔锋照常" : "铅笔纹理 · 关");
                        rebuildMenu();
                    }
                });
                LinearLayout.LayoutParams pnlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pnlp.topMargin = Ui.dpi(this, 6f);
                menuBox.addView(pencilSeg, pnlp);
                LinearLayout snapSeg = segmented(new String[]{"图形规整 · 开", "图形规整 · 关"}, nv.isShapeSnap() ? 0 : 1, new IntCb() {
                    @Override
                    public void on(int idx) {
                        nv.setShapeSnap(idx == 0);
                        toast(idx == 0 ? "图形规整 · 开：直线 / 矩形 / 圆椭圆 / 三角形停笔自动变规整" : "图形规整 · 关");
                        rebuildMenu();
                    }
                });
                LinearLayout.LayoutParams snlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                snlp.topMargin = Ui.dpi(this, 6f);
                menuBox.addView(snapSeg, snlp);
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
                float dia = Math.min(28f, Ink.ER_R[i] * 1.24f);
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
                TextView info = text("已选 " + sc + " 笔 · 拖动选区移动 · 拖四角手柄等比缩放", 11.5f, 0xFFCFC9BD);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.bottomMargin = Ui.dpi(this, 8f);
                menuBox.addView(info, ilp);
                LinearLayout srow = new LinearLayout(this);
                srow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                srlp.bottomMargin = Ui.dpi(this, 8f);
                LinearLayout sm = pillBtn(R.drawable.ic_minus, "缩小", false, new Runnable() {
                    @Override
                    public void run() {
                        nv.scaleSelectionBy(0.8f);
                        rebuildMenu();
                    }
                });
                LinearLayout.LayoutParams smlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                smlp.rightMargin = Ui.dpi(this, 6f);
                srow.addView(sm, smlp);
                LinearLayout sp = pillBtn(R.drawable.ic_plus, "放大", false, new Runnable() {
                    @Override
                    public void run() {
                        nv.scaleSelectionBy(1.25f);
                        rebuildMenu();
                    }
                });
                LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                splp.leftMargin = Ui.dpi(this, 6f);
                srow.addView(sp, splp);
                menuBox.addView(srow, srlp);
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
                menuBox.addView(itemRow(R.drawable.ic_ocr, "识别所选（框选）", "只识别套索圈选范围内的手写 → 楷体 · 可撤销", new Runnable() {
                    @Override
                    public void run() {
                        if (nv == null) return;
                        closeMenu(true);
                        nv.ocrSelection();
                    }
                }));
            } else {
                TextView info = text("用笔画闭合圈并停住约半秒，或用笔尖套索圈选笔迹", 11.5f, Ui.TEXT_SUB);
                info.setLineSpacing(Ui.dp(this, 2f), 1f);
                menuBox.addView(info);
            }
        }

        // 4.5) 纸张 · 背景（点阵纸 / 横格线 / 空白 + 背景色）
        menuBox.addView(sectionLabel("纸张 · 背景"));
        final int curPaper = Ink.clampPaperStyle(nv.getPaperStyle());
        LinearLayout pseg = segmented(new String[]{"点阵纸", "横格线", "空白", "方格"}, curPaper <= 3 ? curPaper : -1, new IntCb() {
            @Override
            public void on(int idx) {
                nv.setPaperStyle(idx);
                toast("背景 · " + Paper.label(idx));
                rebuildMenu();
            }
        });
        menuBox.addView(pseg);
        LinearLayout pseg2 = segmented(new String[]{"米字格", "康奈尔", "五线谱"}, curPaper >= 4 ? curPaper - 4 : -1, new IntCb() {
            @Override
            public void on(int idx) {
                nv.setPaperStyle(idx + 4);
                toast("背景 · " + Paper.label(idx + 4));
                rebuildMenu();
            }
        });
        LinearLayout.LayoutParams pseg2lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pseg2lp.topMargin = Ui.dpi(this, 5f);
        menuBox.addView(pseg2, pseg2lp);
        LinearLayout.LayoutParams pclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pclp.topMargin = Ui.dpi(this, 9f);
        menuBox.addView(paperColorRow(), pclp);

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
        menuBox.addView(sectionLabel("文字与剪贴板"));
        menuBox.addView(itemRow(R.drawable.ic_pen, "插入文字…", "键盘输入一段文字 · 落在当前视图中央，可拖动 / 缩放 / 旋转 / 双击改字", new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                showInputDialog("插入文字", "", 160, new StrCb() {
                    @Override
                    public void on(String txt) {
                        if (nv != null && txt != null && !txt.trim().isEmpty()) nv.insertText(txt);
                    }
                });
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_plus, "插入图片…", "从相册 / 文件选一张图片插入当前手稿 · 可拖动 / 缩放 / 旋转 / 橡皮擦除 · 随整库备份打包", new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                pickImage();
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_copy, "复制所选笔迹", nv.selectedCount() > 0 ? "已选 " + nv.selectedCount() + " 笔 · 复制后可到其他手稿粘贴" : "先用套索选中笔迹", new Runnable() {
            @Override
            public void run() {
                if (nv == null) return;
                if (nv.copySelection() <= 0) toast("先用套索选中要复制的笔迹");
                else closeMenu(true);
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_plus, "粘贴笔迹", "粘贴刚复制的笔迹（+22 偏移，自动选中）· 可跨手稿", new Runnable() {
            @Override
            public void run() {
                if (nv == null) return;
                int n = nv.pasteFromClipboard();
                if (n > 0) closeMenu(true);
            }
        }));
        menuBox.addView(sectionLabel("手稿"));
        menuBox.addView(itemRow(R.drawable.ic_pen, "重命名", null, new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                renameCurrent();
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_download, "导出…", "PNG / JPG / WebP / SVG / PDF / 无损 JSON / 纯文字稿 TXT", new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                showExportPicker(MODE_CURRENT, null, null);
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_share, "分享到微信…", "选择格式（PNG / JPG / WebP / SVG / PDF / JSON）直接发给微信好友", new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                showSharePicker(null);
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_download, "无损导出 .json", "导出原始手稿 JSON · 完整保留笔迹与设置 · 可重新导入", new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                if (nv != null) nv.flushSave();
                exportNotesLossless(Collections.singletonList(curId), true);
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_download, "备份整个手稿库（.zip）", "全部手稿 + 文件夹打成 zip · 存到文件管理器 / U 盘 / 网盘同步目录", new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                exportLibraryBackup();
            }
        }));
        menuBox.addView(itemRow(R.drawable.ic_download, "从整库备份恢复（.zip）", "合并恢复：只补缺失与更旧的版本，不会覆盖设备上更新的手稿", new Runnable() {
            @Override
            public void run() {
                closeMenu(true);
                importLibraryBackup();
            }
        }));
        final boolean btnOcrOn = nv.isBtnOcr();
        menuBox.addView(itemRow(R.drawable.ic_ocr, "笔侧键识别转换 " + (btnOcrOn ? "· 开" : "· 关"),
                btnOcrOn ? "单击笔侧键 → 只识别刚写的字并替换成楷体（前面的内容不识别）· 置信度低于阈值保留手写 · 可撤销"
                        : "点按开启：写完一句单击笔侧键识别并转换；不按侧键默认保留手写",
                new Runnable() {
                    @Override
                    public void run() {
                        if (nv == null) return;
                        nv.setBtnOcr(!nv.isBtnOcr());
                        rebuildMenu();
                    }
                }));
        menuBox.addView(autoConfThresholdRow());
        final boolean keepInkOn = nv.isOcrKeepInk();
        menuBox.addView(itemRow(R.drawable.ic_ocr, "识别后保留手写 " + (keepInkOn ? "· 开" : "· 关"),
                keepInkOn ? "识别只加一层看不见的文字：手写原样保留，手稿库可搜索、可导出纯文字稿 TXT"
                        : "点按开启：识别不替换手写，只把识别出的文字记在隐形文字层里（供搜索 / TXT 导出）",
                new Runnable() {
                    @Override
                    public void run() {
                        if (nv == null) return;
                        nv.setOcrKeepInk(!nv.isOcrKeepInk());
                        rebuildMenu();
                    }
                }));
        final boolean cursiveOn = nv.isCursiveOcr();
        menuBox.addView(itemRow(R.drawable.ic_ocr, "连笔 / 草书识别 " + (cursiveOn ? "· 开" : "· 关"),
                cursiveOn ? "宽容档：放松切行、不切高行、补白更宽、阈值更松、认不出时按词重试"
                        : "写连笔 / 草书总认不出时开启（工整手写与中文保持关闭更准）",
                new Runnable() {
                    @Override
                    public void run() {
                        if (nv == null) return;
                        nv.setCursiveOcr(!nv.isCursiveOcr());
                        rebuildMenu();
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
        TextView ft = text("素笺 1.11.0 · 本地保存 · 不联网 · 图片对象 / 物理符号 / 批量识别 / 全文搜索 / 无级粗细 / 最近颜色 / 铅笔纹理 / 纸张模板 / 文字工具 / 选区旋转 / 回收站 / 整库备份", 10f, 0xFF7D776C);
        ft.setGravity(Gravity.CENTER);
        ft.setPadding(0, Ui.dpi(this, 16f), 0, Ui.dpi(this, 6f));
        menuBox.addView(ft);
    }

    /** 最近使用的颜色一行（最多 8 个）：没有记录时返回 null。点按即用该色（记为自定义色）。 */
    private LinearLayout recentColorsRow(final boolean penTool, boolean markCurrent) {
        List<String> rec = Recents.list(this);
        if (rec.isEmpty() || nv == null) return null;
        String cur = penTool ? nv.getPenColor() : nv.getHlColor();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dpi(this, 2f), 0, Ui.dpi(this, 2f));
        TextView lb = text("最近", 10f, 0xFF9A958A);
        lb.setPadding(0, 0, Ui.dpi(this, 4f), 0);
        row.addView(lb);
        for (final String hex : rec) {
            row.addView(swatch(hex, markCurrent && hex.equalsIgnoreCase(cur), 19f, new Runnable() {
                @Override
                public void run() {
                    if (penTool) nv.setPenColor(hex, true);
                    else nv.setHlColor(hex, true);
                    toolPopupChanged();
                }
            }));
        }
        return row;
    }

    /** 无级粗细滑杆：画笔 1.0–24.0 / 荧光笔 4.0–64.0（步长 0.2 世界单位，整宽）；与 3 档预设并存，点预设即回到档位。 */
    private LinearLayout widthSliderRow(final boolean penTool) {
        final float lo = penTool ? 1.0f : 4.0f, hi = penTool ? 24.0f : 64.0f;
        final float cur = nv == null ? (penTool ? Ink.PEN_W[1] : Ink.HL_W[1]) : (penTool ? nv.getPenWidth() : nv.getHlWidth());
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dpi(this, 2f), Ui.dpi(this, 1f), Ui.dpi(this, 2f), Ui.dpi(this, 2f));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dpi(this, 7f);
        col.setLayoutParams(clp);

        LinearLayout hr = new LinearLayout(this);
        hr.setOrientation(LinearLayout.HORIZONTAL);
        hr.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text("无级粗细", 11.5f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.medium());
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hr.addView(t);
        final boolean custom0 = nv != null && (penTool ? nv.isPenWidthCustom() : nv.isHlWidthCustom());
        final TextView val = text((custom0 ? "自定义 " : "") + String.format(Locale.US, "%.1f", cur), 11.5f, Ui.ACCENT);
        val.setTypeface(Ui.medium());
        hr.addView(val);
        col.addView(hr);

        final SeekBar sb = new SeekBar(this);
        sb.setMax(Math.round((hi - lo) / 0.2f));
        sb.setProgress(Math.max(0, Math.round((cur - lo) / 0.2f)));
        sb.setProgressTintList(Ui.tint(Ui.ACCENT));
        sb.setThumbTintList(Ui.tint(0xFFF6F1E6));
        sb.setProgressBackgroundTintList(Ui.tint(0x33FFFFFF));
        col.addView(sb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float w = lo + progress * 0.2f;
                if (w > hi) w = hi;
                val.setText(String.format(Locale.US, "%.1f", w));
                if (fromUser && nv != null) {
                    if (penTool) nv.setPenWidth(w);
                    else nv.setHlWidth(w);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (nv == null) return;
                float w = penTool ? nv.getPenWidth() : nv.getHlWidth();
                toast((penTool ? "画笔粗细 " : "荧光笔粗细 ") + String.format(Locale.US, "%.1f", w));
            }
        });
        return col;
    }

    /** 笔侧键识别转换「低置信不转换」阈值条：拖动调节 0.50–0.95（步长 0.05），默认 0.75。 */
    private LinearLayout autoConfThresholdRow() {
        final float cur = nv == null ? NoteStore.AUTO_CONF_DEFAULT : nv.getAutoConfThreshold();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dpi(this, 2f), Ui.dpi(this, 1f), Ui.dpi(this, 2f), Ui.dpi(this, 2f));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dpi(this, 2f);
        clp.bottomMargin = Ui.dpi(this, 4f);
        col.setLayoutParams(clp);

        LinearLayout hr = new LinearLayout(this);
        hr.setOrientation(LinearLayout.HORIZONTAL);
        hr.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text("低置信不转换阈值", 12.5f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.medium());
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hr.addView(t);
        final TextView val = text(String.format(Locale.US, "%.2f", cur), 12.5f, Ui.ACCENT);
        val.setTypeface(Ui.medium());
        hr.addView(val);
        col.addView(hr);

        final SeekBar sb = new SeekBar(this);
        sb.setMax(Math.round((NoteStore.AUTO_CONF_MAX - NoteStore.AUTO_CONF_MIN) / NoteStore.AUTO_CONF_STEP));
        sb.setProgress(Math.round((cur - NoteStore.AUTO_CONF_MIN) / NoteStore.AUTO_CONF_STEP));
        sb.setProgressTintList(Ui.tint(Ui.ACCENT));
        sb.setThumbTintList(Ui.tint(0xFFF6F1E6));
        sb.setProgressBackgroundTintList(Ui.tint(0x33FFFFFF));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dpi(this, 2f);
        col.addView(sb, slp);

        LinearLayout br = new LinearLayout(this);
        br.setOrientation(LinearLayout.HORIZONTAL);
        br.setGravity(Gravity.CENTER_VERTICAL);
        TextView lo = text(String.format(Locale.US, "%.2f", NoteStore.AUTO_CONF_MIN), 9.5f, 0xFF9A958A);
        lo.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0f));
        br.addView(lo);
        TextView tip = text("低于此值不转换 · 保留手写", 9.5f, 0xFF9A958A);
        tip.setGravity(Gravity.CENTER);
        tip.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        br.addView(tip);
        TextView hi = text(String.format(Locale.US, "%.2f", NoteStore.AUTO_CONF_MAX), 9.5f, 0xFF9A958A);
        hi.setGravity(Gravity.END);
        hi.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0f));
        br.addView(hi);
        col.addView(br);

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float thr = NoteStore.clampAutoConf(NoteStore.AUTO_CONF_MIN + progress * NoteStore.AUTO_CONF_STEP);
                val.setText(String.format(Locale.US, "%.2f", thr));
                if (fromUser && nv != null) nv.setAutoConfThreshold(thr);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (nv == null) return;
                toast("低置信阈值 " + String.format(Locale.US, "%.2f", nv.getAutoConfThreshold())
                        + "：侧键识别低于此值不转换，保留手写");
            }
        });
        return col;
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
        final String cur = forPen ? nv.getPenColor() : nv.getHlColor();
        addColorPalette(row, forPen, cur, false, 24f, 22f, new ColorApply() {
            @Override
            public void apply(String hex, boolean custom) {
                nv.recolorSelection(hex, forPen, !forPen);
                if (custom) {
                    if (forPen) nv.setPenColor(hex, true);
                    else nv.setHlColor(hex, true);
                }
                if (menuOpen) rebuildMenu();
            }
        });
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

    // ---------- 导出 / 分享格式选择 ----------
    /** 导出格式选择面板：当前编辑器 / 单手稿卡片 / 手稿库批量。 */
    private void showExportPicker(final int mode, final String noteId, final ArrayList<String> ids) {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView t = text("导出格式", 16f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.serifBold());
        box.addView(t);
        int cnt = ids == null ? 0 : ids.size();
        TextView sub = text(mode == MODE_BATCH
                        ? "已选 " + cnt + " 份 · PDF 合并为多页文件"
                        : "整页画布 · 含纸张背景与全部笔迹",
                11.5f, Ui.TEXT_SUB);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dpi(this, 3f);
        slp.bottomMargin = Ui.dpi(this, 8f);
        box.addView(sub, slp);

        final String[] titles = {"PNG 图片", "JPG 图片", "WebP 图片", "SVG 矢量", "PDF 文档", "无损 JSON", "纯文字稿 (.txt)"};
        final String[] descs = {
                "无损位图 · 2× 分辨率 → 图片/素笺",
                "有损压缩 · 体积更小 → 图片/素笺",
                "高压缩比 · 体积最小 → 图片/素笺",
                "矢量 · 任意放大不失真 → 下载/素笺",
                mode == MODE_BATCH ? "合并为多页 PDF → 下载/素笺" : "A4 页面文档 · 可打印 → 下载/素笺",
                "原始手稿 · 可重新导入 → 下载/素笺",
                "只导出识别/编辑后的文字 · 按行排序 → 下载/素笺"
        };
        for (int i = 0; i < Exporters.FMT_COUNT; i++) {
            final int fmt = i;
            box.addView(itemRow(R.drawable.ic_download, titles[i], descs[i], new Runnable() {
                @Override
                public void run() {
                    dl.dismiss();
                    if (mode == MODE_CURRENT) exportCurrentFormat(fmt);
                    else if (mode == MODE_NOTE) exportNotesFormat(Collections.singletonList(noteId), fmt, true);
                    else exportNotesFormat(ids, fmt, false);
                }
            }));
        }
        box.addView(actionRow(R.drawable.ic_close, 0xFF9A958A, "取消", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
            }
        }));
        presentPanel(dl, box, 350f);
    }

    /** 分享到微信格式选择面板；noteId 为 null 表示分享当前编辑器手稿。 */
    private void showSharePicker(final String noteId) {
        final Dialog dl = new Dialog(this);
        dl.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = panelBox();
        TextView t = text("分享到微信", 16f, Ui.TEXT_MAIN);
        t.setTypeface(Ui.serifBold());
        box.addView(t);
        TextView sub = text("选择格式后发微信 · 未装微信则用系统分享", 11.5f, Ui.TEXT_SUB);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dpi(this, 3f);
        slp.bottomMargin = Ui.dpi(this, 8f);
        box.addView(sub, slp);

        final String[] titles = {"PNG 图片", "JPG 图片", "WebP 图片", "SVG 矢量", "PDF 文档", "无损 JSON"};
        final String[] descs = {
                "整页画布 · 无损图片",
                "整页画布 · 小体积图片",
                "整页画布 · 高压缩图片",
                "整页画布 · 矢量文件",
                "整页画布 · A4 文档",
                "源文件 · 对方可导入继续编辑"
        };
        for (int i = 0; i < Exporters.FMT_COUNT; i++) {
            if (i == Exporters.FMT_TXT) continue; // 分享不含纯文字稿
            final int fmt = i;
            box.addView(itemRow(R.drawable.ic_share, titles[i], descs[i], new Runnable() {
                @Override
                public void run() {
                    dl.dismiss();
                    if (noteId == null) shareCurrentFormat(fmt);
                    else shareNoteFormat(noteId, fmt);
                }
            }));
        }
        box.addView(actionRow(R.drawable.ic_close, 0xFF9A958A, "取消", new Runnable() {
            @Override
            public void run() {
                dl.dismiss();
            }
        }));
        presentPanel(dl, box, 350f);
    }

    // ---------- 导出：当前编辑器（整页画布） ----------
    private void exportCurrentFormat(int fmt) {
        if (nv == null || nv.strokeCount() == 0) {
            toast("画布为空，无法导出");
            return;
        }
        if (fmt == Exporters.FMT_SVG) {
            exportSvg();
            return;
        }
        if (fmt == Exporters.FMT_JSON) {
            nv.flushSave();
            exportNotesLossless(Collections.singletonList(curId), true);
            return;
        }
        if (fmt == Exporters.FMT_TXT) {
            exportCurrentText();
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
        final int f = fmt;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String msg;
                if (f == Exporters.FMT_PDF) {
                    msg = writePdfFile(Collections.singletonList(bmp), title);
                } else {
                    msg = writePicturesFile(bmp, title, f);
                }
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

    /** 把位图编码为 PNG / JPG / WebP 并写入 MediaStore Pictures/素笺；返回提示文案。 */
    private String writePicturesFile(Bitmap bmp, String title, int fmt) {
        if (bmp == null || !Exporters.isBitmap(fmt)) return "导出失败";
        final int q = fmt == Exporters.FMT_JPG ? Exporters.QUALITY_JPG
                : (fmt == Exporters.FMT_WEBP ? Exporters.QUALITY_WEBP : 100);
        byte[] data = Exporters.encodeBitmap(bmp, fmt, q);
        if (data == null) return "导出失败：编码失败";
        Uri uri = null;
        try {
            String name = safeName(title) + "-" + stampForFile() + "." + Exporters.extOf(fmt);
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, Exporters.mimeOf(fmt));
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/素笺");
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return "导出失败：无法创建文件";
            OutputStream os = getContentResolver().openOutputStream(uri);
            if (os == null) {
                getContentResolver().delete(uri, null, null);
                return "导出失败：无法写入";
            }
            try {
                os.write(data);
                os.flush();
            } finally {
                try {
                    os.close();
                } catch (Throwable ignored) {
                }
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            return "已导出 " + Exporters.nameOf(fmt) + " · " + bmp.getWidth() + "×" + bmp.getHeight() + " → 图片/素笺";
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

    /** 把字节写入 MediaStore Downloads/素笺/<标题>-<时间>.<ext>。 */
    private boolean writeDownloadBytes(byte[] data, String title, String ext, String mime) {
        if (data == null || data.length == 0) return false;
        Uri uri = null;
        try {
            String name = safeName(title) + "-" + stampForFile() + "." + ext;
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/素笺");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return false;
            OutputStream os = getContentResolver().openOutputStream(uri);
            if (os == null) {
                getContentResolver().delete(uri, null, null);
                return false;
            }
            try {
                os.write(data);
                os.flush();
            } finally {
                try {
                    os.close();
                } catch (Throwable ignored) {
                }
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            return true;
        } catch (Throwable t) {
            if (uri != null) {
                try {
                    getContentResolver().delete(uri, null, null);
                } catch (Throwable ignored) {
                }
            }
            return false;
        }
    }

    /** 把一页或多页整页画布位图合成 PDF，写入 Download/素笺；返回提示文案。 */
    private String writePdfFile(List<Bitmap> pages, String title) {
        byte[] pdf = Exporters.buildPdf(pages, title);
        if (pdf == null || pdf.length == 0) return "导出失败：PDF 生成失败";
        if (!writeDownloadBytes(pdf, title, "pdf", "application/pdf")) return "导出失败：无法写入 PDF";
        return "已导出 PDF · " + pages.size() + " 页 · " + Math.max(1, pdf.length / 1024) + " KB → 下载/素笺";
    }

    /** 手稿库单份 / 批量导出统一分发：PDF 走多页合并，其余逐份导出。 */
    private void exportNotesFormat(final List<String> ids, final int fmt, final boolean single) {
        if (ids == null || ids.isEmpty()) {
            toast("没有可导出的手稿");
            return;
        }
        if (fmt == Exporters.FMT_PDF) {
            exportNotesPdfMerged(ids, single);
            return;
        }
        if (fmt == Exporters.FMT_JSON) {
            exportNotesLossless(ids, single);
            return;
        }
        if (fmt == Exporters.FMT_SVG) {
            exportNotesSvg(ids, single);
            return;
        }
        if (fmt == Exporters.FMT_TXT) {
            exportNotesText(ids, single);
            return;
        }
        final ArrayList<String> list = new ArrayList<>(ids);
        final float[] minPage = screenPageDp();
        final int f = fmt;
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                String firstName = "手稿";
                for (String id : list) {
                    NoteStore.NoteData nd = store.read(id);
                    if (nd == null || nd.strokes == null || nd.strokes.isEmpty()) {
                        fail++;
                        continue;
                    }
                    float[] fr = Ink.pageFrame(nd.strokes, minPage[0], minPage[1]);
                    Bitmap bmp = null;
                    if (fr != null) {
                        try {
                            bmp = Ink.renderExportFrame(nd.strokes, nd.paperStyle, nd.paperColor, d, nd.powerSave,
                                    fr[0], fr[1], fr[2], fr[3]);
                        } catch (Throwable ignored) {
                        }
                    }
                    boolean done = false;
                    if (bmp != null) {
                        String msg = writePicturesFile(bmp, nd.title, f);
                        done = msg != null && msg.startsWith("已导出");
                        try {
                            bmp.recycle();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (done) {
                        if (ok == 0) firstName = nd.title;
                        ok++;
                    } else {
                        fail++;
                    }
                }
                final int fok = ok;
                final int ffail = fail;
                final String first = firstName;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        String name = Exporters.nameOf(f);
                        if (fok <= 0) {
                            toast(name + " 导出失败（空白手稿没有笔迹）");
                        } else if (single) {
                            toast("已导出 " + name + "「" + first + "」→ 图片/素笺");
                        } else {
                            toast("已导出 " + name + " " + fok + " 份 → 图片/素笺" + (ffail > 0 ? " · " + ffail + " 份失败" : ""));
                        }
                    }
                });
            }
        }, "sujian-export-img").start();
    }

    /** 手稿库导出 PDF：单手稿单页，批量时把全部有笔迹的手稿合并为一个多页 PDF。 */
    private void exportNotesPdfMerged(final List<String> ids, final boolean single) {
        final ArrayList<String> list = new ArrayList<>(ids);
        final float[] minPage = screenPageDp();
        new Thread(new Runnable() {
            @Override
            public void run() {
                PdfDocument doc = new PdfDocument();
                int pages = 0;
                int skipped = 0;
                String firstName = "手稿";
                String msg;
                try {
                    for (String id : list) {
                        NoteStore.NoteData nd = store.read(id);
                        if (nd == null || nd.strokes == null || nd.strokes.isEmpty()) {
                            skipped++;
                            continue;
                        }
                        float[] fr = Ink.pageFrame(nd.strokes, minPage[0], minPage[1]);
                        Bitmap bmp = null;
                        if (fr != null) {
                            try {
                                bmp = Ink.renderExportFrame(nd.strokes, nd.paperStyle, nd.paperColor, d, nd.powerSave,
                                        fr[0], fr[1], fr[2], fr[3]);
                            } catch (Throwable ignored) {
                            }
                        }
                        boolean added = bmp != null && Exporters.appendPdfPage(doc, bmp, pages + 1);
                        if (bmp != null) {
                            try {
                                bmp.recycle();
                            } catch (Throwable ignored) {
                            }
                        }
                        if (added) {
                            if (pages == 0) firstName = nd.title;
                            pages++;
                        } else {
                            skipped++;
                        }
                    }
                    if (pages == 0) {
                        msg = "导出失败：没有可导出的笔迹";
                    } else {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        doc.writeTo(bos);
                        byte[] pdf = bos.toByteArray();
                        String outTitle = single ? firstName : "素笺手稿合集";
                        if (!writeDownloadBytes(pdf, outTitle, "pdf", "application/pdf")) {
                            msg = "导出失败：无法写入 PDF";
                        } else if (single) {
                            msg = "已导出 PDF「" + firstName + "」· " + Math.max(1, pdf.length / 1024) + " KB → 下载/素笺";
                        } else {
                            msg = "已导出 PDF · 合并 " + pages + " 页" + (skipped > 0 ? " · 跳过 " + skipped + " 份空白" : "")
                                    + " · " + Math.max(1, pdf.length / 1024) + " KB → 下载/素笺";
                        }
                    }
                } catch (Throwable t) {
                    msg = "导出失败：" + t.getClass().getSimpleName();
                } finally {
                    try {
                        doc.close();
                    } catch (Throwable ignored) {
                    }
                }
                final String fm = msg;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(fm);
                    }
                });
            }
        }, "sujian-export-pdf").start();
    }

    // ---------- SVG 矢量导出 ----------
    private void exportSvg() {
        if (nv == null || nv.strokeCount() == 0) {
            toast("画布为空，无法导出");
            return;
        }
        final String title = curTitle;
        final String svg;
        try {
            svg = nv.renderSvg(title);
        } catch (Throwable t) {
            toast("导出失败");
            return;
        }
        if (svg == null) {
            toast("导出失败");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String msg = writeSvgFile(svg, title);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(msg);
                    }
                });
            }
        }, "sujian-svg-export").start();
    }

    /** 批量（或单份）把手稿导出为 SVG 到 Download/素笺/<标题>-<时间>.svg。 */
    private void exportNotesSvg(final List<String> ids, final boolean single) {
        if (ids == null || ids.isEmpty()) {
            toast("没有可导出的手稿");
            return;
        }
        final float[] minPage = screenPageDp();
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                String firstName = "手稿";
                for (String id : ids) {
                    NoteStore.NoteData nd = store.read(id);
                    String svg = null;
                    if (nd != null && nd.strokes != null && !nd.strokes.isEmpty()) {
                        float[] fr = Ink.pageFrame(nd.strokes, minPage[0], minPage[1]);
                        if (fr != null) {
                            svg = Ink.buildSvgFrame(nd.strokes, nd.title, nd.paperStyle, nd.paperColor,
                                    fr[0], fr[1], fr[2], fr[3]);
                        }
                    }
                    if (svg != null && writeSvgFile(svg, nd.title).startsWith("已导出")) {
                        if (ok == 0) firstName = nd.title;
                        ok++;
                    } else {
                        fail++;
                    }
                }
                final int fok = ok;
                final int ffail = fail;
                final String first = firstName;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fok <= 0) {
                            toast("SVG 导出失败（空白手稿没有笔迹）");
                        } else if (single) {
                            toast("已导出 SVG「" + first + "」→ 下载/素笺");
                        } else {
                            toast("已导出 SVG " + fok + " 份 → 下载/素笺" + (ffail > 0 ? " · " + ffail + " 份失败" : ""));
                        }
                    }
                });
            }
        }, "sujian-svg-export").start();
    }

    /** 把 SVG 文本写入 MediaStore Downloads/素笺/<标题>-<时间>.svg。 */
    private String writeSvgFile(String svg, String title) {
        Uri uri = null;
        try {
            String name = safeName(title) + "-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".svg";
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, "image/svg+xml");
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/素笺");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return "导出失败：无法创建文件";
            OutputStream os = getContentResolver().openOutputStream(uri);
            if (os == null) {
                getContentResolver().delete(uri, null, null);
                return "导出失败：无法写入";
            }
            try {
                os.write(svg.getBytes(StandardCharsets.UTF_8));
                os.flush();
            } finally {
                try {
                    os.close();
                } catch (Throwable ignored) {
                }
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            return "已导出 SVG · " + name + " → 下载/素笺";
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

    // ---------- 纯文字稿导出（.txt） ----------
    /** 当前手稿导出纯文字稿：只取文本对象（识别替换 / 手动编辑后的楷体文字），按视觉行排序。 */
    private void exportCurrentText() {
        if (nv == null) return;
        final String text = nv.exportPlainText();
        if (text == null || text.trim().isEmpty()) {
            toast("没有可导出的文字：写完一句后单击笔侧键把笔迹替换成文字，或选中文字编辑后再导出");
            return;
        }
        final String title = curTitle;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String msg = writeTextFile(text, title);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(msg);
                    }
                });
            }
        }, "sujian-export-txt").start();
    }

    /** 手稿库单份 / 批量导出纯文字稿（每份一个 .txt，没有文字的手稿跳过）。 */
    private void exportNotesText(final List<String> ids, final boolean single) {
        final ArrayList<String> list = new ArrayList<>(ids);
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0, fail = 0;
                String firstName = "手稿";
                for (String id : list) {
                    NoteStore.NoteData nd = store.read(id);
                    String text = nd == null ? "" : Ink.plainText(nd.strokes);
                    if (text.trim().isEmpty()) {
                        fail++;
                        continue;
                    }
                    String msg = writeTextFile(text, nd.title);
                    if (msg != null && msg.startsWith("已导出")) {
                        if (ok == 0) firstName = nd.title;
                        ok++;
                    } else {
                        fail++;
                    }
                }
                final int fok = ok, ffail = fail;
                final String first = firstName;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fok <= 0) {
                            toast("没有可导出的文字：先在手稿里单击笔侧键把笔迹替换成文字，再导出文字稿");
                        } else if (single) {
                            toast("已导出纯文字稿「" + first + "」→ 下载/素笺");
                        } else {
                            toast("已导出纯文字稿 " + fok + " 份 → 下载/素笺" + (ffail > 0 ? " · 跳过 " + ffail + " 份无文字" : ""));
                        }
                    }
                });
            }
        }, "sujian-export-txt").start();
    }

    /** 写纯文字稿到 Download/素笺（UTF-8 + CRLF，Windows 记事本/微信都能正常打开）。返回提示文案。 */
    private String writeTextFile(String text, String title) {
        String body = text.replace("\r\n", "\n").replace("\r", "\n");
        int lines = body.isEmpty() ? 0 : body.split("\n", -1).length;
        byte[] data = (body.replace("\n", "\r\n") + "\r\n").getBytes(StandardCharsets.UTF_8);
        if (!writeDownloadBytes(data, title, "txt", "text/plain")) return "导出失败：无法写入文字稿";
        return "已导出纯文字稿 · " + lines + " 行 · " + body.length() + " 字 → 下载/素笺";
    }

    // =====================================================================
    //  分享到微信（PNG / JPG / WebP / SVG / PDF / JSON）
    // =====================================================================
    private static String stampForFile() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
    }

    /** 当前屏幕在 100% 缩放下的世界尺寸（dp），作为手稿库分享/批量导出的最小整页画布。 */
    private float[] screenPageDp() {
        float dens = d > 0f ? d : 1f;
        float mw = 960f, mh = 640f;
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            if (dm != null) {
                if (dm.density > 0f) dens = dm.density;
                if (dm.widthPixels > 0) mw = dm.widthPixels / dens;
                if (dm.heightPixels > 0) mh = dm.heightPixels / dens;
            }
        } catch (Throwable ignored) {
        }
        return new float[]{Math.max(1f, mw), Math.max(1f, mh)};
    }

    private void cleanupShareDir(File dir) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return;
            long cutoff = System.currentTimeMillis() - 24L * 3600L * 1000L;
            for (File f : fs) {
                if (f.isFile() && f.lastModified() < cutoff) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private File writeShareBytes(byte[] data, String name) {
        if (data == null || data.length == 0 || name == null) return null;
        try {
            File dir = ShareProvider.shareDir(this);
            cleanupShareDir(dir);
            File f = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(data);
                fos.flush();
            } finally {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 把位图编码为指定格式（PNG / JPG / WebP）并写入分享缓存目录。 */
    private File writeShareBitmap(Bitmap bmp, String name, int fmt) {
        if (bmp == null || !Exporters.isBitmap(fmt)) return null;
        int q = fmt == Exporters.FMT_JPG ? Exporters.QUALITY_JPG
                : (fmt == Exporters.FMT_WEBP ? Exporters.QUALITY_WEBP : 100);
        return writeShareBytes(Exporters.encodeBitmap(bmp, fmt, q), name);
    }

    private File writeShareText(String text, String name) {
        if (text == null) return null;
        try {
            File dir = ShareProvider.shareDir(this);
            cleanupShareDir(dir);
            File f = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } finally {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 通过临时授权的 content:// 把缓存文件发给微信；未安装微信则退回系统分享选择器。 */
    private void shareToWechat(File f, String mime, String title) {
        if (f == null || !f.exists()) {
            toast("分享失败：无法生成分享文件");
            return;
        }
        try {
            Uri uri = ShareProvider.uriFor(f);
            String t = (title == null || title.trim().isEmpty()) ? "素笺手稿" : title.trim();
            Intent it = new Intent(Intent.ACTION_SEND);
            it.setType(mime);
            it.putExtra(Intent.EXTRA_STREAM, uri);
            it.putExtra(Intent.EXTRA_SUBJECT, t);
            it.putExtra(Intent.EXTRA_TEXT, t + " · 素笺手稿");
            it.setClipData(ClipData.newRawUri(t, uri));
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent wechat = new Intent(it);
            wechat.setPackage("com.tencent.mm");
            if (wechat.resolveActivity(getPackageManager()) != null) {
                startActivity(wechat);
                toast("正在分享到微信 · " + t);
            } else {
                startActivity(Intent.createChooser(it, "分享到"));
                toast("已打开发送方式 · " + t);
            }
        } catch (Throwable ex) {
            toast("分享失败：" + ex.getClass().getSimpleName());
        }
    }

    /** 分享当前编辑器手稿到微信：按格式渲染整页画布 / 源文件到缓存并调起分享。 */
    private void shareCurrentFormat(final int fmt) {
        if (nv == null || nv.strokeCount() == 0) {
            toast("画布为空，无法分享");
            return;
        }
        final String title = curTitle;
        if (fmt == Exporters.FMT_SVG) {
            shareCurrentSvg();
            return;
        }
        if (fmt == Exporters.FMT_JSON) {
            nv.flushSave();
            final String json = store.exportJson(curId);
            if (json == null) {
                toast("分享失败");
                return;
            }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final File f = writeShareText(json, shareFileName(title, "json"));
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            shareToWechat(f, Exporters.mimeOf(fmt), title);
                        }
                    });
                }
            }, "sujian-share-json").start();
            return;
        }
        final Bitmap bmp;
        try {
            bmp = nv.renderExport();
        } catch (Throwable t) {
            toast("分享失败");
            return;
        }
        if (bmp == null) {
            toast("分享失败");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                File f = null;
                if (fmt == Exporters.FMT_PDF) {
                    byte[] pdf = Exporters.buildPdf(Collections.singletonList(bmp), title);
                    try {
                        bmp.recycle();
                    } catch (Throwable ignored) {
                    }
                    if (pdf != null && pdf.length > 0) {
                        f = writeShareBytes(pdf, shareFileName(title, "pdf"));
                    }
                } else {
                    f = writeShareBitmap(bmp, shareFileName(title, Exporters.extOf(fmt)), fmt);
                    try {
                        bmp.recycle();
                    } catch (Throwable ignored) {
                    }
                }
                final File ff = f;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        shareToWechat(ff, Exporters.mimeOf(fmt), title);
                    }
                });
            }
        }, "sujian-share-file").start();
    }

    private void shareCurrentSvg() {
        if (nv == null || nv.strokeCount() == 0) {
            toast("画布为空，无法分享");
            return;
        }
        final String title = curTitle;
        final String svg;
        try {
            svg = nv.renderSvg(title);
        } catch (Throwable t) {
            toast("分享失败");
            return;
        }
        if (svg == null) {
            toast("分享失败");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final File f = writeShareText(svg, shareFileName(title, "svg"));
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        shareToWechat(f, "image/svg+xml", title);
                    }
                });
            }
        }, "sujian-share-svg").start();
    }

    /** 手稿库卡片分享到微信：按格式从存储读出手稿并渲染整页画布 / 源文件到缓存。 */
    private void shareNoteFormat(final String id, final int fmt) {
        final float density = d;
        final float[] minPage = screenPageDp();
        new Thread(new Runnable() {
            @Override
            public void run() {
                NoteStore.NoteData nd = store.read(id);
                if (nd == null || nd.strokes == null || nd.strokes.isEmpty()) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            toast("空白手稿没有可分享的笔迹");
                        }
                    });
                    return;
                }
                final String title = nd.title;
                File f = null;
                try {
                    if (fmt == Exporters.FMT_SVG) {
                        float[] fr = Ink.pageFrame(nd.strokes, minPage[0], minPage[1]);
                        String svg = fr == null ? null : Ink.buildSvgFrame(nd.strokes, title, nd.paperStyle,
                                nd.paperColor, fr[0], fr[1], fr[2], fr[3]);
                        f = writeShareText(svg, shareFileName(title, "svg"));
                    } else if (fmt == Exporters.FMT_JSON) {
                        String json = store.exportJson(id);
                        f = writeShareText(json, shareFileName(title, "json"));
                    } else {
                        float[] fr = Ink.pageFrame(nd.strokes, minPage[0], minPage[1]);
                        Bitmap bmp = null;
                        if (fr != null) {
                            try {
                                bmp = Ink.renderExportFrame(nd.strokes, nd.paperStyle, nd.paperColor, density, nd.powerSave,
                                        fr[0], fr[1], fr[2], fr[3]);
                            } catch (Throwable ignored) {
                            }
                        }
                        if (bmp != null) {
                            if (fmt == Exporters.FMT_PDF) {
                                byte[] pdf = Exporters.buildPdf(Collections.singletonList(bmp), title);
                                if (pdf != null && pdf.length > 0) {
                                    f = writeShareBytes(pdf, shareFileName(title, "pdf"));
                                }
                            } else {
                                f = writeShareBitmap(bmp, shareFileName(title, Exporters.extOf(fmt)), fmt);
                            }
                            try {
                                bmp.recycle();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                final File ff = f;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        shareToWechat(ff, Exporters.mimeOf(fmt), title);
                    }
                });
            }
        }, "sujian-share-note").start();
    }

    // =====================================================================
    //  无损导出 / 导入（.json = 原始手稿 JSON，可无损还原）
    // =====================================================================
    private void exportNotesLossless(final List<String> ids, final boolean single) {
        if (ids == null || ids.isEmpty()) {
            toast("没有可导出的手稿");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                String firstName = "手稿";
                for (String id : ids) {
                    String json = store.exportJson(id);
                    NoteStore.NoteData nd = json == null ? null : store.read(id);
                    if (json == null || nd == null) {
                        fail++;
                        continue;
                    }
                    if (writeSujianFile(json, nd.title)) {
                        if (ok == 0) firstName = nd.title;
                        ok++;
                    } else {
                        fail++;
                    }
                    // 无损备份统一使用标准 JSON 格式，扩展名 .json
                }
                final int fok = ok;
                final int ffail = fail;
                final String first = firstName;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fok <= 0) {
                            toast("无损导出失败");
                        } else if (single) {
                            toast("已无损导出「" + first + "」→ 下载/素笺 · 可再次导入");
                        } else {
                            toast("已无损导出 " + fok + " 份 → 下载/素笺" + (ffail > 0 ? " · " + ffail + " 份失败" : "") + " · 可导入恢复");
                        }
                    }
                });
            }
        }, "sujian-lossless-export").start();
    }

    /** 把原始手稿 JSON 写入 MediaStore Downloads/素笺/<标题>-<时间>.json。 */
    private boolean writeSujianFile(String json, String title) {
        Uri uri = null;
        try {
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            String name = safeName(title) + "-" + stamp + ".json";
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, "application/json");
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/素笺");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return false;
            OutputStream os = getContentResolver().openOutputStream(uri);
            if (os == null) {
                getContentResolver().delete(uri, null, null);
                return false;
            }
            try {
                os.write(json.getBytes(StandardCharsets.UTF_8));
                os.flush();
            } finally {
                try {
                    os.close();
                } catch (Throwable ignored) {
                }
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            return true;
        } catch (Throwable t) {
            if (uri != null) {
                try {
                    getContentResolver().delete(uri, null, null);
                } catch (Throwable ignored) {
                }
            }
            return false;
        }
    }

    // ---------- 整库 zip 备份 / 恢复（SAF，不需要存储权限） ----------
    private void exportLibraryBackup() {
        if (inEditor && nv != null) nv.flushSave();
        Intent it = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("application/zip");
        it.putExtra(Intent.EXTRA_TITLE, "素笺手稿库备份-" + stampForFile() + ".zip");
        try {
            startActivityForResult(it, REQ_BACKUP_EXPORT);
        } catch (Throwable t) {
            toast("无法打开文件保存器");
        }
    }

    private void importLibraryBackup() {
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("*/*");
        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(it, REQ_BACKUP_IMPORT);
        } catch (Throwable t) {
            toast("无法打开文件选择器");
        }
    }

    private void pickImage() {
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("image/*");
        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(it, REQ_PICK_IMAGE);
        } catch (Throwable t) {
            toast("无法打开图片选择器");
        }
    }

    private void pickImportFiles() {
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("*/*");
        it.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(it, REQ_IMPORT);
        } catch (Throwable t) {
            toast("无法打开文件选择器");
        }
    }

    private String readUriText(Uri uri) {
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            long total = 0;
            while ((r = in.read(buf)) > 0) {
                total += r;
                if (total > 64L * 1024 * 1024) return null;
                bos.write(buf, 0, r);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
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
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            String mime = null;
            try {
                mime = getContentResolver().getType(uri);
            } catch (Throwable ignored) {
            }
            final String fm = mime;
            toast("正在导入图片…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final String name = store.importImageUri(MainActivity.this, uri, fm);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (name == null) {
                                toast("图片导入失败：无法读取所选图片");
                                return;
                            }
                            if (nv != null && inEditor) nv.insertImage(name);
                            else toast("已导入图片");
                        }
                    });
                }
            }, "sujian-image-import").start();
            return;
        }
        if (requestCode == REQ_BACKUP_EXPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            toast("正在打包手稿库备份…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final int[] res = {0, 0};
                    OutputStream os = null;
                    try {
                        os = getContentResolver().openOutputStream(uri, "w");
                        if (os != null) res[0] = store.writeBackup(os);
                    } catch (Throwable t) {
                        res[1] = 1;
                    } finally {
                        if (os != null) {
                            try {
                                os.flush();
                                os.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (res[1] == 0) toast("已备份 " + res[0] + " 份手稿（zip）");
                            else toast("备份失败：无法写入所选位置");
                        }
                    });
                }
            }, "sujian-backup-export").start();
            return;
        }
        if (requestCode == REQ_BACKUP_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            toast("正在从备份恢复…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final NoteStore.RestoreStats[] out = new NoteStore.RestoreStats[1];
                    InputStream in = null;
                    try {
                        in = getContentResolver().openInputStream(uri);
                        if (in != null) out[0] = store.restoreBackup(in, d);
                    } catch (Throwable ignored) {
                    } finally {
                        if (in != null) {
                            try {
                                in.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            refreshLibrary();
                            NoteStore.RestoreStats st = out[0];
                            if (st == null) {
                                toast("恢复失败：不是有效的素笺整库备份 zip");
                            } else {
                                StringBuilder sb = new StringBuilder("已恢复 " + st.notes + " 份手稿");
                                if (st.folders > 0) sb.append(" · 补建 " + st.folders + " 个文件夹");
                                if (st.media > 0) sb.append(" · 恢复图片 " + st.media + " 张");
                                if (st.skipped > 0) sb.append(" · 跳过 " + st.skipped + " 份较旧或相同");
                                if (st.failed > 0) sb.append(" · 失败 " + st.failed);
                                toast(sb.toString());
                            }
                        }
                    });
                }
            }, "sujian-backup-import").start();
            return;
        }
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK || data == null) return;
        final ArrayList<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        final String targetFolder = targetFolderForNew();
        toast("正在导入 " + uris.size() + " 份手稿…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                for (Uri u : uris) {
                    String txt = readUriText(u);
                    NoteStore.Meta m = txt == null ? null : store.importJson(txt, d, targetFolder);
                    if (m != null) ok++;
                    else fail++;
                }
                final int fok = ok;
                final int ffail = fail;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        refreshLibrary();
                        if (fok > 0) {
                            toast("已无损导入 " + fok + " 份手稿" + (ffail > 0 ? " · " + ffail + " 份失败" : ""));
                        } else {
                            toast("导入失败：不是有效的素笺手稿 JSON 备份");
                        }
                    }
                });
            }
        }, "sujian-lossless-import").start();
    }

    /** 分享缓存文件名直接采用手稿文件名（标题）加扩展名，微信等接收方看到的就是手稿名。 */
    private String shareFileName(String title, String ext) {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) t = "素笺手稿";
        return safeName(t) + "." + ext;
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
        if (libSelectMode) {
            exitLibSelect();
            return;
        }
        if (!inEditor && libFolder != null) {
            libFolder = null;
            refreshLibrary();
            return;
        }
        if (inEditor) {
            if (menuOpen) {
                closeMenu(true);
                return;
            }
            if (toolPopupOpen) {
                closeToolPopup(false);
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
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (inEditor && nv != null && (act == MotionEvent.ACTION_HOVER_ENTER
                || act == MotionEvent.ACTION_HOVER_MOVE || act == MotionEvent.ACTION_HOVER_EXIT)) {
            if (nv.onStylusHover(ev)) return true;
        }
        return super.dispatchGenericMotionEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (inEditor && nv != null) {
            nv.noteKeySignal(event);
            if (NoteView.isStylusButtonKey(kc) && nv.onStylusButtonKey(kc, event)) return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (inEditor) {
            if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (menuOpen) closeMenu(true);
                else if (toolPopupOpen) closeToolPopup(false);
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
                        selectTool(TOOL_PEN);
                        return true;
                    case KeyEvent.KEYCODE_H:
                        selectTool(TOOL_HL);
                        return true;
                    case KeyEvent.KEYCODE_E:
                        selectTool(TOOL_ERASER);
                        return true;
                    case KeyEvent.KEYCODE_V:
                    case KeyEvent.KEYCODE_S:
                        selectTool(TOOL_SELECT);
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

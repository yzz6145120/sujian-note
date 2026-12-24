# 素笺（Sujian）· OPPO Pad Mini 手写笔记

本地优先、零第三方依赖的原生 Android 手写笔记 App（纯 Java，无 Gradle / AndroidX / Kotlin）。
包名 `com.sujian.note` · minSdk 29 · targetSdk 35 · versionName 1.2.1 · 唯一权限 `VIBRATE`。

## 功能一览

- **无限画布**：15%–600% 缩放（双指以中点为锚），单指拖动平移；支持横屏 / 竖屏自动旋转（`sensor`，旋转时保持视口中心，适应视图下自动重新适配）。
- **纸张 · 背景**：新建手稿默认 **横格线**；菜单「纸张 · 背景」可选 **点阵纸 / 横格线 / 空白（无底纹）**，背景色提供 8 种浅色预设（宣纸 / 米白 / 纯白 / 淡青 / 淡粉 / 淡黄 / 护眼绿 / 灰蓝）+ 自定义取色；背景随每份手稿单独保存，画布、缩略图与所有导出格式保持一致。
- **画笔 / 荧光笔颜色**：各 5 个预设（黑 `#1f1e1b` / 红 `#c8432b` / 蓝 `#27486b` / 绿 `#4c8a52` / 黄 `#d9a521`；荧光笔为对应亮色）+ 「＋」自定义调色，调好的颜色作为第 6 个色块保存在对应笔上；旧手稿中的其他预设色自动迁移为自定义色。3 档粗细（新建手稿默认 **中号**）；压感变宽（`0.22 + 0.92·p^1.18`）；可选**笔锋**：压感驱动提按 + 非对称起收笔（起笔几乎保持压力宽度、仅轻收，收笔出锋，端部粗细随落/抬笔压力自适应，不再把两端对称夹细成纺锤形），变宽轮廓按弧长重采样（步长约 1.8 世界单位）使宽度过渡平滑。
- **荧光笔**：独立离屏层 `MULTIPLY` 正片叠底，3 档宽（12/22/34），alpha 0.52。
- **橡皮**：局部擦除（胶囊杀点拆段）与整笔擦除，3 档半径（6/11/18），连续擦除一步撤销；橡皮模式下笔尖悬停 / 擦除时显示圆形落点指示环（直径 = 实际擦除范围，整笔擦除为虚线环），按住侧键悬空同样显示；橡皮模式下笔尖双击回到画笔。
- **选择**：套索圈选；闭合圈停住 520ms 自动切选择并圈中笔迹（若未停住就抬笔或移开笔尖，则不触发，**该笔照常保留**不丢笔）；拖动移动；**选区四角显示缩放手柄，拖动任意手柄以对角为锚点等比缩放**；工具面板 / 菜单另有「缩小 80% / 放大 125%」按钮；改色、复制（+22 偏移）、删除；笔尖双击回画笔。
- **顶部工具栏**：屏幕最上方 4 个工具键（画笔 / 荧光笔 / 橡皮 / 选择）。单击未选中的工具键直接切换；再次单击当前已选中的工具键，才在其下方展开二级菜单（颜色 / 粗细 / 笔锋 / 橡皮大小与模式 / 选区操作）。
- **手写笔侧键（笔身按钮）**：按住侧键落笔 / 书写中途按下 = 临时橡皮（松开即停，不改工具栏；临时擦除期间工具坞橡皮图标同步高亮，松手恢复画笔；侧键 KeyEvent 抬起丢失时由悬停/触控按键态兜底释放，不会卡在橡皮）；悬空单击 = 画笔（或荧光笔）↔ 橡皮切换；悬空双击 = 画笔在红色（朱砂 `#c8432b`）与黑色（墨黑 `#1f1e1b`）之间切换（橡皮 / 选择下先切回画笔），荧光笔双击切换上一个荧光色。同时兼容 `MotionEvent` 的 `BUTTON_STYLUS_*`、Android 14+ 的 `KEYCODE_STYLUS_BUTTON_*` 与 OPPO Pencil 3 的按键 `KEY_F21`（Android 16+ `KEYCODE_F21 = 334`，并兼容 F22~F24）。
- **手势**：双指轻触撤销、手掌抑制、单指轻点在非选择模式无动作。
- **历史**：快照式 50 步撤销 / 重做。
- **手稿库**：`filesDir/notes/<id>.json`（v2 原子写 `.tmp` + sync + rename）、缩略图 PNG、新建 / 重命名 / 复制 / 删除、旧 prefs 数据迁移；支持批量管理（进入选择模式 / 长按卡片进入，多选、全选、批量导出（PNG / JPG / WebP / SVG / 合并 PDF / JSON）、批量复制、批量删除）。
- **菜单**：右侧 294dp 玻璃面板整合全部设置与操作；**隐藏界面**沉浸书写（右缘小把手恢复）。
- **导出**：编辑器菜单「导出…」、手稿卡片「导出…」、手稿库批量「导出…」统一进入格式面板，支持 6 种格式（`Exporters.java`），内容均为**整页画布**（编辑器：当前可见画布整页 ∪ 全部笔迹包围盒+40 留白；手稿库 / 批量：以笔迹为中心、至少铺满当前屏幕 dp 尺寸的整页纸张），含纸张底纹与背景色，无需存储权限：
  - **PNG**：无损位图，2× 渲染、长边 ≤3600px、面积 ≤16MP → `Pictures/素笺/<标题>-yyyyMMdd-HHmmss.png`（`image/png`，MediaStore）；
  - **JPG**：有损压缩（质量 92），体积更小，适合聊天 / 打印 → `Pictures/素笺/*.jpg`（`image/jpeg`）；
  - **WebP**：高压缩比（质量 90，API 30+ `WEBP_LOSSY`，API 29 回退 `WEBP`）→ `Pictures/素笺/*.webp`（`image/webp`）；
  - **SVG 矢量**：每笔为变宽轮廓 path + 两端圆帽，纸色渐变底 + 点阵 / 横格线 pattern（或空白），荧光笔层 `mix-blend-mode:multiply` + `fill-opacity 0.52`（与画布渲染同序同几何，`Ink.halfWidths` 共用，任意放大不失真）→ `Download/素笺/<标题>-yyyyMMdd-HHmmss.svg`（`image/svg+xml`）；
  - **PDF 文档**：`android.graphics.pdf.PdfDocument` 生成，页面按画布比例适配 A4 长边（横图横页 / 竖图竖页、无白边；位图长边超过 2400px 先等比缩小以控制内存），单份导出即一页 → `Download/素笺/<标题>-yyyyMMdd-HHmmss.pdf`（`application/pdf`）；**手稿库多选批量 PDF 自动合并为一个多页 PDF**（空白手稿跳过，文件名为 `素笺手稿合集-<时间>.pdf`）；
  - **无损 JSON**：把原始手稿 JSON 原样写入 `Download/素笺/<标题>-yyyyMMdd-HHmmss.json`（`application/json`），保留全部点列、压感、笔色、粗细、工具、背景与视图设置，可在手稿库「导入」中单选 / 多选重新导入恢复（SAF，无需存储权限；兼容早期导出的 `.sujian` 文件）。
- **分享到微信**：编辑器菜单 ⋯ 或手稿卡片菜单「分享到微信…」→ 选择格式：PNG / JPG / WebP / SVG / PDF / 无损 JSON；分享内容为**整页画布**（含整张纸张背景与全部笔迹，不是截图或笔迹裁剪图）或对应源文件；分享文件直接以手稿标题命名（`<标题>.<扩展名>`，不加时间戳，`ShareProvider.query` 返回 `DISPLAY_NAME`/`SIZE`）；文件暂存于 `cache/share`，经内置只读 `ShareProvider`（`content://com.sujian.note.share/…` + 临时读授权，支持 `image/png` / `image/jpeg` / `image/webp` / `image/svg+xml` / `application/pdf` / `application/json`）直发微信，未安装微信时退回系统分享选择器；无需额外存储权限。
- **设备适配**：沉浸隐藏系统栏、挖孔全屏、`preferredDisplayModeId` 选最高刷新率（144Hz），省电模式切 60Hz 并关底纹 / 高光；横竖屏均自适应（顶栏标题限宽、工具弹层与右侧面板按屏宽收紧、弹层打开时暂隐 HUD 与选区条防遮挡）。
- **快捷键**：Ctrl/⌘+Z、Ctrl/⌘+Shift+Z、Ctrl+Y；P/H/E/V/S；1/2/4；[ ]；T；0；F；+/-；Esc。

## 目录结构

```
android/
  build_apk.sh                 一键构建脚本（aapt2 → javac → D8 → 打包对齐 → apksig 签名）
  app/src/
    AndroidManifest.xml
    com/sujian/note/
      Ink.java               笔迹模型、序列化、几何、渲染、缩略图
      NoteStore.java         手稿库（list/read/write/delete/create/rename/缩略图/迁移）
      NoteView.java          SurfaceView + 渲染线程 + 相机 + 输入状态机 + 历史 + 保存 + HUD + 导出渲染
      MainActivity.java      窗口/刷新率、手稿库、编辑器外壳、整合菜单、对话框、导出、快捷键
      ColorPickerDialog.java 自定义取色对话框（RGB SeekBar + HEX 输入 + 5 色快选）
      SparkView.java         HUD 波形小控件
      Exporters.java         导出格式（PNG/JPG/WebP/SVG/PDF/JSON）定义、位图编码、PDF 生成与多页合并
      ShareProvider.java     只读 ContentProvider（cache/share 下的 PNG/JPG/WebP/SVG/PDF/JSON 临时分享给微信）
      Ui.java                dp / 圆角 / 玻璃材质 / 字体 / 图标 tint / 压力条
    res/drawable/            20 个 24dp 线性矢量图标 + 自适应启动图标前景
    res/mipmap-anydpi-v26/   自适应启动图标
    res/values/colors.xml
tools/
  pack_apk.py                打入 classes.dex + resources.arsc 4 字节对齐（zipalign 等价）
  SignApk.java / VerifyApk.java  基于 apksig 的 v2/v3 签名与校验
  dl/ bt/                    本地下载的编译依赖（不入库，见下）
```

## 构建

```bash
bash android/build_apk.sh
# 产物: android/build/sujian-1.2.1.apk
```

构建链为「零 Gradle」手工流水线，需要以下本地工具（均不入库）：

| 组件 | 来源 / 位置 |
|---|---|
| JDK（javac / java / keytool） | DevEco Studio 自带 JBR：`/d/APP/DevEco Studio/jbr/bin`（可用环境变量 `JBR` 覆盖） |
| `javac` | 以 `-source 8 -target 8 -cp android-all.jar` 编译 |
| `tools/dl/android-all.jar` | Robolectric `org.robolectric:android-all:15-robolectric-12650502`（作编译 classpath / D8 lib / aapt2 `-I` 框架资源） |
| `tools/dl/r8.jar` | `com.android.tools:r8`（`com.android.tools.r8.D8`） |
| `tools/dl/apksig.jar` | `com.android.tools.build:apksig`（v2/v3 签名与校验） |
| `tools/bt/aapt2.exe` | 从 `com.android.tools.build:aapt2`（Windows 分类器）jar 中解出 |
| `python` | 运行 `tools/pack_apk.py` |

签名密钥 `android/keystore/sujian.p12` 由脚本首次运行时用 `keytool` 生成（PKCS12，别名 `sujian`），
已在 `.gitignore` 中排除，**不要入库**。签名输出为 v2（`0x7109871a`）+ v3（`0xf05368c0`）双块。

## 安装到平板

```bash
ADB="/c/Program Files/Oppo Connect/daemon/bin/adb.exe"   # 本机 OPPO 互联自带 adb，不在 PATH
"$ADB" devices                                            # 确认设备在线
"$ADB" install -r android/build/sujian-1.2.1.apk
"$ADB" shell am start -n com.sujian.note/.MainActivity
```

## 数据格式（v2）

`filesDir/notes/<id>.json`：
`{v:2, id, title, updatedAt, strokes:[{i,t,c,s,tp,p:[x*100,y*100,p*1000,...]}], tool, pen:{color,custom,size,taper}, hl:{color,custom,size}, eraser:{whole,size}, powerSave, hudVisible, paper:{style,color}, view:{vs,vtx,vty,fitted}}`
缩略图：`filesDir/notes/<id>.png`（480×278，最大放大 2.2）。

## 关键参数

世界单位 = CSS px，屏幕 = 世界 × vs + (vtx, vty)，100% ⇒ vs = density。
笔宽 2.2/4.4/8.8 · 荧光 12/22/34 · 橡皮半径 6/11/18 · 点阵间距 28 世界单位 · 采样丢弃阈值 0.35dp · 压感平滑（加力 0.55 / 收力 0.38）· 笔锋：起笔 min(10%, 0.9·base+1.5)、收笔 min(26%, 2.2·base+5)、起笔下限 0.55+0.35·p0、收笔下限 0.15+0.35·p1 ·
闭合圈：≥8 点、bbox ≥48dp、周长 ≥150dp、距起点 ≤26dp、静止 55ms 起环、HOLD 520ms、移开 >14dp 取消、冷却 120ms ·
笔尖双击 <360ms / <28dp · 套索轻点 <6dp 且 <240ms · 单指平移 >5dp · 双指 >8dp · 双指轻触 <8dp / <380ms · 选区拖动 >3dp · 历史 50 步 · 保存防抖 280ms · 导出留白 40。

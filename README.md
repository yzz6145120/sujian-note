# 素笺（Sujian）· OPPO Pad Mini 手写笔记

本地优先、零第三方依赖的原生 Android 手写笔记 App（纯 Java，无 Gradle / AndroidX / Kotlin）。
包名 `com.sujian.note` · minSdk 29 · targetSdk 35 · versionName 1.1.0 · 唯一权限 `VIBRATE`。

## 功能一览

- **无限画布**：自绘纸面暖色渐变 + 点阵；15%–600% 缩放（双指以中点为锚），单指拖动平移。
- **画笔**：墨黑 / 朱砂 / 黛蓝 + 自定义取色；3 档粗细；压感变宽（0.33 + 1.05·p^1.08）；可选笔锋。
- **荧光笔**：独立离屏层 `MULTIPLY` 正片叠底，3 档宽（12/22/34），alpha 0.52。
- **橡皮**：局部擦除（胶囊杀点拆段）与整笔擦除，3 档半径（12/22/36），连续擦除一步撤销。
- **选择**：套索圈选；闭合圈停住 520ms 自动切选择并圈中笔迹；拖动移动、改色、复制（+22 偏移）、删除；笔尖双击回画笔。
- **手势**：双指轻触撤销、手掌抑制、单指轻点在非选择模式无动作。
- **历史**：快照式 50 步撤销 / 重做。
- **手稿库**：`filesDir/notes/<id>.json`（v2 原子写 `.tmp` + sync + rename）、缩略图 PNG、新建 / 重命名 / 复制 / 删除、旧 prefs 数据迁移。
- **菜单**：右侧 294dp 玻璃面板整合全部设置与操作；**隐藏界面**沉浸书写（右缘小把手恢复）。
- **导出**：笔迹包围盒 + 40 留白，2× 渲染，长边 ≤3600px，写入 `Pictures/素笺/<标题>-yyyyMMdd-HHmm.png`（MediaStore，无需存储权限）。
- **平板适配**：沉浸隐藏系统栏、挖孔全屏、`preferredDisplayModeId` 选最高刷新率（144Hz），省电模式切 60Hz 并关点阵 / 高光。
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
      ColorPickerDialog.java 自定义取色对话框（RGB SeekBar + HEX 输入 + 12 色快选）
      SparkView.java         HUD 波形小控件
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
# 产物: android/build/sujian-1.1.0.apk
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
"$ADB" install -r android/build/sujian-1.1.0.apk
"$ADB" shell am start -n com.sujian.note/.MainActivity
```

## 数据格式（v2）

`filesDir/notes/<id>.json`：
`{v:2, id, title, updatedAt, strokes:[{i,t,c,s,tp,p:[x*100,y*100,p*1000,...]}], tool, pen:{color,custom,size,taper}, hl:{color,custom,size}, eraser:{whole,size}, powerSave, hudVisible, view:{vs,vtx,vty,fitted}}`
缩略图：`filesDir/notes/<id>.png`（480×278，最大放大 2.2）。

## 关键参数

世界单位 = CSS px，屏幕 = 世界 × vs + (vtx, vty)，100% ⇒ vs = density。
笔宽 2.2/4.4/8.8 · 荧光 12/22/34 · 橡皮半径 12/22/36 · 点阵间距 28 世界单位 · 采样丢弃阈值 0.35dp · 压感 EMA 0.3/0.7 ·
闭合圈：≥8 点、bbox ≥48dp、周长 ≥150dp、距起点 ≤26dp、静止 55ms 起环、HOLD 520ms、移开 >14dp 取消、冷却 120ms ·
笔尖双击 <360ms / <28dp · 套索轻点 <6dp 且 <240ms · 单指平移 >5dp · 双指 >8dp · 双指轻触 <8dp / <380ms · 选区拖动 >3dp · 历史 50 步 · 保存防抖 280ms · 导出留白 40。

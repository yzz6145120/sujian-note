# 素笺（Sujian）· OPPO Pad Mini 手写笔记

本地优先、不联网的原生 Android 手写笔记 App（纯 Java，无 Gradle / AndroidX / Kotlin；唯一第三方运行时是 ONNX Runtime，只用于手写识别 Beta 在设备本地推理）。
包名 `com.sujian.note` · minSdk 29 · targetSdk 35 · versionName 1.8.0 · 权限只有 `VIBRATE`（无网络权限）。

## 功能一览

- **无限画布**：15%–600% 缩放（双指以中点为锚），单指拖动平移；支持横屏 / 竖屏自动旋转（`sensor`，旋转时保持视口中心，适应视图下自动重新适配）。
- **纸张 · 背景**：新建手稿默认 **横格线**；菜单「纸张 · 背景」可选 **点阵纸 / 横格线 / 空白（无底纹）**，背景色提供 8 种浅色预设（宣纸 / 米白 / 纯白 / 淡青 / 淡粉 / 淡黄 / 护眼绿 / 灰蓝）+ 自定义取色；背景随每份手稿单独保存，画布、缩略图与所有导出格式保持一致。
- **画笔 / 荧光笔颜色**：各 5 个预设（黑 `#1f1e1b` / 红 `#c8432b` / 蓝 `#27486b` / 绿 `#4c8a52` / 黄 `#d9a521`；荧光笔为对应亮色）+ 「＋」自定义调色，调好的颜色作为第 6 个色块保存在对应笔上；旧手稿中的其他预设色自动迁移为自定义色。3 档粗细（新建手稿默认 **中号**）；压感变宽（`0.22 + 0.92·p^1.18`）；可选**笔锋**：压感驱动提按 + 非对称起收笔（起笔几乎保持压力宽度、仅轻收，收笔出锋，端部粗细随落/抬笔压力自适应，不再把两端对称夹细成纺锤形），变宽轮廓按弧长重采样（步长约 1.8 世界单位）使宽度过渡平滑。
- **荧光笔**：独立离屏层 `MULTIPLY` 正片叠底，3 档宽（12/22/34），alpha 0.52。
- **橡皮**：局部擦除（胶囊杀点拆段）与整笔擦除，3 档半径（6/11/18），连续擦除一步撤销；橡皮模式下笔尖悬停 / 擦除时显示圆形落点指示环（直径 = 实际擦除范围，整笔擦除为虚线环），按住侧键悬空同样显示；橡皮模式下笔尖双击回到画笔。
- **选择**：套索圈选；闭合圈停住 520ms 自动切选择并圈中笔迹（若未停住就抬笔或移开笔尖，则不触发，**该笔照常保留**不丢笔）；拖动移动；**选区四角显示缩放手柄，拖动任意手柄以对角为锚点等比缩放**；工具面板 / 菜单另有「缩小 80% / 放大 125%」按钮；改色、复制（+22 偏移）、删除；**选择模式下笔尖双击落在文本对象上 = 编辑文字，双击空白处仍照旧回画笔**；选区条在有文本对象被选中时多出「编辑文字」；笔尖双击回画笔。
- **文本对象编辑**：识别替换或改字后的楷体文字可原位改内容——双击文字或选区条「编辑文字」弹出输入框（预填当前文字），保存即原位更新（字号/位置/颜色不变，过长时按框高自动适配）：内容清空再保存 = 删除这段文字；两者都算一步撤销；选区拖动 / 缩放 / 改色 / 复制 / 删除照旧；改完换行符会被替换为空格。
- **顶部工具栏**：屏幕最上方 4 个工具键（画笔 / 荧光笔 / 橡皮 / 选择）。单击未选中的工具键直接切换；再次单击当前已选中的工具键，才在其下方展开二级菜单（颜色 / 粗细 / 笔锋 / 橡皮大小与模式 / 选区操作）。
- **手写笔侧键（笔身按钮）**：按住侧键落笔 / 书写中途按下 = 临时橡皮（松开即停，不改工具栏；临时擦除期间工具坞橡皮图标同步高亮，松手恢复画笔；侧键 KeyEvent 抬起丢失时由悬停/触控按键态兜底释放，不会卡在橡皮）；悬空单击 = 画笔（或荧光笔）↔ 橡皮切换；悬空双击 = 画笔在红色（朱砂 `#c8432b`）与黑色（墨黑 `#1f1e1b`）之间切换（橡皮 / 选择下先切回画笔），荧光笔双击切换上一个荧光色。同时兼容 `MotionEvent` 的 `BUTTON_STYLUS_*`、Android 14+ 的 `KEYCODE_STYLUS_BUTTON_*` 与 OPPO Pencil 3 的按键 `KEY_F21`（Android 16+ `KEYCODE_F21 = 334`，并兼容 F22~F24）。
- **图形规整**：画笔二级菜单「图形规整 · 开 / 关」（默认开，随手稿保存）。停笔时 `ShapeSnap.detect()` 纯几何判断这一笔是否手绘几何图形：**直线 / 矩形 / 椭圆 / 圆 / 三角形**——命中就把笔迹替换成规整点列（直线吸附到正横正竖并取均值；矩形按轴对齐外接框四角闭合；圆 / 椭圆 72 段闭合轮廓；三角形取三个顶点闭合），并弹「已规整为矩形 · 可撤销」；非直线还会去掉笔锋平滑宽度。不命中的笔迹（曲线、波浪、带内部笔画的图形、太小的）原样保留；关闭后不影响任何笔迹；撤销即回到落笔前。
- **停笔逐行美化**：菜单「停笔逐行美化 · 开 / 关」（默认关，随手稿保存）。开启后写完一行**停笔约 0.9 秒**自动把这一行识别并替换成楷体文字：取最后落笔的那一笔为锚点，收集其外接框纵向 ±max(0.85×锚点笔画高, 72dp) 内所有普通笔迹（并参考最近一行已识别楷体字的高度 ×1.3）渲染成白底黑字位图（`renderOcrInkForLocked`），交给 `HandwritingOcr` 本地识别，成功就复用 `applyOcrText` 原位替换（toast「停笔美化 · n 行 → 楷体 · 可撤销」）；**在已识别的文字后面接着写**时：新识别的文字与已有文本对象同一行且左右相邻（间距 ≤ 2.2 倍字高）就直接并入该文本对象（`concatText` 接在末尾 / 开头，沿用它的字号与基线）；隔得较远但同一行（纵向中心差 ≤ 0.65×较高一方字高）则另外成段，但同样沿用那一行的字号与基线（`Ink.makeTextStrokeAligned`），不会大小不一 / 上下浮动；识别推理中再次落笔会等当前识别结束 120ms 后再试；识别出错（模型缺失等）自动关闭开关并提示；打开手稿时后台预热本地识别引擎（`HandwritingOcr.warmUp`），第一次识别不用等模型加载；换工具 / 撤销 / 清空 / 删选区都会取消已排队任务。
- **英文拼写检查**（`SpellFix`，纯 Java 无 Android 依赖，可脱离设备 JVM 单测）：`HandwritingOcr.addLine` 在输出每行识别结果前调 `SpellFix.correct(text)`，只处理拉丁字母 / 数字 token（中文、符号、单字母、纯数字、长度 >20 不动，大小写按原 token 风格还原）。规则：① token（小写）本身在内置词表 `assets/ocr/en_words.txt`（google-10000 常用词 + 英式拼写与物理 / 化学 / 生物 / 数学 / 实验学术补充词，约 1 万词、80KB，按词频排序）→ 原样输出；② 含数字：数字按形近字母（0→o、1→l/i、2→z、3→e、4→a、5→s、6/9→g、7→t、8→b）替换（最多 3 位）或把多认出来的数字删掉（na1me → name），命中词表即采用（he1lo → hello、l0ve → love）；③ 纯字母：先试强证据形近替换 i↔l、rn↔m、vv↔w（含反向，代价 0.12–0.16），最优候选须明显优于次优（差 ≥0.10）；④ 再试通用编辑距离 1（替换 / 删 / 插 / 相邻转置），**仅当候选唯一**时才采用（recieve → receive、wrold → world；teh 这类多候选的放弃不改）；⑤ 找不到候选则保留原文（专有名词、生僻词、公式符号不动）。词表随 `HandwritingOcr.ensureEngine` 一起加载，不额外耗时。
- **连笔 / 草书识别（两档参数 + 失败回退，1.6.6）**：菜单「连笔 / 草书识别 · 开 / 关」（默认关，随手稿保存）。`HandwritingOcr.Params` 两档：**标准档**（工整手写 / 中文）行合并间隔 0.45 行高、可切高行（只在谷底接近全空时才切：谷底 ≤ 平均墨迹 ×0.10）、首遍紧贴裁剪、补白 0.22 字高、阈值 0.55；**连笔档**行合并间隔 0.60 行高、**不切高行**、首遍就带 0.10 字高白边、补白 0.30 字高、阈值 0.50、词级回退照常。两档共用的三层补救：① **补白重试**：第一遍认不出 / 只是低置信（<0.75）时，依次补 0.22（连笔 0.30）×字高、再 ×1.6 的白边重试，取置信度最高者；② **词级回退**：整行认不出时按列投影的「词间空白」（≥0.30 行高）切成若干段（2–32 段），每段按自身纵向紧贴范围单独识别后拼起来（英文段间补空格，中文不补），比整行多认出来就采用；③ **词典约束解码**：英文行低置信（<0.75）或含不像词 token 时，在 CTC 输出上跑前缀约束 beam search（beam 28、每步 top-6、词长 ≤18、前缀集合来自 `SpellFix` 词表，空格只在当前词成词时允许），总 log 概率不得比贪心差超过 `2.5 + 1.2×词长`，重排置信度 ≥0.30 且确实改成了成词读法才采用（如 `nae→name`、`bhysics→physics`、`guuick→quick`、`coloun→colour`）。**阈值分层**：置信度 ≥0.55（连笔档 0.50）就照常替换；0.55–0.75 标「低置信」并在 HUD / toast 提醒核对；低于阈值保留手写原样不动。压感监视「识别 OCR」区块同步显示：等待倒计时 / 识别中（行带、候选笔数、位图尺寸、标准档或连笔档）/ 完成（用时、识别行数、替换行数、低置信行数）、识别文字、拼写纠正，以及**逐段过程**（如 `#1 0.82 hello · 词典 helo→hello 0.71`，`×` 表示没通过阈值，`·` 后是补白 / 词典重排 / 词回退说明，最多显示 5 行）。
- **英文笔画序列识别（1.7.0）**：英文行除了位图（PP-OCRv4）识别外，再用「点序列」模型 `EnInkOcr` 认一遍并与位图结果择优。模型来自 ColorOS 便签 17.1.0 设备自带 APK 的手写识别模型包（`libsuniabase.so` 的 `s_files_package` 格式：整文件 `rot4(b)−(L&0xFF)−4i` 字节变换 → gzip → 「10 字节十进制文件数 + 每项 64 字节文件名 + 10 字节十进制长度 + 数据」的文件包），解出 `en_US` 的 encoder/decoder（ORT Flatbuffer 格式，素笺现有 ORT 1.18 直接加载，无额外依赖），分别 1.54MB / 0.74MB，连同 159 类字符词典放在 `assets/ocr/`。预处理按原引擎：世界坐标换算到位图像素后，按落笔顺序拼 `[dx/scale, dy/scale, penUp]`（每笔末点 penUp=1；1.8.0 起差分不跨笔重置，与官方一致），T 为点数；encoder 输出两路 `[1,T/4,256]` 上下文与 `[1,128]` 初始隐状态，decoder 逐步自回归输出 159 类概率（token 0 结束）。词典无空格类：先按笔画包围盒排序、水平间隙 ≥0.55 行高切词，逐词识别后以空格拼接；每词按外接框的 1.0 / 0.5 / 0.3 倍三档归一化尺度贪心解码取平均对数概率最高者（置信度 ≥0.82 且成词提前结束），贪心结果不是词表词时再用 `SpellFix` 词表做前缀约束 beam search（beam 6、每步 top-6、词长 ≤20）重排。整行置信度 <0.40 不采用；与位图结果择优：位图没认出来时置信度 ≥0.55 或属于词表词才采用；两者都有结果时英文质量优先（一方能拼通词表、另一方不能 → 认得像英文的一方占优，允许 0.10 置信度差距；双方都是词表英文 → 笔画模型必须高出 0.02 才替换，避免把位图认对的词改成近似词；都不是 → 比置信度），含中文的行、纯数字/符号行不动。压感监视「识别 OCR」的逐行过程会同时标出英文笔画模型的结果：采用时显示「EN 置信度 · 位图 文字 置信度」，未采用时显示「EN未采用 置信度 候选」，引擎出错时显示「EN 失败 原因」。模型与词典后台预热（`EnInkOcr.warmUp` 随 `HandwritingOcr.ensureEngine` 启动），全程本机离线。
- **中文笔画序列识别 + 中英语言模型（1.8.0，P0/P1）**：从 ColorOS 便签 17.1.0 的 `zh.hdb` / `zh.ldb` 解出的中文笔画模型与语言模型接入本地识别（全部在设备离线运行）：
  - `ZhInkOcr`：`zh_1_encoder.ort`(1.44MB) + `zh_1_decoder.ort`(4.56MB) + `zh_dictionary.txt`(15405 类，0=`<eol>`，含 `␣` 空格) + 可选 `zh_aligner.ort`(3.75MB)。整行笔画直接编码、不切字：特征 `[dx/scale, dy/scale, penUp]`（差分**不跨笔重置**，每笔首点 = 上一笔末点到本笔首点的跳变，笔末 penUp=1），尺度基准取单笔最大边长的中位数，按 ×0.55 / ×0.80 / ×1.10 三档各跑一次（单行超时 1.5s 提前结束剩余尺度）；decoder 每步 top-8 展开、beam 8，打分融合官方 `PostReco::rank`：`comb = (1-w)·lnP_token + w·rank(前缀+新字符)`，`w = 0.10`；已完成的 beam 为最优完成项时剪掉总分追不上的未完成 beam；取「联合分 / (字数+1)」最高的一档，置信度 = exp(平均 token 对数概率)；输出后按 `zh_correction` 纠错表最长匹配替换（仅当 LM 上下文分不降低时才改，如 爱滋病→艾滋病、按步就班→按部就班，便签等正常词不改）；`zh_aligner` 把每个 token 的注意力峰值时间步映射回点区间，得到逐字对齐区间（`charStarts/charEnds`）。
  - `LmRank`（纯 Java，`assets/ocr/` 内 gz 语言包共 5.4MB）：中文 `zh_CN_ngram`（char n-gram，回退 ctx ≤6 字符 ×0.4、add-0.5 平滑、下限 −112）、`zh_lexicon`（21 万词，2–4 字词 DP 覆盖率 `zhWordCoverage`）、`zh_correction`（纠错表按 ngram 一元 Top-3000 常用字裁剪：错词+对词全部在常用字集合内才保留，保留 40379 / 丢弃 28738 对）；英文 `en_US_lexicon`（7.6 万词，小写聚合）+ `en_US_ngram`；均用排序 `char[]` 池 + 偏移 + 值二分查找的紧凑表，后台随 `HandwritingOcr.ensureEngine` 预热。
  - 中文行择优：`HandwritingOcr` 3b 段对中文行走 `ZhInkOcr` 再认，与 PP-OCR 位图结果按「中文质量（词典认识率 0.5 + 2–4 字词覆盖率 0.5）」优先、再比置信度择优（质量差 ≥0.10 时高质量方胜出，相近时笔画模型须高出 0.05；置信度低于 0.25 不采用）；位图已经高置信（≥0.78 且不低置信、质量不差）时跳过以省时间；HUD 逐行过程显示 `ZH 置信度 · 位图 ...` / `ZH未采用 ...` / `ZH 低/失败 ...`。
  - 英文行（1.8.0 同步增强）：`EnInkOcr` 特征改为差分**不跨笔重置**（对齐官方引擎），beam 打分融合英文 LM：`(1-w)·lnP + w·rankEn`，`w = 0.125`；贪心结果不是词表词，或平均 LM 分 < −3.2（每字符）时才触发 LM+词表前缀约束 beam（beam 6、每步 top-6、词长 ≤20），候选必须仍是词表词或前缀；`rankEn` 统一按小写打分。
- **识别字号跟随笔粗细（1.6.8）**：停笔美化 / 识别替换生成楷体文本时，字号不再按墨迹框高度硬拟合，而是按这一行被替换笔迹的**实际笔画宽度**（`Ink.widthAt(TYPE_PEN, size, 压力)` 对全部采样点求平均）换算：`fs = 平均笔画宽 × 19`，夹在 14–220 之间。中号笔（基准宽 4.4）常见字宽约 2.9 → 字号约 55，与之前手写高度拟合出的字号相当；细笔约 28、粗笔约 110。同一行已有楷体时仍沿用旧对象字号与基线（`makeTextStrokeAligned`），不受本次粗细影响。`Ink.makeTextStrokeSized` 负责按给定字号把字形左边缘对齐 `left`、纵向在行框内居中。
- **识别修复（1.6.7）**：① `splitWide` 改按「缩到 48 高后的张量宽度是否超过 `MAX_TENSOR_W`(2048)」判断是否切段（之前按位图像素宽 1400 切，位图是 2–2.5 倍密度渲染的，普通英文单词 700 多世界宽就会在中间被截成两段，后半段认不出被丢弃 → 只识别出前半截），切点优先取窗口内真正空白列的中部；② 切段后有段落认不出时整行压成一张张量兜底重试，认出来且置信度 ≥0.50 才采用；③ 词典约束重排的采用门槛从 0.30 提到 `max(0.45, minConf×0.85)`（0.55 标准档 / 0.50 连笔档 → 0.4675 / 0.45），避免把认不出的潦草笔迹用低置信猜测词覆盖掉。④ `recCrop` 的缩放由双线性抽点改为**盒式平均下采样**（每目标像素 = 覆盖到的源像素墨迹覆盖率平均，覆盖率再 ×2.5 提亮）：细笔（2.2 基准宽，压感 0.5 时线宽仅 1.2 世界单位 ≈ 3px）缩到 48 高时原会整条丢失，改后细笔也能识别（实测三档笔写「十」均 0.99 识别）。
- **手势**：双指轻触撤销、手掌抑制、单指轻点在非选择模式无动作。
- **历史**：快照式 50 步撤销 / 重做。
- **手稿库**：`filesDir/notes/<id>.json`（v2 原子写 `.tmp` + sync + rename）、缩略图 PNG、新建 / 重命名 / 复制 / 删除、旧 prefs 数据迁移；支持批量管理（进入选择模式 / 长按卡片进入，多选、全选、批量导出（PNG / JPG / WebP / SVG / 合并 PDF / JSON）、批量复制、批量删除）。
- **菜单**：右侧 294dp 玻璃面板整合全部设置与操作；**隐藏界面**沉浸书写（右缘小把手恢复）。
- **导出**：编辑器菜单「导出…」、手稿卡片「导出…」、手稿库批量「导出…」统一进入格式面板，支持 7 种格式（`Exporters.java`），内容均为**整页画布**（编辑器：当前可见画布整页 ∪ 全部笔迹包围盒+40 留白；手稿库 / 批量：以笔迹为中心、至少铺满当前屏幕 dp 尺寸的整页纸张），含纸张底纹与背景色，无需存储权限：
  - **PNG**：无损位图，2× 渲染、长边 ≤3600px、面积 ≤16MP → `Pictures/素笺/<标题>-yyyyMMdd-HHmmss.png`（`image/png`，MediaStore）；
  - **JPG**：有损压缩（质量 92），体积更小，适合聊天 / 打印 → `Pictures/素笺/*.jpg`（`image/jpeg`）；
  - **WebP**：高压缩比（质量 90，API 30+ `WEBP_LOSSY`，API 29 回退 `WEBP`）→ `Pictures/素笺/*.webp`（`image/webp`）；
  - **SVG 矢量**：每笔为变宽轮廓 path + 两端圆帽，纸色渐变底 + 点阵 / 横格线 pattern（或空白），荧光笔层 `mix-blend-mode:multiply` + `fill-opacity 0.52`（与画布渲染同序同几何，`Ink.halfWidths` 共用，任意放大不失真）→ `Download/素笺/<标题>-yyyyMMdd-HHmmss.svg`（`image/svg+xml`）；
  - **PDF 文档**：`android.graphics.pdf.PdfDocument` 生成，页面按画布比例适配 A4 长边（横图横页 / 竖图竖页、无白边；位图长边超过 2400px 先等比缩小以控制内存），单份导出即一页 → `Download/素笺/<标题>-yyyyMMdd-HHmmss.pdf`（`application/pdf`）；**手稿库多选批量 PDF 自动合并为一个多页 PDF**（空白手稿跳过，文件名为 `素笺手稿合集-<时间>.pdf`）；
  - **无损 JSON**：把原始手稿 JSON 原样写入 `Download/素笺/<标题>-yyyyMMdd-HHmmss.json`（`application/json`），保留全部点列、压感、笔色、粗细、工具、背景与视图设置，可在手稿库「导入」中单选 / 多选重新导入恢复（SAF，无需存储权限；兼容早期导出的 `.sujian` 文件）。
  - **纯文字稿 TXT**：只导出文本对象（识别替换 / 手动编辑后的楷体文字），`Ink.plainText()` 按基线分行（基线差 ≤0.55×字号算同一行）、行内按 x 排序拼接、相邻 ASCII 字母/数字补空格、行间 `\n`；写盘为 UTF-8 + `\r\n` + 尾换行 → `Download/素笺/<标题>-yyyyMMdd-HHmmss.txt`（`text/plain`，Windows 记事本 / 微信都能正常打开）；当前手稿为空时 toast 提示先识别或编辑文字；批量导出每份一个 `.txt`、无文字的手稿跳过并汇总数量；不参与「分享到微信」。
- **分享到微信**：编辑器菜单 ⋯ 或手稿卡片菜单「分享到微信…」→ 选择格式：PNG / JPG / WebP / SVG / PDF / 无损 JSON；分享内容为**整页画布**（含整张纸张背景与全部笔迹，不是截图或笔迹裁剪图）或对应源文件；分享文件直接以手稿标题命名（`<标题>.<扩展名>`，不加时间戳，`ShareProvider.query` 返回 `DISPLAY_NAME`/`SIZE`）；文件暂存于 `cache/share`，经内置只读 `ShareProvider`（`content://com.sujian.note.share/…` + 临时读授权，支持 `image/png` / `image/jpeg` / `image/webp` / `image/svg+xml` / `application/pdf` / `application/json`）直发微信，未安装微信时退回系统分享选择器；无需额外存储权限。
- **手写识别（Beta · 本地替换）**：菜单「识别手写（Beta）…」用设备本地模型离线识别当前手稿，**不联网、不用账号**，识别完**直接把每行手写替换成手写楷体文字**。流程：`NoteView.renderOcrInk()` 把普通笔迹画成白底黑字位图（不含荧光笔与纸纹，长边 ≤2000px，并带上位图↔世界坐标换算 `OcrFrame`）→ 行投影切行（按行高中位数合并小段，行距很窄时按谷底切开，过宽的行按空白处切段）→ 逐行裁成 48px 高 → ONNX Runtime 跑 PP-OCRv4 中文单行识别模型（`assets/ocr/ch_PP-OCRv4_rec.onnx`，词典 `ppocr_keys_v1.txt`）→ CTC 解码，整行平均置信度 < 0.75 的行视为画图/涂改噪声丢弃 → `NoteView.applyOcrText()` 把每行墨迹框换算回世界坐标，删掉中心落在行框里的普通笔迹，原位插入 `TYPE_TEXT` 文本对象（霞鹜文楷 Lite，`assets/fonts/LXGWWenKaiLite-Regular.ttf`，SIL OFL 1.1）。字号按行高贴合、超宽时最多缩到行宽的 108%，颜色取被替换笔迹的主色。整次替换算**一步撤销**（撤销即恢复手写）；识别不出的行（画图、涂改）原样保留；`renderOcrInk` 只画普通笔迹，已替换的文本不会被再次识别。文本对象支持选区拖动/缩放/改色/复制/删除、橡皮整行擦除、PNG/JPG/WebP/PDF 导出与 SVG 轮廓导出（`Paint.getTextPath` → `Path.approximate` 转 `<path>`，不依赖设备字体）。
- **设备适配**：沉浸隐藏系统栏、挖孔全屏、`preferredDisplayModeId` 选最高刷新率（144Hz），省电模式切 60Hz 并关底纹 / 高光；横竖屏均自适应（顶栏标题限宽、工具弹层与右侧面板按屏宽收紧、弹层打开时暂隐 HUD 与选区条防遮挡）。
- **快捷键**：Ctrl/⌘+Z、Ctrl/⌘+Shift+Z、Ctrl+Y；P/H/E/V/S；1/2/4；[ ]；T；0；F；+/-；Esc。

## 目录结构

```
android/
  build_apk.sh                 一键构建脚本（aapt2 → javac → D8 → 打包对齐 → apksig 签名）
  app/src/
    AndroidManifest.xml
    com/sujian/note/
      Ink.java               笔迹模型、序列化、几何、渲染、缩略图、纯文字稿提取（plainText）
      ShapeSnap.java         图形规整：停笔时把直线/矩形/圆/椭圆/三角形拟合为规整点列（纯几何，无 Android 依赖）
      NoteStore.java         手稿库（list/read/write/delete/create/rename/缩略图/迁移）
      NoteView.java          SurfaceView + 渲染线程 + 相机 + 输入状态机 + 历史 + 保存 + HUD + 导出渲染
      MainActivity.java      窗口/刷新率、手稿库、编辑器外壳、整合菜单、对话框、导出、快捷键
      ColorPickerDialog.java 自定义取色对话框（RGB SeekBar + HEX 输入 + 5 色快选）
      SparkView.java         HUD 波形小控件
      Exporters.java         导出格式（PNG/JPG/WebP/SVG/PDF/JSON/TXT）定义、位图编码、PDF 生成与多页合并
      HandwritingOcr.java    手写识别（Beta · 本地）：ONNX Runtime 推理、二值化与行切分（标准 / 连笔两档参数）、补白重试、词级回退、CTC 解码 + 词典约束 beam 重排、逐段过程 trace（返回逐行文字+墨迹框+置信度）
      SpellFix.java          英文拼写检查 / 纠错 + 词表与前缀集合（约束解码用），纯 Java 可 JVM 单测（已校正 nae→name、guick→quick 等形近误认）
      EnInkOcr.java          英文手写笔画序列识别（en_US encoder/decoder .ort，ONNX Runtime 推理）：[dx,dy,pen] 特征、切词、多尺度贪心解码 + 词典前缀约束 beam 重排，与位图识别结果择优
      ZhInkOcr.java          中文手写笔画序列识别（zh_1 encoder/decoder/aligner .ort + 15405 类词典）：整行不切字、[dx,dy,penUp] 不跨笔重置特征、单笔尺度中位数 ×0.55/0.80/1.10 三档、LM 融合 beam（w=0.10）+ 纠错表后处理 + 逐字对齐，与位图识别结果择优
      LmRank.java            中英语言模型（assets/ocr/lm_*.bin.gz）：紧凑排序表加载 zh ngram/lexicon/correction 与 en ngram/lexicon；复刻官方 PostReco::rank 打分、中文词覆盖、中文纠错表替换（LM 守卫）、英文词表/前缀查询
      ShareProvider.java     只读 ContentProvider（cache/share 下的 PNG/JPG/WebP/SVG/PDF/JSON 临时分享给微信）
      Ui.java                dp / 圆角 / 玻璃材质 / 字体 / 图标 tint / 压力条
    assets/ocr/              ch_PP-OCRv4_rec.onnx（10.8MB，PP-OCRv4 中文识别模型）+ ppocr_keys_v1.txt（6623 字词典）+ en_words.txt（约 1 万英文常用 / 学科词表，80KB）+ en_US_1_encoder.ort / en_US_1_decoder.ort（英文笔画序列模型，1.54MB / 0.74MB，ORT Flatbuffer）+ en_US_dictionary.txt（159 类字符词典）
    assets/fonts/            LXGWWenKaiLite-Regular.ttf（霞鹜文楷 Lite，手写楷体，SIL OFL 1.1）+ OFL.txt
    res/drawable/            22 个 24dp 线性矢量图标 + 自适应启动图标前景
    res/mipmap-anydpi-v26/   自适应启动图标
    res/values/colors.xml
tools/
  pack_apk.py                打入 classes.dex + lib/arm64-v8a/*.so（页对齐）+ resources.arsc 4 字节对齐（zipalign 等价）
  SignApk.java / VerifyApk.java  基于 apksig 的 v2/v3 签名与校验
  dl/ bt/                    本地下载的编译依赖（不入库，见下）
```

## 构建

```bash
bash android/build_apk.sh
# 产物: android/build/sujian-1.6.8.apk
```

构建链为「零 Gradle」手工流水线，需要以下本地工具（均不入库）：

| 组件 | 来源 / 位置 |
|---|---|
| JDK（javac / java / keytool） | DevEco Studio 自带 JBR：`/d/APP/DevEco Studio/jbr/bin`（可用环境变量 `JBR` 覆盖） |
| `javac` | 以 `-source 8 -target 8 -cp android-all.jar;onnxruntime classes.jar` 编译 |
| `tools/dl/android-all.jar` | Robolectric `org.robolectric:android-all:15-robolectric-12650502`（作编译 classpath / D8 lib / aapt2 `-I` 框架资源） |
| `tools/dl/r8.jar` | `com.android.tools:r8`（`com.android.tools.r8.D8`） |
| `tools/dl/apksig.jar` | `com.android.tools.build:apksig`（v2/v3 签名与校验） |
| `tools/bt/aapt2.exe` | 从 `com.android.tools.build:aapt2`（Windows 分类器）jar 中解出 |
| `tools/dl/ort-android.aar` | `com.microsoft.onnxruntime:onnxruntime-android:1.18.0`（约 24MB；脚本缺失时自动从阿里云镜像 / Maven Central 下载，只取 `classes.jar` 与 `jni/arm64-v8a/*.so`） |
| `python` | 运行 `tools/pack_apk.py` |

签名密钥 `android/keystore/sujian.p12` 由脚本首次运行时用 `keytool` 生成（PKCS12，别名 `sujian`），
已在 `.gitignore` 中排除，**不要入库**。签名输出为 v2（`0x7109871a`）+ v3（`0xf05368c0`）双块。

## 安装到平板

```bash
ADB="/c/Program Files/Oppo Connect/daemon/bin/adb.exe"   # 本机 OPPO 互联自带 adb，不在 PATH
"$ADB" devices                                            # 确认设备在线
"$ADB" install -r android/build/sujian-1.6.8.apk
"$ADB" shell am start -n com.sujian.note/.MainActivity
```

## 手写识别（Beta · 本地替换）

菜单 ⋯ →「识别手写（Beta）…」：在设备本地做离线推理，不联网、不需要任何账号/密钥；识别完成后**直接把手写替换成手写楷体文字**（整次替换可一步撤销）。

- **模型与引擎**：`assets/ocr/ch_PP-OCRv4_rec.onnx`（PaddleOCR PP-OCRv4 中文识别模型，Apache-2.0，10.8MB）+ `ppocr_keys_v1.txt`（6623 字词典），推理用 ONNX Runtime Android 1.18.0（`ai.onnxruntime`，只打包 `arm64-v8a` 的 `libonnxruntime.so` 与 `libonnxruntime4j_jni.so`）。首次识别把模型读进内存建 session，之后复用。
- **字体**：`assets/fonts/LXGWWenKaiLite-Regular.ttf`（霞鹜文楷 Lite v1.530，SIL OFL 1.1，许可证随附 `OFL.txt`），启动时 `Typeface.createFromAsset` 加载进 `Ink`，用于渲染 `TYPE_TEXT` 文本对象。
- **输入**：`NoteView.renderOcrInk()` 直接按笔迹包围盒画一张白底黑字位图（只画普通笔迹，跳过荧光笔与文本对象；不带纸纹/背景色，所以「点阵/横格/空白」三种背景识别效果一致），长边 ≤2000px、最多 9MP，并记录位图↔世界的换算（`OcrFrame{x0,y0,scale}`）。
- **切行**（`HandwritingOcr.splitLines`）：行投影 → 连续有墨迹的行成段 → 行高取各段高度中位数 → 间距 ≤ 0.30 行高的小段（点、短横）合并 → 高度 > 1.45 行高的段按「墨迹最少的行」切开（行距很窄时也能分开，且要求存在明显谷底，大标题不会被腰斩）→ 每行取左右边界并外扩 0.28 行高留白；过宽（>1400px）的行在墨迹最少的列切成几段分别识别。识别成功后再按 mask 收回该行**紧贴墨迹的包围盒**（`Result.lineList` 里的 `Line{x0,y0,x1,y1}`）。
- **推理**：每行裁出后缩到高 48px（宽按比例、向上取 8 的倍数，≤2048px）→ BGR 归一化 `(v/255-0.5)/0.5` → `x:[1,3,48,W]` → 输出 `[1,T,6625]` 逐帧 argmax → CTC 去重去 blank → 映射词典（0=blank，1..6623=词典，6624=空格）。
- **置信度过滤**：整行平均概率 < 0.75 视为画图/涂改等噪声丢弃，该行手写保持原样。
- **替换**（`NoteView.applyOcrText`）：每行墨迹框按 `world = frame.x0 + px / frame.scale` 换算回世界坐标；包围盒中心落在行框（上下外扩 18% 行高）内的普通笔迹会被删除，同一位置插入 `TYPE_TEXT` 文本对象（`Ink.makeTextStroke`：先用 100 号字量字形墨迹框，按行高定字号，宽度不是硬约束、最多容忍超出 8%，真太长才等比缩小并垂直居中；颜色取该行被删笔迹的主色）；整次替换只压一条撤销记录，撤销即可恢复手写；识别不出的行和画图原样保留；一行都替换不了时不做任何改动。
- **文本对象的通用行为**：`TYPE_TEXT` 作为 `Ink.Stroke` 的第三种类型（`t:2`，`x` 存文字，`p` 存 {锚点x, 基线y, 字号}），跟随手稿 JSON / 撤销快照保存；支持套索选中、拖动、四角缩放（字号同比放大缩小）、改色、复制、删除；橡皮碰到即整行擦除（可撤销）；缩略图、PNG/JPG/WebP/PDF 导出都走 `Ink.drawStroke` 直接 `drawText`；SVG 导出把整行取成字形轮廓（`Paint.getTextPath` + `Path.approximate`）写为 `<path>`，不依赖查看端字体。
- **失败面板**：关闭 / 重试；错误文案中文（模型缺失、内存不足、推理异常等）。没识别出文字或没有可替换笔迹时只弹 toast。
- **隐私**：整条链路无网络代码，Manifest 只剩 `VIBRATE` 一个权限；识别结果只存在手稿里，不写盘以外的地方。
- **已知限制（Beta）**：按横向文本行切分，竖排、表格、大段画图/公式块分不开；行内字距极端稀疏或行距极端拥挤时可能切错；公式里的 Δ / α / 上下标、连笔草书容易认错（模型词典里没有 Δ 等符号；开启「连笔 / 草书识别」后切行 / 补白 / 词级回退 / 词典重排会宽松很多，但内置仍是通用中英模型而非英文连笔专用模型，连笔很差时仍可能只认出部分词或需要手工改字）；英文拼写检查只认内置约 1 万词表，表外的专有名词、生僻词、连笔缩写纠不了（会保留识别原样），多候选歧义的拼写错误也保守不改；词典约束重排偶尔会把不像词的读法改成另一个词表里的词（置信度会标低置信，可撤销 / 双击改字）；字体 Lite 版只覆盖常用字，极生僻字可能显示为方框；只识别当前手稿，不批量。停笔逐行美化以最后落笔那一笔为锚点取横向一条带，同一横带里并排的其他手写也会一起参与识别（文本对象不算）；图形规整只认直线、轴对齐矩形、圆、椭圆、三角形，菱形 / 五边形 / 箭头等不认，会保留原笔迹。

## 数据格式（v2）

`filesDir/notes/<id>.json`：
`{v:2, id, title, updatedAt, strokes:[{i,t,c,s,tp,p:[x*100,y*100,p*1000,...]}], tool, pen:{color,custom,size,taper}, hl:{color,custom,size}, eraser:{whole,size}, powerSave, hudVisible, shapeSnap, autoBeautify, paper:{style,color}, view:{vs,vtx,vty,fitted}}`
（`shapeSnap` 缺省 true、`autoBeautify` 缺省 false，旧手稿自动兼容）
缩略图：`filesDir/notes/<id>.png`（480×278，最大放大 2.2）。

## 关键参数

世界单位 = CSS px，屏幕 = 世界 × vs + (vtx, vty)，100% ⇒ vs = density。
笔宽 2.2/4.4/8.8 · 荧光 12/22/34 · 橡皮半径 6/11/18 · 点阵间距 28 世界单位 · 采样丢弃阈值 0.35dp · 压感平滑（加力 0.55 / 收力 0.38）· 笔锋：起笔 min(10%, 0.9·base+1.5)、收笔 min(26%, 2.2·base+5)、起笔下限 0.55+0.35·p0、收笔下限 0.15+0.35·p1 ·
闭合圈：≥8 点、bbox ≥48dp、周长 ≥150dp、距起点 ≤26dp、静止 55ms 起环、HOLD 520ms、移开 >14dp 取消、冷却 120ms ·
笔尖双击 <360ms / <28dp · 套索轻点 <6dp 且 <240ms · 单指平移 >5dp · 双指 >8dp · 双指轻触 <8dp / <380ms · 选区拖动 >3dp · 历史 50 步 · 保存防抖 280ms · 导出留白 40。
图形规整（`ShapeSnap`）：最短 26 世界单位、去重距离 0.3、闭合判定首尾 ≤0.22·对角线+2 且长度 ≥2·对角线；直线偏差 ≤max(2.6, 0.028·长)、吸附阈值 5°、RDP 后 ≤2 顶点；矩形四边贴边 ≥88%、各边覆盖 ≥70%、四角都走到；椭圆归一化误差 ≤0.16 占 ≥90%、均值 ≤0.085、最大 ≤0.30、长短轴比 ≤2.4、差 ≤10% 判圆；三角形 RDP eps=max(3.2,0.055·对角线)、三边 ≥0.18·对角线、面积 ≥0.10·对角线²、各角 22°–140°；规整后统一平压 0.5、去笔锋。
停笔逐行美化：停笔延迟 900ms、锚点纵向带 ±max(0.85×锚点笔画高, 72dp)（再参考最近楷体行高 ×1.3）、候选并集外扩 16、渲染缩放 min(2×density, 2000/长边) 且 ≤9MP、识别中每 120ms 重试；与已有楷体同一行判定：纵向中心差 ≤ 0.65×max(两行字高)，并入上限间距 2.2×字高（允许压边 / 重叠 0.65×字高）。 识别文字字号：按被替换笔迹的实际笔画宽度（`widthAt` 对采样点平均）`fs = avgW × 19`，夹在 14–220；盒式平均下采样覆盖率增益 ×2.5；识别英文超长行切段阈值按归一化张量宽 ≤2048，词典重排采用下限 0.45；切段失败整行兜底 ≥0.50。
手写识别（`HandwritingOcr`）：采用阈值 0.55（连笔档 0.50）、正常阈值 0.75；标准档行合并 0.45 行高 / 连笔档 0.60；切高行阈值 1.45 行高且谷底 ≤ 平均墨迹 ×0.10（连笔档不切）；首遍白边 0 / 连笔 0.10 字高，补白 0.22 / 连笔 0.30 ×字高、再 ×1.6；词回退空档 ≥0.30 行高、2–32 段；词典 beam：宽 28、top-6、词长 ≤18、log 概率容差 2.5 + 1.2×词长、重排置信度下限 0.30。
拼写检查（`SpellFix`）：词表约 10350 词（按词频排序，同代价取词频高者）；数字→字母最多替换 3 位；纯字母 token 长度 3–20，强证据代价 i↔l 0.12、rn↔m / vv↔w 0.16、通用编辑距离 1 为 0.75–0.92 且候选须唯一；含数字 token 长度 ≤16、删除数字后结果长度 ≥3。

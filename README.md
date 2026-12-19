# 工程图查看器 (CadViewer)

一个原生 Android 应用，核心只做两件事：**把 2D 工程图纸 / 3D 模型看准**，**把尺寸量准**。支持 **八种 2D 测量**（自由/水平/竖直长度、角度、弧长、面积、坐标、半径）与 **8 种常用 3D 测量**（距离/坐标/夹角/累计/孔径/面距/体积/多面面积；v1.18.0 起聚焦通用看图，隐藏周长族（面周长/圈长/胶条圈）等专业测量，底层算法完整保留）、**3D 剖面**、**精确拾取**（300ms 长按 + 放大镜 + 交点/圆心/顶点吸附 + 空间分块索引/BVH/遮挡剔除）、**图层显隐 / 批注**、**图片比例尺标定**、**公差判定与 mm↔inch 双单位**、**真实弧段面积解析积分**。DXF 读 `$INSUNITS`，2D 纯 Java Canvas、3D OpenGL ES 2.0；除 CAD 矢量格式外可直接打开 PDF 图纸、扫描图片、PCB 光绘/钻孔、AMF / X3D / VRML / VTK / Collada 等；`PRT / SLDPRT / IPT / CATPart / X_T / JT` 等专有格式给出导出转换指引。**v1.15.0 起做减法**：移除图纸对比 / 3D 改版对比、图元统计、测量汇总、整机备份、标注包、爆炸图、3D 分屏、零件透明、视点书签、自动旋转、按比例打印 / 批量图框打印 / 批量导图、图层置灰改色、黑白显示、zip 直开、装配树 BOM 等低频花哨功能；**保留**导出 / 打印 / 框选、批注与标注、3D 剖面、公差与双单位。核心渲染与全部测量算法一行未动，由 JVM 回归探针 **130 项**验证准确性。**v1.16.0 再删一轮**：去掉 PDF 报告、图元查询、文字搜索、信息面板、视图预设、线框、双指旋转摆正、崩溃日志入口等低频功能；看图与测量主线不变。**v1.17.0 精简测量 + 人体工学界面**：3D 测量菜单从 18 种收拢到常用 11 种，界面放大触控目标与关键读数。**v1.18.0 删除胶条周长等周长族测量 + 界面干净整洁化**：3D 测量进一步收拢到 8 种通用项，界面去描边、降饱和、统一留白。**v1.19.0 代码优化与安装包瘦身**：删除无任何引用的冗余 `libc++_shared.so`（两个业务 so 均已静态链接 C++ 运行时），压缩级别 6→9，APK 17.65 MB→17.10 MB。**v1.20.0 示例精简**：内置示例 40→2（2D/3D 各 1 个），修正首页按钮文字裁切，APK→16.66 MB。**v1.21.0 外部打开支持**：可从文件管理器「打开方式」及微信/QQ/相册「分享」直接用本 App 打开 2D/3D 图纸；修复 content URI 读权限传递与类型识别导致的「有时打不开」。**v1.22.0 zip 直开**：打开 zip 压缩包自动列出包内图纸/模型，点选即解压打开，无需逐个解压。**v1.23.0 修复外部跳转打开**：从钉钉/微信等 App 分享的 PDF/图纸打开时报 `Permission Denial ... not exported` 的根因修复——外部 content URI 多为一次性授权且 provider 未导出，二次转交查看页必然失效；改为在持有授权的当下先把内容复制到本 App 私有 cache（保留真实扩展名、240MB 上限、进度提示），再用本地路径转交，全程不依赖跨进程授权传播；复制失败给出可落地提示（先存到「下载」再打开）。**v1.24.0 清理「最近打开」列表**：修复 v1.23.0 本地化副作用——列表里全是 `in_<时间戳>.pdf` 临时名。① `Recent` 新增 `display` 字段（兼容旧数据回退），`addRecent` 增友好显示名参数并同步重载，两个查看页传入真实文件名；② `displayNameFor` 依次读 EXTRA_SUBJECT/EXTRA_TITLE → DISPLAY_NAME → URI path 末段，尽量还原真实文件名；③ `refreshRecent` 过滤历史空壳（"图纸"/"模型"/`in_时间戳`）与已被系统清理的 file:// 失效项，用显示名渲染；④ 顺带修复 zip 记录点击误进 2D 页的问题（改进 ZipBrowserActivity）。**v1.25.0 强化 PDF 等格式打开**：① Manifest pathPattern 补齐 PDF / 图片 / 全部支持格式（57→89 个），文件管理器里点这些格式能稳定列出本 App；② PDF/图片加载失败的提示改为针对性说明（加密 / 损坏 / 内存不足 / SVG 矢量分流），不再错误引导"导出为 PDF"；③ PDF 打开前校验 `%PDF` 文件头与 `/Encrypt` 加密标记，给出可落地原因；④ `extFromUri` MIME 回退补充 jpg/bmp/heic/svg 变体并修正 SVG 不误判为位图。

## 亮点

- **零网络权限**：`AndroidManifest.xml` 里没有 `INTERNET`，唯一的权限是 Android 9 及以下导出图片用的 `WRITE_EXTERNAL_STORAGE`（`maxSdkVersion=28`）；图纸、模型、批注全部只在本机处理。
- **零第三方 Java 依赖**：全部功能用 Android 系统 API + 自研解析/渲染实现，不引入 AndroidX / 网络库 / 统计 SDK；仅 `libdwg.so`（LibreDWG）与 `libstep.so`（OCCT）两个原生库。
- **格式覆盖广**：2D 支持 DXF / DWG / SVG / PDF / 图片 / HPGL / G-code / Gerber；3D 支持 STL / OBJ / PLY / OFF / 3MF / AMF / glTF / STEP / IGES / VRML / X3D / VTK / DAE 等 80+ 扩展名。
- **测量闭环**：2D 八种 + 3D 八种常用测量、精确拾取（长按 + 放大镜 + 吸附 + BVH）、公差判定、mm↔inch 双单位、批注与固化标注、导出 / 系统打印 / 框选。
- **安装免解压**：`extractNativeLibs="false"`，两个 `.so` 不压缩写入并按 4K 页对齐，安装时不再复制到 `/data`，首启更快（代价是 APK 约 49MB，见下方说明）。
- **不参与系统备份**：`allowBackup="false"`，批注、测量记录、最近打开只留在本机。
- **可验证**：152 项桌面 JVM 回归探针（`tools/run_probes.sh`）覆盖单位换算、公差、圆弧面积、面轮廓、截面、zip 安全等核心算法，CI 每次提交自动运行。

## 开源说明

- **许可证**：[GPL-3.0](LICENSE)。项目内置的 LibreDWG 0.14 为 GPLv3，因此整体以 GPL-3.0 发布；OCCT 为 LGPL-2.1（静态链入独立的 `libstep.so`，可按需重链接），详见 [NOTICE.md](NOTICE.md) 与文末「原生库与许可」。
- **第三方源码**：`./tools/fetch_third_party.sh` 可一键下载 LibreDWG 0.14 与 OCCT 7.8.1 源码包，用于复现原生库构建。
- **更新日志**：[CHANGELOG.md](CHANGELOG.md)（v1.0.1 → 当前版本的完整变更记录）
- **问题反馈**：欢迎在 GitHub Issues 提交问题，附上复现步骤、机型与（可公开的）样本文件
- **参与贡献**：见文末「参与贡献」

## 获取与安装

- **安装包**：在 GitHub Releases 下载 `CadViewer-<版本>.apk`（release 证书签名 v2 + v3，可直接安装）。v1.28.4 起 `.so` 不压缩（安装免解压），体积约 49MB；如需 16.7MB 的小包体，把 `AndroidManifest.xml` 的 `extractNativeLibs` 改回 `true` 重新构建即可（`tools/build.sh` 与 Gradle 都会自动改为压缩打包）
- **系统要求**：Android 7.0（API 24）及以上，**64 位 ARM（arm64-v8a）**设备
- **`samples/`**：内置示例（v1.20.0 精简为 2D / 3D 各 1 个：`01_flange.dxf` 法兰盘工程图、`11_flange.stl` 法兰盘模型），与 APK 内 `assets/` 一致，可单独传到手机打开
- 首页示例按「2D / 3D」分组**默认折叠**，点一下标题（▸）才展开；另有第三个折叠分组「格式兼容与转换指引」

## 版本历史

完整版本历史见 [CHANGELOG.md](CHANGELOG.md)。

## v1.1.0：看图工作流扩展

### 1. 看图效率包

| 功能 | 用法 | 实现要点 |
|---|---|---|
| **图层显隐** | 顶栏「图层」→ 勾选/取消，支持「全部显示 / 全部隐藏」 | `DxfParser.Entity.layer` 本来就已解析；`Cad2DView` 维护隐藏层集合，`drawScene` 按层过滤。SVG / Gerber 等无图层格式的面板会明确提示 |
| **坐标测量** | 「测量」→ 第 7 个模式「坐标」→ 取一点 | 复用反投影链路，显示图纸 X/Y（已按比例尺换算），画面上画十字与读数 |
| **导出图片 / 分享** | 「工具」→「导出图片 / 分享」 | `exportBitmap()` 强制刷新最新帧并把批注层叠加，经 `MediaStore` 落图库后调起系统分享面板（含测量标注与批注） |
| **最近打开** | 首页最上方折叠分组，返回首页自动刷新；可一键清空 | `AppPrefs` 用 `SharedPreferences` + JSON 存 12 条（名称 / URI / asset / 2D-3D），同名或同 URI 去重置顶 |

### 2. 批注与现场沟通

- 顶栏「批注」进入批注模式（与测量互斥），底部工具条提供 **自由线 / 箭头 / 云线 / 文字 / 平移 / 橡皮 / 撤销 / 颜色 / 清空 / 完成**。「平移」工具下叠加层不拦截触摸，可单指拖图、双指缩放/旋转，切回绘制工具继续画。
- 所有批注坐标按**图纸坐标**存储（`screenToDrawing` 2×3 仿射求逆），平移、缩放、双指旋转后批注仍贴在图上；换设备分辨率不漂移。
- 按文件 key 持久化到 `SharedPreferences`，重新打开同一文件自动还原；橡皮按屏幕距离 28px 删除。
- 导出图片时批注层一并合成。**PDF 各页的批注 / 固化尺寸 / 测量记录按页隔离**（key 带 `#p页号`），翻页自动存取，互不串页。

### 3. 显示与个性化

- 「工具」→「显示设置」：背景色（深色 / 浅色 / 蓝图）、**反色**（实体与文字 RGB 取反，背景同步取反）、线宽倍率 0.5–3×、全屏沉浸。
- **双指旋转摆正**：两指连线角度增量绕两指中点旋转，与双指缩放同帧生效，手势结束精确重绘一次。
- 全屏时顶栏与底部面板隐藏，右下角保留「退出全屏」；放大镜自动把 `topInset` 归零，避免盖住画面。
- 设置由 `AppPrefs` 持久化，2D / 3D 共用一份 `DrawSettings`（各页面只读取自己用到的字段，互不干扰）。

### 4. 3D 视图与测量增强

| 功能 | 说明 |
|---|---|
| **线框 / 边线叠加** | 由三角形展开唯一边为 `GL_LINES` 缓冲（>60000 三角形自动跳过防 OOM）；实体用 `GL_POLYGON_OFFSET_FILL` 后退 1 单位，线框浮在表面之上避免 z-fighting；剖面开启时线框同样受裁剪 |
| **正交视图预设** | 顶栏「视图」→ 前 / 后 / 上 / 下 / 右 / 左 / 等轴测，重建 `rotAccum` 旋转矩阵，与手动旋转共用同一套坐标，切换后仍可自由旋转 |
| **模型信息** | 「工具」→「模型信息」：三角形数、顶点数、包围盒尺寸与对角线、表面积、按散度定理估算的封闭体积，数值为模型原始单位 |
| **3D 测量扩展** | 「工具」→「测量模式」：两点距离（原）、单点坐标 XYZ、三点夹角（含两边长度）、累计折线长度（最多 12 点）；标注层随视角实时更新 |

> 本次未做 **3D 孔径/半径、点到线、面间距**：这些需要新增「边 / 面 / 圆」类型的拾取特征（当前 `PickFeature` 只有五类点特征），属于下一轮的结构性改动，本版不塞半成品。

### 顶栏与验证

- 2D / 3D 查看页采用**左右两条竖排工具条**（参考 CAD Assistant）：右侧高频操作（测量 / 查找 / 图层 / 批注 / 工具），左侧导出与记录（导出图片 / 测量记录 / 信息 / 单位 / 全屏），单字标签、半透明背景，视口占满全屏；PDF 翻页按钮挂左栏底部（仅多页 PDF 显示）。
- **底部信息条为二级信息，左右分栏**：左侧放模式说明与明细（辅助色、超出省略），右侧放主数值（加粗强调色、右对齐、上限 58% 屏宽）；测量结果按 `·` 自动切分主值与细节，两侧互不挤压。
- 验证：构建链全绿（aapt2 → javac → d8 → 组装 → zipalign → apksigner，v2+v3 签名 / 4 字节对齐）；新增纯 Java 类 `DrawSettings` / `ModelInfo` / `MeasureMode.COORD` 的 **14 项 JVM 回归全绿**（反色取反与 alpha 保留、钳制、清屏色范围、单位四面体体积 1/6 与表面积 2.37、包围盒 1×1×1、空模型安全等）。

## v1.0.18：选取点改为十字位置 + 吸附以交点/中心为主

### 1. 选取点 = 十字位置（v1.0.16/v1.0.17 的十十字只是视觉指示，取点仍在指尖）

十字上移后，用户看到的"要选哪里"与实际取到的点不一致——十字指着 A 点，
指尖却按在 A 点下方 120px 的位置（被手指盖住）。v1.0.18 把**整条拾取链路
统一到十字坐标**：

- `MagnifierRenderer.cursorY(fx, fy, …)`：集中计算十字 Y（指尖上方 120px，
  落进顶栏/放大镜圆内时自动改到指尖下方），绘制与拾取共用，保证所见即所选；
- 2D：`pick2D` 的吸附查询与回退反投影都以十字为输入；
- 3D：GL 线程每帧拾取、`glReadPixels` 放大镜源帧补丁、松手时的权威查询
  全部以十字为射线起点；
- 放大镜内容与候选高亮以十字为中心（放大镜里的中心十字 = 实际选取点）；
- 指尖位置仍画细圆圈，与十字用短竖线关联，对应关系一目了然。

### 2. 吸附优先级：交点 > 圆心/中心 > 顶点 > 边中点 > 面中心

按测量使用习惯调整类型权重（0 / 0.10 / 0.25 / 0.40 / 0.55）：同等屏幕距离下
交点与中心点必胜；顶点只有明显更近（约 1/4 吸附半径）才反超，避免指尖压在
端点上时反而吸到别处的交点。同分决胜也从"类型枚举序"改为按权重比较。

## v1.0.16：拾取交互优化——放大镜固定左上角 + 十字在手指上方

### 改动点（2D / 3D 共用 `MagnifierRenderer`，外观一致）

1. **放大镜固定左上角**：原来放大镜圆心贴着手指上下浮动，手指一动放大镜跟着晃，
   视线要在手指和放大镜之间来回跳。现在放大镜**固定显示在左上角**（圆心 = 半径 + 20px，
   并整体下移顶部工具条的实际高度——布局变化时通过 `OnLayoutChangeListener` 实时同步），
   手指在哪里放大镜都不动，放大内容始终以指尖为中心。
2. **选取十字在手指上方**：手指按下后，指尖约 120px 上方（约 1.5 个手指宽度，v1.0.17 由 72px 调大）绘制一个大号选取十字
   （深色描边 + 白色主线 + 中心点），手指完全遮挡不到；十字与指尖细圈用短竖线关联，
   对应关系清晰。十字若会落进放大镜圆内或顶部工具条内，自动改到手指下方。
3. **吸附落点可视化**：吸附到特征时，在特征的真实屏幕位置画**特征色圆环**
   （颜色与放大镜内候选一致），并用虚线连到选取十字——十字在哪、吸到哪，一眼可辨。
4. **快速连续取点不再被误清**：原来测量模式下双击是「清空重取」，快速连点两个点
   （间隔 < 300ms）会被判定为双击，把第一个点静默清掉。现在双击的第二下同样记一个
   取点（与轻点行为一致），清空统一走顶部「清除」按钮，提示文案同步更新。
5. 附带修复：长按拾取的 UP 事件被拾取控制器独占消费，宿主 View 的 `interacting`
   位图增量路径状态残留，拾取结束未复位——已在拾取开始/结束时显式复位。

### 验证

- 构建链全绿：aapt2 → javac → d8 → 组装（classes.dex + 3 个 arm64 `.so`）→ zipalign → apksigner（v2+v3 签名、4 字节对齐校验通过）。
- dex 关键符号比对：`setTopInset` / `CURSOR_OFFSET` / 「手指上方」等新增代码与文案均在 v1.0.16 的 dex 中，排除旧字节码。

## v1.0.13：2D 测量扩展到六种 + 图片比例尺标定

**需求**：在 2D 测量里补齐「水平长度、竖直长度、角度、弧长、面积、自由长度」，并让 PDF / 扫描图片这类位图页也能量出实际尺寸。

**六种模式**（`MeasureMode` 枚举，底部工具面板切换，矢量图纸与位图页通用）：

| 模式 | 取点 | 计算 | 叠加绘制 |
|---|---|---|---|
| 自由长度 | 2~12 点 | 末段直线距离、ΔX/ΔY、方位角；多点自动累加折线总长 | 逐段连线 + 每段长度标签 |
| 水平长度 | 2 点 | 只取 ΔX 绝对值，忽略高差 | 水平尺寸线 + 端帽 + 第二点到投影点的虚线引导 |
| 竖直长度 | 2 点 | 只取 ΔY 绝对值，忽略水平偏差 | 竖直尺寸线 + 端帽 + 虚线引导 |
| 角度 | 3 点（起点→顶点→终点） | 两向量夹角 [0°,180°]，附两边长度与方位角 | 两条射线 + 顶点处圆弧标记 + 角度标签；顶点用蓝色强调 |
| 弧长 | 3 点（起点→弧上点→终点） | 外接圆求圆心/半径，按弧上点判断劣弧或优弧，弧长 = R·θ；附半径、弦长、圆心角 | 圆弧折线 + 圆心十字 + 两条半径虚线；三点共线时退化为折线并提示 |
| 面积 | 3~32 点 | 鞋带公式算闭合多边形面积 + 周长 | 半透明填充 + 闭合边 + 质心处两行标签 |

**图片比例尺**：新增「设比例」对话框，两种方式 —— ① 在图上取一段已知长度的两点、输入其实际长度（自动反推 `scale = 实际 / 图上距离`）；② 直接输入 `1 图纸单位 = X 实际单位`。标定后所有长度/弧长按 `scale` 换算、**面积按 `scale²` 换算**，单位显示为用户指定值（mm/cm/m/…）；可随时「恢复 1:1」。PDF 多页翻页保留比例。矢量图纸同样可用，适合修正无 `$INSUNITS` 的 DXF。

**数学层**：新增纯 Java 的 `Measure2D`（距离、折线总长、水平/竖直投影、三点夹角、三点定圆弧含优弧判定与采样、鞋带面积与周长、比例尺换算），不依赖 Android API，47 项 JVM 回归全绿（半圆 10π、1/4 圆 5π、优弧 15π、共线返回 null、大坐标平移不变、面积平方换算）。

**交互**：底部面板仅在测量模式显示，2 行 6 个模式按钮（选中高亮）+「设比例」+ 当前比例；结果文本扩为三行。轻点取点、长按放大镜吸附、双击清空、交互期位图变换等既有路径保持不变。

## v1.0.12：PRT 等专有格式的转换指引 + 两个新开放格式

**先回答「能不能加 PRT」：不能，而且不是工作量问题。** `.prt` 是厂商私有的参数化 B-rep 二进制格式，无公开规范、需 Granite / Parasolid 内核授权，且同一个扩展名对应 PTC Creo、Siemens NX、CADKEY 三种互不兼容的格式。OCCT 开源版只内置中性格式，NX / Creo / CATIA / SolidWorks / JT 的读取属于其**商业数据交换组件**；FreeCAD 官方同样要求先导出 STEP；能读 PRT 的 CAD Exchanger / HOOPS / Datakit SDK 均为商业授权且不提供 Android arm64 运行时。详见「为什么不能直接打开 PRT 等原生 CAD 格式」。

所以这一版不假装解析，而是把**可落地的导出路径**做进产品：

| 改动 | 说明 |
|---|---|
| `FormatGuide`（纯 Java） | 收录 35 种专有扩展名，映射来源软件与推荐导出格式（STEP / IGES / STL / OBJ / glTF / PDF / DXF，全为本 App 已支持） |
| 首页第三个折叠分组 | 「格式兼容与转换指引」默认收起；展开可查看原因说明、完整对照表与已支持格式清单 |
| 入口弹窗 | 从「打开方式」或文件选择器选中 `.prt` 等格式时，弹出精确引导而非「无法识别」；`ACTION_VIEW` 新增按扩展名捕获的过滤器 |
| 失败建议 | 2D / 3D 解析失败时，错误信息附带「若为原生 CAD 文件请导出 STEP / PDF / DXF」提示 |
| Creo 修订号 | 识别 `part.prt.1` / `part.asm.3` 这类文件名，取真实扩展名并提示打开数字最大的那份 |

**真正新增的 2 个开放 3D 格式**

| 格式 | 扩展名 | 解析器 | 说明 |
|---|---|---|---|
| **AMF** | `.amf` | `AmfParser` | ISO/ASTM 52915 增材制造 XML：多 object / 多 volume、`<coordinates>` 的 x/y/z 子元素与空白分隔两种写法 |
| **X3D XML 编码** | `.x3d` | `X3dXmlParser` | `IndexedFaceSet coordIndex`（-1 分段扇形三角化）、`IndexedTriangleSet`、`TriangleSet`、Coordinate 的 DEF/USE 复用；按文件头嗅探，经典编码仍走 `VrmlParser` |

两者均为纯 Java DOM，输出三角网格后复用现有 OpenGL 渲染、测量与拾取链路，**未重编任何原生库**（避免动到真机已验证可用的 STEP/IGES 路径）。

**扩展名别名**：G-code 补 `cnc / gco / gc`、HPGL 补 `hgl`、Gerber 补 `pho / art`、Excellon 补 `drd`；3D 补 `coff`(OFF)、`x3dv`(VRML 经典编码)、`p21`(STEP Part 21)；STEP/IGES 判定统一到 `FileTypes.isStep()`，避免两处不一致。

## v1.0.11：拓展图纸种类 + 示例折叠

**新增 2D 格式**

| 格式 | 扩展名 | 实现 |
|---|---|---|
| PDF 工程图 | `pdf` | Android 系统 `PdfRenderer` 逐页渲染为位图，工具条出现 ◀ ▶ 翻页（仅多页时）；页面坐标即图纸坐标，复用同一套平移/缩放/测量 |
| 扫描件 / 截图 | `png` `jpg` `jpeg` `bmp` `webp` `gif` | `BitmapFactory` 解码，按 2048 长边降采样防 OOM |
| 压缩 SVG | `svgz` | `GZIPInputStream` 解包后交给现有 `SvgParser` |
| PCB 光绘 | `gbr` `gtl` `gbl` `gko` `gbs` `gts` `gto` `gtp` `gml` | `GerberParser`（RS-274X）：FS 坐标格式 / MO 单位 / AD 光圈（C/R/O/P）/ D01 走线 / D02 抬笔 / D03 曝光 / G36-G37 铜皮 / LP 极性 |
| PCB 钻孔 | `drl` `xln` | 同一解析器自动识别 Excellon：M48 头、工具直径、孔位生成圆 + 十字中心标记 |

**新增 3D 格式**

| 格式 | 扩展名 | 实现 |
|---|---|---|
| VRML / X3D 经典编码 | `wrl` `vrml` `x3d` | `VrmlParser` 提取 `IndexedFaceSet` 的 `point` / `coordIndex`，多边形扇形三角化 |
| legacy VTK | `vtk` | `VtkParser` 解析 `POINTS` + `POLYGONS` / `TRIANGLE_STRIPS` |
| Collada | `dae` | `DaeParser` 用 DOM 读取 `source/float_array`、`vertices` 的 POSITION 输入，展开 `triangles` / `polylist` / `polygons`（支持多 input 的 offset/stride） |

**实现要点**

- `Cad2DView` 增加**位图页模式**：构造一个只有包围盒的空 `Result`，让 fit、缩放钳制、测量反投影复用矢量图纸的同一套逻辑；仅 `fitToScreen` 对位图不翻转 Y 轴，保证页面正立。PDF/图片因此自动获得 v1.0.10 的「交互期位图变换」优化，拖动缩放同样不卡。
- 新增解析器全部为**纯 Java**（DOM 用 `javax.xml.parsers`，不依赖 Android stub），可在桌面 JVM 上回归。
- MainActivity 增加 `extFromUri()`：content URI 的 path 常是 `/document/1234`，改用 `OpenableColumns.DISPLAY_NAME` 再到 MIME 兜底；`AndroidManifest.xml` 为首页加 `ACTION_VIEW` 过滤器，可直接从文件管理器 / 聊天附件「打开方式」进入。
- 示例列表改为可折叠分组，默认收起，标题带 ▸ / ▾ 指示与 160ms 淡入。

**验证**：新增格式回归 16 PASS / 0 FAIL（Gerber 10 图元 / 50×30mm 板框、Excellon 5 孔 15 图元、VRML 6 三角、VTK 12 三角 2×2×2 包围盒、Collada 12 三角）；原有回归 19 PASS / 0 FAIL；PDF 2 页 A4、PNG 1100×780、SVGZ 解压 1398B 均已校验；APK 内 23 个 assets、3 个 `arm64-v8a` 原生库、v2+v3 签名与 zipalign 通过。

## v1.0.10：修复 2D 平移/缩放卡顿

**问题**：真机在综合机械工程图上手指拖动、双指缩放时有明显掉帧。

**根因**：`Cad2DView` 把图纸画进一张全屏离屏缓存，但每个 `ACTION_MOVE` 都调用 `invalidateScene()` 把缓存标记失效，下一帧就重新执行 `drawScene()`——即每一帧都把全部矢量图元重画一遍。而官方 R2000 示例图解析后有 **226 个图元、53299 个折线点，其中单个图元就有 50891 点**：每帧要为它 `new float[101782]`（约 400KB）、做 5 万次坐标变换与 `Path.lineTo`，外加抗锯齿描边。60~120Hz 的触摸事件下必然掉帧，并伴随频繁 GC 抖动。

**改动**：

1. **交互期零矢量重绘**：新增 `baseMatrix` 记录生成缓存时的视图矩阵。手势期间只计算 `delta = viewMatrix × inverse(baseMatrix)`，用 `canvas.drawBitmap(cache, delta, ...)` 做一次 GPU 位图变换；平移/缩放不再触碰任何图元。增量矩阵用 2×3 仿射数值直接求解，避开 `Matrix.pre/postConcat` 的乘法顺序歧义（已用一般仿射含旋转/缩放/平移验证，映射误差 < 1e-13）。
2. **手势结束恢复精度**：`ACTION_UP` / `ACTION_CANCEL` 触发一次精确矢量重绘，线宽与文字按最终比例重新计算，避免位图放大的模糊感。累计平移超过 240px 或缩放比超出 `0.45×~2.2×` 时也会中途重建基准，防止缓存边缘露白或过度模糊。
3. **重绘路径优化**：复用一块映射缓冲区（消除每帧大数组分配）；按屏幕包围盒裁剪视口外图元；对超密集折线按 0.75px 屏幕距离抽稀并强制保留首尾（放大后自动恢复细节）；文字改为手工切行、屏幕外跳过、最大字高钳到 300px；`ACTION_MOVE` 改用 `postInvalidateOnAnimation()` 跟随 VSYNC。

**验证**：抽稀前后并排渲染对比，圆、椭圆、样条、图框长直线、各多边形均完整无断裂；`01_flange.dxf` / `02_bracket.dxf` 点数原样不变（1672 / 790），只有超密集图元被压缩。测量点、放大镜源帧、双击复位、轻点取点、长按吸附等交互路径保持不变。

## v1.0.9：修复综合机械工程图 DWG 打开空白

**问题**：真机点开「综合机械工程图」显示全黑，提示「解析失败: DWG 解析失败（错误码 1，文件可能损坏或版本过旧）」。

**排查**：内置示例用的是 LibreDWG 官方测试集 `example_2013.dwg`（R2013 / AC1027）。桌面 host 版 `dwg2dxf` 转它完全成功（rc=0，612K DXF、226 图元），但设备端 `libdwg.so` 返回 `DWG_ERR_CRITICAL`（错误码 1）。把 host 版换成设备端 NDK 的 `config.h`（`HAVE_ALIGNED_ACCESS_REQUIRED`、`HAVE_ICONV` 缺失等）**重新编译后跑同一文件仍成功**，说明不是编译配置差异，而是 arm64 + bionic 运行时特有（沙箱无 emulator / qemu，无法真机复现）。R2013 在 LibreDWG 0.14 属实验性支持，host 转换时就带大量 `Unstable Class object` 警告，设备端更易触发致命错误。

**修复（多层兜底，保证示例必定可显示）**：

1. **内置示例降级为 R2000**：换成官方 `example_2000.dwg`（AC1015，同一张综合工程图，226 图元 / 14 处文字）。R2000 是 LibreDWG 支持最成熟、最稳定的版本。
2. **预转换 DXF 镜像兜底**：`tools/gen_samples.py` 用 host `dwg2dxf` 生成 `06_mech.dxf` 一并打包。设备端原生解码仍失败时，`DxfActivity` 自动加载该镜像（仅对内置示例生效），并 Toast 说明「已显示随包预转换的 DXF（图形内容一致）」——**这条链路完全不依赖原生库，任何设备都能显示**。用户外部导入的 DWG 仍走原生转换、如实报错。
3. **DWG 转换链路加固**：
   - 输出路径改为「不存在的新文件」。`dwg2dxf` 对已存在输出会走 `stat`/`overwrite`/`unlink`/`access` 分支，在部分 Android 设备上因 `-y` 解析或 `access()` 行为差异累积 IO 错误返回 1；指向新文件可直接 `fopen("wb")` 创建。
   - **容错**：原生返回非 0 时不再直接抛异常——只要输出 DXF 有实质内容（>64B）就继续用 `DxfParser` 解析；LibreDWG 对较新版本常带 warning 返回非 0 但仍写出可用 DXF。
   - **版本诊断**：读取 DWG 头 6 字节识别 R14/R2000/R2004/R2007/R2010/R2013/R2018，失败时给出「此版本较新或含暂不支持的对象，建议另存为 R2000 / DXF」等可操作提示。
4. **修复通用缺陷「解析成功却看不见图」**：官方测试图含 `±1e20`「无穷」哨兵与 `-2680430`、`972635` 等远处废点，包围盒跨度 341 万，而主图真实坐标只在 `x∈[-2450,330]`、`y∈[0,3080]`，`fitToScreen` 会把主图缩成一个点。现在：
   - `DxfParser.addBounds` 过滤 NaN/Inf/`|v|≥1e18` 哨兵；
   - 新增 `computeFitBounds`：按几何点 2%~98% 分位数计算**鲁棒 fit 包围盒**（本例 341 万 → 1.1 万，缩小 309 倍），仅在裁剪后范围不足原始 60% 时启用，不影响正常图纸；
   - `Cad2DView.fitToScreen`/缩放钳制、默认字高、`PickIndex.build2D` 统一改用该包围盒；拾取索引另跳过含哨兵坐标的实体，避免 `eps` 被撑大导致主图短线段被误判为退化线。
   - 测量仍使用真实图纸坐标（反投影），不受 fit 裁剪影响。

**验证**：5 套 JVM 回归全绿——示例解析 0 失败、拾取算法 36/36、真实示例索引全通过、2D 测量 19/19（含新增 DXF 镜像）、DWG 兜底链路 14/14（镜像解析 226 图元 / 鲁棒包围盒 / 特征索引 2614 特征无 NaN / 轻点长按取点 / R2000 版本头）。APK v2+v3 签名、zipalign、15 个 assets、3 个 `arm64-v8a` 原生库均校验通过。

## v1.0.8：修复 2D 测量失效，新增轻点快捷取点

**问题**：v1.0.7 起 2D 长按松手后完全取不到测量点、测不出任何尺寸。

**根因**：`PickEngine.pick2D` 把 `Android Matrix.getValues()` 的前 6 项误当成 `java.awt.geom.AffineTransform.getMatrix()` 的顺序 `[scaleX, skewY, skewX, scaleY, tx, ty]` 解析。Android 真实顺序是 `[MSCALE_X, MSKEW_X, MTRANS_X, MSKEW_Y, MSCALE_Y, MTRANS_Y]`，错位后 `det = a*d - b*c` 恒为 0，仿射逆变换失效 → `fallback = null`、`best = null`、候选为 0 → 松手无点可记，测量链路整体断掉。JVM 回归当初用自定义顺序构造仿射数组，因此 31 项全过却没覆盖真机路径。

**修复**：

- `pick2D` 按 Android 真实顺序解析（`x' = m0*x + m1*y + m2`，`y' = m3*x + m4*y + m5`），`det`、反投影、候选投影全部恢复正确；
- 回退点计算与特征索引解耦：索引后台尚未构建完、或图纸无任何特征时，**仍能取到反投影点**，测量不再依赖索引就绪；
- 新增针对性回归（真机 `getValues` 顺序、无索引、空图纸、含错切的一般仿射），并用真实示例 + 复刻 `fitToScreen` 的数组做端到端测距验证（115.20 mm / 76.80 mm，与理论值一致）。

**双路径取点**（2D 测量模式）：

| 操作 | 行为 | 适用场景 |
|---|---|---|
| **轻点**（按下未触发长按、几乎不移动、非多指） | 直接反投影取一个图纸点，**不吸附** | 快速测任意两点距离；不担心手指误吸 |
| **长按 300ms + 放大镜** | 智能吸附 + 遮挡剔除，松手锁定最佳特征 | 需要精确落在顶点/交点/圆心/边中点/面中心 |

长按路径完全保留 v1.0.7 的能力；轻点是纯反投影，规避「手指面积远大于特征、直接点按误吸」。双指缩放后的抬手、双击清空的第二下均不会误记点。**3D 测量交互未改动**，仍为长按放大镜精确拾取。

## v1.0.7：精确拾取交互

手机手指接触面积远大于工程图纸的顶点/交点，直接点按会误吸附。本版把取点方式从「单击」改为「**长按预览、确认式拾取**」。

### 交互流程

1. 打开图纸/模型 → 点顶部「测量」。
2. 在目标位置**按住 300ms**：出现圆形放大镜（默认 3×，可在「设置」里调 2–4×），中心十字对准当前拾取点；放大镜自动避开顶部工具条并优先显示在手指上方，不被手指遮挡。
3. **拖动**时放大镜、候选高亮、吸附阈值圈实时跟随；不同颜色标记不同特征类型，最佳候选带高亮圆环与类型标签。
4. **松手锁定**最佳特征，作为测量点；可连续取点测折线总长 / 空间距离。
5. 短按或拖动超过 12px 不触发长按放大镜（3D 下仍走原有的平移、缩放、旋转；2D 测量模式下轻点会额外取一个反投影点，见 v1.0.8）；「清除」或双击清空测量点。

顶部「设置」可调整**吸附阈值（4–32px，默认 10px）**与**放大镜倍率（2.0–4.0×）**。

### 候选特征与优先级

模型/图纸加载时在后台一次性预处理全部候选特征，之后拾取只做「附近块查询 → 投影 → 可见性判断」。

| 优先级 | 类型 | 2D 来源 | 3D 来源 |
|---|---|---|---|
| 1 | **交点** | 线段真实交叉点 | 锐边（相邻面夹角 > 35°）/边界轮廓的棱线中点、边界环棱角拐点 |
| 2 | **圆心/中心** | CIRCLE/ARC/ELLIPSE 定圆（圆弧用三点定圆） | 近似圆形边界环（孔、圆柱端面）拟合圆心 |
| 3 | **顶点** | 折线端点、POINT 实体 | 去重网格顶点 |
| 4 | **边中点** | 线段中点 | 去重网格边中点 |
| 5 | **面中心** | 填充多边形质心 | 三角形质心（带外法线） |

评分 = 归一化屏幕距离 + 类型优先级权重 + 轻微深度项。v1.0.18 起权重为 交点 0 / 圆心 0.10 / 顶点 0.25 / 边中点 0.40 / 面中心 0.55：同等屏幕距离下**交点、中心点优先吸附**；顶点只有在明显更近（约 1/4 吸附半径的差距）时才会反超。

### 遮挡 / 可见性剔除

- **3D**：从相机局部位置向每个候选投射射线，用**三角形 BVH** 求最近交点。若存在明显更近的表面（超出绝对+相对深度容差），说明候选在**背面或模型内部**，直接剔除；带外法线的面中心/圆心另做法线朝向判断。射线擦过顶点导致求交失败时自动做 1–5px 扰动重试。
- **2D**：落在填充面（SOLID/HATCH）内部且不在边界上的候选视为被覆盖的**内部特征**，剔除；边界顶点保留。

### 加速结构与性能

- **均匀空间网格分块**：候选按坐标散列，拾取只访问指尖附近若干块；射线未命中时自动退化为全量分块查询，保证不漏吸。
- **PickBVH**：中位数分割 + 最长轴划分的三角形树（叶子 ≤ 8 面），双面 Möller–Trumbore，用于遮挡射线求交；复杂度约 O(log N)。
- **LOD / 分块**：v1.11.0 起改为「每块限流」（2D 96 / 3D 72，块内先保高优先级再均匀补齐），全局硬上限 24 万；局部密度恒定，图纸再密也不会整片区域丢失吸附点，超大装配体仍能在帧预算内响应。
- **帧预算**：3D 为连续渲染，每帧最多执行一次拾取查询；放大镜源帧用 `glReadPixels` 只回读指尖附近 **192×192** 小块（非全屏），2D 则复用离屏缓存 Bitmap，拖动时无需重绘整张图。

实测（桌面 JVM，纯算法层）：

| 场景 | 结果 |
|---|---|
| 36 项算法回归断言 | 全通过（含新增的真机 getValues 顺序、无索引回退、空图纸、含错切仿射 5 项；以及五类特征、BVH 求交、遮挡剔除、优先级、旋转模型坐标系自洽） |
| 20004 三角形大模型 | 索引/BVH 构建 125–183ms（加载时一次性）；LOD 83350 → 27833 特征、1348 分块 |
| 该模型 100 次拾取 | 平均 **0.26–0.43ms**，最差 **7.5–9.6ms**（远低于 100ms 要求，留足 ≥30fps 余量） |
| 真实示例 | 2D 法兰盘 DXF 2248 特征 / 29ms；3D 法兰盘 STL 4284 特征 + BVH 319 节点 / 11ms |
| 14 份示例 | 全部解析并成功构建索引（DWG 回转 DXF 含 13 个填充面，可验证遮挡剔除） |

> 顺带修正了旧版 3D 测量点被 `model` 矩阵二次变换的问题：`mvp = proj*view*model` 直接作用于居中后的局部坐标，反投影射线本就在局部系；现在特征索引、BVH、测量点、标注投影统一使用同一套局部坐标，旋转模型下拾取不再偏斜（回投影误差 0.007px）。

## 内置示例清单

| 文件 | 类型 | 内容 |
|---|---|---|
| `01_flange.dxf` | 2D | 法兰盘工程图（尺寸线、中心线、6 孔、中文标题栏、$INSUNITS=mm） |
| `02_bracket.dxf` | 2D | L 型支架零件图（多段线、圆弧、孔径标注） |
| `03_floorplan.svg` | 2D | 建筑平面图（墙、门窗、房间文字） |
| `04_gear.plt` | 2D | HPGL 花瓣曲线与图框 |
| `05_toolpath.nc` | 2D | G-code 轮廓铣削刀路（含 G2/G3 圆弧） |
| `06_mech.dwg` | 2D | 综合机械工程图（DWG **R2000**，226 图元 / 14 文字，LibreDWG 官方测试集） |
| `06_mech.dxf` | 2D | 上者的**预转换 DXF 兜底镜像**（不在示例列表单独列出）；设备端原生库无法解码 DWG 时自动加载 |
| `07_pcb.gbr` | 2D | PCB 光绘板图 Gerber RS-274X（板框走线、矩形/圆形焊盘、G36 铜皮） |
| `08_drill.drl` | 2D | PCB 钻孔图 Excellon（两把刀、5 个孔、十字中心标记） |
| `09_plan.svgz` | 2D | 建筑平面图 SVGZ（`03_floorplan.svg` 的 gzip 压缩版） |
| `10_sheet.pdf` | 2D | 双页 A4 工程图 PDF（法兰盘 / L 型支架，演示 ◀ ▶ 翻页） |
| `11_scan.png` | 2D | 模拟扫描件图纸 PNG（带噪点、尺寸线与标题栏） |
| `11_flange.stl` | 3D | 法兰盘（二进制 STL，1056 三角形） |
| `12_flange.step` | 3D | 法兰盘 STEP（OCCT 导出） |
| `13_flange.iges` | 3D | 法兰盘 IGES（OCCT 导出） |
| `14_bracket.obj` | 3D | L 型支架 OBJ |
| `15_tetra.ply` | 3D | 四棱台 PLY（ascii） |
| `16_pyramid.off` | 3D | 四棱锥 OFF |
| `17_blocks.3mf` | 3D | 组合块 3MF（ZIP + XML） |
| `18_tri.glb` | 3D | 三棱柱 glTF 2.0 GLB |
| `19_pyramid.wrl` | 3D | 四棱锥 VRML 2.0（IndexedFaceSet，6 三角面） |
| `20_cube.vtk` | 3D | 立方体 legacy VTK POLYDATA（6 个 POLYGONS → 12 三角面） |
| `21_block.dae` | 3D | 方块 Collada 1.4.1（triangles，12 三角面） |
| `22_x3d_scene.x3d` | 3D | 四棱锥 X3D **XML 编码**（IndexedFaceSet + DEF/USE，6 三角面） |
| `23_block.amf` | 3D | 方块 AMF 1.1（8 顶点 / 12 三角面，2×2×2 mm） |

> v1.20.0 起仓库只保留 2 份内置示例（`01_flange.dxf`、`11_flange.stl`）。`tools/gen_samples.py` / `tools/gen_extra_samples.py` 仍保留，可按需重新生成历史上的 40 余份示例（覆盖全部支持格式）；部分示例依赖 LibreDWG 自带测试数据集或 reportlab / Pillow。

## 测量用法

**通用**：打开图纸/模型 → 顶部「测量」→ 底部出现工具面板，选一种 2D 模式后取点即得结果。顶部「设置」可调吸附阈值与放大倍率。

**2D 取点（两种方式，可混用）**：

- **轻点取点**：直接点一下图上任意位置，取该处的图纸坐标（纯反投影，不吸附），最快；
- **长按 300ms 精确取点**：出现放大镜，拖动微调候选，**松手锁定**最佳特征（顶点/交点/圆心/边中点/面中心）。长按未命中任何特征时用视图逆矩阵反算图纸坐标作为回退点，因此**任何位置都能取到点**。

**2D 七种模式**（底部 3×3 工具面板切换）：

| 模式 | 点数 | 结果 |
|---|---|---|
| 自由长度 | 2~12 | 末段距离、ΔX/ΔY、方位角；连续取点累加折线总长 |
| 水平长度 | 2 | 只量 ΔX 的绝对值（忽略高差），画面上画水平尺寸线 |
| 竖直长度 | 2 | 只量 ΔY 的绝对值（忽略水平偏差），画面上画竖直尺寸线 |
| 角度 | 3 | 起点→顶点→终点的夹角，附两边长度与方位角 |
| 弧长 | 3 | 起点→弧上点→终点的外接圆弧长（支持优弧），附半径、弦长、圆心角 |
| 面积 | 3~32 | 顶点自动闭合，鞋带公式面积 + 周长 |
| **坐标** | 1 | 该点图纸坐标 X / Y（随比例尺换算），画面上画十字与读数 |

固定点数的模式取满后再点即自动开始新一次测量；清空走「工具」→「清除测量标注」。单位取自 DXF 的 `$INSUNITS`（示例为 mm），未声明时显示「单位」。

**图片 / PDF 的比例尺**：位图页默认按页面像素（px）测量，量出的数值只是像素。点底部「设比例」，用图纸上一段已知长度标定：

1. 先用「自由长度」在图上取这段已知长度的两个端点（例如标题栏标注的 100 mm）；
2. 点「设比例」→ 选「按图上已知长度标定」→ 输入 `100`、单位 `mm` → 确定；
3. 之后所有长度、弧长、面积都显示为 mm（面积按比例尺平方换算），PDF 翻页保留该比例。

也可直接输入 `1 px = X mm`（例如按扫描 DPI 计算），或点「恢复 1:1」回到像素单位。

**3D 四种测量模式**（「工具」→「测量模式」切换）：两点距离（ΔX/ΔY/ΔZ）、单点坐标 XYZ、三点夹角（附两边长度）、累计折线长度（最多 12 点）。标注随旋转/缩放实时跟随；「复位」复位视角，「视图」切正交预设。数值为**模型原始单位**（STL/OBJ/PLY 等本身不带单位信息），坐标相对模型包围盒中心。若长按位置没有任何可见特征，回退到 BVH 射线命中的表面点；点在模型空白处会提示未命中。

## 剖面（3D）

顶部「剖面」→ 弹出控制面板（操作逻辑类似 Open CASCADE 的 CAD Assistant）：

| 控件 | 作用 |
|---|---|
| X / Y / Z | 选择剖切平面轴向（模型局部坐标，与导入文件坐标系一致；Z 即上下剖） |
| 位置滑块 | 实时移动剖切平面（±100% 模型半径），保留滑块一侧的模型 |
| 反方向 | 只翻转保留侧，平面位置不变 |
| 显示剖面填充 | 在剖开处绘制截面（stencil 差分盖），可关闭只看空腔 |
| 关闭剖面 | 还原完整模型 |

剖面开启时旋转、缩放、测量照常可用；被剖掉一侧的特征（顶点/圆心等）不再参与长按拾取，避免吸到看不见的点。数学与渲染分离：`ClipPlane`（纯 Java）负责平面与保留侧判定，片元着色器按 `dot(n,p)-d` discard，截面盖用两步模板缓冲差分（正面 DECR / 背面 INCR）+ 深度测试合成。

## 支持格式

| 格式 | 类型 | 解析器 | 说明 |
|---|---|---|---|
| **DWG** | 2D | `DwgParser` + 原生库 | GNU LibreDWG（GPLv3）JNI 转 DXF 后渲染；R14/R2000 支持最成熟，R2004+ 视设备而定；内置示例带 DXF 兜底；失败时提示版本与另存建议 |
| DXF | 2D | `DxfParser` | R12~R2018 ASCII；LINE/CIRCLE/ARC/LWPOLYLINE(凸度)/POLYLINE/ELLIPSE/SPLINE(NURBS)/TEXT/MTEXT/ATTRIB/POINT/SOLID/TRACE/3DFACE/LEADER/HATCH；块引用 INSERT（嵌套/阵列）、DIMENSION 匿名块、BYLAYER 颜色、图纸空间过滤、`$INSUNITS` 单位、GBK 中文 |
| SVG | 2D | `SvgParser` | line/rect/circle/ellipse/polyline/polygon/path(M L H V C S Q T A Z)/text，g 嵌套与 transform |
| HPGL / PLT | 2D | `HpglParser` | PU/PD/PA/PR/CI/AA/SP，按笔号着色 |
| G-code (NC) | 2D | `GcodeParser` | G0/G1/G2/G3（I/J 与 R 圆弧）、G90/G91 |
| **PDF** | 2D | 系统 `PdfRenderer` | 逐页渲染为位图，◀ ▶ 翻页；页面坐标即测量坐标（单位 px） |
| **图片** | 2D | `BitmapFactory` | PNG/JPG/JPEG/BMP/WebP/GIF，2048 长边降采样防 OOM |
| SVGZ | 2D | `GZIPInputStream` + `SvgParser` | gzip 压缩的 SVG |
| **Gerber** | 2D | `GerberParser` | RS-274X：FS/MO/AD(C,R,O,P)/D01-D03/G36-G37/LP；扩展名 gbr/gtl/gbl/gko/gbs/gts/gto/gtp/gml |
| **Excellon** | 2D | `GerberParser` | M48/工具直径/孔位（drl/xln），自动与 Gerber 区分 |
| STL | 3D | `MeshParser` | 二进制 + ASCII 自动识别 |
| OBJ | 3D | `MeshParser` | v/f 面，扇形三角化 |
| PLY | 3D | `PlyParser` | ascii / binary_little_endian / binary_big_endian |
| OFF / COFF | 3D | `OffParser` | 文本网格 |
| 3MF | 3D | `ThreeMfParser` | ZIP + XML |
| **AMF** | 3D | `AmfParser` | ISO/ASTM 52915 增材制造 XML：多 object / volume、vertices 与 triangle |
| glTF / GLB | 3D | `GltfParser` | glTF 2.0；GLB 与内嵌 data URI，节点矩阵/TRS、多 primitive；不支持外部 .bin 与贴图 |
| **STEP / STP** | 3D | `StepParser` + 原生库 | Open CASCADE (OCCT 7.8.1, LGPL-2.1)：B-Rep 读取 + 三角化，AP203/AP214/AP242 |
| **IGES / IGS** | 3D | `StepParser` + 原生库 | OCCT IGESControl_Reader |
| **VRML / X3D 经典编码** | 3D | `VrmlParser` | WRL / VRML / X3D 经典编码的 `IndexedFaceSet`，多边形扇形三角化 |
| **X3D XML 编码** | 3D | `X3dXmlParser` | `.x3d` 按文件头嗅探：XML 编码走 coordIndex / index / TriangleSet，支持 Coordinate 的 DEF/USE，Y 轴向上 |
| **VTK** | 3D | `VtkParser` | legacy ASCII POLYDATA：POINTS + POLYGONS / TRIANGLE_STRIPS |
| **Collada** | 3D | `DaeParser` | DAE XML：source/float_array、vertices POSITION、triangles/polylist/polygons（多 input offset） |

## 为什么不能直接打开 PRT 等原生 CAD 格式

`.prt`、`.sldprt`、`.ipt`、`.CATPart`、`.x_t`、`.jt` 这类**原生 CAD 格式**与 DXF / STEP / STL 有本质区别：它们是厂商私有的参数化 B-rep 二进制文件，没有公开规范，解码依赖厂商几何内核授权。因此本 App **不做无效尝试**，而是在识别到这些扩展名时直接弹出转换指引（首页「格式兼容与转换指引」折叠分组可随时查看完整对照表）。

| 障碍 | 说明 |
|---|---|
| 无公开规范 | `.prt` 为 undocumented binary，连 magic bytes 都未公布；Creo 每次保存还会生成 `part.prt.1` / `.2` 修订文件 |
| 一种扩展名多种格式 | `.prt` 至少对应 PTC Creo、Siemens NX、CADKEY 三种**互不兼容**的二进制格式 |
| 内核授权 | 需 Granite (PTC) / Parasolid (Siemens) 几何内核，开源项目拿不到 |
| 开源内核覆盖有限 | OCCT 开源版（LGPL-2.1）只含 STEP / IGES / BREP / STL / VRML / PLY / OBJ / glTF / XCAF；NX / Creo / CATIA / SolidWorks / Inventor / Parasolid / JT / ACIS 的读取属于 Open Cascade 的**商业数据交换组件**，需额外授权 |
| 无 Android 运行时 | 能读 PRT 的 CAD Exchanger SDK / HOOPS Exchange / Datakit / Creo View 均为商业产品，且不提供 Android arm64 版本 |
| 社区共识 | FreeCAD 官方说明无法直接打开 Creo / SolidWorks / CATIA 原生文件，做法同样是「先导出 STEP」 |

**可落地的做法**：在桌面 CAD 里「文件 → 另存为 / 导出」为下列格式，传到手机即可打开 —— 全部是本 App 已支持的格式，并自动继承 2D / 3D 测量与精确拾取。

| 来源软件 | 原生格式 | 推荐导出 |
|---|---|---|
| PTC Creo / Pro-ENGINEER | `.prt` `.asm` `.drw` | **STEP AP242** (`.step`/`.stp`)、IGES、STL、OBJ；工程图 PDF / DXF |
| Siemens NX / Unigraphics | `.prt` | STEP AP242、IGES、STL、OBJ |
| SolidWorks | `.sldprt` `.sldasm` `.slddrw` | STEP、IGES、STL；工程图 PDF / DXF |
| Autodesk Inventor | `.ipt` `.iam` `.idw` | STEP、STL、OBJ；工程图 PDF / DXF |
| Dassault CATIA V5/V6 | `.CATPart` `.CATProduct` `.CGR` `.3dxml` | STEP、IGES、STL；工程图 PDF / DXF |
| Solid Edge | `.par` `.psm` `.asm` `.dft` | STEP、IGES、STL；工程图 PDF / DXF |
| Parasolid / ACIS / JT | `.x_t` `.x_b` `.sat` `.sab` `.jt` | STEP、IGES、STL、OBJ |
| Rhino / Fusion 360 | `.3dm` `.f3d` `.f3z` | STEP、IGES、STL、OBJ、glTF |
| Revit / Navisworks / Bentley / Autodesk DWF | `.rvt` `.rfa` `.nwd` `.dgn` `.dwf` | DXF 或 PDF（二维图纸；本 App 暂不支持 IFC） |

> 导出优先级：**三维模型选 STEP AP242**（保留精确 B-rep、装配结构与颜色；AP203 / AP214 / AP242 本 App 均支持），体积敏感选 STL / OBJ / glTF；**二维工程图选 PDF 或 DXF**。

参考：[OCCT 官方数据交换组件公告](https://github.com/Open-Cascade-SAS/OCCT/discussions/1157)（列出 LGPL 内置格式与商业扩展格式）、[FreeCAD 机械工程指南 FAQ](https://sekkei-tech.com/freecad-mechanical-engineering-guide)、[PRT 格式技术说明](https://www.file-extension.info/format/prt)、[CAD Exchanger PRT 说明](https://cadexchanger.com/prt-to-freecad/)、[STEP AP203/214/242 差异](https://www.optellix.com/blog/what-is-a-step-file)。

## 原生库与许可

- **LibreDWG 0.14**（GPLv3）：NDK r27c 交叉编译为 `libdwg.so`，JNI 走 `dwg2dxf` 转 DXF。分发本 APK 时需遵循 GPL 条款，本项目源码已随包提供。
- **OCCT 7.8.1**（LGPL-2.1 带专例条款）：交叉编译静态库与 `jni/step_jni.cpp` 链接为独立 `libstep.so`，动态链接分发无需开源整个应用。
- v1.19.0 起已删除冗余的 `libc++_shared.so`（两个业务 so 均静态链接 C++ 运行时）；`libstep.so` 另用 `-static-libstdc++` 静态链接 C++ 运行时。
- 原生库仅 **arm64-v8a**；32 位设备打开 DWG/STEP/IGES 会明确提示不支持，其余纯 Java 格式不受影响。

### 重新编译原生库（可选）

```bash
# LibreDWG
TOOLCHAIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64
export CC=$TOOLCHAIN/bin/aarch64-linux-android24-clang
libredwg-0.14/configure --host=aarch64-linux-android --disable-bindings \
    --disable-docs --enable-release --disable-werror --disable-static --enable-shared
make -j
# 把 dwg2dxf.c 以 -Dmain=dwg2dxf_main 与 jni/dwg_jni.c 链接 src/.libs/*.o
# 生成 libdwg.so 后 llvm-strip，放入 app/src/main/jniLibs/arm64-v8a/

# OCCT
cmake -G Ninja -S OCCT-7_8_1 -B build-android \
  -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_LIBRARY_TYPE=Static \
  -DBUILD_MODULE_FoundationClasses=ON -DBUILD_MODULE_ModelingData=ON \
  -DBUILD_MODULE_ModelingAlgorithms=ON -DBUILD_MODULE_DataExchange=ON \
  -DBUILD_MODULE_Visualization=OFF -DBUILD_MODULE_ApplicationFramework=OFF \
  -DBUILD_MODULE_Draw=OFF -DUSE_FREETYPE=OFF -DUSE_TK=OFF -DUSE_FFMPEG=OFF \
  -DUSE_OPENGL=OFF -DUSE_VTK=OFF -DUSE_TBB=OFF
cmake --build build-android -j
# 链接 jni/step_jni.cpp 与 TK* 静态库 -> libstep.so，strip 后放入 jniLibs/arm64-v8a/
# v1.9.0 起需要 XCAF（TKXCAF / TKLCAF / TKCAF / TKCDF / TKDESTEP / TKDEIGES / TKXSBase 等），
# 用 -Wl,--start-group <全部 TK*.a> -Wl,--end-group 解决静态库循环依赖。
```

宿主端验证彩色 STEP / IGES（生成六面六色示例并读回检查逐面颜色）：

```bash
g++ -std=c++17 -O2 -I$OCCT_HOST/include/opencascade \
  tools/verify_step_color.cpp -Wl,--start-group \
  $OCCT_HOST/lin64/gcc/lib/*.a -Wl,--end-group -lpthread -ldl \
  -o /tmp/verify_step_color
/tmp/verify_step_color gen 37_colored_box.step
/tmp/verify_step_color verify 37_colored_box.step   # 期望 STEP_COLOR_OK
```

## 功能

| 功能 | 说明 |
|---|---|
| 2D 图纸 | 上表全部 2D 格式；ACI 颜色、图层、GBK 中文、文字自动提亮与自适应字高 |
| 3D 模型 | 上表全部 3D 格式；面法线光照、动态 near/far 深度、双面光照、自动居中缩放 |
| **精确拾取** | 300ms 长按、2–4× 放大镜 + 中心十字 + 吸附阈值圈、候选高亮、松手锁定；吸附阈值可配（默认 10px） |
| **轻点取点**（2D） | 测量模式下轻点直接反投影取点测距，不做吸附；与长按精确拾取并存 |
| **候选索引** | 五类特征按优先级评分；空间网格分块 + 三角形 BVH；遮挡/背面/内部特征剔除；v1.11.0 起按块限流（单块 2D 96 / 3D 72，全局硬上限 24 万），不再整表砍到 30000 |
| **2D 测量** | 八种模式：自由/水平/竖直长度、角度、弧长、面积、坐标、半径/直径；位图页可「设比例」标定为实际单位（面积按比例尺平方换算）；DXF 取 `$INSUNITS` |
| **3D 测量** | 菜单保留 8 种通用模式：距离、坐标、夹角、累计、孔径、面距、体积、多面面积（v1.18.0 起收拢入口；底层另保留壁厚、孔距、点面距、轴面距、垂距、点线、定向、面周长、一圈周长、胶条圈长等算法，暂未开放菜单）；特征点或表面回退点，标注随视角更新 |
| **图层 / 批注** | 图层显隐与全显/全隐、**反选 / 仅保留勾选 / 长按隔离单层**；自由线/箭头/**引线**/云线/文字批注按图纸坐标持久化，橡皮/撤销/换色，可叠加导出 |
| **公差判定**（v1.9.0） | 「测量 → 公差」设名义值 ± 上 / 下偏差，结果直接标「✓ 合格 / ✗ 超差」，超差在结果条与记录里标红；支持对称预设、按量纲或按测量模式限定适用范围，全局持久化 |
| **双单位并排**（v1.9.0） | 测量结果在明细里并排给出 mm ↔ inch（面积 in²、体积 in³），结果条 / 记录 / 复制文本一致；可在公差对话框开关 |
| **真实弧段面积**（v1.9.0） | 面积模式「弧段」把某条边改成真实圆弧，面积与周长按解析积分计算（不再用折线近似），边界按圆弧绘制；「撤弧」回退折线 |
| **STEP / IGES 面颜色**（v1.9.0） | 原生库走 OCCT XCAF 读取面样式色（`ColorSurf / Gen / Curv`），随包两份六面六色示例；CAF 失败自动回退旧几何路径 |
| **导出 / 打印 / 框选** | 导出当前画面（含测量标注与批注）到系统图库并分享；**系统打印**（按所选纸张等比居中，可另存为 PDF）；**框选局部截图**拖动取景框直接导出该区域 |
| **大图纸与内存（v1.11.0）** | 2D 分块渲染（只画视口内图元）、拾取特征按块限流（突破 30000）、PDF 相邻页预加载与 LRU 页缓存、按内存水位自动降级（完整 / 精简 / 省内存） |
| **面周长（v1.12.0）** | 点一个平面自动提取完整轮廓：周长、边数、长×宽、净面积、内环数；轮廓描在模型上 |
| **标注单条管理（v1.13.0）** | 固化标注「点哪条删哪条」、测量记录逐条删除，均即时持久化 |
| **多面累计面积（v1.14.0）** | 3D 连续点多个平面，逐面累计表面积并描出轮廓，撤销逐面回退 |
| **一圈周长（v1.14.1）** | 3D 点圆柱 / 孔壁读 π×Ø；点复杂轮廓（腰形孔、多边形孔、垫片）边附近自动取最近的闭合环，不规则一圈不用描点 |
| **胶条圈长（v1.14.3）** | 点在粘好的胶条圈（O 形、方条、椭圆、D 形）上，自动量胶条展开长度 = (外圈周长+内圈周长)/2，即沿圈中心线一周的下料长度；外圈 / 内圈描在模型上 |
| **导出 / 最近打开** | 导出当前画面（含测量标注与批注）到系统图库并分享；首页「最近打开」折叠分组保留 12 条记录 |
| **显示与个性化** | 背景色（深/浅/蓝图）、反色、线宽倍率 0.5–3×、全屏沉浸；设置本地持久化 |
| **边线叠加** | 二面角 > 25° 的硬边与边界边描线，圆柱面靠平滑法线表现；随剖面裁剪 |
| 手势 | 2D：单指平移、双指缩放、双击复位；3D：单指旋转、双指缩放、**双击复位**（v1.6.6 补齐）、顶栏「复位」；测量模式下轻点/双击均记取点，清空走「工具」→「清除测量标注」；短按/拖动不触发长按放大镜（2D 轻点取点除外）；拾取时放大镜固定左上角、选取十字显示在手指上方；**取点锁定成功有震动触感反馈**（v1.6.6） |
| 文件入口 | 内置文件选择器；系统文件管理器「打开方式」直接进入；首页「最近打开」一键回看 |
| 内置示例 | 主界面 2D/3D 分组默认折叠，展开可见 2 份示例（2D / 3D 各 1，v1.20.0 精简）；点开即看 |
| **鲁棒取景** | 自动剔除 `1e20` 哨兵与远处废点对包围盒的污染，避免主图被缩成一个点 |

## 源码结构

```
CadViewer/
├── CadViewer.apk
├── README.md
├── samples/                        # 内置示例 2 份（01_flange.dxf / 11_flange.stl，与 assets 一致）
├── tools/
│   ├── build.sh                    # 一键构建：aapt2 → javac → d8 → 组装 → zipalign → apksigner（支持环境变量覆盖 SDK / 签名）
│   ├── gen_samples.py              # 生成 01~06 / 11~18 示例
│   ├── gen_extra_samples.py        # 生成 v1.0.11 新增的 07~11 / 19~21 示例
│   ├── Probe21.java               # v1.9.0 单位 / 公差 / 圆弧边界精确面积（67 项）
│   ├── Probe27.java               # v1.14.3 粘圈胶条展开长度（15 项）
│   ├── Probe28.java               # v1.15.0 核心准确性回归：看图 + 测量（48 项）
│   ├── ProbeZip.java              # v1.22.0 zip 直开：扫描 / 过滤 / 解压 / 炸弹防护（22 项）
│   └── run_probes.sh              # 一键在桌面 JVM 跑全部回归探针（67+15+48+22=152 项）
└── app/src/main/
    ├── AndroidManifest.xml
    ├── assets/                     # 01_flange.dxf（2D）+ 11_flange.stl（3D）
    ├── java/com/workbuddy/cadviewer/
    │   ├── MainActivity.java       # 首页：打开文件 + 可折叠示例/指引分组 + VIEW 分流 + 专有格式弹窗
    │   ├── DxfActivity.java        # 2D 查看页 + PDF 多页翻页 / 位图页加载 / 八种测量工具面板 / 设比例
    │   ├── Model3DActivity.java    # 3D 查看页 + 测量/设置工具条
    │   ├── Cad2DView.java          # 2D Canvas、离屏缓存+交互期位图变换、位图页模式、八种测量叠加绘制、视口裁剪/LOD、手势
    │   ├── Model3DView.java        # GLSurfaceView、按帧拾取、局部帧回读、标注层
    │   ├── PickFeature.java        # 候选特征结构、类型/优先级/配色
    │   ├── PickConfig.java         # 吸附阈值 / 倍率 / 长按阈值配置
    │   ├── PickIndex.java          # 特征提取（2D/3D）、空间分块、LOD
    │   ├── PickBVH.java            # 三角形 BVH + 射线求交
    │   ├── PickEngine.java         # 投影、屏幕距离、深度容差、遮挡剔除、最佳选择
    │   ├── PickTouchController.java# 300ms 长按状态机与手势分发
    │   ├── MagnifierRenderer.java  # 放大镜绘制（圆形裁剪、十字、候选高亮）
    │   ├── MagnifierOverlay.java   # 放大镜叠加 View
    │   ├── PickSettings.java       # 拾取参数对话框
    │   ├── MeasureMath.java        # 4x4 变换/求逆 + Möller–Trumbore（可 JVM 单测）
    │   ├── MeasureMode.java        # 八种 2D 测量模式（标签 / 提示 / 点数上下限）
    │   ├── Measure2D.java          # 投影 / 夹角 / 三点定圆弧 / 鞋带面积 / 比例尺换算（可 JVM 单测）
    │   ├── MeasureScaleDialog.java # 位图页比例尺标定对话框（按已知长度或直接输入）
    │   ├── DrawSettings.java       # 显示配置数据（反色 / 线宽 / 全屏 / 线框，可 JVM 单测）
    │   ├── AppPrefs.java           # SharedPreferences + JSON：显示设置 / 最近打开 / 批注
    │   ├── EntityGrid.java         # v1.11.0 2D 图元空间分块索引（绘制只取视口内图元，可 JVM 单测）
    │   ├── Perf.java               # v1.11.0 内存水位策略（完整 / 精简 / 省内存，可 JVM 单测）
    │   ├── DeviceMemory.java       # v1.11.0 堆与系统可用内存探测
    │   ├── PdfPageCache.java       # v1.11.0 PDF 页位图 LRU 缓存（相邻页预加载）
    │   ├── FaceOutline.java        # v1.12.0 面轮廓提取：共面生长 + 自由边串环 + T 型接点切分（可 JVM 单测）
    │   ├── AssemblyTree.java       # 精简版停用：仅 Model3DView 爆炸遗留缓冲仍依赖（不可达）
    │   ├── ProfileSlice.java       # v1.14.2 截面截交 + v1.14.3 粘圈胶条展开长度：连通分量 + PCA 圈轴 + 中面截交（可 JVM 单测）
    │   ├── DisplayDialog.java      # 2D / 3D 显示设置对话框
    │   ├── LayerDialog.java        # 图层显隐面板
    │   ├── Exporter.java           # 快照导出 + 系统分享
    │   ├── Annotation.java         # 批注数据模型（图纸坐标 + JSON）
    │   ├── AnnotationOverlay.java  # 批注绘制 / 手势 / 橡皮 / 导出合成
    │   ├── ModelInfo.java          # 3D 统计：三角形 / 包围盒 / 表面积 / 体积（可 JVM 单测）
    │   ├── ClipPlane.java          # 3D 剖切平面（轴对齐 + 保留侧判定，可 JVM 单测）
    │   ├── SectionDialog.java      # 剖面控制面板（轴向 / 位置滑块 / 反向 / 填充开关）
    │   ├── DxfParser.java          # DXF（含 $INSUNITS 单位、鲁棒 fit 包围盒）
    │   ├── SvgParser.java / HpglParser.java / GcodeParser.java / GerberParser.java
    │   ├── MeshParser.java / PlyParser.java / OffParser.java / VrmlParser.java / VtkParser.java / DaeParser.java
    │   ├── AmfParser.java / X3dXmlParser.java   # AMF 增材制造 XML / X3D XML 编码
    │   ├── ThreeMfParser.java / GltfParser.java
    │   ├── StepParser.java / DwgParser.java   # JNI 桥（DWG 版本识别/容错/兜底）
    │   ├── FormatGuide.java / FormatGuideDialog.java   # 专有 CAD 格式知识库（纯 Java）+ 弹窗 UI
    │   └── FileTypes.java                    # 扩展名分流（别名 / Creo 修订号 / STEP 族 / 专有格式）
    ├── jni/step_jni.cpp / jni/dwg_jni.c
    ├── jniLibs/arm64-v8a/          # libstep.so / libdwg.so（预编译，arm64-v8a）
    └── res/                            # 应用图标：drawable/ic_launcher_{foreground,background}.xml（前景 group 缩放 0.75）+ mipmap-anydpi-v26 自适应 + 5 档密度 PNG（鹅卵石 / 圆形两套）
```

> `PickFeature` / `PickConfig` / `PickIndex` / `PickBVH` / `PickEngine` / `MeasureMath` / `Measure2D` / `MeasureMode` / `ClipPlane` / `FormatGuide` / `DrawSettings` / `ModelInfo` 与 `GerberParser` / `VrmlParser` / `AmfParser` / `X3dXmlParser` / `VtkParser` / `DaeParser` 均为纯 Java（不依赖 Android API），可在桌面 JVM 上直接跑回归与性能基准；各对话框与叠加层单独承载 Android UI，与数据层分离。

## 重新编译

依赖：JDK 17、Android SDK 的 `build-tools;34.0.0` 与 `platforms;android-34`，以及 `jniLibs/arm64-v8a/` 下已预编译好的两个 `.so`（无需自己编原生库即可出包）。两条构建路径产物等价，任选其一。

### 方式 A：Gradle（Android Studio 可直接打开）

```bash
./gradlew :app:assembleDebug        # 产物 app/build/outputs/apk/debug/
./gradlew :app:assembleRelease      # 产物 app/build/outputs/apk/release/
```

签名：复制 `keystore.properties.example` 为 `keystore.properties` 并填写 `storeFile / storePassword / keyAlias / keyPassword`（该文件已被 `.gitignore` 忽略）；也可改用环境变量 `KEYSTORE / KS_PASS / KEY_PASS / KS_ALIAS`。两者都没有时 release 会退回 debug 签名。版本号 / 版本码直接读 `AndroidManifest.xml`，Gradle 与手工构建共用同一份。

### 方式 B：`tools/build.sh`（无需 Gradle / Android Studio）

```bash
# 1) 构建 APK（脚本自动读取 ANDROID_HOME / ANDROID_SDK_ROOT）
export ANDROID_HOME=/path/to/android-sdk          # 需含 build-tools/34.0.0 与 platforms/android-34
export KEYSTORE=/path/to/your.keystore            # 可选；不设则自动生成一个临时 debug keystore
export KS_PASS=yourpass KEY_PASS=yourpass KS_ALIAS=youralias   # 可选，与上面配套
./tools/build.sh                                  # 输出 ./CadViewer.apk（版本取自 AndroidManifest.xml）

# 2) 可选：跑桌面 JVM 回归（需下载 org.json，或设置 JSON_JAR 指向本地 jar）
./tools/run_probes.sh                             # 期望：67 + 15 + 48 + 22 = 152 项全部通过

# 3) 可选：重新生成示例（仓库内置示例已足够，一般不需要）
python3 tools/gen_samples.py         # 重新生成 01~06 / 11~18 示例
python3 tools/gen_extra_samples.py   # 重新生成 v1.0.11 新增格式示例（需 reportlab / Pillow）
```

手工流程等价于 `aapt2 compile/link`（`-A assets`）→ `javac` → `d8` → 把 `classes.dex` 与 `lib/arm64-v8a/*.so` 加入 APK → `zipalign -p 4` → `apksigner sign`（v2+v3）。脚本会按清单 `extractNativeLibs` 自动决定 `.so` 是否压缩（`false` 不压缩 + 4K 对齐，`true` 压缩），并在 Windows Git Bash 下自动处理路径与 `.bat` 工具。

GitHub Actions（`.github/workflows/build.yml`）会在每次 push / PR 时自动完成「跑回归 + `tools/build.sh` 出 APK + Gradle 构建校验」，并把 APK 作为构建产物上传；打 tag 时自动创建 Release 并附上 APK。CI 优先使用 Secrets 中的 release keystore（`RELEASE_KEYSTORE_BASE64` / `KS_PASS` / `KEY_PASS` / `KS_ALIAS`）签名，fork PR 无 Secrets 时回退临时 debug 签名。

## 已知限制

- 3D 测量数值按模型原始单位；STL/OBJ/PLY 等格式不带单位信息，需按图纸自行换算
- **拾取特征按块限流（v1.11.0）**：单块最多 96（2D）/ 72（3D）个候选，超出时先保圆心 / 交点 / 顶点，再对剩余候选按间隔均匀抽样；因此极密区域（例如上千条线挤在指尖几像素内）仍可能丢掉个别低优先级候选（面中心 / 边中点），高优先级基准点不受影响
- **分块渲染（v1.11.0）**：索引在后台构建（12 万图元约 40ms），构建完成前按全量绘制一次；跨越几十个格子的图框 / 跨图中心线进 huge 列表始终参与绘制，代价是极缩小时仍要遍历这些长图元
- **PDF 预加载（v1.11.0）**：相邻页缓存会额外占用内存（整页 A4 @2048 约 12MB，默认最多 3 页），低内存设备自动降为 1 页并降低渲染分辨率；快速连续翻页时只保留最后一次请求，中间的页不会渲染（翻回去需重渲染一次）
- **内存降级（v1.11.0）**：档位在**模型加载时**按当时的堆余量判定一次，加载后不再升降；「精简」档关闭平滑法线（圆柱面回到逐面色带），「省内存」档只建三角形 BVH、不建特征表（长按仍能取到表面点，但不吸附圆心 / 交点 / 顶点等特征）；几何、尺寸数值与测量结果不受影响
- **面周长（v1.12.0）**：只对**平面**有效（板面、端面、斜面），圆柱面 / 球面没有可展开的轮廓，会提示「该面没有自由边」；轮廓靠「共享顶点」判连通，若导出网格在接缝处有微小错位（顶点未焊接），个别边可能被判成自由边而使周长偏大；内环（孔）按有向面积自动识别，凹形轮廓的边数可能多于肉眼看到的角数（每段圆弧会被拆成多段短边）
- **多面面积（v1.14.0）**：逐面累计，同一面点两次会算两遍；曲面（非平面）取不了轮廓会提示换个平面点；单位为模型单位²
- **一圈周长（v1.14.1）**：圆拟合路径只对**圆柱 / 圆孔**有效，锥面（拔模斜度）各圈直径不同，读数取拟合均值；复杂轮廓路径依赖平面共面生长，真实网格把一块平面切成碎块时会得到碎块的环而不是整圈轮廓（与「面周长」同一限制），此时建议直接点在孔 / 槽边上；非平面的一圈（环面上的圈）不支持
- **胶条圈长（v1.14.3）**：量的是**粘成圈的胶条沿圈中心线的展开长度**（(外圈+内圈)/2），请点在胶条圈侧面上；未粘圈的直条胶条请用「两点距离」量；圈轴由连通分量的最小方差轴估计，非平面路径的圈（空间波形圈）读数是近似值；中面交线要求胶条圈是闭合扫掠体，扫掠有裂缝 / 破面的网格可能提示切不出闭合环；D 形圈等底面恰贴中面时自动沿轴偏移重试；极小的环（小于模型尺度万分之一）会被当碎环过滤
- 2D「圆心」仅对 DXF 的 CIRCLE/ARC/ELLIPSE 精确；SVG/HPGL/G-code 的圆被离散为折线，圆心候选可能缺失（仍可用顶点/交点/边中点）
- 3D「圆心」由近似圆形边界环拟合，纯三角网格无法还原原始圆参数；交点定义为锐边/棱角特征
- 遮挡剔除基于三角化后的网格，STEP/IGES 采用固定三角化精度
- **PDF 多页批注已按页隔离**（v1.6.8）：批注 / 固化尺寸 / 测量记录的 key 带页号，翻页自动保存与载入；PDF 位图页不做 OCR，扫描件无法矢量拾取（轻点取点仍可用）
- 反色对位图页（PDF / 扫描图片）不生效：位图本身不做像素取反，避免扫描件失真
- 边描对超过 16 万三角形的模型跳过（防止额外顶点缓冲占用过多内存）
- 3D 孔径不再依赖顶点法线：孔壁中段、端面、孔口棱边都能识别（端面会注明「端面识别」）；半圆孔 / 破碎网格 / 同轴多段圆柱由「局部弧段」宽松轮次拟合，结果会注明覆盖角度。**非圆孔（腰形孔、方孔）仍无法自动识别为圆**：此时孔径模式再取一点可读两点孔宽，或改用「点线」模式量边距，不会给出拟合出来的假直径；孔距 / 轴面距拟合失败同样退化为两点直读
- 「垂距」只沿模型竖直轴（Z-up / Y-up）读数，明细里列全 |ΔX|/|ΔY|/|ΔZ|；倾斜 / 横放板件请改用「定向」模式（三点定面 + 一点待测），它沿任意方向的法线读垂直距离。「点线」模式的前两点是无限延长的基准直线，垂足落在线段外时会同时给出线段最短距离
- 「面距」的自动板厚取的是沿参考面法线**最近的一张显著平行平面**，多台阶件会量到最近那层台阶；要量指定两面间距请在两个面上各取一点
- 壁厚为「沿表面法线的最近对侧距离」，双向各打一次取命中；开壳 / 单层面片测不到。孔壁会给出「孔壁 → 外表面」的厚度；对侧若贴着别的零件，可能量到更近的那一面。孔径的深度取自同轴圆柱段的轴向范围，多个同轴孔相连时会给出合计长度
- 边描只画二面角 > 25° 的硬边与开口边界，光滑球面 / 自由曲面内部不出线（这是有意的：否则会退化成满屏线框）；圆柱面靠平滑法线与 rim light 表现
- **3D 颜色**：v1.7.0 起读取 10 类格式自带颜色，v1.9.0 起 STEP / IGES 也通过 OCCT XCAF 读取面样式色（`COLOUR_RGB` / `STYLED_ITEM` → `XCAFDoc_ColorTool`）；**贴图、PBR 金属度/粗糙度、法线贴图、顶点动画、透明度与纹理坐标仍不支持**；OBJ 的外部 `.mtl` 若无法读取同目录文件，按材质名派生区分色（不是文件真实颜色）；颜色只到「每面 / 每顶点 RGB」，不还原多材质混合与光照参数
- 标题栏识别只在矢量 DXF 文字上生效，PDF / 扫描件不做 OCR；栏格写法千差万别，识别不到的字段直接留空，不猜
- 导出图片经系统图库（`MediaStore`）中转再分享；极少数定制 ROM 可能限制图库写入，此时会提示导出失败
- 3D 放大镜源帧为局部 `glReadPixels`；个别驱动不支持时会退化为只显示边框与候选标记，不影响拾取
- **剖面填充盖基于三角形绕序差分**：面绕序异常（内/外法线颠倒）的模型（个别 STEP 装配面）截面可能出现小块误填充，关闭「显示剖面填充」或改用其他轴向即可规避；剖切本身不受影响。EGL 需要模板缓冲（8 位），极个别只提供无模板 EGLConfig 的设备上填充盖不显示（剖切仍正常）
- 原生库仅 arm64-v8a；32 位设备不支持 DWG / STEP / IGES
- LibreDWG 0.14 对 **R2004 及以上** DWG 支持为实验性，部分设备可能返回致命错误并提示另存为 R2000 / DXF；内置「综合机械工程图」为 R2000 且带 DXF 兜底，不受影响
- 内置示例的 DXF 兜底**仅对 APK 自带示例生效**；用户外部导入的 DWG 若设备端解码失败，会给出版本与处理建议，不会自动转换
- 鲁棒 fit 包围盒按 2%~98% 分位数裁剪，极端情况下极边缘的孤立图元可能落在初始视野外，可双指缩小 / 平移查看
- 手势进行中图纸以缓存位图做实时变换，快速放大时会有短暂轻微模糊，松手后立即精确重绘恢复；超密集折线在极度缩小状态下按 0.75px 精度抽稀，放大后自动恢复全部细节
- DXF 的复杂代理对象、自定义对象与部分 OLE 内容不渲染
- **PDF / 图片是位图**：默认按页面像素（px）测量，需在底部「设比例」用已知长度标定后才显示实际尺寸（标定值按当前页面像素计算，图片降采样后仍以显示像素为准）。PDF 用系统 `PdfRenderer` 显示渲染结果，扫描型 PDF 无法做矢量拾取（长按吸附无特征，轻点取点仍可用）
- **弧长 / 角度靠手工取三点**：不会从位图或图纸实体里自动识别圆弧、圆角与角点；曲线不是真圆弧时结果为外接圆近似。面积按顶点顺序连成多边形，自交多边形取鞋带代数和的绝对值
- Gerber 的圆弧插补（G02/G03）按弦近似；光圈宏 `AM`、步进重复 `SR` 与复杂极性运算未展开
- VRML / X3D / AMF / VTK / Collada 读取几何与**材质 / 顶点颜色**（v1.7.0），但不解析贴图、法线贴图、PBR 金属度/粗糙度、动画与场景层级；VRML 经典编码仅支持 `IndexedFaceSet`，X3D XML 编码由文件头嗅探后走 `X3dXmlParser`（XML 编码里的 `Extrusion` / `IndexedQuadSet` 等未展开）
- **专有原生 CAD 格式（PRT / SLDPRT / IPT / CATPart / X_T / JT 等）不解析**：无公开规范、需商业内核授权、无 Android arm64 运行时；App 会直接给出导出指引。请在桌面端导出 STEP / IGES / STL / OBJ / glTF 或 PDF / DXF，详见「为什么不能直接打开 PRT 等原生 CAD 格式」
- `IFC` / `3DS` / `FBX` / `USD` 等格式本 App 暂未实现，已在转换指引中标注，建议导出为 OBJ / STL / glTF
- 部分冷门别名（如 `.cnc` / `.pho` / `.p21` / `.coff`）按同类格式解析；若文件实际内容与扩展名不符，解析器可能因格式不匹配而失败，此时请按真实格式重命名
- 外部「打开方式」的识别依赖文件的 `DISPLAY_NAME` / MIME 或 file URI 的扩展名；极少数文件管理器不提供扩展名时会按所选按钮兜底分流，此时请在 App 内用「打开文件」选择
- **图纸对比（v1.8.0）**：按图元几何签名做精确差分，不是像素级图像比对，因此只对比矢量图纸（位图页 / PDF / 扫描件不参与）；顶点被重新离散或加密的同一几何会被视为修改；两份图纸整体平移 / 缩放时需在对比结果里点「对齐重比」；不做语义级变更识别（如「孔改为槽」只报删除 + 新增）
- **图元统计 / 文字提取（v1.8.0）**：统计基于解析出的图元，块参照（`INSERT`）已展开但复杂代理对象与 OLE 内容不渲染，故不计入；文字提取不做 OCR，PDF / 扫描件中的文字无法提取；不具备表格框选识别与 Excel 直接排版（导出为 UTF-8 BOM 的 CSV，Excel / WPS 可直接打开）
- **3D 自动旋转（v1.8.0）**：仅为展示用缓慢自转，不是装配动画 / 爆炸图 / 仿真结果；手指操作后暂停 1.5 秒再恢复
- **公差判定（v1.9.0）**：名义值与偏差需与当前显示单位一致（App 不做单位换算后再判定）；判定对象是结果文本的**主值**（第一个数值 + 紧邻单位），像「面积 X · 周长 Y」只判面积；「全部数值」作用域会把角度 / 坐标也纳入，建议按量纲限定；公差为全局一份，切换图纸不会自动变换
- **双单位（v1.9.0）**：只换算主值，明细里的其它数值（如边长、方位角）不换算；`px` / 未声明单位的位图页、并列坐标（「X … · Y …」）不做换算；角度只保留原值
- **弧段面积（v1.9.0）**：弧段需用户手工指定（起点固定为当前边界末点，再取弧上点与终点），**不会自动从图纸实体里识别闭合的圆弧边界**；三点共线退化为折线；弧段信息不随「固化尺寸」持久化（固化仍存折线顶点），也不参与图纸对比的几何签名
- **STEP / IGES 面颜色（v1.9.0）**：依赖重编后的 `libstep.so`（仅 arm64-v8a）；颜色挂在装配父级而非具体面、或文件用非标准样式实体时可能读不到，此时整模按灰白显示；CAF 读取失败会回退旧几何路径，几何不受影响
- **未实现（对标差距，需服务端或商业内核）**：云同步与团队协同、原生 PRT/SLDPRT/CATPart 解析、装配树 BOM 与爆炸视图、3D 分屏多视图、批量图框（多页）打印、照片 / 语音批注与水印、自动识别图纸圆弧边界围成的异形面积、图纸版本转换与天正 T3
- **标注包与 3D 对比的边界**：`.cvproj` 只装标注与设置，**不含图纸本身**，对方需要同名（或手动指定）图纸才能对上；导入是「覆盖同类数据」而不是合并；3D 对比是**单向**的（以 A 为基准找 B 表面），B 单独多出来的小特征若被 A 的表面完全包住，只会体现在体积差与包围盒差上；公差 / 单位随包导入会覆盖本机全局设置

## 参与贡献

1. Fork 本仓库，从 `main` 切出特性分支；
2. 改动核心测量 / 解析算法时，请在 `tools/Probe*.java` 中补充用例，并保证 `./tools/run_probes.sh` 全部通过；
3. 提交前请清理个人隐私信息（签名文件、邮箱、电话、公司 / 客户图纸文件名等），样本文件请确认可公开；
4. 提交 PR 时说明改动点、验证方式与影响的格式 / 功能；
5. 涉及打包 / 清单的改动，请同时确认 `tools/build.sh` 与 `./gradlew :app:assembleRelease` 两条路径都能通过。

## 第三方组件与致谢

| 组件 | 版本 | 许可证 | 用途 |
|---|---|---|---|
| [LibreDWG](https://www.gnu.org/software/libredwg/) | 0.14 | GPL-3.0 | DWG → DXF 转换（`libdwg.so`） |
| [Open CASCADE (OCCT)](https://dev.opencascade.org/) | 7.8.1 | LGPL-2.1 + 例外条款 | STEP / IGES 解析与面颜色（`libstep.so`） |
| [AndroidX / 系统组件](https://developer.android.com/) | — | Apache-2.0 | 未引入第三方 Java 依赖，仅用 Android 系统 API |

LibreDWG 与 OCCT 的源代码可用 `./tools/fetch_third_party.sh` 一键下载（或从各自官方渠道获取）；`app/src/main/jni/` 下为本项目对二者的 JNI 封装与补丁源码（含 `dwg2dxf.c` 的 `dwg_free` 无条件释放修复），编译方法见「重新编译原生库」，许可与重链接说明见 [NOTICE.md](NOTICE.md)。

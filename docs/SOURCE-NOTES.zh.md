CyrilPhoto 0.9.11 源码包
========================


基于 jub0t/Concat（AGPL-3.0-or-later）改造的 Android 图片编辑/工具箱工程。
包内目录：
  Concat/android-native/                  Android 工程（Gradle 8.12，AGP 8.7.3，Kotlin 2.1.0）
  Concat/src/crates/concat/locales/       多语言 JSON（en / zh-Hans，concatLocales 读取）
  Concat/LICENSE 等                       上游许可与声明

构建（Linux，JDK 17，Android SDK Platform 35 / Build-Tools 34）：
  chmod +x Concat/android-native/gradlew
  export JAVA_HOME=/path/to/jdk-17
  export ANDROID_HOME=/path/to/android-sdk
  cd Concat/android-native
  ./gradlew :app:assembleRelease -x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease

说明：
  - 已包含预编译 app/src/main/jniLibs/arm64-v8a/libconcat_mobile.so 与 app/src/main/assets/models/ggml-base.bin。
  - 新增第三方模块均已可离线解析或随包附带：ML Kit 系列依赖由 Gradle 按需拉取；JPEG XL 编解码使用 Maven 依赖 io.github.awxkee:jxl-coder:2.2.0（随包附带 libjxl 原生库），并随包附带纯 Java 解码器 com.traneptora.jxlatte（MIT，同目录 LICENSE.txt）用于无 JNI 环境回退；PhotoCraft 实测色彩表 temperature_tint.bin / vibrance_modern.bin 随 assets 与测试资源附带，见 THIRD_PARTY_NOTICES.md。
  - local.properties 未打包，请自行创建 sdk.dir=...。
  - 签名：工程根 cyrilphoto-signing.p12（alias/storePassword/keyPassword 均为 cyrilphoto），证书 SHA-256 184e76e4b12d3c104fedb5eed0d736f4905dc89f70409f1d773b90c5df2f4fec。
  - 0.9.4 人像美颜 / 磨皮套件：
    1) 底部工具栏在“调整”之后新增“美颜”工具（专属面板可上下滚动），中英文文案同步。面板包含 6 个可实时预览的核心控件：磨皮（0–100%）、美白、红润、去油光、祛斑祛痘、细节保留，以及“仅作用皮肤”开关与肤色识别灵敏度滑块；提供“自然 / 精致 / 一键祛斑”三档预设、恢复推荐与清零，全部参数支持撤销/重做。
    2) 新增 `RetouchTools.kt`：
       - `buildSkinMask`：软 YCbCr（Cb/Cr）+ HSV（色相/饱和度/明度）+ 红绿领先度肤色置信度检测，支持灵敏度调节；小半径去噪、阈值固化与羽化边缘，输出带 Alpha 的白色蒙版；默认只对识别为皮肤的区域生效，避免误伤眼睛、头发、衣物和背景；如果用户已有选区，则自动与选区求交。
       - 磨皮：自引导导向滤波（He/Sun/Tang，O(N) 可分离盒式滤波），保边平滑皮肤纹理；`detail` 细节保留滑块把原始高频按比例加回，避免塑料脸；强度与半径随滑块自适应。
       - 美白：在肤色蒙版内按亮度朝白色提升，蓝色通道略多提升以中和皮肤黄气（保留透明度和边界）。
       - 红润：在皮肤内提升红通道并轻微压低绿通道、轻提蓝通道，营造自然好气色。
       - 去油光：对皮肤内高亮区域（亮度 >165）按平滑权重压回高光，保留轮廓。
       - 祛斑祛痘：局部亮度/红度均值对比检测皮肤上的小暗斑和红痘，剔除候选点后用周围正常皮肤像素的加权盒式均值修复，支持强度与灵敏度；另有独立 `removeBlemishesBitmap`。
       - 大图路径：超过 1280px 的图片在 1280px 工作分辨率上计算，再按行逐行与全分辨率原图融合，并按蒙版加回原图高频细节；保留原始分辨率与真实皮肤纹理，同时避免同时持有多个全尺寸像素数组造成内存峰值。
    3) 控制器新增 `prepareRetouch / updateRetouch / recommendRetouch / resetRetouch / refreshRetouchPreview / applyRetouch`，拖动滑块防抖 70ms 后台实时预览，应用走 `runBusy` 后台并替换当前选中图层位图，计入撤销历史；切换工具/图层/撤销时自动清理预览。
    4) 新增 `RetouchTest.kt` 7 项像素级单测：肤色蒙版正样本与绿/蓝/白/黑背景拒绝、磨皮降噪且背景不变+细节保留对比、美白/红润/去油光方向与边界保护、暗斑与红痘修复及蒙版限制、选区与美颜求交、超过 1280px 缩放路径分辨率与全分辨率高频细节保持、控制器预览状态+应用+撤销。
  - 0.9.9 创意动态入场/出场（关键帧预设）：
    1) 引擎的 `motion` 只有 14 种命名动效，而它的关键帧（`setClipKey`，带每段三次贝塞尔缓动）可以驱动画面的 scale / offsetX / offsetY / rotation / stretchX / stretchY / opacity 七个数字。本轮因此用关键帧写出 12 组"创意动效"，不依赖重编 `libconcat_mobile.so`，预览与导出都走同一条引擎路径。
    2) 12 组预设：玻璃碎片（碎片由小、翻转、偏移聚拢后抖一下落定）、破碎重组（同样的思路但幅度更大、旋转 60°）、拼接缝合（纵向压扁→展开并回弹，横向略收）、光条拉开（横向从 0.02 拉伸到 1，对应"细长竖条扫开"那种入场）、翻卡（横向压成一条边再翻正，带轻微过冲）、字距收紧（先横向挤压再放开）、弹跳落定（从上方落下、触地压扁、两次回弹）、钟摆（-20° 起摆，阻尼衰减到 0）、磁吸（0.5 倍弹出、116% 过冲、反向微转）、电流故障（透明度抖动 + 横移 + 微旋转的故障感）、盖章落下（1.9 倍压下、0.92 回弹）、螺旋飘入（-150° 旋入、0.3 倍放大到位）。
    3) 出场即入场倒放：`KeyPreset.placed(share, reverse, atEnd)` 把关键帧在时间轴上镜像（缓动控制点也做 `1-x2,1-y2,1-x1,1-y1` 的镜像），所以 12 组预设同时提供 12 种入场与 12 种出场。面板上用"入场 / 出场 / 双向"三档选择作用范围。
    4) 面板新增"创意动效"区：预设按钮网格 + 实时预览（Kotlin 侧按同一套关键帧插值，示例文字会真的动）+ 时长滑块（换算成占片段的比例，限制在 4%–45%，避免入场出场互相覆盖）+ 已有键时显示"清除关键帧"。
    5) 与命名动效互斥处理：套用创意预设时会在同一步里把被覆盖那一半的命名动效去掉（保留另一半与循环），避免两套动画叠加；清除关键帧只清预设写过的属性，不动音量等其它键。
    6) 数据通路：`ConcatApi.setClipKey` 新增可选 `ease`（cubic-bezier 四点），新增 `clearClipKeys`（整条属性的键一次清空）；控制器用 `batch` 把"改 motion + 清键 + 写键"合成一次请求、一次撤销。
    7) 新增 `KeyMotionTest.kt` 6 项单测：每组预设都覆盖 0→1 且首帧不在静止位、末帧回到静止位；入场落在片段前段、出场落在片段尾段且首尾值互为镜像；缓动镜像正确；姿态插值端点正确；时长换算的上下限；预设只声明自己写的属性。
    8) 中英文本地化各新增 17 键（创意动效、双向、清除关键帧、提示与 12 个预设名）。
  - 0.9.8 贴纸对象化 + 视频文字动效面板：
    1) 贴纸此前是“落笔即像素”：点一下就画进当前图层位图，之后无法再调大小或方向。现在贴纸是独立图层上的一个对象（`StickerSpec`：emoji / 图形 / 中心点 / 尺寸 / 旋转 / 颜色 / 水平·垂直翻转），图层位图只是它的渲染结果，每次手势只改对象并整体重绘一次；合并到图层前始终可拖动、缩放、旋转、翻转。
    2) 画布手势：单指按住贴纸拖动；双指捏合缩放 + 旋转（同时进行）；四角手柄拖拽等比缩放；顶部圆形手柄绕中心旋转；点空白处取消选中，点其他贴纸直接换选。所有手势结束一次性烘焙位图并写入撤销历史，撤销/重做与切图层都会清理交互态。
    3) 面板：选中态显示“已选中贴纸 · 大小 · 旋转”，大小 24–1400px 与 -180°–180° 滑块实时预览（松手提交），-90/0/90/180 一键吸附、水平/垂直翻转、居中、合并到图层、删除、完成；新建区可选 8 种图形或 emoji、大小与颜色，选中状态下改图形/emoji/颜色会直接替换选中的那只贴纸。
    4) 视频文字动效：引擎（`concat-core/src/motion.rs`）本就支持 14 种入场 Move（fade / slide-left / slide-right / slide-up / slide-down / zoom-in / zoom-out / pop / drop / rise / spin / flip / swing / squash）、14 种出场与 9 种循环（pulse / heartbeat / float / wiggle / sway / jitter / spin / flicker / breathe），旧界面只有一条横向 chip，难发现也难以预判效果。`AnimationPanel` 重写为“入场 / 出场 / 循环”三页 + 每行 3 个的预设网格（含“无”），并加入 6 组常用组合（淡入淡出、弹出回落、左右滑入滑出、缩放推拉、旋转、升起落下）一键套用、`MotionPreview` 实时动效预览（Kotlin 侧复刻引擎曲线，示例文字跟着动）与时长滑块。动效仍由引擎按入场/出场/循环合成，预览、导出与引擎一致。
    5) 新增 `StickerTransformTest.kt` 10 项单测：旋转后包围盒与旋转手柄位置、渲染内外像素、翻转镜像等价、放置生成对象图层并撤销、拖动位移与位图跟随+撤销回退、角手柄缩放与手柄旋转角度、捏合同时缩放旋转、滑块实时预览与提交、点选/换选/点空白取消、合并后对象消失但像素保留、选中态换装。
    6) 中英文本地化同步：新增 12 个贴纸键（名称/旋转/已选中/应用/合并/删除/手势提示/点选提示/吸附/居中/水平翻转/垂直翻转）与 10 个动效键（预设/组合/实时预览/六种组合/文字标题）。
  - 0.9.7 应用图标背景：
    1) 应要求把图标从透明底改为白底：把 emblem-clean_1024.png（透明底黑色线稿）合成到纯白画布后再用 LANCZOS 生成 mdpi 48 / hdpi 72 / xhdpi 96 / xxhdpi 144 / xxxhdpi 192 五档 `mipmap-*/ic_launcher.png`，图形位置与外框比例保持不变，仅底色由透明变白。
    2) AndroidManifest 的 android:icon 仍指向 @mipmap/ic_launcher；未引入自适应图标（无 mipmap-anydpi-v26），由启动器按传统图标加圆角遮罩。
  - 0.9.10 文字动效三项重做 + 幕布 + 动态图表（均未改 Rust 引擎，全部落在 Kotlin 侧，预览/导出走引擎同一路径）：
    1) 遮罩擦除动效（WipeFx.kt / WIPE_PRESETS 8 项）：引擎对文字 clip 会丢弃 stretchX/stretchY 键（字形保持原比例），0.9.9 的「玻璃碎片 / 破碎重组 / 光条拉开」加在文字上没有任何效果，这就是「字体的玻璃破碎效果很不像」和「上传的动态 PNG 没实现」的根因。本轮改为写 **遮罩（mask）关键帧**：引擎的标题/形状画布渲染会按 `masks` 裁剪（预览与导出同一条路径），mask 的 x / y / width / height / scale / rotation 均可挂 keys（绝对量、带每段 cubic-bezier 缓动）。
       - 方向类 4 种（光条 → / ← / ↓ / ↑，对应 1200×400 的白底浅灰竖条扫过动态图）：线性线遮罩，rotation 分别 −90°/90°/0°/180°，主控数字 x 或 y 在 −0.55 → +0.55（画面宽/高占比，±0.55 时整幅画面完全露出/完全不可见）之间按 easing 滑动，feather 0.10；同时用 `addShapeClip` 在片段同一时间跨度加一条亮白细长光条（竖条宽 0.022、高 1.044；横条反之），其 offsetX/offsetY 挂与遮罩完全相同的 keys，光条与显现边缘严丝合缝一起扫过；光条形状 clip 允许 stretch 不受文字限制。
       - 形状类 4 种：光圈（circle 2.4，scale 0.01→1.5）、星形（star 2.4，0.01→2.6，按内切圆 0.45R 反算保证四角全开）、心形（heart 2.0，0.01→1.9）、幕帘双开（rectangle，宽 0.012→帧宽 1.06，高 = 帧高 1.06，按画幅宽高比换算成短边单位，避免高竖屏上下露不全）；scale/width 挂 keys。
       - 作用范围沿用面板「入场 / 出场 / 双向」：入场 keys 0→s；出场 keys 1−s→1；双向 0(隐)→s(显,线性)→1−s(显,缓入)→1(隐)，出场窗只占最后 s；s 由时长滑块换算（4%–45%）。
       - 会替换片段原有 masks（遮罩），UI 提示已写明；写入走 `updateClip(masks=...)`，光条与遮罩在同一次 change 内两个 batch（先建条拿 createdId，再写条 keys），撤销为两步。
    2) 真·玻璃碎裂（Shatter.kt）：`shatterShards(aspect, seed)` 把画面切成 16 块 —— 以画面中心为冲击点 8 条带随机抖动的放射裂纹，内圈 8 个三角形 + 外圈 8 个四边形，逐片给出质心、飞散方向（远离冲击点的单位向量）、飞行距离、旋转角、缩放与时间错位；`shardMasks(shard, aspect)` 对多边形每条边生成一枚 intersect 线性遮罩（rotation = atan2(内法线x, −内法线y)，x/y 取边上一点，feather 0），多边形内点全部满足「dx·sinθ − dy·cosθ > 0」即被保留；`shardKeys` 给 offsetX/offsetY/rotation/scale 写散开/归位 keys（入场 lag·0.3s→s 缓出聚拢，出场 1−s+lag·0.3s→1 缓入飞散，双向两者，opacity 同步淡入淡出）；原片段保留为首块碎片（静态姿态 + anchorOpacityKeys 让整套碎片聚合时它淡出、聚成后它淡入）。
       - 控制器 `applyShatter`：先一个 batch 连续 15 次 `duplicateClips`，再一个 batch 把 15 个副本逐个 `moveClipsToNewTrack`（各占一条顶层轨道）、原片段与每个副本写各自的 masks + 清掉旧的 5 个变换键 + 写碎片 keys；仅支持文字/形状/图片片段（其它类型提示不支持）；撤销两步。
    3) 幕布（ChartFx.curtainStyle + ViewModel.addCurtain + ChartUi.CurtainPanel）：工具栏新增「幕布」工具，面板给出 12 色色板（纯黑第一）与「新建幕布」，在当前播放头处 `addShapeClip` 一张宽=画幅宽、高=1.0 的 square 形状片段（fill=所选色、无描边），时长默认到时间线结尾（空位 4 秒），生成后自动选中，可像普通形状片段拖动/裁剪/调透明度/加动效。
    4) 动态图表（ChartFx.kt：ChartKind/ChartPoint/parseChartData/planChart + ChartUi.ChartPanel）：工具栏新增「图表」工具，面板可选直方图 / 饼图 / 折线图，多行文本框按「名称,数值」每行一项（支持中英逗号、冒号、等号、分号、空格、制表符、竖线分隔，数值可带 %，纯数字行自动命名 1,2,…），实时显示解析条数与合计，展开时长 0.3–3.0 秒，上限 直方图 8 / 饼图 7 / 折线 7 项。
       - 直方图：2 根坐标轴 + 每项一根方柱（width=slot·0.58，height=(v/max)·plot 高，≥0.006）+ 数值文字 + 类目文字；柱子的 stretchY 0.02→1 与 offsetY 基线→柱心 用同一条缓出曲线，保证底边全程钉在基线上，逐根错开（窗口 = share·0.62，错位 = (share−窗口)/(n−1)）；数值、类目随后淡入。
       - 折线图：2 轴 + 每段一条 line 形状（宽=段长，height 0，rotation=atan2(dy,dx)，strokeWidth 0.009）+ 每点一个 0.04 圆点 + 数值 + 类目；每段 stretchX 0.01→1 且 offsetX/offsetY 从起点同步滑到段中点（同一条 linear 曲线、按段依次占用 share 窗口），笔尖始终从 P 画到 Q；圆点与数值按「笔到达该点」的时刻用回弹缓动 scale 0.01→1 弹出。
       - 饼图：每扇一个圆形 clip（直径 = 2R），叠加 3 枚遮罩 —— add 圆形（圆盘）+ intersect 非反转线遮罩（rotation 从扇区起始角线性 key 到结束角，保留「增长边」之前半平面）+ intersect **反转**线遮罩（rotation 固定 = 起始角，保留下半平面）；两线交点恰为从起始角顺时针增长到 k·占比 的楔形，钉在起始边不滑动；单扇 >180° 时自动拆成「扇N / 扇N续」两片同色半圆同时增长（两半平面交集最多 180°）；百分比文字（name + 四舍五入 %）按扇区中角位置摆放、扫完后淡入。
       - 控制器 `addChart`：一次 batch 用 `addShapeClip` / `addTextClip` 建齐全部片段，第二次 batch 按「名字 + kind(+fontSize)」匹配新片段写 `setClipTransform` / `updateClip(masks)` / `setClipKey`；撤销两步。
    5) 面板与图标：ClipLook.AnimationPanel 新增「遮罩擦除动效」区（8 个 chips）、「玻璃碎裂」入口（仅文字/形状/图片片段显示）、实时预览 WipePreview（按方向裁剪示例文字，并叠一条白色扫条，循环播放入场→停留→出场）；文字 clip 的面板过滤掉 needsStretch 的 4 组预设（拼接缝合/光条拉开/翻卡/字距收紧，它们对文字无效），图片与形状仍可用；KeyMotion 的 `keyGlass`/`keyShatter` 两组已删除（被真碎片替代）。新增 ConcatIcons.Chart / ConcatIcons.Curtain 两个图标；新面板 ChartPanel / CurtainPanel。
    6) 本地化：en / zh-Hans 各新增 30 个 `phoneClipLook.*` 键（wipeTitle、wipeLtr/Rtl/Ttb/Btt、wipeIris/Star/Heart/Split、wipeHint、wipeBarName、shatter、shatterHint、shatterFail、chart、chartBar/Pie/Line、chartData、chartPlaceholder、chartBad、chartSummary、chartCapped、chartSeconds、chartNote、curtain、curtainAdd、curtainName、curtainNote、curtainHint），共 2283 键。
    7) 测试：新增 KeyFxTest.kt 17 项，154 项断言内：wipe 掩码方向/缓动/两端取值与引擎掩码公式逐点核对、各类擦除在 7 种画幅下最终覆盖到画面四角、幕帘双开宽高按画幅换算、光条 keys 与遮罩 keys 逐点一致、玻璃碎片在 3 种画幅 × 4 组种子下 16 片碎片「每片保留自己质心 + 9×9 采样点每点恰好被 1 片覆盖」（无缝无叠）、散开/归位/双向 keys 与锚定透明度、数据解析 10 种写法、柱高比例与基线、折线旋转与绘制 keys、饼图用引擎 mask 公式复算 5 个时刻的楔形角度（含 >180° 拆片）、空/超限数据、幕布样式、文字面板过滤 stretch 预设。引擎侧 mask/keys 行为（mask.rs coverage_grown、wire.rs keyed()、titles.rs 文字路径不剥 mask）已读源码确认，尚未在真机上肉眼验收动态效果。
  - 0.9.11 时间线轨道标签栏 + 效果轨道：
    1) 轨道标签栏（Timeline.kt + 新文件 Tracks.kt）：时间线最左侧固定 46dp 的 gutter 列，按轨道内容给它起名——主轨（mainTrackIndex 那条，蓝）、文字（粉）、音频（绿）、形状（金）、转场（青柠）、效果（橙红，轨道上全是 Layer 片段）、叠加（紫，混合或其它）、空轨（灰）；左上角「轨道」标题。列宽、中心点 x 与刻度尺起点都从 gutter 之后算起，触摸落在 gutter 内直接忽略（不拖动、不点选、不裁剪），gutter 在最后绘制以盖住片段左端。轨道角色判定是纯函数 `trackRole(view, trackId, main)`：有转场即「转场」，全 Layer 即「效果」，全 Text / Shape / Audio|SoundLayer 各归其类，混合为「叠加」，空为「空轨」。`KindColors.of(ClipKind.Layer)` 由紫色 adjustment 改为橙红 effect。
    2) 原生效果轨道：wire 命令 `addLayerClip{start, effectId, name, duration?, sound?, trackId?}`（引擎 concat-doc `add_layer` → `Content::Layer`，flatten 时在其跨度内对其下方所有轨道施加效果链）此前 Kotlin 未封装，本轮新增 `Commands.addLayerClip`，并在 FakeEngineBridge 补了同名分支（kind "layer"、videoEffects[0]={id,params:{},enabled:true}、落 firstFreeAbove）。
    3) EditorViewModel：`applyPackage(kind="effect")` 不再把特效追加到选中片段的 videoEffects 上，而是在播放头处新建效果图层片段——`start = 播放头`（夹在 0..片长），`length = effectLayerLength(片长 - start)`（3 秒；片尾剩余不足 3 秒且 ≥0.5 秒时取剩余，否则仍给 3 秒），建好后自动选中新片段；若当前选中的本身就是 Layer 片段，则改为一个 batch：`setChain(clipId, "videoEffects", [fresh])` + `updateClip(name)`，即换特效。新增 `setLayerDuration(clipId, seconds)`（`trimClip(clipId, "end", seconds - duration, ripple=false)`，由引擎夹在同轨邻居与最小长度内）与 `removeEffectLayer(clipId)`（`removeClips(ripple=false)` 并清掉选中）。滤镜（filter）与音频效果仍按原样追加到选中片段的 videoEffects / filters。
    4) 效果图层面板（新文件 EffectLayer.kt，选中片段 kind==Layer 时 EditorScreen 的 Panel.Effects 改开它）：标题为特效名；时长 ValueSlider（0.2s..max(30, 片长+15, 当前时长+5)，松手提交 setLayerDuration，裁剪片段两端时滑块随 clip.duration 同步）；参数分区——「频率 · 参数名」（`frequencyParam` 依序取 speed → bpm → tempo → rate → flicker → fps 中第一个可拖数字旋钮）、「强度」（`strengthParam` 取包声明的 intensity，缺省时取 amount，且必须是 float/int）、「参数」（其余所有旋钮：数字用青柠滑杆并按 step 吸附、bool 用开关、enum 用 chips）；每个旋钮改动都通过既有的 `editor.setLink(clip.id, "videoEffects", 0, …)` 实时生效（经 CONFLATED 合流通道串行下发，不刷撤销栈）；底部「删除效果」GhostButton；并有一段说明文字。
    5) 本地化：en / zh-Hans 各新增 `phoneTimeline.tracks/trackMain/trackText/trackAudio/trackShape/trackTransition/trackEffect/trackOverlay/trackEmpty` 与 `phoneClipLook.effectPanel/effectDuration/effectFreq/effectStrength/effectParams/effectNote/effectRemove` 共 16 键，两语言各 2299 键。
    6) 测试：新增 TracksTest.kt 4 项（合成 ProjectView/Clip/PackageInfo，不需引擎）：轨道角色各分支（含空轨、混合叠加、Layer+Text 混合、含转场优先、主轨即使为空也是主轨）；频率旋钮优先级与 bool/enum 不算频率；强度旋钮取 intensity / amount 且 bool 不算；默认时长 3s / 剩余不足取剩余 / 片尾或越界仍给 3s。
    7) 能力边界（如实）：频率即特效自带的速度类旋钮，没有 speed/bpm 类参数的 47 个特效包里有的只显示其原有参数（不虚构旋钮）；效果图层落在引擎 `lane_for(above=true)` 选出的最顶空闲轨道，同一时段多个效果片段各占一条轨道，标签栏按轨道内容判定（全 Layer 才显示「效果」，效果片段与文字/形状混到一条轨道时显示「叠加」）；addLayerClip 的撤销为一步；本版未在真机上肉眼验收轨道标签与效果轨道的实际渲染。
  - 测试：全工程 `:app:testDebugUnitTest` 共 154 项单元测试全部通过（0.9.11 新增 TracksTest 4 项；0.9.10 新增 KeyFxTest 17 项）。
  - 0.9.6 应用图标更新：
    1) 使用用户提供的透明底线框徽标（emblem-ico-icons 的 1024px 透明底母版）替换原蓝色猫图标，生成 mdpi 48 / hdpi 72 / xhdpi 96 / xxhdpi 144 / xxxhdpi 192 五档 `mipmap-*/ic_launcher.png`；保留透明背景与黑色线稿，未添加白底或底板；AndroidManifest 的 android:icon 仍指向 @mipmap/ic_launcher。
  - 0.9.5 通道曲线色阶条裁剪交互：
    1) 把输入/输出裁剪交互从曲线端点移到两根色阶条上：下方输入色阶条左右两端各有一枚手柄（左=输入黑场、右=输入白场，左右拖动裁剪输入范围）；右侧输出色阶条上下两端各有一枚手柄（下=输出黑场、上=输出白场，上下拖动裁剪输出范围）。四枚手柄都是 0–255 整级吸附，且输入黑<输入白、输出黑<输出白，只能裁剪不会交叉翻转。
    2) 色阶条改为“暗色全量轨道 + 高亮有效区间”两段显示，裁剪后未生效的黑/白端变暗，生效区间随四枚手柄实时变化；手柄带按下光晕高亮，点击色阶条任意位置会把最近的手柄吸附过去，无需精准点中。
    3) 曲线绘图区不再显示/拖动两枚端点圆点，端点只由色阶条裁剪手柄控制；内部平滑/角点仍在绘图区内点击添加、拖动编辑、拖出删除；Input/Output 数值框也只针对内部选中点。曲线线体继续按输入裁剪范围平直延伸到黑/白端。
    4) 点模式与铅笔模式统一使用同一边界语义：铅笔曲线保存在裁剪范围内部的 0..1 归一化域中，实际输出按端点输入范围裁黑/白、再按输出范围映射；切换“点 ↔ 铅笔”、“铅笔 → 点”都会保留四枚手柄的裁剪范围，预设（如“褪色”带端点上移）转换后也不会二次裁剪或丢失；铅笔模式下同样可以拖动四枚色阶条手柄实时裁剪。
    5) 中英文提示文案同步更新（zh-Hans / en）：说明下方色阶条左右两端裁剪输入、右侧色阶条上下两端裁剪输出。
    6) 新增 `CurveClipBarsTest.kt` 4 项像素级/状态级单测：四枚手柄仅改对应端点单轴且整级吸附/不交叉；裁剪像素映射在点与铅笔模式一致且铅笔模式下继续拖手柄/转回点保留范围；点→铅笔→点往返裁剪形状一致；带裁剪端点的预设转换不二次裁剪。
  - 0.9.3：图形自动新建独立“形状”图层并支持点选后拖动节点/整体移动；PhotoCraft 操控变形（ARAP 三角网格、Rigid/Normal/Distort、三档密度、图钉）；发丝精修与保留明暗的头发染色；从图层生成帧+导出 GIF；全景重叠拼接、拼接对齐、5 种拼图模板；双指缩放/两指同向平移视角（只移动视图，双指落下自动回滚误触笔画）。
  - 0.9.2：10 种矢量图形拖拽绘制、内置仿剪贴板（历史/任意位置粘贴/图层粘贴）、自由变形、图层样式、动画时间轴等。
  - 0.9.0–0.9.1：PhotoCraft 实测色彩表、TIFF/APNG/SVG/PDF/JXL/色彩空间、ML Kit OCR/扫码/主体分割、Krita 高级画笔/磁性选区/图层样式、内置图片剪贴板侧栏等。
  - 历史：0.9.9 新增 KeyMotionTest 6 项，0.9.8 新增 StickerTransformTest 10 项，0.9.5 新增 CurveClipBarsTest 4 项，0.9.4 新增 RetouchTest 7 项。
  - 仍存在的能力边界（如实说明）：
    * 美颜为肤色自动检测 + 用户微调路线，不包含人脸关键点识别，因此没有自动瘦脸/大眼/唇彩等需要五官定位的功能；可用 0.9.3 的操控变形手动做局部微调。
    * 肤色检测对极端光线、浓妆或复杂背景可能漏检/误检，可提高“肤色识别灵敏度”或先用选区圈定人像区域。
    * 祛斑祛痘为自动小斑点修复，不替代手工修复笔；密集大片瑕疵建议分多次或配合修复画笔（Heal）处理。
    * PhotoCraft 桌面端脚本/CLI 与外部 3D LUT 配置文件导入未移植；PDF 提供多页转换、导入、拆页与光栅压缩，不提供 PDF 文字/批注编辑或合并多个 PDF。
    * ML Kit OCR/二维码/主体分割需真机首次下载/加载模型，Robolectric 环境不运行 ML Kit。
    * JPEG XL 编码走 arm64-v8a libjxl；x86_64/模拟器需另行提供对应 ABI。
    * 贴纸翻转/缩放/旋转是对象级变换，贴纸本身仍是 emoji 字形或内置 8 种图形，不支持导入外部 PNG 贴纸包；贴纸烘焙为位图后（合并到图层）即变回普通像素，不能再当对象编辑。
    * 命名动效仍是引擎的 14 入场 / 14 出场 / 9 循环；创意动效（0.9.10 起 10 组）是关键帧拼出来的，能做出压扁、拉伸、抖动、过冲这类命名动效没有的形态，但仍是整段画面一起变化——逐字打字机、每个字符独立破碎需要引擎拆字，当前做不到；遮罩擦除式 Reveal 已由 0.9.10 的 8 种遮罩擦除动效（WipeFx）实现，玻璃碎裂由 16 片真碎片（Shatter）实现，二者都不作用于「整段画面」而是按 mask 裁出边缘/多边形。
    * 遮罩擦除动效会**替换**片段原有 masks；它和「玻璃碎裂」都写 clip 级的 masks 与变换 keys，套用会覆盖该片段同名的旧键（动画面板「清除关键帧」可一并清掉）。玻璃碎裂需复制 16 份片段、各占一条新轨道，撤销为两步。
    * 图表与幕布是「形状 + 文字片段」的规划器，不是引擎级图表对象：生成后每个柱/扇区/线段/文字都是普通片段，可单独再编辑；饼图单扇 >180° 时拆成两片同色半扇（「扇N / 扇N续」），后续调数据需删掉重建；图表只在生成时按填的数据展开，修改数据请撤销后重填。
    * 效果轨道的「频率」是效果包自带的速度类旋钮（speed / bpm / tempo / rate / flicker / fps），并非每个特效包都有；没有的包在效果图层面板里只显示它自己的参数（强度等），不会凭空多出频率。滤镜（filter）与音频效果仍附在选中片段上，不建效果图层。
    * 操控变形、发丝精修、全景拼接与美颜算法已通过 Robolectric 像素级单元测试，尚未在真机大画布上做性能压测；双指手势为 Compose 指针层实现，已通过控制器回滚单测与编译检查，交互手感需真机验收。
  - 本包未执行任何 git 提交/推送操作。

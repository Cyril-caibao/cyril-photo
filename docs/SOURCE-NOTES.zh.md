CyrilPhoto 0.9.8 源码包
=======================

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
  - 测试：全工程 `:app:testDebugUnitTest` 共 127 项单元测试全部通过（0.9.8 新增 StickerTransformTest 10 项，0.9.5 新增 CurveClipBarsTest 4 项，0.9.4 新增 RetouchTest 7 项）。
  - 仍存在的能力边界（如实说明）：
    * 美颜为肤色自动检测 + 用户微调路线，不包含人脸关键点识别，因此没有自动瘦脸/大眼/唇彩等需要五官定位的功能；可用 0.9.3 的操控变形手动做局部微调。
    * 肤色检测对极端光线、浓妆或复杂背景可能漏检/误检，可提高“肤色识别灵敏度”或先用选区圈定人像区域。
    * 祛斑祛痘为自动小斑点修复，不替代手工修复笔；密集大片瑕疵建议分多次或配合修复画笔（Heal）处理。
    * PhotoCraft 桌面端脚本/CLI 与外部 3D LUT 配置文件导入未移植；PDF 提供多页转换、导入、拆页与光栅压缩，不提供 PDF 文字/批注编辑或合并多个 PDF。
    * ML Kit OCR/二维码/主体分割需真机首次下载/加载模型，Robolectric 环境不运行 ML Kit。
    * JPEG XL 编码走 arm64-v8a libjxl；x86_64/模拟器需另行提供对应 ABI。
    * 贴纸翻转/缩放/旋转是对象级变换，贴纸本身仍是 emoji 字形或内置 8 种图形，不支持导入外部 PNG 贴纸包；贴纸烘焙为位图后（合并到图层）即变回普通像素，不能再当对象编辑。
    * 视频文字动效的“种类”等于引擎已有的 14 入场 / 14 出场 / 9 循环，未新增引擎层没有的类型（逐字打字机、字符级波浪需拆字或引擎改动）；本轮未重编 `libconcat_mobile.so`（`Concat/src/vendor` 与 `src/target` 不在仓库中），所有动效都走既有引擎参数。
    * 操控变形、发丝精修、全景拼接与美颜算法已通过 Robolectric 像素级单元测试，尚未在真机大画布上做性能压测；双指手势为 Compose 指针层实现，已通过控制器回滚单测与编译检查，交互手感需真机验收。
  - 本包未执行任何 git 提交/推送操作。

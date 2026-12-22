# CyrilPhoto

Android 原生图片编辑器 + 图像工具箱。基于 [jub0t/Concat](https://github.com/jub0t/Concat)（Rust 引擎 + Kotlin/Compose 前端，AGPL-3.0-or-later）改造，在保留引擎能力的前提下，把 Krita（Android）、Image Toolbox、PhotoCraft 三款软件的主要功能移植进同一套界面，并做全量简体中文本地化。

- 当前版本：**0.9.11**（versionCode 16779911）
- 目标平台：Android 8.0+（arm64-v8a）
- 应用包名：`app.concat.editor.cyrilphoto`

## 下载

安装包在 [Releases](https://github.com/Cyril-caibao/cyril-photo/releases/latest) 页面：

- `CyrilPhoto-0.9.11-arm64-release.apk`（205 MB，arm64-v8a，Android 8.0+）
- `ggml-base.bin`（148 MB，可选，离线语音模型，自行构建时需要）

源码就是本仓库 `main` 分支，克隆即可。

## 功能一览

**调整与调色**

- 图层调整、亮度/对比/饱和度/色温/色调/高光/阴影/清晰度/自然饱和度等全套滑块
- PS 风格**颜色通道**面板：RGB / 红 / 绿 / 蓝 分通道曲线，直方图叠加，点模式与铅笔模式
- 通道曲线**输入/输出裁剪手柄**：下方色阶条左右两端裁输入黑白场，右侧色阶条上下两端裁输出黑白场，整级吸附、不可交叉，点/铅笔切换与预设转换都不丢裁剪范围
- PhotoCraft 实测色彩表（temperature_tint / vibrance_modern），色阶、六色范围（HSL）、可选颜色
- 混合模式、色彩空间转换、TIFF / APNG / SVG / PDF / JPEG XL 导入导出

**选区**

- 矩形 / 椭圆 / 套索 / 多边形 / 磁性 / 魔棒 / 快速选区
- 选区自由变换：移动、裁剪、复制、粘贴；布尔运算（并/交/差）
- ML Kit 主体分割、智能选区与 AI 分割

**贴纸**

- 贴纸是独立图层上的**可编辑对象**：单指拖动、双指捏合同步缩放+旋转、四角手柄等比缩放、顶部手柄绕中心旋转
- 面板滑块实时调大小（24–1400px）与角度（-180°–180°），支持 -90/0/90/180 吸附、水平/垂直翻转、居中、合并到图层、删除
- 8 种矢量图形 + emoji，选中状态下可直接换图形/emoji/颜色

**绘画与形状**

- 画笔（压力/不透明度/流量、Krita 风格笔尖）、橡皮、修复笔、克隆、渐变、填充、取色
- 10 种矢量图形拖拽绘制，自动新建独立「形状」图层，选中后可拖动节点与整体移动
- 图层样式、图层蒙版、自由变形、操控变形（Puppet Warp）

**人像**

- 美颜面板：磨皮、美白、红润、去油光、祛斑祛痘、细节保留，仅作用皮肤开关 + 肤色识别灵敏度，三档预设
- 发丝精修与保留明暗的头发染色

**视频文字动效**

- 文字/图片片段可加 14 种入场、14 种出场与 9 种循环动效（淡入、左右上下滑动、缩放推拉、弹出、坠落、升起、旋转、翻转、摇摆、挤压、脉动、心跳、漂浮、抖动、闪烁、呼吸等）
- 面板分“入场 / 出场 / 循环”三页网格，6 组常用组合一键套用，附实时动效预览与时长调节
- **10 组创意动效**（关键帧实现，出场即入场倒放）：拼接缝合、光条拉开、翻卡、字距收紧、弹跳落定、钟摆、磁吸、电流故障、盖章落下、螺旋飘入；可按“入场 / 出场 / 双向”套用
- **8 种遮罩擦除动效**（对文字同样有效）：光条 → / ← / ↓ / ↑（对应上传的动态 PNG，一条亮白光带横扫，文字沿光带逐字显现）、光圈绽放、星形绽放、心形绽放、幕帘双开；同样是入场/出场/双向，带实时预览
- **真·玻璃碎裂**：把文字/形状/图片片段按裂纹切成 16 块碎片（内圈 8 三角 + 外圈 8 四边形），每片用交集线遮罩裁出多边形并各自飞散、旋转、缩小、淡出（出场）或反向聚合成字（入场），双向则先聚合后飞散
- 工具栏新增**幕布**：选色在当前播放头处新建铺满画面的纯色幕布片段（纯黑可直接当黑场转场）
- 工具栏新增**图表**：直方图（最多 8 根柱）/ 饼图 / 折线图（最多 7 项），在面板里按「名称,数值」每行一项填写数据，生成形状+文字片段并自动按数据展开：柱子从基线升起、扇区按占比扫出、折线逐段画出、数值与类目依次显现
- **时间线轨道标签栏**：每条轨道左侧固定一列带图标的小标签，写明它是主轨、文字、音频、形状、转场、效果、叠加还是空轨（按轨道上的片段种类自动判定），左上角标「轨道」；标签栏只作说明，不参与拖动、点选与裁剪
- **效果轨道（效果图层）**：工具栏「效果」里的特效作为独立的效果图层片段落在效果轨道上（从播放头开始、默认 3 秒，或到片尾为止），只在它的时间跨度内作用于下方所有画面；可拖动、裁剪两端改时长；选中它时「效果」面板变为效果图层面板：**时长**滑块、**频率**（该特效的 speed / bpm 等速度类旋钮）、**强度**、其余参数（全部实时生效）与「删除效果」；选中效果图层时再点另一个特效会直接替换它

**AI**

- AI 消除画笔（透明通道）、主体分割、OCR 文字识别、二维码/条码扫描
- 本机离线语音模型（Whisper `ggml-base.bin`，需自行下载，见下文）

**工具箱**

- 裁剪/旋转/镜像、尺寸调整、压缩、格式转换、批量处理
- GIF 生成与拆帧、动图编辑、全景重叠拼接与 5 种拼图模板
- PDF 多页转换/导入/拆页、图片查重
- 内置**仿剪贴板**侧栏：剪切/复制的图像进入历史，可展开收起，支持粘贴到画布任意位置或指定图层

## 构建

需要 JDK 17、Android SDK Platform 35 / Build-Tools 34（Gradle 8.12 由 wrapper 提供）。

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
cd android-native
echo "sdk.dir=$ANDROID_HOME" > local.properties
chmod +x gradlew
./gradlew :app:assembleRelease
```

产物在 `android-native/app/build/outputs/apk/release/app-release.apk`。

几点说明：

1. 仓库已包含预编译的 `app/src/main/jniLibs/arm64-v8a/libconcat_mobile.so`，克隆后无需 Rust 工具链即可构建；若要自己编引擎，用 `android-native/build-rust.sh`（需要 NDK + cargo-ndk），它会同时重新生成 `app/src/main/java/uniffi/` 绑定。
2. 离线语音模型 `app/src/main/assets/models/ggml-base.bin`（148 MB）超过单文件上限，未纳入仓库；需要该功能时执行 `scripts/fetch-model.sh`，或从 Releases 的 `ggml-base.bin` 下载后放到同一路径。缺失时其余功能不受影响。
3. 签名密钥（`cyrilphoto-signing.p12`）是私有文件，不随仓库发布。`app/build.gradle.kts` 会在该文件存在时用它签名，不存在时回退到 debug 签名，因此任何 checkout 都能构建。
4. `local.properties` 同样不入库。

## 目录结构

```
├── android-native/          Android 工程（Gradle 8.12 / AGP 8.7.3 / Kotlin 2.1.0）
│   ├── app/src/main/java/   编辑器、工具箱、控制器
│   ├── app/src/main/res/    界面资源与多档应用图标
│   └── app/src/test/        Robolectric 单元测试
├── src/                     Rust 引擎（concat crate 与多语言 locales）
├── assets/ docs/ scripts/   上游文档与工具脚本
├── docs/SOURCE-NOTES.zh.md  各版本改动说明与能力边界（中文）
└── LICENSE LICENSING.md THIRD_PARTY_NOTICES.md
```

## 测试

```bash
cd android-native && ./gradlew :app:testDebugUnitTest
```

当前共 154 项单元测试，覆盖通道曲线裁剪、美颜像素级行为、选区、图形节点编辑、拼接、动图、时间线轨道分类与效果图层旋钮选择等模块。

## 许可

本项目继承上游 Concat 的 **AGPL-3.0-or-later**，见 `LICENSE`。第三方组件与素材（ML Kit、libjxl / jxlatte、PhotoCraft 实测色彩表等）的来源与许可见 `THIRD_PARTY_NOTICES.md` 与 `LICENSING.md`。上游商标与社区规范见 `TRADEMARK.md`、`CODE_OF_CONDUCT.md`。

按 AGPL 要求，分发本软件的修改版本时需一并提供完整对应源码。

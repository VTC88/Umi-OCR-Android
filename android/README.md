# 轻描 · 离线取词

**2.1.0（20100）** · Android 8.0 及以上 · ARM64（arm64-v8a）· Kotlin / 原生 Views。

**安装**：在 [GitHub Releases](https://github.com/VTC88/Umi-OCR-Android/releases) 中选择「轻描」签名 APK。核对版本、包名 `app.umi.qingmiao` 和发布页校验值。若未列出对应 APK，请勿把 Actions 的 Debug 包或未签名包当作发行版。

青山、暖日和露出的纸页是新版「显影」图标。新版从独立包名起步，可与旧版（包括 `app.umi.folio.qingmiao.release`）并存，不覆盖旧应用，也不会读取、迁移旧记录。保留旧版即可继续查看原稿；卸载任何一版前先导出需要的内容。

## 最短路径

- 相册一次选一张或多张，也可以拍照取字、导入扫描版 PDF，或从其他应用的系统分享菜单发送图片/PDF。打开「先裁剪」后选单图或拍照，拖四边，点「去顶栏」或「还原」后再识别。
- 从「文字」开始。图片中若有被略过的界面行，点「已隐藏」可恢复全部，再点「只看正文」恢复筛选。底部按钮注明复制范围。文字长按可局部选取，轻点可进入对照编辑。
- 文章截图会依据同行字框、相邻字高、行距和行尾留白重排。智能段落下，可信的大标题单独加粗；日期署名和图内小字分组、紧凑显示，不擅自删除数字或补字。复制、分享和 TXT 保留相同文字与段落，字号颜色仅用于阅读。识别原文和保留换行可查看各个识别框。新存稿保留排版标记，不存坐标；旧稿不会猜测重排，需要重新导入原图。
- 切到「原图」后点一行或长按拖框，双指缩放、单指平移，双击放大或复位。「选行」无需长按，也可选被隐藏的界面行。点顶部「所选」预览，按文档顺序复制识别行，不带入手动编辑。点「清除」回到整稿。
- 「…」→「排版与显示范围」切换智能段落和保留换行。「查看识别原文」保留初次识别的字和换行，包含界面行。自动调整也可能出错；用「精校」手动选用建议，或点「编辑」更正。清空文字也算编辑。更多菜单可复制原稿、分享、保存 UTF-8 TXT，或按顺序导出整批已完成页。过大文本请用 TXT，避免触发系统剪贴板/分享长度限制。
- 批量处理时点页码切页。「停止」立即隔离未完成结果，当前 SDK 调用自然返回后释放资源。历史只保留最近 300 份文字，不保存永久原图；首页「最近取词」与「全部记录」都可点单条右侧垃圾桶确认删除该条识别原文和编辑稿，不影响其他记录及原图。「全部记录」中的「清空」需另行确认。退出工作台后需重新选图才能再做图上选取。进程被系统终止只保证已落盘稿件，不承诺作业自动续跑。
- 二维码支持从图片、拍照读取，输入文本生成并另存 PNG；不会执行或打开二维码内容。拍照调用系统相机，不是实时连续扫码。无相机或文件选择器时可通过系统分享导入。

## 离线边界

本应用不申请 INTERNET、ACCESS_NETWORK_STATE、相机或全盘存储权限，不用云 OCR，不用 Play 动态下载识别模型；备份关闭。系统相机、用户主动选择的文件提供方或分享目标可能有各自的网络与隐私策略；要全程断网，请选择本机文件。图片/PDF 的私有会话副本在离开工作台后排队清理；异常退出后的会话残留在下次启动清理。历史是应用私有 SQLite，未做独立加密；删除或清空不是介质级安全擦除。

- 中英混排：随包安装的 PP-OCRv6 Tiny 检测行框，Small 逐行识别。失败时直接报错；不会默默退回旧引擎或用另一模型自动改字。「精校」使用独立的 PP-OCRv4，仅提供手动核对建议。姓名、金额、型号、同形字、空格及繁简字请对照原图。
- 仅拉丁文字模式：Google ML Kit Text Recognition v2 [bundled](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) `text-recognition:16.0.1`。仍保留 `text-recognition-chinese:16.0.1` 供兼容构建与诊断使用，不是发行版混排引擎。
- RapidOCR 转换的 PP-OCRv4、v6 模型及其内嵌字典适用 [Apache-2.0](https://github.com/RapidAI/RapidOCR/blob/main/python/MODEL_LICENSES.md)，ONNX Runtime Android 1.23.2 使用 MIT。见随包提供的 [来源、许可证和第三方声明](app/src/main/assets/ocr/) 及 [V6 权重和校验值](app/src/v6/assets/ocr/V6-NOTICE.md)。
- 无 GMS 不在入口封锁。SDK 的传递依赖中可有 Google Play services 基础库，不能据此判定动态下载；要同时核对运行时依赖、最终清单、资产及纯 AOSP 断网实跑。没有覆盖所有国产 ROM、具体 SoC、拍摄条件或真实冷启动速度的承诺。模型初始化或识别失败时保留记录与离线 QR 路径。
- 桌面 Umi-OCR 原作及本仓库源码沿用 [MIT](../LICENSE)，保留 hiroi-sora 署名。AndroidX、[ZXing Core](https://github.com/zxing/zxing)、Gradle Wrapper 分别受原项目条款（Apache-2.0 等）约束。Google ML Kit 二进制 SDK、模型和传递组件**不属本仓库 MIT**，适用 [ML Kit 条款](https://developers.google.com/ml-kit/terms)等；Google 披露 SDK 可能尝试联系服务器并发送用量/性能指标，不能把不申领联网权限描述成第三方代码绝无遥测逻辑。分发前请复核 SDK 条款、商店政策及适用第三方声明。

## 设计与工程

| 入口 | 责任 |
| --- | --- |
| `DeskActivity`、`Rooms`、`Palette` | 系统入口、取字台、自适应图标与荧光笔、日夜配色 |
| `PageSurface`、`Reader`、`ResultControls` | 可见区域解码、双指/拖选、行级替代入口、连续阅读、自动调整对照、编辑与输出 |
| `Desk`、`Journal` | 单写页状态、任务代次、编辑防抖、SQLite 清空屏障与单条删除保护 |
| `Paper`、`ArticleLayout` | 正向几何、重叠条带、只按相邻区域竞争去重、两栏/行距/字高/缩进/标点规则 |
| `Raster`、`Engines` | 临时 URI、EXIF 1–8 区域反投、PDF 单页条带、独立 OcrEngine、分片识别、ZXing |

输入上限：每批 100 文件、300 页、192 MiB；源边长最多 150,000 像素，拒绝异常尺寸或不支持区域解码的输入。单页原始识别预算 35 万字符，整批 200 万。超宽图按宽度采样，不因截图高度劣化整页；1080×30000 原生宽度分片，重叠约 20%。同一位置优先完整行；单侧检出保留，边缘疑点提示复核，两份不同残文可直接打开「分段核对」查看、复制；退出工作台后，记录保留文字和可用的初始识别文本，不保留原图。版面还原是启发式规则，不等于表格、竖排、复杂多栏或倾斜透视的完整重建。

普通堆单片 ≤360 万像素（ARGB 约 13.7 MiB），EXIF 变换可能双缓冲；当前视口单块 ≤190 万像素，替换时旧块可暂存。Android 最大堆 <192 MiB 时分别收紧至 160 万、78 万像素。预算不包含第三方 SDK、系统渲染缓存及 PDF 原生内存，需在实机观察峰值。PDF 按约 200 dpi、最大页宽 2304 像素渲染，按页/条带平移，不在内存中积攒整本位图。使用系统 PdfRenderer，**未隔离到子进程**；只处理可信 PDF，密文、损坏或极端大小可能被拒绝。不是 PDF 文本层提取器。

## 构建独立发行版

JDK 17 或 21、Android SDK Platform 35 / Build Tools 35.0.0、Python 3、Bash。导出 `ANDROID_HOME` 后在 `android/` 执行。Gradle Wrapper 8.11.1、AGP 8.9.2、Kotlin 2.1.20。首次构建需联网；源码不存放模型权重、私钥或发布凭据。

```bash
set -euo pipefail
models=$(mktemp -d)
python3 ci/v6/fetch.py "$models"
slim=(-PfolioSlim=true "-PfolioV6Dir=$models")
./gradlew "${slim[@]}" :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
bash ci/check-release.sh
```

- fetch.py 从 RapidAI/RapidOCR 固定版本下载 V6。Gradle 校验两份模型及从识别模型提取的 UTF-8 字典，另从固定版 rapidocr-onnxruntime 1.4.4 归档取得手动精校权重。上述文件均有 SHA-256 校验；不执行归档中的 Python 代码。构建依赖、V6 模型及 SDK 已就绪后，可用 `--offline -PfolioModel=/绝对路径/rec-v4.onnx` 指定同一份已校验的 v4 权重。
- 输出 `app/build/outputs/apk/release/app-release-unsigned.apk`。R8 裁剪未用代码与资源，原生库压缩打包，安装时解压。ONNX 文件不压缩，以便直接映射。APK 大小不等于安装占用。
- 正式签名必须在仓库外完成。签后执行 `bash ci/check-release.sh /路径/已签名.apk` 及 `"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs /路径/已签名.apk`，核对长期公钥指纹与 SHA-256。后续升级需要相同应用 ID、签名与更高版本码。
- Slim Debug 使用 `app.umi.qingmiao.debug`；另加 `-PfolioEmulator=true` 的 Release 仅供全新 x86_64 测试模拟器，使用实验签名及 `app.umi.qingmiao.lab`。实验包和仪器测试不可分发或在用户设备运行。对照样本 `app/src/v6AndroidTest/assets/v6-smoke.png` 为合成图片，可在无 GMS、断网环境通过系统分享输入，核对「库存12.4万元」、复制与历史记录。实机仍需核对拍照、触控、识别耗时和内存。

## 兼容构建及旧引擎回归

不加 `-PfolioSlim=true` 的下列命令生成兼容包 `app.umi.folio`，不是 2.1.0 发行包。旧引擎的 AOSP 用例、Debug 构建和截图不可当作新版 ARM64 验收结果。

在 `android/` 下，JDK 21，Android SDK Platform 35、Build Tools 35.0.0；首次**构建**需要联网取得依赖，和 APK 离线使用是两件事。

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
mkdir -p proof
./gradlew :app:dependencies --configuration debugRuntimeClasspath > proof/dependencies.log
bash ci/package.sh
```

APK：`app/build/outputs/apk/debug/app-debug.apk`。Gradle 8.11.1 包与 Wrapper SHA-256 见 [官方校验值](https://gradle.org/release-checksums/)；AGP 8.9.2，Kotlin 2.1.20。Windows 使用 gradlew.bat。正式签名、发布及商店声明不在本构建内。

[Actions 工作流](../.github/workflows/android-flagship.yml) 通过 `ci/package.sh` 核对签名、包名、目标 API、权限、ABI、模型清单、16 KiB 包对齐及原生段信息；原生 ELF 不合规会另报提示，不可据此宣称可上架。然后在一次性 AOSP API 35 x86_64 镜像、无 Play services、安装前断网条件下跑实装用例。**不要对个人设备执行 ci/device.sh**，该脚本只用于隔离 CI 模拟器。

- `PaperTest`：纯 Kotlin 接缝、重复句、栏目、布局、EXIF、视口和预算。
- `ArticleLayoutTest`：匿名行框重放、标题尾字与署名、图注、真实分栏、数值与密集双字段、存稿及导出一致性。只测几何与文档逻辑，不替代 OCR 和设备验收。
- `HomeDeleteTest`：仅在空白模拟器安装上运行，启动桌面入口、插入两条虚构记录、实际触控取消/删除、重开 Activity 后从全部记录删除最后一条。`HistoryDeleteTest` 用独立 SQLite 复核迟到写入、同时间同内容稿件的隔离及关闭重开磁盘状态。
- `BarriersTest`：本机真实 SQLite + 受控假引擎，确定性卡住第二页再取消，验证晚写、空稿、清空、重开及实位图方向。它不是 SDK 识别证据。
- `ReaderLayoutTest`：独立仪器测试，给真实 Activity 注入固定合成稿件，对比首行位置、滚动阅读容器、复制范围与控件触控面积，不测识别正确率。
- `JourneyTest`：系统分享和真实 bundled 引擎，合成简繁英图片、长图、三页 PDF、图上选择、排版、裁剪、二维码、夜间与小屏截图。裁剪和 QR 读取从选择器结果进入，不代替真机相机测试。
- `verification-<SHA>` 保存主机日志、分层结果和已捕获的 PNG。只认对应提交实际完成的用例；没有截图不作视觉通过结论。国产无 GMS ARM 实机仍要复核首次安装飞行模式、简繁/拉丁识别精度与耗时、真实导入/拍照、键盘与长文滚动、触控及多页峰值内存。

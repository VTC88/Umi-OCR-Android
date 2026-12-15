# Umi OCR · 取字台

从一张图里拿走要用的文字。Android 8.0+，Kotlin / 原生 Views，新应用 ID `app.umi.folio`。以桌面版 main 为起点独立开发，不依赖桌面运行时，也不迁移其他应用的数据。

**下载**　[Android 构建记录](https://github.com/VTC88/Umi-OCR-Android/actions/workflows/android-flagship.yml?query=branch%3Afeat%2Fandroid-v2-flagship) → 选择对应提交 → Artifacts → `Umi-OCR-Android-debug-<SHA>` → 解压得到 `app-debug.apk`。需要登录 GitHub，临时产物会过期。Debug 包供验收，不是商店签名版；不同运行的临时签名可能不同。遇到签名冲突请先导出重要文字，勿直接卸载丢失本机记录。构建成功与设备验证分开：有 APK 不等于整个工作流通过。

## 最短路径

- 相册一次选一张或多张，也可以拍照取字、导入扫描版 PDF，或从其他应用的系统分享菜单发送图片/PDF。打开「先裁剪」后选单图或拍照，拖四边，点「去顶栏」或「还原」后再识别。
- 在原图上点一行、长按拖框、双指缩放、单指平移，双击放大或复位。「逐行选」是无需长按的等价路径。复制按文档顺序，选区始终来自识别原文，不会悄悄拿走编辑稿。
- 「排版」在智能段落与原行间切换。「编辑」后保留独立稿件，清空文字也算编辑。更多菜单可复制两种原稿、分享、保存 UTF-8 TXT，或按顺序导出整批已完成页。过大文本请用 TXT，避免触发系统剪贴板/分享长度限制。
- 批量处理时点页码切页。「停止」立即隔离未完成结果，当前 SDK 调用自然返回后释放资源。历史只保留最近 300 份文字，不保存永久原图；在本机记录页可确认清空。退出工作台后需重新选图才能再做图上选取。进程被系统终止只保证已落盘稿件，不承诺作业自动续跑。
- 二维码支持从图片、拍照读取，输入文本生成并另存 PNG；不会执行或打开二维码内容。拍照调用系统相机，不是实时连续扫码。无相机或文件选择器时可通过系统分享导入。

## 离线边界

本应用不申请 INTERNET、ACCESS_NETWORK_STATE、相机或全盘存储权限，不用云 OCR，不用 Play 动态下载识别模型；备份关闭。系统相机、用户主动选择的文件提供方或分享目标可能有各自的网络与隐私策略；要全程断网，请选择本机文件。图片/PDF 的私有会话副本在离开工作台后排队清理；异常退出后的会话残留在下次启动清理。历史是应用私有 SQLite，未做独立加密；清空不是介质级安全擦除。

- 主路径是 Google ML Kit Text Recognition v2 [bundled](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) `text-recognition-chinese:16.0.1`，中文模型同时支持[拉丁文字](https://developers.google.com/android/reference/com/google/mlkit/vision/text/chinese/ChineseTextRecognizerOptions)及[简繁中文](https://developers.google.com/ml-kit/vision/text-recognition/v2/languages)。另打包 `text-recognition:16.0.1`，可手动选拉丁模式或在失败时明确重试，不把拉丁结果当中文成功。
- 无 GMS 不在入口封锁。SDK 的传递依赖中可有 Google Play services 基础库，不能据此判定动态下载；要同时核对运行时依赖、最终清单、资产及纯 AOSP 断网实跑。没有覆盖所有国产 ROM、具体 SoC、拍摄条件或真实冷启动速度的承诺。模型初始化或识别失败时保留记录与离线 QR 路径。
- 桌面 Umi-OCR 原作及本仓库源码沿用 [MIT](../LICENSE)，保留 hiroi-sora 署名。AndroidX、[ZXing Core](https://github.com/zxing/zxing)、Gradle Wrapper 分别受原项目条款（Apache-2.0 等）约束。Google ML Kit 二进制 SDK、模型和传递组件**不属本仓库 MIT**，适用 [ML Kit 条款](https://developers.google.com/ml-kit/terms)等；Google 披露 SDK 可能尝试联系服务器并发送用量/性能指标，不能把不申领联网权限描述成第三方代码绝无遥测逻辑。分发前请复核 SDK 条款、商店政策及适用第三方声明。

## 设计与工程

| 入口 | 责任 |
| --- | --- |
| `DeskActivity`、`Rooms`、`Palette` | 系统入口、取字台、手绘折页标与荧光笔、日夜配色 |
| `PageSurface`、`Reader` | 可见区域解码、双指/拖选、行级替代入口、分段纸页、编辑与输出 |
| `Desk`、`Journal` | 单写页状态、任务代次、编辑防抖、SQLite 清空屏障 |
| `Paper` | 正向几何、重叠条带、只按相邻区域竞争去重、两栏/行距/字高/缩进/标点规则 |
| `Raster`、`Engines` | 临时 URI、EXIF 1–8 区域反投、PDF 单页条带、独立 OcrEngine、异步小图预热、ZXing |

输入上限：每批 100 文件、300 页、192 MiB；源边长最多 150,000 像素，拒绝异常尺寸或不支持区域解码的输入。单页原始识别预算 35 万字符，整批 200 万。超宽图按宽度采样，不因截图高度劣化整页；1080×30000 原生宽度分片，重叠约 20%。同一位置优先完整行；单侧检出保留，边缘疑点提示复核，两份不同残文可直接打开「分段核对」查看、复制；退出工作台后仅保留当前稿本。版面还原是启发式规则，不等于表格、竖排、复杂多栏或倾斜透视的完整重建。

普通堆单片 ≤360 万像素（ARGB 约 13.7 MiB），EXIF 变换可能双缓冲；当前视口单块 ≤190 万像素，替换时旧块可暂存。Android 最大堆 <192 MiB 时分别收紧至 160 万、78 万像素。预算不包含第三方 SDK、系统渲染缓存及 PDF 原生内存，需在实机观察峰值。PDF 按约 200 dpi、最大页宽 2304 像素渲染，按页/条带平移，不在内存中积攒整本位图。使用系统 PdfRenderer，**未隔离到子进程**；只处理可信 PDF，密文、损坏或极端大小可能被拒绝。不是 PDF 文本层提取器。

## 可复现验收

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
- `BarriersTest`：本机真实 SQLite + 受控假引擎，确定性卡住第二页再取消，验证晚写、空稿、清空、重开及实位图方向。它不是 SDK 识别证据。
- `JourneyTest`：系统分享和真实 bundled 引擎，合成简繁英图片、长图、三页 PDF、图上选择、排版、裁剪、二维码、夜间与小屏截图。裁剪和 QR 读取从选择器结果进入，不代替真机相机测试。
- `verification-<SHA>` 保存主机日志、分层结果和已捕获的 PNG。只认对应提交实际完成的用例；没有截图不作视觉通过结论。国产无 GMS ARM 实机仍要复核首次安装飞行模式、简繁/拉丁识别精度与耗时、真实导入/拍照、键盘与长文滚动、触控及多页峰值内存。

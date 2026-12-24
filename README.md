# QcoreScanKit-Kotlin

纯 Kotlin 的二维码 / 一维码 / MaxiCode 图片编解码引擎与 Android 扫码页面库：支持从图片解码与按文本生成多种码制，内置基于 CameraX 的标准二维码、OneD、TwoD、MaxiCode、混合扫码页面，以及独立的隐藏水印页面。与 iOS 版 [QcoreScanKit](https://github.com/LL12345911/QcoreScanKit.git) 保持 API 语义、默认参数与交互行为对齐，所有源码均带 iOS 风格中文注释。

## 模块结构

| 模块 / 目录 | 说明 |
| --- | --- |
| `qcorescankit` | Android Library，包含核心编解码引擎、扫描页面与资源 |
| `qcorescankit/.../core` | QR / 灰度图 / PNG / 几何 / 检测解码核心 |
| `qcorescankit/.../oned` | 一维码模块：EAN-13 / UPC-A / Code 128 / Code 39 / ITF / Codabar |
| `qcorescankit/.../twod` | 矩阵二维码模块：PDF417 / Data Matrix / Aztec（内置 Data Matrix ECC 200 闭环） |
| `qcorescankit/.../maxicode` | MaxiCode（ISO/IEC 16023）编解码模块 |
| `qcorescankit/.../watermark` | 隐藏式数字水印生成 / 提取模块 |
| `qcorescankit/.../scanner` | CameraX 扫描页、覆盖层、相册解码、选项与结果序列化 |
| `example` | 示例 Demo：首页入口、生成码图、自定义扫描页 |

## 环境要求

| 项 | 版本 |
| --- | --- |
| minSdk | 24 |
| compileSdk / targetSdk | 35 |
| Kotlin | 2.2.0 |
| Android Gradle Plugin | 8.13.0 |
| CameraX | 1.4.1 |

## 接入方式

### Gradle 依赖

在宿主工程 `settings.gradle.kts` 中引入模块：

```kotlin
include(":qcorescankit")
```

在 App 模块 `build.gradle.kts` 中添加：

```kotlin
dependencies {
    implementation(project(":qcorescankit"))
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
}
```

库的 `AndroidManifest.xml` 已自动合并 `CAMERA` 权限、相机特性声明与六个扫描 Activity（`theme = @style/QcoreScanKit.ScannerTheme`），宿主无需重复声明。

## 扫码页面

| 页面 | 用途 | 启动入口 | 结果解析 |
| --- | --- | --- | --- |
| `QCScannerActivity` | 标准 QR 扫描（Fixed / Fast / Auto、多码手动选择、连续扫描、相册 Deep 识别） | `QCScannerActivity.createIntent(context, QCScannerOptions(...))` | `QCScannerActivity.parseResult(data)` |
| `QCOneDScannerActivity` | 一维码扫描（默认 13000 掩码、300×140dp 取景框） | `QCOneDScannerActivity.createIntent(context, enabledTypes = ...)` | `QCOneDScannerActivity.parseResult(data)` |
| `QCTwoDScannerActivity` | 矩阵二维码扫描（PDF417 / Data Matrix / Aztec，300×240dp 取景框） | `QCTwoDScannerActivity.createIntent(context, enabledTypes = ...)` | `QCTwoDScannerActivity.parseResult(data)` |
| `QCMaxiCodeScannerActivity` | MaxiCode 扫描（ROI 优先、最佳清晰度重试、自动 2x 变焦） | `QCMaxiCodeScannerActivity.createIntent(context)` | `QCMaxiCodeScannerActivity.parseResult(data)` |
| `QCMixedScannerActivity` | 混合扫码（实时帧 QR 优先 + 相位轮转，相册依次尝试全部码类与水印） | `QCMixedScannerActivity.createIntent(context)` | `QCMixedScannerActivity.parseResult(data)` |
| `QCWatermarkActivity` | 隐藏水印页（相册提取 / 文本生成 600×600 水印图 / 保存相册） | `QCWatermarkActivity.createIntent(context)` | `QCWatermarkActivity.parseResult(data)` |

### 标准二维码扫描示例

```kotlin
private val scannerLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
) { result ->
    val code = QCScannerActivity.parseResult(result.data) ?: return@registerForActivityResult
    Toast.makeText(this, code.text, Toast.LENGTH_SHORT).show()
}

val options = QCScannerOptions(
    continuousScan = false,
    showsTorchButton = true,
    showsAlbumButton = true,
    titleText = "扫描二维码",
    hintText = "将二维码放入框内，即可自动扫描",
    liveScanMode = QCScannerLiveScanMode.AUTO
)
scannerLauncher.launch(QCScannerActivity.createIntent(this, options))
```

### 统一扫码回调（相机 + 相册多码）

`QCCameraScannerActivity` 提供与 iOS `resultsHandler(results, source, event)` 对齐的统一回调：

```kotlin
import com.qcorescankit.scanner.QCScanCallbackEvent
import com.qcorescankit.scanner.QCScanResultSource

class MyScannerActivity : QCScannerActivity() {
    override fun onScannerCreated(savedInstanceState: android.os.Bundle?) {
        onScanResultsListener = { results, source, event ->
            when (event) {
                QCScanCallbackEvent.RESULTS -> {
                    val list = results.orEmpty()
                    // source 区分实时相机（CAMERA）与相册选图（ALBUM）；相册可能一次返回多码
                    list.forEach { item -> /* 处理识别结果 */ }
                    if (source == QCScanResultSource.ALBUM) { /* 展示全部相册结果 */ }
                }
                QCScanCallbackEvent.CANCELLED -> { /* 用户取消或关闭页面 */ }
            }
        }
    }
}
```

回调均在主线程执行；设置 `onScanResultsListener` 后优先于旧的 `onResultListener`。未设置时仍保留 `onResultListener` 与 `parseResult(intent)` 兼容路径（Intent 结果仅携带首个结果）。

### 连续扫描

将 `continuousScan` 设为 `true`（或调用 `QCScannerActivity.createIntent(context, QCScannerOptions(continuousScan = true))`）后，每次识别后页面停留并间隔 `continuousScanIntervalMs`（默认 1500ms）恢复扫描，重复触发同一结果时不会重复回传。用户返回时完整结果通过 `parseResult` 返回，也可在子类中监听 `onDecodedResultOnMain`。

### 自定义扫描页

继承 `QCScannerActivity`（或 `QCCameraScannerActivity`）覆盖以下扩展点即可定制：

| 扩展点 | 说明 |
| --- | --- |
| `initialTitleText` / `initialHintText` | 顶部标题与提示文案默认值 |
| `initialScanAreaMaxSideDp` / `initialScanAreaHorizontalInsetDp` / `initialScanAreaHeightDp` | 取景框尺寸与位置 |
| `initialAccentColor` | 取景框角标与扫描线主题色 |
| `onScannerCreated(savedInstanceState)` | 页面构建完成后的初始化钩子（设置 `continuousScanIntervalMs`、`onBackTapHandler` 等） |
| `onBeforeControlsAdded()` / `onAfterControlsAdded()` | 在默认控件前后插入自定义视图 |
| `layoutCustomOverlays(scanRect, controlsTop)` | 手动定位安全区内自定义浮层 |
| `handleBackTap()` / `closeScanner()` | 拦截返回键并二次确认后再关闭 |

完整示例见 `example/src/main/java/com/qcorescankit/demo/CustomScannerActivity.kt`。

## Intent 配置与结果键

公共配置与结果常量集中在 `QCScannerExtras`：

| 键 | 说明 |
| --- | --- |
| `qc.scanner.continuousScan` | 是否连续扫描（Boolean） |
| `qc.scanner.continuousScanIntervalMs` | 连续扫描间隔（Long，默认 1500） |
| `qc.scanner.titleText` / `qc.scanner.hintText` | 标题 / 提示文案 |
| `qc.scanner.scanAreaMaxSideDp` / `qc.scanner.scanAreaHorizontalInsetDp` / `qc.scanner.scanAreaHeightDp` | 取景框尺寸参数（dp） |
| `qc.scanner.accentColor` / `buttonBackgroundColor` / `buttonTintColor` | 主题与按钮配色（Int ARGB） |
| `qc.scanner.showsTorchButton` / `showsAlbumButton` / `showsBackButton` | 控件显隐开关 |
| `qc.scanner.preferredFramesPerSecond` | 预览帧率（5..60） |
| `qc.result.text` | 识别文本 |
| `qc.scanner.qr.multi` / `maxResults` / `effort` / `timeBudgetMs` 等 | QR 检测选项（由 `QCScannerOptions.qrOptions` 自动写入） |
| `qc.scanner.liveScanMode` / `liveFrameTimeBudgetMs` / `liveDeepFrameTimeBudgetMs` | 实时扫描档位与帧预算 |
| `qc.scanner.multiCodeStrategy` / `showsMultiCodeCandidateBoxes` | 多码候选选择策略与候选框显隐 |
| `qc.scanner.liveROIReuseEnabled` / `adaptiveFrameSkippingEnabled` / `thermalThrottlingEnabled` | ROI 复用、自适应跳帧与热管理开关 |
| `qc.scanner.albumDecodeTimeBudgetMs` | 相册图片识别总时间预算 |
| `qc.result.valid` / `confidence` / `blockCount` | 水印结果有效标记、置信度、参与分块数 |
| `qc.result.kind` / `symbologyName` / `symbology` | 混合扫码与各子模块码类信息 |
| `qc.result.decoded` / `orientation` / `quad` | 解码状态、方向角与四角坐标 |

各 Activity 的 `createIntent(...)` 与 `parseResult(intent)` 已封装上述键，业务侧通常无需直接读写。

## 图片编解码 API

| 能力 | API | 说明 |
| --- | --- | --- |
| QR 解码 | `QCQR.decodeGray(gray)` / `QCQR.decodeAllGray(gray)` | 单码 / 多码；未找到抛 `QCoreException(NOT_FOUND)` |
| QR 生成 | `QCQR.generatePNGData(text, QCQRGenerateOptions(...))` | 可设置纠错等级 L/M/Q/H、版本、静区、输出边长 |
| 一维码解码 | `QC1D.decodeGray(gray)` / `QC1D.decodeAllGray(gray)` | 通过 `QC1DOptions(enabledTypes = QC1DBarcodeTypeMask.XXX)` 过滤码制 |
| 一维码生成 | `QC1D.generatePNGData(text, QC1DBarcodeType.EAN13, QC1DGenerateOptions())` | 支持 EAN-13 / UPC-A / Code 128 / Code 39 / ITF / Codabar |
| 矩阵码解码 | `QC2D.decodeGray(gray)` / `QC2D.decodeAllGray(gray)` | 内置 Data Matrix 与基于 ZXing 的 PDF417 / Aztec 后端，并含暗区裁剪/镜像/旋转/自适应阈值/多码切分/Aztec 定位环修复/褶皱逆向采样救援链路 |
| 矩阵码生成 | `QC2D.generatePNGData(text, symbology, QC2DGenerateOptions())` | Data Matrix 由内置编码器生成；PDF417 / Aztec 由内置 ZXing 后端生成 |
| MaxiCode 解码 | `QCMaxiCode.decodeGray(gray)` | 返回 `QCMaxiCodeResult`，未找到抛异常 |
| MaxiCode 生成 | `QCMaxiCode.generatePNGData(text, QCMaxiCodeGenerateOptions.defaultOptions())` | 默认 Mode 4、276×263 像素 |
| 隐藏水印生成 | `QCWatermark.generatePNGData(payload, 0, 0)` | 默认 600×600，UTF-8 不超过 26 字节 |
| 隐藏水印提取 | `QCWatermark.extract(rgba)` / `QCWatermark.extractData(pngBytes)` | 返回 `QCWatermarkResult(text, valid, confidence, blockCount)` |
| 位图转换 | `QCScannerAlbumDecoder.decodeUprightBitmap(context, uri)` / `bitmapToGray(bitmap)` / `bitmapToRgba(bitmap)` | 自动处理 EXIF 方向与缩放 |

### PDF417 / Aztec 后端扩展

`QC2D` 已内置基于 ZXing core 的 PDF417 / Aztec 编解码后端，无需额外接入即可识别与生成。仍保留 `registerDecodeBackend` 与 `registerGenerateBackend` 两个 SPI，宿主可注册系统能力或第三方库（如 ML Kit Barcode Scanning）覆盖默认后端；结果按 `symbology + text` 自动去重。

## 隐藏水印页

`QCWatermarkActivity` 不依赖相机与条码扫码链路，可单独作为工具页接入：

- **相册提取**：选择带隐藏水印的原图（不要缩放或裁剪），提取文本、置信度与参与分块数，结果通过 `QCScannerExtras` 结果键与 `onResultListener` 回传。
- **生成水印图**：输入 UTF-8 不超过 26 字节的文本，生成 600×600 载体 PNG 并预览。
- **保存到相册**：Android 10+ 通过 `MediaStore` 分区存储写入 `Pictures/QcoreScanKit`，无需存储权限；Android 9 及以下会动态申请 `WRITE_EXTERNAL_STORAGE`（库 manifest 已声明 `maxSdkVersion="28"`）。

```kotlin
val launcher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
) { result ->
    val wm = QCWatermarkActivity.parseResult(result.data)
    wm?.let { resultText.text = "${it.text}（置信度 ${"%.2f".format(it.confidence)}）" }
}
launcher.launch(QCWatermarkActivity.createIntent(this, defaultPayload = "bridge-inspect-2026"))
```

## 示例 Demo

```bash
./gradlew :example:assembleDebug
```

`example` 模块展示：

| 页面 | 功能 |
| --- | --- |
| `MainActivity` | 与 iOS ViewController 对齐：顶部标题与设置按钮、连续扫描开关卡片、15 个可配置入口（宽屏两列布局）、悬浮扫一扫按钮、结果卡片（单条复制 / 打开链接 / 展开技术详情）、摘要与耗时、复制全部 / 分享 / 清空、结果会话持久化恢复、智能识别引擎优先级、手动多码、相册图片识别 |
| `GenerateCodeActivity` | 12 类码制生成预览、保存到相册、系统分享（FileProvider）、识别验证、键盘避让 |
| `CustomScannerActivity` | 继承 `QCScannerActivity` 定制主题色、取景框、返回二次确认与安全区角标 |
| `SettingsActivity` | 按分组控制 15 个首页入口与悬浮按钮显隐，SharedPreferences 持久化，支持一键重置 |
| `SampleTestActivity` | 18 张内置样本（`assets/Samples`）批量解码，逐行展示通过状态、命中数、耗时与总通过率 |

### 连续扫描实时回调（`QCScannerEvents`）

连续扫描开启时，扫描页不关闭也可以通过进程内事件把每次识别结果实时交给宿主，并可回写扫描页提示文案（对应 iOS 重复触发 completion 与修改 `scanner.hintText`）：

```kotlin
QCScannerEvents.begin("demo.continuous") { tag, result ->
    val item = result as QCDetectorResult
    // 累计到列表并刷新首页结果卡片
    QCScannerEvents.publishHint(tag, "已扫描 3 个，继续扫描…")
}
val options = QCScannerOptions(continuousScan = true)
val intent = QCScannerActivity.createIntent(this, options)
QCScannerExtras.putEventTag(intent, "demo.continuous")
launcher.launch(intent)
// 扫描页关闭后
QCScannerEvents.end("demo.continuous")
```

未写入 `eventTag` 的普通接入方式不受影响，仍只通过 `ActivityResult` 获取最终结果。

## 测试

单元测试位于 `qcorescankit/src/test/java/com/qcorescankit/QCCodecRoundTripTest.kt`，纯 JVM 执行，覆盖：

| 用例 | 覆盖内容 |
| --- | --- |
| `qrGenerateAndDecodeRoundTrip` | QR 生成 → PNG 解码 → 识别文本回读 |
| `oneDGenerateAndDecodeRoundTrip` | 六类一维码生成与识别 |
| `dataMatrixGenerateAndDecodeRoundTrip` | Data Matrix 生成与识别闭环 |
| `maxiCodeGenerateAndDecodeRoundTrip` | MaxiCode Mode 4 生成与识别 |
| `watermarkGenerateAndExtractRoundTrip` | 600×600 水印图生成与提取 |
| `scannerFrameUtilsBehavior` | IoU、归一化矩形裁剪 / 外扩、灰度旋转与裁剪、帧签名距离 |

有 Android SDK 的环境下执行：

```bash
./gradlew :qcorescankit:testDebugUnitTest
```

## 说明与限制

- 隐藏水印对 PNG 与高质量 JPEG 再压缩有较好容忍度；重缩放、旋转、裁剪或强透视后不在保证范围内。
- PDF417 / Aztec 在 Android 端不内置纯 Kotlin 编解码器，依赖宿主注册后端后才能生成或识别。
- 隐藏水印页生成图片与提取原图需保持原始像素尺寸，保存或传输时不要缩放、裁剪或强压缩。

## License

Apache License 2.0，详见 `LICENSE`。
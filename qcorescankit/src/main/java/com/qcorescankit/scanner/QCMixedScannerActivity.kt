/*
 * QCMixedScannerActivity.kt
 * QcoreScanKit-Kotlin
 *
 * 混合码相机扫描页：每帧优先尝试 QR（Fast），未命中时按 5 相位轮转调度 TwoD / OneD / MaxiCode，
 * 避免同一帧同时运行全部解码器拖慢预览；相册静态图在总预算内依次尝试 QR（Deep）/ TwoD / OneD /
 * MaxiCode / 隐藏水印提取，返回统一 QCMixedScanResult。
 * 等价移植自 iOS Scanner/QCMixedScannerViewController.h/.m。
 */
package com.qcorescankit.scanner

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.detector.QCDetectorEffort
import com.qcorescankit.core.detector.QCDetectorOptions
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.maxicode.QCMaxiCode
import com.qcorescankit.oned.QC1D
import com.qcorescankit.oned.QC1DBarcodeType
import com.qcorescankit.oned.QC1DOptions
import com.qcorescankit.twod.QC2D
import com.qcorescankit.twod.QC2DBarcodeType
import com.qcorescankit.twod.QC2DOptions
import com.qcorescankit.watermark.QCWatermark
import kotlin.math.min

/**
 * 混合码相机扫描页。
 *
 * 用法：
 * ```
 * val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
 *     val mixed = QCMixedScannerActivity.parseResult(res.data)
 * }
 * launcher.launch(QCMixedScannerActivity.createIntent(context))
 * ```
 */
class QCMixedScannerActivity : QCCameraScannerActivity<QCMixedScanResult>() {

    companion object {
        /** Intent 配置键：实时帧单个解码阶段时间预算（毫秒）。 */
        const val EXTRA_FRAME_TIME_BUDGET_MS = "qc.scanner.mixed.frameTimeBudgetMs"

        /** Intent 配置键：相册静态图混合识别总时间上限（毫秒）。 */
        const val EXTRA_ALBUM_DECODE_TIME_BUDGET_MS = "qc.scanner.mixed.albumDecodeTimeBudgetMs"

        /** 二级解码器轮转周期：TwoD、OneD、TwoD、OneD、MaxiCode。 */
        private const val SECONDARY_CYCLE_COUNT = 5

        /**
         * 构造混合扫码页启动 Intent（默认配置对齐 iOS QCMixedScannerViewController）。
         * @param context 上下文。
         * @param continuousScan 是否连续扫描。
         * @param continuousScanIntervalMs 连续扫描间隔（毫秒），<=0 时按 1500ms。
         * @param frameTimeBudgetMs 实时帧单阶段时间预算（毫秒），<=0 表示不限制。
         * @param albumDecodeTimeBudgetMs 相册识别总时间上限（毫秒），<=0 表示不限制。
         * @param showsTorchButton 是否显示手电筒按钮。
         * @param showsAlbumButton 是否显示相册按钮。
         * @param showsBackButton 是否显示返回按钮。
         * @param titleText 顶部标题；空字符串隐藏。
         * @param hintText 取景框下方提示文案。
         * @param scanAreaMaxSideDp 取景框最大宽度（dp）。
         * @param scanAreaHorizontalInsetDp 取景框左右最小间距（dp）。
         * @param scanAreaHeightDp 取景框高度（dp）。
         * @param accentColor 取景框强调色。
         * @param buttonBackgroundColor 按钮背景色。
         * @param buttonTintColor 按钮图标/文字颜色。
         * @return 启动 Intent。
         */
        @JvmStatic
        @JvmOverloads
        fun createIntent(
            context: Context,
            continuousScan: Boolean = false,
            continuousScanIntervalMs: Long = 1500L,
            frameTimeBudgetMs: Double = 150.0,
            albumDecodeTimeBudgetMs: Double = 15000.0,
            showsTorchButton: Boolean = true,
            showsAlbumButton: Boolean = true,
            showsBackButton: Boolean = true,
            titleText: String = "混合扫码",
            hintText: String = "将 QR / 一维码 / PDF417 / Data Matrix / Aztec / MaxiCode 放入框内，自动识别",
            scanAreaMaxSideDp: Int = 300,
            scanAreaHorizontalInsetDp: Int = 24,
            scanAreaHeightDp: Int = 240,
            accentColor: Int = Color.parseColor("#33C78C"),
            buttonBackgroundColor: Int = 0x73000000,
            buttonTintColor: Int = Color.WHITE
        ): Intent {
            val intent = Intent(context, QCMixedScannerActivity::class.java)
            QCScannerExtras.putCommonConfig(
                intent = intent,
                continuousScan = continuousScan,
                continuousScanIntervalMs = continuousScanIntervalMs,
                showsTorchButton = showsTorchButton,
                showsAlbumButton = showsAlbumButton,
                showsBackButton = showsBackButton,
                titleText = titleText,
                hintText = hintText,
                scanAreaMaxSideDp = scanAreaMaxSideDp,
                scanAreaHorizontalInsetDp = scanAreaHorizontalInsetDp,
                scanAreaHeightDp = scanAreaHeightDp,
                accentColor = accentColor,
                buttonBackgroundColor = buttonBackgroundColor,
                buttonTintColor = buttonTintColor
            )
            intent.putExtra(EXTRA_FRAME_TIME_BUDGET_MS, frameTimeBudgetMs)
            intent.putExtra(EXTRA_ALBUM_DECODE_TIME_BUDGET_MS, albumDecodeTimeBudgetMs)
            return intent
        }

        /**
         * 从 Activity 结果 Intent 解析混合扫码统一结果。
         * @param intent onActivityResult 返回的 data，可为 null。
         * @return 统一结果；用户取消或结果缺失时返回 null。
         */
        @JvmStatic
        fun parseResult(intent: Intent?): QCMixedScanResult? = QCScannerExtras.getMixedResult(intent)
    }

    /** 实时帧单阶段时间预算（毫秒），默认 150。 */
    private var frameTimeBudgetMs: Double = 150.0

    /** 相册识别总时间上限（毫秒），默认 15000。 */
    private var albumDecodeTimeBudgetMs: Double = 15000.0

    /** 复用的未旋转灰度缓存；仅在分析线程访问。 */
    private var frameGray: QCGrayImage? = null

    /** 实时帧二级解码器轮转序号；仅在分析线程访问。 */
    private var secondaryCycleIndex = 0

    /** 最近一帧相机图像处理耗时（毫秒，只读，用于性能监控）。 */
    var lastFrameProcessingDurationMs: Double = 0.0
        private set

    override val initialTitleText: String get() = "混合扫码"
    override val initialHintText: String get() = "将 QR / 一维码 / PDF417 / Data Matrix / Aztec / MaxiCode 放入框内，自动识别"
    override val initialScanAreaMaxSideDp: Int get() = 300
    override val initialScanAreaHorizontalInsetDp: Int get() = 24
    override val initialScanAreaHeightDp: Int get() = 240
    override val initialAccentColor: Int get() = Color.parseColor("#33C78C")

    /** 混合扫码采用角落 56dp 圆按钮、无标签的紧凑布局。 */
    override val isCompactControlLayout: Boolean get() = true

    override fun applyIntentConfig(intent: Intent?) {
        super.applyIntentConfig(intent)
        if (intent == null) return
        frameTimeBudgetMs = intent.getDoubleExtra(EXTRA_FRAME_TIME_BUDGET_MS, frameTimeBudgetMs)
        albumDecodeTimeBudgetMs = intent.getDoubleExtra(
            EXTRA_ALBUM_DECODE_TIME_BUDGET_MS, albumDecodeTimeBudgetMs
        )
        if (!intent.hasExtra(QCScannerExtras.EXTRA_CONTINUOUS_INTERVAL_MS)) {
            continuousScanIntervalMs = 1500L
        }
        buttonBackgroundColor = 0x73000000
        buttonTintColor = Color.WHITE
    }

    override fun displaySymbol(result: QCMixedScanResult): String = result.symbologyName

    override fun displayText(result: QCMixedScanResult): String = result.text

    override fun writeResult(intent: Intent, result: QCMixedScanResult) {
        QCScannerExtras.putMixedResult(intent, result)
    }

    override fun onBeforeDeliverResult(result: QCMixedScanResult) {
        performSuccessHaptic()
    }

    /** 实时帧混合调度：每帧先 QR（Fast），未命中按 5 相位轮转 TwoD / OneD / MaxiCode。 */
    override fun analyzeFrame(frame: QCYuvFrame): QCMixedScanResult? {
        val gray = frame.toGray(frameGray)
        if (gray.isEmpty) return null
        frameGray = gray
        val beginNs = System.nanoTime()
        val budgetMs = if (frameTimeBudgetMs > 0.0) frameTimeBudgetMs * 1000.0 else 0.0

        // 1. 每帧优先 QR（Fast），保持首帧延迟与二维码识别率。
        val qrOptions = QCDetectorOptions(
            multi = false,
            pureBarcode = false,
            maxResults = 1,
            returnUnreadableDetections = false,
            effort = QCDetectorEffort.FAST,
            timeBudgetMs = budgetMs
        )
        val qrResult = try {
            QCQR.decodeGray(gray, qrOptions)
        } catch (e: Exception) {
            null
        }
        if (qrResult != null && qrResult.decoded && qrResult.text.isNotEmpty()) {
            lastFrameProcessingDurationMs = (System.nanoTime() - beginNs) / 1_000_000.0
            return QCMixedScanResult(
                kind = QCMixedScanCodeKind.QR_CODE,
                symbologyName = "QR Code",
                text = qrResult.text,
                addonText = null,
                rawResult = qrResult
            )
        }

        // 2. 二级解码器轮转：相位 0/2 -> TwoD，1/3 -> OneD，4 -> MaxiCode。
        val phase = secondaryCycleIndex % SECONDARY_CYCLE_COUNT
        secondaryCycleIndex = (secondaryCycleIndex + 1) % SECONDARY_CYCLE_COUNT
        val result: QCMixedScanResult? = when (phase) {
            0, 2 -> {
                val options = QC2DOptions.defaultOptions().copy(
                    multi = false,
                    maxResults = 1,
                    timeBudgetMs = budgetMs
                )
                val twoD = try {
                    QC2D.decodeGray(gray, options)
                } catch (e: Exception) {
                    null
                }
                if (twoD != null && twoD.decoded && twoD.text.isNotEmpty()) {
                    QCMixedScanResult(
                        kind = QCMixedScanCodeKind.TWO_D,
                        symbologyName = twoDSymbologyName(twoD.symbology),
                        text = twoD.text,
                        addonText = null,
                        rawResult = twoD
                    )
                } else null
            }
            1, 3 -> {
                val options = QC1DOptions.defaultOptions().copy(
                    multi = false,
                    maxResults = 1,
                    timeBudgetMs = budgetMs
                )
                val oneD = try {
                    QC1D.decodeGray(gray, options)
                } catch (e: Exception) {
                    null
                }
                if (oneD != null && oneD.decoded && oneD.text.isNotEmpty()) {
                    QCMixedScanResult(
                        kind = QCMixedScanCodeKind.ONE_D,
                        symbologyName = oneDSymbologyName(oneD.symbology),
                        text = oneD.text,
                        addonText = oneD.addonText,
                        rawResult = oneD
                    )
                } else null
            }
            else -> {
                val maxi = try {
                    QCMaxiCode.decodeGray(gray)
                } catch (e: Exception) {
                    null
                }
                if (maxi != null && maxi.text.isNotEmpty()) {
                    QCMixedScanResult(
                        kind = QCMixedScanCodeKind.MAXI_CODE,
                        symbologyName = "MaxiCode",
                        text = maxi.text,
                        addonText = null,
                        rawResult = maxi
                    )
                } else null
            }
        }
        lastFrameProcessingDurationMs = (System.nanoTime() - beginNs) / 1_000_000.0
        return result
    }

    /** 相册静态图混合识别：总预算内依次尝试 QR（Deep 多码）、TwoD（多码）、OneD（多码）、MaxiCode、隐藏水印并汇总去重。 */
    override fun decodeAlbumOnWorker(bitmap: Bitmap): QCAlbumOutcome<QCMixedScanResult> {
        val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
        if (gray.isEmpty) return QCAlbumOutcome(null, "无法解析所选图片。")
        val beginMs = System.nanoTime() / 1_000_000.0
        val totalMs = if (albumDecodeTimeBudgetMs > 0.0) albumDecodeTimeBudgetMs else 0.0
        val results = mutableListOf<QCMixedScanResult>()
        val seenKeys = HashSet<String>()

        fun append(kind: QCMixedScanCodeKind, symbology: String, text: String?, addon: String?, raw: Any?) {
            if (text.isNullOrEmpty()) return
            val key = "${kind.value}|$text|${addon ?: ""}"
            if (!seenKeys.add(key)) return
            results.add(QCMixedScanResult(kind, symbology, text, addon, raw))
        }

        // 1. QR（Deep 多码），单阶段最多 5 秒。
        if (!budgetExhausted(beginMs, totalMs)) {
            val qrOptions = QCDetectorOptions(
                multi = true,
                pureBarcode = false,
                maxResults = 8,
                returnUnreadableDetections = false,
                effort = QCDetectorEffort.DEEP,
                timeBudgetMs = if (totalMs > 0.0) min(5000.0, remainingMs(beginMs, totalMs)) else 0.0
            )
            val qrResults = try {
                QCQR.decodeAllGray(gray, qrOptions)
            } catch (e: Exception) {
                emptyList()
            }
            for (item in qrResults) {
                if (!item.decoded || item.text.isEmpty()) continue
                append(QCMixedScanCodeKind.QR_CODE, "QR Code", item.text, null, item)
            }
        }

        // 2. TwoD（PDF417 / Data Matrix / Aztec 多码），单阶段最多 4 秒。
        if (!budgetExhausted(beginMs, totalMs)) {
            val twoDOptions = QC2DOptions.defaultOptions().copy(
                multi = true,
                maxResults = 8,
                timeBudgetMs = if (totalMs > 0.0) min(4000.0, remainingMs(beginMs, totalMs)) else 0.0
            )
            val twoDResults = try {
                QC2D.decodeAllGray(gray, twoDOptions)
            } catch (e: Exception) {
                emptyList()
            }
            for (item in twoDResults) {
                if (!item.decoded || item.text.isEmpty()) continue
                append(QCMixedScanCodeKind.TWO_D, twoDSymbologyName(item.symbology), item.text, null, item)
            }
        }

        // 3. OneD（多码），单阶段最多 3 秒。
        if (!budgetExhausted(beginMs, totalMs)) {
            val oneDOptions = QC1DOptions.defaultOptions().copy(
                multi = true,
                maxResults = 8,
                timeBudgetMs = if (totalMs > 0.0) min(3000.0, remainingMs(beginMs, totalMs)) else 0.0
            )
            val oneDResults = try {
                QC1D.decodeAllGray(gray, oneDOptions)
            } catch (e: Exception) {
                emptyList()
            }
            for (item in oneDResults) {
                if (!item.decoded || item.text.isEmpty()) continue
                append(QCMixedScanCodeKind.ONE_D, oneDSymbologyName(item.symbology), item.text, item.addonText, item)
            }
        }

        // 4. MaxiCode（无内建预算）。
        if (!budgetExhausted(beginMs, totalMs)) {
            val maxi = try {
                QCMaxiCode.decodeGray(gray)
            } catch (e: Exception) {
                null
            }
            if (maxi != null && maxi.text.isNotEmpty()) {
                append(QCMixedScanCodeKind.MAXI_CODE, "MaxiCode", maxi.text, null, maxi)
            }
        }

        // 5. 隐藏式数字水印（需要 RGBA 像素）。
        if (!budgetExhausted(beginMs, totalMs)) {
            val watermark = try {
                val rgba = QCScannerAlbumDecoder.bitmapToRgba(bitmap)
                if (rgba.isEmpty) null else QCWatermark.extract(rgba)
            } catch (e: Exception) {
                null
            }
            if (watermark != null && watermark.valid && watermark.text.isNotEmpty()) {
                append(QCMixedScanCodeKind.WATERMARK, "水印码", watermark.text, null, watermark)
            }
        }
        if (results.isNotEmpty()) return QCAlbumOutcome(results, null)
        return QCAlbumOutcome(null, "未识别到支持的码")
    }

    /** 计算自起始时间起的剩余毫秒预算；总预算 <=0 时返回 0。 */
    private fun remainingMs(beginMs: Double, totalMs: Double): Double {
        if (totalMs <= 0.0) return 0.0
        val remaining = totalMs - (System.nanoTime() / 1_000_000.0 - beginMs)
        return maxOf(0.0, remaining)
    }

    /** 判断总时间预算是否已耗尽；总预算 <=0 时永不耗尽。 */
    private fun budgetExhausted(beginMs: Double, totalMs: Double): Boolean {
        if (totalMs <= 0.0) return false
        return (System.nanoTime() / 1_000_000.0 - beginMs) >= totalMs
    }

    /** 返回矩阵码制可读名称（对齐 iOS 文案）。 */
    private fun twoDSymbologyName(symbology: QC2DBarcodeType): String = when (symbology) {
        QC2DBarcodeType.PDF417 -> "PDF417"
        QC2DBarcodeType.DATA_MATRIX -> "Data Matrix"
        QC2DBarcodeType.AZTEC -> "Aztec"
        else -> "二维矩阵码"
    }

    /** 返回一维码制可读名称。 */
    private fun oneDSymbologyName(symbology: QC1DBarcodeType): String = when (symbology) {
        QC1DBarcodeType.EAN13 -> "EAN-13"
        QC1DBarcodeType.UPCA -> "UPC-A"
        QC1DBarcodeType.CODE128 -> "Code 128"
        QC1DBarcodeType.CODE39 -> "Code 39"
        QC1DBarcodeType.ITF -> "ITF"
        QC1DBarcodeType.CODABAR -> "Codabar"
        else -> "一维码"
    }
}
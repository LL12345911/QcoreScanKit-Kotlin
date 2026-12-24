/*
 * QCTwoDScannerActivity.kt
 * QcoreScanKit-Kotlin
 *
 * 独立矩阵二维码相机扫描页：直接读取 CameraX Y 平面灰度帧并调用 QC2D 模块解码
 * PDF417 / Data Matrix / Aztec，支持码制筛选、连续扫描、手电筒与相册静态图识别。
 * 等价移植自 iOS Scanner/QC2DScannerViewController.h/.m。
 */
package com.qcorescankit.scanner

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import com.qcorescankit.twod.QC2D
import com.qcorescankit.twod.QC2DBarcodeType
import com.qcorescankit.twod.QC2DBarcodeTypeMask
import com.qcorescankit.twod.QC2DOptions
import com.qcorescankit.twod.QC2DResult

/**
 * 矩阵二维码相机扫描页（PDF417 / Data Matrix / Aztec）。
 *
 * 用法：
 * ```
 * val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
 *     val twoD = QCTwoDScannerActivity.parseResult(res.data)
 * }
 * launcher.launch(QCTwoDScannerActivity.createIntent(context))
 * ```
 */
class QCTwoDScannerActivity : QCCameraScannerActivity<QC2DResult>() {

    companion object {
        /** Intent 配置键：码制筛选位掩码，见 QC2DBarcodeTypeMask。 */
        const val EXTRA_ENABLED_TYPES = "qc.scanner.twod.enabledTypes"

        /** Intent 配置键：单帧扫描时间预算（毫秒）。 */
        const val EXTRA_FRAME_TIME_BUDGET_MS = "qc.scanner.twod.frameTimeBudgetMs"

        /**
         * 构造矩阵二维码扫描页启动 Intent（默认配置对齐 iOS QC2DScannerViewController）。
         * @param context 上下文。
         * @param enabledTypes 码制筛选掩码，默认全部支持码制。
         * @param continuousScan 是否连续扫描。
         * @param continuousScanIntervalMs 连续扫描间隔（毫秒），<=0 时按 1500ms。
         * @param frameTimeBudgetMs 单帧识别时间预算（毫秒），<=0 表示不限制。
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
            enabledTypes: Int = QC2DBarcodeTypeMask.ALL,
            continuousScan: Boolean = false,
            continuousScanIntervalMs: Long = 1500L,
            frameTimeBudgetMs: Double = 120.0,
            showsTorchButton: Boolean = true,
            showsAlbumButton: Boolean = true,
            showsBackButton: Boolean = true,
            titleText: String = "扫描二维码",
            hintText: String = "将 PDF417 / Data Matrix / Aztec 码完整放入框内，即可自动扫描",
            scanAreaMaxSideDp: Int = 300,
            scanAreaHorizontalInsetDp: Int = 24,
            scanAreaHeightDp: Int = 240,
            accentColor: Int = Color.parseColor("#33C78C"),
            buttonBackgroundColor: Int = 0x73000000,
            buttonTintColor: Int = Color.WHITE
        ): Intent {
            val intent = Intent(context, QCTwoDScannerActivity::class.java)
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
            intent.putExtra(EXTRA_ENABLED_TYPES, enabledTypes)
            intent.putExtra(EXTRA_FRAME_TIME_BUDGET_MS, frameTimeBudgetMs)
            return intent
        }

        /**
         * 从 Activity 结果 Intent 解析矩阵二维码识别结果。
         * @param intent onActivityResult 返回的 data，可为 null。
         * @return 识别结果；用户取消或结果缺失时返回 null。
         */
        @JvmStatic
        fun parseResult(intent: Intent?): QC2DResult? = QCScannerExtras.getTwoDResult(intent)
    }

    /** 码制筛选位掩码。 */
    private var enabledTypes: Int = QC2DBarcodeTypeMask.ALL

    /** 单帧扫描时间预算（毫秒），默认 120。 */
    private var frameTimeBudgetMs: Double = 120.0

    /** 解码选项（实时帧会覆盖 timeBudgetMs）。 */
    private var scanOptions: QC2DOptions = QC2DOptions.defaultOptions().copy(multi = false, maxResults = 1)

    /** 最近一帧 Y 平面扫描耗时（毫秒，只读，用于性能监控）。 */
    var lastFrameProcessingDurationMs: Double = 0.0
        private set

    override val initialTitleText: String get() = "扫描二维码"
    override val initialHintText: String get() = "将 PDF417 / Data Matrix / Aztec 码完整放入框内，即可自动扫描"
    override val initialScanAreaMaxSideDp: Int get() = 300
    override val initialScanAreaHorizontalInsetDp: Int get() = 24
    override val initialScanAreaHeightDp: Int get() = 240
    override val initialAccentColor: Int get() = Color.parseColor("#33C78C")

    /** 读取矩阵二维码专属配置。 */
    override fun applyIntentConfig(intent: Intent?) {
        super.applyIntentConfig(intent)
        if (intent == null) return
        enabledTypes = intent.getIntExtra(EXTRA_ENABLED_TYPES, enabledTypes)
        frameTimeBudgetMs = intent.getDoubleExtra(EXTRA_FRAME_TIME_BUDGET_MS, frameTimeBudgetMs)
        scanOptions = QC2DOptions.defaultOptions().copy(
            multi = false,
            maxResults = 1,
            enabledTypes = enabledTypes
        )
        if (!intent.hasExtra(QCScannerExtras.EXTRA_CONTINUOUS_INTERVAL_MS)) {
            continuousScanIntervalMs = 1500L
        }
        buttonBackgroundColor = 0x73000000
        buttonTintColor = Color.WHITE
    }

    /** 返回码制可读名称（Data Matrix 带空格，对齐 iOS 文案）。 */
    override fun displaySymbol(result: QC2DResult): String = when (result.symbology) {
        QC2DBarcodeType.PDF417 -> "PDF417"
        QC2DBarcodeType.DATA_MATRIX -> "Data Matrix"
        QC2DBarcodeType.AZTEC -> "Aztec"
        else -> "未知"
    }

    override fun displayText(result: QC2DResult): String = result.text

    override fun writeResult(intent: Intent, result: QC2DResult) {
        QCScannerExtras.putTwoDResult(intent, result)
    }

    /** 实时帧识别：Y 灰度图上以单码模式带每帧预算调用 QC2D 多码枚举并取首个结果。 */
    override fun analyzeFrame(frame: QCYuvFrame): QC2DResult? {
        val gray = frame.toGray()
        if (gray.isEmpty) return null
        val beginNs = System.nanoTime()
        val opts = scanOptions.copy(
            multi = false,
            maxResults = 1,
            timeBudgetMs = if (frameTimeBudgetMs > 0.0) frameTimeBudgetMs else 0.0
        )
        val result = try {
            QC2D.decodeAllGray(gray, opts).firstOrNull()
        } catch (e: Exception) {
            null
        }
        lastFrameProcessingDurationMs = (System.nanoTime() - beginNs) / 1_000_000.0
        return result
    }

    /** 相册静态图识别：多码模式返回全部有效矩阵码，按码制与文本去重。 */
    override fun decodeAlbumOnWorker(bitmap: Bitmap): QCAlbumOutcome<QC2DResult> {
        val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
        if (gray.isEmpty) return QCAlbumOutcome(null, "无法解析所选图片。")
        val opts = scanOptions.copy(
            multi = true,
            maxResults = maxOf(8, scanOptions.maxResults),
            timeBudgetMs = 0.0
        )
        return try {
            val seen = HashSet<String>()
            val results = QC2D.decodeAllGray(gray, opts).filter { r ->
                r.decoded && r.text.isNotEmpty() && seen.add("${r.symbology.value}|${r.text}")
            }
            if (results.isNotEmpty()) QCAlbumOutcome(results, null)
            else QCAlbumOutcome(null, "未识别到二维码")
        } catch (e: Exception) {
            QCAlbumOutcome(null, "未识别到二维码：${e.message ?: "未知原因"}")
        }
    }
}
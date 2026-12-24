/*
 * QCOneDScannerActivity.kt
 * QcoreScanKit-Kotlin
 *
 * 独立一维码相机扫描页：直接使用 CameraX Y 平面灰度帧调用 QC1D 模块解码，
 * 支持类型筛选、连续扫描、手电筒与相册静态图识别，与二维码扫描页链路解耦。
 * 等价移植自 iOS Scanner/QC1DScannerViewController.h/.m。
 */
package com.qcorescankit.scanner

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import com.qcorescankit.oned.QC1D
import com.qcorescankit.oned.QC1DBarcodeTypeMask
import com.qcorescankit.oned.QC1DOptions
import com.qcorescankit.oned.QC1DResult

/**
 * 一维码相机扫描页。
 *
 * 用法：
 * ```
 * val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
 *     val oneD = QCOneDScannerActivity.parseResult(res.data)
 * }
 * launcher.launch(QCOneDScannerActivity.createIntent(context))
 * ```
 */
class QCOneDScannerActivity : QCCameraScannerActivity<QC1DResult>() {

    companion object {
        /** Intent 配置键：码制筛选位掩码，见 QC1DBarcodeTypeMask。 */
        const val EXTRA_ENABLED_TYPES = "qc.scanner.oned.enabledTypes"

        /** Intent 配置键：单帧扫描时间预算（毫秒）。 */
        const val EXTRA_FRAME_TIME_BUDGET_MS = "qc.scanner.oned.frameTimeBudgetMs"

        /**
         * 构造一维码扫描页启动 Intent（默认配置对齐 iOS QC1DScannerViewController）。
         * @param context 上下文。
         * @param enabledTypes 码制筛选掩码，默认全部码制。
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
            enabledTypes: Int = QC1DBarcodeTypeMask.ALL,
            continuousScan: Boolean = false,
            continuousScanIntervalMs: Long = 1500L,
            frameTimeBudgetMs: Double = 120.0,
            showsTorchButton: Boolean = true,
            showsAlbumButton: Boolean = true,
            showsBackButton: Boolean = true,
            titleText: String = "扫描一维码",
            hintText: String = "将一维码横向放入框内，即可自动扫描",
            scanAreaMaxSideDp: Int = 300,
            scanAreaHorizontalInsetDp: Int = 24,
            scanAreaHeightDp: Int = 140,
            accentColor: Int = Color.parseColor("#33C78C"),
            buttonBackgroundColor: Int = 0x73000000,
            buttonTintColor: Int = Color.WHITE
        ): Intent {
            val intent = Intent(context, QCOneDScannerActivity::class.java)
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
         * 从 Activity 结果 Intent 解析一维码识别结果。
         * @param intent onActivityResult 返回的 data，可为 null。
         * @return 识别结果；用户取消或结果缺失时返回 null。
         */
        @JvmStatic
        fun parseResult(intent: Intent?): QC1DResult? = QCScannerExtras.getOneDResult(intent)
    }

    /** 码制筛选位掩码。 */
    private var enabledTypes: Int = QC1DBarcodeTypeMask.ALL

    /** 单帧扫描时间预算（毫秒），默认 120。 */
    private var frameTimeBudgetMs: Double = 120.0

    /** 解码选项（实时帧会覆盖 timeBudgetMs）。 */
    private var scanOptions: QC1DOptions = QC1DOptions.defaultOptions().copy(multi = false, maxResults = 1)

    /** 最近一帧 Y 平面扫描耗时（毫秒，只读，用于性能监控）。 */
    var lastFrameProcessingDurationMs: Double = 0.0
        private set

    override val initialTitleText: String get() = "扫描一维码"
    override val initialHintText: String get() = "将一维码横向放入框内，即可自动扫描"
    override val initialScanAreaMaxSideDp: Int get() = 300
    override val initialScanAreaHorizontalInsetDp: Int get() = 24
    override val initialScanAreaHeightDp: Int get() = 140
    override val initialAccentColor: Int get() = Color.parseColor("#33C78C")

    /** 读取一维码专属配置。 */
    override fun applyIntentConfig(intent: Intent?) {
        super.applyIntentConfig(intent)
        if (intent == null) return
        enabledTypes = intent.getIntExtra(EXTRA_ENABLED_TYPES, enabledTypes)
        frameTimeBudgetMs = intent.getDoubleExtra(EXTRA_FRAME_TIME_BUDGET_MS, frameTimeBudgetMs)
        scanOptions = QC1DOptions.defaultOptions().copy(
            multi = false,
            maxResults = 1,
            enabledTypes = enabledTypes
        )
        // iOS 默认连续扫描间隔 1.5 秒：Intent 未显式指定时对齐。
        if (!intent.hasExtra(QCScannerExtras.EXTRA_CONTINUOUS_INTERVAL_MS)) {
            continuousScanIntervalMs = 1500L
        }
        buttonBackgroundColor = 0x73000000
        buttonTintColor = Color.WHITE
    }

    override fun displaySymbol(result: QC1DResult): String = result.symbology.label

    override fun displayText(result: QC1DResult): String {
        val addon = result.addonText
        return if (!addon.isNullOrEmpty()) "${result.text} 附加码：$addon" else result.text
    }

    override fun writeResult(intent: Intent, result: QC1DResult) {
        QCScannerExtras.putOneDResult(intent, result)
    }

    /** 实时帧识别：取摆正后的 Y 灰度图，单码模式带每帧时间预算调用 QC1D 解码。 */
    override fun analyzeFrame(frame: QCYuvFrame): QC1DResult? {
        val gray = frame.toGray()
        if (gray.isEmpty) return null
        val beginNs = System.nanoTime()
        val opts = scanOptions.copy(
            multi = false,
            maxResults = 1,
            timeBudgetMs = if (frameTimeBudgetMs > 0.0) frameTimeBudgetMs else 0.0
        )
        val result = try {
            QC1D.decodeGray(gray, opts)
        } catch (e: Exception) {
            null
        }
        lastFrameProcessingDurationMs = (System.nanoTime() - beginNs) / 1_000_000.0
        return result
    }

    /** 相册静态图识别：多码模式返回全部有效一维码，按码制/文本/附加码去重。 */
    override fun decodeAlbumOnWorker(bitmap: Bitmap): QCAlbumOutcome<QC1DResult> {
        val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
        if (gray.isEmpty) return QCAlbumOutcome(null, "无法解析所选图片。")
        val opts = scanOptions.copy(
            multi = true,
            maxResults = maxOf(8, scanOptions.maxResults),
            timeBudgetMs = 0.0
        )
        return try {
            val seen = HashSet<String>()
            val results = QC1D.decodeAllGray(gray, opts).filter { r ->
                r.decoded && r.text.isNotEmpty() &&
                    seen.add("${r.symbology.value}|${r.text}|${r.addonText ?: ""}")
            }
            if (results.isNotEmpty()) QCAlbumOutcome(results, null)
            else QCAlbumOutcome(null, "未识别到一维码")
        } catch (e: Exception) {
            QCAlbumOutcome(null, "未识别到一维码：${e.message ?: "未知原因"}")
        }
    }
}
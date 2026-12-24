/*
 * QCMaxiCodeScannerActivity.kt
 * QcoreScanKit-Kotlin
 *
 * 独立 MaxiCode 相机扫描页：取景框 ROI 优先解码、整帧兜底、最佳清晰度帧缓存重试、
 * 连续失败自动 2x 变焦、模糊/弱提示、相册静态图识别。
 * 等价移植自 iOS Scanner/QCMaxiCodeScannerViewController.h/.m。
 */
package com.qcorescankit.scanner

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.maxicode.QCMaxiCode
import com.qcorescankit.maxicode.QCMaxiCodeResult
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * MaxiCode 相机扫描页。
 *
 * 用法：
 * ```
 * val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
 *     val maxi = QCMaxiCodeScannerActivity.parseResult(res.data)
 * }
 * launcher.launch(QCMaxiCodeScannerActivity.createIntent(context))
 * ```
 */
class QCMaxiCodeScannerActivity : QCCameraScannerActivity<QCMaxiCodeResult>() {

    companion object {
        /**
         * 构造 MaxiCode 扫描页启动 Intent（默认配置对齐 iOS QCMaxiCodeScannerViewController）。
         * @param context 上下文。
         * @param continuousScan 是否连续扫描。
         * @param continuousScanIntervalMs 连续扫描间隔（毫秒），<=0 时按 1500ms。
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
            showsTorchButton: Boolean = true,
            showsAlbumButton: Boolean = true,
            showsBackButton: Boolean = true,
            titleText: String = "扫描 MaxiCode",
            hintText: String = "将 MaxiCode 完整放入框内，支持 0° / 180° 自动识别",
            scanAreaMaxSideDp: Int = 300,
            scanAreaHorizontalInsetDp: Int = 24,
            scanAreaHeightDp: Int = 240,
            accentColor: Int = Color.parseColor("#33C78C"),
            buttonBackgroundColor: Int = 0x73000000,
            buttonTintColor: Int = Color.WHITE
        ): Intent {
            val intent = Intent(context, QCMaxiCodeScannerActivity::class.java)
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
            return intent
        }

        /**
         * 从 Activity 结果 Intent 解析 MaxiCode 识别结果。
         * @param intent onActivityResult 返回的 data，可为 null。
         * @return 识别结果；用户取消或结果缺失时返回 null。
         */
        @JvmStatic
        fun parseResult(intent: Intent?): QCMaxiCodeResult? = QCScannerExtras.getMaxiCodeResult(intent)
    }

    /** 连续解码失败帧计数，用于触发最佳帧重试、自动变焦与提示文案。 */
    private var consecutiveMissFrames = 0

    /** 最佳清晰度帧缓存（整幅灰度图拷贝）。 */
    private var bestFrameSharpness = -1.0
    private var bestFrameWidth = 0
    private var bestFrameHeight = 0
    private var bestFrameImage: QCGrayImage? = null

    /** 是否已应用 2x 自动变焦重试。 */
    private var zoomRetryApplied = false
    private var blurHintShown = false
    private var weakHintShown = false

    /** 最近一帧扫描耗时（毫秒，只读，用于性能监控）。 */
    var lastFrameProcessingDurationMs: Double = 0.0
        private set

    override val initialTitleText: String get() = "扫描 MaxiCode"
    override val initialHintText: String get() = "将 MaxiCode 完整放入框内，支持 0° / 180° 自动识别"
    override val initialScanAreaMaxSideDp: Int get() = 300
    override val initialScanAreaHorizontalInsetDp: Int get() = 24
    override val initialScanAreaHeightDp: Int get() = 240
    override val initialAccentColor: Int get() = Color.parseColor("#33C78C")

    override fun applyIntentConfig(intent: Intent?) {
        super.applyIntentConfig(intent)
        if (intent == null) return
        if (!intent.hasExtra(QCScannerExtras.EXTRA_CONTINUOUS_INTERVAL_MS)) {
            continuousScanIntervalMs = 1500L
        }
        buttonBackgroundColor = 0x73000000
        buttonTintColor = Color.WHITE
    }

    override fun displaySymbol(result: QCMaxiCodeResult): String = "MaxiCode"

    override fun displayText(result: QCMaxiCodeResult): String = result.text

    override fun writeResult(intent: Intent, result: QCMaxiCodeResult) {
        QCScannerExtras.putMaxiCodeResult(intent, result)
    }

    /** 识别成功前清理提示与变焦状态。 */
    override fun onBeforeDeliverResult(result: QCMaxiCodeResult) {
        weakHintShown = false
        blurHintShown = false
        performSuccessHaptic()
    }

    /** 关闭或切后台时恢复 1x 变焦，避免影响其它相机页。 */
    override fun onScannerWillClose() {
        resetZoomIfNeeded()
    }

    override fun onScannerPaused() {
        resetZoomIfNeeded()
    }

    /** 实时帧识别：优先扫描框 ROI（外扩 15%）解码，失败后整帧解码，再失败缓存最佳帧并按阈值重试/提示。 */
    override fun analyzeFrame(frame: QCYuvFrame): QCMaxiCodeResult? {
        val gray = frame.toGray()
        if (gray.isEmpty) return null
        val beginNs = System.nanoTime()
        var decoded: QCMaxiCodeResult? = null

        // 1. 扫描框 ROI 解码（方向一致时）。
        val roiRect = extractScanRectInFrame(currentScanRect, previewContainerWidth, previewContainerHeight, gray.width, gray.height)
        if (roiRect != null) {
            val roiGray = qcCropGrayToRect(gray, roiRect)
            if (!roiGray.isEmpty) {
                val roiResult = decodeGraySafe(roiGray)
                if (roiResult != null) decoded = roiResult
            }
        }
        // 2. 整帧兜底解码。
        if (decoded == null) {
            decoded = decodeGraySafe(gray)
        }
        // 3. 仍未识别：累计失败、缓存最佳清晰度帧并触发重试/提示。
        if (decoded == null) {
            consecutiveMissFrames += 1
            storeBestFrame(gray)
            if (consecutiveMissFrames >= 8 && consecutiveMissFrames % 8 == 0 && bestFrameImage != null) {
                val best = bestFrameImage
                if (best != null && bestFrameWidth > 0 && bestFrameHeight > 0) {
                    val bestResult = decodeGraySafe(best)
                    if (bestResult != null) {
                        decoded = bestResult
                    } else {
                        // 最佳帧尝试失败后释放缓存，后续帧继续刷新更高清晰度候选。
                        bestFrameSharpness = -1.0
                        bestFrameWidth = 0
                        bestFrameHeight = 0
                        bestFrameImage = null
                    }
                }
            }
            if (decoded == null && consecutiveMissFrames == 12) {
                applyZoomRetry()
            }
            if (decoded == null && consecutiveMissFrames == 18 && !blurHintShown &&
                bestFrameSharpness >= 0.0 && bestFrameSharpness < 10.0
            ) {
                blurHintShown = true
                runOnUiThread {
                    if (isScanningNow()) updateHintText("画面较模糊，请保持稳定并等待相机对焦")
                }
            }
            if (decoded == null && consecutiveMissFrames == 30 && !weakHintShown) {
                weakHintShown = true
                runOnUiThread {
                    if (isScanningNow()) updateHintText("未识别到 MaxiCode，请靠近、保持平稳或开启手电筒")
                }
            }
        }
        if (decoded != null) {
            consecutiveMissFrames = 0
            bestFrameSharpness = -1.0
            bestFrameWidth = 0
            bestFrameHeight = 0
            bestFrameImage = null
            resetZoomIfNeeded()
        }
        lastFrameProcessingDurationMs = (System.nanoTime() - beginNs) / 1_000_000.0
        return decoded
    }

    /** 相册静态图识别：对完整摆正灰度图调用 MaxiCode 解码。 */
    override fun decodeAlbumOnWorker(bitmap: Bitmap): QCAlbumOutcome<QCMaxiCodeResult> {
        val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
        if (gray.isEmpty) return QCAlbumOutcome(null, "无法解析所选图片。")
        val result = decodeGraySafe(gray)
        if (result != null) return QCAlbumOutcome(result, null)
        return QCAlbumOutcome(null, "未识别到 MaxiCode")
    }

    /** 安全调用 MaxiCode 解码，未找到或校验失败返回 null。 */
    private fun decodeGraySafe(gray: QCGrayImage): QCMaxiCodeResult? = try {
        QCMaxiCode.decodeGray(gray)
    } catch (e: Exception) {
        null
    }

    /**
     * 把预览容器坐标系下的取景框映射到相机帧像素坐标并外扩 15%；帧与预览横竖方向不一致时返回 null。
     * @param scanRect 取景框屏幕坐标。
     * @param previewWidth 预览容器宽度。
     * @param previewHeight 预览容器高度。
     * @param frameWidth 相机帧宽度。
     * @param frameHeight 相机帧高度。
     * @return 裁剪矩形（像素，右/下开区间）；非法或过小返回 null。
     */
    private fun extractScanRectInFrame(
        scanRect: RectF,
        previewWidth: Int,
        previewHeight: Int,
        frameWidth: Int,
        frameHeight: Int
    ): QCIntRect? {
        if (frameWidth <= 0 || frameHeight <= 0 || previewWidth <= 0 || previewHeight <= 0 || scanRect.isEmpty) {
            return null
        }
        // 竖屏/横屏方向不一致时说明帧方向尚未与预览一致，放弃 ROI 以免裁剪错位。
        if ((frameWidth > frameHeight) != (previewWidth > previewHeight)) return null
        val videoWidth = frameWidth.toDouble()
        val videoHeight = frameHeight.toDouble()
        val scale = max(previewWidth / videoWidth, previewHeight / videoHeight)
        val originX = (previewWidth - videoWidth * scale) * 0.5
        val originY = (previewHeight - videoHeight * scale) * 0.5
        val expX = scanRect.width() * 0.15f
        val expY = scanRect.height() * 0.15f
        val expanded = RectF(scanRect.left - expX, scanRect.top - expY, scanRect.right + expX, scanRect.bottom + expY)
        val minX = (expanded.left - originX) / scale
        val minY = (expanded.top - originY) / scale
        val maxX = (expanded.right - originX) / scale
        val maxY = (expanded.bottom - originY) / scale
        val x0 = max(0, min(frameWidth - 1, floor(minX).toInt()))
        val y0 = max(0, min(frameHeight - 1, floor(minY).toInt()))
        val x1 = max(x0, min(frameWidth - 1, ceil(maxX).toInt()))
        val y1 = max(y0, min(frameHeight - 1, ceil(maxY).toInt()))
        val cropWidth = x1 - x0 + 1
        val cropHeight = y1 - y0 + 1
        if (cropWidth < 32 || cropHeight < 32 || cropWidth > frameWidth || cropHeight > frameHeight) return null
        return QCIntRect(x0, y0, x1 + 1, y1 + 1)
    }

    /** 计算 Y 灰度帧清晰度评分：抽样平均绝对梯度（gx + gy），用于挑选最佳帧。 */
    private fun frameSharpness(gray: QCGrayImage): Double {
        val w = gray.width
        val h = gray.height
        if (w < 5 || h < 5) return 0.0
        val pix = gray.pix
        val step = max(2, min(8, min(w, h) / 120))
        var sum = 0.0
        var count = 0
        var y = 1
        while (y < h - 1) {
            val row = y * w
            val prev = (y - 1) * w
            val next = (y + 1) * w
            var x = 1
            while (x < w - 1) {
                val gx = abs((pix[row + x + 1].toInt() and 0xFF) - (pix[row + x - 1].toInt() and 0xFF))
                val gy = abs((pix[next + x].toInt() and 0xFF) - (pix[prev + x].toInt() and 0xFF))
                sum += (gx + gy).toDouble()
                count++
                x += step
            }
            y += step
        }
        return if (count > 0) sum / count.toDouble() else 0.0
    }

    /** 仅在当前帧比缓存更清晰时保存整帧灰度拷贝，供连续失败后的最佳帧重试。 */
    private fun storeBestFrame(gray: QCGrayImage) {
        val score = frameSharpness(gray)
        if (score <= bestFrameSharpness) return
        val copy = QCGrayImage(gray.width, gray.height)
        System.arraycopy(gray.pix, 0, copy.pix, 0, gray.pix.size)
        bestFrameImage = copy
        bestFrameWidth = gray.width
        bestFrameHeight = gray.height
        bestFrameSharpness = score
    }

    /** 连续失败 12 帧后尝试最高 2x 数字变焦；设备最大变焦不足 1.2x 时不处理。 */
    private fun applyZoomRetry() {
        if (zoomRetryApplied) return
        zoomRetryApplied = true
        val target = min(2.0, maxZoomRatio())
        if (target > 1.2) {
            runOnUiThread { applyZoomRatio(target) }
        }
    }

    /** 已应用重试变焦时恢复 1x。 */
    private fun resetZoomIfNeeded() {
        if (!zoomRetryApplied) return
        zoomRetryApplied = false
        runOnUiThread { applyZoomRatio(1.0) }
    }
}
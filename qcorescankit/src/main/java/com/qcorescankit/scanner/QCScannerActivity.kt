/*
 * QCScannerActivity.kt
 * QcoreScanKit-Kotlin
 *
 * 标准二维码扫描页：实时相机帧多档识别（Fixed / Fast / Auto）、跨帧 ROI 复用、最佳补丁回查、
 * 留白裁剪兜底、Deep 彩色通道恢复、自动变焦重试、热管理降档、自适应跳帧、手动多码点选、相册识别。
 * 等价移植自 iOS Scanner/QCScannerViewController.h/.m。
 */
package com.qcorescankit.scanner

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.PowerManager
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.detector.QCDetectorEffort
import com.qcorescankit.core.detector.QCDetectorOptions
import com.qcorescankit.core.detector.QCDetectorResult
import com.qcorescankit.core.geom.qcQuadBoundingBox
import com.qcorescankit.core.imageproc.QCChannelMode
import com.qcorescankit.core.imageproc.QCGrayImage
import kotlin.math.max
import kotlin.math.min

/** 热状态档位（按严重程度递增），对应 iOS NSProcessInfoThermalState。 */
private enum class QCThermalLevel { NOMINAL, FAIR, SERIOUS, CRITICAL }

/** 留白裁剪识别输出：单个结果或手动多码候选。 */
private data class QCCropDecodeResult(
    val result: QCDetectorResult?,
    val candidates: List<QCDetectorResult>? = null
)

/**
 * 二维码实时扫描页。
 *
 * 用法：
 * ```
 * val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
 *     val qr = QCScannerActivity.parseResult(res.data)
 * }
 * launcher.launch(QCScannerActivity.createIntent(context, QCScannerOptions().copy(continuousScan = true)))
 * ```
 */
open class QCScannerActivity : QCCameraScannerActivity<QCDetectorResult>() {

    companion object {
        /**
         * 构造标准二维码扫描页启动 Intent。
         * @param context 上下文。
         * @param options 扫描页配置，默认 QCScannerOptions。
         * @return 可直接交给 startActivityForResult / ActivityResultLauncher 的 Intent。
         */
        @JvmStatic
        fun createIntent(context: Context, options: QCScannerOptions = QCScannerOptions()): Intent {
            val intent = Intent(context, QCScannerActivity::class.java)
            QCScannerExtras.putQRConfig(intent, options)
            return intent
        }

        /**
         * 从 Activity 结果 Intent 解析二维码识别结果。
         * @param intent onActivityResult 返回的 data，可为 null。
         * @return 识别结果；用户取消或结果缺失时返回 null。
         */
        @JvmStatic
        fun parseResult(intent: Intent?): QCDetectorResult? = QCScannerExtras.getQRResult(intent)
    }

    /** 手动多码选择时，当前帧候选文本集合变化回调（主线程）。 */
    var onMultiCodeCandidates: ((List<QCDetectorResult>) -> Unit)? = null

    private var config = QCScannerOptions()
    private var liveScanMode = config.liveScanMode
    private var liveFrameTimeBudgetMs = config.liveFrameTimeBudgetMs
    private var liveDeepFrameTimeBudgetMs = config.liveDeepFrameTimeBudgetMs
    private var multiCodeStrategy = config.multiCodeStrategy
    private var showsMultiCodeCandidateBoxes = config.showsMultiCodeCandidateBoxes
    private var liveROIReuseEnabled = config.liveROIReuseEnabled
    private var adaptiveFrameSkippingEnabled = config.adaptiveFrameSkippingEnabled
    private var thermalThrottlingEnabled = config.thermalThrottlingEnabled
    private var albumDecodeTimeBudgetMs = config.albumDecodeTimeBudgetMs

    private val roiCache = QCScannerROICache()
    private var grayBuffer: QCGrayImage? = null
    private var colorChannelBuffer: QCGrayImage? = null
    private var consecutiveMissCount = 0
    private var manualMissCount = 0
    private var deepFrameBudgetBoost = 1.0
    private var lastFrameProcessingDurationMs = 0.0

    // 手动多码选择状态
    private var waitingForManualSelection = false
    private val multiCodeCandidates = mutableListOf<QCDetectorResult>()
    private var multiCodeCandidateBufferSize = Pair(0, 0)
    private var multiCodeCandidateTexts: List<String> = emptyList()
    private val multiCodeBoxes = LinkedHashMap<String, FrameLayout>()
    private var multiCodeContainer: FrameLayout? = null

    // 自动变焦重试状态
    private val autoZoomRetryEnabled = true
    private var autoZoomRetryFactor = 1.0
    private var autoZoomRetryStartMs = 0.0
    private var autoZoomNoCandidateFrames = 0
    private var autoZoomCooldownUntilMs = 0.0

    override val initialTitleText: String get() = QCScannerOptions().titleText
    override val initialHintText: String get() = QCScannerOptions().hintText
    override val initialScanAreaMaxSideDp: Int get() = QCScannerOptions().scanAreaMaxSideDp
    override val initialScanAreaHorizontalInsetDp: Int get() = QCScannerOptions().scanAreaHorizontalInsetDp
    override val initialAccentColor: Int get() = QCScannerOptions().accentColor

    /** 读取 Intent 二维码专属配置，覆盖基类通用配置。 */
    override fun applyIntentConfig(intent: Intent?) {
        super.applyIntentConfig(intent)
        val cfg = QCScannerExtras.readQRConfig(intent)
        config = cfg
        titleText = cfg.titleText
        hintText = cfg.hintText
        continuousScan = cfg.continuousScan
        continuousScanIntervalMs = cfg.continuousScanIntervalMs
        showsTorchButton = cfg.showsTorchButton
        showsAlbumButton = cfg.showsAlbumButton
        showsBackButton = cfg.showsBackButton
        scanAreaMaxSideDp = cfg.scanAreaMaxSideDp
        scanAreaHorizontalInsetDp = cfg.scanAreaHorizontalInsetDp
        scanAreaHeightDp = 0
        accentColor = cfg.accentColor
        liveScanMode = cfg.liveScanMode
        liveFrameTimeBudgetMs = cfg.liveFrameTimeBudgetMs
        liveDeepFrameTimeBudgetMs = cfg.liveDeepFrameTimeBudgetMs
        multiCodeStrategy = cfg.multiCodeStrategy
        showsMultiCodeCandidateBoxes = cfg.showsMultiCodeCandidateBoxes
        liveROIReuseEnabled = cfg.liveROIReuseEnabled
        adaptiveFrameSkippingEnabled = cfg.adaptiveFrameSkippingEnabled
        thermalThrottlingEnabled = cfg.thermalThrottlingEnabled
        albumDecodeTimeBudgetMs = cfg.albumDecodeTimeBudgetMs
    }

    /** 在覆盖层之上、控件之下添加多码候选框容器。 */
    override fun onBeforeControlsAdded() {
        val container = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
            clipChildren = false
        }
        multiCodeContainer = container
        rootContainer.addView(container)
    }

    /** 页面销毁/关闭时清理候选框与临时增强状态。 */
    override fun onScannerWillClose() {
        clearMultiCodeCandidatesInternal()
        clearLiveTransientEnhancements()
        roiCache.clearAll()
    }

    /** 切后台时清理临时增强状态，避免恢复后沿用陈旧变焦/补丁。 */
    override fun onScannerPaused() {
        clearLiveTransientEnhancements()
    }

    /** 即将交付结果前清理多码候选与 ROI 缓存。 */
    override fun onBeforeDeliverResult(result: QCDetectorResult) {
        clearMultiCodeCandidatesInternal()
        roiCache.clearAll()
        consecutiveMissCount = 0
        performSuccessHaptic()
    }

    override fun displaySymbol(result: QCDetectorResult): String = "QR"

    override fun displayText(result: QCDetectorResult): String = result.text

    override fun writeResult(intent: Intent, result: QCDetectorResult) {
        QCScannerExtras.putQRResult(intent, result)
    }

    /** 实时帧分析：完整对齐 iOS captureOutput 的 ROI、多码、Deep 彩色恢复与预算控制链路。 */
    override fun analyzeFrame(frame: QCYuvFrame): QCDetectorResult? {
        updateCurrentFrameSize(frame)
        val gray = frame.toGray(grayBuffer)
        if (gray.isEmpty) return null
        grayBuffer = gray
        val frameStartMs = nowMs()
        roiCache.advanceFrame()
        if (consecutiveMissCount == 0 && roiCache.trackCount > 0) {
            roiCache.clearTracks()
        }
        val autoMode = liveScanMode == QCScannerLiveScanMode.AUTO
        val thermal = currentThermalLevel()
        var opts = applyThermalPolicyToLiveOptions(liveOptionsForCurrentFrame(), thermal)
        var budgetMs = if (liveFrameTimeBudgetMs > 0L) liveFrameTimeBudgetMs.toDouble() else 150.0
        // Auto 模式的 Deep 帧需要更多时间完成小码/反光/遮挡恢复；按预算放大倍数放宽，上限 1 秒。
        if (autoMode && opts.effort == QCDetectorEffort.DEEP && liveDeepFrameTimeBudgetMs > 0.0) {
            val deepBudget = min(1000.0, liveDeepFrameTimeBudgetMs * deepFrameBudgetBoost)
            budgetMs = max(budgetMs, deepBudget)
        }
        val thermalCritical = thermalThrottlingEnabled &&
            thermal >= QCThermalLevel.CRITICAL && liveScanMode != QCScannerLiveScanMode.FIXED
        if (thermalThrottlingEnabled && liveScanMode != QCScannerLiveScanMode.FIXED) {
            if (thermal >= QCThermalLevel.CRITICAL) {
                budgetMs = min(budgetMs, 60.0)
            } else if (thermal >= QCThermalLevel.SERIOUS) {
                budgetMs = min(budgetMs, 100.0)
            }
        }
        val totalBudgetMs = budgetMs

        var result: QCDetectorResult? = null
        val manualMode = opts.multi && multiCodeStrategy == QCScannerMultiCodeStrategy.MANUAL
        var manualCandidates: List<QCDetectorResult>? = null

        // 1. 跨帧 ROI 局部解码：仅 Auto 档、连续失败 >=1 帧且有候选区域时参与；手动多码不参与。
        val triedROI = !manualMode && autoMode && liveROIReuseEnabled && !thermalCritical &&
            consecutiveMissCount >= 1 && roiCache.trackCount > 0
        if (triedROI) {
            result = roiCache.decodeCachedROIsForGray(gray, opts, frameStartMs, totalBudgetMs)
        }

        // 2. 留白裁剪：Deep 帧先于全图执行，避免恢复任务在低对比码上先耗尽预算。
        if (result == null && opts.effort == QCDetectorEffort.DEEP) {
            val cropOutcome = decodeCroppedContentForGray(gray, opts, totalBudgetMs, manualMode)
            if (cropOutcome != null) {
                if (cropOutcome.candidates != null) manualCandidates = cropOutcome.candidates
                if (cropOutcome.result != null) result = cropOutcome.result
            }
        }

        // 3. 多码自动选择先做单码快速识别兜底：小码/褶皱场景首次解出更快，结果暂存待全图多码策略裁量。
        var singleFallbackResult: QCDetectorResult? = null
        if (result == null && opts.multi && !manualMode) {
            val singleElapsedMs = nowMs() - frameStartMs
            val singleBudgetMs = min(totalBudgetMs - singleElapsedMs, totalBudgetMs * 0.6)
            if (singleBudgetMs >= 20.0) {
                val singleOptions = opts.copy(
                    multi = false,
                    maxResults = 1,
                    returnUnreadableDetections = false,
                    timeBudgetMs = singleBudgetMs
                )
                val singleResult = decodeGraySafe(gray, singleOptions)
                if (singleResult != null && singleResult.decoded) {
                    singleFallbackResult = singleResult
                }
            }
        }

        // 4. 全图识别：按模式区分 Auto（保留不可读候选）与 Fixed。
        if (result == null) {
            if (autoMode) {
                val elapsedMs = nowMs() - frameStartMs
                val remainingMs = max(20.0, totalBudgetMs - elapsedMs)
                val fullOptions = opts.copy(returnUnreadableDetections = true, timeBudgetMs = remainingMs)
                val allResults = decodeAllGraySafe(gray, fullOptions)
                if (manualMode) {
                    val decoded = qcDecodedResults(allResults)
                    if (decoded.size >= 2) {
                        manualCandidates = decoded
                    } else {
                        result = decoded.firstOrNull()
                    }
                } else {
                    result = qcPreferredDecodedResult(
                        allResults, gray.width, gray.height,
                        multiCodeStrategy == QCScannerMultiCodeStrategy.LARGEST
                    )
                }
                if (result == null) {
                    roiCache.updateTracksWithResults(allResults, gray)
                    roiCache.updatePatchesWithGray(gray, liveROIReuseEnabled)
                }
            } else if (opts.multi) {
                val allResults = decodeAllGraySafe(gray, opts)
                if (manualMode) {
                    val decoded = qcDecodedResults(allResults)
                    if (decoded.size >= 2) {
                        manualCandidates = decoded
                    } else {
                        result = decoded.firstOrNull()
                    }
                } else {
                    result = qcPreferredDecodedResult(
                        allResults, gray.width, gray.height,
                        multiCodeStrategy == QCScannerMultiCodeStrategy.LARGEST
                    )
                }
            } else {
                result = decodeGraySafe(gray, opts)
            }
        }

        // 5. Deep 档亮度通道失败后按 R/G/B 单通道恢复对比度，覆盖彩色反光/互补色场景。
        if ((result == null || !result.decoded) && opts.effort == QCDetectorEffort.DEEP &&
            frame.hasChromaContrast()
        ) {
            val colorBudgetMs = min(180.0, max(90.0, totalBudgetMs * 0.6))
            val colorStartMs = nowMs()
            val modes = arrayOf(QCChannelMode.RED, QCChannelMode.GREEN, QCChannelMode.BLUE)
            for (mode in modes) {
                val elapsedMs = nowMs() - colorStartMs
                val remainingMs = colorBudgetMs - elapsedMs
                if (remainingMs <= 0.0) break
                val channel = frame.colorChannel(mode, colorChannelBuffer) ?: continue
                if (channel.isEmpty) continue
                colorChannelBuffer = channel
                val colorOptions = opts.copy(
                    timeBudgetMs = max(25.0, remainingMs),
                    returnUnreadableDetections = false
                )
                val colorResult = decodeGraySafe(channel, colorOptions)
                if (colorResult != null && colorResult.decoded) {
                    result = colorResult
                    break
                }
            }
        }

        // 6. 多码全图识别未解出时使用单码兜底结果。
        if ((result == null || !result.decoded) && singleFallbackResult != null) {
            result = singleFallbackResult
        }

        // 7. Fast / Balanced 帧在全图失败后再尝试留白裁剪，避免影响普通场景首帧速度。
        if (result == null && opts.effort != QCDetectorEffort.DEEP) {
            val cropOutcome = decodeCroppedContentForGray(gray, opts, totalBudgetMs, manualMode)
            if (cropOutcome != null) {
                if (cropOutcome.candidates != null) manualCandidates = cropOutcome.candidates
                if (cropOutcome.result != null) result = cropOutcome.result
            }
        }

        // 8. 手动多码选择：识别到 >=2 个结果时交给用户点选，不触发自动回调。
        if (manualMode) {
            val candidates = manualCandidates
            if (candidates != null && candidates.size >= 2) {
                manualMissCount = 0
                consecutiveMissCount = 0
                recordFrameDuration(frameStartMs, budgetMs)
                val copy = candidates.toList()
                val cw = gray.width
                val ch = gray.height
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) showMultiCodeCandidates(copy, cw, ch)
                }
                return null
            }
            if (waitingForManualSelection) {
                // 等待点选期间画面只剩单码：不自动回调，连续 3 帧无多码后清空候选恢复扫描。
                manualMissCount += 1
                if (manualMissCount >= 3) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) clearMultiCodeCandidates()
                    }
                }
                return null
            }
        }

        // 9. 未识别：累计连续失败并推进预算放大与自动变焦重试。
        if (result == null || !result.decoded) {
            consecutiveMissCount += 1
            val hasCandidates = result != null || roiCache.trackCount > 0 || roiCache.patchCount > 0
            updateDeepFrameBudgetBoost(opts, frameStartMs, budgetMs / 1000.0, false, hasCandidates)
            updateAutoZoomRetry(false, hasCandidates, thermal)
            recordFrameDuration(frameStartMs, budgetMs)
            return null
        }

        if (!isScanningNow()) return null

        updateDeepFrameBudgetBoost(opts, frameStartMs, budgetMs / 1000.0, true, false)
        updateAutoZoomRetry(true, false, thermal)
        recordFrameDuration(frameStartMs, budgetMs)
        consecutiveMissCount = 0
        roiCache.clearAll()
        pauseScanningFromWorker()
        return result
    }

    /** 根据实时扫描策略生成当前帧检测选项；Auto 档按连续失败帧数在 Fast/Balanced/Deep 间升级。 */
    private fun liveOptionsForCurrentFrame(): QCDetectorOptions {
        val base = config.qrOptions
        if (liveScanMode == QCScannerLiveScanMode.FIXED) return base
        val budget = if (liveFrameTimeBudgetMs > 0L) liveFrameTimeBudgetMs.toDouble() else 150.0
        val effort = when (liveScanMode) {
            QCScannerLiveScanMode.FAST -> QCDetectorEffort.FAST
            QCScannerLiveScanMode.AUTO -> {
                val misses = consecutiveMissCount
                when {
                    misses < 2 -> QCDetectorEffort.FAST
                    misses < 6 -> QCDetectorEffort.BALANCED
                    misses % 3 == 0 -> QCDetectorEffort.DEEP
                    else -> QCDetectorEffort.BALANCED
                }
            }
            else -> base.effort
        }
        return base.copy(effort = effort, timeBudgetMs = budget * 1000.0)
    }

    /** 热管理策略：严重发热时限制预算并降档，危急时固定 Fast 且预算不超过 60ms。 */
    private fun applyThermalPolicyToLiveOptions(options: QCDetectorOptions, thermal: QCThermalLevel): QCDetectorOptions {
        if (!thermalThrottlingEnabled || liveScanMode == QCScannerLiveScanMode.FIXED) return options
        if (thermal >= QCThermalLevel.CRITICAL) {
            var out = options.copy(effort = QCDetectorEffort.FAST)
            if (out.timeBudgetMs <= 0.0 || out.timeBudgetMs > 60.0) out = out.copy(timeBudgetMs = 60.0)
            return out
        }
        if (thermal >= QCThermalLevel.SERIOUS) {
            var out = options
            if (out.effort == QCDetectorEffort.DEEP) out = out.copy(effort = QCDetectorEffort.BALANCED)
            if (out.timeBudgetMs <= 0.0 || out.timeBudgetMs > 100.0) out = out.copy(timeBudgetMs = 100.0)
            return out
        }
        return options
    }

    /** 记录当前帧耗时，并按预算占用与热状态决定跳过后面的相机帧。 */
    private fun recordFrameDuration(frameStartMs: Double, budgetMs: Double) {
        val durationMs = nowMs() - frameStartMs
        lastFrameProcessingDurationMs = durationMs
        var skip = 0
        if (adaptiveFrameSkippingEnabled) {
            val budget = if (budgetMs > 0.0) budgetMs else 150.0
            if (durationMs > budget * 1.2) {
                skip = 2
            } else if (durationMs > budget * 0.75) {
                skip = 1
            }
            if (thermalThrottlingEnabled && currentThermalLevel() >= QCThermalLevel.SERIOUS && durationMs > 25.0) {
                skip = max(skip, 1)
            }
        }
        requestSkipFrames(skip)
    }

    /** 调整 Deep 帧预算放大倍数：用满预算且存在候选时每帧放大 1.5 倍，上限 1 / liveDeepFrameTimeBudget。 */
    private fun updateDeepFrameBudgetBoost(
        options: QCDetectorOptions,
        frameStartMs: Double,
        budgetSeconds: Double,
        decoded: Boolean,
        hasCandidates: Boolean
    ) {
        if (decoded || liveScanMode != QCScannerLiveScanMode.AUTO || liveDeepFrameTimeBudgetMs <= 0.0) {
            deepFrameBudgetBoost = 1.0
            return
        }
        if (options.effort != QCDetectorEffort.DEEP) return
        if (!hasCandidates) {
            deepFrameBudgetBoost = 1.0
            return
        }
        val usedMs = nowMs() - frameStartMs
        if (budgetSeconds > 0.0 && usedMs >= budgetSeconds * 1000.0 * 0.9) {
            val maxBoost = 1.0 / liveDeepFrameTimeBudgetMs
            deepFrameBudgetBoost = min(maxBoost, deepFrameBudgetBoost * 1.5)
        }
    }

    /** 裁掉四周大面积纯白/纯黑留白后仅对内容区域做 Fast 识别，并把坐标映射回原帧。 */
    private fun decodeCroppedContentForGray(
        gray: QCGrayImage,
        options: QCDetectorOptions,
        totalBudgetMs: Double,
        manualMode: Boolean
    ): QCCropDecodeResult? {
        val cropRect = qcContentCropRect(gray) ?: return null
        val cx = cropRect.left
        val cy = cropRect.top
        val cropped = qcCropGrayToRect(gray, cropRect)
        if (cropped.isEmpty) return null
        val cropOptions = options.copy(
            effort = QCDetectorEffort.FAST,
            timeBudgetMs = min(90.0, totalBudgetMs * 0.4),
            returnUnreadableDetections = false
        )
        if (options.multi) {
            val cropResults = decodeAllGraySafe(cropped, cropOptions)
            val mapped = cropResults.filter { it.decoded }.map { qcResultByOffset(it, cx, cy) }
            if (manualMode) {
                if (mapped.size >= 2) return QCCropDecodeResult(null, mapped)
                return QCCropDecodeResult(mapped.firstOrNull(), null)
            }
            val best = qcPreferredDecodedResult(
                mapped, gray.width, gray.height,
                multiCodeStrategy == QCScannerMultiCodeStrategy.LARGEST
            )
            return QCCropDecodeResult(best, null)
        }
        val raw = decodeGraySafe(cropped, cropOptions)
        return if (raw != null && raw.decoded) QCCropDecodeResult(qcResultByOffset(raw, cx, cy), null) else null
    }

    /** 在分析线程安全调用单码识别；未识别或异常返回 null。 */
    private fun decodeGraySafe(gray: QCGrayImage, options: QCDetectorOptions): QCDetectorResult? = try {
        QCQR.decodeGray(gray, options)
    } catch (e: Exception) {
        null
    }

    /** 在分析线程安全调用多码识别；异常返回空列表。 */
    private fun decodeAllGraySafe(gray: QCGrayImage, options: QCDetectorOptions): List<QCDetectorResult> = try {
        QCQR.decodeAllGray(gray, options)
    } catch (e: Exception) {
        emptyList()
    }

    /** 读取当前设备热状态并映射为四档。 */
    private fun currentThermalLevel(): QCThermalLevel {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return try {
                val pm = getSystemService(PowerManager::class.java) ?: return QCThermalLevel.NOMINAL
                when (pm.currentThermalStatus) {
                    PowerManager.THERMAL_STATUS_NONE, PowerManager.THERMAL_STATUS_LIGHT -> QCThermalLevel.NOMINAL
                    PowerManager.THERMAL_STATUS_MODERATE -> QCThermalLevel.FAIR
                    PowerManager.THERMAL_STATUS_SEVERE -> QCThermalLevel.SERIOUS
                    PowerManager.THERMAL_STATUS_CRITICAL,
                    PowerManager.THERMAL_STATUS_EMERGENCY,
                    PowerManager.THERMAL_STATUS_SHUTDOWN -> QCThermalLevel.CRITICAL
                    else -> QCThermalLevel.NOMINAL
                }
            } catch (e: Exception) {
                QCThermalLevel.NOMINAL
            }
        }
        return QCThermalLevel.NOMINAL
    }

    /** 当前单调时钟毫秒值（与 ROI 缓存默认时钟一致）。 */
    private fun nowMs(): Double = System.nanoTime() / 1_000_000.0

    // ------------------------------------------------------------------
    // 自动变焦重试
    // ------------------------------------------------------------------

    /** 复位自动变焦状态并恢复 1.0x 视野；仅在分析线程调用。 */
    private fun resetAutoZoomRetry() {
        val prev = autoZoomRetryFactor
        autoZoomRetryFactor = 1.0
        autoZoomRetryStartMs = 0.0
        autoZoomNoCandidateFrames = 0
        if (prev > 1.001) {
            runOnUiThread { applyZoomRatio(1.0) }
        }
    }

    /** 清空多帧补丁缓存与自动变焦状态（停止/重新开始扫描时调用）。 */
    private fun clearLiveTransientEnhancements() {
        roiCache.clearPatches()
        resetAutoZoomRetry()
        autoZoomCooldownUntilMs = 0.0
        autoZoomNoCandidateFrames = 0
    }

    /**
     * 推进自动变焦重试：连续失败且存在候选时按 1.5x -> 2.0x 逐级尝试（每级 2 秒）；
     * 识别成功、严重发热、无候选持续 10 帧或 Fixed / 手动多码模式时复位。
     */
    private fun updateAutoZoomRetry(decoded: Boolean, hasCandidates: Boolean, thermal: QCThermalLevel) {
        if (decoded) {
            resetAutoZoomRetry()
            return
        }
        val manual = config.qrOptions.multi && multiCodeStrategy == QCScannerMultiCodeStrategy.MANUAL
        if (!autoZoomRetryEnabled || liveScanMode == QCScannerLiveScanMode.FIXED || manual ||
            thermal >= QCThermalLevel.SERIOUS
        ) {
            if (autoZoomRetryFactor > 1.001) resetAutoZoomRetry()
            return
        }
        val maxZoom = maxZoomRatio()
        if (maxZoom <= 1.05) return
        val now = nowMs()
        if (!hasCandidates) {
            autoZoomNoCandidateFrames += 1
            if (autoZoomRetryFactor > 1.001 && autoZoomNoCandidateFrames >= 10) {
                resetAutoZoomRetry()
            }
            return
        }
        autoZoomNoCandidateFrames = 0
        if (consecutiveMissCount < 6) return
        if (autoZoomRetryFactor <= 1.001) {
            if (now < autoZoomCooldownUntilMs) return
            autoZoomRetryFactor = 1.5
            autoZoomRetryStartMs = now
            runOnUiThread { applyZoomRatio(1.5) }
            return
        }
        if (now - autoZoomRetryStartMs < 2000.0) return
        if (autoZoomRetryFactor < 1.9 && maxZoom >= 1.95) {
            autoZoomRetryFactor = 2.0
            autoZoomRetryStartMs = now
            runOnUiThread { applyZoomRatio(2.0) }
        } else {
            resetAutoZoomRetry()
            autoZoomCooldownUntilMs = now + 2000.0
        }
    }

    // ------------------------------------------------------------------
    // 相册识别（Deep 恢复 + Fast 预检 + 2048 缩小图优先）
    // ------------------------------------------------------------------

    /** 相册图片解码：多码模式先识别 2048 缩小图，再识别原图；先 Fast 预检，再 Deep 完整恢复。 */
    override fun decodeAlbumOnWorker(bitmap: Bitmap): QCAlbumOutcome<QCDetectorResult> {
        var options = config.qrOptions.copy(
            multi = true,
            maxResults = max(8, config.qrOptions.maxResults),
            returnUnreadableDetections = false,
            effort = QCDetectorEffort.DEEP
        )
        val budgetMs = if (albumDecodeTimeBudgetMs > 0) albumDecodeTimeBudgetMs else 0L
        if (budgetMs > 0 && (options.timeBudgetMs <= 0.0 || options.timeBudgetMs > budgetMs.toDouble())) {
            options = options.copy(timeBudgetMs = budgetMs.toDouble())
        }
        val fastBudgetMs = if (budgetMs > 0) min(500.0, budgetMs * 0.2) else 500.0
        val fastOptions = options.copy(effort = QCDetectorEffort.FAST, timeBudgetMs = fastBudgetMs)
        val decodeStartMs = nowMs()
        var results: List<QCDetectorResult> = emptyList()

        fun valid(list: List<QCDetectorResult>): List<QCDetectorResult> {
            val seen = HashSet<String>()
            val out = ArrayList<QCDetectorResult>()
            for (r in list) {
                if (!r.decoded || r.text.isEmpty() || !seen.add(r.text)) continue
                out.add(r)
            }
            return out
        }

        val scaledGray = QCScannerAlbumDecoder.bitmapToDownscaledGray(bitmap, 2048)
        if (scaledGray != null && !scaledGray.isEmpty) {
            results = valid(decodeAllGraySafe(scaledGray, fastOptions))
            if (results.isEmpty()) results = valid(decodeAllGraySafe(scaledGray, options))
        }
        if (results.isEmpty()) {
            val fullGray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
            if (!fullGray.isEmpty) {
                results = valid(decodeAllGraySafe(fullGray, fastOptions))
                if (results.isEmpty()) results = valid(decodeAllGraySafe(fullGray, options))
            }
        }
        val decoded = results.isNotEmpty()
        val timedOut = budgetMs > 0 && !decoded && (nowMs() - decodeStartMs) >= budgetMs * 0.95
        if (decoded) return QCAlbumOutcome(results, null)
        val message = if (timedOut) "识别超时，请尝试更清晰的图片" else "未识别到二维码"
        return QCAlbumOutcome(null, message)
    }

    // ------------------------------------------------------------------
    // 手动多码选择与候选框
    // ------------------------------------------------------------------

    /** 主线程：用最新一帧候选刷新候选框；候选文本集合变化时回调 onMultiCodeCandidates。 */
    private fun showMultiCodeCandidates(
        candidates: List<QCDetectorResult>,
        bufferWidth: Int,
        bufferHeight: Int
    ) {
        waitingForManualSelection = true
        multiCodeCandidateBufferSize = Pair(bufferWidth, bufferHeight)
        multiCodeCandidates.clear()
        multiCodeCandidates.addAll(candidates)

        val texts = candidates.map { it.text }.distinct().sorted()
        val changed = texts != multiCodeCandidateTexts
        multiCodeCandidateTexts = texts
        if (showsMultiCodeCandidateBoxes) {
            if (changed) {
                for (box in multiCodeBoxes.values) {
                    multiCodeContainer?.removeView(box)
                }
                multiCodeBoxes.clear()
            }
            rebuildMultiCodeCandidateBoxes()
            updateHintText("检测到多个二维码，请点击选择")
        }
        if (changed) {
            onMultiCodeCandidates?.invoke(candidates.toList())
        }
    }

    /** 主线程：按候选文本复用或新建候选框视图，并更新其序号与文案。 */
    private fun rebuildMultiCodeCandidateBoxes() {
        val container = multiCodeContainer ?: return
        var index = 0
        for (result in multiCodeCandidates) {
            index += 1
            var box = multiCodeBoxes[result.text]
            if (box == null) {
                box = createCandidateBox(index, result.text)
                multiCodeBoxes[result.text] = box
                container.addView(box)
            }
            box.tag = index
            val badge = box.findViewWithTag<TextView>(9001)
            badge?.text = index.toString()
            val caption = box.findViewWithTag<TextView>(9002)
            caption?.text = result.text
            box.contentDescription = "二维码候选 $index"
            box.setOnClickListener {
                val idx = it.tag as? Int ?: 0
                if (idx in 1..multiCodeCandidates.size) {
                    selectMultiCodeResult(multiCodeCandidates[idx - 1])
                }
            }
        }
        layoutMultiCodeCandidateBoxes()
    }

    /** 创建单个候选框：强调色半透明底、2dp 边框、8dp 圆角，内含序号徽标、提示标题与文本摘要。 */
    private fun createCandidateBox(index: Int, text: String): FrameLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        val accentAlpha = (accentColor and 0x00FFFFFF) or 0x29000000
        val box = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 8f * density
                setColor(accentAlpha)
                setStroke(dp(2f), accentColor)
            }
            clipChildren = false
        }
        val badge = TextView(this).apply {
            tag = 9001
            this.text = index.toString()
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accentColor)
            }
            layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.TOP or Gravity.START).apply {
                leftMargin = dp(4f)
                topMargin = dp(4f)
            }
        }
        box.addView(badge)
        val title = TextView(this).apply {
            tag = 9003
            this.text = "点击选择"
            textSize = 11f
            setTextColor(accentColor)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { topMargin = dp(4f); rightMargin = dp(4f) }
        }
        box.addView(title)
        val caption = TextView(this).apply {
            tag = 9002
            this.text = text
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setBackgroundColor(0x99000000.toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(20f),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                leftMargin = dp(4f)
                rightMargin = dp(4f)
                bottomMargin = dp(4f)
            }
        }
        box.addView(caption)
        return box
    }

    /** 主线程：把每个候选四角坐标按等比填充映射到预览区域，同步候选框 Frame。 */
    private fun layoutMultiCodeCandidateBoxes() {
        val container = multiCodeContainer ?: return
        val cw = container.width
        val ch = container.height
        val bw = multiCodeCandidateBufferSize.first
        val bh = multiCodeCandidateBufferSize.second
        if (cw <= 0 || ch <= 0 || bw <= 0 || bh <= 0) return
        val density = resources.displayMetrics.density
        val pad = (8f * density).toInt()
        for (result in multiCodeCandidates) {
            val box = multiCodeBoxes[result.text] ?: continue
            val rect = qcPreviewRectForQuad(
                result.quad, bw, bh, cw, ch, QCScannerScaleType.FILL_CENTER
            )
            if (rect.isEmpty) continue
            val left = (rect.x - pad).toInt().coerceAtLeast(0)
            val top = (rect.y - pad).toInt().coerceAtLeast(0)
            val width = max((10f * density).toInt(), rect.width.toInt() + pad * 2)
            val height = max((10f * density).toInt(), rect.height.toInt() + pad * 2)
            val lp = box.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(width, height)
            lp.width = width
            lp.height = height
            lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = left
            lp.topMargin = top
            box.layoutParams = lp
        }
    }

    /** 覆盖基类布局钩子：随屏幕尺寸变化重排候选框。 */
    override fun layoutCustomOverlays(scanRect: RectF, controlsTop: Int) {
        layoutMultiCodeCandidateBoxes()
    }

    /** 主线程：确认使用某个候选结果并走普通识别成功流程。 */
    fun selectMultiCodeResult(result: QCDetectorResult?) {
        if (result == null || !waitingForManualSelection) return
        var matched: QCDetectorResult? = null
        for (c in multiCodeCandidates) {
            if (c === result) {
                matched = c
                break
            }
            // 业务方可能持有跨帧的旧结果对象：文本与四角坐标一致即视为同一候选。
            if (c.text == result.text) {
                var same = true
                for (i in 0 until 4) {
                    val dx = c.quad.p[i].x - result.quad.p[i].x
                    val dy = c.quad.p[i].y - result.quad.p[i].y
                    if (dx * dx + dy * dy > 25.0) {
                        same = false
                        break
                    }
                }
                if (same) {
                    matched = c
                    break
                }
            }
        }
        if (matched == null) return
        clearMultiCodeCandidates()
        if (!isScanningNow()) return
        deliverResultOnMain(matched)
    }

    /** 主线程：取消手动选择，清空候选框并恢复实时扫描。 */
    fun cancelMultiCodeSelection() {
        clearMultiCodeCandidates()
    }

    /**
     * 主线程：返回某个当前候选在扫描页根视图坐标系中的外接矩形。
     * @param result 当前候选中的某个识别结果。
     * @return 候选外接矩形；不是当前候选或尚无候选时返回空矩形。
     */
    fun rectForMultiCodeCandidate(result: QCDetectorResult?): QCFloatRect {
        if (result == null) return QCFloatRect()
        val container = multiCodeContainer ?: return QCFloatRect()
        for (c in multiCodeCandidates) {
            if (c === result) {
                return qcPreviewRectForQuad(
                    c.quad,
                    multiCodeCandidateBufferSize.first,
                    multiCodeCandidateBufferSize.second,
                    container.width,
                    container.height,
                    QCScannerScaleType.FILL_CENTER
                )
            }
        }
        return QCFloatRect()
    }

    /** 主线程：清空候选、候选框与等待标记，并恢复提示文案。 */
    private fun clearMultiCodeCandidates() {
        clearMultiCodeCandidatesInternal()
        updateHintText(hintText)
    }

    /** 内部清空候选状态（不主动刷新提示文案，供关闭流程安全调用）。 */
    private fun clearMultiCodeCandidatesInternal() {
        waitingForManualSelection = false
        manualMissCount = 0
        multiCodeCandidates.clear()
        val container = multiCodeContainer
        if (container != null) {
            for (box in multiCodeBoxes.values) container.removeView(box)
        }
        multiCodeBoxes.clear()
        multiCodeCandidateTexts = emptyList()
    }
}
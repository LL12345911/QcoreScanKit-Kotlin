/*
 * QCScannerOptions.kt
 * QcoreScanKit-Kotlin
 *
 * 扫描页配置项，对齐 iOS QCScannerViewController.h 的公开属性语义。
 * 覆盖相机实时帧策略、多码选择、连续扫描、取景框样式与权限/相册按钮开关。
 */
package com.qcorescankit.scanner

import com.qcorescankit.core.detector.QCDetectorOptions
import com.qcorescankit.core.detector.QCDetectorEffort

/** 实时相机帧识别策略，与 iOS QCScannerLiveScanMode 对应。 */
enum class QCScannerLiveScanMode(val value: Int) {
    /** 自适应：前 2 帧 Fast，连续失败后升级 Balanced，持续失败按周期尝试 Deep。 */
    AUTO(0),
    /** 实时帧固定 Fast，延迟最低。 */
    FAST(1),
    /** 严格使用 qrOptions 配置（含 effort 与 timeBudgetMs），不自动切换档位。 */
    FIXED(2)
}

/** 同一帧存在多个可解码二维码时的选择策略，与 iOS QCScannerMultiCodeStrategy 对应。 */
enum class QCScannerMultiCodeStrategy(val value: Int) {
    /** 优先离画面中心最近；距离相同时取包围盒面积更大者（默认）。 */
    NEAREST_CENTER(0),
    /** 优先包围盒面积最大；面积相同时取离中心更近者。 */
    LARGEST(1),
    /** 暂停回调并绘制可点击候选框，由用户点击或宿主手动选择。 */
    MANUAL(2)
}

/**
 * 扫描页配置。
 * @param continuousScan 是否连续扫描，默认 false（识别首个结果后停止）。
 * @param continuousScanIntervalMs 连续扫描两次识别间隔（毫秒），默认 1500，<=0 按 1500 处理。
 * @param showsTorchButton 是否显示手电筒按钮，默认 true；设备无闪光灯时自动隐藏。
 * @param showsAlbumButton 是否显示相册按钮，默认 true。
 * @param showsBackButton 是否显示顶部返回按钮，默认 true。
 * @param titleText 顶部标题，默认“扫描二维码”；空字符串隐藏。
 * @param hintText 取景框下方提示文案，默认“将二维码放入框内，即可自动扫描”。
 * @param scanAreaMaxSideDp 取景框最大边长（dp），默认 280。
 * @param scanAreaHorizontalInsetDp 取景框距屏幕左右最小间距（dp），默认 40。
 * @param accentColor 取景框四角与扫描线强调色（ARGB），默认 0xFF22C55E。
 * @param qrOptions QR 检测选项；相册静态图直接使用该配置，实时帧由 liveScanMode 控制。
 * @param liveScanMode 实时相机帧识别策略，默认 AUTO。
 * @param liveFrameTimeBudgetMs Auto/Fast 模式下单帧时间预算（毫秒），默认 150。
 * @param liveDeepFrameTimeBudgetMs Auto 模式 Deep 帧时间预算（毫秒），默认 300。
 * @param multiCodeStrategy 多码结果选择策略，默认 NEAREST_CENTER。
 * @param showsMultiCodeCandidateBoxes 手动选择模式下是否显示内置可点击候选框，默认 true。
 * @param liveROIReuseEnabled Auto 模式下是否启用跨帧候选 ROI 复用与跟踪，默认 true。
 * @param adaptiveFrameSkippingEnabled 上一帧耗时偏高时是否跳过后续相机帧，默认 true。
 * @param thermalThrottlingEnabled 设备发热时是否自动降档/降预算，默认 true。
 * @param albumDecodeTimeBudgetMs 相册选图单次识别时间上限（毫秒），默认 15000，<=0 不限。
 */
data class QCScannerOptions(
    val continuousScan: Boolean = false,
    val continuousScanIntervalMs: Long = 1500L,
    val showsTorchButton: Boolean = true,
    val showsAlbumButton: Boolean = true,
    val showsBackButton: Boolean = true,
    val titleText: String = "扫描二维码",
    val hintText: String = "将二维码放入框内，即可自动扫描",
    val scanAreaMaxSideDp: Int = 280,
    val scanAreaHorizontalInsetDp: Int = 40,
    val accentColor: Int = 0xFF22C55E.toInt(),
    val qrOptions: QCDetectorOptions = QCDetectorOptions(multi = false, maxResults = 1),
    val liveScanMode: QCScannerLiveScanMode = QCScannerLiveScanMode.AUTO,
    val liveFrameTimeBudgetMs: Long = 150L,
    val liveDeepFrameTimeBudgetMs: Long = 300L,
    val multiCodeStrategy: QCScannerMultiCodeStrategy = QCScannerMultiCodeStrategy.NEAREST_CENTER,
    val showsMultiCodeCandidateBoxes: Boolean = true,
    val liveROIReuseEnabled: Boolean = true,
    val adaptiveFrameSkippingEnabled: Boolean = true,
    val thermalThrottlingEnabled: Boolean = true,
    val albumDecodeTimeBudgetMs: Long = 15000L
) {
    /** 连续扫描有效间隔（毫秒）。 */
    val effectiveContinuousIntervalMs: Long
        get() = if (continuousScanIntervalMs > 0) continuousScanIntervalMs else 1500L

    /** Auto/Fast 单帧有效时间预算（毫秒）。 */
    val effectiveFrameBudgetMs: Long
        get() = if (liveFrameTimeBudgetMs > 0) liveFrameTimeBudgetMs else 150L

    /** Auto Deep 帧有效时间预算（毫秒）。 */
    val effectiveDeepBudgetMs: Long
        get() = if (liveDeepFrameTimeBudgetMs > 0) liveDeepFrameTimeBudgetMs else effectiveFrameBudgetMs

    /** 根据实时档位构造单帧检测选项。 */
    fun detectorOptionsFor(effort: QCDetectorEffort, budgetMs: Long): QCDetectorOptions =
        qrOptions.copy(effort = effort, timeBudgetMs = budgetMs.toDouble())
}

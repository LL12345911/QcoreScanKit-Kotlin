/*
 * QCScannerExtras.kt
 * QcoreScanKit-Kotlin
 *
 * 扫描页 Intent 配置与识别结果序列化工具：把 iOS 扫描页的公开属性映射为 Intent extras，
 * 并把各子模块结果对象写入/读出 Intent，供 Activity Result 回调链路在进程内传递。
 */
package com.qcorescankit.scanner

import android.content.Intent
import com.qcorescankit.core.detector.QCDetectorEffort
import com.qcorescankit.core.detector.QCDetectorOptions
import com.qcorescankit.core.detector.QCDetectorResult
import com.qcorescankit.core.geom.QCPoint
import com.qcorescankit.core.geom.QCQuad
import com.qcorescankit.maxicode.QCMaxiCodeMode
import com.qcorescankit.maxicode.QCMaxiCodeQuad
import com.qcorescankit.maxicode.QCMaxiCodeResult
import com.qcorescankit.oned.QC1DBarcodeType
import com.qcorescankit.oned.QC1DResult
import com.qcorescankit.twod.QC2DBarcodeType
import com.qcorescankit.twod.QC2DQuad
import com.qcorescankit.twod.QC2DResult
import com.qcorescankit.watermark.QCWatermarkResult

/** 扫描页 Intent 配置与结果键名常量。 */
object QCScannerExtras {
    const val EXTRA_CONTINUOUS_SCAN = "qc.scanner.continuousScan"
    const val EXTRA_CONTINUOUS_INTERVAL_MS = "qc.scanner.continuousScanIntervalMs"
    const val EXTRA_SHOWS_TORCH = "qc.scanner.showsTorchButton"
    const val EXTRA_SHOWS_ALBUM = "qc.scanner.showsAlbumButton"
    const val EXTRA_SHOWS_BACK = "qc.scanner.showsBackButton"
    const val EXTRA_TITLE_TEXT = "qc.scanner.titleText"
    const val EXTRA_HINT_TEXT = "qc.scanner.hintText"
    const val EXTRA_SCAN_AREA_MAX_SIDE_DP = "qc.scanner.scanAreaMaxSideDp"
    const val EXTRA_SCAN_AREA_HORIZONTAL_INSET_DP = "qc.scanner.scanAreaHorizontalInsetDp"
    const val EXTRA_SCAN_AREA_HEIGHT_DP = "qc.scanner.scanAreaHeightDp"
    const val EXTRA_ACCENT_COLOR = "qc.scanner.accentColor"
    const val EXTRA_BUTTON_BACKGROUND_COLOR = "qc.scanner.buttonBackgroundColor"
    const val EXTRA_BUTTON_TINT_COLOR = "qc.scanner.buttonTintColor"

    const val EXTRA_QR_MULTI = "qc.scanner.qr.multi"
    const val EXTRA_QR_PURE_BARCODE = "qc.scanner.qr.pureBarcode"
    const val EXTRA_QR_MAX_RESULTS = "qc.scanner.qr.maxResults"
    const val EXTRA_QR_RETURN_UNREADABLE = "qc.scanner.qr.returnUnreadableDetections"
    const val EXTRA_QR_EFFORT = "qc.scanner.qr.effort"
    const val EXTRA_QR_TIME_BUDGET_MS = "qc.scanner.qr.timeBudgetMs"
    const val EXTRA_LIVE_SCAN_MODE = "qc.scanner.liveScanMode"
    const val EXTRA_LIVE_FRAME_BUDGET_MS = "qc.scanner.liveFrameTimeBudgetMs"
    const val EXTRA_LIVE_DEEP_FRAME_BUDGET_MS = "qc.scanner.liveDeepFrameTimeBudgetMs"
    const val EXTRA_MULTI_CODE_STRATEGY = "qc.scanner.multiCodeStrategy"
    const val EXTRA_SHOWS_MULTI_CODE_BOXES = "qc.scanner.showsMultiCodeCandidateBoxes"
    const val EXTRA_LIVE_ROI_REUSE = "qc.scanner.liveROIReuseEnabled"
    const val EXTRA_AUTO_ZOOM_RETRY = "qc.scanner.autoZoomRetryEnabled"
    const val EXTRA_ADAPTIVE_FRAME_SKIPPING = "qc.scanner.adaptiveFrameSkippingEnabled"
    const val EXTRA_THERMAL_THROTTLING = "qc.scanner.thermalThrottlingEnabled"
    const val EXTRA_ALBUM_BUDGET_MS = "qc.scanner.albumDecodeTimeBudgetMs"
    const val EXTRA_PREFERRED_FPS = "qc.scanner.preferredFramesPerSecond"
    /** 进程内事件回调标识；写入后扫描页每次识别会通过 QCScannerEvents 实时发布结果并允许宿主回写提示。 */
    const val EXTRA_EVENT_TAG = "qc.scanner.eventTag"

    const val EXTRA_RESULT_TEXT = "qc.result.text"
    const val EXTRA_RESULT_RAW_BYTES = "qc.result.rawBytes"
    const val EXTRA_RESULT_POINTS = "qc.result.points"
    const val EXTRA_RESULT_VERSION = "qc.result.version"
    const val EXTRA_RESULT_EC_LEVEL = "qc.result.ecLevel"
    const val EXTRA_RESULT_ORIENTATION = "qc.result.orientation"
    const val EXTRA_RESULT_DECODED = "qc.result.decoded"
    const val EXTRA_RESULT_SYMBOLOGY = "qc.result.symbology"
    const val EXTRA_RESULT_ADDON_TEXT = "qc.result.addonText"
    const val EXTRA_RESULT_MODE = "qc.result.mode"
    const val EXTRA_RESULT_CORRECTIONS = "qc.result.corrections"
    const val EXTRA_RESULT_POSTAL_CODE = "qc.result.postalCode"
    const val EXTRA_RESULT_COUNTRY_CODE = "qc.result.countryCode"
    const val EXTRA_RESULT_SERVICE_CLASS = "qc.result.serviceClass"
    const val EXTRA_RESULT_VALID = "qc.result.valid"
    const val EXTRA_RESULT_CONFIDENCE = "qc.result.confidence"
    const val EXTRA_RESULT_BLOCK_COUNT = "qc.result.blockCount"
    const val EXTRA_RESULT_CANCELLED = "qc.result.cancelled"
    const val EXTRA_RESULT_KIND = "qc.result.kind"
    const val EXTRA_RESULT_SYMBOLOGY_NAME = "qc.result.symbologyName"

    /**
     * 向 Intent 写入通用扫描页配置（连续扫描、按钮开关、取景框与配色）。
     * @param intent 目标 Intent。
     * @param continuousScan 是否连续扫描。
     * @param continuousScanIntervalMs 连续扫描间隔（毫秒）。
     * @param showsTorchButton 是否显示手电筒按钮。
     * @param showsAlbumButton 是否显示相册按钮。
     * @param showsBackButton 是否显示返回按钮。
     * @param titleText 顶部标题。
     * @param hintText 取景框下方提示文案。
     * @param scanAreaMaxSideDp 取景框最大边长（dp）。
     * @param scanAreaHorizontalInsetDp 取景框距屏幕左右最小间距（dp）。
     * @param scanAreaHeightDp 取景框高度（dp）；0 表示正方形。
     * @param accentColor 强调色（ARGB）。
     * @param buttonBackgroundColor 按钮背景色（ARGB）。
     * @param buttonTintColor 按钮图标/文字颜色（ARGB）。
     */
    @JvmStatic
    fun putCommonConfig(
        intent: Intent,
        continuousScan: Boolean,
        continuousScanIntervalMs: Long,
        showsTorchButton: Boolean,
        showsAlbumButton: Boolean,
        showsBackButton: Boolean,
        titleText: String,
        hintText: String,
        scanAreaMaxSideDp: Int,
        scanAreaHorizontalInsetDp: Int,
        scanAreaHeightDp: Int,
        accentColor: Int,
        buttonBackgroundColor: Int,
        buttonTintColor: Int
    ) {
        intent.putExtra(EXTRA_CONTINUOUS_SCAN, continuousScan)
        intent.putExtra(EXTRA_CONTINUOUS_INTERVAL_MS, continuousScanIntervalMs)
        intent.putExtra(EXTRA_SHOWS_TORCH, showsTorchButton)
        intent.putExtra(EXTRA_SHOWS_ALBUM, showsAlbumButton)
        intent.putExtra(EXTRA_SHOWS_BACK, showsBackButton)
        intent.putExtra(EXTRA_TITLE_TEXT, titleText)
        intent.putExtra(EXTRA_HINT_TEXT, hintText)
        intent.putExtra(EXTRA_SCAN_AREA_MAX_SIDE_DP, scanAreaMaxSideDp)
        intent.putExtra(EXTRA_SCAN_AREA_HORIZONTAL_INSET_DP, scanAreaHorizontalInsetDp)
        intent.putExtra(EXTRA_SCAN_AREA_HEIGHT_DP, scanAreaHeightDp)
        intent.putExtra(EXTRA_ACCENT_COLOR, accentColor)
        intent.putExtra(EXTRA_BUTTON_BACKGROUND_COLOR, buttonBackgroundColor)
        intent.putExtra(EXTRA_BUTTON_TINT_COLOR, buttonTintColor)
    }

    /**
     * 向 Intent 写入二维码扫描页配置（全部 QCScannerOptions 字段）。
     * @param intent 目标 Intent。
     * @param options 扫描页配置。
     */
    @JvmStatic
    fun putQRConfig(intent: Intent, options: QCScannerOptions) {
        putCommonConfig(
            intent = intent,
            continuousScan = options.continuousScan,
            continuousScanIntervalMs = options.continuousScanIntervalMs,
            showsTorchButton = options.showsTorchButton,
            showsAlbumButton = options.showsAlbumButton,
            showsBackButton = options.showsBackButton,
            titleText = options.titleText,
            hintText = options.hintText,
            scanAreaMaxSideDp = options.scanAreaMaxSideDp,
            scanAreaHorizontalInsetDp = options.scanAreaHorizontalInsetDp,
            scanAreaHeightDp = 0,
            accentColor = options.accentColor,
            buttonBackgroundColor = 0x73000000,
            buttonTintColor = 0xFFFFFFFF.toInt()
        )
        intent.putExtra(EXTRA_QR_MULTI, options.qrOptions.multi)
        intent.putExtra(EXTRA_QR_PURE_BARCODE, options.qrOptions.pureBarcode)
        intent.putExtra(EXTRA_QR_MAX_RESULTS, options.qrOptions.maxResults)
        intent.putExtra(EXTRA_QR_RETURN_UNREADABLE, options.qrOptions.returnUnreadableDetections)
        intent.putExtra(EXTRA_QR_EFFORT, options.qrOptions.effort.value)
        intent.putExtra(EXTRA_QR_TIME_BUDGET_MS, options.qrOptions.timeBudgetMs)
        intent.putExtra(EXTRA_LIVE_SCAN_MODE, options.liveScanMode.value)
        intent.putExtra(EXTRA_LIVE_FRAME_BUDGET_MS, options.liveFrameTimeBudgetMs)
        intent.putExtra(EXTRA_LIVE_DEEP_FRAME_BUDGET_MS, options.liveDeepFrameTimeBudgetMs)
        intent.putExtra(EXTRA_MULTI_CODE_STRATEGY, options.multiCodeStrategy.value)
        intent.putExtra(EXTRA_SHOWS_MULTI_CODE_BOXES, options.showsMultiCodeCandidateBoxes)
        intent.putExtra(EXTRA_LIVE_ROI_REUSE, options.liveROIReuseEnabled)
        intent.putExtra(EXTRA_AUTO_ZOOM_RETRY, true)
        intent.putExtra(EXTRA_ADAPTIVE_FRAME_SKIPPING, options.adaptiveFrameSkippingEnabled)
        intent.putExtra(EXTRA_THERMAL_THROTTLING, options.thermalThrottlingEnabled)
        intent.putExtra(EXTRA_ALBUM_BUDGET_MS, options.albumDecodeTimeBudgetMs)
        intent.putExtra(EXTRA_PREFERRED_FPS, 30)
    }

    /**
     * 向扫描页 Intent 写入进程内事件标识，启用连续扫描实时回调。
     * @param intent 目标扫描页 Intent。
     * @param tag 事件标识，配合 QCScannerEvents.begin 使用。
     */
    @JvmStatic
    fun putEventTag(intent: Intent, tag: String) {
        if (tag.isNotEmpty()) intent.putExtra(EXTRA_EVENT_TAG, tag)
    }

    /**
     * 从 Intent 读取二维码扫描页配置；缺失字段回退到 QCScannerOptions 默认值。
     * @param intent 来源 Intent。
     * @return 扫描页配置。
     */
    @JvmStatic
    fun readQRConfig(intent: Intent?): QCScannerOptions {
        val defaults = QCScannerOptions()
        if (intent == null) return defaults
        val qrOptions = defaults.qrOptions.copy(
            multi = intent.getBooleanExtra(EXTRA_QR_MULTI, defaults.qrOptions.multi),
            pureBarcode = intent.getBooleanExtra(EXTRA_QR_PURE_BARCODE, defaults.qrOptions.pureBarcode),
            maxResults = intent.getIntExtra(EXTRA_QR_MAX_RESULTS, defaults.qrOptions.maxResults),
            returnUnreadableDetections = intent.getBooleanExtra(
                EXTRA_QR_RETURN_UNREADABLE, defaults.qrOptions.returnUnreadableDetections
            ),
            effort = QCDetectorEffort.from(intent.getIntExtra(EXTRA_QR_EFFORT, defaults.qrOptions.effort.value)),
            timeBudgetMs = intent.getDoubleExtra(EXTRA_QR_TIME_BUDGET_MS, defaults.qrOptions.timeBudgetMs)
        )
        val liveMode = QCScannerLiveScanMode.entries.getOrElse(
            intent.getIntExtra(EXTRA_LIVE_SCAN_MODE, defaults.liveScanMode.value)
        ) { defaults.liveScanMode }
        val strategy = QCScannerMultiCodeStrategy.entries.getOrElse(
            intent.getIntExtra(EXTRA_MULTI_CODE_STRATEGY, defaults.multiCodeStrategy.value)
        ) { defaults.multiCodeStrategy }
        return QCScannerOptions(
            continuousScan = intent.getBooleanExtra(EXTRA_CONTINUOUS_SCAN, defaults.continuousScan),
            continuousScanIntervalMs = intent.getLongExtra(
                EXTRA_CONTINUOUS_INTERVAL_MS, defaults.continuousScanIntervalMs
            ),
            showsTorchButton = intent.getBooleanExtra(EXTRA_SHOWS_TORCH, defaults.showsTorchButton),
            showsAlbumButton = intent.getBooleanExtra(EXTRA_SHOWS_ALBUM, defaults.showsAlbumButton),
            showsBackButton = intent.getBooleanExtra(EXTRA_SHOWS_BACK, defaults.showsBackButton),
            titleText = intent.getStringExtra(EXTRA_TITLE_TEXT) ?: defaults.titleText,
            hintText = intent.getStringExtra(EXTRA_HINT_TEXT) ?: defaults.hintText,
            scanAreaMaxSideDp = intent.getIntExtra(EXTRA_SCAN_AREA_MAX_SIDE_DP, defaults.scanAreaMaxSideDp),
            scanAreaHorizontalInsetDp = intent.getIntExtra(
                EXTRA_SCAN_AREA_HORIZONTAL_INSET_DP, defaults.scanAreaHorizontalInsetDp
            ),
            accentColor = intent.getIntExtra(EXTRA_ACCENT_COLOR, defaults.accentColor),
            qrOptions = qrOptions,
            liveScanMode = liveMode,
            liveFrameTimeBudgetMs = intent.getLongExtra(EXTRA_LIVE_FRAME_BUDGET_MS, defaults.liveFrameTimeBudgetMs),
            liveDeepFrameTimeBudgetMs = intent.getLongExtra(
                EXTRA_LIVE_DEEP_FRAME_BUDGET_MS, defaults.liveDeepFrameTimeBudgetMs
            ),
            multiCodeStrategy = strategy,
            showsMultiCodeCandidateBoxes = intent.getBooleanExtra(
                EXTRA_SHOWS_MULTI_CODE_BOXES, defaults.showsMultiCodeCandidateBoxes
            ),
            liveROIReuseEnabled = intent.getBooleanExtra(EXTRA_LIVE_ROI_REUSE, defaults.liveROIReuseEnabled),
            adaptiveFrameSkippingEnabled = intent.getBooleanExtra(
                EXTRA_ADAPTIVE_FRAME_SKIPPING, defaults.adaptiveFrameSkippingEnabled
            ),
            thermalThrottlingEnabled = intent.getBooleanExtra(
                EXTRA_THERMAL_THROTTLING, defaults.thermalThrottlingEnabled
            ),
            albumDecodeTimeBudgetMs = intent.getLongExtra(EXTRA_ALBUM_BUDGET_MS, defaults.albumDecodeTimeBudgetMs)
        )
    }

    /** 将四角坐标展开为 [x0,y0,...,x3,y3] 的 8 元素数组。 */
    private fun quadToArray(quad: QCQuad): DoubleArray {
        val out = DoubleArray(8)
        for (i in 0 until 4) {
            out[i * 2] = quad.p[i].x
            out[i * 2 + 1] = quad.p[i].y
        }
        return out
    }

    /** 将 8 元素坐标数组还原为 QCQuad。 */
    private fun arrayToQuad(points: DoubleArray?): QCQuad {
        val arr = points ?: DoubleArray(8)
        if (arr.size < 8) return QCQuad.zero()
        return QCQuad(Array(4) { i -> QCPoint(arr[i * 2], arr[i * 2 + 1]) })
    }

    /**
     * 把二维码识别结果写入 Intent。
     * @param intent 目标 Intent。
     * @param result 识别结果。
     */
    @JvmStatic
    fun putQRResult(intent: Intent, result: QCDetectorResult) {
        intent.putExtra(EXTRA_RESULT_TEXT, result.text)
        intent.putExtra(EXTRA_RESULT_RAW_BYTES, result.rawBytes)
        intent.putExtra(EXTRA_RESULT_POINTS, quadToArray(result.quad))
        intent.putExtra(EXTRA_RESULT_VERSION, result.version)
        intent.putExtra(EXTRA_RESULT_EC_LEVEL, result.ecLevel)
        intent.putExtra(EXTRA_RESULT_ORIENTATION, result.orientation)
        intent.putExtra(EXTRA_RESULT_DECODED, result.decoded)
    }

    /**
     * 从 Intent 读取二维码识别结果。
     * @param intent 结果 Intent，可为 null。
     * @return 二维码结果；不含结果时返回 null。
     */
    @JvmStatic
    fun getQRResult(intent: Intent?): QCDetectorResult? {
        if (intent == null || !intent.hasExtra(EXTRA_RESULT_TEXT)) return null
        return QCDetectorResult(
            text = intent.getStringExtra(EXTRA_RESULT_TEXT) ?: "",
            rawBytes = intent.getByteArrayExtra(EXTRA_RESULT_RAW_BYTES),
            quad = arrayToQuad(intent.getDoubleArrayExtra(EXTRA_RESULT_POINTS)),
            version = intent.getIntExtra(EXTRA_RESULT_VERSION, 0),
            ecLevel = intent.getStringExtra(EXTRA_RESULT_EC_LEVEL) ?: "",
            orientation = intent.getDoubleExtra(EXTRA_RESULT_ORIENTATION, 0.0),
            decoded = intent.getBooleanExtra(EXTRA_RESULT_DECODED, true)
        )
    }

    /**
     * 把一维码识别结果写入 Intent。
     * @param intent 目标 Intent。
     * @param result 识别结果。
     */
    @JvmStatic
    fun putOneDResult(intent: Intent, result: QC1DResult) {
        intent.putExtra(EXTRA_RESULT_TEXT, result.text)
        intent.putExtra(EXTRA_RESULT_RAW_BYTES, result.rawBytes)
        intent.putExtra(EXTRA_RESULT_SYMBOLOGY, result.symbology.value)
        intent.putExtra(EXTRA_RESULT_POINTS, quadToArray(result.quad))
        intent.putExtra(EXTRA_RESULT_ORIENTATION, result.orientation)
        intent.putExtra(EXTRA_RESULT_ADDON_TEXT, result.addonText)
        intent.putExtra(EXTRA_RESULT_DECODED, result.decoded)
    }

    /**
     * 从 Intent 读取一维码识别结果。
     * @param intent 结果 Intent，可为 null。
     * @return 一维码结果；不含结果时返回 null。
     */
    @JvmStatic
    fun getOneDResult(intent: Intent?): QC1DResult? {
        if (intent == null || !intent.hasExtra(EXTRA_RESULT_TEXT)) return null
        return QC1DResult(
            text = intent.getStringExtra(EXTRA_RESULT_TEXT) ?: "",
            rawBytes = intent.getByteArrayExtra(EXTRA_RESULT_RAW_BYTES),
            symbology = QC1DBarcodeType.from(intent.getIntExtra(EXTRA_RESULT_SYMBOLOGY, 0)),
            quad = arrayToQuad(intent.getDoubleArrayExtra(EXTRA_RESULT_POINTS)),
            orientation = intent.getDoubleExtra(EXTRA_RESULT_ORIENTATION, 0.0),
            addonText = intent.getStringExtra(EXTRA_RESULT_ADDON_TEXT),
            decoded = intent.getBooleanExtra(EXTRA_RESULT_DECODED, true)
        )
    }

    /** 把 QC2DResult 的 QC2DQuad 展开为 8 元素数组。 */
    private fun twoDQuadToArray(quad: QC2DQuad): DoubleArray = doubleArrayOf(
        quad.topLeft.x, quad.topLeft.y,
        quad.topRight.x, quad.topRight.y,
        quad.bottomRight.x, quad.bottomRight.y,
        quad.bottomLeft.x, quad.bottomLeft.y
    )

    /**
     * 把矩阵二维码识别结果写入 Intent。
     * @param intent 目标 Intent。
     * @param result 识别结果。
     */
    @JvmStatic
    fun putTwoDResult(intent: Intent, result: QC2DResult) {
        intent.putExtra(EXTRA_RESULT_TEXT, result.text)
        intent.putExtra(EXTRA_RESULT_RAW_BYTES, result.rawBytes)
        intent.putExtra(EXTRA_RESULT_SYMBOLOGY, result.symbology.value)
        intent.putExtra(EXTRA_RESULT_POINTS, twoDQuadToArray(result.quad))
        intent.putExtra(EXTRA_RESULT_ORIENTATION, result.orientation)
        intent.putExtra(EXTRA_RESULT_DECODED, result.decoded)
    }

    /**
     * 从 Intent 读取矩阵二维码识别结果。
     * @param intent 结果 Intent，可为 null。
     * @return 矩阵二维码结果；不含结果时返回 null。
     */
    @JvmStatic
    fun getTwoDResult(intent: Intent?): QC2DResult? {
        if (intent == null || !intent.hasExtra(EXTRA_RESULT_TEXT)) return null
        val pts = intent.getDoubleArrayExtra(EXTRA_RESULT_POINTS) ?: DoubleArray(8)
        fun px(i: Int) = if (pts.size >= 8) pts[i * 2] else 0.0
        fun py(i: Int) = if (pts.size >= 8) pts[i * 2 + 1] else 0.0
        val quad = QC2DQuad(
            QCPoint(px(0), py(0)),
            QCPoint(px(1), py(1)),
            QCPoint(px(2), py(2)),
            QCPoint(px(3), py(3))
        )
        return QC2DResult(
            text = intent.getStringExtra(EXTRA_RESULT_TEXT) ?: "",
            rawBytes = intent.getByteArrayExtra(EXTRA_RESULT_RAW_BYTES),
            symbology = QC2DBarcodeType.from(intent.getIntExtra(EXTRA_RESULT_SYMBOLOGY, 0)),
            quad = quad,
            orientation = intent.getDoubleExtra(EXTRA_RESULT_ORIENTATION, 0.0),
            decoded = intent.getBooleanExtra(EXTRA_RESULT_DECODED, true)
        )
    }

    /** 把 QCMaxiCodeQuad 展开为 8 元素数组。 */
    private fun maxiQuadToArray(quad: QCMaxiCodeQuad): DoubleArray = doubleArrayOf(
        quad.topLeft.x, quad.topLeft.y,
        quad.topRight.x, quad.topRight.y,
        quad.bottomRight.x, quad.bottomRight.y,
        quad.bottomLeft.x, quad.bottomLeft.y
    )

    /**
     * 把 MaxiCode 识别结果写入 Intent。
     * @param intent 目标 Intent。
     * @param result 识别结果。
     */
    @JvmStatic
    fun putMaxiCodeResult(intent: Intent, result: QCMaxiCodeResult) {
        intent.putExtra(EXTRA_RESULT_TEXT, result.text)
        intent.putExtra(EXTRA_RESULT_RAW_BYTES, result.rawBytes)
        intent.putExtra(EXTRA_RESULT_MODE, result.mode.value)
        intent.putExtra(EXTRA_RESULT_POINTS, maxiQuadToArray(result.quad))
        intent.putExtra(EXTRA_RESULT_ORIENTATION, result.orientation)
        intent.putExtra(EXTRA_RESULT_CORRECTIONS, result.corrections)
        intent.putExtra(EXTRA_RESULT_POSTAL_CODE, result.postalCode)
        intent.putExtra(EXTRA_RESULT_COUNTRY_CODE, result.countryCode)
        intent.putExtra(EXTRA_RESULT_SERVICE_CLASS, result.serviceClass)
        intent.putExtra(EXTRA_RESULT_DECODED, result.decoded)
    }

    /**
     * 从 Intent 读取 MaxiCode 识别结果。
     * @param intent 结果 Intent，可为 null。
     * @return MaxiCode 结果；不含结果时返回 null。
     */
    @JvmStatic
    fun getMaxiCodeResult(intent: Intent?): QCMaxiCodeResult? {
        if (intent == null || !intent.hasExtra(EXTRA_RESULT_TEXT)) return null
        val pts = intent.getDoubleArrayExtra(EXTRA_RESULT_POINTS) ?: DoubleArray(8)
        fun px(i: Int) = if (pts.size >= 8) pts[i * 2] else 0.0
        fun py(i: Int) = if (pts.size >= 8) pts[i * 2 + 1] else 0.0
        val quad = QCMaxiCodeQuad(
            QCPoint(px(0), py(0)),
            QCPoint(px(1), py(1)),
            QCPoint(px(2), py(2)),
            QCPoint(px(3), py(3))
        )
        return QCMaxiCodeResult(
            text = intent.getStringExtra(EXTRA_RESULT_TEXT) ?: "",
            rawBytes = intent.getByteArrayExtra(EXTRA_RESULT_RAW_BYTES),
            mode = QCMaxiCodeMode.from(intent.getIntExtra(EXTRA_RESULT_MODE, 0)),
            quad = quad,
            orientation = intent.getDoubleExtra(EXTRA_RESULT_ORIENTATION, 0.0),
            corrections = intent.getIntExtra(EXTRA_RESULT_CORRECTIONS, 0),
            postalCode = intent.getStringExtra(EXTRA_RESULT_POSTAL_CODE),
            countryCode = intent.getIntExtra(EXTRA_RESULT_COUNTRY_CODE, 0),
            serviceClass = intent.getIntExtra(EXTRA_RESULT_SERVICE_CLASS, 0),
            decoded = intent.getBooleanExtra(EXTRA_RESULT_DECODED, true)
        )
    }

    /**
     * 把隐藏水印提取结果写入 Intent。
     * @param intent 目标 Intent。
     * @param result 提取结果。
     */
    @JvmStatic
    fun putWatermarkResult(intent: Intent, result: QCWatermarkResult) {
        intent.putExtra(EXTRA_RESULT_TEXT, result.text)
        intent.putExtra(EXTRA_RESULT_VALID, result.valid)
        intent.putExtra(EXTRA_RESULT_CONFIDENCE, result.confidence)
        intent.putExtra(EXTRA_RESULT_BLOCK_COUNT, result.blockCount)
    }

    /**
     * 从 Intent 读取隐藏水印提取结果。
     * @param intent 结果 Intent，可为 null。
     * @return 水印结果；不含结果时返回 null。
     */
    @JvmStatic
    fun getWatermarkResult(intent: Intent?): QCWatermarkResult? {
        if (intent == null || !intent.hasExtra(EXTRA_RESULT_TEXT)) return null
        return QCWatermarkResult(
            text = intent.getStringExtra(EXTRA_RESULT_TEXT) ?: "",
            valid = intent.getBooleanExtra(EXTRA_RESULT_VALID, true),
            confidence = intent.getDoubleExtra(EXTRA_RESULT_CONFIDENCE, 0.0),
            blockCount = intent.getIntExtra(EXTRA_RESULT_BLOCK_COUNT, 0)
        )
    }

    /**
     * 把混合扫码统一结果写入 Intent（原始子模块结果不跨进程传输，仅保留统一字段）。
     * @param intent 目标 Intent。
     * @param result 统一识别结果。
     */
    @JvmStatic
    fun putMixedResult(intent: Intent, result: QCMixedScanResult) {
        intent.putExtra(EXTRA_RESULT_KIND, result.kind.value)
        intent.putExtra(EXTRA_RESULT_SYMBOLOGY_NAME, result.symbologyName)
        intent.putExtra(EXTRA_RESULT_TEXT, result.text)
        intent.putExtra(EXTRA_RESULT_ADDON_TEXT, result.addonText)
    }

    /**
     * 从 Intent 读取混合扫码统一结果。
     * @param intent 结果 Intent，可为 null。
     * @return 统一结果；不含结果时返回 null。
     */
    @JvmStatic
    fun getMixedResult(intent: Intent?): QCMixedScanResult? {
        if (intent == null || !intent.hasExtra(EXTRA_RESULT_TEXT)) return null
        val kind = QCMixedScanCodeKind.from(intent.getIntExtra(EXTRA_RESULT_KIND, 0))
        return QCMixedScanResult(
            kind = kind,
            symbologyName = intent.getStringExtra(EXTRA_RESULT_SYMBOLOGY_NAME) ?: "",
            text = intent.getStringExtra(EXTRA_RESULT_TEXT) ?: "",
            addonText = intent.getStringExtra(EXTRA_RESULT_ADDON_TEXT)
        )
    }

    /** 标记结果 Intent 为用户取消（无识别结果）。 */
    @JvmStatic
    fun markCancelled(intent: Intent) {
        intent.putExtra(EXTRA_RESULT_CANCELLED, true)
    }
}
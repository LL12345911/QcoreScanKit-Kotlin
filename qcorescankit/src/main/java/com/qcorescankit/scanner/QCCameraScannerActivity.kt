/*
 * QCCameraScannerActivity.kt
 * QcoreScanKit-Kotlin
 *
 * 相机扫码页公共基类：CameraX 预览与 ImageAnalysis 绑定、相机权限引导、手电筒、相册选图解码、
 * 取景框覆盖层与 iOS 风格控件布局、连续扫描节拍、识别结果回传与统一关闭流程。
 * 子类只需实现帧分析、相册解码与结果写入三个钩子，并可按需覆盖布局尺寸与默认文案。
 * 对应 iOS Scanner/QCScannerViewController 及各个码制扫描页共用的生命周期与 UI 逻辑。
 */
package com.qcorescankit.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * 子类相册解码结果：成功时携带全部识别结果，失败时携带提示文案。
 * @param results 识别结果列表；失败为空列表。
 * @param message 失败提示文案；成功可为 null。
 */
data class QCAlbumOutcome<T>(
    val results: List<T> = emptyList(),
    val message: String? = null
) {
    /** 兼容单结果构造：传入 null 等价于空结果列表。 */
    constructor(result: T?, message: String?) : this(listOfNotNull(result), message)
}

/**
 * 相机扫码页公共基类。
 * @param T 扫描结果类型（如 QCQRResult / QC1DResult / QCResult2D / QCMaxiCodeResult）。
 */
abstract class QCCameraScannerActivity<T : Any> : AppCompatActivity() {

    /** 是否启用连续扫描：识别后不关闭页面，间隔指定时间后自动恢复扫描并回调监听器。 */
    protected var continuousScan: Boolean = false

    /** 连续扫描再次开始前的停留时长（毫秒）。 */
    protected var continuousScanIntervalMs: Long = 1200L

    /** 是否显示手电筒按钮（设备无闪光灯时自动隐藏）。 */
    protected var showsTorchButton: Boolean = true

    /** 是否显示相册按钮。 */
    protected var showsAlbumButton: Boolean = true

    /** 是否显示左上角返回按钮。 */
    protected var showsBackButton: Boolean = true

    /** 顶部标题。 */
    protected var titleText: String = "扫描二维码"

    /** 取景框下方提示文案。 */
    protected var hintText: String = "将二维码放入框内，即可自动扫描"

    /** 取景框最大边长（dp）；仅 scanAreaHeightDp == 0 时使用。 */
    protected var scanAreaMaxSideDp: Int = 280

    /** 取景框左右安全边距（dp）。 */
    protected var scanAreaHorizontalInsetDp: Int = 40

    /** 取景框高度（dp）；0 表示正方形取景框。 */
    protected var scanAreaHeightDp: Int = 0

    /** 取景框四角与扫描线强调色（ARGB）。 */
    protected var accentColor: Int = Color.parseColor("#3DD1FF")

    /** 圆形按钮背景色（ARGB）。 */
    protected var buttonBackgroundColor: Int = 0x73000000

    /** 按钮图标与文字颜色（ARGB）。 */
    protected var buttonTintColor: Int = 0xFFFFFFFF.toInt()

    /** 相机分析目标帧率上限，由帧间隔节流实现（等价 iOS preferredFramesPerSecond）。 */
    protected var preferredFramesPerSecond: Int = 30

    /** 进程内事件标识；非空时每次识别通过 QCScannerEvents 实时发布结果并绑定提示回写回调。 */
    private var eventTag: String? = null
    /** 绑定到 QCScannerEvents 的提示回写回调实例，供销毁时精确解绑。 */
    private var hintSink: ((String) -> Unit)? = null

    /** 识别成功回调（主线程，旧接口）；连续扫描模式下会多次触发。 */
    var onResultListener: ((T) -> Unit)? = null

    /**
     * 统一结果回调（主线程），对应 iOS resultsHandler(results, source, event)。
     * 设置后优先于旧 onResultListener；识别成功时 results 非空、event=RESULTS，取消/关闭页面时 results=null、source=CAMERA、event=CANCELLED。
     */
    var onScanResultsListener: ((List<T>?, QCScanResultSource, QCScanCallbackEvent) -> Unit)? = null

    /** 左上角返回键点击回调；未设置时默认关闭页面并返回 RESULT_CANCELED。 */
    var onBackTapHandler: (() -> Unit)? = null

    /** 页面关闭前回调（用户返回或系统返回），可用于清理外部订阅。 */
    var onCloseListener: (() -> Unit)? = null

    /** 根容器，供子类叠加多码候选框等自定义视图。 */
    protected lateinit var rootContainer: FrameLayout

    /** 相机预览视图。 */
    protected lateinit var previewView: PreviewView

    /** 取景框覆盖层。 */
    protected lateinit var overlayView: QCScannerOverlayView

    /** 当前取景框屏幕坐标（相对根容器）；主线程布局时写入，分析线程只读用于 ROI 映射。 */
    @Volatile
    protected var currentScanRect: RectF = RectF()

    /** 预览容器宽高（像素），主线程布局时写入，供分析线程把取景框映射回相机帧坐标。 */
    @Volatile
    protected var previewContainerWidth: Int = 0

    @Volatile
    protected var previewContainerHeight: Int = 0

    /** 当前相机分析帧（摆正后）的宽高（像素），用于结果坐标映射与多码候选框定位。 */
    protected var currentFrameWidth: Int = 0
    protected var currentFrameHeight: Int = 0

    private lateinit var backButton: ImageButton
    private lateinit var titleLabel: TextView
    private lateinit var hintLabel: TextView
    private lateinit var torchButton: ImageButton
    private lateinit var torchLabel: TextView
    private lateinit var albumButton: ImageButton
    private lateinit var albumLabel: TextView
    private lateinit var messageView: LinearLayout
    private lateinit var messageTitleLabel: TextView
    private lateinit var messageBodyLabel: TextView
    private lateinit var messageSettingsButton: TextView
    private lateinit var loadingView: FrameLayout
    private lateinit var loadingLabel: TextView
    private lateinit var toastLabel: TextView

    private val density: Float by lazy { resources.displayMetrics.density }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanning = AtomicBoolean(false)
    private val resultInFlight = AtomicBoolean(false)
    private val finishing = AtomicBoolean(false)
    @Volatile
    private var viewVisible = false
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var cameraStarting = false
    private var cameraBound = false
    private var hasTorchUnit = false
    private var torchOn = false
    private var safeTop = 0
    private var safeBottom = 0
    private var safeLeft = 0
    private var safeRight = 0
    private var framesToSkip = 0
    private var lastAnalyzedNs = 0L
    private var permissionRequestedOnce = false
    private var albumLoading = false

    private lateinit var analysisExecutor: ExecutorService
    private lateinit var ioExecutor: ExecutorService
    private var yScratch = ByteArray(0)
    private var uScratch = ByteArray(0)
    private var vScratch = ByteArray(0)

    private val resumeRunnable = Runnable {
        if (finishing.get() || !viewVisible) return@Runnable
        if (!hasCameraPermission()) return@Runnable
        updateHintText(hintText)
        scanning.set(true)
        overlayView.startScanLineAnimation()
        onScannerResumedFromPause()
    }

    private val hideToastRunnable = Runnable { toastLabel.visibility = View.GONE }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            hideMessage()
            ensureCameraStarted()
        } else {
            showPermissionDeniedMessage()
        }
    }

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri == null) {
            albumLoading = false
            hideLoading()
            resumeScanningAfterAlbum()
        } else {
            handlePickedAlbumUri(uri)
        }
    }

    /** 子类提供默认标题（Intent 未指定时使用）。 */
    protected open val initialTitleText: String get() = "扫描二维码"

    /** 子类提供默认提示文案（Intent 未指定时使用）。 */
    protected open val initialHintText: String get() = "将二维码放入框内，即可自动扫描"

    /** 子类提供默认取景框最大边长（dp）。 */
    protected open val initialScanAreaMaxSideDp: Int get() = 280

    /** 子类提供默认取景框左右边距（dp）。 */
    protected open val initialScanAreaHorizontalInsetDp: Int get() = 40

    /** 子类提供默认取景框高度（dp）；0 表示正方形。 */
    protected open val initialScanAreaHeightDp: Int get() = 0

    /** 子类提供默认强调色。 */
    protected open val initialAccentColor: Int get() = Color.parseColor("#3DD1FF")

    /** 页面创建：读取配置、构建界面、申请权限。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        analysisExecutor = Executors.newSingleThreadExecutor()
        ioExecutor = Executors.newSingleThreadExecutor()

        // 先应用子类默认值，再用 Intent extras 覆盖。
        titleText = initialTitleText
        hintText = initialHintText
        scanAreaMaxSideDp = initialScanAreaMaxSideDp
        scanAreaHorizontalInsetDp = initialScanAreaHorizontalInsetDp
        scanAreaHeightDp = initialScanAreaHeightDp
        accentColor = initialAccentColor
        applyIntentConfig(intent)
        buildViews()
        installBackCallback()
        // 绑定事件标识后，宿主可在不关闭扫描页的情况下实时收到连续扫描结果并回写提示文案。
        eventTag?.let { tag ->
            val sink: (String) -> Unit = { text -> runOnUiThread { updateHintText(text) } }
            hintSink = sink
            QCScannerEvents.bindHintSink(tag, sink)
        }
        onScannerCreated(savedInstanceState)
    }

    /** 读取 Intent 中的公共配置；子类可覆盖读取专属配置并调用 super。 */
    protected open fun applyIntentConfig(intent: Intent?) {
        if (intent == null) return
        continuousScan = intent.getBooleanExtra(QCScannerExtras.EXTRA_CONTINUOUS_SCAN, continuousScan)
        continuousScanIntervalMs = intent.getLongExtra(
            QCScannerExtras.EXTRA_CONTINUOUS_INTERVAL_MS, continuousScanIntervalMs
        )
        showsTorchButton = intent.getBooleanExtra(QCScannerExtras.EXTRA_SHOWS_TORCH, showsTorchButton)
        showsAlbumButton = intent.getBooleanExtra(QCScannerExtras.EXTRA_SHOWS_ALBUM, showsAlbumButton)
        showsBackButton = intent.getBooleanExtra(QCScannerExtras.EXTRA_SHOWS_BACK, showsBackButton)
        titleText = intent.getStringExtra(QCScannerExtras.EXTRA_TITLE_TEXT) ?: titleText
        hintText = intent.getStringExtra(QCScannerExtras.EXTRA_HINT_TEXT) ?: hintText
        scanAreaMaxSideDp = intent.getIntExtra(QCScannerExtras.EXTRA_SCAN_AREA_MAX_SIDE_DP, scanAreaMaxSideDp)
        scanAreaHorizontalInsetDp = intent.getIntExtra(
            QCScannerExtras.EXTRA_SCAN_AREA_HORIZONTAL_INSET_DP, scanAreaHorizontalInsetDp
        )
        scanAreaHeightDp = intent.getIntExtra(QCScannerExtras.EXTRA_SCAN_AREA_HEIGHT_DP, scanAreaHeightDp)
        accentColor = intent.getIntExtra(QCScannerExtras.EXTRA_ACCENT_COLOR, accentColor)
        buttonBackgroundColor = intent.getIntExtra(
            QCScannerExtras.EXTRA_BUTTON_BACKGROUND_COLOR, buttonBackgroundColor
        )
        buttonTintColor = intent.getIntExtra(QCScannerExtras.EXTRA_BUTTON_TINT_COLOR, buttonTintColor)
        preferredFramesPerSecond = intent.getIntExtra(
            QCScannerExtras.EXTRA_PREFERRED_FPS, preferredFramesPerSecond
        ).coerceIn(5, 60)
        eventTag = intent.getStringExtra(QCScannerExtras.EXTRA_EVENT_TAG)?.takeIf { it.isNotEmpty() }
    }

    /** 子类初始化钩子（此时界面已构建，相机权限尚未申请）。 */
    protected open fun onScannerCreated(savedInstanceState: Bundle?) {}

    /** 帧分析：在串行分析线程调用，帧坐标已按预览方向摆正；返回识别结果或 null。 */
    protected abstract fun analyzeFrame(frame: QCYuvFrame): T?

    /** 相册图片解码：在 IO 线程调用，返回结果或失败文案。 */
    protected abstract fun decodeAlbumOnWorker(bitmap: Bitmap): QCAlbumOutcome<T>

    /** 把识别结果写入 Intent extras。 */
    protected abstract fun writeResult(intent: Intent, result: T)

    /** 结果在连续扫描提示中的码制标签（如 QR / EAN-13）。 */
    protected open fun displaySymbol(result: T): String = ""

    /** 结果在连续扫描提示中的文本摘要。 */
    protected open fun displayText(result: T): String = ""

    /** 识别结果即将交付前回调（主线程），用于清理缓存等。 */
    protected open fun onBeforeDeliverResult(result: T) {}

    /** 相册多码结果即将交付前回调（主线程）；默认按首条结果执行单结果清理钩子。 */
    protected open fun onBeforeDeliverAlbumResults(results: List<T>) {
        results.firstOrNull()?.let { onBeforeDeliverResult(it) }
    }

    /** 连续扫描的一段结果展示结束、即将恢复扫描时回调。 */
    protected open fun onScannerResumedFromPause() {}

    /** 页面即将关闭时回调（主线程），用于清理计时器与候选框。 */
    protected open fun onScannerWillClose() {}

    /** 分析器识别到结果后、交付前的拦截钩子（主线程）；返回 false 可接管结果（如弹出多码选择框）。 */
    protected open fun onDecodedResultOnMain(result: T) {
        deliverResultOnMain(result)
    }

    /** 工具栏区域高度（dp），供子类定位候选框与自定义控件时参考。 */
    protected val topBarHeightDp: Float get() = 60f

    // ------------------------------------------------------------------
    // 视图构建与手动布局（对齐 iOS 的 Frame 布局与像素级间距）
    // ------------------------------------------------------------------

    /** 构建全部界面控件：预览、覆盖层、返回/标题/提示、手电筒、相册、权限提示、加载层与 Toast。 */
    private fun buildViews() {
        rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.BLACK)
        }
        setContentView(rootContainer)

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        rootContainer.addView(previewView)

        overlayView = QCScannerOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            accentColor = this@QCCameraScannerActivity.accentColor
        }
        rootContainer.addView(overlayView)

        // 供子类插入自定义层（如多码候选框）的预留顺序：覆盖层之后、控件之前。
        onBeforeControlsAdded()

        backButton = ImageButton(this).apply {
            background = circleBackground(buttonBackgroundColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp(11f).toInt()
            setPadding(pad, pad, pad, pad)
            setImageDrawable(QCScannerResource.qcScannerDrawable(this@QCCameraScannerActivity, "scankit_back"))
            imageTintList = android.content.res.ColorStateList.valueOf(buttonTintColor)
            contentDescription = "返回"
            visibility = if (showsBackButton) View.VISIBLE else View.GONE
            setOnClickListener { handleBackTap() }
        }
        rootContainer.addView(backButton)

        titleLabel = TextView(this).apply {
            text = titleText
            setTextColor(buttonTintColor)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setShadowLayer(dpF(4f), 0f, dpF(1f), 0x99000000.toInt())
        }
        rootContainer.addView(titleLabel)

        hintLabel = TextView(this).apply {
            text = hintText
            setTextColor(buttonTintColor)
            textSize = 15f
            gravity = Gravity.CENTER
            maxLines = 2
            setLineSpacing(0f, 1.1f)
            setShadowLayer(dpF(4f), 0f, dpF(1f), 0x99000000.toInt())
        }
        rootContainer.addView(hintLabel)

        torchButton = ImageButton(this).apply {
            background = circleBackground(buttonBackgroundColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp(12f).toInt()
            setPadding(pad, pad, pad, pad)
            setImageDrawable(QCScannerResource.qcScannerDrawable(this@QCCameraScannerActivity, "light_off"))
            imageTintList = android.content.res.ColorStateList.valueOf(buttonTintColor)
            contentDescription = "手电筒"
            visibility = View.GONE
            setOnClickListener { setTorchEnabled(!torchOn) }
        }
        rootContainer.addView(torchButton)

        torchLabel = TextView(this).apply {
            text = "轻点照亮"
            setTextColor(buttonTintColor)
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 1
            setShadowLayer(dpF(4f), 0f, dpF(1f), 0x99000000.toInt())
            visibility = View.GONE
        }
        rootContainer.addView(torchLabel)

        albumButton = ImageButton(this).apply {
            background = circleBackground(buttonBackgroundColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp(12f).toInt()
            setPadding(pad, pad, pad, pad)
            setImageDrawable(QCScannerResource.qcScannerDrawable(this@QCCameraScannerActivity, "scankit_album"))
            imageTintList = android.content.res.ColorStateList.valueOf(buttonTintColor)
            contentDescription = "相册"
            visibility = if (showsAlbumButton) View.VISIBLE else View.GONE
            setOnClickListener { openAlbumPicker() }
        }
        rootContainer.addView(albumButton)

        albumLabel = TextView(this).apply {
            text = "相册"
            setTextColor(buttonTintColor)
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 1
            setShadowLayer(dpF(4f), 0f, dpF(1f), 0x99000000.toInt())
            visibility = if (showsAlbumButton) View.VISIBLE else View.GONE
        }
        rootContainer.addView(albumLabel)

        // 相机权限提示面板
        messageView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedBackground(0xE61C1C1E.toInt(), 14f)
            val pad = dp(24f).toInt()
            setPadding(pad, pad, pad, pad)
            visibility = View.GONE
        }
        messageTitleLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            text = "需要相机权限"
        }
        messageView.addView(messageTitleLabel)
        messageBodyLabel = TextView(this).apply {
            setTextColor(0xCCFFFFFF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.25f)
            val topPad = dp(12f).toInt()
            setPadding(0, topPad, 0, 0)
            text = "请允许访问相机，用于扫描二维码和条形码。"
        }
        messageView.addView(messageBodyLabel)
        messageSettingsButton = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBackground(0xFF2C7BE5.toInt(), 10f)
            val hPad = dp(20f).toInt()
            val vPad = dp(10f).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            val topMargin = dp(20f).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { this.topMargin = topMargin }
            text = "去系统设置开启"
            setOnClickListener { openAppSettings() }
        }
        messageView.addView(messageSettingsButton)
        rootContainer.addView(messageView)

        // 相册解码加载层
        loadingView = FrameLayout(this).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
        }
        val loadingPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBackground(0xE61C1C1E.toInt(), 14f)
            val hPad = dp(32f).toInt()
            val vPad = dp(22f).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        val progress = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32f).toInt(), dp(32f).toInt())
            isIndeterminate = true
        }
        loadingPanel.addView(progress)
        loadingLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            val topPad = dp(12f).toInt()
            setPadding(0, topPad, 0, 0)
            text = "正在识别图片…"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        loadingPanel.addView(loadingLabel)
        loadingView.addView(loadingPanel)
        rootContainer.addView(loadingView)

        // 轻提示
        toastLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            maxLines = 3
            background = roundedBackground(0xD91C1C1E.toInt(), 12f)
            val hPad = dp(16f).toInt()
            val vPad = dp(10f).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            visibility = View.GONE
        }
        rootContainer.addView(toastLabel)

        // 系统栏安全区：把边缘坐标换算成根容器内可用区域。
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            safeTop = bars.top
            safeBottom = bars.bottom
            safeLeft = bars.left
            safeRight = bars.right
            v.post { layoutControls() }
            insets
        }
        rootContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutControls() }

        onAfterControlsAdded()
    }

    /** 子类在控件层之前插入自定义全屏容器的钩子（如多码候选框容器）。 */
    protected open fun onBeforeControlsAdded() {}

    /** 子类在全部默认控件添加完成后的钩子。 */
    protected open fun onAfterControlsAdded() {}

    /** 将 dp 转为 Float 像素。 */
    private fun dpF(value: Float): Float = value * density

    /** 将 dp 转为 Int 像素。 */
    private fun dp(value: Float): Int = (value * density).toInt()

    /** 生成圆形按钮背景。 */
    private fun circleBackground(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    /** 生成圆角矩形背景。 */
    private fun roundedBackground(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpF(radiusDp)
        setColor(color)
    }

    /** 使用 FrameLayout 外边距把控件精确摆放到根容器坐标 (left, top, width, height)。 */
    private fun place(view: View, left: Int, top: Int, width: Int, height: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(width, height)
        lp.width = width
        lp.height = height
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = left
        lp.topMargin = top
        view.layoutParams = lp
    }

    /** 测量文本控件在给定宽度下的高度。 */
    private fun measureHeight(view: View, width: Int): Int {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(max(1, width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return view.measuredHeight
    }

    /** 重新计算取景框与所有控件的 Frame 布局（对齐 iOS viewDidLayoutSubviews 的尺寸公式）。 */
    protected open fun layoutControls() {
        val w = rootContainer.width
        val h = rootContainer.height
        if (w <= 0 || h <= 0) return
        previewContainerWidth = w
        previewContainerHeight = h
        val safeWidth = max(0, w - safeLeft - safeRight)
        val safeHeight = max(0, h - safeTop - safeBottom)
        if (safeWidth <= 0 || safeHeight <= 0) return

        // ---- 顶部栏 ----
        val compact = isCompactControlLayout
        val topBarTop = safeTop + dp(if (compact) 10f else 8f)
        val topBarHeight = dp(if (compact) 40f else 44f)
        if (showsBackButton) {
            backButton.visibility = View.VISIBLE
            place(backButton, safeLeft + dp(16f), topBarTop, topBarHeight, topBarHeight)
        } else {
            backButton.visibility = View.GONE
        }
        titleLabel.text = titleText
        if (compact) {
            // 紧凑样式（混合扫码）：标题固定宽度居中，左右各预留 72dp 给返回键与对称留白。
            val titleLeft = safeLeft + dp(72f)
            val titleWidth = max(dp(40f), w - safeRight - dp(72f) - titleLeft)
            place(titleLabel, titleLeft, topBarTop, titleWidth, topBarHeight)
        } else {
            val titleLeft = safeLeft + dp(16f) + topBarHeight + dp(8f)
            val titleRight = w - safeRight - dp(16f) - topBarHeight - dp(8f)
            val titleWidth = max(dp(40f), titleRight - titleLeft)
            val titleHeight = measureHeight(titleLabel, titleWidth)
            place(
                titleLabel, titleLeft,
                topBarTop + topBarHeight / 2 - titleHeight / 2,
                titleWidth, titleHeight
            )
        }

        // ---- 取景框 ----
        val scanRect = RectF()
        val insetPx = dp(scanAreaHorizontalInsetDp.toFloat())
        if (scanAreaHeightDp > 0) {
            // 横条/矩形取景框（一维码、矩阵码、MaxiCode、混合扫描）：水平居中，中心位于可用高度 42% 处。
            val scanWidth = min(dp(scanAreaMaxSideDp.toFloat()), max(dp(160f), safeWidth - insetPx * 2))
            val scanHeight = min(dp(scanAreaHeightDp.toFloat()), max(dp(80f), (safeHeight * 0.28f).toInt()))
            val centerY = safeTop + (safeHeight * 0.42f).toInt()
            val left = safeLeft + (safeWidth - scanWidth) / 2
            val top = centerY - scanHeight / 2
            scanRect.set(left.toFloat(), top.toFloat(), (left + scanWidth).toFloat(), (top + scanHeight).toFloat())
        } else {
            // 正方形取景框（标准二维码扫描）：取屏幕短边与最大边长较小值，中心位于可用高度 40% 处。
            val maxSide = min(
                dp(scanAreaMaxSideDp.toFloat()),
                min(safeWidth - insetPx * 2, (safeHeight * 0.52f).toInt())
            )
            var side = if (maxSide < dp(80f)) max(dp(60f), min(safeWidth, safeHeight) - dp(32f)) else maxSide
            if (side < dp(80f)) side = max(dp(60f), min(safeWidth, safeHeight) - dp(32f))
            val left = safeLeft + (safeWidth - side) / 2
            var top = safeTop + ((safeHeight - side) * 0.40f).toInt()
            val minTop = topBarTop + topBarHeight + dp(12f)
            val maxTop = h - safeBottom - dp(112f) - side
            if (maxTop > safeTop + dp(56f) && top > maxTop) top = maxTop
            if (top < minTop) top = minTop
            // 极端小屏下保证取景框仍完整可见，优先级：不压住顶部栏。
            if (top + side > h - safeBottom - dp(8f)) side = max(dp(60f), h - safeBottom - dp(8f) - top)
            scanRect.set(left.toFloat(), top.toFloat(), (left + side).toFloat(), (top + side).toFloat())
        }
        currentScanRect = scanRect
        overlayView.scanRect = scanRect

        // ---- 提示文案 ----
        val controlsTop: Int
        if (compact) {
            // 紧凑样式：提示固定位于取景框下方 18dp，宽 48dp 边距、高 56dp。
            val hintWidth = max(dp(40f), safeWidth - dp(48f))
            val hintHeight = dp(56f)
            val hintTop = scanRect.bottom.toInt() + dp(18f)
            place(hintLabel, safeLeft + dp(24f), hintTop, hintWidth, hintHeight)
            controlsTop = h - safeBottom - dp(24f) - dp(56f)
        } else {
            val hintWidth = min(safeWidth - dp(40f), dp(360f))
            val hintHeight = measureHeight(hintLabel, max(dp(40f), hintWidth))
            controlsTop = h - safeBottom - dp(104f)
            var hintTop = scanRect.bottom.toInt() + dp(18f)
            val hintMaxTop = controlsTop - dp(12f) - hintHeight
            if (hintTop > hintMaxTop) hintTop = hintMaxTop
            if (hintTop < topBarTop + topBarHeight + dp(4f)) hintTop = topBarTop + topBarHeight + dp(4f)
            place(hintLabel, safeLeft + (safeWidth - hintWidth) / 2, hintTop, hintWidth, hintHeight)
        }

        // ---- 底部操作区（手电筒 / 相册）----
        val showTorch = showsTorchButton && hasTorchUnit
        val showAlbum = showsAlbumButton
        torchButton.visibility = if (showTorch) View.VISIBLE else View.GONE
        albumButton.visibility = if (showAlbum) View.VISIBLE else View.GONE
        if (compact) {
            // 紧凑样式：相册按钮左下角、手电筒按钮右下角，56dp 圆形按钮且不显示文字标签。
            torchLabel.visibility = View.GONE
            albumLabel.visibility = View.GONE
            val buttonSize = dp(56f)
            if (showAlbum) place(albumButton, safeLeft + dp(24f), controlsTop, buttonSize, buttonSize)
            if (showTorch) place(torchButton, w - safeRight - dp(24f) - buttonSize, controlsTop, buttonSize, buttonSize)
        } else {
            val buttonSize = dp(52f)
            val labelWidth = dp(84f)
            val labelHeight = dp(18f)
            val labelGap = dp(4f)
            val spacing = dp(64f)
            torchLabel.visibility = if (showTorch) View.VISIBLE else View.GONE
            albumLabel.visibility = if (showAlbum) View.VISIBLE else View.GONE
            when {
                showTorch && showAlbum -> {
                    val centerX = safeLeft + safeWidth / 2
                    place(torchButton, centerX - spacing - buttonSize / 2, controlsTop, buttonSize, buttonSize)
                    place(torchLabel, centerX - spacing - labelWidth / 2, controlsTop + buttonSize + labelGap, labelWidth, labelHeight)
                    place(albumButton, centerX + spacing - buttonSize / 2, controlsTop, buttonSize, buttonSize)
                    place(albumLabel, centerX + spacing - labelWidth / 2, controlsTop + buttonSize + labelGap, labelWidth, labelHeight)
                }
                showTorch -> {
                    val centerX = safeLeft + safeWidth / 2
                    place(torchButton, centerX - buttonSize / 2, controlsTop, buttonSize, buttonSize)
                    place(torchLabel, centerX - labelWidth / 2, controlsTop + buttonSize + labelGap, labelWidth, labelHeight)
                }
                showAlbum -> {
                    val centerX = safeLeft + safeWidth / 2
                    place(albumButton, centerX - buttonSize / 2, controlsTop, buttonSize, buttonSize)
                    place(albumLabel, centerX - labelWidth / 2, controlsTop + buttonSize + labelGap, labelWidth, labelHeight)
                }
            }
        }

        // ---- 权限提示面板 ----
        if (messageView.visibility == View.VISIBLE) {
            val panelWidth = min(safeWidth - dp(64f), dp(320f))
            val panelHeight = measureHeight(messageView, panelWidth)
            place(
                messageView,
                safeLeft + (safeWidth - panelWidth) / 2,
                safeTop + (safeHeight - panelHeight) / 2,
                panelWidth, panelHeight
            )
        }

        // ---- 加载层 ----
        if (loadingView.visibility == View.VISIBLE) {
            place(loadingView, 0, 0, w, h)
        }

        // ---- 轻提示 ----
        if (toastLabel.visibility == View.VISIBLE) {
            val toastWidth = min(safeWidth - dp(48f), dp(320f))
            val toastHeight = measureHeight(toastLabel, toastWidth)
            place(
                toastLabel,
                safeLeft + (safeWidth - toastWidth) / 2,
                h - safeBottom - dp(140f) - toastHeight,
                toastWidth, toastHeight
            )
        }

        layoutCustomOverlays(scanRect, controlsTop)
    }

    /** 子类定位自定义浮层（如多码候选框）的钩子；scanRect 为取景框屏幕坐标。 */
    protected open fun layoutCustomOverlays(scanRect: RectF, controlsTop: Int) {}

    /** 是否使用混合扫码的紧凑控件布局（40dp 返回键、无标签 56dp 角落按钮）。 */
    protected open val isCompactControlLayout: Boolean get() = false

    // ------------------------------------------------------------------
    // 生命周期、权限与相机绑定
    // ------------------------------------------------------------------

    /** 注册系统返回回调：优先交给外部 onBackTapHandler，否则关闭页面。 */
    private fun installBackCallback() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackTap()
            }
        })
    }

    /** 处理左上角返回键或系统返回。 */
    protected open fun handleBackTap() {
        val handler = onBackTapHandler
        if (handler != null) {
            handler.invoke()
        } else {
            closeScanner()
        }
    }

    /** 检查相机权限。 */
    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** 进入前台：恢复扫描并按需发起权限申请。 */
    override fun onResume() {
        super.onResume()
        viewVisible = true
        if (finishing.get()) return
        if (hasCameraPermission()) {
            hideMessage()
            ensureCameraStarted()
        } else {
            if (!permissionRequestedOnce) {
                permissionRequestedOnce = true
                permissionLauncher.launch(Manifest.permission.CAMERA)
            } else {
                showPermissionDeniedMessage()
            }
        }
        onScannerResumed()
    }

    /** 子类 onResume 钩子。 */
    protected open fun onScannerResumed() {}

    /** 切到后台：停止分析、扫描动画与手电筒，移除连续扫描恢复任务。 */
    override fun onPause() {
        viewVisible = false
        scanning.set(false)
        mainHandler.removeCallbacks(resumeRunnable)
        overlayView.stopScanLineAnimation()
        setTorchEnabled(false)
        onScannerPaused()
        super.onPause()
    }

    /** 子类 onPause 钩子。 */
    protected open fun onScannerPaused() {}

    /** 销毁：释放线程池并解绑相机。 */
    override fun onDestroy() {
        eventTag?.let { tag -> QCScannerEvents.unbindHintSink(tag, hintSink) }
        hintSink = null
        mainHandler.removeCallbacksAndMessages(null)
        analysisExecutor.shutdown()
        ioExecutor.shutdown()
        try {
            cameraProvider?.unbindAll()
        } catch (e: Exception) {
            // 忽略解绑异常，页面已销毁。
        }
        super.onDestroy()
    }

    /** 启动相机（幂等）；无权限或正在启动时安全返回。 */
    private fun ensureCameraStarted() {
        if (finishing.get() || isFinishing || isDestroyed) return
        val provider = cameraProvider
        if (provider != null && cameraBound) {
            if (!scanning.get() && !albumLoading) {
                scanning.set(true)
                overlayView.startScanLineAnimation()
            }
            return
        }
        if (cameraStarting) return
        cameraStarting = true
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraStarting = false
            if (isFinishing || isDestroyed) return@addListener
            try {
                val resolved = future.get()
                cameraProvider = resolved
                bindCameraUseCases(resolved)
            } catch (e: Exception) {
                showCameraError("相机启动失败：${e.localizedMessage ?: "未知错误"}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** 绑定 Preview 与 ImageAnalysis 用例并启动扫描；输出 1280×720 YUV 帧并保持只处理最新帧。 */
    private fun bindCameraUseCases(provider: ProcessCameraProvider) {
        val selector = CameraSelector.DEFAULT_BACK_CAMERA
        if (!provider.hasCamera(selector)) {
            showCameraError("当前设备没有可用的后置相机")
            return
        }
        try {
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val resolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1280, 720),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setResolutionSelector(resolutionSelector)
                .build()
            analysis.setAnalyzer(analysisExecutor) { imageProxy -> handleImageProxy(imageProxy) }
            provider.unbindAll()
            val bound = provider.bindToLifecycle(this, selector, preview, analysis)
            camera = bound
            cameraBound = true
            hasTorchUnit = bound.cameraInfo.hasFlashUnit()
            torchOn = false
            updateTorchIcon()
            layoutControls()
            scanning.set(true)
            overlayView.startScanLineAnimation()
            onCameraReady()
        } catch (e: Exception) {
            cameraBound = false
            showCameraError("相机初始化失败：${e.localizedMessage ?: "未知错误"}")
        }
    }

    /** 相机就绪钩子（主线程）。 */
    protected open fun onCameraReady() {}

    /** 权限被拒绝时展示系统设置引导面板。 */
    private fun showPermissionDeniedMessage() {
        scanning.set(false)
        overlayView.stopScanLineAnimation()
        showMessage(
            title = "需要相机权限",
            body = "请允许访问相机，用于扫描二维码和条形码。\n你可以前往系统设置开启相机权限，或使用相册选图识别。",
            showSettings = true
        )
    }

    /** 相机初始化失败提示。 */
    private fun showCameraError(message: String) {
        scanning.set(false)
        overlayView.stopScanLineAnimation()
        showMessage("相机不可用", message, showSettings = false)
    }

    /** 跳转当前应用系统设置页。 */
    private fun openAppSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(intent)
        } catch (e: Exception) {
            showToast("无法打开系统设置，请手动开启相机权限")
        }
    }

    /** 展示权限/相机错误面板。 */
    protected fun showMessage(title: String, body: String, showSettings: Boolean) {
        messageTitleLabel.text = title
        messageBodyLabel.text = body
        messageSettingsButton.visibility = if (showSettings) View.VISIBLE else View.GONE
        messageView.visibility = View.VISIBLE
        layoutControls()
    }

    /** 隐藏权限/相机错误面板。 */
    protected fun hideMessage() {
        if (messageView.visibility == View.VISIBLE) {
            messageView.visibility = View.GONE
            layoutControls()
        }
    }

    // ------------------------------------------------------------------
    // 帧分析调度
    // ------------------------------------------------------------------

    /** 从 ImageProxy 复制 YUV 平面并构造 QCYuvFrame，按帧率节流与跳过计数后交给子类分析。 */
    private fun handleImageProxy(image: ImageProxy) {
        try {
            if (!scanning.get() || finishing.get() || isFinishing || isDestroyed) return
            val nowNs = System.nanoTime()
            val minIntervalNs = if (preferredFramesPerSecond > 0) 1_000_000_000L / preferredFramesPerSecond else 0L
            if (minIntervalNs > 0 && lastAnalyzedNs != 0L && nowNs - lastAnalyzedNs < minIntervalNs) return
            if (framesToSkip > 0) {
                framesToSkip -= 1
                return
            }
            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0) return
            val planes = image.planes
            if (planes.isEmpty()) return
            val yPlane = planes[0]
            val yData = readPlane(yPlane.buffer, 0)
            var uData: ByteArray? = null
            var vData: ByteArray? = null
            var uRow = 0
            var uPix = 0
            var vRow = 0
            var vPix = 0
            if (planes.size >= 3) {
                uData = readPlane(planes[1].buffer, 1)
                uRow = planes[1].rowStride
                uPix = planes[1].pixelStride
                vData = readPlane(planes[2].buffer, 2)
                vRow = planes[2].rowStride
                vPix = planes[2].pixelStride
            }
            val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
            lastAnalyzedNs = nowNs
            val frame = QCYuvFrame(
                width = width,
                height = height,
                yData = yData,
                yRowStride = yPlane.rowStride,
                yPixelStride = yPlane.pixelStride,
                uData = uData,
                uRowStride = uRow,
                uPixelStride = uPix,
                vData = vData,
                vRowStride = vRow,
                vPixelStride = vPix,
                rotationDegrees = rotation,
                videoRange = false
            )
            val result = analyzeFrame(frame)
            if (result != null && scanning.get() && !resultInFlight.getAndSet(true)) {
                mainHandler.post {
                    resultInFlight.set(false)
                    if (!scanning.get() || finishing.get() || isDestroyed) return@post
                    onDecodedResultOnMain(result)
                }
            }
        } catch (e: Throwable) {
            // 单帧异常不应终止后续扫描。
        } finally {
            try {
                image.close()
            } catch (e: Exception) {
                // ImageProxy 已关闭时忽略。
            }
        }
    }

    /** 把 ImageProxy 平面缓冲拷贝到复用数组；slot 0=Y、1=U、2=V，三路各自独立避免同帧覆盖。 */
    private fun readPlane(buffer: ByteBuffer, slot: Int): ByteArray {
        val dup = buffer.duplicate()
        dup.rewind()
        val remaining = dup.remaining()
        var scratch = when (slot) {
            0 -> yScratch
            1 -> uScratch
            else -> vScratch
        }
        if (scratch.size < remaining) {
            scratch = ByteArray(remaining)
        }
        dup.get(scratch, 0, remaining)
        when (slot) {
            0 -> yScratch = scratch
            1 -> uScratch = scratch
            else -> vScratch = scratch
        }
        return scratch
    }

    /** 跳过后续若干帧（子类自适应限帧使用）。 */
    protected fun requestSkipFrames(count: Int) {
        framesToSkip = max(framesToSkip, max(0, count))
    }

    /** 取当前相机帧宽高并缓存（子类在 analyzeFrame 中调用以支持结果坐标映射）。 */
    protected fun updateCurrentFrameSize(frame: QCYuvFrame) {
        val turns = ((frame.rotationDegrees / 90) % 4 + 4) % 4
        if (turns % 2 == 0) {
            currentFrameWidth = frame.width
            currentFrameHeight = frame.height
        } else {
            currentFrameWidth = frame.height
            currentFrameHeight = frame.width
        }
    }

    // ------------------------------------------------------------------
    // 手电筒与相册
    // ------------------------------------------------------------------

    /** 开关手电筒；处理无闪光灯、相机未就绪及底层失败时回滚图标状态。 */
    protected fun setTorchEnabled(enabled: Boolean) {
        val cam = camera
        if (cam == null || !hasTorchUnit) {
            torchOn = false
            updateTorchIcon()
            return
        }
        if (torchOn == enabled) return
        torchOn = enabled
        updateTorchIcon()
        val previous = !enabled
        try {
            val future = cam.cameraControl.enableTorch(enabled)
            future.addListener({
                try {
                    future.get()
                } catch (e: Exception) {
                    // 硬件拒绝切换时回滚按钮状态，避免图标与实际补光不一致。
                    if (torchOn == enabled) {
                        torchOn = previous
                        updateTorchIcon()
                    }
                    return@addListener
                }
                if (enabled && !viewVisible) {
                    mainHandler.post { setTorchEnabled(false) }
                }
            }, ContextCompat.getMainExecutor(this))
        } catch (e: Exception) {
            torchOn = previous
            updateTorchIcon()
        }
    }

    /** 当前手电筒是否开启（供子类查询）。 */
    protected fun isTorchOn(): Boolean = torchOn

    /** 根据 torchOn 更新手电筒按钮图标。 */
    private fun updateTorchIcon() {
        val name = if (torchOn) "light_on" else "light_off"
        val drawable = QCScannerResource.qcScannerDrawable(this, name)
        torchButton.setImageDrawable(drawable)
        torchButton.imageTintList = android.content.res.ColorStateList.valueOf(buttonTintColor)
    }

    /** 打开系统照片选择器（Android Photo Picker，无需存储权限）。 */
    protected fun openAlbumPicker() {
        if (finishing.get() || albumLoading) return
        stopScanningNow()
        try {
            imagePickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        } catch (e: Exception) {
            showToast("无法打开相册")
            resumeScanningAfterAlbum()
        }
    }

    /** 处理选中的相册图片：停止实时分析，IO 线程解码摆正，再交给子类执行相册识别链路。 */
    private fun handlePickedAlbumUri(uri: Uri) {
        stopScanningNow()
        albumLoading = true
        showLoading("正在识别图片…")
        ioExecutor.execute {
            var bitmap: Bitmap? = null
            var outcome: QCAlbumOutcome<T>? = null
            try {
                bitmap = QCScannerAlbumDecoder.decodeUprightBitmap(this, uri, null)
            } catch (e: Throwable) {
                bitmap = null
            }
            if (bitmap == null) {
                outcome = QCAlbumOutcome(null, "无法读取所选图片")
            } else {
                try {
                    outcome = decodeAlbumOnWorker(bitmap)
                } catch (e: Throwable) {
                    outcome = QCAlbumOutcome(null, "图片识别失败")
                } finally {
                    // 解码结果只保留文本与坐标，及时回收大图，避免连续相册识别累积内存压力。
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
            val finalOutcome = outcome ?: QCAlbumOutcome(null, "图片识别失败")
            mainHandler.post {
                albumLoading = false
                hideLoading()
                if (finishing.get() || isDestroyed) return@post
                val results = finalOutcome.results
                if (results.isNotEmpty()) {
                    deliverAlbumResultsOnMain(results)
                } else {
                    showToast(finalOutcome.message ?: "未识别到有效内容")
                    resumeScanningAfterAlbum()
                }
            }
        }
    }

    /** 相册链路结束（取消或失败）后恢复实时扫描。 */
    private fun resumeScanningAfterAlbum() {
        if (finishing.get() || !viewVisible) return
        if (!hasCameraPermission()) return
        if (!cameraBound) {
            ensureCameraStarted()
            return
        }
        if (!scanning.get()) {
            scanning.set(true)
            overlayView.startScanLineAnimation()
        }
    }

    /** 显示加载层。 */
    protected fun showLoading(text: String) {
        loadingLabel.text = text
        loadingView.visibility = View.VISIBLE
        layoutControls()
    }

    /** 隐藏加载层。 */
    protected fun hideLoading() {
        if (loadingView.visibility == View.VISIBLE) {
            loadingView.visibility = View.GONE
        }
    }

    /** 显示底部轻提示并 2.4 秒后自动隐藏。 */
    protected fun showToast(message: String) {
        toastLabel.text = message
        toastLabel.visibility = View.VISIBLE
        layoutControls()
        mainHandler.removeCallbacks(hideToastRunnable)
        mainHandler.postDelayed(hideToastRunnable, 2400L)
    }

    /**
     * 更新取景框下方提示文案（连续扫描结果提示或恢复默认提示）。
     * @param text 新提示文案。
     */
    protected fun updateHintText(text: String) {
        hintLabel.text = text
        layoutControls()
    }

    /** 播放识别成功触感反馈。 */
    protected fun performSuccessHaptic() {
        try {
            rootContainer.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        } catch (e: Exception) {
            // 部分设备无触感马达，忽略。
        }
    }

    // ------------------------------------------------------------------
    // 结果交付与关闭
    // ------------------------------------------------------------------

    /**
     * 在主线程交付识别结果：停止扫描与扫描线，回调监听器；
     * 单次模式写入结果并关闭页面，连续模式提示结果后按间隔自动恢复扫描。
     * @param result 识别结果。
     */
    protected fun deliverResultOnMain(result: T) {
        deliverResultsOnMain(listOf(result), QCScanResultSource.CAMERA)
    }

    /** 主线程：投递相册多码识别结果，统一回调 source=ALBUM。 */
    protected fun deliverAlbumResultsOnMain(results: List<T>) {
        deliverResultsOnMain(results, QCScanResultSource.ALBUM)
    }

    /**
     * 主线程统一结果投递：优先触发 onScanResultsListener（含 source/event），未设置时回退旧 onResultListener；
     * 单次模式写入首个结果并结束页面，连续模式按间隔恢复扫描。
     */
    protected fun deliverResultsOnMain(results: List<T>, source: QCScanResultSource) {
        if (results.isEmpty() || finishing.get()) return
        scanning.set(false)
        overlayView.stopScanLineAnimation()
        resultInFlight.set(false)
        if (source == QCScanResultSource.ALBUM) onBeforeDeliverAlbumResults(results) else onBeforeDeliverResult(results.first())
        val unified = onScanResultsListener
        if (unified != null) {
            unified(results, source, QCScanCallbackEvent.RESULTS)
        } else {
            onResultListener?.invoke(results.first())
        }
        eventTag?.let { tag -> QCScannerEvents.publishResult(tag, results.first()) }
        if (continuousScan) {
            val first = results.first()
            val symbol = displaySymbol(first)
            val text = displayText(first).replace('\n', ' ')
            val prefix = if (symbol.isNotEmpty()) "[$symbol] " else ""
            val summary = if (results.size > 1) {
                "已识别 ${results.size} 个结果，继续扫描…"
            } else {
                val truncated = if (text.length > 60) text.substring(0, 60) + "…" else text
                "已识别 $prefix$truncated，继续扫描…"
            }
            updateHintText(summary)
            mainHandler.removeCallbacks(resumeRunnable)
            mainHandler.postDelayed(resumeRunnable, continuousScanIntervalMs.coerceAtLeast(300L))
        } else {
            finishWithResult(results.first())
        }
    }

    /** 停止扫描（不关闭页面），供子类弹出多码候选选择等场景使用。 */
    protected fun stopScanningNow() {
        scanning.set(false)
        overlayView.stopScanLineAnimation()
    }

    /** 恢复扫描（多码选择取消后调用）。 */
    protected fun resumeScanningNow() {
        if (finishing.get() || !viewVisible) return
        if (!cameraBound) {
            ensureCameraStarted()
            return
        }
        if (!scanning.get()) {
            scanning.set(true)
            overlayView.startScanLineAnimation()
        }
    }

    /** 当前分析线程是否处于扫描状态。 */
    protected fun isScanningNow(): Boolean = scanning.get() && viewVisible && !finishing.get()

    /** 分析线程识别成功后立即置扫描停止标志，避免等待主线程交付期间继续处理后续帧。 */
    protected fun pauseScanningFromWorker() {
        scanning.set(false)
    }

    /** 当前相机最大数字变焦倍率；相机未就绪或无变焦能力时返回 1.0。 */
    protected fun maxZoomRatio(): Double {
        val cam = camera ?: return 1.0
        val state = cam.cameraInfo.zoomState.value ?: return 1.0
        return state.maxZoomRatio.toDouble()
    }

    /** 应用数字变焦倍率，自动钳制到 [1, maxZoomRatio]；失败时静默忽略。 */
    protected fun applyZoomRatio(ratio: Double) {
        val cam = camera ?: return
        val hi = maxZoomRatio().coerceAtLeast(1.0)
        val target = ratio.coerceIn(1.0, hi)
        try {
            cam.cameraControl.setZoomRatio(target.toFloat())
        } catch (e: Exception) {
            // 相机已关闭或设备不支持变焦时忽略。
        }
    }

    /** 写入结果 Intent 并以 RESULT_OK 结束页面。 */
    private fun finishWithResult(result: T) {
        if (!finishing.compareAndSet(false, true)) return
        mainHandler.removeCallbacks(resumeRunnable)
        onScannerWillClose()
        val data = Intent()
        try {
            writeResult(data, result)
        } catch (e: Exception) {
            // 序列化失败时仍返回成功状态，监听器已收到结果。
        }
        setResult(RESULT_OK, data)
        finish()
    }

    /** 关闭页面并返回 RESULT_CANCELED（用户取消）。 */
    protected fun closeScanner() {
        if (!finishing.compareAndSet(false, true)) return
        scanning.set(false)
        mainHandler.removeCallbacks(resumeRunnable)
        overlayView.stopScanLineAnimation()
        setTorchEnabled(false)
        onScannerWillClose()
        // 统一回调的取消事件与 iOS 一致：results=null、source=CAMERA、event=CANCELLED。
        onScanResultsListener?.invoke(null, QCScanResultSource.CAMERA, QCScanCallbackEvent.CANCELLED)
        onCloseListener?.invoke()
        val data = Intent()
        QCScannerExtras.markCancelled(data)
        setResult(RESULT_CANCELED, data)
        finish()
    }
}
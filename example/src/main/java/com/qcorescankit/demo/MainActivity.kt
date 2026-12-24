/*
 * MainActivity.kt
 * QcoreScanKitDemo
 *
 * 示例 Demo 主页面：提供标准二维码、一维码、PDF417 / Data Matrix / Aztec、MaxiCode、混合扫码入口，
 * 相册图片识别（智能 / QR / 一维码 / 矩阵码）、连续扫描实时累计、多码手动选择、自定义扫描页、
 * 生成码图、样本测试与隐藏水印入口，并以结果卡片展示、复制、分享和持久化最近一次结果。
 * 等价移植自 iOS Example/QcoreScanKitDemo/ViewController.m 及 QCDemoResultCardView。
 */
package com.qcorescankit.demo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.detector.QCDetectorEffort
import com.qcorescankit.core.detector.QCDetectorOptions
import com.qcorescankit.core.detector.QCDetectorResult
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.maxicode.QCMaxiCode
import com.qcorescankit.maxicode.QCMaxiCodeResult
import com.qcorescankit.oned.QC1D
import com.qcorescankit.oned.QC1DOptions
import com.qcorescankit.oned.QC1DResult
import com.qcorescankit.scanner.QCMaxiCodeScannerActivity
import com.qcorescankit.scanner.QCMixedScanCodeKind
import com.qcorescankit.scanner.QCMixedScanResult
import com.qcorescankit.scanner.QCMixedScannerActivity
import com.qcorescankit.scanner.QCOneDScannerActivity
import com.qcorescankit.scanner.QCScannerActivity
import com.qcorescankit.scanner.QCScannerAlbumDecoder
import com.qcorescankit.scanner.QCScannerEvents
import com.qcorescankit.scanner.QCScannerExtras
import com.qcorescankit.scanner.QCScannerMultiCodeStrategy
import com.qcorescankit.scanner.QCScannerOptions
import com.qcorescankit.scanner.QCTwoDScannerActivity
import com.qcorescankit.scanner.QCWatermarkActivity
import com.qcorescankit.twod.QC2D
import com.qcorescankit.twod.QC2DOptions
import com.qcorescankit.twod.QC2DResult
import com.qcorescankit.watermark.QCWatermarkResult
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * 示例 Demo 首页。
 */
class MainActivity : AppCompatActivity() {

    companion object {
        /** 连续扫描事件标识，与 QCScannerEvents 配套。 */
        private const val CONTINUOUS_EVENT_TAG = "demo.continuous.scan"
        /** 连续扫描最多保留的结果条数。 */
        private const val MAX_CONTINUOUS_RESULTS = 200
        /** 结果区默认占位文案。 */
        private const val RESULT_PLACEHOLDER = "暂无解码结果\n扫描或选择图片测试后，结果会显示在这里"
        /** 入口卡片高度（dp）。 */
        private const val ENTRY_CARD_HEIGHT_DP = 66f
        /** 同一分组内卡片垂直间距（dp）。 */
        private const val ENTRY_CARD_SPACING_DP = 10f
        /** 两列布局时左右卡片间距（dp）。 */
        private const val TWO_COLUMN_GAP_DP = 12f
        /** 入口卡片切换两列布局的内容宽度阈值（dp）。 */
        private const val TWO_COLUMN_MIN_WIDTH_DP = 520f

        private const val TAG_HERO = "hero"
        private const val TAG_CONTINUOUS = "continuous"
        private const val TAG_SECTION = "section"
        private const val TAG_ENTRY = "entry"
        private const val TAG_RESULT_LABEL = "resultLabel"
        private const val TAG_SUMMARY = "summary"
        private const val TAG_PROGRESS = "progress"
        private const val TAG_MESSAGE = "message"
        private const val TAG_RESULT_CARD = "resultCard"
        private const val TAG_ACTION_COPY = "actionCopy"
        private const val TAG_ACTION_SHARE = "actionShare"
        private const val TAG_ACTION_CLEAR = "actionClear"

        private const val IMAGE_MODE_SMART = "smart"
        private const val IMAGE_MODE_QR = "qr"
        private const val IMAGE_MODE_ONED = "oned"
        private const val IMAGE_MODE_TWOD = "twod"
    }

    /** 等待返回结果的请求类型。 */
    private enum class PendingRequest { NONE, QR, ONED, TWOD, MAXI, MIXED, WATERMARK }

    private val density: Float by lazy { resources.displayMetrics.density }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var safeTop = 0
    private var safeBottom = 0
    private var safeLeft = 0
    private var safeRight = 0

    private lateinit var rootView: FrameLayout
    private lateinit var topBarView: FrameLayout
    private lateinit var topTitleLabel: TextView
    private lateinit var settingsButton: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var contentView: FrameLayout
    private lateinit var floatingButton: TextView
    private lateinit var toastLabel: TextView

    private var pendingRequest = PendingRequest.NONE
    private var pendingImageMode = IMAGE_MODE_SMART

    /** 连续扫描开关状态（不持久化，与 iOS Demo 一致）。 */
    private var continuousScan = false
    private var continuousSwitchView: Switch? = null

    /** 结果区当前数据。 */
    private var resultItems: List<QCDemoResultItem> = emptyList()
    private var resultSummary: String? = null
    private var resultContinuous = false
    private val expandedResultIndices = mutableSetOf<Int>()
    private var resultMessageText = RESULT_PLACEHOLDER
    private var imageDecoding = false

    private var summaryLabelView: TextView? = null
    private var progressView: ProgressBar? = null
    private var copyButtonView: TextView? = null
    private var shareButtonView: TextView? = null
    private var resultMessageView: TextView? = null

    private val scannerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val data = res.data
        val kind = pendingRequest
        pendingRequest = PendingRequest.NONE
        if (continuousScan && kind != PendingRequest.WATERMARK) {
            QCScannerEvents.end(CONTINUOUS_EVENT_TAG)
            finishContinuousSession(kind, data)
        } else {
            handleSingleScannerResult(kind, data)
        }
    }

    private val pickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) decodePickedImage(uri, pendingImageMode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        buildViews()
        restoreResultSession()
        rebuildContent()
    }

    override fun onResume() {
        super.onResume()
        // 从设置页返回后立即按最新开关重建首页入口与悬浮按钮。
        rebuildContent()
        applyFloatingButtonVisibility()
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * density
        setColor(color)
    }

    /** 构建页面骨架：顶部标题栏、滚动内容区、悬浮扫一扫按钮与 Toast 提示。 */
    private fun buildViews() {
        rootView = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.parseColor("#F2F2F7"))
        }
        setContentView(rootView)

        topBarView = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#F2F2F7")) }
        rootView.addView(topBarView)

        topTitleLabel = TextView(this).apply {
            text = "QcoreScanKit Demo"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#000000"))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topBarView.addView(topTitleLabel)

        settingsButton = TextView(this).apply {
            text = "⚙"
            textSize = 20f
            setTextColor(Color.parseColor("#000000"))
            gravity = Gravity.CENTER
            background = rounded(Color.argb(20, 0, 0, 0), 20f)
            contentDescription = "设置"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }
        topBarView.addView(settingsButton)

        val divider = View(this).apply { setBackgroundColor(Color.parseColor("#E5E5EA")) }
        topBarView.addView(divider)
        topBarView.tag = Triple(topTitleLabel, settingsButton, divider)

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            background = rounded(Color.parseColor("#F2F2F7"), 0f)
        }
        rootView.addView(scrollView)

        contentView = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#F2F2F7")) }
        scrollView.addView(contentView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        floatingButton = TextView(this).apply {
            text = "▣"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#007AFF"), 28f)
            elevation = dp(8f).toFloat()
            contentDescription = "扫一扫"
            setOnClickListener { openQRScanner() }
        }
        rootView.addView(floatingButton)

        toastLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(Color.argb(199, 0, 0, 0), 10f)
            visibility = View.GONE
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        }
        rootView.addView(toastLabel)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            safeTop = bars.top
            safeBottom = bars.bottom
            safeLeft = bars.left
            safeRight = bars.right
            rootView.post { layoutChrome() }
            insets
        }
        rootView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutChrome() }
        scrollView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutContent() }
    }

    /** 摆放顶部栏、滚动区、悬浮按钮与 Toast。 */
    private fun layoutChrome() {
        val w = rootView.width
        val h = rootView.height
        if (w <= 0 || h <= 0) return
        val barTop = safeTop
        val barHeight = dp(44f)
        topBarView.layout(0, barTop, w, barTop + barHeight)
        val titleWidth = maxOf(0, w - safeLeft - safeRight - dp(128f))
        topTitleLabel.layout(safeLeft + dp(64f), 0, safeLeft + dp(64f) + titleWidth, barHeight)
        val gearSide = dp(40f)
        settingsButton.layout(w - safeRight - dp(12f) - gearSide, dp(2f), w - safeRight - dp(12f), dp(2f) + gearSide)
        (topBarView.tag as Triple<*, *, *>).third?.let { v ->
            (v as View).layout(0, barHeight - dp(1f), w, barHeight)
        }

        val scrollTop = barTop + barHeight
        val scrollBottom = h - safeBottom
        val lp = scrollView.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        lp.width = w - safeLeft - safeRight
        lp.height = maxOf(scrollBottom - scrollTop, 0)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = safeLeft
        lp.topMargin = scrollTop
        scrollView.layoutParams = lp

        // 悬浮扫一扫按钮固定在右下角安全区上方。
        val floatSide = dp(56f)
        val floatX = w - safeRight - dp(20f) - floatSide
        val floatY = h - safeBottom - dp(24f) - floatSide
        floatingButton.layout(floatX, floatY, floatX + floatSide, floatY + floatSide)
        applyFloatingButtonVisibility()

        // Toast 提示居中显示在底部安全区上方。
        toastLabel.measure(
            View.MeasureSpec.makeMeasureSpec(maxOf(0, w - dp(48f)), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val tw = min(maxOf(toastLabel.measuredWidth, dp(80f)), maxOf(0, w - dp(48f)))
        val th = maxOf(toastLabel.measuredHeight, dp(40f))
        val tx = (w - tw) / 2
        val ty = h - safeBottom - dp(92f) - th
        toastLabel.layout(tx, ty, tx + tw, ty + th)

        layoutContent()
    }

    /** 根据设置更新悬浮扫一扫按钮显隐。 */
    private fun applyFloatingButtonVisibility() {
        val hidden = QCDemoStore.isFloatingScanButtonHidden(this)
        floatingButton.visibility = if (hidden) View.GONE else View.VISIBLE
    }

    /** 构建首页全部内容：Hero、连续扫描开关、入口卡片分组、结果区。 */
    private fun rebuildContent() {
        contentView.removeAllViews()
        summaryLabelView = null
        progressView = null
        copyButtonView = null
        shareButtonView = null
        resultMessageView = null
        continuousSwitchView = null

        val hiddenEntries = QCDemoStore.hiddenEntryIdentifiers(this)

        val hero = QCDemoHeroView(this)
        hero.tag = TAG_HERO
        contentView.addView(hero)

        // 连续扫描开关卡片
        val continuousCard = buildContinuousCard()
        continuousCard.tag = TAG_CONTINUOUS
        contentView.addView(continuousCard)

        // 首页入口分组（按设置过滤隐藏入口，空分组不显示）
        for (section in QCDemoEntryCatalog.homeSections) {
            val visibleEntries = section.entries.filter { !hiddenEntries.contains(it.id) }
            if (visibleEntries.isEmpty()) continue
            val label = makeSectionLabel(section.title)
            label.tag = TAG_SECTION
            contentView.addView(label)
            for (entry in visibleEntries) {
                val card = makeEntryCard(entry)
                card.tag = TAG_ENTRY
                contentView.addView(card)
            }
        }

        // 结果区标题
        val resultLabel = makeSectionLabel("解码结果")
        resultLabel.tag = TAG_RESULT_LABEL
        contentView.addView(resultLabel)

        // 结果摘要（仅多条结果时显示）
        val summary = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#6C6C70"))
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            visibility = if (resultItems.isNotEmpty() && !resultSummary.isNullOrEmpty()) View.VISIBLE else View.GONE
            text = resultSummary.orEmpty()
        }
        summary.tag = TAG_SUMMARY
        contentView.addView(summary)
        summaryLabelView = summary

        // 图片解码加载指示器
        val progress = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = if (imageDecoding) View.VISIBLE else View.GONE
        }
        progress.tag = TAG_PROGRESS
        contentView.addView(progress)
        progressView = progress

        // 结果消息区：无结果、加载中或错误提示时显示
        val message = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#8E8E93"))
            gravity = Gravity.TOP or Gravity.START
            background = rounded(Color.WHITE, 16f)
            val pad = dp(14f)
            setPadding(pad, pad, pad, pad)
            setTextIsSelectable(true)
            text = if (imageDecoding) "正在识别图片，请稍候..." else resultMessageText
            visibility = if (resultItems.isNotEmpty() && !imageDecoding) View.GONE else View.VISIBLE
        }
        message.tag = TAG_MESSAGE
        contentView.addView(message)
        resultMessageView = message

        // 结果卡片
        resultItems.forEachIndexed { index, item ->
            val card = QCDemoResultCardView(this, item)
            card.tag = TAG_RESULT_CARD
            card.setExpanded(expandedResultIndices.contains(index))
            card.onCopy = { target ->
                copyTextToClipboard(target.value)
                showToast("已复制码值")
            }
            card.onOpenLink = { url -> openLink(url) }
            card.onExpansionChange = {
                if (card.expanded) expandedResultIndices.add(index) else expandedResultIndices.remove(index)
                layoutContent()
            }
            contentView.addView(card)
        }

        // 操作按钮：复制全部 / 分享 / 清空
        val hasItems = resultItems.isNotEmpty()
        val copy = makeGrayActionButton("复制解码结果").apply {
            isEnabled = hasItems && !imageDecoding
            alpha = if (isEnabled) 1f else 0.45f
            contentDescription = "复制解码结果"
            setOnClickListener { copyAllResultText() }
        }
        copy.tag = TAG_ACTION_COPY
        contentView.addView(copy)
        copyButtonView = copy

        val share = makeGrayActionButton("分享").apply {
            isEnabled = hasItems && !imageDecoding
            alpha = if (isEnabled) 1f else 0.45f
            contentDescription = "分享解码结果"
            setOnClickListener { shareAllResultText() }
        }
        share.tag = TAG_ACTION_SHARE
        contentView.addView(share)
        shareButtonView = share

        val clear = TextView(this).apply {
            text = "清空"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#007AFF"))
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            contentDescription = "清空解码结果"
            setOnClickListener { clearResult() }
        }
        clear.tag = TAG_ACTION_CLEAR
        contentView.addView(clear)

        scrollView.post { layoutContent() }
    }

    /** 构造连续扫描开关卡片。 */
    private fun buildContinuousCard(): FrameLayout {
        val card = FrameLayout(this).apply {
            background = rounded(Color.WHITE, 16f)
        }
        val title = TextView(this).apply {
            text = "连续扫描"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#000000"))
            maxLines = 1
        }
        val subtitle = TextView(this).apply {
            text = "扫码页持续识别并累计结果，按返回结束本次扫描"
            textSize = 12f
            setTextColor(Color.parseColor("#8E8E93"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val switchView = Switch(this).apply {
            isChecked = continuousScan
            showText = false
            contentDescription = "连续扫描"
            setOnCheckedChangeListener { _, checked ->
                continuousScan = checked
                showToast(if (checked) "连续扫描已开启" else "连续扫描已关闭")
            }
        }
        continuousSwitchView = switchView
        card.addView(title)
        card.addView(subtitle)
        card.addView(switchView)
        card.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val w = v.width
            val h = v.height
            if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
            val switchW = dp(52f)
            val switchX = w - dp(14f) - switchW
            switchView.layout(switchX, (h - dp(36f)) / 2, switchX + switchW, (h + dp(36f)) / 2)
            title.layout(dp(16f), dp(12f), maxOf(dp(16f), switchX - dp(10f)), dp(12f) + dp(21f))
            subtitle.layout(dp(16f), dp(35f), maxOf(dp(16f), switchX - dp(10f)), dp(35f) + dp(17f))
        }
        return card
    }

    /** 创建分组标题。 */
    private fun makeSectionLabel(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#6C6C70"))
        gravity = Gravity.CENTER_VERTICAL
    }

    /** 创建首页入口卡片并绑定点击行为。 */
    private fun makeEntryCard(entry: QCDemoEntryDefinition): QCDemoEntryCardView =
        QCDemoEntryCardView(this, entry).apply {
            setOnClickListener { handleEntryAction(entry.id) }
        }

    /** 创建结果区灰色操作按钮。 */
    private fun makeGrayActionButton(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        background = rounded(Color.parseColor("#8E8E93"), 12f)
    }

    /** 根据入口标识执行对应动作。 */
    private fun handleEntryAction(identifier: String) {
        when (identifier) {
            QCDemoEntryCatalog.ID_SCAN -> openQRScanner()
            QCDemoEntryCatalog.ID_SCAN_ONED -> openOneDScanner()
            QCDemoEntryCatalog.ID_SCAN_TWOD -> openTwoDScanner()
            QCDemoEntryCatalog.ID_SCAN_MAXICODE -> openMaxiCodeScanner()
            QCDemoEntryCatalog.ID_SCAN_MIXED -> openMixedScanner()
            QCDemoEntryCatalog.ID_IMAGE_SMART -> openImagePicker(IMAGE_MODE_SMART)
            QCDemoEntryCatalog.ID_IMAGE_QR -> openImagePicker(IMAGE_MODE_QR)
            QCDemoEntryCatalog.ID_IMAGE_ONED -> openImagePicker(IMAGE_MODE_ONED)
            QCDemoEntryCatalog.ID_IMAGE_TWOD -> openImagePicker(IMAGE_MODE_TWOD)
            QCDemoEntryCatalog.ID_TOOL_GENERATE -> startActivity(Intent(this, GenerateCodeActivity::class.java))
            QCDemoEntryCatalog.ID_TOOL_SAMPLE -> startActivity(Intent(this, SampleTestActivity::class.java))
            QCDemoEntryCatalog.ID_TOOL_WATERMARK -> openWatermarkPage()
            QCDemoEntryCatalog.ID_INTEGRATION_PUSH -> openQRScanner()
            QCDemoEntryCatalog.ID_INTEGRATION_CUSTOM -> openCustomScanner()
            QCDemoEntryCatalog.ID_INTEGRATION_MULTI -> openManualMultiScanner()
        }
    }

    /** 打开标准二维码扫描页（支持连续扫描实时回调）。 */
    private fun openQRScanner() {
        val options = QCScannerOptions(
            continuousScan = continuousScan,
            titleText = "扫描二维码",
            hintText = "将二维码放入框内，即可自动扫描",
            showsTorchButton = true,
            showsAlbumButton = true,
            showsBackButton = true
        )
        launchScanner(QCScannerActivity.createIntent(this, options), PendingRequest.QR)
    }

    /** 打开一维码扫描页。 */
    private fun openOneDScanner() {
        val intent = QCOneDScannerActivity.createIntent(this, continuousScan = continuousScan)
        launchScanner(intent, PendingRequest.ONED)
    }

    /** 打开矩阵二维码扫描页。 */
    private fun openTwoDScanner() {
        val intent = QCTwoDScannerActivity.createIntent(this, continuousScan = continuousScan)
        launchScanner(intent, PendingRequest.TWOD)
    }

    /** 打开 MaxiCode 扫描页。 */
    private fun openMaxiCodeScanner() {
        val intent = QCMaxiCodeScannerActivity.createIntent(this, continuousScan = continuousScan)
        launchScanner(intent, PendingRequest.MAXI)
    }

    /** 打开混合扫码页。 */
    private fun openMixedScanner() {
        val intent = QCMixedScannerActivity.createIntent(this, continuousScan = continuousScan)
        launchScanner(intent, PendingRequest.MIXED)
    }

    /** 打开自定义扫描页（继承 QCScannerActivity，保留自定义文案与主题）。 */
    private fun openCustomScanner() {
        val intent = Intent(this, CustomScannerActivity::class.java)
        if (continuousScan) {
            intent.putExtra(QCScannerExtras.EXTRA_CONTINUOUS_SCAN, true)
        }
        launchScanner(intent, PendingRequest.QR, supportsContinuous = true)
    }

    /** 打开手动多码选择扫描页：同屏多码时不自动回调，由用户点击候选框或列表选择。 */
    private fun openManualMultiScanner() {
        val options = QCScannerOptions(
            continuousScan = continuousScan,
            titleText = "多码手动选择",
            hintText = "点击取景框中的候选码，或点击下方列表选择",
            qrOptions = QCDetectorOptions(multi = true, maxResults = 8),
            multiCodeStrategy = QCScannerMultiCodeStrategy.MANUAL,
            showsMultiCodeCandidateBoxes = true
        )
        launchScanner(QCScannerActivity.createIntent(this, options), PendingRequest.QR)
    }

    /** 打开隐藏水印页。 */
    private fun openWatermarkPage() {
        pendingRequest = PendingRequest.WATERMARK
        scannerLauncher.launch(QCWatermarkActivity.createIntent(this))
    }

    /**
     * 启动扫描页：连续扫描开关开启时登记进程内事件回调，扫描页不关闭即可实时收到每次结果。
     * @param intent 扫描页 Intent。
     * @param request 请求类型，用于解析结果。
     * @param supportsContinuous 是否支持连续扫描事件回调。
     */
    private fun launchScanner(intent: Intent, request: PendingRequest, supportsContinuous: Boolean = true) {
        pendingRequest = request
        if (continuousScan && supportsContinuous) {
            QCScannerEvents.begin(CONTINUOUS_EVENT_TAG) { _, raw ->
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val item = itemFromRaw(request, raw)
                    if (item != null) {
                        appendContinuousResult(item)
                        QCScannerEvents.publishHint(CONTINUOUS_EVENT_TAG, "已扫描 ${resultItems.size} 个，继续扫描…")
                    }
                }
            }
            QCScannerExtras.putEventTag(intent, CONTINUOUS_EVENT_TAG)
        }
        scannerLauncher.launch(intent)
    }

    /** 将扫描页返回的原始结果对象转为结果条目。 */
    private fun itemFromRaw(request: PendingRequest, raw: Any?): QCDemoResultItem? = when (raw) {
        is QCDetectorResult -> itemFromQR(raw, sourceForRequest(request))
        is QC1DResult -> itemFromOneD(raw, sourceForRequest(request))
        is QC2DResult -> itemFromTwoD(raw, sourceForRequest(request))
        is QCMaxiCodeResult -> itemFromMaxi(raw, sourceForRequest(request))
        is QCMixedScanResult -> itemFromMixed(raw)
        is QCWatermarkResult -> itemFromWatermark(raw)
        else -> null
    }

    /** 根据请求类型返回默认来源说明。 */
    private fun sourceForRequest(request: PendingRequest): String = when (request) {
        PendingRequest.QR -> "二维码扫描"
        PendingRequest.ONED -> "一维码扫描"
        PendingRequest.TWOD -> "二维码扫描"
        PendingRequest.MAXI -> "MaxiCode 扫描"
        PendingRequest.MIXED -> "混合扫码"
        PendingRequest.WATERMARK -> "水印提取"
        PendingRequest.NONE -> "扫码"
    }

    /** 连续扫描结束：保留已累计结果并更新摘要；无结果时给出取消提示。 */
    private fun finishContinuousSession(kind: PendingRequest, data: Intent?) {
        if (resultItems.isEmpty()) {
            showResultMessage("已取消扫描。")
            return
        }
        resultContinuous = true
        resultSummary = "连续扫描已累计 ${resultItems.size} 条结果（按返回结束）"
        resultMessageText = RESULT_PLACEHOLDER
        persistResultSession()
        rebuildContent()
    }

    /** 处理非连续扫描返回结果；取消时显示「已取消扫描。」。 */
    private fun handleSingleScannerResult(kind: PendingRequest, data: Intent?) {
        if (kind == PendingRequest.WATERMARK) {
            val wm = QCWatermarkActivity.parseResult(data)
            if (wm == null) {
                showResultMessage("已取消扫描。")
            } else {
                showResultItems(listOf(itemFromWatermark(wm)), "水印提取完成", false)
            }
            return
        }
        val raw: Any? = when (kind) {
            PendingRequest.QR -> QCScannerActivity.parseResult(data)
            PendingRequest.ONED -> QCOneDScannerActivity.parseResult(data)
            PendingRequest.TWOD -> QCTwoDScannerActivity.parseResult(data)
            PendingRequest.MAXI -> QCMaxiCodeScannerActivity.parseResult(data)
            PendingRequest.MIXED -> QCMixedScannerActivity.parseResult(data)
            else -> null
        }
        if (raw == null) {
            showResultMessage("已取消扫描。")
            return
        }
        val item = itemFromRaw(kind, raw)
        if (item == null) {
            showResultMessage("识别结果解析失败。")
            return
        }
        showResultItems(listOf(item), "扫码识别完成 · ${item.symbology}", false)
    }

    /** 追加一条连续扫描结果：按码类 + 码值去重并限制总条数，实时持久化。 */
    private fun appendContinuousResult(item: QCDemoResultItem) {
        if (item.value.isEmpty()) return
        val exists = resultItems.any { it.value == item.value && it.symbology == item.symbology }
        if (exists) return
        val newList = resultItems.toMutableList()
        if (newList.size >= MAX_CONTINUOUS_RESULTS) newList.removeAt(0)
        newList.add(item)
        resultItems = newList
        resultContinuous = true
        resultSummary = "连续扫描中 · 已累计 ${resultItems.size} 条结果"
        resultMessageText = RESULT_PLACEHOLDER
        persistResultSession()
        rebuildContent()
    }

    /** 展示多条结果卡片与摘要。 */
    private fun showResultItems(items: List<QCDemoResultItem>, summary: String?, continuous: Boolean) {
        resultItems = items
        resultSummary = summary
        resultContinuous = continuous
        resultMessageText = RESULT_PLACEHOLDER
        imageDecoding = false
        expandedResultIndices.clear()
        persistResultSession()
        rebuildContent()
        scrollView.post {
            val target = contentView.findViewWithTag<View>(TAG_RESULT_LABEL)
            if (target != null) scrollView.smoothScrollTo(0, maxOf(target.top - dp(12f), 0))
        }
    }

    /** 展示纯文本结果消息并清空结果卡片。 */
    private fun showResultMessage(text: String) {
        resultItems = emptyList()
        resultSummary = null
        resultContinuous = false
        resultMessageText = text
        imageDecoding = false
        expandedResultIndices.clear()
        QCDemoStore.clearResultSession(this)
        rebuildContent()
    }

    /** 启动页面时恢复上次结果会话。 */
    private fun restoreResultSession() {
        val session = QCDemoStore.restoreResultSession(this) ?: return
        resultItems = session.items
        resultSummary = session.summary.takeIf { it.isNotEmpty() }
        resultContinuous = session.continuous
        resultMessageText = RESULT_PLACEHOLDER
    }

    /** 持久化当前结果会话。 */
    private fun persistResultSession() {
        if (resultItems.isEmpty()) {
            QCDemoStore.clearResultSession(this)
        } else {
            QCDemoStore.saveResultSession(this, resultItems, resultSummary, resultContinuous)
        }
    }

    /** 打开相册选择器并记录图片测试模式。 */
    private fun openImagePicker(mode: String) {
        pendingImageMode = mode
        try {
            pickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (e: Exception) {
            showToast("无法打开相册")
        }
    }

    /** 进入图片识别加载态。 */
    private fun beginImageDecoding() {
        imageDecoding = true
        resultItems = emptyList()
        resultSummary = null
        expandedResultIndices.clear()
        rebuildContent()
    }

    /** 在后台线程解码相册选中图片，按模式选择对应引擎。 */
    private fun decodePickedImage(uri: Uri, mode: String) {
        beginImageDecoding()
        ioExecutor.execute {
            val bitmap = try {
                QCScannerAlbumDecoder.decodeUprightBitmap(this, uri, null)
            } catch (e: Throwable) {
                null
            }
            if (bitmap == null) {
                val prefix = when (mode) {
                    IMAGE_MODE_SMART -> "智能识别"
                    IMAGE_MODE_QR -> "QR 测试"
                    IMAGE_MODE_ONED -> "一维码测试"
                    else -> "二维码测试"
                }
                mainHandler.post { if (!isDestroyed) showResultMessage("$prefix：无法解析图片。") }
                return@execute
            }
            val gray = try {
                QCScannerAlbumDecoder.bitmapToGray(bitmap)
            } catch (e: Throwable) {
                null
            }
            if (gray == null || gray.isEmpty) {
                mainHandler.post { if (!isDestroyed) showResultMessage("无法解析图片。") }
                return@execute
            }
            when (mode) {
                IMAGE_MODE_SMART -> decodeSmartImage(gray)
                IMAGE_MODE_QR -> decodeQRImage(gray)
                IMAGE_MODE_ONED -> decodeOneDImage(gray)
                IMAGE_MODE_TWOD -> decodeTwoDImage(gray)
            }
        }
    }

    /**
     * 智能识别：按 QR → TwoD / MaxiCode → OneD 的优先级依次尝试。
     * QR 命中即采用；否则二维引擎（PDF417 / Data Matrix / Aztec、MaxiCode）任一命中采用二维结果；
     * 全部未命中才采用一维码结果（一维码引擎在二维图上可能产生非空误检文本）。
     */
    private fun decodeSmartImage(gray: QCGrayImage) {
        val begin = System.nanoTime()
        var lastError: String? = null
        val qrItems = mutableListOf<QCDemoResultItem>()
        try {
            val opts = QCDetectorOptions(multi = true, maxResults = 8)
            for (it in QCQR.decodeAllGray(gray, opts)) {
                if (it.text.isNotEmpty()) qrItems.add(itemFromQR(it, "智能识别"))
            }
        } catch (e: Throwable) {
            lastError = e.message ?: e.javaClass.simpleName
        }
        val adopted = mutableListOf<QCDemoResultItem>()
        val engineNames = mutableListOf<String>()
        if (qrItems.isNotEmpty()) {
            adopted.addAll(qrItems)
            engineNames.add("QR Code")
        } else {
            val twoDItems = mutableListOf<QCDemoResultItem>()
            try {
                val opts = QC2DOptions(multi = true, maxResults = 8)
                for (it in QC2D.decodeAllGray(gray, opts)) {
                    if (it.text.isNotEmpty()) twoDItems.add(itemFromTwoD(it, "智能识别"))
                }
            } catch (e: Throwable) {
                lastError = e.message ?: e.javaClass.simpleName
            }
            val maxiItems = mutableListOf<QCDemoResultItem>()
            try {
                val maxi = QCMaxiCode.decodeGray(gray)
                if (maxi.text.isNotEmpty()) maxiItems.add(itemFromMaxi(maxi, "智能识别"))
            } catch (e: Throwable) {
                lastError = e.message ?: e.javaClass.simpleName
            }
            if (twoDItems.isNotEmpty() || maxiItems.isNotEmpty()) {
                if (twoDItems.isNotEmpty()) {
                    adopted.addAll(twoDItems)
                    engineNames.add("PDF417 / Data Matrix / Aztec")
                }
                if (maxiItems.isNotEmpty()) {
                    adopted.addAll(maxiItems)
                    engineNames.add("MaxiCode")
                }
            } else {
                val oneDItems = mutableListOf<QCDemoResultItem>()
                try {
                    val opts = QC1DOptions(multi = true, maxResults = 8)
                    for (it in QC1D.decodeAllGray(gray, opts)) {
                        if (it.text.isNotEmpty()) oneDItems.add(itemFromOneD(it, "智能识别"))
                    }
                } catch (e: Throwable) {
                    lastError = e.message ?: e.javaClass.simpleName
                }
                if (oneDItems.isNotEmpty()) {
                    adopted.addAll(oneDItems)
                    engineNames.add("一维码")
                }
            }
        }
        val elapsedMs = (System.nanoTime() - begin) / 1_000_000.0
        mainHandler.post {
            if (isDestroyed) return@post
            imageDecoding = false
            if (adopted.isEmpty()) {
                showResultMessage(
                    "智能识别完成（耗时 ${"%.1f".format(elapsedMs)} ms），未识别到任何支持的码类：${lastError ?: "未知原因"}"
                )
            } else {
                val summary = "智能识别完成（耗时 ${"%.1f".format(elapsedMs)} ms）· 命中引擎：${engineNames.joinToString("、")} · 共 ${adopted.size} 个结果"
                showResultItems(adopted, summary, false)
            }
        }
    }

    /** QR 图片识别：多码 + Deep 增强 + 15 秒时间预算。 */
    private fun decodeQRImage(gray: QCGrayImage) {
        val begin = System.nanoTime()
        var error: String? = null
        val items = mutableListOf<QCDemoResultItem>()
        try {
            val opts = QCDetectorOptions(
                multi = true,
                maxResults = 8,
                effort = QCDetectorEffort.DEEP,
                timeBudgetMs = 15000.0
            )
            for (it in QCQR.decodeAllGray(gray, opts)) {
                if (it.text.isNotEmpty()) items.add(itemFromQR(it, "QR 图片识别"))
            }
        } catch (e: Throwable) {
            error = e.message ?: e.javaClass.simpleName
        }
        val elapsedMs = (System.nanoTime() - begin) / 1_000_000.0
        mainHandler.post {
            if (isDestroyed) return@post
            imageDecoding = false
            if (items.isEmpty()) {
                showResultMessage("QR 识别完成（耗时 ${"%.1f".format(elapsedMs)} ms），未识别到 QR Code：${error ?: "未知原因"}")
            } else {
                showResultItems(items, "QR 识别完成（耗时 ${"%.1f".format(elapsedMs)} ms）· 共 ${items.size} 个结果", false)
            }
        }
    }

    /** 一维码图片识别。 */
    private fun decodeOneDImage(gray: QCGrayImage) {
        val begin = System.nanoTime()
        var error: String? = null
        val items = mutableListOf<QCDemoResultItem>()
        try {
            val opts = QC1DOptions(multi = true, maxResults = 8)
            for (it in QC1D.decodeAllGray(gray, opts)) {
                if (it.text.isNotEmpty()) items.add(itemFromOneD(it, "一维码图片识别"))
            }
        } catch (e: Throwable) {
            error = e.message ?: e.javaClass.simpleName
        }
        val elapsedMs = (System.nanoTime() - begin) / 1_000_000.0
        mainHandler.post {
            if (isDestroyed) return@post
            imageDecoding = false
            if (items.isEmpty()) {
                showResultMessage("一维码识别完成（耗时 ${"%.1f".format(elapsedMs)} ms），未识别到一维码：${error ?: "未知原因"}")
            } else {
                showResultItems(items, "一维码识别完成（耗时 ${"%.1f".format(elapsedMs)} ms）· 共 ${items.size} 个结果", false)
            }
        }
    }

    /** 矩阵二维码图片识别。 */
    private fun decodeTwoDImage(gray: QCGrayImage) {
        val begin = System.nanoTime()
        var error: String? = null
        val items = mutableListOf<QCDemoResultItem>()
        try {
            val opts = QC2DOptions(multi = true, maxResults = 8)
            for (it in QC2D.decodeAllGray(gray, opts)) {
                if (it.text.isNotEmpty()) items.add(itemFromTwoD(it, "PDF417 / Data Matrix / Aztec 图片识别"))
            }
        } catch (e: Throwable) {
            error = e.message ?: e.javaClass.simpleName
        }
        val elapsedMs = (System.nanoTime() - begin) / 1_000_000.0
        mainHandler.post {
            if (isDestroyed) return@post
            imageDecoding = false
            if (items.isEmpty()) {
                showResultMessage("二维码识别完成（耗时 ${"%.1f".format(elapsedMs)} ms），未识别到 PDF417 / Data Matrix / Aztec：${error ?: "未知原因"}")
            } else {
                showResultItems(items, "PDF417 / Data Matrix / Aztec 识别完成（耗时 ${"%.1f".format(elapsedMs)} ms）· 共 ${items.size} 个结果", false)
            }
        }
    }

    /** 构造 QR 结果条目（版本、纠错、方向与四角点技术详情）。 */
    private fun itemFromQR(result: QCDetectorResult, source: String): QCDemoResultItem {
        val details = mutableListOf<String>()
        details.add("版本：${if (result.version > 0) result.version.toString() else "未知"}")
        details.add("纠错：${result.ecLevel.ifEmpty { "未知" }}")
        details.add("方向：${"%.1f".format(result.orientation)}°")
        for (i in 0 until 4) {
            val p = result.pointAtIndex(i)
            details.add("角点 ${pointLabel(i)}：(${"%.1f".format(p.x)}, ${"%.1f".format(p.y)})")
        }
        return QCDemoResultItem(result.text, "QR Code", source, details)
    }

    /** 构造一维码结果条目（识别值与附加码合并展示）。 */
    private fun itemFromOneD(result: QC1DResult, source: String): QCDemoResultItem {
        val value = if (!result.addonText.isNullOrEmpty()) "${result.text}  附加码：${result.addonText}" else result.text
        val details = mutableListOf<String>()
        details.add("码制：${result.symbology.label}")
        details.add("方向：${"%.1f".format(result.orientation)}°")
        for (i in 0 until 4) {
            val p = result.pointAtIndex(i)
            details.add("角点 ${pointLabel(i)}：(${"%.1f".format(p.x)}, ${"%.1f".format(p.y)})")
        }
        return QCDemoResultItem(value, result.symbology.label, source, details)
    }

    /** 构造矩阵二维码结果条目。 */
    private fun itemFromTwoD(result: QC2DResult, source: String): QCDemoResultItem {
        val details = mutableListOf<String>()
        details.add("码制：${result.symbology.label}")
        details.add("方向：${"%.1f".format(result.orientation)}°")
        for (i in 0 until 4) {
            val p = result.pointAtIndex(i)
            details.add("角点 ${pointLabel(i)}：(${"%.1f".format(p.x)}, ${"%.1f".format(p.y)})")
        }
        return QCDemoResultItem(result.text, result.symbology.label, source, details)
    }

    /** 构造 MaxiCode 结果条目。 */
    private fun itemFromMaxi(result: QCMaxiCodeResult, source: String): QCDemoResultItem {
        val details = mutableListOf<String>()
        details.add("模式：${result.mode.name}")
        details.add("方向：${"%.1f".format(result.orientation)}°")
        details.add("纠错码字：${result.corrections}")
        if (!result.postalCode.isNullOrEmpty()) details.add("邮编：${result.postalCode}")
        return QCDemoResultItem(result.text, "MaxiCode", source, details)
    }

    /** 构造混合扫码结果条目，若底层原始结果可用则追加详细技术信息。 */
    private fun itemFromMixed(result: QCMixedScanResult): QCDemoResultItem {
        val details = mutableListOf<String>()
        details.add("码类枚举：${result.kind.name}")
        details.add("识别名称：${result.symbologyName}")
        if (!result.addonText.isNullOrEmpty()) details.add("附加码：${result.addonText}")
        when (val raw = result.rawResult) {
            is QCDetectorResult -> {
                details.add("版本：${if (raw.version > 0) raw.version.toString() else "未知"}")
                details.add("纠错：${raw.ecLevel.ifEmpty { "未知" }}")
                details.add("方向：${"%.1f".format(raw.orientation)}°")
            }
            is QC1DResult -> {
                details.add("码制：${raw.symbology.label}")
                details.add("方向：${"%.1f".format(raw.orientation)}°")
            }
            is QC2DResult -> {
                details.add("码制：${raw.symbology.label}")
                details.add("方向：${"%.1f".format(raw.orientation)}°")
            }
            is QCMaxiCodeResult -> {
                details.add("模式：${raw.mode.name}")
                details.add("纠错码字：${raw.corrections}")
            }
            is QCWatermarkResult -> {
                details.add("置信度：${"%.2f".format(raw.confidence)}")
                details.add("参与分块：${raw.blockCount}")
            }
        }
        val value = if (result.kind == QCMixedScanCodeKind.ONE_D && !result.addonText.isNullOrEmpty()) {
            "${result.text}  附加码：${result.addonText}"
        } else result.text
        return QCDemoResultItem(value, result.symbologyName, "混合扫码", details)
    }

    /** 构造隐藏水印结果条目。 */
    private fun itemFromWatermark(result: QCWatermarkResult): QCDemoResultItem {
        val details = listOf(
            "置信度：${"%.2f".format(result.confidence)}",
            "参与分块：${result.blockCount}",
            "有效标记：${result.valid}"
        )
        return QCDemoResultItem(result.text, "水印码", "水印提取", details)
    }

    /** 角点序号转标签：0=TL, 1=TR, 2=BR, 3=BL。 */
    private fun pointLabel(index: Int): String = when (index) {
        0 -> "TL"
        1 -> "TR"
        2 -> "BR"
        3 -> "BL"
        else -> "P$index"
    }

    /** 拼接全部结果的可复制 / 可分享文本。 */
    private fun formatAllResultsForSharing(): String {
        return resultItems.joinToString("\n\n") { item ->
            val sourceLine = if (!item.source.isNullOrEmpty()) "\n来源：${item.source}" else ""
            "【${item.symbology}】\n${item.value}$sourceLine"
        }
    }

    /** 复制全部解码结果并提示。 */
    private fun copyAllResultText() {
        if (resultItems.isEmpty()) return
        copyTextToClipboard(formatAllResultsForSharing())
        showToast("已复制全部解码结果")
    }

    /** 分享全部解码结果文本。 */
    private fun shareAllResultText() {
        if (resultItems.isEmpty()) return
        val text = formatAllResultsForSharing()
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(Intent.createChooser(intent, "分享解码结果"))
        } catch (e: Exception) {
            showToast("分享失败")
        }
    }

    /** 清空结果区与持久化会话。 */
    private fun clearResult() {
        QCDemoStore.clearResultSession(this)
        resultItems = emptyList()
        resultSummary = null
        resultContinuous = false
        resultMessageText = RESULT_PLACEHOLDER
        imageDecoding = false
        expandedResultIndices.clear()
        rebuildContent()
        showToast("已清空解码结果")
    }

    /** 写入系统剪贴板。 */
    private fun copyTextToClipboard(text: String) {
        val manager = ContextCompat.getSystemService(this, ClipboardManager::class.java)
        manager?.setPrimaryClip(ClipData.newPlainText("QcoreScanKit", text))
    }

    /** 打开结果卡片中的 http / https 链接。 */
    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            showToast("无法打开链接")
        }
    }

    /** 显示底部 Toast 提示，自动在 1.8 秒后隐藏。 */
    private fun showToast(message: String) {
        toastLabel.text = message
        toastLabel.visibility = View.VISIBLE
        layoutChrome()
        mainHandler.removeCallbacks(hideToastRunnable)
        mainHandler.postDelayed(hideToastRunnable, 1800L)
    }

    private val hideToastRunnable = Runnable { toastLabel.visibility = View.GONE }

    /** 按内容区宽度手动摆放全部子控件，支持入口卡片两列布局。 */
    private fun layoutContent() {
        val width = contentView.width.takeIf { it > 0 } ?: scrollView.width
        if (width <= 0 || contentView.childCount == 0) return
        val (left, contentWidth) = QCDemoLayout.contentMetrics(width, 0, 0, dp(20f), density)
        val twoColumn = contentWidth >= dp(TWO_COLUMN_MIN_WIDTH_DP)
        var y = dp(12f)
        var i = 0
        var resultCardIndex = 0
        var actionRowTop = -1
        while (i < contentView.childCount) {
            val child = contentView.getChildAt(i)
            val tag = child.tag as? String
            if (child.visibility == View.GONE) {
                i++
                continue
            }
            when (tag) {
                TAG_HERO -> {
                    if (child is QCDemoHeroView) {
                        val h = child.preferredHeight(contentWidth)
                        place(child, left, y, contentWidth, h)
                        y += h + dp(16f)
                    }
                }
                TAG_CONTINUOUS -> {
                    place(child, left, y, contentWidth, dp(68f))
                    y += dp(68f) + dp(16f)
                }
                TAG_SECTION -> {
                    place(child, left + dp(4f), y, contentWidth - dp(8f), dp(20f))
                    y += dp(20f) + dp(8f)
                }
                TAG_ENTRY -> {
                    if (twoColumn && i + 1 < contentView.childCount &&
                        (contentView.getChildAt(i + 1).tag as? String) == TAG_ENTRY &&
                        contentView.getChildAt(i + 1).visibility == View.VISIBLE
                    ) {
                        val gap = dp(TWO_COLUMN_GAP_DP)
                        val cardW = (contentWidth - gap) / 2
                        val next = contentView.getChildAt(i + 1)
                        place(child, left, y, cardW, dp(ENTRY_CARD_HEIGHT_DP))
                        place(next, left + cardW + gap, y, cardW, dp(ENTRY_CARD_HEIGHT_DP))
                        y += dp(ENTRY_CARD_HEIGHT_DP) + dp(ENTRY_CARD_SPACING_DP)
                        i += 2
                        continue
                    } else {
                        place(child, left, y, contentWidth, dp(ENTRY_CARD_HEIGHT_DP))
                        y += dp(ENTRY_CARD_HEIGHT_DP) + dp(ENTRY_CARD_SPACING_DP)
                    }
                }
                TAG_RESULT_LABEL -> {
                    y += dp(14f)
                    place(child, left + dp(4f), y, contentWidth - dp(8f), dp(20f))
                    y += dp(20f) + dp(10f)
                }
                TAG_SUMMARY -> {
                    val measured = measureTextHeight(child as TextView, contentWidth - dp(8f))
                    val h = min(measured, dp(84f))
                    place(child, left + dp(4f), y, contentWidth - dp(8f), h)
                    y += h + dp(10f)
                }
                TAG_PROGRESS -> {
                    val side = dp(28f)
                    place(child, left + (contentWidth - side) / 2, y, side, side)
                    y += side + dp(10f)
                }
                TAG_MESSAGE -> {
                    val textView = child as TextView
                    val measured = measureTextHeight(textView, contentWidth - dp(28f)) + dp(28f)
                    val h = maxOf(dp(96f), min(measured, dp(320f)))
                    place(child, left, y, contentWidth, h)
                    y += h + dp(12f)
                }
                TAG_RESULT_CARD -> {
                    if (child is QCDemoResultCardView) {
                        val expanded = expandedResultIndices.contains(resultCardIndex)
                        val h = QCDemoResultCardView.heightFor(this, child.item, contentWidth, expanded)
                        place(child, left, y, contentWidth, h)
                        y += h + dp(10f)
                    }
                    resultCardIndex++
                }
                TAG_ACTION_COPY -> {
                    val gap = dp(10f)
                    val clearW = dp(56f)
                    val btnW = maxOf(0, (contentWidth - gap * 2 - clearW) / 2)
                    actionRowTop = y
                    place(child, left, y, btnW, dp(44f))
                }
                TAG_ACTION_SHARE -> {
                    val gap = dp(10f)
                    val clearW = dp(56f)
                    val btnW = maxOf(0, (contentWidth - gap * 2 - clearW) / 2)
                    place(child, left + btnW + gap, if (actionRowTop >= 0) actionRowTop else y, btnW, dp(44f))
                }
                TAG_ACTION_CLEAR -> {
                    val clearW = dp(56f)
                    val rowTop = if (actionRowTop >= 0) actionRowTop else y
                    place(child, left + contentWidth - clearW, rowTop, clearW, dp(44f))
                    y = rowTop + dp(44f) + dp(10f)
                }
            }
            i++
        }
        y += dp(96f) + safeBottom
        val lp = contentView.layoutParams as FrameLayout.LayoutParams
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT
        lp.height = maxOf(y, scrollView.height)
        contentView.layoutParams = lp
    }

    /** 使用 FrameLayout 外边距摆放控件。 */
    private fun place(view: View, left: Int, top: Int, width: Int, height: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(width, height)
        lp.width = maxOf(width, 0)
        lp.height = maxOf(height, 0)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = left
        lp.topMargin = top
        view.layoutParams = lp
    }

    /** 测量 TextView 在指定宽度下所需高度。 */
    private fun measureTextHeight(view: TextView, width: Int): Int {
        val spec = View.MeasureSpec.makeMeasureSpec(maxOf(width, 0), View.MeasureSpec.AT_MOST)
        view.measure(spec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return view.measuredHeight
    }

    override fun onDestroy() {
        QCScannerEvents.end(CONTINUOUS_EVENT_TAG)
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdown()
        super.onDestroy()
    }
}

/** 首页 Hero 渐变卡片。 */
private class QCDemoHeroView(context: android.content.Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val iconBackgroundView = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 15f * density
            setColor(Color.argb(46, 255, 255, 255))
            setStroke((1f * density).toInt(), Color.argb(64, 255, 255, 255))
        }
    }
    private val iconView = TextView(context).apply {
        text = "▣"
        setTextColor(Color.WHITE)
        textSize = 24f
        gravity = Gravity.CENTER
    }
    private val brandLabel = TextView(context).apply {
        text = "QcoreScanKit"
        setTextColor(Color.WHITE)
        textSize = 24f
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subtitleLabel = TextView(context).apply {
        text = "全码类识别引擎"
        setTextColor(Color.argb(242, 255, 255, 255))
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
    }
    private val capabilityLabel = TextView(context).apply {
        text = "支持码类（12 类）：QR、EAN-13、UPC-A、Code 128、Code 39、ITF / ITF-14、Codabar、PDF417、Data Matrix、Aztec、MaxiCode、水印码"
        setTextColor(Color.argb(209, 255, 255, 255))
        textSize = 10.5f
        maxLines = 4
    }

    init {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
            Color.parseColor("#5856D6"), Color.parseColor("#007AFF")
        )).apply { cornerRadius = 22f * density }
        clipToOutline = true
        addView(iconBackgroundView)
        iconBackgroundView.addView(iconView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(brandLabel)
        addView(subtitleLabel)
        addView(capabilityLabel)
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    /** 计算 Hero 卡片所需高度。 */
    fun preferredHeight(availableWidth: Int): Int {
        val textWidth = maxOf(0, availableWidth - dp(20f + 54f + 16f + 20f))
        capabilityLabel.measure(
            MeasureSpec.makeMeasureSpec(textWidth, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        return maxOf(dp(132f), dp(16f + 30f + 4f + 20f + 6f + 16f) + capabilityLabel.measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        val iconSide = dp(54f)
        iconBackgroundView.layout(dp(20f), (h - iconSide) / 2, dp(20f) + iconSide, (h - iconSide) / 2 + iconSide)
        iconView.layout(0, 0, iconSide, iconSide)
        val textX = dp(20f) + iconSide + dp(16f)
        val textWidth = maxOf(0, w - textX - dp(20f))
        val blockHeight = dp(30f + 4f + 20f + 6f) + capabilityLabel.measuredHeight
        val y = maxOf(dp(16f), (h - blockHeight) / 2)
        brandLabel.layout(textX, y, textX + textWidth, y + dp(30f))
        subtitleLabel.layout(textX, y + dp(34f), textX + textWidth, y + dp(54f))
        capabilityLabel.layout(textX, y + dp(60f), textX + textWidth, y + dp(60f) + capabilityLabel.measuredHeight)
    }
}

/** 首页入口卡片按钮：图标、标题、副标题与右侧箭头，纯手动布局。 */
private class QCDemoEntryCardView(
    context: android.content.Context,
    entry: QCDemoEntryDefinition
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val iconBackgroundView = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(Color.argb(33, Color.red(entry.accent), Color.green(entry.accent), Color.blue(entry.accent)))
        }
    }
    private val iconView = TextView(context).apply {
        text = entry.icon
        setTextColor(entry.accent)
        textSize = 18f
        gravity = Gravity.CENTER
    }
    private val titleLabel = TextView(context).apply {
        text = entry.title
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#000000"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subtitleLabel = TextView(context).apply {
        text = entry.subtitle
        textSize = 12f
        setTextColor(Color.parseColor("#8E8E93"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val chevronView = TextView(context).apply {
        text = "›"
        textSize = 22f
        setTextColor(Color.parseColor("#C7C7CC"))
        gravity = Gravity.CENTER
    }

    init {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * density
            setColor(Color.WHITE)
        }
        elevation = 2f * density
        contentDescription = "${entry.title}，${entry.subtitle}"
        isClickable = true
        isFocusable = true
        addView(iconBackgroundView)
        iconBackgroundView.addView(iconView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(titleLabel)
        addView(subtitleLabel)
        addView(chevronView)
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        val iconSide = dp(40f)
        val iconTop = (h - iconSide) / 2
        iconBackgroundView.layout(dp(14f), iconTop, dp(14f) + iconSide, iconTop + iconSide)
        iconView.layout(0, 0, iconSide, iconSide)
        val chevronW = dp(18f)
        val chevronX = w - dp(12f) - chevronW
        chevronView.layout(chevronX, (h - dp(28f)) / 2, chevronX + chevronW, (h - dp(28f)) / 2 + dp(28f))
        val textX = dp(14f) + iconSide + dp(13f)
        val textWidth = maxOf(0, chevronX - dp(8f) - textX)
        titleLabel.layout(textX, dp(12f), textX + textWidth, dp(12f) + dp(22f))
        subtitleLabel.layout(textX, dp(34f), textX + textWidth, dp(34f) + dp(18f))
    }
}
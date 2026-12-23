/*
 * MainActivity.kt
 * QcoreScanKitDemo
 *
 * 示例 Demo 主页面：提供标准二维码 / 一维码 / 矩阵二维码 / MaxiCode / 混合扫码入口、相册图片解码测试、
 * 生成码图与隐藏水印工具页入口、连续扫描结果累计与复制功能。
 * 等价移植自 iOS Example/QcoreScanKitDemo/ViewController.m。
 */
package com.qcorescankit.demo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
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
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.scanner.QCScannerActivity
import com.qcorescankit.scanner.QCScannerAlbumDecoder
import com.qcorescankit.maxicode.QCMaxiCode
import com.qcorescankit.oned.QC1D
import com.qcorescankit.scanner.QCMaxiCodeScannerActivity
import com.qcorescankit.scanner.QCMixedScanCodeKind
import com.qcorescankit.scanner.QCMixedScannerActivity
import com.qcorescankit.scanner.QCOneDScannerActivity
import com.qcorescankit.scanner.QCTwoDScannerActivity
import com.qcorescankit.scanner.QCWatermarkActivity
import com.qcorescankit.twod.QC2D
import com.qcorescankit.watermark.QCWatermark
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * 示例首页：演示标准扫描页面与核心二维码解码 API。
 */
class MainActivity : AppCompatActivity() {

    companion object {
        /** 连续扫描示例最多保留的不重复结果数量，避免长时间扫描导致结果列表无限增长。 */
        private const val MAX_CONTINUOUS_RESULTS = 200
        /** 首页入口卡片的固定高度（dp）。 */
        private const val CARD_HEIGHT_DP = 66f
        /** 同一分组内入口卡片垂直间距（dp）。 */
        private const val CARD_SPACING_DP = 10f
        /** 分组之间的垂直间距（dp）。 */
        private const val SECTION_SPACING_DP = 24f
        /** 分组标题与首张卡片之间的间距（dp）。 */
        private const val SECTION_HEADER_SPACING_DP = 10f

        /** 相册图片测试模式。 */
        private const val IMAGE_MODE_SMART = "smart"
        private const val IMAGE_MODE_QR = "qr"
        private const val IMAGE_MODE_ONED = "oned"
        private const val IMAGE_MODE_TWOD = "twod"
    }

    /** 等待返回结果的请求类型。 */
    private enum class PendingRequest { NONE, QR, ONED, TWOD, MAXI, MIXED, WATERMARK, GENERATE }

    /** 首页入口描述。 */
    private data class Entry(
        val id: String,
        val title: String,
        val subtitle: String,
        val icon: String,
        val accent: Int,
        val action: () -> Unit
    )

    private val density: Float by lazy { resources.displayMetrics.density }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var safeTop = 0
    private var safeBottom = 0
    private var safeLeft = 0
    private var safeRight = 0

    private lateinit var rootView: FrameLayout
    private lateinit var scrollView: ScrollView
    private lateinit var contentView: FrameLayout
    private lateinit var floatingButton: TextView
    private lateinit var resultTitleLabel: TextView
    private lateinit var resultBodyLabel: TextView
    private lateinit var copyButton: TextView
    private lateinit var clearButton: TextView
    private lateinit var statusLabel: TextView

    private var pendingRequest = PendingRequest.NONE
    private var pendingImageMode = IMAGE_MODE_SMART
    private var continuousActive = false
    private val continuousResults = mutableListOf<String>()
    private var currentResultText = ""
    private var allEntries: List<Entry> = emptyList()

    private val scannerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val data = res.data
        val kind = pendingRequest
        pendingRequest = PendingRequest.NONE
        handleScannerResult(kind, data)
    }

    private val pickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) decodePickedImage(uri, pendingImageMode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        allEntries = buildEntries()
        buildViews()
        renderEntries()
    }

    /** 将 dp 转为像素（Int）。 */
    private fun dp(value: Float): Int = (value * density).toInt()

    /** 生成圆角背景。 */
    private fun rounded(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * density
        setColor(color)
    }

    /** 构造首页全部入口卡片。 */
    private fun buildEntries(): List<Entry> = listOf(
        Entry("scan.qr", "标准二维码扫描", "实时识别、相册识别、连续扫描与手动多码", "▣", Color.parseColor("#007AFF")) {
            openScanner(QCScannerActivity.createIntent(this), PendingRequest.QR)
        },
        Entry("scan.oned", "一维码扫描", "EAN-13 / UPC-A / Code 128 / Code 39 / ITF / Codabar", "▤", Color.parseColor("#34C759")) {
            openScanner(QCOneDScannerActivity.createIntent(this), PendingRequest.ONED)
        },
        Entry("scan.twod", "矩阵二维码扫描", "PDF417 / Data Matrix / Aztec", "▥", Color.parseColor("#FF9500")) {
            openScanner(QCTwoDScannerActivity.createIntent(this), PendingRequest.TWOD)
        },
        Entry("scan.maxicode", "MaxiCode 扫描", "0° / 180° 自动识别，支持自动变焦重试", "◎", Color.parseColor("#AF52DE")) {
            openScanner(QCMaxiCodeScannerActivity.createIntent(this), PendingRequest.MAXI)
        },
        Entry("scan.mixed", "混合扫码", "单页识别 QR / 一维码 / 矩阵码 / MaxiCode / 水印", "✦", Color.parseColor("#5856D6")) {
            openScanner(QCMixedScannerActivity.createIntent(this), PendingRequest.MIXED)
        },
        Entry("scan.continuous", "连续扫描（标准页）", "连续累计多条结果，最多保留 200 条", "↻", Color.parseColor("#FF2D55")) {
            startContinuousScan()
        },
        Entry("image.smart", "智能图片识别", "相册选图，自动尝试全部码类与水印", "▧", Color.parseColor("#007AFF")) {
            openImagePicker(IMAGE_MODE_SMART)
        },
        Entry("image.qr", "QR 图片识别", "相册选图并执行 QR Deep 解码", "▣", Color.parseColor("#34C759")) {
            openImagePicker(IMAGE_MODE_QR)
        },
        Entry("image.oned", "一维码图片识别", "相册选图并解码一维码", "▤", Color.parseColor("#FF9500")) {
            openImagePicker(IMAGE_MODE_ONED)
        },
        Entry("image.twod", "矩阵二维码图片识别", "相册选图并解码 PDF417 / Data Matrix / Aztec", "▥", Color.parseColor("#AF52DE")) {
            openImagePicker(IMAGE_MODE_TWOD)
        },
        Entry("tool.generate", "生成码图", "选择 12 类码制生成图片、保存、分享与识别验证", "✚", Color.parseColor("#5856D6")) {
            openScanner(Intent(this, GenerateCodeActivity::class.java), PendingRequest.GENERATE)
        },
        Entry("tool.watermark", "隐藏水印", "相册提取隐藏水印，或输入文本生成 600×600 水印图", "❖", Color.parseColor("#00C7BE")) {
            openScanner(QCWatermarkActivity.createIntent(this), PendingRequest.WATERMARK)
        },
        Entry("integration.push", "Push 方式打开扫描页", "演示 startActivity 接收结果的标准接入方式", "→", Color.parseColor("#007AFF")) {
            openScanner(QCScannerActivity.createIntent(this), PendingRequest.QR)
        },
        Entry("integration.custom", "自定义扫描页", "继承 QCScannerActivity 定制主题色、文案、返回确认与叠加控件", "◈", Color.parseColor("#34C759")) {
            openScanner(Intent(this, CustomScannerActivity::class.java), PendingRequest.QR)
        }
    )

    /** 构建页面控件（纯 Frame 手动布局，不使用 XML 布局）。 */
    private fun buildViews() {
        rootView = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.parseColor("#F2F2F7"))
        }
        setContentView(rootView)

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_ALWAYS
        }
        rootView.addView(
            scrollView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        contentView = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F2F2F7"))
        }
        scrollView.addView(
            contentView,
            ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        floatingButton = TextView(this).apply {
            text = "▣  扫一扫"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#007AFF"), 26f)
            elevation = dp(8f).toFloat()
            setOnClickListener { openScanner(QCScannerActivity.createIntent(this@MainActivity), PendingRequest.QR) }
        }
        rootView.addView(floatingButton)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            safeTop = bars.top
            safeBottom = bars.bottom
            safeLeft = bars.left
            safeRight = bars.right
            v.post { layoutAll() }
            insets
        }
        scrollView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutAll() }
    }

    /** 根据可见入口重建全部内容子控件。 */
    private fun renderEntries() {
        contentView.removeAllViews()

        val hero = DemoHeroView(this)
        contentView.addView(hero)

        val sectionTitles = listOf(
            "扫码识别" to allEntries.subList(0, 6),
            "图片解码" to allEntries.subList(6, 10),
            "生成与工具" to allEntries.subList(10, 12),
            "接入示例" to allEntries.subList(12, 14)
        )
        for ((title, entries) in sectionTitles) {
            val label = TextView(this).apply {
                text = title
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#6C6C70"))
            }
            contentView.addView(label)
            for (entry in entries) {
                val card = DemoCardButton(this, entry.title, entry.subtitle, entry.icon, entry.accent)
                card.setOnClickListener { entry.action() }
                contentView.addView(card)
            }
        }

        resultTitleLabel = TextView(this).apply {
            text = "解码结果"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#6C6C70"))
        }
        contentView.addView(resultTitleLabel)

        resultBodyLabel = TextView(this).apply {
            text = "暂无解码结果\n扫描或选择图片测试后，结果会显示在这里"
            setTextColor(Color.parseColor("#000000"))
            textSize = 15f
            gravity = Gravity.TOP or Gravity.START
            background = rounded(Color.WHITE, 16f)
            val pad = dp(14f)
            setPadding(pad, pad, pad, pad)
            setTextIsSelectable(true)
        }
        contentView.addView(resultBodyLabel)

        copyButton = makeSmallButton("复制结果", Color.parseColor("#007AFF"), Color.WHITE)
        copyButton.setOnClickListener { copyResult() }
        contentView.addView(copyButton)

        clearButton = makeSmallButton("清空", Color.parseColor("#E5E5EA"), Color.parseColor("#1C1C1E"))
        clearButton.setOnClickListener { clearResult() }
        contentView.addView(clearButton)

        statusLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#8E8E93"))
            textSize = 12f
            gravity = Gravity.CENTER
        }
        contentView.addView(statusLabel)

        scrollView.post { layoutAll() }
    }

    /** 创建结果区小按钮。 */
    private fun makeSmallButton(title: String, bg: Int, fg: Int): TextView = TextView(this).apply {
        text = title
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(fg)
        background = rounded(bg, 10f)
    }

    /** 使用 FrameLayout 外边距把控件精确摆放，等价 iOS 的 Frame 赋值。 */
    private fun place(view: View, left: Int, top: Int, width: Int, height: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(width, height)
        lp.width = width
        lp.height = height
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = left
        lp.topMargin = top
        view.layoutParams = lp
    }

    /** 测量文本在指定宽度下的高度。 */
    private fun measureTextHeight(view: TextView, width: Int): Int {
        val spec = View.MeasureSpec.makeMeasureSpec(maxOf(0, width), View.MeasureSpec.AT_MOST)
        view.measure(spec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return view.measuredHeight
    }

    /** 同步滚动内容区及首页全部子控件布局。 */
    private fun layoutAll() {
        val rootW = rootView.width
        val rootH = rootView.height
        if (rootW <= 0 || rootH <= 0) return
        val contentLeft = safeLeft + dp(20f)
        val contentWidth = maxOf(0, rootW - contentLeft - safeRight - dp(20f))

        // 悬浮扫一扫按钮固定在右下角安全区上方。
        val floatW = dp(132f)
        val floatH = dp(52f)
        place(
            floatingButton,
            rootW - safeRight - dp(20f) - floatW,
            rootH - safeBottom - dp(24f) - floatH,
            floatW,
            floatH
        )

        var y = safeTop + dp(12f)
        val hero = contentView.getChildAt(0)
        if (hero is DemoHeroView) {
            val heroHeight = hero.preferredHeight(contentWidth)
            place(hero, contentLeft, y, contentWidth, heroHeight)
            y += heroHeight + dp(20f)
        }

        var index = 1
        while (index < contentView.childCount) {
            val child = contentView.getChildAt(index)
            when (child) {
                resultTitleLabel -> {
                    y += SECTION_SPACING_DP.toInt().let { dp(SECTION_SPACING_DP) }
                    place(child, contentLeft + dp(4f), y, contentWidth - dp(8f), dp(20f))
                    y += dp(20f) + dp(10f)
                }
                resultBodyLabel -> {
                    val bodyHeight = maxOf(dp(96f), min(dp(240f), measureTextHeight(resultBodyLabel, contentWidth - dp(28f)) + dp(28f)))
                    place(child, contentLeft, y, contentWidth, bodyHeight)
                    y += bodyHeight + dp(10f)
                }
                copyButton -> {
                    val gap = dp(10f)
                    val buttonW = (contentWidth - gap) / 2
                    place(child, contentLeft, y, buttonW, dp(40f))
                    y += dp(50f)
                }
                clearButton -> {
                    val gap = dp(10f)
                    val buttonW = (contentWidth - gap) / 2
                    place(child, contentLeft + buttonW + gap, y - dp(50f), buttonW, dp(40f))
                }
                statusLabel -> {
                    place(child, contentLeft, y, contentWidth, dp(22f))
                    y += dp(22f)
                }
                is DemoCardButton -> {
                    place(child, contentLeft, y, contentWidth, dp(CARD_HEIGHT_DP))
                    y += dp(CARD_HEIGHT_DP) + dp(CARD_SPACING_DP)
                }
                is TextView -> {
                    // 分组标题
                    if (child === resultTitleLabel) {
                        // 已在上方处理
                    } else {
                        place(child, contentLeft + dp(4f), y, contentWidth - dp(8f), dp(20f))
                        y += dp(20f) + dp(SECTION_HEADER_SPACING_DP)
                    }
                }
            }
            index++
        }
        y += dp(100f)

        val contentHeight = maxOf(y, rootH - safeTop - safeBottom)
        val lp = contentView.layoutParams as ScrollView.LayoutParams
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT
        lp.height = contentHeight
        contentView.layoutParams = lp
        scrollView.setPadding(safeLeft, 0, safeRight, 0)
        // 内容区宽度需扣除左右安全区，重新定位一次保证位置与宽度一致。
        contentView.post { positionChildren(min(contentView.width, rootW), contentHeight) }
    }

    /** 在内容区宽度确定后重新摆放子控件，避免安全区 padding 造成偏移。 */
    private fun positionChildren(width: Int, contentHeight: Int) {
        val contentWidth = maxOf(0, width - dp(40f))
        val left = dp(20f)
        var y = safeTop + dp(12f)
        var index = 0
        var lastCopyY = 0
        while (index < contentView.childCount) {
            val child = contentView.getChildAt(index)
            when (child) {
                is DemoHeroView -> {
                    val h = child.preferredHeight(contentWidth)
                    place(child, left, y, contentWidth, h)
                    y += h + dp(20f)
                }
                is DemoCardButton -> {
                    place(child, left, y, contentWidth, dp(CARD_HEIGHT_DP))
                    y += dp(CARD_HEIGHT_DP) + dp(CARD_SPACING_DP)
                }
                resultTitleLabel -> {
                    y += dp(SECTION_SPACING_DP)
                    place(child, left + dp(4f), y, contentWidth - dp(8f), dp(20f))
                    y += dp(30f)
                }
                resultBodyLabel -> {
                    val bodyHeight = maxOf(dp(96f), min(dp(240f), measureTextHeight(resultBodyLabel, contentWidth - dp(28f)) + dp(28f)))
                    place(child, left, y, contentWidth, bodyHeight)
                    y += bodyHeight + dp(10f)
                }
                copyButton -> {
                    val gap = dp(10f)
                    val buttonW = (contentWidth - gap) / 2
                    lastCopyY = y
                    place(child, left, y, buttonW, dp(40f))
                }
                clearButton -> {
                    val gap = dp(10f)
                    val buttonW = (contentWidth - gap) / 2
                    place(child, left + buttonW + gap, lastCopyY, buttonW, dp(40f))
                    y = lastCopyY + dp(50f)
                }
                statusLabel -> {
                    place(child, left, y, contentWidth, dp(22f))
                    y += dp(22f)
                }
                is TextView -> {
                    place(child, left + dp(4f), y, contentWidth - dp(8f), dp(20f))
                    y += dp(20f) + dp(SECTION_HEADER_SPACING_DP)
                }
            }
            index++
        }
        val wanted = maxOf(y + dp(100f), contentHeight)
        val lp = contentView.layoutParams as ScrollView.LayoutParams
        if (lp.height != wanted) {
            lp.height = wanted
            contentView.layoutParams = lp
        }
    }

    /** 打开扫描页并记录等待的结果类型。 */
    private fun openScanner(intent: Intent, request: PendingRequest) {
        pendingRequest = request
        scannerLauncher.launch(intent)
    }

    /** 启动标准页连续扫描。 */
    private fun startContinuousScan() {
        continuousActive = true
        continuousResults.clear()
        setResultText("", "连续扫描进行中...\n再次扫描的结果会追加到这里")
        openScanner(QCScannerActivity.createIntent(this, com.qcorescankit.scanner.QCScannerOptions(continuousScan = true)), PendingRequest.QR)
    }

    /** 打开相册图片选择器。 */
    private fun openImagePicker(mode: String) {
        pendingImageMode = mode
        try {
            pickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (e: Exception) {
            showStatus("无法打开相册")
        }
    }

    /** 处理扫码页返回结果。 */
    private fun handleScannerResult(kind: PendingRequest, data: Intent?) {
        when (kind) {
            PendingRequest.QR -> {
                val res = QCScannerActivity.parseResult(data)
                if (res == null) {
                    if (continuousActive) finishContinuousScan()
                    return
                }
                if (continuousActive) {
                    appendContinuousResult(res.text)
                    openScanner(
                        QCScannerActivity.createIntent(this, com.qcorescankit.scanner.QCScannerOptions(continuousScan = true)),
                        PendingRequest.QR
                    )
                } else {
                    setResultText("QR Code", res.text)
                }
            }
            PendingRequest.ONED -> {
                val res = QCOneDScannerActivity.parseResult(data) ?: return
                setResultText(res.symbology.label, res.text)
            }
            PendingRequest.TWOD -> {
                val res = QCTwoDScannerActivity.parseResult(data) ?: return
                setResultText(res.symbology.label, res.text)
            }
            PendingRequest.MAXI -> {
                val res = QCMaxiCodeScannerActivity.parseResult(data) ?: return
                setResultText("MaxiCode", res.text)
            }
            PendingRequest.MIXED -> {
                val res = QCMixedScannerActivity.parseResult(data) ?: return
                val symbol = when (res.kind) {
                    QCMixedScanCodeKind.QR_CODE -> "QR Code"
                    QCMixedScanCodeKind.ONE_D -> res.symbologyName
                    QCMixedScanCodeKind.TWO_D -> res.symbologyName
                    QCMixedScanCodeKind.MAXI_CODE -> "MaxiCode"
                    QCMixedScanCodeKind.WATERMARK -> "水印码"
                }
                setResultText(symbol, res.text)
            }
            PendingRequest.WATERMARK -> {
                val res = QCWatermarkActivity.parseResult(data) ?: return
                setResultText("水印码", "${res.text}\n置信度：%.2f  参与分块：${res.blockCount}".format(res.confidence))
            }
            PendingRequest.GENERATE, PendingRequest.NONE -> Unit
        }
    }

    /** 结束连续扫描，汇总已累计结果并回到首页。 */
    private fun finishContinuousScan() {
        continuousActive = false
        if (continuousResults.isEmpty()) {
            setResultText("连续扫描", "未累计到结果")
            return
        }
        setResultText("连续扫描（${continuousResults.size} 条）", continuousResults.joinToString("\n"))
    }

    /** 追加一条连续扫描结果，自动去重并限制总条数。 */
    private fun appendContinuousResult(text: String) {
        if (text.isEmpty() || continuousResults.contains(text)) return
        if (continuousResults.size >= MAX_CONTINUOUS_RESULTS) {
            continuousResults.removeAt(0)
        }
        continuousResults.add(text)
        setResultText("连续扫描进行中（${continuousResults.size} 条）", continuousResults.joinToString("\n"))
    }

    /** 在后台线程解码相册选中的图片。 */
    private fun decodePickedImage(uri: Uri, mode: String) {
        showStatus("正在识别图片...")
        ioExecutor.execute {
            val bitmap = try {
                QCScannerAlbumDecoder.decodeUprightBitmap(this, uri, null)
            } catch (e: Throwable) {
                null
            }
            if (bitmap == null) {
                mainHandler.post { setResultText("图片识别", "读取图片失败：无法解析所选图片。") }
                return@execute
            }
            val results = mutableListOf<Pair<String, String>>()
            when (mode) {
                IMAGE_MODE_SMART -> {
                    val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
                    tryDecodeQR(gray, results, multi = true)
                    tryDecodeOneD(gray, results)
                    tryDecodeTwoD(gray, results)
                    tryDecodeMaxi(gray, results)
                    tryDecodeWatermark(bitmap, results)
                }
                IMAGE_MODE_QR -> {
                    val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
                    tryDecodeQR(gray, results, multi = true)
                }
                IMAGE_MODE_ONED -> {
                    val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
                    tryDecodeOneD(gray, results)
                }
                IMAGE_MODE_TWOD -> {
                    val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
                    tryDecodeTwoD(gray, results)
                }
            }
            mainHandler.post {
                if (isDestroyed) return@post
                if (results.isEmpty()) {
                    setResultText("图片识别", "未识别到任何码值")
                } else {
                    setResultText(
                        "图片识别（${results.size} 条）",
                        results.joinToString("\n\n") { "${it.first}\n${it.second}" }
                    )
                }
            }
        }
    }

    /** 尝试 QR 解码，异常视为未命中。 */
    private fun tryDecodeQR(gray: QCGrayImage, out: MutableList<Pair<String, String>>, multi: Boolean) {
        try {
            if (multi) {
                for (item in QCQR.decodeAllGray(gray)) if (item.text.isNotEmpty()) out.add("QR Code" to item.text)
            } else {
                val item = QCQR.decodeGray(gray)
                if (item.text.isNotEmpty()) out.add("QR Code" to item.text)
            }
        } catch (_: Throwable) {
        }
    }

    /** 尝试一维码解码。 */
    private fun tryDecodeOneD(gray: QCGrayImage, out: MutableList<Pair<String, String>>) {
        try {
            for (item in QC1D.decodeAllGray(gray)) if (item.text.isNotEmpty()) out.add(item.symbology.label to item.text)
        } catch (_: Throwable) {
        }
    }

    /** 尝试矩阵二维码解码。 */
    private fun tryDecodeTwoD(gray: QCGrayImage, out: MutableList<Pair<String, String>>) {
        try {
            for (item in QC2D.decodeAllGray(gray)) if (item.text.isNotEmpty()) out.add(item.symbology.label to item.text)
        } catch (_: Throwable) {
        }
    }

    /** 尝试 MaxiCode 解码。 */
    private fun tryDecodeMaxi(gray: QCGrayImage, out: MutableList<Pair<String, String>>) {
        try {
            val item = QCMaxiCode.decodeGray(gray)
            if (item.text.isNotEmpty()) out.add("MaxiCode" to item.text)
        } catch (_: Throwable) {
        }
    }

    /** 尝试隐藏水印提取。 */
    private fun tryDecodeWatermark(bitmap: Bitmap, out: MutableList<Pair<String, String>>) {
        try {
            val rgba = QCScannerAlbumDecoder.bitmapToRgba(bitmap)
            if (rgba.isEmpty) return
            val item = QCWatermark.extract(rgba)
            if (item.text.isNotEmpty()) out.add("水印码" to item.text)
        } catch (_: Throwable) {
        }
    }

    /** 更新结果区标题与正文并滚动到结果卡片。 */
    private fun setResultText(title: String, body: String) {
        resultTitleLabel.text = "解码结果 · $title"
        resultBodyLabel.text = body
        currentResultText = body
        showStatus("")
        copyButton.isEnabled = body.isNotEmpty()
        copyButton.alpha = if (copyButton.isEnabled) 1f else 0.45f
        scrollView.post { scrollView.smoothScrollTo(0, resultTitleLabel.top) }
        scrollView.post { layoutAll() }
    }

    /** 显示底部短状态提示。 */
    private fun showStatus(message: String) {
        statusLabel.text = message
        if (message.isNotEmpty()) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    /** 拼接列表外层自动执行复制并提示。 */
    private fun copyResult() {
        if (currentResultText.isEmpty()) return
        val manager = ContextCompat.getSystemService(this, ClipboardManager::class.java)
        manager?.setPrimaryClip(ClipData.newPlainText("QcoreScanKit", currentResultText))
        showStatus("已复制到剪贴板")
    }

    /** 清空结果区。 */
    private fun clearResult() {
        continuousActive = false
        continuousResults.clear()
        setResultText("", "暂无解码结果\n扫描或选择图片测试后，结果会显示在这里")
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdown()
        super.onDestroy()
    }
}

/** 带渐变背景的首页 Hero 容器。 */
private class DemoHeroView(context: Context) : FrameLayout(context) {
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
        )).apply {
            cornerRadius = 22f * density
        }
        clipToOutline = true
        addView(iconBackgroundView)
        iconBackgroundView.addView(iconView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(brandLabel)
        addView(subtitleLabel)
        addView(capabilityLabel)
    }

    /** 计算指定宽度下 Hero 卡片所需高度，确保全部支持码类文案完整显示。 */
    fun preferredHeight(availableWidth: Int): Int {
        val textWidth = maxOf(0, availableWidth - dp(20f + 54f + 16f + 20f))
        capabilityLabel.measure(
            MeasureSpec.makeMeasureSpec(textWidth, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val capHeight = capabilityLabel.measuredHeight
        return maxOf(dp(132f), dp(16f + 30f + 4f + 20f + 6f + 16f) + capHeight)
    }

    private fun dp(value: Float): Int = (value * density).toInt()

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

/** 带图标、主标题、副标题与箭头的首页入口卡片按钮。 */
private class DemoCardButton(
    context: Context,
    title: String,
    subtitle: String,
    icon: String,
    accentColor: Int
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val iconBackgroundView = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(Color.argb(33, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
        }
    }
    private val iconView = TextView(context).apply {
        text = icon
        setTextColor(accentColor)
        textSize = 18f
        gravity = Gravity.CENTER
    }
    private val titleLabel = TextView(context).apply {
        text = title
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#000000"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subtitleLabel = TextView(context).apply {
        text = subtitle
        textSize = 12.5f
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
        contentDescription = "$title，$subtitle"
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
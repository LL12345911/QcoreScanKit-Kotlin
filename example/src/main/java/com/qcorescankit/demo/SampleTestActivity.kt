/*
 * SampleTestActivity.kt
 * QcoreScanKitDemo
 *
 * 内置样本测试页：批量识别 assets/Samples 中 18 张代表性样本图（清晰、密集、透视、曲面、反光、褶皱、
 * 远小、多码、实拍、一维码、PDF417、Data Matrix、Aztec、MaxiCode），展示每张样本的通过状态、命中数量与耗时。
 * 等价移植自 iOS Example/QcoreScanKitDemo/QCDemoSampleTestViewController.h/.m。
 */
package com.qcorescankit.demo

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.detector.QCDetectorEffort
import com.qcorescankit.core.detector.QCDetectorOptions
import com.qcorescankit.maxicode.QCMaxiCode
import com.qcorescankit.oned.QC1D
import com.qcorescankit.oned.QC1DOptions
import com.qcorescankit.scanner.QCScannerAlbumDecoder
import com.qcorescankit.twod.QC2D
import com.qcorescankit.twod.QC2DOptions
import java.util.concurrent.Executors
import kotlin.math.min

/** 样本对应解码引擎。 */
private enum class QCDemoSampleDecoder { QR, ONED, TWOD, MAXICODE }

/**
 * 单条内置样本定义。
 * @param title 行标题，如「透视倾斜 · QR Code」。
 * @param fileName 资源文件名。
 * @param decoder 解码引擎。
 * @param expectedMinCount 判定通过所需的最少命中数量。
 */
private data class QCDemoSampleCase(
    val title: String,
    val fileName: String,
    val decoder: QCDemoSampleDecoder,
    val expectedMinCount: Int
)

/**
 * 样本测试页面。
 */
class SampleTestActivity : AppCompatActivity() {

    companion object {
        /** 样本图所在 assets 子目录。 */
        private const val SAMPLE_DIR = "Samples"

        /** 内置 18 张代表性样本，顺序与 iOS 一致。 */
        private fun sampleCases(): List<QCDemoSampleCase> = listOf(
            QCDemoSampleCase("常规数字 · QR Code", "sample_qr_01_clean_numeric.png", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("链接内容 · QR Code", "sample_qr_03_clean_url.png", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("密集版本 V40 · QR Code", "sample_qr_08_dense_v40.png", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("透视倾斜 · QR Code", "sample_qr_14_perspective.png", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("曲面变形 · QR Code", "sample_qr_16_curved.png", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("高反光 · QR Code", "sample_qr_23_glare.png", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("褶皱折痕 · QR Code", "sample_qr_26_wrinkle.png", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("远距离小码模糊 · QR Code", "sample_qr_28_far_small.png", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("同屏多码（4 个）· QR Code", "sample_qr_30_multi.png", QCDemoSampleDecoder.QR, 2),
            QCDemoSampleCase("实拍桥梁二维码 · QR Code", "sample_qr_53_real_bridge.jpg", QCDemoSampleDecoder.QR, 1),
            QCDemoSampleCase("商品条码 · EAN-13", "sample_oned_01_ean13.png", QCDemoSampleDecoder.ONED, 1),
            QCDemoSampleCase("快递面单 · Code 128", "sample_oned_03_code128.png", QCDemoSampleDecoder.ONED, 1),
            QCDemoSampleCase("物流外箱 · ITF-14", "sample_oned_12_itf14.png", QCDemoSampleDecoder.ONED, 1),
            QCDemoSampleCase("血袋 / 图书馆 · Codabar", "sample_oned_13_codabar.png", QCDemoSampleDecoder.ONED, 1),
            QCDemoSampleCase("堆叠式二维码 · PDF417", "sample_twod_01_pdf417.png", QCDemoSampleDecoder.TWOD, 1),
            QCDemoSampleCase("小零件微型码 · Data Matrix", "sample_twod_02_datamatrix.png", QCDemoSampleDecoder.TWOD, 1),
            QCDemoSampleCase("登机牌 / 车票 · Aztec", "sample_twod_03_aztec.png", QCDemoSampleDecoder.TWOD, 1),
            QCDemoSampleCase("UPS 快递码 · MaxiCode Mode 4", "sample_maxicode_01_mode4.png", QCDemoSampleDecoder.MAXICODE, 1),
        )
    }

    private val density: Float by lazy { resources.displayMetrics.density }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val cases = sampleCases()
    private val rowViews = mutableListOf<QCDemoSampleRowView>()
    @Volatile
    private var running = false

    private var safeTop = 0
    private var safeBottom = 0
    private var safeLeft = 0
    private var safeRight = 0

    private lateinit var rootView: FrameLayout
    private lateinit var topBarView: FrameLayout
    private lateinit var scrollView: ScrollView
    private lateinit var contentView: FrameLayout
    private lateinit var startButton: TextView
    private lateinit var summaryLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        buildViews()
        renderRows()
        updateSummary("待测试 · 共 ${cases.size} 张样本")
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * density
        setColor(color)
    }

    /** 构建页面骨架：顶部标题栏 + 可滚动内容区。 */
    private fun buildViews() {
        rootView = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.parseColor("#F2F2F7"))
        }
        setContentView(rootView)

        topBarView = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#F2F2F7")) }
        rootView.addView(topBarView)

        val back = TextView(this).apply {
            text = "‹"
            textSize = 28f
            setTextColor(Color.parseColor("#000000"))
            gravity = Gravity.CENTER
            background = rounded(Color.argb(20, 0, 0, 0), 20f)
            contentDescription = "返回"
            setOnClickListener { finish() }
        }
        topBarView.addView(back)
        val title = TextView(this).apply {
            text = "样本测试"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#000000"))
            gravity = Gravity.CENTER
        }
        topBarView.addView(title)
        val divider = View(this).apply { setBackgroundColor(Color.parseColor("#E5E5EA")) }
        topBarView.addView(divider)
        topBarView.tag = Pair(back, title)

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            background = rounded(Color.parseColor("#F2F2F7"), 0f)
        }
        rootView.addView(scrollView)

        contentView = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#F2F2F7")) }
        scrollView.addView(contentView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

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
    }

    /** 摆放顶部栏并设置滚动区域。 */
    private fun layoutChrome() {
        val w = rootView.width
        val h = rootView.height
        if (w <= 0 || h <= 0) return
        val barTop = safeTop
        val barHeight = dp(44f)
        topBarView.layout(0, barTop, w, barTop + barHeight)
        val (back, title) = topBarView.tag as Pair<*, *>
        (back as TextView).layout(safeLeft + dp(12f), dp(2f), safeLeft + dp(12f) + dp(40f), dp(2f) + dp(40f))
        (title as TextView).layout(safeLeft + dp(64f), 0, w - safeRight - dp(64f), barHeight)
        val divider = topBarView.getChildAt(2)
        divider.layout(0, barHeight - dp(1f), w, barHeight)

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
        layoutContent()
    }

    /** 构建内容：说明卡、开始按钮、摘要与 18 行样本。 */
    private fun renderRows() {
        contentView.removeAllViews()
        rowViews.clear()

        val header = QCDemoSampleHeaderView(this, cases.size)
        contentView.addView(header)

        startButton = TextView(this).apply {
            text = "开始批量测试"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#34C759"), 12f)
            setOnClickListener { runAllSamples() }
        }
        contentView.addView(startButton)

        summaryLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#6C6C70"))
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 2
        }
        contentView.addView(summaryLabel)

        for (sample in cases) {
            val row = QCDemoSampleRowView(this, sample.title)
            contentView.addView(row)
            rowViews.add(row)
        }
        contentView.post { layoutContent() }
    }

    /** 顺序摆放全部内容并同步滚动高度。 */
    private fun layoutContent() {
        val width = contentView.width.takeIf { it > 0 } ?: scrollView.width
        if (width <= 0 || contentView.childCount == 0) return
        val contentWidth = min(width, (QCDemoLayout.MAX_CONTENT_WIDTH_DP * density).toInt())
        val left = (width - contentWidth) / 2
        var y = dp(12f)
        for (i in 0 until contentView.childCount) {
            val child = contentView.getChildAt(i)
            when {
                child is QCDemoSampleHeaderView -> {
                    val h = child.preferredHeight(contentWidth)
                    place(child, left, y, contentWidth, h)
                    y += h + dp(12f)
                }
                child === startButton -> {
                    place(child, left, y, contentWidth, dp(48f))
                    y += dp(48f) + dp(10f)
                }
                child === summaryLabel -> {
                    place(child, left + dp(4f), y, contentWidth - dp(8f), dp(40f))
                    y += dp(40f) + dp(6f)
                }
                else -> {
                    place(child, left, y, contentWidth, dp(62f))
                    y += dp(62f) + dp(8f)
                }
            }
        }
        y += dp(24f) + safeBottom
        val lp = contentView.layoutParams as FrameLayout.LayoutParams
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT
        lp.height = y
        contentView.layoutParams = lp
    }

    private fun place(view: View, left: Int, top: Int, width: Int, height: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(width, height)
        lp.width = maxOf(width, 0)
        lp.height = maxOf(height, 0)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = left
        lp.topMargin = top
        view.layoutParams = lp
    }

    /** 更新摘要文案。 */
    private fun updateSummary(text: String) {
        summaryLabel.text = text
    }

    /** 点击开始后禁用按钮并逐张异步测试，避免重复触发。 */
    private fun runAllSamples() {
        if (running) return
        running = true
        startButton.isEnabled = false
        startButton.alpha = 0.55f
        for (row in rowViews) row.setStatus(QCDemoSampleRowView.STATUS_PENDING, "待测试", "")
        updateSummary("正在批量测试 0 / ${cases.size}...")

        executor.execute {
            var passCount = 0
            var totalMs = 0L
            for ((index, sample) in cases.withIndex()) {
                mainHandler.post {
                    if (isDestroyed) return@post
                    rowViews[index].setStatus(QCDemoSampleRowView.STATUS_RUNNING, "测试中…", "")
                    updateSummary("正在批量测试 ${index} / ${cases.size}...")
                }
                val begin = System.nanoTime()
                val (count, firstText, errorMessage) = decodeSample(sample)
                val elapsedMs = ((System.nanoTime() - begin) / 1_000_000.0)
                totalMs += elapsedMs.toLong()
                val passed = count >= sample.expectedMinCount
                if (passed) passCount++
                val passSnapshot = passCount
                val totalSnapshot = totalMs
                val countIndex = index
                val countFirst = firstText
                val countError = errorMessage
                val countPass = passed
                val countElapsed = elapsedMs
                mainHandler.post {
                    if (isDestroyed) return@post
                    val row = rowViews[countIndex]
                    if (countPass) {
                        val preview = countFirst ?: ""
                        row.setStatus(
                            QCDemoSampleRowView.STATUS_PASS,
                            "通过 · 命中 ${count} 个 · 耗时 ${"%.1f".format(countElapsed)} ms",
                            preview
                        )
                    } else {
                        row.setStatus(
                            QCDemoSampleRowView.STATUS_FAIL,
                            "未通过 · 命中 ${count}/${sample.expectedMinCount} · 耗时 ${"%.1f".format(countElapsed)} ms",
                            countError ?: "未识别到有效码值"
                        )
                    }
                    updateSummary(
                        "进度 ${countIndex + 1} / ${cases.size} · 通过 ${passSnapshot} · 失败 ${countIndex + 1 - passSnapshot} · 累计耗时 ${totalSnapshot} ms"
                    )
                }
            }
            mainHandler.post {
                if (isDestroyed) return@post
                running = false
                startButton.isEnabled = true
                startButton.alpha = 1f
                val percent = passCount * 100.0 / cases.size
                updateSummary(
                    "测试完成 · 通过 ${passCount} / ${cases.size}（${"%.1f".format(percent)}%）· 总耗时 ${totalMs} ms"
                )
            }
        }
    }

    /** 执行单张样本的解码，返回 (非空结果数量, 首条文本, 错误信息)。 */
    private fun decodeSample(sample: QCDemoSampleCase): Triple<Int, String?, String?> {
        val bitmap = try {
            assets.open("$SAMPLE_DIR/${sample.fileName}").use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } catch (e: Throwable) {
            null
        } ?: return Triple(0, null, "读取样本资源失败：${sample.fileName}")
        val gray = try {
            QCScannerAlbumDecoder.bitmapToGray(bitmap)
        } catch (e: Throwable) {
            return Triple(0, null, "灰度转换失败：${e.message ?: "未知错误"}")
        }
        if (gray.isEmpty) return Triple(0, null, "灰度图为空")
        var errorMessage: String? = null
        val texts = mutableListOf<String>()
        try {
            when (sample.decoder) {
                QCDemoSampleDecoder.QR -> {
                    val opts = QCDetectorOptions(
                        multi = true,
                        maxResults = 8,
                        effort = QCDetectorEffort.DEEP,
                        timeBudgetMs = 15000.0
                    )
                    for (item in QCQR.decodeAllGray(gray, opts)) {
                        if (item.text.isNotEmpty()) texts.add(item.text)
                    }
                }
                QCDemoSampleDecoder.ONED -> {
                    val opts = QC1DOptions(multi = true, maxResults = 8)
                    for (item in QC1D.decodeAllGray(gray, opts)) {
                        if (item.text.isNotEmpty()) texts.add(item.text)
                    }
                }
                QCDemoSampleDecoder.TWOD -> {
                    val opts = QC2DOptions(multi = true, maxResults = 8)
                    for (item in QC2D.decodeAllGray(gray, opts)) {
                        if (item.text.isNotEmpty()) texts.add(item.text)
                    }
                }
                QCDemoSampleDecoder.MAXICODE -> {
                    val item = QCMaxiCode.decodeGray(gray)
                    if (item.text.isNotEmpty()) texts.add(item.text)
                }
            }
        } catch (e: Throwable) {
            errorMessage = e.message ?: e.javaClass.simpleName
        }
        return Triple(texts.size, texts.firstOrNull(), errorMessage)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdown()
        super.onDestroy()
    }
}

/** 样本测试页顶部说明卡。 */
private class QCDemoSampleHeaderView(context: android.content.Context, sampleCount: Int) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val titleLabel = TextView(context).apply {
        text = "${sampleCount} 张内置样本批量测试"
        setTextColor(Color.WHITE)
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
    }
    private val subtitleLabel = TextView(context).apply {
        text = "覆盖清晰 / 密集 / 透视 / 曲面 / 反光 / 褶皱 / 远小 / 多码 / 实拍 QR、一维码、PDF417、Data Matrix、Aztec 与 MaxiCode。PDF417 / Aztec 需宿主注册后端，未注册时对应样本会显示未通过。"
        setTextColor(Color.argb(225, 255, 255, 255))
        textSize = 12f
    }

    init {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
            Color.parseColor("#12856A"), Color.parseColor("#34C759")
        )).apply { cornerRadius = 18f * density }
        clipToOutline = true
        addView(titleLabel)
        addView(subtitleLabel)
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    /** 计算说明卡所需高度。 */
    fun preferredHeight(availableWidth: Int): Int {
        val textWidth = maxOf(0, availableWidth - dp(40f))
        subtitleLabel.measure(
            MeasureSpec.makeMeasureSpec(textWidth, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        return maxOf(dp(92f), dp(16f + 26f + 6f + 14f) + subtitleLabel.measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        val textX = dp(20f)
        val textWidth = maxOf(0, w - textX - dp(20f))
        val blockHeight = dp(26f + 6f) + subtitleLabel.measuredHeight
        val y = maxOf(dp(16f), (h - blockHeight) / 2)
        titleLabel.layout(textX, y, textX + textWidth, y + dp(26f))
        subtitleLabel.layout(textX, y + dp(32f), textX + textWidth, y + dp(32f) + subtitleLabel.measuredHeight)
    }
}

/** 样本测试单行：标题、状态与结果文本。 */
private class QCDemoSampleRowView(context: android.content.Context, title: String) : FrameLayout(context) {

    companion object {
        const val STATUS_PENDING = 0
        const val STATUS_RUNNING = 1
        const val STATUS_PASS = 2
        const val STATUS_FAIL = 3
    }

    private val density = resources.displayMetrics.density
    private val titleLabel = TextView(context).apply {
        text = title
        setTextColor(Color.parseColor("#000000"))
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val statusLabel = TextView(context).apply {
        text = "待测试"
        setTextColor(Color.parseColor("#8E8E93"))
        textSize = 12.5f
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    private val detailLabel = TextView(context).apply {
        text = ""
        setTextColor(Color.parseColor("#8E8E93"))
        textSize = 12f
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    init {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(Color.WHITE)
        }
        clipToOutline = true
        addView(titleLabel)
        addView(statusLabel)
        addView(detailLabel)
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    /** 更新当前行的状态与附加文本。 */
    fun setStatus(status: Int, text: String, detail: String) {
        statusLabel.text = text
        statusLabel.setTextColor(when (status) {
            STATUS_RUNNING -> Color.parseColor("#FF9500")
            STATUS_PASS -> Color.parseColor("#34C759")
            STATUS_FAIL -> Color.parseColor("#FF3B30")
            else -> Color.parseColor("#8E8E93")
        })
        detailLabel.text = detail
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        val pad = dp(12f)
        val statusWidth = min(dp(190f), w / 2)
        val statusX = w - pad - statusWidth
        titleLabel.layout(pad, dp(10f), maxOf(pad, statusX - dp(8f)), dp(10f) + dp(20f))
        statusLabel.layout(statusX, dp(10f), statusX + statusWidth, dp(10f) + dp(20f))
        detailLabel.layout(pad, dp(32f), w - pad, dp(32f) + dp(18f))
    }
}
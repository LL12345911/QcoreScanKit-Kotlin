/*
 * SettingsActivity.kt
 * QcoreScanKitDemo
 *
 * Demo 设置页：按分组列出全部首页入口，支持逐个显隐并持久化，支持悬浮扫一扫按钮显隐与一键重置。
 * 修改立即写入 SharedPreferences，返回首页后自动按最新开关重新布局。
 * 等价移植自 iOS Example/QcoreScanKitDemo/QCDemoSettingsViewController.h/.m。
 */
package com.qcorescankit.demo

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.min

/**
 * Demo 设置页面。
 */
class SettingsActivity : AppCompatActivity() {

    private val density: Float by lazy { resources.displayMetrics.density }
    private var safeTop = 0
    private var safeBottom = 0
    private var safeLeft = 0
    private var safeRight = 0

    private lateinit var rootView: FrameLayout
    private lateinit var topBarView: FrameLayout
    private lateinit var backButton: TextView
    private lateinit var titleLabel: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var contentView: FrameLayout

    private val rowViews = mutableListOf<QCDemoSettingsRowView>()
    private val sectionLabels = mutableListOf<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        buildViews()
        renderContent()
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

        topBarView = FrameLayout(this).apply {
            background = rounded(Color.parseColor("#F2F2F7"), 0f)
        }
        rootView.addView(topBarView)

        backButton = TextView(this).apply {
            text = "‹"
            textSize = 28f
            setTextColor(Color.parseColor("#000000"))
            gravity = Gravity.CENTER
            background = rounded(Color.argb(20, 0, 0, 0), 20f)
            contentDescription = "返回"
            setOnClickListener { finish() }
        }
        topBarView.addView(backButton)

        titleLabel = TextView(this).apply {
            text = "设置"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#000000"))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topBarView.addView(titleLabel)

        // 底部分割线
        val divider = View(this).apply { setBackgroundColor(Color.parseColor("#E5E5EA")) }
        topBarView.addView(divider)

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

    /** 摆放顶部栏并计算滚动区边界。 */
    private fun layoutChrome() {
        val w = rootView.width
        val h = rootView.height
        if (w <= 0 || h <= 0) return
        val barTop = safeTop
        val barHeight = dp(44f)
        topBarView.layout(0, barTop, w, barTop + barHeight)
        val backSide = dp(40f)
        placeInFrame(backButton, safeLeft + dp(12f), barTop + dp(2f), backSide, backSide, rootW = w)
        placeInFrame(titleLabel, safeLeft + dp(64f), barTop, w - safeRight - dp(64f) - (safeLeft + dp(64f)), barHeight, rootW = w)
        val divider = topBarView.getChildAt(2)
        placeInFrame(divider, 0, barTop + barHeight - dp(1f), w, dp(1f), rootW = w)
        // 分割线坐标相对 topBarView，这里直接以 topBarView 高度重新布局。
        backButton.layout(0, dp(2f), backSide, dp(2f) + backSide)
        titleLabel.layout(dp(64f), 0, maxOf(dp(64f), w - dp(64f)), barHeight)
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

    /** 把子控件摆放到指定矩形。 */
    private fun placeInFrame(view: View, left: Int, top: Int, width: Int, height: Int, rootW: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(width, height)
        lp.width = maxOf(width, 0)
        lp.height = maxOf(height, 0)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = left
        lp.topMargin = top
        view.layoutParams = lp
    }

    /** 根据当前设置重建滚动内容。 */
    private fun renderContent() {
        contentView.removeAllViews()
        rowViews.clear()
        sectionLabels.clear()

        val hidden = QCDemoStore.hiddenEntryIdentifiers(this)

        val header = QCDemoSettingsHeaderView(this)
        contentView.addView(header)

        for (section in QCDemoEntryCatalog.settingsSections) {
            val label = TextView(this).apply {
                text = section.title
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#6C6C70"))
            }
            contentView.addView(label)
            sectionLabels.add(label)
            for (entry in section.entries) {
                val row = QCDemoSettingsRowView(
                    this,
                    entry.title,
                    entry.settingsSubtitle,
                    !hidden.contains(entry.id),
                    entry.accent
                )
                row.setOnCheckedChangeListener { checked ->
                    QCDemoStore.setEntryIdentifierHidden(this, entry.id, !checked)
                }
                contentView.addView(row)
                rowViews.add(row)
            }
        }

        // 首页更多选项
        val moreLabel = TextView(this).apply {
            text = "首页更多选项"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#6C6C70"))
        }
        contentView.addView(moreLabel)
        sectionLabels.add(moreLabel)
        val floatingRow = QCDemoSettingsRowView(
            this,
            "悬浮扫一扫按钮",
            "关闭后首页右下角不再显示悬浮扫一扫按钮",
            !QCDemoStore.isFloatingScanButtonHidden(this),
            Color.parseColor("#007AFF")
        )
        floatingRow.setOnCheckedChangeListener { checked ->
            QCDemoStore.setFloatingScanButtonHidden(this, !checked)
        }
        contentView.addView(floatingRow)
        rowViews.add(floatingRow)

        // 页脚说明
        val footer = TextView(this).apply {
            text = "点击右侧开关即可隐藏或显示对应入口；开关关闭表示隐藏。悬浮按钮关闭后首页右下角不再显示。修改会自动保存，返回首页立即生效。"
            textSize = 12.5f
            setTextColor(Color.parseColor("#8E8E93"))
            background = rounded(Color.WHITE, 14f)
            val pad = dp(14f)
            setPadding(pad, pad, pad, pad)
        }
        contentView.addView(footer)

        val resetButton = TextView(this).apply {
            text = "全部重置为显示"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FF3B30"))
            gravity = Gravity.CENTER
            background = rounded(Color.WHITE, 14f)
            setOnClickListener { resetAllSwitches() }
        }
        contentView.addView(resetButton)
        contentView.tag = ResetPair(footer, resetButton)

        scrollView.post { layoutContent() }
    }

    /** 重置全部开关并清除持久化隐藏项。 */
    private fun resetAllSwitches() {
        QCDemoStore.resetAllSettings(this)
        for (row in rowViews) row.setCheckedSilently(true)
    }

    private data class ResetPair(val footer: TextView, val reset: TextView)

    /** 顺序摆放设置页全部内容，并同步内容区高度。 */
    private fun layoutContent() {
        val width = contentView.width.takeIf { it > 0 } ?: scrollView.width
        if (width <= 0) return
        val contentWidth = min(width, (QCDemoLayout.MAX_CONTENT_WIDTH_DP * density).toInt())
        val left = (width - contentWidth) / 2
        var y = dp(12f)
        var childIndex = 0
        val headerIndex = 0
        if (contentView.childCount == 0) return
        val header = contentView.getChildAt(0)
        if (header is QCDemoSettingsHeaderView) {
            val h = header.preferredHeight(contentWidth)
            place(header, left, y, contentWidth, h)
            y += h + dp(18f)
            childIndex = 1
        }
        var sectionIndex = 0
        var rowIndex = 0
        while (childIndex < contentView.childCount) {
            val child = contentView.getChildAt(childIndex)
            when (child) {
                is QCDemoSettingsRowView -> {
                    place(child, left, y, contentWidth, dp(64f))
                    y += dp(64f) + dp(8f)
                    rowIndex++
                }
                is TextView -> {
                    if (sectionIndex < sectionLabels.size && child === sectionLabels[sectionIndex]) {
                        y += dp(6f)
                        place(child, left + dp(4f), y, contentWidth - dp(8f), dp(20f))
                        y += dp(20f) + dp(8f)
                        sectionIndex++
                    } else {
                        // 页脚说明
                        val footerHeight = measureTextHeight(child, contentWidth - dp(28f)) + dp(28f)
                        place(child, left, y, contentWidth, footerHeight)
                        y += footerHeight + dp(12f)
                    }
                }
                else -> {
                    // 重置按钮
                    place(child, left, y, contentWidth, dp(46f))
                    y += dp(46f)
                }
            }
            childIndex++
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

    private fun measureTextHeight(view: TextView, width: Int): Int {
        val spec = View.MeasureSpec.makeMeasureSpec(maxOf(width, 0), View.MeasureSpec.AT_MOST)
        view.measure(spec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return view.measuredHeight
    }
}

/** 设置页顶部渐变说明卡。 */
private class QCDemoSettingsHeaderView(context: android.content.Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val iconView = TextView(context).apply {
        text = "⚙"
        setTextColor(Color.WHITE)
        textSize = 22f
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 13f * density
            setColor(Color.argb(46, 255, 255, 255))
            setStroke((1f * density).toInt(), Color.argb(64, 255, 255, 255))
        }
    }
    private val titleLabel = TextView(context).apply {
        text = "Demo 设置"
        setTextColor(Color.WHITE)
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
    }
    private val subtitleLabel = TextView(context).apply {
        text = "控制首页入口显隐与悬浮扫描按钮，开关关闭表示隐藏，修改立即生效并持久保存。"
        setTextColor(Color.argb(230, 255, 255, 255))
        textSize = 12f
    }

    init {
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
            Color.parseColor("#5856D6"), Color.parseColor("#007AFF")
        )).apply { cornerRadius = 18f * density }
        clipToOutline = true
        addView(iconView)
        addView(titleLabel)
        addView(subtitleLabel)
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    /** 计算说明卡所需高度。 */
    fun preferredHeight(availableWidth: Int): Int {
        val textWidth = maxOf(0, availableWidth - dp(20f + 48f + 14f + 20f))
        subtitleLabel.measure(
            MeasureSpec.makeMeasureSpec(textWidth, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        return maxOf(dp(104f), dp(16f + 28f + 6f + 14f) + subtitleLabel.measuredHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        val iconSide = dp(48f)
        iconView.layout(dp(20f), (h - iconSide) / 2, dp(20f) + iconSide, (h - iconSide) / 2 + iconSide)
        val textX = dp(20f) + iconSide + dp(14f)
        val textWidth = maxOf(0, w - textX - dp(20f))
        val blockHeight = dp(28f + 6f) + subtitleLabel.measuredHeight
        val y = maxOf(dp(16f), (h - blockHeight) / 2)
        titleLabel.layout(textX, y, textX + textWidth, y + dp(28f))
        subtitleLabel.layout(textX, y + dp(34f), textX + textWidth, y + dp(34f) + subtitleLabel.measuredHeight)
    }
}

/** 设置页单行开关卡片：左侧标题和副标题，右侧开关。 */
private class QCDemoSettingsRowView(
    context: android.content.Context,
    title: String,
    subtitle: String,
    checked: Boolean,
    accentColor: Int
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val accentBar = View(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 2f * density
            setColor(accentColor)
        }
    }
    private val titleLabel = TextView(context).apply {
        text = title
        setTextColor(Color.parseColor("#000000"))
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subtitleLabel = TextView(context).apply {
        text = subtitle
        setTextColor(Color.parseColor("#8E8E93"))
        textSize = 12f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val switchView = Switch(context).apply {
        isChecked = checked
        showText = false
        contentDescription = title
        setOnCheckedChangeListener { _, isChecked ->
            if (!silentUpdate) listener?.invoke(isChecked)
        }
    }

    private var listener: ((Boolean) -> Unit)? = null
    private var silentUpdate = false

    init {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * density
            setColor(Color.WHITE)
        }
        clipToOutline = true
        addView(accentBar)
        addView(titleLabel)
        addView(subtitleLabel)
        addView(switchView)
    }

    /** 设置开关变化监听（不覆盖内部静默更新逻辑）。 */
    fun setOnCheckedChangeListener(block: (Boolean) -> Unit) {
        listener = block
    }

    /** 静默更新开关状态，不触发外部监听。 */
    fun setCheckedSilently(checked: Boolean) {
        silentUpdate = true
        switchView.isChecked = checked
        silentUpdate = false
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        val h = bottom - top
        accentBar.layout(dp(12f), (h - dp(28f)) / 2, dp(15f), (h - dp(28f)) / 2 + dp(28f))
        val switchW = dp(52f)
        val switchH = dp(36f)
        val switchX = w - dp(12f) - switchW
        switchView.layout(switchX, (h - switchH) / 2, switchX + switchW, (h + switchH) / 2)
        val textX = dp(26f)
        val textWidth = maxOf(0, switchX - dp(10f) - textX)
        titleLabel.layout(textX, dp(11f), textX + textWidth, dp(11f) + dp(21f))
        subtitleLabel.layout(textX, dp(34f), textX + textWidth, dp(34f) + dp(17f))
    }
}
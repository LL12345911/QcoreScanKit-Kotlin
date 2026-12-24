/*
 * DemoResultCardView.kt
 * QcoreScanKitDemo
 *
 * 解码结果卡片：展示单条码值、单独复制、一键打开链接与可折叠的技术详情。
 * 等价移植自 iOS Example/QcoreScanKitDemo/QCDemoResultCardView.h/.m，采用纯 Frame 手动布局。
 */
package com.qcorescankit.demo

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/** 卡片布局计算结果：各子控件矩形与卡片总高度，布局与高度计算共用同一份逻辑。 */
private data class QCDemoResultCardLayout(
    val padding: Int,
    val headerLeft: Int,
    val headerTop: Int,
    val headerWidth: Int,
    val headerHeight: Int,
    val badgeLeft: Int,
    val badgeTop: Int,
    val badgeWidth: Int,
    val badgeHeight: Int,
    val sourceLeft: Int,
    val sourceTop: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val copyLeft: Int,
    val copyTop: Int,
    val copyWidth: Int,
    val copyHeight: Int,
    val valueTop: Int,
    val valueHeight: Int,
    val linkTop: Int,
    val linkHeight: Int,
    val toggleTop: Int,
    val toggleHeight: Int,
    val detailTop: Int,
    val detailHeight: Int,
    val totalHeight: Int
)

/**
 * 解码结果卡片视图。
 * @param context 上下文。
 * @param item 结果条目。
 */
class QCDemoResultCardView(
    context: Context,
    val item: QCDemoResultItem
) : FrameLayout(context) {

    /** 点击「复制」时回调当前条目。 */
    var onCopy: ((QCDemoResultItem) -> Unit)? = null
    /** 点击「打开链接」时回调链接字符串。 */
    var onOpenLink: ((String) -> Unit)? = null
    /** 展开/收起技术详情后回调，供外层重新布局。 */
    var onExpansionChange: ((QCDemoResultCardView) -> Unit)? = null

    /** 技术详情是否展开。 */
    var expanded: Boolean = false
        private set

    /**
     * 设置技术详情展开状态并同步按钮标题与详情可见性，不触发外部回调（供宿主重建卡片时恢复状态）。
     * @param value 是否展开。
     */
    fun setExpanded(value: Boolean) {
        expanded = value
        detailLabel.visibility = if (value) View.VISIBLE else View.GONE
        updateToggleTitle()
    }

    private val density = resources.displayMetrics.density
    private val pad = dp(14f)

    private val badgeLabel = TextView(context).apply {
        text = item.symbology
        setTextColor(Color.parseColor("#007AFF"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(6f).toFloat()
            setColor(Color.argb(31, 0, 122, 255))
        }
        includeFontPadding = false
    }
    private val sourceLabel = TextView(context).apply {
        text = item.source.orEmpty()
        setTextColor(Color.parseColor("#8E8E93"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
    }
    private val copyButton = TextView(context).apply {
        text = "复制"
        setTextColor(Color.parseColor("#007AFF"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8f).toFloat()
            setColor(Color.parseColor("#F2F2F7"))
        }
        contentDescription = "复制本条码值"
        setOnClickListener { onCopy?.invoke(item) }
    }
    private val valueLabel = TextView(context).apply {
        text = item.value
        setTextColor(Color.parseColor("#000000"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 12
        includeFontPadding = false
    }
    private val linkButton = TextView(context).apply {
        text = "打开链接 ↗"
        setTextColor(Color.parseColor("#007AFF"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        contentDescription = "打开链接"
        visibility = if (item.linkUrl != null) View.VISIBLE else View.GONE
        setOnClickListener { item.linkUrl?.let { url -> onOpenLink?.invoke(url) } }
    }
    private val toggleButton = TextView(context).apply {
        setTextColor(Color.parseColor("#8E8E93"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        visibility = if (item.detailLines.isNotEmpty()) View.VISIBLE else View.GONE
        includeFontPadding = false
        setOnClickListener {
            expanded = !expanded
            detailLabel.visibility = if (expanded) View.VISIBLE else View.GONE
            updateToggleTitle()
            requestLayout()
            onExpansionChange?.invoke(this@QCDemoResultCardView)
        }
    }
    private val detailLabel = TextView(context).apply {
        text = item.detailLines.joinToString("\n")
        setTextColor(Color.parseColor("#8E8E93"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        includeFontPadding = false
        visibility = View.GONE
    }

    init {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14f).toFloat()
            setColor(Color.WHITE)
        }
        clipToOutline = true
        addView(badgeLabel)
        addView(sourceLabel)
        addView(copyButton)
        addView(valueLabel)
        addView(linkButton)
        addView(toggleButton)
        addView(detailLabel)
        updateToggleTitle()
    }

    /** 更新技术详情切换按钮标题与无障碍文案。 */
    private fun updateToggleTitle() {
        toggleButton.text = if (expanded) "收起技术详情 ▴" else "查看技术详情 ▾"
        toggleButton.contentDescription = if (expanded) "收起技术详情" else "查看技术详情"
    }

    private fun dp(value: Float): Int = (value * density).toInt()

    /** 计算卡片布局；与 heightFor 共用同一份静态逻辑，保证高度与绘制一致。 */
    private fun computeLayout(width: Int, expandedState: Boolean): QCDemoResultCardLayout =
        compute(context, item, width, expandedState)

    /** 测量单行文本宽度，用于码类徽标自适应宽度。 */
    private fun measureSingleLineWidth(text: String, sizeSp: Float, bold: Boolean): Int {
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, resources.displayMetrics)
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        return kotlin.math.ceil(paint.measureText(text)).toInt()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val width = right - left
        val l = computeLayout(width, expanded)
        badgeLabel.layout(l.badgeLeft, l.badgeTop, l.badgeLeft + l.badgeWidth, l.badgeTop + l.badgeHeight)
        copyButton.layout(l.copyLeft, l.copyTop, l.copyLeft + l.copyWidth, l.copyTop + l.copyHeight)
        sourceLabel.visibility = if (item.source.isNullOrEmpty() || l.sourceWidth <= 0) View.GONE else View.VISIBLE
        sourceLabel.layout(l.sourceLeft, l.sourceTop, l.sourceLeft + l.sourceWidth, l.sourceTop + l.sourceHeight)
        valueLabel.layout(l.padding, l.valueTop, width - l.padding, l.valueTop + l.valueHeight)
        if (item.linkUrl != null) {
            linkButton.layout(l.padding, l.linkTop, l.padding + dp(120f), l.linkTop + l.linkHeight)
        }
        if (item.detailLines.isNotEmpty()) {
            toggleButton.layout(l.padding, l.toggleTop, l.padding + dp(140f), l.toggleTop + l.toggleHeight)
            if (expanded) {
                detailLabel.layout(l.padding, l.detailTop, width - l.padding, l.detailTop + l.detailHeight)
            }
        }
    }

    companion object {
        /** 将 dp 转为像素（Int）。 */
        private fun dp(context: Context, value: Float): Int =
            (value * context.resources.displayMetrics.density).toInt()

        /** 测量多行文本在指定宽度、字号下的高度。 */
        private fun measureTextHeight(context: Context, text: String, sizeSp: Float, bold: Boolean, width: Int): Int {
            if (text.isEmpty() || width <= 0) return 0
            val textSizePx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, sizeSp, context.resources.displayMetrics
            )
            val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                textSize = textSizePx
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setIncludePad(false)
                .build()
                .height
        }

        /** 测量单行文本宽度，用于码类徽标自适应宽度。 */
        private fun measureSingleLineWidth(context: Context, text: String, sizeSp: Float, bold: Boolean): Int {
            val textSizePx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, sizeSp, context.resources.displayMetrics
            )
            val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                textSize = textSizePx
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            return kotlin.math.ceil(paint.measureText(text)).toInt()
        }

        /** 纯计算卡片布局与总高度，不创建视图。 */
        private fun compute(context: Context, item: QCDemoResultItem, width: Int, expandedState: Boolean): QCDemoResultCardLayout {
            val pad = dp(context, 14f)
            val contentWidth = maxOf(width - pad * 2, 1)
            var y = pad
            val headerHeight = dp(context, 28f)
            val headerTop = y
            val copyWidth = dp(context, 52f)
            val copyLeft = pad + contentWidth - copyWidth

            val badgeFontWidth = measureSingleLineWidth(context, item.symbology, 11f, true) + dp(context, 16f)
            val maxBadgeWidth = maxOf(contentWidth - copyWidth - dp(context, 8f), dp(context, 32f))
            val badgeWidth = minOf(badgeFontWidth, maxBadgeWidth)
            val badgeHeight = dp(context, 22f)
            val badgeTop = y + (headerHeight - badgeHeight) / 2
            val sourceLeft = pad + badgeWidth + dp(context, 8f)
            val sourceHeight = headerHeight - dp(context, 8f)
            val sourceTop = headerTop + dp(context, 4f)
            val sourceWidth = maxOf(copyLeft - dp(context, 8f) - sourceLeft, 0)
            y += headerHeight + dp(context, 10f)

            val valueHeight = maxOf(measureTextHeight(context, item.value, 15f, true, contentWidth), dp(context, 20f))
            val valueTop = y
            y += valueHeight

            var linkTop = 0
            var linkHeight = 0
            if (item.linkUrl != null) {
                y += dp(context, 8f)
                linkTop = y
                linkHeight = dp(context, 32f)
                y += linkHeight
            }

            var toggleTop = 0
            var toggleHeight = 0
            var detailTop = 0
            var detailHeight = 0
            if (item.detailLines.isNotEmpty()) {
                y += dp(context, 10f)
                toggleTop = y
                toggleHeight = dp(context, 26f)
                y += toggleHeight
                if (expandedState) {
                    detailHeight = measureTextHeight(context, item.detailLines.joinToString("\n"), 12.5f, false, contentWidth)
                    y += dp(context, 6f)
                    detailTop = y
                    y += detailHeight
                }
            }
            val totalHeight = y + pad
            return QCDemoResultCardLayout(
                padding = pad,
                headerLeft = pad, headerTop = headerTop, headerWidth = contentWidth, headerHeight = headerHeight,
                badgeLeft = pad, badgeTop = badgeTop, badgeWidth = badgeWidth, badgeHeight = badgeHeight,
                sourceLeft = sourceLeft, sourceTop = sourceTop, sourceWidth = sourceWidth, sourceHeight = sourceHeight,
                copyLeft = copyLeft, copyTop = headerTop, copyWidth = copyWidth, copyHeight = headerHeight,
                valueTop = valueTop, valueHeight = valueHeight,
                linkTop = linkTop, linkHeight = linkHeight,
                toggleTop = toggleTop, toggleHeight = toggleHeight,
                detailTop = detailTop, detailHeight = detailHeight,
                totalHeight = totalHeight
            )
        }

        /**
         * 计算卡片在指定宽度下的高度。
         * @param context 上下文。
         * @param item 结果条目。
         * @param width 卡片宽度（像素）。
         * @param expanded 技术详情是否展开。
         * @return 卡片总高度（像素）。
         */
        fun heightFor(context: Context, item: QCDemoResultItem, width: Int, expanded: Boolean): Int =
            compute(context, item, width, expanded).totalHeight
    }
}

/*
 * CustomScannerActivity.kt
 * QcoreScanKitDemo
 *
 * 自定义扫描页面示例：继承标准扫描页 QCScannerActivity，调整主题色、取景框、按钮文案、
 * 返回行为与安全区布局，展示如何基于扫码库做业务定制。
 * 等价移植自 iOS Example/QcoreScanKitDemo/CustomScannerViewController.m。
 */
package com.qcorescankit.demo

import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.qcorescankit.scanner.QCScannerActivity

/**
 * 自定义样式的扫描页面示例。
 *
 * 展示内容：绿色主题色、260dp 取景框、32dp 水平边距、1.2s 连续扫描间隔、
 * 自定义返回二次确认、右上角安全区内叠加 “LIVE” 角标。
 */
class CustomScannerActivity : QCScannerActivity() {

    /** 顶部右侧自定义角标，用于演示安全区内叠加控件。 */
    private var brandLabel: TextView? = null

    override val initialTitleText: String get() = "自定义扫描页"
    override val initialHintText: String get() = "对准二维码，保持手机稳定"
    override val initialScanAreaMaxSideDp: Int get() = 260
    override val initialScanAreaHorizontalInsetDp: Int get() = 32
    override val initialAccentColor: Int get() = Color.parseColor("#29C785")

    override fun onScannerCreated(savedInstanceState: Bundle?) {
        continuousScanIntervalMs = 1200L
        // 自定义返回行为：设置后不再自动关闭，由回调决定何时调用 closeScanner。
        onBackTapHandler = {
            AlertDialog.Builder(this)
                .setTitle("退出扫描？")
                .setMessage("确认后结束当前扫码页面")
                .setNegativeButton("继续扫描", null)
                .setPositiveButton("退出") { _, _ -> closeScanner() }
                .show()
        }
    }

    /** 在覆盖层之后、默认控件之前插入右上角角标。 */
    override fun onBeforeControlsAdded() {
        val label = TextView(this).apply {
            text = "LIVE"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#29C785"))
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            alpha = 0f
        }
        rootContainer.addView(label)
        brandLabel = label
    }

    /** 把右上角角标摆放到顶部栏右侧安全区内。 */
    override fun layoutCustomOverlays(scanRect: RectF, controlsTop: Int) {
        val label = brandLabel ?: return
        val w = rootContainer.width
        val h = rootContainer.height
        if (w <= 0 || h <= 0) return
        // 与基类顶部栏同一行：状态栏安全区 + 8dp 顶距，右侧预留 16dp。
        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(rootContainer)
        val statusTop = insets?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())?.top ?: 0
        val top = statusTop + dp(8f)
        val lp = label.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(dp(64f), dp(44f))
        lp.width = dp(64f)
        lp.height = dp(44f)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = w - dp(16f) - dp(64f)
        lp.topMargin = top
        label.layoutParams = lp
        label.visibility = android.view.View.VISIBLE
        label.alpha = 1f
    }

    /** 将 dp 转为像素（Int）。 */
    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()
}
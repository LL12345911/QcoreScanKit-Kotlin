/*
 * QCScannerOverlayView.kt
 * QcoreScanKit-Kotlin
 *
 * 扫描页覆盖层：半透明遮罩、四角取景框与循环扫描线。
 * 全部图形由 Canvas / Path 绘制，不依赖任何图片资源。
 * 等价移植自 iOS Scanner/QCScannerOverlayView.h/.m。
 */
package com.qcorescankit.scanner

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

/**
 * 纯代码绘制的扫描取景覆盖层。
 * 遮罩覆盖 scanRect 之外区域，四角折线与往返扫描线使用 accentColor。
 */
class QCScannerOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 屏幕密度；必须早于依赖 dp 换算的属性初始化，避免 cornerLength / cornerLineWidth 读到 0。 */
    private val density = resources.displayMetrics.density

    /** 取景框区域（当前视图坐标）；由扫描页在布局时设置。 */
    var scanRect: RectF = RectF()
        set(value) {
            if (field == value) return
            // 复制数值避免外部复用/修改同一个 RectF 导致绘制与动画行程静默失效。
            field.set(value)
            // 扫描页可能先调用 startScanLineAnimation 再完成布局；布局写入 scanRect 后补启动动画。
            if (scanLineAnimating && isAttachedToWindow && !field.isEmpty) startAnimatorIfNeeded()
            invalidate()
        }

    /** 取景框外遮罩颜色，默认黑色 55% 透明度。 */
    var maskColor: Int = 0x8C000000.toInt()
        set(value) {
            field = value
            maskPaint.color = value
            invalidate()
        }

    /** 四角取景框与扫描线强调色。 */
    var accentColor: Int = Color.parseColor("#3DD1FF")
        set(value) {
            field = value
            cornerPaint.color = value
            scanLinePaint.color = value
            scanLineGlowPaint.shader = buildGlowShader(value)
            invalidate()
        }

    /** 四角折线长度，默认 22dp。 */
    var cornerLength: Float = dp(22f)
        set(value) {
            field = value
            invalidate()
        }

    /** 四角折线宽度，默认 3dp。 */
    var cornerLineWidth: Float = dp(3f)
        set(value) {
            field = value
            cornerPaint.strokeWidth = value
            invalidate()
        }

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = maskColor
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = accentColor
        strokeWidth = cornerLineWidth
    }
    private val scanLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
    }
    private val scanLineGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        shader = buildGlowShader(accentColor)
    }
    private val glowMatrix = Matrix()
    private val glowRadius = dp(6f)
    private val maskPath = Path().apply { fillType = Path.FillType.EVEN_ODD }
    private val cornerPath = Path()
    private val lineRect = RectF()

    private var scanLineProgress = 0f
    private var scanLineAnimating = false
    private var animator: ValueAnimator? = null

    init {
        setWillNotDraw(false)
        background = null
        isClickable = false
        isFocusable = false
    }

    /** 将 dp 换算为当前屏幕像素。 */
    private fun dp(value: Float): Float = value * density

    /** 生成扫描线上下扩散的柔和光晕着色器（与 iOS shadowRadius 6 近似）。 */
    private fun buildGlowShader(color: Int): Shader {
        val rgb = color and 0x00FFFFFF
        val peak = rgb or 0x73000000
        return LinearGradient(
            0f, 0f, 0f, 1f,
            intArrayOf(rgb, peak, peak, rgb),
            floatArrayOf(0f, 0.34f, 0.66f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    /** 绘制遮罩、四角与扫描线。 */
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val clip = RectF(scanRect)
        if (width <= 0 || height <= 0 || clip.isEmpty) return
        if (!clip.intersect(0f, 0f, width.toFloat(), height.toFloat())) return

        // 遮罩：外框与取景框使用 even-odd 规则，取景框内部镂空。
        maskPath.reset()
        maskPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        maskPath.addRect(clip, Path.Direction.CW)
        canvas.drawPath(maskPath, maskPaint)

        // 四角折线：长度不超过短边的 35%，避免小取景框四角重叠。
        val len = minOf(cornerLength, minOf(clip.width(), clip.height()) * 0.35f)
        val minX = clip.left
        val maxX = clip.right
        val minY = clip.top
        val maxY = clip.bottom
        cornerPath.reset()
        // 左上
        cornerPath.moveTo(minX, minY + len)
        cornerPath.lineTo(minX, minY)
        cornerPath.lineTo(minX + len, minY)
        // 右上
        cornerPath.moveTo(maxX - len, minY)
        cornerPath.lineTo(maxX, minY)
        cornerPath.lineTo(maxX, minY + len)
        // 右下
        cornerPath.moveTo(maxX, maxY - len)
        cornerPath.lineTo(maxX, maxY)
        cornerPath.lineTo(maxX - len, maxY)
        // 左下
        cornerPath.moveTo(minX + len, maxY)
        cornerPath.lineTo(minX, maxY)
        cornerPath.lineTo(minX, maxY - len)
        canvas.drawPath(cornerPath, cornerPaint)

        // 往返扫描线：距取景框左右各缩进 8dp，上下留 4dp 行程。
        val lineInset = dp(8f)
        val lineHeight = dp(2f)
        val startY = clip.top + dp(4f)
        val travel = maxOf(0f, clip.height() - dp(8f) - lineHeight)
        val left = clip.left + lineInset
        val right = maxOf(left, clip.right - lineInset)
        val top = startY + travel * scanLineProgress
        lineRect.set(left, top, right, top + lineHeight)
        // 光晕：上下各扩展 6dp，垂直渐变由透明过渡到强调色，模拟 iOS 阴影柔光。
        val glowTop = top - glowRadius
        val glowTotal = lineHeight + glowRadius * 2f
        glowMatrix.setScale(1f, glowTotal)
        glowMatrix.postTranslate(0f, glowTop)
        scanLineGlowPaint.shader?.setLocalMatrix(glowMatrix)
        lineRect.set(left, glowTop, right, glowTop + glowTotal)
        canvas.drawRoundRect(lineRect, glowRadius, glowRadius, scanLineGlowPaint)
        lineRect.set(left, top, right, top + lineHeight)
        canvas.drawRoundRect(lineRect, lineHeight * 0.5f, lineHeight * 0.5f, scanLinePaint)
    }

    /** 启动循环扫描线动画；视图未附加到窗口或取景框为空时不执行。 */
    fun startScanLineAnimation() {
        scanLineAnimating = true
        if (!isAttachedToWindow || scanRect.isEmpty) return
        startAnimatorIfNeeded()
    }

    /** 停止扫描线动画并复位位置。 */
    fun stopScanLineAnimation() {
        scanLineAnimating = false
        animator?.cancel()
        animator = null
        scanLineProgress = 0f
        invalidate()
    }

    /** 创建并启动往返扫描线动画。 */
    private fun startAnimatorIfNeeded() {
        if (!isAttachedToWindow || scanRect.isEmpty) return
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animation ->
                scanLineProgress = animation.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** 视图附加到窗口后按需恢复扫描线动画。 */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (scanLineAnimating && !scanRect.isEmpty) startAnimatorIfNeeded()
    }

    /** 视图从窗口移除时释放动画，避免内存泄漏。 */
    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
/*
 * QCScannerResource.kt
 * QcoreScanKit-Kotlin
 *
 * 扫描页面内部资源定位与图片加载：
 * 统一读取内置按钮图标（资源缺失时回退系统图标），并按最大尺寸等比缩放图片。
 * 对应 iOS Scanner/QCScannerResource.h/.m 与 UIImage+QCQRCode.h/.m 的 Android 适配。
 */
package com.qcorescankit.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.qcorescankit.R

/** 扫描页面图片资源加载工具。 */
object QCScannerResource {

    /**
     * 从库资源加载指定名称的内置图标；资源缺失时返回 null。
     * @param context 上下文。
     * @param name 资源名称：scankit_back / scankit_album / light_off / light_on。
     * @return 可绘对象；不存在时返回 null。
     */
    @JvmStatic
    fun qcScannerDrawable(context: Context, name: String): Drawable? {
        if (name.isEmpty()) return null
        val resId = when (name) {
            "scankit_back" -> R.drawable.scankit_back
            "scankit_album" -> R.drawable.scankit_album
            "light_off" -> R.drawable.light_off
            "light_on" -> R.drawable.light_on
            else -> 0
        }
        if (resId == 0) return null
        return try {
            context.getDrawable(resId)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 加载内置图标并按最大尺寸生成等比缩放后的 Drawable；资源缺失时返回 null。
     * @param context 上下文。
     * @param name 资源名称。
     * @param maxSizeDp 最大边长（dp）。
     * @return 适配后的 Drawable；不存在时返回 null。
     */
    @JvmStatic
    fun qcScannerFittedDrawable(context: Context, name: String, maxSizeDp: Float): Drawable? {
        val drawable = qcScannerDrawable(context, name) ?: return null
        val maxPx = maxSizeDp * context.resources.displayMetrics.density
        val w = drawable.intrinsicWidth
        val h = drawable.intrinsicHeight
        if (w <= 0 || h <= 0) return drawable
        val scale = minOf(maxPx / w, maxPx / h)
        if (scale >= 1f) return drawable
        val outW = (w * scale).toInt().coerceAtLeast(1)
        val outH = (h * scale).toInt().coerceAtLeast(1)
        return try {
            val scaled = Bitmap.createScaledBitmap(drawableToBitmap(drawable, w, h), outW, outH, true)
            BitmapDrawable(context.resources, scaled)
        } catch (e: Exception) {
            drawable
        }
    }

    /**
     * 将任意 Drawable 栅格化为 Bitmap（用于图标缩放）。
     * @param drawable 输入 Drawable。
     * @param width 宽（像素）。
     * @param height 高（像素）。
     * @return 栅格化后的位图。
     */
    private fun drawableToBitmap(drawable: Drawable, width: Int, height: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) return drawable.bitmap
        val bitmap = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    /**
     * 从资源 ID 解码位图；失败时返回 null。
     * @param context 上下文。
     * @param resId 图片资源 ID。
     * @return 解码后的位图。
     */
    @JvmStatic
    fun qcDecodeBitmapResource(context: Context, resId: Int): Bitmap? = try {
        BitmapFactory.decodeResource(context.resources, resId)
    } catch (e: Exception) {
        null
    }

    /** 将半透明白色/黑色按钮背景色应用到给定颜色的 alpha 通道。 */
    @JvmStatic
    fun qcWithAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    /** 纯色占位图，供无法读取内置图标时兜底。 */
    @JvmStatic
    fun qcSolidColorDrawable(color: Int): Drawable = object : Drawable() {
        private val paint = android.graphics.Paint().apply {
            this.color = color
            style = android.graphics.Paint.Style.FILL
        }

        override fun draw(canvas: Canvas) {
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = (paint.color ushr 24) * alpha / 255
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** 常用颜色常量，供无 XML 资源时使用。 */
    @JvmStatic
    fun qcDefaultButtonBackground(): Int = Color.argb(115, 0, 0, 0)
}
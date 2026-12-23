/*
 * QCScannerAlbumDecoder.kt
 * QcoreScanKit-Kotlin
 *
 * 相册静态图解码辅助：按 EXIF 方向摆正、按最长边等比缩小、Bitmap 转灰度 / RGBA 像素缓冲。
 * 对应 iOS Scanner/QCScannerFrameUtils.h 中的 QCScannerCreateNormalizedCGImage /
 * QCScannerCreateDownscaledCGImage 与 UIImage+QCQRCode.m 的方向归一化逻辑。
 */
package com.qcorescankit.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.core.imageproc.QCRGBAImage
import com.qcorescankit.core.imageproc.qcEncodeRGBAPNG
import kotlin.math.floor
import kotlin.math.max

/** 相册图片解码与像素格式转换工具。 */
object QCScannerAlbumDecoder {

    /**
     * 从 Uri 解码图片并按方向摆正；可选限制最长边（用于相册大图快速首轮识别）。
     * @param context 上下文。
     * @param uri 图片 Uri（相册选择结果）。
     * @param maxSide 缩放后最长边上限（像素）；null 表示保持原尺寸。
     * @return 摆正后的位图；读取失败返回 null。
     */
    @JvmStatic
    fun decodeUprightBitmap(context: Context, uri: Uri, maxSide: Int? = null): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    if (maxSide != null && maxSide > 0) {
                        val w = info.size.width
                        val h = info.size.height
                        val longest = max(w, h)
                        if (longest > maxSide) {
                            val scale = maxSide.toFloat() / longest.toFloat()
                            val tw = floor(w * scale).toInt().coerceAtLeast(1)
                            val th = floor(h * scale).toInt().coerceAtLeast(1)
                            decoder.setTargetSize(tw, th)
                        }
                    }
                }
            } else {
                decodeBitmapLegacy(context, uri, maxSide)
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /**
     * API 28 以下的位图解码：BitmapFactory 按采样率解码后按 EXIF 方向矩阵摆正。
     * @param context 上下文。
     * @param uri 图片 Uri。
     * @param maxSide 最长边上限（像素）；null 或无需缩放时保持原尺寸。
     * @return 摆正后的位图；失败返回 null。
     */
    private fun decodeBitmapLegacy(context: Context, uri: Uri, maxSide: Int?): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        if (maxSide != null && maxSide > 0) {
            val longest = max(bounds.outWidth, bounds.outHeight)
            while (longest / (sample * 2) >= maxSide) sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        var orientation = ExifInterface.ORIENTATION_NORMAL
        try {
            resolver.openInputStream(uri)?.use { input ->
                orientation = ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            }
        } catch (e: Exception) {
            orientation = ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }
        var bitmap = if (matrix.isIdentity) raw else
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (maxSide != null && maxSide > 0) {
            val longest = max(bitmap.width, bitmap.height)
            if (longest > maxSide) {
                val scale = maxSide.toFloat() / longest.toFloat()
                val tw = floor(bitmap.width * scale).toInt().coerceAtLeast(1)
                val th = floor(bitmap.height * scale).toInt().coerceAtLeast(1)
                bitmap = Bitmap.createScaledBitmap(bitmap, tw, th, true)
            }
        }
        return bitmap
    }

    /**
     * 将位图转为 8 位灰度图（亮度通道，不缩放）。
     * @param bitmap 输入位图。
     * @return 灰度图；位图无效返回空图。
     */
    @JvmStatic
    fun bitmapToGray(bitmap: Bitmap?): QCGrayImage {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return QCGrayImage()
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return qcGrayFromArgb(pixels, w, h)
    }

    /**
     * 若位图最长边超过 maxSide，则等比缩小后转为灰度图；无需缩小时返回 null。
     * 用于相册大图的快速首轮识别，缩小图未识别时再对原图执行完整恢复链路。
     * @param bitmap 已摆正的位图。
     * @param maxSide 缩小后最长边上限（像素）。
     * @return 缩小后的灰度图；无需缩小或创建失败时返回 null。
     */
    @JvmStatic
    fun bitmapToDownscaledGray(bitmap: Bitmap?, maxSide: Int): QCGrayImage? {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0 || maxSide <= 0) return null
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxSide) return null
        val scale = maxSide.toDouble() / longest.toDouble()
        val tw = floor(bitmap.width * scale).toInt().coerceAtLeast(1)
        val th = floor(bitmap.height * scale).toInt().coerceAtLeast(1)
        return try {
            val scaled = Bitmap.createScaledBitmap(bitmap, tw, th, true)
            bitmapToGray(scaled)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /**
     * 将位图按指定通道转灰度图（供彩色反光恢复等场景使用）。
     * @param bitmap 输入位图。
     * @param mode 提取通道模式。
     * @return 灰度图；位图无效返回空图。
     */
    @JvmStatic
    fun bitmapToGrayChannel(bitmap: Bitmap?, mode: com.qcorescankit.core.imageproc.QCChannelMode): QCGrayImage {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return QCGrayImage()
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return qcGrayFromArgb(pixels, w, h, mode)
    }

    /**
     * 将位图转为 RGBA 像素缓冲（透明像素按黑色保留，调用方按需铺底）。
     * @param bitmap 输入位图。
     * @return RGBA 图像；位图无效返回空图。
     */
    @JvmStatic
    fun bitmapToRgba(bitmap: Bitmap?): QCRGBAImage {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return QCRGBAImage()
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return QCRGBAImage().cloneFromArgb(pixels, w, h)
    }

    /**
     * 将 RGBA 图像编码为 PNG 字节数组。
     * @param image RGBA 图像。
     * @return PNG 数据。
     */
    @JvmStatic
    fun rgbaToPngBytes(image: QCRGBAImage): ByteArray = qcEncodeRGBAPNG(image)
}
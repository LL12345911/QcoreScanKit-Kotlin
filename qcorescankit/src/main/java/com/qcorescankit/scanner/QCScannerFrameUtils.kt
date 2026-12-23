/*
 * QCScannerFrameUtils.kt
 * QcoreScanKit-Kotlin
 *
 * 扫描页帧处理与几何工具：YUV 平面转灰度/彩色通道、多码结果选择、ROI 归一化与 IoU、
 * 最佳补丁清晰度评估、留白裁剪、坐标映射与帧间去重签名。纯函数集合，不持有界面或相机会话状态。
 * 等价移植自 iOS Scanner/QCScannerFrameUtils.h 与 QCScannerGrayImageFromPixelBuffer 等工具链。
 */
package com.qcorescankit.scanner

import com.qcorescankit.core.detector.QCDetectorResult
import com.qcorescankit.core.geom.QCPoint
import com.qcorescankit.core.geom.QCQuad
import com.qcorescankit.core.geom.qcQuadBoundingBox
import com.qcorescankit.core.imageproc.QCChannelMode
import com.qcorescankit.core.imageproc.QCGrayImage
import kotlin.math.*

/** 整数像素矩形（左、上、右、下，右/下为开区间），与 iOS CGRect 像素区域对应。 */
data class QCIntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    /** 有效宽度；左右非法时返回 0。 */
    val width: Int get() = maxOf(0, right - left)

    /** 有效高度；上下非法时返回 0。 */
    val height: Int get() = maxOf(0, bottom - top)

    /** 是否为空区域。 */
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

/** 浮点矩形，用于归一化坐标与预览坐标（对应 iOS CGRect 的 CGFloat 语义）。 */
data class QCFloatRect(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val width: Double = 0.0,
    val height: Double = 0.0
) {
    /** 右边界。 */
    val maxX: Double get() = x + width

    /** 下边界。 */
    val maxY: Double get() = y + height

    /** 水平中心。 */
    val centerX: Double get() = x + width * 0.5

    /** 垂直中心。 */
    val centerY: Double get() = y + height * 0.5

    /** 是否为空矩形。 */
    val isEmpty: Boolean get() = width <= 0.0 || height <= 0.0

    /** 将矩形四边各外扩 delta（负值为收缩）。 */
    fun inset(dx: Double, dy: Double): QCFloatRect =
        QCFloatRect(x - dx, y - dy, width + dx * 2.0, height + dy * 2.0)
}

/** PreviewView 的缩放类型，用于把相机图像坐标换算到屏幕预览坐标。 */
enum class QCScannerScaleType {
    /** 居中铺满（可能裁剪左右或上下），与 CameraX PreviewView 默认行为一致。 */
    FILL_CENTER,
    /** 居中完整显示（可能留黑边）。 */
    FIT_CENTER
}

/** YUV 视频范围（16..235）转全范围灰度使用的 256 项查表，对应 iOS videoRangeLUT。 */
private val QC_VIDEO_RANGE_LUT: ByteArray = ByteArray(256) { i ->
    val value = ((i - 16) * 255) / 219
    value.coerceIn(0, 255).toByte()
}

/**
 * 将 CameraX YUV_420_888 的 Y 平面转为 8 位灰度图：优先直接按行拷贝 Y 分量，
 * 若 pixelStride > 1 则按行跨度逐像素采样；尺寸变化时自动重建灰度缓冲。
 * 会复用调用方传入的灰度图以消除每帧分配；仅当尺寸不匹配时分配新对象。
 * @param yBuffer Y 平面字节缓冲（调用方负责在 ImageProxy.close 前保证有效）。
 * @param width 图像宽度（像素）。
 * @param height 图像高度（像素）。
 * @param rowStride 每行字节跨度，必须 >= width * pixelStride。
 * @param pixelStride 同色像素水平间隔，Y 平面通常为 1。
 * @param reusable 上一帧复用的灰度图；可为 null。
 * @param videoRange 是否为 limited/video 范围（CameraX 通常为 full range，默认 false）。
 * @return 可复用的灰度图（可能为传入对象或新对象）；参数非法时返回传入对象或空图。
 */
fun qcGrayFromYPlane(
    yBuffer: ByteArray,
    width: Int,
    height: Int,
    rowStride: Int,
    pixelStride: Int = 1,
    reusable: QCGrayImage? = null,
    videoRange: Boolean = false
): QCGrayImage {
    if (width <= 0 || height <= 0 || pixelStride <= 0 || rowStride < width * pixelStride) {
        return reusable ?: QCGrayImage()
    }
    val gray = if (reusable != null && reusable.width == width && reusable.height == height) reusable
    else QCGrayImage(width, height)
    val dst = gray.pix
    if (pixelStride == 1 && !videoRange) {
        for (y in 0 until height) {
            val srcOff = y * rowStride
            if (srcOff + width > yBuffer.size) break
            System.arraycopy(yBuffer, srcOff, dst, y * width, width)
        }
    } else {
        for (y in 0 until height) {
            val rowOff = y * rowStride
            val dstOff = y * width
            for (x in 0 until width) {
                val src = rowOff + x * pixelStride
                if (src >= yBuffer.size) break
                dst[dstOff + x] = if (videoRange) QC_VIDEO_RANGE_LUT[yBuffer[src].toInt() and 0xFF] else yBuffer[src]
            }
        }
    }
    return gray
}

/**
 * 将相机 YUV_420_888 帧封装为可复用转换器：按需生成摆正后的灰度图、R/G/B 单通道灰度图，
 * 并判断是否存在明显色度对比，供 Deep 档彩色反光/互补色恢复使用。
 * 坐标方向与 CameraX 预览保持一致（rotationDegrees 为 90° 倍数）。
 * @param width 原始帧宽度（像素）。
 * @param height 原始帧高度（像素）。
 * @param yData Y 平面拷贝数据。
 * @param yRowStride Y 平面行跨度。
 * @param yPixelStride Y 平面像素跨度。
 * @param uData U（Cb）平面拷贝数据；可为 null。
 * @param uRowStride U 平面行跨度。
 * @param uPixelStride U 平面像素跨度。
 * @param vData V（Cr）平面拷贝数据；可为 null。
 * @param vRowStride V 平面行跨度。
 * @param vPixelStride V 平面像素跨度。
 * @param rotationDegrees 顺时针旋转角度（0/90/180/270），用于把传感器方向校正为预览方向。
 * @param videoRange 是否为 limited/video 范围。
 */
class QCYuvFrame(
    val width: Int,
    val height: Int,
    private val yData: ByteArray,
    private val yRowStride: Int,
    private val yPixelStride: Int,
    private val uData: ByteArray?,
    private val uRowStride: Int,
    private val uPixelStride: Int,
    private val vData: ByteArray?,
    private val vRowStride: Int,
    private val vPixelStride: Int,
    val rotationDegrees: Int = 0,
    val videoRange: Boolean = false
) {
    /**
     * 转为校正方向后的 8 位灰度图。
     * @param reusable 上一帧复用的未旋转灰度缓冲；可为 null。
     * @return 摆正后的灰度图；帧数据非法时返回空图。
     */
    fun toGray(reusable: QCGrayImage? = null): QCGrayImage {
        val raw = qcGrayFromYPlane(yData, width, height, yRowStride, yPixelStride, reusable, videoRange)
        if (raw.isEmpty) return QCGrayImage()
        val turns = ((rotationDegrees / 90) % 4 + 4) % 4
        return if (turns == 0) raw else qcRotateGray90(raw, turns)
    }

    /**
     * 提取指定 R/G/B 单通道灰度图（校正方向后），用于亮度通道丢失对比度时恢复二维码。
     * @param mode 仅支持 RED / GREEN / BLUE。
     * @param reusable 上一帧复用的未旋转通道缓冲；可为 null。
     * @return 通道灰度图；无 U/V 数据或参数非法时返回 null。
     */
    fun colorChannel(mode: QCChannelMode, reusable: QCGrayImage? = null): QCGrayImage? {
        if (mode != QCChannelMode.RED && mode != QCChannelMode.GREEN && mode != QCChannelMode.BLUE) return null
        val u = uData ?: return null
        val v = vData ?: return null
        if (width <= 0 || height <= 0 || yRowStride < width * yPixelStride) return null
        val out = if (reusable != null && reusable.width == width && reusable.height == height) reusable
        else QCGrayImage(width, height)
        val dst = out.pix
        for (y in 0 until height) {
            val yRow = y * yRowStride
            val uvRow = y shr 1
            val dstRow = y * width
            for (x in 0 until width) {
                val yi = yRow + x * yPixelStride
                if (yi >= yData.size) break
                val yy = yData[yi].toInt() and 0xFF
                val ui = uvRow * uRowStride + (x shr 1) * uPixelStride
                val vi = uvRow * vRowStride + (x shr 1) * vPixelStride
                if (ui >= u.size || vi >= v.size) break
                val cb = u[ui].toInt() and 0xFF
                val cr = v[vi].toInt() and 0xFF
                val r: Int
                val g: Int
                val b: Int
                if (videoRange) {
                    val yv = (298 * (yy - 16) + 128) shr 8
                    val cbD = cb - 128
                    val crD = cr - 128
                    r = yv + ((409 * crD + 128) shr 8)
                    g = yv - ((100 * cbD + 208 * crD + 128) shr 8)
                    b = yv + ((516 * cbD + 128) shr 8)
                } else {
                    val cbD = cb - 128
                    val crD = cr - 128
                    r = yy + ((1436 * crD + 512) shr 10)
                    g = yy - ((352 * cbD + 731 * crD + 512) shr 10)
                    b = yy + ((1815 * cbD + 512) shr 10)
                }
                val value = when (mode) {
                    QCChannelMode.RED -> r
                    QCChannelMode.GREEN -> g
                    else -> b
                }
                dst[dstRow + x] = value.coerceIn(0, 255).toByte()
            }
        }
        val turns = ((rotationDegrees / 90) % 4 + 4) % 4
        return if (turns == 0) out else qcRotateGray90(out, turns)
    }

    /**
     * 判断帧是否存在明显的色度对比（U/V 差异），纯灰度画面返回 false 以跳过彩色通道检测。
     * @return true 表示存在可用于恢复二维码对比的色度信息。
     */
    fun hasChromaContrast(): Boolean {
        val u = uData ?: return false
        val v = vData ?: return false
        if (width <= 0 || height <= 0) return false
        var minCb = 255
        var maxCb = 0
        var minCr = 255
        var maxCr = 0
        val step = 8
        var y = 0
        while (y < height) {
            val uvRow = y shr 1
            var x = 0
            while (x < width) {
                val ui = uvRow * uRowStride + (x shr 1) * uPixelStride
                val vi = uvRow * vRowStride + (x shr 1) * vPixelStride
                if (ui < u.size && vi < v.size) {
                    val cb = u[ui].toInt() and 0xFF
                    val cr = v[vi].toInt() and 0xFF
                    if (cb < minCb) minCb = cb
                    if (cb > maxCb) maxCb = cb
                    if (cr < minCr) minCr = cr
                    if (cr > maxCr) maxCr = cr
                }
                x += step * 2
            }
            y += step * 2
        }
        return (maxCb - minCb) >= 12 || (maxCr - minCr) >= 12
    }
}

/**
 * 从 ARGB 像素数组提取指定通道灰度图（相册静态图路径，支持复用缓冲）。
 * @param argb 行优先 ARGB 像素数组。
 * @param width 图像宽度。
 * @param height 图像高度。
 * @param mode 提取模式，默认亮度。
 * @param reusable 上一张复用的灰度图；可为 null。
 * @return 灰度图；参数非法返回空图。
 */
fun qcGrayFromArgb(
    argb: IntArray,
    width: Int,
    height: Int,
    mode: QCChannelMode = QCChannelMode.LUMA,
    reusable: QCGrayImage? = null
): QCGrayImage {
    if (width <= 0 || height <= 0 || argb.size < width * height) return QCGrayImage()
    val gray = if (reusable != null && reusable.width == width && reusable.height == height) reusable
    else QCGrayImage(width, height)
    val dst = gray.pix
    val count = width * height
    for (i in 0 until count) {
        val c = argb[i]
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val value = when (mode) {
            QCChannelMode.LUMA -> (19595 * r + 38470 * g + 7471 * b + 32768) shr 16
            QCChannelMode.RED -> r
            QCChannelMode.GREEN -> g
            QCChannelMode.BLUE -> b
            QCChannelMode.SATURATION -> {
                val mx = maxOf(r, g, b)
                val mn = minOf(r, g, b)
                if (mx == 0) 0 else (mx - mn) * 255 / mx
            }
        }
        dst[i] = value.coerceIn(0, 255).toByte()
    }
    return gray
}

/**
 * 按 90° 倍数旋转灰度图，用于把相机传感器方向校正为屏幕显示方向。
 * @param gray 输入灰度图。
 * @param quarterTurns 顺时针 90° 旋转次数（0..3）。
 * @return 旋转后的新灰度图；输入为空返回空图。
 */
fun qcRotateGray90(gray: QCGrayImage, quarterTurns: Int): QCGrayImage {
    if (gray.isEmpty) return QCGrayImage()
    val turns = ((quarterTurns % 4) + 4) % 4
    if (turns == 0) return gray
    val dw = if (turns % 2 == 0) gray.width else gray.height
    val dh = if (turns % 2 == 0) gray.height else gray.width
    val out = QCGrayImage(dw, dh)
    for (y in 0 until gray.height) {
        for (x in 0 until gray.width) {
            val dx: Int
            val dy: Int
            when (turns) {
                1 -> { dx = gray.height - 1 - y; dy = x }
                2 -> { dx = gray.width - 1 - x; dy = gray.height - 1 - y }
                else -> { dx = y; dy = gray.width - 1 - x }
            }
            out.pix[dy * dw + dx] = gray.pix[y * gray.width + x]
        }
    }
    return out
}

/**
 * 按 ROI 矩形裁剪灰度图，自动钳制到图像边界。
 * @param gray 输入灰度图。
 * @param rect 裁剪矩形（右/下开区间）。
 * @return 裁剪后的新灰度图；矩形非法或为空返回空图。
 */
fun qcCropGrayToRect(gray: QCGrayImage, rect: QCIntRect): QCGrayImage {
    if (gray.isEmpty || rect.isEmpty) return QCGrayImage()
    val l = rect.left.coerceIn(0, gray.width)
    val t = rect.top.coerceIn(0, gray.height)
    val r = rect.right.coerceIn(l, gray.width)
    val b = rect.bottom.coerceIn(t, gray.height)
    if (r <= l || b <= t) return QCGrayImage()
    return gray.crop(l, t, r, b)
}

/**
 * 计算灰度图的低分辨率亮度签名（默认 8×8 网格均值），用于相邻相机帧去重。
 * 对轻微噪声与曝光变化不敏感；两帧签名平均绝对差小于阈值时可判定为重复画面。
 * @param gray 输入灰度图。
 * @param grid 网格边长，默认 8。
 * @return 长度 grid*grid 的亮度签名；空图返回全零数组。
 */
fun qcFrameSignature(gray: QCGrayImage, grid: Int = 8): IntArray {
    val out = IntArray(grid * grid)
    if (gray.isEmpty || grid <= 0) return out
    for (gy in 0 until grid) {
        val y0 = gy * gray.height / grid
        val y1 = maxOf(y0 + 1, (gy + 1) * gray.height / grid)
        for (gx in 0 until grid) {
            val x0 = gx * gray.width / grid
            val x1 = maxOf(x0 + 1, (gx + 1) * gray.width / grid)
            var sum = 0L
            var count = 0
            for (y in y0 until minOf(y1, gray.height)) {
                val off = y * gray.width
                for (x in x0 until minOf(x1, gray.width)) {
                    sum += gray.pix[off + x].toInt() and 0xFF
                    count++
                }
            }
            out[gy * grid + gx] = if (count > 0) (sum / count).toInt() else 0
        }
    }
    return out
}

/** 计算两个亮度签名的平均绝对差（0..255）；数组长度不一致返回 255。 */
fun qcSignatureDistance(a: IntArray, b: IntArray): Double {
    if (a.isEmpty() || a.size != b.size) return 255.0
    var sum = 0
    for (i in a.indices) sum += abs(a[i] - b[i])
    return sum.toDouble() / a.size
}

/**
 * 将相机图像坐标系中的点映射到预览视图显示坐标系。
 * 支持 FILL_CENTER（居中铺满裁剪）与 FIT_CENTER（居中完整显示留边）。
 * @param p 图像像素坐标点。
 * @param imageWidth 图像宽度。
 * @param imageHeight 图像高度。
 * @param viewWidth 预览视图宽度。
 * @param viewHeight 预览视图高度。
 * @param scaleType 预览缩放类型。
 * @return 视图坐标系中的点。
 */
fun qcMapImagePointToView(
    p: QCPoint,
    imageWidth: Int,
    imageHeight: Int,
    viewWidth: Int,
    viewHeight: Int,
    scaleType: QCScannerScaleType = QCScannerScaleType.FILL_CENTER
): QCPoint {
    if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return QCPoint()
    val scale: Double
    val offsetX: Double
    val offsetY: Double
    when (scaleType) {
        QCScannerScaleType.FILL_CENTER -> {
            scale = maxOf(viewWidth.toDouble() / imageWidth, viewHeight.toDouble() / imageHeight)
            offsetX = (viewWidth - imageWidth * scale) * 0.5
            offsetY = (viewHeight - imageHeight * scale) * 0.5
        }
        QCScannerScaleType.FIT_CENTER -> {
            scale = minOf(viewWidth.toDouble() / imageWidth, viewHeight.toDouble() / imageHeight)
            offsetX = (viewWidth - imageWidth * scale) * 0.5
            offsetY = (viewHeight - imageHeight * scale) * 0.5
        }
    }
    return QCPoint(p.x * scale + offsetX, p.y * scale + offsetY)
}

/**
 * 把相机图像像素坐标下的四角四边形换算为预览容器坐标中的外接矩形。
 * 预览使用等比填充（FILL_CENTER），缓冲区已随预览方向旋转，二者方向一致。
 * @param quad 结果四角像素坐标。
 * @param bufferWidth 相机图像宽度（像素）。
 * @param bufferHeight 相机图像高度（像素）。
 * @param viewWidth 预览容器宽度。
 * @param viewHeight 预览容器高度。
 * @param scaleType 预览缩放类型。
 * @return 预览容器坐标下的外接矩形；尺寸无效时返回空矩形。
 */
fun qcPreviewRectForQuad(
    quad: QCQuad,
    bufferWidth: Int,
    bufferHeight: Int,
    viewWidth: Int,
    viewHeight: Int,
    scaleType: QCScannerScaleType = QCScannerScaleType.FILL_CENTER
): QCFloatRect {
    if (bufferWidth <= 0 || bufferHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return QCFloatRect()
    val tl = qcMapImagePointToView(quad.p[0], bufferWidth, bufferHeight, viewWidth, viewHeight, scaleType)
    val tr = qcMapImagePointToView(quad.p[1], bufferWidth, bufferHeight, viewWidth, viewHeight, scaleType)
    val br = qcMapImagePointToView(quad.p[2], bufferWidth, bufferHeight, viewWidth, viewHeight, scaleType)
    val bl = qcMapImagePointToView(quad.p[3], bufferWidth, bufferHeight, viewWidth, viewHeight, scaleType)
    val minX = minOf(tl.x, tr.x, br.x, bl.x)
    val maxX = maxOf(tl.x, tr.x, br.x, bl.x)
    val minY = minOf(tl.y, tr.y, br.y, bl.y)
    val maxY = maxOf(tl.y, tr.y, br.y, bl.y)
    return QCFloatRect(minX, minY, maxX - minX, maxY - minY)
}

/** 计算四点包围矩形（像素整数坐标，右/下向上取整）。 */
fun qcBoundingRectOf(points: Array<QCPoint>): QCIntRect {
    if (points.isEmpty()) return QCIntRect(0, 0, 0, 0)
    var minX = Double.MAX_VALUE
    var minY = Double.MAX_VALUE
    var maxX = -Double.MAX_VALUE
    var maxY = -Double.MAX_VALUE
    for (p in points) {
        minX = minOf(minX, p.x)
        minY = minOf(minY, p.y)
        maxX = maxOf(maxX, p.x)
        maxY = maxOf(maxY, p.y)
    }
    return QCIntRect(floor(minX).toInt(), floor(minY).toInt(), ceil(maxX).toInt(), ceil(maxY).toInt())
}

/**
 * 检测画面四周是否存在大面积纯白/纯黑留白或黑边，并返回裁掉背景后的内容区域。
 * 用于全屏展示方形测试图、屏幕录制黑边或白底低对比二维码时，避免大留白干扰局部阈值并缩短检测耗时。
 * @param gray 当前帧灰度图。
 * @return 内容区域像素矩形；无显著边框或画面过小时返回 null。
 */
fun qcContentCropRect(gray: QCGrayImage): QCIntRect? {
    if (gray.isEmpty || gray.width < 128 || gray.height < 128) return null
    val w = gray.width
    val h = gray.height
    val pix = gray.pix
    val needCol = ceil(h.toDouble() * 0.98).toInt()
    var left = 0
    var right = w - 1
    var top = 0
    var bottom = h - 1
    while (left <= right) {
        var cnt = 0
        for (y in 0 until h) {
            val v = pix[y * w + left].toInt() and 0xFF
            if (v <= 15 || v >= 240) cnt++
        }
        if (cnt < needCol) break
        left++
    }
    while (right >= left) {
        var cnt = 0
        for (y in 0 until h) {
            val v = pix[y * w + right].toInt() and 0xFF
            if (v <= 15 || v >= 240) cnt++
        }
        if (cnt < needCol) break
        right--
    }
    if (right < left) return null
    val rowSpan = right - left + 1
    val needRowSpan = ceil(rowSpan.toDouble() * 0.98).toInt()
    while (top <= bottom) {
        var cnt = 0
        val rowOff = top * w
        for (x in left..right) {
            val v = pix[rowOff + x].toInt() and 0xFF
            if (v <= 15 || v >= 240) cnt++
        }
        if (cnt < needRowSpan) break
        top++
    }
    while (bottom >= top) {
        var cnt = 0
        val rowOff = bottom * w
        for (x in left..right) {
            val v = pix[rowOff + x].toInt() and 0xFF
            if (v <= 15 || v >= 240) cnt++
        }
        if (cnt < needRowSpan) break
        bottom--
    }
    if (bottom < top) return null
    val cw = right - left + 1
    val ch = bottom - top + 1
    if (cw < 64 || ch < 64) return null
    val oldArea = w.toDouble() * h.toDouble()
    val newArea = cw.toDouble() * ch.toDouble()
    // 只有明显裁掉至少 15% 画面面积时才启用兜底，避免对普通恰好带白边的二维码做无意义裁剪。
    if (newArea > oldArea * 0.85) return null
    val x1 = right + 1
    val y1 = bottom + 1
    return if ((x1 - left) >= 64 && (y1 - top) >= 64) QCIntRect(left, top, x1, y1) else null
}

/**
 * 过滤出已成功解码的结果并保持原顺序；Auto 档会带 returnUnreadableDetections，需要剔除不可读候选。
 * @param results 检测返回的全部结果，可为 null。
 * @return 仅包含 decoded == true 的结果列表；无结果时返回空列表。
 */
fun qcDecodedResults(results: List<QCDetectorResult>?): List<QCDetectorResult> {
    if (results == null) return emptyList()
    return results.filter { it.decoded }
}

/**
 * 按多码策略从检测结果中选择唯一可解码结果；多码模式才可能返回多个候选。
 * 默认优先离画面中心最近的二维码，距离相同取包围盒面积更大的结果；preferLargest 为 true 时优先面积最大。
 * @param results 检测结果列表。
 * @param width 相机图像宽度（像素）。
 * @param height 相机图像高度（像素）。
 * @param preferLargest 是否优先选择包围盒面积最大者（对应 LARGEST 策略）。
 * @return 选中的唯一解码结果；无可用结果返回 null。
 */
fun qcPreferredDecodedResult(
    results: List<QCDetectorResult>?,
    width: Int,
    height: Int,
    preferLargest: Boolean
): QCDetectorResult? {
    if (results.isNullOrEmpty()) return null
    val cx = width.toDouble() * 0.5
    val cy = height.toDouble() * 0.5
    var best: QCDetectorResult? = null
    var bestDist2 = 0.0
    var bestArea = 0.0
    for (r in results) {
        if (!r.decoded) continue
        val box = qcQuadBoundingBox(r.quad)
        val bw = max(0.0, box.maxX - box.minX)
        val bh = max(0.0, box.maxY - box.minY)
        val area = bw * bh
        val dx = (box.minX + box.maxX) * 0.5 - cx
        val dy = (box.minY + box.maxY) * 0.5 - cy
        val dist2 = dx * dx + dy * dy
        if (best == null) {
            best = r
            bestDist2 = dist2
            bestArea = area
            continue
        }
        var better = false
        if (preferLargest) {
            if (area > bestArea + 1e-6) {
                better = true
            } else if (abs(area - bestArea) <= 1e-6 && dist2 < bestDist2 - 1e-6) {
                better = true
            }
        } else {
            if (dist2 < bestDist2 - 1e-6) {
                better = true
            } else if (abs(dist2 - bestDist2) <= 1e-6 && area > bestArea + 1e-6) {
                better = true
            }
        }
        if (better) {
            best = r
            bestDist2 = dist2
            bestArea = area
        }
    }
    return best
}

/**
 * 从一帧检测结果中提取未解码候选的包围盒（含外扩运动余量），转换为归一化坐标并去重。
 * @param results 当前帧检测结果列表，可能包含 decoded = false 的候选。
 * @param gray 当前帧灰度图像，用于归一化与边界裁剪。
 * @return 归一化坐标矩形列表，最多 3 个。
 */
fun qcNormalizedROIsFromResults(results: List<QCDetectorResult>?, gray: QCGrayImage?): List<QCFloatRect> {
    val out = mutableListOf<QCFloatRect>()
    if (results.isNullOrEmpty() || gray == null) return out
    val gw = gray.width.toDouble()
    val gh = gray.height.toDouble()
    if (gw <= 0.0 || gh <= 0.0) return out
    for (r in results) {
        if (r.decoded) continue
        val box = qcQuadBoundingBox(r.quad)
        if (!box.minX.isFinite() || !box.minY.isFinite() || !box.maxX.isFinite() || !box.maxY.isFinite()) continue
        val bw = box.maxX - box.minX
        val bh = box.maxY - box.minY
        if (bw < 6.0 || bh < 6.0) continue
        // 外扩 35% 以覆盖帧间轻微位移和倾斜，同时保留二维码静区。
        val pad = max(12.0, 0.35 * max(bw, bh))
        val x0 = max(0.0, box.minX - pad)
        val y0 = max(0.0, box.minY - pad)
        val x1 = min(gw, box.maxX + pad)
        val y1 = min(gh, box.maxY + pad)
        if (x1 - x0 < 12.0 || y1 - y0 < 12.0) continue
        val norm = QCFloatRect(x0 / gw, y0 / gh, (x1 - x0) / gw, (y1 - y0) / gh)
        var duplicate = false
        for (existing in out) {
            if (qcRectContains(existing, norm.centerX, norm.centerY) ||
                qcRectContains(norm, existing.centerX, existing.centerY)) {
                duplicate = true
                break
            }
        }
        if (!duplicate) out.add(norm)
        if (out.size >= 3) break
    }
    return out
}

/** 判断矩形是否包含指定点（边界算包含）。 */
private fun qcRectContains(rect: QCFloatRect, x: Double, y: Double): Boolean =
    x >= rect.x && x <= rect.maxX && y >= rect.y && y <= rect.maxY

/**
 * 将归一化矩形裁剪到 [0, 1] 范围内。
 * @param rect 归一化坐标矩形。
 * @return 裁剪后的矩形；非法或为空时返回空矩形。
 */
fun qcClampNormalizedRect(rect: QCFloatRect): QCFloatRect {
    val x0 = max(0.0, rect.x)
    val y0 = max(0.0, rect.y)
    val x1 = min(1.0, rect.maxX)
    val y1 = min(1.0, rect.maxY)
    if (x1 <= x0 || y1 <= y0) return QCFloatRect()
    return QCFloatRect(x0, y0, x1 - x0, y1 - y0)
}

/**
 * 按归一化边距外扩矩形，并裁剪到 [0, 1]。
 * @param rect 归一化坐标矩形。
 * @param margin 四边外扩的归一化边距。
 * @return 外扩并裁剪后的矩形。
 */
fun qcExpandNormalizedRect(rect: QCFloatRect, margin: Double): QCFloatRect =
    // QCFloatRect.inset 的正值表示外扩（与 iOS 调用 CGRectInset 传 -margin 的语义一致）。
    qcClampNormalizedRect(rect.inset(margin, margin))

/**
 * 计算两个归一化矩形的交并比（IoU），用于候选与已有跟踪条目关联。
 * @param a 矩形 A。
 * @param b 矩形 B。
 * @return IoU，范围 0..1。
 */
fun qcRectIoU(a: QCFloatRect, b: QCFloatRect): Double {
    if (a.isEmpty || b.isEmpty) return 0.0
    val interW = min(a.maxX, b.maxX) - max(a.x, b.x)
    val interH = min(a.maxY, b.maxY) - max(a.y, b.y)
    if (interW <= 0.0 || interH <= 0.0) return 0.0
    val interArea = interW * interH
    val areaA = a.width * a.height
    val areaB = b.width * b.height
    val unionArea = areaA + areaB - interArea
    if (unionArea <= 1e-12) return 0.0
    return interArea / unionArea
}

/**
 * 计算灰度补丁的清晰度评分（中心差分梯度能量，按采样点均值归一化）。
 * 只做稀疏采样（约 96x96 网格），单帧开销仅数千次整数运算，用于多帧间挑选更清晰的 ROI 补丁。
 * @param image 灰度补丁图像。
 * @return 清晰度评分；无效图像返回 0。
 */
fun qcPatchSharpness(image: QCGrayImage?): Double {
    if (image == null || image.width < 8 || image.height < 8 || image.isEmpty) return 0.0
    val w = image.width
    val h = image.height
    val pix = image.pix
    val step = max(1, min(w, h) / 96)
    var sum = 0.0
    var count = 0L
    var y = step
    while (y < h - step) {
        val row = y * w
        val rowUp = (y - step) * w
        val rowDown = (y + step) * w
        var x = step
        while (x < w - step) {
            val gx = (pix[row + x + step].toInt() and 0xFF) - (pix[row + x - step].toInt() and 0xFF)
            val gy = (pix[rowDown + x].toInt() and 0xFF) - (pix[rowUp + x].toInt() and 0xFF)
            sum += (gx * gx + gy * gy).toDouble()
            count++
            x += step
        }
        y += step
    }
    return if (count > 0) sum / count.toDouble() else 0.0
}

/**
 * 将裁剪图内的识别结果平移回原始相机帧坐标系。
 * @param result 裁剪图内解码得到的结果。
 * @param offsetX 裁剪区域在原图中的左上角 X 像素坐标。
 * @param offsetY 裁剪区域在原图中的左上角 Y 像素坐标。
 * @return 平移四角坐标后的新结果对象。
 */
fun qcResultByOffset(result: QCDetectorResult, offsetX: Int, offsetY: Int): QCDetectorResult {
    val quad = QCQuad(Array(4) { i ->
        QCPoint(result.quad.p[i].x + offsetX, result.quad.p[i].y + offsetY)
    })
    return result.copy(quad = quad)
}

/**
 * 将历史最佳 ROI 补丁上的识别结果按归一化矩形映射回当前灰度帧坐标。
 * @param result 补丁图内解码得到的结果。
 * @param patchWidth 补丁图宽度（像素）。
 * @param patchHeight 补丁图高度（像素）。
 * @param targetNormRect 补丁对应的当前帧归一化矩形。
 * @param targetGray 当前帧灰度图，用于换算像素坐标。
 * @return 映射到当前帧坐标系的新结果对象；参数非法返回 null。
 */
fun qcResultMappedFromPatch(
    result: QCDetectorResult?,
    patchWidth: Int,
    patchHeight: Int,
    targetNormRect: QCFloatRect,
    targetGray: QCGrayImage?
): QCDetectorResult? {
    if (result == null || patchWidth <= 0 || patchHeight <= 0 || targetGray == null ||
        targetGray.width <= 0 || targetGray.height <= 0) return null
    val gw = targetGray.width.toDouble()
    val gh = targetGray.height.toDouble()
    val quad = QCQuad(Array(4) { i ->
        val nx = targetNormRect.x + (result.quad.p[i].x / patchWidth.toDouble()) * targetNormRect.width
        val ny = targetNormRect.y + (result.quad.p[i].y / patchHeight.toDouble()) * targetNormRect.height
        QCPoint(nx * gw, ny * gh)
    })
    return result.copy(quad = quad)
}
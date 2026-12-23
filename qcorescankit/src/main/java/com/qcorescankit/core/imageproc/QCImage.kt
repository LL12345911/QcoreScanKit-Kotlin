/*
 * QCImage.kt
 * QcoreScanKit-Kotlin
 *
 * 8 位灰度图容器、积分图、位矩阵与边界游标。
 * 等价移植自 iOS QcoreScanKit/Core/ImageProc/QCImage.h/.m 与 QCImageProc.h/.m。
 */
package com.qcorescankit.core.imageproc

import kotlin.math.*

/** 提取到灰度图时使用的通道 / 投影模式。 */
enum class QCChannelMode(val value: Int) {
    LUMA(0), RED(1), GREEN(2), BLUE(3), SATURATION(4);

    companion object {
        fun from(value: Int): QCChannelMode = entries.getOrElse(value) { LUMA }
    }
}

/** 行优先 8 位单通道灰度图（1 = 黑在二值矩阵中另计；灰度 0=黑，255=白）。 */
class QCGrayImage(val width: Int = 0, val height: Int = 0) {
    val pix: ByteArray = if (width > 0 && height > 0) ByteArray(width * height) else ByteArray(0)
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    companion object {
        fun fromBytes(bytes: ByteArray?, width: Int, height: Int): QCGrayImage {
            if (bytes == null || width <= 0 || height <= 0 || bytes.size < width * height) return QCGrayImage()
            val g = QCGrayImage(width, height)
            System.arraycopy(bytes, 0, g.pix, 0, width * height)
            return g
        }

        /** 从 ARGB 像素数组提取指定通道灰度（含 JPEG EXIF 方向校正后的调用方数据）。 */
        fun fromArgb(argb: IntArray, width: Int, height: Int, mode: QCChannelMode): QCGrayImage {
            if (width <= 0 || height <= 0 || argb.size < width * height) return QCGrayImage()
            val g = QCGrayImage(width, height)
            for (i in 0 until width * height) {
                val c = argb[i]
                val r = (c shr 16) and 0xFF
                val gr = (c shr 8) and 0xFF
                val b = c and 0xFF
                g.pix[i] = when (mode) {
                    QCChannelMode.LUMA -> ((19595 * r + 38470 * gr + 7471 * b + 32768) shr 16).toByte()
                    QCChannelMode.RED -> r.toByte()
                    QCChannelMode.GREEN -> gr.toByte()
                    QCChannelMode.BLUE -> b.toByte()
                    QCChannelMode.SATURATION -> {
                        val mx = max(r, max(gr, b))
                        val mn = min(r, min(gr, b))
                        if (mx == 0) 0 else ((mx - mn) * 255 / mx).toByte()
                    }
                }
            }
            return g
        }
    }

    /** 读取 (x, y) 像素，坐标越界时钳制到图像边界；空图返回 0。 */
    fun pixelAt(x: Int, y: Int): Int {
        if (isEmpty) return 0
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        return pix[cy * width + cx].toInt() and 0xFF
    }

    /** 双线性插值采样（子像素坐标），越界按边缘钳制；空图返回 0。 */
    fun sampleBilinear(x: Double, y: Double): Double {
        if (isEmpty) return 0.0
        val cx = x.coerceIn(0.0, width - 1.0)
        val cy = y.coerceIn(0.0, height - 1.0)
        val x0 = floor(cx).toInt().coerceIn(0, width - 1)
        val y0 = floor(cy).toInt().coerceIn(0, height - 1)
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val tx = cx - x0
        val ty = cy - y0
        val p00 = pixelAt(x0, y0).toDouble()
        val p10 = pixelAt(x1, y0).toDouble()
        val p01 = pixelAt(x0, y1).toDouble()
        val p11 = pixelAt(x1, y1).toDouble()
        return (p00 * (1 - tx) + p10 * tx) * (1 - ty) + (p01 * (1 - tx) + p11 * tx) * ty
    }

    fun inverted(): QCGrayImage {
        if (isEmpty) return QCGrayImage()
        val out = QCGrayImage(width, height)
        for (i in pix.indices) out.pix[i] = (255 - (pix[i].toInt() and 0xFF)).toByte()
        return out
    }

    fun cloneImage(): QCGrayImage = fromBytes(pix, width, height)

    /** 裁剪 [x0, x1) x [y0, y1)，自动钳制到图像边界。 */
    fun crop(x0: Int, y0: Int, x1: Int, y1: Int): QCGrayImage {
        if (isEmpty) return QCGrayImage()
        val ax = x0.coerceIn(0, width)
        val ay = y0.coerceIn(0, height)
        val bx = x1.coerceIn(0, width)
        val by = y1.coerceIn(0, height)
        if (bx <= ax || by <= ay) return QCGrayImage()
        val out = QCGrayImage(bx - ax, by - ay)
        for (y in ay until by) {
            System.arraycopy(pix, y * width + ax, out.pix, (y - ay) * out.width, out.width)
        }
        return out
    }
}

/**
 * 行优先 8 位 RGBA 彩色图像容器（每像素 4 字节：R、G、B、A）。
 * 供隐藏式数字水印等需要保留彩色信息的模块使用；与 iOS QCWatermark 的 RGBA8 像素缓冲区等价。
 * 像素按行优先连续排列，索引为 (y * width + x) * 4；透明区域由调用方在读取时铺白底。
 */
class QCRGBAImage(val width: Int = 0, val height: Int = 0) {
    /** RGBA8 像素缓冲区；空图时长度为 0。 */
    val pix: ByteArray = if (width > 0 && height > 0) ByteArray(width * height * 4) else ByteArray(0)

    /** 图像是否为空（宽或高 <= 0）。 */
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    /**
     * 从 ARGB 像素数组构造 RGBA 图像。
     * @param argb 行优先 ARGB 像素数组，长度至少为 width * height。
     * @param width 图像宽度。
     * @param height 图像高度。
     * @return 新建 RGBA 图像；输入非法时返回空图。
     */
    fun cloneFromArgb(argb: IntArray, width: Int, height: Int): QCRGBAImage {
        if (width <= 0 || height <= 0 || argb.size < width * height) return QCRGBAImage()
        val out = QCRGBAImage(width, height)
        for (i in 0 until width * height) {
            val c = argb[i]
            val off = i * 4
            out.pix[off] = ((c shr 16) and 0xFF).toByte()
            out.pix[off + 1] = ((c shr 8) and 0xFF).toByte()
            out.pix[off + 2] = (c and 0xFF).toByte()
            out.pix[off + 3] = ((c ushr 24) and 0xFF).toByte()
        }
        return out
    }

    /**
     * 拷贝当前 RGBA 图像，返回同尺寸独立缓冲区。
     * @return 深拷贝后的新图像。
     */
    fun cloneImage(): QCRGBAImage {
        val out = QCRGBAImage(width, height)
        if (pix.isNotEmpty()) System.arraycopy(pix, 0, out.pix, 0, pix.size)
        return out
    }
}

/** 稠密二值网格，每像素 1 字节（1 = 黑，0 = 白）。 */
class QCBitMatrix(val width: Int = 0, val height: Int = 0) {
    val bits: ByteArray = if (width > 0 && height > 0) ByteArray(width * height) else ByteArray(0)

    fun isIn(x: Int, y: Int): Boolean = x >= 0 && y >= 0 && x < width && y < height

    fun get(x: Int, y: Int): Boolean = isIn(x, y) && bits[y * width + x].toInt() != 0

    fun set(black: Boolean, x: Int, y: Int) {
        if (isIn(x, y)) bits[y * width + x] = if (black) 1 else 0
    }

    fun invert() {
        for (i in bits.indices) bits[i] = if (bits[i].toInt() != 0) 0 else 1
    }

    fun cloneMatrix(): QCBitMatrix {
        val out = QCBitMatrix(width, height)
        System.arraycopy(bits, 0, out.bits, 0, bits.size)
        return out
    }

    fun clearRect(x0: Int, y0: Int, x1: Int, y1: Int) {
        val ax = x0.coerceIn(0, width)
        val ay = y0.coerceIn(0, height)
        val bx = x1.coerceIn(0, width)
        val by = y1.coerceIn(0, height)
        for (y in ay until by) {
            java.util.Arrays.fill(bits, y * width + ax, y * width + bx, 0)
        }
    }

    fun rowSlice(y: Int): ByteArray? =
        if (y in 0 until height) bits.copyOfRange(y * width, (y + 1) * width) else null
}

/** 像素强度及其平方的二维前缀和，四周各补 1 像素零边。 */
class QCIntegralImage(val g: QCGrayImage?, sumOnly: Boolean = false) {
    val width: Int = g?.width ?: 0
    val height: Int = g?.height ?: 0
    private val stride = width + 1
    val sum: LongArray = if (width > 0 && height > 0) LongArray((width + 1) * (height + 1)) else LongArray(0)
    val sqSum: LongArray? = if (!sumOnly && width > 0 && height > 0) LongArray((width + 1) * (height + 1)) else null

    init {
        if (g != null && !g.isEmpty && sum.isNotEmpty()) {
            val sq = sqSum
            for (y in 0 until height) {
                var rowSum = 0L
                var rowSqSum = 0L
                val imgOff = y * width
                val sumOff = (y + 1) * stride
                val prevOff = y * stride
                for (x in 0 until width) {
                    val p = (g.pix[imgOff + x].toInt() and 0xFF).toLong()
                    rowSum += p
                    if (sq != null) rowSqSum += p * p
                    sum[sumOff + x + 1] = sum[prevOff + x + 1] + rowSum
                    if (sq != null) sq[sumOff + x + 1] = sq[prevOff + x + 1] + rowSqSum
                }
            }
        }
    }

    /** 半开矩形 [x0, x1) x [y0, y1) 的像素和（钳制到边界）。 */
    fun rectSum(x0: Int, y0: Int, x1: Int, y1: Int): Long {
        if (sum.isEmpty()) return 0L
        val ax = x0.coerceIn(0, width)
        val ay = y0.coerceIn(0, height)
        val bx = x1.coerceIn(0, width)
        val by = y1.coerceIn(0, height)
        if (bx <= ax || by <= ay) return 0L
        return sum[by * stride + bx] - sum[ay * stride + bx] - sum[by * stride + ax] + sum[ay * stride + ax]
    }

    /** 半开矩形内像素的均值与总体标准差。 */
    fun rectMeanStd(x0: Int, y0: Int, x1: Int, y1: Int): Pair<Double, Double> {
        val ax = x0.coerceIn(0, width)
        val ay = y0.coerceIn(0, height)
        val bx = x1.coerceIn(0, width)
        val by = y1.coerceIn(0, height)
        val area = (bx - ax) * (by - ay)
        if (area <= 0 || sum.isEmpty()) return Pair(0.0, 0.0)
        val s = rectSum(ax, ay, bx, by)
        val mean = s.toDouble() / area
        val sq = sqSum
        if (sq == null) return Pair(mean, 0.0)
        val s2 = sq[by * stride + bx] - sq[ay * stride + bx] - sq[by * stride + ax] + sq[ay * stride + ax]
        val variance = max(0.0, s2.toDouble() / area - mean * mean)
        return Pair(mean, sqrt(variance))
    }
}

/** 屏幕坐标系（+X 右，+Y 下）的四方向。 */
enum class QCDirection(val value: Int) {
    RIGHT(0), DOWN(1), LEFT(2), UP(3);

    fun left(): QCDirection = entries[(value + 3) % 4]
    fun right(): QCDirection = entries[(value + 1) % 4]
    fun back(): QCDirection = entries[(value + 2) % 4]
    val dx: Int get() = when (this) { RIGHT -> 1; LEFT -> -1; else -> 0 }
    val dy: Int get() = when (this) { DOWN -> 1; UP -> -1; else -> 0 }
}

/** 浮点射线游标（位矩阵上的子像素步进）。 */
class QCCursorF(
    val img: QCBitMatrix?,
    var x: Double = 0.0,
    var y: Double = 0.0,
    var dx: Double = 0.0,
    var dy: Double = 0.0
) {
    companion object {
        fun make(bm: QCBitMatrix?, x: Double, y: Double, dx: Double, dy: Double): QCCursorF {
            val len = hypot(dx, dy)
            return QCCursorF(bm, x, y, if (len == 0.0) 0.0 else dx / len, if (len == 0.0) 0.0 else dy / len)
        }
    }

    fun isIn(): Boolean {
        val bm = img ?: return false
        val ix = x.toInt()
        val iy = y.toInt()
        return ix >= 0 && iy >= 0 && ix < bm.width && iy < bm.height
    }

    fun isBlack(): Boolean {
        val bm = img ?: return false
        val ix = x.toInt()
        val iy = y.toInt()
        return bm.get(ix, iy)
    }

    fun step(n: Double): Boolean {
        x += dx * n
        y += dy * n
        return isIn()
    }

    fun turnBack() { dx = -dx; dy = -dy }

    /** 步进直到跨过第 nth 次黑白反转；backup 为 true 时到达后回退 1 步。 */
    fun stepToEdge(nth: Int, maxSteps: Int, backup: Boolean): Int {
        val bm = img ?: return 0
        if (nth <= 0 || maxSteps <= 0 || !isIn()) return 0
        var lastBlack = isBlack()
        var count = 0
        for (steps in 1..maxSteps) {
            if (!step(1.0)) return 0
            val curBlack = isBlack()
            if (curBlack != lastBlack) {
                count++
                if (count >= nth) {
                    if (backup) step(-1.0)
                    return steps
                }
                lastBlack = curBlack
            }
        }
        return 0
    }

    /** 从中心黑像素起向正反两向对称读取 5 段 B:W:B:W:B 游程 [w0,w1,w2,w3,w4]。 */
    fun readSymmetricPattern5(maxTotal: Int): IntArray? {
        val bm = img ?: return null
        val limit = if (maxTotal <= 0) bm.width + bm.height else maxTotal
        val sx = x; val sy = y; val sdx = dx; val sdy = dy
        if (!isIn() || !isBlack()) return null

        // 中心黑段宽度：从中心向两侧扩展直到遇到白
        x = sx; y = sy; dx = sdx; dy = sdy
        val fwdBlack = stepToEdge(1, limit, false)
        if (fwdBlack <= 0) return null
        x = sx; y = sy; dx = -sdx; dy = -sdy
        val bwdBlack = stepToEdge(1, limit, false)
        if (bwdBlack <= 0) return null
        val r2 = fwdBlack - 1 + bwdBlack - 1 + 1
        if (r2 <= 0) return null

        // 正向：白段 w3，黑段 w4
        x = sx + sdx * fwdBlack; y = sy + sdy * fwdBlack; dx = sdx; dy = sdy
        if (!isIn() || isBlack()) return null
        val fwdWhite = stepToEdge(1, limit, false)
        if (fwdWhite <= 0) return null
        val r3 = fwdWhite - 1
        x += sdx * fwdWhite; y += sdy * fwdWhite
        if (!isIn() || !isBlack()) return null
        val fwdBlack2 = stepToEdge(1, limit, false)
        if (fwdBlack2 <= 0) return null
        val r4 = fwdBlack2 - 1

        // 反向：白段 w1，黑段 w0
        x = sx - sdx * bwdBlack; y = sy - sdy * bwdBlack; dx = -sdx; dy = -sdy
        if (!isIn() || isBlack()) return null
        val bwdWhite = stepToEdge(1, limit, false)
        if (bwdWhite <= 0) return null
        val r1 = bwdWhite - 1
        x -= sdx * bwdWhite; y -= sdy * bwdWhite
        if (!isIn() || !isBlack()) return null
        val bwdBlack2 = stepToEdge(1, limit, false)
        if (bwdBlack2 <= 0) return null
        val r0 = bwdBlack2 - 1

        if (r0 + r1 + r2 + r3 + r4 > limit) return null
        return intArrayOf(r0, r1, r2, r3, r4)
    }
}

/** 整数网格游标（沿连通区域边界追踪）。 */
class QCCursorI(
    val img: QCBitMatrix?,
    var x: Int = 0,
    var y: Int = 0,
    var dir: QCDirection = QCDirection.RIGHT
) {
    companion object {
        fun make(bm: QCBitMatrix?, x: Int, y: Int, dir: QCDirection) = QCCursorI(bm, x, y, dir)
    }

    fun isIn(): Boolean = img?.isIn(x, y) ?: false
    fun isBlack(): Boolean = img?.get(x, y) ?: false
    fun step(n: Int): Boolean {
        x += dir.dx * n
        y += dir.dy * n
        return isIn()
    }
    fun turnLeft() { dir = dir.left() }
    fun turnRight() { dir = dir.right() }
    fun turnBack() { dir = dir.back() }
    fun edgeAtFront(): Boolean = img?.get(x + dir.dx, y + dir.dy) ?: false
    fun edgeAtBack(): Boolean = img?.get(x - dir.dx, y - dir.dy) ?: false
    fun edgeAtLeft(): Boolean = img?.get(x + dir.left().dx, y + dir.left().dy) ?: false
    fun edgeAtRight(): Boolean = img?.get(x + dir.right().dx, y + dir.right().dy) ?: false

    /** 沿边界前进一步：dir < 0 对比边保持左侧，dir > 0 在右侧；straight 时斜前对比像素不触发转弯。 */
    fun stepAlongEdge(turnDir: Int, straight: Boolean): Boolean {
        if (turnDir < 0) {
            // 对比边在左侧
            if (edgeAtFront() && (!straight || !edgeAtLeft())) {
                if (!step(1)) return false
                turnLeft()
                return true
            }
            if (!edgeAtFront()) {
                turnRight()
                if (!step(1)) return false
                while (!edgeAtFront()) {
                    turnRight()
                    if (!step(1)) return false
                }
            } else {
                if (!step(1)) return false
            }
        } else {
            // 对比边在右侧
            if (edgeAtFront() && (!straight || !edgeAtRight())) {
                if (!step(1)) return false
                turnRight()
                return true
            }
            if (!edgeAtFront()) {
                turnLeft()
                if (!step(1)) return false
                while (!edgeAtFront()) {
                    turnLeft()
                    if (!step(1)) return false
                }
            } else {
                if (!step(1)) return false
            }
        }
        return true
    }
}

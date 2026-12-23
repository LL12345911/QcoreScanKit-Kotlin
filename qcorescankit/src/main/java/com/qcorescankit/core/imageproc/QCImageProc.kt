/*
 * QCImageProc.kt
 * QcoreScanKit-Kotlin
 *
 * 二值化、积分图局部阈值与图像滤波。
 * 等价移植自 iOS QcoreScanKit/Core/ImageProc/QCBinarizer.h 与 QCFilters.h。
 */
package com.qcorescankit.core.imageproc

import kotlin.math.*

private fun clamp(v: Int, lo: Int, hi: Int) = v.coerceIn(lo, hi)
private fun saturatedBackground(minVal: Int, maxVal: Int) = minVal >= 240 || maxVal <= 64

/** ZXing 风格 8x8 分块 min/max/mean 估计 + 5x5 有效块阈值平滑。 */
fun qcHybridBinarizer(g: QCGrayImage, minDynamicRangeArg: Int = -1): QCBitMatrix {
    if (g.isEmpty) return QCBitMatrix()
    val minDynamicRange = if (minDynamicRangeArg < 0) 24 else minDynamicRangeArg
    val blockSize = 8
    val w = g.width
    val h = g.height
    val subW = (w + blockSize - 1) shr 3
    val subH = (h + blockSize - 1) shr 3
    val fullSubW = w shr 3
    val fullSubH = h shr 3
    val pix = g.pix
    val blockCount = subW * subH
    val blackPoints = IntArray(blockCount)
    val minVals = IntArray(blockCount)
    val validPoints = ByteArray(blockCount)

    // 第 1 遍：完整 8x8 块的 sum/min/max 与黑点阈值
    for (by in 0 until fullSubH) {
        val yBase = (by shl 3) * w
        for (bx in 0 until fullSubW) {
            var off = yBase + (bx shl 3)
            var sum = 0
            var sumInner = 0
            var cntInner = 0
            var minVal = 255
            var maxVal = 0
            for (dy in 0 until 8) {
                for (dx in 0 until 8) {
                    val p = pix[off + dx].toInt() and 0xFF
                    sum += p
                    if (p > 15 && p < 240) { sumInner += p; cntInner++ }
                    if (p < minVal) minVal = p
                    if (p > maxVal) maxVal = p
                }
                off += w
            }
            val idx = by * subW + bx
            if (maxVal - minVal <= minDynamicRange) {
                minVals[idx] = minVal
                validPoints[idx] = if (saturatedBackground(minVal, maxVal)) 0 else 1
            } else {
                minVals[idx] = -1
                blackPoints[idx] = if (cntInner > 0) sumInner / cntInner else sum shr 6
                validPoints[idx] = 1
            }
        }
    }

    // 第 2 遍：低动态块阈值传播（仅参考有效邻居）
    for (by in 0 until fullSubH) {
        for (bx in 0 until fullSubW) {
            val idx = by * subW + bx
            val mv = minVals[idx]
            if (mv < 0) continue
            if (validPoints[idx] == 0.toByte()) { blackPoints[idx] = 0; continue }
            var avg = mv shr 1
            var neighborSum = 0
            var neighborCnt = 0
            if (by > 0 && validPoints[(by - 1) * subW + bx] != 0.toByte()) {
                neighborSum += blackPoints[(by - 1) * subW + bx]; neighborCnt++
            }
            if (bx > 0 && validPoints[by * subW + bx - 1] != 0.toByte()) {
                neighborSum += blackPoints[by * subW + bx - 1]; neighborCnt++
            }
            if (by > 0 && bx > 0 && validPoints[(by - 1) * subW + bx - 1] != 0.toByte()) {
                neighborSum += blackPoints[(by - 1) * subW + bx - 1]; neighborCnt++
            }
            if (neighborCnt > 0) {
                val neighborAvg = neighborSum / neighborCnt
                if (mv < neighborAvg) avg = neighborAvg
            }
            blackPoints[idx] = avg
        }
    }

    // 边缘不完整块
    fun calcPartialBlock(bx: Int, by: Int) {
        val x0 = bx shl 3
        val x1 = min(w, x0 + 8)
        val y0 = by shl 3
        val y1 = min(h, y0 + 8)
        var sum = 0; var sumInner = 0; var cntInner = 0
        var minVal = 255; var maxVal = 0
        for (y in y0 until y1) {
            val row = y * w
            for (x in x0 until x1) {
                val p = pix[row + x].toInt() and 0xFF
                sum += p
                if (p > 15 && p < 240) { sumInner += p; cntInner++ }
                if (p < minVal) minVal = p
                if (p > maxVal) maxVal = p
            }
        }
        val count = (x1 - x0) * (y1 - y0)
        val idx = by * subW + bx
        if (count <= 0) { blackPoints[idx] = 0; validPoints[idx] = 0; return }
        var avg = if (cntInner > 0) sumInner / cntInner else sum / count
        if (maxVal - minVal <= minDynamicRange) {
            if (saturatedBackground(minVal, maxVal)) { blackPoints[idx] = 0; validPoints[idx] = 0; return }
            avg = minVal shr 1
            var neighborSum = 0
            var neighborCnt = 0
            if (by > 0 && validPoints[(by - 1) * subW + bx] != 0.toByte()) {
                neighborSum += blackPoints[(by - 1) * subW + bx]; neighborCnt++
            }
            if (bx > 0 && validPoints[by * subW + bx - 1] != 0.toByte()) {
                neighborSum += blackPoints[by * subW + bx - 1]; neighborCnt++
            }
            if (by > 0 && bx > 0 && validPoints[(by - 1) * subW + bx - 1] != 0.toByte()) {
                neighborSum += blackPoints[(by - 1) * subW + bx - 1]; neighborCnt++
            }
            if (neighborCnt > 0) {
                val neighborAvg = neighborSum / neighborCnt
                if (minVal < neighborAvg) avg = neighborAvg
            }
        }
        blackPoints[idx] = avg
        validPoints[idx] = 1
    }

    if (fullSubW < subW) for (by in 0 until subH) calcPartialBlock(fullSubW, by)
    if (fullSubH < subH) for (bx in 0 until fullSubW) calcPartialBlock(bx, fullSubH)

    val out = QCBitMatrix(w, h)
    val bpStride = subW + 1
    val bpPrefix = IntArray(bpStride * (subH + 1))
    val cntPrefix = IntArray(bpStride * (subH + 1))
    for (by in 0 until subH) {
        var rowSum = 0
        var rowCnt = 0
        for (bx in 0 until subW) {
            val idx = by * subW + bx
            if (validPoints[idx] != 0.toByte()) { rowSum += blackPoints[idx]; rowCnt++ }
            bpPrefix[(by + 1) * bpStride + bx + 1] = bpPrefix[by * bpStride + bx + 1] + rowSum
            cntPrefix[(by + 1) * bpStride + bx + 1] = cntPrefix[by * bpStride + bx + 1] + rowCnt
        }
    }

    fun thresholdBlock(bx: Int, by: Int, cx: Int, cy: Int) {
        val sx0 = cx - 2
        val sx1 = cx + 3
        val sy0 = cy - 2
        val sy1 = cy + 3
        val sum5x5 = bpPrefix[sy1 * bpStride + sx1] - bpPrefix[sy0 * bpStride + sx1] -
            bpPrefix[sy1 * bpStride + sx0] + bpPrefix[sy0 * bpStride + sx0]
        val cnt5x5 = cntPrefix[sy1 * bpStride + sx1] - cntPrefix[sy0 * bpStride + sx1] -
            cntPrefix[sy1 * bpStride + sx0] + cntPrefix[sy0 * bpStride + sx0]
        val t = if (cnt5x5 > 0) (sum5x5 + (cnt5x5 shr 1)) / cnt5x5 + 1 else 128
        val px0 = bx shl 3
        val px1 = min(w, px0 + 8)
        val py0 = by shl 3
        val py1 = min(h, py0 + 8)
        for (y in py0 until py1) {
            val off = y * w
            for (x in px0 until px1) {
                out.bits[off + x] = if ((pix[off + x].toInt() and 0xFF) < t) 1 else 0
            }
        }
    }

    if (subW >= 5 && subH >= 5) {
        for (by in 0 until fullSubH) {
            val cy = clamp(by, 2, subH - 3)
            for (bx in 0 until fullSubW) {
                val cx = clamp(bx, 2, subW - 3)
                thresholdBlock(bx, by, cx, cy)
            }
        }
        if (fullSubW < subW) for (by in 0 until subH) {
            val cy = clamp(by, 2, subH - 3)
            thresholdBlock(fullSubW, by, clamp(fullSubW, 2, subW - 3), cy)
        }
        if (fullSubH < subH) for (bx in 0 until fullSubW) {
            val cx = clamp(bx, 2, subW - 3)
            thresholdBlock(bx, fullSubH, cx, clamp(fullSubH, 2, subH - 3))
        }
    } else {
        fun smoothRange(idx: Int, total: Int): IntRange =
            if (total <= 5) 0..(total - 1) else clamp(idx, 2, total - 3).let { it - 2..it + 2 }
        for (by in 0 until subH) {
            val sy = smoothRange(by, subH)
            for (bx in 0 until subW) {
                val sx = smoothRange(bx, subW)
                val sum = bpPrefix[(sy.last + 1) * bpStride + sx.last + 1] - bpPrefix[sy.first * bpStride + sx.last + 1] -
                    bpPrefix[(sy.last + 1) * bpStride + sx.first] + bpPrefix[sy.first * bpStride + sx.first]
                val cnt = cntPrefix[(sy.last + 1) * bpStride + sx.last + 1] - cntPrefix[sy.first * bpStride + sx.last + 1] -
                    cntPrefix[(sy.last + 1) * bpStride + sx.first] + cntPrefix[sy.first * bpStride + sx.first]
                val t = if (cnt > 0) (sum + (cnt shr 1)) / cnt + 1 else 128
                val px0 = bx shl 3; val px1 = min(w, px0 + 8)
                val py0 = by shl 3; val py1 = min(h, py0 + 8)
                for (y in py0 until py1) {
                    val off = y * w
                    for (x in px0 until px1) out.bits[off + x] = if ((pix[off + x].toInt() and 0xFF) < t) 1 else 0
                }
            }
        }
    }
    return out
}

/** Bradley-Roth 自适应均值阈值：pix < mean*(1 - bias) 记为黑。 */
fun qcAdaptiveMeanBinarizer(
    g: QCGrayImage, integArg: QCIntegralImage? = null, windowSizeArg: Int = 15, bias: Double = 0.15
): QCBitMatrix {
    if (g.isEmpty || bias >= 1.0) return QCBitMatrix(g.width, g.height)
    val integ = integArg ?: QCIntegralImage(g, sumOnly = true)
    val windowSize = if (windowSizeArg < 3) 15 else windowSizeArg
    val half = windowSize / 2
    val scale = 1.0 - bias
    val out = QCBitMatrix(g.width, g.height)
    for (y in 0 until g.height) {
        val y0 = (y - half).coerceIn(0, g.height)
        val y1 = (y + half + 1).coerceIn(0, g.height)
        for (x in 0 until g.width) {
            val x0 = (x - half).coerceIn(0, g.width)
            val x1 = (x + half + 1).coerceIn(0, g.width)
            val mean = integ.rectSum(x0, y0, x1, y1).toDouble() / ((x1 - x0) * (y1 - y0))
            val p = g.pixelAt(x, y)
            out.bits[y * g.width + x] = if (p.toDouble() < mean * scale) 1 else 0
        }
    }
    return out
}

/** Sauvola 局部阈值：T = mean*(1 + k*(std/128 - 1))。 */
fun qcSauvolaBinarizer(
    g: QCGrayImage, integArg: QCIntegralImage? = null, windowSizeArg: Int = 15, k: Double = 0.2
): QCBitMatrix {
    if (g.isEmpty) return QCBitMatrix()
    val integ = integArg ?: QCIntegralImage(g)
    val windowSize = if (windowSizeArg < 3) 15 else windowSizeArg
    val half = windowSize / 2
    val out = QCBitMatrix(g.width, g.height)
    for (y in 0 until g.height) {
        val y0 = (y - half).coerceIn(0, g.height)
        val y1 = (y + half + 1).coerceIn(0, g.height)
        for (x in 0 until g.width) {
            val x0 = (x - half).coerceIn(0, g.width)
            val x1 = (x + half + 1).coerceIn(0, g.width)
            val (mean, std) = integ.rectMeanStd(x0, y0, x1, y1)
            val t = mean * (1.0 + k * (std / 128.0 - 1.0))
            out.bits[y * g.width + x] = if (g.pixelAt(x, y).toDouble() < t) 1 else 0
        }
    }
    return out
}

/** 256 桶 Otsu 全局阈值（像素 <= 阈值记为黑）。 */
fun qcGlobalOtsuBinarizer(g: QCGrayImage): QCBitMatrix {
    if (g.isEmpty) return QCBitMatrix()
    val hist = IntArray(256)
    for (p in g.pix) hist[p.toInt() and 0xFF]++
    val total = g.width * g.height
    var sum = 0.0
    for (i in 0 until 256) sum += i.toDouble() * hist[i]
    var sumB = 0.0
    var wB = 0L
    var maxVar = -1.0
    var bestT = 127
    for (t in 0 until 256) {
        wB += hist[t].toLong()
        if (wB == 0L) continue
        val wF = total - wB
        if (wF == 0L) break
        sumB += t.toDouble() * hist[t]
        val mB = sumB / wB
        val mF = (sum - sumB) / wF
        val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
        if (between > maxVar) { maxVar = between; bestT = t }
    }
    val out = QCBitMatrix(g.width, g.height)
    for (i in g.pix.indices) out.bits[i] = if ((g.pix[i].toInt() and 0xFF) <= bestT) 1 else 0
    return out
}

/** 返回 (x, y) 周围 windowSize x windowSize 邻域的局部均值阈值。 */
fun qcLocalThresholdAt(
    g: QCGrayImage, integArg: QCIntegralImage? = null, x: Double, y: Double, windowSize: Int
): Double {
    if (g.isEmpty) return 0.0
    val integ = integArg ?: QCIntegralImage(g, sumOnly = true)
    val half = windowSize / 2.0
    val x0 = max(0, floor(x - half).toInt())
    val y0 = max(0, floor(y - half).toInt())
    val x1 = min(g.width, ceil(x + half).toInt() + 1)
    val y1 = min(g.height, ceil(y + half).toInt() + 1)
    val area = (x1 - x0) * (y1 - y0)
    return if (area <= 0) 0.0 else integ.rectSum(x0, y0, x1, y1).toDouble() / area
}

// ---------------------------------------------------------------------------
// 滤波
// ---------------------------------------------------------------------------

/** 3x3 二项式高斯模糊 [1 2 1; 2 4 2; 1 2 1]/16（边界复制）。 */
fun qcGaussianBlur3x3(g: QCGrayImage): QCGrayImage {
    if (g.isEmpty) return QCGrayImage()
    val out = QCGrayImage(g.width, g.height)
    for (y in 0 until g.height) {
        val ym = (y - 1).coerceIn(0, g.height - 1)
        val yp = (y + 1).coerceIn(0, g.height - 1)
        for (x in 0 until g.width) {
            val xm = (x - 1).coerceIn(0, g.width - 1)
            val xp = (x + 1).coerceIn(0, g.width - 1)
            val v = (g.pixelAt(xm, ym) + 2 * g.pixelAt(x, ym) + g.pixelAt(xp, ym) +
                2 * g.pixelAt(xm, y) + 4 * g.pixelAt(x, y) + 2 * g.pixelAt(xp, y) +
                g.pixelAt(xm, yp) + 2 * g.pixelAt(x, yp) + g.pixelAt(xp, yp) + 8) / 16
            out.pix[y * g.width + x] = v.toByte()
        }
    }
    return out
}

/** 反锐化掩模：out = g + amount*(g - GaussianBlur3x3(g))。 */
fun qcUnsharpMask(g: QCGrayImage, amount: Double = 1.0): QCGrayImage {
    if (g.isEmpty) return QCGrayImage()
    val blur = qcGaussianBlur3x3(g)
    val out = QCGrayImage(g.width, g.height)
    for (i in g.pix.indices) {
        val v = (g.pix[i].toInt() and 0xFF).toDouble() + amount * ((g.pix[i].toInt() and 0xFF) - (blur.pix[i].toInt() and 0xFF))
        out.pix[i] = clamp(round(v).toInt(), 0, 255).toByte()
    }
    return out
}

/** 高斯大半径非锐化掩模（sigma 钳制 0.8..12）。 */
fun qcUnsharpMaskGaussian(g: QCGrayImage, sigmaArg: Double, amount: Double): QCGrayImage {
    if (g.isEmpty) return QCGrayImage()
    val sigma = sigmaArg.coerceIn(0.8, 12.0)
    val radius = max(1, ceil(sigma * 3.0).toInt())
    val kernel = DoubleArray(2 * radius + 1)
    var norm = 0.0
    for (i in -radius..radius) {
        val w = exp(-(i * i).toDouble() / (2.0 * sigma * sigma))
        kernel[i + radius] = w; norm += w
    }
    for (i in kernel.indices) kernel[i] /= norm
    val horiz = QCGrayImage(g.width, g.height)
    for (y in 0 until g.height) {
        for (x in 0 until g.width) {
            var s = 0.0
            for (k in -radius..radius) s += g.pixelAt((x + k).coerceIn(0, g.width - 1), y) * kernel[k + radius]
            horiz.pix[y * g.width + x] = clamp(round(s).toInt(), 0, 255).toByte()
        }
    }
    val blur = QCGrayImage(g.width, g.height)
    for (y in 0 until g.height) {
        for (x in 0 until g.width) {
            var s = 0.0
            for (k in -radius..radius) s += horiz.pixelAt(x, (y + k).coerceIn(0, g.height - 1)) * kernel[k + radius]
            blur.pix[y * g.width + x] = clamp(round(s).toInt(), 0, 255).toByte()
        }
    }
    val out = QCGrayImage(g.width, g.height)
    for (i in g.pix.indices) {
        val v = (g.pix[i].toInt() and 0xFF).toDouble() +
            amount * ((g.pix[i].toInt() and 0xFF) - (blur.pix[i].toInt() and 0xFF))
        out.pix[i] = clamp(round(v).toInt(), 0, 255).toByte()
    }
    return out
}

/** 4 邻域拉普拉斯锐化。 */
fun qcLaplacianSharpen(g: QCGrayImage, strength: Double): QCGrayImage {
    if (g.isEmpty) return QCGrayImage()
    val out = QCGrayImage(g.width, g.height)
    for (y in 0 until g.height) {
        for (x in 0 until g.width) {
            val p = g.pixelAt(x, y)
            val lap = 4 * p - g.pixelAt(x, y - 1) - g.pixelAt(x, y + 1) - g.pixelAt(x - 1, y) - g.pixelAt(x + 1, y)
            out.pix[y * g.width + x] = clamp(round(p + strength * lap).toInt(), 0, 255).toByte()
        }
    }
    return out
}

/** 3x3 / 5x5 中值滤波（边界复制）。 */
fun qcMedianFilter(g: QCGrayImage, size: Int = 3): QCGrayImage {
    if (g.isEmpty) return QCGrayImage()
    val half = size / 2
    val out = QCGrayImage(g.width, g.height)
    val win = IntArray(size * size)
    for (y in 0 until g.height) {
        for (x in 0 until g.width) {
            var idx = 0
            for (dy in -half..half) {
                val cy = (y + dy).coerceIn(0, g.height - 1)
                for (dx in -half..half) {
                    win[idx++] = g.pixelAt((x + dx).coerceIn(0, g.width - 1), cy)
                }
            }
            java.util.Arrays.sort(win)
            out.pix[y * g.width + x] = win[win.size / 2].toByte()
        }
    }
    return out
}

fun qcMedianFilter3x3(g: QCGrayImage) = qcMedianFilter(g, 3)
fun qcMedianFilter5x5(g: QCGrayImage) = qcMedianFilter(g, 5)

/** 背景照度归一化：大窗口局部均值估计背景并做中心化拉伸。 */
fun qcBackgroundNormalize(g: QCGrayImage, windowSizeArg: Int): QCGrayImage {
    if (g.isEmpty) return QCGrayImage()
    var ws = windowSizeArg.coerceAtLeast(9)
    ws = min(ws, min(g.width, g.height))
    if (ws % 2 == 0) ws--
    ws = ws.coerceAtLeast(1)
    val integ = QCIntegralImage(g, sumOnly = true)
    val out = QCGrayImage(g.width, g.height)
    val half = ws / 2
    for (y in 0 until g.height) {
        val y0 = (y - half).coerceIn(0, g.height)
        val y1 = (y + half + 1).coerceIn(0, g.height)
        for (x in 0 until g.width) {
            val x0 = (x - half).coerceIn(0, g.width)
            val x1 = (x + half + 1).coerceIn(0, g.width)
            val mean = integ.rectSum(x0, y0, x1, y1).toDouble() / ((x1 - x0) * (y1 - y0))
            val v = 128.0 + (g.pixelAt(x, y) - mean)
            out.pix[y * g.width + x] = clamp(round(v).toInt(), 0, 255).toByte()
        }
    }
    return out
}

/** 高光感知局部对比归一化：排除接近饱和的高光像素后估计背景。 */
fun qcGlareNormalize(g: QCGrayImage, windowSizeArg: Int): QCGrayImage {
    if (g.isEmpty) return QCGrayImage()
    val base = qcBackgroundNormalize(g, windowSizeArg)
    var glareCount = 0
    for (p in g.pix) if ((p.toInt() and 0xFF) >= 245) glareCount++
    if (glareCount * 20 < g.pix.size) return base
    val integ = QCIntegralImage(g, sumOnly = true)
    var ws = windowSizeArg.coerceAtLeast(9)
    ws = min(ws, min(g.width, g.height))
    if (ws % 2 == 0) ws--
    ws = ws.coerceAtLeast(1)
    val out = QCGrayImage(g.width, g.height)
    val half = ws / 2
    for (y in 0 until g.height) {
        val y0 = (y - half).coerceIn(0, g.height)
        val y1 = (y + half + 1).coerceIn(0, g.height)
        for (x in 0 until g.width) {
            val x0 = (x - half).coerceIn(0, g.width)
            val x1 = (x + half + 1).coerceIn(0, g.width)
            var sum = 0L; var cnt = 0
            for (yy in y0 until y1) for (xx in x0 until x1) {
                val p = g.pixelAt(xx, yy)
                if (p < 235) { sum += p; cnt++ }
            }
            val bg = if (cnt > 0) sum.toDouble() / cnt else integ.rectSum(x0, y0, x1, y1).toDouble() / ((x1 - x0) * (y1 - y0))
            val v = 128.0 + (g.pixelAt(x, y) - bg)
            out.pix[y * g.width + x] = clamp(round(v).toInt(), 0, 255).toByte()
        }
    }
    return out
}

/** Catmull-Rom 双三次可分离放大。 */
fun qcUpscaleBicubic(g: QCGrayImage, scale: Double): QCGrayImage {
    if (g.isEmpty || scale <= 0.0) return QCGrayImage()
    val nw = max(1, round(g.width * scale).toInt())
    val nh = max(1, round(g.height * scale).toInt())
    fun catmull(p0: Double, p1: Double, p2: Double, p3: Double, t: Double): Double {
        val t2 = t * t; val t3 = t2 * t
        return 0.5 * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3)
    }
    val horiz = QCGrayImage(nw, g.height)
    for (y in 0 until g.height) {
        for (x in 0 until nw) {
            val sx = (x + 0.5) / scale - 0.5
            val x1 = floor(sx).toInt()
            val t = sx - x1
            val v = catmull(
                g.pixelAt(x1 - 1, y).toDouble(), g.pixelAt(x1, y).toDouble(),
                g.pixelAt(x1 + 1, y).toDouble(), g.pixelAt(x1 + 2, y).toDouble(), t
            )
            horiz.pix[y * nw + x] = clamp(round(v).toInt(), 0, 255).toByte()
        }
    }
    val out = QCGrayImage(nw, nh)
    for (y in 0 until nh) {
        val sy = (y + 0.5) / scale - 0.5
        val y1 = floor(sy).toInt()
        val t = sy - y1
        for (x in 0 until nw) {
            val v = catmull(
                horiz.pixelAt(x, y1 - 1).toDouble(), horiz.pixelAt(x, y1).toDouble(),
                horiz.pixelAt(x, y1 + 1).toDouble(), horiz.pixelAt(x, y1 + 2).toDouble(), t
            )
            out.pix[y * nw + x] = clamp(round(v).toInt(), 0, 255).toByte()
        }
    }
    return out
}

/** 分数面积平均缩小（整数倍箱式下采样走快速路径）。 */
fun qcDownscaleArea(g: QCGrayImage, scale: Double): QCGrayImage {
    if (g.isEmpty || scale <= 0.0 || scale >= 1.0) return g.cloneImage()
    val nw = max(1, round(g.width * scale).toInt())
    val nh = max(1, round(g.height * scale).toInt())
    val out = QCGrayImage(nw, nh)
    val sx = g.width.toDouble() / nw
    val sy = g.height.toDouble() / nh
    for (y in 0 until nh) {
        val y0 = floor(y * sy).toInt()
        val y1 = max(y0 + 1, min(g.height, ceil((y + 1) * sy).toInt()))
        for (x in 0 until nw) {
            val x0 = floor(x * sx).toInt()
            val x1 = max(x0 + 1, min(g.width, ceil((x + 1) * sx).toInt()))
            var sum = 0L
            for (yy in y0 until y1) for (xx in x0 until x1) sum += g.pixelAt(xx, yy)
            out.pix[y * nw + x] = (sum / ((x1 - x0) * (y1 - y0))).toInt().toByte()
        }
    }
    return out
}

/** 对比度受限自适应直方图均衡（tileGrid x tileGrid 分块）。 */
fun qcCLAHE(g: QCGrayImage, tileGrid: Int = 8, clipLimit: Double = 2.0): QCGrayImage {
    if (g.isEmpty) return QCGrayImage()
    val tiles = tileGrid.coerceIn(1, 32)
    val tileW = max(1, (g.width + tiles - 1) / tiles)
    val tileH = max(1, (g.height + tiles - 1) / tiles)
    val nx = (g.width + tileW - 1) / tileW
    val ny = (g.height + tileH - 1) / tileH
    val luts = Array(nx * ny) { IntArray(256) }
    val clip = max(1.0, clipLimit) * (tileW * tileH) / 256.0
    for (ty in 0 until ny) {
        for (tx in 0 until nx) {
            val hist = IntArray(256)
            val x0 = tx * tileW; val y0 = ty * tileH
            val x1 = min(g.width, x0 + tileW); val y1 = min(g.height, y0 + tileH)
            var count = 0
            for (y in y0 until y1) for (x in x0 until x1) { hist[g.pixelAt(x, y)]++; count++ }
            val limit = max(1, round(clip).toInt())
            var excess = 0
            for (i in 0 until 256) if (hist[i] > limit) { excess += hist[i] - limit; hist[i] = limit }
            val redistribute = excess / 256
            for (i in 0 until 256) hist[i] += redistribute
            var accum = 0.0
            val scale = 255.0 / max(1, count)
            for (i in 0 until 256) {
                accum += hist[i] * scale
                luts[ty * nx + tx][i] = clamp(floor(accum).toInt(), 0, 255)
            }
        }
    }
    val out = QCGrayImage(g.width, g.height)
    for (y in 0 until g.height) {
        val cy = (y / tileH).coerceIn(0, ny - 1)
        val fy = (y - cy * tileH).toDouble() / tileH
        for (x in 0 until g.width) {
            val cx = (x / tileW).coerceIn(0, nx - 1)
            val fx = (x - cx * tileW).toDouble() / tileW
            val p = g.pixelAt(x, y)
            val v00 = luts[cy * nx + cx][p]
            val v10 = luts[cy * nx + min(cx + 1, nx - 1)][p]
            val v01 = luts[min(cy + 1, ny - 1) * nx + cx][p]
            val v11 = luts[min(cy + 1, ny - 1) * nx + min(cx + 1, nx - 1)][p]
            val v = (v00 * (1 - fx) + v10 * fx) * (1 - fy) + (v01 * (1 - fx) + v11 * fx) * fy
            out.pix[y * g.width + x] = clamp(round(v).toInt(), 0, 255).toByte()
        }
    }
    return out
}

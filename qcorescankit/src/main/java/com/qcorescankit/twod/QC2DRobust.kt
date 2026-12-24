/*
 * QC2DRobust.kt
 * QcoreScanKit-Kotlin
 *
 * 二维条码（PDF417 / Data Matrix / Aztec）鲁棒预处理与救援解码辅助：
 * 透视/歪斜旋转候选、镜像翻转、暗区紧裁剪与补白、自适应阈值、
 * 多码列投影切分、Aztec 中心定位环修复、褶皱正弦逆向采样。
 * 仅在常规 ZXing 解码链路失败时按需执行，并遵守调用方时间预算。
 */
package com.qcorescankit.twod

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.qcorescankit.core.imageproc.QCBitMatrix
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.core.imageproc.QCIntegralImage
import com.qcorescankit.core.imageproc.qcAdaptiveMeanBinarizer
import com.qcorescankit.core.imageproc.qcGlareNormalize
import com.qcorescankit.core.imageproc.qcUnsharpMask
import kotlin.math.*

internal object QC2DRobust {
    private data class BBox(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
        val width: Int get() = x1 - x0 + 1
        val height: Int get() = y1 - y0 + 1
        val centerX: Double get() = (x0 + x1 + 1) / 2.0
        val centerY: Double get() = (y0 + y1 + 1) / 2.0
    }

    /** 单次 ZXing 解码，返回原始 Result；失败返回 null。 */
    fun decodeZxing(g: QCGrayImage, format: BarcodeFormat): com.google.zxing.Result? {
        val w = g.width; val h = g.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        for (i in pixels.indices) {
            val v = g.pix[i].toInt() and 0xFF
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return try {
            MultiFormatReader().decode(
                BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels))),
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(format),
                    DecodeHintType.TRY_HARDER to true,
                    DecodeHintType.CHARACTER_SET to "UTF-8"
                )
            )
        } catch (e: Exception) {
            null
        }
    }

    /** 将 ZXing Result 包装为对外结果；救援链路使用整图外框。 */
    fun toResult(r: com.google.zxing.Result, type: QC2DBarcodeType, source: QCGrayImage): QC2DResult {
        val text = r.text ?: ""
        val raw = r.rawBytes ?: text.toByteArray(Charsets.UTF_8)
        val w = source.width.toDouble(); val h = source.height.toDouble()
        val quad = QC2DQuad(
            QC2DPoint(0.0, 0.0), QC2DPoint(w, 0.0),
            QC2DPoint(w, h), QC2DPoint(0.0, h)
        )
        return QC2DResult(text, raw, type, quad, 0.0, true)
    }

    /** 对图像按宽松时间预算执行鲁棒救援，最多返回 limit 个去重后的结果。 */
    fun decodeRobust(
        gray: QCGrayImage,
        format: BarcodeFormat,
        type: QC2DBarcodeType,
        limit: Int,
        deadlineNanos: Long
    ): List<QC2DResult> {
        if (limit <= 0) return emptyList()
        val out = mutableListOf<QC2DResult>()
        fun add(r: com.google.zxing.Result?): Boolean {
            if (r == null) return false
            val text = r.text ?: return false
            if (out.none { it.text == text }) out.add(toResult(r, type, gray))
            return out.size >= limit
        }
        fun expired(): Boolean = deadlineNanos > 0 && System.nanoTime() > deadlineNanos

        val bbox = darkBBox(gray, 128) ?: return emptyList()
        val cropped = cropBBox(gray, bbox, max(8, min(bbox.width, bbox.height) / 10))
        val flipBases = listOf(cropped, flipH(cropped), flipV(cropped))

        // 1) 暗区紧裁剪 + 补白 + 镜像翻转，覆盖斜拍/模糊/阴影/遮挡等常见退化
        for (base in flipBases) {
            if (expired()) return out
            if (add(decodeZxing(pad(base, 40), format))) return out
        }

        // 2) 多码按列投影空白间隙切分后分别解码
        val segments = splitByColumnGap(gray)
        if (segments.size >= 2) {
            for (seg in segments) {
                if (expired()) return out
                val cb = cropBBox(seg, darkBBox(seg, 128) ?: continue, 8)
                for (b in listOf(cb, flipH(cb), flipV(cb))) {
                    if (expired()) return out
                    if (add(decodeZxing(pad(b, 40), format))) {
                        if (out.size >= limit) return out
                        break
                    }
                }
            }
            // 多码场景各分段已扫描完毕，命中后无需再执行旋转/褶皱等高成本救援
            if (out.isNotEmpty()) return out
        }

        // 3) 自适应阈值二值图（透视/局部阴影/低对比度）
        for (base in flipBases) {
            if (expired()) return out
            val win = ((min(base.width, base.height) / 8).coerceIn(15, 61)) or 1
            val integral = QCIntegralImage(base, true)
            val bin = toBinary(base, qcAdaptiveMeanBinarizer(base, integral, win, 0.03))
            if (add(decodeZxing(pad(bin, 30), format))) return out
        }

        // 4) 小角度旋转候选（PDF417 / DataMatrix 的细粒度歪斜与桶形形变）
        if (type != QC2DBarcodeType.AZTEC) {
            // PDF417 通常为宽条码；对近似正方形图像跳过细角度搜索，避免在 Aztec/DataMatrix 图像上空耗
            val bboxAspect = max(bbox.width, bbox.height).toDouble() / min(bbox.width, bbox.height).coerceAtLeast(1)
            val skipRotation = type == QC2DBarcodeType.PDF417 && bboxAspect < 1.15
            val angles = doubleArrayOf(10.0, -10.0, 5.0, -5.0, 15.0, -15.0, 20.0, -20.0,
                25.0, -25.0, 30.0, -30.0, 35.0, -35.0, 40.0, -40.0, 45.0, -45.0)
            if (!skipRotation) for (base in flipBases) {
                for (deg in angles) {
                    if (expired()) return out
                    val rotated = rotateNearest(base, deg)
                    val rb = cropBBox(rotated, darkBBox(rotated, 128) ?: continue, 8)
                    if (add(decodeZxing(pad(rb, 30), format))) return out
                    val sharp = qcUnsharpMask(rb, 1.5)
                    if (add(decodeZxing(pad(sharp, 30), format))) return out
                }
            }
        }

        // 5) Aztec 中心 bullseye 修复（局部强反光导致定位环信息丢失）
        if (type == QC2DBarcodeType.AZTEC) {
            val fixed = tryRestoreAztecBullseye(gray, format, deadlineNanos)
            if (fixed != null) {
                if (add(fixed)) return out
            }
        }

        // 6) 褶皱/折痕：正弦位移逆向采样 + 参数网格搜索
        if (!expired()) {
            val dewarped = tryDewarpDecode(gray, format, deadlineNanos)
            if (dewarped != null && add(dewarped)) return out
        }
        return out
    }

    private fun darkBBox(g: QCGrayImage, threshold: Int): BBox? {
        var x0 = g.width; var y0 = g.height; var x1 = -1; var y1 = -1
        for (y in 0 until g.height) {
            val row = y * g.width
            for (x in 0 until g.width) {
                if ((g.pix[row + x].toInt() and 255) < threshold) {
                    if (x < x0) x0 = x; if (x > x1) x1 = x
                    if (y < y0) y0 = y; if (y > y1) y1 = y
                }
            }
        }
        if (x1 < x0 || y1 < y0) return null
        return BBox(x0, y0, x1, y1)
    }

    private fun cropBBox(g: QCGrayImage, b: BBox, padding: Int): QCGrayImage {
        val l = (b.x0 - padding).coerceAtLeast(0)
        val t = (b.y0 - padding).coerceAtLeast(0)
        val r = (b.x1 + padding + 1).coerceAtMost(g.width)
        val bot = (b.y1 + padding + 1).coerceAtMost(g.height)
        return g.crop(l, t, r, bot)
    }

    private fun pad(g: QCGrayImage, p: Int): QCGrayImage {
        val o = QCGrayImage(g.width + 2 * p, g.height + 2 * p)
        java.util.Arrays.fill(o.pix, 255.toByte())
        for (y in 0 until g.height) {
            System.arraycopy(g.pix, y * g.width, o.pix, (y + p) * o.width + p, g.width)
        }
        return o
    }

    private fun flipH(g: QCGrayImage): QCGrayImage {
        val o = QCGrayImage(g.width, g.height)
        val w = g.width
        for (y in 0 until g.height) for (x in 0 until w) o.pix[y * w + x] = g.pix[y * w + (w - 1 - x)]
        return o
    }

    private fun flipV(g: QCGrayImage): QCGrayImage {
        val o = QCGrayImage(g.width, g.height)
        val w = g.width
        for (y in 0 until g.height) {
            System.arraycopy(g.pix, (g.height - 1 - y) * w, o.pix, y * w, w)
        }
        return o
    }

    private fun toBinary(g: QCGrayImage, bm: QCBitMatrix): QCGrayImage {
        val o = QCGrayImage(g.width, g.height)
        for (y in 0 until g.height) for (x in 0 until g.width) {
            o.pix[y * g.width + x] = if (bm.get(x, y)) 0.toByte() else 255.toByte()
        }
        return o
    }

    private fun rotateNearest(g: QCGrayImage, deg: Double): QCGrayImage {
        val rad = Math.toRadians(deg)
        val c = cos(rad); val s = sin(rad)
        val w = g.width; val h = g.height
        val cx = (w - 1) / 2.0; val cy = (h - 1) / 2.0
        val nw = ceil(abs(w * c) + abs(h * s)).toInt() + 2
        val nh = ceil(abs(w * s) + abs(h * c)).toInt() + 2
        val out = QCGrayImage(nw, nh)
        java.util.Arrays.fill(out.pix, 255.toByte())
        val ncx = (nw - 1) / 2.0; val ncy = (nh - 1) / 2.0
        for (y in 0 until nh) for (x in 0 until nw) {
            val dx = x - ncx; val dy = y - ncy
            val sx = (dx * c + dy * s + cx).toInt()
            val sy = (-dx * s + dy * c + cy).toInt()
            if (sx in 0 until w && sy in 0 until h) out.pix[y * nw + x] = g.pix[sy * w + sx]
        }
        return out
    }

    /** 按列投影中的大块空白列间隙切分多码；仅返回至少两个有效分段。 */
    private fun splitByColumnGap(g: QCGrayImage): List<QCGrayImage> {
        val w = g.width; val h = g.height
        val cols = IntArray(w)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) if ((g.pix[row + x].toInt() and 255) < 128) cols[x]++
        }
        val runs = mutableListOf<IntArray>()
        var start = -1
        for (x in 0 until w) {
            if (cols[x] > 0 && start < 0) start = x
            if (cols[x] == 0 && start >= 0) { runs.add(intArrayOf(start, x - 1)); start = -1 }
        }
        if (start >= 0) runs.add(intArrayOf(start, w - 1))
        if (runs.size < 2) return emptyList()
        val gapThreshold = max(4, w / 40)
        var groupStart = runs[0][0]
        var groupEnd = runs[0][1]
        val groups = mutableListOf<IntArray>()
        for (i in 1 until runs.size) {
            if (runs[i][0] - groupEnd - 1 >= gapThreshold) {
                groups.add(intArrayOf(groupStart, groupEnd))
                groupStart = runs[i][0]
            }
            groupEnd = runs[i][1]
        }
        groups.add(intArrayOf(groupStart, groupEnd))
        if (groups.size < 2) return emptyList()
        return groups.mapNotNull { gr ->
            val l = gr[0].coerceAtLeast(0); val r = gr[1].coerceAtMost(w - 1)
            if (r - l < 8) null else g.crop(l, 0, r + 1, h)
        }
    }

    /** 标准 Aztec 尺寸集合：compact 11/15/19/23/27 与 full 15+4L（19..103）。 */
    private val AZTEC_DIMS: IntArray = run {
        val set = sortedSetOf(11, 15, 19, 23, 27)
        var d = 19
        while (d <= 103) { set.add(d); d += 4 }
        set.toIntArray()
    }

    /**
     * 尝试恢复被局部高光洗白的 Aztec 中心 9×9 定位环（black/white 交替同心方环）。
     * 先按暗区 bbox 与合法 Aztec 尺寸估计模块大小与中心，再重绘中心环并做少量差分解码。
     */
    private fun tryRestoreAztecBullseye(g: QCGrayImage, format: BarcodeFormat, deadlineNanos: Long): com.google.zxing.Result? {
        val b = darkBBox(g, 128) ?: return null
        val bw = b.width.toDouble(); val bh = b.height.toDouble()
        val avg = (bw + bh) / 2.0
        if (avg < 30 || max(g.width, g.height) > 2500) return null
        val mods = mutableListOf<Pair<Double, Double>>()
        for (m in 2..20) {
            val dimF = avg / m
            val dim = round(dimF).toInt()
            if (dim !in AZTEC_DIMS) continue
            val err = abs(dim - dimF) * m + abs(bw - dim * m) + abs(bh - dim * m)
            if (abs(bw - dim * m) <= max(3.0, bw * 0.08) && abs(bh - dim * m) <= max(3.0, bh * 0.08)) {
                mods.add(m.toDouble() to err)
            }
        }
        if (mods.isEmpty()) {
            val dim = AZTEC_DIMS.minByOrNull { abs(it - avg) } ?: return null
            mods.add(avg / dim to 999.0)
        }
        mods.sortBy { it.second }
        val bases = listOf(qcGlareNormalize(g, 15), g)
        val offsets = listOf(0.0 to 0.0, -0.5 to 0.0, 0.5 to 0.0, 0.0 to -0.5, 0.0 to 0.5,
            -0.5 to -0.5, 0.5 to 0.5, 0.5 to -0.5, -0.5 to 0.5)
        for ((m, _) in mods.take(3)) {
            for (base in bases) {
                for ((dx, dy) in offsets) {
                    if (deadlineNanos > 0 && System.nanoTime() > deadlineNanos) return null
                    val painted = paintBullseye(base, b.centerX + dx, b.centerY + dy, m)
                    for (v in listOf(painted, flipV(painted), flipH(painted))) {
                        val r = decodeZxing(pad(v, 20), format)
                        if (r != null) return r
                    }
                }
            }
        }
        return null
    }

    private fun paintBullseye(src: QCGrayImage, cx: Double, cy: Double, m: Double): QCGrayImage {
        val o = QCGrayImage(src.width, src.height)
        System.arraycopy(src.pix, 0, o.pix, 0, src.pix.size)
        val rad = ceil(4.7 * m).toInt() + 1
        val yStart = max(0, (cy - rad).toInt()); val yEnd = min(o.height - 1, (cy + rad).toInt())
        val xStart = max(0, (cx - rad).toInt()); val xEnd = min(o.width - 1, (cx + rad).toInt())
        for (y in yStart..yEnd) for (x in xStart..xEnd) {
            val u = abs(x + 0.5 - cx) / m; val v = abs(y + 0.5 - cy) / m
            val r = max(u, v)
            if (r <= 4.5) {
                val ring = floor(r + 0.5).toInt().coerceAtMost(4)
                o.pix[y * o.width + x] = if (ring % 2 == 0) 0.toByte() else 255.toByte()
            }
        }
        return o
    }

    /** 逆正弦褶皱采样：位移仅依赖另一轴，使用预计算表求解逆映射并双线性采样。 */
    private fun unwrapWrinkle(
        d: QCGrayImage,
        ampX: Double, ampY: Double,
        phX: Double, phY: Double,
        srcW: Double, srcH: Double,
        padPx: Int
    ): QCGrayImage {
        val w = d.width; val h = d.height
        val sw = (w - padPx * 2).coerceAtLeast(8)
        val sh = (h - padPx * 2).coerceAtLeast(8)
        val cx = w * 0.5; val cy = h * 0.5
        val scx = sw * 0.5; val scy = sh * 0.5
        val out = QCGrayImage(sw, sh)
        for (v in 0 until sh) {
            for (u in 0 until sw) {
                var a = u + 0.5 - scx
                var b = v + 0.5 - scy
                for (k in 0 until 3) {
                    val dx = ampX * sin(2 * PI * (cy + b - cy) / srcH + phX) + 0.35 * ampX * sin(4 * PI * (cy + b - cy) / srcH)
                    val dy = ampY * sin(2 * PI * (cx + a - cx) / srcW + phY)
                    a = u + 0.5 - scx - dx
                    b = v + 0.5 - scy - dy
                }
                val sx = cx + a - 0.5; val sy = cy + b - 0.5
                out.pix[v * sw + u] = d.sampleBilinear(sx, sy).coerceIn(0.0, 255.0).toInt().toByte()
            }
        }
        return out
    }

    private fun tryDewarpDecode(g: QCGrayImage, format: BarcodeFormat, deadlineNanos: Long): com.google.zxing.Result? {
        val minSide = min(g.width, g.height)
        if (minSide < 60 || max(g.width, g.height) > 1200) return null
        if (max(g.width, g.height).toDouble() / minSide > 2.2) return null
        val padPx = (minSide * 0.15).toInt().coerceAtLeast(8)
        val ampPairs = listOf(
            4.0 to 3.0, 3.0 to 3.0, 4.0 to 2.0, 5.0 to 3.0, 4.0 to 4.0, 3.0 to 2.0,
            3.0 to 4.0, 5.0 to 2.0, 2.0 to 3.0, 2.0 to 2.0, 5.0 to 4.0, 2.0 to 4.0
        )
        val phases = DoubleArray(8) { it * PI / 4.0 }
        // 相位从 0 与 π/4 开始交替，常见褶皱相位更早命中
        val phaseOrder = intArrayOf(0, 1, 7, 2, 6, 3, 5, 4)
        for ((ax, ay) in ampPairs) {
            for (ix in phaseOrder) {
                for (iy in phaseOrder) {
                    if (deadlineNanos > 0 && System.nanoTime() > deadlineNanos) return null
                    val u = unwrapWrinkle(g, ax, ay, phases[ix], phases[iy],
                        g.width.toDouble(), g.height.toDouble(), padPx)
                    val r = decodeZxing(pad(u, 40), format)
                    if (r != null) return r
                }
            }
        }
        return null
    }
}

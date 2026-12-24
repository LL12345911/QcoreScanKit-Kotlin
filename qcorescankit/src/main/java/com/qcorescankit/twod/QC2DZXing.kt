/*
 * QC2DZXing.kt
 * QcoreScanKit-Kotlin
 *
 * 内置 PDF417 / Aztec 编解码后端，基于 ZXing core 实现，补齐 Android 端与 iOS
 * Vision（解码）/ CoreImage（生成）等价的默认能力；不覆盖 Data Matrix（走纯 Kotlin 实现）。
 */
package com.qcorescankit.twod

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.NotFoundException
import com.google.zxing.ResultPoint
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.EncodeHintType
import com.google.zxing.common.HybridBinarizer
import com.qcorescankit.core.geom.QCPoint
import com.qcorescankit.core.imageproc.QCGrayImage
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.PI

/** 基于 ZXing core 的内置 PDF417 / Aztec 编解码后端。 */
object QC2DZXingBackend : QC2DDecodeBackend, QC2DGenerateBackend {
    override val name: String = "ZxingPdf417Aztec"

    override val supportedTypes: Set<QC2DBarcodeType> =
        setOf(QC2DBarcodeType.PDF417, QC2DBarcodeType.AZTEC)

    override fun decode(
        gray: QCGrayImage,
        mask: Int,
        maxResults: Int,
        timeBudgetMs: Double
    ): List<QC2DResult> {
        val targets = mutableListOf<Pair<BarcodeFormat, QC2DBarcodeType>>()
        if ((mask and QC2DBarcodeTypeMask.PDF417) != 0) targets.add(BarcodeFormat.PDF_417 to QC2DBarcodeType.PDF417)
        if ((mask and QC2DBarcodeTypeMask.DATA_MATRIX) != 0) targets.add(BarcodeFormat.DATA_MATRIX to QC2DBarcodeType.DATA_MATRIX)
        if ((mask and QC2DBarcodeTypeMask.AZTEC) != 0) targets.add(BarcodeFormat.AZTEC to QC2DBarcodeType.AZTEC)
        if (targets.isEmpty()) return emptyList()
        val startNanos = System.nanoTime()
        val deadlineNanos = if (timeBudgetMs > 0) startNanos + (timeBudgetMs * 1_000_000.0).toLong() else 0L
        val found = mutableListOf<QC2DResult>()
        fun appendUnique(list: List<QC2DResult>) {
            for (r in list) {
                if (found.none { it.symbology == r.symbology && it.text == r.text }) found.add(r)
            }
        }
        // 快速通道：所有码制先各做一次原图/90° 旋转解码，单结果场景命中即返回
        for ((band, type) in targets) {
            val fast = decodeWithRotation(gray, band, type)
            if (fast != null) appendUnique(listOf(fast))
            if (maxResults <= 1 && found.isNotEmpty()) return found
        }
        // 鲁棒救援通道：仅快速通道未命中或需要多结果时执行
        for ((band, type) in targets) {
            if (found.size >= maxResults) break
            val expired = deadlineNanos > 0 && System.nanoTime() >= deadlineNanos
            if (!expired) {
                appendUnique(QC2DRobust.decodeRobust(gray, band, type, maxResults, deadlineNanos))
            }
        }
        return found
    }

    private fun decodeWithRotation(gray: QCGrayImage, format: BarcodeFormat, type: QC2DBarcodeType): QC2DResult? {
        var current = gray
        for (rot in 0 until 4) {
            val attempt = decodeOnce(current, format, type, rot)
            if (attempt != null) return attempt
            if (rot < 3) current = rotate90Cw(current)
        }
        return null
    }

    private fun decodeOnce(g: QCGrayImage, format: BarcodeFormat, type: QC2DBarcodeType, rot: Int): QC2DResult? {
        val w = g.width; val h = g.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        for (i in pixels.indices) {
            val v = g.pix[i].toInt() and 0xFF
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val source = RGBLuminanceSource(w, h, pixels)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        val reader = MultiFormatReader()
        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(format),
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8"
        )
        val result = try {
            reader.decode(bitmap, hints)
        } catch (e: NotFoundException) {
            null
        } catch (e: Exception) {
            null
        } ?: return null
        val text = result.text ?: return null
        val pts = result.resultPoints
        val tr = if (pts == null || pts.isEmpty()) {
            QC2DQuad(
                QC2DPoint(0.0, 0.0), QC2DPoint(w.toDouble(), 0.0),
                QC2DPoint(w.toDouble(), h.toDouble()), QC2DPoint(0.0, h.toDouble())
            )
        } else {
            val corners = eigenCorners(pts)
            QC2DQuad(
                mapToOrig(corners[0], w, h, rot),
                mapToOrig(corners[1], w, h, rot),
                mapToOrig(corners[2], w, h, rot),
                mapToOrig(corners[3], w, h, rot)
            )
        }
        val tl = tr.topLeft; val top = tr.topRight
        var deg = atan2(top.y - tl.y, top.x - tl.x) * 180.0 / PI
        if (deg <= -180.0) deg += 360.0
        if (deg > 180.0) deg -= 360.0
        val raw = result.rawBytes ?: text.toByteArray(Charsets.UTF_8)
        return QC2DResult(text, raw, type, tr, deg, true)
    }

    /** 从结果点集合中取旋转包围盒四角：TL=min(x+y)、TR=max(x-y)、BR=max(x+y)、BL=min(x-y)。 */
    private fun eigenCorners(points: Array<ResultPoint>): Array<QCPoint> {
        var minSum = Double.MAX_VALUE; var maxSum = -Double.MAX_VALUE
        var minDiff = Double.MAX_VALUE; var maxDiff = -Double.MAX_VALUE
        var tl = QCPoint(); var br = QCPoint(); var tr = QCPoint(); var bl = QCPoint()
        for (p in points) {
            val x = p.x.toDouble(); val y = p.y.toDouble()
            val sum = x + y; val diff = x - y
            if (sum < minSum) { minSum = sum; tl = QCPoint(x, y) }
            if (sum > maxSum) { maxSum = sum; br = QCPoint(x, y) }
            if (diff < minDiff) { minDiff = diff; bl = QCPoint(x, y) }
            if (diff > maxDiff) { maxDiff = diff; tr = QCPoint(x, y) }
        }
        return arrayOf(tl, tr, br, bl)
    }

    /** 将旋转后图像坐标映射回原图坐标（rot 为顺时针 90° 的次数）。 */
    private fun mapToOrig(p: QCPoint, w: Int, h: Int, rot: Int): QCPoint = when (rot) {
        0 -> QCPoint(p.x, p.y)
        1 -> QCPoint(p.y, (h - 1).toDouble() - p.x)
        2 -> QCPoint((w - 1).toDouble() - p.x, (h - 1).toDouble() - p.y)
        else -> QCPoint((w - 1).toDouble() - p.y, p.x)
    }

    private fun rotate90Cw(g: QCGrayImage): QCGrayImage {
        val w = g.width; val h = g.height
        val out = QCGrayImage(h, w)
        for (y in 0 until h) for (x in 0 until w) {
            val nx = h - 1 - y; val ny = x
            out.pix[ny * h + nx] = g.pix[y * w + x]
        }
        return out
    }

    override fun generate(text: String, symbology: QC2DBarcodeType, opts: QC2DGenerateOptions): QCGrayImage {
        val format = when (symbology) {
            QC2DBarcodeType.PDF417 -> BarcodeFormat.PDF_417
            QC2DBarcodeType.AZTEC -> BarcodeFormat.AZTEC
            else -> throw QC2DException(QC2DErrorCode.INVALID_ARGUMENT, "二维码生成失败：不支持的码制。")
        }
        val matrix = try {
            val writer = MultiFormatWriter()
            val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 0)
            val bit = writer.encode(text, format, 1, 1, hints)
            val bw = bit.width; val bh = bit.height
            val modules = Array(bh) { y -> BooleanArray(bw) { x -> bit.get(x, y) } }
            modules
        } catch (e: Exception) {
            val msg = e.message ?: ""
            val code = if (msg.contains("too big", true) || msg.contains("too large", true) || msg.contains("capacity", true))
                QC2DErrorCode.ENCODE_TOO_LONG else QC2DErrorCode.ENCODE_INVALID_TEXT
            throw QC2DException(code, "二维码生成失败：${symbology.label} 文本编码失败（${msg}）。")
        }
        if (matrix.isEmpty() || matrix[0].isEmpty()) {
            throw QC2DException(QC2DErrorCode.ENCODE_INVALID_TEXT)
        }
        val mh = matrix.size; val mw = matrix[0].size
        val scale = opts.scale; val qz = opts.quietZone
        val outW = (mw + qz * 2) * scale; val outH = (mh + qz * 2) * scale
        if (outW > 16384 || outH > 16384) {
            throw QC2DException(QC2DErrorCode.INVALID_ARGUMENT, "二维码生成失败：输出尺寸超出限制。")
        }
        val out = QCGrayImage(outW, outH)
        java.util.Arrays.fill(out.pix, 255.toByte())
        for (my in 0 until mh) for (mx in 0 until mw) {
            if (!matrix[my][mx]) continue
            val bx = (mx + qz) * scale; val by = (my + qz) * scale
            for (dy in 0 until scale) {
                val row = (by + dy) * outW + bx
                java.util.Arrays.fill(out.pix, row, row + scale, 0.toByte())
            }
        }
        return out
    }
}

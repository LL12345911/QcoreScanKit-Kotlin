/*
 * QC1DScan.kt
 * QcoreScanKit-Kotlin
 *
 * 一维码多角度扫描引擎与顶层公开 API，等价移植自 iOS Core/OneD/QC1DScan.h 与 QC1D.m：
 * 逐行 Otsu 自适应二值化 → 游程提取 → 静区闸门 → 多码制解码 → 平行线复核 → 多码去重。
 * 支持 0°/90° 优先的 18 个角度与正反双向扫描，兼容倾斜与 180° 旋转条码。
 */
package com.qcorescankit.oned

import com.qcorescankit.core.geom.QCPoint
import com.qcorescankit.core.geom.QCQuad
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.core.imageproc.qcDecodePNG
import com.qcorescankit.core.imageproc.qcEncodePNG
import java.io.File
import java.io.FileOutputStream
import kotlin.math.*

/** 一维码错误码，与 iOS QC1DErrorCode 一一对应。 */
enum class QC1DErrorCode(val code: Int, val defaultMessage: String) {
    NOT_FOUND(1, "qc1d: no barcode found"),
    NIL_IMAGE(2, "qc1d: nil image"),
    INVALID_ARGUMENT(3, "qc1d: invalid argument"),
    IMAGE_READ(4, "qc1d: image read failed"),
    ENCODE_INVALID_TEXT(5, "qc1d: invalid encode text"),
    ENCODE_TOO_LONG(6, "qc1d: encode too long"),
    IMAGE_WRITE(7, "qc1d: image write failed")
}

/** 一维码异常，携带错误码与描述。 */
class QC1DException(val errorCode: QC1DErrorCode, message: String = errorCode.defaultMessage) : Exception(message)

/**
 * 一维码检测与解码选项。
 * @param multi 是否尝试返回多个结果，默认 false。
 * @param enabledTypes 允许的码制掩码，0 等价于 QC1DBarcodeTypeMask.ALL。
 * @param maxResults 最大结果数；<= 0 时 multi=false 取 1、multi=true 取 8。
 * @param timeBudgetMs 时间预算（毫秒），<= 0 表示不限制。
 */
data class QC1DOptions(
    val multi: Boolean = false,
    val enabledTypes: Int = 0,
    val maxResults: Int = 0,
    val timeBudgetMs: Double = 0.0
) {
    companion object {
        /** 默认选项：识别全部码制、单结果、不限制时间。 */
        fun defaultOptions() = QC1DOptions()
    }
}

/**
 * 一维码图片生成选项。
 * @param quietZone 四周静区宽度（模块数），0..64，默认 10。
 * @param moduleWidth 单模块像素宽度，1..16，默认 2。
 * @param height 条码条空区域像素高度，1..1024，默认 80。
 */
data class QC1DGenerateOptions(
    val quietZone: Int = 10,
    val moduleWidth: Int = 2,
    val height: Int = 80
) {
    companion object {
        /** 默认生成选项：静区 10、模块宽 2、高度 80。 */
        fun defaultOptions() = QC1DGenerateOptions()
    }
}

/** 单个一维码识别结果，与 iOS QC1DResult 字段对齐。 */
data class QC1DResult(
    val text: String = "",
    val rawBytes: ByteArray? = null,
    val symbology: QC1DBarcodeType = QC1DBarcodeType.UNKNOWN,
    val quad: QCQuad = QCQuad.zero(),
    val orientation: Double = 0.0,
    val addonText: String? = null,
    val decoded: Boolean = true
) {
    /** 取指定角点（0=TL, 1=TR, 2=BR, 3=BL）。 */
    fun pointAtIndex(index: Int) = quad.p[index.coerceIn(0, 3)]

    /** 转为与 iOS jsonDictionary 一致的字典。 */
    fun jsonDictionary(): Map<String, Any> = buildMap {
        put("text", text)
        put("symbology", symbology.label)
        put("points", quad.p.map { listOf(it.x, it.y) })
        put("orientation", orientation)
        put("decoded", decoded)
        if (addonText != null) put("addon_text", addonText)
        if (rawBytes != null && rawBytes.isNotEmpty()) {
            put("raw_bytes", android.util.Base64.encodeToString(rawBytes, android.util.Base64.NO_WRAP))
        }
    }
}

/** 单条扫描线提取出的游程集合。 */
data class QC1DRuns(
    val widths: IntArray = IntArray(0),
    val starts: IntArray = IntArray(0),
    val isBlack: BooleanArray = BooleanArray(0),
    val count: Int = 0
)

/** 单条扫描线上的候选解码结果（尚未计算几何与复核）。 */
private data class QC1DScanCandidate(
    val text: String,
    val type: QC1DBarcodeType,
    val addonText: String?,
    val startIndex: Int,
    val spanStart: Int,
    val spanEnd: Int
)

/** 几何计算后的候选结果。 */
private data class QC1DPendingCandidate(
    val result: QC1DResult,
    val key: String,
    val originX: Double,
    val originY: Double,
    val dx: Double,
    val dy: Double,
    val spanStart: Int,
    val spanEnd: Int,
    var verified: Boolean = false
)

/** 扫描线 Otsu 阈值与游程提取的最大段数。 */
private const val QC1D_MAX_RUNS = 1024

/**
 * 对单行灰度样本做 Otsu 自适应二值化并提取条空游程。
 * 逐行计算阈值可兼容轻微光照不均；动态范围不足 24 时直接判定无条码。
 * @param line 灰度扫描线（0 = 黑，255 = 白）。
 * @param maxRuns 输出游程最大段数，超出视为噪声行。
 * @return 游程集合；无有效反差或段数溢出时 count = 0。
 */
fun qc1DExtractRuns(line: ByteArray, maxRuns: Int = QC1D_MAX_RUNS): QC1DRuns {
    val length = line.size
    if (length < 16 || maxRuns < 2) return QC1DRuns()
    val hist = IntArray(256)
    var minV = 255
    var maxV = 0
    for (v in line) {
        val u = v.toInt() and 0xFF
        hist[u]++
        if (u < minV) minV = u
        if (u > maxV) maxV = u
    }
    if (maxV - minV < 24) return QC1DRuns()
    var totalSum = 0.0
    for (i in 0 until 256) totalSum += i.toDouble() * hist[i]
    var weightBg = 0L
    var sumBg = 0.0
    var bestVariance = -1.0
    var bestThreshold = minV
    for (t in minV..maxV) {
        weightBg += hist[t]
        if (weightBg == 0L) continue
        val weightFg = length - weightBg
        if (weightFg <= 0) break
        sumBg += t.toDouble() * hist[t]
        val meanBg = sumBg / weightBg
        val meanFg = (totalSum - sumBg) / weightFg
        val diff = meanBg - meanFg
        val variance = weightBg * weightFg * diff * diff
        if (variance > bestVariance) { bestVariance = variance; bestThreshold = t }
    }
    val widths = IntArray(maxRuns)
    val starts = IntArray(maxRuns)
    val isBlack = BooleanArray(maxRuns)
    var runCount = 0
    var runStart = 0
    var prevBlack = (line[0].toInt() and 0xFF) <= bestThreshold
    for (i in 1..length) {
        val currentBlack = if (i < length) (line[i].toInt() and 0xFF) <= bestThreshold else !prevBlack
        if (currentBlack != prevBlack || i == length) {
            if (runCount >= maxRuns) return QC1DRuns()
            widths[runCount] = i - runStart
            starts[runCount] = runStart
            isBlack[runCount] = prevBlack
            runCount++
            runStart = i
            if (i == length) break
            prevBlack = currentBlack
        }
    }
    return QC1DRuns(widths, starts, isBlack, runCount)
}

/** 判断候选黑条前是否有 ≥2 倍窄元素的白色静区。 */
private fun hasQuietZone(runs: QC1DRuns, index: Int): Boolean {
    if (index < 0 || index >= runs.count || !runs.isBlack[index]) return false
    if (index == 0) return true
    if (runs.isBlack[index - 1] || runs.widths[index - 1] <= 0) return false
    val limit = minOf(index + 6, runs.count)
    var minWidth = Int.MAX_VALUE
    for (i in index until limit) if (runs.widths[i] > 0) minWidth = minOf(minWidth, runs.widths[i])
    return minWidth != Int.MAX_VALUE && runs.widths[index - 1] >= minWidth * 2
}

/** 估算起始黑条对应的条码区样本范围 [startSample, endSample]。 */
private fun barcodeSpan(runs: QC1DRuns, startIndex: Int): Pair<Int, Int> {
    val probeLimit = minOf(startIndex + 9, runs.count)
    var module = Int.MAX_VALUE
    for (i in startIndex until probeLimit) {
        if (runs.widths[i] > 0) module = minOf(module, runs.widths[i])
    }
    if (module == Int.MAX_VALUE || module <= 0) module = 1
    var end = runs.starts[startIndex] + runs.widths[startIndex] - 1
    var scanned = 0
    for (i in startIndex until runs.count) {
        scanned++
        if (i > startIndex && !runs.isBlack[i] && scanned > 12 && runs.widths[i] > module * 8) break
        end = runs.starts[i] + runs.widths[i] - 1
    }
    return runs.starts[startIndex] to end
}

/** 读取灰度图浮点坐标处的像素（越界返回 255 白）。 */
private fun grayAt(gray: QCGrayImage, x: Double, y: Double): Int {
    val ix = round(x).toInt()
    val iy = round(y).toInt()
    if (ix < 0 || iy < 0 || ix >= gray.width || iy >= gray.height) return 255
    return gray.pixelAt(ix, iy)
}

/** 计算条码四角与方向角：沿垂直方向探测条码上下延伸。 */
private fun computeQuad(
    runs: QC1DRuns,
    startIndex: Int,
    originX: Double,
    originY: Double,
    dx: Double,
    dy: Double,
    gray: QCGrayImage
): Pair<QCQuad, Double> {
    val (spanStart, spanEnd) = barcodeSpan(runs, startIndex)
    val startX = originX + dx * spanStart
    val startY = originY + dy * spanStart
    val endX = originX + dx * spanEnd
    val endY = originY + dy * spanEnd
    val midX = (startX + endX) * 0.5
    val midY = (startY + endY) * 0.5
    val nx = -dy
    val ny = dx
    var halfAlong = (spanEnd - spanStart) * 0.25
    halfAlong = halfAlong.coerceIn(3.0, 24.0)
    val maxExtent = minOf(gray.width, gray.height) * 0.45

    fun probeExtent(sign: Double): Double {
        var extent = 0.0
        while (extent + 2.0 <= maxExtent) {
            val p = extent + 2.0
            var minV = 255
            var maxV = 0
            for (k in -8..8) {
                val u = halfAlong * k / 8.0
                val v = grayAt(gray, midX + nx * p * sign + dx * u, midY + ny * p * sign + dy * u)
                minV = minOf(minV, v); maxV = maxOf(maxV, v)
            }
            if (maxV - minV < 32) break
            extent = p
        }
        return extent
    }
    val extentLow = probeExtent(1.0)
    val extentHigh = probeExtent(-1.0)
    val qx = doubleArrayOf(
        startX - nx * extentHigh, endX - nx * extentHigh,
        endX + nx * extentLow, startX + nx * extentLow
    )
    val qy = doubleArrayOf(
        startY - ny * extentHigh, endY - ny * extentHigh,
        endY + ny * extentLow, startY + ny * extentLow
    )
    for (i in 0 until 4) {
        qx[i] = qx[i].coerceIn(0.0, (gray.width - 1).toDouble())
        qy[i] = qy[i].coerceIn(0.0, (gray.height - 1).toDouble())
    }
    var tl = 0; var tr = 0; var br = 0; var bl = 0
    var minSum = Double.MAX_VALUE; var maxSum = -Double.MAX_VALUE
    var minDiff = Double.MAX_VALUE; var maxDiff = -Double.MAX_VALUE
    for (i in 0 until 4) {
        val sum = qx[i] + qy[i]
        val diff = qx[i] - qy[i]
        if (sum < minSum) { minSum = sum; tl = i }
        if (sum > maxSum) { maxSum = sum; br = i }
        if (diff > maxDiff) { maxDiff = diff; tr = i }
        if (diff < minDiff) { minDiff = diff; bl = i }
    }
    val order = intArrayOf(tl, tr, br, bl)
    val quad = QCQuad(Array(4) { QCPoint(qx[order[it]], qy[order[it]]) })
    var orientation = atan2(dy, dx) * 180.0 / PI
    while (orientation <= -180.0) orientation += 360.0
    while (orientation > 180.0) orientation -= 360.0
    return quad to orientation
}

/** 文本合理性闸门：仅允许可打印 ASCII（Code 128 FNC1 的 GS=0x1D 例外）及码制最短长度。 */
private fun textIsPlausible(text: String, type: QC1DBarcodeType): Boolean {
    if (text.isEmpty()) return false
    var printableCount = 0
    for (ch in text) {
        val c = ch.code
        if (c == 0x1D && type == QC1DBarcodeType.CODE128) continue
        if (c < 0x20 || c == 0x7F) return false
        printableCount++
    }
    if (printableCount == 0) return false
    val minLength = when (type) {
        QC1DBarcodeType.EAN13 -> 13
        QC1DBarcodeType.UPCA -> 12
        QC1DBarcodeType.ITF -> 4
        QC1DBarcodeType.CODE39, QC1DBarcodeType.CODABAR -> 2
        else -> 1
    }
    return text.length >= minLength
}

/**
 * 对扫描线做局部均值与标准差对比度归一化，抑制强光照梯度并保留条空边缘。
 * @param line 原始扫描线。
 * @param length 样本数。
 * @param scratch 输出缓冲，长度至少为 length。
 * @return 局部归一化成功返回 true。
 */
private fun normalizeLine(line: ByteArray, length: Int, scratch: ByteArray): Boolean {
    if (length < 16 || scratch.size < length) return false
    var half = length / 48
    if (half < 16) half = 16
    if (half > 64) half = 64
    // 用局部均值与标准差做亮度压平：均匀背景直接输出白色，条空区按局部对比度拉伸，
    // 同时避免把背景压成灰色后引入阈值噪声。
    var sum = 0L
    var sumsq = 0.0
    var count = 0
    var i = 0
    while (i <= half && i < length) {
        val v = line[i].toInt() and 0xFF
        sum += v
        sumsq += v.toDouble() * v.toDouble()
        count++
        i++
    }
    for (idx in 0 until length) {
        val mean = if (count > 0) (sum / count).toInt() else 128
        val variance = if (count > 0) sumsq / count - mean.toDouble() * mean.toDouble() else 0.0
        val stddev = if (variance > 0.0) sqrt(variance) else 0.0
        if (stddev < 8.0) {
            scratch[idx] = 255.toByte()
        } else {
            var scale = 110.0 / (stddev + 1.0)
            if (scale < 1.0) scale = 1.0
            if (scale > 6.0) scale = 6.0
            var v = round(128.0 + ((line[idx].toInt() and 0xFF) - mean) * scale).toInt()
            if (v < 0) v = 0
            if (v > 255) v = 255
            scratch[idx] = v.toByte()
        }
        val add = idx + half + 1
        if (add < length) {
            val v = line[add].toInt() and 0xFF
            sum += v
            sumsq += v.toDouble() * v.toDouble()
            count++
        }
        val remove = idx - half
        if (remove >= 0) {
            val v = line[remove].toInt() and 0xFF
            sum -= v
            sumsq -= v.toDouble() * v.toDouble()
            count--
        }
    }
    return true
}

/** 沿候选自身朝向做 4 条平行线复核，过滤斜线偶然误检；同时覆盖渐变阴影下的局部对比度归一化。 */
private fun verifyCandidate(
    candidate: QC1DPendingCandidate,
    gray: QCGrayImage
): Boolean {
    var cx = 0.0; var cy = 0.0
    for (p in candidate.result.quad.p) { cx += p.x; cy += p.y }
    cx *= 0.25; cy *= 0.25
    val nx = -candidate.dy
    val ny = candidate.dx
    var halfHeight = 0.0
    for (p in candidate.result.quad.p) {
        halfHeight = maxOf(halfHeight, abs((p.x - cx) * nx + (p.y - cy) * ny))
    }
    if (halfHeight < 2.0) return false
    val span = candidate.spanEnd - candidate.spanStart + 1
    if (span < 8) return false
    val margin = 40
    val lineLength = span + margin * 2
    val singleMask = QC1DBarcodeTypeMask.bitOf(candidate.result.symbology)
    val offsets = doubleArrayOf(halfHeight * 0.35, -halfHeight * 0.35, halfHeight * 0.7, -halfHeight * 0.7)
    val scratch = ByteArray(lineLength)
    for (offset in offsets) {
        val startX = candidate.originX + candidate.dx * (candidate.spanStart - margin) + nx * offset
        val startY = candidate.originY + candidate.dy * (candidate.spanStart - margin) + ny * offset
        val line = ByteArray(lineLength)
        for (i in 0 until lineLength) {
            line[i] = grayAt(gray, startX + candidate.dx * i, startY + candidate.dy * i).toByte()
        }
        // 第一条通路用原始 Otsu 阈值；失败后对平行线做局部对比度归一化再试一次，
        // 覆盖强阴影/渐变下暗侧条空被吞掉的情况。复核只在候选已出现两次后触发，兜底代价可控。
        for (pass in 0 until 2) {
            if (pass == 1) {
                if (!normalizeLine(line, lineLength, scratch)) break
            }
            val source = if (pass == 0) line else scratch
            val lineRuns = qc1DExtractRuns(source)
            if (lineRuns.count < 19) continue
            // 在平行线上按静区闸门尝试所有候选起点：像素级弯曲/桶形畸变会让各行的
            // 起始位置产生数像素到数十像素偏移，固定单点复核会漏掉正确起点。
            for (index in 0 until lineRuns.count) {
                if (!lineRuns.isBlack[index] || !hasQuietZone(lineRuns, index)) continue
                val dec = qc1DDecodeAtIndex(lineRuns.widths, lineRuns.count, index, singleMask) ?: continue
                if (dec.type == candidate.result.symbology && dec.text == candidate.result.text) return true
            }
        }
    }
    return false
}

/** 计算两个结果四边形的轴对齐包围盒 IoU。 */
private fun bboxIoU(a: QC1DResult, b: QC1DResult): Double {
    fun box(r: QC1DResult): DoubleArray {
        val q = r.quad
        val xs = q.p.map { it.x }
        val ys = q.p.map { it.y }
        return doubleArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
    }
    val ba = box(a); val bb = box(b)
    val ix = maxOf(0.0, minOf(ba[2], bb[2]) - maxOf(ba[0], bb[0]))
    val iy = maxOf(0.0, minOf(ba[3], bb[3]) - maxOf(ba[1], bb[1]))
    val inter = ix * iy
    val areaA = (ba[2] - ba[0]) * (ba[3] - ba[1])
    val areaB = (bb[2] - bb[0]) * (bb[3] - bb[1])
    val union = areaA + areaB - inter
    return if (union <= 0.0) 0.0 else inter / union
}

/** 将候选结果按文本/中心距离与包围盒重叠去重并追加到输出列表。 */
private fun appendUniqueResult(
    out: MutableList<QC1DResult>,
    candidate: QC1DResult,
    maxResults: Int
): Boolean {
    if (out.size >= maxResults) return true
    val cx = candidate.quad.p.map { it.x }.average()
    val cy = candidate.quad.p.map { it.y }.average()
    for (existing in out) {
        val ex = existing.quad.p.map { it.x }.average()
        val ey = existing.quad.p.map { it.y }.average()
        if (existing.text == candidate.text && existing.symbology == candidate.symbology &&
            abs(ex - cx) < 32.0 && abs(ey - cy) < 32.0
        ) return false
        // 不同码制落在同一条码区域：保留先命中的结果，抑制边界误检
        if (bboxIoU(existing, candidate) >= 0.6) return false
    }
    out.add(candidate)
    return out.size >= maxResults
}

/** 对已提取的条空序列执行正向与反向解码。 */
private fun decodeExtractedRuns(
    runs: QC1DRuns,
    lineLength: Int,
    originX: Double,
    originY: Double,
    dx: Double,
    dy: Double,
    mask: Int,
    gray: QCGrayImage,
    out: MutableList<QC1DResult>,
    pending: MutableMap<String, QC1DPendingCandidate>,
    maxResults: Int
): Boolean {
    if (runs.count < 19) return false
    val directions = listOf(
        Triple(runs, originX, originY),
        Triple(
            QC1DRuns(
                IntArray(runs.count) { runs.widths[runs.count - 1 - it] },
                IntArray(runs.count) { lineLength - runs.starts[runs.count - 1 - it] - runs.widths[runs.count - 1 - it] },
                BooleanArray(runs.count) { runs.isBlack[runs.count - 1 - it] },
                runs.count
            ),
            originX + dx * (lineLength - 1),
            originY + dy * (lineLength - 1)
        )
    )
    for ((dirIdx, dir) in directions.withIndex()) {
        val curRuns = dir.first
        val curOriginX = dir.second
        val curOriginY = dir.third
        val curDx = if (dirIdx == 0) dx else -dx
        val curDy = if (dirIdx == 0) dy else -dy
        for (index in 0 until curRuns.count) {
            if (!curRuns.isBlack[index] || !hasQuietZone(curRuns, index)) continue
            val dec = qc1DDecodeAtIndex(curRuns.widths, curRuns.count, index, mask) ?: continue
            if (!textIsPlausible(dec.text, dec.type)) continue
            val (spanStart, spanEnd) = barcodeSpan(curRuns, index)
            val (quad, orientation) = computeQuad(curRuns, index, curOriginX, curOriginY, curDx, curDy, gray)
            val key = "${dec.type.value}:${dec.text}:${dec.addonText ?: ""}"
            val existing = pending[key]
            if (existing != null) {
                if (existing.verified) continue
            } else {
                pending[key] = QC1DPendingCandidate(
                    QC1DResult(
                        text = dec.text,
                        rawBytes = dec.text.toByteArray(Charsets.UTF_8),
                        symbology = dec.type,
                        quad = quad,
                        orientation = orientation,
                        addonText = dec.addonText
                    ),
                    key, curOriginX, curOriginY, curDx, curDy, spanStart, spanEnd
                )
                // 同一码值需在相邻扫描线再次出现才做平行线复核，兼顾速度与误检抑制
                continue
            }
            if (!verifyCandidate(existing.copy(spanStart = spanStart, spanEnd = spanEnd, result = existing.result.copy(quad = quad, orientation = orientation)), gray)) {
                existing.verified = true
                continue
            }
            existing.verified = true
            if (appendUniqueResult(out, existing.result, maxResults)) return true
        }
    }
    return false
}

/** 对一条扫描线的正向与反向依次解码；Otsu 失败后再走局部均值归一化兜底。 */
private fun decodeLine(
    line: ByteArray,
    scratch: ByteArray,
    originX: Double,
    originY: Double,
    dx: Double,
    dy: Double,
    mask: Int,
    gray: QCGrayImage,
    out: MutableList<QC1DResult>,
    pending: MutableMap<String, QC1DPendingCandidate>,
    maxResults: Int
): Boolean {
    val runs = qc1DExtractRuns(line)
    if (decodeExtractedRuns(runs, line.size, originX, originY, dx, dy, mask, gray, out, pending, maxResults)) {
        return true
    }
    // 正常 Otsu 阈值失败后再走局部均值归一化兜底：强阴影/渐变场景同一行左右对比度差异大，
    // 全局阈值会把暗侧条空吞掉；兜底只在失败路径执行，不影响正常扫码耗时。
    if (!normalizeLine(line, line.size, scratch)) return false
    val normalizedRuns = qc1DExtractRuns(scratch)
    return decodeExtractedRuns(normalizedRuns, line.size, originX, originY, dx, dy, mask, gray, out, pending, maxResults)
}

/** 优先水平/垂直，先 10° 粗扫再 5° 细扫；反向解码覆盖 180° 旋转，仅需覆盖 0..90° 线方向。 */
private val QC1D_ANGLE_ORDER = intArrayOf(0, 90, 10, 20, 30, 40, 50, 60, 70, 80, 5, 15, 25, 35, 45, 55, 65, 75, 85)

/**
 * 在灰度图中扫描全部一维码。
 * @param gray 输入灰度图。
 * @param options 检测选项（码制掩码、多码、时间预算）。
 * @return 识别结果列表；无码返回空列表。
 */
fun qc1DScanGray(gray: QCGrayImage, options: QC1DOptions = QC1DOptions()): List<QC1DResult> {
    if (gray.isEmpty) return emptyList()
    val maxResults = if (options.maxResults <= 0) (if (options.multi) 8 else 1) else minOf(options.maxResults, 16)
    val mask = if (options.enabledTypes == 0) QC1DBarcodeTypeMask.ALL else options.enabledTypes
    val startNs = System.nanoTime()
    val halfDiagonal = hypot(gray.width.toDouble(), gray.height.toDouble()) * 0.5 + 2.0
    val lineLength = ceil(halfDiagonal * 2.0).toInt() + 1
    val lineStep = (minOf(gray.width, gray.height) / 80).coerceIn(3, 8)
    val scratch = ByteArray(lineLength)
    val cx = gray.width * 0.5
    val cy = gray.height * 0.5
    val out = mutableListOf<QC1DResult>()
    val pending = mutableMapOf<String, QC1DPendingCandidate>()
    var finished = false
    for (angleDeg in QC1D_ANGLE_ORDER) {
        if (finished) break
        val angle = Math.toRadians(angleDeg.toDouble())
        val dx = cos(angle); val dy = sin(angle)
        val nx = -dy; val ny = dx
        var offset = -halfDiagonal
        while (offset <= halfDiagonal) {
            if (options.timeBudgetMs > 0.0 &&
                (System.nanoTime() - startNs) / 1_000_000.0 > options.timeBudgetMs
            ) {
                finished = true
                break
            }
            val originX = cx + nx * offset - dx * halfDiagonal
            val originY = cy + ny * offset - dy * halfDiagonal
            val line = ByteArray(lineLength)
            for (i in 0 until lineLength) {
                val px = originX + dx * i
                val py = originY + dy * i
                line[i] = grayAt(gray, px, py).toByte()
            }
            if (decodeLine(line, scratch, originX, originY, dx, dy, mask, gray, out, pending, maxResults)) {
                finished = true
                break
            }
            offset += lineStep
        }
    }
    return out
}

/** 一维码顶层 API，与 iOS QC1D.h 的公开函数对齐。 */
object QC1D {
    /**
     * 检测并解码灰度图中的第一个一维码。
     * @param gray 输入灰度图。
     * @param opts 识别选项，null 时使用默认选项。
     * @return 第一个结果；未找到抛 NOT_FOUND。
     */
    fun decodeGray(gray: QCGrayImage?, opts: QC1DOptions? = null): QC1DResult {
        if (gray == null || gray.isEmpty) throw QC1DException(QC1DErrorCode.NIL_IMAGE)
        return qc1DScanGray(gray, opts ?: QC1DOptions()).firstOrNull()
            ?: throw QC1DException(QC1DErrorCode.NOT_FOUND)
    }

    /**
     * 检测并解码灰度图中的全部一维码。
     * @param gray 输入灰度图。
     * @param opts 识别选项，null 时使用多码默认选项。
     * @return 结果列表；无结果返回空列表。
     */
    fun decodeAllGray(gray: QCGrayImage?, opts: QC1DOptions? = null): List<QC1DResult> {
        if (gray == null || gray.isEmpty) throw QC1DException(QC1DErrorCode.NIL_IMAGE)
        return qc1DScanGray(gray, opts ?: QC1DOptions(multi = true))
    }

    /**
     * 从 PNG 字节数据解码第一个一维码。
     * @param data PNG 文件字节数组。
     * @param opts 识别选项。
     * @return 第一个结果；图片不可读抛 IMAGE_READ，未找到抛 NOT_FOUND。
     */
    fun decodeData(data: ByteArray?, opts: QC1DOptions? = null): QC1DResult {
        if (data == null || data.isEmpty()) throw QC1DException(QC1DErrorCode.NIL_IMAGE)
        val gray = qcDecodePNG(data)
        if (gray.isEmpty) throw QC1DException(QC1DErrorCode.IMAGE_READ)
        return decodeGray(gray, opts)
    }

    /**
     * 从 PNG 字节数据解码全部一维码。
     * @param data PNG 文件字节数组。
     * @param opts 识别选项。
     * @return 结果列表。
     */
    fun decodeAllData(data: ByteArray?, opts: QC1DOptions? = null): List<QC1DResult> {
        if (data == null || data.isEmpty()) throw QC1DException(QC1DErrorCode.NIL_IMAGE)
        val gray = qcDecodePNG(data)
        if (gray.isEmpty) throw QC1DException(QC1DErrorCode.IMAGE_READ)
        return decodeAllGray(gray, opts)
    }

    /**
     * 从文件路径读取 PNG 并解码全部一维码。
     * @param path 文件路径。
     * @param opts 识别选项。
     * @return 结果列表；读取失败抛 IMAGE_READ。
     */
    fun decodeFile(path: String, opts: QC1DOptions? = null): List<QC1DResult> {
        val data = try { File(path).readBytes() } catch (e: Exception) {
            throw QC1DException(QC1DErrorCode.IMAGE_READ, e.message ?: QC1DErrorCode.IMAGE_READ.defaultMessage)
        }
        return decodeAllData(data, opts)
    }

    /**
     * 按指定码制生成一维码灰度图（含白色静区）。
     * @param text 待编码文本。
     * @param symbology 目标码制。
     * @param opts 生成选项。
     * @return 灰度图。
     */
    fun createGrayImage(
        text: String,
        symbology: QC1DBarcodeType,
        opts: QC1DGenerateOptions = QC1DGenerateOptions()
    ): QCGrayImage = qc1DCreateGrayImage(text, symbology, opts)

    /**
     * 按指定码制生成 PNG 图片数据。
     * @param text 待编码文本。
     * @param symbology 目标码制。
     * @param opts 生成选项。
     * @return PNG 字节数组。
     */
    fun generatePNGData(
        text: String,
        symbology: QC1DBarcodeType,
        opts: QC1DGenerateOptions = QC1DGenerateOptions()
    ): ByteArray = qcEncodePNG(createGrayImage(text, symbology, opts))

    /**
     * 按指定码制生成 PNG 并写入文件（覆盖同名文件）。
     * @param text 待编码文本。
     * @param symbology 目标码制。
     * @param filePath 输出路径。
     * @param opts 生成选项。
     */
    fun writePNGDataToFile(
        text: String,
        symbology: QC1DBarcodeType,
        filePath: String,
        opts: QC1DGenerateOptions = QC1DGenerateOptions()
    ) {
        val data = generatePNGData(text, symbology, opts)
        try {
            FileOutputStream(filePath).use { it.write(data) }
        } catch (e: Exception) {
            throw QC1DException(QC1DErrorCode.IMAGE_WRITE, e.message ?: QC1DErrorCode.IMAGE_WRITE.defaultMessage)
        }
    }
}

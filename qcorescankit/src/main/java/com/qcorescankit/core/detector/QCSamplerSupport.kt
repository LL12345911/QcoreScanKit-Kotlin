/*
 * QCSamplerSupport.kt
 * QcoreScanKit-Kotlin
 *
 * 采样公共支撑：模块/网格采样、网格校验、版本与格式信息读取、对齐图案定位、
 * 定位边缘回归追踪、遮挡软擦除修复与多方向矩阵解码。
 * 等价移植自 iOS Core/Detector/QCSamplerCommon.h、QCAlignment.h 的采样相关部分。
 */
package com.qcorescankit.core.detector

import com.qcorescankit.core.decoder.*
import com.qcorescankit.core.geom.*
import com.qcorescankit.core.imageproc.*
import kotlin.math.*

/** 投影函数：模块坐标 (u, v) -> 图像坐标。 */
typealias QCProjection = (Double, Double) -> QCPoint

/** Finder 三元组：TL / TR / BL 定位图案与候选得分。 */
data class QCFinderPatternSet(
    val tl: QCConcentricPattern,
    val tr: QCConcentricPattern,
    val bl: QCConcentricPattern,
    val score: Double = 0.0
)

/** 平面采样上下文，供曲面/形变采样复用。 */
data class QCPlanarContext(
    val dim: Int = 0,
    val baseH: QCTransform? = null,
    val brAlign: QCPoint = qcPointZero(),
    val brAlignFound: Boolean = false,
    val plausible: Boolean = false
)

/** 网格快速校验统计，用于判断候选维度/投影是否可信。 */
data class QCGridValidateStats(
    val valid: Boolean = false,
    val coreHits: Int = 0,
    val rowRatio: Double = 0.0,
    val colRatio: Double = 0.0,
    val fmtOK: Boolean = false,
    val fmtHD: Int = 99,
    val verMatched: Boolean = false
)

/** 采样单个模块位与置信度（1..255，越界为 0）。 */
fun qcSampleModule(
    gray: QCGrayImage?,
    bm: QCBitMatrix?,
    integ: QCIntegralImage?,
    pt: QCPoint,
    outConf: IntArray
): Boolean {
    if (!pt.x.isFinite() || !pt.y.isFinite()) {
        outConf[0] = 0
        return false
    }
    if (bm != null) {
        if (pt.x < 0 || pt.y < 0) {
            outConf[0] = 0
            return false
        }
        val ix = pt.x.toInt()
        val iy = pt.y.toInt()
        if (ix >= bm.width || iy >= bm.height) {
            outConf[0] = 0
            return false
        }
        val bits = bm.bits
        val row = iy * bm.width
        val centerOn = (bits[row + ix].toInt() and 0xFF) != 0
        val fx = pt.x - ix
        val fy = pt.y - iy
        if (fx >= 0.25 && fx < 0.75 && fy >= 0.25 && fy < 0.75) {
            outConf[0] = 210
            return centerOn
        }
        var blackW = if (centerOn) 2 else 0
        if (fx >= 0.25) {
            if (centerOn) blackW++
        } else if (ix > 0) {
            if ((bits[row + ix - 1].toInt() and 0xFF) != 0) blackW++
        } else if (centerOn) blackW++
        if (fx < 0.75) {
            if (centerOn) blackW++
        } else if (ix + 1 < bm.width) {
            if ((bits[row + ix + 1].toInt() and 0xFF) != 0) blackW++
        } else if (centerOn) blackW++
        if (fy >= 0.25) {
            if (centerOn) blackW++
        } else if (iy > 0) {
            if ((bits[(iy - 1) * bm.width + ix].toInt() and 0xFF) != 0) blackW++
        } else if (centerOn) blackW++
        if (fy < 0.75) {
            if (centerOn) blackW++
        } else if (iy + 1 < bm.height) {
            if ((bits[(iy + 1) * bm.width + ix].toInt() and 0xFF) != 0) blackW++
        } else if (centerOn) blackW++

        val bit = blackW >= 3
        if (blackW == 0 || blackW == 6) {
            outConf[0] = 210
            return bit
        }
        val agree = abs((2 * blackW - 6).toDouble())
        var c = 40.0 + agree * 20.0
        if (gray != null && !gray.isEmpty && integ != null) {
            val v = gray.sampleBilinear(pt.x, pt.y)
            val thresh = qcLocalThresholdAt(gray, integ, pt.x, pt.y, 31)
            val contrast = abs(thresh - v)
            c = agree * 16.0 + contrast * 4.0
        }
        outConf[0] = c.coerceIn(1.0, 255.0).roundToInt()
        return bit
    }
    if (gray != null && !gray.isEmpty) {
        if (pt.x < -2 || pt.y < -2 || pt.x > gray.width + 2.0 || pt.y > gray.height + 2.0) {
            outConf[0] = 0
            return false
        }
        val v = (2.0 * gray.sampleBilinear(pt.x, pt.y) +
            gray.sampleBilinear(pt.x - 0.25, pt.y) +
            gray.sampleBilinear(pt.x + 0.25, pt.y) +
            gray.sampleBilinear(pt.x, pt.y - 0.25) +
            gray.sampleBilinear(pt.x, pt.y + 0.25)) / 6.0
        val thresh = qcLocalThresholdAt(gray, integ, pt.x, pt.y, 31)
        val diff = thresh - v
        val bit = diff > 0.0
        outConf[0] = (abs(diff) * 8.0).coerceIn(1.0, 255.0).roundToInt()
        return bit
    }
    outConf[0] = 0
    return false
}

/** 快速采样单个模块位；置信度为 0 视为无效。 */
fun qcSampleBitFast(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?, pt: QCPoint, outBit: BooleanArray
): Boolean {
    if (bm != null) {
        if (pt.x < 0 || pt.y < 0) return false
        val ix = pt.x.toInt()
        val iy = pt.y.toInt()
        if (ix >= bm.width || iy >= bm.height) return false
        outBit[0] = bm.get(ix, iy)
        return true
    }
    val conf = IntArray(1)
    outBit[0] = qcSampleModule(gray, null, integ, pt, conf)
    return conf[0] > 0
}

/** 读取矩阵格式信息并返回有效候选的最小汉明距离；无有效候选返回 99。 */
fun qcFormatHammingDistanceForMatrix(matrix: BooleanArray, dim: Int): Int {
    if (dim < 21 || dim > 177 || matrix.size < dim * dim) return 99
    var best = 99
    for (mirror in 0..1) for (rot in 0..3) {
        if (mirror == 1 && rot > 0) continue
        val m = if (mirror == 0 && rot == 0) matrix else transformMatrixConf(null, matrix, dim, mirror == 1, rot).second
        val (f1, f2) = qcReadFormatBits(m, dim)
        qcDecodeFormatInformation(f1, f2)?.let { if (it.hammingDist < best) best = it.hammingDist }
    }
    return best
}

/** 读取版本信息（模块坐标 + 投影）。 */
fun qcReadVersionBits(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?, dim: Int,
    h: QCTransform, outVersion: IntArray
): Boolean {
    if (dim < 45) return false
    var bits1 = 0
    var bits2 = 0
    val conf = IntArray(1)
    for (r in 0 until 6) for (c in 0 until 3) {
        val pt = qcTransformProject(h, (dim - 11 + c) + 0.5, r + 0.5)
        if (qcSampleModule(gray, bm, integ, pt, conf)) bits1 = bits1 or (1 shl (r * 3 + c))
    }
    for (c in 0 until 6) for (r in 0 until 3) {
        val pt = qcTransformProject(h, c + 0.5, (dim - 11 + r) + 0.5)
        if (qcSampleModule(gray, bm, integ, pt, conf)) bits2 = bits2 or (1 shl (c * 3 + r))
    }
    val ver = qcDecodeVersionInformation(bits1, bits2)
    if (ver == 0) return false
    outVersion[0] = ver
    return true
}

/** 由 Finder 7x7 外角与 u/v 轴构造 0..7 模块坐标到图像坐标的局部单应。 */
fun qcFinderCornerTransform(p: QCConcentricPattern, uVec: QCPoint, vVec: QCPoint): QCTransform? {
    val corners = p.corners ?: return null
    val uDir = qcPointNormalize(uVec)
    val vDir = qcPointNormalize(vVec)
    if (qcPointLenSq(uDir) == 0.0 || qcPointLenSq(vDir) == 0.0) return null
    var tlC = qcPointZero(); var trC = qcPointZero(); var brC = qcPointZero(); var blC = qcPointZero()
    var bestTL = -1e18; var bestTR = -1e18; var bestBR = -1e18; var bestBL = -1e18
    for (c in corners) {
        val d = qcPointSub(c, p.center)
        val du = d.x * uDir.x + d.y * uDir.y
        val dv = d.x * vDir.x + d.y * vDir.y
        var s = -du - dv; if (s > bestTL) { bestTL = s; tlC = c }
        s = du - dv; if (s > bestTR) { bestTR = s; trC = c }
        s = du + dv; if (s > bestBR) { bestBR = s; brC = c }
        s = -du + dv; if (s > bestBL) { bestBL = s; blC = c }
    }
    if ((tlC.x == trC.x && tlC.y == trC.y) || (trC.x == brC.x && trC.y == brC.y) ||
        (brC.x == blC.x && brC.y == blC.y) || (blC.x == tlC.x && blC.y == tlC.y)
    ) return null
    val src = QCQuad(arrayOf(QCPoint(0.0, 0.0), QCPoint(7.0, 0.0), QCPoint(7.0, 7.0), QCPoint(0.0, 7.0)))
    val dst = QCQuad(arrayOf(tlC, trC, brC, blC))
    return qcTransformGeneral(src, dst)
}

/** 从三个 Finder 外角直接读取版本信息（版本 >= 7）。 */
fun qcReadVersionBitsFromFinders(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, outVersion: IntArray
): Boolean {
    val uVec = qcPointSub(set.tr.center, set.tl.center)
    val vVec = qcPointSub(set.bl.center, set.tl.center)
    val uDir = qcPointNormalize(uVec)
    val vDir = qcPointNormalize(vVec)
    if (qcPointLenSq(uDir) == 0.0 || qcPointLenSq(vDir) == 0.0) return false
    val hTR = qcFinderCornerTransform(set.tr, uVec, vVec)
    val hBL = qcFinderCornerTransform(set.bl, uVec, vVec)
    if (hTR != null || hBL != null) {
        var c1 = 0
        var c2 = 0
        val bit = BooleanArray(1)
        if (hTR != null) for (r in 0 until 6) for (c in 0 until 3) {
            val pt = qcTransformProject(hTR, (c - 4) + 0.5, r + 0.5)
            if (qcSampleBitFast(gray, bm, integ, pt, bit) && bit[0]) c1 = c1 or (1 shl (r * 3 + c))
        }
        if (hBL != null) for (c in 0 until 6) for (r in 0 until 3) {
            val pt = qcTransformProject(hBL, c + 0.5, (r - 4) + 0.5)
            if (qcSampleBitFast(gray, bm, integ, pt, bit) && bit[0]) c2 = c2 or (1 shl (c * 3 + r))
        }
        val ver = qcDecodeVersionInformation(c1, c2)
        if (ver >= 7) { outVersion[0] = ver; return true }
    }
    val msTRu = qcEstimateModuleSizeAlongRay(bm, set.tr.center, set.tl.center, set.tr.moduleSize)
    val msTRv = qcEstimateModuleSizeAlongRay(
        bm, set.tr.center, qcPointAdd(set.tr.center, qcPointMul(vDir, 20.0)), msTRu
    )
    val msBLu = qcEstimateModuleSizeAlongRay(
        bm, set.bl.center, qcPointAdd(set.bl.center, qcPointMul(uDir, 20.0)), set.bl.moduleSize
    )
    val msBLv = qcEstimateModuleSizeAlongRay(bm, set.bl.center, set.tl.center, msBLu)
    var bits1 = 0
    var bits2 = 0
    val bit = BooleanArray(1)
    for (r in 0 until 6) for (c in 0 until 3) {
        val du = c - 7.0
        val dv = r - 3.0
        val pt = qcPointAdd(
            qcPointAdd(set.tr.center, qcPointMul(uDir, du * msTRu)), qcPointMul(vDir, dv * msTRv)
        )
        qcSampleBitFast(gray, bm, integ, pt, bit)
        if (bit[0]) bits1 = bits1 or (1 shl (r * 3 + c))
    }
    for (c in 0 until 6) for (r in 0 until 3) {
        val du = c - 3.0
        val dv = r - 7.0
        val pt = qcPointAdd(
            qcPointAdd(set.bl.center, qcPointMul(uDir, du * msBLu)), qcPointMul(vDir, dv * msBLv)
        )
        qcSampleBitFast(gray, bm, integ, pt, bit)
        if (bit[0]) bits2 = bits2 or (1 shl (c * 3 + r))
    }
    val ver = qcDecodeVersionInformation(bits1, bits2)
    if (ver == 0) return false
    outVersion[0] = ver
    return true
}

/** 由 TL/TR/BR/BL 四点构造模块网格单应；brIsOuterCorner 为 true 时 BR 对应 (dim,dim)。 */
fun qcMakeFinderTransform(
    dim: Int, tl: QCPoint, tr: QCPoint, br: QCPoint, bl: QCPoint, brIsOuterCorner: Boolean
): QCTransform? {
    val d = dim.toDouble()
    val brCoord = if (brIsOuterCorner) QCPoint(d, d) else QCPoint(d - 3.5, d - 3.5)
    val src = QCQuad(arrayOf(QCPoint(3.5, 3.5), QCPoint(d - 3.5, 3.5), brCoord, QCPoint(3.5, d - 3.5)))
    val dst = QCQuad(arrayOf(tl, tr, br, bl))
    return qcTransformGeneral(src, dst)
}

/** 由 TL/TR/BR 对齐图案/BL 构造模块网格单应。 */
fun qcMakeAlignTransform(
    dim: Int, tl: QCPoint, tr: QCPoint, brAlign: QCPoint, bl: QCPoint
): QCTransform? {
    val d = dim.toDouble()
    val src = QCQuad(arrayOf(QCPoint(3.5, 3.5), QCPoint(d - 3.5, 3.5), QCPoint(d - 6.5, d - 6.5), QCPoint(3.5, d - 3.5)))
    val dst = QCQuad(arrayOf(tl, tr, brAlign, bl))
    return qcTransformGeneral(src, dst)
}

/** 1D 对齐图案 1:1:1 游程校验，输出中心坐标与匹配得分。 */
private class Align1DResult(val center: Double, val score: Double)

private fun qcCheckAlignment1D(
    bm: QCBitMatrix, startX: Int, startY: Int, dx: Int, dy: Int, ms: Double
): Align1DResult? {
    val w = bm.width
    val h = bm.height
    if (startX < 0 || startY < 0 || startX >= w || startY >= h) return null
    if (!bm.get(startX, startY)) return null
    var maxHalf = ceil(ms * 4.5).toInt().coerceAtLeast(5)
    var bCenter = 0; var wLeft = 0; var wRight = 0; var bLeft = 0; var bRight = 0
    val stride = dy * w + dx
    var x = startX; var y = startY
    var idx = startY * w + startX
    var steps = 0
    while (x in 0 until w && y in 0 until h && (bm.bits[idx].toInt() and 0xFF) != 0 && steps < maxHalf) {
        bCenter++; x -= dx; y -= dy; idx -= stride; steps++
    }
    if (x !in 0 until w || y !in 0 until h || bCenter == 0) return null
    while (x in 0 until w && y in 0 until h && (bm.bits[idx].toInt() and 0xFF) == 0 && steps < maxHalf) {
        wLeft++; x -= dx; y -= dy; idx -= stride; steps++
    }
    if (x !in 0 until w || y !in 0 until h || wLeft == 0) return null
    while (x in 0 until w && y in 0 until h && (bm.bits[idx].toInt() and 0xFF) != 0 && steps < maxHalf) {
        bLeft++; x -= dx; y -= dy; idx -= stride; steps++
    }
    if (bLeft == 0) return null

    x = startX + dx; y = startY + dy; idx = y * w + x; steps = 0
    while (x in 0 until w && y in 0 until h && (bm.bits[idx].toInt() and 0xFF) != 0 && steps < maxHalf) {
        bCenter++; x += dx; y += dy; idx += stride; steps++
    }
    if (x !in 0 until w || y !in 0 until h) return null
    while (x in 0 until w && y in 0 until h && (bm.bits[idx].toInt() and 0xFF) == 0 && steps < maxHalf) {
        wRight++; x += dx; y += dy; idx += stride; steps++
    }
    if (x !in 0 until w || y !in 0 until h || wRight == 0) return null
    while (x in 0 until w && y in 0 until h && (bm.bits[idx].toInt() and 0xFF) != 0 && steps < maxHalf) {
        bRight++; x += dx; y += dy; idx += stride; steps++
    }
    if (bRight == 0) return null

    val minW = max(0.5, ms * 0.35)
    val maxW = max(2.5, ms * 2.3)
    if (bCenter < minW || bCenter > maxW || wLeft < minW || wLeft > maxW || wRight < minW || wRight > maxW ||
        bLeft < minW * 0.8 || bRight < minW * 0.8
    ) return null
    val coreTotal = (wLeft + bCenter + wRight).toDouble()
    val estMS = coreTotal / 3.0
    if (abs(estMS - ms) > ms * 0.75) return null
    val errFrac = (abs(wLeft - estMS) + abs(bCenter - estMS) + abs(wRight - estMS)) / (3.0 * estMS)
    if (errFrac > 0.65) return null
    val offset = bRight + wRight + bCenter * 0.5
    val centerCoord = if (dx != 0) x - dx * offset else y - dy * offset
    return Align1DResult(centerCoord, 1.0 - errFrac)
}

/** 对齐图案同心环中心细化，支持灰度中心黑点质心亚像素修正。 */
private fun qcCenterOfAlignmentRing(
    bm: QCBitMatrix, gray: QCGrayImage?, center: QCPoint, ms: Double
): QCPoint? {
    val step = max(0.2, ms * 0.18)
    val maxDist = ms * 2.8
    var sumX = 0.0; var sumY = 0.0; var wSum = 0.0
    for (i in 0 until 8) {
        val angle = i * PI / 8.0
        val dx = cos(angle); val dy = sin(angle)
        val p = qcTraceConcentricRay(bm, center, dx, dy, step, maxDist)
        val n = qcTraceConcentricRay(bm, center, -dx, -dy, step, maxDist)
        if (p.ok && n.ok) {
            sumX += (p.r1.x + n.r1.x) * 0.5 * 2.0
            sumY += (p.r1.y + n.r1.y) * 0.5 * 2.0
            wSum += 2.0
            if (p.r2.x >= 0 && n.r2.x >= 0) {
                sumX += (p.r2.x + n.r2.x) * 0.5
                sumY += (p.r2.y + n.r2.y) * 0.5
                wSum += 1.0
            }
        }
    }
    if (wSum < 4.0) return null
    var refined = QCPoint(sumX / wSum, sumY / wSum)
    if (gray != null && !gray.isEmpty && ms >= 2.0) {
        val rad = max(1.0, floor(ms * 0.65)).toInt()
        val cx = round(refined.x).toInt(); val cy = round(refined.y).toInt()
        var maxVal = 0
        for (y in cy - rad - 1..cy + rad + 1) for (x in cx - rad - 1..cx + rad + 1) {
            val v = gray.pixelAt(x, y)
            if (v > maxVal) maxVal = v
        }
        var gx = 0.0; var gy = 0.0; var gSum = 0.0
        for (y in cy - rad..cy + rad) for (x in cx - rad..cx + rad) {
            val w = (maxVal - gray.pixelAt(x, y)).toDouble()
            if (w > 0.0) { gx += (x + 0.5) * w; gy += (y + 0.5) * w; gSum += w }
        }
        if (gSum > 0.0) {
            val gCenter = QCPoint(gx / gSum, gy / gSum)
            if (qcPointDist(gCenter, refined) <= ms * 0.5) {
                refined = qcPointMidpoint(refined, gCenter)
            }
        }
    }
    return refined
}

/** 螺旋搜索对齐图案，返回精确中心；未找到返回 null。 */
fun qcLocateAlignmentPatternImpl(
    bm: QCBitMatrix?, gray: QCGrayImage?, moduleSize: Double, estimate: QCPoint, searchRadius: Double
): QCPoint? {
    if (bm == null || moduleSize <= 0.0 || searchRadius <= 0.0) return null
    var bestDistSq = Double.MAX_VALUE
    var bestScore = -1.0
    var bestPt = qcPointZero()
    val sr2 = searchRadius * searchRadius
    fun check(x: Int, y: Int) {
        if (x < 0 || y < 0 || x >= bm.width || y >= bm.height || !bm.get(x, y)) return
        val dx0 = x - estimate.x
        val dy0 = y - estimate.y
        if (dx0 * dx0 + dy0 * dy0 > sr2) return
        val h = qcCheckAlignment1D(bm, x, y, 1, 0, moduleSize) ?: return
        val v = qcCheckAlignment1D(bm, round(h.center).toInt(), y, 0, 1, moduleSize) ?: return
        var hCenter = h.center
        var hScore = h.score
        if (round(v.center).toInt() != y) {
            val h2 = qcCheckAlignment1D(bm, round(h.center).toInt(), round(v.center).toInt(), 1, 0, moduleSize)
            if (h2 != null) { hCenter = h2.center; hScore = h2.score }
        }
        var cand = QCPoint(hCenter, v.center)
        val refined = qcCenterOfAlignmentRing(bm, gray, cand, moduleSize)
        if (refined != null && qcPointDist(refined, cand) <= moduleSize) cand = refined
        if (qcPointDist(cand, estimate) > searchRadius + moduleSize) return
        val score = (hScore + v.score) * 0.5
        val dSq = qcPointDistSq(cand, estimate)
        if (score > bestScore + 0.15 || (abs(score - bestScore) <= 0.15 && dSq < bestDistSq)) {
            bestScore = score; bestDistSq = dSq; bestPt = cand
        }
    }
    val cx = round(estimate.x).toInt()
    val cy = round(estimate.y).toInt()
    var maxR = ceil(searchRadius).toInt().coerceAtLeast(2)
    var step = 1
    if (maxR > 24 && moduleSize > 4.0) step = max(2.0, floor(moduleSize * 0.35)).toInt()
    check(cx, cy)
    if (bestScore >= 0.75) return bestPt
    var r = step
    while (r <= maxR) {
        var dx = -r
        while (dx <= r) {
            check(cx + dx, cy - r)
            check(cx + dx, cy + r)
            dx += step
        }
        var dy = -r + step
        while (dy <= r - step) {
            check(cx - r, cy + dy)
            check(cx + r, cy + dy)
            dy += step
        }
        if (bestScore > 0) return bestPt
        r += step
    }
    return null
}

/** 追踪 Finder 指定层边界并拟合正交回归直线（edgeNum=2 内边界，3 外边界）。 */
fun qcTraceFinderEdge(
    bm: QCBitMatrix?, center: QCPoint, tangentDir: QCPoint, normalDir: QCPoint, ms: Double, edgeNum: Int
): QCRegressionLine {
    val line = QCRegressionLine()
    if (bm == null || ms <= 0.0 || edgeNum <= 0) return line
    val tDir = qcPointNormalize(tangentDir)
    val nDir = qcPointNormalize(normalDir)
    if (qcPointLenSq(tDir) == 0.0 || qcPointLenSq(nDir) == 0.0) return line
    val step = 0.25
    val maxDist = max(8.0, ms * 6.0)
    val numStations = 9
    for (i in 0 until numStations) {
        val frac = -1.3 + 2.6 * i / (numStations - 1)
        val origin = qcPointAdd(center, qcPointMul(tDir, frac * ms))
        val ox = floor(origin.x).toInt(); val oy = floor(origin.y).toInt()
        if (!bm.isIn(ox, oy) || !bm.get(ox, oy)) continue
        var prevBlack = true
        var transitions = 0
        var d = step
        while (d <= maxDist) {
            val px = origin.x + nDir.x * d
            val py = origin.y + nDir.y * d
            val ix = floor(px).toInt(); val iy = floor(py).toInt()
            if (!bm.isIn(ix, iy)) break
            val curBlack = bm.get(ix, iy)
            if (curBlack != prevBlack) {
                transitions++
                if (transitions == edgeNum) {
                    line.addPoint(QCPoint(px - nDir.x * step * 0.5, py - nDir.y * step * 0.5))
                    break
                }
                prevBlack = curBlack
            }
            d += step
        }
    }
    if (line.count >= 3) {
        line.setDirectionInward(qcPointNeg(nDir))
        line.evaluate(max(1.0, ms * 0.5), trim = true)
    }
    return line
}

/** 快速网格校验：定位核心命中、时序图案比例、格式信息与版本信息匹配。 */
fun qcQuickValidateGridStats(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?, dim: Int, proj: QCProjection
): QCGridValidateStats {
    val d = dim.toDouble()
    var coreHits = 0
    val cps = listOf(Pair(3.5, 3.5), Pair(d - 3.5, 3.5), Pair(3.5, d - 3.5))
    val bit = BooleanArray(1)
    for ((u, v) in cps) {
        if (qcSampleBitFast(gray, bm, integ, proj(u, v), bit) && bit[0]) coreHits++
    }
    if (coreHits < 2) return QCGridValidateStats(coreHits = coreHits)

    val step = if (dim > 57) 3 else 1
    var rowMatch = 0; var rowTot = 0; var colMatch = 0; var colTot = 0
    var k = 8
    while (k <= dim - 9) {
        val exp = (k and 1) == 0
        if (qcSampleBitFast(gray, bm, integ, proj(k + 0.5, 6.5), bit)) {
            rowTot++; if (bit[0] == exp) rowMatch++
        }
        if (qcSampleBitFast(gray, bm, integ, proj(6.5, k + 0.5), bit)) {
            colTot++; if (bit[0] == exp) colMatch++
        }
        k += step
    }
    if (rowTot == 0 && colTot == 0) return QCGridValidateStats(coreHits = coreHits)
    val rowRatio = if (rowTot > 0) rowMatch.toDouble() / rowTot else 0.0
    val colRatio = if (colTot > 0) colMatch.toDouble() / colTot else 0.0

    var st = QCGridValidateStats(coreHits = coreHits, rowRatio = rowRatio, colRatio = colRatio)
    if (dim == 21) {
        if ((rowMatch >= 3 && colMatch >= 3) || rowMatch == rowTot || colMatch == colTot) {
            return st.copy(valid = true)
        }
    } else {
        if ((rowRatio >= 0.62 && colRatio >= 0.50) || (colRatio >= 0.62 && rowRatio >= 0.50) ||
            rowRatio >= 0.72 || colRatio >= 0.72
        ) return st.copy(valid = true)
    }

    // 定时图案受损时回退：格式信息 <= 1 位错或版本位匹配
    var f1 = 0
    var f2 = 0
    val coords1 = arrayOf(
        0 to 8, 1 to 8, 2 to 8, 3 to 8, 4 to 8, 5 to 8, 7 to 8, 8 to 8,
        8 to 7, 8 to 5, 8 to 4, 8 to 3, 8 to 2, 8 to 1, 8 to 0
    )
    for ((u, v) in coords1) {
        val b = qcSampleBitFast(gray, bm, integ, proj(u + 0.5, v + 0.5), bit) && bit[0]
        f1 = (f1 shl 1) or if (b) 1 else 0
    }
    for (r in dim - 1 downTo dim - 7) {
        val b = qcSampleBitFast(gray, bm, integ, proj(8.5, r + 0.5), bit) && bit[0]
        f2 = (f2 shl 1) or if (b) 1 else 0
    }
    for (c in dim - 8 until dim) {
        val b = qcSampleBitFast(gray, bm, integ, proj(c + 0.5, 8.5), bit) && bit[0]
        f2 = (f2 shl 1) or if (b) 1 else 0
    }
    qcDecodeFormatInformation(f1, f2)?.let { fi ->
        st = st.copy(fmtOK = true, fmtHD = fi.hammingDist)
        if (fi.hammingDist <= 1 && (rowRatio >= 0.45 || colRatio >= 0.45)) {
            return st.copy(valid = true)
        }
    }
    if (dim >= 45) {
        var vb1 = 0
        var vb2 = 0
        for (r in 0 until 6) for (c in 0 until 3) {
            val b = qcSampleBitFast(gray, bm, integ, proj(dim - 11 + c + 0.5, r + 0.5), bit) && bit[0]
            if (b) vb1 = vb1 or (1 shl (r * 3 + c))
        }
        for (c in 0 until 6) for (r in 0 until 3) {
            val b = qcSampleBitFast(gray, bm, integ, proj(c + 0.5, dim - 11 + r + 0.5), bit) && bit[0]
            if (b) vb2 = vb2 or (1 shl (c * 3 + r))
        }
        val ver = qcDecodeVersionInformation(vb1, vb2)
        if (ver != 0 && 17 + 4 * ver == dim) {
            return st.copy(verMatched = true, valid = true)
        }
    }
    return st
}

/** 采样单个投影模块：模块足够大时沿局部基向量取 5 点投票，降低模糊/污渍边界误判。 */
fun qcSampleProjectedModule(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?, proj: QCProjection,
    c: Int, r: Int, outLuma: DoubleArray?, lumaIndex: Int, outConf: IntArray
): Boolean {
    val p0 = proj(c + 0.5, r + 0.5)
    if (!p0.x.isFinite() || !p0.y.isFinite()) {
        outLuma?.set(lumaIndex, 0.0)
        outConf[0] = 0
        return false
    }
    if (outLuma != null) outLuma[lumaIndex] = gray?.sampleBilinear(p0.x, p0.y) ?: 0.0
    if (gray == null) return qcSampleModule(gray, bm, integ, p0, outConf)

    val px = proj(c + 1.5, r + 0.5)
    val py = proj(c + 0.5, r + 1.5)
    val du = qcPointSub(px, p0)
    val dv = qcPointSub(py, p0)
    val foot = max(hypot(du.x, du.y), hypot(dv.x, dv.y))
    if (foot < 2.4) return qcSampleModule(gray, bm, integ, p0, outConf)

    val offsets = arrayOf(
        doubleArrayOf(0.0, 0.0), doubleArrayOf(0.22, 0.0), doubleArrayOf(-0.22, 0.0),
        doubleArrayOf(0.0, 0.22), doubleArrayOf(0.0, -0.22)
    )
    var ones = 0; var valid = 0; var confSum = 0.0
    var centerBit = false
    val cf = IntArray(1)
    for (i in 0 until 5) {
        val pt = qcPointAdd(p0, qcPointAdd(qcPointMul(du, offsets[i][0]), qcPointMul(dv, offsets[i][1])))
        cf[0] = 0
        val bit = qcSampleModule(gray, bm, integ, pt, cf)
        if (cf[0] == 0) continue
        valid++
        confSum += cf[0]
        if (bit) ones++
        if (i == 0) centerBit = bit
    }
    if (valid == 0) { outConf[0] = 0; return false }
    val bit = if (ones * 2 > valid) true else if (ones * 2 < valid) false else centerBit
    val agree = if (bit) ones else valid - ones
    val ratio = agree.toDouble() / valid
    var conf = (confSum / valid) * ratio * ratio
    if (valid < 5) conf *= 0.75
    outConf[0] = conf.coerceIn(1.0, 255.0).roundToInt()
    return bit
}

/** 采样完整模块网格，填充位、置信度与中心灰度。 */
fun qcSampleProjectedGrid(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?, dim: Int, proj: QCProjection,
    bits: BooleanArray, conf: ByteArray, luma: DoubleArray?
) {
    val cf = IntArray(1)
    for (r in 0 until dim) {
        val off = r * dim
        for (c in 0 until dim) {
            val idx = off + c
            val bit = qcSampleProjectedModule(gray, bm, integ, proj, c, r, luma, idx, cf)
            bits[idx] = bit
            conf[idx] = cf[0].coerceIn(0, 255).toByte()
        }
    }
}

/** 对低置信度模块按 3x3 邻域多数翻转，生成供 RS 验证的修复候选矩阵。 */
fun qcBuildMajorityRepairGrid(bits: BooleanArray, conf: ByteArray, dim: Int, outBits: BooleanArray) {
    System.arraycopy(bits, 0, outBits, 0, dim * dim)
    for (r in 1 until dim - 1) for (c in 1 until dim - 1) {
        val idx = r * dim + c
        if ((conf[idx].toInt() and 0xFF) >= 48) continue
        var ones = 0
        for (dy in -1..1) for (dx in -1..1) {
            if (dx == 0 && dy == 0) continue
            if (bits[(r + dy) * dim + (c + dx)]) ones++
        }
        if (ones >= 6) outBits[idx] = true else if (ones <= 2) outBits[idx] = false
    }
}

/** 右下角对齐图案 5x5 匹配得分（0..25）。 */
fun qcAlignmentPatternScore(bits: BooleanArray, dim: Int): Int {
    if (dim < 25) return -1
    val c = dim - 7
    if (c < 2 || c + 2 >= dim) return -1
    var score = 0
    for (dy in -2..2) for (dx in -2..2) {
        val r = max(abs(dx), abs(dy))
        val expectedDark = (r == 0 || r == 2)
        if (bits[(c + dy) * dim + (c + dx)] == expectedDark) score++
    }
    return score
}

/** 三个 7x7 定位图案匹配得分（0..147）。 */
fun qcFinderPatternScore(bits: BooleanArray, dim: Int): Int {
    if (dim < 21) return 0
    val centers = arrayOf(3 to 3, dim - 4 to 3, 3 to dim - 4)
    var score = 0
    for ((cx, cy) in centers) for (dy in -3..3) for (dx in -3..3) {
        val x = cx + dx; val y = cy + dy
        if (x < 0 || x >= dim || y < 0 || y >= dim) continue
        val maxAbs = max(abs(dx), abs(dy))
        val expectedDark = (maxAbs == 3 || maxAbs <= 1)
        if (bits[y * dim + x] == expectedDark) score++
    }
    return score
}

/** 变换矩阵及可选置信度/外部置信度数组（dihedral 8 方向）。 */
private fun transformMatrixConf(
    conf: ByteArray?, src: BooleanArray, dim: Int, mirror: Boolean, rot: Int
): Pair<ByteArray?, BooleanArray> {
    var cur = src
    var curConf = conf
    if (mirror) {
        val m = BooleanArray(dim * dim)
        val oldConf = curConf
        val mc = oldConf?.let { ByteArray(dim * dim) }
        for (r in 0 until dim) for (c in 0 until dim) {
            val dst = r * dim + (dim - 1 - c)
            val s = r * dim + c
            m[dst] = cur[s]
            if (mc != null) mc[dst] = oldConf!![s]
        }
        cur = m; curConf = mc
    }
    repeat(rot) {
        val m = BooleanArray(dim * dim)
        val oldConf = curConf
        val mc = oldConf?.let { ByteArray(dim * dim) }
        for (r in 0 until dim) for (c in 0 until dim) {
            val dst = c * dim + (dim - 1 - r)
            val s = r * dim + c
            m[dst] = cur[s]
            if (mc != null) mc[dst] = oldConf!![s]
        }
        cur = m; curConf = mc
    }
    return Pair(curConf, cur)
}

/** 对采样矩阵尝试 8 种 dihedral 方向并解码；返回结果与对应方向矩阵。 */
fun qcDecodeMatrixAnyOrientation(
    bits: BooleanArray, conf: ByteArray?, dim: Int
): Pair<QCQRDecoded, BooleanArray>? {
    fun plausible(res: QCQRDecoded, b: BooleanArray): Boolean {
        val limit = if (dim <= 21) 24 else dim.coerceIn(24, 48)
        if (res.bitErrors <= limit) return true
        // 纠错量较大时必须确认采样网格仍命中定位图案/对齐图案，避免错误维度网格经 RS
        // 恰好纠成另一个合法码字而被误认为有效二维码。
        if (qcFinderPatternScore(b, dim) < 115) return false
        if (dim < 25) return true
        return qcAlignmentPatternScore(b, dim) >= 18
    }
    for (rot in 0..3) {
        val (vc, vb) = transformMatrixConf(conf, bits, dim, false, rot)
        val res = qcDecodeQRMatrix(vb, vc)
        if (res != null && plausible(res, vb)) return Pair(res, vb)
    }
    for (rot in 0..3) {
        val (vc, vb) = transformMatrixConf(conf, bits, dim, true, rot)
        val res = qcDecodeQRMatrix(vb, vc)
        if (res != null && plausible(res, vb)) return Pair(res, vb)
    }
    return null
}

/** 对已采样网格执行主解码与遮挡修复候选解码（软擦除 + 多数修复）。 */
fun qcDecodeSampledGridWithRecovery(
    gray: QCGrayImage?, bits: BooleanArray, conf: ByteArray, luma: DoubleArray?, dim: Int
): QCQRDecoded? {
    qcDecodeMatrixAnyOrientation(bits, conf, dim)?.let { return it.first }
    val n = dim * dim
    val altConf = conf.copyOf()
    var changed = 0
    if (gray != null && luma != null) {
        val flatMask = BooleanArray(n)
        var flatCount = 0
        for (r in 0 until dim) for (c in 0 until dim) {
            val r0 = max(0, r - 2); val r1 = min(dim - 1, r + 2)
            val c0 = max(0, c - 2); val c1 = min(dim - 1, c + 2)
            var lo = luma[r * dim + c]
            var hi = lo
            for (rr in r0..r1) for (cc in c0..c1) {
                val v = luma[rr * dim + cc]
                if (v < lo) lo = v
                if (v > hi) hi = v
            }
            val isFlat = hi - lo < 18.0
            val isWashout = lo >= 190.0 && hi - lo < 95.0
            if (isFlat || isWashout) { flatMask[r * dim + c] = true; flatCount++ }
        }
        if (flatCount >= 4) {
            val dilated = BooleanArray(n)
            for (r in 0 until dim) for (c in 0 until dim) {
                if (!flatMask[r * dim + c]) continue
                val r0 = max(0, r - 2); val r1 = min(dim - 1, r + 2)
                val c0 = max(0, c - 2); val c1 = min(dim - 1, c + 2)
                for (rr in r0..r1) for (cc in c0..c1) dilated[rr * dim + cc] = true
            }
            for (idx in 0 until n) {
                if (dilated[idx] && (altConf[idx].toInt() and 0xFF) > 4) {
                    altConf[idx] = 4
                    changed++
                }
            }
        }
    }
    if (changed >= 8 && qcFormatHammingDistanceForMatrix(bits, dim) <= 1) {
        qcDecodeMatrixAnyOrientation(bits, altConf, dim)?.let { return it.first }
    }
    if (changed >= 4 && qcFormatHammingDistanceForMatrix(bits, dim) <= 1) {
        val repairBits = BooleanArray(n)
        qcBuildMajorityRepairGrid(bits, altConf, dim, repairBits)
        qcDecodeMatrixAnyOrientation(repairBits, altConf, dim)?.let { return it.first }
    }
    return null
}

/** 采样并解码，可按 maxShifts 启用亚像素网格平移与遮挡修复兜底。 */
fun qcSampleAndDecodeValidatedImpl(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    dim: Int, proj: QCProjection, outQuad: QCQuad?, maxShifts: Int
): QCQRDecoded? {
    if (dim < 21 || dim > 177 || (dim - 21) % 4 != 0) return null
    val n = dim * dim
    val flatBits = BooleanArray(n)
    val flatConf = ByteArray(n)
    val flatLuma = if (gray != null) DoubleArray(n) else null
    qcSampleProjectedGrid(gray, bm, integ, dim, proj, flatBits, flatConf, flatLuma)
    val res0 = qcDecodeSampledGridWithRecovery(gray, flatBits, flatConf, flatLuma, dim)
    if (res0 != null) {
        outQuad?.let { val p = it.p
            p[0] = proj(0.0, 0.0); p[1] = proj(dim.toDouble(), 0.0)
            p[2] = proj(dim.toDouble(), dim.toDouble()); p[3] = proj(0.0, dim.toDouble())
        }
        return res0
    }
    val recoveryFormatTrusted = qcFormatHammingDistanceForMatrix(flatBits, dim) <= 1
    val origBits = flatBits.copyOf()
    val origConf = flatConf.copyOf()
    val origLuma = flatLuma?.copyOf()
    val shifts = arrayOf(
        doubleArrayOf(0.12, 0.0), doubleArrayOf(-0.12, 0.0),
        doubleArrayOf(0.0, 0.12), doubleArrayOf(0.0, -0.12),
        doubleArrayOf(0.15, 0.15), doubleArrayOf(-0.15, -0.15)
    )
    val count = maxShifts.coerceIn(0, 6)
    for (si in 0 until count) {
        val sx = shifts[si][0]; val sy = shifts[si][1]
        val shifted: QCProjection = { u, v -> proj(u + sx, v + sy) }
        qcSampleProjectedGrid(gray, bm, integ, dim, shifted, flatBits, flatConf, flatLuma)
        val res = qcDecodeMatrixAnyOrientation(flatBits, flatConf, dim)
        if (res != null) {
            outQuad?.let { val p = it.p
                p[0] = proj(0.0, 0.0); p[1] = proj(dim.toDouble(), 0.0)
                p[2] = proj(dim.toDouble(), dim.toDouble()); p[3] = proj(0.0, dim.toDouble())
            }
            return res.first
        }
    }
    if (recoveryFormatTrusted) {
        System.arraycopy(origBits, 0, flatBits, 0, n)
        System.arraycopy(origConf, 0, flatConf, 0, n)
        if (origLuma != null) System.arraycopy(origLuma, 0, flatLuma!!, 0, n)
        // 使用恢复后的原网格与亮度执行遮挡软擦除候选
        qcDecodeSampledGridWithRecovery(gray, flatBits, flatConf, flatLuma, dim)?.let { res ->
            outQuad?.let { val p = it.p
                p[0] = proj(0.0, 0.0); p[1] = proj(dim.toDouble(), 0.0)
                p[2] = proj(dim.toDouble(), dim.toDouble()); p[3] = proj(0.0, dim.toDouble())
            }
            return res
        }
    }
    return null
}

/** 网格校验 + 采样解码（可带亚像素平移）。 */
fun qcSampleAndDecodeWithStatsShifts(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    dim: Int, proj: QCProjection, outStats: Array<QCGridValidateStats?>?,
    outQuad: QCQuad?, maxShifts: Int
): QCQRDecoded? {
    if (dim < 21 || dim > 177 || (dim - 21) % 4 != 0) {
        outStats?.set(0, QCGridValidateStats())
        return null
    }
    val st = qcQuickValidateGridStats(gray, bm, integ, dim, proj)
    outStats?.set(0, st)
    if (!st.valid) return null
    return qcSampleAndDecodeValidatedImpl(gray, bm, integ, dim, proj, outQuad, maxShifts)
}

/** 采样并解码（不带平移）。 */
fun qcSampleAndDecode(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    dim: Int, proj: QCProjection, outQuad: QCQuad?
): QCQRDecoded? = qcSampleAndDecodeWithStatsShifts(gray, bm, integ, dim, proj, null, outQuad, 0)

/** 沿射线估计模块尺寸，用于候选维度估计。 */
fun qcEstimateModuleSizeAlongRay(bm: QCBitMatrix?, a: QCPoint, b: QCPoint, fallbackMS: Double): Double {
    if (bm == null) return fallbackMS
    val dir = qcPointNormalize(qcPointSub(b, a))
    if (qcPointLenSq(dir) == 0.0) return fallbackMS
    val cur = QCCursorF.make(bm, a.x, a.y, dir.x, dir.y)
    val maxLen = ceil(max(14.0, fallbackMS * 18.0)).toInt()
    val counts = cur.readSymmetricPattern5(maxLen) ?: return fallbackMS
    if (qcMatchFinderRatio(counts, true) == null) return fallbackMS
    val total = counts.sum()
    val ms = (2.0 * total - counts[0] - counts[4]) / 12.0
    if (ms <= 0.5 || (fallbackMS > 0 && (ms < fallbackMS * 0.45 || ms > fallbackMS * 2.1))) return fallbackMS
    return ms
}

/** 将原始维度对齐到最近的合法 QR 尺寸 17+4k（21..177）。 */
fun qcSnapDim(raw: Double): Int {
    var v = round((raw - 17.0) / 4.0).toInt()
    if (v < 1) v = 1 else if (v > 40) v = 40
    return 17 + 4 * v
}

/** 依据三定位图案及沿线模块尺寸估计候选 QR 维度列表。 */
fun qcGuessCandidateDims(bm: QCBitMatrix?, set: QCFinderPatternSet): IntArray {
    val dTop = qcPointDist(set.tl.center, set.tr.center)
    val dLeft = qcPointDist(set.tl.center, set.bl.center)
    val msTLTop = qcEstimateModuleSizeAlongRay(bm, set.tl.center, set.tr.center, set.tl.moduleSize)
    val msTRTop = qcEstimateModuleSizeAlongRay(bm, set.tr.center, set.tl.center, set.tr.moduleSize)
    val msTop = 0.5 * (msTLTop + msTRTop)
    val msTLLeft = qcEstimateModuleSizeAlongRay(bm, set.tl.center, set.bl.center, set.tl.moduleSize)
    val msBLLeft = qcEstimateModuleSizeAlongRay(bm, set.bl.center, set.tl.center, set.bl.moduleSize)
    val msLeft = 0.5 * (msTLLeft + msBLLeft)
    if (msTop <= 0.0 || msLeft <= 0.0) return IntArray(0)
    val rawTop = dTop / msTop + 7.0
    val rawLeft = dLeft / msLeft + 7.0
    val rawAvg = (rawTop + rawLeft) * 0.5
    val dimAvg = qcSnapDim(rawAvg)
    val dimTop = qcSnapDim(rawTop)
    val dimLeft = qcSnapDim(rawLeft)
    val out = mutableListOf<Int>()
    fun add(v: Int) {
        if (v in 21..177 && (v - 21) % 4 == 0 && v !in out && out.size < 8) out.add(v)
    }
    add(dimAvg)
    if (dimTop != dimLeft) {
        add(dimTop); add(dimLeft); add(dimAvg - 4); add(dimAvg + 4)
        if (abs(dimTop - dimLeft) >= 4) { add(dimAvg - 8); add(dimAvg + 8) }
    } else {
        val mod = ((rawAvg - 21.0) % 4.0 + 4.0) % 4.0
        if (mod > 1.0 && mod < 3.0) { add(dimAvg - 4); add(dimAvg + 4) }
    }
    return out.toIntArray()
}

/** 补齐缺失网格节点（水平/垂直插值或平行四边形补全）。 */
fun qcInterpolateMissingNode(
    centers: IntArray, m: Int, apP: Array<QCPoint>, valid: BooleanArray, r: Int, c: Int
): QCPoint? {
    var prevC = -1; var nextC = -1
    for (cc in c - 1 downTo 0) if (valid[r * m + cc]) { prevC = cc; break }
    for (cc in c + 1 until m) if (valid[r * m + cc]) { nextC = cc; break }
    if (prevC >= 0 && nextC >= 0) {
        val t = (centers[c] - centers[prevC]).toDouble() / (centers[nextC] - centers[prevC])
        return qcPointAdd(qcPointMul(apP[r * m + prevC], 1.0 - t), qcPointMul(apP[r * m + nextC], t))
    }
    var prevR = -1; var nextR = -1
    for (rr in r - 1 downTo 0) if (valid[rr * m + c]) { prevR = rr; break }
    for (rr in r + 1 until m) if (valid[rr * m + c]) { nextR = rr; break }
    if (prevR >= 0 && nextR >= 0) {
        val t = (centers[r] - centers[prevR]).toDouble() / (centers[nextR] - centers[prevR])
        return qcPointAdd(qcPointMul(apP[prevR * m + c], 1.0 - t), qcPointMul(apP[nextR * m + c], t))
    }
    if (r > 0 && c > 0 && valid[(r - 1) * m + c] && valid[r * m + (c - 1)] && valid[(r - 1) * m + (c - 1)]) {
        return qcPointSub(qcPointAdd(apP[(r - 1) * m + c], apP[r * m + (c - 1)]), apP[(r - 1) * m + (c - 1)])
    }
    return null
}
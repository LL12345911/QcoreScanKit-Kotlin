/*
 * QCSamplerCurved.kt
 * QcoreScanKit-Kotlin
 *
 * Tier 3 曲面采样：沿四条外边界追踪真实边缘偏移，构建 Coons 曲面片投影（9 站点平滑 / 17 站点高密度）。
 * 移植自 iOS Core/Detector/QCSamplerCurved.h 的 Coons 路径。
 */
package com.qcorescankit.core.detector

import com.qcorescankit.core.decoder.QCQRDecoded
import com.qcorescankit.core.geom.*
import com.qcorescankit.core.imageproc.*
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 判断边界站点是否位于 7x7 定位图案边。 */
private fun qcIsFinderEdgePoint(u: Double, v: Double, d: Double): Boolean {
    val eps = 0.5
    if (v <= eps || v >= d - eps) {
        return if (v <= eps) u <= 7.0 || u >= d - 7.0 else u <= 7.0
    }
    if (u <= eps || u >= d - eps) {
        return if (u <= eps) v <= 7.0 || v >= d - 7.0 else v <= 7.0
    }
    return false
}

/** 沿外法线扫描黑到白静区边界，返回相对名义点的外移量。 */
private fun qcFindOuterEdgeOffset(
    bm: QCBitMatrix, pNom: QCPoint, outDir: QCPoint, maxSag: Double, ms: Double
): Double? {
    val step = max(0.5, min(1.0, ms * 0.3))
    val quietNeed = max(2.0, ms * 1.2)
    var lastBlackOff = 0.0
    var foundBlack = false
    var whiteRun = 0.0
    var off = -maxSag * 0.6
    while (off <= maxSag) {
        val pt = qcPointAdd(pNom, qcPointMul(outDir, off))
        val ix = floor(pt.x).toInt(); val iy = floor(pt.y).toInt()
        if (!bm.isIn(ix, iy)) break
        if (bm.get(ix, iy)) {
            lastBlackOff = off; foundBlack = true; whiteRun = 0.0
        } else if (foundBlack) {
            whiteRun += step
            if (whiteRun >= quietNeed) return lastBlackOff + step * 0.5
        }
        off += step
    }
    return null
}

private class QCOuterBoundary(var poly: Array<QCPoint>, var found: BooleanArray)

/** 沿参考单应的一条外边界追踪 9/17 个站点并抑制数据区凹陷。 */
private fun qcTraceOuterBoundary(
    refH: QCTransform, bm: QCBitMatrix, d: Double, avgMS: Double, maxSag: Double,
    u0: Double, v0: Double, u1: Double, v1: Double, nu: Double, nv: Double, stations: Int
): QCOuterBoundary {
    val poly = Array(stations) { qcPointZero() }
    val found = BooleanArray(stations)
    val cStart = qcTransformProject(refH, u0, v0)
    val cEnd = qcTransformProject(refH, u1, v1)
    poly[0] = cStart; poly[stations - 1] = cEnd
    val outVec = qcPointSub(
        qcTransformProject(refH, (u0 + u1) * 0.5 + nu, (v0 + v1) * 0.5 + nv),
        qcTransformProject(refH, (u0 + u1) * 0.5, (v0 + v1) * 0.5)
    )
    val outDir = qcPointNormalize(outVec)
    if (qcPointLenSq(outDir) == 0.0) {
        for (i in 1 until stations - 1) {
            val t = i.toDouble() / (stations - 1)
            poly[i] = qcPointAdd(qcPointMul(cStart, 1.0 - t), qcPointMul(cEnd, t))
        }
        return QCOuterBoundary(poly, found)
    }
    val tanDir = QCPoint(-outDir.y, outDir.x)
    val offs = DoubleArray(stations)
    for (i in 1 until stations - 1) {
        val t = i.toDouble() / (stations - 1)
        val u = u0 + t * (u1 - u0)
        val v = v0 + t * (v1 - v0)
        val pNom = qcTransformProject(refH, u, v)
        if (qcIsFinderEdgePoint(u, v, d)) {
            for (dt in doubleArrayOf(0.0, -0.4 * avgMS, 0.4 * avgMS)) {
                val probe = qcPointAdd(pNom, qcPointMul(tanDir, dt))
                val off = qcFindOuterEdgeOffset(bm, probe, outDir, maxSag, avgMS)
                if (off != null) { offs[i] = off; found[i] = true; break }
            }
            continue
        }
        var best = 0.0
        var has = false
        for (dt in doubleArrayOf(0.0, -avgMS, avgMS, -2 * avgMS, 2 * avgMS)) {
            val probe = qcPointAdd(pNom, qcPointMul(tanDir, dt))
            val off = qcFindOuterEdgeOffset(bm, probe, outDir, maxSag, avgMS)
            if (off != null && (!has || off > best)) { best = off; has = true }
        }
        if (has) { offs[i] = best; found[i] = true }
    }
    for (pass in 0 until 2) {
        for (i in 1 until stations - 1) {
            if (!found[i] || !found[i - 1] || !found[i + 1]) continue
            val avgNbr = 0.5 * (offs[i - 1] + offs[i + 1])
            if (offs[i] < avgNbr - 0.65 * avgMS) offs[i] = avgNbr
        }
    }
    if (stations >= 5 && found[stations - 2] && found[stations - 3] && found[stations - 4]) {
        val uEnd = u0 + (stations - 2).toDouble() / (stations - 1) * (u1 - u0)
        val vEnd = v0 + (stations - 2).toDouble() / (stations - 1) * (v1 - v0)
        if (!qcIsFinderEdgePoint(uEnd, vEnd, d)) {
            val pred = 2.0 * offs[stations - 3] - offs[stations - 4]
            if (offs[stations - 2] < pred - 0.65 * avgMS) offs[stations - 2] = 0.5 * (offs[stations - 3] + pred)
        }
    }
    for (i in 1 until stations - 1) {
        val t = i.toDouble() / (stations - 1)
        val pNom = qcTransformProject(refH, u0 + t * (u1 - u0), v0 + t * (v1 - v0))
        poly[i] = if (found[i]) qcPointAdd(pNom, qcPointMul(outDir, offs[i])) else pNom
    }
    return QCOuterBoundary(poly, found)
}

private fun qcIntersectCorner(
    a1: QCPoint, a2: QCPoint, b1: QCPoint, b2: QCPoint, nom: QCPoint,
    okA1: Boolean, okA2: Boolean, okB1: Boolean, okB2: Boolean, maxSag: Double
): QCPoint {
    if (!okA1 || !okA2 || !okB1 || !okB2) return nom
    val l1 = QCRegressionLine(); val l2 = QCRegressionLine()
    l1.addPoint(a1); l1.addPoint(a2); l2.addPoint(b1); l2.addPoint(b2)
    if (!l1.evaluate(0.0, false) || !l2.evaluate(0.0, false)) return nom
    val inter = qcRegressionLineIntersect(l1, l2) ?: return nom
    if (qcPointDist(inter, nom) > maxSag * 1.2) return nom
    return inter
}

private fun qcSmoothPoly(poly: Array<QCPoint>): Array<QCPoint> {
    val out = poly.copyOf()
    for (i in 1 until poly.size - 1) {
        out[i] = qcPointAdd(
            qcPointAdd(qcPointMul(poly[i - 1], 0.25), qcPointMul(poly[i], 0.5)),
            qcPointMul(poly[i + 1], 0.25)
        )
    }
    return out
}

private fun qcTryCurvedCoonsGrid(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?, dim: Int,
    top: Array<QCPoint>, bottom: Array<QCPoint>, left: Array<QCPoint>, right: Array<QCPoint>,
    outQuad: QCQuad?
): QCQRDecoded? {
    val grid = QCCoonsPatchGrid(dim, top, bottom, left, right)
    val proj: (Double, Double) -> QCPoint = { u, v -> grid.project(u, v) }
    return qcSampleAndDecode(gray, bm, integ, dim, proj, outQuad)
}

/** Tier 3 平滑 Coons 曲面采样。 */
fun qcSampleCurvedCoons(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, dim: Int, baseH: QCTransform, outQuad: QCQuad?
): QCQRDecoded? {
    if (!qcTransformIsValid(baseH) || bm == null) return null
    val d = dim.toDouble()
    val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
    val maxSag = max(6.0, d * avgMS * 0.18)
    val stations = 9
    val topO = qcTraceOuterBoundary(baseH, bm, d, avgMS, maxSag, 0.0, 0.0, d, 0.0, 0.0, -1.0, stations)
    val botO = qcTraceOuterBoundary(baseH, bm, d, avgMS, maxSag, 0.0, d, d, d, 0.0, 1.0, stations)
    val leftO = qcTraceOuterBoundary(baseH, bm, d, avgMS, maxSag, 0.0, 0.0, 0.0, d, -1.0, 0.0, stations)
    val rightO = qcTraceOuterBoundary(baseH, bm, d, avgMS, maxSag, d, 0.0, d, d, 1.0, 0.0, stations)
    val top = topO.poly; val bottom = botO.poly; val left = leftO.poly; val right = rightO.poly
    val topOK = topO.found; val botOK = botO.found; val leftOK = leftO.found; val rightOK = rightO.found

    var foundStations = 0
    for (i in 1 until stations - 1) {
        if (topOK[i]) foundStations++
        if (botOK[i]) foundStations++
        if (leftOK[i]) foundStations++
        if (rightOK[i]) foundStations++
    }
    if (foundStations < 10) return null

    val c00 = qcIntersectCorner(top[1], top[2], left[1], left[2], top[0], topOK[1], topOK[2], leftOK[1], leftOK[2], maxSag)
    val c10 = qcIntersectCorner(top[stations - 3], top[stations - 2], right[1], right[2], top[stations - 1],
        topOK[stations - 3], topOK[stations - 2], rightOK[1], rightOK[2], maxSag)
    val c11 = qcIntersectCorner(bottom[stations - 3], bottom[stations - 2], right[stations - 3], right[stations - 2],
        bottom[stations - 1], botOK[stations - 3], botOK[stations - 2], rightOK[stations - 3], rightOK[stations - 2], maxSag)
    val c01 = qcIntersectCorner(bottom[1], bottom[2], left[stations - 3], left[stations - 2], bottom[0],
        botOK[1], botOK[2], leftOK[stations - 3], leftOK[stations - 2], maxSag)

    val cornerShift = qcPointDist(c00, top[0]) + qcPointDist(c10, top[stations - 1]) +
        qcPointDist(c11, bottom[stations - 1]) + qcPointDist(c01, bottom[0])
    if (cornerShift >= 2.0) {
        val srcQ = QCQuad(arrayOf(QCPoint(0.0, 0.0), QCPoint(d, 0.0), QCPoint(d, d), QCPoint(0.0, d)))
        val dstQ = QCQuad(arrayOf(c00, c10, c11, c01))
        val cornerH = qcTransformGeneral(srcQ, dstQ)
        if (cornerH != null && qcTransformIsValid(cornerH)) {
            val t2 = qcTraceOuterBoundary(cornerH, bm, d, avgMS, maxSag, 0.0, 0.0, d, 0.0, 0.0, -1.0, stations)
            val b2 = qcTraceOuterBoundary(cornerH, bm, d, avgMS, maxSag, 0.0, d, d, d, 0.0, 1.0, stations)
            val l2 = qcTraceOuterBoundary(cornerH, bm, d, avgMS, maxSag, 0.0, 0.0, 0.0, d, -1.0, 0.0, stations)
            val r2 = qcTraceOuterBoundary(cornerH, bm, d, avgMS, maxSag, d, 0.0, d, d, 1.0, 0.0, stations)
            qcTryCurvedCoonsGrid(gray, bm, integ, dim,
                qcSmoothPoly(t2.poly), qcSmoothPoly(b2.poly), qcSmoothPoly(l2.poly), qcSmoothPoly(r2.poly), outQuad
            )?.let { return it }
        }
    }

    top[0] = c00; left[0] = c00
    top[stations - 1] = c10; right[0] = c10
    bottom[stations - 1] = c11; right[stations - 1] = c11
    bottom[0] = c01; left[stations - 1] = c01
    return qcTryCurvedCoonsGrid(gray, bm, integ, dim,
        qcSmoothPoly(top), qcSmoothPoly(bottom), qcSmoothPoly(left), qcSmoothPoly(right), outQuad
    )
}

/** 17 站点高密度 Coons 曲面兜底，保留折痕拐点。 */
fun qcSampleCurvedDenseCoons(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, dim: Int, baseH: QCTransform, outQuad: QCQuad?
): QCQRDecoded? {
    if (!qcTransformIsValid(baseH) || bm == null) return null
    val d = dim.toDouble()
    val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
    val maxSag = max(6.0, d * avgMS * 0.18)
    val stations = 17
    val topO = qcTraceOuterBoundary(baseH, bm, d, avgMS, maxSag, 0.0, 0.0, d, 0.0, 0.0, -1.0, stations)
    val botO = qcTraceOuterBoundary(baseH, bm, d, avgMS, maxSag, 0.0, d, d, d, 0.0, 1.0, stations)
    val leftO = qcTraceOuterBoundary(baseH, bm, d, avgMS, maxSag, 0.0, 0.0, 0.0, d, -1.0, 0.0, stations)
    val rightO = qcTraceOuterBoundary(baseH, bm, d, avgMS, maxSag, d, 0.0, d, d, 1.0, 0.0, stations)
    val top = topO.poly; val bottom = botO.poly; val left = leftO.poly; val right = rightO.poly
    val topOK = topO.found; val botOK = botO.found; val leftOK = leftO.found; val rightOK = rightO.found

    var foundStations = 0
    for (i in 1 until stations - 1) {
        if (topOK[i]) foundStations++
        if (botOK[i]) foundStations++
        if (leftOK[i]) foundStations++
        if (rightOK[i]) foundStations++
    }
    if (foundStations < 12) return null

    val c00 = qcIntersectCorner(top[1], top[2], left[1], left[2], top[0], topOK[1], topOK[2], leftOK[1], leftOK[2], maxSag)
    val c10 = qcIntersectCorner(top[stations - 3], top[stations - 2], right[1], right[2], top[stations - 1],
        topOK[stations - 3], topOK[stations - 2], rightOK[1], rightOK[2], maxSag)
    val c11 = qcIntersectCorner(bottom[stations - 3], bottom[stations - 2], right[stations - 3], right[stations - 2],
        bottom[stations - 1], botOK[stations - 3], botOK[stations - 2], rightOK[stations - 3], rightOK[stations - 2], maxSag)
    val c01 = qcIntersectCorner(bottom[1], bottom[2], left[stations - 3], left[stations - 2], bottom[0],
        botOK[1], botOK[2], leftOK[stations - 3], leftOK[stations - 2], maxSag)

    val cornerShift = qcPointDist(c00, top[0]) + qcPointDist(c10, top[stations - 1]) +
        qcPointDist(c11, bottom[stations - 1]) + qcPointDist(c01, bottom[0])
    if (cornerShift >= 2.0) {
        val srcQ = QCQuad(arrayOf(QCPoint(0.0, 0.0), QCPoint(d, 0.0), QCPoint(d, d), QCPoint(0.0, d)))
        val dstQ = QCQuad(arrayOf(c00, c10, c11, c01))
        val cornerH = qcTransformGeneral(srcQ, dstQ)
        if (cornerH != null && qcTransformIsValid(cornerH)) {
            val t2 = qcTraceOuterBoundary(cornerH, bm, d, avgMS, maxSag, 0.0, 0.0, d, 0.0, 0.0, -1.0, stations)
            val b2 = qcTraceOuterBoundary(cornerH, bm, d, avgMS, maxSag, 0.0, d, d, d, 0.0, 1.0, stations)
            val l2 = qcTraceOuterBoundary(cornerH, bm, d, avgMS, maxSag, 0.0, 0.0, 0.0, d, -1.0, 0.0, stations)
            val r2 = qcTraceOuterBoundary(cornerH, bm, d, avgMS, maxSag, d, 0.0, d, d, 1.0, 0.0, stations)
            qcTryCurvedCoonsGrid(gray, bm, integ, dim, t2.poly, b2.poly, l2.poly, r2.poly, outQuad)?.let { return it }
            qcTryCurvedCoonsGrid(gray, bm, integ, dim,
                qcSmoothPoly(t2.poly), qcSmoothPoly(b2.poly), qcSmoothPoly(l2.poly), qcSmoothPoly(r2.poly), outQuad
            )?.let { return it }
        }
    }

    top[0] = c00; left[0] = c00
    top[stations - 1] = c10; right[0] = c10
    bottom[stations - 1] = c11; right[stations - 1] = c11
    bottom[0] = c01; left[stations - 1] = c01
    qcTryCurvedCoonsGrid(gray, bm, integ, dim, top, bottom, left, right, outQuad)?.let { return it }
    return qcTryCurvedCoonsGrid(gray, bm, integ, dim,
        qcSmoothPoly(top), qcSmoothPoly(bottom), qcSmoothPoly(left), qcSmoothPoly(right), outQuad
    )
}

/** 33 站点轴向拟合得到的四条外边界。 */
private class QCSmoothBoundary(
    val top: Array<QCPoint>, val bottom: Array<QCPoint>,
    val left: Array<QCPoint>, val right: Array<QCPoint>
)

/**
 * 按图像轴向扫描四条边，拟合切比雪夫多项式并抑制数据区凹陷，输出 33 站点外边界。
 */
private fun qcTraceSmoothCurvedBoundary(bm: QCBitMatrix, set: QCFinderPatternSet, dim: Int): QCSmoothBoundary? {
    val bw = bm.width; val bh = bm.height
    if (bw <= 0 || bh <= 0) return null
    val bits = bm.bits
    val d = dim.toDouble()
    val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
    if (avgMS <= 0.0) return null
    val maxSag = max(8.0, d * avgMS * 0.26)

    val nSamples = 49
    val coefCount = 11
    val outStations = 33
    val span = d - 7.0
    if (span <= 0.0) return null

    // 候选 dim 与定位图案模块尺寸必须基本吻合，避免在不匹配的 dim 上执行高代价兜底。
    val du = qcPointSub(set.tr.center, set.tl.center)
    val dv = qcPointSub(set.bl.center, set.tl.center)
    val edgeW = kotlin.math.hypot(du.x, du.y) * d / span
    val edgeH = kotlin.math.hypot(dv.x, dv.y) * d / span
    if (min(edgeW, edgeH) <= 0.0 || max(edgeW, edgeH) > 1.35 * min(edgeW, edgeH)) return null

    fun bit(x: Int, y: Int): Boolean = x >= 0 && y >= 0 && x < bw && y < bh && bits[y * bw + x].toInt() != 0

    // 三定位图案外边缘即二维码真实外轮廓，直接读取可避免强曲面下按平均模块尺寸外推的偏差。
    val finderHalf = 4.2 * avgMS
    val fs = doubleArrayOf(set.tl.moduleSize, set.tr.moduleSize, set.bl.moduleSize)
    val cs = arrayOf(set.tl.center, set.tr.center, set.bl.center)
    val minXs = IntArray(3); val maxXs = IntArray(3)
    val minYs = IntArray(3); val maxYs = IntArray(3)
    for (k in 0 until 3) {
        val r = finderHalf * (fs[k] / avgMS)
        val cx = cs[k].x.roundToInt(); val cy = cs[k].y.roundToInt()
        val rad = r.roundToInt()
        var x0 = cx; var x1 = cx; var y0 = cy; var y1 = cy
        for (x in cx - rad..cx) { if (bit(x, cy)) { x0 = x; break } }
        for (x in cx + rad downTo cx) { if (bit(x, cy)) { x1 = x; break } }
        for (y in cy - rad..cy) { if (bit(cx, y)) { y0 = y; break } }
        for (y in cy + rad downTo cy) { if (bit(cx, y)) { y1 = y; break } }
        minXs[k] = x0; maxXs[k] = x1; minYs[k] = y0; maxYs[k] = y1
    }
    val qrLeftX = minXs[0].toDouble()
    val qrRightX = maxXs[1].toDouble()
    val qrTopY = min(minYs[0], minYs[1]).toDouble()
    val qrBottomY = maxYs[2].toDouble()

    val ts = DoubleArray(nSamples)
    val vs = DoubleArray(nSamples)

    /** kind: 0 上（从上向下）、1 下（从下向上）、2 左（从左向右）、3 右（从右向左）。 */
    fun scanEdge(kind: Int, alongA: Double, alongB: Double, axisA: Double, axisB: Double): Int {
        var cnt = 0
        val axisMin = min(axisA, axisB)
        val axisMax = max(axisA, axisB)
        for (i in 0 until nSamples) {
            val t = (i + 1).toDouble() / (nSamples + 1).toDouble()
            val along = alongA + t * (alongB - alongA)
            val ix = along.roundToInt()
            var found = false
            var hit = 0.0
            when (kind) {
                0 -> {
                    val y0 = floor(axisMin - maxSag).toInt()
                    val y1 = ceil(axisMax + maxSag).toInt()
                    for (y in y0..y1) if (bit(ix, y)) { hit = y.toDouble(); found = true; break }
                }
                1 -> {
                    val y0 = ceil(axisMax + maxSag).toInt()
                    val y1 = floor(axisMin - maxSag).toInt()
                    for (y in y0 downTo y1) if (bit(ix, y)) { hit = y.toDouble(); found = true; break }
                }
                2 -> {
                    val x0 = floor(axisMin - maxSag).toInt()
                    val x1 = ceil(axisMax + maxSag).toInt()
                    for (x in x0..x1) if (bit(x, ix)) { hit = x.toDouble(); found = true; break }
                }
                else -> {
                    val x0 = ceil(axisMax + maxSag).toInt()
                    val x1 = floor(axisMin - maxSag).toInt()
                    for (x in x0 downTo x1) if (bit(x, ix)) { hit = x.toDouble(); found = true; break }
                }
            }
            if (found) {
                ts[cnt] = t
                vs[cnt] = if (kind == 0 || kind == 2) hit else -hit
                cnt++
            }
        }
        return cnt
    }

    fun chebPowers(cx: Double, n: Int): DoubleArray {
        val pw = DoubleArray(coefCount)
        pw[0] = 1.0
        if (n > 1) pw[1] = cx
        for (k in 2 until n) pw[k] = 2.0 * cx * pw[k - 1] - pw[k - 2]
        return pw
    }

    /** IRLS 切比雪夫多项式拟合：靠外残差加大权重，向内凹陷的数据区残差压低权重。 */
    fun fitPoly(cnt: Int, nCoef: Int): DoubleArray? {
        val wts = DoubleArray(nSamples) { 1.0 }
        val outCoef = DoubleArray(nCoef)
        val a = Array(coefCount) { DoubleArray(coefCount + 1) }
        for (iter in 0 until 6) {
            for (r in 0 until coefCount) a[r].fill(0.0)
            for (i in 0 until cnt) {
                val pw = chebPowers(2.0 * ts[i] - 1.0, nCoef)
                val w = wts[i]
                for (r in 0 until nCoef) {
                    for (c in 0 until nCoef) a[r][c] += w * pw[r] * pw[c]
                    a[r][nCoef] += w * pw[r] * vs[i]
                }
            }
            for (r in 0 until nCoef) a[r][r] += 1e-9
            for (col in 0 until nCoef) {
                var pivot = col
                var pv = abs(a[col][col])
                for (r in col + 1 until nCoef) {
                    val v = abs(a[r][col])
                    if (v > pv) { pv = v; pivot = r }
                }
                if (pv < 1e-12) return null
                if (pivot != col) {
                    for (c in col..nCoef) {
                        val tmp = a[col][c]; a[col][c] = a[pivot][c]; a[pivot][c] = tmp
                    }
                }
                val div = a[col][col]
                for (c in col..nCoef) a[col][c] /= div
                for (r in 0 until nCoef) {
                    if (r == col) continue
                    val f = a[r][col]
                    if (f == 0.0) continue
                    for (c in col..nCoef) a[r][c] -= f * a[col][c]
                }
            }
            for (r in 0 until nCoef) outCoef[r] = a[r][nCoef]
            for (i in 0 until cnt) {
                val pw = chebPowers(2.0 * ts[i] - 1.0, nCoef)
                var p = 0.0
                for (k in 0 until nCoef) p += outCoef[k] * pw[k]
                val res = vs[i] - p
                wts[i] = when {
                    res < -0.25 * avgMS -> 1.5
                    res > 0.25 * avgMS -> 0.002
                    else -> 1.0
                }
            }
        }
        return outCoef
    }

    fun evalPoly(coef: DoubleArray, t: Double): Double {
        val pw = chebPowers(2.0 * t - 1.0, 7)
        var p = 0.0
        for (k in 0 until 7) p += coef[k] * pw[k]
        return p
    }

    val top = Array(outStations) { qcPointZero() }
    val bottom = Array(outStations) { qcPointZero() }
    val left = Array(outStations) { qcPointZero() }
    val right = Array(outStations) { qcPointZero() }

    var cnt = scanEdge(0, qrLeftX, qrRightX, qrTopY, qrTopY)
    if (cnt < nSamples / 2) return null
    var coef = fitPoly(cnt, 7) ?: return null
    for (i in 0 until outStations) {
        val t = i.toDouble() / (outStations - 1).toDouble()
        top[i] = QCPoint(qrLeftX + t * (qrRightX - qrLeftX), evalPoly(coef, t))
    }

    cnt = scanEdge(1, qrLeftX, qrRightX, qrBottomY, qrBottomY)
    if (cnt < nSamples / 2) return null
    coef = fitPoly(cnt, 7) ?: return null
    for (i in 0 until outStations) {
        val t = i.toDouble() / (outStations - 1).toDouble()
        bottom[i] = QCPoint(qrLeftX + t * (qrRightX - qrLeftX), -evalPoly(coef, t))
    }

    val lTopY = top[0].y; val lBotY = bottom[0].y
    val rTopY = top[outStations - 1].y; val rBotY = bottom[outStations - 1].y
    cnt = scanEdge(2, lTopY, lBotY, top[0].x, bottom[0].x)
    if (cnt < nSamples / 2) return null
    coef = fitPoly(cnt, 7) ?: return null
    for (i in 0 until outStations) {
        val t = i.toDouble() / (outStations - 1).toDouble()
        left[i] = QCPoint(evalPoly(coef, t), lTopY + t * (lBotY - lTopY))
    }

    cnt = scanEdge(3, rTopY, rBotY, top[outStations - 1].x, bottom[outStations - 1].x)
    if (cnt < nSamples / 2) return null
    coef = fitPoly(cnt, 7) ?: return null
    for (i in 0 until outStations) {
        val t = i.toDouble() / (outStations - 1).toDouble()
        right[i] = QCPoint(-evalPoly(coef, t), rTopY + t * (rBotY - rTopY))
    }

    // 角点以拟合更可靠的上下边端点为基准，左右边只贡献中间形状。
    left[0] = top[0]
    left[outStations - 1] = bottom[0]
    right[0] = top[outStations - 1]
    right[outStations - 1] = bottom[outStations - 1]
    return QCSmoothBoundary(top, bottom, left, right)
}

/**
 * 33 站点轴向拟合曲面采样：按图像轴向扫描四条边，拟合切比雪夫多项式并抑制数据区凹陷，
 * 再以 Coons 拼接与可分离残差投影兜底大曲面、波浪与褶皱形变。
 */
fun qcSampleCurvedSmoothPoly(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, dim: Int, baseH: QCTransform, outQuad: QCQuad?
): QCQRDecoded? {
    if (!qcTransformIsValid(baseH) || bm == null) return null
    val boundary = qcTraceSmoothCurvedBoundary(bm, set, dim) ?: return null
    val top = boundary.top; val bottom = boundary.bottom
    val left = boundary.left; val right = boundary.right
    val d = dim.toDouble()

    qcTryCurvedCoonsGrid(gray, bm, integ, dim, top, bottom, left, right, outQuad)?.let { return it }

    // 可分离残差投影：上下边残差只沿水平参数传播、左右边残差只沿垂直参数传播。
    val n = top.size
    val proj: (Double, Double) -> QCPoint = { u, v ->
        val su = (u / d).coerceIn(0.0, 1.0)
        val sv = (v / d).coerceIn(0.0, 1.0)
        val x0 = (top[0].x * (1 - su) + top[n - 1].x * su) * (1 - sv) +
            (bottom[0].x * (1 - su) + bottom[n - 1].x * su) * sv
        val y0 = (top[0].y * (1 - su) + top[n - 1].y * su) * (1 - sv) +
            (bottom[0].y * (1 - su) + bottom[n - 1].y * su) * sv
        var x = x0; var y = y0
        for (it in 0 until 4) {
            val qx = ((x - top[0].x) / (top[n - 1].x - top[0].x)).coerceIn(0.0, 1.0)
            val fi = qx * (n - 1)
            val i0 = floor(fi).toInt().coerceIn(0, n - 2)
            val fu = fi - i0
            val ty = top[i0].y + (top[i0 + 1].y - top[i0].y) * fu
            val by = bottom[i0].y + (bottom[i0 + 1].y - bottom[i0].y) * fu
            val tbase = top[0].y + (top[n - 1].y - top[0].y) * qx
            val bbase = bottom[0].y + (bottom[n - 1].y - bottom[0].y) * qx
            y = y0 + 0.5 * ((ty - tbase) + (by - bbase))
            val qy = ((y - left[0].y) / (left[n - 1].y - left[0].y)).coerceIn(0.0, 1.0)
            val fj = qy * (n - 1)
            val j0 = floor(fj).toInt().coerceIn(0, n - 2)
            val fv = fj - j0
            val lx = left[j0].x + (left[j0 + 1].x - left[j0].x) * fv
            val rx = right[j0].x + (right[j0 + 1].x - right[j0].x) * fv
            val lbase = left[0].x + (left[n - 1].x - left[0].x) * qy
            val rbase = right[0].x + (right[n - 1].x - right[0].x) * qy
            x = x0 + 0.5 * ((lx - lbase) + (rx - rbase))
        }
        QCPoint(x, y)
    }
    return qcSampleAndDecode(gray, bm, integ, dim, proj, outQuad)
}

// ---------------------------------------------------------------------------
// 局部控制网格 / 正则化 TPS 采样
// ---------------------------------------------------------------------------

private const val QC_TPS_MAX_CTRL = 36
private const val QC_TPS_MAX_DIM = 39
private const val QC_TPS_BOUNDARY_STATIONS = 17

/** 正则化薄板样条模型：归一化控制点、径向基权重与仿射系数。 */
private class QCTPSModel {
    var n = 0
    val cu = DoubleArray(QC_TPS_MAX_CTRL)
    val cv = DoubleArray(QC_TPS_MAX_CTRL)
    val tx = DoubleArray(QC_TPS_MAX_CTRL)
    val ty = DoubleArray(QC_TPS_MAX_CTRL)
    val wx = DoubleArray(QC_TPS_MAX_CTRL)
    val wy = DoubleArray(QC_TPS_MAX_CTRL)
    val ax = DoubleArray(3)
    val ay = DoubleArray(3)
}

/** TPS 径向基核 φ(r) = r² ln r（r=0 时为 0）。 */
private fun qcTPSKernel(r2: Double): Double =
    if (r2 < 1e-12) 0.0 else 0.5 * r2 * ln(r2)

/** 求解正则化 TPS 线性系统 K w + P a = t，Pᵀ w = 0。 */
private fun qcTPSSolve(model: QCTPSModel, lambda: Double): Boolean {
    val n = model.n
    val sz = n + 3
    if (n < 3 || sz > QC_TPS_MAX_DIM) return false
    val a = Array(QC_TPS_MAX_DIM) { DoubleArray(QC_TPS_MAX_DIM + 2) }

    for (i in 0 until n) {
        for (j in 0 until n) {
            val du = model.cu[i] - model.cu[j]
            val dv = model.cv[i] - model.cv[j]
            a[i][j] = qcTPSKernel(du * du + dv * dv)
        }
        a[i][i] += lambda
        a[i][n] = 1.0
        a[i][n + 1] = model.cu[i]
        a[i][n + 2] = model.cv[i]
        a[i][sz] = model.tx[i]
        a[i][sz + 1] = model.ty[i]
    }
    for (i in 0 until n) {
        a[n][i] = 1.0
        a[n + 1][i] = model.cu[i]
        a[n + 2][i] = model.cv[i]
    }

    for (col in 0 until sz) {
        var pivot = col
        var pv = abs(a[col][col])
        for (r in col + 1 until sz) {
            val v = abs(a[r][col])
            if (v > pv) { pv = v; pivot = r }
        }
        if (pv < 1e-12) return false
        if (pivot != col) {
            for (c in col..sz + 1) {
                val tmp = a[col][c]; a[col][c] = a[pivot][c]; a[pivot][c] = tmp
            }
        }
        val div = a[col][col]
        for (c in col..sz + 1) a[col][c] /= div
        for (r in 0 until sz) {
            if (r == col) continue
            val f = a[r][col]
            if (f == 0.0) continue
            for (c in col..sz + 1) a[r][c] -= f * a[col][c]
        }
    }

    for (i in 0 until n) {
        model.wx[i] = a[i][sz]
        model.wy[i] = a[i][sz + 1]
    }
    model.ax[0] = a[n][sz]; model.ax[1] = a[n + 1][sz]; model.ax[2] = a[n + 2][sz]
    model.ay[0] = a[n][sz + 1]; model.ay[1] = a[n + 1][sz + 1]; model.ay[2] = a[n + 2][sz + 1]
    return true
}

/** 计算 TPS 模型在归一化模块坐标 (u, v) 处的图像坐标。 */
private fun qcTPSEval(model: QCTPSModel, u: Double, v: Double): QCPoint {
    var x = model.ax[0] + model.ax[1] * u + model.ax[2] * v
    var y = model.ay[0] + model.ay[1] * u + model.ay[2] * v
    for (i in 0 until model.n) {
        val du = u - model.cu[i]
        val dv = v - model.cv[i]
        val k = qcTPSKernel(du * du + dv * dv)
        x += model.wx[i] * k
        y += model.wy[i] * k
    }
    return QCPoint(x, y)
}

/** 追加一个模块坐标控制点（内部转换为归一化坐标）。 */
private fun qcTPSAddCtrl(model: QCTPSModel, dim: Int, u: Double, v: Double, p: QCPoint) {
    if (model.n >= QC_TPS_MAX_CTRL || dim <= 0) return
    val i = model.n++
    model.cu[i] = u / dim.toDouble()
    model.cv[i] = v / dim.toDouble()
    model.tx[i] = p.x
    model.ty[i] = p.y
}

/** 用 33 站点平滑边界构建局部控制网格并执行正则化 TPS 逆映射采样。 */
private fun qcTryCurvedTPSWithBoundary(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?, dim: Int,
    top: Array<QCPoint>, bottom: Array<QCPoint>, left: Array<QCPoint>, right: Array<QCPoint>,
    avgMS: Double, brAlign: QCPoint, brAlignFound: Boolean, useAlign: Boolean, outQuad: QCQuad?
): QCQRDecoded? {
    if (avgMS <= 0.0 || dim < 21) return null
    val stations = 33; val ctrlPerEdge = 9; val ctrlStep = 4
    val d = dim.toDouble()
    val model = QCTPSModel()

    // 33 站点平滑边界等间隔取 9 个控制点（0,4,...,32）。
    for (k in 0 until ctrlPerEdge) {
        val i = k * ctrlStep
        val t = i.toDouble() / (stations - 1).toDouble()
        qcTPSAddCtrl(model, dim, t * d, 0.0, top[i])
        qcTPSAddCtrl(model, dim, t * d, d, bottom[i])
    }
    for (k in 1 until ctrlPerEdge - 1) {
        val i = k * ctrlStep
        val t = i.toDouble() / (stations - 1).toDouble()
        qcTPSAddCtrl(model, dim, 0.0, t * d, left[i])
        qcTPSAddCtrl(model, dim, d, t * d, right[i])
    }

    if (useAlign && brAlignFound && dim >= 25) {
        var minX = top[0].x; var maxX = top[stations - 1].x
        var minY = top[0].y; var maxY = bottom[0].y
        for (i in 0 until stations) {
            minX = min(minX, min(min(top[i].x, bottom[i].x), min(left[i].x, right[i].x)))
            maxX = max(maxX, max(max(top[i].x, bottom[i].x), max(left[i].x, right[i].x)))
            minY = min(minY, min(min(top[i].y, bottom[i].y), min(left[i].y, right[i].y)))
            maxY = max(maxY, max(max(top[i].y, bottom[i].y), max(left[i].y, right[i].y)))
        }
        val margin = 1.5 * avgMS
        if (brAlign.x >= minX - margin && brAlign.x <= maxX + margin &&
            brAlign.y >= minY - margin && brAlign.y <= maxY + margin
        ) {
            qcTPSAddCtrl(model, dim, d - 6.5, d - 6.5, brAlign)
        }
    }

    // 归一化坐标下控制点间距约 0.1~1，lambda=1e-4 只平滑极小观测抖动。
    if (!qcTPSSolve(model, 1e-4)) return null
    val corners = arrayOf(
        qcTPSEval(model, 0.0, 0.0), qcTPSEval(model, 1.0, 0.0),
        qcTPSEval(model, 1.0, 1.0), qcTPSEval(model, 0.0, 1.0)
    )
    for (c in corners) if (!c.x.isFinite() || !c.y.isFinite()) return null
    val center = qcTPSEval(model, 0.5, 0.5)
    if (!center.x.isFinite() || !center.y.isFinite()) return null

    val proj: QCProjection = { u, v ->
        val un = (u / d).coerceIn(-0.02, 1.02)
        val vn = (v / d).coerceIn(-0.02, 1.02)
        qcTPSEval(model, un, vn)
    }
    return qcSampleAndDecode(gray, bm, integ, dim, proj, outQuad)
}

/**
 * 局部控制网格 / TPS 曲面兜底：使用轴向扫描 + 鲁棒多项式拟合的 33 站点外边界构建正则化 TPS；
 * 先尝试带右下对齐锚点的模型，失败再退回纯边界模型。
 */
fun qcSampleCurvedLocalTPS(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, dim: Int, baseH: QCTransform,
    brAlign: QCPoint, brAlignFound: Boolean, outQuad: QCQuad?
): QCQRDecoded? {
    if (dim < 21 || bm == null || gray == null) return null
    val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
    if (avgMS <= 0.0) return null
    val boundary = qcTraceSmoothCurvedBoundary(bm, set, dim) ?: return null
    val q = QCQuad.zero()
    var res = qcTryCurvedTPSWithBoundary(
        gray, bm, integ, dim, boundary.top, boundary.bottom, boundary.left, boundary.right,
        avgMS, brAlign, brAlignFound, true, q
    )
    if (res == null && brAlignFound) {
        res = qcTryCurvedTPSWithBoundary(
            gray, bm, integ, dim, boundary.top, boundary.bottom, boundary.left, boundary.right,
            avgMS, brAlign, brAlignFound, false, q
        )
    }
    if (res != null && outQuad != null) for (k in 0..3) outQuad.p[k] = q.p[k]
    return res
}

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
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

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
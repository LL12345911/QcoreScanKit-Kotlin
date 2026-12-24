/*
 * QCSamplerTiled.kt
 * QcoreScanKit-Kotlin
 *
 * Tier 2 分片单应采样：使用版本 >= 2 的 NxN 对齐图案中心，逐片求单应并双线性回退。
 * 移植自 iOS Core/Detector/QCSamplerTiled.h。
 */
package com.qcorescankit.core.detector

import com.qcorescankit.core.decoder.QCQRDecoded
import com.qcorescankit.core.decoder.qcAlignmentPatternCenters
import com.qcorescankit.core.geom.*
import com.qcorescankit.core.imageproc.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Tier 2 分片采样入口；成功返回解码结果并写出四角。 */
fun qcSampleTiledWithAlign(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, dim: Int, baseH: QCTransform,
    brAlign: QCPoint, brAlignFound: Boolean, outQuad: QCQuad?
): QCQRDecoded? {
    if (dim < 25 || !qcTransformIsValid(baseH)) return null
    val version = (dim - 17) / 4
    val centers = qcAlignmentPatternCenters(version)
    val m = centers.size
    if (m < 2 || (m == 2 && brAlignFound) || m * m > 49) return null

    val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
    val searchR = max(4.5, avgMS * 4.2)
    val d = dim.toDouble()
    val srcShift = QCQuad(arrayOf(QCPoint(0.0, 0.0), QCPoint(d - 1, 0.0), QCPoint(d - 1, d - 1), QCPoint(0.0, d - 1)))
    val dstShift = QCQuad(arrayOf(
        qcTransformProject(baseH, 0.5, 0.5), qcTransformProject(baseH, d - 0.5, 0.5),
        qcTransformProject(baseH, d - 0.5, d - 0.5), qcTransformProject(baseH, 0.5, d - 0.5)
    ))
    val shiftedFallback = qcTransformGeneral(srcShift, dstShift) ?: baseH

    val apP = Array(m * m) { qcPointZero() }
    val valid = BooleanArray(m * m)
    val uVec = qcPointSub(set.tr.center, set.tl.center)
    val vVec = qcPointSub(set.bl.center, set.tl.center)

    apP[0] = qcTransformProject(baseH, centers[0] + 0.5, centers[0] + 0.5)
    qcFinderCornerTransform(set.tl, uVec, vVec)?.let { h ->
        val pt = qcTransformProject(h, 6.5, 6.5)
        if (qcPointDist(pt, apP[0]) <= avgMS * 3.0) apP[0] = pt
    }
    apP[m - 1] = qcTransformProject(baseH, centers[m - 1] + 0.5, centers[0] + 0.5)
    qcFinderCornerTransform(set.tr, uVec, vVec)?.let { h ->
        val pt = qcTransformProject(h, 0.5, 6.5)
        if (qcPointDist(pt, apP[m - 1]) <= avgMS * 3.0) apP[m - 1] = pt
    }
    apP[(m - 1) * m] = qcTransformProject(baseH, centers[0] + 0.5, centers[m - 1] + 0.5)
    qcFinderCornerTransform(set.bl, uVec, vVec)?.let { h ->
        val pt = qcTransformProject(h, 6.5, 0.5)
        if (qcPointDist(pt, apP[(m - 1) * m]) <= avgMS * 3.0) apP[(m - 1) * m] = pt
    }
    valid[0] = true; valid[m - 1] = true; valid[(m - 1) * m] = true

    var foundCount = 0
    var searchHits = 0
    if (brAlignFound) {
        apP[m * m - 1] = brAlign
        valid[m * m - 1] = true
        foundCount++
    }

    for (r in 0 until m) {
        for (c in 0 until m) {
            val idx = r * m + c
            val isFinderCorner = (r == 0 && c == 0) || (r == 0 && c == m - 1) || (r == m - 1 && c == 0)
            if (isFinderCorner || valid[idx]) continue
            var est = qcTransformProject(baseH, centers[c] + 0.5, centers[r] + 0.5)
            var localR = searchR
            if (r > 0 && c > 0 && valid[(r - 1) * m + c] && valid[r * m + c - 1] && valid[(r - 1) * m + c - 1]) {
                est = qcPointSub(qcPointAdd(apP[(r - 1) * m + c], apP[r * m + c - 1]), apP[(r - 1) * m + c - 1])
            } else if (r == 0 && c >= 2 && valid[c - 1] && valid[c - 2]) {
                val ratio = (centers[c] - centers[c - 1]).toDouble() / (centers[c - 1] - centers[c - 2])
                est = qcPointAdd(apP[c - 1], qcPointMul(qcPointSub(apP[c - 1], apP[c - 2]), ratio))
            } else if (c == 0 && r >= 2 && valid[(r - 1) * m] && valid[(r - 2) * m]) {
                val ratio = (centers[r] - centers[r - 1]).toDouble() / (centers[r - 1] - centers[r - 2])
                est = qcPointAdd(apP[(r - 1) * m], qcPointMul(qcPointSub(apP[(r - 1) * m], apP[(r - 2) * m]), ratio))
            } else if (r == 0 || c == 0) {
                localR = max(5.5, avgMS * 5.5)
            }

            var pt: QCPoint? = qcLocateAlignmentPatternImpl(bm, gray, avgMS, est, localR)
            if (pt == null && r == 0 && centers[m - 1] > centers[0]) {
                val t = (centers[c] - centers[0]).toDouble() / (centers[m - 1] - centers[0])
                val lin = qcPointAdd(qcPointMul(apP[0], 1.0 - t), qcPointMul(apP[m - 1], t))
                if (qcPointDist(lin, est) > localR * 0.35) {
                    pt = qcLocateAlignmentPatternImpl(bm, gray, avgMS, lin, localR)
                }
            } else if (pt == null && c == 0 && centers[m - 1] > centers[0]) {
                val t = (centers[r] - centers[0]).toDouble() / (centers[m - 1] - centers[0])
                val lin = qcPointAdd(qcPointMul(apP[0], 1.0 - t), qcPointMul(apP[(m - 1) * m], t))
                if (qcPointDist(lin, est) > localR * 0.35) {
                    pt = qcLocateAlignmentPatternImpl(bm, gray, avgMS, lin, localR)
                }
            }
            if (pt != null) {
                apP[idx] = pt; valid[idx] = true; foundCount++; searchHits++
            }
        }
        if (m >= 3 && r == 1 && searchHits == 0) return null
    }
    if (foundCount == 0) return null

    // 补充 interpolatedImage 填充的默认值，避免 Array 初始零坐标影响插值
    for (pass in 0 until 2) {
        for (r in 0 until m) for (c in 0 until m) {
            val idx = r * m + c
            if (valid[idx]) continue
            qcInterpolateMissingNode(centers, m, apP, valid, r, c)?.let {
                apP[idx] = it; valid[idx] = true
            }
        }
    }

    val grid = QCBilinearTileGrid(centers, apP, valid, shiftedFallback)
    val tileH = Array<QCTransform?>(max(1, (m - 1) * (m - 1))) { null }
    for (r in 0 until m - 1) for (c in 0 until m - 1) {
        if (valid[r * m + c] && valid[r * m + c + 1] && valid[(r + 1) * m + c + 1] && valid[(r + 1) * m + c]) {
            val h = qcTransformSquareToQuadrilateral(
                apP[r * m + c], apP[r * m + c + 1], apP[(r + 1) * m + c + 1], apP[(r + 1) * m + c]
            )
            if (qcTransformIsValid(h)) tileH[r * (m - 1) + c] = h
        }
    }

    val fastProj: (Double, Double) -> QCPoint = proj@{ u, v ->
        val um = u - 0.5
        val vm = v - 0.5
        var ix = 0
        while (ix + 1 < m - 1 && um >= centers[ix + 1].toDouble()) ix++
        var iy = 0
        while (iy + 1 < m - 1 && vm >= centers[iy + 1].toDouble()) iy++
        val h = tileH[iy * (m - 1) + ix]
        if (h != null) {
            val s = (um - centers[ix]) / (centers[ix + 1] - centers[ix]).toDouble()
            val t = (vm - centers[iy]) / (centers[iy + 1] - centers[iy]).toDouble()
            if (abs(h.h[6] * s + h.h[7] * t + h.h[8]) > 1e-6) {
                return@proj qcTransformProject(h, s, t)
            }
        }
        grid.project(um, vm)
    }
    return qcSampleAndDecode(gray, bm, integ, dim, fastProj, outQuad)
}
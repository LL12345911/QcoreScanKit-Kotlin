/*
 * QCSamplerPlanar.kt
 * QcoreScanKit-Kotlin
 *
 * Tier 1 平面单应采样：基于 Finder 外角、边缘回归、对齐图案与多候选维度恢复透视/旋转/反光图。
 * 移植自 iOS Core/Detector/QCSamplerPlanar.h。
 */
package com.qcorescankit.core.detector

import com.qcorescankit.core.decoder.QCQRDecoded
import com.qcorescankit.core.geom.*
import com.qcorescankit.core.imageproc.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private class QCPlanarState(
    val gray: QCGrayImage?, val bm: QCBitMatrix?, val integ: QCIntegralImage?, val set: QCFinderPatternSet
) {
    val estBR: QCPoint = qcPointAdd(qcPointSub(set.tr.center, set.tl.center), set.bl.center)
    val legLen: Double = max(
        qcPointDist(set.tl.center, set.tr.center), qcPointDist(set.tl.center, set.bl.center)
    )
    var hasInter = false
    var brInter = qcPointZero()
    var hasAlignInter = false
    var brAlignInter = qcPointZero()
    var hasCornerOut = false
    var tlOut = qcPointZero()
    var trOut = qcPointZero()
    var brCornerOut = qcPointZero()
    var blOut = qcPointZero()
    var fromFinderVersionBits = false
    var dimLocked = false
    var bestCtx = QCPlanarContext()
    val testedDims = BooleanArray(256)

    fun markPlausible(st: QCGridValidateStats) {
        if (st.valid || (st.coreHits >= 2 && (st.rowRatio >= 0.32 || st.colRatio >= 0.32 ||
                (st.fmtOK && st.fmtHD <= 2)))
        ) bestCtx = bestCtx.copy(plausible = true)
    }
}

private fun planarShiftBudget(dim: Int) = if (dim > 57) 2 else 4

private fun samplePlanarTryDim(
    S: QCPlanarState, dimArg: Int, outQuad: QCQuad?
): QCQRDecoded? {
    var dim = dimArg
    if (dim !in 21..177 || (dim - 21) % 4 != 0 || S.testedDims[dim]) return null
    S.testedDims[dim] = true
    val gray = S.gray; val bm = S.bm; val integ = S.integ; val set = S.set

    val hExtrap = qcMakeFinderTransform(dim, set.tl.center, set.tr.center, S.estBR, set.bl.center, false)
    var hInter: QCTransform? = hExtrap
    var okInter = false
    if (S.hasInter) {
        hInter = qcMakeFinderTransform(dim, set.tl.center, set.tr.center, S.brInter, set.bl.center, true)
        okInter = hInter != null
    }
    var hCornerOut: QCTransform? = null
    if (S.hasCornerOut) {
        val d = dim.toDouble()
        val src = QCQuad(arrayOf(QCPoint(0.0, 0.0), QCPoint(d, 0.0), QCPoint(d, d), QCPoint(0.0, d)))
        val dst = QCQuad(arrayOf(S.tlOut, S.trOut, S.brCornerOut, S.blOut))
        hCornerOut = qcTransformGeneral(src, dst)
    }
    var initH: QCTransform? = hExtrap
    var hasPerspectiveBR = false
    if (hCornerOut != null) {
        initH = hCornerOut; hasPerspectiveBR = true
    } else if (okInter && hInter != null) {
        initH = hInter; hasPerspectiveBR = true
    } else if (S.hasAlignInter && dim > 21) {
        val hA = qcMakeAlignTransform(dim, set.tl.center, set.tr.center, S.brAlignInter, set.bl.center)
        if (hA != null) { initH = hA; hasPerspectiveBR = true }
    }
    if (initH == null) return null
    var proj: (Double, Double) -> QCPoint = { u, v -> qcTransformProject(initH!!, u, v) }

    if (S.bestCtx.dim == 0) {
        S.bestCtx = QCPlanarContext(dim, initH, qcPointZero(), false, false)
    }

    if (dim >= 45 && !S.fromFinderVersionBits && hasPerspectiveBR) {
        val verOut = IntArray(1)
        if (qcReadVersionBits(gray, bm, integ, dim, initH, verOut)) {
            val verDim = 17 + 4 * verOut[0]
            if (verDim != dim && verDim in 21..177 && !S.testedDims[verDim]) {
                if (hCornerOut != null) {
                    val dV = verDim.toDouble()
                    val src = QCQuad(arrayOf(QCPoint(0.0, 0.0), QCPoint(dV, 0.0), QCPoint(dV, dV), QCPoint(0.0, dV)))
                    val dst = QCQuad(arrayOf(S.tlOut, S.trOut, S.brCornerOut, S.blOut))
                    val hV = qcTransformGeneral(src, dst)
                    if (hV != null) {
                        dim = verDim; initH = hV
                        S.testedDims[dim] = true
                        S.bestCtx = S.bestCtx.copy(dim = dim, baseH = initH, plausible = true)
                        S.dimLocked = true
                        proj = { u, v -> qcTransformProject(initH!!, u, v) }
                    }
                } else if (okInter) {
                    val hV = qcMakeFinderTransform(verDim, set.tl.center, set.tr.center, S.brInter, set.bl.center, true)
                    if (hV != null) {
                        dim = verDim; initH = hV
                        S.testedDims[dim] = true
                        S.bestCtx = S.bestCtx.copy(dim = dim, baseH = initH, plausible = true)
                        S.dimLocked = true
                        proj = { u, v -> qcTransformProject(initH!!, u, v) }
                    }
                }
            } else if (verDim == dim) {
                S.bestCtx = S.bestCtx.copy(plausible = true)
                S.dimLocked = true
            }
        }
    }

    var initStats: QCGridValidateStats? = null
    var skipInit = false
    val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0

    if (dim > 21) {
        val st = qcQuickValidateGridStats(gray, bm, integ, dim, proj)
        initStats = st
        S.markPlausible(st)
        if (st.verMatched) S.dimLocked = true
        if (st.coreHits == 0 && !S.hasAlignInter) return null
        if (dim > 45 && !S.fromFinderVersionBits && !S.hasAlignInter &&
            st.coreHits < 3 && st.rowRatio < 0.25 && st.colRatio < 0.25
        ) return null

        val maxMS = max(set.tl.moduleSize, max(set.tr.moduleSize, set.bl.moduleSize))
        val minMS = min(set.tl.moduleSize, min(set.tr.moduleSize, set.bl.moduleSize))
        var brMS = avgMS
        if (maxMS > minMS * 1.20) {
            var estBRMS = set.tr.moduleSize + set.bl.moduleSize - set.tl.moduleSize
            if (estBRMS < minMS * 0.7) estBRMS = minMS * 0.7
            else if (estBRMS > maxMS * 1.5) estBRMS = maxMS * 1.5
            brMS = estBRMS
        }
        var searchR = max(8.0, avgMS * 5.5)
        if (maxMS > minMS * 1.25) searchR = max(searchR, maxMS * 6.5)
        val estAlign = qcTransformProject(initH, dim - 6.5, dim - 6.5)
        val brCandidates = mutableListOf<QCPoint>()
        fun addCand(pt: QCPoint) {
            if (brCandidates.size < 3 && brCandidates.none { qcPointDist(pt, it) < searchR * 0.4 }) brCandidates.add(pt)
        }
        if (hCornerOut != null) addCand(estAlign)
        if (S.hasAlignInter) addCand(S.brAlignInter)
        if (hCornerOut == null) addCand(estAlign)
        if (okInter && hCornerOut != null && hInter != null) {
            addCand(qcTransformProject(hInter, dim - 6.5, dim - 6.5))
        }

        var brAlign = qcPointZero()
        var okA = false
        for ((ci, cand) in brCandidates.withIndex()) {
            var candAlign = qcLocateAlignmentPatternImpl(bm, gray, brMS, cand, searchR)
            if (candAlign == null && abs(brMS - avgMS) > avgMS * 0.12) {
                candAlign = qcLocateAlignmentPatternImpl(bm, gray, avgMS, cand, searchR)
            }
            if (candAlign == null) continue
            if (!okA) { brAlign = candAlign; okA = true }
            val hAlign = qcMakeAlignTransform(dim, set.tl.center, set.tr.center, candAlign, set.bl.center)
                ?: continue
            val wasPlausible = S.bestCtx.plausible
            if (ci == 0 || !S.bestCtx.brAlignFound) {
                S.bestCtx = S.bestCtx.copy(dim = dim, baseH = hAlign, brAlign = candAlign, brAlignFound = true, plausible = wasPlausible)
            }
            val alignProj: (Double, Double) -> QCPoint = { u, v -> qcTransformProject(hAlign, u, v) }
            val stOut = arrayOf<QCGridValidateStats?>(null)
            val res = qcSampleAndDecodeWithStatsShifts(
                gray, bm, integ, dim, alignProj, stOut, outQuad, planarShiftBudget(dim)
            )
            if (res != null) return res
            val stAlign = stOut[0] ?: QCGridValidateStats()
            S.markPlausible(stAlign)
            if (wasPlausible) S.bestCtx = S.bestCtx.copy(plausible = true)
            if (stAlign.verMatched) S.dimLocked = true
            if (ci == 0 && qcPointDist(candAlign, estAlign) < 0.15) skipInit = true
        }
        if (S.hasAlignInter && (!okA || qcPointDist(brAlign, S.brAlignInter) > 0.75)) {
            val hAlignInt = qcMakeAlignTransform(dim, set.tl.center, set.tr.center, S.brAlignInter, set.bl.center)
            if (hAlignInt != null) {
                val aiProj: (Double, Double) -> QCPoint = { u, v -> qcTransformProject(hAlignInt, u, v) }
                val stOut = arrayOf<QCGridValidateStats?>(null)
                val res = qcSampleAndDecodeWithStatsShifts(
                    gray, bm, integ, dim, aiProj, stOut, outQuad, planarShiftBudget(dim)
                )
                if (res != null) return res
                val stAI = stOut[0] ?: QCGridValidateStats()
                S.markPlausible(stAI)
                if (stAI.verMatched) S.dimLocked = true
            }
        }
    }

    if (!skipInit) {
        val stExisting = initStats
        if (stExisting == null || stExisting.valid) {
            val res = qcSampleAndDecodeWithStatsShifts(
                gray, bm, integ, dim, proj, null, outQuad, planarShiftBudget(dim)
            )
            if (res != null) return res
            if (stExisting == null) {
                // 已在 21 情况下无 initStats；直接采样未校验，不需要额外处理
            }
        }
    }

    if (hCornerOut != null && okInter && hInter != null && qcPointDist(S.brCornerOut, S.brInter) >= 0.35) {
        val interProj: (Double, Double) -> QCPoint = { u, v -> qcTransformProject(hInter, u, v) }
        val stOut = arrayOf<QCGridValidateStats?>(null)
        val res = qcSampleAndDecodeWithStatsShifts(
            gray, bm, integ, dim, interProj, stOut, outQuad, planarShiftBudget(dim)
        )
        if (res != null) return res
        S.markPlausible(stOut[0] ?: QCGridValidateStats())
    }
    if ((hCornerOut != null || okInter) && hExtrap != null &&
        (hCornerOut == null || qcPointDist(S.brCornerOut, S.estBR) >= 0.35) &&
        (!okInter || qcPointDist(S.brInter, S.estBR) >= 0.35)
    ) {
        val extrapProj: (Double, Double) -> QCPoint = { u, v -> qcTransformProject(hExtrap, u, v) }
        val stOut = arrayOf<QCGridValidateStats?>(null)
        val res = qcSampleAndDecodeWithStatsShifts(
            gray, bm, integ, dim, extrapProj, stOut, outQuad, planarShiftBudget(dim)
        )
        if (res != null) return res
        S.markPlausible(stOut[0] ?: QCGridValidateStats())
    }
    return null
}

/** Tier 1 平面单应采样入口；成功时返回解码结果并写出平面上下文与四角。 */
fun qcSamplePlanar(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, outCtx: Array<QCPlanarContext?>?, outQuad: QCQuad?
): QCQRDecoded? {
    outCtx?.set(0, QCPlanarContext())
    val dimsRaw = qcGuessCandidateDims(bm, set)
    if (dimsRaw.isEmpty()) return null
    val dims = dimsRaw.take(16).toMutableList()
    val S = QCPlanarState(gray, bm, integ, set)

    val uDir = qcPointNormalize(qcPointSub(set.tr.center, set.tl.center))
    val vDir = qcPointNormalize(qcPointSub(set.bl.center, set.tl.center))

    val lineRight = qcTraceFinderEdge(bm, set.tr.center, vDir, uDir, set.tr.moduleSize, 3)
    val lineBottom = qcTraceFinderEdge(bm, set.bl.center, uDir, vDir, set.bl.moduleSize, 3)
    var brInter = qcRegressionLineIntersect(lineRight, lineBottom)
    if (brInter != null) {
        val toCand = qcPointSub(brInter, set.tl.center)
        val toEst = qcPointSub(S.estBR, set.tl.center)
        if (qcPointDist(brInter, S.estBR) > S.legLen * 0.75 ||
            qcPointDot(toCand, toEst) <= 0.0
        ) brInter = null
    }
    if (brInter != null) { S.hasInter = true; S.brInter = brInter }

    val trIn2 = qcTraceFinderEdge(bm, set.tr.center, vDir, qcPointNeg(uDir), set.tr.moduleSize, 2)
    val trIn3 = qcTraceFinderEdge(bm, set.tr.center, vDir, qcPointNeg(uDir), set.tr.moduleSize, 3)
    val blIn2 = qcTraceFinderEdge(bm, set.bl.center, uDir, qcPointNeg(vDir), set.bl.moduleSize, 2)
    val blIn3 = qcTraceFinderEdge(bm, set.bl.center, uDir, qcPointNeg(vDir), set.bl.moduleSize, 3)
    val p2 = qcRegressionLineIntersect(trIn2, blIn2)
    val p3 = qcRegressionLineIntersect(trIn3, blIn3)
    if (p2 != null && p3 != null) {
        val cand = qcPointMidpoint(p2, p3)
        val toCand = qcPointSub(cand, set.tl.center)
        val toEst = qcPointSub(S.estBR, set.tl.center)
        if (qcPointDist(cand, S.estBR) <= S.legLen * 0.75 && qcPointDot(toCand, toEst) > 0.0) {
            S.brAlignInter = cand; S.hasAlignInter = true
        }
    }

    if (set.tl.corners != null && set.tr.corners != null && set.bl.corners != null) {
        val uVec = qcPointSub(set.tr.center, set.tl.center)
        val vVec = qcPointSub(set.bl.center, set.tl.center)
        val hTL = qcFinderCornerTransform(set.tl, uVec, vVec)
        val hTR = qcFinderCornerTransform(set.tr, uVec, vVec)
        val hBL = qcFinderCornerTransform(set.bl, uVec, vVec)
        if (hTL != null && hTR != null && hBL != null) {
            val trR0 = qcTransformProject(hTR, 7.0, 0.0)
            val trR1 = qcTransformProject(hTR, 7.0, 7.0)
            val blB0 = qcTransformProject(hBL, 0.0, 7.0)
            val blB1 = qcTransformProject(hBL, 7.0, 7.0)
            val a1 = trR1.y - trR0.y; val b1 = trR0.x - trR1.x
            val c1 = a1 * trR0.x + b1 * trR0.y
            val a2 = blB1.y - blB0.y; val b2 = blB0.x - blB1.x
            val c2 = a2 * blB0.x + b2 * blB0.y
            val det = a1 * b2 - a2 * b1
            if (abs(det) > 1e-6) {
                val cand = QCPoint((b2 * c1 - b1 * c2) / det, (a1 * c2 - a2 * c1) / det)
                val toEst = qcPointSub(S.estBR, set.tl.center)
                val toCand = qcPointSub(cand, set.tl.center)
                if (qcPointDist(cand, S.estBR) <= S.legLen * 1.2 && qcPointDot(toCand, toEst) > 0.0) {
                    S.tlOut = qcTransformProject(hTL, 0.0, 0.0)
                    S.trOut = qcTransformProject(hTR, 7.0, 0.0)
                    S.blOut = qcTransformProject(hBL, 0.0, 7.0)
                    S.brCornerOut = cand
                    S.hasCornerOut = true
                }
            }
        }
    }

    if (dims[0] >= 41) {
        val verOut = IntArray(1)
        if (qcReadVersionBitsFromFinders(gray, bm, integ, set, verOut)) {
            val verDim = 17 + 4 * verOut[0]
            if (verDim in 45..177) {
                S.fromFinderVersionBits = true
                if (verDim != dims[0]) {
                    if (dims.size < 2) dims.add(dims[0]) else dims[1] = dims[0]
                    dims[0] = verDim
                    while (dims.size > 2) dims.removeAt(dims.size - 1)
                } else {
                    dims.clear(); dims.add(verDim)
                }
            }
        }
    }

    for (i in dims.indices) {
        val dim = dims[i]
        if (i >= 2 && !S.bestCtx.plausible && set.score < 0.80) break
        val q = QCQuad.zero()
        val res = samplePlanarTryDim(S, dim, q)
        if (res != null) {
            outCtx?.set(0, S.bestCtx)
            if (outQuad != null) {
                for (k in 0..3) outQuad.p[k] = q.p[k]
            }
            return res
        }
        if (S.dimLocked) break
    }
    outCtx?.set(0, S.bestCtx)
    return null
}
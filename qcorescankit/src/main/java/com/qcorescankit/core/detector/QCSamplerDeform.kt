/*
 * QCSamplerDeform.kt
 * QcoreScanKit-Kotlin
 *
 * Tier 4 形变反演采样：BR 角点微调、镜头径向去畸变、柱面展开、正弦波位移反演，
 * 以及折叠/折痕分段压缩反演。
 * 等价移植自 iOS Core/Detector/QCSamplerDeform.h。
 */
package com.qcorescankit.core.detector

import com.qcorescankit.core.decoder.QCQRDecoded
import com.qcorescankit.core.decoder.qcAlignmentPatternCenters
import com.qcorescankit.core.geom.*
import com.qcorescankit.core.imageproc.*
import kotlin.math.*

/** 将采样四边形写回调用方输出。 */
private fun qcAssignQuad(dst: QCQuad?, src: QCQuad) {
    if (dst == null) return
    for (k in 0..3) dst.p[k] = src.p[k]
}

/** 反形变坐标映射：观察图像坐标 -> 展开平面坐标。 */
private typealias QCUnwarpFn = (QCPoint) -> QCPoint

/** 展开后定位图案涉及的候选维度（最多 8 个）。 */
private fun qcEstimateUnwarpedDims(
    unwarp: QCUnwarpFn, set: QCFinderPatternSet, fallbackDim: Int
): IntArray {
    fun unwarpMS(p: QCConcentricPattern): Double {
        val cs = p.corners
        if (cs != null && cs.size == 4) {
            val uc = Array(4) { unwarp(cs[it]) }
            val perim = qcPointDist(uc[0], uc[1]) + qcPointDist(uc[1], uc[2]) +
                qcPointDist(uc[2], uc[3]) + qcPointDist(uc[3], uc[0])
            if (perim > 0.0) return (perim * 0.25) / 7.0
        }
        val h = 3.5 * p.moduleSize
        val dxA = unwarp(QCPoint(p.center.x - h, p.center.y))
        val dxB = unwarp(QCPoint(p.center.x + h, p.center.y))
        val dy = qcPointDist(
            unwarp(QCPoint(p.center.x, p.center.y - h)),
            unwarp(QCPoint(p.center.x, p.center.y + h))
        )
        return ((qcPointDist(dxA, dxB) + dy) * 0.5) / 7.0
    }

    val uTL = unwarp(set.tl.center)
    val uTR = unwarp(set.tr.center)
    val uBL = unwarp(set.bl.center)
    val msTL = unwarpMS(set.tl)
    val msTR = unwarpMS(set.tr)
    val msBL = unwarpMS(set.bl)

    val out = ArrayList<Int>(8)
    fun add(dv: Int) {
        if (dv in 21..177 && (dv - 21) % 4 == 0 && dv !in out && out.size < 8) out.add(dv)
    }
    if (msTL > 0.0 && msTR > 0.0 && msBL > 0.0) {
        val rawTop = qcPointDist(uTL, uTR) / sqrt(msTL * msTR) + 7.0
        val rawLeft = qcPointDist(uTL, uBL) / sqrt(msTL * msBL) + 7.0
        val avg = (rawTop + rawLeft) * 0.5
        val v = round((avg - 17.0) / 4.0).toInt().coerceIn(1, 40)
        val est = 17 + 4 * v
        add(est)
        if (abs(avg - est) > 1.0) add(if (avg < est) est - 4 else est + 4)
    }
    add(fallbackDim)
    return out.toIntArray()
}

/** 沿边界采集外边缘偏移；horizontal=true 采集上下边，false 采集左右边。 */
private fun qcWaveCollectEdgeDevs(
    bm: QCBitMatrix, horizontal: Boolean, baseH: QCTransform, ms: Double, d: Double,
    coords: DoubleArray, devs: DoubleArray
): Int {
    val numSamples = 13
    val maxSag = max(5.0, d * ms * 0.15)
    var n = 0
    for (i in 1 until numSamples - 1) {
        val t = i.toDouble() / (numSamples - 1).toDouble()
        val u: Double; val v: Double; val nu: Double; val nv: Double
        if (horizontal) { u = t * d; v = 0.0; nu = 0.0; nv = -1.0 }
        else { u = 0.0; v = t * d; nu = -1.0; nv = 0.0 }
        val pNom = qcTransformProject(baseH, u, v)
        val outDir = qcPointNormalize(qcPointSub(qcTransformProject(baseH, u + nu, v + nv), pNom))
        if (qcPointLenSq(outDir) == 0.0) continue
        val tanDir = QCPoint(-outDir.y, outDir.x)
        var bestOff = 0.0
        var foundEdge = false
        val dts = doubleArrayOf(0.0, -ms, ms, -2.0 * ms, 2.0 * ms)
        for (dt in dts) {
            val probe = qcPointAdd(pNom, qcPointMul(tanDir, dt))
            val off = qcFindOuterEdgeOffsetDeform(bm, probe, outDir, maxSag, ms)
            if (off != null && (!foundEdge || off > bestOff)) {
                bestOff = off; foundEdge = true
            }
        }
        if (foundEdge) {
            if (horizontal) {
                coords[n] = pNom.x; devs[n] = bestOff * outDir.y
            } else {
                coords[n] = pNom.y; devs[n] = bestOff * outDir.x
            }
            n++
        }
    }
    return n
}

/** 与 QCSamplerCurved 相同的静区边缘扫描，独立一份避免跨文件可见性耦合。 */
private fun qcFindOuterEdgeOffsetDeform(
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

/** 对边界偏移做去趋势最小二乘正弦拟合。 */
private fun qcFitSinusoid(
    coords: DoubleArray, devs: DoubleArray, cnt: Int, span: Double
): Triple<Double, Double, Double> {
    if (cnt < 5 || span <= 0.0) return Triple(0.0, 0.0, 0.0)
    val n = cnt.toDouble()
    var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
    for (i in 0 until cnt) {
        val x = coords[i]; val y = devs[i]
        sx += x; sy += y; sxx += x * x; sxy += x * y
    }
    val mx = sx / n; val my = sy / n
    val denom = sxx - n * mx * mx
    val slope = if (abs(denom) > 1e-9) (sxy - n * mx * my) / denom else 0.0
    val detrended = DoubleArray(cnt) { devs[it] - (my + slope * (coords[it] - mx)) }

    var bestSSE = Double.MAX_VALUE
    var amp = 0.0; var freq = 0.0; var phase = 0.0
    var cycles = 0.5
    while (cycles <= 3.0 + 1e-9) {
        val f = 2.0 * PI * cycles / span
        var sSS = 0.0; var sCC = 0.0; var sSC = 0.0
        var sS = 0.0; var sC = 0.0; var sYS = 0.0; var sYC = 0.0; var sY = 0.0
        for (i in 0 until cnt) {
            val x = coords[i]; val y = detrended[i]
            val sv = sin(f * x); val cv = cos(f * x)
            sSS += sv * sv; sCC += cv * cv; sSC += sv * cv
            sS += sv; sC += cv; sYS += y * sv; sYC += y * cv; sY += y
        }
        sSS -= sS * sS / n; sCC -= sC * sC / n; sSC -= sS * sC / n
        sYS -= sY * sS / n; sYC -= sY * sC / n
        val det = sSS * sCC - sSC * sSC
        if (abs(det) >= 1e-9) {
            val a = (sYS * sCC - sYC * sSC) / det
            val b = (sSS * sYC - sSC * sYS) / det
            val c = (sY - a * sS - b * sC) / n
            var sse = 0.0
            for (i in 0 until cnt) {
                val x = coords[i]
                val pred = a * sin(f * x) + b * cos(f * x) + c
                val err = detrended[i] - pred
                sse += err * err
            }
            if (sse < bestSSE) {
                bestSSE = sse
                amp = hypot(a, b)
                freq = f
                phase = atan2(b, a)
            }
        }
        cycles += 0.1
    }
    return Triple(amp, freq, phase)
}

/** 估计二维正弦位移模型；振幅均小于 0.8 像素返回 null。 */
private fun qcEstimateWaveTransform(bm: QCBitMatrix, dim: Int, baseH: QCTransform, ms: Double): QCWaveTransform? {
    val d = dim.toDouble()
    val xCoords = DoubleArray(16); val yDevs = DoubleArray(16)
    val yCoords = DoubleArray(16); val xDevs = DoubleArray(16)
    val nX = qcWaveCollectEdgeDevs(bm, true, baseH, ms, d, xCoords, yDevs)
    val nY = qcWaveCollectEdgeDevs(bm, false, baseH, ms, d, yCoords, xDevs)

    val spanX = qcPointDist(qcTransformProject(baseH, 0.0, 0.0), qcTransformProject(baseH, d, 0.0))
    val spanY = qcPointDist(qcTransformProject(baseH, 0.0, 0.0), qcTransformProject(baseH, 0.0, d))

    var (ampY, freqY, phaseY) = qcFitSinusoid(xCoords, yDevs, nX, spanX)
    var (ampX, freqX, phaseX) = qcFitSinusoid(yCoords, xDevs, nY, spanY)

    if (ampX < 0.8 && ampY < 0.8) return null
    if (ampX < 0.8) { ampX = 0.0; freqX = 0.0; phaseX = 0.0 }
    if (ampY < 0.8) { ampY = 0.0; freqY = 0.0; phaseY = 0.0 }
    return QCWaveTransform(ampX, freqX, phaseX, ampY, freqY, phaseY)
}

/**
 * Tier 4 参数化形变采样：BR 角点微调、径向镜头去畸变、柱面展开与正弦波反演。
 * 对齐 iOS QCSampleParametricDeform。
 */
fun qcSampleParametricDeform(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, dim: Int, baseH: QCTransform, brAlignFound: Boolean,
    outQuad: QCQuad?
): QCQRDecoded? {
    if (dim < 21 || bm == null) return null
    val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
    val estBR = if (qcTransformIsValid(baseH)) {
        qcTransformProject(baseH, dim - 3.5, dim - 3.5)
    } else {
        qcPointAdd(qcPointSub(set.tr.center, set.tl.center), set.bl.center)
    }

    // 1) BR 角点微调（未确认 BR 对齐图案时）
    if (!brAlignFound) {
        val offDx = ArrayList<Double>(32)
        val offDy = ArrayList<Double>(32)
        for (r in 1..2) {
            for (dy in -2..2) for (dx in -2..2) {
                if (dx == 0 && dy == 0) continue
                if (abs(dx) + abs(dy) == r && offDx.size < 32) {
                    offDx.add(dx * avgMS); offDy.add(dy * avgMS)
                }
            }
        }
        for (k in offDx.indices) {
            val nudgedBR = QCPoint(estBR.x + offDx[k], estBR.y + offDy[k])
            val hNudge = qcMakeFinderTransform(dim, set.tl.center, set.tr.center, nudgedBR, set.bl.center, false) ?: continue
            val quad = QCQuad.zero()
            val res = qcSampleAndDecode(gray, bm, integ, dim, { u, v -> qcTransformProject(hNudge, u, v) }, quad)
            if (res != null) {
                qcAssignQuad(outQuad, quad)
                return res
            }
        }
    }

    // 2) 径向去畸变（桶形 / 枕形镜头畸变）
    val k1Values = doubleArrayOf(-0.45, -0.3, -0.15, 0.15, 0.3, 0.45, -0.6)
    val imgCenter = QCPoint(bm.width * 0.5, bm.height * 0.5)
    val imgNorm = max(bm.width.toDouble(), bm.height.toDouble()) * 0.5
    val qrCenter = qcPointMul(
        qcPointAdd(qcPointAdd(qcPointAdd(set.tl.center, set.tr.center), set.bl.center), estBR), 0.25
    )
    val qrNorm = max(qcPointDist(set.tl.center, set.tr.center), qcPointDist(set.tl.center, set.bl.center)) * 0.75

    val originC = arrayOf(imgCenter, imgCenter)
    val originNorm = doubleArrayOf(imgNorm, imgNorm)
    var originCount = 1
    if (qcPointDist(qrCenter, imgCenter) > imgNorm * 0.15 && qrNorm > 0.0) {
        originC[1] = qrCenter; originNorm[1] = qrNorm; originCount = 2
    }

    for (oi in 0 until originCount) {
        if (originNorm[oi] <= 0.0) continue
        for (k1 in k1Values) {
            val rt = QCRadialTransform(originC[oi].x, originC[oi].y, originNorm[oi], originNorm[oi], k1, 0.0)
            val uTL = rt.inverse(set.tl.center)
            val uTR = rt.inverse(set.tr.center)
            val uBL = rt.inverse(set.bl.center)
            val uBR = qcPointAdd(qcPointSub(uTR, uTL), uBL)
            val radDims = qcEstimateUnwarpedDims({ p -> rt.inverse(p) }, set, dim)
            for (rDim in radDims) {
                val hUndist = qcMakeFinderTransform(rDim, uTL, uTR, uBR, uBL, false) ?: continue
                val projUndist: QCProjection = { u, v -> rt.forward(qcTransformProject(hUndist, u, v)) }
                if (!qcQuickValidateGridStats(gray, bm, integ, rDim, projUndist).valid) continue
                if (rDim > 21) {
                    val estA = rt.forward(qcTransformProject(hUndist, rDim - 6.5, rDim - 6.5))
                    val brA = qcLocateAlignmentPatternImpl(bm, gray, avgMS, estA, avgMS * 4.0)
                    if (brA != null) {
                        val uAlign = rt.inverse(brA)
                        val hA = qcMakeAlignTransform(rDim, uTL, uTR, uAlign, uBL)
                        if (hA != null) {
                            val quad = QCQuad.zero()
                            val res = qcSampleAndDecode(gray, bm, integ, rDim, { u, v ->
                                rt.forward(qcTransformProject(hA, u, v))
                            }, quad)
                            if (res != null) {
                                qcAssignQuad(outQuad, quad)
                                return res
                            }
                        }
                    }
                }
                val quad = QCQuad.zero()
                val res = qcSampleAndDecode(gray, bm, integ, rDim, projUndist, quad)
                if (res != null) {
                    qcAssignQuad(outQuad, quad)
                    return res
                }
            }
        }
    }

    // 3) 柱面去弯曲（竖直 / 水平柱轴）
    val radii = doubleArrayOf(250.0, 300.0, 350.0, 400.0, 500.0, 700.0)
    val localCX = (set.tl.center.x + set.tr.center.x + set.bl.center.x + estBR.x) * 0.25
    val localCY = (set.tl.center.y + set.tr.center.y + set.bl.center.y + estBR.y) * 0.25
    val axes = ArrayList<Triple<Double, Double, Double>>(4)
    axes.add(Triple(imgCenter.x, imgCenter.y, 0.0))
    axes.add(Triple(imgCenter.x, imgCenter.y, PI * 0.5))
    if (hypot(localCX - imgCenter.x, localCY - imgCenter.y) > 35.0) {
        axes.add(Triple(localCX, localCY, 0.0))
        axes.add(Triple(localCX, localCY, PI * 0.5))
    }

    for ((axCx, axCy, tiltX) in axes) {
        for (rad in radii) {
            val ct = QCCylindricalTransform(axCx, axCy, rad, tiltX, 0.0)
            val uTL = ct.inverse(set.tl.center) ?: continue
            val uTR = ct.inverse(set.tr.center) ?: continue
            val uBL = ct.inverse(set.bl.center) ?: continue
            val v1 = qcPointSub(uTR, uTL); val v2 = qcPointSub(uBL, uTL)
            val l1 = qcPointLen(v1); val l2 = qcPointLen(v2)
            if (l1 < 10.0 || l2 < 10.0 || l1 > l2 * 3.2 || l2 > l1 * 3.2) continue
            val cosU = (v1.x * v2.x + v1.y * v2.y) / (l1 * l2)
            if (cosU < -0.75 || cosU > 0.75) continue

            val uBR = qcPointAdd(qcPointSub(uTR, uTL), uBL)
            val fBR = ct.forward(uBR)
            val margin = avgMS * 6.0
            if (fBR.x < -margin || fBR.y < -margin || fBR.x > bm.width + margin || fBR.y > bm.height + margin) continue

            val cylDims = qcEstimateUnwarpedDims({ p -> ct.inverse(p) ?: p }, set, dim)
            for (cDim in cylDims) {
                val hFlat = qcMakeFinderTransform(cDim, uTL, uTR, uBR, uBL, false)
                if (hFlat != null) {
                    val quad = QCQuad.zero()
                    val res = qcSampleAndDecode(gray, bm, integ, cDim, { u, v ->
                        ct.forward(qcTransformProject(hFlat, u, v))
                    }, quad)
                    if (res != null) {
                        qcAssignQuad(outQuad, quad)
                        return res
                    }
                }
                val uBR2 = ct.inverse(estBR)
                if (uBR2 != null && qcPointDist(uBR2, uBR) >= 2.5) {
                    val hFlat2 = qcMakeFinderTransform(cDim, uTL, uTR, uBR2, uBL, false)
                    if (hFlat2 != null) {
                        val quad = QCQuad.zero()
                        val res = qcSampleAndDecode(gray, bm, integ, cDim, { u, v ->
                            ct.forward(qcTransformProject(hFlat2, u, v))
                        }, quad)
                        if (res != null) {
                            qcAssignQuad(outQuad, quad)
                            return res
                        }
                    }
                }
            }
        }
    }

    // 4) 正弦波位移反演
    if (qcTransformIsValid(baseH)) {
        val wt = qcEstimateWaveTransform(bm, dim, baseH, avgMS)
        if (wt != null) {
            val uTL = wt.inverse(set.tl.center)
            val uTR = wt.inverse(set.tr.center)
            val uBL = wt.inverse(set.bl.center)
            val uBR = wt.inverse(estBR)
            val hWave = qcMakeFinderTransform(dim, uTL, uTR, uBR, uBL, false)
            if (hWave != null) {
                val quad = QCQuad.zero()
                val res = qcSampleAndDecode(gray, bm, integ, dim, { u, v ->
                    wt.forward(qcTransformProject(hWave, u, v))
                }, quad)
                if (res != null) {
                    qcAssignQuad(outQuad, quad)
                    return res
                }
            }
        }
    }
    return null
}

// ---------------------------------------------------------------------------
// 折叠 / 折痕分段压缩反演
// ---------------------------------------------------------------------------

/** 折叠几何：折痕线一侧沿法向按 k 压缩，另一侧保持不变。 */
private data class QCFoldGeom(val p0: QCPoint, val n: QCPoint, val side: Int, val k: Double)

private fun qcFoldUnfoldPoint(g: QCFoldGeom, q: QCPoint): QCPoint {
    val dx = q.x - g.p0.x; val dy = q.y - g.p0.y
    val d = dx * g.n.x + dy * g.n.y
    if (d * g.side <= 0.0) return q
    val du = d / g.k
    val delta = du - d
    return QCPoint(q.x + delta * g.n.x, q.y + delta * g.n.y)
}

private fun qcFoldFoldPoint(g: QCFoldGeom, q: QCPoint): QCPoint {
    val dx = q.x - g.p0.x; val dy = q.y - g.p0.y
    val d = dx * g.n.x + dy * g.n.y
    if (d * g.side <= 0.0) return q
    val du = d * g.k
    val delta = du - d
    return QCPoint(q.x + delta * g.n.x, q.y + delta * g.n.y)
}

private data class QCFoldCandidate(
    val family: Int, val t1: Double, val t2: Double, val k: Double,
    val side: Int, val dim: Int, val score: Double
)

private fun qcFoldMakeGeom(set: QCFinderPatternSet, family: Int, t1: Double, t2: Double, side: Int, k: Double): QCFoldGeom {
    val tl = set.tl.center; val tr = set.tr.center; val bl = set.bl.center
    val br = qcPointAdd(qcPointSub(tr, tl), bl)
    val a0: QCPoint; val a1: QCPoint; val b0: QCPoint; val b1: QCPoint
    if (family == 0) { a0 = tl; a1 = bl; b0 = tr; b1 = br }
    else { a0 = tl; a1 = tr; b0 = bl; b1 = br }
    val p = qcPointAdd(a0, qcPointMul(qcPointSub(a1, a0), t1))
    val q = qcPointAdd(b0, qcPointMul(qcPointSub(b1, b0), t2))
    var dir = qcPointSub(q, p)
    var len = hypot(dir.x, dir.y)
    if (len < 1e-6) { len = 1.0; dir = QCPoint(1.0, 0.0) }
    val n = QCPoint(-dir.y / len, dir.x / len)
    return QCFoldGeom(p, n, side, k)
}

private fun qcFoldUnwarpedModuleSize(g: QCFoldGeom, p: QCConcentricPattern): Double {
    val cs = p.corners
    if (cs != null && cs.size == 4) {
        val uc = Array(4) { qcFoldUnfoldPoint(g, cs[it]) }
        val perim = qcPointDist(uc[0], uc[1]) + qcPointDist(uc[1], uc[2]) +
            qcPointDist(uc[2], uc[3]) + qcPointDist(uc[3], uc[0])
        if (perim > 0.0) return (perim * 0.25) / 7.0
    }
    val h = 3.5 * p.moduleSize
    val a = qcFoldUnfoldPoint(g, QCPoint(p.center.x - h, p.center.y))
    val b = qcFoldUnfoldPoint(g, QCPoint(p.center.x + h, p.center.y))
    val c = qcFoldUnfoldPoint(g, QCPoint(p.center.x, p.center.y - h))
    val d = qcFoldUnfoldPoint(g, QCPoint(p.center.x, p.center.y + h))
    return ((qcPointDist(a, b) + qcPointDist(c, d)) * 0.5) / 7.0
}

private fun qcFoldCandidateDims(g: QCFoldGeom, set: QCFinderPatternSet, fallbackDim: Int): IntArray {
    val uTL = qcFoldUnfoldPoint(g, set.tl.center)
    val uTR = qcFoldUnfoldPoint(g, set.tr.center)
    val uBL = qcFoldUnfoldPoint(g, set.bl.center)
    val msTL = qcFoldUnwarpedModuleSize(g, set.tl)
    val msTR = qcFoldUnwarpedModuleSize(g, set.tr)
    val msBL = qcFoldUnwarpedModuleSize(g, set.bl)
    val out = ArrayList<Int>(4)
    fun add(dv: Int) {
        if (dv in 21..177 && (dv - 21) % 4 == 0 && dv !in out && out.size < 4) out.add(dv)
    }
    if (msTL > 0.0 && msTR > 0.0 && msBL > 0.0) {
        val rawTop = qcPointDist(uTL, uTR) / sqrt(msTL * msTR) + 7.0
        val rawLeft = qcPointDist(uTL, uBL) / sqrt(msTL * msBL) + 7.0
        val avg = (rawTop + rawLeft) * 0.5
        val v = round((avg - 17.0) / 4.0).toInt().coerceIn(1, 40)
        val est = 17 + 4 * v
        add(est)
        if (abs(avg - est) > 1.0) add(if (avg < est) est - 4 else est + 4)
    }
    add(fallbackDim)
    return out.toIntArray()
}

private fun qcFoldBuildTransform(g: QCFoldGeom, set: QCFinderPatternSet, dim: Int): QCTransform? {
    val uTL = qcFoldUnfoldPoint(g, set.tl.center)
    val uTR = qcFoldUnfoldPoint(g, set.tr.center)
    val uBL = qcFoldUnfoldPoint(g, set.bl.center)
    val uBR = qcPointAdd(qcPointSub(uTR, uTL), uBL)
    return qcMakeFinderTransform(dim, uTL, uTR, uBR, uBL, false)
}

private fun qcFoldScoreTransform(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    g: QCFoldGeom, h: QCTransform, dim: Int, timingOnly: Boolean
): Double {
    var hits = 0
    var total = 0
    val bit = BooleanArray(1)
    for (c in 8..dim - 9) {
        val pt = qcFoldFoldPoint(g, qcTransformProject(h, c + 0.5, 6.5))
        val ok = qcSampleBitFast(gray, bm, integ, pt, bit)
        val expect = (c and 1) == 0
        if (ok && bit[0] == expect) hits++
        total++
    }
    for (r in 8..dim - 9) {
        val pt = qcFoldFoldPoint(g, qcTransformProject(h, 6.5, r + 0.5))
        val ok = qcSampleBitFast(gray, bm, integ, pt, bit)
        val expect = (r and 1) == 0
        if (ok && bit[0] == expect) hits++
        total++
    }
    if (!timingOnly) {
        val centers = qcAlignmentPatternCenters((dim - 17) / 4)
        if (centers.isNotEmpty()) {
            var used = 0
            for (rj in centers.indices) {
                for (ci in centers.indices) {
                    if (used >= 8) break
                    if ((rj == 0 && ci == 0) || (rj == 0 && ci == centers.size - 1) ||
                        (rj == centers.size - 1 && ci == 0)
                    ) continue
                    used++
                    val cu = centers[ci] + 0.5
                    val cv = centers[rj] + 0.5
                    for (dy in -2..2) for (dx in -2..2) {
                        val pt = qcFoldFoldPoint(g, qcTransformProject(h, cu + dx, cv + dy))
                        val ok = qcSampleBitFast(gray, bm, integ, pt, bit)
                        val expect = (abs(dx) == 2 || abs(dy) == 2 || (dx == 0 && dy == 0))
                        if (ok && bit[0] == expect) hits++
                        total++
                    }
                }
            }
        }
    }
    return if (total <= 0) 0.0 else hits.toDouble() / total
}

private fun qcFoldEvaluateFixedDim(
    g: QCFoldGeom, set: QCFinderPatternSet, gray: QCGrayImage?, bm: QCBitMatrix?,
    integ: QCIntegralImage?, dim: Int, timingOnly: Boolean
): Double {
    val h = qcFoldBuildTransform(g, set, dim) ?: return 0.0
    return qcFoldScoreTransform(gray, bm, integ, g, h, dim, timingOnly)
}

private fun qcFoldEvaluateCandidate(
    g: QCFoldGeom, set: QCFinderPatternSet, gray: QCGrayImage?, bm: QCBitMatrix?,
    integ: QCIntegralImage?, fallbackDim: Int, fullScore: Boolean
): Pair<Double, Int> {
    var dims = qcFoldCandidateDims(g, set, fallbackDim)
    if (dims.isEmpty()) dims = intArrayOf(fallbackDim)
    var use = dims.size
    if (!fullScore) use = 1 else if (use > 2) use = 2
    var best = 0.0
    var bestDim = 0
    for (i in 0 until use) {
        val sc = qcFoldEvaluateFixedDim(g, set, gray, bm, integ, dims[i], !fullScore)
        if (sc > best) { best = sc; bestDim = dims[i] }
    }
    return best to bestDim
}

private fun qcFoldInsertCandidate(list: MutableList<QCFoldCandidate>, maxCount: Int, cand: QCFoldCandidate) {
    if (cand.score <= 0.0) return
    var pos = list.size
    if (pos >= maxCount) {
        if (cand.score <= list[maxCount - 1].score) return
        pos = maxCount - 1
        list.removeAt(maxCount - 1)
    }
    list.add(pos, cand)
    while (pos > 0 && list[pos - 1].score < cand.score) {
        val tmp = list[pos - 1]
        list[pos - 1] = list[pos]
        list[pos] = tmp
        pos--
    }
}

/**
 * Tier 4 折叠 / 折痕分段压缩采样：搜索折痕位置、压缩尺度与被压缩侧，
 * 展开定位图案后重拟合单应，按时序/对齐图案得分筛选后尝试解码。
 */
fun qcSampleFoldedPiecewise(
    gray: QCGrayImage?, bm: QCBitMatrix?, integ: QCIntegralImage?,
    set: QCFinderPatternSet, dim: Int, outQuad: QCQuad?
): QCQRDecoded? {
    if (bm == null || dim < 21 || dim > 177) return null

    val tGrid = doubleArrayOf(0.20, 0.35, 0.50, 0.65, 0.80)
    val kGrid = doubleArrayOf(0.55, 0.70, 0.83, 0.92)
    val top = mutableListOf<QCFoldCandidate>()
    val maxTop = 8

    // 粗搜索：两种折痕方向族 × 5×5 边交点网格 × 4 档压缩尺度 × 2 个压缩侧。
    for (family in 0..1) {
        for (i in 0..4) {
            for (j in 0..4) {
                for (ki in 0..3) {
                    var side = -1
                    while (side <= 1) {
                        val g = qcFoldMakeGeom(set, family, tGrid[i], tGrid[j], side, kGrid[ki])
                        val (sc, candDim) = qcFoldEvaluateCandidate(g, set, gray, bm, integ, dim, true)
                        if (sc >= 0.72 && candDim >= 21) {
                            qcFoldInsertCandidate(top, maxTop,
                                QCFoldCandidate(family, tGrid[i], tGrid[j], kGrid[ki], side, candDim, sc))
                        }
                        side += 2
                    }
                }
            }
        }
    }
    if (top.isEmpty()) return null

    // 局部精修：对折痕位置与压缩尺度做坐标下降。
    for (ci in top.indices) {
        var c = top[ci]
        var best = c.score
        for (round in 0..3) {
            val stepT = 0.075 * 0.5.pow(round)
            val stepK = 0.09 * 0.5.pow(round)
            var improved = true
            var guard = 0
            while (improved && guard < 4) {
                improved = false
                guard++
                val triesT1 = doubleArrayOf(c.t1 + stepT, c.t1 - stepT, c.t1, c.t1, c.t1, c.t1)
                val triesT2 = doubleArrayOf(c.t2, c.t2, c.t2 + stepT, c.t2 - stepT, c.t2, c.t2)
                val ks = doubleArrayOf(c.k, c.k, c.k, c.k, c.k + stepK, c.k - stepK)
                for (ti in 0..5) {
                    val nt1 = triesT1[ti]; val nt2 = triesT2[ti]; val nk = ks[ti]
                    if (nt1 < 0.06 || nt1 > 0.94 || nt2 < 0.06 || nt2 > 0.94) continue
                    if (nk < 0.35 || nk > 0.97) continue
                    val g = qcFoldMakeGeom(set, c.family, nt1, nt2, c.side, nk)
                    val sc = qcFoldEvaluateFixedDim(g, set, gray, bm, integ, c.dim, false)
                    if (sc > best + 1e-6) {
                        best = sc
                        c = c.copy(t1 = nt1, t2 = nt2, k = nk, score = sc)
                        improved = true
                        break
                    }
                }
            }
        }
        top[ci] = c
    }
    top.sortByDescending { it.score }

    // 依次尝试解码；优先基础单应，失败后再用 BR 对齐图案修正透视。
    val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
    for (ci in 0 until min(top.size, 3)) {
        val c = top[ci]
        if (c.score < 0.88 || c.dim < 21) continue
        if (ci > 0 && c.score < top[0].score - 0.10) break
        val g = qcFoldMakeGeom(set, c.family, c.t1, c.t2, c.side, c.k)
        val hBase = qcFoldBuildTransform(g, set, c.dim) ?: continue
        val proj: QCProjection = { u, v -> qcFoldFoldPoint(g, qcTransformProject(hBase, u, v)) }
        val quad = QCQuad.zero()
        val res = qcSampleAndDecode(gray, bm, integ, c.dim, proj, quad)
        if (res != null) {
            qcAssignQuad(outQuad, quad)
            return res
        }
        if (c.dim > 21) {
            val uTL = qcFoldUnfoldPoint(g, set.tl.center)
            val uTR = qcFoldUnfoldPoint(g, set.tr.center)
            val uBL = qcFoldUnfoldPoint(g, set.bl.center)
            val estA = proj(c.dim - 6.5, c.dim - 6.5)
            val brA = qcLocateAlignmentPatternImpl(bm, gray, avgMS, estA, avgMS * 4.0)
            if (brA != null) {
                val uAlign = qcFoldUnfoldPoint(g, brA)
                val hA = qcMakeAlignTransform(c.dim, uTL, uTR, uAlign, uBL)
                if (hA != null) {
                    val quadA = QCQuad.zero()
                    val resA = qcSampleAndDecode(gray, bm, integ, c.dim, { u, v ->
                        qcFoldFoldPoint(g, qcTransformProject(hA, u, v))
                    }, quadA)
                    if (resA != null) {
                        qcAssignQuad(outQuad, quadA)
                        return resA
                    }
                }
            }
        }
    }
    return null
}
/*
 * QCGeomCurve.kt
 * QcoreScanKit-Kotlin
 *
 * 曲面 / 形变映射：分片单应网格、Coons 曲面片、Brown-Conrady 径向畸变、
 * 柱面展开、二维正弦波位移。等价移植自 iOS Core/Geom/QCGeomCurve.h/.m。
 */
package com.qcorescankit.core.geom

import kotlin.math.*

private fun samplePolyline(poly: Array<QCPoint>, param: Double): QCPoint {
    val n = poly.size
    if (n == 0) return qcPointZero()
    if (n == 1) return QCPoint(poly[0])
    val f = param * (n - 1)
    val idx = floor(f).toInt().coerceIn(0, n - 2)
    val frac = f - idx
    val p0 = poly[idx]; val p1 = poly[idx + 1]
    return QCPoint(p0.x + (p1.x - p0.x) * frac, p0.y + (p1.y - p0.y) * frac)
}

private fun blendCorner(
    a: Array<QCPoint>, endA: Boolean, b: Array<QCPoint>, endB: Boolean
): QCPoint {
    val okA = a.isNotEmpty()
    val okB = b.isNotEmpty()
    val pa = if (okA) (if (endA) a.last() else a.first()) else qcPointZero()
    val pb = if (okB) (if (endB) b.last() else b.first()) else qcPointZero()
    return when {
        okA && okB -> qcPointMidpoint(pa, pb)
        okA -> pa
        okB -> pb
        else -> qcPointZero()
    }
}

/** 对齐图案点阵上的分片单应 / 双线性插值网格。 */
class QCBilinearTileGrid(
    moduleCoords: IntArray,
    imagePts: Array<QCPoint>,
    valid: BooleanArray? = null,
    private val fallback: QCTransform = QCTransform.zero()
) {
    private val m = moduleCoords.size
    private val apM = moduleCoords.copyOf()
    private val apP = imagePts.copyOf()
    private val valid = valid?.copyOf()
    private val fallbackOK = qcTransformIsValid(fallback)
    private class TileEntry {
        var hUV: QCTransform? = null
        var p00 = qcPointZero(); var p10 = qcPointZero()
        var p01 = qcPointZero(); var p11 = qcPointZero()
        var u0 = 0.0; var v0 = 0.0
        var invDu = 0.0; var invDv = 0.0
        var useH = false
        var ok = false
    }
    private var gridDim = 0
    private var tiles: Array<TileEntry> = emptyArray()
    private var tileLUT: IntArray? = null

    init { buildCache() }

    private fun findTileIndex(coords: IntArray, m: Int, value: Double): Int {
        var ix = 0
        while (ix + 1 < m - 1 && value >= coords[ix + 1].toDouble()) ix++
        return ix
    }

    private fun nodePoint(row: Int, col: Int): Pair<QCPoint, Boolean> {
        val inRange = row in 0 until m && col in 0 until m
        val hasValid = valid == null || (inRange && valid[row * m + col])
        if (hasValid && inRange) return Pair(apP[row * m + col], true)
        if (fallbackOK && inRange) return Pair(qcTransformProject(fallback, apM[col].toDouble(), apM[row].toDouble()), true)
        return Pair(qcPointZero(), false)
    }

    private fun buildCache() {
        if (m < 2 || apP.size < m * m) return
        gridDim = m - 1
        tiles = Array(gridDim * gridDim) { TileEntry() }
        for (iy in 0 until gridDim) {
            val v0 = apM[iy].toDouble()
            val v1 = apM[iy + 1].toDouble()
            val dv = v1 - v0
            for (ix in 0 until gridDim) {
                val u0 = apM[ix].toDouble()
                val u1 = apM[ix + 1].toDouble()
                val du = u1 - u0
                if (abs(du) < 1e-12 || abs(dv) < 1e-12) continue
                val (p00, ok00) = nodePoint(iy, ix)
                val (p10, ok10) = nodePoint(iy, ix + 1)
                val (p11, ok11) = nodePoint(iy + 1, ix + 1)
                val (p01, ok01) = nodePoint(iy + 1, ix)
                if (!ok00 || !ok10 || !ok11 || !ok01) continue
                val e = tiles[iy * gridDim + ix]
                e.p00 = p00; e.p10 = p10; e.p11 = p11; e.p01 = p01
                e.u0 = u0; e.v0 = v0
                e.invDu = 1.0 / du; e.invDv = 1.0 / dv
                e.ok = true
                val tileH = qcTransformSquareToQuadrilateral(p00, p10, p11, p01)
                if (qcTransformIsValid(tileH)) {
                    val aff = QCTransform(doubleArrayOf(e.invDu, 0.0, -u0 * e.invDu, 0.0, e.invDv, -v0 * e.invDv, 0.0, 0.0, 1.0))
                    e.hUV = qcTransformMul(tileH, aff)
                    e.useH = true
                }
            }
        }
        if (apM[0] >= 0 && gridDim <= 255) {
            val maxCoord = apM[m - 2]
            if (maxCoord in 0..4096) {
                tileLUT = IntArray(maxCoord + 1) { c -> findTileIndex(apM, m, c.toDouble()) }
            }
        }
    }

    private fun projectUncached(u: Double, v: Double): QCPoint {
        if (m < 2 || apP.size < m * m) {
            return if (fallbackOK) qcTransformProject(fallback, u, v) else qcPointZero()
        }
        val ix = findTileIndex(apM, m, u)
        val iy = findTileIndex(apM, m, v)
        val (p00, ok00) = nodePoint(iy, ix)
        val (p10, ok10) = nodePoint(iy, ix + 1)
        val (p11, ok11) = nodePoint(iy + 1, ix + 1)
        val (p01, ok01) = nodePoint(iy + 1, ix)
        if (!ok00 || !ok10 || !ok11 || !ok01) {
            return if (fallbackOK) qcTransformProject(fallback, u, v) else qcPointZero()
        }
        val u0 = apM[ix].toDouble(); val u1 = apM[ix + 1].toDouble()
        val v0 = apM[iy].toDouble(); val v1 = apM[iy + 1].toDouble()
        val du = u1 - u0; val dv = v1 - v0
        if (abs(du) < 1e-12 || abs(dv) < 1e-12) {
            return if (fallbackOK) qcTransformProject(fallback, u, v) else qcPointZero()
        }
        val s = (u - u0) / du
        val t = (v - v0) / dv
        val tileH = qcTransformSquareToQuadrilateral(p00, p10, p11, p01)
        if (qcTransformIsValid(tileH) && abs(tileH.h[6] * s + tileH.h[7] * t + tileH.h[8]) > 1e-6) {
            return qcTransformProject(tileH, s, t)
        }
        val top = qcPointAdd(qcPointMul(p00, 1 - s), qcPointMul(p10, s))
        val bot = qcPointAdd(qcPointMul(p01, 1 - s), qcPointMul(p11, s))
        return qcPointAdd(qcPointMul(top, 1 - t), qcPointMul(bot, t))
    }

    fun project(u: Double, v: Double): QCPoint {
        if (gridDim <= 0) return projectUncached(u, v)
        val lut = tileLUT
        val ix: Int
        val iy: Int
        if (lut != null && lut.isNotEmpty()) {
            val iu = u.toInt()
            val iv = v.toInt()
            ix = if (u < 0) 0 else if (iu >= lut.size) gridDim - 1 else lut[iu]
            iy = if (v < 0) 0 else if (iv >= lut.size) gridDim - 1 else lut[iv]
        } else {
            ix = findTileIndex(apM, m, u)
            iy = findTileIndex(apM, m, v)
        }
        val e = tiles[iy * gridDim + ix]
        if (!e.ok) return if (fallbackOK) qcTransformProject(fallback, u, v) else qcPointZero()
        e.hUV?.let { h ->
            val den = h.h[6] * u + h.h[7] * v + h.h[8]
            if (abs(den) > 1e-6) {
                val invDen = 1.0 / den
                return QCPoint((h.h[0] * u + h.h[1] * v + h.h[2]) * invDen,
                    (h.h[3] * u + h.h[4] * v + h.h[5]) * invDen)
            }
        }
        val s = (u - e.u0) * e.invDu
        val tv = (v - e.v0) * e.invDv
        val topX = e.p00.x + (e.p10.x - e.p00.x) * s
        val topY = e.p00.y + (e.p10.y - e.p00.y) * s
        val botX = e.p01.x + (e.p11.x - e.p01.x) * s
        val botY = e.p01.y + (e.p11.y - e.p01.y) * s
        return QCPoint(topX + (botX - topX) * tv, topY + (botY - topY) * tv)
    }
}

/** 将 [0,dim] x [0,dim] 模块坐标经 4 条边界折线的双线性 Coons 插值映射到曲面四边形。 */
class QCCoonsPatchGrid(
    dim: Int,
    top: Array<QCPoint>, bottom: Array<QCPoint>,
    left: Array<QCPoint>, right: Array<QCPoint>
) {
    private val dim: Int
    private val invDim: Double
    private val lutScale: Double
    private val lutMax: Int
    private lateinit var topLUT: Array<QCPoint>
    private lateinit var botLUT: Array<QCPoint>
    private lateinit var leftLUT: Array<QCPoint>
    private lateinit var rightLUT: Array<QCPoint>
    private val c00 = blendCorner(top, false, left, false)
    private val c10 = blendCorner(top, true, right, false)
    private val c11 = blendCorner(bottom, true, right, true)
    private val c01 = blendCorner(bottom, false, left, true)

    init {
        this.dim = dim
        invDim = if (dim > 0) 1.0 / dim else 0.0
        val lutSteps = minOf(2 * dim, 1024)
        lutMax = lutSteps - 1
        lutScale = lutSteps * invDim
        topLUT = Array(lutSteps + 1) { samplePolyline(top, it.toDouble() / lutSteps) }
        botLUT = Array(lutSteps + 1) { samplePolyline(bottom, it.toDouble() / lutSteps) }
        leftLUT = Array(lutSteps + 1) { samplePolyline(left, it.toDouble() / lutSteps) }
        rightLUT = Array(lutSteps + 1) { samplePolyline(right, it.toDouble() / lutSteps) }
    }

    fun project(u: Double, v: Double): QCPoint {
        if (dim <= 0) return qcPointZero()
        val s = u * invDim
        val t = v * invDim
        val fu = u * lutScale
        val idxU = if (fu < 0) 0 else min(fu.toInt(), lutMax)
        val fracU = fu - idxU
        val fv = v * lutScale
        val idxV = if (fv < 0) 0 else min(fv.toInt(), lutMax)
        val fracV = fv - idxV
        val t0 = topLUT[idxU]; val t1 = topLUT[idxU + 1]
        val topX = t0.x + (t1.x - t0.x) * fracU
        val topY = t0.y + (t1.y - t0.y) * fracU
        val b0 = botLUT[idxU]; val b1 = botLUT[idxU + 1]
        val botX = b0.x + (b1.x - b0.x) * fracU
        val botY = b0.y + (b1.y - b0.y) * fracU
        val l0 = leftLUT[idxV]; val l1 = leftLUT[idxV + 1]
        val leftX = l0.x + (l1.x - l0.x) * fracV
        val leftY = l0.y + (l1.y - l0.y) * fracV
        val r0 = rightLUT[idxV]; val r1 = rightLUT[idxV + 1]
        val rightX = r0.x + (r1.x - r0.x) * fracV
        val rightY = r0.y + (r1.y - r0.y) * fracV
        val omS = 1.0 - s; val omT = 1.0 - t
        val bilX = c00.x * omS * omT + c10.x * s * omT + c01.x * omS * t + c11.x * s * t
        val bilY = c00.y * omS * omT + c10.y * s * omT + c01.y * omS * t + c11.y * s * t
        return QCPoint(topX * omT + botX * t + leftX * omS + rightX * s - bilX,
            topY * omT + botY * t + leftY * omS + rightY * s - bilY)
    }
}

/** Brown-Conrady 两项径向畸变模型（k1、k2），正向映射与 Newton-Raphson 反演。 */
class QCRadialTransform(
    private val cx: Double, private val cy: Double,
    private val normW: Double, private val normH: Double,
    private val k1: Double, private val k2: Double
) {
    private val invNormW: Double = if (normW != 0.0) 1.0 / normW else 0.0
    private val invNormH: Double = if (normH != 0.0) 1.0 / normH else 0.0
    private val k1Mul3 = 3.0 * k1
    private val k2Mul5 = 5.0 * k2

    fun forward(p: QCPoint): QCPoint {
        if (invNormW == 0.0 || invNormH == 0.0) return QCPoint(p)
        val xn = (p.x - cx) * invNormW
        val yn = (p.y - cy) * invNormH
        val r2 = xn * xn + yn * yn
        val factor = 1.0 + r2 * (k1 + k2 * r2)
        return QCPoint(cx + normW * xn * factor, cy + normH * yn * factor)
    }

    fun inverse(src: QCPoint): QCPoint {
        if (invNormW == 0.0 || invNormH == 0.0) return QCPoint(src)
        val xd = (src.x - cx) * invNormW
        val yd = (src.y - cy) * invNormH
        val rdSq = xd * xd + yd * yd
        if (rdSq < 1e-24) return QCPoint(src)
        val rd = sqrt(rdSq)
        var r = rd
        for (i in 0 until 8) {
            val r2 = r * r
            val f = r * (1.0 + r2 * (k1 + k2 * r2)) - rd
            val df = 1.0 + r2 * (k1Mul3 + k2Mul5 * r2)
            if (abs(df) < 1e-12) break
            val delta = f / df
            r -= delta
            if (r < 0.0) r = 0.0
            if (abs(delta) < 1e-12) break
        }
        val scale = r / rd
        return QCPoint(cx + normW * xd * scale, cy + normH * yd * scale)
    }
}

/** 柱面展开模型：中心 (cx, cy)、半径 radius、面内轴旋转 tiltX、竖直俯仰 tiltY。 */
class QCCylindricalTransform(
    private val cx: Double, private val cy: Double,
    private val radius: Double, private val tiltX: Double, private val tiltY: Double
) {
    private val invRadius = if (radius > 0.0) 1.0 / radius else 0.0
    private val rTiltY = radius * tiltY
    private val hasTiltX = tiltX != 0.0
    private val sinTiltX = if (hasTiltX) sin(tiltX) else 0.0
    private val cosTiltX = if (hasTiltX) cos(tiltX) else 1.0

    fun forward(p: QCPoint): QCPoint {
        if (radius <= 0.0) return QCPoint(p)
        val theta = (p.x - cx) * invRadius
        val sinT = sin(theta)
        val cosT = cos(theta)
        var ux = radius * sinT
        var uy = (p.y - cy) * cosT + rTiltY * (1.0 - cosT)
        if (hasTiltX) {
            val rx = ux * cosTiltX - uy * sinTiltX
            val ry = ux * sinTiltX + uy * cosTiltX
            ux = rx; uy = ry
        }
        return QCPoint(cx + ux, cy + uy)
    }

    fun inverse(p: QCPoint): QCPoint? {
        if (radius <= 0.0) return null
        var ux = p.x - cx
        var uy = p.y - cy
        if (hasTiltX) {
            val rx = ux * cosTiltX + uy * sinTiltX
            val ry = -ux * sinTiltX + uy * cosTiltX
            ux = rx; uy = ry
        }
        val arg = ux * invRadius
        if (abs(arg) >= 0.999) return null
        val theta = asin(arg)
        val cosT = sqrt(1.0 - arg * arg)
        return QCPoint(cx + radius * theta, cy + (uy - rTiltY * (1.0 - cosT)) / cosT)
    }
}

/** 二维正弦波位移模型。 */
class QCWaveTransform(
    private val ampX: Double, private val freqX: Double, private val phaseX: Double,
    private val ampY: Double, private val freqY: Double, private val phaseY: Double
) {
    fun forward(p: QCPoint) = QCPoint(
        p.x + ampX * sin(freqX * p.y + phaseX),
        p.y + ampY * sin(freqY * p.x + phaseY)
    )

    fun inverse(p: QCPoint): QCPoint {
        if (ampX == 0.0 && ampY == 0.0) return QCPoint(p)
        if (ampY == 0.0) return QCPoint(p.x - ampX * sin(freqX * p.y + phaseX), p.y)
        if (ampX == 0.0) return QCPoint(p.x, p.y - ampY * sin(freqY * p.x + phaseY))
        var x = p.x; var y = p.y
        for (i in 0 until 32) {
            val nx = p.x - ampX * sin(freqX * y + phaseX)
            val ny = p.y - ampY * sin(freqY * nx + phaseY)
            val done = abs(nx - x) < 1e-10 && abs(ny - y) < 1e-10
            x = nx; y = ny
            if (done) break
        }
        return QCPoint(x, y)
    }
}

/*
 * QCDetector.kt
 * QcoreScanKit-Kotlin
 *
 * QR 码定位与采样：定位图案（Finder）扫描与验证、候选分组、三定位图案几何估算、
 * 透视单应采样、多二值化分级恢复与多码去重。
 * 等价移植自 iOS Core/Detector/QCDetector.h/.m 与 QCFinder/QCSamplerCommon 的核心算法链路。
 */
package com.qcorescankit.core.detector

import com.qcorescankit.core.decoder.*
import com.qcorescankit.core.geom.*
import com.qcorescankit.core.imageproc.*
import kotlin.math.*

/** 识别强度档位：实时视频 Fast / 默认 Balanced / 静态图片 Deep。 */
enum class QCDetectorEffort(val value: Int) {
    FAST(0), BALANCED(1), DEEP(2);

    companion object {
        fun from(value: Int): QCDetectorEffort = entries.getOrElse(value) { BALANCED }
    }
}

/**
 * 检测与解码选项。
 * @param multi 是否尝试解码多个二维码。
 * @param pureBarcode 纯条码模式（输入仅含 QR，无静区）。
 * @param maxResults 大于 0 时限制返回结果数，0 表示不限制。
 * @param returnUnreadableDetections 是否返回检测到但无法解码的结果。
 * @param effort 识别强度，默认 Balanced。
 * @param timeBudgetMs 时间预算（毫秒），<= 0 表示不限制。
 */
data class QCDetectorOptions(
    val multi: Boolean = false,
    val pureBarcode: Boolean = false,
    val maxResults: Int = 0,
    val returnUnreadableDetections: Boolean = false,
    val effort: QCDetectorEffort = QCDetectorEffort.BALANCED,
    val timeBudgetMs: Double = 0.0
) {
    companion object {
        /** 返回仅 multi = true 的默认选项（对应 Go DefaultOptions）。 */
        fun defaultOptions() = QCDetectorOptions(multi = true)
    }
}

/** 同心圆定位图案：亚像素中心、7x7 跨距、模块尺寸、外角与匹配置信度。 */
data class QCConcentricPattern(
    val center: QCPoint,
    val size: Double,
    val moduleSize: Double,
    val corners: Array<QCPoint>? = null,
    val score: Double = 0.0
)

/** 单码检测与解码结果，与 iOS QCDetectorResult / QCQRResult 字段一一对应。 */
data class QCDetectorResult(
    val text: String = "",
    val rawBytes: ByteArray? = null,
    val quad: QCQuad = QCQuad.zero(),
    val version: Int = 0,
    val ecLevel: String = "",
    val orientation: Double = 0.0,
    val decoded: Boolean = false
) {
    /** 返回 points[index]（0=TL,1=TR,2=BR,3=BL）的二维点。 */
    fun pointAtIndex(index: Int): QCPoint = quad.p[index.coerceIn(0, 3)]

    /** 转为与 Go encoding/json 字段名一致的字典。 */
    fun jsonDictionary(): Map<String, Any> = buildMap {
        put("text", text)
        if (rawBytes != null && rawBytes.isNotEmpty()) put("raw_bytes", android.util.Base64.encodeToString(rawBytes, android.util.Base64.NO_WRAP))
        put("points", quad.p.map { listOf(it.x, it.y) })
        if (version != 0) put("version", version)
        if (ecLevel.isNotEmpty()) put("ec_level", ecLevel)
        put("orientation", orientation)
        put("decoded", decoded)
    }
}

/**
 * 从定位候选生成合法二维码定位三元组（TL / TR / BL），按几何评分降序。
 * relaxed=true 时放宽尺寸比例、腿长比例与夹角阈值（对应 iOS QCGroupGenerateSets relaxed）。
 */
private fun generateFinderSets(
    patterns: List<QCConcentricPattern>,
    relaxed: Boolean = false,
    expired: () -> Boolean = { false }
): List<QCFinderPatternSet> {
    val out = mutableListOf<Pair<QCFinderPatternSet, Double>>()
    val sorted = patterns.sortedWith(
        compareByDescending<QCConcentricPattern> { it.score * 0.6 + it.size / 100.0 }
            .thenByDescending { it.size }
    )
    val limit = minOf(sorted.size, 260)
    val legRatioMax = if (relaxed) 3.5 else 2.0
    val cosMax = if (relaxed) 0.70 else 0.50
    val sizeRatioMax = if (relaxed) 3.5 else 2.2

    var visitCount = 0
    for (i in 0 until limit - 2) for (j in i + 1 until limit - 1) for (k in j + 1 until limit) {
        if ((++visitCount and 0x3FF) == 0 && expired()) return qcSortSets(out)
        val triple = listOf(sorted[i], sorted[j], sorted[k])
        if (triple.any { it.moduleSize <= 0.0 }) continue
        val maxSize = triple.maxOf { it.size }
        val minSize = triple.minOf { it.size }
        if (minSize <= 0.0 || maxSize / minSize > sizeRatioMax) continue
        val maxDist = 270.0 * triple[0].moduleSize
        if (triple.drop(1).any { qcPointDist(triple[0].center, it.center) > maxDist }) continue

        // 穷举三个顶点作为 TL 的可能，避免依赖排序假设导致误判或越界
        for (tlIdx in 0..2) {
            val tl = triple[tlIdx]
            val c1 = triple[(tlIdx + 1) % 3]
            val c2 = triple[(tlIdx + 2) % 3]
            val d1Sq = qcPointDistSq(tl.center, c1.center)
            val d2Sq = qcPointDistSq(tl.center, c2.center)
            if (d1Sq < 25.0 || d2Sq < 25.0) continue
            val d1 = sqrt(d1Sq)
            val d2 = sqrt(d2Sq)
            val comp1 = sqrt(d1Sq * c1.size / tl.size)
            val comp2 = sqrt(d2Sq * c2.size / tl.size)
            val legRatio = maxOf(comp1, comp2) / minOf(comp1, comp2)
            if (legRatio > legRatioMax) continue

            val v1x = c1.center.x - tl.center.x
            val v1y = c1.center.y - tl.center.y
            val v2x = c2.center.x - tl.center.x
            val v2y = c2.center.y - tl.center.y
            val cosTheta = (v1x * v2x + v1y * v2y) / (d1 * d2)
            if (abs(cosTheta) > cosMax) continue

            val ms1 = sqrt(tl.moduleSize * c1.moduleSize)
            val ms2 = sqrt(tl.moduleSize * c2.moduleSize)
            val estDim1 = d1 / ms1 + 7.0
            val estDim2 = d2 / ms2 + 7.0
            val hypMods = qcPointDist(c1.center, c2.center) / sqrt(c1.moduleSize * c2.moduleSize)
            if (estDim1 < 18.0 || estDim1 > 265.0 || estDim2 < 18.0 || estDim2 > 265.0) continue
            if (hypMods < 18.0 || hypMods > 265.0) continue

            // 图像坐标系 y 向下，cross > 0 表示 c1 在 TR、c2 在 BL
            val cross = v1x * v2y - v1y * v2x
            if (abs(cross) < 1e-3) continue
            val (tr, bl) = if (cross > 0) c1 to c2 else c2 to c1
            val angleScore = 1.0 - abs(cosTheta)
            val ratioScore = 1.0 / legRatio
            val dimScore = maxOf(0.0, 1.0 - abs(estDim1 - estDim2) / maxOf(estDim1, estDim2) * 2.0)
            val score = (tl.score + tr.score + bl.score) / 3.0 * 0.40 +
                angleScore * 0.25 + ratioScore * 0.20 + dimScore * 0.15
            out.add(QCFinderPatternSet(tl, tr, bl, score) to score)
        }
    }
    return qcSortSets(out)
}

private fun qcSortSets(out: List<Pair<QCFinderPatternSet, Double>>): List<QCFinderPatternSet> =
    out.sortedByDescending { it.second }.map { it.first }

/** 根据二值矩阵与采样坐标生成 dim×dim 模块矩阵。 */
private fun sampleMatrix(
    bm: QCBitMatrix,
    transform: QCTransform,
    dim: Int
): BooleanArray {
    val modules = BooleanArray(dim * dim)
    val offset = 0.5
    for (r in 0 until dim) {
        for (c in 0 until dim) {
            val p = qcTransformProject(transform, c.toDouble() + offset, r.toDouble() + offset)
            val x = round(p.x).toInt()
            val y = round(p.y).toInt()
            modules[r * dim + c] = bm.get(x, y)
        }
    }
    return modules
}

/** 对 dim×dim 模块矩阵执行水平镜像与顺时针 90 度旋转（rot = 0..3）。 */
private fun transformMatrix(src: BooleanArray, dim: Int, mirror: Boolean, rot: Int): BooleanArray {
    var cur = src
    if (mirror) {
        val m = BooleanArray(dim * dim)
        for (r in 0 until dim) for (c in 0 until dim) m[r * dim + (dim - 1 - c)] = cur[r * dim + c]
        cur = m
    }
    repeat(rot) {
        val m = BooleanArray(dim * dim)
        for (r in 0 until dim) for (c in 0 until dim) m[c * dim + (dim - 1 - r)] = cur[r * dim + c]
        cur = m
    }
    return cur
}

/** 尝试对候选模块矩阵解码（含 8 种旋转/镜像变体与 dim 微调）。 */
private fun decodeCandidateMatrix(bm: QCBitMatrix, set: QCFinderPatternSet): QCQRDecoded? {
    val tl = set.tl.center
    val tr = set.tr.center
    val bl = set.bl.center
    val ms = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
    val dTR = qcPointDist(tl, tr)
    val dBL = qcPointDist(tl, bl)
    val dimEst = 7.0 + (dTR + dBL) / (2.0 * ms)
    // QR 尺寸只能为 17 + 4k（21..177），先对齐到最近合法尺寸再展开 ±4 步进候选
    val dimBase = (17 + 4 * round((dimEst - 17.0) / 4.0).toInt()).coerceIn(21, 177)
    val dims = linkedSetOf<Int>()
    for (delta in listOf(0, -4, 4, -8, 8, -12, 12)) {
        val d = dimBase + delta
        if (d >= 21 && d <= 177 && (d - 17) % 4 == 0) dims.add(d)
    }
    // 使用三个定位中心对应模块坐标 (3.5,3.5), (dim-3.5,3.5), (3.5,dim-3.5) 构造仿射变换
    for (dim in dims) {
        val m = dim - 7.0
        val dx1 = (tr.x - tl.x) / m
        val dy1 = (tr.y - tl.y) / m
        val dx2 = (bl.x - tl.x) / m
        val dy2 = (bl.y - tl.y) / m
        val h = QCTransform(doubleArrayOf(
            dx1, dx2, tl.x - 3.5 * dx1 - 3.5 * dx2,
            dy1, dy2, tl.y - 3.5 * dy1 - 3.5 * dy2,
            0.0, 0.0, 1.0
        ))
        val modules = sampleMatrix(bm, h, dim)
        // 正立优先，随后尝试镜像与 90/180/270 度旋转，覆盖任意朝向与镜像码
        for (mirror in listOf(false, true)) {
            for (rot in 0..3) {
                if (mirror && rot > 0) continue
                val variant = if (!mirror && rot == 0) modules else transformMatrix(modules, dim, mirror, rot)
                qcDecodeQRMatrix(variant)?.let { return it }
            }
        }
        for (rot in 1..3) {
            qcDecodeQRMatrix(transformMatrix(modules, dim, true, rot))?.let { return it }
        }
    }
    return null
}

/** 单个二值化候选：绑定采样用灰度图（反色候选使用反色灰度）与是否允许外圈开放扫描。 */

private class QCCascadeState(val opts: QCDetectorOptions, val startNs: Long) {
    val results = mutableListOf<QCDetectorResult>()
    val unreadable = mutableListOf<QCDetectorResult>()
    var maxPatFound = 0
    var minMSFound = 1e9
    var maxMSFound = 0.0
    var decodedMinMS = 1e9
    var foldBudget = if (opts.multi) 8 else 4

    fun expired(): Boolean {
        val budget = opts.timeBudgetMs
        return budget > 0.0 && (System.nanoTime() - startNs) / 1_000_000.0 >= budget
    }

    fun done(): Boolean {
        val decoded = results.count { it.decoded }
        if (!opts.multi && decoded > 0) return true
        return opts.maxResults > 0 && decoded >= opts.maxResults
    }
}

private fun qcMapPointToOrig(p: QCPoint, sx: Double, sy: Double, padOffset: Double): QCPoint =
    QCPoint(p.x / sx - padOffset, p.y / sy - padOffset)

private fun qcMapQuadToOrig(q: QCQuad, sx: Double, sy: Double, padOffset: Double): QCQuad =
    QCQuad(Array(4) { qcMapPointToOrig(q.p[it], sx, sy, padOffset) })

private fun qcEstimateFinderSetQuad(set: QCFinderPatternSet): QCQuad {
    val tl = set.tl; val tr = set.tr; val bl = set.bl
    return QCQuad(
        tl.corners?.getOrNull(0) ?: QCPoint(tl.center.x - 3.5 * tl.moduleSize, tl.center.y - 3.5 * tl.moduleSize),
        tr.corners?.getOrNull(1) ?: QCPoint(tr.center.x + 3.5 * tr.moduleSize, tr.center.y - 3.5 * tr.moduleSize),
        QCPoint(tr.center.x + (bl.center.x - tl.center.x), bl.center.y + (tr.center.y - tl.center.y)),
        bl.corners?.getOrNull(3) ?: QCPoint(bl.center.x - 3.5 * bl.moduleSize, bl.center.y + 3.5 * bl.moduleSize)
    )
}

private fun qcQuadOrientationDeg(q: QCQuad): Double {
    val deg = atan2(q.p[1].y - q.p[0].y, q.p[1].x - q.p[0].x) * 180.0 / PI
    return deg
}

private fun qcPointInsideQuad(p: QCPoint, q: QCQuad): Boolean {
    // 凸四边形叉积同号判定。
    var sign = 0
    for (i in 0..3) {
        val a = q.p[i]; val b = q.p[(i + 1) % 4]
        val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
        if (abs(cross) < 1e-9) continue
        val s = if (cross > 0) 1 else -1
        if (sign == 0) sign = s else if (sign != s) return false
    }
    return true
}

private fun qcOverlapsDecoded(q: QCQuad, decoded: List<QCDetectorResult>): Boolean =
    decoded.any { it.decoded && (qcQuadPolygonIoU(it.quad, q) > 0.45 || qcPointInsideQuad(q.p[0], it.quad)) }

private fun qcMergeDecoded(state: QCCascadeState, r: QCDetectorResult) {
    if (state.results.any { it.decoded && qcQuadPolygonIoU(it.quad, r.quad) > 0.45 }) return
    state.results.add(r)
    if (r.version >= 1) {
        val dim = 17 + 4 * r.version
        val q = r.quad
        val perim = qcPointDist(q.p[0], q.p[1]) + qcPointDist(q.p[1], q.p[2]) +
            qcPointDist(q.p[2], q.p[3]) + qcPointDist(q.p[3], q.p[0])
        val ms = (perim * 0.25) / dim
        if (ms > 0 && ms < state.decodedMinMS) state.decodedMinMS = ms
    }
}

private fun qcMakeResult(dec: QCQRDecoded, quad: QCQuad): QCDetectorResult = QCDetectorResult(
    text = dec.text, rawBytes = dec.rawBytes, quad = quad,
    version = dec.version, ecLevel = dec.ecLevel.label,
    orientation = qcQuadOrientationDeg(quad), decoded = true
)

/** 轻量畸变证据：仅依赖定位图案几何与对齐残差，不访问灰度图。 */
private class QCDistortionEvidence(
    val curvature: Double, val perspective: Double, val alignResidual: Double,
    val needLocalMesh: Boolean
)

private fun qcPatternLocalGeometry(p: QCConcentricPattern): Pair<QCPoint, QCPoint>? {
    val c = p.corners ?: return null
    if (c.size != 4) return null
    val edge = Array(4) { qcPointSub(c[(it + 1) % 4], c[it]) }
    val len = DoubleArray(4) { hypot(edge[it].x, edge[it].y) }
    if (len.any { it < 1e-6 }) return null
    val a = qcPointAdd(edge[0], edge[2]); val b = qcPointAdd(edge[1], edge[3])
    if (qcPointLenSq(a) < 1e-12 || qcPointLenSq(b) < 1e-12) return null
    return qcPointNormalize(a) to qcPointNormalize(b)
}

private fun qcAxisOrientationDiff(a1: QCPoint, a2: QCPoint, b1: QCPoint, b2: QCPoint): Double {
    var d = abs(a1.x * b1.x + a1.y * b1.y)
    d = max(d, abs(a1.x * b2.x + a1.y * b2.y))
    d = max(d, abs(a2.x * b1.x + a2.y * b1.y))
    d = max(d, abs(a2.x * b2.x + a2.y * b2.y))
    if (d > 1.0) d = 1.0
    return sqrt(max(0.0, 1.0 - d * d))
}

private fun qcAssessDistortionEvidence(set: QCFinderPatternSet, ctx: QCPlanarContext?): QCDistortionEvidence {
    val avgMS = ((set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0).let { if (it > 0) it else 1.0 }
    val v1 = qcPointSub(set.tr.center, set.tl.center)
    val v2 = qcPointSub(set.bl.center, set.tl.center)
    val l1 = qcPointLen(v1); val l2 = qcPointLen(v2)
    val cosTheta = if (l1 > 1e-6 && l2 > 1e-6) (v1.x * v2.x + v1.y * v2.y) / (l1 * l2) else 0.0
    val legRatio = max(l1, l2) / max(1e-6, min(l1, l2))
    val legRatioScore = min(1.0, max(0.0, legRatio - 1.0) * 0.8)

    val axes = arrayOf(
        qcPatternLocalGeometry(set.tl), qcPatternLocalGeometry(set.tr), qcPatternLocalGeometry(set.bl)
    )
    var rotSum = 0.0; var rotCount = 0
    if (axes[0] != null) {
        if (axes[1] != null) {
            rotSum += qcAxisOrientationDiff(axes[0]!!.first, axes[0]!!.second, axes[1]!!.first, axes[1]!!.second); rotCount++
        }
        if (axes[2] != null) {
            rotSum += qcAxisOrientationDiff(axes[0]!!.first, axes[0]!!.second, axes[2]!!.first, axes[2]!!.second); rotCount++
        }
    }
    val rotAvg = if (rotCount > 0) rotSum / rotCount else 0.0

    var skewSum = 0.0; var skewCount = 0; var aspectMax = 1.0
    for (k in 0 until 3) {
        val c = when (k) { 0 -> set.tl; 1 -> set.tr; else -> set.bl }.corners ?: continue
        if (c.size != 4) continue
        val len = DoubleArray(4) { qcPointDist(c[(it + 1) % 4], c[it]) }
        if (len.any { it < 1e-6 }) continue
        val s = abs(len[0] - len[2]) / (len[0] + len[2]) + abs(len[1] - len[3]) / (len[1] + len[3])
        val sideA = 0.5 * (len[0] + len[2]); val sideB = 0.5 * (len[1] + len[3])
        val aspect = max(sideA, sideB) / max(1e-6, min(sideA, sideB))
        skewSum += min(1.0, s * 1.5); skewCount++; aspectMax = max(aspectMax, aspect)
    }
    val skewAvg = if (skewCount > 0) skewSum / skewCount else 0.0
    val aspectScore = min(1.0, max(0.0, aspectMax - 1.0) * 0.6)

    val sizes = doubleArrayOf(set.tl.moduleSize, set.tr.moduleSize, set.bl.moduleSize)
    val minSize = max(1e-6, sizes.min()); val maxSize = sizes.max()
    val sizeDiffScore = min(1.0, max(0.0, maxSize / minSize - 1.0) * 1.2)

    var alignResidual = 0.0
    if (ctx != null && ctx.brAlignFound && ctx.dim >= 25) {
        val estBR = qcPointAdd(qcPointSub(set.tr.center, set.tl.center), set.bl.center)
        val hFinder = qcMakeFinderTransform(ctx.dim, set.tl.center, set.tr.center, estBR, set.bl.center, false)
        val baseH = ctx.baseH
        if (hFinder != null) {
            val pred = qcTransformProject(hFinder, ctx.dim - 6.5, ctx.dim - 6.5)
            alignResidual = qcPointDist(pred, ctx.brAlign) / avgMS
        } else if (baseH != null && qcTransformIsValid(baseH)) {
            val pred = qcTransformProject(baseH, ctx.dim - 6.5, ctx.dim - 6.5)
            alignResidual = qcPointDist(pred, ctx.brAlign) / avgMS
        }
    }
    val alignScore = min(1.0, max(0.0, alignResidual / 3.0))
    var curvature = 0.65 * min(1.0, rotAvg * 1.6) + 0.35 * alignScore + 0.15 * skewAvg
    var perspective = 0.45 * min(1.0, abs(cosTheta) * 2.0) + 0.35 * legRatioScore +
        0.35 * aspectScore + 0.25 * sizeDiffScore + 0.15 * skewAvg
    if (curvature > 1.0) curvature = 1.0
    if (perspective > 1.0) perspective = 1.0
    return QCDistortionEvidence(curvature, perspective, alignResidual, curvature >= 0.34 || alignResidual >= 0.9)
}

private fun qcCanTryTier(
    state: QCCascadeState, gray: QCGrayImage?, bm: QCBitMatrix, integ: QCIntegralImage?,
    set: QCFinderPatternSet, ctx: QCPlanarContext?, allowTier4: Boolean = false
): Pair<QCDetectorResult, QCQuad>? {
    val opts = state.opts
    val evidence = qcAssessDistortionEvidence(set, ctx)
    val order = mutableListOf(3, 4, 5, 6)
    if (evidence.perspective > evidence.curvature + 0.10 && evidence.perspective >= 0.30) {
        order[0] = 4; order[1] = 3
    } else if (evidence.curvature >= 0.30 || evidence.alignResidual >= 0.9) {
        order[0] = 3; order[1] = 6; order[2] = 4; order[3] = 5
    }
    val maxTier3 = if (opts.multi) 6 else 3
    val maxTPS = if (opts.effort == QCDetectorEffort.FAST) 1 else if (opts.multi) 3 else 2
    var tier3Tried = 0; var tier4Tried = 0; var tpsTried = 0
    val c = ctx ?: return null
    val baseH = c.baseH

    for (tier in order) {
        if (state.expired()) return null
        when (tier) {
            3 -> if (c.dim >= 21 && baseH != null && qcTransformIsValid(baseH) &&
                (c.plausible || set.score >= 0.55) && set.score >= 0.45 && tier3Tried < maxTier3
            ) {
                tier3Tried++
                val q = QCQuad.zero()
                val res = qcSampleCurvedCoons(gray, bm, integ, set, c.dim, baseH, q)
                    ?: qcSampleCurvedDenseCoons(gray, bm, integ, set, c.dim, baseH, q)
                    ?: qcSampleCurvedSmoothPoly(gray, bm, integ, set, c.dim, baseH, q)
                if (res != null) return qcMakeResult(res, q) to q
            }
            4 -> if (allowTier4 && c.dim >= 21 && c.plausible && set.score >= 0.78 && tier4Tried < if (state.results.isNotEmpty()) 1 else 2) {
                tier4Tried++
                val q = QCQuad.zero()
                val res = qcSampleParametricDeform(gray, bm, integ, set, c.dim, baseH ?: QCTransform(), c.brAlignFound, q)
                if (res != null) return qcMakeResult(res, q) to q
            }
            5 -> if (opts.effort != QCDetectorEffort.FAST && c.dim >= 21 && set.score >= 0.72 && state.foldBudget > 0) {
                state.foldBudget--
                val q = QCQuad.zero()
                val res = qcSampleFoldedPiecewise(gray, bm, integ, set, c.dim, q)
                if (res != null) return qcMakeResult(res, q) to q
            }
            6 -> {
                val effortAllowed = opts.effort != QCDetectorEffort.FAST ||
                    evidence.curvature >= 0.50 || evidence.alignResidual >= 1.5
                if (c.dim >= 21 && set.score >= 0.74 && (c.plausible || set.score >= 0.88) &&
                    evidence.needLocalMesh && effortAllowed && tpsTried < maxTPS && !state.expired()
                ) {
                    tpsTried++
                    val q = QCQuad.zero()
                    val res = qcSampleCurvedLocalTPS(gray, bm, integ, set, c.dim, baseH ?: QCTransform(),
                        c.brAlign, c.brAlignFound, q)
                    if (res != null) return qcMakeResult(res, q) to q
                }
            }
        }
    }
    return null
}

/** 处理单个二值矩阵：定位图案扫描、候选三元组、多层级采样与结果合并。 */
private fun qcProcessBitMatrix(
    state: QCCascadeState, gray: QCGrayImage, bm: QCBitMatrix, integ: QCIntegralImage?,
    scaleX: Double, scaleY: Double, padOffset: Double,
    allowRelaxed: Boolean, allowTier4: Boolean, tryHarder: Boolean, openOuter: Boolean = false
) {
    if (state.done() || state.expired()) return
    val patsAll = qcFindFinderPatterns(bm, tryHarder, openOuter)
    if (patsAll.isEmpty()) return
    state.maxPatFound = max(state.maxPatFound, patsAll.size)
    val topCheck = min(6, patsAll.size)
    var minMS = patsAll[0].moduleSize; var maxMS = patsAll[0].moduleSize
    for (i in 1 until topCheck) {
        minMS = min(minMS, patsAll[i].moduleSize); maxMS = max(maxMS, patsAll[i].moduleSize)
    }
    if (scaleX > 0) { minMS /= scaleX; maxMS /= scaleX }
    if (minMS > 0 && minMS < state.minMSFound) state.minMSFound = minMS
    if (maxMS > state.maxMSFound) state.maxMSFound = maxMS

    val pats = patsAll.filter { p ->
        val orig = qcMapPointToOrig(p.center, scaleX, scaleY, padOffset)
        !state.results.any { it.decoded && qcPointInsideQuad(orig, it.quad) }
    }
    if (pats.size < 2) return

    val sets = mutableListOf<QCFinderPatternSet>()
    sets.addAll(generateFinderSets(pats, false, state::expired))
    if (allowRelaxed && (!state.opts.multi || pats.size < 60 || sets.size < pats.size / 3)) {
        for (s in generateFinderSets(pats, true, state::expired)) {
            if (sets.none { qcQuadPolygonIoU(qcEstimateFinderSetQuad(it), qcEstimateFinderSetQuad(s)) > 0.85 }) sets.add(s)
        }
    }
    val maxRunSets = if (state.opts.multi) max(120, min(400, pats.size * 2)) else 64
    val useSets = sets.sortedByDescending { it.score }.take(maxRunSets)

    var unreadableIndex = 0
    for (set in useSets) {
        if (state.expired() || state.done()) break
        if (!state.opts.multi && state.results.any { it.decoded }) break
        val estQuad = qcMapQuadToOrig(qcEstimateFinderSetQuad(set), scaleX, scaleY, padOffset)
        if (qcOverlapsDecoded(estQuad, state.results)) continue

        val ctxHolder = arrayOf<QCPlanarContext?>(null)
        val planarQuad = QCQuad.zero()
        val planarRes = qcSamplePlanar(gray, bm, integ, set, ctxHolder, planarQuad)
        var quad = planarQuad
        var decoded = planarRes
        val ctx = ctxHolder[0]
        if (decoded == null && ctx != null && ctx.dim >= 25 && ctx.baseH != null &&
            qcTransformIsValid(ctx.baseH) && ctx.plausible
        ) {
            val q2 = QCQuad.zero()
            val r2 = qcSampleTiledWithAlign(gray, bm, integ, set, ctx.dim, ctx.baseH,
                ctx.brAlign, ctx.brAlignFound, q2)
            if (r2 != null) { decoded = r2; quad = q2 }
        }
        if (decoded != null) {
            qcMergeDecoded(state, qcMakeResult(decoded, qcMapQuadToOrig(quad, scaleX, scaleY, padOffset)))
            continue
        }

        // Tier 3~6：曲面、局部 TPS、折叠分段与参数化形变（仅 Tier 4 受 allowTier4 控制）。
        val deep = qcCanTryTier(state, gray, bm, integ, set, ctx, allowTier4)
        if (deep != null) {
            val mappedQuad = qcMapQuadToOrig(deep.second, scaleX, scaleY, padOffset)
            qcMergeDecoded(state, deep.first.copy(quad = mappedQuad, orientation = qcQuadOrientationDeg(mappedQuad)))
            continue
        }

        // 原仿射采样兜底：覆盖轻微变形或缺少对齐图案的候选。
        val affineRes = decodeCandidateMatrix(bm, set)
        if (affineRes != null) {
            qcMergeDecoded(state, qcMakeResult(affineRes, qcMapQuadToOrig(estQuad, scaleX, scaleY, padOffset)))
            continue
        }

        if (state.opts.returnUnreadableDetections) {
            val u = QCDetectorResult(quad = estQuad, orientation = qcQuadOrientationDeg(estQuad), decoded = false)
            if (state.unreadable.none { qcQuadPolygonIoU(it.quad, estQuad) > 0.45 } &&
                !qcOverlapsDecoded(estQuad, state.results)
            ) state.unreadable.add(u)
            unreadableIndex++
        }
    }
}

/** 对指定二值矩阵执行一次识别 pass，并更新级联状态。 */
private fun qcTryPass(
    state: QCCascadeState, gray: QCGrayImage, integ: QCIntegralImage?, bm: QCBitMatrix,
    sx: Double, sy: Double, padOffset: Double,
    allowRelaxed: Boolean, allowTier4: Boolean, tryHarder: Boolean
) {
    if (state.done() || state.expired()) return
    qcProcessBitMatrix(state, gray, bm, integ, sx, sy, padOffset, allowRelaxed, allowTier4, tryHarder)
}

/** 四周补白边。 */
private fun qcPadWhiteBorder(g: QCGrayImage, pad: Int): QCGrayImage {
    val nw = g.width + 2 * pad; val nh = g.height + 2 * pad
    val out = QCGrayImage(nw, nh)
    java.util.Arrays.fill(out.pix, 255.toByte())
    for (y in 0 until g.height) {
        System.arraycopy(g.pix, y * g.width, out.pix, (y + pad) * nw + pad, g.width)
    }
    return out
}

/** ROI 结果坐标回转：缩放反算 + 裁剪原点 + 原 padding 补偿。 */
private fun qcRemapROIResult(r: QCDetectorResult, scale: Double, originX: Double, originY: Double, padOffset: Double): QCDetectorResult {
    val out = QCQuad(Array(4) {
        QCPoint(r.quad.p[it].x / scale + originX - padOffset, r.quad.p[it].y / scale + originY - padOffset)
    })
    return r.copy(quad = out, orientation = qcQuadOrientationDeg(out))
}

/** 裁剪并放大指定 ROI 执行识别，成功结果映射回原图后合并。 */
private fun qcDecodeROIRegion(
    state: QCCascadeState, gray: QCGrayImage, x0In: Int, y0In: Int, x1In: Int, y1In: Int,
    scale: Double, padOrig: Int, padOffset: Double, deep: Boolean
): Boolean {
    val x0 = x0In.coerceIn(0, gray.width); val y0 = y0In.coerceIn(0, gray.height)
    val x1 = x1In.coerceIn(0, gray.width); val y1 = y1In.coerceIn(0, gray.height)
    if (x1 - x0 < 12 || y1 - y0 < 12 || state.expired()) return false
    val crop = gray.crop(x0, y0, x1, y1)
    if (crop.isEmpty) return false
    val padded = if (padOrig > 0) qcPadWhiteBorder(crop, padOrig) else crop
    val up = qcUpscaleBicubic(padded, scale)
    if (up.isEmpty) return false
    val sharp = qcUnsharpMask(up, if (deep) 1.4 else 1.2)
    val integ = QCIntegralImage(sharp, sumOnly = true)
    val tmp = QCCascadeState(state.opts.copy(timeBudgetMs = 0.0), System.nanoTime())
    tmp.foldBudget = 2

    val bm = qcHybridBinarizer(sharp, 10)
    qcTryPass(tmp, sharp, integ, bm, 1.0, 1.0, 0.0, true, false, false)
    if (tmp.results.none { it.decoded } && !tmp.done() && !state.expired()) {
        val bm24 = qcHybridBinarizer(sharp, 24)
        qcTryPass(tmp, sharp, integ, bm24, 1.0, 1.0, 0.0, true, false, false)
        if (tmp.results.none { it.decoded } && !tmp.done() && !state.expired()) {
            qcTryPass(tmp, sharp, integ, bm, 1.0, 1.0, 0.0, true, false, true)
        }
    }
    if (tmp.results.none { it.decoded } && deep && !tmp.done() && !state.expired()) {
        val roiWin = (min(sharp.width, sharp.height) / 8).coerceIn(21, 91) or 1
        val bm2 = qcAdaptiveMeanBinarizer(sharp, integ, roiWin, 0.04)
        qcTryPass(tmp, sharp, integ, bm2, 1.0, 1.0, 0.0, true, false, true)
    }
    val originX = (x0 - padOrig).toDouble(); val originY = (y0 - padOrig).toDouble()
    var added = false
    for (r in tmp.results) {
        if (!r.decoded) continue
        qcMergeDecoded(state, qcRemapROIResult(r, scale, originX, originY, padOffset))
        added = true
    }
    return added
}

/** 按定位图案候选裁剪 ROI 放大救援，适用于远距离小码。 */
private fun qcTryPatternROIRescue(state: QCCascadeState, gray: QCGrayImage, bm: QCBitMatrix, padOffset: Double, maxRegions: Int, deep: Boolean): Boolean {
    if (state.done()) return false
    val pats = qcFindFinderPatterns(bm, true, true)
    if (pats.size < 3) return false
    var sets = generateFinderSets(pats, false, state::expired).take(12)
    if (sets.isEmpty()) sets = generateFinderSets(pats, true, state::expired).take(12)
    if (sets.isEmpty()) return false
    var added = false; var tried = 0
    for (set in sets) {
        if (tried >= maxRegions || state.expired()) break
        val avgMS = (set.tl.moduleSize + set.tr.moduleSize + set.bl.moduleSize) / 3.0
        if (avgMS <= 0.0) continue
        val q = qcEstimateFinderSetQuad(set)
        var minX = q.p[0].x; var maxX = q.p[0].x; var minY = q.p[0].y; var maxY = q.p[0].y
        for (k in 1..3) {
            minX = min(minX, q.p[k].x); maxX = max(maxX, q.p[k].x)
            minY = min(minY, q.p[k].y); maxY = max(maxY, q.p[k].y)
        }
        val span = max(maxX - minX, maxY - minY)
        if (span < 12.0 || span > 1600.0) continue
        val margin = max(6.0, span * 0.28)
        val x0 = floor(minX - margin).toInt(); val y0 = floor(minY - margin).toInt()
        val x1 = ceil(maxX + margin).toInt(); val y1 = ceil(maxY + margin).toInt()
        val rw = x1 - x0; val rh = y1 - y0
        if (rw < 12 || rh < 12) continue
        var wantScale = ceil(4.0 / (if (avgMS > 0.5) avgMS else 0.5)).toInt().coerceAtLeast(2)
        wantScale = min(wantScale, if (deep) 4 else 3)
        val maxSide = max(rw, rh)
        if (maxSide * wantScale > 2600) {
            wantScale = 2600 / maxSide
            if (wantScale < 2) continue
        }
        val padOrig = max(4.0, min(24.0, floor(avgMS * 1.5))).toInt()
        tried++
        if (qcDecodeROIRegion(state, gray, x0, y0, x1, y1, wantScale.toDouble(), padOrig, padOffset, deep)) {
            added = true
            if (!state.opts.multi || (state.opts.maxResults > 0 && state.results.count { it.decoded } >= state.opts.maxResults)) break
        }
    }
    return added
}

/** 大图分块 2x 重叠放大兜底（Deep）。 */
private fun qcTryTiledUpscaleRescue(state: QCCascadeState, gray: QCGrayImage, padOffset: Double): Boolean {
    val w = gray.width; val h = gray.height
    if (w < 600 || h < 600) return false
    val overlapX = w / 5; val overlapY = h / 5
    val halfW = (w + 1) / 2; val halfH = (h + 1) / 2
    val xs = intArrayOf(0, halfW - overlapX / 2); val xe = intArrayOf(halfW + overlapX / 2, w)
    val ys = intArrayOf(0, halfH - overlapY / 2); val ye = intArrayOf(halfH + overlapY / 2, h)
    var added = false
    for (ty in 0..1) for (tx in 0..1) {
        if (state.done() || state.expired()) return added
        val x0 = xs[tx]; val y0 = ys[ty]; val x1 = xe[tx]; val y1 = ye[ty]
        if (x1 - x0 < 16 || y1 - y0 < 16) continue
        if (max(x1 - x0, y1 - y0) * 2 > 2800) continue
        if (qcDecodeROIRegion(state, gray, x0, y0, x1, y1, 2.0, 8, padOffset, true)) added = true
    }
    return added
}

/** 远距离极小码显著性边缘密度裁剪 4x 放大兜底。 */
private fun qcTrySaliencyUpscaleRescue(state: QCCascadeState, gray: QCGrayImage, padOffset: Double, deep: Boolean): Boolean {
    val w = gray.width; val h = gray.height
    if (w < 800 || h < 400) return false
    val bs = 48
    val bw = w / bs; val bh = h / bs
    if (bw < 4 || bh < 4) return false
    val scores = IntArray(bw * bh)
    for (by in 0 until bh) for (bx in 0 until bw) {
        val x0 = bx * bs; val y0 = by * bs
        var sc = 0
        var y = y0
        while (y < y0 + bs) {
            var x = x0
            while (x < x0 + bs) {
                val p = gray.pixelAt(x, y)
                if (x >= 2 && abs(p - gray.pixelAt(x - 2, y)) > 32) sc++
                if (y >= 2 && abs(p - gray.pixelAt(x, y - 2)) > 32) sc++
                x += 2
            }
            y += 2
        }
        scores[by * bw + bx] = sc
    }
    val maxK = if (deep) 4 else 2
    val cxList = ArrayList<Int>(); val cyList = ArrayList<Int>()
    for (k in 0 until maxK) {
        var bestIdx = -1; var bestScore = 0
        for (i in scores.indices) if (scores[i] > bestScore) { bestScore = scores[i]; bestIdx = i }
        if (bestIdx < 0 || bestScore < 24) break
        val bx = bestIdx % bw; val by = bestIdx / bw
        val cx = bx * bs + bs / 2; val cy = by * bs + bs / 2
        scores[bestIdx] = 0
        for (j in scores.indices) {
            val jx = j % bw; val jy = j / bw
            val dx = (jx * bs + bs / 2) - cx; val dy = (jy * bs + bs / 2) - cy
            if (dx * dx + dy * dy < 96 * 96) scores[j] = 0
        }
        if (cxList.indices.any { val dx = cxList[it] - cx; val dy = cyList[it] - cy; dx * dx + dy * dy < 64 * 64 }) continue
        cxList.add(cx); cyList.add(cy)
    }
    if (cxList.isEmpty()) return false
    val tmp = QCCascadeState(state.opts, System.nanoTime())
    tmp.foldBudget = 2
    var added = false
    for (i in cxList.indices) {
        if (state.done() || state.expired()) break
        val x0 = (cxList[i] - 120).coerceAtLeast(0); val y0 = (cyList[i] - 120).coerceAtLeast(0)
        val x1 = (cxList[i] + 120).coerceAtMost(w); val y1 = (cyList[i] + 120).coerceAtMost(h)
        if (x1 - x0 < 48 || y1 - y0 < 48) continue
        if (qcDecodeROIRegion(tmp, gray, x0, y0, x1, y1, 4.0, 8, padOffset, deep)) {
            added = true
            if (!state.opts.multi || (state.opts.maxResults > 0 && tmp.results.count { it.decoded } >= state.opts.maxResults)) break
        }
    }
    if (!added) return false
    for (r in tmp.results) if (r.decoded) qcMergeDecoded(state, r)
    return true
}

/** 快速判断输入是否近似均匀随机噪声，跳过纯噪声上的无效深度检索。 */
private fun qcLooksLikePureNoise(gray: QCGrayImage): Boolean {
    val w = gray.width; val h = gray.height
    if (w < 16 || h < 16) return false
    val bins = LongArray(16)
    var total = 0L; var pairs = 0L; var smooth = 0L; var diffSum = 0.0
    val win = 64
    val pix = gray.pix
    var wy = 0
    while (wy < h) {
        val yEnd = min(wy + win, h)
        var wx = 0
        while (wx < w) {
            val xEnd = min(wx + win, w)
            var localPairs = 0L; var localSmooth = 0L
            for (y in wy until yEnd) {
                val row = y * w
                for (x in wx until xEnd) {
                    val v = pix[row + x].toInt() and 0xFF
                    bins[v shr 4]++
                    total++
                    if (x + 1 < xEnd) {
                        val d = abs(v - (pix[row + x + 1].toInt() and 0xFF))
                        diffSum += d; pairs++; localPairs++
                        if (d <= 8) { smooth++; localSmooth++ }
                    }
                    if (y + 1 < yEnd) {
                        val d = abs(v - (pix[(y + 1) * w + x].toInt() and 0xFF))
                        diffSum += d; pairs++; localPairs++
                        if (d <= 8) { smooth++; localSmooth++ }
                    }
                }
            }
            if (localPairs >= 64 && localSmooth.toDouble() / localPairs >= 0.20) return false
            wx += win
        }
        wy += win
    }
    if (pairs < 500 || total < 500) return false
    val maxBin = bins.max()
    val smoothFrac = smooth.toDouble() / pairs
    val meanDiff = diffSum / pairs
    return smoothFrac < 0.12 && meanDiff > 40.0 && maxBin.toDouble() / total < 0.12
}

private fun qcTrimResults(state: QCCascadeState): List<QCDetectorResult> {
    val opts = state.opts
    val out = mutableListOf<QCDetectorResult>()
    val decoded = state.results.filter { it.decoded }.let { list ->
        val seen = mutableListOf<QCDetectorResult>()
        for (r in list) if (seen.none { qcQuadPolygonIoU(it.quad, r.quad) > 0.45 }) seen.add(r)
        seen
    }.let { list -> if (!opts.multi && list.size > 1) list.take(1) else list }
    out.addAll(decoded)
    if (opts.returnUnreadableDetections) {
        if (out.isEmpty() && !opts.multi) {
            val seen = mutableListOf<QCDetectorResult>()
            for (u in state.unreadable) if (seen.none { qcQuadPolygonIoU(it.quad, u.quad) > 0.45 }) seen.add(u)
            out.addAll(seen)
        } else if (opts.multi) {
            for (u in state.unreadable) {
                if (out.none { qcQuadPolygonIoU(it.quad, u.quad) > 0.45 }) out.add(u)
            }
        }
    }
    return if (opts.maxResults > 0) out.take(opts.maxResults) else out
}

/** 完整级联主流程：Pass1 Hybrid、大图降采样金字塔、恢复波次、ROI/显著性/放大救援。 */
private fun qcRunCascade(gray: QCGrayImage, opts: QCDetectorOptions, padOffset: Double): List<QCDetectorResult> {
    val w = gray.width; val h = gray.height
    val state = QCCascadeState(opts, System.nanoTime())
    val integ = QCIntegralImage(gray, sumOnly = true)

    // Pass 1: HybridBinarizer(24) @1x
    val bm1 = qcHybridBinarizer(gray, 24)
    qcTryPass(state, gray, integ, bm1, 1.0, 1.0, padOffset, false, true, false)
    if (state.done() || state.expired()) return qcTrimResults(state)

    val maxwh = max(w, h); val minwh = min(w, h)
    var down50: QCGrayImage? = null
    var integ50: QCIntegralImage? = null
    var sx50 = 0.0; var sy50 = 0.0

    // 大图快速降采样金字塔
    if (maxwh >= 1400) {
        down50 = qcDownscaleArea(gray, 0.5)
        sx50 = down50.width.toDouble() / w
        sy50 = down50.height.toDouble() / h
        integ50 = QCIntegralImage(down50, sumOnly = true)
        val bmDown50 = qcHybridBinarizer(down50, 20)
        qcTryPass(state, down50, integ50, bmDown50, sx50, sy50, padOffset, true, false, false)
        if (state.done() || state.expired()) return qcTrimResults(state)
        if (maxwh >= 2200 && (state.minMSFound > 1e8 || state.maxMSFound >= 7.0)) {
            val down25 = qcDownscaleArea(gray, 0.25)
            val sx25 = down25.width.toDouble() / w; val sy25 = down25.height.toDouble() / h
            val integ25 = QCIntegralImage(down25, sumOnly = true)
            val bmDown25 = qcHybridBinarizer(down25, 20)
            qcTryPass(state, down25, integ25, bmDown25, sx25, sy25, padOffset, true, false, false)
            if (state.done() || state.expired()) return qcTrimResults(state)
        }
    }

    // Pass 2: 低对比度 / 强阴影 / 反色 / 污渍 / 模糊恢复波次。
    val win = (minwh / 10).coerceIn(31, 181) or 1
    fun msForHelper(): Double = if (state.decodedMinMS <= 1e8) state.decodedMinMS else state.minMSFound

    fun tryRecovery(g: QCGrayImage, ii: QCIntegralImage, bm: QCBitMatrix, sx: Double = 1.0, sy: Double = 1.0, open: Boolean = false) {
        if (!state.done() && !state.expired()) {
            qcProcessBitMatrix(state, g, bm, ii, sx, sy, padOffset, true, false, false, open)
        }
    }

    tryRecovery(gray, integ, qcAdaptiveMeanBinarizer(gray, integ, win, 0.06))
    run {
        var ag = gray; var ai = integ; var asx = 1.0; var asy = 1.0; var awin = win.toDouble()
        if (maxwh >= 2400 && down50 != null && integ50 != null && (msForHelper() > 1e8 || msForHelper() >= 8.0)) {
            ag = down50; ai = integ50; asx = sx50; asy = sy50
            awin = ((min(down50.width, down50.height) / 10).coerceIn(31, 151) or 1).toDouble()
        }
        tryRecovery(ag, ai, qcAdaptiveMeanBinarizer(ag, ai, awin.toInt(), 0.02), asx, asy)
    }
    run {
        var hg = gray; var hi = integ; var hsx = 1.0; var hsy = 1.0
        if (maxwh >= 2400 && down50 != null && integ50 != null && (msForHelper() > 1e8 || msForHelper() >= 8.0)) {
            hg = down50; hi = integ50; hsx = sx50; hsy = sy50
        }
        tryRecovery(hg, hi, qcHybridBinarizer(hg, 6), hsx, hsy)
    }
    if (opts.multi || opts.effort != QCDetectorEffort.FAST) {
        val invGray = gray.inverted()
        tryRecovery(invGray, QCIntegralImage(invGray, sumOnly = true), qcHybridBinarizer(invGray, 16))
    }

    if (opts.effort != QCDetectorEffort.FAST) {
        val minwhRecovery = minwh
        val msEst = state.minMSFound
        var adaptiveWin = win
        if (msEst > 0.0 && msEst < 1e8) adaptiveWin = (round(msEst * 8.0).toInt()).coerceIn(31, 181) or 1
        if (adaptiveWin != win) tryRecovery(gray, integ, qcAdaptiveMeanBinarizer(gray, integ, adaptiveWin, 0.03))
        tryRecovery(gray, integ, qcSauvolaBinarizer(gray, integ, adaptiveWin, 0.2))
        if (msEst <= 0.0 || msEst >= 3.0) {
            val med = qcMedianFilter5x5(gray)
            val medInteg = QCIntegralImage(med, sumOnly = true)
            tryRecovery(med, medInteg, qcHybridBinarizer(med, 16))
        }
        val normWin = (minwhRecovery / 3).coerceIn(31, 201) or 1
        val norm = qcBackgroundNormalize(gray, normWin)
        val normInteg = QCIntegralImage(norm, sumOnly = true)
        tryRecovery(norm, normInteg, qcHybridBinarizer(norm, 12))
        val glareWin = (minwhRecovery / 5).coerceIn(21, 151) or 1
        val gl = qcGlareNormalize(gray, glareWin)
        val glInteg = QCIntegralImage(gl, sumOnly = true)
        tryRecovery(gl, glInteg, qcHybridBinarizer(gl, 10), open = true)

        if (opts.effort == QCDetectorEffort.DEEP) {
            val clahe = qcCLAHE(gray, 8, 2.0)
            val claheInteg = QCIntegralImage(clahe, sumOnly = true)
            tryRecovery(clahe, claheInteg, qcAdaptiveMeanBinarizer(clahe, claheInteg, win, 0.04))
            val sharp = qcUnsharpMask(gray, 1.2)
            val sharpInteg = QCIntegralImage(sharp, sumOnly = true)
            tryRecovery(sharp, sharpInteg, qcHybridBinarizer(sharp, 12))
            val sharpBig = qcUnsharpMaskGaussian(gray, 3.0, 1.8)
            val sharpBigInteg = QCIntegralImage(sharpBig, sumOnly = true)
            val before = state.results.count { it.decoded }
            tryRecovery(sharpBig, sharpBigInteg, qcHybridBinarizer(sharpBig, 16))
            if (state.results.count { it.decoded } == before && !state.expired()) {
                val sharpBig2 = qcUnsharpMask(sharpBig, 1.2)
                val integ2 = QCIntegralImage(sharpBig2, sumOnly = true)
                tryRecovery(sharpBig2, integ2, qcHybridBinarizer(sharpBig2, 12))
                if (state.results.count { it.decoded } == before && !state.expired()) {
                    val swin = (minwhRecovery / 8).coerceIn(25, 91) or 1
                    tryRecovery(sharpBig2, integ2, qcAdaptiveMeanBinarizer(sharpBig2, integ2, swin, 0.05))
                }
            }
            val glareDeepWin = (minwhRecovery / 10).coerceIn(15, 71) or 1
            val glDeep = qcGlareNormalize(gray, glareDeepWin)
            val glDeepInteg = QCIntegralImage(glDeep, sumOnly = true)
            tryRecovery(glDeep, glDeepInteg, qcAdaptiveMeanBinarizer(glDeep, glDeepInteg, win, 0.05), open = true)
            val creaseWin = (minwhRecovery / 12).coerceIn(15, 45) or 1
            val crease = qcBackgroundNormalize(gray, creaseWin)
            val creaseInteg = QCIntegralImage(crease, sumOnly = true)
            tryRecovery(crease, creaseInteg,
                qcAdaptiveMeanBinarizer(crease, creaseInteg, (creaseWin * 3).coerceIn(21, 121) or 1, 0.04))
        }
    }

    if (state.done() || state.expired()) return qcTrimResults(state)
    if (!opts.multi && (state.results.any { it.decoded } || opts.effort == QCDetectorEffort.FAST)) {
        return qcTrimResults(state)
    }

    // 单码大图极小码显著性裁剪放大救援
    if (opts.effort != QCDetectorEffort.FAST && state.results.none { it.decoded } && state.maxPatFound < 3 && !state.expired()) {
        if (qcTrySaliencyUpscaleRescue(state, gray, padOffset, opts.effort == QCDetectorEffort.DEEP)) {
            if (state.done() || (!opts.multi && state.results.any { it.decoded })) return qcTrimResults(state)
        }
    }

    // Pattern ROI 裁剪放大救援
    if (opts.effort != QCDetectorEffort.FAST) {
        val deepRescue = opts.effort == QCDetectorEffort.DEEP
        if (qcTryPatternROIRescue(state, gray, bm1, padOffset, if (deepRescue) 4 else 2, deepRescue)) {
            if (state.done() || (state.results.any { it.decoded } && !opts.multi)) return qcTrimResults(state)
        }
    }

    val needUpscale = minwh <= 350 ||
        (maxwh <= 1800 && !(state.maxPatFound >= 100 && state.minMSFound <= 1.25 && state.results.none { it.decoded }) &&
            (state.maxPatFound < 3 || state.minMSFound < 3.2 ||
                (opts.multi && state.results.any { it.decoded } && state.minMSFound < 4.5)))

    // Pass 3: 小图 / 缩略图放大金字塔
    if ((opts.multi || opts.effort != QCDetectorEffort.FAST) && needUpscale) {
        val factors = if (minwh <= 350) doubleArrayOf(3.0, 4.0, 2.0) else doubleArrayOf(2.0)
        for (scale in factors) {
            if (state.expired()) return qcTrimResults(state)
            if (maxwh * scale > 3600.0) continue
            val up = qcUpscaleBicubic(gray, scale)
            val upSharp = qcUnsharpMask(up, 1.5)
            val sx = upSharp.width.toDouble() / w; val sy = upSharp.height.toDouble() / h
            val upInteg = QCIntegralImage(upSharp, sumOnly = true)
            val bmUp = qcHybridBinarizer(upSharp, 10)
            qcTryPass(state, upSharp, upInteg, bmUp, sx, sy, padOffset, true, false, true)
            if (state.done() || (state.results.any { it.decoded } && !opts.multi)) return qcTrimResults(state)
            val upWin = (min(upSharp.width, upSharp.height) / 12).coerceIn(25, 91) or 1
            val bmUpMean = qcAdaptiveMeanBinarizer(upSharp, upInteg, upWin, 0.05)
            qcTryPass(state, upSharp, upInteg, bmUpMean, sx, sy, padOffset, true, false, true)
            if (state.done() || (state.results.any { it.decoded } && !opts.multi)) return qcTrimResults(state)
        }
    }

    if (opts.effort == QCDetectorEffort.DEEP && state.results.none { it.decoded } && !state.expired()) {
        if (qcTryTiledUpscaleRescue(state, gray, padOffset)) return qcTrimResults(state)
    }
    return qcTrimResults(state)
}

/**
 * 从灰度图检测并解码全部二维码。
 * 对齐 iOS QCDetectAndDecodeGray：纯噪声预筛、纯条码补白、完整级联与救援链路、Otsu 反色回退。
 */
fun qcDetectAndDecode(gray: QCGrayImage, options: QCDetectorOptions = QCDetectorOptions()): List<QCDetectorResult> {
    if (gray.isEmpty) return emptyList()
    if (qcLooksLikePureNoise(gray)) return emptyList()

    if (options.pureBarcode) {
        val minwh = min(gray.width, gray.height)
        val pad = max(12, minwh / 8)
        val padded = qcPadWhiteBorder(gray, pad)
        val res = qcRunCascade(padded, options, pad.toDouble())
        if (res.isNotEmpty()) return res
    }

    val results = qcRunCascade(gray, options, 0.0)
    if (results.any { it.decoded }) return results

    // 均匀画面不可能包含定位图案
    if (gray.pix.isEmpty() || gray.pix.all { it == gray.pix[0] }) return results

    // Otsu 正/反色回退：定位图案扫描开放外圈，容忍定位图案外圈与背景合并。
    val bm = qcGlobalOtsuBinarizer(gray)
    for (inv in 0..1) {
        if (inv == 1) bm.invert()
        val pats = qcFindFinderPatterns(bm, false, true)
        if (pats.size < 3) continue
        val g = if (inv == 1) gray.inverted() else gray
        val tmp = QCCascadeState(options, System.nanoTime())
        tmp.foldBudget = 2
        val integ = if (inv == 1) null else QCIntegralImage(gray, sumOnly = true)
        qcProcessBitMatrix(tmp, g, bm, integ, 1.0, 1.0, 0.0, false, false, false, true)
        val decoded = tmp.results.filter { it.decoded }
        if (decoded.isNotEmpty()) return if (!options.multi) decoded.take(1) else decoded
    }
    return results
}
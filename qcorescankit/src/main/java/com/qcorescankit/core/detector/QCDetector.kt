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
 * 从定位候选中生成三元组（TL / TR / BL），要求模块尺寸一致且三角形大致直角。
 * @param patterns 定位候选列表。
 * @return 三元组列表，按几何评分降序。
 */
private fun generateFinderSets(
    patterns: List<QCConcentricPattern>,
    expired: () -> Boolean = { false }
): List<Triple<QCConcentricPattern, QCConcentricPattern, QCConcentricPattern>> {
    val out = mutableListOf<Pair<Triple<QCConcentricPattern, QCConcentricPattern, QCConcentricPattern>, Double>>()
    val sorted = patterns.sortedByDescending { it.score * 0.6 + it.size / 100.0 }
    val limit = minOf(sorted.size, 260)
    val legRatioMax = 2.0
    val cosMax = 0.50
    val sizeRatioMax = 2.2

    var visitCount = 0
    for (i in 0 until limit - 2) for (j in i + 1 until limit - 1) for (k in j + 1 until limit) {
        if ((++visitCount and 0x3FF) == 0 && expired()) return out.sortedByDescending { it.second }.map { it.first }
        val triple = listOf(sorted[i], sorted[j], sorted[k])
        if (triple.any { it.moduleSize <= 0.0 }) continue
        val maxSize = triple.maxOf { it.size }
        val minSize = triple.minOf { it.size }
        if (maxSize / minSize > sizeRatioMax) continue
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
            out.add(Triple(tl, tr, bl) to score)
        }
    }
    return out.sortedByDescending { it.second }.map { it.first }
}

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
private fun decodeCandidateMatrix(bm: QCBitMatrix, set: Triple<QCConcentricPattern, QCConcentricPattern, QCConcentricPattern>): QCQRDecoded? {
    val tl = set.first.center
    val tr = set.second.center
    val bl = set.third.center
    val ms = (set.first.moduleSize + set.second.moduleSize + set.third.moduleSize) / 3.0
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

/**
 * 按识别强度生成二值化候选图列表：Fast 仅 Hybrid；Balanced 追加 Otsu 与自适应均值；
 * Deep 追加中值去斑、背景归一化、CLAHE、锐化与 Sauvola 恢复。
 * @param gray 输入灰度图。
 * @param effort 识别强度。
 * @return 二值图候选列表（按开销升序）。
 */
private fun buildBinarizedCandidates(gray: QCGrayImage, effort: QCDetectorEffort): List<QCBitMatrix> {
    val out = mutableListOf<QCBitMatrix>()
    val base = mutableListOf<QCBitMatrix>()
    base.add(qcHybridBinarizer(gray))
    base.add(qcGlobalOtsuBinarizer(gray))
    if (effort != QCDetectorEffort.FAST) {
        base.add(qcAdaptiveMeanBinarizer(gray, windowSizeArg = 15, bias = 0.15))
        // 轻量锐化恢复轻度失焦/运动模糊边缘
        base.add(qcHybridBinarizer(qcUnsharpMask(gray, 1.2)))
    }
    if (effort == QCDetectorEffort.DEEP) {
        val median = qcMedianFilter5x5(gray)
        base.add(qcHybridBinarizer(median))
        base.add(qcHybridBinarizer(qcBackgroundNormalize(gray, 31)))
        base.add(qcHybridBinarizer(qcCLAHE(gray, 8, 2.0)))
        base.add(qcHybridBinarizer(qcGlareNormalize(gray, 31)))
        base.add(qcSauvolaBinarizer(gray, windowSizeArg = 15, k = 0.2))
    }
    // 正向候选优先，随后追加反色候选以覆盖白码黑底与混合极性场景
    out.addAll(base)
    for (bm in base.take(if (effort == QCDetectorEffort.FAST) 1 else 4)) {
        out.add(bm.cloneMatrix().also { it.invert() })
    }
    return out
}

/**
 * 从灰度图检测并解码全部二维码：多二值化分级恢复 + Finder 三元组 + 透视采样 + 多码去重。
 * @param gray 输入灰度图。
 * @param options 检测与解码选项（含 multi / maxResults / effort / timeBudgetMs）。
 * @return 检测结果列表（未找到返回空列表）。
 */
fun qcDetectAndDecode(gray: QCGrayImage, options: QCDetectorOptions = QCDetectorOptions()): List<QCDetectorResult> {
    if (gray.isEmpty) return emptyList()
    val startNs = System.nanoTime()
    fun expired(): Boolean {
        val budget = options.timeBudgetMs
        return budget > 0.0 && (System.nanoTime() - startNs) / 1_000_000.0 >= budget
    }

    val results = mutableListOf<QCDetectorResult>()
    val seenDecodedQuads = mutableListOf<QCQuad>()
    val seenUnreadableQuads = mutableListOf<QCQuad>()
    val tryHarder = options.effort != QCDetectorEffort.FAST
    for (bm in buildBinarizedCandidates(gray, options.effort)) {
        if (expired()) break
        if (expired()) break
        val sets = generateFinderSets(qcFindFinderPatterns(bm, tryHarder), ::expired)
        for (set in sets) {
            if (expired()) break
            val decoded = decodeCandidateMatrix(bm, set)
            val quad = QCQuad(
                set.first.corners?.get(0) ?: QCPoint(set.first.center.x - 3.5 * set.first.moduleSize, set.first.center.y - 3.5 * set.first.moduleSize),
                set.second.corners?.get(1) ?: QCPoint(set.second.center.x + 3.5 * set.second.moduleSize, set.second.center.y - 3.5 * set.second.moduleSize),
                QCPoint(
                    set.second.center.x + (set.third.center.x - set.first.center.x),
                    set.third.center.y + (set.second.center.y - set.first.center.y)
                ),
                set.third.corners?.get(3) ?: QCPoint(set.third.center.x - 3.5 * set.third.moduleSize, set.third.center.y + 3.5 * set.third.moduleSize)
            )
            val orientation = atan2(quad.p[1].y - quad.p[0].y, quad.p[1].x - quad.p[0].x) * 180.0 / PI
            if (decoded != null) {
                // 已解码结果去重；失败的候选不得占用该四边形，否则后续反色/增强候选无法重试
                if (seenDecodedQuads.any { qcQuadPolygonIoU(it, quad) > 0.45 }) continue
                seenDecodedQuads.add(quad)
                results.add(QCDetectorResult(
                    text = decoded.text,
                    rawBytes = decoded.rawBytes,
                    quad = quad,
                    version = decoded.version,
                    ecLevel = decoded.ecLevel.label,
                    orientation = orientation,
                    decoded = true
                ))
            } else if (options.returnUnreadableDetections) {
                if (seenUnreadableQuads.any { qcQuadPolygonIoU(it, quad) > 0.45 }) continue
                if (seenDecodedQuads.any { qcQuadPolygonIoU(it, quad) > 0.45 }) continue
                seenUnreadableQuads.add(quad)
                results.add(QCDetectorResult(quad = quad, orientation = orientation, decoded = false))
            }
            if (!options.multi && results.any { it.decoded }) return results.filter { it.decoded }
            if (options.maxResults > 0 && results.size >= options.maxResults) return results
        }
    }
    return results
}

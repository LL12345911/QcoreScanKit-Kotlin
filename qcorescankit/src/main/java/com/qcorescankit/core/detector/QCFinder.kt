/*
 * QCFinder.kt
 * QcoreScanKit-Kotlin
 *
 * 二维码定位图案（Finder）扫描与亚像素中心细化，等价移植自 iOS Core/Detector/QCFinder.h：
 * 1:1:3:1:1 游程比例匹配、水平/垂直状态机扫描、双向轴交叉验证、8 方向同心环细化、
 * 48 射线外角提取与候选去重。
 */
package com.qcorescankit.core.detector

import com.qcorescankit.core.geom.*
import com.qcorescankit.core.imageproc.QCBitMatrix
import kotlin.math.*

/** 单轴交叉验证结果：细化后的中心坐标、总跨度、匹配得分与是否有效。 */
data class QCCrossCheckResult(
    val centerCoord: Double = 0.0,
    val totalLen: Double = 0.0,
    val score: Double = 0.0,
    val ok: Boolean = false
)

/** 同心射线追踪得到的三层黑白边界点（r1 = 内黑→白环，r2 = 白环→外黑，r3 = 外黑→外部）。 */
data class QCRayBoundaries(
    val r1: QCPoint = QCPoint(-1.0, -1.0),
    val r2: QCPoint = QCPoint(-1.0, -1.0),
    val r3: QCPoint = QCPoint(-1.0, -1.0),
    val ok: Boolean = false
)

/** 将坐标限制在 [0, max] 闭区间内。 */
private fun clampInt(v: Int, max: Int): Int = v.coerceIn(0, max)

/** 判断二值矩阵坐标是否合法。 */
private fun inBounds(bm: QCBitMatrix, x: Int, y: Int): Boolean =
    x >= 0 && y >= 0 && x < bm.width && y < bm.height

/**
 * 限制外圈开放时首尾黑段的最大宽度：取两条白环宽度均值向上取整。
 * 用于 Finder 紧贴图像边缘、最外侧黑段被裁切的场景。
 * @param c 5 段游程宽度数组，原地修改 c[0] 与 c[4]。
 */
fun qcLimitOuterRuns(c: IntArray) {
    val width = (c[1] + c[3] + 1) / 2
    c[0] = minOf(c[0], width)
    c[4] = minOf(c[4], width)
}

/**
 * 按 ISO/IEC 18004 的 1:1:3:1:1 比例验证 5 段游程，并给出归一化匹配得分。
 * @param counts 5 段游程宽度 [黑,白,中心黑,白,黑]。
 * @param tryHarder 宽松模式（允许中心黑段为 2 像素、总宽为 6 像素及更大容差）。
 * @return 匹配成功返回 0.05..1.0 的得分；不匹配返回 null。
 */
fun qcMatchFinderRatio(counts: IntArray, tryHarder: Boolean): Double? {
    if (counts[2] < if (tryHarder) 2 else 3) return null
    val total = counts.sum()
    if (total < if (tryHarder) 6 else 7) return null
    if (counts.any { it <= 0 }) return null
    val ms = total / 7.0
    val maxVar = when {
        total < 12 -> ms * 0.75
        tryHarder -> ms * 0.65
        else -> ms * 0.55
    }
    val d0 = abs(ms - counts[0])
    val d1 = abs(ms - counts[1])
    val d2 = abs(3.0 * ms - counts[2])
    val d3 = abs(ms - counts[3])
    val d4 = abs(ms - counts[4])
    if (d0 >= maxVar || d1 >= maxVar || d2 >= 3.0 * maxVar || d3 >= maxVar || d4 >= maxVar) return null
    val errSum = (d0 + d1 + d2 / 3.0 + d3 + d4) / (5.0 * ms)
    return max(0.05, 1.0 - errSum)
}

/**
 * 沿指定方向从中心黑段向两侧遍历并验证 1:1:3:1:1 游程结构，返回细化后的中心坐标。
 * 会先向 (-dx,-dy) 回走补齐 counts[2]/[1]/[0]，再向 (+dx,+dy) 前进补齐 counts[3]/[4]。
 * @param bm 二值位矩阵（1 = 黑）。
 * @param startX 起始黑像素 X。
 * @param startY 起始黑像素 Y。
 * @param dx 方向向量 X 分量，水平为 1、垂直为 0、对角线为 ±1。
 * @param dy 方向向量 Y 分量。
 * @param maxCount 单侧最大步数，防止越界或无穷循环。
 * @param estTotalOrMS 期望总跨度；0 表示不校验（用于 45 度旋转）。
 * @param tryHarder 宽松匹配模式。
 * @param openOuter 是否允许外圈黑段被截断。
 * @return 交叉验证结果；中心不在黑段或比例不符时 ok = false。
 */
fun qcCrossCheckAxis(
    bm: QCBitMatrix,
    startX: Int,
    startY: Int,
    dx: Int,
    dy: Int,
    maxCount: Int,
    estTotalOrMS: Double,
    tryHarder: Boolean,
    openOuter: Boolean
): QCCrossCheckResult {
    val invalid = QCCrossCheckResult()
    if (!inBounds(bm, startX, startY) || !bm.get(startX, startY)) return invalid
    val counts = IntArray(5)

    var x = startX
    var y = startY
    var steps = 0
    while (inBounds(bm, x, y) && bm.get(x, y) && steps < maxCount) {
        counts[2]++; x -= dx; y -= dy; steps++
    }
    if (!inBounds(bm, x, y) || counts[2] == 0) return invalid
    while (inBounds(bm, x, y) && !bm.get(x, y) && steps < maxCount) {
        counts[1]++; x -= dx; y -= dy; steps++
    }
    if (!inBounds(bm, x, y) || counts[1] == 0) return invalid
    while (inBounds(bm, x, y) && bm.get(x, y) && steps < maxCount) {
        counts[0]++; x -= dx; y -= dy; steps++
    }
    if (counts[0] == 0) return invalid

    x = startX + dx
    y = startY + dy
    steps = 0
    while (inBounds(bm, x, y) && bm.get(x, y) && steps < maxCount) {
        counts[2]++; x += dx; y += dy; steps++
    }
    if (!inBounds(bm, x, y)) return invalid
    while (inBounds(bm, x, y) && !bm.get(x, y) && steps < maxCount) {
        counts[3]++; x += dx; y += dy; steps++
    }
    if (!inBounds(bm, x, y) || counts[3] == 0) return invalid
    while (inBounds(bm, x, y) && bm.get(x, y) && steps < maxCount) {
        counts[4]++; x += dx; y += dy; steps++
    }
    if (counts[4] == 0) return invalid

    val physicalOuter = counts[4]
    if (openOuter) qcLimitOuterRuns(counts)
    val score = qcMatchFinderRatio(counts, tryHarder) ?: return invalid

    val totalSteps = counts.sum().toDouble()
    val totalLen = totalSteps * hypot(dx.toDouble(), dy.toDouble())
    val estTotal = estTotalOrMS * 7.0
    if (estTotal > 0.0 && abs(totalLen - estTotal) > 0.65 * estTotal) return invalid

    val centerStepOffset = (physicalOuter + counts[3]).toDouble() + counts[2] * 0.5
    val centerCoord = if (dx != 0) x - dx * centerStepOffset else y - dy * centerStepOffset
    return QCCrossCheckResult(centerCoord, totalLen, score, true)
}

/**
 * 从中心沿一条射线追踪内层黑→白环→外黑→外部的三层边界。
 * @param bm 二值位矩阵。
 * @param center 定位图案中心。
 * @param dx 射线方向 X 分量（单位向量）。
 * @param dy 射线方向 Y 分量（单位向量）。
 * @param step 步进长度（像素），通常为模块尺寸的 0.2 倍。
 * @param maxDist 最大追踪距离。
 * @return 三层边界点；未完整穿越三层时 ok = false。
 */
fun qcTraceConcentricRay(
    bm: QCBitMatrix,
    center: QCPoint,
    dx: Double,
    dy: Double,
    step: Double,
    maxDist: Double
): QCRayBoundaries {
    val ix0 = floor(center.x).toInt()
    val iy0 = floor(center.y).toInt()
    if (!inBounds(bm, ix0, iy0) || !bm.get(ix0, iy0)) return QCRayBoundaries()
    var r1 = QCPoint(-1.0, -1.0)
    var r2 = QCPoint(-1.0, -1.0)
    var r3 = QCPoint(-1.0, -1.0)
    var state = 0 // 0: 内黑, 1: 白环, 2: 外黑
    var prev = QCPoint(center.x, center.y)
    var d = step
    while (d <= maxDist) {
        val px = center.x + dx * d
        val py = center.y + dy * d
        val ix = floor(px).toInt()
        val iy = floor(py).toInt()
        if (!inBounds(bm, ix, iy)) break
        val black = bm.get(ix, iy)
        val mid = QCPoint((prev.x + px) * 0.5, (prev.y + py) * 0.5)
        when (state) {
            0 -> if (!black) { r1 = mid; state = 1 }
            1 -> if (black) { r2 = mid; state = 2 }
            2 -> if (!black) { r3 = mid; return QCRayBoundaries(r1, r2, r3, true) }
        }
        prev = QCPoint(px, py)
        d += step
    }
    return QCRayBoundaries(r1, r2, r3, r1.x >= 0.0)
}

/**
 * 利用 8 个方向的对称射线交点加权平均细化亚像素中心。
 * @param bm 二值位矩阵。
 * @param center 粗定位中心。
 * @param moduleSize 估计模块尺寸（像素）。
 * @return 细化中心；有效射线权重不足时返回原中心与 ok = false。
 */
fun qcCenterOfRing(
    bm: QCBitMatrix,
    center: QCPoint,
    moduleSize: Double
): Pair<QCPoint, Boolean> {
    val ms = max(0.5, moduleSize)
    val step = max(0.2, ms * 0.18)
    val maxDist = ms * 5.2
    var sumX = 0.0; var sumY = 0.0; var weightSum = 0.0
    for (i in 0 until 8) {
        val angle = i * PI / 8.0
        val dx = cos(angle); val dy = sin(angle)
        val pos = qcTraceConcentricRay(bm, center, dx, dy, step, maxDist)
        val neg = qcTraceConcentricRay(bm, center, -dx, -dy, step, maxDist)
        if (pos.ok && neg.ok) {
            sumX += (pos.r1.x + neg.r1.x) * 0.5 * 2.0
            sumY += (pos.r1.y + neg.r1.y) * 0.5 * 2.0
            weightSum += 2.0
            if (pos.r2.x >= 0 && neg.r2.x >= 0) {
                sumX += (pos.r2.x + neg.r2.x) * 0.5
                sumY += (pos.r2.y + neg.r2.y) * 0.5
                weightSum += 1.0
            }
            if (pos.r3.x >= 0 && neg.r3.x >= 0) {
                sumX += (pos.r3.x + neg.r3.x) * 0.5
                sumY += (pos.r3.y + neg.r3.y) * 0.5
                weightSum += 1.0
            }
        }
    }
    if (weightSum < 4.0) return center to false
    return QCPoint(sumX / weightSum, sumY / weightSum) to true
}

/**
 * 通过水平/垂直/双对角线交叉验证精确定位 Finder 中心与模块尺寸。
 * 会在细化后的坐标上做二次交叉验证，并用同心环细化亚像素中心。
 * @param bm 二值位矩阵。
 * @param cx 扫描线给出的粗中心 X。
 * @param cy 扫描线给出的粗中心 Y。
 * @param estimatedModuleSize 扫描线估计的模块尺寸。
 * @param tryHarder 宽松模式。
 * @param openOuter 允许外圈开放（边缘裁切）。
 * @return 精确定位的同心图案；验证失败返回 null。
 */
fun qcLocateConcentricCore(
    bm: QCBitMatrix,
    cx: Double,
    cy: Double,
    estimatedModuleSize: Double,
    tryHarder: Boolean,
    openOuter: Boolean = false
): QCConcentricPattern? {
    if (estimatedModuleSize <= 0.0) return null
    val ix = clampInt(floor(cx).toInt(), bm.width - 1)
    val iy = clampInt(floor(cy).toInt(), bm.height - 1)
    if (!bm.get(ix, iy)) return null

    val maxScan = max(10, ceil(estimatedModuleSize * 6.5).toInt())
    val v = qcCrossCheckAxis(bm, ix, iy, 0, 1, maxScan, estimatedModuleSize, tryHarder, openOuter)
    if (!v.ok) return null
    val iyRef = clampInt(floor(v.centerCoord).toInt(), bm.height - 1)
    val h = qcCrossCheckAxis(bm, ix, iyRef, 1, 0, maxScan, estimatedModuleSize, tryHarder, openOuter)
    if (!h.ok) return null
    val ixRef = clampInt(floor(h.centerCoord).toInt(), bm.width - 1)
    var vFinal = v
    if (ixRef != ix) {
        val v2 = qcCrossCheckAxis(bm, ixRef, iyRef, 0, 1, maxScan, estimatedModuleSize, tryHarder, openOuter)
        if (v2.ok) vFinal = v2
    }
    if (abs(h.totalLen - vFinal.totalLen) > max(h.totalLen, vFinal.totalLen) * 0.55) return null

    val diagMaxScan = ceil(maxScan * 1.45).toInt()
    var d1 = qcCrossCheckAxis(bm, ixRef, iyRef, 1, 1, diagMaxScan, 0.0, tryHarder, openOuter)
    var d2 = qcCrossCheckAxis(bm, ixRef, iyRef, 1, -1, diagMaxScan, 0.0, tryHarder, openOuter)
    val hvAvg = (h.totalLen + vFinal.totalLen) * 0.5
    if (d1.ok && (d1.totalLen < 0.35 * hvAvg || d1.totalLen > 1.95 * hvAvg)) d1 = QCCrossCheckResult()
    if (d2.ok && (d2.totalLen < 0.35 * hvAvg || d2.totalLen > 1.95 * hvAvg)) d2 = QCCrossCheckResult()
    if (!d1.ok && !d2.ok) return null
    if ((!d1.ok || !d2.ok) && !tryHarder && (h.score < 0.45 || vFinal.score < 0.45)) return null

    var size = (h.totalLen + vFinal.totalLen) * 0.5
    var diagCount = 0.0
    var diagScore = 0.0
    if (d1.ok) {
        diagCount += 1.0; diagScore += d1.score
        size = (size * 2.0 + d1.totalLen / sqrt(2.0)) / 3.0
    }
    if (d2.ok) {
        diagCount += 1.0; diagScore += d2.score
        size = if (d1.ok) {
            (h.totalLen + vFinal.totalLen + (d1.totalLen + d2.totalLen) / sqrt(2.0)) / 4.0
        } else {
            (size * 2.0 + d2.totalLen / sqrt(2.0)) / 3.0
        }
    }
    val ms = size / 7.0
    var center = QCPoint(h.centerCoord, vFinal.centerCoord)
    val (refined, ringOk) = qcCenterOfRing(bm, center, ms)
    if (ringOk && qcPointDist(refined, center) <= ms * 1.2) center = refined

    var score = (h.score + vFinal.score + diagScore) / (2.0 + diagCount)
    if (d1.ok && d2.ok) score += 0.1
    return QCConcentricPattern(center, size, ms, score = score)
}

/**
 * 沿 48 条射线追踪 Finder 外圈并对四条边做正交回归求交，得到 7×7 外角。
 * 相比简单的中心 ±3.5*m 估算，可适应透视与镜头畸变。
 * @param bm 二值位矩阵。
 * @param center 定位图案亚像素中心。
 * @param moduleSize 模块尺寸（像素）。
 * @return 顺时针排列的四个外角；射线或直线拟合失败返回 null。
 */
fun qcFindConcentricPatternCorners(
    bm: QCBitMatrix,
    center: QCPoint,
    moduleSize: Double
): Array<QCPoint>? {
    if (moduleSize < 1.0) return null
    val numRays = 48
    val step = max(0.25, moduleSize * 0.2)
    val maxDist = moduleSize * 6.2
    val outerPts = mutableListOf<QCPoint>()
    for (i in 0 until numRays) {
        val angle = i * (2.0 * PI / numRays)
        val ray = qcTraceConcentricRay(bm, center, cos(angle), sin(angle), step, maxDist)
        if (!ray.ok || ray.r3.x < 0.0) continue
        val d = qcPointDist(center, ray.r3)
        if (d >= 2.3 * moduleSize && d <= 5.8 * moduleSize) outerPts.add(ray.r3)
    }
    if (outerPts.size < 16) return null

    val idx0 = outerPts.indices.maxByOrNull { qcPointDistSq(center, outerPts[it]) } ?: return null
    val p0 = outerPts[idx0]
    val idx2 = outerPts.indices.maxByOrNull { qcPointDistSq(p0, outerPts[it]) } ?: return null
    val p2 = outerPts[idx2]
    val diagX = p2.x - p0.x
    val diagY = p2.y - p0.y
    if (hypot(diagX, diagY) < 4.0 * moduleSize) return null

    var idx1 = -1; var idx3 = -1
    var maxPos = 0.0; var maxNeg = 0.0
    for (i in outerPts.indices) {
        val p = outerPts[i]
        val cross = diagX * (p.y - p0.y) - diagY * (p.x - p0.x)
        if (cross > maxPos) { maxPos = cross; idx1 = i }
        else if (cross < maxNeg) { maxNeg = cross; idx3 = i }
    }
    if (idx1 < 0 || idx3 < 0) return null
    val cornerIdxs = listOf(idx0, idx1, idx2, idx3).sorted()
    val lines = mutableListOf<QCRegressionLine>()
    for (side in 0 until 4) {
        val a = cornerIdxs[side]
        val b = cornerIdxs[(side + 1) % 4]
        val sidePts = mutableListOf<QCPoint>()
        var k = 1
        while (k < outerPts.size) {
            val idx = (a + k) % outerPts.size
            if (idx == b) break
            sidePts.add(outerPts[idx])
            k++
        }
        if (sidePts.size >= 5) {
            val trim = sidePts.size / 6
            if (trim >= 1) {
                repeat(trim) { sidePts.removeAt(0) }
                repeat(trim) { sidePts.removeAt(sidePts.lastIndex) }
            }
        }
        if (sidePts.size < 2) return null
        val line = QCRegressionLine()
        sidePts.forEach { line.addPoint(it) }
        if (!line.evaluate(max(1.0, moduleSize * 0.6), trim = true)) return null
        lines.add(line)
    }
    val rawCorners = mutableListOf<QCPoint>()
    for (side in 0 until 4) {
        val inter = qcRegressionLineIntersect(lines[side], lines[(side + 1) % 4]) ?: return null
        val d = qcPointDist(center, inter)
        if (d < 2.8 * moduleSize || d > 7.0 * moduleSize) return null
        rawCorners.add(inter)
    }
    val ordered = qcQuadOrderCornersClockwise(rawCorners.toTypedArray())
    for (i in 0 until 4) {
        val sideLen = qcPointDist(ordered.p[i], ordered.p[(i + 1) % 4])
        if (sideLen < 4.0 * moduleSize || sideLen > 10.5 * moduleSize) return null
    }
    return ordered.p
}

/**
 * 精确定位 Finder 并提取外角，对应 iOS QCLocateConcentricPattern。
 * @param bm 二值位矩阵。
 * @param cx 粗中心 X。
 * @param cy 粗中心 Y。
 * @param estimatedModuleSize 估计模块尺寸。
 * @param tryHarder 宽松模式。
 * @return 定位结果；验证失败返回 null。
 */
fun qcLocateConcentricPattern(
    bm: QCBitMatrix,
    cx: Double,
    cy: Double,
    estimatedModuleSize: Double,
    tryHarder: Boolean = false
): QCConcentricPattern? {
    val core = qcLocateConcentricCore(bm, cx, cy, estimatedModuleSize, tryHarder) ?: return null
    val corners = qcFindConcentricPatternCorners(bm, core.center, core.moduleSize)
    return core.copy(corners = corners)
}

/**
 * 扫描单条水平/垂直线上的 1:1:3:1:1 游程，命中后加入去重候选缓冲。
 * 使用滚动状态机（0:B,1:W,2:B3,3:W,4:B），可正确处理图案首尾相接。
 * @param bm 二值位矩阵。
 * @param fixedCoord 行号（水平）或列号（垂直）。
 * @param horizontal true 扫描行，false 扫描列。
 * @param tryHarder 宽松模式。
 * @param openOuter 允许最外侧黑段开放。
 * @param out 候选缓冲，原地追加并合并重复项。
 */
private fun scanLineForPatterns(
    bm: QCBitMatrix,
    fixedCoord: Int,
    horizontal: Boolean,
    tryHarder: Boolean,
    openOuter: Boolean,
    out: MutableList<QCConcentricPattern>
) {
    val length = if (horizontal) bm.width else bm.height
    if (length <= 0) return
    val counts = IntArray(5)
    var state = 0
    val getAt: (Int) -> Boolean = if (horizontal) {
        { pos -> bm.get(pos, fixedCoord) }
    } else {
        { pos -> bm.get(fixedCoord, pos) }
    }
    fun checkAndAdd(endPos: Int) {
        val minCenter = if (tryHarder) 2 else 3
        if (counts[2] < minCenter) return
        val physicalOuter = counts[4]
        val measured = counts.copyOf()
        if (openOuter) qcLimitOuterRuns(measured)
        val score = qcMatchFinderRatio(measured, tryHarder) ?: return
        val total = measured.sum()
        val centerPos = endPos.toDouble() - (physicalOuter + measured[3]) - measured[2] * 0.5
        val estMS = total / 7.0
        val cx = if (horizontal) centerPos else fixedCoord + 0.5
        val cy = if (horizontal) fixedCoord + 0.5 else centerPos
        val pat = qcLocateConcentricCore(bm, cx, cy, estMS, tryHarder, openOuter) ?: return
        val finalPat = if (score > pat.score) pat.copy(score = (pat.score + score) * 0.5) else pat
        appendPatternDedup(out, finalPat)
    }
    for (pos in 0 until length) {
        if (getAt(pos)) {
            if ((state and 1) == 1) state++
            counts[state]++
        } else {
            if ((state and 1) == 0) {
                if (state == 4) {
                    checkAndAdd(pos)
                    counts[0] = counts[2]
                    counts[1] = counts[3]
                    counts[2] = counts[4]
                    counts[3] = 1
                    counts[4] = 0
                    state = 3
                } else {
                    state++
                    counts[state]++
                }
            } else {
                counts[state]++
            }
        }
    }
    if (state == 4) checkAndAdd(length)
}

/**
 * 按中心距离与尺寸相似度合并重复 Finder 候选，按得分加权更新中心与模块尺寸。
 * @param out 候选缓冲（原地修改）。
 * @param pat 新检测到的定位图案。
 */
private fun appendPatternDedup(out: MutableList<QCConcentricPattern>, pat: QCConcentricPattern) {
    for (i in out.indices) {
        val old = out[i]
        val mergeDist = max(4.0, old.size * 0.5)
        if (qcPointDist(pat.center, old.center) <= mergeDist &&
            abs(pat.size - old.size) <= max(pat.size, old.size) * 0.55
        ) {
            val totalScore = old.score + pat.score
            var merged = old
            if (totalScore > 0.0) {
                val cx = (old.center.x * old.score + pat.center.x * pat.score) / totalScore
                val cy = (old.center.y * old.score + pat.center.y * pat.score) / totalScore
                val size = (old.size * old.score + pat.size * pat.score) / totalScore
                merged = merged.copy(center = QCPoint(cx, cy), size = size, moduleSize = size / 7.0)
            }
            if (pat.score > merged.score || (merged.corners == null && pat.corners != null)) {
                merged = merged.copy(score = max(merged.score, pat.score), corners = pat.corners ?: merged.corners)
            }
            out[i] = merged
            return
        }
    }
    out.add(pat)
}

/**
 * 扫描整幅二值图，返回按匹配得分降序排列的 Finder 定位候选（含 7×7 外角）。
 * tryHarder 模式追加垂直扫描以覆盖倾斜或低质量码图，并对高分辨率图像做行/列步长抽样。
 * @param bm 二值位矩阵（1 = 黑）。
 * @param tryHarder 是否启用宽松扫描（Balanced / Deep 档为 true）。
 * @return 定位候选列表；无候选返回空列表。
 */
fun qcFindFinderPatterns(
    bm: QCBitMatrix,
    tryHarder: Boolean = false,
    openOuter: Boolean = false
): List<QCConcentricPattern> {
    if (bm.width < 7 || bm.height < 7) return emptyList()
    val rowSkip = when {
        !tryHarder && bm.height >= 400 -> (bm.height / 450).coerceIn(2, 3)
        tryHarder && bm.height >= 2000 -> 2
        else -> 1
    }
    val out = mutableListOf<QCConcentricPattern>()
    var y = 0
    while (y < bm.height) {
        scanLineForPatterns(bm, y, true, tryHarder, openOuter, out)
        y += rowSkip
    }
    if (tryHarder) {
        val colSkip = when {
            bm.width >= 2000 -> 3
            bm.width >= 400 -> 2
            else -> 1
        }
        var x = 0
        while (x < bm.width) {
            scanLineForPatterns(bm, x, false, tryHarder, openOuter, out)
            x += colSkip
        }
    }
    // 过滤屏幕摩尔纹等产生的 1px 级伪定位图案：真实 Finder 至少 7 个小模块，
    // 小于 11px 的候选在实战分辨率下几乎不可能是可解码二维码，且会组合爆炸拖垮三元组筛选。
    out.removeAll { it.size < 11.0 }
    out.sortByDescending { it.score }
    val cornerLimit = minOf(out.size, 256)
    for (i in 0 until cornerLimit) {
        val p = out[i]
        out[i] = p.copy(corners = qcFindConcentricPatternCorners(bm, p.center, p.moduleSize))
    }
    return out
}

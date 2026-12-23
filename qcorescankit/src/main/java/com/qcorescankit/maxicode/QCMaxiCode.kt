/*
 * QCMaxiCode.kt
 * QcoreScanKit-Kotlin
 *
 * MaxiCode（ISO/IEC 16023）图像渲染、检测与公开 API，对应 iOS Core/MaxiCode/QCMaxiCode.m 后半部分。
 * 符号由 30×33 个错位六边形模块组成，带三圈同心定位环与固定定向暗模块；
 * 识别支持 Otsu/自适应二值化、整图与多尺度纹理候选、0/90/180/270 旋转、小角度与透视畸变兜底。
 */
package com.qcorescankit.maxicode

import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.core.imageproc.qcDecodePNG
import com.qcorescankit.core.imageproc.qcEncodePNG
import java.io.File
import java.io.FileOutputStream
import kotlin.math.*

/** 二值图候选区域（像素坐标，闭区间）。 */
private data class MaxiRegion(
    val minX: Int,
    val minY: Int,
    val maxX: Int,
    val maxY: Int,
    val score: Double
)

/** Otsu 全局阈值（1 表示暗色前景）。 */
private fun maxiOtsuThreshold(gray: QCGrayImage): Int {
    val hist = IntArray(256)
    for (p in gray.pix) hist[p.toInt() and 0xFF]++
    val total = gray.width.toLong() * gray.height.toLong()
    if (total <= 0) return 128
    var sumAll = 0L
    for (i in 0 until 256) sumAll += i.toLong() * hist[i]
    var sumBackground = 0L
    var weightBackground = 0L
    var bestVariance = -1.0
    var threshold = 128
    for (i in 0 until 256) {
        weightBackground += hist[i]
        if (weightBackground == 0L) continue
        val weightForeground = total - weightBackground
        if (weightForeground == 0L) break
        sumBackground += i.toLong() * hist[i]
        val meanBackground = sumBackground.toDouble() / weightBackground.toDouble()
        val meanForeground = (sumAll - sumBackground).toDouble() / weightForeground.toDouble()
        val difference = meanBackground - meanForeground
        val variance = weightBackground.toDouble() * weightForeground.toDouble() * difference * difference
        if (variance > bestVariance) {
            bestVariance = variance
            threshold = i + 1
        }
    }
    return threshold
}

/** 按全局阈值生成二值图（1 表示暗色前景）。 */
private fun maxiFillBinary(gray: QCGrayImage, threshold: Int): ByteArray {
    val out = ByteArray(gray.width * gray.height)
    for (i in gray.pix.indices) {
        out[i] = if ((gray.pix[i].toInt() and 0xFF) < threshold) 1 else 0
    }
    return out
}

/**
 * 按局部均值生成自适应二值图，用于反光、阴影和低对比度场景。
 * 积分图使用 32 位前缀和；超大图跳过兜底以避免内存暴涨与溢出。
 * @return 成功返回二值图；图像过大返回 null。
 */
private fun maxiFillAdaptiveBinary(gray: QCGrayImage): ByteArray? {
    val width = gray.width
    val height = gray.height
    if (width <= 0 || height <= 0) return null
    if (width.toLong() * height.toLong() * 255L > Int.MAX_VALUE.toLong()) return null
    val stride = width + 1
    val integral = IntArray((height + 1) * stride)
    for (y in 0 until height) {
        var rowSum = 0
        val prevOff = y * stride
        val currOff = (y + 1) * stride
        for (x in 0 until width) {
            rowSum += gray.pix[y * width + x].toInt() and 0xFF
            integral[currOff + x + 1] = integral[prevOff + x + 1] + rowSum
        }
    }
    var window = maxOf(15, minOf(65, minOf(width, height) / 10))
    if ((window and 1) == 0) window++
    val radius = window / 2
    val out = ByteArray(width * height)
    for (y in 0 until height) {
        val y0 = maxOf(0, y - radius)
        val y1 = minOf(height - 1, y + radius)
        val top = y0 * stride
        val bottom = (y1 + 1) * stride
        for (x in 0 until width) {
            val x0 = maxOf(0, x - radius)
            val x1 = minOf(width - 1, x + radius)
            val sum = integral[bottom + x1 + 1] - integral[bottom + x0] -
                integral[top + x1 + 1] + integral[top + x0]
            val area = (x1 - x0 + 1) * (y1 - y0 + 1)
            val mean = if (area > 0) sum / area else 128
            val t = maxOf(24, floor(mean * 0.88).toInt())
            out[y * width + x] = if ((gray.pix[y * width + x].toInt() and 0xFF) < t) 1 else 0
        }
    }
    return out
}

/** 读取二值图采样点，越界返回 0。 */
private fun maxiBinaryAt(binary: ByteArray, width: Int, height: Int, x: Int, y: Int): Int =
    if (x < 0 || y < 0 || x >= width || y >= height) 0 else binary[y * width + x].toInt()

/**
 * 按符号外接边界采样 30×33 错位六边形模块矩阵。
 * 每个模块中心取十字五点投票（>=3 为黑），支持正向与倒置 180° 的错位方向差异。
 */
private fun maxiSampleMatrix(
    binary: ByteArray,
    width: Int,
    height: Int,
    left: Double,
    top: Double,
    moduleWidth: Double,
    invert: Boolean,
    inverted180: Boolean
): Array<IntArray> {
    val rowStep = moduleWidth * MaxiConst.ROW_STEP_RATIO
    val hexHeight = moduleWidth * MaxiConst.HEX_HEIGHT_RATIO
    val sampleOffset = moduleWidth * 0.18
    val offsets = doubleArrayOf(0.0, 0.0, -sampleOffset, 0.0, sampleOffset, 0.0, 0.0, -sampleOffset, 0.0, sampleOffset)
    val matrix = Array(MaxiConst.HEIGHT) { IntArray(MaxiConst.WIDTH) }
    for (y in 0 until MaxiConst.HEIGHT) {
        for (x in 0 until MaxiConst.WIDTH) {
            val rowShift = if (inverted180) (if ((y and 1) == 0) 0.5 else 0.0)
            else (if ((y and 1) != 0) 0.5 else 0.0)
            val centerX = left + (0.5 + x + rowShift) * moduleWidth
            val centerY = top + hexHeight * 0.5 + y * rowStep
            var votes = 0
            for (k in 0 until 5) {
                val px = floor(centerX + offsets[k * 2]).toInt()
                val py = floor(centerY + offsets[k * 2 + 1]).toInt()
                votes += maxiBinaryAt(binary, width, height, px, py)
            }
            var dark = if (votes >= 3) 1 else 0
            if (invert) dark = 1 - dark
            matrix[y][x] = dark
        }
    }
    return matrix
}

/** 计算二值图前景包围盒；无前景返回 null。 */
private fun maxiBinaryBounds(binary: ByteArray, width: Int, height: Int): IntArray? {
    var x0 = width; var y0 = height; var x1 = -1; var y1 = -1
    for (y in 0 until height) {
        val off = y * width
        for (x in 0 until width) {
            if (binary[off + x] == 0.toByte()) continue
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
        }
    }
    if (x1 < x0 || y1 < y0) return null
    return intArrayOf(x0, y0, x1, y1)
}

/**
 * 在已裁剪且仅包含符号的二值图中尝试解码（正向、180°、反色）。
 * 基于前景包围盒推算模块宽度，在 ±6% 范围内 18 步搜索，并锚定上/右或下/左边界。
 */
private fun maxiDecodeBinaryExact(binary: ByteArray, width: Int, height: Int): QCMaxiCodeResult? {
    val bounds = maxiBinaryBounds(binary, width, height) ?: return null
    val (minX, minY, maxX, maxY) = bounds
    val boxWidth = maxX - minX + 1
    val boxHeight = maxY - minY + 1
    if (boxWidth < 24 || boxHeight < 24) return null
    var moduleLow = maxOf(boxWidth / 30.4, boxHeight / 29.2)
    var moduleHigh = minOf(boxWidth / 29.6, boxHeight / 28.5)
    if (moduleLow > moduleHigh) {
        val mid = (moduleLow + moduleHigh) * 0.5
        moduleLow = mid * 0.94
        moduleHigh = mid * 1.06
    }
    for (step in 0 until 18) {
        val moduleWidth = moduleLow + (moduleHigh - moduleLow) * (step / 17.0)
        val symbolWidth = MaxiConst.BOUNDING_WIDTH_MODULES * moduleWidth
        val symbolHeight = MaxiConst.SYMBOL_HEIGHT_MODULES * moduleWidth

        // 锚点上边/右边：正向符号（右上定向暗模块贴边）
        for (offsetIndex in 0 until 2) {
            val right = (maxX + 1).toDouble() + (if (offsetIndex == 0) 0.0 else 0.5 * moduleWidth)
            val left = right - symbolWidth
            val top = minY.toDouble()
            val bottom = top + symbolHeight
            val matrix = maxiSampleMatrix(binary, width, height, left, top, moduleWidth, false, false)
            if (maxiMatrixOrientationMatches(matrix)) {
                val quad = QCMaxiCodeQuad(
                    QCMaxiCodePoint(left, top), QCMaxiCodePoint(right, top),
                    QCMaxiCodePoint(right, bottom), QCMaxiCodePoint(left, bottom)
                )
                try { return maxiDecodeMatrix(matrix, quad) } catch (_: QCMaxiCodeException) { /* 继续搜索 */ }
            }
        }

        // 锚点下边/左边：倒置 180° 符号
        for (offsetIndex in 0 until 2) {
            val left = minX.toDouble() - (if (offsetIndex == 0) 0.0 else 0.5 * moduleWidth)
            val right = left + symbolWidth
            val bottom = (maxY + 1).toDouble()
            val top = bottom - symbolHeight
            val matrix = maxiSampleMatrix(binary, width, height, left, top, moduleWidth, false, true)
            if (maxiMatrixOrientationMatches(matrix)) {
                val quad = QCMaxiCodeQuad(
                    QCMaxiCodePoint(left, top), QCMaxiCodePoint(right, top),
                    QCMaxiCodePoint(right, bottom), QCMaxiCodePoint(left, bottom)
                )
                try { return maxiDecodeMatrix(matrix, quad) } catch (_: QCMaxiCodeException) { /* 继续搜索 */ }
            }
        }
    }

    // 反色图兜底
    val inverted = ByteArray(width * height) { (1 - binary[it].toInt()).toByte() }
    val invBounds = maxiBinaryBounds(inverted, width, height) ?: return null
    val (iminX, iminY, imaxX, imaxY) = invBounds
    val iw = imaxX - iminX + 1
    val ih = imaxY - iminY + 1
    if (iw >= 24 && ih >= 24) {
        var low = maxOf(iw / 30.4, ih / 29.2)
        var high = minOf(iw / 29.6, ih / 28.5)
        if (low > high) {
            val mid = (low + high) * 0.5
            low = mid * 0.94
            high = mid * 1.06
        }
        for (step in 0 until 10) {
            val moduleWidth = low + (high - low) * (step / 9.0)
            val symbolWidth = MaxiConst.BOUNDING_WIDTH_MODULES * moduleWidth
            val symbolHeight = MaxiConst.SYMBOL_HEIGHT_MODULES * moduleWidth
            val right = (imaxX + 1).toDouble()
            val left = right - symbolWidth
            val top = iminY.toDouble()
            val bottom = top + symbolHeight
            val matrix = maxiSampleMatrix(inverted, width, height, left, top, moduleWidth, true, false)
            if (maxiMatrixOrientationMatches(matrix)) {
                val quad = QCMaxiCodeQuad(
                    QCMaxiCodePoint(left, top), QCMaxiCodePoint(right, top),
                    QCMaxiCodePoint(right, bottom), QCMaxiCodePoint(left, bottom)
                )
                try { return maxiDecodeMatrix(matrix, quad) } catch (_: QCMaxiCodeException) { /* 继续搜索 */ }
            }
        }
    }
    return null
}

/** 按任意角度顺时针旋转二值图并扩展画布，用于修正手持倾斜。 */
private fun maxiRotateBinaryArbitrary(src: ByteArray, width: Int, height: Int, degrees: Double): ByteArray? {
    val rad = abs(degrees) * PI / 180.0
    val c = cos(rad); val s = sin(rad)
    val destWidth = ceil(width * c + height * s).toInt() + 2
    val destHeight = ceil(width * s + height * c).toInt() + 2
    if (destWidth < 1 || destHeight < 1 || destWidth > 4096 || destHeight > 4096) return null
    val dest = ByteArray(destWidth * destHeight)
    val angle = degrees * PI / 180.0
    val cosA = cos(angle); val sinA = sin(angle)
    val srcCx = (width - 1.0) * 0.5
    val srcCy = (height - 1.0) * 0.5
    val dstCx = (destWidth - 1.0) * 0.5
    val dstCy = (destHeight - 1.0) * 0.5
    for (y in 0 until destHeight) {
        val dy = y - dstCx
        for (x in 0 until destWidth) {
            val dx = x - dstCx
            val sx = cosA * dx + sinA * dy + srcCx
            val sy = -sinA * dx + cosA * dy + srcCy
            val ix = floor(sx + 0.5).toInt()
            val iy = floor(sy + 0.5).toInt()
            if (ix in 0 until width && iy in 0 until height) {
                dest[y * destWidth + x] = src[iy * width + ix]
            }
        }
    }
    return dest
}

/** 对二值图执行小幅剪切与透视缩放逆变换，修正手持斜拍与轻微梯形畸变。 */
private fun maxiWarpBinaryAffine(
    src: ByteArray,
    width: Int,
    height: Int,
    shearX: Double,
    shearY: Double,
    perspective: Double
): ByteArray? {
    if (width <= 2 || height <= 2) return null
    val dest = ByteArray(width * height)
    val cx = (width - 1.0) * 0.5
    val cy = (height - 1.0) * 0.5
    for (y in 0 until height) {
        val ty = y.toDouble() / (height - 1)
        val scale = 1.0 + perspective * (0.5 - ty)
        if (scale < 0.4 || scale > 2.5) continue
        val dy = y - cy
        for (x in 0 until width) {
            val dx = (x - cx) / scale
            val sx = dx - shearX * dy
            val sy = dy - shearY * dx
            val ix = floor(sx + cx + 0.5).toInt()
            val iy = floor(sy + cy + 0.5).toInt()
            if (ix in 0 until width && iy in 0 until height) {
                dest[y * width + x] = src[iy * width + ix]
            }
        }
    }
    return dest
}

/** 对裁剪图按 0°/90°/270° 及可选小角度、剪切、梯形矫正后尝试解码（180° 由 Exact 内部覆盖）。 */
private fun maxiDecodeBinaryCropRotations(
    crop: ByteArray,
    width: Int,
    height: Int,
    allowSmallAngles: Boolean
): QCMaxiCodeResult? {
    maxiDecodeBinaryExact(crop, width, height)?.let { return it }
    val rotatedWidth = height
    val rotatedHeight = width
    var rotated = ByteArray(width * height)
    // 顺时针 90°：dstX = height - 1 - y, dstY = x
    for (y in 0 until height) for (x in 0 until width) {
        rotated[x * rotatedWidth + (height - 1 - y)] = crop[y * width + x]
    }
    maxiDecodeBinaryExact(rotated, rotatedWidth, rotatedHeight)?.let { return it }
    // 逆时针 90°：dstX = y, dstY = width - 1 - x
    for (y in 0 until height) for (x in 0 until width) {
        rotated[(width - 1 - x) * rotatedWidth + y] = crop[y * width + x]
    }
    val result90 = maxiDecodeBinaryExact(rotated, rotatedWidth, rotatedHeight)
    rotated = ByteArray(0)
    if (result90 != null || !allowSmallAngles) return result90
    // 小角度倾斜兜底：仅对排序靠前的候选执行，避免空白帧重复开销
    val angles = doubleArrayOf(-15.0, -12.0, -9.0, -6.0, -3.0, 3.0, 6.0, 9.0, 12.0, 15.0)
    for (angle in angles) {
        val tilted = maxiRotateBinaryArbitrary(crop, width, height, angle) ?: continue
        val dw = ceil(width * abs(cos(angle * PI / 180.0)) + height * abs(sin(angle * PI / 180.0))).toInt() + 2
        maxiDecodeBinaryExact(tilted, dw, tilted.size / dw)?.let { return it }
    }
    // 轻微剪切兜底：修正手持斜拍造成的仿射畸变
    val shears = doubleArrayOf(-0.08, 0.08)
    for (shear in shears) {
        for (axis in 0 until 2) {
            val warped = maxiWarpBinaryAffine(crop, width, height,
                if (axis == 0) shear else 0.0, if (axis == 1) shear else 0.0, 0.0) ?: continue
            maxiDecodeBinaryExact(warped, width, height)?.let { return it }
        }
    }
    // 轻微梯形透视兜底
    for (perspective in doubleArrayOf(-0.16, -0.10, 0.10, 0.16)) {
        val warped = maxiWarpBinaryAffine(crop, width, height, 0.0, 0.0, perspective) ?: continue
        maxiDecodeBinaryExact(warped, width, height)?.let { return it }
    }
    return null
}

/** 对二值图中的指定矩形候选区域解码，支持 0/90/270 旋转。 */
private fun maxiDecodeBinaryRegion(
    binary: ByteArray,
    width: Int,
    height: Int,
    region: MaxiRegion,
    allowSmallAngles: Boolean
): QCMaxiCodeResult? {
    val minX = maxOf(0, region.minX)
    val minY = maxOf(0, region.minY)
    val maxX = minOf(width - 1, region.maxX)
    val maxY = minOf(height - 1, region.maxY)
    val cropWidth = maxX - minX + 1
    val cropHeight = maxY - minY + 1
    if (cropWidth < 32 || cropHeight < 32 || cropWidth > 4096 || cropHeight > 4096) return null
    val crop = ByteArray(cropWidth * cropHeight)
    for (y in 0 until cropHeight) {
        System.arraycopy(binary, (minY + y) * width + minX, crop, y * cropWidth, cropWidth)
    }
    return maxiDecodeBinaryCropRotations(crop, cropWidth, cropHeight, allowSmallAngles)
}

/**
 * 从复杂背景中提取近似方形的高密度暗模块团块，作为 MaxiCode 候选区域。
 * 按 cellSize 划分密度网格，3×3 平滑后保留 0.10..0.88 的活跃单元，BFS 连通域并按评分降序输出。
 */
private fun maxiCollectRegions(binary: ByteArray, width: Int, height: Int, cellSizeIn: Int): List<MaxiRegion> {
    val cellSize = maxOf(2, cellSizeIn)
    val cols = (width + cellSize - 1) / cellSize
    val rows = (height + cellSize - 1) / cellSize
    if (cols <= 0 || rows <= 0) return emptyList()
    val rawDensity = FloatArray(cols * rows)
    val smoothDensity = FloatArray(cols * rows)
    val active = ByteArray(cols * rows)
    val visited = ByteArray(cols * rows)
    for (gy in 0 until rows) {
        val y0 = gy * cellSize
        val y1 = minOf(height, y0 + cellSize)
        for (gx in 0 until cols) {
            val x0 = gx * cellSize
            val x1 = minOf(width, x0 + cellSize)
            var dark = 0
            for (y in y0 until y1) {
                val off = y * width
                for (x in x0 until x1) if (binary[off + x] != 0.toByte()) dark++
            }
            val area = maxOf(1, (x1 - x0) * (y1 - y0))
            rawDensity[gy * cols + gx] = dark.toFloat() / area.toFloat()
        }
    }
    for (gy in 0 until rows) {
        for (gx in 0 until cols) {
            var sum = 0.0f
            var count = 0
            for (dy in -1..1) {
                val ny = gy + dy
                if (ny !in 0 until rows) continue
                for (dx in -1..1) {
                    val nx = gx + dx
                    if (nx !in 0 until cols) continue
                    sum += rawDensity[ny * cols + nx]
                    count++
                }
            }
            val smoothed = if (count > 0) sum / count else 0.0f
            smoothDensity[gy * cols + gx] = smoothed
            active[gy * cols + gx] = if (smoothed >= 0.10f && smoothed <= 0.88f) 1 else 0
        }
    }
    val regions = ArrayList<MaxiRegion>(16)
    val queue = IntArray(cols * rows)
    val dx4 = intArrayOf(1, -1, 0, 0)
    val dy4 = intArrayOf(0, 0, 1, -1)
    for (gy in 0 until rows) {
        for (gx in 0 until cols) {
            val start = gy * cols + gx
            if (active[start] == 0.toByte() || visited[start] != 0.toByte()) continue
            var head = 0; var tail = 0
            queue[tail++] = start
            visited[start] = 1
            var minCellX = gx; var maxCellX = gx; var minCellY = gy; var maxCellY = gy
            var cells = 0
            while (head < tail) {
                val idx = queue[head++]
                val cy = idx / cols
                val cx = idx - cy * cols
                cells++
                if (cx < minCellX) minCellX = cx
                if (cx > maxCellX) maxCellX = cx
                if (cy < minCellY) minCellY = cy
                if (cy > maxCellY) maxCellY = cy
                for (k in 0 until 4) {
                    val nx = cx + dx4[k]
                    val ny = cy + dy4[k]
                    if (nx !in 0 until cols || ny !in 0 until rows) continue
                    val nidx = ny * cols + nx
                    if (active[nidx] == 0.toByte() || visited[nidx] != 0.toByte()) continue
                    visited[nidx] = 1
                    queue[tail++] = nidx
                }
            }
            val cellW = maxCellX - minCellX + 1
            val cellH = maxCellY - minCellY + 1
            if (cellW < 4 || cellH < 4) continue
            val pixelX0 = minCellX * cellSize
            val pixelY0 = minCellY * cellSize
            val pixelX1 = minOf(width - 1, (maxCellX + 1) * cellSize - 1)
            val pixelY1 = minOf(height - 1, (maxCellY + 1) * cellSize - 1)
            val pixelW = pixelX1 - pixelX0 + 1
            val pixelH = pixelY1 - pixelY0 + 1
            if (pixelW < 48 || pixelH < 48) continue
            val ratio = cellW.toDouble() / cellH.toDouble()
            if (ratio < 0.45 || ratio > 2.2) continue
            val fill = cells.toDouble() / (cellW * cellH).toDouble()
            if (fill < 0.22) continue
            val imageArea = width.toDouble() * height.toDouble()
            val regionArea = pixelW.toDouble() * pixelH.toDouble()
            if (regionArea > imageArea * 0.80 && fill < 0.65) continue
            val aspectPenalty = 1.0 + abs(ln(ratio))
            val score = cells * fill / aspectPenalty
            regions.add(MaxiRegion(pixelX0, pixelY0, pixelX1, pixelY1, score))
        }
    }
    return regions.sortedByDescending { it.score }
}

/** 在复杂背景中定位并解码单个 MaxiCode：先整图快速路径，再多尺度候选裁剪与旋转解码。 */
private fun maxiDecodeBinary(binary: ByteArray, width: Int, height: Int): QCMaxiCodeResult? {
    maxiDecodeBinaryExact(binary, width, height)?.let { return it }
    val minDimension = minOf(width, height)
    val baseCellSize = maxOf(2, minDimension / 180)
    val cellSizes = intArrayOf(baseCellSize, maxOf(2, baseCellSize * 2), maxOf(2, baseCellSize / 2))
    val seen = HashSet<Int>()
    for (cellSize in cellSizes) {
        if (!seen.add(cellSize)) continue
        val regions = maxiCollectRegions(binary, width, height, cellSize)
        for ((i, region) in regions.take(8).withIndex()) {
            val allowSmallAngles = i < 2
            maxiDecodeBinaryRegion(binary, width, height, region, allowSmallAngles)?.let { return it }
            val padding = cellSize * 2
            val expanded = MaxiRegion(
                maxOf(0, region.minX - padding), maxOf(0, region.minY - padding),
                minOf(width - 1, region.maxX + padding), minOf(height - 1, region.maxY + padding),
                region.score
            )
            if (expanded != region) {
                maxiDecodeBinaryRegion(binary, width, height, expanded, false)?.let { return it }
            }
        }
    }
    return null
}

/**
 * 将 30×33 模块矩阵渲染为带静区的 8 位灰度图。
 * 六边形模块采用平顶六边形光栅化：宽 = moduleWidth，高 = moduleWidth * 2/sqrt(3)，奇数行右移半格。
 * @param matrix 模块矩阵（1=黑）。
 * @param scale 模块宽度（像素）。
 * @param quietZone 静区宽度（模块数）。
 * @return 新生成的灰度图；输出尺寸非法抛 INVALID_ARGUMENT。
 */
private fun maxiRenderMatrix(matrix: Array<IntArray>, scale: Int, quietZone: Int): QCGrayImage {
    val moduleWidth = scale.toDouble()
    val rowStep = moduleWidth * MaxiConst.ROW_STEP_RATIO
    val hexHeight = moduleWidth * MaxiConst.HEX_HEIGHT_RATIO
    val margin = quietZone * moduleWidth
    val outWidth = ceil(MaxiConst.SYMBOL_WIDTH_MODULES * moduleWidth + margin * 2.0).toInt()
    val outHeight = ceil(MaxiConst.SYMBOL_HEIGHT_MODULES * moduleWidth + margin * 2.0).toInt()
    if (outWidth <= 0 || outHeight <= 0 || outWidth > 4096 || outHeight > 4096) {
        throw QCMaxiCodeException(QCMaxiCodeErrorCode.INVALID_ARGUMENT, "MaxiCode 生成失败：输出尺寸非法。")
    }
    val gray = QCGrayImage(outWidth, outHeight)
    gray.pix.fill((-1).toByte())
    val radius = hexHeight * 0.5
    val halfWidth = moduleWidth * 0.5
    val slant = sqrt(3.0)
    for (y in 0 until MaxiConst.HEIGHT) {
        for (x in 0 until MaxiConst.WIDTH) {
            if (matrix[y][x] == 0) continue
            val centerX = margin + (0.5 + x + (if ((y and 1) != 0) 0.5 else 0.0)) * moduleWidth
            val centerY = margin + hexHeight * 0.5 + y * rowStep
            val minPX = maxOf(0, floor(centerX - halfWidth).toInt() - 1)
            val maxPX = minOf(outWidth - 1, ceil(centerX + halfWidth).toInt() + 1)
            val minPY = maxOf(0, floor(centerY - radius).toInt() - 1)
            val maxPY = minOf(outHeight - 1, ceil(centerY + radius).toInt() + 1)
            for (py in minPY..maxPY) {
                val dy = abs(py + 0.5 - centerY)
                for (px in minPX..maxPX) {
                    val dx = abs(px + 0.5 - centerX)
                    if (dx <= halfWidth && dy <= radius - dx / slant) {
                        gray.pix[py * outWidth + px] = 0
                    }
                }
            }
        }
    }
    return gray
}

/** MaxiCode（ISO/IEC 16023）生成与识别公开 API。 */
object QCMaxiCode {
    /**
     * 按指定模式生成 MaxiCode 灰度位图（带白色静区）。
     * @param text 待编码文本，不能为空；字符集为 ISO-8859-1。
     * @param opts 生成选项，默认 Mode 4、scale 8、quietZone 2。
     * @return 新生成的灰度图。
     * @throws QCMaxiCodeException 文本非法、超出容量或参数非法时抛出。
     */
    fun createGrayImage(text: String, opts: QCMaxiCodeGenerateOptions = QCMaxiCodeGenerateOptions.defaultOptions()): QCGrayImage {
        val codewords = maxiEncodeCodewords(text, opts)
        val matrix = maxiPlaceCodewords(codewords)
        return maxiRenderMatrix(matrix, opts.scale, opts.quietZone)
    }

    /**
     * 生成带 MaxiCode 的 PNG 图片数据，编码规则与 createGrayImage 一致。
     * @param text 待编码文本。
     * @param opts 生成选项。
     * @return PNG 字节数组。
     */
    fun generatePNGData(text: String, opts: QCMaxiCodeGenerateOptions = QCMaxiCodeGenerateOptions.defaultOptions()): ByteArray =
        qcEncodePNG(createGrayImage(text, opts))

    /**
     * 生成 MaxiCode PNG 并保存为文件；已存在同名文件会被覆盖。
     * @param text 待编码文本。
     * @param filePath 输出 PNG 文件路径，不能为空。
     * @param opts 生成选项。
     */
    fun writePNGDataToFile(
        text: String,
        filePath: String,
        opts: QCMaxiCodeGenerateOptions = QCMaxiCodeGenerateOptions.defaultOptions()
    ) {
        if (filePath.isEmpty()) {
            throw QCMaxiCodeException(QCMaxiCodeErrorCode.INVALID_ARGUMENT, "MaxiCode 写出失败：文件路径不能为空。")
        }
        val png = generatePNGData(text, opts)
        try {
            val target = File(filePath)
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { it.write(png) }
        } catch (e: Exception) {
            throw QCMaxiCodeException(QCMaxiCodeErrorCode.IMAGE_WRITE, e.message ?: QCMaxiCodeErrorCode.IMAGE_WRITE.defaultMessage)
        }
    }

    /**
     * 直接解码 8 位灰度图中的 MaxiCode。
     * 先按 Otsu 全局阈值二值化，失败时再尝试局部均值自适应二值化；
     * 面向清晰、正向或倒置的单个 MaxiCode，并支持 90°/270° 旋转与小角度/透视兜底。
     * @param gray 输入灰度图，不能为空。
     * @return 解码结果；未找到或校验失败抛 NOT_FOUND / DECODE_FAILED。
     */
    fun decodeGray(gray: QCGrayImage?): QCMaxiCodeResult {
        if (gray == null || gray.isEmpty) throw QCMaxiCodeException(QCMaxiCodeErrorCode.NIL_IMAGE)
        val otsu = maxiFillBinary(gray, maxiOtsuThreshold(gray))
        var lastError = QCMaxiCodeErrorCode.NOT_FOUND
        try {
            return maxiDecodeBinary(otsu, gray.width, gray.height)
                ?: throw QCMaxiCodeException(QCMaxiCodeErrorCode.NOT_FOUND)
        } catch (e: QCMaxiCodeException) {
            lastError = e.errorCode
        }
        val adaptive = maxiFillAdaptiveBinary(gray)
        if (adaptive != null) {
            try {
                return maxiDecodeBinary(adaptive, gray.width, gray.height)
                    ?: throw QCMaxiCodeException(lastError)
            } catch (e: QCMaxiCodeException) {
                throw QCMaxiCodeException(e.errorCode, e.message ?: e.errorCode.defaultMessage)
            }
        }
        throw QCMaxiCodeException(lastError)
    }

    /**
     * 从 PNG 图片字节数据中解码 MaxiCode。
     * @param data PNG 字节数组，不能为空。
     * @return 解码结果。
     */
    fun decodeData(data: ByteArray?): QCMaxiCodeResult {
        if (data == null || data.isEmpty()) throw QCMaxiCodeException(QCMaxiCodeErrorCode.NIL_IMAGE)
        val gray = qcDecodePNG(data)
        if (gray.isEmpty) throw QCMaxiCodeException(QCMaxiCodeErrorCode.IMAGE_READ)
        return decodeGray(gray)
    }

    /**
     * 从 PNG 文件路径中解码 MaxiCode。
     * @param path 文件路径。
     * @return 解码结果；读取失败抛 IMAGE_READ。
     */
    fun decodeFile(path: String): QCMaxiCodeResult {
        val data = try { File(path).readBytes() } catch (e: Exception) {
            throw QCMaxiCodeException(QCMaxiCodeErrorCode.IMAGE_READ, e.message ?: QCMaxiCodeErrorCode.IMAGE_READ.defaultMessage)
        }
        return decodeData(data)
    }
}

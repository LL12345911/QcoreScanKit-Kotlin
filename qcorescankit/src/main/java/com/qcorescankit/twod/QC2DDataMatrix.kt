/*
 * QC2DDataMatrix.kt
 * QcoreScanKit-Kotlin
 *
 * Data Matrix ECC 200（ISO/IEC 16022）纯 Kotlin 等价移植，
 * 对应 iOS Core/TwoD/QC2DEncode.m 中的 Data Matrix 编码器，并补充纯 Kotlin 解码闭环。
 * 支持 10×10 至 52×52 全部标准正方形符号（1 或 2 个 Reed-Solomon 分块），
 * GF(256) 本原多项式 0x12D（与 QR 的 0x11D 不同），ASCII 紧凑编码与 ECI 26 UTF-8 载荷。
 */
package com.qcorescankit.twod

import com.qcorescankit.core.geom.QCPoint
import com.qcorescankit.core.imageproc.QCBitMatrix
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.core.imageproc.qcGlobalOtsuBinarizer
import kotlin.math.*

/** Data Matrix ECC 200 标准正方形符号规格。 */
data class QC2DDMSymbol(
    /** 符号边长（模块）。 */
    val symbolSize: Int,
    /** 单个数据区边长（模块，不含边框）。 */
    val dataRegionSize: Int,
    /** 每边数据区数量。 */
    val regions: Int,
    /** 数据码字容量。 */
    val dataCapacity: Int,
    /** 纠错码字容量。 */
    val eccCapacity: Int,
    /** Reed-Solomon 分块数量；52×52 为 2 块，其余为 1 块。 */
    val rsBlocks: Int
)

/** 按容量升序排列的 15 种标准正方形符号（10×10 至 52×52）。 */
val QC2DDM_SYMBOLS: List<QC2DDMSymbol> = listOf(
    QC2DDMSymbol(10, 8, 1, 3, 5, 1),
    QC2DDMSymbol(12, 10, 1, 5, 7, 1),
    QC2DDMSymbol(14, 12, 1, 8, 10, 1),
    QC2DDMSymbol(16, 14, 1, 12, 12, 1),
    QC2DDMSymbol(18, 16, 1, 18, 14, 1),
    QC2DDMSymbol(20, 18, 1, 22, 18, 1),
    QC2DDMSymbol(22, 20, 1, 30, 20, 1),
    QC2DDMSymbol(24, 22, 1, 36, 24, 1),
    QC2DDMSymbol(26, 24, 1, 44, 28, 1),
    QC2DDMSymbol(32, 14, 2, 62, 36, 1),
    QC2DDMSymbol(36, 16, 2, 86, 42, 1),
    QC2DDMSymbol(40, 18, 2, 114, 48, 1),
    QC2DDMSymbol(44, 20, 2, 144, 56, 1),
    QC2DDMSymbol(48, 22, 2, 174, 68, 1),
    QC2DDMSymbol(52, 24, 2, 204, 84, 2)
)

/** Data Matrix 有限域表（本原多项式 0x12D），初始化后只读。 */
private val DM_GF: Pair<IntArray, IntArray> = run {
    val exp = IntArray(512)
    val log = IntArray(256)
    var p = 1
    for (i in 0 until 255) {
        exp[i] = p
        log[p] = i
        p = p shl 1
        if ((p and 0x100) != 0) p = p xor 0x12D
    }
    for (i in 255 until 512) exp[i] = exp[i - 255]
    Pair(exp, log)
}

/** GF(256) 乘法（0x12D）。 */
private fun dmMul(a: Int, b: Int): Int {
    if (a == 0 || b == 0) return 0
    return DM_GF.first[DM_GF.second[a] + DM_GF.second[b]]
}

/**
 * 计算 Data Matrix ECC 200 单块 Reed-Solomon 纠错码字。
 * 与 iOS QC2DDMComputeECC 完全等价：生成多项式根为 α^1..α^eccLen，按 LFSR 逐码字推进。
 * @param data 数据码字数组。
 * @param dataLen 参与计算的数据码字数量。
 * @param eccLen 输出纠错码字数量，范围 1..254。
 * @return 长度 eccLen 的纠错码字数组。
 */
private fun dmComputeECC(data: ByteArray, dataLen: Int, eccLen: Int): ByteArray {
    val ecc = ByteArray(eccLen)
    if (dataLen <= 0 || eccLen <= 0 || eccLen >= 255) return ecc
    val g = IntArray(256)
    val next = IntArray(256)
    g[0] = 1
    var gLen = 1
    for (k in 1..eccLen) {
        val root = DM_GF.first[k]
        next.fill(0)
        for (i in 0 until gLen) {
            next[i] = next[i] xor g[i]
            next[i + 1] = next[i + 1] xor dmMul(g[i], root)
        }
        System.arraycopy(next, 0, g, 0, gLen + 1)
        gLen++
    }
    for (i in 0 until dataLen) {
        val factor = (data[i].toInt() and 0xFF) xor (ecc[0].toInt() and 0xFF)
        if (eccLen > 1) System.arraycopy(ecc, 1, ecc, 0, eccLen - 1)
        ecc[eccLen - 1] = 0
        if (factor != 0) {
            for (j in 0 until eccLen) {
                ecc[j] = (ecc[j].toInt() xor dmMul(g[j + 1], factor)).toByte()
            }
        }
    }
    return ecc
}

/**
 * Utah 形状 8 个模块的相对偏移（依次为位 1..8，即码字 MSB..LSB），偏移为 (行, 列)。
 */
private val DM_UTAH_OFFSETS = arrayOf(
    -2 to -2, -2 to -1, -1 to -2, -1 to -1, -1 to 0, 0 to -2, 0 to -1, 0 to 0
)

/** 将越界的原始 (row, col) 按 ISO/IEC 16022 Annex F 折返到数据区，越界不可恢复时返回 null。 */
private fun dmModuleCoord(rows: Int, cols: Int, rowIn: Int, colIn: Int): Pair<Int, Int>? {
    var row = rowIn
    var col = colIn
    if (row < 0) {
        row += rows
        col += 4 - ((rows + 4) % 8)
    }
    if (col < 0) {
        col += cols
        row += 4 - ((cols + 4) % 8)
    }
    if (row < 0 || row >= rows || col < 0 || col >= cols) return null
    return row to col
}

/** 生成四个特殊角码字的 8 个原始模块坐标。 */
private fun dmCornerCoords(kind: Int, rows: Int, cols: Int): Array<Pair<Int, Int>> = when (kind) {
    1 -> arrayOf(
        rows - 1 to 0, rows - 1 to 1, rows - 1 to 2,
        0 to cols - 2, 0 to cols - 1, 1 to cols - 1, 2 to cols - 1, 3 to cols - 1
    )
    2 -> arrayOf(
        rows - 3 to 0, rows - 2 to 0, rows - 1 to 0,
        0 to cols - 4, 0 to cols - 3, 0 to cols - 2, 0 to cols - 1, 1 to cols - 1
    )
    3 -> arrayOf(
        rows - 3 to 0, rows - 2 to 0, rows - 1 to 0,
        0 to cols - 2, 0 to cols - 1, 1 to cols - 1, 2 to cols - 1, 3 to cols - 1
    )
    else -> arrayOf(
        rows - 1 to 0, rows - 1 to cols - 1,
        0 to cols - 3, 0 to cols - 2, 0 to cols - 1,
        1 to cols - 3, 1 to cols - 2, 1 to cols - 1
    )
}

/** 执行 ISO/IEC 16022 Annex F 的蛇形数据区遍历，依次回调每个码字的 8 个原始模块坐标。 */
private fun dmTraverse(rows: Int, cols: Int, hasBit: (Int, Int) -> Boolean, visit: (Int, Array<Pair<Int, Int>>) -> Unit) {
    var pos = 0
    var row = 4
    var col = 0
    do {
        if (row == rows && col == 0) visit(pos++, dmCornerCoords(1, rows, cols))
        if (row == rows - 2 && col == 0 && (cols % 4) != 0) visit(pos++, dmCornerCoords(2, rows, cols))
        if (row == rows - 2 && col == 0 && (cols % 8) == 4) visit(pos++, dmCornerCoords(3, rows, cols))
        if (row == rows + 4 && col == 2 && (cols % 8) == 0) visit(pos++, dmCornerCoords(4, rows, cols))
        do {
            if (row < rows && col >= 0 && !hasBit(col, row)) {
                visit(pos++, Array(8) { k ->
                    val o = DM_UTAH_OFFSETS[k]
                    (row + o.first) to (col + o.second)
                })
            }
            row -= 2
            col += 2
        } while (row >= 0 && col < cols)
        row += 1
        col += 3
        do {
            if (row >= 0 && col < cols && !hasBit(col, row)) {
                visit(pos++, Array(8) { k ->
                    val o = DM_UTAH_OFFSETS[k]
                    (row + o.first) to (col + o.second)
                })
            }
            row += 2
            col -= 2
        } while (row < rows && col >= 0)
        row += 3
        col += 1
    } while (row < rows || col < cols)
}

/**
 * 将 UTF-8 文本编码为 Data Matrix 数据码字并补齐填充码字。
 * 连续两位数字压缩为 130..229；ASCII 字符编码为 value+1；非 ASCII 字节在 ECI 26 段下编码为 235, value-127。
 * @param text 输入文本。
 * @param symbol 目标符号规格。
 * @return 长度等于 symbol.dataCapacity 的数据码字数组；文本超长返回 null。
 */
private fun dmEncodeDataCodewords(text: String, symbol: QC2DDMSymbol): ByteArray? {
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.isEmpty() || bytes.size > 408) return null
    var hasNonASCII = false
    for (b in bytes) if ((b.toInt() and 0xFF) > 127) { hasNonASCII = true; break }
    val temp = ByteArray(bytes.size * 2 + 3)
    var count = 0
    if (hasNonASCII) {
        // ECI 26 声明 UTF-8 载荷，避免解码端按 Latin-1 解释非 ASCII 字节
        temp[count++] = 241.toByte()
        temp[count++] = 27.toByte()
    }
    var i = 0
    while (i < bytes.size) {
        val v = bytes[i].toInt() and 0xFF
        if (v in '0'.code..'9'.code && i + 1 < bytes.size &&
            (bytes[i + 1].toInt() and 0xFF) in '0'.code..'9'.code
        ) {
            val number = (v - '0'.code) * 10 + ((bytes[i + 1].toInt() and 0xFF) - '0'.code)
            temp[count++] = (130 + number).toByte()
            i++
        } else if (v <= 127) {
            temp[count++] = (v + 1).toByte()
        } else {
            temp[count++] = 235.toByte()
            temp[count++] = (v - 128 + 1).toByte()
        }
        if (count > 408) break
        i++
    }
    if (count > symbol.dataCapacity) return null
    val out = ByteArray(symbol.dataCapacity)
    System.arraycopy(temp, 0, out, 0, count)
    var pos = count
    if (pos < symbol.dataCapacity) {
        out[pos++] = 129.toByte()
        while (pos < symbol.dataCapacity) {
            val position = pos + 1
            val pseudoRandom = ((149 * position) % 253) + 1
            var value = 129 + pseudoRandom
            if (value > 254) value -= 254
            out[pos++] = value.toByte()
        }
    }
    return out
}

/**
 * 将文本编码为 Data Matrix ECC 200 模块矩阵（1 = 黑，0 = 白）。
 * 自动选择最小可容纳的标准符号，生成数据码字、RS 纠错码字、按 Annex F 放置并叠加定位边框与时钟线。
 * @param text 输入文本，不能为空。
 * @param symbol 可选强制符号规格；null 时自动选择。
 * @return Pair(模块矩阵, 符号规格)；文本为空或超长返回 null。
 */
fun qc2DDMEncodeMatrix(text: String, symbol: QC2DDMSymbol? = null): Pair<BooleanArray, QC2DDMSymbol>? {
    if (text.isEmpty()) return null
    val utf8 = text.toByteArray(Charsets.UTF_8)
    if (utf8.isEmpty()) return null
    // 先估算编码后码字数以选出最小符号
    var initialCount = 0
    var hasNonASCII = false
    var i = 0
    while (i < utf8.size) {
        val v = utf8[i].toInt() and 0xFF
        if (v in '0'.code..'9'.code && i + 1 < utf8.size &&
            (utf8[i + 1].toInt() and 0xFF) in '0'.code..'9'.code
        ) {
            initialCount++
            i++
        } else if (v <= 127) {
            initialCount++
        } else {
            initialCount += 2
            hasNonASCII = true
        }
        i++
    }
    if (hasNonASCII) initialCount += 2
    val chosen = symbol ?: QC2DDM_SYMBOLS.firstOrNull { it.dataCapacity >= initialCount } ?: return null
    val dataCodewords = dmEncodeDataCodewords(text, chosen) ?: return null
    val dataCap = chosen.dataCapacity
    val eccCap = chosen.eccCapacity
    val allCodewords = ByteArray(dataCap + eccCap)
    if (chosen.rsBlocks <= 1) {
        System.arraycopy(dataCodewords, 0, allCodewords, 0, dataCap)
        val ecc = dmComputeECC(dataCodewords, dataCap, eccCap)
        System.arraycopy(ecc, 0, allCodewords, dataCap, eccCap)
    } else {
        val blocks = chosen.rsBlocks
        val blockData = dataCap / blocks
        val blockEcc = eccCap / blocks
        System.arraycopy(dataCodewords, 0, allCodewords, 0, dataCap)
        for (b in 0 until blocks) {
            val dataBlock = ByteArray(blockData) { dataCodewords[b + it * blocks] }
            val eccBlock = dmComputeECC(dataBlock, blockData, blockEcc)
            for (k in 0 until blockEcc) {
                allCodewords[dataCap + k * blocks + b] = eccBlock[k]
            }
        }
    }

    val region = chosen.dataRegionSize
    val dataRows = region * chosen.regions
    val dataCols = region * chosen.regions
    val placementBits = IntArray(dataRows * dataCols) { -1 }
    val hasBit = { c: Int, r: Int ->
        c < 0 || r < 0 || c >= dataCols || r >= dataRows || placementBits[r * dataCols + c] >= 0
    }
    dmTraverse(dataRows, dataCols, hasBit) { pos, coords ->
        if (pos >= allCodewords.size) return@dmTraverse
        val cw = allCodewords[pos].toInt() and 0xFF
        for (k in 0 until 8) {
            val coord = dmModuleCoord(dataRows, dataCols, coords[k].first, coords[k].second) ?: continue
            val bit = (cw ushr (7 - k)) and 1
            placementBits[coord.first * dataCols + coord.second] = bit
        }
    }
    // 右下角固定黑模块（若未覆盖）
    if (!hasBit(dataCols - 1, dataRows - 1)) {
        placementBits[(dataRows - 1) * dataCols + (dataCols - 1)] = 1
        placementBits[(dataRows - 2) * dataCols + (dataCols - 2)] = 1
    }

    val size = chosen.symbolSize
    val modules = BooleanArray(size * size)
    var matrixY = 0
    for (y in 0 until dataRows) {
        if (y % region == 0) {
            for (x in 0 until size) modules[matrixY * size + x] = (x % 2 == 0)
            matrixY++
        }
        var matrixX = 0
        for (x in 0 until dataCols) {
            if (x % region == 0) {
                modules[matrixY * size + matrixX] = true
                matrixX++
            }
            modules[matrixY * size + matrixX] = placementBits[y * dataCols + x] == 1
            matrixX++
            if ((x + 1) % region == 0) {
                modules[matrixY * size + matrixX] = (y % 2 == 0)
                matrixX++
            }
        }
        matrixY++
        if ((y + 1) % region == 0) {
            for (x in 0 until size) modules[matrixY * size + x] = true
            matrixY++
        }
    }
    return modules to chosen
}

/** 将数据矩阵模块矩阵渲染为带静区的灰度图（1 = 黑 → 0，0 = 白 → 255）。 */
fun qc2DDMRenderGray(
    modules: BooleanArray,
    size: Int,
    scale: Int = 4,
    quietZone: Int = 4
): QCGrayImage {
    val s = scale.coerceIn(1, 32)
    val q = quietZone.coerceIn(0, 64)
    val edge = (size + q * 2) * s
    val gray = QCGrayImage(edge, edge)
    gray.pix.fill((-1).toByte())
    val margin = q * s
    for (r in 0 until size) {
        for (c in 0 until size) {
            if (!modules[r * size + c]) continue
            val y0 = margin + r * s
            val x0 = margin + c * s
            for (dy in 0 until s) {
                val rowOff = (y0 + dy) * edge + x0
                for (dx in 0 until s) gray.pix[rowOff + dx] = 0
            }
        }
    }
    return gray
}

/**
 * 从已提取的数据区比特还原完整码字流（数据码字 + 纠错码字），用于解码端校验。
 * @param placementBits 数据区比特矩阵（0/1，-1 表示未放置）。
 * @param dataRows 数据区行数。
 * @param dataCols 数据区列数。
 * @param codewordCount 期望码字总数。
 * @return 还原的码字数组；数量不符返回 null。
 */
private fun dmExtractCodewords(
    placementBits: IntArray,
    dataRows: Int,
    dataCols: Int,
    codewordCount: Int
): ByteArray? {
    val out = ByteArray(codewordCount)
    val visited = BooleanArray(dataRows * dataCols)
    val hasBit = { c: Int, r: Int ->
        c < 0 || r < 0 || c >= dataCols || r >= dataRows || visited[r * dataCols + c]
    }
    dmTraverse(dataRows, dataCols, hasBit) { pos, coords ->
        if (pos >= codewordCount) return@dmTraverse
        var cw = 0
        for (k in 0 until 8) {
            val coord = dmModuleCoord(dataRows, dataCols, coords[k].first, coords[k].second) ?: continue
            visited[coord.first * dataCols + coord.second] = true
            val bit = placementBits[coord.first * dataCols + coord.second] == 1
            if (bit) cw = cw or (1 shl (7 - k))
        }
        out[pos] = cw.toByte()
    }
    return out
}

/** 校验纠错码字是否匹配指定符号规格。 */
private fun dmVerifyECC(codewords: ByteArray, symbol: QC2DDMSymbol): Boolean {
    if (codewords.size != symbol.dataCapacity + symbol.eccCapacity) return false
    val dataCap = symbol.dataCapacity
    val eccCap = symbol.eccCapacity
    if (symbol.rsBlocks <= 1) {
        val expected = dmComputeECC(codewords.copyOfRange(0, dataCap), dataCap, eccCap)
        for (i in 0 until eccCap) {
            if (expected[i] != codewords[dataCap + i]) return false
        }
        return true
    }
    val blocks = symbol.rsBlocks
    val blockData = dataCap / blocks
    val blockEcc = eccCap / blocks
    for (b in 0 until blocks) {
        val db = ByteArray(blockData) { codewords[b + it * blocks] }
        val eb = ByteArray(blockEcc) { codewords[dataCap + it * blocks + b] }
        val expected = dmComputeECC(db, blockData, blockEcc)
        if (!expected.contentEquals(eb)) return false
    }
    return true
}

/**
 * 将 Data Matrix 数据码字按 ECC 200 ASCII / ECI 26 规则还原为文本。
 * @param data 数据码字数组。
 * @return 解码文本；遇到非法码字返回 null。
 */
fun qc2DDMDecodeDataCodewords(data: ByteArray): String? {
    val out = ByteArrayOutputStreamCompat()
    var i = 0
    var eciUtf8 = false
    while (i < data.size) {
        val cw = data[i].toInt() and 0xFF
        if (cw == 129) break // 首填充码字，后续为伪随机填充
        if (cw == 241) {
            // ECI 设计ator；27 表示 UTF-8（ECI 26）
            if (i + 1 >= data.size) return null
            val eci = data[i + 1].toInt() and 0xFF
            if (eci != 27) return null
            eciUtf8 = true
            i += 2
            continue
        }
        if (cw in 130..229) {
            val number = cw - 130
            out.write('0'.code + number / 10)
            out.write('0'.code + number % 10)
        } else if (cw == 235) {
            if (i + 1 >= data.size) return null
            val next = data[i + 1].toInt() and 0xFF
            val value = next + 127
            if (value > 255) return null
            out.write(value)
            i++
        } else if (cw in 1..128) {
            if (!eciUtf8 && cw == 1) return null
            out.write(cw - 1)
        } else {
            return null
        }
        i++
    }
    val result = out.toByteArray()
    return if (result.isEmpty()) null else String(result, Charsets.UTF_8)
}

/** 轻量字节缓冲（避免依赖 java.io.ByteArrayOutputStream 之外的额外类）。 */
private class ByteArrayOutputStreamCompat {
    private val data = ByteArray(1024)
    private var count = 0
    fun write(v: Int) {
        if (count >= data.size) return
        data[count++] = (v and 0xFF).toByte()
    }
    fun toByteArray(): ByteArray = data.copyOf(count)
}

/**
 * 从符号模块矩阵还原文本并验证 ECC 200 纠错码字。
 * @param modules 模块矩阵（1 = 黑），行优先，边长等于 symbol.symbolSize。
 * @param symbol 符号规格。
 * @return 解码文本；ECC 校验失败或数据非法返回 null。
 */
fun qc2DDMDecodeMatrix(modules: BooleanArray, symbol: QC2DDMSymbol): String? {
    val size = symbol.symbolSize
    if (modules.size != size * size) return null
    val region = symbol.dataRegionSize
    val dataRows = region * symbol.regions
    val dataCols = region * symbol.regions
    val bits = IntArray(dataRows * dataCols) { -1 }
    for (y in 0 until dataRows) {
        val my = y + (y / region) * 2 + 1
        for (x in 0 until dataCols) {
            val mx = x + 2 * (x / region) + 1
            bits[y * dataCols + x] = if (modules[my * size + mx]) 1 else 0
        }
    }
    val codewords = dmExtractCodewords(bits, dataRows, dataCols, symbol.dataCapacity + symbol.eccCapacity)
        ?: return null
    if (!dmVerifyECC(codewords, symbol)) return null
    return qc2DDMDecodeDataCodewords(codewords.copyOfRange(0, symbol.dataCapacity))
}

/** Data Matrix 图像检测结果。 */
data class QC2DDMDetection(
    /** 解码文本。 */
    val text: String,
    /** 符号规格。 */
    val symbol: QC2DDMSymbol,
    /** 四角像素坐标，顺序 TL, TR, BR, BL。 */
    val quad: Array<QCPoint>,
    /** 条码上边方向角（度），范围 (-180, 180]。 */
    val orientation: Double
)

/**
 * 从灰度图中检测并解码 Data Matrix ECC 200 符号。
 * 通过实线定位边框与交替时钟边定位符号正方形，支持 0/90/180/270 四个方向；
 * 使用 ECC 200 纠错码字校验，可有效排除误检。
 * @param gray 输入灰度图。
 * @return 检测结果；未找到或校验失败返回 null。
 */
fun qc2DDMDecodeGray(gray: QCGrayImage): QC2DDMDetection? {
    if (gray.isEmpty) return null
    val bm: QCBitMatrix = qcGlobalOtsuBinarizer(gray)
    val w = bm.width
    val h = bm.height
    // 统计每行/每列最长连续黑游程，定位 Data Matrix 实线边框
    var bestRowRun = 0; var bestRowX0 = -1; var bestRowX1 = -1
    for (y in 0 until h) {
        var run = 0; var x0 = -1; var x1 = -1
        for (x in 0 until w) {
            if (bm.bits[y * w + x] == 1.toByte()) {
                if (run == 0) x0 = x
                run++
                if (run > bestRowRun) { bestRowRun = run; bestRowX0 = x0; bestRowX1 = x }
            } else {
                run = 0
            }
        }
    }
    var bestColRun = 0; var bestColY0 = -1; var bestColY1 = -1
    for (x in 0 until w) {
        var run = 0; var y0 = -1; var y1 = -1
        for (y in 0 until h) {
            if (bm.bits[y * w + x] == 1.toByte()) {
                if (run == 0) y0 = y
                run++
                if (run > bestColRun) { bestColRun = run; bestColY0 = y0; bestColY1 = y }
            } else {
                run = 0
            }
        }
    }
    if (bestRowRun < 8 || bestColRun < 8) return null
    // 合并水平与垂直边框信息，构造候选正方形边界
    val widthEst = bestRowX1 - bestRowX0 + 1
    val heightEst = bestColY1 - bestColY0 + 1
    if (abs(widthEst - heightEst) > max(4.0, 0.2 * max(widthEst, heightEst))) return null
    val edge = (widthEst + heightEst) / 2
    // 实线边框行给出水平跨度，实线边框列给出垂直跨度；两者合并即为符号外接正方形
    val left = bestRowX0
    val top = bestColY0
    val right = (left + edge - 1).coerceIn(0, w - 1)
    val bottom = (top + edge - 1).coerceIn(0, h - 1)

    for (symbol in QC2DDM_SYMBOLS) {
        val unit = edge.toDouble() / symbol.symbolSize
        if (unit < 1.0) continue
        for (turn in 0 until 4) {
            val modules = BooleanArray(symbol.symbolSize * symbol.symbolSize)
            var validBorder = true
            for (r in 0 until symbol.symbolSize) {
                for (c in 0 until symbol.symbolSize) {
                    val (sx, sy) = when (turn) {
                        0 -> c to r
                        1 -> (symbol.symbolSize - 1 - r) to c
                        2 -> (symbol.symbolSize - 1 - c) to (symbol.symbolSize - 1 - r)
                        else -> r to (symbol.symbolSize - 1 - c)
                    }
                    val px = (left + (sx + 0.5) * unit).toInt().coerceIn(0, w - 1)
                    val py = (top + (sy + 0.5) * unit).toInt().coerceIn(0, h - 1)
                    val black = bm.bits[py * w + px] == 1.toByte()
                    modules[r * symbol.symbolSize + c] = black
                    if (r == symbol.symbolSize - 1 || c == 0) {
                        if (!black) validBorder = false
                    }
                }
            }
            if (!validBorder) continue
            // 顶部时钟边从黑开始（1010...），右侧时钟边从右上角白模块开始（0101...）
            val n = symbol.symbolSize
            var timingOk = true
            for (k in 0 until n) {
                if (modules[k] != (k % 2 == 0)) timingOk = false
                if (modules[k * n + (n - 1)] != (k % 2 == 1)) timingOk = false
            }
            if (!timingOk) continue
            val text = qc2DDMDecodeMatrix(modules, symbol) ?: continue
            val quad = when (turn) {
                0 -> arrayOf(
                    QCPoint(left.toDouble(), top.toDouble()),
                    QCPoint(right.toDouble(), top.toDouble()),
                    QCPoint(right.toDouble(), bottom.toDouble()),
                    QCPoint(left.toDouble(), bottom.toDouble())
                )
                1 -> arrayOf(
                    QCPoint(right.toDouble(), top.toDouble()),
                    QCPoint(right.toDouble(), bottom.toDouble()),
                    QCPoint(left.toDouble(), bottom.toDouble()),
                    QCPoint(left.toDouble(), top.toDouble())
                )
                2 -> arrayOf(
                    QCPoint(right.toDouble(), bottom.toDouble()),
                    QCPoint(left.toDouble(), bottom.toDouble()),
                    QCPoint(left.toDouble(), top.toDouble()),
                    QCPoint(right.toDouble(), top.toDouble())
                )
                else -> arrayOf(
                    QCPoint(left.toDouble(), bottom.toDouble()),
                    QCPoint(left.toDouble(), top.toDouble()),
                    QCPoint(right.toDouble(), top.toDouble()),
                    QCPoint(right.toDouble(), bottom.toDouble())
                )
            }
            val angle = atan2(quad[1].y - quad[0].y, quad[1].x - quad[0].x) * 180.0 / PI
            val norm = ((angle + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
            return QC2DDMDetection(text, symbol, quad, if (norm <= -180.0) norm + 360.0 else norm)
        }
    }
    return null
}

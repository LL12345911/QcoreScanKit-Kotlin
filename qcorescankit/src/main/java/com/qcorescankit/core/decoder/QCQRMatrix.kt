/*
 * QCQRMatrix.kt
 * QcoreScanKit-Kotlin
 *
 * QR Code（Model 2，ISO/IEC 18004）模块矩阵与功能图形布局：
 * 定位图案、分隔符、定时图案、校正图案、暗模块、格式信息区、版本信息区、掩码与罚分评估。
 * 功能图形只写入一次，后续掩码与数据放置不得覆盖；等价移植自 iOS Core/Decoder/QCQRCodecInternal.h。
 */
package com.qcorescankit.core.decoder

import kotlin.math.*

/** 掩码公式编号 0..7 对应的布尔函数：(row, col) -> 是否翻转模块颜色。 */
val QC_MASK_FUNCTIONS: Array<(Int, Int) -> Boolean> = arrayOf(
    { r, c -> (r + c) % 2 == 0 },
    { r, c -> r % 2 == 0 },
    { r, c -> c % 3 == 0 },
    { r, c -> (r + c) % 3 == 0 },
    { r, c -> (r / 2 + c / 3) % 2 == 0 },
    { r, c -> (r * c) % 2 + (r * c) % 3 == 0 },
    { r, c -> ((r * c) % 2 + (r * c) % 3) % 2 == 0 },
    { r, c -> ((r + c) % 2 + (r * c) % 3) % 2 == 0 }
)

/**
 * QR 模块矩阵（行优先，true 表示黑色模块）。
 * isFunction 标记功能图形与保留区，数据写入和掩码只作用于非功能区。
 * @param version QR 版本 1..40。
 * @param ecLevel 纠错等级 L/M/Q/H。
 */
class QCQRMatrix(val version: Int, val ecLevel: QCECLevel) {
    val dimension: Int = qcDimensionForVersion(version)
    val modules: BooleanArray = BooleanArray(dimension * dimension)
    val isFunction: BooleanArray = BooleanArray(dimension * dimension)
    var mask: Int = -1

    /**
     * 读取 (row, col) 模块颜色；越界返回 false。
     * @param row 行号（0..dimension-1）。
     * @param col 列号（0..dimension-1）。
     * @return true 表示黑色模块。
     */
    fun get(row: Int, col: Int): Boolean =
        row in 0 until dimension && col in 0 until dimension && modules[row * dimension + col]

    /**
     * 写入功能模块（同时置位 isFunction 标记，禁止后续覆盖）。
     * @param row 行号。
     * @param col 列号。
     * @param black 是否黑色。
     */
    fun setFunction(row: Int, col: Int, black: Boolean) {
        if (row !in 0 until dimension || col !in 0 until dimension) return
        val idx = row * dimension + col
        modules[idx] = black
        isFunction[idx] = true
    }

    /**
     * 写入数据模块（仅当该位置非功能区时生效）。
     * @param row 行号。
     * @param col 列号。
     * @param black 是否黑色。
     */
    fun setData(row: Int, col: Int, black: Boolean) {
        if (row !in 0 until dimension || col !in 0 until dimension) return
        val idx = row * dimension + col
        if (!isFunction[idx]) modules[idx] = black
    }

    /** 绘制全部功能图形（定位、分隔、定时、校正、暗模块、格式与版本保留区）。 */
    fun drawFunctionPatterns() {
        val dim = dimension
        // 定时图案（第 6 行与第 6 列），先画以便定位图案覆盖角落
        for (i in 8 until dim - 8) {
            val black = i % 2 == 0
            setFunction(6, i, black)
            setFunction(i, 6, black)
        }
        // 三个 7x7 定位图案 + 1 模块白色分隔符
        drawFinder(3, 3)
        drawFinder(dim - 4, 3)
        drawFinder(3, dim - 4)
        // 校正图案（排除与定位图案重叠的位置）
        val centers = qcAlignmentPatternCenters(version)
        for (r in centers.indices) {
            for (c in centers.indices) {
                val cr = centers[r]
                val cc = centers[c]
                if ((r == 0 && c == 0) || (r == 0 && c == centers.size - 1) || (r == centers.size - 1 && c == 0)) continue
                drawAlignment(cr, cc)
            }
        }
        // 固定暗模块
        setFunction(dim - 8, 8, true)
        // 格式信息保留区（两处 15 位）
        for (i in 0..8) {
            if (i != 6) { setFunction(8, i, false); setFunction(i, 8, false) }
        }
        for (i in 0..7) {
            setFunction(8, dim - 1 - i, false)
            setFunction(dim - 1 - i, 8, false)
        }
        // 版本信息保留区（版本 >= 7，两处 18 位）
        if (version >= 7) {
            for (r in 0..5) for (c in dim - 11 until dim - 8) {
                setFunction(r, c, false); setFunction(c, r, false)
            }
        }
    }

    private fun drawFinder(centerRow: Int, centerCol: Int) {
        for (dr in -4..4) {
            for (dc in -4..4) {
                val r = centerRow + dr
                val c = centerCol + dc
                if (r !in 0 until dimension || c !in 0 until dimension) continue
                val dist = maxOf(abs(dr), abs(dc))
                setFunction(r, c, dist != 2 && dist != 4)
            }
        }
    }

    private fun drawAlignment(centerRow: Int, centerCol: Int) {
        for (dr in -2..2) for (dc in -2..2) {
            val dist = maxOf(abs(dr), abs(dc))
            setFunction(centerRow + dr, centerCol + dc, dist != 1)
        }
    }

    /**
     * 写入 15 位格式信息（BCH(15,5) + 0x5412 掩码）到两处副本，布局遵循 ISO/IEC 18004：
     * bit(i) 表示 masked 值的第 i 位（bit0 为最低位）。
     * - 副本 1：(8,0..5)=bit0..5，(8,7)=bit6，(8,8)=bit7，(7,8)=bit8，(5..0,8)=bit9..14。
     * - 副本 2：(8,dim-1..dim-8)=bit0..7，(dim-7..dim-1,8)=bit8..14。
     * @param mask 掩码编号 0..7。
     */
    fun writeFormatInfo(mask: Int) {
        val entry = QC_FORMAT_TABLE.first { it.ecLevel == ecLevel && it.mask == mask }
        val bits = entry.masked
        val dim = dimension
        fun bit(i: Int) = (bits ushr i) and 1 != 0
        // 第一份：围绕左上角定位图案
        for (i in 0..5) setFunction(8, i, bit(i))
        setFunction(8, 7, bit(6))
        setFunction(8, 8, bit(7))
        setFunction(7, 8, bit(8))
        for (i in 9..14) setFunction(14 - i, 8, bit(i))
        // 第二份：右上角与左下角
        for (i in 0..7) setFunction(8, dim - 1 - i, bit(i))
        for (i in 8..14) setFunction(dim - 15 + i, 8, bit(i))
    }

    /**
     * 读取 15 位格式信息的两处副本，均按 bit14..bit0 的高位优先顺序返回。
     * @return Pair(第一份, 第二份)。
     */
    fun readFormatInfo(): Pair<Int, Int> {
        val dim = dimension
        var b1 = 0
        for (i in 14 downTo 9) b1 = (b1 shl 1) or if (get(14 - i, 8)) 1 else 0
        b1 = (b1 shl 1) or if (get(7, 8)) 1 else 0
        b1 = (b1 shl 1) or if (get(8, 8)) 1 else 0
        b1 = (b1 shl 1) or if (get(8, 7)) 1 else 0
        for (i in 5 downTo 0) b1 = (b1 shl 1) or if (get(8, i)) 1 else 0
        var b2 = 0
        for (i in dim - 1 downTo dim - 7) b2 = (b2 shl 1) or if (get(i, 8)) 1 else 0
        for (i in dim - 8 until dim) b2 = (b2 shl 1) or if (get(8, i)) 1 else 0
        return Pair(b1, b2)
    }

    /** 写入 18 位 Golay 版本信息（仅版本 >= 7）。 */
    fun writeVersionInfo() {
        if (version < 7) return
        val bits = qcVersionGolayCode(version)
        val dim = dimension
        for (i in 0..17) {
            val bit = (bits ushr i) and 1 != 0
            val a = dim - 11 + i % 3
            val b = i / 3
            setFunction(a, b, bit)
            setFunction(b, a, bit)
        }
    }

    /**
     * 读取两处 18 位版本信息，按 bit17..bit0 高位优先顺序返回。
     * @return Pair(左下角副本, 右上角副本)。
     */
    fun readVersionInfo(): Pair<Int, Int> {
        val dim = dimension
        var b1 = 0
        var b2 = 0
        for (i in 17 downTo 0) {
            val a = dim - 11 + i % 3
            val b = i / 3
            b1 = (b1 shl 1) or if (get(a, b)) 1 else 0
            b2 = (b2 shl 1) or if (get(b, a)) 1 else 0
        }
        return Pair(b1, b2)
    }

    /**
     * 对非功能区按指定掩码翻转模块。
     * @param maskId 掩码编号 0..7。
     */
    fun applyMask(maskId: Int) {
        mask = maskId
        val fn = QC_MASK_FUNCTIONS[maskId]
        for (r in 0 until dimension) {
            for (c in 0 until dimension) {
                val idx = r * dimension + c
                if (!isFunction[idx] && fn(r, c)) modules[idx] = !modules[idx]
            }
        }
    }

    /** 按 ISO/IEC 18004 四项罚分规则评估当前矩阵（分值越低越好）。 */
    fun penaltyScore(): Int {
        val dim = dimension
        var score = 0
        // 规则 1：行/列同色连续 >= 5
        for (r in 0 until dim) {
            var run = 1
            for (c in 1 until dim) {
                if (get(r, c) == get(r, c - 1)) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        for (c in 0 until dim) {
            var run = 1
            for (r in 1 until dim) {
                if (get(r, c) == get(r - 1, c)) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        // 规则 2：2x2 同色块
        for (r in 0 until dim - 1) for (c in 0 until dim - 1) {
            val v = get(r, c)
            if (v == get(r, c + 1) && v == get(r + 1, c) && v == get(r + 1, c + 1)) score += 3
        }
        // 规则 3：1:1:3:1:1 图案 + 两侧 4 模块浅色
        val patternA = intArrayOf(1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0)
        val patternB = intArrayOf(0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1)
        for (r in 0 until dim) {
            for (c in 0..dim - 11) {
                var mA = true; var mB = true
                for (k in 0..10) {
                    val v = if (get(r, c + k)) 1 else 0
                    if (v != patternA[k]) mA = false
                    if (v != patternB[k]) mB = false
                }
                if (mA) score += 40
                if (mB) score += 40
            }
        }
        for (c in 0 until dim) {
            for (r in 0..dim - 11) {
                var mA = true; var mB = true
                for (k in 0..10) {
                    val v = if (get(r + k, c)) 1 else 0
                    if (v != patternA[k]) mA = false
                    if (v != patternB[k]) mB = false
                }
                if (mA) score += 40
                if (mB) score += 40
            }
        }
        // 规则 4：黑白比例偏离 50%
        var dark = 0
        for (v in modules) if (v) dark++
        val percent = dark * 100.0 / (dim * dim)
        score += (abs(percent - 50.0) / 5.0).toInt() * 10
        return score
    }

    /** 返回当前矩阵的独立拷贝。 */
    fun copy(): QCQRMatrix {
        val out = QCQRMatrix(version, ecLevel)
        System.arraycopy(modules, 0, out.modules, 0, modules.size)
        System.arraycopy(isFunction, 0, out.isFunction, 0, isFunction.size)
        out.mask = mask
        return out
    }
}

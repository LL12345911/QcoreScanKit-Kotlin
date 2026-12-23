/*
 * QC1DDecodeRuns.kt
 * QcoreScanKit-Kotlin
 *
 * 一维码条空游程解码器，等价移植自 iOS Core/OneD 的 QC1DEAN.h / QC1DCode128.h /
 * QC1DCode39.h / QC1DITF.h / QC1DCodabar.h 与 QC1DScan.h 的解码入口：
 * 各码制均以“第 0 段为黑条、条空交替”的游程序列为输入，输出解码文本与码制。
 */
package com.qcorescankit.oned

import kotlin.math.abs

/** 条空游程解码结果。 */
data class QC1DRunDecode(
    val text: String,
    val type: QC1DBarcodeType,
    val addonText: String? = null
)

/** 比较 4 段实测宽度与 7 模块标准宽度的平均绝对误差（单位：模块）。 */
private fun eanWidthError(runs: IntArray, off: Int, expected: IntArray): Double {
    var total = 0.0
    for (i in 0 until 4) total += runs[off + i]
    if (total <= 0.0) return 1e9
    val scale = total / 7.0
    var error = 0.0
    for (i in 0 until 4) error += abs(runs[off + i] / scale - expected[i])
    return error / 4.0
}

/** 在 L/G 码表中匹配 EAN 左侧数字，返回 Pair(数字, 是否 G 码)，失败返回 null。 */
private fun matchEANLeftDigit(runs: IntArray, off: Int): Pair<Int, Boolean>? {
    var bestDigit = -1
    var bestIsG = false
    var bestError = 1e9
    for (digit in 0..9) {
        val errL = eanWidthError(runs, off, QC1D_EAN_L_WIDTHS[digit])
        if (errL < bestError) { bestError = errL; bestDigit = digit; bestIsG = false }
        val errG = eanWidthError(runs, off, QC1D_EAN_G_WIDTHS[digit])
        if (errG < bestError) { bestError = errG; bestDigit = digit; bestIsG = true }
    }
    return if (bestDigit < 0 || bestError > 0.62) null else bestDigit to bestIsG
}

/** 在 R 码（与 L 码宽度相同）中匹配 EAN 右侧数字。 */
private fun matchEANRightDigit(runs: IntArray, off: Int): Int? {
    var bestDigit = -1
    var bestError = 1e9
    for (digit in 0..9) {
        val err = eanWidthError(runs, off, QC1D_EAN_L_WIDTHS[digit])
        if (err < bestError) { bestError = err; bestDigit = digit }
    }
    return if (bestDigit < 0 || bestError > 0.62) null else bestDigit
}

/** 检查 EAN guard 的各段宽度是否近似均分。 */
private fun eanCheckGuard(runs: IntArray, off: Int, count: Int, expectedModules: Int): Boolean {
    if (count <= 0) return false
    var total = 0.0
    for (i in 0 until count) {
        if (runs[off + i] <= 0) return false
        total += runs[off + i]
    }
    val average = total / expectedModules
    if (average <= 0.0) return false
    for (i in 0 until count) {
        val ratio = runs[off + i] / average
        if (ratio < 0.55 || ratio > 1.75) return false
    }
    return true
}

/**
 * 解码从起始 guard bar 开始的 EAN-13 / UPC-A 游程序列，输出 13 位数字。
 * @param runs 游程宽度数组（条空交替，第 0 段为黑条）。
 * @param off 起始段偏移。
 * @param count 从 off 起可用段数，至少 59。
 * @return 成功返回 13 位文本与 isUPC 标志；失败返回 null。
 */
fun qc1DDecodeEANRuns(runs: IntArray, off: Int, count: Int): Pair<String, Boolean>? {
    if (count < 59) return null
    for (i in 0 until 59) if (runs[off + i] <= 0) return null
    if (!eanCheckGuard(runs, off, 3, 3) ||
        !eanCheckGuard(runs, off + 27, 5, 5) ||
        !eanCheckGuard(runs, off + 56, 3, 3)
    ) return null
    val module = (runs[off].toDouble() + runs[off + 1] + runs[off + 2]) / 3.0
    if (module <= 0.0) return null

    val digits = IntArray(13)
    val parity = CharArray(6)
    for (left in 0 until 6) {
        val w = off + 3 + left * 4
        val sum = runs[w].toDouble() + runs[w + 1] + runs[w + 2] + runs[w + 3]
        if (sum < module * 4.5 || sum > module * 9.5) return null
        val match = matchEANLeftDigit(runs, w) ?: return null
        digits[left + 1] = match.first
        parity[left] = if (match.second) 'G' else 'L'
    }
    val firstDigit = (0..9).firstOrNull { d -> (0 until 6).all { parity[it] == QC1D_EAN_PARITY[d][it] } }
        ?: return null
    digits[0] = firstDigit
    for (right in 0 until 6) {
        val w = off + 32 + right * 4
        val sum = runs[w].toDouble() + runs[w + 1] + runs[w + 2] + runs[w + 3]
        if (sum < module * 4.5 || sum > module * 9.5) return null
        digits[right + 7] = matchEANRightDigit(runs, w) ?: return null
    }
    if (!qc1DVerifyEAN13Checksum(digits)) return null
    return (digits.joinToString("") { it.toString() }) to (digits[0] == 0)
}

/** 按指定 2 位或 5 位解析 EAN 附加码。 */
private fun decodeEANAddonCount(
    runs: IntArray, off: Int, count: Int, module: Double, digitCount: Int
): String? {
    if (module <= 0.0 || (digitCount != 2 && digitCount != 5)) return null
    val neededRuns = 5 * digitCount + 3
    if (count < neededRuns) return null
    val startBar = runs[off].toDouble()
    val startSpace = runs[off + 1].toDouble()
    val startWideBar = runs[off + 2].toDouble()
    if (startBar < module * 0.35 || startBar > module * 2.1 ||
        startSpace < module * 0.35 || startSpace > module * 2.1 ||
        startWideBar < module * 1.2 || startWideBar > module * 3.4
    ) return null
    val digits = IntArray(digitCount)
    val parity = CharArray(digitCount)
    var position = 3
    for (i in 0 until digitCount) {
        if (i > 0) {
            if (runs[off + position] < module * 0.35 || runs[off + position] > module * 2.1 ||
                runs[off + position + 1] < module * 0.35 || runs[off + position + 1] > module * 2.1
            ) return null
            position += 2
        }
        if (position + 4 > count) return null
        val w = off + position
        val sum = runs[w].toDouble() + runs[w + 1] + runs[w + 2] + runs[w + 3]
        if (sum < module * 4.2 || sum > module * 9.8) return null
        val match = matchEANLeftDigit(runs, w) ?: return null
        digits[i] = match.first
        parity[i] = if (match.second) 'G' else 'L'
        position += 4
    }
    if (position < count && runs[off + position] < module * 1.8) return null
    val value = if (digitCount == 2) {
        when ("" + parity[0] + parity[1]) {
            "LL" -> 0; "LG" -> 1; "GL" -> 2; "GG" -> 3; else -> -1
        }
    } else {
        (0..9).firstOrNull { d -> (0 until 5).all { parity[it] == QC1D_EAN_ADDON5_PARITY[d][it] } } ?: -1
    }
    if (value < 0) return null
    return digits.joinToString("") { it.toString() }
}

/**
 * 解码 EAN-13 / UPC-A 右侧 2 位或 5 位附加码，优先尝试 5 位。
 * @param runs 附加码游程数组，第 0 段为黑条。
 * @param off 起始段偏移。
 * @param count 可用段数。
 * @param module 主码估计模块宽度。
 * @return 附加码数字文本；无有效附加码返回 null。
 */
fun qc1DDecodeEANAddonRuns(runs: IntArray, off: Int, count: Int, module: Double): String? {
    if (count >= 31) decodeEANAddonCount(runs, off, count, module, 5)?.let { return it }
    if (count >= 13) decodeEANAddonCount(runs, off, count, module, 2)?.let { return it }
    return null
}

/** 比较实测游程与 Code 128 符号模板的归一化平均绝对误差。 */
private fun code128PatternError(runs: IntArray, off: Int, pattern: IntArray): Double {
    var expectedTotal = 0
    for (v in pattern) expectedTotal += v
    if (expectedTotal <= 0) return 1e9
    var total = 0.0
    for (i in pattern.indices) {
        if (runs[off + i] <= 0) return 1e9
        total += runs[off + i]
    }
    if (total <= 0.0) return 1e9
    val scale = total / expectedTotal
    var error = 0.0
    for (i in pattern.indices) error += abs(runs[off + i] / scale - pattern[i])
    return error / pattern.size
}

/** 匹配 Code 128 普通符号 0..102。 */
private fun matchCode128Symbol(runs: IntArray, off: Int): Int? {
    var bestValue = -1
    var bestError = 1e9
    for (v in 0..102) {
        val err = code128PatternError(runs, off, QC1D_CODE128_PATTERNS[v])
        if (err < bestError) { bestError = err; bestValue = v }
    }
    return if (bestValue < 0 || bestError > 0.62) null else bestValue
}

/** 匹配 Code 128 起始符 103(A)/104(B)/105(C)。 */
private fun matchCode128Start(runs: IntArray, off: Int): Int? {
    var bestStart = -1
    var bestError = 1e9
    for (v in 103..105) {
        val err = code128PatternError(runs, off, QC1D_CODE128_PATTERNS[v])
        if (err < bestError) { bestError = err; bestStart = v }
    }
    return if (bestStart < 0 || bestError > 0.62) null else bestStart
}

/** 判断当前 7 段是否为 Code 128 Stop 符号。 */
private fun isCode128Stop(runs: IntArray, off: Int): Boolean =
    code128PatternError(runs, off, QC1D_CODE128_PATTERNS[106]) <= 0.62

/** 校验 Code 128 符号序列的模 103 校验位。 */
private fun verifyCode128Checksum(symbols: IntArray, count: Int): Boolean {
    if (count < 2) return false
    var calculated = symbols[0] % 103
    for (i in 1 until count - 1) calculated = (calculated + symbols[i] * i) % 103
    return calculated == symbols[count - 1]
}

/**
 * 解码从起始符 bar 开始的 Code 128 游程序列，支持 A/B/C 字符集与 FNC1/FNC4。
 * @param runs 游程数组。
 * @param off 起始段偏移。
 * @param count 可用段数，至少 13。
 * @return 解码文本；校验失败或结构非法返回 null。
 */
fun qc1DDecodeCode128Runs(runs: IntArray, off: Int, count: Int): String? {
    if (count < 13) return null
    val startValue = matchCode128Start(runs, off) ?: return null
    val symbols = IntArray(256)
    var symbolCount = 0
    symbols[symbolCount++] = startValue
    var runIndex = 6
    var foundStop = false
    while (runIndex < count && symbolCount < 255) {
        if (runIndex + 7 <= count && isCode128Stop(runs, off + runIndex) &&
            verifyCode128Checksum(symbols, symbolCount)
        ) {
            runIndex += 7
            foundStop = true
            break
        }
        if (runIndex + 6 > count) break
        val value = matchCode128Symbol(runs, off + runIndex) ?: break
        symbols[symbolCount++] = value
        runIndex += 6
    }
    if (!foundStop || symbolCount < 2 || !verifyCode128Checksum(symbols, symbolCount)) return null
    if (runIndex < count) {
        var stopTotal = 0.0
        for (i in runIndex - 7 until runIndex) stopTotal += runs[off + i]
        val stopScale = stopTotal / 14.0
        if (stopScale > 0.0 && runs[off + runIndex] < stopScale * 2.0) return null
    }

    val decoded = StringBuilder()
    var codeSet = startValue - 103 // 0=A, 1=B, 2=C
    var shiftSet = -1
    for (i in 1 until symbolCount - 1) {
        val value = symbols[i]
        val activeSet = if (shiftSet >= 0) shiftSet else codeSet
        shiftSet = -1
        when (activeSet) {
            2 -> when {
                value <= 99 -> decoded.append('0'.code + value / 10).append('0'.code + value % 10)
                value == 100 -> codeSet = 1
                value == 101 -> codeSet = 0
                value == 102 -> if (decoded.isNotEmpty()) decoded.append('\u001D')
                else -> return null
            }
            0 -> when {
                value <= 63 -> decoded.append((' '.code + value).toChar())
                value <= 95 -> decoded.append((value - 64).toChar())
                value == 98 -> shiftSet = 1
                value == 99 -> codeSet = 2
                value == 100 -> codeSet = 1
                value == 101 -> Unit // FNC4 不改变输出文本
                value == 102 -> if (decoded.isNotEmpty()) decoded.append('\u001D')
                else -> return null
            }
            else -> when {
                value <= 95 -> decoded.append((' '.code + value).toChar())
                value == 98 -> shiftSet = 0
                value == 99 -> codeSet = 2
                value == 100 -> Unit // FNC4 不改变输出文本
                value == 101 -> codeSet = 0
                value == 102 -> if (decoded.isNotEmpty()) decoded.append('\u001D')
                else -> return null
            }
        }
        if (decoded.length > 511) return null
    }
    return decoded.toString()
}

/** 计算 Code 39 单个字符在给定宽窄比下的归一化误差。 */
private fun code39MatchError(
    runs: IntArray, off: Int, encoding: Int, wideRatio: Double
): Pair<Double, Double> {
    var total = 0.0
    for (i in 0 until 9) {
        if (runs[off + i] <= 0) return 1e9 to 0.0
        total += runs[off + i]
    }
    if (total <= 0.0) return 1e9 to 0.0
    val narrow = total / (6.0 + 3.0 * wideRatio)
    if (narrow <= 0.0) return 1e9 to 0.0
    var error = 0.0
    for (i in 0 until 9) {
        val wide = ((encoding shr (8 - i)) and 1) != 0
        error += abs(runs[off + i] / narrow - (if (wide) wideRatio else 1.0))
    }
    return error / 9.0 to narrow
}

/** 匹配单个 Code 39 字符，返回 Triple(字符索引, 是否星号, 窄元素宽度)。 */
private fun matchCode39Char(runs: IntArray, off: Int): Triple<Int, Boolean, Double>? {
    var bestIndex = -2
    var bestAsterisk = false
    var bestError = 1e9
    var bestNarrow = 0.0
    for (ratio in QC1D_WIDE_RATIOS) {
        val (astErr, astNarrow) = code39MatchError(runs, off, QC1D_CODE39_ASTERISK, ratio)
        if (astErr < bestError) {
            bestError = astErr; bestIndex = -1; bestAsterisk = true; bestNarrow = astNarrow
        }
        for (i in 0 until 43) {
            val (err, narrow) = code39MatchError(runs, off, QC1D_CODE39_ENCODINGS[i], ratio)
            if (err < bestError) {
                bestError = err; bestIndex = i; bestAsterisk = false; bestNarrow = narrow
            }
        }
    }
    return if (bestIndex == -2 || bestError > 0.36) null else Triple(bestIndex, bestAsterisk, bestNarrow)
}

/**
 * 解码从起始 '*' bar 开始的 Code 39 游程序列。
 * @param runs 游程数组。
 * @param off 起始段偏移。
 * @param count 可用段数，至少 19。
 * @return 解码文本（不含起止星号）；失败返回 null。
 */
fun qc1DDecodeCode39Runs(runs: IntArray, off: Int, count: Int): String? {
    if (count < 19) return null
    val startMatch = matchCode39Char(runs, off) ?: return null
    if (!startMatch.second) return null
    var narrow = startMatch.third
    val decoded = StringBuilder()
    var runIndex = 9
    var foundStop = false
    while (runIndex < count) {
        if (runs[off + runIndex] <= 0) return null
        val gapRatio = runs[off + runIndex] / narrow
        if (gapRatio < 0.25 || gapRatio > 2.5) return null
        runIndex++
        if (runIndex + 9 > count) return null
        val match = matchCode39Char(runs, off + runIndex) ?: return null
        narrow = match.third
        runIndex += 9
        if (match.second) {
            if (decoded.isEmpty()) return null
            foundStop = true
            break
        }
        if (match.first !in 0 until 43) return null
        decoded.append(QC1D_CODE39_ALPHABET[match.first])
    }
    if (!foundStop) return null
    if (runIndex < count && runs[off + runIndex] < narrow * 2.0) return null
    return decoded.toString()
}

/** 检查 ITF 起始符 4 段是否均为窄元素，并输出窄元素宽度。 */
private fun itfCheckStart(runs: IntArray, off: Int): Double? {
    var total = 0.0
    var minW = Int.MAX_VALUE
    var maxW = 0
    for (i in 0 until 4) {
        val w = runs[off + i]
        if (w <= 0) return null
        total += w
        minW = minOf(minW, w); maxW = maxOf(maxW, w)
    }
    val narrow = total / 4.0
    if (narrow <= 0.0 || maxW > minW * 2.2) return null
    var error = 0.0
    for (i in 0 until 4) error += abs(runs[off + i] / narrow - 1.0)
    return if (error / 4.0 > 0.42) null else narrow
}

/** 匹配 ITF 一对交叉编码数字（5 个 bar + 5 个 space）。返回 Triple(first, second, narrow)。 */
private fun itfMatchPair(runs: IntArray, off: Int): Triple<Int, Int, Double>? {
    var total = 0.0
    for (i in 0 until 10) {
        if (runs[off + i] <= 0) return null
        total += runs[off + i]
    }
    if (total <= 0.0) return null
    var bestFirst = -1
    var bestSecond = -1
    var bestError = 1e9
    var bestNarrow = 0.0
    for (ratio in QC1D_WIDE_RATIOS) {
        val narrow = total / (6.0 + 4.0 * ratio)
        if (narrow <= 0.0) continue
        var firstMask = 0
        var secondMask = 0
        var error = 0.0
        for (i in 0 until 10) {
            val normalized = runs[off + i] / narrow
            val wide = normalized > (1.0 + ratio) * 0.5
            error += abs(normalized - (if (wide) ratio else 1.0))
            if (wide) {
                if (i % 2 == 0) firstMask = firstMask or (1 shl (4 - i / 2))
                else secondMask = secondMask or (1 shl (4 - (i - 1) / 2))
            }
        }
        val first = (0..9).firstOrNull { QC1D_ITF_DIGIT_PATTERNS[it] == firstMask } ?: continue
        val second = (0..9).firstOrNull { QC1D_ITF_DIGIT_PATTERNS[it] == secondMask } ?: continue
        error /= 10.0
        if (error < bestError) {
            bestError = error; bestFirst = first; bestSecond = second; bestNarrow = narrow
        }
    }
    return if (bestFirst < 0 || bestSecond < 0 || bestError > 0.44) null
    else Triple(bestFirst, bestSecond, bestNarrow)
}

/**
 * 检查 ITF 终止符（宽条、窄空、窄条）及后续白色静区。
 * @param runs 完整游程数组。
 * @param stopOff 终止符在 runs 中的绝对起始索引。
 * @param available 从 stopOff 起还剩多少段可用。
 * @param narrow 当前窄元素像素宽度参考值。
 */
private fun itfCheckStop(runs: IntArray, stopOff: Int, available: Int, narrow: Double): Boolean {
    if (narrow <= 0.0 || available < 3 || stopOff + 2 >= runs.size) return false
    val stopBar = runs[stopOff].toDouble()
    val stopSpace = runs[stopOff + 1].toDouble()
    val stopEndBar = runs[stopOff + 2].toDouble()
    if (stopBar <= 0.0 || stopSpace <= 0.0 || stopEndBar <= 0.0) return false
    if (stopBar < narrow * 1.45 || stopBar > narrow * 4.5) return false
    if (stopSpace / narrow < 0.45 || stopSpace / narrow > 1.9) return false
    if (stopEndBar / narrow < 0.45 || stopEndBar / narrow > 1.9) return false
    // 若终止符后还有数据，则必须是明显宽于宽元素的白色静区。
    if (available > 3 && stopOff + 3 < runs.size) return runs[stopOff + 3] >= narrow * 4.0
    return true
}

/**
 * 解码 ITF / ITF-14 游程序列；14 位时校验 ITF-14 校验位。
 * @param runs 游程数组。
 * @param off 起始段偏移。
 * @param count 可用段数，至少 27。
 * @return Pair(数字文本, 是否 ITF-14)；失败返回 null。
 */
fun qc1DDecodeITFRuns(runs: IntArray, off: Int, count: Int): Pair<String, Boolean>? {
    if (count < 27) return null
    val narrow = itfCheckStart(runs, off) ?: return null
    val digits = IntArray(128)
    var digitCount = 0
    var position = 4
    var foundStop = false
    while (position < count) {
        if (digitCount >= 4 && itfCheckStop(runs, off + position, count - position, narrow)) {
            foundStop = true
            break
        }
        if (digitCount >= 120 || position + 10 > count) return null
        val (first, second, pairNarrow) = itfMatchPair(runs, off + position) ?: return null
        if (pairNarrow < narrow * 0.55 || pairNarrow > narrow * 1.85) return null
        digits[digitCount++] = first
        digits[digitCount++] = second
        position += 10
    }
    if (!foundStop || digitCount < 4) return null
    val isITF14 = digitCount == 14
    if (isITF14 && !qc1DVerifyITF14Checksum(digits)) return null
    return (digits.take(digitCount).joinToString("") { it.toString() }) to isITF14
}

/** 校验 14 位 ITF-14 数字校验位。 */
fun qc1DVerifyITF14Checksum(digits: IntArray): Boolean {
    if (digits.size < 14) return false
    var sum = 0
    for (i in 0 until 13) sum += digits[i] * (if (i % 2 == 0) 3 else 1)
    return digits[13] == (10 - sum % 10) % 10
}

/** 计算 Codabar 单个字符在给定宽窄比下的归一化误差与窄元素宽度。 */
private fun codabarMatchError(
    runs: IntArray, off: Int, encoding: Int, wideRatio: Double
): Pair<Double, Double> {
    var total = 0.0
    var wideCount = 0
    for (i in 0 until 7) {
        if (runs[off + i] <= 0) return 1e9 to 0.0
        total += runs[off + i]
        if (((encoding shr (6 - i)) and 1) != 0) wideCount++
    }
    if (total <= 0.0 || wideCount <= 0) return 1e9 to 0.0
    val narrow = total / ((7 - wideCount).toDouble() + wideCount * wideRatio)
    if (narrow <= 0.0) return 1e9 to 0.0
    var error = 0.0
    for (i in 0 until 7) {
        val wide = ((encoding shr (6 - i)) and 1) != 0
        error += abs(runs[off + i] / narrow - (if (wide) wideRatio else 1.0))
    }
    return error / 7.0 to narrow
}

/** 匹配单个 Codabar 字符，返回 Pair(字符索引, 窄元素宽度)。 */
private fun matchCodabarChar(runs: IntArray, off: Int): Pair<Int, Double>? {
    var bestIndex = -1
    var bestError = 1e9
    var bestNarrow = 0.0
    for (ratio in QC1D_WIDE_RATIOS) {
        for (i in 0 until 20) {
            val (err, narrow) = codabarMatchError(runs, off, QC1D_CODABAR_ENCODINGS[i], ratio)
            if (err < bestError) { bestError = err; bestIndex = i; bestNarrow = narrow }
        }
    }
    return if (bestIndex < 0 || bestError > 0.38) null else bestIndex to bestNarrow
}

/** 判断 Codabar 字符索引是否为 A/B/C/D 起止符。 */
private fun codabarIsStartStop(index: Int): Boolean = index in 16..19

/**
 * 解码 Codabar 游程序列，输出不含起止符的数据文本。
 * @param runs 游程数组。
 * @param off 起始段偏移。
 * @param count 可用段数，至少 23。
 * @return Pair(数据文本, 起止符字符串)；失败返回 null。
 */
fun qc1DDecodeCodabarRuns(runs: IntArray, off: Int, count: Int): Pair<String, String>? {
    if (count < 23) return null
    val start = matchCodabarChar(runs, off) ?: return null
    if (!codabarIsStartStop(start.first)) return null
    val decoded = StringBuilder()
    var narrow = start.second
    var runIndex = 7
    var stopIndex = -1
    while (runIndex < count) {
        val gapRatio = runs[off + runIndex] / narrow
        if (gapRatio < 0.25 || gapRatio > 2.4) return null
        runIndex++
        if (runIndex + 7 > count) return null
        val match = matchCodabarChar(runs, off + runIndex) ?: return null
        narrow = match.second
        runIndex += 7
        if (codabarIsStartStop(match.first)) {
            if (decoded.isEmpty()) return null
            stopIndex = match.first
            break
        }
        if (decoded.length >= 127) return null
        decoded.append(QC1D_CODABAR_ALPHABET[match.first])
    }
    if (stopIndex < 0 || decoded.isEmpty()) return null
    if (runIndex < count && runs[off + runIndex] < narrow * 1.8) return null
    val guards = "" + QC1D_CODABAR_ALPHABET[start.first] + QC1D_CODABAR_ALPHABET[stopIndex]
    return decoded.toString() to guards
}

/** 判断从 index 起连续 count 段宽度是否近似相等（±40%）。 */
private fun startRunsEqual(widths: IntArray, index: Int, count: Int): Boolean {
    val base = widths[index]
    if (base <= 0) return false
    for (i in 1 until count) {
        val w = widths[index + i]
        if (w <= 0 || abs(w - base) > base * 0.4) return false
    }
    return true
}

/** Code 128 起点结构闸门：前 3 段近似 2:1:1。 */
private fun looksLikeCode128Start(widths: IntArray, runCount: Int, index: Int): Boolean {
    if (index + 6 > runCount) return false
    val w0 = widths[index].toDouble()
    val w1 = widths[index + 1].toDouble()
    val w2 = widths[index + 2].toDouble()
    if (w0 <= 0 || w1 <= 0 || w2 <= 0) return false
    val scale = (w0 + w1 + w2 + widths[index + 3] + widths[index + 4] + widths[index + 5]) / 11.0
    return abs(w0 / scale - 2.0) < 0.85 && abs(w1 / scale - 1.0) < 0.65 && abs(w2 / scale - 1.0) < 0.65
}

/** Code 39 起点结构闸门：起始 '*' 应能在合理误差内匹配。 */
private fun looksLikeCode39Start(widths: IntArray, runCount: Int, index: Int): Boolean {
    if (index + 9 > runCount) return false
    return matchCode39Char(widths, index)?.second == true
}

/** ITF 起点结构闸门：4 个窄元素。 */
private fun looksLikeITFStart(widths: IntArray, runCount: Int, index: Int): Boolean {
    return index + 4 <= runCount && itfCheckStart(widths, index) != null
}

/** Codabar 起点结构闸门：起始字符必须为 A/B/C/D。 */
private fun looksLikeCodabarStart(widths: IntArray, runCount: Int, index: Int): Boolean {
    if (index + 7 > runCount) return false
    val match = matchCodabarChar(widths, index) ?: return false
    return codabarIsStartStop(match.first)
}

/**
 * 在指定游程起点尝试全部允许码制的解码。
 * @param widths 游程宽度数组。
 * @param runCount 有效段数。
 * @param index 候选起始黑条段索引。
 * @param mask 码制掩码（QC1DBarcodeTypeMask）。
 * @return 解码成功返回结果；失败返回 null。
 */
fun qc1DDecodeAtIndex(
    widths: IntArray,
    runCount: Int,
    index: Int,
    mask: Int = QC1DBarcodeTypeMask.ALL
): QC1DRunDecode? {
    val remaining = runCount - index
    if (index < 0 || index >= runCount || remaining < 13) return null
    var addonText: String? = null

    if (remaining >= 59 && (mask and 3) != 0 && startRunsEqual(widths, index, 3)) {
        val ean = qc1DDecodeEANRuns(widths, index, remaining)
        if (ean != null) {
            val (text, isUPC) = ean
            val type = when {
                isUPC && (mask and QC1DBarcodeTypeMask.UPCA) != 0 -> QC1DBarcodeType.UPCA
                (mask and QC1DBarcodeTypeMask.EAN13) != 0 -> QC1DBarcodeType.EAN13
                else -> null
            }
            if (type != null) {
                val mainText = if (isUPC && type == QC1DBarcodeType.UPCA) text.substring(1) else text
                if (remaining >= 74 && widths[index + 59] > 0) {
                    val module = (widths[index].toDouble() + widths[index + 1] + widths[index + 2]) / 3.0
                    if (module > 0.0 && widths[index + 59] >= module * 4.0) {
                        addonText = qc1DDecodeEANAddonRuns(widths, index + 60, remaining - 60, module)
                    }
                }
                return QC1DRunDecode(mainText, type, addonText)
            }
        }
    }
    if (remaining >= 19 && (mask and QC1DBarcodeTypeMask.CODE128) != 0 &&
        looksLikeCode128Start(widths, runCount, index)
    ) {
        qc1DDecodeCode128Runs(widths, index, remaining)?.let { return QC1DRunDecode(it, QC1DBarcodeType.CODE128) }
    }
    if (remaining >= 19 && (mask and QC1DBarcodeTypeMask.CODE39) != 0 &&
        looksLikeCode39Start(widths, runCount, index)
    ) {
        qc1DDecodeCode39Runs(widths, index, remaining)?.let { return QC1DRunDecode(it, QC1DBarcodeType.CODE39) }
    }
    if (remaining >= 27 && (mask and QC1DBarcodeTypeMask.ITF) != 0 &&
        looksLikeITFStart(widths, runCount, index)
    ) {
        qc1DDecodeITFRuns(widths, index, remaining)?.let { return QC1DRunDecode(it.first, QC1DBarcodeType.ITF) }
    }
    if (remaining >= 23 && (mask and QC1DBarcodeTypeMask.CODABAR) != 0 &&
        looksLikeCodabarStart(widths, runCount, index)
    ) {
        qc1DDecodeCodabarRuns(widths, index, remaining)?.let { return QC1DRunDecode(it.first, QC1DBarcodeType.CODABAR) }
    }
    return null
}

/*
 * QC1DEncode.kt
 * QcoreScanKit-Kotlin
 *
 * 一维码模块序列生成与灰度图渲染，等价移植自 iOS Core/OneD/QC1DEncode.m：
 * 支持 EAN-13 / UPC-A / Code 128 / Code 39 / ITF(ITF-14) / Codabar，
 * 输出带白色静区的 8 位灰度图，可直接由 QC1D 解码 API 回读校验。
 */
package com.qcorescankit.oned

import com.qcorescankit.core.imageproc.QCGrayImage

/** 一维码生成错误，携带与 iOS QC1DErrorCode 对齐的错误码。 */
class QC1DEncodeException(val errorCode: QC1DErrorCode, message: String) : Exception(message)

/**
 * 将模块布尔序列渲染为带白色静区的 8 位灰度图。
 * @param bits 模块位图（true = 黑条）。
 * @param opts 生成选项（静区、模块宽度、高度）。
 * @return 灰度图；像素值为 0（黑）或 255（白）。
 */
private fun renderModules(bits: BooleanArray, opts: QC1DGenerateOptions): QCGrayImage {
    val totalModules = bits.size + opts.quietZone * 2
    val width = totalModules * opts.moduleWidth
    val height = opts.height
    val gray = QCGrayImage(width, height)
    for (i in gray.pix.indices) gray.pix[i] = (-1).toByte()
    val quietPixels = opts.quietZone * opts.moduleWidth
    for (i in bits.indices) {
        if (!bits[i]) continue
        val x0 = quietPixels + i * opts.moduleWidth
        for (y in 0 until height) {
            val row = y * width
            for (dx in 0 until opts.moduleWidth) gray.pix[row + x0 + dx] = 0
        }
    }
    return gray
}

/** 向模块缓冲追加定宽条空段，交替黑白。 */
private fun appendRuns(
    bits: MutableList<Boolean>, widths: IntArray, startBlack: Boolean
): Boolean {
    var black = startBlack
    for (w in widths) {
        repeat(w) { bits.add(black) }
        black = !black
    }
    return black
}

/** 将模板字符串（如 "212222"）追加为模块位图。 */
private fun appendPattern(bits: MutableList<Boolean>, pattern: IntArray, startBlack: Boolean): Boolean {
    var black = startBlack
    for (w in pattern) {
        repeat(w) { bits.add(black) }
        black = !black
    }
    return black
}

/** 校验数字字符串长度与内容。 */
private fun validateDigits(text: String, minLen: Int, maxLen: Int): Boolean =
    text.length in minLen..maxLen && text.all { it in '0'..'9' }

/**
 * 编码 EAN-13 / UPC-A 为 95 模块序列。
 * EAN-13 接受 12 位（自动补校验位）或 13 位（校验位必须正确）；
 * UPC-A 接受 11 位（自动补校验位）或 12 位（校验位必须正确），等价于前导 0 的 EAN-13。
 * @param text 数字文本。
 * @param isUPC 是否按 UPC-A 规则解析。
 * @return 95 位模块序列；失败抛 QC1DEncodeException。
 */
private fun encodeEAN(text: String, isUPC: Boolean): BooleanArray {
    val digits: String
    if (isUPC) {
        if (!validateDigits(text, 11, 12)) {
            throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "UPC-A 生成失败：文本必须为 11 或 12 位数字。")
        }
        digits = if (text.length == 11) {
            text + qc1DUPCACheckDigit(text)
        } else {
            if (text[11] - '0' != qc1DUPCACheckDigit(text.take(11))) {
                throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "UPC-A 生成失败：12 位文本校验位不正确。")
            }
            text
        }
        // UPC-A 按前导 0 的 EAN-13 编码
        return encodeEAN("0$digits", false)
    } else {
        if (!validateDigits(text, 12, 13)) {
            throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "EAN-13 生成失败：文本必须为 12 或 13 位数字。")
        }
        digits = if (text.length == 12) {
            text + qc1DEAN13CheckDigit(text)
        } else {
            if (text[12] - '0' != qc1DEAN13CheckDigit(text.take(12))) {
                throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "EAN-13 生成失败：13 位文本校验位不正确。")
            }
            text
        }
    }
    val bits = mutableListOf<Boolean>()
    var black = true
    black = appendRuns(bits, intArrayOf(1, 1, 1), black) // 起始符
    val firstDigit = digits[0] - '0'
    val parity = QC1D_EAN_PARITY[firstDigit]
    for (i in 0 until 6) {
        val d = digits[1 + i] - '0'
        black = appendRuns(bits, if (parity[i] == 'G') QC1D_EAN_G_WIDTHS[d] else QC1D_EAN_L_WIDTHS[d], black)
    }
    black = appendRuns(bits, intArrayOf(1, 1, 1, 1, 1), black) // 中间符
    for (i in 0 until 6) {
        black = appendRuns(bits, QC1D_EAN_L_WIDTHS[digits[7 + i] - '0'], black)
    }
    appendRuns(bits, intArrayOf(1, 1, 1), black) // 终止符
    return bits.toBooleanArray()
}

/**
 * 编码 Code 128 为 Start B + 数据 + 模 103 校验 + Stop 模块序列。
 * @param text ASCII 0x20..0x7E，长度 1..160。
 * @return 模块序列。
 */
private fun encodeCode128(text: String): BooleanArray {
    if (text.isEmpty()) throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Code 128 生成失败：文本不能为空。")
    if (text.length > 160) throw QC1DEncodeException(QC1DErrorCode.ENCODE_TOO_LONG, "Code 128 生成失败：文本长度不能超过 160 个字符。")
    if (text.any { it.code < 0x20 || it.code > 0x7E }) {
        throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Code 128 生成失败：仅支持 ASCII 0x20..0x7E 可打印字符。")
    }
    val bits = mutableListOf<Boolean>()
    var black = appendPattern(bits, QC1D_CODE128_PATTERNS[104], true) // Start B
    var checksum = 104
    for (i in text.indices) {
        val value = text[i].code - 32
        checksum = (checksum + value * (i + 1)) % 103
        black = appendPattern(bits, QC1D_CODE128_PATTERNS[value], black)
    }
    appendPattern(bits, QC1D_CODE128_PATTERNS[checksum], black)
    appendPattern(bits, QC1D_CODE128_PATTERNS[106], black) // Stop（7 段，起始必须为黑条）
    return bits.toBooleanArray()
}

/**
 * 编码 Code 39 为 `*数据*` 模块序列，每个字符 9 元素宽窄 + 1 模块间隔。
 * @param text 标准 43 字符集，小写自动转大写，长度 1..100。
 * @return 模块序列。
 */
private fun encodeCode39(text: String): BooleanArray {
    if (text.isEmpty()) throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Code 39 生成失败：文本不能为空。")
    if (text.length > 100) throw QC1DEncodeException(QC1DErrorCode.ENCODE_TOO_LONG, "Code 39 生成失败：文本长度不能超过 100 个字符。")
    val upper = text.uppercase()
    val charMasks = mutableListOf<Int>()
    for (ch in upper) {
        val idx = QC1D_CODE39_ALPHABET.indexOf(ch)
        if (idx < 0) throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Code 39 生成失败：仅支持标准 43 字符集合。")
        charMasks.add(QC1D_CODE39_ENCODINGS[idx])
    }
    val bits = mutableListOf<Boolean>()
    fun appendChar(mask: Int, startBlack: Boolean): Boolean {
        var black = startBlack
        for (i in 0 until 9) {
            val wide = ((mask shr (8 - i)) and 1) != 0
            repeat(if (wide) 3 else 1) { bits.add(black) }
            black = !black
        }
        repeat(1) { bits.add(false) } // 字符间 1 模块窄空白
        return true
    }
    appendChar(QC1D_CODE39_ASTERISK, true)
    for (mask in charMasks) appendChar(mask, true)
    // 末尾星号不追加额外间隔
    var black = true
    for (i in 0 until 9) {
        val wide = ((QC1D_CODE39_ASTERISK shr (8 - i)) and 1) != 0
        repeat(if (wide) 3 else 1) { bits.add(black) }
        black = !black
    }
    return bits.toBooleanArray()
}

/**
 * 编码 ITF / ITF-14，交叉 2-of-5，起始 1:1:1:1、终止 3:1:1。
 * 13 位数字自动补 ITF-14 校验位；14 位必须校验通过；通用 ITF 为偶数位数字 4..120。
 * @param text 数字文本。
 * @return 模块序列。
 */
private fun encodeITF(text: String): BooleanArray {
    if (!validateDigits(text, 4, 120)) {
        throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "ITF 生成失败：文本必须为 4 到 120 位数字。")
    }
    val digits = when (text.length) {
        13 -> text + qc1DITF14CheckDigit(text)
        14 -> {
            if (text[13] - '0' != qc1DITF14CheckDigit(text.take(13))) {
                throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "ITF 生成失败：14 位 ITF-14 校验位不正确。")
            }
            text
        }
        else -> {
            if (text.length % 2 != 0) {
                throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "ITF 生成失败：通用 ITF 文本必须为偶数位数字。")
            }
            text
        }
    }
    val bits = mutableListOf<Boolean>()
    var black = appendRuns(bits, intArrayOf(1, 1, 1, 1), true)
    var i = 0
    while (i < digits.length) {
        val barMask = QC1D_ITF_DIGIT_PATTERNS[digits[i] - '0']
        val spaceMask = QC1D_ITF_DIGIT_PATTERNS[digits[i + 1] - '0']
        for (j in 0 until 5) {
            val barW = if (((barMask shr (4 - j)) and 1) != 0) 3 else 1
            val spaceW = if (((spaceMask shr (4 - j)) and 1) != 0) 3 else 1
            repeat(barW) { bits.add(black) }; black = !black
            repeat(spaceW) { bits.add(black) }; black = !black
        }
        i += 2
    }
    appendRuns(bits, intArrayOf(3, 1, 1), black)
    return bits.toBooleanArray()
}

/**
 * 编码 Codabar，每字符 7 元素宽窄 + 1 模块间隔；数据字符为 `0-9-$:/.+`，起止符为 A-D。
 * 未自带起止符时自动补 `A...A`。
 * @param text 待编码文本。
 * @return 模块序列。
 */
private fun encodeCodabar(text: String): BooleanArray {
    if (text.isEmpty()) throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Codabar 生成失败：文本不能为空。")
    var start = 'A'
    var stop = 'A'
    var work = text
    val firstGuard = text.first() in 'A'..'D'
    val lastGuard = text.last() in 'A'..'D'
    if (firstGuard || lastGuard) {
        if (!(firstGuard && lastGuard) || text.length < 3) {
            throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Codabar 生成失败：起止符必须成对出现且中间包含数据。")
        }
        start = text.first(); stop = text.last()
        work = text.substring(1, text.length - 1)
    }
    if (work.isEmpty()) throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Codabar 生成失败：数据长度必须为 1 到 120 个字符。")
    if (work.length > 120) throw QC1DEncodeException(QC1DErrorCode.ENCODE_TOO_LONG, "Codabar 生成失败：数据长度不能超过 120 个字符。")
    val full = start.toString() + work + stop
    val bits = mutableListOf<Boolean>()
    for (n in full.indices) {
        val idx = QC1D_CODABAR_ALPHABET.indexOf(full[n])
        if (idx < 0) throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Codabar 生成失败：包含不支持的字符。")
        if (n > 0 && n < full.lastIndex && idx >= 16) {
            throw QC1DEncodeException(QC1DErrorCode.ENCODE_INVALID_TEXT, "Codabar 生成失败：数据中间不能包含 A-D 起止符。")
        }
        val mask = QC1D_CODABAR_ENCODINGS[idx]
        var black = true
        for (i in 0 until 7) {
            val wide = ((mask shr (6 - i)) and 1) != 0
            repeat(if (wide) 3 else 1) { bits.add(black) }
            black = !black
        }
        if (n < full.lastIndex) bits.add(false)
    }
    return bits.toBooleanArray()
}

/**
 * 根据码制生成一维码模块序列。
 * @param text 待编码文本。
 * @param symbology 目标码制。
 * @return 模块位图（true = 黑条）。
 */
fun qc1DEncodeModules(text: String, symbology: QC1DBarcodeType): BooleanArray = when (symbology) {
    QC1DBarcodeType.EAN13 -> encodeEAN(text, false)
    QC1DBarcodeType.UPCA -> encodeEAN(text, true)
    QC1DBarcodeType.CODE128 -> encodeCode128(text)
    QC1DBarcodeType.CODE39 -> encodeCode39(text)
    QC1DBarcodeType.ITF -> encodeITF(text)
    QC1DBarcodeType.CODABAR -> encodeCodabar(text)
    else -> throw QC1DEncodeException(QC1DErrorCode.INVALID_ARGUMENT, "一维码生成失败：不支持的码制。")
}

/**
 * 根据码制生成一维码灰度图（含白色静区）。
 * @param text 待编码文本。
 * @param symbology 目标码制。
 * @param opts 生成选项。
 * @return 灰度图；参数或文本非法时抛 QC1DEncodeException。
 */
fun qc1DCreateGrayImage(
    text: String,
    symbology: QC1DBarcodeType,
    opts: QC1DGenerateOptions = QC1DGenerateOptions()
): QCGrayImage {
    if (opts.quietZone !in 0..64 || opts.moduleWidth !in 1..16 || opts.height !in 1..1024) {
        throw QC1DEncodeException(QC1DErrorCode.INVALID_ARGUMENT, "quietZone 需在 0..64，moduleWidth 需在 1..16，height 需在 1..1024。")
    }
    val modules = qc1DEncodeModules(text, symbology)
    val totalModules = modules.size + opts.quietZone * 2
    if (totalModules * opts.moduleWidth > 16384 || opts.height > 16384) {
        throw QC1DEncodeException(QC1DErrorCode.ENCODE_TOO_LONG, "一维码生成失败：输出图片尺寸超出限制。")
    }
    return renderModules(modules, opts)
}

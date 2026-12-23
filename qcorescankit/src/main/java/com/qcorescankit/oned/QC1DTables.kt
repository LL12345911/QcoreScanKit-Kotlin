/*
 * QC1DTables.kt
 * QcoreScanKit-Kotlin
 *
 * 一维码公共码表与校验/图书编号辅助函数，等价移植自 iOS Core/OneD：
 * QC1DEAN.h / QC1DCode128.h / QC1DCode39.h / QC1DITF.h / QC1DCodabar.h / QC1D.m。
 */
package com.qcorescankit.oned

/** 支持的一维码码制，数值与 iOS QC1DBarcodeType 一一对应。 */
enum class QC1DBarcodeType(val value: Int, val label: String) {
    UNKNOWN(0, "UNKNOWN"),
    EAN13(1, "EAN-13"),
    UPCA(2, "UPC-A"),
    CODE128(3, "Code 128"),
    CODE39(4, "Code 39"),
    ITF(5, "ITF"),
    CODABAR(6, "Codabar");

    companion object {
        /** 按数值查码制；未知数值返回 UNKNOWN。 */
        fun from(value: Int): QC1DBarcodeType = entries.firstOrNull { it.value == value } ?: UNKNOWN
    }
}

/** 码制筛选位掩码，与 iOS QC1DBarcodeTypeMask 一致。 */
object QC1DBarcodeTypeMask {
    const val EAN13 = 1 shl 0
    const val UPCA = 1 shl 1
    const val CODE128 = 1 shl 2
    const val CODE39 = 1 shl 3
    const val ITF = 1 shl 4
    const val CODABAR = 1 shl 5
    const val ALL = EAN13 or UPCA or CODE128 or CODE39 or ITF or CODABAR

    /** 将码制转换为单bit掩码。 */
    fun bitOf(type: QC1DBarcodeType): Int = when (type) {
        QC1DBarcodeType.EAN13 -> EAN13
        QC1DBarcodeType.UPCA -> UPCA
        QC1DBarcodeType.CODE128 -> CODE128
        QC1DBarcodeType.CODE39 -> CODE39
        QC1DBarcodeType.ITF -> ITF
        QC1DBarcodeType.CODABAR -> CODABAR
        else -> 0
    }
}

/** 图书/期刊编号类型，与 iOS QC1DBookCodeKind 对应。 */
enum class QC1DBookCodeKind(val value: Int) {
    UNKNOWN(0), ISBN10(1), ISBN13(2), ISSN(3);

    companion object {
        fun from(value: Int): QC1DBookCodeKind = entries.firstOrNull { it.value == value } ?: UNKNOWN
    }
}

/** EAN L 码（与右侧 R 码共用宽度序列）4 段条空模块数，按数字 0..9 索引。 */
val QC1D_EAN_L_WIDTHS: Array<IntArray> = arrayOf(
    intArrayOf(3, 2, 1, 1), intArrayOf(2, 2, 2, 1), intArrayOf(2, 1, 2, 2),
    intArrayOf(1, 4, 1, 1), intArrayOf(1, 1, 3, 2), intArrayOf(1, 2, 3, 1),
    intArrayOf(1, 1, 1, 4), intArrayOf(1, 3, 1, 2), intArrayOf(1, 2, 1, 3),
    intArrayOf(3, 1, 1, 2)
)

/** EAN G 码（偶校验）4 段条空模块数，按数字 0..9 索引。 */
val QC1D_EAN_G_WIDTHS: Array<IntArray> = arrayOf(
    intArrayOf(1, 1, 2, 3), intArrayOf(1, 2, 2, 2), intArrayOf(2, 2, 1, 2),
    intArrayOf(1, 1, 4, 1), intArrayOf(2, 3, 1, 1), intArrayOf(1, 3, 2, 1),
    intArrayOf(4, 1, 1, 1), intArrayOf(2, 1, 3, 1), intArrayOf(3, 1, 2, 1),
    intArrayOf(2, 1, 1, 3)
)

/** EAN-13 首位数字对应的左半 6 位 L/G 奇偶模式。 */
val QC1D_EAN_PARITY: Array<String> = arrayOf(
    "LLLLLL", "LLGLGG", "LLGGLG", "LLGGGL", "LGLLGG",
    "LGGLLG", "LGGGLL", "LGLGLG", "LGLGGL", "LGGLGL"
)

/** EAN-5 附加码首位数字对应的 L/G 奇偶模式。 */
val QC1D_EAN_ADDON5_PARITY: Array<String> = arrayOf(
    "GGLLL", "GLGLL", "GLLGL", "GLLLG", "LGGLL",
    "LLGGL", "LLLGG", "LGLGL", "LGLLG", "LLGLG"
)

/** Code 128 符号 0..106 的 6/7 段条空宽度模板（106 为 7 段 Stop）。 */
val QC1D_CODE128_PATTERNS: Array<IntArray> = arrayOf(
    "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312", "132212", "221213",
    "221312", "231212", "112232", "122132", "122231", "113222", "123122", "123221", "223211", "221132",
    "221231", "213212", "223112", "312131", "311222", "321122", "321221", "312212", "322112", "322211",
    "212123", "212321", "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
    "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121", "313121", "211331",
    "231131", "213113", "213311", "213131", "311123", "311321", "331121", "312113", "312311", "332111",
    "314111", "221411", "431111", "111224", "111422", "121124", "121421", "141122", "141221", "112214",
    "112412", "122114", "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
    "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112", "421211", "212141",
    "214121", "412121", "111143", "111341", "131141", "114113", "114311", "411113", "411311", "113141",
    "114131", "311141", "411131", "211412", "211214", "211232", "2331112"
).map { pattern -> pattern.map { it - '0' }.toIntArray() }.toTypedArray()

/** Code 39 标准 43 字符表，索引与宽窄掩码表一致。 */
const val QC1D_CODE39_ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-. \$/+%"

/** Code 39 43 个字符的 9 元素宽窄掩码，bit = 1 表示宽元素。 */
val QC1D_CODE39_ENCODINGS = intArrayOf(
    0x034, 0x121, 0x061, 0x160, 0x031, 0x130, 0x070, 0x025, 0x124, 0x064,
    0x109, 0x049, 0x148, 0x019, 0x118, 0x058, 0x00D, 0x10C, 0x04C, 0x01C,
    0x103, 0x043, 0x142, 0x013, 0x112, 0x052, 0x007, 0x106, 0x046, 0x016,
    0x181, 0x0C1, 0x1C0, 0x091, 0x190, 0x0D0, 0x085, 0x184, 0x0C4, 0x0A8,
    0x0A2, 0x08A, 0x02A
)

/** Code 39 起止符 '*' 的 9 元素宽窄掩码。 */
const val QC1D_CODE39_ASTERISK = 0x094

/** ITF 交叉 2-of-5 数字掩码，bit = 1 表示宽元素，高位对应第 1 个元素。 */
val QC1D_ITF_DIGIT_PATTERNS = intArrayOf(0x06, 0x11, 0x09, 0x18, 0x05, 0x14, 0x0C, 0x03, 0x12, 0x0A)

/** Codabar 20 个字符表，索引 16..19 为 A/B/C/D 起止符。 */
const val QC1D_CODABAR_ALPHABET = "0123456789-\$:/.+ABCD"

/** Codabar 20 个字符的 7 元素宽窄掩码，bit = 1 表示宽元素。 */
val QC1D_CODABAR_ENCODINGS = intArrayOf(
    0x03, 0x06, 0x09, 0x60, 0x12, 0x42, 0x21, 0x24, 0x30, 0x48,
    0x0C, 0x18, 0x45, 0x51, 0x54, 0x15, 0x1A, 0x29, 0x0B, 0x0E
)

/** 宽窄比候选：2.0 / 2.5 / 3.0，覆盖主流打印与屏幕渲染。 */
val QC1D_WIDE_RATIOS = doubleArrayOf(2.0, 2.5, 3.0)

/**
 * 计算 EAN-13 的校验位（输入前 12 位数字，奇数位权重 1、偶数位权重 3）。
 * @param digits 长度为 12 的数字字符串。
 * @return 校验位 0..9；输入非法返回 -1。
 */
fun qc1DEAN13CheckDigit(digits: String): Int {
    if (digits.length != 12 || digits.any { it !in '0'..'9' }) return -1
    var sum = 0
    for (i in 0 until 12) sum += (digits[i] - '0') * (if (i % 2 == 0) 1 else 3)
    return (10 - sum % 10) % 10
}

/**
 * 计算 UPC-A 的校验位（输入前 11 位数字，奇数位权重 3、偶数位权重 1）。
 * @param digits 长度为 11 的数字字符串。
 * @return 校验位 0..9；输入非法返回 -1。
 */
fun qc1DUPCACheckDigit(digits: String): Int {
    if (digits.length != 11 || digits.any { it !in '0'..'9' }) return -1
    var sum = 0
    for (i in 0 until 11) sum += (digits[i] - '0') * (if (i % 2 == 0) 3 else 1)
    return (10 - sum % 10) % 10
}

/**
 * 计算 ITF-14 / GTIN-14 的校验位（输入前 13 位数字，奇数位权重 3、偶数位权重 1）。
 * @param digits 长度为 13 的数字字符串。
 * @return 校验位 0..9；输入非法返回 -1。
 */
fun qc1DITF14CheckDigit(digits: String): Int {
    if (digits.length != 13 || digits.any { it !in '0'..'9' }) return -1
    var sum = 0
    for (i in 0 until 13) sum += (digits[i] - '0') * (if (i % 2 == 0) 3 else 1)
    return (10 - sum % 10) % 10
}

/**
 * 校验 EAN-13 的 13 位数字校验位。
 * @param digits 13 位数字数组或字符串。
 * @return 校验通过返回 true。
 */
fun qc1DVerifyEAN13Checksum(digits: IntArray): Boolean {
    if (digits.size != 13) return false
    var sum = 0
    for (i in 0 until 12) sum += digits[i] * (if ((11 - i) % 2 == 0) 3 else 1)
    return digits[12] == (10 - sum % 10) % 10
}

/**
 * 归一化图书/期刊编号：移除 `-`、空格、制表与换行，小写 x 转大写 X。
 * @param code 原始编号，可为 null。
 * @return 归一化后的字符串；含非法字符或结果为空时返回 null。
 */
fun qc1DNormalizeBookCode(code: String?): String? {
    if (code.isNullOrEmpty()) return null
    val sb = StringBuilder(code.length)
    for (ch in code) {
        if (ch == '-' || ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') continue
        val c = if (ch == 'x') 'X' else ch
        if (!((c >= '0' && c <= '9') || c == 'X')) return null
        sb.append(c)
    }
    return sb.toString().ifEmpty { null }
}

/** 校验归一化后的编号字符是否合法（仅数字，末位可允许 X）。 */
private fun bookCharsValid(code: String, allowXLast: Boolean): Boolean {
    if (code.isEmpty()) return false
    for (i in code.indices) {
        val ch = code[i]
        val digit = ch in '0'..'9'
        val lastX = allowXLast && i == code.lastIndex && ch == 'X'
        if (!digit && !lastX) return false
    }
    return true
}

/**
 * 校验 ISBN-10（允许连字符/空格，末位可为 X，加权和 mod 11 == 0）。
 * @param code ISBN-10 文本。
 * @return 合法返回 true。
 */
fun qc1DValidateISBN10(code: String?): Boolean {
    val normalized = qc1DNormalizeBookCode(code) ?: return false
    if (normalized.length != 10 || !bookCharsValid(normalized, true)) return false
    var sum = 0
    for (i in 0 until 10) {
        val v = if (normalized[i] == 'X') 10 else normalized[i] - '0'
        sum += v * (10 - i)
    }
    return sum % 11 == 0
}

/**
 * 将 ISBN-10 转换为 ISBN-13（补 978 前缀并重新计算 EAN-13 校验位）。
 * @param isbn10 ISBN-10 文本。
 * @return 合法输入返回 13 位 ISBN-13；否则返回 null。
 */
fun qc1DConvertISBN10ToISBN13(isbn10: String?): String? {
    val normalized = qc1DNormalizeBookCode(isbn10) ?: return null
    if (!qc1DValidateISBN10(normalized)) return null
    val prefix = "978" + normalized.take(9)
    return prefix + qc1DEAN13CheckDigit(prefix).toString()
}

/**
 * 校验 ISBN-13（978/979 前缀且 EAN-13 校验位正确）。
 * @param code ISBN-13 文本。
 * @return 合法返回 true。
 */
fun qc1DValidateISBN13(code: String?): Boolean {
    val normalized = qc1DNormalizeBookCode(code) ?: return false
    if (normalized.length != 13 || !bookCharsValid(normalized, false)) return false
    if (!(normalized[0] == '9' && normalized[1] == '7' && (normalized[2] == '8' || normalized[2] == '9'))) return false
    return normalized[12] - '0' == qc1DEAN13CheckDigit(normalized.take(12))
}

/**
 * 校验 ISSN（8 位，末位可为 X，加权和 mod 11 == 0）。
 * @param issn ISSN 文本。
 * @return 合法返回 true。
 */
fun qc1DValidateISSN(issn: String?): Boolean {
    val normalized = qc1DNormalizeBookCode(issn) ?: return false
    if (normalized.length != 8 || !bookCharsValid(normalized, true)) return false
    var sum = 0
    for (i in 0 until 8) {
        sum += if (i == 7 && normalized[i] == 'X') 10 else (normalized[i] - '0') * (8 - i)
    }
    return sum % 11 == 0
}

/**
 * 识别并校验图书/期刊编号类型。
 * @param code 编号文本。
 * @return ISBN10 / ISBN13 / ISSN；非法或未知返回 UNKNOWN。
 */
fun qc1DClassifyBookCode(code: String?): QC1DBookCodeKind = when {
    qc1DValidateISBN10(code) -> QC1DBookCodeKind.ISBN10
    qc1DValidateISBN13(code) -> QC1DBookCodeKind.ISBN13
    qc1DValidateISSN(code) -> QC1DBookCodeKind.ISSN
    else -> QC1DBookCodeKind.UNKNOWN
}

/**
 * 从 ISSN 的 EAN-13 条码文本（977 前缀）还原 8 位 ISSN。
 * @param ean13 13 位 EAN-13 文本。
 * @return 977 前缀且 EAN-13 校验通过时返回含校验位的 8 位 ISSN；否则返回 null。
 */
fun qc1DISSNFromEAN13(ean13: String?): String? {
    val normalized = qc1DNormalizeBookCode(ean13) ?: return null
    if (normalized.length != 13 || !bookCharsValid(normalized, false)) return null
    if (!(normalized[0] == '9' && normalized[1] == '7' && normalized[2] == '7')) return null
    if (normalized[12] - '0' != qc1DEAN13CheckDigit(normalized.take(12))) return null
    var sum = 0
    for (i in 0 until 7) sum += (normalized[3 + i] - '0') * (8 - i)
    var check = 11 - sum % 11
    if (check == 11) check = 0
    return normalized.substring(3, 10) + (if (check == 10) 'X' else ('0'.code + check).toChar())
}

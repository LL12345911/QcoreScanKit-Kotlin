/*
 * QCQRCodec.kt
 * QcoreScanKit-Kotlin
 *
 * QR Code（ISO/IEC 18004）高层编解码器：
 * 数据段编码（Numeric / Alphanumeric / Byte / ECI 26 UTF-8）、版本自动选择、
 * RS 分块交织、8 掩码罚分选优、格式/版本信息、码字提取与软/硬 RS 纠错、数据段解析。
 * 等价移植自 iOS Core/Decoder/QCQRCodecInternal.h、QCDecoder.m 与 Core/Public/QCQR.m。
 */
package com.qcorescankit.core.decoder

import java.nio.charset.Charset
import kotlin.math.*

/** 解码后的 QR 数据结果。 */
data class QCQRDecoded(
    val text: String,
    val rawBytes: ByteArray,
    val version: Int,
    val ecLevel: QCECLevel,
    val bitErrors: Int = 0
)

/** 字母数字模式字符集（ISO/IEC 18004 Table 5）。 */
private const val ALPHANUMERIC_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

private fun isNumeric(s: String) = s.isNotEmpty() && s.all { it in '0'..'9' }
private fun isAlphanumeric(s: String) = s.isNotEmpty() && s.all { it in ALPHANUMERIC_CHARS }

/**
 * 选择能容纳给定数据位数的最小 QR 版本（或指定版本）。
 * @param dataBits 待编码数据位数（含模式指示符与字符计数位）。
 * @param ecLevel 纠错等级。
 * @param forcedVersion 强制版本 1..40；为 0 时自动选择。
 * @return 版本号 1..40；容量不足返回 -1。
 */
private fun chooseVersion(dataBits: Int, ecLevel: QCECLevel, forcedVersion: Int): Int {
    val start = if (forcedVersion in 1..40) forcedVersion else 1
    val end = if (forcedVersion in 1..40) forcedVersion else 40
    for (v in start..end) {
        val spec = qcECBlockSpec(v, ecLevel) ?: continue
        if (dataBits <= spec.dataCodewords * 8) return v
    }
    return -1
}

/** 字符计数位的宽度（按版本区间与模式）。 */
private fun charCountBits(version: Int, mode: Int): Int = when (mode) {
    1 -> if (version <= 9) 10 else if (version <= 26) 12 else 14      // Numeric
    2 -> if (version <= 9) 9 else if (version <= 26) 11 else 13       // Alphanumeric
    4 -> if (version <= 9) 8 else 16                                  // Byte
    8 -> if (version <= 9) 8 else if (version <= 26) 10 else 12       // Kanji
    else -> 8
}

/**
 * 将文本编码为 QR 数据段位流（含模式指示符与字符计数位，不含终止符与填充）。
 * @param text 待编码文本。
 * @param version 用于确定字符计数位宽的版本 1..40。
 * @return 数据段位流写入器。
 */
private fun encodeSegments(text: String, version: Int): QCBitWriter {
    val writer = QCBitWriter()
    val utf8 = text.toByteArray(Charsets.UTF_8)
    val hasNonAscii = utf8.any { (it.toInt() and 0x80) != 0 }
    when {
        isNumeric(text) -> {
            writer.appendBits(1, 4)
            writer.appendBits(text.length, charCountBits(version, 1))
            var i = 0
            while (i + 3 <= text.length) {
                writer.appendBits(text.substring(i, i + 3).toInt(), 10)
                i += 3
            }
            val rem = text.length - i
            if (rem == 1) writer.appendBits(text[i] - '0', 4)
            else if (rem == 2) writer.appendBits((text[i] - '0') * 10 + (text[i + 1] - '0'), 7)
        }
        isAlphanumeric(text) -> {
            writer.appendBits(2, 4)
            writer.appendBits(text.length, charCountBits(version, 2))
            var i = 0
            while (i + 2 <= text.length) {
                val v = ALPHANUMERIC_CHARS.indexOf(text[i]) * 45 + ALPHANUMERIC_CHARS.indexOf(text[i + 1])
                writer.appendBits(v, 11)
                i += 2
            }
            if (i < text.length) writer.appendBits(ALPHANUMERIC_CHARS.indexOf(text[i]), 6)
        }
        else -> {
            // 非 ASCII 文本写入 ECI 26（UTF-8），ASCII 文本保持默认字节解释
            if (hasNonAscii) {
                writer.appendBits(7, 4)       // ECI 模式指示符
                writer.appendBits(26, 8)      // ECI 26 = UTF-8
            }
            writer.appendBits(4, 4)           // Byte 模式指示符
            writer.appendBits(utf8.size, charCountBits(version, 4))
            for (b in utf8) writer.appendByte(b.toInt())
        }
    }
    return writer
}

/**
 * 按 QR 分块规格把数据码字拆分为 RS 块并交织输出完整码字序列。
 * @param data 数据码字数组（长度等于 spec.dataCodewords）。
 * @param spec 版本/纠错等级对应的 RS 分块规格。
 * @return 交织后的完整码字数组（长度等于 spec.totalCodewords）。
 */
private fun interleaveCodewords(data: ByteArray, spec: QCECBlockSpec): ByteArray {
    val blocks = mutableListOf<ByteArray>()
    var offset = 0
    repeat(spec.group1.count) {
        val chunk = data.copyOfRange(offset, offset + spec.group1.dataCodewords)
        offset += spec.group1.dataCodewords
        blocks.add(qcRSEncodeBlock(chunk, spec.ecPerBlock))
    }
    repeat(spec.group2.count) {
        val chunk = data.copyOfRange(offset, offset + spec.group2.dataCodewords)
        offset += spec.group2.dataCodewords
        blocks.add(qcRSEncodeBlock(chunk, spec.ecPerBlock))
    }
    val maxDataLen = maxOf(spec.group1.dataCodewords, spec.group2.dataCodewords)
    val out = ByteArray(spec.totalCodewords)
    var outIdx = 0
    // 先交织各块的数据码字
    for (i in 0 until maxDataLen) {
        for (b in blocks) {
            if (i < b.size - spec.ecPerBlock) out[outIdx++] = b[i]
        }
    }
    // 再交织各块的纠错码字
    for (i in 0 until spec.ecPerBlock) {
        for (b in blocks) out[outIdx++] = b[b.size - spec.ecPerBlock + i]
    }
    return out
}

/**
 * 沿右下角双列 zigzag 顺序把码字位写入矩阵非功能区。
 * @param matrix 目标矩阵（已绘制功能图形）。
 * @param codewords 交织后的完整码字序列。
 */
private fun placeCodewords(matrix: QCQRMatrix, codewords: ByteArray) {
    val dim = matrix.dimension
    var bitIdx = 0
    var upward = true
    var col = dim - 1
    while (col >= 1) {
        if (col == 6) col-- // 跳过垂直定时图案
        val rows = if (upward) dim - 1 downTo 0 else 0 until dim
        for (r in rows) {
            for (dc in 0..1) {
                val c = col - dc
                val idx = r * dim + c
                if (matrix.isFunction[idx]) continue
                val bit = if (bitIdx < codewords.size * 8) {
                    val byte = codewords[bitIdx ushr 3].toInt() and 0xFF
                    (byte ushr (7 - (bitIdx and 7))) and 1 != 0
                } else false
                matrix.modules[idx] = bit
                bitIdx++
            }
        }
        upward = !upward
        col -= 2
    }
}

/**
 * 按 zigzag 顺序从矩阵提取数据码字，并计算每个码字的置信度（用于软擦除 RS 解码）。
 * @param matrix 已去掩码的矩阵。
 * @param totalCodewords 预期码字总数。
 * @return Pair(码字数组, 置信度数组)；置信度越低表示该码字越不可靠。
 */
private fun readCodewords(
    matrix: QCQRMatrix, totalCodewords: Int, moduleConf: ByteArray? = null
): Pair<ByteArray, ByteArray> {
    val dim = matrix.dimension
    val bits = BooleanArray(totalCodewords * 8)
    val confBits = ByteArray(totalCodewords * 8)
    var bitIdx = 0
    var upward = true
    var col = dim - 1
    while (col >= 1) {
        if (col == 6) col--
        val rows = if (upward) dim - 1 downTo 0 else 0 until dim
        for (r in rows) {
            for (dc in 0..1) {
                val c = col - dc
                val idx = r * dim + c
                if (matrix.isFunction[idx]) continue
                if (bitIdx < bits.size) {
                    bits[bitIdx] = matrix.modules[idx]
                    // 局部 3x3 一致性作为软置信度：邻域越一致置信度越高
                    var agree = 0
                    for (dr in -1..1) for (dx in -1..1) {
                        val nr = r + dr
                        val nc = c + dx
                        if (nr in 0 until dim && nc in 0 until dim) {
                            if (matrix.modules[nr * dim + nc] == matrix.modules[idx]) agree++
                        }
                    }
                    var localConf = agree * 28
                    if (moduleConf != null && idx < moduleConf.size) {
                        localConf = minOf(localConf, moduleConf[idx].toInt() and 0xFF)
                    }
                    confBits[bitIdx] = localConf.toByte()
                    bitIdx++
                }
            }
        }
        upward = !upward
        col -= 2
    }
    val cw = ByteArray(totalCodewords)
    val conf = ByteArray(totalCodewords)
    for (i in 0 until totalCodewords) {
        var v = 0
        var minConf = 255
        for (j in 0 until 8) {
            val k = i * 8 + j
            if (k < bits.size) {
                v = (v shl 1) or if (bits[k]) 1 else 0
                minConf = minOf(minConf, confBits[k].toInt() and 0xFF)
            }
        }
        cw[i] = v.toByte()
        conf[i] = minConf.toByte()
    }
    return Pair(cw, conf)
}

/**
 * 反交织各 RS 块并执行硬/软纠错，返回数据码字数组。
 * @param codewords 从矩阵提取的交织码字。
 * @param confidences 与码字一一对应的置信度数组。
 * @param spec 版本/纠错等级对应的 RS 分块规格。
 * @return 解交织并纠错后的数据码字；纠错全部失败返回 null。
 */
private fun deinterleaveAndCorrect(
    codewords: ByteArray, confidences: ByteArray, spec: QCECBlockSpec
): Pair<ByteArray, Int>? {
    val blocks = mutableListOf<ByteArray>()
    val blockConf = mutableListOf<ByteArray>()
    val blockLengths = mutableListOf<Int>()
    repeat(spec.group1.count) { blockLengths.add(spec.group1.dataCodewords + spec.ecPerBlock) }
    repeat(spec.group2.count) { blockLengths.add(spec.group2.dataCodewords + spec.ecPerBlock) }
    val maxDataLen = maxOf(spec.group1.dataCodewords, spec.group2.dataCodewords)

    // 按块创建缓冲并按交织顺序填入
    repeat(blockLengths.size) {
        blocks.add(ByteArray(blockLengths[it]))
        blockConf.add(ByteArray(blockLengths[it]))
    }
    val dataPos = IntArray(blockLengths.size)
    var offset = 0
    for (i in 0 until maxDataLen) {
        for (b in blockLengths.indices) {
            if (i < blockLengths[b] - spec.ecPerBlock && offset < codewords.size) {
                blocks[b][dataPos[b]++] = codewords[offset]
                blockConf[b][dataPos[b] - 1] = confidences[offset]
                offset++
            }
        }
    }
    for (i in 0 until spec.ecPerBlock) {
        for (b in blockLengths.indices) {
            if (offset < codewords.size) {
                val pos = blockLengths[b] - spec.ecPerBlock + i
                blocks[b][pos] = codewords[offset]
                blockConf[b][pos] = confidences[offset]
                offset++
            }
        }
    }

    val data = ByteArray(spec.dataCodewords)
    var dataOffset = 0
    var errorBytes = 0
    for (b in blockLengths.indices) {
        val original = blocks[b].copyOf()
        val corrected = qcDecodeRSSoft(blocks[b], blockConf[b], spec.ecPerBlock)
            ?: qcDecodeRS(blocks[b], spec.ecPerBlock)?.let { Pair(it, 0) }
            ?: return null
        for (i in original.indices) {
            val diff = (original[i].toInt() xor corrected.first[i].toInt()) and 0xFF
            if (diff != 0) errorBytes += Integer.bitCount(diff)
        }
        val dataLen = blockLengths[b] - spec.ecPerBlock
        System.arraycopy(corrected.first, 0, data, dataOffset, dataLen)
        dataOffset += dataLen
    }
    return Pair(data, errorBytes)
}

/** 解析 QR 数据段中的 ECI 指派值。 */
private fun decodeEciCharset(assignment: Int): String = when (assignment) {
    26 -> "UTF-8"
    20, 21 -> "Shift_JIS"
    3, 4 -> "ISO-8859-1"
    9 -> "UTF-8"
    else -> "UTF-8"
}

/**
 * 校验终止符之后的补零与 0xEC/0x11 交替填充是否符合 ISO/IEC 18004。
 * 用于拒绝噪声下的 RS 误纠结果，避免输出无意义的乱码文本。
 * @param data 纠错后的数据码字数组。
 * @param bitPos 终止符读取后的位偏移。
 * @return true 表示填充合法。
 */
private fun validatePadding(data: ByteArray, bitPos: Int): Boolean {
    val totalBits = data.size * 8
    var p = bitPos.coerceAtMost(totalBits)
    // 终止符可能不足 4 位，补齐到字节边界的高位必须为 0
    while (p < totalBits && (p and 7) != 0) {
        val byteVal = data[p ushr 3].toInt() and 0xFF
        if (((byteVal ushr (7 - (p and 7))) and 1) != 0) return false
        p++
    }
    var expectEc = true
    while (p + 8 <= totalBits) {
        val b = data[p ushr 3].toInt() and 0xFF
        if (b != (if (expectEc) 0xEC else 0x11)) return false
        expectEc = !expectEc
        p += 8
    }
    while (p < totalBits) {
        val byteVal = data[p ushr 3].toInt() and 0xFF
        if (((byteVal ushr (7 - (p and 7))) and 1) != 0) return false
        p++
    }
    return true
}

/**
 * 解析解码后的数据码字，依次读取 Numeric / Alphanumeric / Byte / Kanji / ECI / FNC1 / 结构化追加段，
 * 并在遇到终止符或数据耗尽时返回文本与原始字节。
 * @param data 纠错后的数据码字数组。
 * @return 解码结果；无有效数据返回 null。
 */
private fun parseDataCodewords(data: ByteArray, version: Int = 0): QCQRDecoded? {
    val reader = QCBitReader(data)
    val out = java.io.ByteArrayOutputStream()
    var charset = "UTF-8"
    var ver = version
    // 未显式传入版本号时由数据码字总容量反推（仅作兜底）
    if (ver == 0) {
        for (v in 1..40) {
            val spec = qcECBlockSpec(v, QCECLevel.M) ?: continue
            if (spec.dataCodewords == data.size) { ver = v; break }
        }
        if (ver == 0) {
            for (v in 1..40) for (lv in QCECLevel.entries) {
                if (qcECBlockSpec(v, lv)?.dataCodewords == data.size) { ver = v; break }
            }
        }
    }
    var sawContent = false
    while (true) {
        if (reader.remaining < 4) {
            val tail = reader.readBits(reader.remaining)
            if (!sawContent && tail != 0) return null
            break
        }
        val mode = reader.readBits(4)
        if (mode == 0) break // 终止符
        when (mode) {
            1 -> { // Numeric：三元组 < 1000、二元组 < 100、单位数 < 10
                val count = reader.readBits(charCountBits(ver.coerceAtLeast(1), 1))
                if (count < 0) return null
                val sb = StringBuilder()
                var i = 0
                while (i + 3 <= count) {
                    val v = reader.readBits(10); if (v < 0 || v >= 1000) return null
                    sb.append(v.toString().padStart(3, '0')); i += 3
                }
                if (i + 2 <= count) {
                    val v = reader.readBits(7); if (v < 0 || v >= 100) return null
                    sb.append(v.toString().padStart(2, '0')); i += 2
                }
                if (i < count) {
                    val v = reader.readBits(4); if (v < 0 || v >= 10) return null
                    sb.append(('0'.code + v).toChar())
                }
                out.write(sb.toString().toByteArray(Charsets.US_ASCII))
                sawContent = true
            }
            2 -> { // Alphanumeric：双字符 < 2025、单字符 < 45
                val count = reader.readBits(charCountBits(ver.coerceAtLeast(1), 2))
                if (count < 0) return null
                val sb = StringBuilder()
                var i = 0
                while (i + 2 <= count) {
                    val v = reader.readBits(11); if (v < 0 || v >= 45 * 45) return null
                    sb.append(ALPHANUMERIC_CHARS[v / 45]).append(ALPHANUMERIC_CHARS[v % 45]); i += 2
                }
                if (i < count) {
                    val v = reader.readBits(6); if (v < 0 || v >= ALPHANUMERIC_CHARS.length) return null
                    sb.append(ALPHANUMERIC_CHARS[v])
                }
                out.write(sb.toString().toByteArray(Charsets.US_ASCII))
                sawContent = true
            }
            4 -> { // Byte：任一字节读取失败即拒绝，避免截断段被当成合法结果
                val count = reader.readBits(charCountBits(ver.coerceAtLeast(1), 4))
                if (count < 0) return null
                val seg = ByteArray(count)
                for (i in 0 until count) {
                    val b = reader.readByte(); if (b < 0) return null
                    seg[i] = b.toByte()
                }
                out.write(seg)
                sawContent = true
            }
            8 -> { // Kanji（Shift-JIS 双字节，13 位）
                val count = reader.readBits(charCountBits(ver.coerceAtLeast(1), 8))
                if (count < 0) return null
                val sjis = java.io.ByteArrayOutputStream()
                for (i in 0 until count) {
                    val v = reader.readBits(13); if (v < 0) return null
                    val low = v % 0xC0
                    if (low > 0xBC || low == 0x3F) return null
                    val assembled = ((v / 0xC0) shl 8) or low
                    val c = assembled + if (assembled < 0x1F00) 0x8140 else 0xC140
                    sjis.write((c ushr 8) and 0xFF)
                    sjis.write(c and 0xFF)
                }
                val decoded = String(sjis.toByteArray(), charsetForName("Shift_JIS"))
                if (decoded.contains('\uFFFD')) return null
                out.write(decoded.toByteArray(Charsets.UTF_8))
                sawContent = true
            }
            7 -> { // ECI：1/2/3 字节指派值，最高位前缀 0 / 10 / 110
                val first = reader.readByte(); if (first < 0) return null
                val assignment = when {
                    (first and 0x80) == 0 -> first and 0x7F
                    (first and 0xC0) == 0x80 -> {
                        val b2 = reader.readByte(); if (b2 < 0) return null
                        ((first and 0x3F) shl 8) or b2
                    }
                    (first and 0xE0) == 0xC0 -> {
                        val b23 = reader.readBits(16); if (b23 < 0) return null
                        ((first and 0x1F) shl 16) or b23
                    }
                    else -> return null
                }
                if (assignment > 999999) return null
                charset = decodeEciCharset(assignment)
            }
            3 -> { // Structured Append：符号序号/奇偶/总数，共 16 位
                if (reader.readBits(16) < 0) return null
            }
            5 -> Unit               // FNC1 第一位置：零长度标志
            9 -> {                   // FNC1 第二位置：8 位应用指示符
                if (reader.readByte() < 0) return null
            }
            else -> return null
        }
    }
    if (!sawContent) return null
    if (!validatePadding(data, reader.position)) return null
    val raw = out.toByteArray()
    val text = try {
        String(raw, charsetForName(charset))
    } catch (_: Exception) {
        String(raw, Charsets.UTF_8)
    }
    // 噪声下 RS 误纠可能得到无法按声明字符集解码的字节，拒绝替换符结果
    if (text.contains('\uFFFD')) return null
    return QCQRDecoded(text, raw, ver, QCECLevel.M)
}

private fun charsetForName(name: String): Charset = try {
    Charset.forName(name)
} catch (_: Exception) {
    Charsets.UTF_8
}

/**
 * 根据文本生成 QR 模块矩阵：自动选择 Numeric/Alphanumeric/Byte 模式与最小版本，
 * 枚举 8 种掩码并按 ISO/IEC 18004 罚分规则选优。
 * @param text 待编码文本，不能为空。
 * @param ecLevel 纠错等级，默认 M。
 * @param forcedVersion 强制版本 1..40；0 表示自动选择最小可容纳版本。
 * @return 生成的模块矩阵；文本为空或超出容量时返回 null。
 */
fun qcEncodeQRMatrix(
    text: String,
    ecLevel: QCECLevel = QCECLevel.M,
    forcedVersion: Int = 0
): QCQRMatrix? {
    if (text.isEmpty()) return null
    // 字符计数位宽随版本区间变化：先用 v1 宽度估算版本，再按最终版本重编一次
    var version = chooseVersion(encodeSegments(text, 1).length, ecLevel, forcedVersion)
    if (version < 0) return null
    val seg = encodeSegments(text, version)
    version = chooseVersion(seg.length, ecLevel, forcedVersion)
    if (version < 0) return null
    val spec = qcECBlockSpec(version, ecLevel) ?: return null
    val capacityBits = spec.dataCodewords * 8
    if (seg.length > capacityBits) return null

    val writer = QCBitWriter(capacityBits + 8)
    writer.appendFrom(seg)
    // 终止符（最多 4 位，容量不足时可截断）
    writer.appendBits(0, minOf(4, capacityBits - seg.length))
    // 补齐到字节边界
    writer.alignToByte()
    // 交替填充 0xEC / 0x11 至满数据码字容量
    var pad = 0
    while (writer.length < capacityBits) {
        writer.appendByte(if (pad % 2 == 0) 0xEC else 0x11)
        pad++
    }
    val codewords = interleaveCodewords(writer.toByteArray(), spec)

    var best: QCQRMatrix? = null
    var bestScore = Int.MAX_VALUE
    for (mask in 0 until 8) {
        val m = QCQRMatrix(version, ecLevel)
        m.drawFunctionPatterns()
        m.writeVersionInfo()
        placeCodewords(m, codewords)
        m.applyMask(mask)
        m.writeFormatInfo(mask)
        val score = m.penaltyScore()
        if (score < bestScore) { bestScore = score; best = m }
    }
    return best
}

/**
 * 从已去掩码的模块矩阵解码 QR 内容：读格式/版本信息、提取码字、
 * 执行硬/软 RS 纠错并解析数据段。
 * @param source 原始二值模块矩阵（行优先，true = 黑），尚未去掩码。
 * @return 解码结果；无法解码时返回 null。
 */
fun qcDecodeQRMatrix(source: BooleanArray): QCQRDecoded? = qcDecodeQRMatrix(source, null)

/**
 * 从已去掩码的模块矩阵解码 QR 内容，并接受逐模块外部置信度（用于遮挡/反光软擦除）。
 * @param source 原始二值模块矩阵（行优先，true = 黑），尚未去掩码。
 * @param moduleConf 与模块一一对应的外部置信度（0..255，越小越不可信），可为 null。
 * @return 解码结果；无法解码时返回 null。
 */
fun qcDecodeQRMatrix(source: BooleanArray, moduleConf: ByteArray?): QCQRDecoded? {
    val total = source.size
    val dim = sqrt(total.toDouble()).toInt()
    if (dim * dim != total || dim < 21 || dim > 177 || (dim - 17) % 4 != 0) return null
    val version = (dim - 17) / 4
    // 先在原始采样数据上读格式/版本信息，drawFunctionPatterns 会覆盖功能区，不能提前调用
    val (fmt1, fmt2) = qcReadFormatBits(source, dim)
    val format = qcDecodeFormatInformation(fmt1, fmt2) ?: return null
    if (version >= 7) {
        var v1 = 0
        var v2 = 0
        for (i in 17 downTo 0) {
            val a = dim - 11 + i % 3
            val b = i / 3
            v1 = (v1 shl 1) or if (source[a * dim + b]) 1 else 0
            v2 = (v2 shl 1) or if (source[b * dim + a]) 1 else 0
        }
        val decodedVersion = qcDecodeVersionInformation(v1, v2)
        if (decodedVersion != 0 && decodedVersion != version) return null
    }
    val spec = qcECBlockSpec(version, format.ecLevel) ?: return null
    val matrix = QCQRMatrix(version, format.ecLevel)
    System.arraycopy(source, 0, matrix.modules, 0, total)
    matrix.drawFunctionPatterns() // 重建 isFunction 功能区掩码
    matrix.applyMask(format.mask)
    val (cw, conf) = readCodewords(matrix, spec.totalCodewords, moduleConf)
    val (data, errorBytes) = deinterleaveAndCorrect(cw, conf, spec) ?: return null
    return parseDataCodewords(data, version)?.copy(
        version = version, ecLevel = format.ecLevel, bitErrors = errorBytes
    )
}

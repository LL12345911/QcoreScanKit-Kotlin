/*
 * QCWatermark.kt
 * QcoreScanKit-Kotlin
 *
 * 隐藏式图片数字水印（8×8 DCT 中频系数差分）纯 Kotlin 等价移植，
 * 对应 iOS Core/Watermark/QCWatermark.h/.m。
 * 独立于 QR / OneD / TwoD / MaxiCode 扫码链路，属于可选模块。
 * 帧格式：32 字节 = Magic(0x51,0x57) + Version(1) + PayloadLength(1) + UTF-8 Payload(<=26) + 零填充 + CRC-16/CCITT(2)。
 */
package com.qcorescankit.watermark

import com.qcorescankit.core.imageproc.QCRGBAImage
import com.qcorescankit.core.imageproc.qcDecodeRGBAPNG
import com.qcorescankit.core.imageproc.qcEncodeRGBAPNG
import java.io.File
import java.io.FileOutputStream
import kotlin.math.*

/** 水印模块错误码，与 iOS QCWatermarkErrorCode 一一对应。 */
enum class QCWatermarkErrorCode(val code: Int, val defaultMessage: String) {
    INVALID_ARGUMENT(1, "水印处理失败：尺寸、选项或输出路径非法"),
    INVALID_PAYLOAD(2, "水印生成失败：水印文本为空或 UTF-8 长度超限"),
    NIL_IMAGE(3, "水印处理失败：输入图像为空"),
    IMAGE_TOO_SMALL(4, "水印处理失败：图片至少需要 128×128 像素（256 个 8×8 分块）"),
    IMAGE_READ(5, "水印处理失败：图像像素读取失败"),
    IMAGE_WRITE(6, "水印处理失败：PNG 生成或文件写出失败"),
    NOT_DETECTED(7, "水印提取失败：未检测到有效水印，或校验失败")
}

/** 水印模块异常，携带错误码与可读描述。 */
class QCWatermarkException(val errorCode: QCWatermarkErrorCode, message: String = errorCode.defaultMessage) :
    Exception(message)

/** 水印容量与默认载体尺寸，与 iOS QCWatermarkLimits 对应。 */
object QCWatermarkLimits {
    /** 水印文本 UTF-8 最大字节数。 */
    const val MAX_PAYLOAD_BYTES = 26
    /** 默认载体图片边长（像素）。 */
    const val DEFAULT_CARRIER_SIZE = 600
}

/**
 * 水印嵌入选项。
 * @param strength 中频系数差分强度（DCT 系数单位），默认 24；允许范围 8..64。
 *                 数值越大越抗压缩，但对图像细节影响越明显。
 */
data class QCWatermarkOptions(val strength: Double = 24.0) {
    companion object {
        /** 默认水印嵌入选项：strength = 24。 */
        fun defaultOptions(): QCWatermarkOptions = QCWatermarkOptions()
    }
}

/**
 * 单个图片水印提取结果。
 * @param text 提取到的水印文本。
 * @param valid 水印帧 CRC 校验是否通过；成功返回的结果均为 true。
 * @param confidence 平均投票置信度，范围 0..1；越接近 1 表示各分块判定越一致。
 * @param blockCount 参与投票的 8×8 分块总数。
 */
data class QCWatermarkResult(
    val text: String,
    val valid: Boolean = true,
    val confidence: Double = 0.0,
    val blockCount: Int = 0
) {
    /**
     * 转为字典表示，便于日志与跨进程传输。
     * @return 包含 text、valid、confidence、block_count 的映射。
     */
    fun jsonDictionary(): Map<String, Any> = mapOf(
        "text" to text,
        "valid" to valid,
        "confidence" to confidence,
        "block_count" to blockCount
    )
}

/** 水印算法常量与 8×8 DCT 正交基。 */
private object WmConst {
    const val BLOCK = 8
    const val FRAME_BITS = 256
    const val FRAME_BYTES = 32
    const val HEADER_BYTES = 4
    const val PAYLOAD_BYTES = 26
    const val CRC_INDEX = 30
    const val MAGIC0 = 0x51
    const val MAGIC1 = 0x57
    const val VERSION = 1
    const val BLOCK_BUDGET = 350000L

    /** 8×8 正交 DCT 基矩阵，初始化后只读；等价于 iOS gQCWatermarkBasis。 */
    val BASIS: Array<DoubleArray> = Array(8) { k ->
        val alpha = if (k == 0) sqrt(1.0 / 8.0) else 0.5
        DoubleArray(8) { n -> alpha * cos((2.0 * n + 1.0) * k * PI / 16.0) }
    }

    /** 等比缩放回退候选比例，与 iOS QCWatermarkExtract 保持一致。 */
    val SCALES = doubleArrayOf(
        0.5, 0.625, 0.6666666666666666, 0.75, 0.8, 0.875,
        1.25, 1.3333333333333333, 1.5, 1.6666666666666667, 2.0
    )
}

/**
 * 计算 CRC-16/CCITT（poly 0x1021，init 0xFFFF）。
 * @param bytes 输入字节数组。
 * @param length 参与校验的前 length 个字节。
 * @return 返回 16 位无符号校验值（Int 低 16 位）。
 */
private fun wmCRC16(bytes: ByteArray, length: Int): Int {
    var crc = 0xFFFF
    for (i in 0 until length) {
        crc = crc xor ((bytes[i].toInt() and 0xFF) shl 8)
        for (bit in 0 until 8) {
            crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) else (crc shl 1)
            crc = crc and 0xFFFF
        }
    }
    return crc
}

/**
 * 校验强度选项并返回解析后的强度值。
 * @param opts 输入选项；null 使用默认强度 24。
 * @return 合法强度值。
 * @throws QCWatermarkException 强度不在 8..64 或非有限数时抛 INVALID_ARGUMENT。
 */
private fun wmResolveOptions(opts: QCWatermarkOptions?): Double {
    val strength = opts?.strength ?: 24.0
    if (strength < 8.0 || strength > 64.0 || !strength.isFinite()) {
        throw QCWatermarkException(QCWatermarkErrorCode.INVALID_ARGUMENT, "水印生成失败：strength 需在 8..64。")
    }
    return strength
}

/**
 * 校验水印文本并生成 32 字节帧。
 * 帧布局：0..1 Magic、2 Version、3 PayloadLength、4..29 UTF-8 内容与零填充、30..31 CRC-16 大端。
 * @param payload 水印文本，不能为空，UTF-8 长度 1..26 字节。
 * @return 32 字节帧数组。
 * @throws QCWatermarkException 文本为空或超长时抛 INVALID_PAYLOAD。
 */
private fun wmBuildFrame(payload: String): ByteArray {
    val data = payload.toByteArray(Charsets.UTF_8)
    if (data.isEmpty() || data.size > WmConst.PAYLOAD_BYTES) {
        throw QCWatermarkException(
            QCWatermarkErrorCode.INVALID_PAYLOAD,
            "水印生成失败：payload 的 UTF-8 长度需为 1..${WmConst.PAYLOAD_BYTES} 字节。"
        )
    }
    val frame = ByteArray(WmConst.FRAME_BYTES)
    frame[0] = WmConst.MAGIC0.toByte()
    frame[1] = WmConst.MAGIC1.toByte()
    frame[2] = WmConst.VERSION.toByte()
    frame[3] = data.size.toByte()
    System.arraycopy(data, 0, frame, WmConst.HEADER_BYTES, data.size)
    val crc = wmCRC16(frame, WmConst.CRC_INDEX)
    frame[WmConst.CRC_INDEX] = (crc ushr 8).toByte()
    frame[WmConst.CRC_INDEX + 1] = (crc and 0xFF).toByte()
    return frame
}

/**
 * 将帧字节拆成 256 个比特（大端位序：每字节高位在前）。
 * @param frame 32 字节帧。
 * @return 长度 256 的 0/1 比特数组。
 */
private fun wmFrameToBits(frame: ByteArray): IntArray {
    val bits = IntArray(WmConst.FRAME_BITS)
    for (i in 0 until WmConst.FRAME_BYTES) {
        val v = frame[i].toInt() and 0xFF
        for (b in 0 until 8) {
            bits[i * 8 + b] = (v ushr (7 - b)) and 1
        }
    }
    return bits
}

/**
 * 解析 32 字节帧并校验 Magic、Version、长度与 CRC-16，最后按 UTF-8 解码文本。
 * @param frame 候选帧。
 * @return 校验通过返回非空文本；失败返回 null。
 */
private fun wmParseFrame(frame: ByteArray): String? {
    if (frame[0].toInt() != WmConst.MAGIC0 || frame[1].toInt() != WmConst.MAGIC1 ||
        frame[2].toInt() != WmConst.VERSION
    ) return null
    val length = frame[3].toInt() and 0xFF
    if (length <= 0 || length > WmConst.PAYLOAD_BYTES) return null
    val expected = ((frame[WmConst.CRC_INDEX].toInt() and 0xFF) shl 8) or
        (frame[WmConst.CRC_INDEX + 1].toInt() and 0xFF)
    if (expected != wmCRC16(frame, WmConst.CRC_INDEX)) return null
    return try {
        val text = String(frame, WmConst.HEADER_BYTES, length, Charsets.UTF_8)
        if (text.isEmpty()) null else text
    } catch (_: Exception) {
        null
    }
}

/**
 * 校验图像尺寸至少可容纳 256 个 8×8 分块。
 * @param width 图像宽度。
 * @param height 图像高度。
 * @throws QCWatermarkException 尺寸为 0 抛 INVALID_ARGUMENT，分块不足抛 IMAGE_TOO_SMALL。
 */
private fun wmValidateSize(width: Int, height: Int) {
    if (width <= 0 || height <= 0) {
        throw QCWatermarkException(QCWatermarkErrorCode.INVALID_ARGUMENT, "水印处理失败：图像尺寸不能为 0。")
    }
    val cols = width / WmConst.BLOCK
    val rows = height / WmConst.BLOCK
    if (cols.toLong() * rows < WmConst.FRAME_BITS.toLong()) {
        throw QCWatermarkException(
            QCWatermarkErrorCode.IMAGE_TOO_SMALL,
            "水印处理失败：图片至少需要 128×128 像素（256 个 8×8 分块）。"
        )
    }
}

/**
 * 8×8 二维正向 DCT。
 * @param block 输入像素块（0..255 亮度，行优先）。
 * @return 8×8 系数矩阵，索引为 [v][u]。
 */
private fun wmDCT(block: Array<DoubleArray>): Array<DoubleArray> {
    val temp = Array(8) { DoubleArray(8) }
    val coef = Array(8) { DoubleArray(8) }
    for (y in 0 until 8) {
        for (u in 0 until 8) {
            var sum = 0.0
            for (x in 0 until 8) sum += block[y][x] * WmConst.BASIS[u][x]
            temp[y][u] = sum
        }
    }
    for (v in 0 until 8) {
        for (u in 0 until 8) {
            var sum = 0.0
            for (y in 0 until 8) sum += temp[y][u] * WmConst.BASIS[v][y]
            coef[v][u] = sum
        }
    }
    return coef
}

/**
 * 8×8 二维逆向 DCT。
 * @param coef 输入系数矩阵 [v][u]。
 * @return 8×8 像素增量矩阵。
 */
private fun wmIDCT(coef: Array<DoubleArray>): Array<DoubleArray> {
    val temp = Array(8) { DoubleArray(8) }
    val out = Array(8) { DoubleArray(8) }
    for (y in 0 until 8) {
        for (u in 0 until 8) {
            var sum = 0.0
            for (v in 0 until 8) sum += coef[v][u] * WmConst.BASIS[v][y]
            temp[y][u] = sum
        }
    }
    for (y in 0 until 8) {
        for (x in 0 until 8) {
            var sum = 0.0
            for (u in 0 until 8) sum += temp[y][u] * WmConst.BASIS[u][x]
            out[y][x] = sum
        }
    }
    return out
}

/** 计算像素亮度，与 iOS QCWatermarkLuminance 系数一致。 */
private fun wmLuminance(r: Int, g: Int, b: Int): Double = 0.299 * r + 0.587 * g + 0.114 * b

/** 约束浮点值到 0..255 并四舍五入为像素值。 */
private fun wmClampPixel(value: Double): Int = when {
    value <= 0.0 -> 0
    value >= 255.0 -> 255
    else -> round(value).toInt()
}

/**
 * 从 RGBA 图像中读取指定 8×8 分块的亮度矩阵。
 * @param rgba RGBA 图像。
 * @param col 分块列索引。
 * @param row 分块行索引。
 * @return 8×8 亮度矩阵。
 */
private fun wmReadBlock(rgba: QCRGBAImage, col: Int, row: Int): Array<DoubleArray> {
    val block = Array(8) { DoubleArray(8) }
    val pix = rgba.pix
    val width = rgba.width
    for (y in 0 until 8) {
        var off = ((row * 8 + y) * width + col * 8) * 4
        for (x in 0 until 8) {
            block[y][x] = wmLuminance(
                pix[off].toInt() and 0xFF,
                pix[off + 1].toInt() and 0xFF,
                pix[off + 2].toInt() and 0xFF
            )
            off += 4
        }
    }
    return block
}

/**
 * 向 RGBA 图像嵌入隐藏水印，返回同尺寸新图像。
 * 逐 8×8 分块计算 DCT，调整 coef[2][3] - coef[3][2] 的差分到 ±strength，
 * 再以逆 DCT 残差同时叠加到 R/G/B 三通道；已满足差分条件的分块直接跳过。
 * 图像最小尺寸为 128×128 像素（至少 256 个 8×8 分块）。
 * @param image 输入 RGBA 图像，不能为 null。
 * @param payload 水印文本，不能为空，UTF-8 编码不超过 26 字节。
 * @param opts 嵌入选项；默认强度 24，范围 8..64。
 * @return 嵌入水印后的新 RGBA 图像。
 * @throws QCWatermarkException 输入为空、载荷非法、强度非法或图像过小时抛出。
 */
private fun wmEmbedPixels(image: QCRGBAImage?, payload: String, opts: QCWatermarkOptions?): QCRGBAImage {
    if (image == null || image.isEmpty) {
        throw QCWatermarkException(QCWatermarkErrorCode.NIL_IMAGE, "水印生成失败：输入图像为空。")
    }
    val frame = wmBuildFrame(payload)
    val strength = wmResolveOptions(opts)
    wmValidateSize(image.width, image.height)
    val out = image.cloneImage()
    val bits = wmFrameToBits(frame)
    val cols = image.width / WmConst.BLOCK
    val rows = image.height / WmConst.BLOCK
    val totalBlocks = cols.toLong() * rows
    val pix = out.pix
    val width = out.width
    for (blockIndex in 0 until totalBlocks) {
        val col = (blockIndex % cols).toInt()
        val row = (blockIndex / cols).toInt()
        val bit = bits[(blockIndex % WmConst.FRAME_BITS).toInt()]
        val block = wmReadBlock(out, col, row)
        val coef = wmDCT(block)
        val a = coef[2][3]
        val b = coef[3][2]
        val diff = a - b
        val target = if (bit != 0) strength else -strength
        if ((bit != 0 && diff >= strength) || (bit == 0 && diff <= -strength)) continue
        val delta = Array(8) { DoubleArray(8) }
        delta[2][3] = (a + b + target) * 0.5 - a
        delta[3][2] = (a + b - target) * 0.5 - b
        val residual = wmIDCT(delta)
        for (y in 0 until 8) {
            var off = ((row * 8 + y) * width + col * 8) * 4
            for (x in 0 until 8) {
                val d = residual[y][x]
                pix[off] = wmClampPixel((pix[off].toInt() and 0xFF) + d).toByte()
                pix[off + 1] = wmClampPixel((pix[off + 1].toInt() and 0xFF) + d).toByte()
                pix[off + 2] = wmClampPixel((pix[off + 2].toInt() and 0xFF) + d).toByte()
                pix[off + 3] = 255.toByte()
                off += 4
            }
        }
    }
    return out
}

/**
 * 从 RGBA 像素中提取水印帧并校验，返回解码文本与投票统计。
 * 对每个比特位汇总所有映射到该位的分块投票，取多数判定；支持正相与反相两种极性。
 * @param rgba RGBA 图像。
 * @param outConfidence 输出去重后平均置信度（回调形式，写回 double[0]）。
 * @param outBlocks 输出参与投票的 8×8 分块总数（写回 int[0]）。
 * @return 有效水印文本；未检测到返回 null。
 */
private fun wmDecodePixels(
    rgba: QCRGBAImage,
    outConfidence: DoubleArray,
    outBlocks: IntArray
): String? {
    val width = rgba.width
    val height = rgba.height
    if (width < WmConst.BLOCK || height < WmConst.BLOCK) return null
    val cols = width / WmConst.BLOCK
    val rows = height / WmConst.BLOCK
    val totalBlocks = cols.toLong() * rows
    if (cols <= 0 || rows <= 0 || totalBlocks < WmConst.FRAME_BITS.toLong()) return null
    val votesOne = IntArray(WmConst.FRAME_BITS)
    val votesTotal = IntArray(WmConst.FRAME_BITS)
    for (blockIndex in 0 until totalBlocks) {
        val col = (blockIndex % cols).toInt()
        val row = (blockIndex / cols).toInt()
        val bitIndex = (blockIndex % WmConst.FRAME_BITS).toInt()
        val block = wmReadBlock(rgba, col, row)
        val coef = wmDCT(block)
        if (coef[2][3] - coef[3][2] > 0.0) votesOne[bitIndex]++
        votesTotal[bitIndex]++
    }
    val rawBits = IntArray(WmConst.FRAME_BITS)
    var confidenceSum = 0.0
    var countedBits = 0
    for (i in 0 until WmConst.FRAME_BITS) {
        val total = votesTotal[i]
        val one = votesOne[i]
        rawBits[i] = if (total > 0 && one * 2 > total) 1 else 0
        if (total > 0) {
            val majority = if (one * 2 > total) one else total - one
            confidenceSum += majority.toDouble() / total.toDouble()
            countedBits++
        }
    }
    outConfidence[0] = if (countedBits > 0) confidenceSum / countedBits else 0.0
    outBlocks[0] = totalBlocks.toInt()
    for (invert in 0 until 2) {
        val frame = ByteArray(WmConst.FRAME_BYTES)
        for (i in 0 until WmConst.FRAME_BITS) {
            val bit = rawBits[i] xor invert
            if (bit != 0) frame[i / 8] = (frame[i / 8].toInt() or (1 shl (7 - (i % 8)))).toByte()
        }
        val text = wmParseFrame(frame)
        if (text != null) return text
    }
    return null
}

/**
 * 按 90° 倍数旋转 RGBA 像素缓冲区。
 * @param src 源 RGBA 图像。
 * @param quarterTurns 顺时针 90° 旋转次数（0..3）。
 * @return 新建的旋转后 RGBA 图像。
 */
private fun wmRotateRGBA(src: QCRGBAImage, quarterTurns: Int): QCRGBAImage {
    val turns = ((quarterTurns % 4) + 4) % 4
    val destWidth = if (turns % 2 == 0) src.width else src.height
    val destHeight = if (turns % 2 == 0) src.height else src.width
    val dest = QCRGBAImage(destWidth, destHeight)
    for (y in 0 until src.height) {
        for (x in 0 until src.width) {
            val dx: Int; val dy: Int
            when (turns) {
                1 -> { dx = src.height - 1 - y; dy = x }
                2 -> { dx = src.width - 1 - x; dy = src.height - 1 - y }
                3 -> { dx = y; dy = src.width - 1 - x }
                else -> { dx = x; dy = y }
            }
            val srcOff = (y * src.width + x) * 4
            val dstOff = (dy * destWidth + dx) * 4
            System.arraycopy(src.pix, srcOff, dest.pix, dstOff, 4)
        }
    }
    return dest
}

/**
 * 双线性缩放 RGBA 像素缓冲区，用于恢复被等比缩放的载体图。
 * @param src 源 RGBA 图像。
 * @param destWidth 目标宽度。
 * @param destHeight 目标高度。
 * @return 新建的缩放后 RGBA 图像。
 */
private fun wmResampleRGBA(src: QCRGBAImage, destWidth: Int, destHeight: Int): QCRGBAImage {
    val dest = QCRGBAImage(destWidth, destHeight)
    val scaleX = src.width.toDouble() / destWidth.toDouble()
    val scaleY = src.height.toDouble() / destHeight.toDouble()
    for (y in 0 until destHeight) {
        val sy = (y + 0.5) * scaleY - 0.5
        var y0 = floor(sy).toInt()
        var y1 = y0 + 1
        var fy = sy - y0
        if (y0 < 0) { y0 = 0; fy = 0.0 }
        if (y1 < 0) y1 = 0
        if (y0 >= src.height) y0 = src.height - 1
        if (y1 >= src.height) y1 = src.height - 1
        for (x in 0 until destWidth) {
            val sx = (x + 0.5) * scaleX - 0.5
            var x0 = floor(sx).toInt()
            var x1 = x0 + 1
            var fx = sx - x0
            if (x0 < 0) { x0 = 0; fx = 0.0 }
            if (x1 < 0) x1 = 0
            if (x0 >= src.width) x0 = src.width - 1
            if (x1 >= src.width) x1 = src.width - 1
            val p00 = (y0 * src.width + x0) * 4
            val p10 = (y0 * src.width + x1) * 4
            val p01 = (y1 * src.width + x0) * 4
            val p11 = (y1 * src.width + x1) * 4
            val dst = (y * destWidth + x) * 4
            for (c in 0 until 4) {
                val top = (src.pix[p00 + c].toInt() and 0xFF) * (1.0 - fx) +
                    (src.pix[p10 + c].toInt() and 0xFF) * fx
                val bottom = (src.pix[p01 + c].toInt() and 0xFF) * (1.0 - fx) +
                    (src.pix[p11 + c].toInt() and 0xFF) * fx
                dest.pix[dst + c] = wmClampPixel(top * (1.0 - fy) + bottom * fy).toByte()
            }
        }
    }
    return dest
}

/** 颜色插值辅助：按 stop 位置对三段渐变做线性插值。 */
private fun wmGradientColor(t: Double): Triple<Int, Int, Int> {
    val stops = doubleArrayOf(0.0, 0.52, 1.0)
    val colors = arrayOf(
        doubleArrayOf(0.87 * 255, 0.92 * 255, 0.99 * 255),
        doubleArrayOf(0.96 * 255, 0.97 * 255, 0.99 * 255),
        doubleArrayOf(0.91 * 255, 0.89 * 255, 0.99 * 255)
    )
    val c = t.coerceIn(0.0, 1.0)
    val seg = if (c <= stops[1]) 0 else 1
    val f = (c - stops[seg]) / (stops[seg + 1] - stops[seg])
    return Triple(
        round(colors[seg][0] * (1 - f) + colors[seg + 1][0] * f).toInt(),
        round(colors[seg][1] * (1 - f) + colors[seg + 1][1] * f).toInt(),
        round(colors[seg][2] * (1 - f) + colors[seg + 1][2] * f).toInt()
    )
}

/** 圆角矩形有向距离：<=0 在内部，绝对值 <= 半线宽 时落在描边上。 */
private fun wmRoundedRectDistance(
    x: Double, y: Double,
    left: Double, top: Double, right: Double, bottom: Double,
    radius: Double
): Double {
    val cx = (left + right) * 0.5
    val cy = (top + bottom) * 0.5
    val hx = (right - left) * 0.5
    val hy = (bottom - top) * 0.5
    val qx = abs(x - cx) - (hx - radius)
    val qy = abs(y - cy) - (hy - radius)
    return hypot(max(qx, 0.0), max(qy, 0.0)) + min(max(qx, qy), 0.0) - radius
}

/**
 * 生成默认视觉载体图片并嵌入隐藏水印。
 * 视觉风格与 iOS QCWatermarkCreateCarrierImage 对齐：斜向三段柔和渐变 + 三处圆形光斑 +
 * 中央圆角白卡片 + 四道淡色横线；所有颜色保持浅色低饱和，便于 DCT 差分水印稳定嵌入。
 * @param payload 水印文本，UTF-8 长度 1..26 字节。
 * @param width 输出宽度；0 使用默认 600，范围 1..4096。
 * @param height 输出高度；0 使用默认 600，范围 1..4096。
 * @param opts 嵌入选项；null 使用默认强度。
 * @return 嵌入水印后的新 RGBA 图像。
 * @throws QCWatermarkException 参数、载荷或尺寸非法时抛出。
 */
private fun wmCreateCarrierPixels(
    payload: String,
    width: Int,
    height: Int,
    opts: QCWatermarkOptions?
): QCRGBAImage {
    wmBuildFrame(payload)
    wmResolveOptions(opts)
    val w = if (width == 0) QCWatermarkLimits.DEFAULT_CARRIER_SIZE else width
    val h = if (height == 0) QCWatermarkLimits.DEFAULT_CARRIER_SIZE else height
    if (w <= 0 || h <= 0 || w > 4096 || h > 4096) {
        throw QCWatermarkException(QCWatermarkErrorCode.INVALID_ARGUMENT, "水印载体生成失败：尺寸需在 1..4096。")
    }
    wmValidateSize(w, h)
    val carrier = QCRGBAImage(w, h)
    val pix = carrier.pix

    // 将 iOS CG 坐标（左下原点）的椭圆/卡片矩形换算到行优先顶左原点坐标系。
    data class Ellipse(val x: Double, val yTop: Double, val diam: Double,
                       val r: Double, val g: Double, val b: Double, val a: Double)
    val ellipses = arrayOf(
        Ellipse(0.58 * w, h - 0.56 * h - 0.52 * w, 0.52 * w, 0.76, 0.84, 0.99, 0.45),
        Ellipse(-0.18 * w, h - 0.06 * h - 0.55 * w, 0.55 * w, 0.86, 0.80, 0.99, 0.40),
        Ellipse(0.36 * w, h - 0.68 * h - 0.38 * w, 0.38 * w, 1.00, 1.00, 1.00, 0.38)
    )
    val cardInsetX = 0.20 * w
    val cardInsetY = 0.24 * h
    val cardLeft = cardInsetX
    val cardRight = w - cardInsetX
    val cardTop = cardInsetY
    val cardBottom = h - cardInsetY
    val dx = w.toDouble()
    val dy = -h.toDouble()
    val lenSq = dx * dx + dy * dy
    val lineT = doubleArrayOf(0.2, 0.4, 0.6, 0.8)
    val lineInset = (cardRight - cardLeft) * 0.14

    fun blend(off: Int, r: Double, g: Double, b: Double, a: Double) {
        val ca = a.coerceIn(0.0, 1.0)
        val cr = pix[off].toInt() and 0xFF
        val cg = pix[off + 1].toInt() and 0xFF
        val cb = pix[off + 2].toInt() and 0xFF
        pix[off] = wmClampPixel(cr * (1 - ca) + r * ca).toByte()
        pix[off + 1] = wmClampPixel(cg * (1 - ca) + g * ca).toByte()
        pix[off + 2] = wmClampPixel(cb * (1 - ca) + b * ca).toByte()
        pix[off + 3] = 255.toByte()
    }

    for (y in 0 until h) {
        for (x in 0 until w) {
            val off = (y * w + x) * 4
            // 渐变起点左下 (0,h)、终点右上 (w,0)，投影到方向向量 (w,-h) 上
            val t = (x.toDouble() * dx + (h - y).toDouble() * h.toDouble()) / lenSq
            val (gr, gg, gb) = wmGradientColor(t)
            blend(off, gr.toDouble(), gg.toDouble(), gb.toDouble(), 1.0)
            for (e in ellipses) {
                val ex = (x + 0.5 - e.x - e.diam * 0.5) / (e.diam * 0.5)
                val ey = (y + 0.5 - e.yTop - e.diam * 0.5) / (e.diam * 0.5)
                if (ex * ex + ey * ey <= 1.0) {
                    blend(off, e.r * 255, e.g * 255, e.b * 255, e.a)
                }
            }
            val d = wmRoundedRectDistance(x + 0.5, y + 0.5, cardLeft, cardTop, cardRight, cardBottom, 28.0)
            if (d <= 0.0) blend(off, 255.0, 255.0, 255.0, 0.55)
            if (abs(d) <= 1.0) blend(off, 0.72 * 255, 0.80 * 255, 0.96 * 255, 0.75)
            for (lt in lineT) {
                val ly = cardTop + (cardBottom - cardTop) * lt
                if (abs(y + 0.5 - ly) <= 1.0 && x + 0.5 >= cardLeft + lineInset &&
                    x + 0.5 <= cardRight - lineInset
                ) {
                    blend(off, 0.70 * 255, 0.78 * 255, 0.95 * 255, 0.35)
                }
            }
        }
    }
    return wmEmbedPixels(carrier, payload, opts)
}

/** 隐藏式数字水印公开 API，与 iOS QCWatermark.h 函数一一对应。 */
object QCWatermark {
    /**
     * 向已有 RGBA 图像嵌入隐藏水印，返回同尺寸新图像。
     * 图像最小尺寸为 128×128 像素（至少 256 个 8×8 分块）。
     * @param image 输入图像，不能为 null。
     * @param payload 水印文本，不能为空，UTF-8 编码不超过 26 字节。
     * @param opts 嵌入选项；默认强度 24，允许范围 8..64。
     * @return 嵌入水印后的新 RGBA 图像。
     * @throws QCWatermarkException 参数非法或图像过小时抛出。
     */
    fun embedImage(
        image: QCRGBAImage?,
        payload: String,
        opts: QCWatermarkOptions = QCWatermarkOptions.defaultOptions()
    ): QCRGBAImage = wmEmbedPixels(image, payload, opts)

    /**
     * 生成一张带隐藏水印的默认视觉载体图片。
     * @param payload 水印文本，不能为空，UTF-8 编码不超过 26 字节。
     * @param width 输出图片宽度（像素），0 使用默认 600，至少 128。
     * @param height 输出图片高度（像素），0 使用默认 600，至少 128。
     * @param opts 嵌入选项；默认强度 24。
     * @return 嵌入水印后的新 RGBA 图像。
     * @throws QCWatermarkException 参数非法或尺寸过小时抛出。
     */
    fun createCarrierImage(
        payload: String,
        width: Int = 0,
        height: Int = 0,
        opts: QCWatermarkOptions = QCWatermarkOptions.defaultOptions()
    ): QCRGBAImage = wmCreateCarrierPixels(payload, width, height, opts)

    /**
     * 生成带隐藏水印的 PNG 图片数据，编码规则与 createCarrierImage 一致。
     * @param payload 水印文本。
     * @param width 输出图片宽度（像素）；0 使用默认 600。
     * @param height 输出图片高度（像素）；0 使用默认 600。
     * @param opts 嵌入选项；默认强度 24。
     * @return PNG 文件字节数组。
     * @throws QCWatermarkException 参数非法或写出失败时抛出。
     */
    fun generatePNGData(
        payload: String,
        width: Int = 0,
        height: Int = 0,
        opts: QCWatermarkOptions = QCWatermarkOptions.defaultOptions()
    ): ByteArray {
        val image = createCarrierImage(payload, width, height, opts)
        return qcEncodeRGBAPNG(image)
    }

    /**
     * 生成带隐藏水印的 PNG 图片并保存为文件；已存在同名文件会被覆盖。
     * @param payload 水印文本。
     * @param filePath 输出 PNG 文件路径，不能为空。
     * @param width 输出图片宽度（像素）；0 使用默认 600。
     * @param height 输出图片高度（像素）；0 使用默认 600。
     * @param opts 嵌入选项；默认强度 24。
     * @throws QCWatermarkException 路径非法、参数非法或文件写出失败时抛出。
     */
    fun writePNGDataToFile(
        payload: String,
        filePath: String,
        width: Int = 0,
        height: Int = 0,
        opts: QCWatermarkOptions = QCWatermarkOptions.defaultOptions()
    ) {
        if (filePath.isEmpty()) {
            throw QCWatermarkException(QCWatermarkErrorCode.INVALID_ARGUMENT, "水印写出失败：文件路径不能为空。")
        }
        val pngData = generatePNGData(payload, width, height, opts)
        try {
            val target = File(filePath)
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { it.write(pngData) }
        } catch (e: Exception) {
            throw QCWatermarkException(
                QCWatermarkErrorCode.IMAGE_WRITE,
                "水印写出失败：${e.message ?: "未知错误"}"
            )
        }
    }

    /**
     * 从同尺寸图片中提取隐藏水印。
     * 依次尝试：原尺寸对齐、0°/90°/180°/270° 四分旋转、常用等比缩放 × 四个方向；
     * 总处理分块数受 350000 预算限制，避免大尺寸非水印图片长时间占用线程。
     * 对 PNG 与高质量 JPEG 再压缩有较好容忍度；重缩放、旋转、裁剪或强透视后不在保证范围内。
     * @param image 输入 RGBA 图像，不能为 null。
     * @return 提取成功返回结果对象。
     * @throws QCWatermarkException 输入为空、尺寸过小或未检测到有效水印时抛出。
     */
    fun extract(image: QCRGBAImage?): QCWatermarkResult {
        if (image == null || image.isEmpty) {
            throw QCWatermarkException(QCWatermarkErrorCode.NIL_IMAGE, "水印提取失败：输入图像为空。")
        }
        wmValidateSize(image.width, image.height)
        val confidence = doubleArrayOf(0.0)
        val blocks = intArrayOf(0)
        var foundText: String? = wmDecodePixels(image, confidence, blocks)
        var processedBlocks = (image.width / WmConst.BLOCK).toLong() * (image.height / WmConst.BLOCK).toLong()
        if (foundText == null) {
            for (turns in 1 until 4) {
                val candidateBlocks = (image.width / WmConst.BLOCK).toLong() * (image.height / WmConst.BLOCK).toLong()
                if (processedBlocks + candidateBlocks > WmConst.BLOCK_BUDGET) break
                val rotated = wmRotateRGBA(image, turns)
                processedBlocks += candidateBlocks
                foundText = wmDecodePixels(rotated, confidence, blocks)
                if (foundText != null) break
            }
        }
        if (foundText == null) {
            for (scale in WmConst.SCALES) {
                val tw = round(image.width * scale).toInt()
                val th = round(image.height * scale).toInt()
                if (tw < WmConst.BLOCK * 16 || th < WmConst.BLOCK * 16 || tw > 8192 || th > 8192) continue
                val candidateBlocks = (tw / WmConst.BLOCK).toLong() * (th / WmConst.BLOCK).toLong()
                if (processedBlocks + candidateBlocks > WmConst.BLOCK_BUDGET) break
                val scaled = wmResampleRGBA(image, tw, th)
                for (turns in 0 until 4) {
                    if (processedBlocks + candidateBlocks > WmConst.BLOCK_BUDGET) break
                    val rotated = wmRotateRGBA(scaled, turns)
                    processedBlocks += candidateBlocks
                    foundText = wmDecodePixels(rotated, confidence, blocks)
                    if (foundText != null) break
                }
                if (foundText != null) break
            }
        }
        return if (foundText == null) {
            throw QCWatermarkException(QCWatermarkErrorCode.NOT_DETECTED)
        } else {
            QCWatermarkResult(foundText, true, confidence[0], blocks[0])
        }
    }

    /**
     * 从 PNG 图片字节数据中直接提取隐藏水印（Kotlin 便捷重载，对应 iOS CGImage 入口）。
     * @param data PNG 文件字节数组，不能为空。
     * @return 提取成功返回结果对象。
     * @throws QCWatermarkException 图像读取失败或未检测到有效水印时抛出。
     */
    fun extractData(data: ByteArray?): QCWatermarkResult {
        if (data == null || data.isEmpty()) {
            throw QCWatermarkException(QCWatermarkErrorCode.NIL_IMAGE, "水印提取失败：输入图像为空。")
        }
        val rgba = qcDecodeRGBAPNG(data)
        if (rgba.isEmpty) {
            throw QCWatermarkException(QCWatermarkErrorCode.IMAGE_READ, "水印提取失败：图像像素读取失败。")
        }
        return extract(rgba)
    }
}

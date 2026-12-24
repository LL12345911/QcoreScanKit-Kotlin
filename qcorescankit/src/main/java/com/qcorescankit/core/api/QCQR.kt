/*
 * QCQR.kt
 * QcoreScanKit-Kotlin
 *
 * 顶层 QR 码图片编解码公开 API，对应 iOS Core/Public/QCQR.h 与 QCQRCodec.h：
 * 解码灰度图 / PNG 字节 / 文件，生成 QR 模块矩阵与 PNG 数据。
 * 错误语义与 iOS QCoreErrorDomain 对齐（NotFound / NilImage / ImageRead / InvalidArgument / EncodeTooLong / ImageWrite）。
 */
package com.qcorescankit.core.api

import com.qcorescankit.core.decoder.*
import com.qcorescankit.core.detector.*
import com.qcorescankit.core.imageproc.*
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/** 顶层错误码，与 iOS QCoreErrorCode 一一对应。 */
enum class QCoreErrorCode(val code: Int, val defaultMessage: String) {
    NOT_FOUND(1, "qcore: no QR code found"),
    NIL_IMAGE(2, "qcore: nil image"),
    IMAGE_READ(3, "qcore: image read failed"),
    INVALID_ARGUMENT(4, "qcore: invalid argument"),
    ENCODE_TOO_LONG(5, "qcore: encode too long"),
    IMAGE_WRITE(6, "qcore: image write failed")
}

/** 顶层异常，携带错误码与描述。 */
class QCoreException(val errorCode: QCoreErrorCode, message: String = errorCode.defaultMessage) :
    Exception(message)

/** QR 生成纠错等级（与 iOS QCQRErrorCorrectionLevel 对应）。 */
typealias QCQRErrorCorrectionLevel = QCECLevel

/**
 * 二维码图片生成选项。
 * @param errorCorrectionLevel 纠错等级，默认 M。
 * @param version 强制版本 1..40；0 表示自动选择最小可容纳版本。
 * @param quietZone 四周白色静区宽度（模块数），默认 4，范围 0..64。
 * @param pixelSize 目标输出边长（像素），默认 300，范围 1..8192；按整数倍率最近邻放大。
 */
data class QCQRGenerateOptions(
    val errorCorrectionLevel: QCQRErrorCorrectionLevel = QCECLevel.M,
    val version: Int = 0,
    val quietZone: Int = 4,
    val pixelSize: Int = 300
) {
    companion object {
        /** 默认生成选项：M、版本自动、静区 4、边长 300。 */
        fun defaultOptions() = QCQRGenerateOptions()
    }
}

/** 检测与解码选项，与 iOS QCQROptions / QCDetectorOptions 对齐。 */
typealias QCQROptions = QCDetectorOptions

/** 单个二维码检测结果，与 iOS QCQRResult 对齐。 */
typealias QCQRResult = QCDetectorResult

/** 二维码图片编解码入口。 */
object QCQR {
    /**
     * 对预提取灰度图执行 Decode 语义（返回第一个可读二维码）。
     * @param gray 输入灰度图。
     * @param opts 检测选项，null 时使用单码默认选项。
     * @return 解码结果；未找到抛 NOT_FOUND，输入为空抛 NIL_IMAGE。
     */
    fun decodeGray(gray: QCGrayImage?, opts: QCQROptions? = null): QCQRResult {
        if (gray == null || gray.isEmpty) throw QCoreException(QCoreErrorCode.NIL_IMAGE)
        val options = opts ?: QCQROptions(multi = false, maxResults = 1)
        return qcDetectAndDecode(gray, options).firstOrNull { it.decoded }
            ?: throw QCoreException(QCoreErrorCode.NOT_FOUND)
    }

    /**
     * 对预提取灰度图执行 DecodeAll 语义（返回全部可读二维码）。
     * @param gray 输入灰度图。
     * @param opts 检测选项，null 时使用默认多码选项。
     * @return 解码结果列表；未找到返回空列表。
     */
    fun decodeAllGray(gray: QCGrayImage?, opts: QCQROptions? = null): List<QCQRResult> {
        if (gray == null || gray.isEmpty) throw QCoreException(QCoreErrorCode.NIL_IMAGE)
        return qcDetectAndDecode(gray, opts ?: QCQROptions.defaultOptions())
    }

    /**
     * 从内存 PNG 图片数据检测并解码第一个二维码。
     * @param data PNG 文件字节数组。
     * @param opts 检测选项，null 时单码模式。
     * @return 第一个解码结果；图片无法读取抛 IMAGE_READ，未找到抛 NOT_FOUND。
     */
    fun decodeData(data: ByteArray?, opts: QCQROptions? = null): QCQRResult {
        if (data == null || data.isEmpty()) throw QCoreException(QCoreErrorCode.NIL_IMAGE)
        val gray = qcDecodePNG(data)
        if (gray.isEmpty) throw QCoreException(QCoreErrorCode.IMAGE_READ)
        return decodeGray(gray, opts)
    }

    /**
     * 从内存 PNG 图片数据检测并解码全部二维码。
     * @param data PNG 文件字节数组。
     * @param opts 检测选项，null 时使用默认多码选项。
     * @return 结果数组；无结果返回空列表，图片读取失败抛 IMAGE_READ。
     */
    fun decodeAllData(data: ByteArray?, opts: QCQROptions? = null): List<QCQRResult> {
        if (data == null || data.isEmpty()) throw QCoreException(QCoreErrorCode.NIL_IMAGE)
        val gray = qcDecodePNG(data)
        if (gray.isEmpty) throw QCoreException(QCoreErrorCode.IMAGE_READ)
        val options = opts ?: QCQROptions.defaultOptions()
        val results = decodeAllGray(gray, options)
        if (results.any { it.decoded } || options.effort == QCDetectorEffort.FAST) return results
        // 静态图片非 Fast 档：亮度失败后按 R/G/B 通道重试，恢复强烈彩色反光场景
        val rgba = qcDecodeRGBAPNG(data)
        if (rgba.isEmpty) return results
        // 灰度图三通道相同，无需重复尝试；仅彩色图片进入 R/G/B 兜底
        var hasColor = false
        for (i in 0 until rgba.width * rgba.height) {
            val r = rgba.pix[i * 4].toInt() and 0xFF
            val g = rgba.pix[i * 4 + 1].toInt() and 0xFF
            val b = rgba.pix[i * 4 + 2].toInt() and 0xFF
            if (abs(r - g) > 8 || abs(r - b) > 8) { hasColor = true; break }
        }
        if (!hasColor) return results
        val out = results.toMutableList()
        for (channel in listOf(QCChannelMode.RED, QCChannelMode.GREEN, QCChannelMode.BLUE)) {
            val channelGray = grayFromRgbaChannel(rgba, channel)
            val sub = decodeAllGray(channelGray, options)
            for (r in sub) {
                if (!r.decoded) continue
                if (out.none { it.decoded && it.text == r.text }) out.add(r)
            }
            if (out.any { it.decoded }) return out
        }
        return out
    }

    /** 从 RGBA 图像提取指定颜色通道灰度图。 */
    private fun grayFromRgbaChannel(rgba: QCRGBAImage, channel: QCChannelMode): QCGrayImage {
        val out = QCGrayImage(rgba.width, rgba.height)
        val offset = when (channel) {
            QCChannelMode.RED -> 0
            QCChannelMode.GREEN -> 1
            QCChannelMode.BLUE -> 2
            else -> -1
        }
        for (i in 0 until rgba.width * rgba.height) {
            out.pix[i] = if (offset >= 0) rgba.pix[i * 4 + offset] else {
                val r = rgba.pix[i * 4].toInt() and 0xFF
                val g = rgba.pix[i * 4 + 1].toInt() and 0xFF
                val b = rgba.pix[i * 4 + 2].toInt() and 0xFF
                ((19595 * r + 38470 * g + 7471 * b + 32768) shr 16).toByte()
            }
        }
        return out
    }

    /**
     * 从文件路径读取 PNG 图片并解码全部二维码（对应 Go DecodeFile / QCQRDecodeFile）。
     * @param path 文件路径。
     * @param opts 检测选项。
     * @return 结果数组；文件读取失败抛 IMAGE_READ。
     */
    fun decodeFile(path: String, opts: QCQROptions? = null): List<QCQRResult> {
        val data = try { File(path).readBytes() } catch (e: Exception) {
            throw QCoreException(QCoreErrorCode.IMAGE_READ, e.message ?: QCoreErrorCode.IMAGE_READ.defaultMessage)
        }
        return decodeAllData(data, opts)
    }

    /**
     * 从文件路径读取图片并解码（不做方向校正，对应 QCQRDecodeRawFile）。
     * @param path 文件路径。
     * @param opts 检测选项。
     * @return 结果数组。
     */
    fun decodeRawFile(path: String, opts: QCQROptions? = null): List<QCQRResult> = decodeFile(path, opts)

    /**
     * 根据文本生成 QR 模块矩阵（含静区）。
     * @param text 待编码文本，不能为空。
     * @param opts 生成选项。
     * @return 含静区的灰度图（0 = 黑，255 = 白）。
     */
    fun createGrayImage(text: String, opts: QCQRGenerateOptions = QCQRGenerateOptions.defaultOptions()): QCGrayImage {
        if (text.isEmpty()) throw QCoreException(QCoreErrorCode.INVALID_ARGUMENT, "text is empty")
        if (opts.quietZone !in 0..64 || opts.pixelSize !in 1..8192 || opts.version !in 0..40) {
            throw QCoreException(QCoreErrorCode.INVALID_ARGUMENT, "invalid generate options")
        }
        val matrix = qcEncodeQRMatrix(text, opts.errorCorrectionLevel, opts.version)
            ?: throw QCoreException(QCoreErrorCode.ENCODE_TOO_LONG)
        val qz = opts.quietZone
        val total = matrix.dimension + 2 * qz
        val gray = QCGrayImage(total, total)
        for (i in gray.pix.indices) gray.pix[i] = (-1).toByte()
        for (r in 0 until matrix.dimension) {
            for (c in 0 until matrix.dimension) {
                if (matrix.get(r, c)) gray.pix[(r + qz) * total + (c + qz)] = 0
            }
        }
        return gray
    }

    /**
     * 根据文本生成 QR Code PNG 图片数据，每模块按整数倍最近邻放大以保持边缘锐利。
     * @param text 待编码文本。
     * @param opts 生成选项；pixelSize 为目标边长，实际输出为不超过该边长的最大整数倍尺寸。
     * @return PNG 字节数组。
     */
    fun generatePNGData(text: String, opts: QCQRGenerateOptions = QCQRGenerateOptions.defaultOptions()): ByteArray {
        val base = createGrayImage(text, opts)
        val scale = maxOf(1, opts.pixelSize / base.width)
        return qcEncodePNG(base, scale)
    }

    /**
     * 直接生成 QR PNG 并写入文件路径（覆盖已有文件，不保证原子性）。
     * @param text 待编码文本。
     * @param filePath 输出路径。
     * @param opts 生成选项。
     */
    fun writePNGDataToFile(
        text: String,
        filePath: String,
        opts: QCQRGenerateOptions = QCQRGenerateOptions.defaultOptions()
    ) {
        val png = generatePNGData(text, opts)
        try {
            FileOutputStream(File(filePath)).use { it.write(png) }
        } catch (e: Exception) {
            throw QCoreException(QCoreErrorCode.IMAGE_WRITE, e.message ?: QCoreErrorCode.IMAGE_WRITE.defaultMessage)
        }
    }
}

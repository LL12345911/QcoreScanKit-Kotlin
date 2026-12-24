/*
 * QC2D.kt
 * QcoreScanKit-Kotlin
 *
 * PDF417 / Data Matrix / Aztec 二维条码公开 API，对应 iOS Core/TwoD/QC2D.h 与 QC2D.m。
 * iOS 端解码依赖系统 Vision、PDF417/Aztec 生成依赖 CoreImage；Android 端内置纯 Kotlin
 * Data Matrix ECC 200 编解码闭环，以及基于 ZXing core 的 PDF417 / Aztec 内置编解码后端，
 * 同时保留 registerDecodeBackend / registerGenerateBackend SPI 以便替换为系统或第三方实现。
 */
package com.qcorescankit.twod

import com.qcorescankit.core.geom.QCPoint
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.core.imageproc.qcDecodePNG
import com.qcorescankit.core.imageproc.qcEncodePNG
import java.io.File
import java.io.FileOutputStream
import kotlin.math.*

/** 支持的 TwoD 码制，与 iOS QC2DBarcodeType 一一对应。 */
enum class QC2DBarcodeType(val value: Int, val label: String) {
    UNKNOWN(0, "unknown"),
    PDF417(1, "PDF417"),
    DATA_MATRIX(2, "DataMatrix"),
    AZTEC(3, "Aztec");

    companion object {
        fun from(value: Int): QC2DBarcodeType = entries.firstOrNull { it.value == value } ?: UNKNOWN
    }
}

/** 码制筛选掩码，与 iOS QC2DBarcodeTypeMask 对应。 */
object QC2DBarcodeTypeMask {
    const val PDF417 = 1 shl 0
    const val DATA_MATRIX = 1 shl 1
    const val AZTEC = 1 shl 2
    const val ALL = PDF417 or DATA_MATRIX or AZTEC
}

/** 模块错误码，与 iOS QC2DErrorCode 一一对应。 */
enum class QC2DErrorCode(val code: Int, val defaultMessage: String) {
    NOT_FOUND(1, "二维码识别失败：未找到可用的 PDF417 / Data Matrix / Aztec 码"),
    NIL_IMAGE(2, "二维码识别失败：输入图像为空"),
    INVALID_ARGUMENT(3, "二维码识别失败：图像尺寸、行跨度或缓冲区参数非法"),
    IMAGE_READ(4, "二维码识别失败：图像像素读取或灰度图构造失败"),
    UNAVAILABLE(5, "二维码生成/识别失败：系统解码后端不可用"),
    TIMEOUT(6, "二维码识别失败：超过本次识别时间预算"),
    ENCODE_INVALID_TEXT(7, "二维码生成失败：待编码文本不符合所选码制规则"),
    ENCODE_TOO_LONG(8, "二维码生成失败：待编码文本超过所选码制最大容量"),
    IMAGE_WRITE(9, "二维码 PNG 编码或文件写出失败")
}

/** TwoD 模块异常，携带错误码与可读描述。 */
class QC2DException(val errorCode: QC2DErrorCode, message: String = errorCode.defaultMessage) :
    Exception(message)

/**
 * TwoD 检测与解码选项。
 * @param multi 是否尝试返回多个结果，默认 false。
 * @param enabledTypes 允许的码制掩码，0 等价于 QC2DBarcodeTypeMask.ALL。
 * @param maxResults 最大结果数；<=0 时 multi 为 false 取 1，multi 为 true 取 8。
 * @param timeBudgetMs 本次识别时间预算（毫秒）；<=0 表示不限制。
 */
data class QC2DOptions(
    val multi: Boolean = false,
    val enabledTypes: Int = QC2DBarcodeTypeMask.ALL,
    val maxResults: Int = 0,
    val timeBudgetMs: Double = 0.0
) {
    companion object {
        /** 推荐默认选项：识别全部支持码制、单结果、不限制时间。 */
        fun defaultOptions(): QC2DOptions = QC2DOptions()
    }

    /** 解析有效码制掩码与最大结果数。 */
    internal fun resolve(): Pair<Int, Int> {
        val mask = (enabledTypes and QC2DBarcodeTypeMask.ALL).let { if (it == 0) QC2DBarcodeTypeMask.ALL else it }
        var max = if (maxResults <= 0) (if (multi) 8 else 1) else maxResults
        if (!multi && max > 1) max = 1
        if (max > 32) max = 32
        return mask to max
    }
}

/**
 * TwoD 图片生成选项。
 * @param scale 每个模块放大倍数（像素），默认 4，范围 1..32。
 * @param quietZone 四周白色静区宽度（模块数），默认 4，范围 0..64。
 */
data class QC2DGenerateOptions(val scale: Int = 4, val quietZone: Int = 4) {
    companion object {
        /** 默认生成选项：模块放大 4 像素、静区 4 模块。 */
        fun defaultOptions(): QC2DGenerateOptions = QC2DGenerateOptions()
    }
}

/** 图像像素坐标系中的二维码点。 */
typealias QC2DPoint = QCPoint

/**
 * 二维码四角坐标，顺序为左上、右上、右下、左下。
 * @param topLeft 左上角。
 * @param topRight 右上角。
 * @param bottomRight 右下角。
 * @param bottomLeft 左下角。
 */
data class QC2DQuad(
    val topLeft: QC2DPoint = QC2DPoint(),
    val topRight: QC2DPoint = QC2DPoint(),
    val bottomRight: QC2DPoint = QC2DPoint(),
    val bottomLeft: QC2DPoint = QC2DPoint()
)

/**
 * 单个 TwoD 条码识别结果。
 * @param text 解码文本。
 * @param rawBytes 解码文本对应的 UTF-8 字节；无内容时为 null。
 * @param symbology 识别到的码制。
 * @param quad 四角像素坐标，顺序 TL, TR, BR, BL。
 * @param orientation 条码方向角（度），范围 (-180, 180]。
 * @param decoded 是否成功解码；成功返回的结果均为 true。
 */
data class QC2DResult(
    val text: String,
    val rawBytes: ByteArray?,
    val symbology: QC2DBarcodeType,
    val quad: QC2DQuad,
    val orientation: Double,
    val decoded: Boolean = true
) {
    /**
     * 取指定角点。
     * @param index 0=TL、1=TR、2=BR、3=BL。
     * @return 对应角点；越界返回 (0, 0)。
     */
    fun pointAtIndex(index: Int): QC2DPoint = when (index) {
        0 -> quad.topLeft
        1 -> quad.topRight
        2 -> quad.bottomRight
        3 -> quad.bottomLeft
        else -> QC2DPoint()
    }

    /**
     * 转为字典表示，便于日志与跨进程传输。
     * @return 包含 text、symbology、raw_bytes、points、orientation、decoded 的映射。
     */
    fun jsonDictionary(): Map<String, Any> {
        val dict = mutableMapOf<String, Any>(
            "text" to text,
            "symbology" to symbology.label,
            "points" to listOf(
                mapOf("x" to quad.topLeft.x, "y" to quad.topLeft.y),
                mapOf("x" to quad.topRight.x, "y" to quad.topRight.y),
                mapOf("x" to quad.bottomRight.x, "y" to quad.bottomRight.y),
                mapOf("x" to quad.bottomLeft.x, "y" to quad.bottomLeft.y)
            ),
            "orientation" to orientation,
            "decoded" to decoded
        )
        if (rawBytes != null && rawBytes.isNotEmpty()) {
            dict["raw_bytes"] = android.util.Base64.encodeToString(rawBytes, android.util.Base64.NO_WRAP)
        }
        return dict
    }
}

/** TwoD 系统级解码后端 SPI（对应 iOS Vision 的可替换抽象）。 */
interface QC2DDecodeBackend {
    /** 后端名称，用于日志。 */
    val name: String
    /**
     * 对灰度图执行检测解码。
     * @param gray 输入灰度图。
     * @param mask 允许码制掩码（已归一化）。
     * @param maxResults 最大结果数。
     * @param timeBudgetMs 时间预算（毫秒），<=0 不限。
     * @return 结果列表；未检测到返回空列表。
     */
    fun decode(
        gray: QCGrayImage,
        mask: Int,
        maxResults: Int,
        timeBudgetMs: Double
    ): List<QC2DResult>
}

/** TwoD 系统级生成后端 SPI（对应 iOS CoreImage 的可替换抽象）。 */
interface QC2DGenerateBackend {
    /** 支持的码制集合。 */
    val supportedTypes: Set<QC2DBarcodeType>
    /**
     * 按指定码制生成灰度位图。
     * @param text 待编码文本。
     * @param symbology 目标码制。
     * @param opts 生成选项。
     * @return 带白色静区的灰度图。
     */
    fun generate(text: String, symbology: QC2DBarcodeType, opts: QC2DGenerateOptions): QCGrayImage
}

/** 内置纯 Kotlin Data Matrix 解码后端：不依赖 Android 框架。 */
object QC2DDataMatrixBackend : QC2DDecodeBackend {
    override val name: String = "PureKotlinDataMatrix"

    override fun decode(
        gray: QCGrayImage,
        mask: Int,
        maxResults: Int,
        timeBudgetMs: Double
    ): List<QC2DResult> {
        if ((mask and QC2DBarcodeTypeMask.DATA_MATRIX) == 0) return emptyList()
        val det = qc2DDMDecodeGray(gray) ?: return emptyList()
        val quad = QC2DQuad(det.quad[0], det.quad[1], det.quad[2], det.quad[3])
        return listOf(
            QC2DResult(
                text = det.text,
                rawBytes = det.text.toByteArray(Charsets.UTF_8),
                symbology = QC2DBarcodeType.DATA_MATRIX,
                quad = quad,
                orientation = det.orientation
            )
        )
    }
}

/** TwoD 公开 API，与 iOS QC2DDecode* / QC2DCreateImage / QC2DGeneratePNGData 等对应。 */
object QC2D {
    private val decodeBackends = linkedMapOf<String, QC2DDecodeBackend>(
        QC2DDataMatrixBackend.name to QC2DDataMatrixBackend,
        QC2DZXingBackend.name to QC2DZXingBackend
    )
    private var generateBackend: QC2DGenerateBackend? = QC2DZXingBackend

    /**
     * 注册额外解码后端（如 Android ML Kit 适配层）以覆盖 PDF417 / Aztec。
     * 同名后端会被覆盖；内置 Data Matrix 后端始终最先执行。
     * @param backend 解码后端实现。
     */
    fun registerDecodeBackend(backend: QC2DDecodeBackend) {
        decodeBackends[backend.name] = backend
    }

    /**
     * 注销已注册的解码后端。
     * @param name 后端名称。
     * @return 移除成功返回 true；内置后端不可移除。
     */
    fun unregisterDecodeBackend(name: String): Boolean {
        if (name == QC2DDataMatrixBackend.name) return false
        return decodeBackends.remove(name) != null
    }

    /**
     * 注册系统级生成后端（如 ZXing 适配层）以覆盖 PDF417 / Aztec 生成。
     * @param backend 生成后端实现。
     */
    fun registerGenerateBackend(backend: QC2DGenerateBackend) {
        generateBackend = backend
    }

    /** 注销系统级生成后端。 */
    fun unregisterGenerateBackend() {
        generateBackend = null
    }

    /**
     * 对灰度图执行多码检测解码。
     * @param gray 输入灰度图。
     * @param opts 识别选项，null 使用默认选项。
     * @return 解码结果列表（按从上到下、从左到右排序）；输入为空抛 NIL_IMAGE。
     */
    fun decodeAllGray(gray: QCGrayImage?, opts: QC2DOptions = QC2DOptions.defaultOptions()): List<QC2DResult> {
        if (gray == null || gray.isEmpty) throw QC2DException(QC2DErrorCode.NIL_IMAGE)
        val (mask, maxResults) = opts.resolve()
        val start = System.nanoTime()
        val collected = mutableListOf<QC2DResult>()
        for (backend in decodeBackends.values) {
            val remainingBudget = if (opts.timeBudgetMs > 0) {
                val spent = (System.nanoTime() - start) / 1_000_000.0
                opts.timeBudgetMs - spent
            } else 0.0
            if (opts.timeBudgetMs > 0 && remainingBudget <= 0) {
                throw QC2DException(QC2DErrorCode.TIMEOUT)
            }
            collected.addAll(backend.decode(gray, mask, maxResults, remainingBudget))
        }
        val deduped = collected.distinctBy { "${it.symbology.value}|${it.text}" }
            .sortedWith(compareBy<QC2DResult> { it.quad.topLeft.y }.thenBy { it.quad.topLeft.x })
        return deduped.take(maxResults)
    }

    /**
     * 检测并解码灰度图中的第一个二维码。
     * @param gray 输入灰度图。
     * @param opts 识别选项。
     * @return 第一个解码结果；未找到抛 NOT_FOUND。
     */
    fun decodeGray(gray: QCGrayImage?, opts: QC2DOptions = QC2DOptions.defaultOptions()): QC2DResult =
        decodeAllGray(gray, opts.copy(multi = false, maxResults = 1)).firstOrNull()
            ?: throw QC2DException(QC2DErrorCode.NOT_FOUND)

    /**
     * 从 PNG 图片字节数据中解码全部二维码。
     * @param data PNG 字节数组。
     * @param opts 识别选项。
     * @return 结果列表；数据为空抛 NIL_IMAGE，图片无法读取抛 IMAGE_READ。
     */
    fun decodeAllData(data: ByteArray?, opts: QC2DOptions = QC2DOptions.defaultOptions()): List<QC2DResult> {
        if (data == null || data.isEmpty()) throw QC2DException(QC2DErrorCode.NIL_IMAGE)
        val gray = qcDecodePNG(data)
        if (gray.isEmpty) throw QC2DException(QC2DErrorCode.IMAGE_READ)
        return decodeAllGray(gray, opts)
    }

    /**
     * 从 PNG 图片字节数据中解码第一个二维码。
     * @param data PNG 字节数组。
     * @param opts 识别选项。
     * @return 第一个结果；未找到抛 NOT_FOUND。
     */
    fun decodeData(data: ByteArray?, opts: QC2DOptions = QC2DOptions.defaultOptions()): QC2DResult =
        decodeAllData(data, opts.copy(multi = false, maxResults = 1)).firstOrNull()
            ?: throw QC2DException(QC2DErrorCode.NOT_FOUND)

    /**
     * 从 PNG 文件路径中解码全部二维码。
     * @param path 文件路径。
     * @param opts 识别选项。
     * @return 结果列表；读取失败抛 IMAGE_READ。
     */
    fun decodeFile(path: String, opts: QC2DOptions = QC2DOptions.defaultOptions()): List<QC2DResult> {
        val data = try { File(path).readBytes() } catch (e: Exception) {
            throw QC2DException(QC2DErrorCode.IMAGE_READ, e.message ?: QC2DErrorCode.IMAGE_READ.defaultMessage)
        }
        return decodeAllData(data, opts)
    }

    /**
     * 按指定码制生成二维码灰度图（带白色静区）。
     * Data Matrix 由内置纯 Kotlin ECC 200 编码器生成；PDF417 / Aztec 默认由内置 ZXing 后端生成。
     * @param text 待编码文本，不能为空。
     * @param symbology 目标码制，不支持 UNKNOWN。
     * @param opts 生成选项，默认 scale=4、quietZone=4。
     * @return 新生成的灰度图。
     * @throws QC2DException 文本非法、超出容量、参数非法或后端不可用。
     */
    fun createGrayImage(
        text: String,
        symbology: QC2DBarcodeType,
        opts: QC2DGenerateOptions = QC2DGenerateOptions.defaultOptions()
    ): QCGrayImage {
        if (text.isEmpty()) {
            throw QC2DException(QC2DErrorCode.ENCODE_INVALID_TEXT, "二维码生成失败：待编码文本不能为空。")
        }
        if (opts.scale < 1 || opts.scale > 32 || opts.quietZone < 0 || opts.quietZone > 64) {
            throw QC2DException(QC2DErrorCode.INVALID_ARGUMENT, "二维码生成失败：scale 需在 1..32，quietZone 需在 0..64。")
        }
        return when (symbology) {
            QC2DBarcodeType.DATA_MATRIX -> {
                val enc = qc2DDMEncodeMatrix(text)
                    ?: throw QC2DException(QC2DErrorCode.ENCODE_TOO_LONG, "Data Matrix 生成失败：文本超出 52×52 符号数据容量。")
                val edge = (enc.second.symbolSize + opts.quietZone * 2).toLong() * opts.scale
                if (edge > 16384) {
                    throw QC2DException(QC2DErrorCode.INVALID_ARGUMENT, "Data Matrix 生成失败：输出尺寸超出限制。")
                }
                qc2DDMRenderGray(enc.first, enc.second.symbolSize, opts.scale, opts.quietZone)
            }
            QC2DBarcodeType.PDF417, QC2DBarcodeType.AZTEC -> {
                val backend = generateBackend?.takeIf { symbology in it.supportedTypes }
                    ?: throw QC2DException(
                        QC2DErrorCode.UNAVAILABLE,
                        "二维码生成失败：${symbology.label} 需要注册系统生成后端（对应 iOS CoreImage 生成器）。"
                    )
                backend.generate(text, symbology, opts)
            }
            QC2DBarcodeType.UNKNOWN -> throw QC2DException(QC2DErrorCode.INVALID_ARGUMENT, "二维码生成失败：不支持的码制。")
        }
    }

    /**
     * 生成二维码 PNG 图片数据，编码规则与 createGrayImage 一致。
     * @param text 待编码文本。
     * @param symbology 目标码制。
     * @param opts 生成选项。
     * @return PNG 字节数组。
     */
    fun generatePNGData(
        text: String,
        symbology: QC2DBarcodeType,
        opts: QC2DGenerateOptions = QC2DGenerateOptions.defaultOptions()
    ): ByteArray {
        val gray = createGrayImage(text, symbology, opts)
        return qcEncodePNG(gray)
    }

    /**
     * 生成二维码 PNG 并保存为文件；已存在同名文件会被覆盖。
     * @param text 待编码文本。
     * @param symbology 目标码制。
     * @param filePath 输出 PNG 文件路径，不能为空。
     * @param opts 生成选项。
     */
    fun writePNGDataToFile(
        text: String,
        symbology: QC2DBarcodeType,
        filePath: String,
        opts: QC2DGenerateOptions = QC2DGenerateOptions.defaultOptions()
    ) {
        if (filePath.isEmpty()) {
            throw QC2DException(QC2DErrorCode.INVALID_ARGUMENT, "二维码 PNG 保存失败：文件路径不能为空。")
        }
        val png = generatePNGData(text, symbology, opts)
        try {
            val target = File(filePath)
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { it.write(png) }
        } catch (e: Exception) {
            throw QC2DException(QC2DErrorCode.IMAGE_WRITE, e.message ?: QC2DErrorCode.IMAGE_WRITE.defaultMessage)
        }
    }
}

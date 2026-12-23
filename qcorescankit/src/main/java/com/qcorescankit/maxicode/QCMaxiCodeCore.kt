/*
 * QCMaxiCodeCore.kt
 * QcoreScanKit-Kotlin
 *
 * MaxiCode（ISO/IEC 16023）码字与矩阵核心：30×33 六边形模块位序表、GF(64) Reed-Solomon 编解码、
 * Code Set A/B/C/D/E 字符集、Mode 2/3 主消息、定位/定向结构校验与 144 码字还原。
 * 等价移植自 iOS Core/MaxiCode/QCMaxiCode.m 前半部分，不依赖 QR / OneD / TwoD 模块。
 */
package com.qcorescankit.maxicode

import com.qcorescankit.core.geom.QCPoint
import kotlin.math.*

/** MaxiCode 编码模式。 */
enum class QCMaxiCodeMode(val value: Int) {
    UNKNOWN(0),
    MODE2(2),   // 结构化承运商消息，数字邮编
    MODE3(3),   // 结构化承运商消息，字符邮编
    MODE4(4),   // 通用消息，标准容量
    MODE5(5);   // 通用消息，较小容量与更强纠错

    companion object {
        fun from(value: Int): QCMaxiCodeMode = entries.firstOrNull { it.value == value } ?: UNKNOWN
    }
}

/** MaxiCode 模块错误码，与 iOS QCMaxiCodeErrorCode 一一对应。 */
enum class QCMaxiCodeErrorCode(val code: Int, val defaultMessage: String) {
    NOT_FOUND(1, "MaxiCode 识别失败：未找到可解码的符号"),
    NIL_IMAGE(2, "MaxiCode 识别失败：输入图像为空"),
    INVALID_ARGUMENT(3, "MaxiCode 识别失败：尺寸、行跨度或选项参数非法"),
    IMAGE_READ(4, "MaxiCode 识别失败：图像像素读取或灰度图构造失败"),
    DECODE_FAILED(5, "MaxiCode 定位或 Reed-Solomon 校验失败"),
    ENCODE_INVALID_TEXT(6, "MaxiCode 文本不符合 ISO-8859-1 编码规则"),
    ENCODE_TOO_LONG(7, "MaxiCode 文本超过所选模式容量"),
    IMAGE_WRITE(8, "MaxiCode PNG 编码或文件写出失败")
}

/** MaxiCode 模块异常，携带错误码与可读描述。 */
class QCMaxiCodeException(val errorCode: QCMaxiCodeErrorCode, message: String = errorCode.defaultMessage) :
    Exception(message)

/**
 * MaxiCode 生成选项。
 * @param mode 编码模式，默认 Mode 4；Mode 2/3 需同时提供 postalCode、countryCode、serviceClass。
 * @param scale 单个六边形模块宽度（像素），默认 8，范围 1..32。
 * @param quietZone 四周白色静区宽度（模块数），默认 2，范围 0..16。
 * @param postalCode Mode 2/3 主消息邮编；Mode 4/5 忽略。
 * @param countryCode Mode 2/3 国家代码，范围 0..999。
 * @param serviceClass Mode 2/3 服务类别，范围 0..999。
 */
data class QCMaxiCodeGenerateOptions(
    val mode: QCMaxiCodeMode = QCMaxiCodeMode.MODE4,
    val scale: Int = 8,
    val quietZone: Int = 2,
    val postalCode: String? = null,
    val countryCode: Int = 0,
    val serviceClass: Int = 0
) {
    companion object {
        /** 默认生成选项：Mode 4、模块宽度 8 像素、静区 2 模块。 */
        fun defaultOptions(): QCMaxiCodeGenerateOptions = QCMaxiCodeGenerateOptions()
    }
}

/** MaxiCode 图像像素坐标系中的点。 */
typealias QCMaxiCodePoint = QCPoint

/**
 * MaxiCode 四角点，顺序为左上、右上、右下、左下。
 * @param topLeft 左上角。
 * @param topRight 右上角。
 * @param bottomRight 右下角。
 * @param bottomLeft 左下角。
 */
data class QCMaxiCodeQuad(
    val topLeft: QCMaxiCodePoint = QCMaxiCodePoint(),
    val topRight: QCMaxiCodePoint = QCMaxiCodePoint(),
    val bottomRight: QCMaxiCodePoint = QCMaxiCodePoint(),
    val bottomLeft: QCMaxiCodePoint = QCMaxiCodePoint()
)

/**
 * 单个 MaxiCode 识别结果。
 * @param text 解码文本；Mode 2/3 时为承运商主消息之外的载荷文本。
 * @param rawBytes 解码文本对应的 ISO-8859-1 字节；无内容时为 null。
 * @param mode 识别到的编码模式。
 * @param quad 四角像素坐标，顺序 TL, TR, BR, BL。
 * @param orientation 码图方向角（度），范围 (-180, 180]。
 * @param corrections Reed-Solomon 纠正的码字数量。
 * @param postalCode Mode 2/3 主消息中的邮编；其他模式为 null。
 * @param countryCode Mode 2/3 主消息中的国家代码。
 * @param serviceClass Mode 2/3 主消息中的服务类别。
 * @param decoded 是否成功解码；成功返回的结果均为 true。
 */
data class QCMaxiCodeResult(
    val text: String,
    val rawBytes: ByteArray?,
    val mode: QCMaxiCodeMode,
    val quad: QCMaxiCodeQuad,
    val orientation: Double,
    val corrections: Int,
    val postalCode: String? = null,
    val countryCode: Int = 0,
    val serviceClass: Int = 0,
    val decoded: Boolean = true
) {
    /**
     * 取指定角点。
     * @param index 0=TL、1=TR、2=BR、3=BL。
     * @return 返回对应角点；越界返回 (0, 0)。
     */
    fun pointAtIndex(index: Int): QCMaxiCodePoint = when (index) {
        0 -> quad.topLeft
        1 -> quad.topRight
        2 -> quad.bottomRight
        3 -> quad.bottomLeft
        else -> QCMaxiCodePoint()
    }

    /**
     * 转为字典表示，便于日志与跨进程传输。
     * @return 包含 text、mode、points、orientation、corrections、decoded 及可选主消息字段的映射。
     */
    fun jsonDictionary(): Map<String, Any> {
        val dict = mutableMapOf<String, Any>(
            "text" to text,
            "mode" to mode.value,
            "points" to listOf(
                mapOf("x" to quad.topLeft.x, "y" to quad.topLeft.y),
                mapOf("x" to quad.topRight.x, "y" to quad.topRight.y),
                mapOf("x" to quad.bottomRight.x, "y" to quad.bottomRight.y),
                mapOf("x" to quad.bottomLeft.x, "y" to quad.bottomLeft.y)
            ),
            "orientation" to orientation,
            "corrections" to corrections,
            "decoded" to decoded
        )
        if (!postalCode.isNullOrEmpty()) {
            dict["postal_code"] = postalCode
            dict["country_code"] = countryCode
            dict["service_class"] = serviceClass
        }
        return dict
    }
}

/** MaxiCode 符号与几何常量。 */
internal object MaxiConst {
    const val WIDTH = 30
    const val HEIGHT = 33
    const val CODEWORDS = 144
    const val MAX_PAYLOAD_CODEWORDS = 93

    const val ROW_STEP_RATIO = 0.86602540378443864676
    const val HEX_HEIGHT_RATIO = 1.15470053837925152902
    const val SYMBOL_WIDTH_MODULES = 30.5
    const val BOUNDING_WIDTH_MODULES = 30.0
    const val SYMBOL_HEIGHT_MODULES = 28.867513459481287477

    /** 30×33 逻辑模块位序表：0 表示定位/定向/留空结构模块，1..864 为数据模块序号。 */
    val GRID: Array<IntArray> = arrayOf(
    intArrayOf(122, 121, 128, 127, 134, 133, 140, 139, 146, 145, 152, 151, 158, 157, 164, 163, 170, 169, 176, 175, 182, 181, 188, 187, 194, 193, 200, 199,   0,   0),
    intArrayOf(124, 123, 130, 129, 136, 135, 142, 141, 148, 147, 154, 153, 160, 159, 166, 165, 172, 171, 178, 177, 184, 183, 190, 189, 196, 195, 202, 201, 817,   0),
    intArrayOf(126, 125, 132, 131, 138, 137, 144, 143, 150, 149, 156, 155, 162, 161, 168, 167, 174, 173, 180, 179, 186, 185, 192, 191, 198, 197, 204, 203, 819, 818),
    intArrayOf(284, 283, 278, 277, 272, 271, 266, 265, 260, 259, 254, 253, 248, 247, 242, 241, 236, 235, 230, 229, 224, 223, 218, 217, 212, 211, 206, 205, 820,   0),
    intArrayOf(286, 285, 280, 279, 274, 273, 268, 267, 262, 261, 256, 255, 250, 249, 244, 243, 238, 237, 232, 231, 226, 225, 220, 219, 214, 213, 208, 207, 822, 821),
    intArrayOf(288, 287, 282, 281, 276, 275, 270, 269, 264, 263, 258, 257, 252, 251, 246, 245, 240, 239, 234, 233, 228, 227, 222, 221, 216, 215, 210, 209, 823,   0),
    intArrayOf(290, 289, 296, 295, 302, 301, 308, 307, 314, 313, 320, 319, 326, 325, 332, 331, 338, 337, 344, 343, 350, 349, 356, 355, 362, 361, 368, 367, 825, 824),
    intArrayOf(292, 291, 298, 297, 304, 303, 310, 309, 316, 315, 322, 321, 328, 327, 334, 333, 340, 339, 346, 345, 352, 351, 358, 357, 364, 363, 370, 369, 826,   0),
    intArrayOf(294, 293, 300, 299, 306, 305, 312, 311, 318, 317, 324, 323, 330, 329, 336, 335, 342, 341, 348, 347, 354, 353, 360, 359, 366, 365, 372, 371, 828, 827),
    intArrayOf(410, 409, 404, 403, 398, 397, 392, 391,  80,  79,   0,   0,  14,  13,  38,  37,   3,   0,  45,  44, 110, 109, 386, 385, 380, 379, 374, 373, 829,   0),
    intArrayOf(412, 411, 406, 405, 400, 399, 394, 393,  82,  81,  41,   0,  16,  15,  40,  39,   4,   0,   0,  46, 112, 111, 388, 387, 382, 381, 376, 375, 831, 830),
    intArrayOf(414, 413, 408, 407, 402, 401, 396, 395,  84,  83,  42,   0,   0,   0,   0,   0,   6,   5,  48,  47, 114, 113, 390, 389, 384, 383, 378, 377, 832,   0),
    intArrayOf(416, 415, 422, 421, 428, 427, 104, 103,  56,  55,  17,   0,   0,   0,   0,   0,   0,   0,  21,  20,  86,  85, 434, 433, 440, 439, 446, 445, 834, 833),
    intArrayOf(418, 417, 424, 423, 430, 429, 106, 105,  58,  57,   0,   0,   0,   0,   0,   0,   0,   0,  23,  22,  88,  87, 436, 435, 442, 441, 448, 447, 835,   0),
    intArrayOf(420, 419, 426, 425, 432, 431, 108, 107,  60,  59,   0,   0,   0,   0,   0,   0,   0,   0,   0,  24,  90,  89, 438, 437, 444, 443, 450, 449, 837, 836),
    intArrayOf(482, 481, 476, 475, 470, 469,  49,   0,  31,   0,   0,   0,   0,   0,   0,   0,   0,   0,   0,   1,  54,  53, 464, 463, 458, 457, 452, 451, 838,   0),
    intArrayOf(484, 483, 478, 477, 472, 471,  50,   0,   0,   0,   0,   0,   0,   0,   0,   0,   0,   0,   0,   0,   0,   0, 466, 465, 460, 459, 454, 453, 840, 839),
    intArrayOf(486, 485, 480, 479, 474, 473,  52,  51,  32,   0,   0,   0,   0,   0,   0,   0,   0,   0,   0,   2,   0,  43, 468, 467, 462, 461, 456, 455, 841,   0),
    intArrayOf(488, 487, 494, 493, 500, 499,  98,  97,  62,  61,   0,   0,   0,   0,   0,   0,   0,   0,   0,  27,  92,  91, 506, 505, 512, 511, 518, 517, 843, 842),
    intArrayOf(490, 489, 496, 495, 502, 501, 100,  99,  64,  63,   0,   0,   0,   0,   0,   0,   0,   0,  29,  28,  94,  93, 508, 507, 514, 513, 520, 519, 844,   0),
    intArrayOf(492, 491, 498, 497, 504, 503, 102, 101,  66,  65,  18,   0,   0,   0,   0,   0,   0,   0,  19,  30,  96,  95, 510, 509, 516, 515, 522, 521, 846, 845),
    intArrayOf(560, 559, 554, 553, 548, 547, 542, 541,  74,  73,  33,   0,   0,   0,   0,   0,   0,  11,  68,  67, 116, 115, 536, 535, 530, 529, 524, 523, 847,   0),
    intArrayOf(562, 561, 556, 555, 550, 549, 544, 543,  76,  75,   0,   0,   8,   7,  36,  35,  12,   0,  70,  69, 118, 117, 538, 537, 532, 531, 526, 525, 849, 848),
    intArrayOf(564, 563, 558, 557, 552, 551, 546, 545,  78,  77,   0,  34,  10,   9,  26,  25,   0,   0,  72,  71, 120, 119, 540, 539, 534, 533, 528, 527, 850,   0),
    intArrayOf(566, 565, 572, 571, 578, 577, 584, 583, 590, 589, 596, 595, 602, 601, 608, 607, 614, 613, 620, 619, 626, 625, 632, 631, 638, 637, 644, 643, 852, 851),
    intArrayOf(568, 567, 574, 573, 580, 579, 586, 585, 592, 591, 598, 597, 604, 603, 610, 609, 616, 615, 622, 621, 628, 627, 634, 633, 640, 639, 646, 645, 853,   0),
    intArrayOf(570, 569, 576, 575, 582, 581, 588, 587, 594, 593, 600, 599, 606, 605, 612, 611, 618, 617, 624, 623, 630, 629, 636, 635, 642, 641, 648, 647, 855, 854),
    intArrayOf(728, 727, 722, 721, 716, 715, 710, 709, 704, 703, 698, 697, 692, 691, 686, 685, 680, 679, 674, 673, 668, 667, 662, 661, 656, 655, 650, 649, 856,   0),
    intArrayOf(730, 729, 724, 723, 718, 717, 712, 711, 706, 705, 700, 699, 694, 693, 688, 687, 682, 681, 676, 675, 670, 669, 664, 663, 658, 657, 652, 651, 858, 857),
    intArrayOf(732, 731, 726, 725, 720, 719, 714, 713, 708, 707, 702, 701, 696, 695, 690, 689, 684, 683, 678, 677, 672, 671, 666, 665, 660, 659, 654, 653, 859,   0),
    intArrayOf(734, 733, 740, 739, 746, 745, 752, 751, 758, 757, 764, 763, 770, 769, 776, 775, 782, 781, 788, 787, 794, 793, 800, 799, 806, 805, 812, 811, 861, 860),
    intArrayOf(736, 735, 742, 741, 748, 747, 754, 753, 760, 759, 766, 765, 772, 771, 778, 777, 784, 783, 790, 789, 796, 795, 802, 801, 808, 807, 814, 813, 862,   0),
    intArrayOf(738, 737, 744, 743, 750, 749, 756, 755, 762, 761, 768, 767, 774, 773, 780, 779, 786, 785, 792, 791, 798, 797, 804, 803, 810, 809, 816, 815, 864, 863)
    )

    /** 固定定向暗模块坐标 [x, y]。 */
    val ORIENTATION_DARK: Array<IntArray> = arrayOf(
        intArrayOf(28, 0), intArrayOf(29, 0),
        intArrayOf(10, 9), intArrayOf(11, 9), intArrayOf(11, 10),
        intArrayOf(7, 15), intArrayOf(8, 16),
        intArrayOf(20, 16), intArrayOf(20, 17),
        intArrayOf(10, 22), intArrayOf(10, 23),
        intArrayOf(17, 22), intArrayOf(17, 23)
    )
}

/** 归一化角度到 (-180, 180]。 */
internal fun maxiNormalizeDegrees(degrees: Double): Double {
    var value = degrees % 360.0
    if (value > 180.0) value -= 360.0
    else if (value <= -180.0) value += 360.0
    return value
}

/** GF(64) 指数/对数表，本原多项式 x^6 + x + 1（0x43）。 */
private val MAXI_GF: Pair<IntArray, IntArray> = run {
    val exp = IntArray(126)
    val log = IntArray(64)
    var value = 1
    for (i in 0 until 63) {
        exp[i] = value
        log[value] = i
        value = value shl 1
        if (value >= 64) value = value xor 0x43
    }
    for (i in 63 until 126) exp[i] = exp[i - 63]
    Pair(exp, log)
}

/** GF(64) 乘法。 */
private fun maxiGFMul(a: Int, b: Int): Int =
    if (a == 0 || b == 0) 0 else MAXI_GF.first[MAXI_GF.second[a] + MAXI_GF.second[b]]

/** GF(64) 除法（除数非 0）。 */
private fun maxiGFDiv(a: Int, b: Int): Int =
    if (a == 0 || b == 0) 0 else MAXI_GF.first[MAXI_GF.second[a] - MAXI_GF.second[b] + 63]

/** GF(64) 幂，支持负指数（按模 63 周期折返）。 */
private fun maxiGFExp(power: Int): Int {
    var index = power % 63
    if (index < 0) index += 63
    return MAXI_GF.first[index]
}

/**
 * 计算 MaxiCode Reed-Solomon 校验码字（GF(64)，根 α^1..α^eccLength）。
 * @param data 数据码字数组（6 位值）。
 * @param eccLength 校验码字数量，范围 1..119。
 * @return 长度 eccLength 的校验码字数组。
 */
internal fun maxiRSEncode(data: IntArray, eccLength: Int): IntArray {
    val parity = IntArray(eccLength)
    if (data.isEmpty() || eccLength <= 0 || eccLength >= 120 || data.size + eccLength > 256) return parity
    val gen = IntArray(128)
    val next = IntArray(128)
    gen[0] = 1
    var genLength = 1
    for (k in 0 until eccLength) {
        val root = maxiGFExp(1 + k)
        next.fill(0)
        for (i in 0 until genLength) {
            next[i] = next[i] xor gen[i]
            next[i + 1] = next[i + 1] xor maxiGFMul(gen[i], root)
        }
        System.arraycopy(next, 0, gen, 0, genLength + 1)
        genLength++
    }
    val work = IntArray(256)
    System.arraycopy(data, 0, work, 0, data.size)
    for (i in data.indices) {
        val coefficient = work[i]
        if (coefficient == 0) continue
        for (j in 1..eccLength) {
            work[i + j] = work[i + j] xor maxiGFMul(gen[j], coefficient)
        }
    }
    System.arraycopy(work, data.size, parity, 0, eccLength)
    return parity
}

/** 多项式在 x 处求值（系数高次在前）。 */
private fun maxiEvalPoly(poly: IntArray, length: Int, x: Int): Int {
    var acc = 0
    for (i in 0 until length) acc = maxiGFMul(acc, x) xor poly[i]
    return acc
}

/**
 * 对 Reed-Solomon 码字（数据 + 校验）原地纠错：伴随式 → Berlekamp-Massey → Chien 搜索 → Forney 幅值，
 * 最后重算伴随式防止超能力损坏被误判为成功。
 * @param received 长度 n 的码字数组，成功时原地写回纠正结果。
 * @param eccLength 校验码字数量。
 * @return 纠正的码字数量；失败返回 -1。
 */
internal fun maxiRSDecode(received: IntArray, eccLength: Int): Int {
    val n = received.size
    if (n <= 0 || eccLength <= 0 || eccLength >= 128 || n > 256) return -1
    val syndromes = IntArray(eccLength)
    var damaged = false
    for (i in 0 until eccLength) {
        syndromes[i] = maxiEvalPoly(received, n, maxiGFExp(1 + i))
        if (syndromes[i] != 0) damaged = true
    }
    if (!damaged) return 0

    val lambda = IntArray(129)
    val previous = IntArray(129)
    val temporary = IntArray(129)
    lambda[0] = 1
    previous[0] = 1
    var errorCount = 0
    var shift = 1
    var lastDiscrepancy = 1
    for (step in 0 until eccLength) {
        var discrepancy = syndromes[step]
        for (i in 1..errorCount) {
            discrepancy = discrepancy xor maxiGFMul(lambda[i], syndromes[step - i])
        }
        if (discrepancy == 0) { shift++; continue }
        val scale = maxiGFDiv(discrepancy, lastDiscrepancy)
        System.arraycopy(lambda, 0, temporary, 0, lambda.size)
        for (i in 0..(eccLength - shift)) {
            if (previous[i] != 0) lambda[i + shift] = lambda[i + shift] xor maxiGFMul(scale, previous[i])
        }
        if (2 * errorCount <= step) {
            errorCount = step + 1 - errorCount
            System.arraycopy(temporary, 0, previous, 0, previous.size)
            lastDiscrepancy = discrepancy
            shift = 1
        } else {
            shift++
        }
    }
    if (2 * errorCount > eccLength) return -1

    val positions = IntArray(128)
    var positionCount = 0
    for (p in 0 until n) {
        val xInverse = maxiGFExp(-p)
        var acc = 0
        var term = 1
        for (i in 0..errorCount) {
            acc = acc xor maxiGFMul(lambda[i], term)
            term = maxiGFMul(term, xInverse)
        }
        if (acc == 0) {
            if (positionCount >= 128) return -1
            positions[positionCount++] = p
        }
    }
    if (positionCount != errorCount) return -1

    val omega = IntArray(eccLength)
    for (i in 0 until eccLength) {
        var acc = 0
        for (j in 0..minOf(i, errorCount)) {
            acc = acc xor maxiGFMul(lambda[j], syndromes[i - j])
        }
        omega[i] = acc
    }
    for (k in 0 until positionCount) {
        val p = positions[k]
        val xInverse = maxiGFExp(-p)
        var numerator = 0
        var term = 1
        for (i in 0 until eccLength) {
            numerator = numerator xor maxiGFMul(omega[i], term)
            term = maxiGFMul(term, xInverse)
        }
        var denominator = 0
        term = 1
        for (i in 1..errorCount) {
            if (i % 2 == 1) denominator = denominator xor maxiGFMul(lambda[i], term)
            term = maxiGFMul(term, xInverse)
        }
        if (denominator == 0) return -1
        val magnitude = maxiGFDiv(numerator, denominator)
        val index = n - 1 - p
        if (index < 0 || index >= n) return -1
        received[index] = received[index] xor magnitude
    }
    for (i in 0 until eccLength) {
        if (maxiEvalPoly(received, n, maxiGFExp(1 + i)) != 0) return -1
    }
    return errorCount
}

/** Code Set A 字符 → 符号值；不支持返回 -1。 */
private fun maxiSetAValue(cp: Int): Int {
    if (cp == 28 || cp == 29 || cp == 30) return cp
    if (cp == 32) return 32
    if (cp in 34..58) return cp
    if (cp in 48..57) return cp
    if (cp in 65..90) return cp - 64
    return -1
}

/** Code Set B 字符 → 符号值；不支持返回 -1。 */
private fun maxiSetBValue(cp: Int): Int {
    if (cp == 96) return 0
    if (cp in 97..122) return cp - 96
    if (cp == 28 || cp == 29 || cp == 30) return cp
    return when (cp) {
        32 -> 47; 33 -> 53; 44 -> 48; 46 -> 49; 47 -> 50; 58 -> 51
        59 -> 37; 60 -> 38; 61 -> 39; 62 -> 40; 63 -> 41; 64 -> 52
        91 -> 42; 92 -> 43; 93 -> 44; 94 -> 45; 95 -> 46
        123 -> 32; 124 -> 54; 125 -> 34; 126 -> 35; 127 -> 36
        else -> -1
    }
}

/** Code Set C 字符 → 符号值；不支持返回 -1。 */
private fun maxiSetCValue(cp: Int): Int {
    if (cp in 192..218) return cp - 192
    if (cp in 219..223) return cp - 187
    if (cp in 128..137) return cp - 80
    return when (cp) {
        170 -> 37; 172 -> 38; 177 -> 39; 178 -> 40; 179 -> 41; 181 -> 42
        185 -> 43; 186 -> 44; 188 -> 45; 189 -> 46; 190 -> 47
        else -> -1
    }
}

/** Code Set D 字符 → 符号值；不支持返回 -1。 */
private fun maxiSetDValue(cp: Int): Int {
    if (cp in 224..250) return cp - 224
    if (cp in 251..255) return cp - 219
    if (cp in 138..148) return cp - 91
    return when (cp) {
        161 -> 37; 168 -> 38; 171 -> 39; 175 -> 40; 176 -> 41; 180 -> 42
        183 -> 43; 184 -> 44; 187 -> 45; 191 -> 46
        else -> -1
    }
}

/** Code Set E 字符 → 符号值；不支持返回 -1。 */
private fun maxiSetEValue(cp: Int): Int {
    if (cp in 0..26) return cp
    if (cp == 27) return 30
    if (cp in 28..30) return cp + 4
    if (cp == 31) return 35
    if (cp == 32) return 59
    if (cp in 149..158) return cp - 101
    return when (cp) {
        159 -> 36; 160 -> 37; 162 -> 38; 163 -> 39; 164 -> 40; 165 -> 41
        166 -> 42; 167 -> 43; 169 -> 44; 173 -> 45; 174 -> 46; 182 -> 47
        else -> -1
    }
}

/** Code Set A 符号值 → 字符；无效返回 -1。 */
private fun maxiSetACharacter(value: Int): Int {
    if (value in 1..26) return value + 64
    if (value == 28 || value == 29 || value == 30) return value
    if (value == 32) return 32
    if (value in 34..58) return value
    return -1
}

/** Code Set B 符号值 → 字符；无效返回 -1。 */
private fun maxiSetBCharacter(value: Int): Int = when (value) {
    0 -> 96
    in 1..26 -> value + 96
    32 -> 123; 34 -> 125; 35 -> 126; 36 -> 127
    37 -> 59; 38 -> 60; 39 -> 61; 40 -> 62; 41 -> 63
    42 -> 91; 43 -> 92; 44 -> 93; 45 -> 94; 46 -> 95
    47 -> 32; 48 -> 44; 49 -> 46; 50 -> 47; 51 -> 58; 52 -> 64; 53 -> 33; 54 -> 124
    else -> -1
}

/** Code Set C 符号值 → 字符；无效返回 -1。 */
private fun maxiSetCCharacter(value: Int): Int {
    if (value in 0..26) return value + 192
    if (value in 32..36) return value + 187
    if (value in 48..57) return value + 80
    return when (value) {
        37 -> 170; 38 -> 172; 39 -> 177; 40 -> 178; 41 -> 179; 42 -> 181
        43 -> 185; 44 -> 186; 45 -> 188; 46 -> 189; 47 -> 190
        else -> -1
    }
}

/** Code Set D 符号值 → 字符；无效返回 -1。 */
private fun maxiSetDCharacter(value: Int): Int {
    if (value in 0..26) return value + 224
    if (value in 32..36) return value + 219
    if (value in 47..57) return value + 91
    return when (value) {
        37 -> 161; 38 -> 168; 39 -> 171; 40 -> 175; 41 -> 176; 42 -> 180
        43 -> 183; 44 -> 184; 45 -> 187; 46 -> 191
        else -> -1
    }
}

/** Code Set E 符号值 → 字符；无效返回 -1。 */
private fun maxiSetECharacter(value: Int): Int = when (value) {
    in 0..26 -> value
    30 -> 27
    in 32..34 -> value - 4
    35 -> 31
    36 -> 159
    37 -> 160
    in 38..43 -> value + 124
    44 -> 169
    45 -> 173
    46 -> 174
    47 -> 182
    in 48..57 -> value + 101
    59 -> 32
    else -> -1
}

/** 查找扩展 Latin-1 字符所属 C/D/E 字符集及符号值；返回 Pair(set, value) 或 null。 */
private fun maxiExtendedValue(cp: Int): Pair<Int, Int>? {
    maxiSetCValue(cp).takeIf { it >= 0 }?.let { return 60 to it }
    maxiSetDValue(cp).takeIf { it >= 0 }?.let { return 61 to it }
    maxiSetEValue(cp).takeIf { it >= 0 }?.let { return 62 to it }
    return null
}

/**
 * 将 ISO-8859-1 字节流编码为 MaxiCode 6 位码字。
 * 在 Code Set A/B 间按需以 63 切换，扩展字符以 60/61/62 加符号值引入。
 * @param bytes ISO-8859-1 字节。
 * @param capacity 输出码字上限。
 * @return 码字列表；字符不可编码或超长时抛 QCMaxiCodeException。
 */
internal fun maxiEncodeText(bytes: ByteArray, capacity: Int): IntArray {
    val out = ArrayList<Int>(bytes.size + 8)
    fun append(value: Int) {
        if (out.size >= capacity) throw QCMaxiCodeException(QCMaxiCodeErrorCode.ENCODE_TOO_LONG)
        out.add(value and 0x3F)
    }
    var currentSet = 0 // 0 = A, 1 = B
    for (raw in bytes) {
        val cp = raw.toInt() and 0xFF
        val a = maxiSetAValue(cp)
        val b = maxiSetBValue(cp)
        if (currentSet == 0) {
            if (a >= 0) {
                append(a)
            } else if (b >= 0) {
                append(63); append(b); currentSet = 1
            } else {
                val ext = maxiExtendedValue(cp)
                    ?: throw QCMaxiCodeException(
                        QCMaxiCodeErrorCode.ENCODE_INVALID_TEXT,
                        "MaxiCode 生成失败：字符 U+%04X 不可编码。".format(cp)
                    )
                append(ext.first); append(ext.second)
            }
        } else {
            if (b >= 0) {
                append(b)
            } else if (a >= 0) {
                append(63); append(a); currentSet = 0
            } else {
                val ext = maxiExtendedValue(cp)
                    ?: throw QCMaxiCodeException(
                        QCMaxiCodeErrorCode.ENCODE_INVALID_TEXT,
                        "MaxiCode 生成失败：字符 U+%04X 不可编码。".format(cp)
                    )
                append(ext.first); append(ext.second)
            }
        }
    }
    return out.toIntArray()
}

/**
 * 构造 Mode 2 主消息（10 个码字）；邮编必须为 1..9 位数字。
 * @param postal 数字邮编。
 * @param country 国家代码 0..999。
 * @param service 服务类别 0..999。
 * @return 10 个 6 位主消息码字。
 */
internal fun maxiMode2Primary(postal: String, country: Int, service: Int): IntArray {
    if (postal.isEmpty() || postal.length > 9 || !postal.all { it in '0'..'9' }) {
        throw QCMaxiCodeException(QCMaxiCodeErrorCode.INVALID_ARGUMENT, "MaxiCode Mode 2：postalCode 需为 1..9 位数字。")
    }
    var numeric = 0L
    for (ch in postal) numeric = numeric * 10L + (ch - '0')
    val p = postal.length
    val primary = IntArray(10)
    primary[0] = (((numeric and 0x03L).toInt() shl 4) or 2) and 0x3F
    primary[1] = (((numeric and 0xFC) shr 2).toInt()) and 0x3F
    primary[2] = ((numeric shr 8).toInt()) and 0x3F
    primary[3] = ((numeric shr 14).toInt()) and 0x3F
    primary[4] = ((numeric shr 20).toInt()) and 0x3F
    primary[5] = (((numeric shr 26).toInt()) or ((p and 0x03) shl 4)) and 0x3F
    primary[6] = (((p and 0x3C) shr 2) or ((country and 0x03) shl 4)) and 0x3F
    primary[7] = (country and 0xFC) shr 2
    primary[8] = ((country and 0x300) shr 8) or ((service and 0x0F) shl 2)
    primary[9] = (service and 0x3F0) shr 4
    return primary
}

/**
 * 构造 Mode 3 主消息（10 个码字）；邮编为 1..6 个 Code Set A 字符，小写自动转大写，不足补空格。
 * @param postal 字符邮编。
 * @param country 国家代码 0..999。
 * @param service 服务类别 0..999。
 * @return 10 个 6 位主消息码字。
 */
internal fun maxiMode3Primary(postal: String, country: Int, service: Int): IntArray {
    if (postal.isEmpty() || postal.length > 6) {
        throw QCMaxiCodeException(QCMaxiCodeErrorCode.INVALID_ARGUMENT, "MaxiCode Mode 3：postalCode 需为 1..6 个 Code Set A 字符。")
    }
    val values = IntArray(6)
    for (i in 0 until 6) {
        var cp = if (i < postal.length) postal[i].code else 32
        if (cp in 'a'.code..'z'.code) cp -= 32
        val v = maxiSetAValue(cp)
        if (v < 0) {
            throw QCMaxiCodeException(QCMaxiCodeErrorCode.INVALID_ARGUMENT, "MaxiCode Mode 3：postalCode 包含不支持的字符。")
        }
        values[i] = v
    }
    val primary = IntArray(10)
    primary[0] = (((values[5] and 0x03) shl 4) or 3) and 0x3F
    primary[1] = (((values[4] and 0x03) shl 4) or ((values[5] and 0x3C) shr 2)) and 0x3F
    primary[2] = (((values[3] and 0x03) shl 4) or ((values[4] and 0x3C) shr 2)) and 0x3F
    primary[3] = (((values[2] and 0x03) shl 4) or ((values[3] and 0x3C) shr 2)) and 0x3F
    primary[4] = (((values[1] and 0x03) shl 4) or ((values[2] and 0x3C) shr 2)) and 0x3F
    primary[5] = (((values[0] and 0x03) shl 4) or ((values[1] and 0x3C) shr 2)) and 0x3F
    primary[6] = (((values[0] and 0x3C) shr 2) or ((country and 0x03) shl 4)) and 0x3F
    primary[7] = (country and 0xFC) shr 2
    primary[8] = ((country and 0x300) shr 8) or ((service and 0x0F) shl 2)
    primary[9] = (service and 0x3F0) shr 4
    return primary
}

/**
 * 计算二级消息偶/奇交织两路 Reed-Solomon 校验码字。
 * @param data 二级数据码字，长度必须为偶数。
 * @param eccLength 校验码字长度，必须为偶数。
 * @return 交错后的校验码字数组。
 */
internal fun maxiSecondaryECC(data: IntArray, eccLength: Int): IntArray {
    val halfData = data.size / 2
    val halfECC = eccLength / 2
    val even = IntArray(halfData) { data[it * 2] }
    val odd = IntArray(halfData) { data[it * 2 + 1] }
    val evenParity = maxiRSEncode(even, halfECC)
    val oddParity = maxiRSEncode(odd, halfECC)
    val parity = IntArray(eccLength)
    for (i in 0 until halfECC) {
        parity[i * 2] = evenParity[i]
        parity[i * 2 + 1] = oddParity[i]
    }
    return parity
}

/** 定位环半径判定：三圈同心圆环对应的暗色半径区间。 */
private fun maxiBullseyeDark(dx: Double, dy: Double): Boolean {
    val distance = sqrt(dx * dx + dy * dy)
    return (distance >= 20.0 && distance < 46.0) ||
        (distance >= 73.0 && distance < 100.0) ||
        (distance >= 126.0 && distance < 153.0)
}

/** 计算结构模块（GRID==0）的期望暗色状态；定向暗模块除外。 */
private fun maxiStructureDark(x: Int, y: Int): Boolean {
    val cellX = if ((y and 1) != 0) x + 34.5 / 35.0 else x + 16.5 / 35.0
    val cellY = y + 20.0 / 30.0
    val dx = (cellX - 507.0 / 35.0) * 35.0
    val dy = (cellY - 506.0 / 30.0) * 30.0
    return maxiBullseyeDark(dx, dy)
}

/** 将 144 个 6 位码字放置到 30×33 模块矩阵，并叠加定位环与定向暗模块。 */
internal fun maxiPlaceCodewords(codewords: IntArray): Array<IntArray> {
    val matrix = Array(MaxiConst.HEIGHT) { IntArray(MaxiConst.WIDTH) }
    for (y in 0 until MaxiConst.HEIGHT) {
        for (x in 0 until MaxiConst.WIDTH) {
            val sequence = MaxiConst.GRID[y][x]
            if (sequence <= 0) continue
            val wire = sequence + 5
            val codeword = wire / 6 - 1
            val bit = 5 - (wire % 6)
            if (codeword in 0 until MaxiConst.CODEWORDS) {
                matrix[y][x] = (codewords[codeword] ushr bit) and 1
            }
        }
    }
    for (y in 0 until MaxiConst.HEIGHT) {
        for (x in 0 until MaxiConst.WIDTH) {
            if (MaxiConst.GRID[y][x] != 0) continue
            matrix[y][x] = if (maxiStructureDark(x, y)) 1 else 0
        }
    }
    for (p in MaxiConst.ORIENTATION_DARK) matrix[p[1]][p[0]] = 1
    return matrix
}

/** 校验定位三圆环与定向暗模块是否符合 MaxiCode 结构（不含定向模块的期望暗色由 bullseye 决定）。 */
internal fun maxiStructureMatches(matrix: Array<IntArray>): Boolean {
    for (y in 0 until MaxiConst.HEIGHT) {
        for (x in 0 until MaxiConst.WIDTH) {
            if (MaxiConst.GRID[y][x] != 0) continue
            var orientation = false
            for (p in MaxiConst.ORIENTATION_DARK) {
                if (p[0] == x && p[1] == y) { orientation = true; break }
            }
            if (orientation) continue
            if ((matrix[y][x] != 0) != maxiStructureDark(x, y)) return false
        }
    }
    for (p in MaxiConst.ORIENTATION_DARK) {
        if (matrix[p[1]][p[0]] == 0) return false
    }
    return matrix[0][28] != 0 && matrix[0][29] != 0
}

/** 从 30×33 模块矩阵读取 144 个 6 位码字。 */
internal fun maxiReadCodewords(matrix: Array<IntArray>): IntArray {
    val codewords = IntArray(MaxiConst.CODEWORDS)
    for (y in 0 until MaxiConst.HEIGHT) {
        for (x in 0 until MaxiConst.WIDTH) {
            val sequence = MaxiConst.GRID[y][x]
            if (sequence <= 0) continue
            val wire = sequence + 5
            val codeword = wire / 6 - 1
            val bit = 5 - (wire % 6)
            if (matrix[y][x] != 0 && codeword in 0 until MaxiConst.CODEWORDS) {
                codewords[codeword] = codewords[codeword] or (1 shl bit)
            }
        }
    }
    return codewords
}

/**
 * 将 MaxiCode 码字流解码为 ISO-8859-1 文本与原始字节。
 * @param words 数据码字（不含校验）。
 * @return Pair(text, rawBytes)；遇到非法码字抛 DECODE_FAILED。
 */
internal fun maxiDecodeTextWords(words: IntArray): Pair<String, ByteArray> {
    val chars = StringBuilder()
    val bytes = ArrayList<Byte>(words.size + 8)
    var currentSet = 0
    var index = 0
    val appendChar: (Int) -> Unit = { cp ->
        if (cp < 0) throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode 解码失败：非法码字。")
        chars.append(cp.toChar())
        bytes.add(cp.toByte())
    }
    while (index < words.size) {
        val value = words[index++]
        if (value < 0 || value > 63) {
            throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode 解码失败：码字超出 6 位范围。")
        }
        if (value == 33) {
            for (j in index until words.size) {
                if (words[j] != 33) {
                    throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode 解码失败：填充码字后仍有数据。")
                }
            }
            break
        }
        if (value == 63) { currentSet = 1 - currentSet; continue }
        if (value == 59) {
            if (index >= words.size) throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode 解码失败：移位序列不完整。")
            val shifted = words[index++]
            appendChar(if (currentSet == 0) maxiSetBCharacter(shifted) else maxiSetACharacter(shifted))
            continue
        }
        if (value in 60..62) {
            if (index >= words.size) throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode 解码失败：扩展字符集序列不完整。")
            val shifted = words[index++]
            val cp = when (value) {
                60 -> maxiSetCCharacter(shifted)
                61 -> maxiSetDCharacter(shifted)
                else -> maxiSetECharacter(shifted)
            }
            appendChar(cp)
            continue
        }
        if (value == 31) {
            if (index + 5 > words.size) throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode 解码失败：数字压缩序列不完整。")
            var compact = 0
            for (j in 0 until 5) compact = compact * 64 + words[index++]
            if (compact > 999999999) throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode 解码失败：数字压缩值超过 9 位。")
            val digits = compact.toString().padStart(9, '0')
            for (ch in digits) appendChar(ch.code)
            continue
        }
        if (value == 27) throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode 解码失败：当前实现不支持 ECI 序列。")
        appendChar(if (currentSet == 0) maxiSetACharacter(value) else maxiSetBCharacter(value))
    }
    return chars.toString() to bytes.toByteArray()
}

/** 解码 Mode 2/3 主消息中的邮编、国家代码与服务类别。 */
internal fun maxiDecodePrimary(primary: IntArray, mode: Int): Triple<String, Int, Int> {
    val country = ((primary[6] ushr 4) and 0x03) or (primary[7] shl 2) or ((primary[8] and 0x03) shl 8)
    val service = ((primary[8] ushr 2) and 0x0F) or (primary[9] shl 4)
    val postal = if (mode == 2) {
        val length = ((primary[5] ushr 4) and 0x03) or ((primary[6] and 0x0F) shl 2)
        val numeric = ((primary[0] ushr 4) and 0x03).toLong() or
            (primary[1].toLong() shl 2) or (primary[2].toLong() shl 8) or
            (primary[3].toLong() shl 14) or (primary[4].toLong() shl 20) or
            ((primary[5] and 0x0F).toLong() shl 26)
        if (length in 1..10) numeric.toString().padStart(length, '0') else numeric.toString()
    } else {
        val values = intArrayOf(
            ((primary[5] ushr 4) and 0x03) or ((primary[6] and 0x0F) shl 2),
            ((primary[4] ushr 4) and 0x03) or ((primary[5] and 0x0F) shl 2),
            ((primary[3] ushr 4) and 0x03) or ((primary[4] and 0x0F) shl 2),
            ((primary[2] ushr 4) and 0x03) or ((primary[3] and 0x0F) shl 2),
            ((primary[1] ushr 4) and 0x03) or ((primary[2] and 0x0F) shl 2),
            ((primary[0] ushr 4) and 0x03) or ((primary[1] and 0x0F) shl 2)
        )
        val sb = StringBuilder()
        for (v in values) {
            val cp = maxiSetACharacter(v)
            if (cp < 0) throw QCMaxiCodeException(QCMaxiCodeErrorCode.DECODE_FAILED, "MaxiCode Mode 3 解码失败：邮编包含无效码字。")
            sb.append(cp.toChar())
        }
        sb.toString().trim()
    }
    return Triple(postal, country, service)
}

/** 将矩阵旋转 180°。 */
internal fun maxiRotate180(source: Array<IntArray>): Array<IntArray> =
    Array(MaxiConst.HEIGHT) { y ->
        IntArray(MaxiConst.WIDTH) { x -> source[MaxiConst.HEIGHT - 1 - y][MaxiConst.WIDTH - 1 - x] }
    }

/** 矩阵黑白取反。 */
internal fun maxiInvertMatrix(source: Array<IntArray>): Array<IntArray> =
    Array(MaxiConst.HEIGHT) { y -> IntArray(MaxiConst.WIDTH) { x -> 1 - source[y][x] } }

/** 判断矩阵在正向或倒置 180° 下是否满足定位结构。 */
internal fun maxiMatrixOrientationMatches(matrix: Array<IntArray>): Boolean =
    maxiStructureMatches(matrix) || maxiStructureMatches(maxiRotate180(matrix))

/**
 * 解码 30×33 模块矩阵，依次尝试 0°/180° 与正/反色，执行主/二级消息 RS 纠错并还原文本。
 * @param matrix 模块矩阵（1=黑）。
 * @param quad 结果角点。
 * @return 成功返回 QCMaxiCodeResult；全部候选失败抛 DECODE_FAILED。
 */
internal fun maxiDecodeMatrix(matrix: Array<IntArray>, quad: QCMaxiCodeQuad): QCMaxiCodeResult {
    val rotated = maxiRotate180(matrix)
    var lastError = QCMaxiCodeErrorCode.NOT_FOUND
    for (rotationIndex in 0 until 2) {
        val oriented = if (rotationIndex == 0) matrix else rotated
        for (inverted in 0 until 2) {
            val candidate = if (inverted != 0) maxiInvertMatrix(oriented) else oriented
            if (!maxiStructureMatches(candidate)) continue
            try {
                val codewords = maxiReadCodewords(candidate)
                val primaryReceived = codewords.copyOfRange(0, 20)
                val primaryCorrections = maxiRSDecode(primaryReceived, 10)
                if (primaryCorrections < 0) {
                    lastError = QCMaxiCodeErrorCode.DECODE_FAILED
                    continue
                }
                val primaryData = primaryReceived.copyOfRange(0, 10)
                val modeValue = primaryData[0] and 0x0F
                if (modeValue < 2 || modeValue > 5) {
                    lastError = QCMaxiCodeErrorCode.DECODE_FAILED
                    continue
                }
                val secondaryLength = if (modeValue == 5) 68 else 84
                val secondaryECCLength = if (modeValue == 5) 56 else 40
                val evenCount = secondaryLength / 2 + secondaryECCLength / 2
                val evenReceived = IntArray(evenCount)
                val oddReceived = IntArray(evenCount)
                for (i in 0 until secondaryLength / 2) {
                    evenReceived[i] = codewords[20 + i * 2]
                    oddReceived[i] = codewords[20 + i * 2 + 1]
                }
                for (i in 0 until secondaryECCLength / 2) {
                    evenReceived[secondaryLength / 2 + i] = codewords[20 + secondaryLength + i * 2]
                    oddReceived[secondaryLength / 2 + i] = codewords[20 + secondaryLength + i * 2 + 1]
                }
                val evenCorrections = maxiRSDecode(evenReceived, secondaryECCLength / 2)
                val oddCorrections = maxiRSDecode(oddReceived, secondaryECCLength / 2)
                if (evenCorrections < 0 || oddCorrections < 0) {
                    lastError = QCMaxiCodeErrorCode.DECODE_FAILED
                    continue
                }
                val secondaryData = IntArray(secondaryLength) { i ->
                    if (i % 2 == 0) evenReceived[i / 2] else oddReceived[(i - 1) / 2]
                }
                val messageWords = ArrayList<Int>(96)
                if (modeValue == 4 || modeValue == 5) {
                    val prefix = primaryData.copyOfRange(1, 10)
                    var prefixLength = prefix.size
                    while (prefixLength > 0 && prefix[prefixLength - 1] == 33) prefixLength--
                    for (i in 0 until prefixLength) messageWords.add(prefix[i])
                }
                for (v in secondaryData) messageWords.add(v)
                val (text, rawBytes) = maxiDecodeTextWords(messageWords.toIntArray())
                var postalCode: String? = null
                var country = 0
                var service = 0
                if (modeValue == 2 || modeValue == 3) {
                    val p = maxiDecodePrimary(primaryData, modeValue)
                    postalCode = p.first; country = p.second; service = p.third
                }
                var angle = atan2(quad.topRight.y - quad.topLeft.y, quad.topRight.x - quad.topLeft.x) * 180.0 / PI
                if (rotationIndex == 1) angle += 180.0
                return QCMaxiCodeResult(
                    text = text,
                    rawBytes = rawBytes,
                    mode = QCMaxiCodeMode.from(modeValue),
                    quad = quad,
                    orientation = maxiNormalizeDegrees(angle),
                    corrections = primaryCorrections + evenCorrections + oddCorrections,
                    postalCode = postalCode,
                    countryCode = country,
                    serviceClass = service
                )
            } catch (e: QCMaxiCodeException) {
                lastError = e.errorCode
            }
        }
    }
    throw QCMaxiCodeException(lastError)
}

/**
 * 将 ISO-8859-1 文本编码为 144 个码字。
 * @param text 输入文本，不能为空。
 * @param opts 生成选项。
 * @return 144 个 6 位码字。
 */
internal fun maxiEncodeCodewords(text: String, opts: QCMaxiCodeGenerateOptions): IntArray {
    if (text.isEmpty()) throw QCMaxiCodeException(QCMaxiCodeErrorCode.ENCODE_INVALID_TEXT, "MaxiCode 生成失败：待编码文本不能为空。")
    val mode = opts.mode
    if (mode.value < 2 || mode.value > 5 || opts.scale < 1 || opts.scale > 32 || opts.quietZone < 0 || opts.quietZone > 16) {
        throw QCMaxiCodeException(QCMaxiCodeErrorCode.INVALID_ARGUMENT, "MaxiCode 生成失败：mode 需为 2..5，scale 需在 1..32，quietZone 需在 0..16。")
    }
    if ((mode == QCMaxiCodeMode.MODE2 || mode == QCMaxiCodeMode.MODE3) &&
        (opts.countryCode !in 0..999 || opts.serviceClass !in 0..999)
    ) {
        throw QCMaxiCodeException(QCMaxiCodeErrorCode.INVALID_ARGUMENT, "MaxiCode 生成失败：countryCode 与 serviceClass 需在 0..999。")
    }
    // Kotlin 的 ISO_8859_1 编码会将不可表示字符静默替换为 '?'，需先按码点显式校验以匹配 iOS allowLossyConversion:NO
    if (text.any { it.code > 255 }) {
        throw QCMaxiCodeException(QCMaxiCodeErrorCode.ENCODE_INVALID_TEXT, "MaxiCode 生成失败：文本必须可表示为 ISO-8859-1。")
    }
    val latin1 = text.toByteArray(Charsets.ISO_8859_1)
    val encoded = maxiEncodeText(latin1, 192)
    val primaryDataLength = if (mode == QCMaxiCodeMode.MODE4 || mode == QCMaxiCodeMode.MODE5) 9 else 0
    val secondaryLength = if (mode == QCMaxiCodeMode.MODE5) 68 else 84
    val secondaryECCLength = if (mode == QCMaxiCodeMode.MODE5) 56 else 40
    if (encoded.size > primaryDataLength + secondaryLength || encoded.size > MaxiConst.MAX_PAYLOAD_CODEWORDS) {
        throw QCMaxiCodeException(
            QCMaxiCodeErrorCode.ENCODE_TOO_LONG,
            "MaxiCode 生成失败：文本需要 ${encoded.size} 个码字，超过模式 ${mode.value} 的容量。"
        )
    }
    val primary = IntArray(10)
    if (mode == QCMaxiCodeMode.MODE4 || mode == QCMaxiCodeMode.MODE5) {
        primary[0] = mode.value
        for (i in 0 until 9) primary[1 + i] = if (i < encoded.size) encoded[i] else 33
    } else {
        val postal = opts.postalCode
            ?: throw QCMaxiCodeException(QCMaxiCodeErrorCode.INVALID_ARGUMENT, "MaxiCode 生成失败：Mode 2/3 需要提供 postalCode。")
        val p = if (mode == QCMaxiCodeMode.MODE2)
            maxiMode2Primary(postal, opts.countryCode, opts.serviceClass)
        else
            maxiMode3Primary(postal, opts.countryCode, opts.serviceClass)
        System.arraycopy(p, 0, primary, 0, 10)
    }
    val secondary = IntArray(secondaryLength) { i ->
        val sourceIndex = primaryDataLength + i
        if (sourceIndex < encoded.size) encoded[sourceIndex] else 33
    }
    val primaryParity = maxiRSEncode(primary, 10)
    val secondaryParity = maxiSecondaryECC(secondary, secondaryECCLength)
    val codewords = IntArray(MaxiConst.CODEWORDS)
    for (i in 0 until 10) { codewords[i] = primary[i]; codewords[10 + i] = primaryParity[i] }
    System.arraycopy(secondary, 0, codewords, 20, secondaryLength)
    System.arraycopy(secondaryParity, 0, codewords, 20 + secondaryLength, secondaryECCLength)
    return codewords
}

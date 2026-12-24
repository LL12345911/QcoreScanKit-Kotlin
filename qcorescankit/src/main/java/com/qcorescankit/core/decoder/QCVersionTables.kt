/*
 * QCVersionTables.kt
 * QcoreScanKit-Kotlin
 *
 * QR 版本 / 纠错等级码字与 RS 分块表，以及对齐图案中心、版本 Golay 码与格式 BCH 表。
 * 数值表直接等价转换自 iOS Core/Decoder/QCVersion.h 与 QCVersionTables.m，保持完全一致。
 */
package com.qcorescankit.core.decoder

/**
 * 纠错等级（与 ISO/IEC 18004 的 L/M/Q/H 对应）。
 * value 为格式信息中的 2 位纠错等级指示符：L=01、M=00、Q=11、H=10。
 */
enum class QCECLevel(val value: Int, val label: String) {
    L(1, "L"), M(0, "M"), Q(3, "Q"), H(2, "H");

    companion object {
        /**
         * 按数值获取纠错等级，越界回退到 M。
         * @param value 纠错等级数值 0..3。
         * @return 对应的纠错等级。
         */
        fun from(value: Int): QCECLevel = entries.firstOrNull { it.value == value } ?: M

        /**
         * 按名称获取纠错等级，未匹配回退到 M。
         * @param name 等级名 "L"/"M"/"Q"/"H"。
         * @return 对应的纠错等级。
         */
        fun fromName(name: String): QCECLevel = entries.firstOrNull { it.label == name } ?: M

        /**
         * 映射到 iOS QCECBlocks 的表列索引；表列顺序为 M(0)/L(1)/H(2)/Q(3)。
         * @param level 纠错等级。
         * @return 表列下标 0..3。
         */
        fun tableIndex(level: QCECLevel): Int = when (level) {
            M -> 0; L -> 1; H -> 2; Q -> 3
        }
    }
}

/** 一组 RS 分块参数：块数与每块数据码字数。 */
data class QCECBlockGroup(val count: Int, val dataCodewords: Int)

/**
 * 某版本与纠错等级的 RS 分块规格，包含总码字数、每块纠错码字数及两组分块。
 * 数据码字数与总块数由两组参数计算得出。
 */
data class QCECBlockSpec(
    val totalCodewords: Int,
    val ecPerBlock: Int,
    val group1: QCECBlockGroup,
    val group2: QCECBlockGroup
) {
    /** 数据码字总数（group1 + group2）。 */
    val dataCodewords: Int
        get() = group1.count * group1.dataCodewords + group2.count * group2.dataCodewords

    /** 分块总数。 */
    val blockCount: Int
        get() = group1.count + group2.count

    /** 纠错码字总数。 */
    val ecCodewords: Int
        get() = ecPerBlock * blockCount
}

/** 各版本对齐图案中心坐标（版本 1 无对齐图案，数组为空）。 */
val QC_ALIGNMENT_CENTERS: Array<IntArray> = arrayOf(
    intArrayOf(0), // v0
    intArrayOf(0), // v1
    intArrayOf(6, 18), // v2
    intArrayOf(6, 22), // v3
    intArrayOf(6, 26), // v4
    intArrayOf(6, 30), // v5
    intArrayOf(6, 34), // v6
    intArrayOf(6, 22, 38), // v7
    intArrayOf(6, 24, 42), // v8
    intArrayOf(6, 26, 46), // v9
    intArrayOf(6, 28, 50), // v10
    intArrayOf(6, 30, 54), // v11
    intArrayOf(6, 32, 58), // v12
    intArrayOf(6, 34, 62), // v13
    intArrayOf(6, 26, 46, 66), // v14
    intArrayOf(6, 26, 48, 70), // v15
    intArrayOf(6, 26, 50, 74), // v16
    intArrayOf(6, 30, 54, 78), // v17
    intArrayOf(6, 30, 56, 82), // v18
    intArrayOf(6, 30, 58, 86), // v19
    intArrayOf(6, 34, 62, 90), // v20
    intArrayOf(6, 28, 50, 72, 94), // v21
    intArrayOf(6, 26, 50, 74, 98), // v22
    intArrayOf(6, 30, 54, 78, 102), // v23
    intArrayOf(6, 28, 54, 80, 106), // v24
    intArrayOf(6, 32, 58, 84, 110), // v25
    intArrayOf(6, 30, 58, 86, 114), // v26
    intArrayOf(6, 34, 62, 90, 118), // v27
    intArrayOf(6, 26, 50, 74, 98, 122), // v28
    intArrayOf(6, 30, 54, 78, 102, 126), // v29
    intArrayOf(6, 26, 52, 78, 104, 130), // v30
    intArrayOf(6, 30, 56, 82, 108, 134), // v31
    intArrayOf(6, 34, 60, 86, 112, 138), // v32
    intArrayOf(6, 30, 58, 86, 114, 142), // v33
    intArrayOf(6, 34, 62, 90, 118, 146), // v34
    intArrayOf(6, 30, 54, 78, 102, 126, 150), // v35
    intArrayOf(6, 24, 50, 76, 102, 128, 154), // v36
    intArrayOf(6, 28, 54, 80, 106, 132, 158), // v37
    intArrayOf(6, 32, 58, 84, 110, 136, 162), // v38
    intArrayOf(6, 26, 54, 82, 110, 138, 166), // v39
    intArrayOf(6, 30, 58, 86, 114, 142, 170), // v40
)

/** 各版本 / 纠错等级 RS 分块规格，索引 [version][tableIndex]，表列顺序 M/L/H/Q。 */
val QC_EC_BLOCKS: Array<Array<QCECBlockSpec>> = arrayOf(
    arrayOf(QCECBlockSpec(0,0,QCECBlockGroup(0,0),QCECBlockGroup(0,0)), QCECBlockSpec(0,0,QCECBlockGroup(0,0),QCECBlockGroup(0,0)), QCECBlockSpec(0,0,QCECBlockGroup(0,0),QCECBlockGroup(0,0)), QCECBlockSpec(0,0,QCECBlockGroup(0,0),QCECBlockGroup(0,0))), // v0
    arrayOf(QCECBlockSpec(26,10,QCECBlockGroup(1,16),QCECBlockGroup(0,0)), QCECBlockSpec(26,7,QCECBlockGroup(1,19),QCECBlockGroup(0,0)), QCECBlockSpec(26,17,QCECBlockGroup(1,9),QCECBlockGroup(0,0)), QCECBlockSpec(26,13,QCECBlockGroup(1,13),QCECBlockGroup(0,0))), // v1
    arrayOf(QCECBlockSpec(44,16,QCECBlockGroup(1,28),QCECBlockGroup(0,0)), QCECBlockSpec(44,10,QCECBlockGroup(1,34),QCECBlockGroup(0,0)), QCECBlockSpec(44,28,QCECBlockGroup(1,16),QCECBlockGroup(0,0)), QCECBlockSpec(44,22,QCECBlockGroup(1,22),QCECBlockGroup(0,0))), // v2
    arrayOf(QCECBlockSpec(70,26,QCECBlockGroup(1,44),QCECBlockGroup(0,0)), QCECBlockSpec(70,15,QCECBlockGroup(1,55),QCECBlockGroup(0,0)), QCECBlockSpec(70,22,QCECBlockGroup(2,13),QCECBlockGroup(0,0)), QCECBlockSpec(70,18,QCECBlockGroup(2,17),QCECBlockGroup(0,0))), // v3
    arrayOf(QCECBlockSpec(100,18,QCECBlockGroup(2,32),QCECBlockGroup(0,0)), QCECBlockSpec(100,20,QCECBlockGroup(1,80),QCECBlockGroup(0,0)), QCECBlockSpec(100,16,QCECBlockGroup(4,9),QCECBlockGroup(0,0)), QCECBlockSpec(100,26,QCECBlockGroup(2,24),QCECBlockGroup(0,0))), // v4
    arrayOf(QCECBlockSpec(134,24,QCECBlockGroup(2,43),QCECBlockGroup(0,0)), QCECBlockSpec(134,26,QCECBlockGroup(1,108),QCECBlockGroup(0,0)), QCECBlockSpec(134,22,QCECBlockGroup(2,11),QCECBlockGroup(2,12)), QCECBlockSpec(134,18,QCECBlockGroup(2,15),QCECBlockGroup(2,16))), // v5
    arrayOf(QCECBlockSpec(172,16,QCECBlockGroup(4,27),QCECBlockGroup(0,0)), QCECBlockSpec(172,18,QCECBlockGroup(2,68),QCECBlockGroup(0,0)), QCECBlockSpec(172,28,QCECBlockGroup(4,15),QCECBlockGroup(0,0)), QCECBlockSpec(172,24,QCECBlockGroup(4,19),QCECBlockGroup(0,0))), // v6
    arrayOf(QCECBlockSpec(196,18,QCECBlockGroup(4,31),QCECBlockGroup(0,0)), QCECBlockSpec(196,20,QCECBlockGroup(2,78),QCECBlockGroup(0,0)), QCECBlockSpec(196,26,QCECBlockGroup(4,13),QCECBlockGroup(1,14)), QCECBlockSpec(196,18,QCECBlockGroup(2,14),QCECBlockGroup(4,15))), // v7
    arrayOf(QCECBlockSpec(242,22,QCECBlockGroup(2,38),QCECBlockGroup(2,39)), QCECBlockSpec(242,24,QCECBlockGroup(2,97),QCECBlockGroup(0,0)), QCECBlockSpec(242,26,QCECBlockGroup(4,14),QCECBlockGroup(2,15)), QCECBlockSpec(242,22,QCECBlockGroup(4,18),QCECBlockGroup(2,19))), // v8
    arrayOf(QCECBlockSpec(292,22,QCECBlockGroup(3,36),QCECBlockGroup(2,37)), QCECBlockSpec(292,30,QCECBlockGroup(2,116),QCECBlockGroup(0,0)), QCECBlockSpec(292,24,QCECBlockGroup(4,12),QCECBlockGroup(4,13)), QCECBlockSpec(292,20,QCECBlockGroup(4,16),QCECBlockGroup(4,17))), // v9
    arrayOf(QCECBlockSpec(346,26,QCECBlockGroup(4,43),QCECBlockGroup(1,44)), QCECBlockSpec(346,18,QCECBlockGroup(2,68),QCECBlockGroup(2,69)), QCECBlockSpec(346,28,QCECBlockGroup(6,15),QCECBlockGroup(2,16)), QCECBlockSpec(346,24,QCECBlockGroup(6,19),QCECBlockGroup(2,20))), // v10
    arrayOf(QCECBlockSpec(404,30,QCECBlockGroup(1,50),QCECBlockGroup(4,51)), QCECBlockSpec(404,20,QCECBlockGroup(4,81),QCECBlockGroup(0,0)), QCECBlockSpec(404,24,QCECBlockGroup(3,12),QCECBlockGroup(8,13)), QCECBlockSpec(404,28,QCECBlockGroup(4,22),QCECBlockGroup(4,23))), // v11
    arrayOf(QCECBlockSpec(466,22,QCECBlockGroup(6,36),QCECBlockGroup(2,37)), QCECBlockSpec(466,24,QCECBlockGroup(2,92),QCECBlockGroup(2,93)), QCECBlockSpec(466,28,QCECBlockGroup(7,14),QCECBlockGroup(4,15)), QCECBlockSpec(466,26,QCECBlockGroup(4,20),QCECBlockGroup(6,21))), // v12
    arrayOf(QCECBlockSpec(532,22,QCECBlockGroup(8,37),QCECBlockGroup(1,38)), QCECBlockSpec(532,26,QCECBlockGroup(4,107),QCECBlockGroup(0,0)), QCECBlockSpec(532,22,QCECBlockGroup(12,11),QCECBlockGroup(4,12)), QCECBlockSpec(532,24,QCECBlockGroup(8,20),QCECBlockGroup(4,21))), // v13
    arrayOf(QCECBlockSpec(581,24,QCECBlockGroup(4,40),QCECBlockGroup(5,41)), QCECBlockSpec(581,30,QCECBlockGroup(3,115),QCECBlockGroup(1,116)), QCECBlockSpec(581,24,QCECBlockGroup(11,12),QCECBlockGroup(5,13)), QCECBlockSpec(581,20,QCECBlockGroup(11,16),QCECBlockGroup(5,17))), // v14
    arrayOf(QCECBlockSpec(655,24,QCECBlockGroup(5,41),QCECBlockGroup(5,42)), QCECBlockSpec(655,22,QCECBlockGroup(5,87),QCECBlockGroup(1,88)), QCECBlockSpec(655,24,QCECBlockGroup(11,12),QCECBlockGroup(7,13)), QCECBlockSpec(655,30,QCECBlockGroup(5,24),QCECBlockGroup(7,25))), // v15
    arrayOf(QCECBlockSpec(733,28,QCECBlockGroup(7,45),QCECBlockGroup(3,46)), QCECBlockSpec(733,24,QCECBlockGroup(5,98),QCECBlockGroup(1,99)), QCECBlockSpec(733,30,QCECBlockGroup(3,15),QCECBlockGroup(13,16)), QCECBlockSpec(733,24,QCECBlockGroup(15,19),QCECBlockGroup(2,20))), // v16
    arrayOf(QCECBlockSpec(815,28,QCECBlockGroup(10,46),QCECBlockGroup(1,47)), QCECBlockSpec(815,28,QCECBlockGroup(1,107),QCECBlockGroup(5,108)), QCECBlockSpec(815,28,QCECBlockGroup(2,14),QCECBlockGroup(17,15)), QCECBlockSpec(815,28,QCECBlockGroup(1,22),QCECBlockGroup(15,23))), // v17
    arrayOf(QCECBlockSpec(901,26,QCECBlockGroup(9,43),QCECBlockGroup(4,44)), QCECBlockSpec(901,30,QCECBlockGroup(5,120),QCECBlockGroup(1,121)), QCECBlockSpec(901,28,QCECBlockGroup(2,14),QCECBlockGroup(19,15)), QCECBlockSpec(901,28,QCECBlockGroup(17,22),QCECBlockGroup(1,23))), // v18
    arrayOf(QCECBlockSpec(991,26,QCECBlockGroup(3,44),QCECBlockGroup(11,45)), QCECBlockSpec(991,28,QCECBlockGroup(3,113),QCECBlockGroup(4,114)), QCECBlockSpec(991,26,QCECBlockGroup(9,13),QCECBlockGroup(16,14)), QCECBlockSpec(991,26,QCECBlockGroup(17,21),QCECBlockGroup(4,22))), // v19
    arrayOf(QCECBlockSpec(1085,26,QCECBlockGroup(3,41),QCECBlockGroup(13,42)), QCECBlockSpec(1085,28,QCECBlockGroup(3,107),QCECBlockGroup(5,108)), QCECBlockSpec(1085,28,QCECBlockGroup(15,15),QCECBlockGroup(10,16)), QCECBlockSpec(1085,30,QCECBlockGroup(15,24),QCECBlockGroup(5,25))), // v20
    arrayOf(QCECBlockSpec(1156,26,QCECBlockGroup(17,42),QCECBlockGroup(0,0)), QCECBlockSpec(1156,28,QCECBlockGroup(4,116),QCECBlockGroup(4,117)), QCECBlockSpec(1156,30,QCECBlockGroup(19,16),QCECBlockGroup(6,17)), QCECBlockSpec(1156,28,QCECBlockGroup(17,22),QCECBlockGroup(6,23))), // v21
    arrayOf(QCECBlockSpec(1258,28,QCECBlockGroup(17,46),QCECBlockGroup(0,0)), QCECBlockSpec(1258,28,QCECBlockGroup(2,111),QCECBlockGroup(7,112)), QCECBlockSpec(1258,24,QCECBlockGroup(34,13),QCECBlockGroup(0,0)), QCECBlockSpec(1258,30,QCECBlockGroup(7,24),QCECBlockGroup(16,25))), // v22
    arrayOf(QCECBlockSpec(1364,28,QCECBlockGroup(4,47),QCECBlockGroup(14,48)), QCECBlockSpec(1364,30,QCECBlockGroup(4,121),QCECBlockGroup(5,122)), QCECBlockSpec(1364,30,QCECBlockGroup(16,15),QCECBlockGroup(14,16)), QCECBlockSpec(1364,30,QCECBlockGroup(11,24),QCECBlockGroup(14,25))), // v23
    arrayOf(QCECBlockSpec(1474,28,QCECBlockGroup(6,45),QCECBlockGroup(14,46)), QCECBlockSpec(1474,30,QCECBlockGroup(6,117),QCECBlockGroup(4,118)), QCECBlockSpec(1474,30,QCECBlockGroup(30,16),QCECBlockGroup(2,17)), QCECBlockSpec(1474,30,QCECBlockGroup(11,24),QCECBlockGroup(16,25))), // v24
    arrayOf(QCECBlockSpec(1588,28,QCECBlockGroup(8,47),QCECBlockGroup(13,48)), QCECBlockSpec(1588,26,QCECBlockGroup(8,106),QCECBlockGroup(4,107)), QCECBlockSpec(1588,30,QCECBlockGroup(22,15),QCECBlockGroup(13,16)), QCECBlockSpec(1588,30,QCECBlockGroup(7,24),QCECBlockGroup(22,25))), // v25
    arrayOf(QCECBlockSpec(1706,28,QCECBlockGroup(19,46),QCECBlockGroup(4,47)), QCECBlockSpec(1706,28,QCECBlockGroup(10,114),QCECBlockGroup(2,115)), QCECBlockSpec(1706,30,QCECBlockGroup(33,16),QCECBlockGroup(4,17)), QCECBlockSpec(1706,28,QCECBlockGroup(28,22),QCECBlockGroup(6,23))), // v26
    arrayOf(QCECBlockSpec(1828,28,QCECBlockGroup(22,45),QCECBlockGroup(3,46)), QCECBlockSpec(1828,30,QCECBlockGroup(8,122),QCECBlockGroup(4,123)), QCECBlockSpec(1828,30,QCECBlockGroup(12,15),QCECBlockGroup(28,16)), QCECBlockSpec(1828,30,QCECBlockGroup(8,23),QCECBlockGroup(26,24))), // v27
    arrayOf(QCECBlockSpec(1921,28,QCECBlockGroup(3,45),QCECBlockGroup(23,46)), QCECBlockSpec(1921,30,QCECBlockGroup(3,117),QCECBlockGroup(10,118)), QCECBlockSpec(1921,30,QCECBlockGroup(11,15),QCECBlockGroup(31,16)), QCECBlockSpec(1921,30,QCECBlockGroup(4,24),QCECBlockGroup(31,25))), // v28
    arrayOf(QCECBlockSpec(2051,28,QCECBlockGroup(21,45),QCECBlockGroup(7,46)), QCECBlockSpec(2051,30,QCECBlockGroup(7,116),QCECBlockGroup(7,117)), QCECBlockSpec(2051,30,QCECBlockGroup(19,15),QCECBlockGroup(26,16)), QCECBlockSpec(2051,30,QCECBlockGroup(1,23),QCECBlockGroup(37,24))), // v29
    arrayOf(QCECBlockSpec(2185,28,QCECBlockGroup(19,47),QCECBlockGroup(10,48)), QCECBlockSpec(2185,30,QCECBlockGroup(5,115),QCECBlockGroup(10,116)), QCECBlockSpec(2185,30,QCECBlockGroup(23,15),QCECBlockGroup(25,16)), QCECBlockSpec(2185,30,QCECBlockGroup(15,24),QCECBlockGroup(25,25))), // v30
    arrayOf(QCECBlockSpec(2323,28,QCECBlockGroup(2,46),QCECBlockGroup(29,47)), QCECBlockSpec(2323,30,QCECBlockGroup(13,115),QCECBlockGroup(3,116)), QCECBlockSpec(2323,30,QCECBlockGroup(23,15),QCECBlockGroup(28,16)), QCECBlockSpec(2323,30,QCECBlockGroup(42,24),QCECBlockGroup(1,25))), // v31
    arrayOf(QCECBlockSpec(2465,28,QCECBlockGroup(10,46),QCECBlockGroup(23,47)), QCECBlockSpec(2465,30,QCECBlockGroup(17,115),QCECBlockGroup(0,0)), QCECBlockSpec(2465,30,QCECBlockGroup(19,15),QCECBlockGroup(35,16)), QCECBlockSpec(2465,30,QCECBlockGroup(10,24),QCECBlockGroup(35,25))), // v32
    arrayOf(QCECBlockSpec(2611,28,QCECBlockGroup(14,46),QCECBlockGroup(21,47)), QCECBlockSpec(2611,30,QCECBlockGroup(17,115),QCECBlockGroup(1,116)), QCECBlockSpec(2611,30,QCECBlockGroup(11,15),QCECBlockGroup(46,16)), QCECBlockSpec(2611,30,QCECBlockGroup(29,24),QCECBlockGroup(19,25))), // v33
    arrayOf(QCECBlockSpec(2761,28,QCECBlockGroup(14,46),QCECBlockGroup(23,47)), QCECBlockSpec(2761,30,QCECBlockGroup(13,115),QCECBlockGroup(6,116)), QCECBlockSpec(2761,30,QCECBlockGroup(59,16),QCECBlockGroup(1,17)), QCECBlockSpec(2761,30,QCECBlockGroup(44,24),QCECBlockGroup(7,25))), // v34
    arrayOf(QCECBlockSpec(2876,28,QCECBlockGroup(12,47),QCECBlockGroup(26,48)), QCECBlockSpec(2876,30,QCECBlockGroup(12,121),QCECBlockGroup(7,122)), QCECBlockSpec(2876,30,QCECBlockGroup(22,15),QCECBlockGroup(41,16)), QCECBlockSpec(2876,30,QCECBlockGroup(39,24),QCECBlockGroup(14,25))), // v35
    arrayOf(QCECBlockSpec(3034,28,QCECBlockGroup(6,47),QCECBlockGroup(34,48)), QCECBlockSpec(3034,30,QCECBlockGroup(6,121),QCECBlockGroup(14,122)), QCECBlockSpec(3034,30,QCECBlockGroup(2,15),QCECBlockGroup(64,16)), QCECBlockSpec(3034,30,QCECBlockGroup(46,24),QCECBlockGroup(10,25))), // v36
    arrayOf(QCECBlockSpec(3196,28,QCECBlockGroup(29,46),QCECBlockGroup(14,47)), QCECBlockSpec(3196,30,QCECBlockGroup(17,122),QCECBlockGroup(4,123)), QCECBlockSpec(3196,30,QCECBlockGroup(24,15),QCECBlockGroup(46,16)), QCECBlockSpec(3196,30,QCECBlockGroup(49,24),QCECBlockGroup(10,25))), // v37
    arrayOf(QCECBlockSpec(3362,28,QCECBlockGroup(13,46),QCECBlockGroup(32,47)), QCECBlockSpec(3362,30,QCECBlockGroup(4,122),QCECBlockGroup(18,123)), QCECBlockSpec(3362,30,QCECBlockGroup(42,15),QCECBlockGroup(32,16)), QCECBlockSpec(3362,30,QCECBlockGroup(48,24),QCECBlockGroup(14,25))), // v38
    arrayOf(QCECBlockSpec(3532,28,QCECBlockGroup(40,47),QCECBlockGroup(7,48)), QCECBlockSpec(3532,30,QCECBlockGroup(20,117),QCECBlockGroup(4,118)), QCECBlockSpec(3532,30,QCECBlockGroup(10,15),QCECBlockGroup(67,16)), QCECBlockSpec(3532,30,QCECBlockGroup(43,24),QCECBlockGroup(22,25))), // v39
    arrayOf(QCECBlockSpec(3706,28,QCECBlockGroup(18,47),QCECBlockGroup(31,48)), QCECBlockSpec(3706,30,QCECBlockGroup(19,118),QCECBlockGroup(6,119)), QCECBlockSpec(3706,30,QCECBlockGroup(20,15),QCECBlockGroup(61,16)), QCECBlockSpec(3706,30,QCECBlockGroup(34,24),QCECBlockGroup(34,25))), // v40
)

/**
 * 计算 QR 版本对应的模块边长：dim = 17 + 4 * version。
 * @param version QR 版本 1..40。
 * @return 模块边长；版本越界返回 0。
 */
fun qcDimensionForVersion(version: Int): Int = if (version in 1..40) 17 + 4 * version else 0

/**
 * 获取指定版本的对齐图案中心坐标数组。
 * @param version QR 版本 1..40。
 * @return 升序中心坐标；版本 1 或越界返回空数组。
 */
fun qcAlignmentPatternCenters(version: Int): IntArray =
    if (version in 1..40) QC_ALIGNMENT_CENTERS[version] else IntArray(0)

/**
 * 获取指定版本与纠错等级的 RS 分块规格。
 * @param version QR 版本 1..40。
 * @param level 纠错等级 L/M/Q/H。
 * @return 分块规格；版本越界返回 null。
 */
fun qcECBlockSpec(version: Int, level: QCECLevel): QCECBlockSpec? =
    if (version in 1..40) QC_EC_BLOCKS[version][QCECLevel.tableIndex(level)] else null

private const val QCVERSION_GOLAY_POLY = 0x1F25

private val QC_VERSION_GOLAY_CODES = IntArray(41).also { codes ->
    for (v in 7..40) {
        val bits = v shl 12
        var rem = bits
        for (i in 5 downTo 0) {
            if (rem and (1 shl (i + 12)) != 0) rem = rem xor (QCVERSION_GOLAY_POLY shl i)
        }
        codes[v] = bits or rem
    }
}

/**
 * 生成版本 7..40 的 18 位 Golay(18,6) 版本信息码。
 * @param version QR 版本 0..40。
 * @return 版本信息码；版本 0..6 或越界返回 0。
 */
fun qcVersionGolayCode(version: Int): Int =
    if (version in 0..40) QC_VERSION_GOLAY_CODES[version] else 0

/**
 * 从两个版本信息副本中解码版本号，按汉明距离最小选取，允许纠正不超过 3 位错误。
 * @param bits1 左下角读取的 18 位版本信息。
 * @param bits2 右上角读取的 18 位版本信息。
 * @return 解码出的版本 7..40；无法确定时返回 0。
 */
fun qcDecodeVersionInformation(bits1: Int, bits2: Int): Int {
    val b1 = bits1 and 0x3FFFF
    val b2 = bits2 and 0x3FFFF
    var bestDist = 19
    var bestVer = 0
    for (v in 7..40) {
        val code = QC_VERSION_GOLAY_CODES[v]
        if (b1 == code || b2 == code) return v
        val d = minOf(Integer.bitCount(b1 xor code), Integer.bitCount(b2 xor code))
        if (d < bestDist) { bestDist = d; bestVer = v }
    }
    return bestVer
}

private const val QC_FORMAT_MASK = 0x5412
private const val QC_FORMAT_BCH_POLY = 0x537

/** 格式信息表项：纠错等级、掩码编号与 BCH(15,5) 编码（含/不含 0x5412 掩码）。 */
data class QCFormatEntry(val ecLevel: QCECLevel, val mask: Int, val unmasked: Int, val masked: Int)

/** 32 组格式信息（4 个纠错等级 × 8 个掩码），预计算生成。 */
val QC_FORMAT_TABLE: Array<QCFormatEntry> = arrayOf(
    *(QCECLevel.entries.flatMap { ec ->
        (0 until 8).map { mask ->
            val data = (ec.value shl 3) or mask
            var v = data shl 10
            for (i in 4 downTo 0) {
                if (v and (1 shl (i + 10)) != 0) v = v xor (QC_FORMAT_BCH_POLY shl i)
            }
            val unmasked = (data shl 10) or v
            QCFormatEntry(ec, mask, unmasked, unmasked xor QC_FORMAT_MASK)
        }
    }.toTypedArray())
)

/** 解码后的格式信息：纠错等级、掩码编号与最小汉明距离。 */
data class QCFormatInfo(val ecLevel: QCECLevel, val mask: Int, val hammingDist: Int)

/**
 * 从两份 15 位格式信息副本中解码纠错等级与掩码；精确匹配直接返回，否则选取汉明距离 <= 3 的最近项。
 * @param bits1 第一份格式信息副本（15 位）。
 * @param bits2 第二份格式信息副本（15 位）。
 * @return 解码结果；汉明距离超过容错范围返回 null。
 */
fun qcDecodeFormatInformation(bits1: Int, bits2: Int): QCFormatInfo? {
    val b1 = bits1 and 0x7FFF
    val b2 = bits2 and 0x7FFF
    var bestDist = 16
    var best: QCFormatInfo? = null
    for (e in QC_FORMAT_TABLE) {
        if (b1 == e.masked || b2 == e.masked || b1 == e.unmasked || b2 == e.unmasked) {
            return QCFormatInfo(e.ecLevel, e.mask, 0)
        }
        val d = minOf(
            Integer.bitCount(b1 xor e.masked), Integer.bitCount(b2 xor e.masked),
            Integer.bitCount(b1 xor e.unmasked), Integer.bitCount(b2 xor e.unmasked)
        )
        if (d < bestDist) { bestDist = d; best = QCFormatInfo(e.ecLevel, e.mask, d) }
    }
    return best?.takeIf { bestDist <= 3 }
}

/**
 * 计算二值矩阵与 32 组格式信息的最小汉明距离，用于候选质量评估。
 * @param matrix 行优先的模块二值数组（true = 黑）。
 * @param dim 矩阵边长（模块数）。
 * @return 最小汉明距离；无法解码格式时返回 16。
 */
fun qcFormatHammingDistanceForMatrix(matrix: BooleanArray, dim: Int): Int =
    qcDecodeFormatInformation(
        qcReadFormatBits1(matrix, dim), qcReadFormatBits2(matrix, dim)
    )?.hammingDist ?: 16

/**
 * 从原始二值模块矩阵读取两处 15 位格式信息副本（均按 bit14..bit0 顺序）。
 * 在绘制功能图形之前调用，避免覆盖真实采样数据。
 * @param matrix 行优先的模块二值数组（true = 黑）。
 * @param dim 矩阵边长（模块数）。
 * @return Pair(第一份, 第二份)。
 */
fun qcReadFormatBits(matrix: BooleanArray, dim: Int): Pair<Int, Int> =
    Pair(qcReadFormatBits1(matrix, dim), qcReadFormatBits2(matrix, dim))

/** 读取第一份格式信息（围绕左上角定位图案，按 bit14..bit0 顺序）。 */
private fun qcReadFormatBits1(matrix: BooleanArray, dim: Int): Int {
    var bits = 0
    for (i in 14 downTo 9) bits = (bits shl 1) or if (matrix[(14 - i) * dim + 8]) 1 else 0
    bits = (bits shl 1) or if (matrix[7 * dim + 8]) 1 else 0
    bits = (bits shl 1) or if (matrix[8 * dim + 8]) 1 else 0
    bits = (bits shl 1) or if (matrix[8 * dim + 7]) 1 else 0
    for (i in 5 downTo 0) bits = (bits shl 1) or if (matrix[8 * dim + i]) 1 else 0
    return bits
}

/** 读取第二份格式信息（右上角与左下角，按 bit14..bit0 顺序）。 */
private fun qcReadFormatBits2(matrix: BooleanArray, dim: Int): Int {
    var bits = 0
    for (i in dim - 1 downTo dim - 7) bits = (bits shl 1) or if (matrix[i * dim + 8]) 1 else 0
    for (i in dim - 8 until dim) bits = (bits shl 1) or if (matrix[8 * dim + i]) 1 else 0
    return bits
}

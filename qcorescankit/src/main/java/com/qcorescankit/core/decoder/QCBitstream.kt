/*
 * QCBitstream.kt
 * QcoreScanKit-Kotlin
 *
 * QR 码位流读写：按 MSB 优先追加/读取任意位宽整数与字节，支持剩余位数查询与字节对齐。
 * 等价移植自 iOS Core/Decoder/QCBitstream.h。
 */
package com.qcorescankit.core.decoder

/**
 * 可增长位缓冲，按 MSB 优先写入（与 QR 码字位序一致）。
 * 写入位宽支持 0..32；越界读取返回 0 并记录失败状态。
 */
class QCBitWriter(initialCapacityBits: Int = 256) {
    private var bits = ByteArray((initialCapacityBits + 7) / 8)
    private var bitLength = 0

    /** 当前已写入的位数。 */
    val length: Int get() = bitLength

    /** 当前已写入的字节数（向上取整）。 */
    val byteLength: Int get() = (bitLength + 7) / 8

    /** 将容量扩展到至少 capacityBytes 字节。 */
    private fun ensureCapacity(capacityBytes: Int) {
        if (bits.size >= capacityBytes) return
        var newSize = bits.size.coerceAtLeast(1)
        while (newSize < capacityBytes) newSize *= 2
        bits = bits.copyOf(newSize)
    }

    /**
     * 按 MSB 优先追加 value 的低 numBits 位。
     * @param value 待写入的整数值。
     * @param numBits 写入位数，范围 0..32。
     */
    fun appendBits(value: Int, numBits: Int) {
        require(numBits in 0..32) { "numBits must be 0..32" }
        for (i in numBits - 1 downTo 0) {
            val bit = (value ushr i) and 1
            val byteIdx = bitLength ushr 3
            ensureCapacity(byteIdx + 1)
            if (bit != 0) bits[byteIdx] = (bits[byteIdx].toInt() or (0x80 ushr (bitLength and 7))).toByte()
            bitLength++
        }
    }

    /**
     * 追加一个完整字节（8 位）。
     * @param value 字节值。
     */
    fun appendByte(value: Int) = appendBits(value and 0xFF, 8)

    /**
     * 追加字节数组的全部内容。
     * @param data 字节数组。
     */
    fun appendBytes(data: ByteArray) = data.forEach { appendByte(it.toInt()) }

    /**
     * 按 MSB 优先读取指定位置的单个位。
     * @param index 位下标。
     * @return 0 或 1；越界返回 0。
     */
    fun bitAt(index: Int): Int =
        if (index < 0 || index >= bitLength) 0
        else (bits[index ushr 3].toInt() ushr (7 - (index and 7))) and 1

    /**
     * 按位追加另一个位缓冲的完整内容（支持非字节对齐的段拼接）。
     * @param other 源位缓冲。
     */
    fun appendFrom(other: QCBitWriter) {
        for (i in 0 until other.length) appendBits(other.bitAt(i), 1)
    }

    /** 补零至 8 位边界。 */
    fun alignToByte() {
        while (bitLength and 7 != 0) appendBits(0, 1)
    }

    /** 取出已写入的字节数组（长度向上取整到字节）。 */
    fun toByteArray(): ByteArray = bits.copyOf(byteLength)
}

/**
 * 只读位流，按 MSB 优先读取任意位宽整数与字节。
 * @param data 位流数据字节数组。
 * @param bitOffset 起始位偏移，默认 0。
 * @param bitLength 可读位数上限，默认全部位数。
 */
class QCBitReader(
    private val data: ByteArray,
    bitOffset: Int = 0,
    bitLength: Int = data.size * 8 - bitOffset
) {
    var position: Int = bitOffset
        private set
    private val endPosition: Int = minOf(data.size * 8, bitOffset + bitLength)

    /** 剩余可读位数。 */
    val remaining: Int get() = maxOf(0, endPosition - position)

    /** 是否已读完。 */
    val isEmpty: Boolean get() = remaining == 0

    /**
     * 读取 numBits 位并按 MSB 优先组成整数；剩余位数不足时返回 -1 且不推进位置。
     * @param numBits 读取位数，范围 0..32。
     * @return 读取的整数值，失败返回 -1。
     */
    fun readBits(numBits: Int): Int {
        if (numBits < 0 || numBits > 32 || remaining < numBits) return -1
        var value = 0
        for (i in 0 until numBits) {
            val byteIdx = position ushr 3
            val bit = (data[byteIdx].toInt() ushr (7 - (position and 7))) and 1
            value = (value shl 1) or bit
            position++
        }
        return value
    }

    /**
     * 读取一个字节；不足 8 位返回 -1。
     * @return 字节值 0..255 或 -1。
     */
    fun readByte(): Int = readBits(8)

    /** 跳过指定位数；不足时仅跳到末尾。 */
    fun skipBits(numBits: Int) {
        if (numBits <= 0) return
        position = minOf(endPosition, position + numBits)
    }

    /** 对齐到下一个字节边界。 */
    fun alignToByte() {
        val rem = position and 7
        if (rem != 0) skipBits(8 - rem)
    }
}

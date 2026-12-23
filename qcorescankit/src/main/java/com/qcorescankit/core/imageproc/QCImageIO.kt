/*
 * QCImageIO.kt
 * QcoreScanKit-Kotlin
 *
 * 纯 Kotlin 的 PNG 编解码（8 位灰度 / RGB / RGBA / 调色板，支持 5 种 PNG 行过滤器），
 * 用于在无 Android 依赖的 Core 层完成码图生成与图片解码闭环。
 * 对应 iOS Core/Public/QCQRCodec.h 的 PNG 输出与 ImageIO 读取能力。
 */
package com.qcorescankit.core.imageproc

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs

private fun writeIntBE(out: ByteArrayOutputStream, v: Int) {
    out.write((v ushr 24) and 0xFF)
    out.write((v ushr 16) and 0xFF)
    out.write((v ushr 8) and 0xFF)
    out.write(v and 0xFF)
}

private fun readIntBE(data: ByteArray, off: Int): Int =
    ((data[off].toInt() and 0xFF) shl 24) or ((data[off + 1].toInt() and 0xFF) shl 16) or
        ((data[off + 2].toInt() and 0xFF) shl 8) or (data[off + 3].toInt() and 0xFF)

private fun writeChunk(out: ByteArrayOutputStream, type: String, payload: ByteArray) {
    writeIntBE(out, payload.size)
    val bytes = type.toByteArray(Charsets.US_ASCII)
    out.write(bytes)
    out.write(payload)
    val crc = CRC32()
    crc.update(bytes)
    crc.update(payload)
    writeIntBE(out, crc.value.toInt())
}

/**
 * 将灰度图编码为 PNG 数据（8 位灰度，colorType 0）。
 * @param gray 灰度图像。
 * @param scale 整数倍率最近邻放大倍数，<= 1 时原尺寸输出。
 * @return PNG 文件字节数组；空图返回空数组。
 */
fun qcEncodePNG(gray: QCGrayImage, scale: Int = 1): ByteArray {
    if (gray.isEmpty) return ByteArray(0)
    val s = scale.coerceAtLeast(1)
    val w = gray.width * s
    val h = gray.height * s
    val raw = ByteArray(h * (w + 1))
    for (y in 0 until h) {
        val sy = y / s
        val rowOff = y * (w + 1)
        raw[rowOff] = 0 // PNG filter type 0 (None)
        for (x in 0 until w) {
            raw[rowOff + 1 + x] = gray.pix[sy * gray.width + x / s]
        }
    }
    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
    deflater.setInput(raw)
    deflater.finish()
    val buf = ByteArrayOutputStream()
    val tmp = ByteArray(8192)
    while (!deflater.finished()) {
        val n = deflater.deflate(tmp)
        if (n > 0) buf.write(tmp, 0, n)
    }
    deflater.end()
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    val ihdr = ByteArray(13)
    ihdr[0] = (w ushr 24).toByte(); ihdr[1] = (w ushr 16).toByte()
    ihdr[2] = (w ushr 8).toByte(); ihdr[3] = w.toByte()
    ihdr[4] = (h ushr 24).toByte(); ihdr[5] = (h ushr 16).toByte()
    ihdr[6] = (h ushr 8).toByte(); ihdr[7] = h.toByte()
    ihdr[8] = 8   // bit depth
    ihdr[9] = 0   // color type: grayscale
    ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0
    writeChunk(out, "IHDR", ihdr)
    writeChunk(out, "IDAT", buf.toByteArray())
    writeChunk(out, "IEND", ByteArray(0))
    return out.toByteArray()
}

/** Paeth 预测器（PNG 过滤器 4）。 */
private fun paeth(a: Int, b: Int, c: Int): Int {
    val p = a + b - c
    val pa = abs(p - a)
    val pb = abs(p - b)
    val pc = abs(p - c)
    return when {
        pa <= pb && pa <= pc -> a
        pb <= pc -> b
        else -> c
    }
}

/**
 * 解码 PNG 图片数据为灰度图（按亮度投影）。
 * 支持 8 位灰度（0）、RGB（2）、RGBA（6）、调色板（3）及 None/Sub/Up/Average/Paeth 行过滤器；
 * 不支持的颜色类型或截断数据返回空图。
 * @param data PNG 文件字节数组。
 * @return 灰度图；失败返回空图。
 */
fun qcDecodePNG(data: ByteArray): QCGrayImage {
    val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    if (data.size < 33 || !data.copyOfRange(0, 8).contentEquals(sig)) return QCGrayImage()
    var pos = 8
    var width = 0; var height = 0
    var bitDepth = 0; var colorType = 0
    var interlace = 0
    val idat = ByteArrayOutputStream()
    var palette: ByteArray? = null
    while (pos + 12 <= data.size) {
        val len = readIntBE(data, pos)
        val type = String(data, pos + 4, 4, Charsets.US_ASCII)
        val payloadOff = pos + 8
        if (payloadOff + len + 4 > data.size) return QCGrayImage()
        when (type) {
            "IHDR" -> {
                if (len < 13) return QCGrayImage()
                width = readIntBE(data, payloadOff)
                height = readIntBE(data, payloadOff + 4)
                bitDepth = data[payloadOff + 8].toInt() and 0xFF
                colorType = data[payloadOff + 9].toInt() and 0xFF
                interlace = data[payloadOff + 12].toInt() and 0xFF
            }
            "PLTE" -> palette = data.copyOfRange(payloadOff, payloadOff + len)
            "IDAT" -> idat.write(data, payloadOff, len)
            "IEND" -> break
        }
        pos = payloadOff + len + 4
    }
    if (width <= 0 || height <= 0 || bitDepth != 8 || interlace != 0) return QCGrayImage()
    val channels = when (colorType) {
        0 -> 1; 2 -> 3; 4 -> 2; 6 -> 4; 3 -> 1
        else -> return QCGrayImage()
    }
    val bpp = channels
    val stride = width * bpp
    val inflater = Inflater()
    inflater.setInput(idat.toByteArray())
    val inflated = ByteArrayOutputStream()
    val tmp = ByteArray(8192)
    try {
        while (!inflater.finished()) {
            val n = inflater.inflate(tmp)
            if (n <= 0) break
            inflated.write(tmp, 0, n)
        }
    } catch (_: Exception) {
        return QCGrayImage()
    } finally {
        inflater.end()
    }
    val raw = inflated.toByteArray()
    if (raw.size < height * (stride + 1)) return QCGrayImage()

    val out = QCGrayImage(width, height)
    val prev = ByteArray(stride)
    val cur = ByteArray(stride)
    for (y in 0 until height) {
        val rowOff = y * (stride + 1)
        val filter = raw[rowOff].toInt() and 0xFF
        System.arraycopy(raw, rowOff + 1, cur, 0, stride)
        for (i in 0 until stride) {
            // 必须屏蔽为无符号 0..255，否则 Kotlin Byte 的符号扩展会污染行过滤重建
            val a = if (i >= bpp) cur[i - bpp].toInt() and 0xFF else 0
            val b = prev[i].toInt() and 0xFF
            val c = if (i >= bpp) prev[i - bpp].toInt() and 0xFF else 0
            when (filter) {
                1 -> cur[i] = (cur[i].toInt() + a).toByte()
                2 -> cur[i] = (cur[i].toInt() + b).toByte()
                3 -> cur[i] = (cur[i].toInt() + ((a + b) ushr 1)).toByte()
                4 -> cur[i] = (cur[i].toInt() + paeth(a, b, c)).toByte()
            }
        }
        for (x in 0 until width) {
            val off = x * bpp
            val luma = when (colorType) {
                0 -> cur[off].toInt() and 0xFF
                4 -> cur[off].toInt() and 0xFF
                2 -> ((19595 * (cur[off].toInt() and 0xFF) + 38470 * (cur[off + 1].toInt() and 0xFF) +
                    7471 * (cur[off + 2].toInt() and 0xFF) + 32768) shr 16)
                6 -> ((19595 * (cur[off].toInt() and 0xFF) + 38470 * (cur[off + 1].toInt() and 0xFF) +
                    7471 * (cur[off + 2].toInt() and 0xFF) + 32768) shr 16)
                3 -> {
                    val pal = palette
                    val idx = cur[off].toInt() and 0xFF
                    if (pal != null && idx * 3 + 2 < pal.size)
                        (19595 * (pal[idx * 3].toInt() and 0xFF) + 38470 * (pal[idx * 3 + 1].toInt() and 0xFF) +
                            7471 * (pal[idx * 3 + 2].toInt() and 0xFF) + 32768) shr 16
                    else 255
                }
                else -> 255
            }
            out.pix[y * width + x] = luma.coerceIn(0, 255).toByte()
        }
        System.arraycopy(cur, 0, prev, 0, stride)
    }
    return out
}

/**
 * 将 RGBA 图像编码为 PNG 数据（8 位 RGBA，colorType 6，行过滤器 None）。
 * 与 iOS CGImageDestination 的 PNG 输出等价，供隐藏式水印载体图写出使用。
 * @param rgba RGBA 图像。
 * @return PNG 文件字节数组；空图返回空数组。
 */
fun qcEncodeRGBAPNG(rgba: QCRGBAImage): ByteArray {
    if (rgba.isEmpty) return ByteArray(0)
    val w = rgba.width
    val h = rgba.height
    val stride = w * 4
    val raw = ByteArray(h * (stride + 1))
    for (y in 0 until h) {
        val rowOff = y * (stride + 1)
        raw[rowOff] = 0
        System.arraycopy(rgba.pix, y * stride, raw, rowOff + 1, stride)
    }
    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
    deflater.setInput(raw)
    deflater.finish()
    val buf = ByteArrayOutputStream()
    val tmp = ByteArray(8192)
    while (!deflater.finished()) {
        val n = deflater.deflate(tmp)
        if (n > 0) buf.write(tmp, 0, n)
    }
    deflater.end()
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    val ihdr = ByteArray(13)
    ihdr[0] = (w ushr 24).toByte(); ihdr[1] = (w ushr 16).toByte()
    ihdr[2] = (w ushr 8).toByte(); ihdr[3] = w.toByte()
    ihdr[4] = (h ushr 24).toByte(); ihdr[5] = (h ushr 16).toByte()
    ihdr[6] = (h ushr 8).toByte(); ihdr[7] = h.toByte()
    ihdr[8] = 8   // bit depth
    ihdr[9] = 6   // color type: RGBA
    ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0
    writeChunk(out, "IHDR", ihdr)
    writeChunk(out, "IDAT", buf.toByteArray())
    writeChunk(out, "IEND", ByteArray(0))
    return out.toByteArray()
}

/**
 * 解码 PNG 图片数据为不透明 RGBA8 图像：透明区域按白底合成（与 iOS QCWatermarkCopyRGBAPixels 一致）。
 * 支持 8 位灰度（0）、RGB（2）、灰度+Alpha（4）、RGBA（6）、调色板（3）与 5 种行过滤器。
 * @param data PNG 文件字节数组。
 * @return RGBA 图像；数据非法或不支持时返回空图。
 */
fun qcDecodeRGBAPNG(data: ByteArray): QCRGBAImage {
    val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    if (data.size < 33 || !data.copyOfRange(0, 8).contentEquals(sig)) return QCRGBAImage()
    var pos = 8
    var width = 0; var height = 0
    var bitDepth = 0; var colorType = 0; var interlace = 0
    val idat = ByteArrayOutputStream()
    var palette: ByteArray? = null
    while (pos + 12 <= data.size) {
        val len = readIntBE(data, pos)
        val type = String(data, pos + 4, 4, Charsets.US_ASCII)
        val payloadOff = pos + 8
        if (payloadOff + len + 4 > data.size) return QCRGBAImage()
        when (type) {
            "IHDR" -> {
                if (len < 13) return QCRGBAImage()
                width = readIntBE(data, payloadOff)
                height = readIntBE(data, payloadOff + 4)
                bitDepth = data[payloadOff + 8].toInt() and 0xFF
                colorType = data[payloadOff + 9].toInt() and 0xFF
                interlace = data[payloadOff + 12].toInt() and 0xFF
            }
            "PLTE" -> palette = data.copyOfRange(payloadOff, payloadOff + len)
            "IDAT" -> idat.write(data, payloadOff, len)
            "IEND" -> break
        }
        pos = payloadOff + len + 4
    }
    if (width <= 0 || height <= 0 || bitDepth != 8 || interlace != 0) return QCRGBAImage()
    val channels = when (colorType) {
        0 -> 1; 2 -> 3; 4 -> 2; 6 -> 4; 3 -> 1
        else -> return QCRGBAImage()
    }
    val bpp = channels
    val stride = width * bpp
    val inflater = Inflater()
    inflater.setInput(idat.toByteArray())
    val inflated = ByteArrayOutputStream()
    val tmp = ByteArray(8192)
    try {
        while (!inflater.finished()) {
            val n = inflater.inflate(tmp)
            if (n <= 0) break
            inflated.write(tmp, 0, n)
        }
    } catch (_: Exception) {
        return QCRGBAImage()
    } finally {
        inflater.end()
    }
    val raw = inflated.toByteArray()
    if (raw.size < height * (stride + 1)) return QCRGBAImage()
    val out = QCRGBAImage(width, height)
    val prev = ByteArray(stride)
    val cur = ByteArray(stride)
    for (y in 0 until height) {
        val rowOff = y * (stride + 1)
        val filter = raw[rowOff].toInt() and 0xFF
        System.arraycopy(raw, rowOff + 1, cur, 0, stride)
        for (i in 0 until stride) {
            val a = if (i >= bpp) cur[i - bpp].toInt() and 0xFF else 0
            val b = prev[i].toInt() and 0xFF
            val c = if (i >= bpp) prev[i - bpp].toInt() and 0xFF else 0
            when (filter) {
                1 -> cur[i] = (cur[i].toInt() + a).toByte()
                2 -> cur[i] = (cur[i].toInt() + b).toByte()
                3 -> cur[i] = (cur[i].toInt() + ((a + b) ushr 1)).toByte()
                4 -> cur[i] = (cur[i].toInt() + paeth(a, b, c)).toByte()
            }
        }
        for (x in 0 until width) {
            val off = x * bpp
            val u8 = { k: Int -> cur[off + k].toInt() and 0xFF }
            var r = 255; var g = 255; var b = 255; var a = 255
            when (colorType) {
                0 -> { r = u8(0); g = r; b = r }
                2 -> { r = u8(0); g = u8(1); b = u8(2) }
                4 -> { r = u8(0); g = r; b = r; a = u8(1) }
                6 -> { r = u8(0); g = u8(1); b = u8(2); a = u8(3) }
                3 -> {
                    val pal = palette
                    val idx = u8(0)
                    if (pal != null && idx * 3 + 2 < pal.size) {
                        r = pal[idx * 3].toInt() and 0xFF
                        g = pal[idx * 3 + 1].toInt() and 0xFF
                        b = pal[idx * 3 + 2].toInt() and 0xFF
                    }
                }
            }
            if (a < 255) {
                val inv = 255 - a
                r = (r * a + 255 * inv + 127) / 255
                g = (g * a + 255 * inv + 127) / 255
                b = (b * a + 255 * inv + 127) / 255
            }
            val dst = (y * width + x) * 4
            out.pix[dst] = r.toByte()
            out.pix[dst + 1] = g.toByte()
            out.pix[dst + 2] = b.toByte()
            out.pix[dst + 3] = 255.toByte()
        }
        System.arraycopy(cur, 0, prev, 0, stride)
    }
    return out
}

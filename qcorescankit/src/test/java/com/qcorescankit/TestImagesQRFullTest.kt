/*
 * TestImagesQRFullTest.kt
 * QcoreScanKit-Kotlin
 *
 * 使用仓库根目录 TestImages/manifest.json 对全部二维码测试图执行全量回归。
 * 覆盖基础编解码、方向与极性、几何变形、遮挡污损、反光、模糊、多码、
 * 远距离小码、JPEG/EXIF、pureBarcode 与负样本；按清单推荐档位逐图校验。
 */
package com.qcorescankit

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.detector.QCDetectorEffort
import com.qcorescankit.core.detector.QCDetectorOptions
import com.qcorescankit.core.imageproc.QCChannelMode
import com.qcorescankit.core.imageproc.QCGrayImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.ByteArrayInputStream
import java.io.File

/**
 * TestImages 二维码清单条目。
 * @param file 图片文件名。
 * @param expected 期望解码文本列表。
 * @param recommendedEfforts 清单推荐档位（逗号分隔）。
 * @param pureBarcode 是否纯条码（无静区）模式。
 * @param expectNoDecode 是否为负样本（不得识别出二维码）。
 */
data class QRManifestItem(
    val file: String = "",
    val expected: List<String> = emptyList(),
    val recommended_efforts: String = "",
    val pure_barcode: Boolean = false,
    val expect_no_decode: Boolean = false
) {
    override fun toString(): String = file
}

/** TestImages 全部二维码图片参数化回归测试。 */
@RunWith(Parameterized::class)
class TestImagesQRFullTest(private val item: QRManifestItem) {

    @Test
    fun decodeMatchesManifest() {
        val root = findProjectRoot()
        val imageFile = File(root, "TestImages/${item.file}")
        assumeTrue("测试图片不存在：${imageFile.absolutePath}", imageFile.exists())

        val efforts = item.recommended_efforts.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { QCDetectorEffort.valueOf(it.uppercase()) }
        assertTrue("${item.file} 缺少推荐档位", efforts.isNotEmpty())

        val failures = mutableListOf<String>()
        for (effort in efforts) {
            val options = QCDetectorOptions(
                multi = true,
                pureBarcode = item.pure_barcode,
                effort = effort,
                timeBudgetMs = 10000.0
            )
            val decoded = decodeImage(imageFile, options)
                .filter { it.decoded }
                .map { it.text }
            if (item.expect_no_decode) {
                if (decoded.isNotEmpty()) {
                    failures += "${effort.name} 负样本误识别：$decoded"
                }
            } else {
                val expectedSet = item.expected.toSet()
                val actualSet = decoded.toSet()
                if (actualSet != expectedSet) {
                    failures += "${effort.name} 期望=$expectedSet 实际=$actualSet"
                }
            }
        }
        assertTrue("${item.file} 校验失败：\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    companion object {
        /** 从当前工作目录向上查找包含 TestImages/manifest.json 的工程根目录。 */
        private fun findProjectRoot(): File {
            var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
            while (dir != null) {
                if (File(dir, "TestImages/manifest.json").isFile) return dir
                dir = dir.parentFile
            }
            return File(".").absoluteFile
        }

        /** 读取二维码测试清单，生成参数化测试数据。 */
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun data(): Collection<Array<Any>> {
            val manifest = File(findProjectRoot(), "TestImages/manifest.json")
            assumeTrue("未找到 TestImages/manifest.json", manifest.isFile)
            val type = object : TypeToken<List<QRManifestItem>>() {}.type
            val items: List<QRManifestItem> = Gson().fromJson(manifest.readText(), type)
            return items.map { arrayOf<Any>(it) }
        }

        /** 解码单张图片；PNG 走公开数据 API，JPEG 经 JDK 解码与 EXIF 方向校正后转灰度。 */
        private fun decodeImage(file: File, options: QCDetectorOptions) =
            if (file.name.endsWith(".png", ignoreCase = true)) {
                QCQR.decodeAllData(file.readBytes(), options)
            } else {
                QCQR.decodeAllGray(loadGrayFromJpeg(file), options)
            }

        /**
         * 使用 JDK ImageIO 载入 JPEG，按 EXIF Orientation 摆正后转为亮度灰度图。
         * Android 单元测试编译类路径不暴露 java.desktop，因此通过反射调用 ImageIO，
         * 运行时仍由完整 JDK 执行图片解码。
         */
        private fun loadGrayFromJpeg(file: File): QCGrayImage {
            val bytes = file.readBytes()
            val imageIO = Class.forName("javax.imageio.ImageIO")
            val read = imageIO.getMethod("read", java.io.InputStream::class.java)
            val image = read.invoke(null, ByteArrayInputStream(bytes)) ?: return QCGrayImage()
            val width = image.javaClass.getMethod("getWidth").invoke(image) as Int
            val height = image.javaClass.getMethod("getHeight").invoke(image) as Int
            val getRgb = image.javaClass.getMethod(
                "getRGB",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                IntArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
            )
            val src = getRgb.invoke(image, 0, 0, width, height, null, 0, width) as IntArray
            val oriented = applyExifOrientation(src, width, height, readExifOrientation(bytes))
            return QCGrayImage.fromArgb(oriented.argb, oriented.width, oriented.height, QCChannelMode.LUMA)
        }

        /** 读取 JPEG EXIF Orientation（Tag 0x0112）；不存在或解析失败返回 1。 */
        private fun readExifOrientation(data: ByteArray): Int {
            var pos = 2
            while (pos + 4 <= data.size) {
                if ((data[pos].toInt() and 0xFF) != 0xFF) break
                val marker = data[pos + 1].toInt() and 0xFF
                if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
                    pos += 2
                    continue
                }
                if (marker == 0xD9 || marker == 0xDA) break
                val len = ((data[pos + 2].toInt() and 0xFF) shl 8) or (data[pos + 3].toInt() and 0xFF)
                if (len < 2 || pos + 2 + len > data.size) break
                if (marker == 0xE1 && len >= 8 &&
                    String(data, pos + 4, 4, Charsets.ISO_8859_1) == "Exif"
                ) {
                    val tiff = pos + 10
                    if (tiff + 8 > data.size) break
                    val little = (data[tiff].toInt() and 0xFF) == 0x49
                    fun u16(off: Int): Int =
                        if (little) (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)
                        else ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
                    fun u32(off: Int): Int =
                        if (little) (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8) or
                            ((data[off + 2].toInt() and 0xFF) shl 16) or ((data[off + 3].toInt() and 0xFF) shl 24)
                        else ((data[off].toInt() and 0xFF) shl 24) or ((data[off + 1].toInt() and 0xFF) shl 16) or
                            ((data[off + 2].toInt() and 0xFF) shl 8) or (data[off + 3].toInt() and 0xFF)
                    val ifd = tiff + u32(tiff + 4)
                    if (ifd < tiff || ifd + 2 > data.size) break
                    val count = u16(ifd)
                    for (i in 0 until count) {
                        val entry = ifd + 2 + i * 12
                        if (entry + 12 > data.size) break
                        if (u16(entry) == 0x0112) return u16(entry + 8)
                    }
                }
                pos += 2 + len
            }
            return 1
        }

        private data class OrientedArgb(val width: Int, val height: Int, val argb: IntArray)

        /** 按 EXIF Orientation 旋转 / 镜像 ARGB 像素，返回显示方向像素。 */
        private fun applyExifOrientation(src: IntArray, w: Int, h: Int, orientation: Int): OrientedArgb {
            if (orientation == 1) return OrientedArgb(w, h, src)
            val dstW = if (orientation in 5..8) h else w
            val dstH = if (orientation in 5..8) w else h
            val dst = IntArray(dstW * dstH)
            for (y in 0 until h) for (x in 0 until w) {
                val nx: Int
                val ny: Int
                when (orientation) {
                    2 -> { nx = w - 1 - x; ny = y }
                    3 -> { nx = w - 1 - x; ny = h - 1 - y }
                    4 -> { nx = x; ny = h - 1 - y }
                    5 -> { nx = y; ny = x }
                    6 -> { nx = h - 1 - y; ny = x }
                    7 -> { nx = h - 1 - y; ny = w - 1 - x }
                    8 -> { nx = y; ny = w - 1 - x }
                    else -> { nx = x; ny = y }
                }
                if (nx in 0 until dstW && ny in 0 until dstH) dst[ny * dstW + nx] = src[y * w + x]
            }
            return OrientedArgb(dstW, dstH, dst)
        }
    }
}
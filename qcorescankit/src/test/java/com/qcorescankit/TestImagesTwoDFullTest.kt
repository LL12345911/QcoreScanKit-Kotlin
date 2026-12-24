package com.qcorescankit

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.qcorescankit.twod.QC2D
import com.qcorescankit.twod.QC2DBarcodeType
import com.qcorescankit.twod.QC2DOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * TestImages/TwoD 全量矩阵码回归测试。
 * 直接读取 TwoD/manifest.json，覆盖 PDF417、Data Matrix、Aztec、旋转与空白负样本。
 */
@RunWith(Parameterized::class)
class TestImagesTwoDFullTest(private val item: TwoDManifestItem) {

    /** 读取 TwoD/manifest.json 的矩阵码用例。 */
    data class TwoDManifestItem(
        val category: String = "",
        val expect_no_decode: Boolean = false,
        val expected: List<String> = emptyList(),
        val expected_type: String = "",
        val file: String,
        val multi: Boolean = false,
        val notes: String = "",
        val scenario: String = "",
        val symbology: String = ""
    ) {
        override fun toString(): String = "$file ($scenario)"
    }

    @Test
    fun decodeMatchesManifest() {
        val file = File(TwoDImages.root, item.file)
        assertTrue("缺少测试图片: ${file.path}", file.isFile)
        val opts = QC2DOptions(multi = item.multi)
        val results = try {
            QC2D.decodeAllData(file.readBytes(), opts)
        } catch (e: Exception) {
            if (item.expect_no_decode) emptyList() else throw AssertionError("${item.file}: 解码异常 ${e.message}", e)
        }.filter { it.decoded }

        if (item.expect_no_decode) {
            assertTrue("${item.file}: 负样本不应解码出结果，实际=$results", results.isEmpty())
            return
        }

        val actualTexts = results.map { it.text }
        assertEquals(
            "${item.file}: 识别文本不一致，actual=$actualTexts，notes=${item.notes}",
            item.expected.toSet(),
            actualTexts.toSet()
        )
        if (item.multi) {
            assertEquals("${item.file}: multi=true 结果数量应为 ${item.expected.size}", item.expected.size, actualTexts.size)
        }
        val expectedType = item.expected_type.orEmpty()
        if (expectedType.isNotEmpty()) {
            val expectedSymbology = when (expectedType) {
                "PDF417" -> QC2DBarcodeType.PDF417
                "DataMatrix" -> QC2DBarcodeType.DATA_MATRIX
                "Aztec" -> QC2DBarcodeType.AZTEC
                else -> QC2DBarcodeType.UNKNOWN
            }
            assertTrue(
                "${item.file}: 期望码制 $expectedType，实际=${results.map { it.symbology.label }}",
                results.isNotEmpty() && results.all { it.symbology == expectedSymbology }
            )
        }
    }

    companion object {
        private object TwoDImages {
            val root: File by lazy {
                var dir: File? = File("").absoluteFile
                while (dir != null) {
                    val candidate = File(dir, "TestImages/TwoD")
                    if (File(candidate, "manifest.json").isFile) return@lazy candidate
                    dir = dir.parentFile
                }
                error("未能定位 TestImages/TwoD/manifest.json")
            }
            val manifestFile: File get() = File(root, "manifest.json")
        }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun data(): Collection<Array<Any>> {
            val type = object : TypeToken<List<TwoDManifestItem>>() {}.type
            val items: List<TwoDManifestItem> = Gson().fromJson(TwoDImages.manifestFile.readText(), type)
            return items.map { arrayOf<Any>(it) }
        }
    }
}
package com.qcorescankit

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.qcorescankit.oned.QC1D
import com.qcorescankit.oned.QC1DOptions
import com.qcorescankit.oned.qc1DClassifyBookCode
import com.qcorescankit.oned.qc1DISSNFromEAN13
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * TestImages/OneD 全量一维码回归测试。
 * 直接读取 OneD/manifest.json，覆盖基础码制、旋转模糊、低对比度、多码、图书附加码与负样本。
 */
@RunWith(Parameterized::class)
class TestImagesOneDFullTest(private val item: OneDManifestItem) {

    /** 读取 OneD/manifest.json 的一维码用例。 */
    data class OneDManifestItem(
        val category: String = "",
        val expect_no_decode: Boolean = false,
        val expected: List<String> = emptyList(),
        val expected_addon: String? = null,
        val expected_book_kind: String? = null,
        val expected_issn: String? = null,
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
        val file = File(OneDImages.root, item.file)
        assertTrue("缺少测试图片: ${file.path}", file.isFile)
        val opts = QC1DOptions(multi = item.multi)
        val results = try {
            QC1D.decodeAllData(file.readBytes(), opts)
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

        val expectedAddon = item.expected_addon
        if (expectedAddon != null) {
            assertTrue(
                "${item.file}: 未解析到附加码 $expectedAddon，实际=${results.map { it.addonText }}",
                results.any { it.addonText == expectedAddon }
            )
        }
        val expectedBookKind = item.expected_book_kind
        if (expectedBookKind != null) {
            val actualKind = qc1DClassifyBookCode(item.expected.firstOrNull()).name
            assertEquals("${item.file}: 图书码分类不一致", expectedBookKind, actualKind)
        }
        val expectedIssn = item.expected_issn
        if (expectedIssn != null) {
            val actualIssn = qc1DISSNFromEAN13(item.expected.firstOrNull())
            assertEquals("${item.file}: ISSN 还原不一致", expectedIssn, actualIssn)
        }
    }

    companion object {
        private object OneDImages {
            val root: File by lazy {
                var dir: File? = File("").absoluteFile
                while (dir != null) {
                    val candidate = File(dir, "TestImages/OneD")
                    if (File(candidate, "manifest.json").isFile) return@lazy candidate
                    dir = dir.parentFile
                }
                error("未能定位 TestImages/OneD/manifest.json")
            }
            val manifestFile: File get() = File(root, "manifest.json")
        }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun data(): Collection<Array<Any>> {
            val type = object : TypeToken<List<OneDManifestItem>>() {}.type
            val items: List<OneDManifestItem> = Gson().fromJson(OneDImages.manifestFile.readText(), type)
            return items.map { arrayOf<Any>(it) }
        }
    }
}
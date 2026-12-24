package com.qcorescankit

import com.qcorescankit.maxicode.QCMaxiCode
import com.qcorescankit.watermark.QCWatermark
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * TestImages 根目录下无 manifest 的 MaxiCode 与水印样本测试。
 * 仅校验可成功解码/提取并返回非空文本，作为回归基线。
 */
@RunWith(Parameterized::class)
class TestImagesExtraAssetsTest(private val fileName: String, private val kind: String) {

    @Test
    fun decodeExtraAsset() {
        val file = File(findRoot(), fileName)
        assertTrue("缺少测试图片: ${file.path}", file.isFile)
        val data = file.readBytes()
        when (kind) {
            "maxicode" -> {
                val result = QCMaxiCode.decodeData(data)
                assertTrue("$fileName: MaxiCode 解码文本为空", result.decoded && result.text.isNotEmpty())
            }
            "watermark" -> {
                val result = QCWatermark.extractData(data)
                assertTrue("$fileName: 水印结果无效", result.valid && result.text.isNotEmpty())
            }
            else -> error("未知类型: $kind")
        }
    }

    private fun findRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "TestImages/manifest.json").isFile) return File(dir, "TestImages")
            dir = dir.parentFile
        }
        error("未能定位 TestImages 目录")
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun data(): Collection<Array<Any>> = listOf(
            arrayOf("maxicode_mode2.png", "maxicode"),
            arrayOf("maxicode_mode3.png", "maxicode"),
            arrayOf("maxicode_mode4.png", "maxicode"),
            arrayOf("maxicode_mode4_rotated180.png", "maxicode"),
            arrayOf("maxicode_mode5.png", "maxicode"),
            arrayOf("watermark_carrier.png", "watermark")
        )
    }
}
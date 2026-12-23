/*
 * QCCodecRoundTripTest.kt
 * QcoreScanKit-Kotlin
 *
 * 纯 JVM 编解码回归测试：覆盖 QR / 一维码 / Data Matrix / MaxiCode / 隐藏水印的生成后回读，
 * 以及扫描公共工具类与默认参数。测试不依赖 Android 运行时，可直接在 JVM 单元测试中执行。
 */
package com.qcorescankit

import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.api.QCQRGenerateOptions
import com.qcorescankit.core.decoder.QCECLevel
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.core.imageproc.qcDecodePNG
import com.qcorescankit.maxicode.QCMaxiCode
import com.qcorescankit.maxicode.QCMaxiCodeGenerateOptions
import com.qcorescankit.oned.QC1D
import com.qcorescankit.oned.QC1DBarcodeType
import com.qcorescankit.oned.QC1DGenerateOptions
import com.qcorescankit.scanner.QCFloatRect
import com.qcorescankit.scanner.QCIntRect
import com.qcorescankit.scanner.qcClampNormalizedRect
import com.qcorescankit.scanner.qcCropGrayToRect
import com.qcorescankit.scanner.qcExpandNormalizedRect
import com.qcorescankit.scanner.qcFrameSignature
import com.qcorescankit.scanner.qcRectIoU
import com.qcorescankit.scanner.qcRotateGray90
import com.qcorescankit.scanner.qcSignatureDistance
import com.qcorescankit.twod.QC2D
import com.qcorescankit.twod.QC2DBarcodeType
import com.qcorescankit.twod.QC2DGenerateOptions
import com.qcorescankit.watermark.QCWatermark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 编解码往返与扫描工具测试。 */
class QCCodecRoundTripTest {

    /** QR：生成 PNG → PNG 解码为灰度 → 识别文本与输入一致。 */
    @Test
    fun qrGenerateAndDecodeRoundTrip() {
        val payload = "https://example.com/qcore-scankit-demo"
        val png = QCQR.generatePNGData(payload, QCQRGenerateOptions(pixelSize = 600, errorCorrectionLevel = QCECLevel.M))
        assertTrue(png.isNotEmpty())
        val gray = qcDecodePNG(png)
        assertFalse(gray.isEmpty)
        val result = QCQR.decodeGray(gray)
        assertEquals(payload, result.text)
    }

    /** 一维码：六类码制生成后均可被一维码模块识别。 */
    @Test
    fun oneDGenerateAndDecodeRoundTrip() {
        val cases = listOf(
            QC1DBarcodeType.EAN13 to "690123456789",
            QC1DBarcodeType.UPCA to "03600029145",
            QC1DBarcodeType.CODE128 to "Hello-128!",
            QC1DBarcodeType.CODE39 to "CODE39-123",
            QC1DBarcodeType.ITF to "123456",
            QC1DBarcodeType.CODABAR to "12345-67"
        )
        for ((type, payload) in cases) {
            val png = QC1D.generatePNGData(payload, type, QC1DGenerateOptions())
            val gray = qcDecodePNG(png)
            val result = QC1D.decodeGray(gray)
            assertTrue("${type.label} 应识别出文本", result.text.isNotEmpty())
            assertTrue(
                "${type.label} 识别文本应包含输入：${result.text}",
                result.text == payload || result.text.startsWith(payload) || result.text.contains(payload) || payload.contains(result.text)
            )
        }
    }

    /** 矩阵二维码：内置 Data Matrix 编解码闭环。 */
    @Test
    fun dataMatrixGenerateAndDecodeRoundTrip() {
        val payload = "HELLO-DATA-MATRIX"
        val png = QC2D.generatePNGData(payload, QC2DBarcodeType.DATA_MATRIX, QC2DGenerateOptions())
        val gray = qcDecodePNG(png)
        val result = QC2D.decodeGray(gray)
        assertEquals(payload, result.text)
    }

    /** MaxiCode：Mode 4 生成后可被解码器识别。 */
    @Test
    fun maxiCodeGenerateAndDecodeRoundTrip() {
        val payload = "HELLO-MAXICODE-2026"
        val png = QCMaxiCode.generatePNGData(payload, QCMaxiCodeGenerateOptions.defaultOptions())
        val gray = qcDecodePNG(png)
        val result = QCMaxiCode.decodeGray(gray)
        assertTrue(result.text.isNotEmpty())
        assertTrue(result.text.contains(payload) || payload.contains(result.text))
    }

    /** 隐藏水印：生成 600×600 载体 PNG 后提取文本一致。 */
    @Test
    fun watermarkGenerateAndExtractRoundTrip() {
        val payload = "bridge-inspect-2026"
        val png = QCWatermark.generatePNGData(payload, 0, 0)
        assertTrue(png.isNotEmpty())
        val result = QCWatermark.extractData(png)
        assertEquals(payload, result.text)
        assertTrue(result.valid)
    }

    /** 扫描工具：IoU / 裁剪 / 归一化矩形 / 旋转 / 签名距离。 */
    @Test
    fun scannerFrameUtilsBehavior() {
        val a = QCFloatRect(0.0, 0.0, 1.0, 1.0)
        val b = QCFloatRect(0.5, 0.5, 1.0, 1.0)
        val iou = qcRectIoU(a, b)
        assertTrue("IoU 应约为 0.142857，实际 $iou", kotlin.math.abs(iou - 1.0 / 7.0) < 1e-6)

        val clamped = qcClampNormalizedRect(QCFloatRect(-0.2, 0.2, 1.4, 0.8))
        assertEquals(0.0, clamped.x, 1e-9)
        assertEquals(1.0, clamped.maxX, 1e-9)

        val expanded = qcExpandNormalizedRect(QCFloatRect(0.2, 0.2, 0.6, 0.6), 0.1)
        assertEquals(0.1, expanded.x, 1e-9)
        assertEquals(0.9, expanded.maxX, 1e-9)

        val gray = QCGrayImage(4, 4)
        for (i in gray.pix.indices) gray.pix[i] = (i * 7 % 256).toByte()
        val rotated = qcRotateGray90(gray, 4)
        assertEquals(gray.width, rotated.width)
        assertEquals(gray.height, rotated.height)
        assertEquals(0.0, qcSignatureDistance(
            qcFrameSignature(gray),
            qcFrameSignature(gray)
        ), 0.0)

        val cropped = qcCropGrayToRect(gray, QCIntRect(1, 1, 3, 3))
        assertEquals(2, cropped.width)
        assertEquals(2, cropped.height)
        assertNotNull(cropped)
    }
}
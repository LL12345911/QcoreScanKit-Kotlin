/*
 * QCMixedScanResult.kt
 * QcoreScanKit-Kotlin
 *
 * 混合扫码统一结果模型与码类枚举：把 QR / 一维码 / 矩阵二维码 / MaxiCode / 隐藏水印结果
 * 收敛为同一结构，便于业务侧统一展示与分发。
 * 等价移植自 iOS Scanner/QCMixedScannerViewController.h 中的 QCMixedScanResult 与 QCMixedScanCodeKind。
 */
package com.qcorescankit.scanner

/** 混合扫码识别到的码类大类，数值与 iOS QCMixedScanCodeKind 一一对应。 */
enum class QCMixedScanCodeKind(val value: Int) {
    /** QR Code。 */
    QR_CODE(0),
    /** 一维码（EAN-13 / UPC-A / Code 128 / Code 39 / ITF / Codabar）。 */
    ONE_D(1),
    /** 矩阵二维码（PDF417 / Data Matrix / Aztec）。 */
    TWO_D(2),
    /** MaxiCode。 */
    MAXI_CODE(3),
    /** 隐藏式数字水印（仅相册图片路径提取）。 */
    WATERMARK(4);

    companion object {
        /** 按数值查码类；未知数值默认按 QR_CODE 处理。 */
        fun from(value: Int): QCMixedScanCodeKind = entries.firstOrNull { it.value == value } ?: QR_CODE
    }
}

/**
 * 混合扫码统一识别结果。
 * @param kind 识别到的码类大类。
 * @param symbologyName 具体码制名称，如 "QR Code"、"Code 128"、"PDF417"、"Data Matrix"、"Aztec"、"MaxiCode"、"水印码"。
 * @param text 解码文本。
 * @param addonText 一维码附加码文本（EAN-13 / UPC-A）；无附加码时为 null。
 * @param rawResult 对应子模块的原始结果对象（QRCodeResult / OneDResult / TwoDResult / MaxiCodeResult / WatermarkResult）；跨 Intent 传输后为 null。
 */
class QCMixedScanResult(
    val kind: QCMixedScanCodeKind,
    val symbologyName: String,
    val text: String,
    val addonText: String? = null,
    val rawResult: Any? = null
) {
    /** 返回便于日志与调试的字符串描述。 */
    override fun toString(): String =
        "QCMixedScanResult(kind=$kind, symbologyName=$symbologyName, text=$text, addonText=$addonText)"
}
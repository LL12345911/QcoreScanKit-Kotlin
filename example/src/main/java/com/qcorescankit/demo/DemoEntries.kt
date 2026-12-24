/*
 * DemoEntries.kt
 * QcoreScanKitDemo
 *
 * 首页入口目录：集中维护入口标识、标题、副标题、图标、主题色与分组顺序。
 * 对应 iOS ViewController 中按固定 identifier 创建 QCDemoCardButton，
 * 以及 QCDemoSettingsViewController 中按分组展示的入口清单与显隐开关。
 */
package com.qcorescankit.demo

import android.graphics.Color

/**
 * 单个首页入口定义。
 * @param id 持久化与显隐开关使用的稳定标识，与 iOS identifier 一致。
 * @param title 卡片标题。
 * @param subtitle 卡片副标题。
 * @param settingsSubtitle 设置页开关副标题。
 * @param icon 图标字符（Android Demo 使用字符图标替代 SF Symbols）。
 * @param accent 主题色。
 */
data class QCDemoEntryDefinition(
    val id: String,
    val title: String,
    val subtitle: String,
    val settingsSubtitle: String,
    val icon: String,
    val accent: Int
)

/** 首页分组定义。 */
data class QCDemoSection(
    val title: String,
    val entries: List<QCDemoEntryDefinition>
)

/** 首页 / 设置页入口目录。 */
object QCDemoEntryCatalog {
    const val ID_SCAN = "home.scan"
    const val ID_SCAN_ONED = "home.scan.oned"
    const val ID_SCAN_TWOD = "home.scan.twod"
    const val ID_SCAN_MAXICODE = "home.scan.maxicode"
    const val ID_SCAN_MIXED = "home.scan.mixed"
    const val ID_IMAGE_SMART = "home.image.smart"
    const val ID_IMAGE_QR = "home.image.qr"
    const val ID_IMAGE_ONED = "home.image.oned"
    const val ID_IMAGE_TWOD = "home.image.twod"
    const val ID_TOOL_GENERATE = "home.tool.generate"
    const val ID_TOOL_SAMPLE = "home.tool.sample"
    const val ID_TOOL_WATERMARK = "home.tool.watermark"
    const val ID_INTEGRATION_PUSH = "home.integration.push"
    const val ID_INTEGRATION_CUSTOM = "home.integration.custom"
    const val ID_INTEGRATION_MULTI = "home.integration.multi"

    private val scan = QCDemoEntryDefinition(
        ID_SCAN, "二维码扫描", "打开相机实时识别二维码，支持手电筒与相册选图",
        "标准扫码页，支持手电筒、相册与连续扫描", "▣", Color.parseColor("#007AFF")
    )
    private val mixed = QCDemoEntryDefinition(
        ID_SCAN_MIXED, "混合扫码（全部码类）",
        "单页相机识别 QR / 一维码 / PDF417 / Data Matrix / Aztec / MaxiCode，相册含隐藏水印",
        "单页识别 QR / 一维码 / 矩阵码 / MaxiCode / 水印", "✦", Color.parseColor("#34C759")
    )
    private val oneD = QCDemoEntryDefinition(
        ID_SCAN_ONED, "一维码扫描", "实时 Y 平面扫描，支持手电筒与相册选图",
        "EAN-13 / UPC-A / Code 128 / Code 39 / ITF / Codabar", "▤", Color.parseColor("#FF2D55")
    )
    private val twoD = QCDemoEntryDefinition(
        ID_SCAN_TWOD, "PDF417 / Data Matrix / Aztec 扫描", "实时识别 PDF417 / Data Matrix / Aztec",
        "实时识别 PDF417 / Data Matrix / Aztec", "▥", Color.parseColor("#FF3B30")
    )
    private val maxi = QCDemoEntryDefinition(
        ID_SCAN_MAXICODE, "MaxiCode 扫描", "独立相机 / 相册识别页，不影响默认扫码链路",
        "独立相机 / 相册识别页，支持自动变焦重试", "◎", Color.parseColor("#30B0C7")
    )

    private val smart = QCDemoEntryDefinition(
        ID_IMAGE_SMART, "智能识别（自动判断码类）", "无需选择码类，自动依次尝试 QR、一维码、PDF417 等 11 种码类",
        "自动判断码类，按优先级尝试全部引擎", "▧", Color.parseColor("#007AFF")
    )
    private val qrImage = QCDemoEntryDefinition(
        ID_IMAGE_QR, "QR 图片识别", "相册选图识别标准 QR Code，支持多码与深度增强",
        "相册选图识别标准 QR Code，支持多码与深度增强", "▣", Color.parseColor("#5856D6")
    )
    private val oneDImage = QCDemoEntryDefinition(
        ID_IMAGE_ONED, "一维码图片识别", "EAN-13 / UPC-A / Code 128 / Code 39 / ITF / Codabar",
        "EAN-13 / UPC-A / Code 128 / Code 39 / ITF / Codabar", "▤", Color.parseColor("#AF52DE")
    )
    private val twoDImage = QCDemoEntryDefinition(
        ID_IMAGE_TWOD, "PDF417 / Data Matrix / Aztec 图片识别", "PDF417 / Data Matrix / Aztec",
        "PDF417 / Data Matrix / Aztec", "▥", Color.parseColor("#A2845E")
    )

    private val generate = QCDemoEntryDefinition(
        ID_TOOL_GENERATE, "自定义生成码图", "选择码类、输入自定义值，预览并保存到相册",
        "12 类码制生成、预览、保存与分享", "✚", Color.parseColor("#34C759")
    )
    private val sample = QCDemoEntryDefinition(
        ID_TOOL_SAMPLE, "样本测试（内置 18 张样本）",
        "批量识别反光、褶皱、多码、一维码、PDF417 等样本，显示通过率与耗时",
        "批量识别内置样本并统计通过率与耗时", "☑", Color.parseColor("#34C759")
    )
    private val watermark = QCDemoEntryDefinition(
        ID_TOOL_WATERMARK, "水印码（生成 / 提取）", "隐藏式数字水印独立页面，支持相册提取",
        "隐藏式数字水印独立页面，支持相册提取", "❖", Color.parseColor("#AF52DE")
    )

    private val push = QCDemoEntryDefinition(
        ID_INTEGRATION_PUSH, "Push 打开扫描页", "导航栈 push 进入标准扫描页",
        "标准 startActivity 打开并接收结果", "→", Color.parseColor("#5856D6")
    )
    private val custom = QCDemoEntryDefinition(
        ID_INTEGRATION_CUSTOM, "自定义扫描页", "继承 QCScannerActivity 自定义样式",
        "继承 QCScannerActivity 自定义样式", "◈", Color.parseColor("#30B0C7")
    )
    private val manualMulti = QCDemoEntryDefinition(
        ID_INTEGRATION_MULTI, "多码手动选择（点击候选）", "同屏多码时不自动回调，由用户点选",
        "同屏多码时不自动回调，由用户点选", "⊞", Color.parseColor("#FF9500")
    )

    /** 首页展示的四个入口分组，顺序与 iOS 首页一致。 */
    val homeSections: List<QCDemoSection> = listOf(
        QCDemoSection("扫码识别", listOf(scan, mixed, oneD, twoD, maxi)),
        QCDemoSection("图片识别", listOf(smart, qrImage, oneDImage, twoDImage)),
        QCDemoSection("生成与工具", listOf(generate, sample, watermark)),
        QCDemoSection("接入方式示例", listOf(push, custom, manualMulti))
    )

    /** 设置页展示的入口分组；「扫码入口」顺序与 iOS 设置页一致。 */
    val settingsSections: List<QCDemoSection> = listOf(
        QCDemoSection("扫码入口", listOf(scan, oneD, twoD, maxi, mixed)),
        QCDemoSection("图片识别入口", listOf(smart, qrImage, oneDImage, twoDImage)),
        QCDemoSection("生成与工具入口", listOf(generate, sample, watermark)),
        QCDemoSection("接入示例入口", listOf(push, custom, manualMulti))
    )

    /** 全部入口平铺列表。 */
    val allEntries: List<QCDemoEntryDefinition> = homeSections.flatMap { it.entries }
}
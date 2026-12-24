/*
 * GenerateCodeActivity.kt
 * QcoreScanKitDemo
 *
 * 自定义生成码图示例页：选择码类、输入自定义内容、预览生成结果，
 * 并支持保存到系统相册、系统分享、调用解码接口做识别验证。
 * 等价移植自 iOS Example/QcoreScanKitDemo/GenerateCodeViewController.m。
 */
package com.qcorescankit.demo

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.api.QCQRGenerateOptions
import com.qcorescankit.core.decoder.QCECLevel
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.maxicode.QCMaxiCode
import com.qcorescankit.maxicode.QCMaxiCodeGenerateOptions
import com.qcorescankit.oned.QC1D
import com.qcorescankit.oned.QC1DBarcodeType
import com.qcorescankit.oned.QC1DGenerateOptions
import com.qcorescankit.scanner.QCScannerAlbumDecoder
import com.qcorescankit.twod.QC2D
import com.qcorescankit.twod.QC2DBarcodeType
import com.qcorescankit.twod.QC2DGenerateOptions
import com.qcorescankit.watermark.QCWatermark
import java.io.File
import java.util.concurrent.Executors

/**
 * 自定义生成码图页面，覆盖 QR Code、OneD 与 TwoD 全部生成码类及隐藏水印。
 */
class GenerateCodeActivity : AppCompatActivity() {

    /** 生成码类索引，顺序与展示的码类按钮一致。 */
    private enum class Symbology(val title: String, val example: String, val hint: String) {
        QR_CODE("QR Code", "https://example.com/qcore-scankit-demo", "任意文本 / URL，自动选择版本，可设置纠错等级与图片尺寸"),
        EAN13("EAN-13", "690123456789", "12 位数字自动补校验位，或 13 位校验通过"),
        UPCA("UPC-A", "03600029145", "11 位数字自动补校验位，或 12 位校验通过"),
        CODE128("Code 128", "Hello-128!", "ASCII 字符 1–160 位（0x20–0x7E）"),
        CODE39("Code 39", "CODE39-123", "数字、大写字母及 - . $ / + % 空格，1–100 位，自动转大写"),
        ITF("ITF", "123456", "偶数位数字 4–120 位；13 位自动补 ITF-14 校验位"),
        CODABAR("Codabar", "12345-67", "0–9、- $ : / . +，1–120 位；可自带成对 A–D 起止符"),
        PDF417("PDF417", "HELLO PDF417", "任意文本 / URL；Android 需先注册 TwoD 生成后端"),
        DATA_MATRIX("Data Matrix", "HELLO-DATA-MATRIX", "任意文本，最多 204 数据码字（52×52），中文自动 ECI 26"),
        AZTEC("Aztec", "HELLO AZTEC", "任意文本 / URL；Android 需先注册 TwoD 生成后端"),
        MAXICODE("MaxiCode", "HELLO-MAXICODE-2026", "ISO-8859-1 文本（ASCII 为主），Mode 4 生成，276×263 像素"),
        WATERMARK("水印码", "bridge-inspect-2026", "隐藏式数字水印文本，UTF-8 1–26 字节，生成 600×600 像素载体图")
    }

    companion object {
        /** QR 图片尺寸候选（像素），顺序与尺寸按钮一致。 */
        private val QR_PIXEL_SIZES = intArrayOf(300, 600, 1000, 1500, 2000)
        /** QR 纠错等级候选：L / M / Q / H。 */
        private val EC_LEVELS = arrayOf(QCECLevel.L, QCECLevel.M, QCECLevel.Q, QCECLevel.H)
    }

    private val density: Float by lazy { resources.displayMetrics.density }
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var selectedSymbology = Symbology.QR_CODE
    private var selectedECLevel = QCECLevel.M
    private var selectedPixelSize = 600
    private var autoFillText = Symbology.QR_CODE.example
    private var generatedBitmap: Bitmap? = null
    private var generatedPNGData: ByteArray? = null
    private var verifyToken = 0
    private var savingToAlbum = false

    private lateinit var inputView: EditText
    private lateinit var hintLabel: TextView
    private lateinit var typeChipRow: LinearLayout
    private lateinit var ecChipRow: LinearLayout
    private lateinit var sizeChipRow: LinearLayout
    private lateinit var qrOptionsContainer: LinearLayout
    private lateinit var previewImageView: ImageView
    private lateinit var previewPlaceholder: TextView
    private lateinit var statusLabel: TextView
    private lateinit var verifyLabel: TextView
    private lateinit var generateButton: TextView
    private lateinit var saveButton: TextView
    private lateinit var verifyButton: TextView
    private lateinit var shareButton: TextView
    private val typeChips = mutableListOf<TextView>()
    private val ecChips = mutableListOf<TextView>()
    private val sizeChips = mutableListOf<TextView>()

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) saveBitmapToAlbumLegacy() else updateStatus("保存失败：未获得存储权限。")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val rootView = buildRoot()
        setContentView(rootView)
        // 系统栏安全区统一设置到根容器 padding，子控件布局不再重复偏移。
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            // 键盘弹出时额外增加底部内边距，让校验/验证结果区域可随内容滚动到键盘上方。
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            val bottomInset = maxOf(bars.bottom, ime.bottom)
            v.setPadding(bars.left, bars.top, bars.right, bottomInset)
            insets
        }
        selectSymbology(Symbology.QR_CODE, initial = true)
        // 首次进入直接生成默认示例预览，避免用户看到空预览还需额外点击一次。
        generatePreview()
    }

    /** 将 dp 转为像素（Int）。 */
    private fun dp(value: Float): Int = (value * density).toInt()

    /** 生成圆角背景。 */
    private fun rounded(color: Int, radiusDp: Float) = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * density
        setColor(color)
    }

    /** 创建分组标题。 */
    private fun makeSectionLabel(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#6C6C70"))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(18f)
        lp.bottomMargin = dp(8f)
        layoutParams = lp
    }

    /** 创建操作按钮。 */
    private fun makeButton(title: String, primary: Boolean): TextView = TextView(this).apply {
        text = title
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        if (primary) {
            setTextColor(Color.WHITE)
            background = rounded(Color.parseColor("#007AFF"), 12f)
        } else {
            setTextColor(Color.parseColor("#000000"))
            background = rounded(Color.parseColor("#E5E5EA"), 12f)
        }
    }

    /** 创建码类/选项胶囊按钮。 */
    private fun makeChip(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 14f
        gravity = Gravity.CENTER
        maxLines = 1
        val hPad = dp(14f)
        setPadding(hPad, 0, hPad, 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36f)).apply {
            rightMargin = dp(8f)
        }
        isClickable = true
    }

    /** 刷新胶囊按钮选中态。 */
    private fun styleChip(chip: TextView, selected: Boolean) {
        if (selected) {
            chip.background = rounded(Color.parseColor("#007AFF"), 10f)
            chip.setTextColor(Color.WHITE)
            chip.typeface = Typeface.DEFAULT_BOLD
        } else {
            chip.background = rounded(Color.WHITE, 10f)
            chip.setTextColor(Color.parseColor("#1C1C1E"))
            chip.typeface = Typeface.DEFAULT
        }
    }

    /** 构建页面视图树。 */
    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F2F2F7"))
        }

        // 顶部栏
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = dp(16f)
            setPadding(pad + safeLeft(), dp(12f) + safeTop(), pad + safeRight(), dp(8f))
        }
        val back = TextView(this).apply {
            text = "‹"
            textSize = 28f
            setTextColor(Color.parseColor("#000000"))
            gravity = Gravity.CENTER
            background = rounded(Color.argb(20, 0, 0, 0), 20f)
            setOnClickListener { finish() }
        }
        topBar.addView(back, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        val title = TextView(this).apply {
            text = "生成码图"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#000000"))
            gravity = Gravity.CENTER
        }
        topBar.addView(title, LinearLayout.LayoutParams(0, dp(40f), 1f).apply { leftMargin = dp(8f) })
        val placeholder = View(this)
        topBar.addView(placeholder, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        root.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this).apply { isFillViewport = true }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20f)
            setPadding(pad + safeLeft(), dp(4f), pad + safeRight(), dp(24f) + safeBottom())
        }
        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 自定义内容
        content.addView(makeSectionLabel("自定义内容"))
        val inputCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 16f)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        }
        inputView = EditText(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#000000"))
            setHintTextColor(Color.parseColor("#C7C7CC"))
            setBackgroundColor(Color.TRANSPARENT)
            isSingleLine = false
            setText(autoFillText)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
        }
        inputCard.addView(inputView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(86f)))
        content.addView(inputCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(108f)))

        val restoreRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val restore = TextView(this).apply {
            text = "恢复示例"
            textSize = 13f
            setTextColor(Color.parseColor("#007AFF"))
            val pad = dp(8f)
            setPadding(pad, pad, pad, pad)
            setOnClickListener {
                autoFillText = selectedSymbology.example
                inputView.setText(autoFillText)
                inputView.setSelection(inputView.text?.length ?: 0)
                generatePreview()
            }
        }
        restoreRow.addView(restore)
        content.addView(restoreRow)

        // 码类选择
        content.addView(makeSectionLabel("码类"))
        typeChipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val typeScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(typeChipRow)
        }
        content.addView(
            typeScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42f))
        )
        for (symbol in Symbology.entries) {
            val chip = makeChip(symbol.title)
            chip.setOnClickListener { selectSymbology(symbol, initial = false) }
            typeChipRow.addView(chip)
            typeChips.add(chip)
        }

        hintLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#8E8E93"))
            setPadding(dp(4f), dp(6f), dp(4f), 0)
        }
        content.addView(hintLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // QR 专属选项
        qrOptionsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 16f)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12f)
            }
        }
        val ecRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        ecRow.addView(TextView(this).apply {
            text = "纠错等级"
            textSize = 14f
            setTextColor(Color.parseColor("#000000"))
        }, LinearLayout.LayoutParams(dp(76f), ViewGroup.LayoutParams.WRAP_CONTENT))
        ecChipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (level in EC_LEVELS) {
            val chip = makeChip(level.label)
            chip.setOnClickListener {
                selectedECLevel = level
                refreshChipStyles()
                generatePreview()
            }
            ecChipRow.addView(chip)
            ecChips.add(chip)
        }
        ecRow.addView(ecChipRow)
        qrOptionsContainer.addView(ecRow)

        val sizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }
        sizeRow.addView(TextView(this).apply {
            text = "图片尺寸"
            textSize = 14f
            setTextColor(Color.parseColor("#000000"))
        }, LinearLayout.LayoutParams(dp(76f), ViewGroup.LayoutParams.WRAP_CONTENT))
        sizeChipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (size in QR_PIXEL_SIZES) {
            val chip = makeChip("$size")
            chip.setOnClickListener {
                selectedPixelSize = size
                refreshChipStyles()
                generatePreview()
            }
            sizeChipRow.addView(chip)
            sizeChips.add(chip)
        }
        sizeRow.addView(sizeChipRow)
        qrOptionsContainer.addView(sizeRow)
        content.addView(qrOptionsContainer)

        // 预览
        content.addView(makeSectionLabel("预览"))
        val previewCard = android.widget.FrameLayout(this).apply {
            background = rounded(Color.WHITE, 18f)
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
        }
        previewImageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        previewCard.addView(previewImageView, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        previewPlaceholder = TextView(this).apply {
            text = "尚未生成码图"
            textSize = 15f
            setTextColor(Color.parseColor("#8E8E93"))
            gravity = Gravity.CENTER
        }
        previewCard.addView(previewPlaceholder, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        content.addView(
            previewCard,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300f)).apply { topMargin = dp(0f) }
        )

        // 状态
        statusLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#8E8E93"))
            setPadding(dp(4f), dp(10f), dp(4f), 0)
        }
        content.addView(statusLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40f)))

        // 生成 / 保存
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        generateButton = makeButton("生成码图", primary = true).apply { setOnClickListener { generatePreview() } }
        saveButton = makeButton("保存到相册", primary = false).apply { setOnClickListener { saveGeneratedImage() } }
        row1.addView(generateButton, LinearLayout.LayoutParams(0, dp(50f), 1f).apply { rightMargin = dp(6f) })
        row1.addView(saveButton, LinearLayout.LayoutParams(0, dp(50f), 1f).apply { leftMargin = dp(6f) })
        content.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 验证 / 分享
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10f), 0, 0)
        }
        verifyButton = makeButton("识别验证", primary = false).apply { setOnClickListener { verifyGeneratedImage() } }
        shareButton = makeButton("分享图片", primary = false).apply { setOnClickListener { shareGeneratedImage() } }
        row2.addView(verifyButton, LinearLayout.LayoutParams(0, dp(44f), 1f).apply { rightMargin = dp(6f) })
        row2.addView(shareButton, LinearLayout.LayoutParams(0, dp(44f), 1f).apply { leftMargin = dp(6f) })
        content.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        verifyLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#8E8E93"))
            setPadding(dp(4f), dp(10f), dp(4f), 0)
        }
        content.addView(verifyLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48f)))

        setSaveEnabled(false)
        return root
    }

    /** 状态栏安全区顶部高度。 */
    private fun safeTop(): Int = 0

    /** 状态栏安全区左侧宽度。 */
    private fun safeLeft(): Int = 0

    /** 状态栏安全区右侧宽度。 */
    private fun safeRight(): Int = 0

    /** 状态栏安全区底部高度。 */
    private fun safeBottom(): Int = 0

    /** 切换当前码类并刷新选项、提示与示例。 */
    private fun selectSymbology(symbol: Symbology, initial: Boolean) {
        val currentText = inputView.text?.toString().orEmpty()
        selectedSymbology = symbol
        if (initial || currentText.isEmpty() || currentText == autoFillText) {
            autoFillText = symbol.example
            inputView.setText(autoFillText)
            inputView.setSelection(inputView.text?.length ?: 0)
        }
        hintLabel.text = symbol.hint
        qrOptionsContainer.visibility = if (symbol == Symbology.QR_CODE) View.VISIBLE else View.GONE
        refreshChipStyles()
        if (!initial) generatePreview()
    }

    /** 刷新全部码类/选项胶囊选中态。 */
    private fun refreshChipStyles() {
        Symbology.entries.forEachIndexed { index, symbol ->
            styleChip(typeChips[index], symbol == selectedSymbology)
        }
        EC_LEVELS.forEachIndexed { index, level ->
            styleChip(ecChips[index], level == selectedECLevel)
        }
        QR_PIXEL_SIZES.forEachIndexed { index, size ->
            styleChip(sizeChips[index], size == selectedPixelSize)
        }
    }

    /** 根据当前码类与输入生成 PNG，并刷新预览。 */
    private fun generatePreview() {
        verifyToken++
        val payload = inputView.text?.toString()?.trim().orEmpty()
        if (payload.isEmpty()) {
            updateStatus("生成失败：请输入内容。")
            setSaveEnabled(false)
            return
        }
        val pngData = try {
            generatePNGData(payload)
        } catch (e: Throwable) {
            updateStatus("生成失败：${e.message ?: "未知错误"}")
            setSaveEnabled(false)
            return
        }
        val bitmap = try {
            BitmapFactory.decodeByteArray(pngData, 0, pngData.size)
        } catch (_: Throwable) {
            null
        }
        if (bitmap == null) {
            updateStatus("生成失败：生成的 PNG 数据无法解析。")
            setSaveEnabled(false)
            return
        }
        generatedPNGData = pngData
        generatedBitmap = bitmap
        previewImageView.setImageBitmap(bitmap)
        previewImageView.visibility = View.VISIBLE
        previewPlaceholder.visibility = View.GONE
        setSaveEnabled(true)
        verifyLabel.text = ""
        updateStatus("已生成 ${selectedSymbology.title}（${bitmap.width}×${bitmap.height}，${"%.1f".format(pngData.size / 1024.0)} KB）")
    }

    /** 调用对应码类的生成 API。 */
    private fun generatePNGData(payload: String): ByteArray = when (selectedSymbology) {
        Symbology.QR_CODE -> QCQR.generatePNGData(
            payload,
            QCQRGenerateOptions(errorCorrectionLevel = selectedECLevel, pixelSize = selectedPixelSize)
        )
        Symbology.EAN13 -> QC1D.generatePNGData(payload, QC1DBarcodeType.EAN13, QC1DGenerateOptions())
        Symbology.UPCA -> QC1D.generatePNGData(payload, QC1DBarcodeType.UPCA, QC1DGenerateOptions())
        Symbology.CODE128 -> QC1D.generatePNGData(payload, QC1DBarcodeType.CODE128, QC1DGenerateOptions())
        Symbology.CODE39 -> QC1D.generatePNGData(payload, QC1DBarcodeType.CODE39, QC1DGenerateOptions())
        Symbology.ITF -> QC1D.generatePNGData(payload, QC1DBarcodeType.ITF, QC1DGenerateOptions())
        Symbology.CODABAR -> QC1D.generatePNGData(payload, QC1DBarcodeType.CODABAR, QC1DGenerateOptions())
        Symbology.PDF417 -> QC2D.generatePNGData(payload, QC2DBarcodeType.PDF417, QC2DGenerateOptions())
        Symbology.DATA_MATRIX -> QC2D.generatePNGData(payload, QC2DBarcodeType.DATA_MATRIX, QC2DGenerateOptions())
        Symbology.AZTEC -> QC2D.generatePNGData(payload, QC2DBarcodeType.AZTEC, QC2DGenerateOptions())
        Symbology.MAXICODE -> QCMaxiCode.generatePNGData(payload, QCMaxiCodeGenerateOptions.defaultOptions())
        Symbology.WATERMARK -> QCWatermark.generatePNGData(payload, 0, 0)
    }

    /** 更新保存按钮可用状态与视觉反馈。 */
    private fun setSaveEnabled(enabled: Boolean) {
        saveButton.isEnabled = enabled
        saveButton.alpha = if (enabled) 1f else 0.45f
    }

    /** 更新生成/保存状态文案。 */
    private fun updateStatus(message: String) {
        statusLabel.text = message
    }

    /** 用生成的图片调用对应码类的解码接口做识别验证。 */
    private fun verifyGeneratedImage() {
        val bitmap = generatedBitmap ?: run {
            verifyLabel.text = "请先生成码图。"
            return
        }
        val payload = inputView.text?.toString()?.trim().orEmpty()
        val symbology = selectedSymbology
        val token = ++verifyToken
        verifyLabel.text = "正在识别验证..."
        ioExecutor.execute {
            val gray = QCScannerAlbumDecoder.bitmapToGray(bitmap)
            val decoded = decodeForVerification(gray, bitmap, symbology)
            mainHandlerPost {
                if (token != verifyToken) return@mainHandlerPost
                if (decoded.isNullOrEmpty()) {
                    verifyLabel.text = "验证结果：未识别到码值"
                } else if (matchesPayload(decoded, payload)) {
                    verifyLabel.text = "验证结果：识别一致\n$decoded"
                } else {
                    verifyLabel.text = "验证结果：码值与输入不一致\n输入：$payload\n识别：$decoded"
                }
            }
        }
    }

    /** 按生成码类选择对应的解码入口，失败或无结果返回 null。 */
    private fun decodeForVerification(gray: QCGrayImage, bitmap: Bitmap, symbology: Symbology): String? {
        return try {
            when (symbology) {
                Symbology.QR_CODE -> QCQR.decodeAllGray(gray).firstOrNull { it.text.isNotEmpty() }?.text
                Symbology.EAN13, Symbology.UPCA, Symbology.CODE128, Symbology.CODE39, Symbology.ITF, Symbology.CODABAR ->
                    QC1D.decodeAllGray(gray).firstOrNull { it.text.isNotEmpty() }?.text
                Symbology.PDF417, Symbology.DATA_MATRIX, Symbology.AZTEC ->
                    QC2D.decodeAllGray(gray).firstOrNull { it.text.isNotEmpty() }?.text
                Symbology.MAXICODE -> QCMaxiCode.decodeGray(gray).text.takeIf { it.isNotEmpty() }
                Symbology.WATERMARK -> {
                    val rgba = QCScannerAlbumDecoder.bitmapToRgba(bitmap)
                    if (rgba.isEmpty) null else QCWatermark.extract(rgba).text.takeIf { it.isNotEmpty() }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** 判断解码文本是否与输入内容一致：完全一致、前缀补全（校验位/起止符）或包含关系均视为一致。 */
    private fun matchesPayload(decoded: String, payload: String): Boolean {
        if (decoded.isEmpty() || payload.isEmpty()) return false
        return decoded == payload || decoded.startsWith(payload) || payload.startsWith(decoded) || decoded.contains(payload)
    }

    /** 切回主线程执行回调。 */
    private fun mainHandlerPost(block: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (!isDestroyed) block()
        }
    }

    /** 保存生成的图片到系统相册（Android 10+ 通过 MediaStore 无需权限）。 */
    private fun saveGeneratedImage() {
        val pngData = generatedPNGData
        if (generatedBitmap == null || pngData == null) {
            updateStatus("请先生成码图。")
            return
        }
        if (savingToAlbum) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            savingToAlbum = true
            try {
                val resolver = contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "QcoreScanKit_${selectedSymbology.title.replace(" ", "")}_${System.currentTimeMillis()}.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/QcoreScanKit")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri == null) {
                    updateStatus("保存失败：无法写入相册。")
                    return
                }
                resolver.openOutputStream(uri)?.use { it.write(pngData) }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                updateStatus("已保存到相册。")
            } catch (e: Exception) {
                updateStatus("保存失败：${e.message ?: "未知错误"}")
            } finally {
                savingToAlbum = false
            }
        } else {
            val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
                saveBitmapToAlbumLegacy()
            } else {
                storagePermissionLauncher.launch(permission)
            }
        }
    }

    /** Android 9 及以下通过 MediaStore.Images.Media.insertImage 保存。 */
    @Suppress("DEPRECATION")
    private fun saveBitmapToAlbumLegacy() {
        val bitmap = generatedBitmap
        if (bitmap == null) {
            updateStatus("请先生成码图。")
            return
        }
        if (savingToAlbum) return
        savingToAlbum = true
        try {
            val name = "QcoreScanKit_${selectedSymbology.title.replace(" ", "")}_${System.currentTimeMillis()}"
            val url = MediaStore.Images.Media.insertImage(contentResolver, bitmap, name, null)
            updateStatus(if (url != null) "已保存到相册。" else "保存失败：无法写入相册。")
        } catch (e: Exception) {
            updateStatus("保存失败：${e.message ?: "未知错误"}")
        } finally {
            savingToAlbum = false
        }
    }

    /** 通过系统分享面板分享生成的图片（FileProvider 临时授权）。 */
    private fun shareGeneratedImage() {
        val pngData = generatedPNGData
        if (pngData == null || generatedBitmap == null) {
            updateStatus("请先生成码图。")
            return
        }
        try {
            val shareDir = File(cacheDir, "share")
            if (!shareDir.exists()) shareDir.mkdirs()
            val file = File(shareDir, "qcore_generated.png")
            file.writeBytes(pngData)
            val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "分享码图"))
        } catch (e: Exception) {
            updateStatus("分享失败：${e.message ?: "未知错误"}")
        }
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        super.onDestroy()
    }
}

/** 边到边显示工具：库模块未暴露统一工具，这里在 Demo 内独立实现。 */
internal object WindowCompatUtil {
    /** 允许内容延伸到系统栏区域，配合安全区 padding 使用。 */
    fun applyEdgeToEdge(activity: AppCompatActivity) {
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(activity.window, false)
    }
}
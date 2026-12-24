/*
 * QCWatermarkActivity.kt
 * QcoreScanKit-Kotlin
 *
 * 独立隐藏水印（水印码）页面：相册选图提取隐藏水印，或输入文本生成 600×600 带隐藏水印的载体 PNG 图
 * 并保存到系统相册。不依赖相机与条码扫码链路，可作为可选模块单独使用。
 * 等价移植自 iOS Scanner/QCWatermarkViewController.h/.m。
 */
package com.qcorescankit.scanner

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.qcorescankit.core.imageproc.QCRGBAImage
import com.qcorescankit.watermark.QCWatermark
import com.qcorescankit.watermark.QCWatermarkResult
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * 隐藏水印独立页面。
 *
 * 用法：
 * ```
 * val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
 *     val wm = QCWatermarkActivity.parseResult(res.data)
 * }
 * launcher.launch(QCWatermarkActivity.createIntent(context))
 * ```
 */
class QCWatermarkActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TITLE_TEXT = "qc.watermark.titleText"
        const val EXTRA_HINT_TEXT = "qc.watermark.hintText"
        const val EXTRA_DEFAULT_PAYLOAD = "qc.watermark.defaultPayload"
        const val EXTRA_SHOWS_BACK = "qc.watermark.showsBackButton"

        /**
         * 构造隐藏水印页面启动 Intent。
         * @param context 上下文。
         * @param titleText 顶部标题，默认“水印码”；空字符串隐藏。
         * @param hintText 顶部提示文案。
         * @param defaultPayload 生成水印图输入框默认文本。
         * @param showsBackButton 是否显示顶部返回按钮。
         * @return 启动 Intent。
         */
        @JvmStatic
        @JvmOverloads
        fun createIntent(
            context: Context,
            titleText: String = "水印码",
            hintText: String = "选择带隐藏水印的原图提取，或输入文本生成 600×600 水印图",
            defaultPayload: String = "QcoreScanKit-2026",
            showsBackButton: Boolean = true
        ): Intent {
            val intent = Intent(context, QCWatermarkActivity::class.java)
            intent.putExtra(EXTRA_TITLE_TEXT, titleText)
            intent.putExtra(EXTRA_HINT_TEXT, hintText)
            intent.putExtra(EXTRA_DEFAULT_PAYLOAD, defaultPayload)
            intent.putExtra(EXTRA_SHOWS_BACK, showsBackButton)
            return intent
        }

        /**
         * 从 Activity 结果 Intent 解析水印提取结果。
         * @param intent onActivityResult 返回的 data，可为 null。
         * @return 水印结果；未提取成功或用户取消时返回 null。
         */
        @JvmStatic
        fun parseResult(intent: Intent?): QCWatermarkResult? = QCScannerExtras.getWatermarkResult(intent)
    }

    /** 提取完成回调（主线程）；仅相册提取流程触发，未提取成功时传入 null。 */
    var onResultListener: ((QCWatermarkResult?) -> Unit)? = null

    /** 左上角返回键点击回调；未设置时默认关闭页面。 */
    var onBackTapHandler: (() -> Unit)? = null

    private var titleText = "水印码"
    private var hintText = "选择带隐藏水印的原图提取，或输入文本生成 600×600 水印图"
    private var defaultPayload = "QcoreScanKit-2026"
    private var showsBackButton = true

    private val density: Float by lazy { resources.displayMetrics.density }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var safeTop = 0
    private var safeBottom = 0
    private var safeLeft = 0
    private var safeRight = 0

    private lateinit var rootContainer: FrameLayout
    private lateinit var titleLabel: TextView
    private lateinit var backButton: ImageButton
    private lateinit var hintLabel: TextView
    private lateinit var previewContainer: FrameLayout
    private lateinit var previewImageView: ImageView
    private lateinit var placeholderLabel: TextView
    private lateinit var payloadField: EditText
    private lateinit var extractButton: TextView
    private lateinit var generateButton: TextView
    private lateinit var saveButton: TextView
    private lateinit var resultTextView: TextView

    private var generatedPNGData: ByteArray? = null
    private var generatedBitmap: Bitmap? = null

    private val pickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) handlePickedUri(uri)
    }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) saveGeneratedBitmapLegacy()
        else setResultText("保存失败：未获得存储权限。")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        applyIntentConfig(intent)
        buildViews()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackTap()
            }
        })
    }

    /** 读取 Intent 配置文案。 */
    private fun applyIntentConfig(intent: Intent?) {
        if (intent == null) return
        titleText = intent.getStringExtra(EXTRA_TITLE_TEXT) ?: titleText
        hintText = intent.getStringExtra(EXTRA_HINT_TEXT) ?: hintText
        defaultPayload = intent.getStringExtra(EXTRA_DEFAULT_PAYLOAD) ?: defaultPayload
        showsBackButton = intent.getBooleanExtra(EXTRA_SHOWS_BACK, showsBackButton)
    }

    /** 将 dp 转为像素（Int）。 */
    private fun dp(value: Float): Int = (value * density).toInt()

    /** 生成圆角背景。 */
    private fun roundedBackground(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * density
        setColor(color)
    }

    /** 构建页面控件（对齐 iOS 的浅色分组背景与 Frame 布局）。 */
    private fun buildViews() {
        rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.parseColor("#F2F2F7"))
        }
        setContentView(rootContainer)

        titleLabel = TextView(this).apply {
            text = titleText
            visibility = if (titleText.isNotEmpty()) View.VISIBLE else View.GONE
            setTextColor(Color.parseColor("#000000"))
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        rootContainer.addView(titleLabel)

        backButton = ImageButton(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(20, 0, 0, 0))
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp(10f)
            setPadding(pad, pad, pad, pad)
            setImageDrawable(QCScannerResource.qcScannerDrawable(this@QCWatermarkActivity, "scankit_back"))
            imageTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#000000"))
            contentDescription = "关闭"
            visibility = if (showsBackButton) View.VISIBLE else View.GONE
            setOnClickListener { handleBackTap() }
        }
        rootContainer.addView(backButton)

        hintLabel = TextView(this).apply {
            text = hintText
            setTextColor(Color.parseColor("#8E8E93"))
            textSize = 14f
            gravity = Gravity.CENTER
            maxLines = 2
        }
        rootContainer.addView(hintLabel)

        previewContainer = FrameLayout(this).apply {
            background = roundedBackground(Color.WHITE, 18f)
            clipToOutline = true
        }
        previewImageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        previewContainer.addView(
            previewImageView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        placeholderLabel = TextView(this).apply {
            text = "尚未选择或生成水印图片"
            setTextColor(Color.parseColor("#8E8E93"))
            textSize = 15f
            gravity = Gravity.CENTER
            maxLines = 3
        }
        previewContainer.addView(
            placeholderLabel,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        rootContainer.addView(previewContainer)

        payloadField = EditText(this).apply {
            hint = "输入水印文本（UTF-8 不超过 26 字节）"
            setText(defaultPayload)
            setTextColor(Color.parseColor("#000000"))
            setHintTextColor(Color.parseColor("#8E8E93"))
            textSize = 15f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            background = roundedBackground(Color.WHITE, 12f)
            val hPad = dp(12f)
            setPadding(hPad, 0, hPad, 0)
        }
        rootContainer.addView(payloadField)

        extractButton = makeButton("相册提取", primary = true).apply {
            setOnClickListener { openAlbumPicker() }
        }
        rootContainer.addView(extractButton)

        generateButton = makeButton("生成水印图", primary = false).apply {
            setOnClickListener { generateWatermarkImage() }
        }
        rootContainer.addView(generateButton)

        saveButton = makeButton("保存生成的水印图到相册", primary = false).apply {
            textSize = 15f
            setOnClickListener { saveGeneratedImage() }
        }
        rootContainer.addView(saveButton)
        setSaveButtonEnabled(false)

        resultTextView = TextView(this).apply {
            text = "提取结果会显示在这里（长按可复制）。"
            setTextColor(Color.parseColor("#000000"))
            textSize = 15f
            gravity = Gravity.TOP or Gravity.START
            background = roundedBackground(Color.WHITE, 12f)
            val pad = dp(12f)
            setPadding(pad, pad, pad, pad)
            setTextIsSelectable(true)
            movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        }
        rootContainer.addView(resultTextView)

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            safeTop = bars.top
            safeBottom = bars.bottom
            safeLeft = bars.left
            safeRight = bars.right
            v.post { layoutControls() }
            insets
        }
        rootContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutControls() }
    }

    /** 创建统一样式按钮。 */
    private fun makeButton(title: String, primary: Boolean): TextView = TextView(this).apply {
        text = title
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        if (primary) {
            setTextColor(Color.WHITE)
            background = roundedBackground(Color.parseColor("#007AFF"), 12f)
        } else {
            setTextColor(Color.parseColor("#000000"))
            background = roundedBackground(Color.WHITE, 12f)
        }
    }

    /** 更新保存按钮可用状态与视觉反馈。 */
    private fun setSaveButtonEnabled(enabled: Boolean) {
        saveButton.isEnabled = enabled
        saveButton.alpha = if (enabled) 1f else 0.45f
    }

    /** 使用 FrameLayout 外边距把控件精确摆放到根容器坐标。 */
    private fun place(view: View, left: Int, top: Int, width: Int, height: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(width, height)
        lp.width = width
        lp.height = height
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = left
        lp.topMargin = top
        view.layoutParams = lp
    }

    /** 按 iOS viewDidLayoutSubviews 的尺寸公式重新布局全部控件。 */
    private fun layoutControls() {
        val w = rootContainer.width
        val h = rootContainer.height
        if (w <= 0 || h <= 0) return
        val left = safeLeft + dp(16f)
        val contentWidth = maxOf(0, w - left - safeRight - dp(16f))

        val titleLeft = safeLeft + dp(64f)
        val titleWidth = maxOf(0, w - safeRight - dp(64f) - titleLeft)
        place(titleLabel, titleLeft, safeTop + dp(10f), titleWidth, dp(40f))

        val backSize = dp(40f)
        place(backButton, safeLeft + dp(16f), safeTop + dp(10f), backSize, backSize)

        var y = safeTop + dp(58f)
        place(hintLabel, left, y, contentWidth, dp(44f))
        y += dp(52f)

        val previewSide = min(contentWidth, min(dp(300f), maxOf(dp(180f), (h * 0.30f).toInt())))
        val previewX = (w - previewSide) / 2
        place(previewContainer, previewX, y, previewSide, previewSide)
        y += previewSide + dp(14f)

        place(payloadField, left, y, contentWidth, dp(44f))
        y += dp(54f)

        val gap = dp(12f)
        val buttonWidth = maxOf(0, (contentWidth - gap) / 2)
        place(extractButton, left, y, buttonWidth, dp(48f))
        place(generateButton, left + buttonWidth + gap, y, buttonWidth, dp(48f))
        y += dp(58f)

        place(saveButton, left, y, contentWidth, dp(44f))
        y += dp(54f)

        val resultHeight = maxOf(dp(72f), h - safeBottom - dp(16f) - y)
        place(resultTextView, left, y, contentWidth, resultHeight)
    }

    /** 处理左上角返回键或系统返回。 */
    private fun handleBackTap() {
        val handler = onBackTapHandler
        if (handler != null) {
            handler.invoke()
        } else {
            finish()
        }
    }

    /** 关闭页面（返回取消结果）。 */
    fun closeScanner() {
        finish()
    }

    /** 设置结果文本区内容。 */
    private fun setResultText(text: String) {
        resultTextView.text = text
    }

    /** 在预览区显示图片；传入 null 时恢复占位文案。 */
    private fun showPreviewImage(bitmap: Bitmap?) {
        generatedBitmap = bitmap
        if (bitmap != null) {
            previewImageView.setImageBitmap(bitmap)
            previewImageView.visibility = View.VISIBLE
            placeholderLabel.visibility = View.GONE
        } else {
            previewImageView.setImageDrawable(null)
            previewImageView.visibility = View.GONE
            placeholderLabel.visibility = View.VISIBLE
        }
    }

    /** 打开相册选择器选择待提取水印的图片。 */
    private fun openAlbumPicker() {
        try {
            pickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (e: Exception) {
            setResultText("无法打开相册")
        }
    }

    /** 根据输入文本生成带隐藏水印的 600×600 载体图并显示预览。 */
    private fun generateWatermarkImage() {
        val payload = payloadField.text?.toString()?.trim().orEmpty()
        if (payload.isEmpty()) {
            setResultText("生成失败：请输入水印文本。")
            return
        }
        val pngData = try {
            QCWatermark.generatePNGData(payload, 0, 0)
        } catch (e: Exception) {
            setResultText("生成失败：${e.message ?: "未知错误"}")
            setSaveButtonEnabled(false)
            return
        }
        val bitmap = try {
            BitmapFactory.decodeByteArray(pngData, 0, pngData.size)
        } catch (e: Exception) {
            null
        }
        if (bitmap == null) {
            setResultText("生成失败：生成的 PNG 数据无法解析。")
            setSaveButtonEnabled(false)
            return
        }
        generatedPNGData = pngData
        showPreviewImage(bitmap)
        setSaveButtonEnabled(true)
        setResultText(
            "已生成 600×600 水印图\n隐藏文本：$payload\n数据大小：%.1f KB\n可点击“相册提取”选择保存后的原图验证提取。"
                .format(pngData.size / 1024.0)
        )
    }

    /** 保存生成的水印图到系统相册（Android 10+ 通过 MediaStore 直接写入，无需权限）。 */
    private fun saveGeneratedImage() {
        val bitmap = generatedBitmap
        val pngData = generatedPNGData
        if (bitmap == null || pngData == null) {
            setResultText("请先生成水印图。")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveGeneratedBitmapScoped(pngData)
        } else {
            val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
                saveGeneratedBitmapLegacy()
            } else {
                storagePermissionLauncher.launch(permission)
            }
        }
    }

    /** Android 10+：写入 MediaStore Pictures/QcoreScanKit。 */
    private fun saveGeneratedBitmapScoped(pngData: ByteArray) {
        try {
            val resolver = contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "QcoreScanKit_watermark_${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/QcoreScanKit")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri == null) {
                setResultText("保存失败：无法写入相册。")
                return
            }
            resolver.openOutputStream(uri)?.use { it.write(pngData) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            setResultText("已保存到相册。选择该原图（不要缩放或裁剪）即可提取隐藏水印。")
        } catch (e: Exception) {
            setResultText("保存失败：${e.message ?: "未知错误"}")
        }
    }

    /** Android 9 及以下：通过 MediaStore.Images.Media.insertImage 写入公共相册。 */
    @Suppress("DEPRECATION")
    private fun saveGeneratedBitmapLegacy() {
        val bitmap = generatedBitmap
        if (bitmap == null) {
            setResultText("请先生成水印图。")
            return
        }
        try {
            val name = "QcoreScanKit_watermark_${System.currentTimeMillis()}"
            val url = MediaStore.Images.Media.insertImage(contentResolver, bitmap, name, null)
            if (url == null) {
                setResultText("保存失败：无法写入相册。")
                return
            }
            setResultText("已保存到相册。选择该原图（不要缩放或裁剪）即可提取隐藏水印。")
        } catch (e: Exception) {
            setResultText("保存失败：${e.message ?: "未知错误"}")
        }
    }

    /** 处理相册选中的图片：IO 线程解码摆正并提取隐藏水印。 */
    private fun handlePickedUri(uri: Uri) {
        setResultText("正在提取隐藏水印...")
        ioExecutor.execute {
            val bitmap = try {
                QCScannerAlbumDecoder.decodeUprightBitmap(this, uri, null)
            } catch (e: Throwable) {
                null
            }
            if (bitmap == null) {
                mainHandler.post {
                    setResultText("读取图片失败：无法解析所选图片。")
                    onResultListener?.invoke(null)
                }
                return@execute
            }
            var rgba: QCRGBAImage? = null
            try {
                rgba = QCScannerAlbumDecoder.bitmapToRgba(bitmap)
            } catch (e: Throwable) {
                rgba = null
            }
            var extracted: QCWatermarkResult? = null
            var errorMessage: String? = null
            if (rgba == null || rgba.isEmpty) {
                errorMessage = "无法解析所选图片。"
            } else {
                try {
                    extracted = QCWatermark.extract(rgba)
                } catch (e: Exception) {
                    errorMessage = e.message ?: "未检测到有效水印。"
                }
            }
            val finalExtracted = extracted
            val finalError = errorMessage
            mainHandler.post {
                if (isDestroyed) return@post
                showPreviewImage(bitmap)
                if (finalExtracted == null) {
                    setResultText("提取失败：${finalError ?: "未检测到有效水印。"}")
                    onResultListener?.invoke(null)
                } else {
                    setResultText(
                        "提取成功\n水印文本：${finalExtracted.text}\n置信度：%.2f\n参与分块：${finalExtracted.blockCount}"
                            .format(finalExtracted.confidence)
                    )
                    val data = Intent()
                    QCScannerExtras.putWatermarkResult(data, finalExtracted)
                    setResult(RESULT_OK, data)
                    onResultListener?.invoke(finalExtracted)
                }
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdown()
        super.onDestroy()
    }
}
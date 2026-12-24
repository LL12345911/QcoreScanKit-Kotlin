/*
 * DemoModels.kt
 * QcoreScanKitDemo
 *
 * Demo 公共数据模型与持久化：结果条目、链接识别、首页入口设置存储与结果会话存储。
 * 等价移植自 iOS Example 中 QCDemoResultItem、QCDemoResultCardView 的字典序列化逻辑、
 * QCDemoSettingsViewController 的 NSUserDefaults 存储与 ViewController 的结果会话持久化。
 */
package com.qcorescankit.demo

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * 单条解码结果展示模型。
 * @param value 码值文本。
 * @param symbology 码类展示名，如 "QR Code"、"EAN-13"、"MaxiCode"。
 * @param source 来源说明，如 "二维码扫描"、"智能识别"；可为空。
 * @param detailLines 可折叠的技术详情行。
 */
data class QCDemoResultItem(
    val value: String = "",
    val symbology: String = "",
    val source: String? = null,
    val detailLines: List<String> = emptyList()
) {
    /** 码值是否为可一键打开的 http / https 链接；与 iOS QCDemoLinkURLFromText 规则一致。 */
    val linkUrl: String? by lazy { QCDemoLinkHelper.linkUrlFromText(value) }

    /** 转为可持久化的 JSON 对象。 */
    fun toJson(): JSONObject = JSONObject().apply {
        put("value", value)
        put("symbology", symbology)
        put("source", source ?: "")
        put("detailLines", JSONArray(detailLines))
    }

    companion object {
        /** 由持久化 JSON 恢复结果条目；缺少 value 字段时返回 null。 */
        fun fromJson(obj: JSONObject?): QCDemoResultItem? {
            if (obj == null || !obj.has("value")) return null
            val value = obj.optString("value", "")
            val symbology = obj.optString("symbology", "")
            val source = obj.optString("source", "").takeIf { it.isNotEmpty() }
            val details = mutableListOf<String>()
            val arr = obj.optJSONArray("detailLines")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val line = arr.optString(i, "")
                    if (line.isNotEmpty()) details.add(line)
                }
            }
            return QCDemoResultItem(value, symbology, source, details)
        }
    }
}

/** 结果链接识别与格式化辅助，对应 iOS QCDemoLinkURLFromText 等静态函数。 */
object QCDemoLinkHelper {
    /**
     * 判断码值是否为可一键打开的 http / https 链接。
     * @param text 码值文本。
     * @return 合法链接返回规范化 URL 字符串，否则返回 null。
     */
    fun linkUrlFromText(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val uri = try {
            Uri.parse(trimmed)
        } catch (e: Exception) {
            null
        } ?: return null
        val host = uri.host ?: return null
        if (host.isEmpty()) return null
        return trimmed
    }
}

/** 结果会话持久化模型。 */
data class QCDemoResultSession(
    val items: List<QCDemoResultItem>,
    val summary: String,
    val continuous: Boolean
)

/**
 * Demo 持久化存储：封装 SharedPreferences，键名与 iOS NSUserDefaults 保持一致语义。
 */
object QCDemoStore {
    private const val PREFS_NAME = "QcoreScanKitDemo"
    private const val KEY_HIDDEN_ENTRIES = "QCDemoHiddenEntries"
    private const val KEY_FLOATING_HIDDEN = "QCDemoFloatingScanHidden"
    private const val KEY_RESULT_SESSION = "QCDemoResultSession"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 读取当前被隐藏的首页入口标识集合。 */
    fun hiddenEntryIdentifiers(context: Context): Set<String> {
        val stored = prefs(context).getStringSet(KEY_HIDDEN_ENTRIES, null) ?: return emptySet()
        return stored.filter { it.isNotEmpty() }.toSet()
    }

    /** 设置某个首页入口是否隐藏并立即持久化。 */
    fun setEntryIdentifierHidden(context: Context, identifier: String, hidden: Boolean) {
        if (identifier.isEmpty()) return
        val set = hiddenEntryIdentifiers(context).toMutableSet()
        if (hidden) set.add(identifier) else set.remove(identifier)
        prefs(context).edit().putStringSet(KEY_HIDDEN_ENTRIES, set).apply()
    }

    /** 悬浮「扫一扫」按钮是否隐藏。 */
    fun isFloatingScanButtonHidden(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FLOATING_HIDDEN, false)

    /** 设置悬浮「扫一扫」按钮是否隐藏并立即持久化。 */
    fun setFloatingScanButtonHidden(context: Context, hidden: Boolean) {
        prefs(context).edit().putBoolean(KEY_FLOATING_HIDDEN, hidden).apply()
    }

    /** 恢复全部入口与悬浮按钮为显示状态。 */
    fun resetAllSettings(context: Context) {
        prefs(context).edit()
            .remove(KEY_HIDDEN_ENTRIES)
            .remove(KEY_FLOATING_HIDDEN)
            .apply()
    }

    /** 保存最近一次结果会话，下次启动时恢复展示。 */
    fun saveResultSession(
        context: Context,
        items: List<QCDemoResultItem>,
        summary: String?,
        continuous: Boolean
    ) {
        val arr = JSONArray()
        for (item in items) arr.put(item.toJson())
        val session = JSONObject().apply {
            put("items", arr)
            put("summary", summary ?: "")
            put("continuous", continuous)
        }
        prefs(context).edit().putString(KEY_RESULT_SESSION, session.toString()).apply()
    }

    /** 读取最近一次结果会话；不存在或解析失败返回 null。 */
    fun restoreResultSession(context: Context): QCDemoResultSession? {
        val raw = prefs(context).getString(KEY_RESULT_SESSION, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("items") ?: return null
            val items = mutableListOf<QCDemoResultItem>()
            for (i in 0 until arr.length()) {
                QCDemoResultItem.fromJson(arr.optJSONObject(i))?.let { items.add(it) }
            }
            if (items.isEmpty()) return null
            val summary = obj.optString("summary", "")
            val continuous = obj.optBoolean("continuous", false)
            QCDemoResultSession(items, summary, continuous)
        } catch (e: Exception) {
            null
        }
    }

    /** 清除持久化的最近一次结果会话。 */
    fun clearResultSession(context: Context) {
        prefs(context).edit().remove(KEY_RESULT_SESSION).apply()
    }
}

/** 布局辅助：与 iOS QCDemoLayout.h 对应，限制宽屏内容最大宽度并判断两列布局阈值。 */
object QCDemoLayout {
    /** 内容区最大宽度（dp）。 */
    const val MAX_CONTENT_WIDTH_DP = 720f
    /** 首页分组卡片切换为两列布局的最小内容宽度（dp）。 */
    const val TWO_COLUMN_MIN_WIDTH_DP = 520f

    /**
     * 计算内容区左起点与宽度：窄屏铺满安全区，宽屏限制最大宽度并水平居中。
     * @param viewWidth 页面可用总宽度（像素）。
     * @param safeLeft 左侧安全区（像素）。
     * @param safeRight 右侧安全区（像素）。
     * @param horizontalInsetPx 窄屏左右边距（像素）。
     * @param density 屏幕密度。
     * @return Pair(左起点像素, 内容宽度像素)。
     */
    fun contentMetrics(
        viewWidth: Int,
        safeLeft: Int,
        safeRight: Int,
        horizontalInsetPx: Int,
        density: Float
    ): Pair<Int, Int> {
        val safeWidth = maxOf(viewWidth - safeLeft - safeRight, 0)
        val maxWidth = (MAX_CONTENT_WIDTH_DP * density).toInt()
        val contentWidth = minOf(maxOf(safeWidth - horizontalInsetPx * 2, 0), maxWidth)
        val left = safeLeft + (safeWidth - contentWidth) / 2
        return left to contentWidth
    }
}
/*
 * QCScannerEvents.kt
 * QcoreScanKit-Kotlin
 *
 * 扫描页进程内事件回调：用于连续扫描模式下宿主页面在不关闭扫描页的情况下实时收到每次识别结果，
 * 并可向当前扫描页回写提示文案（例如“已扫描 3 个，继续扫描下一个二维码”）。
 * 与 iOS 中重复触发 completion 回调及外部修改 scanner.hintText 的行为对应；
 * 仅在调用方显式写入 eventTag 时启用，不影响普通 startActivityForResult 接入方式。
 */
package com.qcorescankit.scanner

/** 扫码结果来源，对应 iOS QCScanResultSource。 */
enum class QCScanResultSource {
    /** 实时相机扫码或手动多码选码。 */
    CAMERA,
    /** 相册选图识别。 */
    ALBUM
}

/** 统一扫码回调事件，对应 iOS QCScanCallbackEvent。 */
enum class QCScanCallbackEvent {
    /** 识别成功，results 非空，source 区分来源。 */
    RESULTS,
    /** 用户取消或关闭扫码页，results 为 null，source 固定 CAMERA。 */
    CANCELLED
}

/**
 * 扫描页进程内事件总线（单活动扫描页模型）。
 *
 * 用法：
 * ```
 * QCScannerEvents.begin("demo.scan") { tag, result -> ... }
 * val intent = QCScannerActivity.createIntent(context, options)
 * QCScannerExtras.putEventTag(intent, "demo.scan")
 * launcher.launch(intent)
 * // 扫描页关闭后
 * QCScannerEvents.end("demo.scan")
 * ```
 */
object QCScannerEvents {

    /** 当前活动的扫描事件标识。 */
    @Volatile
    private var activeTag: String? = null

    /** 当前活动的结果监听器；参数依次为 eventTag 与结果对象。 */
    @Volatile
    private var resultListener: ((String, Any) -> Unit)? = null

    /** eventTag 到扫描页提示回写回调的映射。 */
    private val hintSinks = mutableMapOf<String, (String) -> Unit>()

    /**
     * 登记当前活动的扫描事件监听器，同名会覆盖旧监听。
     * @param tag 事件标识，与写入 Intent 的 eventTag 一致。
     * @param onResult 每次识别结果回调（主线程）。
     */
    @JvmStatic
    @Synchronized
    fun begin(tag: String, onResult: (String, Any) -> Unit) {
        if (tag.isEmpty()) return
        activeTag = tag
        resultListener = onResult
    }

    /**
     * 结束指定事件标识的监听，仅当标识匹配时清理，避免误清新一轮会话。
     * @param tag 事件标识。
     */
    @JvmStatic
    @Synchronized
    fun end(tag: String) {
        if (activeTag == tag) {
            activeTag = null
            resultListener = null
        }
    }

    /**
     * 扫描页发布一条识别结果；由 QCCameraScannerActivity 在主线程调用。
     * @param tag 扫描页携带的事件标识。
     * @param result 原始识别结果对象。
     */
    @JvmStatic
    fun publishResult(tag: String?, result: Any) {
        if (tag == null || tag.isEmpty()) return
        val callback = synchronized(this) {
            if (tag == activeTag) resultListener else null
        }
        try {
            callback?.invoke(tag, result)
        } catch (e: Exception) {
            // 宿主回调异常不应影响扫描页自身流程。
        }
    }

    /**
     * 扫描页登记提示文案回写回调。
     * @param tag 扫描页携带的事件标识。
     * @param sink 接收提示文案的回调。
     */
    @JvmStatic
    @Synchronized
    fun bindHintSink(tag: String, sink: (String) -> Unit) {
        if (tag.isEmpty()) return
        hintSinks[tag] = sink
    }

    /**
     * 扫描页销毁时注销提示文案回写回调。
     * @param tag 扫描页携带的事件标识。
     * @param sink 之前登记的回调实例，只有实例一致时才移除。
     */
    @JvmStatic
    @Synchronized
    fun unbindHintSink(tag: String, sink: ((String) -> Unit)?) {
        if (tag.isEmpty() || sink == null) return
        if (hintSinks[tag] === sink) hintSinks.remove(tag)
    }

    /**
     * 宿主向当前扫描页回写提示文案；由事件回调在主线程调用。
     * @param tag 事件标识。
     * @param text 新的提示文案。
     */
    @JvmStatic
    fun publishHint(tag: String, text: String) {
        val sink = synchronized(this) { hintSinks[tag] }
        try {
            sink?.invoke(text)
        } catch (e: Exception) {
            // 忽略宿主回写异常。
        }
    }

    /** 清空全部监听与提示回调，供 Demo 清空或测试使用。 */
    @JvmStatic
    @Synchronized
    fun reset() {
        activeTag = null
        resultListener = null
        hintSinks.clear()
    }
}
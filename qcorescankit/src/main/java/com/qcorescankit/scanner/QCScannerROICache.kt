/*
 * QCScannerROICache.kt
 * QcoreScanKit-Kotlin
 *
 * 扫描页跨帧 ROI 状态管理：维护不可读候选跟踪、运动预测与多帧最佳清晰度补丁缓存，
 * 负责 ROI 裁剪解码与最佳补丁回查。所有方法应在扫描页串行分析线程调用，内部无锁且不接触界面。
 * 等价移植自 iOS Scanner/QCScannerROICache.h/.m。
 */
package com.qcorescankit.scanner

import com.qcorescankit.core.api.QCQR
import com.qcorescankit.core.detector.QCDetectorEffort
import com.qcorescankit.core.detector.QCDetectorOptions
import com.qcorescankit.core.detector.QCDetectorResult
import com.qcorescankit.core.imageproc.QCGrayImage
import com.qcorescankit.core.imageproc.qcDownscaleArea
import kotlin.math.*

/**
 * 跨帧 ROI 跟踪条目：保存归一化区域、帧间速度、置信度与连续命中/丢失次数。
 * @param rect 归一化坐标下的预测区域（x/y/w/h 均在 0..1）。
 * @param velocity 归一化坐标下每帧中心位移速度（EMA 平滑）。
 * @param confidence 跟踪置信度，范围 0..1；命中递增、丢失衰减。
 * @param hitCount 连续命中次数。
 * @param missCount 连续丢失次数；达到上限后淘汰该跟踪条目。
 */
private data class QCScannerROITrack(
    var rect: QCFloatRect,
    var velocityX: Double = 0.0,
    var velocityY: Double = 0.0,
    var confidence: Double = 0.45,
    var hitCount: Int = 1,
    var missCount: Int = 0
)

/**
 * 多帧最佳 ROI 补丁：保存最近若干帧中清晰度最高的兴趣区域灰度块，限制尺寸与数量以控制内存。
 * @param normalizedRect 补丁在原始帧中的归一化坐标（含运动外扩边距）。
 * @param sharpness 清晰度评分（梯度能量，越大越清晰）。
 * @param lastFrameSerial 最近一次命中的帧序号。
 * @param image 裁剪后的灰度补丁（长边不超过 384 像素）。
 */
private data class QCScannerBestROIPatch(
    var normalizedRect: QCFloatRect,
    var sharpness: Double,
    var lastFrameSerial: Int,
    var image: QCGrayImage
)

/**
 * 跨帧 ROI 缓存管理器。
 * @param clockMs 当前时间提供者（毫秒），默认单调时钟；供测试注入。
 */
class QCScannerROICache(private val clockMs: () -> Double = { System.nanoTime() / 1_000_000.0 }) {
    /** 跨帧 ROI 跟踪条目（最多 3 个）。 */
    private val tracks = mutableListOf<QCScannerROITrack>()

    /** 多帧最佳清晰度 ROI 补丁（最多 3 个）。 */
    private val patches = mutableListOf<QCScannerBestROIPatch>()

    /** 连续无新候选帧计数，达到 3 帧清空候选区域。 */
    private var missFrameCount = 0

    /** 视频帧序号，用于补丁过期淘汰。 */
    private var frameSerial = 0

    /** 当前保留的候选区域数量（最多 3 个）。 */
    val trackCount: Int get() = tracks.size

    /** 当前保留的最佳补丁数量（最多 3 个）。 */
    val patchCount: Int get() = patches.size

    /** 帧序号递增，用于补丁过期淘汰；每个视频帧调用一次。 */
    fun advanceFrame() {
        frameSerial += 1
    }

    /** 清空候选区域并复位连续无候选计数。 */
    fun clearTracks() {
        tracks.clear()
        missFrameCount = 0
    }

    /** 清空最佳清晰度补丁缓存。 */
    fun clearPatches() {
        patches.clear()
    }

    /** 清空候选区域、补丁缓存与计数（识别成功或重新开始扫描时调用）。 */
    fun clearAll() {
        clearTracks()
        clearPatches()
    }

    /**
     * 尝试用上一帧缓存的候选 ROI 解码当前帧：裁剪候选区域并提升到至少 Balanced 档，受帧预算限制。
     * @param gray 当前帧灰度图像。
     * @param baseOptions 当前帧基础选项（含总时间预算）。
     * @param frameStartMs 当前帧开始处理的绝对时间（毫秒，与 clockMs 同一时钟）。
     * @param totalBudgetMs 当前帧总时间预算（毫秒）。
     * @return 解码成功且坐标已映射回原图的结果；否则返回 null。
     */
    fun decodeCachedROIsForGray(
        gray: QCGrayImage,
        baseOptions: QCDetectorOptions,
        frameStartMs: Double,
        totalBudgetMs: Double
    ): QCDetectorResult? {
        if (gray.width <= 0 || gray.height <= 0 || tracks.isEmpty()) return null
        val elapsedMs = clockMs() - frameStartMs
        val remainingMs = totalBudgetMs - elapsedMs
        if (remainingMs <= 4.0) return null
        // ROI 尝试最多使用帧预算的 35%（且不超过 80ms），为当前帧全图识别保留足够时间。
        val roiBudgetMs = min(remainingMs * 0.35, 80.0)
        if (roiBudgetMs < 4.0) return null
        val roiDeadline = clockMs() + roiBudgetMs
        var roiOptions = baseOptions.copy(
            multi = false,
            maxResults = 1,
            returnUnreadableDetections = false
        )
        if (roiOptions.effort == QCDetectorEffort.FAST) {
            roiOptions = roiOptions.copy(effort = QCDetectorEffort.BALANCED)
        }
        // 按置信度从高到低尝试；高置信/连续命中候选优先占用有限的 ROI 时间预算。
        val sortedTracks = tracks.sortedWith(
            compareByDescending<QCScannerROITrack> { it.confidence }.thenByDescending { it.hitCount }
        )
        var patchAttempts = 0
        for (track in sortedTracks) {
            val leftMs = roiDeadline - clockMs()
            if (leftMs <= 2.0) break
            // 根据运动速度追加安全边距，覆盖帧间位移与倾斜变化；限制在 3%~12% 避免引入过多背景。
            val speed = hypot(track.velocityX, track.velocityY)
            var margin = min(0.12, max(0.03, speed * 1.5))
            if (track.missCount > 0) {
                margin = min(0.16, margin + 0.03 * track.missCount)
            }
            val norm = qcExpandNormalizedRect(track.rect, margin)
            if (norm.isEmpty) continue
            var x0 = floor(norm.x * gray.width).toInt()
            var y0 = floor(norm.y * gray.height).toInt()
            var x1 = ceil(norm.maxX * gray.width).toInt()
            var y1 = ceil(norm.maxY * gray.height).toInt()
            if (x0 < 0) x0 = 0
            if (y0 < 0) y0 = 0
            if (x1 > gray.width) x1 = gray.width
            if (y1 > gray.height) y1 = gray.height
            if (x1 - x0 < 12 || y1 - y0 < 12) continue
            val crop = gray.crop(x0, y0, x1, y1)
            if (crop.isEmpty) continue
            roiOptions = roiOptions.copy(timeBudgetMs = leftMs)
            val result = try {
                QCQR.decodeGray(crop, roiOptions)
            } catch (e: Exception) {
                null
            }
            if (result != null && result.decoded) {
                return qcResultByOffset(result, x0, y0)
            }
            // 当前帧 ROI 可能因运动模糊/抖动退化：复用最近几帧清晰度最高的同区域补丁再试一次。
            if (patchAttempts < 2) {
                patchAttempts++
                val cachedResult = decodeBestCachedPatchForNormRect(norm, gray, roiOptions, roiDeadline)
                if (cachedResult != null && cachedResult.decoded) {
                    return cachedResult
                }
            }
        }
        return null
    }

    /**
     * 使用当前帧未解码候选更新跨帧 ROI 缓存；连续 3 帧无新候选时清空缓存，避免陈旧区域影响实时性。
     * @param results 当前帧检测结果列表。
     * @param gray 当前帧灰度图像。
     */
    fun updateTracksWithResults(results: List<QCDetectorResult>?, gray: QCGrayImage?) {
        val candidates = qcNormalizedROIsFromResults(results, gray)
        // mutableListOf 中条目允许被多个候选列表引用并移除，使用 identity 语义由 remove 的 equals 保证。
        val unmatched = tracks.toMutableList()
        val updated = mutableListOf<QCScannerROITrack>()

        // 1. 将当前帧候选与已有跟踪按 IoU 关联：命中则 EMA 平滑位置/尺寸并更新速度与置信度。
        for (cand in candidates) {
            var best: QCScannerROITrack? = null
            var bestIoU = 0.0
            for (track in unmatched) {
                val iou = qcRectIoU(cand, track.rect)
                if (iou > bestIoU) {
                    bestIoU = iou
                    best = track
                }
            }
            if (best != null && bestIoU >= 0.12) {
                val old = best.rect
                val oldCx = old.centerX
                val oldCy = old.centerY
                val newCx = cand.centerX
                val newCy = cand.centerY
                // 位置与尺寸 EMA 平滑，抑制单帧抖动；速度按中心位移做 EMA 平滑并限幅。
                val alpha = 0.45
                val cx = oldCx + (newCx - oldCx) * alpha
                val cy = oldCy + (newCy - oldCy) * alpha
                val w = old.width + (cand.width - old.width) * alpha
                val h = old.height + (cand.height - old.height) * alpha
                best.rect = qcClampNormalizedRect(QCFloatRect(cx - w * 0.5, cy - h * 0.5, w, h))
                var vx = best.velocityX * 0.55 + (newCx - oldCx) * 0.45
                var vy = best.velocityY * 0.55 + (newCy - oldCy) * 0.45
                vx = vx.coerceIn(-0.08, 0.08)
                vy = vy.coerceIn(-0.08, 0.08)
                best.velocityX = vx
                best.velocityY = vy
                best.confidence = min(1.0, best.confidence + 0.18 + 0.10 * bestIoU)
                best.hitCount += 1
                best.missCount = 0
                updated.add(best)
                unmatched.remove(best)
            } else {
                updated.add(QCScannerROITrack(rect = cand))
            }
        }

        // 2. 未命中的条目按速度做一帧运动外推并衰减置信度；连续丢失超过 2 帧后淘汰。
        for (track in unmatched) {
            track.missCount += 1
            val vx = track.velocityX.coerceIn(-0.06, 0.06)
            val vy = track.velocityY.coerceIn(-0.06, 0.06)
            val predicted = QCFloatRect(track.rect.x + vx, track.rect.y + vy, track.rect.width, track.rect.height)
            track.rect = qcClampNormalizedRect(predicted)
            track.velocityX = vx
            track.velocityY = vy
            track.confidence *= 0.82
            if (track.missCount <= 2 && track.confidence >= 0.15 && !track.rect.isEmpty) {
                updated.add(track)
            }
        }

        // 3. 保留置信度最高的最多 3 个候选区域，避免 ROI 尝试发散。
        updated.sortWith(compareByDescending<QCScannerROITrack> { it.confidence }.thenByDescending { it.hitCount })
        while (updated.size > 3) updated.removeAt(updated.size - 1)
        tracks.clear()
        tracks.addAll(updated)
        if (candidates.isNotEmpty()) {
            missFrameCount = 0
        } else if (tracks.isNotEmpty()) {
            missFrameCount += 1
            if (missFrameCount >= 3) {
                tracks.clear()
                missFrameCount = 0
            }
        } else {
            missFrameCount = 0
        }
    }

    /**
     * 更新多帧最佳 ROI 补丁缓存：对当前帧每个候选区域裁剪并计算清晰度，只保留更清晰的版本。
     * 缓存上限 3 个、单个补丁长边不超过 384 像素、超过 6 帧未命中即淘汰，保证内存与耗时可控。
     * @param gray 当前帧灰度图像。
     * @param reuseEnabled 是否启用跨帧复用；为 false 时不保留补丁。
     */
    fun updatePatchesWithGray(gray: QCGrayImage?, reuseEnabled: Boolean) {
        if (!reuseEnabled || gray == null || gray.width <= 0 || gray.height <= 0) return
        if (tracks.isEmpty()) {
            patches.clear()
            return
        }
        // 淘汰超过 6 帧未命中的历史补丁。
        patches.removeAll { frameSerial - it.lastFrameSerial > 6 }

        for (track in tracks) {
            val speed = hypot(track.velocityX, track.velocityY)
            val margin = min(0.12, max(0.03, speed * 1.5))
            val norm = qcExpandNormalizedRect(track.rect, margin)
            if (norm.isEmpty) continue
            var x0 = floor(norm.x * gray.width).toInt()
            var y0 = floor(norm.y * gray.height).toInt()
            var x1 = ceil(norm.maxX * gray.width).toInt()
            var y1 = ceil(norm.maxY * gray.height).toInt()
            x0 = x0.coerceAtLeast(0)
            y0 = y0.coerceAtLeast(0)
            x1 = x1.coerceAtMost(gray.width)
            y1 = y1.coerceAtMost(gray.height)
            if (x1 - x0 < 12 || y1 - y0 < 12) continue
            var crop = gray.crop(x0, y0, x1, y1)
            if (crop.isEmpty) continue
            val maxSide = max(crop.width, crop.height)
            if (maxSide > 384) {
                val scale = 384.0 / maxSide.toDouble()
                val small = qcDownscaleArea(crop, scale)
                if (!small.isEmpty) crop = small
            }
            val sharpness = qcPatchSharpness(crop)
            if (sharpness <= 0.0) continue
            var best: QCScannerBestROIPatch? = null
            for (patch in patches) {
                if (qcRectIoU(norm, patch.normalizedRect) >= 0.25) {
                    best = patch
                    break
                }
            }
            if (best != null) {
                best.lastFrameSerial = frameSerial
                if (sharpness > best.sharpness * 1.02) {
                    // 仅在清晰度明显提升时替换，抑制噪声帧覆盖最佳帧。
                    best.normalizedRect = norm
                    best.sharpness = sharpness
                    best.image = crop
                }
            } else {
                patches.add(QCScannerBestROIPatch(norm, sharpness, frameSerial, crop))
            }
        }
        // 最多保留清晰度最高的 3 个补丁。
        patches.sortByDescending { it.sharpness }
        while (patches.size > 3) patches.removeAt(patches.size - 1)
    }

    /**
     * 尝试用最近若干帧缓存的最佳清晰度 ROI 补丁解码；仅在当前帧 ROI 解码失败后占用少量剩余预算。
     * @param norm 当前 ROI（已含运动外扩）的归一化矩形。
     * @param targetGray 当前帧灰度图，用于坐标映射。
     * @param roiOptions 已提升至 Balanced 的 ROI 选项。
     * @param deadline 当前 ROI 阶段截止时间（毫秒）。
     * @return 解码成功且坐标映射回当前帧的结果；否则 null。
     */
    private fun decodeBestCachedPatchForNormRect(
        norm: QCFloatRect,
        targetGray: QCGrayImage,
        roiOptions: QCDetectorOptions,
        deadline: Double
    ): QCDetectorResult? {
        if (patches.isEmpty()) return null
        var best: QCScannerBestROIPatch? = null
        var bestIoU = 0.0
        for (patch in patches) {
            if (patch.image.isEmpty) continue
            val iou = qcRectIoU(norm, patch.normalizedRect)
            if (iou > bestIoU) {
                bestIoU = iou
                best = patch
            }
        }
        if (best == null || bestIoU < 0.25) return null
        val leftMs = deadline - clockMs()
        if (leftMs <= 6.0) return null
        val patchOptions = roiOptions.copy(
            returnUnreadableDetections = false,
            timeBudgetMs = min(leftMs, 30.0)
        )
        val result = try {
            QCQR.decodeGray(best.image, patchOptions)
        } catch (e: Exception) {
            null
        }
        if (result != null && result.decoded) {
            // 补丁图像按 best.normalizedRect 裁剪（可能经过等比缩放），必须用该矩形映射回当前帧；
            // 使用当前 ROI 的 norm 会在两者位置不完全重合（IoU 0.25~1.0）时产生坐标偏移。
            return qcResultMappedFromPatch(
                result,
                best.image.width,
                best.image.height,
                best.normalizedRect,
                targetGray
            )
        }
        return null
    }
}
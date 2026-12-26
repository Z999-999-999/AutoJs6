package org.autojs.feature.yolo

import java.util.Locale
import kotlin.math.exp

/**
 * Script-side YOLO configuration. Mirrors the familiar
 * getDefaultConfig(modelName, inputSize, conf, iou, bindCpu, useVulkan, labels)
 * call shape; labels order must match the training class order.
 */
data class YoloConfig(
    val modelName: String = "yolov8s-640",
    val inputSize: Int = 640,
    val confThreshold: Float = 0.25f,
    val iouThreshold: Float = 0.35f,
    val bindCpu: BindCpu = BindCpu.ALL,
    val useVulkanCompute: VulkanMode = VulkanMode.OFF,
    val labels: List<String> = emptyList(),
    val numThreads: Int = 4,
    /**
     * How the source bitmap is fitted into the square model input.
     * [PreprocessMode.LETTERBOX] is the YOLO training convention
     * (aspect preserved, gray-114 padding). [PreprocessMode.STRETCH]
     * resizes directly to `inputSize x inputSize`, which is what some
     * closed-source automation plugins do; a model trained/exported
     * against stretched full-screen screenshots can score near zero
     * under letterbox (portrait screenshots shrink and shift), so the
     * mode is selectable per config instead of compiled in.
     */
    val preprocessMode: PreprocessMode = PreprocessMode.LETTERBOX,
    /**
     * Channel plane order fed to the model. [ChannelOrder.RGB] is the
     * Ultralytics/pnnx convention; some NCNN exports and plugins feed
     * BGR, so this is selectable for the same reason as above.
     */
    val channelOrder: ChannelOrder = ChannelOrder.RGB,
    /**
     * NCNN FP16 arithmetic (compute in FP16 where supported). Optional
     * script key `useFp16Arithmetic`, default off: it can shift
     * confidences slightly, so enable only after checking detections
     * on the target model/device. FP16 storage stays as before.
     * zh-CN: NCNN FP16 运算, 脚本可选键 useFp16Arithmetic, 默认关;
     * 可能轻微漂移置信度, 需在目标模型/真机核对检出后再开.
     */
    val useFp16Arithmetic: Boolean = false,
    /**
     * Debug diagnostics: per-stage timing log and raw-output stats on
     * every detection. Default off; raw stats are then only computed
     * when a detection returns zero boxes (the dets=0 failure mode).
     * zh-CN: 调试诊断 (分段计时 + 每帧原始输出统计), 默认关;
     * 关闭时仅 dets=0 才计算 RawStats.
     */
    val debug: Boolean = false,
) {
    enum class BindCpu { ALL, BIG, LITTLE }
    enum class VulkanMode { OFF, ON, AUTO }
    enum class PreprocessMode { LETTERBOX, STRETCH }
    enum class ChannelOrder { RGB, BGR }

    companion object {
        fun defaultConfig(
            modelName: String,
            inputSize: Int,
            confThreshold: Float,
            iouThreshold: Float,
            bindCpu: String,
            useVulkanCompute: Int,
            labels: List<String>,
        ): YoloConfig = YoloConfig(
            modelName = modelName,
            inputSize = inputSize,
            confThreshold = confThreshold,
            iouThreshold = iouThreshold,
            bindCpu = runCatching { BindCpu.valueOf(bindCpu.uppercase()) }
                .getOrDefault(BindCpu.ALL),
            useVulkanCompute = if (useVulkanCompute == 1) VulkanMode.ON else VulkanMode.OFF,
            labels = labels,
        )
    }
}

data class YoloDetection(
    val name: String,
    val classId: Int,
    val confidence: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

/**
 * Decodes raw YOLOv8/YOLO11 detect output of shape (4 + nc, anchors)
 * in letterboxed input coordinates, then maps boxes back to the
 * original image size and applies class-wise NMS.
 */
object YoloDecoder {
    fun decode(
        raw: FloatArray,
        channels: Int,
        anchors: Int,
        config: YoloConfig,
        scale: Float,
        padX: Float,
        padY: Float,
        imageWidth: Int,
        imageHeight: Int,
        classFilter: Set<String> = emptySet(),
    ): List<YoloDetection> = decode(
        raw, channels, anchors, config, scale, scale, padX, padY,
        imageWidth, imageHeight, classFilter,
    )

    /**
     * [scaleX]/[scaleY] are the per-axis factors that mapped original
     * image pixels into model-input pixels (equal for letterbox,
     * different for stretch); [padX]/[padY] are the letterbox offsets
     * in model-input pixels (0 for stretch).
     */
    fun decode(
        raw: FloatArray,
        channels: Int,
        anchors: Int,
        config: YoloConfig,
        scaleX: Float,
        scaleY: Float,
        padX: Float,
        padY: Float,
        imageWidth: Int,
        imageHeight: Int,
        classFilter: Set<String> = emptySet(),
    ): List<YoloDetection> {
        val numClasses = channels - 4
        require(numClasses > 0) { "Invalid YOLO output channels: $channels" }
        require(raw.size >= channels * anchors) { "Raw output too small" }

        val candidates = ArrayList<YoloDetection>()
        for (a in 0 until anchors) {
            var bestClass = -1
            var bestScore = config.confThreshold
            for (c in 0 until numClasses) {
                val score = raw[(4 + c) * anchors + a]
                if (score > bestScore) {
                    bestScore = score
                    bestClass = c
                }
            }
            if (bestClass < 0) continue
            val name = config.labels.getOrElse(bestClass) { bestClass.toString() }
            if (classFilter.isNotEmpty() && name !in classFilter) continue

            val cx = raw[a]
            val cy = raw[anchors + a]
            val w = raw[2 * anchors + a]
            val h = raw[3 * anchors + a]
            val left = ((cx - w / 2f) - padX) / scaleX
            val top = ((cy - h / 2f) - padY) / scaleY
            val right = ((cx + w / 2f) - padX) / scaleX
            val bottom = ((cy + h / 2f) - padY) / scaleY
            candidates += YoloDetection(
                name = name,
                classId = bestClass,
                confidence = bestScore,
                left = left.coerceIn(0f, imageWidth.toFloat()),
                top = top.coerceIn(0f, imageHeight.toFloat()),
                right = right.coerceIn(0f, imageWidth.toFloat()),
                bottom = bottom.coerceIn(0f, imageHeight.toFloat()),
            )
        }
        return nms(candidates, config.iouThreshold)
    }

    fun nms(detections: List<YoloDetection>, iouThreshold: Float): List<YoloDetection> {
        val sorted = detections.sortedByDescending { it.confidence }
        val kept = ArrayList<YoloDetection>()
        for (det in sorted) {
            val suppressed = kept.any {
                it.classId == det.classId && iou(it, det) > iouThreshold
            }
            if (!suppressed) kept += det
        }
        return kept
    }

    private fun iou(a: YoloDetection, b: YoloDetection): Float {
        val left = maxOf(a.left, b.left)
        val top = maxOf(a.top, b.top)
        val right = minOf(a.right, b.right)
        val bottom = minOf(a.bottom, b.bottom)
        val interW = (right - left).coerceAtLeast(0f)
        val interH = (bottom - top).coerceAtLeast(0f)
        val inter = interW * interH
        if (inter <= 0f) return 0f
        val areaA = (a.right - a.left) * (a.bottom - a.top)
        val areaB = (b.right - b.left) * (b.bottom - b.top)
        return inter / (areaA + areaB - inter)
    }
}

/**
 * Class-score normalisation for exports that strip the sigmoid.
 *
 * A standard YOLOv8/YOLO11 detect head emits probabilities in 0..1.
 * Some NCNN exports drop the final sigmoid, leaving raw logits
 * (confident detections > 0, background << 0); comparing those
 * against a 0.25 probability threshold silently misbehaves. When any
 * class score is clearly outside 0..1, [applySigmoidIfLogits]
 * sigmoid-transforms the class channels of [raw] in place (callers
 * pass a copy when the original must be kept) and returns true.
 * Scores already inside 0..1 are left untouched: there is no evidence
 * they are logits, and sigmoid would inflate near-zero scores.
 */
object YoloScores {
    fun looksLikeLogits(raw: FloatArray, channels: Int, anchors: Int): Boolean {
        for (c in 4 until channels) {
            val base = c * anchors
            for (a in 0 until anchors) {
                val v = raw[base + a]
                if (v < -0.001f || v > 1.001f) return true
            }
        }
        return false
    }

    fun applySigmoidIfLogits(raw: FloatArray, channels: Int, anchors: Int): Boolean {
        if (!looksLikeLogits(raw, channels, anchors)) return false
        for (c in 4 until channels) {
            val base = c * anchors
            for (a in 0 until anchors) {
                raw[base + a] = 1f / (1f + exp(-raw[base + a]))
            }
        }
        return true
    }
}

/**
 * One-shot diagnostic summary of a raw model output, for the
 * "inference runs but dets=0" failure mode (real device 2026-12-21:
 * Douyin UI screenshot, 4-class model, zero detections even at
 * conf 0.01). The summary distinguishes the candidate causes in a
 * single retest:
 *
 *  - shape/orientation: [shape] plus per-channel ranges; cx/cy/w/h
 *    channels should span roughly 0..inputSize, class channels 0..1.
 *    A class channel spanning 0..640 (or cx spanning 0..1) means the
 *    output layout was oriented wrong.
 *  - stripped sigmoid: class scores outside 0..1 (see [YoloScores]).
 *  - preprocessing: input plane ranges/means show what was actually
 *    fed (all-pad or all-zero planes, swapped channel means), and
 *    [preprocess] records letterbox/stretch + RGB/BGR.
 *  - genuinely low scores: top-5 raw class scores with their boxes
 *    show how far the best anchor was from the threshold.
 */
object YoloRawStats {
    fun summarize(
        shape: IntArray,
        raw: FloatArray,
        channels: Int,
        anchors: Int,
        labels: List<String>,
        input: FloatArray?,
        inputSize: Int,
        preprocess: String,
        sigmoidApplied: Boolean,
    ): String {
        val out = StringBuilder()
        out.append("yoloRaw shape=").append(shape.contentToString())
            .append(" channels=").append(channels)
            .append(" anchors=").append(anchors)
            .append(" preprocess=").append(preprocess)
            .append(" sigmoidApplied=").append(sigmoidApplied)
        if (input != null && inputSize > 0 && input.size >= 3 * inputSize * inputSize) {
            val plane = inputSize * inputSize
            for (c in 0 until 3) {
                var min = Float.POSITIVE_INFINITY
                var max = Float.NEGATIVE_INFINITY
                var sum = 0.0
                for (i in 0 until plane) {
                    val v = input[c * plane + i]
                    if (v < min) min = v
                    if (v > max) max = v
                    sum += v
                }
                out.append("\n input plane").append(c)
                    .append(" min=").append(fmt(min))
                    .append(" max=").append(fmt(max))
                    .append(" mean=").append(fmt((sum / plane).toFloat()))
            }
        }
        var nanCount = 0
        var infCount = 0
        val channelNames = listOf("cx", "cy", "w", "h")
        for (c in 0 until channels) {
            var min = Float.POSITIVE_INFINITY
            var max = Float.NEGATIVE_INFINITY
            var sum = 0.0
            var finite = 0
            val base = c * anchors
            for (a in 0 until anchors) {
                val v = raw[base + a]
                when {
                    v.isNaN() -> nanCount++
                    v.isInfinite() -> infCount++
                    else -> {
                        if (v < min) min = v
                        if (v > max) max = v
                        sum += v
                        finite++
                    }
                }
            }
            val name = if (c < 4) channelNames[c]
                else labels.getOrElse(c - 4) { "class${c - 4}" }
            out.append("\n ch").append(c).append('(').append(name).append(')')
                .append(" min=").append(fmt(min))
                .append(" max=").append(fmt(max))
                .append(" mean=").append(fmt(if (finite > 0) (sum / finite).toFloat() else Float.NaN))
        }
        if (nanCount > 0 || infCount > 0) {
            out.append("\n nonFinite nan=").append(nanCount)
                .append(" inf=").append(infCount)
        }
        // Top-5 anchors by best class score, with the raw box.
        val top = ArrayList<FloatArray>() // score, classId, anchor, cx, cy, w, h
        for (a in 0 until anchors) {
            var bestClass = -1
            var bestScore = Float.NEGATIVE_INFINITY
            for (c in 4 until channels) {
                val v = raw[c * anchors + a]
                if (!v.isNaN() && v > bestScore) {
                    bestScore = v
                    bestClass = c - 4
                }
            }
            if (bestClass < 0) continue
            val entry = floatArrayOf(
                bestScore, bestClass.toFloat(), a.toFloat(),
                raw[a], raw[anchors + a], raw[2 * anchors + a], raw[3 * anchors + a],
            )
            val insertAt = top.indexOfFirst { entry[0] > it[0] }
            when {
                insertAt >= 0 -> {
                    top.add(insertAt, entry)
                    if (top.size > 5) top.removeAt(top.lastIndex)
                }
                top.size < 5 -> top.add(entry)
            }
        }
        out.append("\n topScores:")
        for (e in top) {
            val label = labels.getOrElse(e[1].toInt()) { e[1].toInt().toString() }
            out.append("\n  ").append(label)
                .append(" score=").append(fmt(e[0]))
                .append(" anchor=").append(e[2].toInt())
                .append(" cx=").append(fmt(e[3]))
                .append(" cy=").append(fmt(e[4]))
                .append(" w=").append(fmt(e[5]))
                .append(" h=").append(fmt(e[6]))
        }
        return out.toString()
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.4g", v)
}

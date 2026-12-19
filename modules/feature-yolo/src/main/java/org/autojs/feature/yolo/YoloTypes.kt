package org.autojs.feature.yolo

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
) {
    enum class BindCpu { ALL, BIG, LITTLE }
    enum class VulkanMode { OFF, ON, AUTO }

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
            val left = ((cx - w / 2f) - padX) / scale
            val top = ((cy - h / 2f) - padY) / scale
            val right = ((cx + w / 2f) - padX) / scale
            val bottom = ((cy + h / 2f) - padY) / scale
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

package org.autojs.feature.ocr

import kotlin.math.roundToInt

/**
 * DBNet detection post-processing in pure Kotlin (no OpenCV): threshold
 * the probability map, extract connected components, score each component
 * by its mean probability, expand boxes with the DB "unclip" rule, and
 * sort into reading order.
 *
 * Deliberate simplification vs. PaddleOCR's reference implementation:
 * boxes are axis-aligned bounding boxes of each component instead of
 * minimum-area rotated rectangles, and unclip expansion is applied
 * symmetrically to the bounding box. That is exact enough for the
 * near-horizontal screen text this module targets; strongly rotated
 * text will get a looser box (recognition still runs on the crop).
 * Rotated-box support is a device-validation follow-up, see README.md.
 *
 * All coordinates are in probability-map pixels; the engine maps them
 * back to original image coordinates.
 */
object DbNetPostProcess {

    /** Axis-aligned text box in probability-map coordinates. */
    data class DetBox(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        /** Mean DBNet probability inside the component, 0..1. */
        val score: Float,
    ) {
        val right: Int get() = x + width
        val bottom: Int get() = y + height
    }

    data class Params(
        /** Binarisation threshold on the probability map. */
        val threshold: Float = 0.2f,
        /** Minimum mean probability inside a component to keep the box. */
        val boxThreshold: Float = 0.45f,
        /** DB unclip expansion ratio; 1.0 disables expansion. */
        val unclipRatio: Float = 1.4f,
        /** Components whose shorter side is below this are discarded as noise. */
        val minSize: Int = 3,
        /** Hard cap on returned boxes (largest scores win). */
        val maxCandidates: Int = 1000,
    )

    /**
     * Extracts boxes from a row-major probability map of [width] x [height]
     * with values in 0..1 (values outside are clamped; NaN counts as 0).
     * Returned boxes are sorted in reading order (top-to-bottom lines,
     * left-to-right within a line).
     */
    fun extractBoxes(
        probabilityMap: FloatArray,
        width: Int,
        height: Int,
        params: Params = Params(),
    ): List<DetBox> {
        require(width > 0 && height > 0) { "invalid probability map size ${width}x$height" }
        require(probabilityMap.size >= width * height) {
            "probability map too small: ${probabilityMap.size} < ${width * height}"
        }

        val visited = BooleanArray(width * height)
        val stack = ArrayDeque<Int>()
        val boxes = ArrayList<DetBox>()

        for (start in 0 until width * height) {
            if (visited[start] || !isForeground(probabilityMap[start], params.threshold)) continue

            // Iterative flood fill (8-connectivity, like contour tracing):
            // diagonal strokes of one glyph/line stay in one component.
            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            var pixelCount = 0
            var probSum = 0.0
            stack.clear()
            stack.addLast(start)
            visited[start] = true
            while (stack.isNotEmpty()) {
                val index = stack.removeLast()
                val px = index % width
                val py = index / width
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py
                pixelCount++
                probSum += probabilityMap[index].coerceIn(0f, 1f)
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = px + dx
                        val ny = py + dy
                        if (nx !in 0 until width || ny !in 0 until height) continue
                        val nIndex = ny * width + nx
                        if (!visited[nIndex] &&
                            isForeground(probabilityMap[nIndex], params.threshold)
                        ) {
                            visited[nIndex] = true
                            stack.addLast(nIndex)
                        }
                    }
                }
            }

            val boxWidth = maxX - minX + 1
            val boxHeight = maxY - minY + 1
            if (minOf(boxWidth, boxHeight) < params.minSize) continue
            val score = (probSum / pixelCount).toFloat()
            if (score < params.boxThreshold) continue

            boxes += unclip(
                DetBox(minX, minY, boxWidth, boxHeight, score),
                ratio = params.unclipRatio,
                mapWidth = width,
                mapHeight = height,
            )
        }

        val capped = if (boxes.size > params.maxCandidates) {
            boxes.sortedByDescending { it.score }.take(params.maxCandidates)
        } else {
            boxes
        }
        return sortReadingOrder(capped)
    }

    private fun isForeground(probability: Float, threshold: Float): Boolean =
        probability.isFinite() && probability > threshold

    /**
     * DB unclip: expand the box outward by
     * `distance = boxArea * ratio / boxPerimeter`
     * (PaddleOCR's polygon formula: area/perimeter of the box polygon,
     * here the axis-aligned bounding box), clamped to the map bounds.
     * Using the component's foreground pixel count instead under-expands
     * long thin lines (fill ratio < 1), cropping glyph strokes.
     */
    private fun unclip(
        box: DetBox,
        ratio: Float,
        mapWidth: Int,
        mapHeight: Int,
    ): DetBox {
        if (ratio <= 1f) return box
        val perimeter = 2f * (box.width + box.height)
        if (perimeter <= 0f) return box
        val boxArea = box.width.toFloat() * box.height
        val distance = (boxArea * ratio / perimeter).roundToInt().coerceAtLeast(1)
        val x = (box.x - distance).coerceAtLeast(0)
        val y = (box.y - distance).coerceAtLeast(0)
        val right = (box.right + distance).coerceAtMost(mapWidth)
        val bottom = (box.bottom + distance).coerceAtMost(mapHeight)
        return DetBox(x, y, right - x, bottom - y, box.score)
    }

    /**
     * Reading order: group boxes whose vertical centres are within half
     * the taller box height into one line, lines top-to-bottom, boxes
     * left-to-right inside a line. Stable for equal keys.
     */
    fun sortReadingOrder(boxes: List<DetBox>): List<DetBox> {
        if (boxes.size < 2) return boxes
        val byTop = boxes.sortedWith(compareBy({ it.y }, { it.x }))
        val lines = ArrayList<MutableList<DetBox>>()
        for (box in byTop) {
            val centerY = box.y + box.height / 2f
            val line = lines.lastOrNull()
            val lineCenterY = line?.let { l -> l.map { it.y + it.height / 2f }.average().toFloat() }
            val tolerance = line?.let { l -> maxOf(l.maxOf { it.height }, box.height) / 2f }
            if (line != null && lineCenterY != null && tolerance != null &&
                kotlin.math.abs(centerY - lineCenterY) <= tolerance
            ) {
                line += box
            } else {
                lines += mutableListOf(box)
            }
        }
        return lines.flatMap { line -> line.sortedBy { it.x } }
    }
}

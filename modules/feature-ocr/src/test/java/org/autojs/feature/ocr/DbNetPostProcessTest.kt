package org.autojs.feature.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DbNetPostProcessTest {

    /** Probability map with filled rectangles of [value] on a zero background. */
    private fun mapWith(
        width: Int,
        height: Int,
        rects: List<IntArray>, // x, y, w, h
        value: Float = 0.95f,
    ): FloatArray {
        val map = FloatArray(width * height)
        for ((x, y, w, h) in rects) {
            for (row in y until y + h) {
                for (col in x until x + w) map[row * width + col] = value
            }
        }
        return map
    }

    private val noExpand = DbNetPostProcess.Params(unclipRatio = 1f)

    @Test
    fun `extracts one box per component in reading order`() {
        // Second line given first in the map layout sense: boxes must
        // still come back top line first, left-to-right within a line.
        val map = mapWith(
            100, 60,
            listOf(
                intArrayOf(50, 5, 30, 10),  // line 1, right
                intArrayOf(5, 5, 30, 10),   // line 1, left
                intArrayOf(5, 35, 40, 10),  // line 2
            ),
        )
        val boxes = DbNetPostProcess.extractBoxes(map, 100, 60, noExpand)
        assertEquals(3, boxes.size)
        assertEquals(5, boxes[0].x); assertEquals(5, boxes[0].y)
        assertEquals(50, boxes[1].x); assertEquals(5, boxes[1].y)
        assertEquals(5, boxes[2].x); assertEquals(35, boxes[2].y)
        assertEquals(30, boxes[0].width)
        assertEquals(10, boxes[0].height)
        assertTrue(boxes.all { it.score > 0.9f })
    }

    @Test
    fun `low probability and tiny components are filtered`() {
        val faint = mapWith(50, 50, listOf(intArrayOf(5, 5, 20, 10)), value = 0.4f)
        // Above binarisation threshold 0.2 but below box threshold 0.45.
        assertTrue(DbNetPostProcess.extractBoxes(faint, 50, 50, noExpand).isEmpty())

        val tiny = mapWith(50, 50, listOf(intArrayOf(5, 5, 20, 2)))
        assertTrue(DbNetPostProcess.extractBoxes(tiny, 50, 50, noExpand).isEmpty())

        val empty = FloatArray(50 * 50)
        assertTrue(DbNetPostProcess.extractBoxes(empty, 50, 50, noExpand).isEmpty())
    }

    @Test
    fun `diagonally touching pixels form one component`() {
        val map = FloatArray(20 * 20)
        for (i in 0 until 10) {
            // 2px-thick diagonal stroke.
            map[(2 + i) * 20 + (2 + i)] = 0.95f
            map[(3 + i) * 20 + (2 + i)] = 0.95f
            map[(2 + i) * 20 + (3 + i)] = 0.95f
        }
        val boxes = DbNetPostProcess.extractBoxes(map, 20, 20, noExpand)
        assertEquals(1, boxes.size)
    }

    @Test
    fun `unclip expands box and clamps to map bounds`() {
        val map = mapWith(100, 60, listOf(intArrayOf(0, 20, 40, 10)))
        val boxes = DbNetPostProcess.extractBoxes(
            map, 100, 60, DbNetPostProcess.Params(unclipRatio = 1.5f)
        )
        assertEquals(1, boxes.size)
        val box = boxes.single()
        assertEquals(0, box.x) // clamped at left edge
        assertTrue(box.width > 40)
        assertTrue(box.y < 20 && box.height > 10)
        assertTrue(box.right <= 100 && box.bottom <= 60)
    }

    @Test
    fun `nan probabilities count as background`() {
        val map = mapWith(50, 50, listOf(intArrayOf(5, 5, 20, 10)))
        map[0] = Float.NaN
        map[7 * 50 + 10] = Float.NaN // hole inside the rectangle
        val boxes = DbNetPostProcess.extractBoxes(map, 50, 50, noExpand)
        assertEquals(1, boxes.size)
    }
}

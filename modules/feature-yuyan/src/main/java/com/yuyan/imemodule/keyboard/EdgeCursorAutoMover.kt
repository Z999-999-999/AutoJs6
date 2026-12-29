package com.yuyan.imemodule.keyboard

import android.os.Handler
import android.os.Looper

/**
 * 移光标手势的边缘停驻连续移动：手指停在左右边缘后按节奏回调方向，加速到上限后匀速。
 */
class EdgeCursorAutoMover(private val onMove: (dir: Int, x: Float) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    var dir = 0
        private set
    var anchorX = 0f
        private set
    var running = false
        private set
    private var interval = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (dir == 0) return
            running = true
            onMove(dir, anchorX)
            interval = (interval - EDGE_ACCEL_STEP_MS).coerceAtLeast(EDGE_MIN_INTERVAL_MS)
            handler.postDelayed(this, interval)
        }
    }

    fun update(x: Float, width: Int, density: Float) {
        if (width <= 0) {
            cancel()
            return
        }
        val enterZone = maxOf(width * EDGE_ENTER_FRACTION, EDGE_ENTER_MIN_DP * density)
        val exitZone = maxOf(width * EDGE_EXIT_FRACTION, EDGE_EXIT_MIN_DP * density)
        val inLeft = if (dir == -1) x <= exitZone else x <= enterZone
        val inRight = if (dir == 1) x >= width - exitZone else x >= width - enterZone
        val newDir = when {
            inLeft -> -1
            inRight -> 1
            else -> 0
        }
        if (newDir == 0) {
            if (dir != 0) cancel()
            return
        }
        anchorX = x
        if (newDir == dir) return
        cancel()
        dir = newDir
        interval = EDGE_START_INTERVAL_MS
        handler.postDelayed(tick, EDGE_DWELL_MS)
    }

    fun cancel() {
        dir = 0
        anchorX = 0f
        interval = 0L
        running = false
        handler.removeCallbacks(tick)
    }

    private companion object {
        private const val EDGE_ENTER_FRACTION = 0.14f
        private const val EDGE_ENTER_MIN_DP = 44f
        private const val EDGE_EXIT_FRACTION = 0.24f
        private const val EDGE_EXIT_MIN_DP = 80f
        private const val EDGE_DWELL_MS = 120L
        private const val EDGE_START_INTERVAL_MS = 70L
        private const val EDGE_MIN_INTERVAL_MS = 35L
        private const val EDGE_ACCEL_STEP_MS = 5L
    }
}

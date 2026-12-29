package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.yuyan.imemodule.R

abstract class AnimatedPreviewView(context: Context) : View(context) {

    protected val density = resources.displayMetrics.density
    protected val scaledDensity = resources.displayMetrics.scaledDensity

    private var playing = false
    private var animating = false
    private var animStart = 0L
    protected var elapsedMs = 0L
        private set
    internal var onRequestActivate: (() -> Unit)? = null

    val isPlaying: Boolean
        get() = playing

    /** 一轮动画的总时长（毫秒）。 */
    protected abstract val cycleDurationMs: Long

    /** 是否循环播放；否则只播放一遍并停在最后一帧。 */
    protected open val loop: Boolean = true

    /** 是否响应点击播放 / 重播；子类可关闭点击交互（仅由页面调整触发播放）。 */
    protected open val tapEnabled: Boolean = true

    /** 未播放时静止展示的时间点（毫秒），用于显示有代表性的静止画面。 */
    protected open fun idleTimeMs(): Long = 0L

    protected abstract fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long)

    /** 返回 true 表示点击已被预览消费（例如点击候选跳到后续阶段）。 */
    protected open fun onPreviewClick(x: Float, y: Float, elapsed: Long): Boolean = false

    init {
        isClickable = true
        contentDescription = context.getString(R.string.preview_tap_to_replay)
    }

    protected fun dp(value: Float): Float = value * density

    /** 从头播放动画；由页面在用户调整对应条目或点击预览时调用。 */
    fun play() {
        playing = true
        elapsedMs = 0L
        animStart = SystemClock.uptimeMillis()
        invalidate()
        startLoopIfVisible()
    }

    /** 停止动画并回到静止展示帧。 */
    fun stop() {
        playing = false
        stopLoop()
        elapsedMs = idleTimeMs().coerceIn(0L, cycleDurationMs)
        invalidate()
    }

    /** 属性变化时刷新：播放中则从头播放，未播放则只更新静止展示帧。 */
    fun restart() {
        if (playing) {
            elapsedMs = 0L
            animStart = SystemClock.uptimeMillis()
            invalidate()
            startLoopIfVisible()
        } else {
            stopLoop()
            elapsedMs = idleTimeMs().coerceIn(0L, cycleDurationMs)
            invalidate()
        }
    }

    fun seekTo(ms: Long) {
        val target = ms.coerceIn(0L, cycleDurationMs)
        elapsedMs = target
        invalidate()
        if (playing) {
            animStart = SystemClock.uptimeMillis() - target
            startLoopIfVisible()
        }
    }

    private val frame = object : Runnable {
        override fun run() {
            if (!playing || !animating) return
            val elapsed = SystemClock.uptimeMillis() - animStart
            if (loop) {
                elapsedMs = if (cycleDurationMs > 0L) elapsed % cycleDurationMs else 0L
                invalidate()
                postOnAnimation(this)
            } else {
                elapsedMs = elapsed.coerceAtMost(cycleDurationMs)
                invalidate()
                if (elapsed >= cycleDurationMs) {
                    playing = false
                    animating = false
                } else {
                    postOnAnimation(this)
                }
            }
        }
    }

    protected fun startLoopIfVisible() {
        if (!playing || animating || cycleDurationMs <= 0L) return
        if (!isAttachedToWindow || windowVisibility != VISIBLE || visibility != VISIBLE) return
        if (!loop && elapsedMs >= cycleDurationMs) return
        animStart = SystemClock.uptimeMillis() - elapsedMs
        animating = true
        postOnAnimation(frame)
    }

    protected fun stopLoop() {
        animating = false
        removeCallbacks(frame)
    }

    private fun requestActivate() {
        val request = onRequestActivate
        if (request != null) request() else play()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!playing) {
            elapsedMs = idleTimeMs().coerceIn(0L, cycleDurationMs)
            invalidate()
        } else {
            startLoopIfVisible()
        }
    }

    override fun onDetachedFromWindow() {
        playing = false
        stopLoop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startLoopIfVisible() else stopLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) startLoopIfVisible() else stopLoop()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val time = if (playing) elapsedMs else idleTimeMs().coerceIn(0L, cycleDurationMs)
        elapsedMs = time
        onPreviewDraw(canvas, width.toFloat(), height.toFloat(), time)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!tapEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                if (!playing) {
                    requestActivate()
                } else if (!onPreviewClick(event.x, event.y, elapsedMs)) {
                    restart()
                }
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    protected fun drawFittedText(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        maxWidth: Float,
        paint: Paint
    ) {
        if (text.isEmpty() || maxWidth <= 0f) return
        val measured = paint.measureText(text)
        if (measured <= maxWidth) {
            canvas.drawText(text, x, baseline, paint)
            return
        }
        val savedAlign = paint.textAlign
        val savedScaleX = paint.textScaleX
        paint.textAlign = Paint.Align.LEFT
        paint.textScaleX = maxWidth / measured
        val startX = when (savedAlign) {
            Paint.Align.CENTER -> x - maxWidth / 2f
            Paint.Align.RIGHT -> x - maxWidth
            else -> x
        }
        canvas.drawText(text, startX, baseline, paint)
        paint.textScaleX = savedScaleX
        paint.textAlign = savedAlign
    }

    protected fun baselineForCenter(paint: Paint, centerY: Float): Float {
        val fm = paint.fontMetrics
        return centerY - (fm.ascent + fm.descent) / 2f
    }
}

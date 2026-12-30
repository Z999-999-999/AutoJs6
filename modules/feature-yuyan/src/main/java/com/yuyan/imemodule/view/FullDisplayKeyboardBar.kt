package com.yuyan.imemodule.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import com.yuyan.imemodule.R
import com.yuyan.imemodule.entity.keyboard.SoftKey
import com.yuyan.imemodule.manager.InputModeSwitcher
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.FullDisplayCenterMode
import com.yuyan.imemodule.prefs.behavior.FullDisplayKeyMode
import com.yuyan.imemodule.prefs.behavior.SkbMenuMode
import com.yuyan.imemodule.utils.InputMethodUtil
import com.yuyan.imemodule.keyboard.EdgeCursorAutoMover
import com.yuyan.imemodule.keyboard.InputView
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.keyboard.container.ClipBoardContainer
import com.yuyan.imemodule.singleton.EnvironmentSingleton
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.wrapContent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 全面屏键盘优化
 */
@SuppressLint("ViewConstructor")
class FullDisplayKeyboardBar(context: Context?, inputView: InputView) : LinearLayout(context) {

    private val mInputView: InputView = inputView
    private val mIVKeyLeft: ImageView
    private val mLLCenter: LinearLayout
    private val mIVKeyRight: ImageView
    private val mCenterModeMove: Boolean
    private var themeTextColor = Color.GRAY
    private var cursorSliderPos = 0.5f
    private var cursorSliderAlpha = 0f
    private var cursorFadeStart = 0L
    private val cursorTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorThumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorFadeRunnable = object : Runnable {
        override fun run() {
            val remain = 1f - (SystemClock.uptimeMillis() - cursorFadeStart) / CURSOR_SLIDER_FADE_MS.toFloat()
            cursorSliderAlpha = remain.coerceIn(0f, 1f)
            invalidate()
            if (remain > 0f) postOnAnimation(this)
        }
    }
    init {
        setWillNotDraw(false)
        setPadding(dp(20), dp(6), dp(20), dp(6))
        val fullDisplayKeyLeft = AppPrefs.getInstance().internal.fullDisplayKeyModeLeft.getValue()
        val fullDisplayKeyRight = AppPrefs.getInstance().internal.fullDisplayKeyModeRight.getValue()
        val centerMode = FullDisplayCenterMode.decode(AppPrefs.getInstance().internal.fullDisplayCenterMode.getValue())
        mCenterModeMove = FullDisplayCenterMode.MoveCursor == centerMode
        gravity = Gravity.CENTER
        mIVKeyLeft = ImageView(context).apply {
            setImageResource(getIcon(FullDisplayKeyMode.decode(fullDisplayKeyLeft)))
            isClickable = true
            isEnabled = true
            setOnClickListener { _: View? ->
                onClick(FullDisplayKeyMode.decode(AppPrefs.getInstance().internal.fullDisplayKeyModeLeft.getValue()))
            }
        }
        mLLCenter = LinearLayout(context)
        mIVKeyRight = ImageView(context).apply {
            val iconId = getIcon(FullDisplayKeyMode.decode(fullDisplayKeyRight))
            if(iconId != 0)setImageResource(iconId)
            isClickable = true
            isEnabled = true
            setOnClickListener { _: View? ->
                onClick(FullDisplayKeyMode.decode(AppPrefs.getInstance().internal.fullDisplayKeyModeRight.getValue()))
            }
        }
        add(mIVKeyLeft, lParams(width = wrapContent,height = wrapContent, weight = 0f))
        add(mLLCenter, lParams(width = 0,height = wrapContent, weight = 1f))
        add(mIVKeyRight, lParams(width = wrapContent,height = wrapContent, weight = 0f))
        isClickable = true
        isEnabled = true
    }

    private fun getIcon(keyMode:FullDisplayKeyMode):Int{
       return when(keyMode){
            FullDisplayKeyMode.SwitchIme -> R.drawable.ic_menu_language
            FullDisplayKeyMode.SwitchLanguage -> R.drawable.ic_menu_keyboard_switcher
           FullDisplayKeyMode.Clipboard -> R.drawable.ic_menu_clipboard
           FullDisplayKeyMode.Phrases -> R.drawable.ic_menu_phrases
           else -> 0
       }
    }
    private fun onClick(keyMode:FullDisplayKeyMode){
        when(keyMode){
            FullDisplayKeyMode.SwitchIme -> InputMethodUtil.showPicker()
            FullDisplayKeyMode.SwitchLanguage -> InputModeSwitcher.switchModeForUserKey(InputModeSwitcher.USER_KEYCODE_LANG)
            FullDisplayKeyMode.Clipboard, FullDisplayKeyMode.Phrases -> {
                if(KeyboardManager.instance.currentContainer is ClipBoardContainer){
                    KeyboardManager.instance.switchKeyboard()
                } else {
                    KeyboardManager.instance.switchKeyboard(KeyboardManager.KeyboardType.ClipBoard)
                    (KeyboardManager.instance.currentContainer as ClipBoardContainer?)?.showClipBoardView(if (keyMode == FullDisplayKeyMode.Clipboard) SkbMenuMode.ClipBoard else SkbMenuMode.Phrases, resetLock = true)
                    mInputView.updateCandidateBar()
                }
            }
            else -> {}
        }
    }

    private var lastEventX:Float = -1f
    private var dragSpeed:Float = 1f
    private val edgeCursorMover = EdgeCursorAutoMover { dir, x ->
        lastEventX = x
        sendCursorKey(dir)
    }

    private fun sendCursorKey(dir: Int) {
        val key = SoftKey()
        key.code = if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        mInputView.responseKeyEvent(key)
    }

    private fun updateEdgeCursor(x: Float) {
        if (width <= 0) {
            edgeCursorMover.cancel()
            return
        }
        val wasOnEdge = edgeCursorMover.dir != 0
        edgeCursorMover.update(x, width, resources.displayMetrics.density)
        if (wasOnEdge && edgeCursorMover.dir == 0) lastEventX = x
    }

    private fun handleCursorDrag(currentX: Float) {
        val step = currentX - lastEventX
        if (abs(step) < dragSpeed) return
        sendCursorKey(if (step < 0) -1 else 1)
        lastEventX = currentX
    }

    private fun showCursorSlider(x: Float) {
        removeCallbacks(cursorFadeRunnable)
        cursorSliderAlpha = 1f
        updateCursorSlider(x)
    }

    private fun updateCursorSlider(x: Float) {
        val span = (mLLCenter.right - mLLCenter.left).toFloat()
        cursorSliderPos = if (span > 0f) ((x - mLLCenter.left) / span).coerceIn(0f, 1f) else 0.5f
        invalidate()
    }

    private fun fadeCursorSlider() {
        if (cursorSliderAlpha <= 0f) return
        cursorFadeStart = SystemClock.uptimeMillis()
        removeCallbacks(cursorFadeRunnable)
        postOnAnimation(cursorFadeRunnable)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!mCenterModeMove || cursorSliderAlpha <= 0f) return
        val margin = dp(12).toFloat()
        val left = max(mLLCenter.left.toFloat(), paddingLeft.toFloat()) + margin
        val right = min(mLLCenter.right.toFloat(), width - paddingRight.toFloat()) - margin
        if (right - left <= dp(32).toFloat()) return
        val centerY = height / 2f
        val alpha = cursorSliderAlpha.coerceIn(0f, 1f)
        cursorTrackPaint.color = themeTextColor
        cursorTrackPaint.alpha = (46 * alpha).toInt().coerceIn(0, 255)
        val trackHeight = dp(3).toFloat()
        canvas.drawRoundRect(
            left, centerY - trackHeight / 2f, right, centerY + trackHeight / 2f,
            trackHeight / 2f, trackHeight / 2f, cursorTrackPaint
        )
        val thumbWidth = min(dp(30).toFloat(), (right - left) * 0.32f)
        val thumbHeight = dp(4).toFloat()
        val haloHeight = dp(12).toFloat()
        val thumbLeft = left + (right - left - thumbWidth) * cursorSliderPos
        cursorHaloPaint.color = themeTextColor
        cursorHaloPaint.alpha = (30 * alpha).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(
            thumbLeft - dp(4), centerY - haloHeight / 2f,
            thumbLeft + thumbWidth + dp(4), centerY + haloHeight / 2f,
            haloHeight / 2f, haloHeight / 2f, cursorHaloPaint
        )
        cursorThumbPaint.color = themeTextColor
        cursorThumbPaint.alpha = (150 * alpha).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(
            thumbLeft, centerY - thumbHeight / 2f,
            thumbLeft + thumbWidth, centerY + thumbHeight / 2f,
            thumbHeight / 2f, thumbHeight / 2f, cursorThumbPaint
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(me: MotionEvent): Boolean {
        if (!mCenterModeMove) return super.onTouchEvent(me)
        val currentX = me.x
        when (me.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                edgeCursorMover.cancel()
                lastEventX = currentX
                dragSpeed = AppPrefs.getInstance().keyboardSetting.spaceSwipeMoveCursorSpeed.getValue().toFloat().coerceAtLeast(1f)
                showCursorSlider(currentX)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!edgeCursorMover.running) handleCursorDrag(currentX)
                updateEdgeCursor(currentX)
                updateCursorSlider(currentX)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                edgeCursorMover.cancel()
                fadeCursorSlider()
                return true
            }
            else -> return true
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(cursorFadeRunnable)
        cursorSliderAlpha = 0f
        edgeCursorMover.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val heightMeasure = MeasureSpec.makeMeasureSpec(EnvironmentSingleton.instance.heightForFullDisplayBar, MeasureSpec.EXACTLY)
        val widthMeasure = MeasureSpec.makeMeasureSpec(EnvironmentSingleton.instance.skbWidth, MeasureSpec.EXACTLY)
        super.onMeasure(widthMeasure, heightMeasure)
    }


    // 刷新主题
    fun updateTheme(textColor: Int) {
        themeTextColor = textColor
        mIVKeyLeft.drawable?.setTint(textColor)
        mIVKeyRight.drawable?.setTint(textColor)
    }

    companion object {
        private const val CURSOR_SLIDER_FADE_MS = 180L
    }
}

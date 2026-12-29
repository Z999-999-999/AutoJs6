package com.yuyan.imemodule.keyboard.container

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.constraintlayout.widget.ConstraintLayout
import com.yuyan.imemodule.R
import com.yuyan.imemodule.keyboard.InputView
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.singleton.EnvironmentSingleton
import com.yuyan.imemodule.utils.KeyboardLoaderUtil
import com.yuyan.imemodule.view.preference.ManagedPreference
import splitties.views.bottomPadding
import splitties.views.rightPadding
import kotlin.math.abs

/**
 * 软键盘View集装箱
 * 所有软键盘（输入、符号、设置等）父容器View。
 */
@SuppressLint("ViewConstructor")
open class BaseContainer(@JvmField var mContext: Context) : ConstraintLayout(mContext) {
    protected lateinit var inputView: InputView
    private lateinit var mRightPaddingKey: ManagedPreference.PInt
    private lateinit var mBottomPaddingKey: ManagedPreference.PInt
    private var mKeyboardHeightShadow: View? = null
    val isAdjustingKeyboardHeight: Boolean
        get() = mKeyboardHeightShadow != null
    private val touchSlop by lazy { ViewConfiguration.get(context).scaledTouchSlop.toFloat() }
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragStartRatio = 0f
    private var dragStartWidth = 0f
    private var dragStartOffsetRatio = 0f
    private var dragStartRight = 0
    private var dragStartBottom = 0
    private var dragLandscape = false

    fun bindHost(inputView: InputView) {
        if (::inputView.isInitialized && this.inputView === inputView) return
        this.inputView = inputView
        onHostBound()
    }

    protected open fun onHostBound() {}

    /**
     * 更新软键盘布局
     */
    open fun updateSkbLayout(){
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = EnvironmentSingleton.instance.skbWidth
        val measuredHeight = EnvironmentSingleton.instance.skbHeight
        val widthMeasure = MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY)
        val heightMeasure = MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        super.onMeasure(widthMeasure, heightMeasure)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun setKeyboardHeight() {
        if (mKeyboardHeightShadow != null) return
        val env = EnvironmentSingleton.instance
        val rootView = LayoutInflater.from(context).inflate(R.layout.layout_ime_keyboard_height_shadow, this, false)
        addView(rootView, LayoutParams(env.skbWidth, env.skbHeight))
        mKeyboardHeightShadow = rootView
        mBottomPaddingKey = env.keyboardBottomPaddingPref()
        mRightPaddingKey = env.keyboardRightPaddingPref()
        rootView.findViewById<View>(R.id.ll_keyboard_height_reset).setOnClickListener {
            env.resetGeometry()
            KeyboardLoaderUtil.instance.resizeCachedKeyboards()
            inputView.initView(context)
            KeyboardManager.instance.currentContainer?.updateSkbLayout()
            updateShadowGeometry()
        }
        rootView.findViewById<View>(R.id.ll_keyboard_height_sure).setOnClickListener { dismissKeyboardHeight() }
        rootView.findViewById<View>(R.id.iv_keyboard_height_Top).setOnTouchListener { _, event -> onHeightDrag(event) }
        rootView.findViewById<View>(R.id.iv_keyboard_width_left).setOnTouchListener { _, event -> onWidthDrag(event, true) }
        rootView.findViewById<View>(R.id.iv_keyboard_width_right).setOnTouchListener { _, event -> onWidthDrag(event, false) }
        rootView.findViewById<View>(R.id.iv_keyboard_move).setOnTouchListener { _, event -> onMoveKeyboardEvent(event) }
        if (::inputView.isInitialized) {
            inputView.updateCandidateBar()
            inputView.updateOneHandedControls()
        }
    }

    fun dismissKeyboardHeight() {
        val shadow = mKeyboardHeightShadow ?: return
        removeView(shadow)
        mKeyboardHeightShadow = null
        if (::inputView.isInitialized) {
            inputView.updateCandidateBar()
            inputView.updateOneHandedControls()
        }
    }

    private fun updateShadowGeometry() {
        val env = EnvironmentSingleton.instance
        mKeyboardHeightShadow?.apply {
            layoutParams?.apply {
                width = env.skbWidth
                height = env.skbHeight
            }
            bringToFront()
        }
    }

    private fun onHeightDrag(event: MotionEvent): Boolean {
        val env = EnvironmentSingleton.instance
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartY = event.rawY
                dragStartRatio = env.keyBoardHeightRatio
                dragLandscape = env.isLandscape
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.rawY - dragStartY
                if (abs(dy) > touchSlop) {
                    env.updateGeometry(heightRatio = dragStartRatio - dy / env.keyboardHeightBasePx)
                    inputView.refreshKeyboardGeometry()
                    updateShadowGeometry()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                env.updateGeometry(persist = true, persistLandscape = dragLandscape)
                inputView.updateTheme()
            }
        }
        return true
    }

    private fun onWidthDrag(event: MotionEvent, fromLeft: Boolean): Boolean {
        val env = EnvironmentSingleton.instance
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartX = event.rawX
                dragStartWidth = env.skbWidth.toFloat()
                dragStartOffsetRatio = env.keyboardOffsetRatio
                dragLandscape = env.isLandscape
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - dragStartX
                if (abs(dx) > touchSlop) {
                    val available = env.keyboardAvailableWidth.toFloat()
                    val spare = (available - dragStartWidth).coerceAtLeast(0f)
                    val startLeft = spare / 2f * (1f + dragStartOffsetRatio)
                    val startRight = spare / 2f * (1f - dragStartOffsetRatio)
                    val minWidth = available * env.keyboardMinWidthRatio
                    val widthRatio: Float
                    val offsetRatio: Float
                    if (fromLeft) {
                        val left = (startLeft + dx).coerceIn(0f, (available - startRight - minWidth).coerceAtLeast(0f))
                        widthRatio = (available - left - startRight) / available
                        offsetRatio = if (left + startRight > 0f) (left - startRight) / (left + startRight) else 0f
                    } else {
                        val right = (startRight - dx).coerceIn(0f, (available - startLeft - minWidth).coerceAtLeast(0f))
                        widthRatio = (available - startLeft - right) / available
                        offsetRatio = if (startLeft + right > 0f) (startLeft - right) / (startLeft + right) else 0f
                    }
                    env.updateGeometry(widthRatio = widthRatio, offsetRatio = offsetRatio)
                    inputView.refreshKeyboardGeometry()
                    updateShadowGeometry()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                env.updateGeometry(persist = true, persistLandscape = dragLandscape)
                inputView.updateTheme()
            }
        }
        return true
    }

    private fun onMoveKeyboardEvent(event: MotionEvent): Boolean {
        val env = EnvironmentSingleton.instance
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartX = event.rawX
                dragStartY = event.rawY
                dragStartRatio = env.keyboardOffsetRatio
                dragStartRight = if (env.keyboardModeFloat) inputView.rightPadding else 0
                dragStartBottom = if (env.keyboardModeFloat) inputView.bottomPadding else inputView.mSkbRoot.bottomPadding
                dragLandscape = env.isLandscape
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - dragStartX
                val dy = event.rawY - dragStartY
                if (env.keyboardModeFloat) {
                    if (abs(dx) > touchSlop) inputView.rightPadding = (dragStartRight - dx).toInt()
                        .coerceIn(0, (inputView.width - inputView.mSkbRoot.width).coerceAtLeast(0))
                    if (abs(dy) > touchSlop) inputView.bottomPadding = (dragStartBottom - dy).toInt()
                        .coerceIn(0, (inputView.height - inputView.mSkbRoot.height).coerceAtLeast(0))
                } else {
                    val max = env.maxHorizontalOffset
                    if (max > 0 && abs(dx) > touchSlop) {
                        env.updateGeometry(offsetRatio = dragStartRatio + dx / max)
                        inputView.applyKeyboardFrameGeometry()
                        updateShadowGeometry()
                    }
                    if (abs(dy) > touchSlop) inputView.mSkbRoot.bottomPadding = (dragStartBottom - dy).toInt()
                        .coerceIn(0, (inputView.height - inputView.mSkbRoot.height).coerceAtLeast(0))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (env.keyboardModeFloat) {
                    mRightPaddingKey.setValue(inputView.rightPadding)
                    mBottomPaddingKey.setValue(inputView.bottomPadding)
                } else {
                    mBottomPaddingKey.setValue(inputView.mSkbRoot.bottomPadding)
                    env.updateGeometry(persist = true, persistLandscape = dragLandscape)
                }
            }
        }
        return true
    }
}

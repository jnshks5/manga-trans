package com.mangatrans

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.abs

/** 화면 위에 떠 있는 동그란 버튼. 탭 = 일시정지/재개, 길게 = 다시 번역, 드래그 = 이동. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class FloatingButton(
    context: Context,
    private val wm: WindowManager,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit,
) : View(context) {

    enum class Status(val color: Int) {
        IDLE(0xFF2E7D32.toInt()),
        BUSY(0xFFEF6C00.toInt()),
        PAUSED(0xFF757575.toInt()),
        ERROR(0xFFC62828.toInt()),
    }

    private val density = resources.displayMetrics.density
    private val sizePx = (44 * density).toInt()
    private val bg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setStroke((2 * density).toInt(), 0xFFFFFFFF.toInt())
    }

    val params = WindowManager.LayoutParams(
        sizePx, sizePx,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = resources.displayMetrics.widthPixels - sizePx - (8 * density).toInt()
        y = resources.displayMetrics.heightPixels / 3
    }

    init {
        background = bg
        alpha = 0.8f
        setStatus(Status.IDLE)
    }

    fun setStatus(s: Status) {
        bg.setColor(s.color)
        invalidate()
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private var longPressed = false
    private val longPressRunnable = Runnable {
        if (!dragging) {
            longPressed = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onLongPress()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY
                startX = params.x; startY = params.y
                dragging = false; longPressed = false
                postDelayed(longPressRunnable, longPressMs)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                    dragging = true
                    removeCallbacks(longPressRunnable)
                }
                if (dragging) {
                    params.x = startX + dx.toInt()
                    params.y = startY + dy.toInt()
                    wm.updateViewLayout(this, params)
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                if (!dragging && !longPressed) onTap()
            }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(longPressRunnable)
        }
        return true
    }
}

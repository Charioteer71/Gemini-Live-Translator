package com.geminilive.translator.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import com.geminilive.translator.R
import kotlin.math.abs

/**
 * Window B in the dual-window floating subtitle overlay architecture.
 * Shown when the subtitle overlay is locked with touch-passthrough enabled:
 * stays clickable and draggable while Window A passes all touches through to underlying apps.
 */
@SuppressLint("ViewConstructor")
class LockPillView(
    context: Context,
    private val onUnlockClick: () -> Unit,
    private val onDragStart: () -> Unit,
    private val onDragMove: (dx: Int, dy: Int) -> Unit,
    private val onDragEnd: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val iconView: ImageView
    private val bgDrawable: GradientDrawable

    private var downRawX = 0f
    private var downRawY = 0f
    private var isDragging = false

    val pillSizePx: Int = dp(40)

    init {
        isClickable = true
        isFocusable = false
        alpha = 0.88f
        contentDescription = "解锁悬浮字幕"

        bgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(188, 15, 23, 42))
            setStroke(dp(1), Color.argb(140, 56, 189, 248))
        }
        background = bgDrawable
        elevation = dp(6).toFloat()

        iconView = ImageView(context).apply {
            setImageResource(R.drawable.ic_lock)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        val iconSize = dp(18)
        addView(
            iconView,
            LayoutParams(iconSize, iconSize, Gravity.CENTER)
        )
    }

    fun applyOpacity(overlayOpacity: Float) {
        val alphaRatio = (overlayOpacity * 0.85f).coerceIn(0.45f, 0.92f)
        bgDrawable.setColor(Color.argb((alphaRatio * 255).toInt(), 15, 23, 42))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                isDragging = false
                alpha = 1.0f
                scaleX = 0.94f
                scaleY = 0.94f
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - downRawX).toInt()
                val dy = (event.rawY - downRawY).toInt()
                if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    isDragging = true
                    scaleX = 1.04f
                    scaleY = 1.04f
                    onDragStart()
                }
                if (isDragging) {
                    onDragMove(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                scaleX = 1f
                scaleY = 1f
                alpha = 0.88f
                if (isDragging) {
                    isDragging = false
                    onDragEnd()
                } else {
                    performClick()
                    onUnlockClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                scaleX = 1f
                scaleY = 1f
                alpha = 0.88f
                if (isDragging) {
                    isDragging = false
                    onDragEnd()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
}

package com.hyperfloat.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.WindowManager

fun Context.dp(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

fun Context.dpInt(value: Float): Int = dp(value).toInt()

fun createGlassDrawable(
    fillColor: Int,
    strokeColor: Int,
    strokeWidthPx: Int,
    cornerRadiusPx: Float
): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fillColor)
        cornerRadius = cornerRadiusPx
        if (strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }
}

fun applyBlurBehind(params: WindowManager.LayoutParams, enabled: Boolean, blurRadiusPx: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (enabled && blurRadiusPx > 0) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            params.blurBehindRadius = blurRadiusPx
        } else {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            params.blurBehindRadius = 0
        }
    }
}

/**
 * Custom Canvas view rendering Xiaomi HyperOS signature curved corner resize arcs
 * along the bottom-left and bottom-right corners of the floating window.
 */
class HyperCornerArcsView(context: Context) : View(context) {

    var cornerRadiusPx: Float = context.dp(24f)
        set(value) {
            field = value
            invalidate()
        }

    var darkTheme: Boolean = true
        set(value) {
            field = value
            updatePaintColors()
            invalidate()
        }

    var activeLeft: Boolean = false
        set(value) {
            field = value
            updatePaintColors()
            invalidate()
        }

    var activeRight: Boolean = false
        set(value) {
            field = value
            updatePaintColors()
            invalidate()
        }

    var arcsVisible: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    private val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val arcRect = RectF()
    private val inset = context.dp(6f)
    private val idleStroke = context.dp(2.8f)
    private val activeStroke = context.dp(4.0f)

    init {
        isClickable = false
        isFocusable = false
        updatePaintColors()
    }

    private fun updatePaintColors() {
        val idleColor = if (darkTheme) Color.argb(115, 255, 255, 255) else Color.argb(110, 40, 45, 55)
        val activeColor = Color.parseColor("#0D84FF")

        leftPaint.color = if (activeLeft) activeColor else idleColor
        leftPaint.strokeWidth = if (activeLeft) activeStroke else idleStroke

        rightPaint.color = if (activeRight) activeColor else idleColor
        rightPaint.strokeWidth = if (activeRight) activeStroke else idleStroke
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!arcsVisible || width <= 0 || height <= 0) return

        val r = (cornerRadiusPx - inset).coerceAtLeast(context.dp(12f))
        val d = r * 2f

        // Bottom-left curved L-arc (from 102 deg to 168 deg)
        arcRect.set(inset, height - inset - d, inset + d, height - inset)
        canvas.drawArc(arcRect, 102f, 66f, false, leftPaint)

        // Bottom-right curved L-arc (from 12 deg to 78 deg)
        arcRect.set(width - inset - d, height - inset - d, width - inset, height - inset)
        canvas.drawArc(arcRect, 12f, 66f, false, rightPaint)
    }
}

/**
 * Custom Canvas view rendering HyperOS 2.0 signature 3-dot top bar capsule handle.
 * Expands slightly and lights up when dragged or when action menu is open.
 */
class HyperThreeDotHandleView(context: Context) : View(context) {

    var darkTheme: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var isPressedOrDragging: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var isMenuOpen: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f

        if (isPressedOrDragging) {
            // Morph into sleek widened HyperOS drag pill while dragging
            val pw = context.dp(44f)
            val ph = context.dp(4.5f)
            pillPaint.color = Color.parseColor("#0D84FF")
            pillRect.set(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f)
            canvas.drawRoundRect(pillRect, ph / 2f, ph / 2f, pillPaint)
        } else {
            // Subtle pill backing + crisp 3 dots (HyperOS 2.0 style)
            val pw = context.dp(38f)
            val ph = context.dp(14f)
            pillPaint.color = when {
                isMenuOpen -> Color.argb(55, 13, 132, 255)
                darkTheme -> Color.argb(38, 255, 255, 255)
                else -> Color.argb(26, 0, 0, 0)
            }
            pillRect.set(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f)
            canvas.drawRoundRect(pillRect, ph / 2f, ph / 2f, pillPaint)

            dotPaint.color = when {
                isMenuOpen -> Color.parseColor("#0D84FF")
                darkTheme -> Color.argb(215, 240, 244, 250)
                else -> Color.argb(190, 32, 36, 44)
            }
            val r = context.dp(2.0f)
            val spacing = context.dp(7.0f)
            canvas.drawCircle(cx - spacing, cy, r, dotPaint)
            canvas.drawCircle(cx, cy, r, dotPaint)
            canvas.drawCircle(cx + spacing, cy, r, dotPaint)
        }
    }
}

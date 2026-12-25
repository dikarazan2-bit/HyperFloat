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

fun Int.safeCoerceIn(min: Int, max: Int): Int = coerceIn(min, max.coerceAtLeast(min))

fun Float.safeCoerceIn(min: Float, max: Float): Float = coerceIn(min, max.coerceAtLeast(min))

fun WindowManager.screenSizePx(context: Context): Pair<Int, Int> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bounds = currentWindowMetrics.bounds
        bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
    } else {
        val dm = context.resources.displayMetrics
        dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }
}

/**
 * Returns the cutout-safe usable screen rectangle in full display coordinates.
 * Ensures Mini Windows and Floating Windows never clip off the right edge or sit under camera cutouts in Landscape.
 */
fun WindowManager.safeUsableBounds(context: Context): android.graphics.Rect {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val metrics = currentWindowMetrics
        val b = metrics.bounds
        val cutout = metrics.windowInsets.displayCutout
        val insetL = cutout?.safeInsetLeft ?: 0
        val insetT = cutout?.safeInsetTop ?: 0
        val insetR = cutout?.safeInsetRight ?: 0
        val insetB = cutout?.safeInsetBottom ?: 0
        android.graphics.Rect(
            b.left + insetL,
            b.top + insetT,
            (b.right - insetR).coerceAtLeast(b.left + insetL + 100),
            (b.bottom - insetB).coerceAtLeast(b.top + insetT + 100)
        )
    } else {
        val (w, h) = screenSizePx(context)
        android.graphics.Rect(0, 0, w, h)
    }
}

fun applyCutoutFullscreen(params: WindowManager.LayoutParams) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
}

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

fun createEdgeDockDrawable(
    fillColor: Int,
    strokeColor: Int,
    strokeWidthPx: Int,
    innerRadiusPx: Float,
    dockLeft: Boolean
): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fillColor)
        cornerRadii = if (dockLeft) {
            // Flat against left edge, smooth HyperOS curve on right side
            floatArrayOf(0f, 0f, innerRadiusPx, innerRadiusPx, innerRadiusPx, innerRadiusPx, 0f, 0f)
        } else {
            // Smooth HyperOS curve on left side, flat against right edge
            floatArrayOf(innerRadiusPx, innerRadiusPx, 0f, 0f, 0f, 0f, innerRadiusPx, innerRadiusPx)
        }
        if (strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }
}

/**
 * Applies Android 12+ localized background blur ONLY within the window's own bounds
 * (using backgroundBlurRadius — NEVER FLAG_BLUR_BEHIND which blurs the entire wallpaper/screen!).
 */
fun applyWindowSurfaceBlur(params: WindowManager.LayoutParams, enabled: Boolean, blurRadiusPx: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        // Explicitly clear FLAG_BLUR_BEHIND so the home screen / game behind never blurs
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
        params.blurBehindRadius = 0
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
    private val inset = context.dp(5.5f)
    private val idleStroke = context.dp(2.6f)
    private val activeStroke = context.dp(4.0f)

    init {
        isClickable = false
        isFocusable = false
        updatePaintColors()
    }

    private fun updatePaintColors() {
        val idleColor = if (darkTheme) Color.argb(120, 255, 255, 255) else Color.argb(110, 40, 45, 55)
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
 * Morphs into a sleek blue drag bar when dragged.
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
            val pw = context.dp(42f)
            val ph = context.dp(4.2f)
            pillPaint.color = Color.parseColor("#0D84FF")
            pillRect.set(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f)
            canvas.drawRoundRect(pillRect, ph / 2f, ph / 2f, pillPaint)
        } else {
            val pw = context.dp(36f)
            val ph = context.dp(13f)
            pillPaint.color = when {
                isMenuOpen -> Color.argb(55, 13, 132, 255)
                darkTheme -> Color.argb(36, 255, 255, 255)
                else -> Color.argb(24, 0, 0, 0)
            }
            pillRect.set(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f)
            canvas.drawRoundRect(pillRect, ph / 2f, ph / 2f, pillPaint)

            dotPaint.color = when {
                isMenuOpen -> Color.parseColor("#0D84FF")
                darkTheme -> Color.argb(220, 240, 244, 250)
                else -> Color.argb(195, 32, 36, 44)
            }
            val r = context.dp(1.9f)
            val spacing = context.dp(6.5f)
            canvas.drawCircle(cx - spacing, cy, r, dotPaint)
            canvas.drawCircle(cx, cy, r, dotPaint)
            canvas.drawCircle(cx + spacing, cy, r, dotPaint)
        }
    }
}

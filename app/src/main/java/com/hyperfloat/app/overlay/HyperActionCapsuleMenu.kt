package com.hyperfloat.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

/**
 * HyperOS 2.0 frosted capsule menu revealed when tapping the top 3-dot handle.
 * Actions: Back (optional) | Rotate (Portrait/Landscape) | Split Top | Split Bottom | Fullscreen | Mini Window | Close
 */
class HyperActionCapsuleMenu(
    context: Context,
    private val darkTheme: Boolean,
    showBackButton: Boolean,
    private val isLandscape: Boolean = false,
    private val onBack: () -> Unit,
    private val onToggleOrientation: () -> Unit = {},
    private val onSplitTop: () -> Unit,
    private val onSplitBottom: () -> Unit,
    private val onFullscreen: () -> Unit,
    private val onMinimize: () -> Unit,
    private val onClose: () -> Unit
) : LinearLayout(context) {

    enum class ActionIcon {
        BACK, ROTATE, SPLIT_TOP, SPLIT_BOTTOM, FULLSCREEN, MINI, CLOSE
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        val padH = context.dpInt(6f)
        val padV = context.dpInt(5f)
        setPadding(padH, padV, padH, padV)

        val bg = if (darkTheme) Color.argb(235, 28, 30, 36) else Color.argb(242, 248, 250, 254)
        val stroke = if (darkTheme) Color.argb(46, 255, 255, 255) else Color.argb(26, 0, 0, 0)
        background = createGlassDrawable(bg, stroke, context.dpInt(1f), context.dp(22f))
        elevation = context.dp(12f)

        if (showBackButton) {
            addView(createActionButton(ActionIcon.BACK, isDanger = false, isActive = false) { onBack() })
        }
        addView(createActionButton(ActionIcon.ROTATE, isDanger = false, isActive = isLandscape) { onToggleOrientation() })
        addView(createActionButton(ActionIcon.SPLIT_TOP, isDanger = false, isActive = false) { onSplitTop() })
        addView(createActionButton(ActionIcon.SPLIT_BOTTOM, isDanger = false, isActive = false) { onSplitBottom() })
        addView(createActionButton(ActionIcon.FULLSCREEN, isDanger = false, isActive = false) { onFullscreen() })
        addView(createActionButton(ActionIcon.MINI, isDanger = false, isActive = false) { onMinimize() })
        addView(createActionButton(ActionIcon.CLOSE, isDanger = true, isActive = false) { onClose() })
    }

    private fun createActionButton(
        icon: ActionIcon,
        isDanger: Boolean,
        isActive: Boolean,
        onClick: () -> Unit
    ): View {
        val size = context.dpInt(31f)
        val margin = context.dpInt(1.5f)
        return CapsuleIconButton(context, icon, darkTheme, isDanger, isActive).apply {
            layoutParams = LayoutParams(size, size).apply {
                setMargins(margin, 0, margin, 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private class CapsuleIconButton(
        context: Context,
        private val icon: ActionIcon,
        private val darkTheme: Boolean,
        private val isDanger: Boolean,
        private val isActive: Boolean
    ) : View(context) {

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(1.7f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = when {
                isDanger -> Color.parseColor("#FF453A")
                isActive -> Color.parseColor("#0D84FF")
                darkTheme -> Color.parseColor("#F2F4F8")
                else -> Color.parseColor("#1D2129")
            }
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = when {
                isDanger -> Color.argb(38, 255, 69, 58)
                isActive -> Color.argb(46, 13, 132, 255)
                darkTheme -> Color.argb(24, 255, 255, 255)
                else -> Color.argb(16, 0, 0, 0)
            }
        }

        private val accentFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = if (darkTheme) Color.argb(215, 13, 132, 255) else Color.parseColor("#0D84FF")
        }

        private val rect = RectF()
        private val path = Path()

        init {
            isClickable = true
            isFocusable = false
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val bgR = context.dp(13.8f)
            canvas.drawCircle(cx, cy, bgR, fillPaint)

            val s = context.dp(6.8f)
            when (icon) {
                ActionIcon.BACK -> {
                    path.reset()
                    path.moveTo(cx + s * 0.35f, cy - s * 0.7f)
                    path.lineTo(cx - s * 0.45f, cy)
                    path.lineTo(cx + s * 0.35f, cy + s * 0.7f)
                    canvas.drawPath(path, strokePaint)
                }
                ActionIcon.ROTATE -> {
                    // Clean HyperOS landscape/portrait orientation toggle icon
                    if (isActive) {
                        // Currently Landscape -> show Portrait rectangle + rotate arrow hint
                        rect.set(cx - s * 0.58f, cy - s * 0.88f, cx + s * 0.58f, cy + s * 0.88f)
                        canvas.drawRoundRect(rect, context.dp(2.4f), context.dp(2.4f), strokePaint)
                        canvas.drawLine(cx - s * 0.2f, cy + s * 0.54f, cx + s * 0.2f, cy + s * 0.54f, strokePaint)
                    } else {
                        // Currently Portrait -> show Landscape 16:9 rectangle + rotate arrow hint
                        rect.set(cx - s * 0.95f, cy - s * 0.58f, cx + s * 0.95f, cy + s * 0.58f)
                        canvas.drawRoundRect(rect, context.dp(2.4f), context.dp(2.4f), strokePaint)
                        rect.set(
                            cx - s * 0.65f,
                            cy - s * 0.30f,
                            cx + s * 0.65f,
                            cy + s * 0.30f
                        )
                        canvas.drawRoundRect(rect, context.dp(1.2f), context.dp(1.2f), accentFill)
                    }
                }
                ActionIcon.SPLIT_TOP -> {
                    rect.set(cx - s, cy - s, cx + s, cy + s)
                    canvas.drawRoundRect(rect, context.dp(2.8f), context.dp(2.8f), strokePaint)
                    rect.set(cx - s + context.dp(2f), cy - s + context.dp(2f), cx + s - context.dp(2f), cy - context.dp(0.8f))
                    canvas.drawRoundRect(rect, context.dp(1.5f), context.dp(1.5f), accentFill)
                }
                ActionIcon.SPLIT_BOTTOM -> {
                    rect.set(cx - s, cy - s, cx + s, cy + s)
                    canvas.drawRoundRect(rect, context.dp(2.8f), context.dp(2.8f), strokePaint)
                    rect.set(cx - s + context.dp(2f), cy + context.dp(0.8f), cx + s - context.dp(2f), cy + s - context.dp(2f))
                    canvas.drawRoundRect(rect, context.dp(1.5f), context.dp(1.5f), accentFill)
                }
                ActionIcon.FULLSCREEN -> {
                    val arm = context.dp(4.0f)
                    canvas.drawLine(cx - s, cy - s, cx - s + arm, cy - s, strokePaint)
                    canvas.drawLine(cx - s, cy - s, cx - s, cy - s + arm, strokePaint)
                    canvas.drawLine(cx + s, cy - s, cx + s - arm, cy - s, strokePaint)
                    canvas.drawLine(cx + s, cy - s, cx + s, cy - s + arm, strokePaint)
                    canvas.drawLine(cx - s, cy + s, cx - s + arm, cy + s, strokePaint)
                    canvas.drawLine(cx - s, cy + s, cx - s, cy + s - arm, strokePaint)
                    canvas.drawLine(cx + s, cy + s, cx + s - arm, cy + s, strokePaint)
                    canvas.drawLine(cx + s, cy + s, cx + s, cy + s - arm, strokePaint)
                }
                ActionIcon.MINI -> {
                    rect.set(cx - s, cy - s, cx + s, cy + s)
                    canvas.drawRoundRect(rect, context.dp(2.8f), context.dp(2.8f), strokePaint)
                    rect.set(cx, cy - s + context.dp(2f), cx + s - context.dp(2f), cy)
                    canvas.drawRoundRect(rect, context.dp(1.5f), context.dp(1.5f), accentFill)
                }
                ActionIcon.CLOSE -> {
                    val x = s * 0.72f
                    canvas.drawLine(cx - x, cy - x, cx + x, cy + x, strokePaint)
                    canvas.drawLine(cx + x, cy - x, cx - x, cy + x, strokePaint)
                }
            }
        }
    }
}

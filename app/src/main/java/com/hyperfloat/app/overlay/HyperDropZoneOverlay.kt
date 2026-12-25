package com.hyperfloat.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Non-interactive full-screen overlay that renders authentic HyperOS drop-zone visual cues:
 * - Mini-window corner snap ghost box
 * - Fullscreen expansion frosted preview outline
 * - Split-screen top / bottom frosted targets
 * - Dismiss bottom trash circle (when dragging Mini Window) or top dismiss pill
 */
class HyperDropZoneOverlay(
    private val context: Context,
    private val windowManager: WindowManager
) {
    sealed class Cue {
        data object None : Cue()
        data class GhostRect(val rect: RectF, val label: String, val accentColor: Int = Color.parseColor("#0D84FF")) : Cue()
        data class MiniTrash(val hovered: Boolean) : Cue()
        data class TopDismiss(val active: Boolean) : Cue()
    }

    private var currentCue: Cue = Cue.None
    private var attached = false

    private val overlayView = object : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(2.2f)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = context.dp(11.5f)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val xPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(2.6f)
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        private val tempRect = RectF()
        private val drawRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            when (val cue = currentCue) {
                Cue.None -> return
                is Cue.GhostRect -> {
                    val edgePad = context.dp(4f)
                    drawRect.set(
                        cue.rect.left.safeCoerceIn(edgePad, width - edgePad),
                        cue.rect.top.safeCoerceIn(edgePad, height - edgePad),
                        cue.rect.right.safeCoerceIn(edgePad, width - edgePad),
                        cue.rect.bottom.safeCoerceIn(edgePad, height - edgePad)
                    )
                    val r = context.dp(22f)
                    fillPaint.color = Color.argb(66, Color.red(cue.accentColor), Color.green(cue.accentColor), Color.blue(cue.accentColor))
                    strokePaint.color = Color.argb(225, 255, 255, 255)
                    canvas.drawRoundRect(drawRect, r, r, fillPaint)
                    canvas.drawRoundRect(drawRect, r, r, strokePaint)

                    if (cue.label.isNotEmpty()) {
                        val cx = drawRect.centerX()
                        val cy = drawRect.centerY()
                        val textW = textPaint.measureText(cue.label)
                        val padH = context.dp(10f)
                        val pillHalfW = (textW / 2f + padH).coerceAtMost((drawRect.width() / 2f - context.dp(4f)).coerceAtLeast(context.dp(26f)))
                        val clampedCx = cx.safeCoerceIn(pillHalfW + edgePad, width - pillHalfW - edgePad)
                        tempRect.set(
                            clampedCx - pillHalfW,
                            cy - context.dp(13f),
                            clampedCx + pillHalfW,
                            cy + context.dp(13f)
                        )
                        pillPaint.color = Color.argb(205, 20, 22, 28)
                        canvas.drawRoundRect(tempRect, context.dp(13f), context.dp(13f), pillPaint)
                        canvas.drawText(cue.label, clampedCx, cy + context.dp(4f), textPaint)
                    }
                }
                is Cue.MiniTrash -> {
                    val cx = width / 2f
                    val cy = height - context.dp(74f)
                    val radius = if (cue.hovered) context.dp(32f) else context.dp(26f)
                    fillPaint.color = if (cue.hovered) Color.argb(235, 255, 59, 48) else Color.argb(195, 28, 30, 36)
                    strokePaint.color = if (cue.hovered) Color.WHITE else Color.argb(110, 255, 255, 255)
                    canvas.drawCircle(cx, cy, radius, fillPaint)
                    canvas.drawCircle(cx, cy, radius, strokePaint)

                    val arm = context.dp(8f)
                    canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, xPaint)
                    canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, xPaint)

                    if (cue.hovered) {
                        canvas.drawText("Lepas untuk menutup", cx, cy - radius - context.dp(12f), textPaint)
                    }
                }
                is Cue.TopDismiss -> {
                    val cx = width / 2f
                    val cy = context.dp(62f)
                    val label = if (cue.active) "Lepas untuk menutup" else "Geser ke atas untuk menutup"
                    val tw = textPaint.measureText(label)
                    val padH = context.dp(18f)
                    tempRect.set(cx - tw / 2f - padH, cy - context.dp(18f), cx + tw / 2f + padH, cy + context.dp(18f))
                    pillPaint.color = if (cue.active) Color.argb(235, 255, 59, 48) else Color.argb(195, 28, 30, 36)
                    strokePaint.color = Color.argb(90, 255, 255, 255)
                    canvas.drawRoundRect(tempRect, context.dp(20f), context.dp(20f), pillPaint)
                    canvas.drawRoundRect(tempRect, context.dp(20f), context.dp(20f), strokePaint)
                    canvas.drawText(label, cx, cy + context.dp(4.5f), textPaint)
                }
            }
        }
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        applyCutoutFullscreen(this)
    }

    fun show(cue: Cue) {
        if (cue == Cue.None) {
            hide()
            return
        }
        currentCue = cue
        if (!attached) {
            runCatching {
                windowManager.addView(overlayView, params)
                attached = true
            }
        }
        overlayView.invalidate()
    }

    fun hide() {
        currentCue = Cue.None
        if (attached) {
            runCatching { windowManager.removeView(overlayView) }
            attached = false
        }
    }

    fun isInMiniTrashZone(rawX: Float, rawY: Float, screenW: Int, screenH: Int): Boolean {
        val cx = screenW / 2f
        val cy = screenH - context.dp(74f)
        val dx = rawX - cx
        val dy = rawY - cy
        val hitRadius = context.dp(68f)
        return (dx * dx + dy * dy) <= hitRadius * hitRadius
    }
}

package com.hyperfloat.app.gameturbo

import android.Manifest
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.hyperfloat.app.overlay.applyCutoutFullscreen
import com.hyperfloat.app.overlay.createGlassDrawable
import com.hyperfloat.app.overlay.dp
import com.hyperfloat.app.overlay.dpInt
import com.hyperfloat.app.overlay.safeCoerceIn
import com.hyperfloat.app.overlay.safeUsableBounds
import com.hyperfloat.app.overlay.screenSizePx
import java.util.Locale

// =============================================================================
// 1. FLOATING FPS & TEMP HUD PILL (Draggable, Cutout-Safe)
// =============================================================================
@SuppressLint("ClickableViewAccessibility")
class FloatingFpsOverlay(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private var attached = false
    private val fpsText = TextView(context).apply {
        text = "60 FPS"
        textSize = 11.5f
        paint.isFakeBoldText = true
        setTextColor(Color.parseColor("#30D158"))
    }
    private val sepText = TextView(context).apply {
        text = " • "
        textSize = 11f
        setTextColor(Color.argb(140, 255, 255, 255))
    }
    private val tempText = TextView(context).apply {
        text = "34°C"
        textSize = 11f
        setTextColor(Color.argb(225, 235, 240, 250))
    }

    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dpInt(10f), context.dpInt(5f), context.dpInt(10f), context.dpInt(5f))
        background = createGlassDrawable(
            Color.argb(195, 16, 18, 24),
            Color.argb(55, 255, 255, 255),
            context.dpInt(1f),
            context.dp(14f)
        )
        addView(fpsText)
        addView(sepText)
        addView(tempText)
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        applyCutoutFullscreen(this)
    }

    init {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (sw, sh) = windowManager.screenSizePx(context)
                    params.x = (startX + (event.rawX - downX).toInt()).safeCoerceIn(context.dpInt(8f), sw - context.dpInt(96f))
                    params.y = (startY + (event.rawY - downY).toInt()).safeCoerceIn(context.dpInt(8f), sh - context.dpInt(36f))
                    if (attached) runCatching { windowManager.updateViewLayout(root, params) }
                    true
                }
                else -> false
            }
        }
    }

    fun show() {
        if (attached) return
        val safe = windowManager.safeUsableBounds(context)
        params.x = safe.left + context.dpInt(16f)
        params.y = safe.top + context.dpInt(12f)
        runCatching {
            windowManager.addView(root, params)
            attached = true
        }
    }

    fun update(t: LiveTelemetry) {
        if (!attached) return
        fpsText.text = "${t.fps} FPS"
        fpsText.setTextColor(
            when {
                t.fps >= 55 -> Color.parseColor("#30D158")
                t.fps >= 35 -> Color.parseColor("#FF9F0A")
                else -> Color.parseColor("#FF453A")
            }
        )
        tempText.text = String.format(Locale.US, "%.1f°C", t.batteryTempC)
    }

    fun hide() {
        if (!attached) return
        runCatching { windowManager.removeViewImmediate(root) }
        attached = false
    }
}

// =============================================================================
// 2. CUSTOM CROSSHAIR OVERLAY (Non-Touchable, Custom Style/Color/Offset)
// =============================================================================
class CustomCrosshairOverlay(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private var attached = false
    private var config = CrosshairConfig()

    private val crosshairView = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 0, 0, 0)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f + context.dp(config.offsetXDp)
            val cy = height / 2f + context.dp(config.offsetYDp)
            val half = context.dp(config.sizeDp) / 2f
            val parsedColor = runCatching { Color.parseColor(config.colorHex) }.getOrDefault(Color.GREEN)
            val alphaInt = (config.alpha * 255).toInt().coerceIn(40, 255)
            paint.color = Color.argb(alphaInt, Color.red(parsedColor), Color.green(parsedColor), Color.blue(parsedColor))
            paint.strokeWidth = context.dp(2.2f)
            paint.strokeCap = Paint.Cap.ROUND
            shadowPaint.strokeWidth = context.dp(4.0f)

            when (config.style) {
                CrosshairStyle.DOT -> {
                    paint.style = Paint.Style.FILL
                    val r = (half * 0.28f).coerceIn(context.dp(2.5f), context.dp(8f))
                    canvas.drawCircle(cx, cy, r + context.dp(1f), shadowPaint)
                    canvas.drawCircle(cx, cy, r, paint)
                }
                CrosshairStyle.CROSS -> {
                    paint.style = Paint.Style.STROKE
                    val gap = context.dp(3.5f)
                    drawCrossArms(canvas, cx, cy, half, gap, shadowPaint)
                    drawCrossArms(canvas, cx, cy, half, gap, paint)
                }
                CrosshairStyle.CIRCLE_DOT -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawCircle(cx, cy, half * 0.72f, shadowPaint)
                    canvas.drawCircle(cx, cy, half * 0.72f, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(cx, cy, context.dp(2.5f), paint)
                }
                CrosshairStyle.SCOPE -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawCircle(cx, cy, half * 0.85f, shadowPaint)
                    canvas.drawCircle(cx, cy, half * 0.85f, paint)
                    val gap = context.dp(4f)
                    drawCrossArms(canvas, cx, cy, half * 1.15f, gap, shadowPaint)
                    drawCrossArms(canvas, cx, cy, half * 1.15f, gap, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(cx, cy, context.dp(2f), paint)
                }
            }
        }

        private fun drawCrossArms(c: Canvas, cx: Float, cy: Float, arm: Float, gap: Float, p: Paint) {
            c.drawLine(cx - arm, cy, cx - gap, cy, p)
            c.drawLine(cx + gap, cy, cx + arm, cy, p)
            c.drawLine(cx, cy - arm, cx, cy - gap, p)
            c.drawLine(cx, cy + gap, cx, cy + arm, p)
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

    fun update(newConfig: CrosshairConfig, gameActive: Boolean) {
        config = newConfig
        if (gameActive && newConfig.enabled) {
            if (!attached) {
                runCatching {
                    windowManager.addView(crosshairView, params)
                    attached = true
                }
            }
            crosshairView.invalidate()
        } else {
            hide()
        }
    }

    fun hide() {
        if (!attached) return
        runCatching { windowManager.removeViewImmediate(crosshairView) }
        attached = false
    }
}

// =============================================================================
// 3. DANMAKU (SCROLLING BULLET COMMENT) NOTIFICATION OVERLAY
// =============================================================================
class DanmakuOverlay(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private var attached = false
    private var laneIndex = 0
    private val container = FrameLayout(context)

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        context.dpInt(124f),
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

    fun postDanmaku(msg: DanmakuMessage) {
        val safe = windowManager.safeUsableBounds(context)
        if (!attached) {
            params.y = safe.top + context.dpInt(10f)
            runCatching {
                windowManager.addView(container, params)
                attached = true
            }
        }

        val sw = windowManager.screenSizePx(context).first.toFloat()
        val label = buildString {
            append("[${msg.appName}] ")
            if (msg.sender.isNotBlank()) append("${msg.sender}: ")
            append(msg.text.take(90))
        }

        val pill = TextView(context).apply {
            text = label
            textSize = 12.5f
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setPadding(context.dpInt(14f), context.dpInt(6f), context.dpInt(14f), context.dpInt(6f))
            background = createGlassDrawable(
                Color.argb(188, 18, 21, 30),
                Color.argb(65, 255, 255, 255),
                context.dpInt(0.9f),
                context.dp(18f)
            )
        }

        val lane = laneIndex % 3
        laneIndex++
        val topOffset = lane * context.dpInt(36f)
        container.addView(
            pill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { topMargin = topOffset }
        )

        pill.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val pillW = pill.measuredWidth.toFloat().coerceAtLeast(context.dp(120f))
        pill.translationX = sw + context.dp(16f)

        val animator = ObjectAnimator.ofFloat(pill, View.TRANSLATION_X, sw + context.dp(16f), -pillW - context.dp(24f)).apply {
            duration = 6200L
            interpolator = LinearInterpolator()
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    container.removeView(pill)
                    if (container.childCount == 0) hide()
                }
            })
        }
        animator.start()
    }

    fun hide() {
        if (!attached) return
        container.removeAllViews()
        runCatching { windowManager.removeViewImmediate(container) }
        attached = false
    }
}

// =============================================================================
// 4. MINIMAL IN-GAME CALL OVERLAY + AUTO-ANSWER / AUTO-REJECT MONITOR
// =============================================================================
class MinimalCallOverlay(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private var attached = false
    private val handler = Handler(Looper.getMainLooper())
    private var countdownRunnable: Runnable? = null

    private val titleTv = TextView(context).apply {
        text = "Panggilan Masuk"
        textSize = 13f
        paint.isFakeBoldText = true
        setTextColor(Color.WHITE)
    }
    private val subTv = TextView(context).apply {
        text = ""
        textSize = 11.5f
        setTextColor(Color.argb(195, 220, 228, 240))
    }

    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dpInt(14f), context.dpInt(10f), context.dpInt(12f), context.dpInt(10f))
        background = createGlassDrawable(
            Color.argb(232, 20, 23, 31),
            Color.argb(72, 255, 255, 255),
            context.dpInt(1.1f),
            context.dp(22f)
        )
        elevation = context.dp(16f)
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        applyCutoutFullscreen(this)
    }

    init {
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dpInt(14f) }
            addView(titleTv)
            addView(subTv)
        }
        val rejectBtn = createCircleCallBtn("✕", "#FF453A") {
            rejectCall()
            hide()
        }
        val acceptBtn = createCircleCallBtn("✓", "#30D158") {
            acceptCall()
            hide()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = context.dpInt(8f)
        }

        root.addView(textCol)
        root.addView(rejectBtn)
        root.addView(acceptBtn)
    }

    private fun createCircleCallBtn(symbol: String, hex: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = symbol
            textSize = 15f
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = createGlassDrawable(Color.parseColor(hex), 0, 0, context.dp(18f))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(36f), context.dpInt(36f))
            setOnClickListener { onClick() }
        }
    }

    fun showIncomingCall(mode: CallHandlingMode) {
        if (mode == CallHandlingMode.DEFAULT_SYSTEM) return
        cancelCountdown()
        val safe = windowManager.safeUsableBounds(context)
        params.y = safe.top + context.dpInt(12f)
        titleTv.text = "Panggilan Masuk"

        if (!attached) {
            runCatching {
                windowManager.addView(root, params)
                attached = true
            }
        }

        when (mode) {
            CallHandlingMode.OVERLAY_ONLY -> subTv.text = "Ketuk terima atau tolak tanpa keluar game"
            CallHandlingMode.AUTO_REJECT -> startCountdown(3, "Menolak otomatis dalam") { rejectCall(); hide() }
            CallHandlingMode.AUTO_ANSWER -> startCountdown(3, "Menerima otomatis dalam") { acceptCall(); hide() }
            CallHandlingMode.DEFAULT_SYSTEM -> Unit
        }
    }

    private fun startCountdown(seconds: Int, prefix: String, onDone: () -> Unit) {
        var remaining = seconds
        val r = object : Runnable {
            override fun run() {
                if (!attached) return
                if (remaining <= 0) {
                    onDone()
                } else {
                    subTv.text = "$prefix ${remaining} dtk..."
                    remaining--
                    handler.postDelayed(this, 1000L)
                }
            }
        }
        countdownRunnable = r
        handler.post(r)
    }

    private fun cancelCountdown() {
        countdownRunnable?.let { handler.removeCallbacks(it) }
        countdownRunnable = null
    }

    @SuppressLint("MissingPermission")
    private fun acceptCall() {
        val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            @Suppress("DEPRECATION")
            runCatching { tm.acceptRingingCall() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun rejectCall() {
        val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            @Suppress("DEPRECATION")
            runCatching { tm.endCall() }
        }
    }

    fun hide() {
        cancelCountdown()
        if (!attached) return
        runCatching { windowManager.removeViewImmediate(root) }
        attached = false
    }
}

class GameCallMonitor(
    private val context: Context,
    private val onRinging: () -> Unit,
    private val onCallIdleOrOffhook: () -> Unit
) {
    private val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private var registered = false
    private var modernCallback: Any? = null

    @Suppress("DEPRECATION")
    private var legacyListener: PhoneStateListener? = null

    fun start() {
        val tm = telephony ?: return
        if (registered) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        if (state == TelephonyManager.CALL_STATE_RINGING) onRinging() else onCallIdleOrOffhook()
                    }
                }
                modernCallback = cb
                tm.registerTelephonyCallback(context.mainExecutor, cb)
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        if (state == TelephonyManager.CALL_STATE_RINGING) onRinging() else onCallIdleOrOffhook()
                    }
                }
                legacyListener = listener
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            }
            registered = true
        }
    }

    fun stop() {
        val tm = telephony ?: return
        if (!registered) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (modernCallback as? TelephonyCallback)?.let { tm.unregisterTelephonyCallback(it) }
                modernCallback = null
            } else {
                @Suppress("DEPRECATION")
                legacyListener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
                legacyListener = null
            }
        }
        registered = false
    }
}

// =============================================================================
// 5. POST-GAME SESSION SUMMARY CARD (Slides in on Exit, Tap or Auto-Dismiss)
// =============================================================================
class PostGameSummaryOverlay(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private var attached = false
    private val handler = Handler(Looper.getMainLooper())
    private val autoHide = Runnable { hide() }
    private var currentView: View? = null

    fun show(summary: GameSessionSummary) {
        hide()
        val mins = summary.durationSec / 60
        val secs = summary.durationSec % 60
        val durStr = if (mins > 0) "${mins}m ${secs}d" else "${secs} detik"

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(18f), context.dpInt(14f), context.dpInt(18f), context.dpInt(14f))
            background = createGlassDrawable(
                Color.argb(238, 18, 21, 29),
                Color.argb(65, 13, 132, 255),
                context.dpInt(1.2f),
                context.dp(24f)
            )
            elevation = context.dp(20f)
            setOnClickListener { hide() }
        }

        val header = TextView(context).apply {
            text = "Ringkasan Game Turbo • ${summary.gameName}"
            textSize = 13.5f
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
        }
        val sub = TextView(context).apply {
            text = "Durasi: $durStr  •  Semua pengaturan sistem telah dikembalikan"
            textSize = 11f
            setTextColor(Color.argb(180, 195, 205, 220))
            setPadding(0, context.dpInt(2f), 0, context.dpInt(10f))
        }

        val statsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        statsRow.addView(statChip("Avg FPS", String.format(Locale.US, "%.0f", summary.avgFps), "#30D158"))
        statsRow.addView(statChip("Stabilitas", "${summary.stabilityPct}%", "#0D84FF"))
        statsRow.addView(statChip("Suhu Maks", String.format(Locale.US, "%.1f°C", summary.peakTempC), "#FF9F0A"))
        statsRow.addView(statChip("Baterai", "-${summary.batteryUsedPct}%", "#FF453A"))

        card.addView(header)
        card.addView(sub)
        card.addView(statsRow)

        val safe = windowManager.safeUsableBounds(context)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = safe.top + context.dpInt(18f)
            applyCutoutFullscreen(this)
        }

        currentView = card
        runCatching {
            windowManager.addView(card, params)
            attached = true
            handler.postDelayed(autoHide, 7000L)
        }
    }

    private fun statChip(title: String, value: String, colorHex: String): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(context.dpInt(10f), context.dpInt(6f), context.dpInt(10f), context.dpInt(6f))
            background = createGlassDrawable(Color.argb(30, 255, 255, 255), 0, 0, context.dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(context.dpInt(3f), 0, context.dpInt(3f), 0) }

            addView(TextView(context).apply {
                text = value
                textSize = 14f
                paint.isFakeBoldText = true
                setTextColor(Color.parseColor(colorHex))
                gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = title
                textSize = 10f
                setTextColor(Color.argb(185, 215, 222, 235))
                gravity = Gravity.CENTER
            })
        }
    }

    fun hide() {
        handler.removeCallbacks(autoHide)
        if (!attached) return
        currentView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        currentView = null
        attached = false
    }
}

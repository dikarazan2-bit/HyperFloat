package com.hyperfloat.app.gameturbo

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.hyperfloat.app.overlay.applyCutoutFullscreen
import com.hyperfloat.app.overlay.createGlassDrawable
import com.hyperfloat.app.overlay.dp
import com.hyperfloat.app.overlay.dpInt
import com.hyperfloat.app.physics.HyperHaptics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

/**
 * Xiaomi HyperOS Game Turbo "Play with Screen Off" / AFK Farming AMOLED Blackout Overlay.
 *
 * - Pure #000000 fullscreen surface (turns off every OLED pixel on AMOLED screens)
 * - Minimum window brightness (0.01f) while active — automatically restores exact prior brightness on exit
 * - Keeps game 100% awake & running in foreground (FLAG_KEEP_SCREEN_ON) without triggering onPause()
 * - Full touch shield to prevent accidental pocket taps
 * - Dim AOD-style status (clock, AFK timer, battery, temp, FPS, active 60Hz/Bypass badges) that shifts
 *   position every 60s for AMOLED burn-in protection and fades to 0% pitch-black after 3.5s idle
 * - Pocket-proof unlock: swipe upward > 85dp anywhere on screen
 */
@SuppressLint("ClickableViewAccessibility")
class AfkScreenOffOverlay(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private var attached = false
    private var startElapsedMs = 0L
    private var onUnlockCallback: (() -> Unit)? = null
    private var hapticsEnabled = true

    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    private var rootView: FrameLayout? = null
    private var hudBox: LinearLayout? = null
    private var clockTv: TextView? = null
    private var titleTv: TextView? = null
    private var statsTv: TextView? = null
    private var badgesTv: TextView? = null
    private var hintTv: TextView? = null

    private var gameLabel: String = "Mode AFK"
    private var badgeSummary: String = ""
    private var latestTelemetry: LiveTelemetry = LiveTelemetry()
    private var lastShiftMinute: Long = -1L

    private val fadeToBlackRunnable = Runnable {
        hudBox?.animate()?.alpha(0f)?.setDuration(550)?.start()
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!attached) return
            refreshHudTexts()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    val isActive: Boolean get() = attached

    fun show(
        gameName: String?,
        is60HzActive: Boolean,
        isBypassActive: Boolean,
        haptics: Boolean,
        onUnlock: () -> Unit
    ) {
        if (attached) return
        gameLabel = gameName?.takeIf { it.isNotBlank() } ?: "AFK Farming"
        badgeSummary = buildList {
            if (is60HzActive) add("60Hz Hemat")
            if (isBypassActive) add("Bypass Charging")
            add("Sentuhan Terkunci")
        }.joinToString("  •  ")
        hapticsEnabled = haptics
        onUnlockCallback = onUnlock
        startElapsedMs = SystemClock.elapsedRealtime()
        lastShiftMinute = -1L

        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
        }

        val hud = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(context.dpInt(24f), context.dpInt(20f), context.dpInt(24f), context.dpInt(20f))
            alpha = 0.62f
        }

        val clock = TextView(context).apply {
            textSize = 44f
            setTextColor(Color.argb(215, 232, 238, 248))
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
        }.also { clockTv = it }

        val title = TextView(context).apply {
            textSize = 13.5f
            paint.isFakeBoldText = true
            setTextColor(Color.argb(190, 210, 222, 240))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(4f) }
        }.also { titleTv = it }

        val stats = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.argb(165, 180, 196, 220))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(6f) }
        }.also { statsTv = it }

        val badges = TextView(context).apply {
            text = badgeSummary
            textSize = 10.5f
            setTextColor(Color.argb(175, 100, 185, 255))
            gravity = Gravity.CENTER
            setPadding(context.dpInt(12f), context.dpInt(4f), context.dpInt(12f), context.dpInt(4f))
            background = createGlassDrawable(Color.argb(28, 13, 132, 255), Color.argb(45, 77, 163, 255), context.dpInt(0.8f), context.dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(10f) }
        }.also { badgesTv = it }

        val hint = TextView(context).apply {
            text = "▲  Geser ke atas untuk buka layar"
            textSize = 11.5f
            setTextColor(Color.argb(165, 210, 220, 236))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(22f) }
        }.also { hintTv = it }

        hud.addView(clock)
        hud.addView(title)
        hud.addView(stats)
        hud.addView(badges)
        hud.addView(hint)
        hudBox = hud

        root.addView(
            hud,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        var downY = 0f
        var downX = 0f
        var unlocked = false
        val unlockThresholdPx = context.dp(85f)

        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    downX = event.rawX
                    unlocked = false
                    wakeHudBriefly()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!unlocked) {
                        val dy = downY - event.rawY // positive when swiping UP
                        val dx = abs(event.rawX - downX)
                        if (dy > context.dp(12f) && dy > dx) {
                            val progress = (dy / unlockThresholdPx).coerceIn(0f, 1f)
                            hud.translationY = -dy * 0.35f
                            hud.alpha = (0.62f + progress * 0.38f).coerceAtMost(1f)
                            hint.text = if (progress >= 1f) "Lepas untuk membuka layar" else "▲  Geser ke atas untuk buka layar"
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = downY - event.rawY
                    val dx = abs(event.rawX - downX)
                    if (!unlocked && dy >= unlockThresholdPx && dy > dx) {
                        unlocked = true
                        HyperHaptics.trigger(context, hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
                        hide(notifyCallback = true)
                    } else {
                        hud.animate().translationY(0f).setDuration(180).start()
                        hint.text = "▲  Geser ke atas untuk buka layar"
                        wakeHudBriefly()
                    }
                    true
                }
                else -> true
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        ).apply {
            screenBrightness = 0.01f
            applyCutoutFullscreen(this)
        }

        rootView = root
        runCatching {
            windowManager.addView(root, params)
            attached = true
            refreshHudTexts()
            root.animate().alpha(1f).setDuration(220).start()
            mainHandler.postDelayed(fadeToBlackRunnable, 3500L)
            mainHandler.postDelayed(tickRunnable, 1000L)
        }
    }

    fun updateTelemetry(t: LiveTelemetry) {
        latestTelemetry = t
        if (attached && (hudBox?.alpha ?: 0f) > 0.02f) {
            refreshHudTexts()
        }
    }

    fun hide(notifyCallback: Boolean = false) {
        if (!attached) return
        mainHandler.removeCallbacks(fadeToBlackRunnable)
        mainHandler.removeCallbacks(tickRunnable)
        val cb = onUnlockCallback
        onUnlockCallback = null
        val view = rootView
        rootView = null
        hudBox = null
        clockTv = null
        titleTv = null
        statsTv = null
        badgesTv = null
        hintTv = null
        attached = false
        if (view != null) {
            runCatching { windowManager.removeViewImmediate(view) }
        }
        if (notifyCallback) {
            cb?.invoke()
        }
    }

    private fun wakeHudBriefly() {
        mainHandler.removeCallbacks(fadeToBlackRunnable)
        refreshHudTexts()
        hudBox?.animate()?.alpha(0.62f)?.setDuration(150)?.start()
        mainHandler.postDelayed(fadeToBlackRunnable, 3500L)
    }

    private fun refreshHudTexts() {
        val elapsedSec = ((SystemClock.elapsedRealtime() - startElapsedMs) / 1000L).coerceAtLeast(0L)
        val mins = elapsedSec / 60L
        val secs = elapsedSec % 60L
        val hrs = mins / 60L
        val durText = if (hrs > 0) {
            String.format(Locale.US, "%dj %02dm", hrs, mins % 60L)
        } else {
            String.format(Locale.US, "%02dm %02dd", mins, secs)
        }

        clockTv?.text = timeFmt.format(Date())
        titleTv?.text = "$gameLabel  •  AFK $durText"
        val t = latestTelemetry
        statsTv?.text = String.format(
            Locale.US,
            "Baterai %d%%  •  %.1f°C  •  %d FPS",
            t.batteryPct,
            t.batteryTempC,
            t.fps
        )

        // Shift HUD subtly once per minute to eliminate any AMOLED burn-in risk
        if (mins != lastShiftMinute) {
            lastShiftMinute = mins
            val ox = Random.nextInt(-18, 19)
            val oy = Random.nextInt(-18, 19)
            hudBox?.translationX = context.dp(ox.toFloat())
            hudBox?.translationY = context.dp(oy.toFloat())
        }
    }
}

package com.hyperfloat.app.gameturbo

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.hyperfloat.app.overlay.applyCutoutFullscreen
import com.hyperfloat.app.overlay.createGlassDrawable
import com.hyperfloat.app.overlay.dp
import com.hyperfloat.app.overlay.dpInt
import com.hyperfloat.app.overlay.safeCoerceIn
import com.hyperfloat.app.overlay.screenSizePx
import com.hyperfloat.app.root.PrivilegedBridge
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Per-game hardware button to touch coordinate Key Mapper (inspired by crDroid/AxionOS GameSpace mapper).
 *
 * - Edit Mode: shows draggable VOL+ / VOL- circular target pins on top of the live game
 * - Play Mode: HyperAccessibilityService intercepts mapped hardware keys and calls onHardwareKeyEvent(),
 *   injecting real ACTION_DOWN / ACTION_UP touches directly at the mapped coordinates via Root/Shizuku!
 */
@SuppressLint("ClickableViewAccessibility")
class KeyMapperManager(
    private val context: Context,
    private val windowManager: WindowManager,
    private val prefsStore: GameTurboPrefsStore
) {
    private val injectorExecutor = Executors.newSingleThreadExecutor()
    private val activeDownTimes = ConcurrentHashMap<Int, Long>()

    @Volatile
    var activeGamePackage: String? = null

    private var editAttached = false
    private var editRoot: FrameLayout? = null
    private var editingPoints = mutableListOf<TapMappingPoint>()

    fun onHardwareKeyEvent(event: KeyEvent): Boolean {
        if (editAttached) return false
        val pkg = activeGamePackage ?: return false
        val mappings = prefsStore.current.tapMappingsByPackage[pkg] ?: return false
        val mapped = mappings.firstOrNull { it.keyCode == event.keyCode } ?: return false

        val svc = PrivilegedBridge.getDisplayService() ?: return false
        val (sw, sh) = windowManager.screenSizePx(context)
        val px = (mapped.xFraction * sw).coerceIn(1f, (sw - 1).toFloat())
        val py = (mapped.yFraction * sh).coerceIn(1f, (sh - 1).toFloat())

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount > 0) return true
                val downTime = SystemClock.uptimeMillis()
                activeDownTimes[event.keyCode] = downTime
                injectorExecutor.execute {
                    runCatching { svc.injectTouchAction(0, MotionEvent.ACTION_DOWN, px, py, downTime) }
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                val downTime = activeDownTimes.remove(event.keyCode) ?: SystemClock.uptimeMillis()
                injectorExecutor.execute {
                    runCatching { svc.injectTouchAction(0, MotionEvent.ACTION_UP, px, py, downTime) }
                }
                return true
            }
        }
        return false
    }

    fun openEditor(packageName: String) {
        closeEditor()
        activeGamePackage = packageName
        editingPoints = prefsStore.current.tapMappingsByPackage[packageName]?.toMutableList() ?: mutableListOf()

        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(95, 8, 10, 16))
        }
        editRoot = root

        // Top toolbar
        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpInt(12f), context.dpInt(8f), context.dpInt(12f), context.dpInt(8f))
            background = createGlassDrawable(
                Color.argb(235, 20, 23, 32),
                Color.argb(65, 255, 255, 255),
                context.dpInt(1f),
                context.dp(22f)
            )
        }

        val pinLayer = FrameLayout(context)
        root.addView(pinLayer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        fun renderPins() {
            pinLayer.removeAllViews()
            val (sw, sh) = windowManager.screenSizePx(context)
            val pinSize = context.dpInt(52f)

            editingPoints.forEachIndexed { idx, pt ->
                val pin = TextView(context).apply {
                    text = pt.label
                    textSize = 11.5f
                    paint.isFakeBoldText = true
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = createGlassDrawable(
                        Color.argb(215, 13, 132, 255),
                        Color.WHITE,
                        context.dpInt(2f),
                        context.dp(26f)
                    )
                    elevation = context.dp(10f)
                }
                val lp = FrameLayout.LayoutParams(pinSize, pinSize, Gravity.TOP or Gravity.START).apply {
                    leftMargin = (pt.xFraction * sw - pinSize / 2f).toInt().safeCoerceIn(0, sw - pinSize)
                    topMargin = (pt.yFraction * sh - pinSize / 2f).toInt().safeCoerceIn(0, sh - pinSize)
                }

                var dx0 = 0f
                var dy0 = 0f
                var startL = 0
                var startT = 0
                pin.setOnTouchListener { v, ev ->
                    val curLp = v.layoutParams as FrameLayout.LayoutParams
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            dx0 = ev.rawX
                            dy0 = ev.rawY
                            startL = curLp.leftMargin
                            startT = curLp.topMargin
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val newL = (startL + (ev.rawX - dx0).toInt()).safeCoerceIn(0, sw - pinSize)
                            val newT = (startT + (ev.rawY - dy0).toInt()).safeCoerceIn(0, sh - pinSize)
                            curLp.leftMargin = newL
                            curLp.topMargin = newT
                            v.layoutParams = curLp
                            editingPoints[idx] = pt.copy(
                                xFraction = ((newL + pinSize / 2f) / sw).coerceIn(0.03f, 0.97f),
                                yFraction = ((newT + pinSize / 2f) / sh).coerceIn(0.03f, 0.97f)
                            )
                            true
                        }
                        else -> false
                    }
                }
                pinLayer.addView(pin, lp)
            }
        }

        fun addKeyPin(keyCode: Int, defaultX: Float, defaultY: Float) {
            if (editingPoints.any { it.keyCode == keyCode }) return
            editingPoints.add(
                TapMappingPoint(
                    id = "key_$keyCode",
                    keyCode = keyCode,
                    label = TapMappingPoint.keyLabel(keyCode),
                    xFraction = defaultX,
                    yFraction = defaultY
                )
            )
            renderPins()
        }

        toolbar.addView(toolbarBtn("+ VOL+", "#0D84FF") { addKeyPin(KeyEvent.KEYCODE_VOLUME_UP, 0.78f, 0.68f) })
        toolbar.addView(toolbarBtn("+ VOL-", "#FF9F0A") { addKeyPin(KeyEvent.KEYCODE_VOLUME_DOWN, 0.66f, 0.74f) })
        toolbar.addView(toolbarBtn("Reset", "#FF453A") {
            editingPoints.clear()
            renderPins()
        })
        toolbar.addView(toolbarBtn("Simpan ✓", "#30D158") {
            prefsStore.update { cur ->
                val map = cur.tapMappingsByPackage.toMutableMap()
                if (editingPoints.isEmpty()) map.remove(packageName) else map[packageName] = editingPoints.toList()
                cur.copy(tapMappingsByPackage = map)
            }
            Toast.makeText(context, "Key Mapper disimpan (${editingPoints.size} tombol)", Toast.LENGTH_SHORT).show()
            closeEditor()
        })

        root.addView(
            toolbar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = context.dpInt(18f) }
        )

        renderPins()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            applyCutoutFullscreen(this)
        }

        runCatching {
            windowManager.addView(root, params)
            editAttached = true
        }
    }

    private fun toolbarBtn(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
            setPadding(context.dpInt(11f), context.dpInt(7f), context.dpInt(11f), context.dpInt(7f))
            background = createGlassDrawable(Color.parseColor(colorHex), 0, 0, context.dp(14f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(context.dpInt(4f), 0, context.dpInt(4f), 0) }
            setOnClickListener { onClick() }
        }
    }

    fun closeEditor() {
        if (!editAttached) return
        editRoot?.let { runCatching { windowManager.removeViewImmediate(it) } }
        editRoot = null
        editAttached = false
    }

    fun destroy() {
        closeEditor()
        injectorExecutor.shutdown()
    }
}

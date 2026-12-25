package com.hyperfloat.app.gameturbo

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.hyperfloat.app.model.HyperPrefs
import com.hyperfloat.app.model.LaunchTarget
import com.hyperfloat.app.model.SidebarSide
import com.hyperfloat.app.overlay.applyCutoutFullscreen
import com.hyperfloat.app.overlay.createGlassDrawable
import com.hyperfloat.app.overlay.dp
import com.hyperfloat.app.overlay.dpInt
import com.hyperfloat.app.overlay.safeUsableBounds
import com.hyperfloat.app.overlay.screenSizePx
import com.hyperfloat.app.physics.HyperHaptics
import java.util.Locale

/**
 * Authentic Xiaomi HyperOS Game Turbo wide translucent dark-glass overlay panel.
 *
 * Includes:
 * - Live FPS + Canvas FPS Line Graph (Min/Avg/Max/Stability) + Temp/Battery/Ping header
 * - Wild Boost / Balanced / Battery performance mode switcher
 * - Quick Floating Window app row (launches directly into HyperOS 2.0 Floating Windows!)
 * - Quick Brightness slider
 * - 2x4 Quick Action Tile Grid (Boost RAM, Bypass Charge, Danmaku, FPS HUD, Crosshair, Key Map, Refresh Rate, Screenshot)
 * - Compact Media Controls (Prev / Play-Pause / Next)
 */
@SuppressLint("ClickableViewAccessibility")
class HyperGameTurboPanel(
    private val context: Context,
    private val windowManager: WindowManager,
    private val controller: GameSessionController,
    private val getHyperPrefs: () -> HyperPrefs,
    private val onLaunchFloatingTarget: (LaunchTarget) -> Unit,
    private val onPanelClosed: () -> Unit
) {
    private var attached = false
    private val panelRoot = FrameLayout(context)

    // Live-updated widgets while panel is open
    private var fpsBadgeTv: TextView? = null
    private var metaInfoTv: TextView? = null
    private var fpsStatsTv: TextView? = null
    private var fpsGraphView: FpsSparklineView? = null

    private val panelParams = WindowManager.LayoutParams(
        context.dpInt(322f),
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT
    ).apply {
        applyCutoutFullscreen(this)
    }

    fun isOpen(): Boolean = attached

    fun open(side: SidebarSide) {
        if (attached) return
        val hyperPrefs = getHyperPrefs()
        HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)

        panelRoot.removeAllViews()
        val gtPrefs = controller.prefsStore.current
        val activeGame = controller.activeSession.value
        val telemetry = controller.telemetry.value

        val radius = context.dp(26f)
        val container = FrameLayout(context).apply {
            background = createGlassDrawable(
                Color.argb(238, 17, 20, 28),
                Color.argb(58, 255, 255, 255),
                context.dpInt(1.1f),
                radius
            )
            elevation = context.dp(22f)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(14f), context.dpInt(12f), context.dpInt(14f), context.dpInt(12f))
        }

        // 1. HEADER: Game Title + Live FPS + Temp / Battery / Ping
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(context).apply {
            text = activeGame?.gameName ?: "HyperOS Game Turbo"
            textSize = 15f
            paint.isFakeBoldText = true
            setSingleLine(true)
            setTextColor(Color.WHITE)
        }
        val metaTv = TextView(context).apply {
            textSize = 11f
            setTextColor(Color.argb(190, 200, 210, 228))
        }.also { metaInfoTv = it }
        titleCol.addView(titleTv)
        titleCol.addView(metaTv)

        val fpsBadge = TextView(context).apply {
            textSize = 15f
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#30D158"))
            setPadding(context.dpInt(10f), context.dpInt(5f), context.dpInt(10f), context.dpInt(5f))
            background = createGlassDrawable(Color.argb(38, 48, 209, 88), 0, 0, context.dp(12f))
        }.also { fpsBadgeTv = it }

        headerRow.addView(titleCol)
        headerRow.addView(fpsBadge)
        content.addView(headerRow)

        // 2. LIVE FPS GRAPH + STABILITY SUMMARY
        val graphCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(10f), context.dpInt(8f), context.dpInt(10f), context.dpInt(8f))
            background = createGlassDrawable(Color.argb(26, 255, 255, 255), 0, 0, context.dp(16f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(8f) }
        }
        val statsTv = TextView(context).apply {
            textSize = 10.5f
            setTextColor(Color.argb(200, 210, 220, 238))
        }.also { fpsStatsTv = it }
        val sparkline = FpsSparklineView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dpInt(42f)
            ).apply { topMargin = context.dpInt(4f) }
        }.also { fpsGraphView = it }
        graphCard.addView(statsTv)
        graphCard.addView(sparkline)
        content.addView(graphCard)

        // 3. PERFORMANCE MODE SEGMENTED BAR (Hemat | Seimbang | Wild Boost)
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(8f) }
        }
        val currentMode = controller.currentMode.value
        GamePerformanceMode.entries.forEach { mode ->
            val selected = mode == currentMode
            val accent = when (mode) {
                GamePerformanceMode.PERFORMANCE -> Color.parseColor("#FF6A00") // HyperOS Wild Boost Orange
                GamePerformanceMode.BALANCED -> Color.parseColor("#0D84FF")
                GamePerformanceMode.BATTERY -> Color.parseColor("#30D158")
            }
            val btn = TextView(context).apply {
                text = if (mode == GamePerformanceMode.PERFORMANCE) "🔥 ${mode.label}" else mode.label
                textSize = 11.5f
                paint.isFakeBoldText = selected
                gravity = Gravity.CENTER
                setTextColor(if (selected) Color.WHITE else Color.argb(185, 220, 228, 240))
                setPadding(context.dpInt(6f), context.dpInt(8f), context.dpInt(6f), context.dpInt(8f))
                background = createGlassDrawable(
                    if (selected) accent else Color.argb(26, 255, 255, 255),
                    0,
                    0,
                    context.dp(13f)
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(context.dpInt(2.5f), 0, context.dpInt(2.5f), 0)
                }
                setOnClickListener {
                    HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
                    controller.setPerformanceMode(mode)
                    close()
                    open(side)
                }
            }
            modeRow.addView(btn)
        }
        content.addView(modeRow)

        // 4. QUICK FLOATING APPS ROW (Tap -> Launches in HyperOS 2.0 Floating Window!)
        val floatSectionLabel = TextView(context).apply {
            text = "Jendela Mengambang Cepat"
            textSize = 10.5f
            setTextColor(Color.argb(175, 200, 210, 228))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(10f); bottomMargin = context.dpInt(5f) }
        }
        content.addView(floatSectionLabel)

        val appsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val appsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        loadQuickFloatingApps(hyperPrefs.pinnedPackages).forEach { app ->
            val iconSize = context.dpInt(40f)
            val sq = context.dp(12f)
            val iv = ImageView(context).apply {
                setImageDrawable(app.icon)
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, sq)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                    marginEnd = context.dpInt(8f)
                }
                setOnClickListener {
                    close()
                    onLaunchFloatingTarget(LaunchTarget.InstalledApp(app.packageName, app.activityName, app.label))
                }
            }
            appsRow.addView(iv)
        }
        appsScroll.addView(appsRow)
        content.addView(appsScroll)

        // 5. BRIGHTNESS SLIDER
        val brightRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpInt(10f), context.dpInt(6f), context.dpInt(10f), context.dpInt(6f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(14f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(8f) }
        }
        brightRow.addView(TextView(context).apply {
            text = "☀"
            textSize = 15f
            setTextColor(Color.parseColor("#FF9F0A"))
            setPadding(0, 0, context.dpInt(8f), 0)
        })
        val currentBright = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 140)
        }.getOrDefault(140)
        val seekBar = SeekBar(context).apply {
            max = 255
            progress = currentBright.coerceIn(10, 255)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) controller.setScreenBrightness(value.coerceIn(12, 255))
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        brightRow.addView(seekBar)
        content.addView(brightRow)

        // 6. 2x4 HYPEROS QUICK ACTION TILE GRID
        val grid = GridLayout(context).apply {
            columnCount = 4
            rowCount = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(8f) }
        }

        val rrLabel = if (gtPrefs.refreshRateLockHz == 0) "Auto Hz" else "${gtPrefs.refreshRateLockHz}Hz"
        val tiles = listOf(
            TileDef("🚀", "Boost", false) {
                controller.boostMemoryNow()
            },
            TileDef("⚡", "Bypass", gtPrefs.bypassCharging) {
                controller.toggleBypassCharging()
                close(); open(side)
            },
            TileDef("💬", "Danmaku", gtPrefs.danmakuEnabled) {
                controller.toggleDanmaku()
                close(); open(side)
            },
            TileDef("📊", "FPS", gtPrefs.showFloatingFps) {
                controller.toggleFloatingFps()
                close(); open(side)
            },
            TileDef("⊕", "Aim", gtPrefs.crosshair.enabled) {
                controller.toggleCrosshair()
                close(); open(side)
            },
            TileDef("🎮", "KeyMap", false) {
                close()
                controller.openKeyMapperEditor()
            },
            TileDef("Hz", rrLabel, gtPrefs.refreshRateLockHz > 0) {
                controller.cycleRefreshRateLock()
                close(); open(side)
            },
            TileDef("📷", "Tangkap", false) {
                close()
                controller.captureScreenshot()
            }
        )

        val tileMargin = context.dpInt(3f)
        tiles.forEachIndexed { idx, t ->
            val tileView = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(context.dpInt(4f), context.dpInt(8f), context.dpInt(4f), context.dpInt(8f))
                background = createGlassDrawable(
                    if (t.active) Color.argb(215, 13, 132, 255) else Color.argb(28, 255, 255, 255),
                    0,
                    0,
                    context.dp(14f)
                )
                layoutParams = GridLayout.LayoutParams(
                    GridLayout.spec(idx / 4),
                    GridLayout.spec(idx % 4, 1f)
                ).apply {
                    width = 0
                    height = LinearLayout.LayoutParams.WRAP_CONTENT
                    setMargins(tileMargin, tileMargin, tileMargin, tileMargin)
                }
                setOnClickListener {
                    HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
                    t.onClick()
                }
                addView(TextView(context).apply {
                    text = t.icon
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                })
                addView(TextView(context).apply {
                    text = t.label
                    textSize = 9.5f
                    setSingleLine(true)
                    setTextColor(if (t.active) Color.WHITE else Color.argb(205, 225, 232, 245))
                    gravity = Gravity.CENTER
                })
            }
            grid.addView(tileView)
        }
        content.addView(grid)

        // 7. COMPACT MEDIA CONTROLLER STRIP
        val mediaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpInt(10f), context.dpInt(6f), context.dpInt(10f), context.dpInt(6f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(14f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(8f) }
        }
        mediaRow.addView(TextView(context).apply {
            text = "♪ Kontrol Musik"
            textSize = 11.5f
            setTextColor(Color.argb(215, 230, 236, 248))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        mediaRow.addView(mediaBtn("⏮") { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) })
        mediaRow.addView(mediaBtn("⏯") { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) })
        mediaRow.addView(mediaBtn("⏭") { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) })
        content.addView(mediaRow)

        scroll.addView(content)
        container.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        panelRoot.addView(
            container,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        panelRoot.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                close()
                true
            } else {
                false
            }
        }

        val safe = windowManager.safeUsableBounds(context)
        val (sw, sh) = windowManager.screenSizePx(context)
        val isLandscape = sw > sh
        val panelW = context.dpInt(if (isLandscape) 318f else 326f).coerceAtMost(safe.width() - context.dpInt(16f))
        val maxPanelH = (safe.height() * if (isLandscape) 0.90f else 0.72f).toInt().coerceAtLeast(context.dpInt(220f))

        panelParams.width = panelW
        panelParams.height = maxPanelH
        val isRight = side == SidebarSide.RIGHT
        panelParams.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.TOP
        panelParams.x = (if (isRight) (sw - safe.right) else safe.left) + context.dpInt(10f)
        panelParams.y = safe.top + ((safe.height() - maxPanelH) / 2).coerceAtLeast(context.dpInt(8f))

        container.translationX = if (isRight) panelW.toFloat() * 0.25f else -panelW.toFloat() * 0.25f
        container.alpha = 0f

        updateTelemetry(telemetry)

        runCatching {
            windowManager.addView(panelRoot, panelParams)
            attached = true
            container.animate().translationX(0f).alpha(1f).setDuration(190).start()
        }
    }

    fun updateTelemetry(t: LiveTelemetry) {
        if (!attached) return
        fpsBadgeTv?.text = "${t.fps} FPS"
        fpsBadgeTv?.setTextColor(
            when {
                t.fps >= 55 -> Color.parseColor("#30D158")
                t.fps >= 35 -> Color.parseColor("#FF9F0A")
                else -> Color.parseColor("#FF453A")
            }
        )
        val pingStr = if (t.pingMs > 0) "${t.pingMs}ms" else "--"
        metaInfoTv?.text = String.format(
            Locale.US,
            "🔋 %d%%  •  🌡 %.1f°C  •  📶 %s",
            t.batteryPct,
            t.batteryTempC,
            pingStr
        )
        fpsStatsTv?.text = String.format(
            Locale.US,
            "Min %d  •  Avg %.0f  •  Max %d  •  Stabilitas %d%%",
            t.minFps,
            t.avgFps,
            t.maxFps,
            t.stabilityPct
        )
        fpsGraphView?.setSamples(t.fpsHistory)
    }

    fun close() {
        if (!attached) return
        runCatching { windowManager.removeViewImmediate(panelRoot) }
        attached = false
        fpsBadgeTv = null
        metaInfoTv = null
        fpsStatsTv = null
        fpsGraphView = null
        onPanelClosed()
    }

    private fun mediaBtn(symbol: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = symbol
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = createGlassDrawable(Color.argb(30, 255, 255, 255), 0, 0, context.dp(10f))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(34f), context.dpInt(30f)).apply {
                marginStart = context.dpInt(6f)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now + 10, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private data class TileDef(val icon: String, val label: String, val active: Boolean, val onClick: () -> Unit)

    private data class QuickApp(
        val packageName: String,
        val activityName: String,
        val label: String,
        val icon: android.graphics.drawable.Drawable
    )

    private fun loadQuickFloatingApps(pinned: List<String>): List<QuickApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_ALL) }.getOrDefault(emptyList())
        val byPkg = resolved.filter { it.activityInfo.packageName != context.packageName }
            .associateBy { it.activityInfo.packageName }

        val list = if (pinned.isNotEmpty()) {
            pinned.mapNotNull { byPkg[it] }
        } else {
            resolved.filter { it.activityInfo.packageName != context.packageName }
                .sortedBy { it.loadLabel(pm).toString().lowercase() }
                .take(8)
        }
        return list.mapNotNull { ri ->
            runCatching {
                QuickApp(ri.activityInfo.packageName, ri.activityInfo.name, ri.loadLabel(pm).toString(), ri.loadIcon(pm))
            }.getOrNull()
        }
    }

    /**
     * Smooth HyperOS-style glowing Canvas FPS line graph.
     */
    private class FpsSparklineView(context: Context) : View(context) {
        private var samples: List<Int> = emptyList()
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(2f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#30D158")
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(0.6f)
            color = Color.argb(36, 255, 255, 255)
        }
        private val linePath = Path()
        private val fillPath = Path()

        fun setSamples(list: List<Int>) {
            samples = list
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            // Subtle reference grid lines
            canvas.drawLine(0f, h * 0.25f, w, h * 0.25f, gridPaint)
            canvas.drawLine(0f, h * 0.75f, w, h * 0.75f, gridPaint)

            if (samples.size < 2) return
            val maxScale = (samples.maxOrNull()?.coerceAtLeast(60) ?: 60).toFloat()

            linePath.reset()
            fillPath.reset()
            val stepX = w / (samples.size - 1).coerceAtLeast(1)

            samples.forEachIndexed { i, fps ->
                val x = i * stepX
                val norm = (fps / maxScale).coerceIn(0f, 1f)
                val y = h - norm * (h - context.dp(6f)) - context.dp(3f)
                if (i == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, h)
                    fillPath.lineTo(x, y)
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(w, h)
            fillPath.close()

            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                Color.argb(95, 48, 209, 88),
                Color.argb(0, 48, 209, 88),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(fillPath, fillPaint)
            canvas.drawPath(linePath, linePaint)
        }
    }
}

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
import android.text.TextUtils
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
 * Authentic Xiaomi HyperOS 2.0 Game Turbo wide translucent dark-glass overlay panel.
 *
 * - Landscape: Wide 2-column dashboard (~520dp) so ALL 12 quick tiles, FPS graph, sliders,
 *   media controls, and quick floating apps are 100% visible with ZERO cut-off!
 * - Portrait: Compact scrollable single-column layout.
 * - Built-in In-Game Floating App Picker ("✎ Atur" / "+"): choose exact apps to display
 *   in both Game Turbo & Smart Sidebar without leaving the game!
 */
@SuppressLint("ClickableViewAccessibility")
class HyperGameTurboPanel(
    private val context: Context,
    private val windowManager: WindowManager,
    private val controller: GameSessionController,
    private val getHyperPrefs: () -> HyperPrefs,
    private val onUpdatePinnedPackages: (List<String>) -> Unit,
    private val onLaunchFloatingTarget: (LaunchTarget) -> Unit,
    private val onPanelClosed: () -> Unit
) {
    private var attached = false
    private var pickerMode = false
    private var currentSide = SidebarSide.RIGHT
    private val panelRoot = FrameLayout(context)

    // Live-updated widgets while dashboard is open
    private var fpsBadgeTv: TextView? = null
    private var metaInfoTv: TextView? = null
    private var fpsStatsTv: TextView? = null
    private var fpsGraphView: FpsSparklineView? = null

    private val panelParams = WindowManager.LayoutParams(
        context.dpInt(334f),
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
        currentSide = side
        pickerMode = false
        val hyperPrefs = getHyperPrefs()
        HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
        renderPanel(side = side, animateIn = true)
    }

    private fun refreshInPlace() {
        if (!attached) return
        renderPanel(side = currentSide, animateIn = false)
    }

    private fun renderPanel(side: SidebarSide, animateIn: Boolean) {
        val hyperPrefs = getHyperPrefs()
        val gtPrefs = controller.prefsStore.current
        val activeGame = controller.activeSession.value
        val telemetry = controller.telemetry.value

        val safe = windowManager.safeUsableBounds(context)
        val (sw, sh) = windowManager.screenSizePx(context)
        val isLandscape = sw > sh

        panelRoot.removeAllViews()
        fpsBadgeTv = null
        metaInfoTv = null
        fpsStatsTv = null
        fpsGraphView = null

        val radius = context.dp(24f)
        val container = FrameLayout(context).apply {
            background = createGlassDrawable(
                Color.argb(242, 16, 19, 27),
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

        val innerView: View = if (pickerMode) {
            buildAppPickerView(hyperPrefs)
        } else if (isLandscape) {
            buildLandscapeDashboard(hyperPrefs, gtPrefs, activeGame, side)
        } else {
            buildPortraitDashboard(hyperPrefs, gtPrefs, activeGame, side)
        }

        container.addView(
            innerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        panelRoot.addView(
            container,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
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

        val targetWidthDp = when {
            pickerMode -> if (isLandscape) 380f else 326f
            isLandscape -> 520f
            else -> 334f
        }
        val panelW = context.dpInt(targetWidthDp).coerceAtMost(safe.width() - context.dpInt(16f))
        val maxPanelH = (safe.height() * if (isLandscape) 0.92f else 0.78f).toInt().coerceAtLeast(context.dpInt(240f))

        panelParams.width = panelW
        panelParams.height = maxPanelH
        val isRight = side == SidebarSide.RIGHT
        panelParams.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.TOP
        panelParams.x = (if (isRight) (sw - safe.right) else safe.left) + context.dpInt(10f)
        panelParams.y = safe.top + ((safe.height() - maxPanelH) / 2).coerceAtLeast(context.dpInt(6f))

        if (!pickerMode) {
            updateTelemetry(telemetry)
        }

        if (!attached) {
            if (animateIn) {
                container.translationX = if (isRight) panelW.toFloat() * 0.22f else -panelW.toFloat() * 0.22f
                container.alpha = 0f
            }
            runCatching {
                windowManager.addView(panelRoot, panelParams)
                attached = true
                if (animateIn) {
                    container.animate().translationX(0f).alpha(1f).setDuration(180).start()
                }
            }
        } else {
            runCatching { windowManager.updateViewLayout(panelRoot, panelParams) }
        }
    }

    // -------------------------------------------------------------------------
    // LANDSCAPE WIDE 2-COLUMN DASHBOARD (Zero cut-off!)
    // -------------------------------------------------------------------------
    private fun buildLandscapeDashboard(
        hyperPrefs: HyperPrefs,
        gtPrefs: GameTurboPrefs,
        activeGame: ActiveGameSession?,
        side: SidebarSide
    ): View {
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val columns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(context.dpInt(12f), context.dpInt(10f), context.dpInt(12f), context.dpInt(10f))
        }

        // LEFT COLUMN: Telemetry, FPS Graph, Mode Bar, Brightness + Volume, Media Controls
        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.96f).apply {
                marginEnd = context.dpInt(10f)
            }
        }
        leftCol.addView(buildHeaderRow(activeGame, compact = true))
        leftCol.addView(buildFpsGraphCard(graphHeightDp = 36f))
        leftCol.addView(buildModeRow(hyperPrefs, side))
        leftCol.addView(buildBrightnessAndVolumeCard())
        leftCol.addView(buildMediaRow())

        // RIGHT COLUMN: Quick Floating Apps (+ Atur) + Full 3x4 (12-Tile) Action Grid
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.04f)
        }
        rightCol.addView(buildFloatingAppsSection(hyperPrefs, topMarginDp = 0f))
        rightCol.addView(buildActionTileGrid(hyperPrefs, gtPrefs, side))

        columns.addView(leftCol)
        columns.addView(rightCol)
        scroll.addView(columns)
        return scroll
    }

    // -------------------------------------------------------------------------
    // PORTRAIT SCROLLABLE DASHBOARD
    // -------------------------------------------------------------------------
    private fun buildPortraitDashboard(
        hyperPrefs: HyperPrefs,
        gtPrefs: GameTurboPrefs,
        activeGame: ActiveGameSession?,
        side: SidebarSide
    ): View {
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(14f), context.dpInt(12f), context.dpInt(14f), context.dpInt(12f))
        }
        content.addView(buildHeaderRow(activeGame, compact = false))
        content.addView(buildFpsGraphCard(graphHeightDp = 40f))
        content.addView(buildModeRow(hyperPrefs, side))
        content.addView(buildFloatingAppsSection(hyperPrefs, topMarginDp = 8f))
        content.addView(buildBrightnessAndVolumeCard())
        content.addView(buildActionTileGrid(hyperPrefs, gtPrefs, side))
        content.addView(buildMediaRow())
        scroll.addView(content)
        return scroll
    }

    // -------------------------------------------------------------------------
    // IN-PANEL FLOATING APP PICKER (Choose exact apps right inside the game!)
    // -------------------------------------------------------------------------
    private fun buildAppPickerView(hyperPrefs: HyperPrefs): View {
        val allApps = loadAllLaunchableApps()
        val selected = hyperPrefs.pinnedPackages.toMutableList()

        val rootCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(14f), context.dpInt(12f), context.dpInt(14f), context.dpInt(12f))
        }

        // Picker Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dpInt(8f) }
        }
        val countSubtitle = TextView(context).apply {
            text = "${selected.size} dipilih (tampil di Game Turbo & Sidebar)"
            textSize = 11f
            setTextColor(Color.argb(185, 200, 212, 232))
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = "Pilih Aplikasi Mengambang"
                textSize = 14.5f
                paint.isFakeBoldText = true
                setTextColor(Color.WHITE)
            })
            addView(countSubtitle)
        }
        val doneBtn = TextView(context).apply {
            text = "✓ Simpan"
            textSize = 12f
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
            setPadding(context.dpInt(12f), context.dpInt(6f), context.dpInt(12f), context.dpInt(6f))
            background = createGlassDrawable(Color.parseColor("#0D84FF"), 0, 0, context.dp(12f))
            setOnClickListener {
                HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
                onUpdatePinnedPackages(selected.toList())
                pickerMode = false
                refreshInPlace()
            }
        }
        header.addView(titleCol)
        header.addView(doneBtn)
        rootCol.addView(header)

        val listScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val listCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Put currently selected apps at the top, followed by the rest alphabetically
        val sortedApps = allApps.sortedByDescending { it.packageName in selected }
        val sq = context.dp(10f)
        val iconPx = context.dpInt(34f)

        sortedApps.forEach { app ->
            val checkBadge = TextView(context).apply {
                textSize = 12f
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(context.dpInt(26f), context.dpInt(26f))
            }

            fun updateBadgeStyle(checked: Boolean) {
                checkBadge.text = if (checked) "✓" else "+"
                checkBadge.setTextColor(if (checked) Color.WHITE else Color.argb(170, 210, 220, 236))
                checkBadge.background = createGlassDrawable(
                    if (checked) Color.parseColor("#0D84FF") else Color.argb(30, 255, 255, 255),
                    0,
                    0,
                    context.dp(13f)
                )
            }
            updateBadgeStyle(app.packageName in selected)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dpInt(8f), context.dpInt(6f), context.dpInt(8f), context.dpInt(6f))
                background = createGlassDrawable(Color.argb(18, 255, 255, 255), 0, 0, context.dp(12f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dpInt(5f) }

                addView(ImageView(context).apply {
                    setImageDrawable(app.icon)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, sq)
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(iconPx, iconPx).apply {
                        marginEnd = context.dpInt(10f)
                    }
                })
                addView(TextView(context).apply {
                    text = app.label
                    textSize = 13f
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = context.dpInt(8f)
                    }
                })
                addView(checkBadge)

                setOnClickListener {
                    HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
                    if (app.packageName in selected) {
                        selected.remove(app.packageName)
                    } else {
                        selected.add(app.packageName)
                    }
                    updateBadgeStyle(app.packageName in selected)
                    countSubtitle.text = "${selected.size} dipilih (tampil di Game Turbo & Sidebar)"
                }
            }
            listCol.addView(row)
        }

        listScroll.addView(listCol)
        rootCol.addView(listScroll)
        return rootCol
    }

    // -------------------------------------------------------------------------
    // DASHBOARD SECTIONS
    // -------------------------------------------------------------------------
    private fun buildHeaderRow(activeGame: ActiveGameSession?, compact: Boolean): LinearLayout {
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = activeGame?.gameName ?: "HyperOS Game Turbo"
            textSize = if (compact) 13.5f else 15f
            paint.isFakeBoldText = true
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(context).apply {
            textSize = if (compact) 10f else 11f
            setTextColor(Color.argb(190, 200, 210, 228))
        }.also { metaInfoTv = it })

        val fpsBadge = TextView(context).apply {
            textSize = if (compact) 13f else 15f
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#30D158"))
            setPadding(context.dpInt(8f), context.dpInt(4f), context.dpInt(8f), context.dpInt(4f))
            background = createGlassDrawable(Color.argb(38, 48, 209, 88), 0, 0, context.dp(10f))
        }.also { fpsBadgeTv = it }

        headerRow.addView(titleCol)
        headerRow.addView(fpsBadge)
        return headerRow
    }

    private fun buildFpsGraphCard(graphHeightDp: Float): LinearLayout {
        val graphCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(9f), context.dpInt(6f), context.dpInt(9f), context.dpInt(6f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(14f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(6f) }
        }
        graphCard.addView(TextView(context).apply {
            textSize = 10f
            setTextColor(Color.argb(200, 210, 220, 238))
        }.also { fpsStatsTv = it })
        graphCard.addView(FpsSparklineView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dpInt(graphHeightDp)
            ).apply { topMargin = context.dpInt(3f) }
        }.also { fpsGraphView = it })
        return graphCard
    }

    private fun buildModeRow(hyperPrefs: HyperPrefs, side: SidebarSide): LinearLayout {
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(6f) }
        }
        val currentMode = controller.currentMode.value
        GamePerformanceMode.entries.forEach { mode ->
            val selected = mode == currentMode
            val accent = when (mode) {
                GamePerformanceMode.PERFORMANCE -> Color.parseColor("#FF6A00")
                GamePerformanceMode.BALANCED -> Color.parseColor("#0D84FF")
                GamePerformanceMode.BATTERY -> Color.parseColor("#30D158")
            }
            modeRow.addView(TextView(context).apply {
                text = if (mode == GamePerformanceMode.PERFORMANCE) "🔥 ${mode.label}" else mode.label
                textSize = 11f
                paint.isFakeBoldText = selected
                gravity = Gravity.CENTER
                setSingleLine(true)
                setTextColor(if (selected) Color.WHITE else Color.argb(185, 220, 228, 240))
                setPadding(context.dpInt(4f), context.dpInt(7f), context.dpInt(4f), context.dpInt(7f))
                background = createGlassDrawable(
                    if (selected) accent else Color.argb(26, 255, 255, 255),
                    0,
                    0,
                    context.dp(12f)
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(context.dpInt(2f), 0, context.dpInt(2f), 0)
                }
                setOnClickListener {
                    HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
                    controller.setPerformanceMode(mode)
                    refreshInPlace()
                }
            })
        }
        return modeRow
    }

    private fun buildFloatingAppsSection(hyperPrefs: HyperPrefs, topMarginDp: Float): LinearLayout {
        val sec = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(topMarginDp) }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dpInt(5f) }
        }
        headerRow.addView(TextView(context).apply {
            text = "Jendela Mengambang Cepat"
            textSize = 10.5f
            setTextColor(Color.argb(185, 200, 212, 232))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(TextView(context).apply {
            text = "✎ Atur"
            textSize = 10.5f
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#4DA3FF"))
            setPadding(context.dpInt(8f), context.dpInt(3f), context.dpInt(8f), context.dpInt(3f))
            background = createGlassDrawable(Color.argb(32, 13, 132, 255), 0, 0, context.dp(10f))
            setOnClickListener {
                HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
                pickerMode = true
                refreshInPlace()
            }
        })
        sec.addView(headerRow)

        val appsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val appsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconSize = context.dpInt(38f)
        val sq = context.dp(11f)
        loadQuickFloatingApps(hyperPrefs.pinnedPackages).forEach { app ->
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
                    marginEnd = context.dpInt(7f)
                }
                setOnClickListener {
                    close()
                    onLaunchFloatingTarget(LaunchTarget.InstalledApp(app.packageName, app.activityName, app.label))
                }
            }
            appsRow.addView(iv)
        }
        // Quick "+" button at the end of the row to open picker immediately
        appsRow.addView(TextView(context).apply {
            text = "+"
            textSize = 18f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = createGlassDrawable(Color.argb(36, 255, 255, 255), 0, 0, sq)
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            setOnClickListener {
                HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
                pickerMode = true
                refreshInPlace()
            }
        })

        appsScroll.addView(appsRow)
        sec.addView(appsScroll)
        return sec
    }

    private fun buildBrightnessAndVolumeCard(): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(9f), context.dpInt(5f), context.dpInt(9f), context.dpInt(5f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(14f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(6f) }
        }

        // Brightness row
        val brightRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brightRow.addView(TextView(context).apply {
            text = "☀"
            textSize = 13.5f
            setTextColor(Color.parseColor("#FF9F0A"))
            setPadding(0, 0, context.dpInt(6f), 0)
        })
        val currentBright = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 140)
        }.getOrDefault(140)
        brightRow.addView(SeekBar(context).apply {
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
        })
        card.addView(brightRow)

        // Media Volume row
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
            val volRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dpInt(2f) }
            }
            volRow.addView(TextView(context).apply {
                text = "🔊"
                textSize = 12.5f
                setTextColor(Color.parseColor("#4DA3FF"))
                setPadding(0, 0, context.dpInt(6f), 0)
            })
            volRow.addView(SeekBar(context).apply {
                max = maxVol
                progress = curVol
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                        if (fromUser) {
                            runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0) }
                        }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                })
            })
            card.addView(volRow)
        }

        return card
    }

    private fun buildActionTileGrid(
        hyperPrefs: HyperPrefs,
        gtPrefs: GameTurboPrefs,
        side: SidebarSide
    ): GridLayout {
        val grid = GridLayout(context).apply {
            columnCount = 4
            rowCount = 3
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(7f) }
        }

        val rrLabel = if (gtPrefs.refreshRateLockHz == 0) "Auto Hz" else "${gtPrefs.refreshRateLockHz}Hz"
        val tiles = listOf(
            TileDef("🚀", "Boost", false) {
                controller.boostMemoryNow()
            },
            TileDef("⚡", "Bypass", gtPrefs.bypassCharging) {
                controller.toggleBypassCharging()
                refreshInPlace()
            },
            TileDef("💬", "Danmaku", gtPrefs.danmakuEnabled) {
                controller.toggleDanmaku()
                refreshInPlace()
            },
            TileDef("📊", "FPS", gtPrefs.showFloatingFps) {
                controller.toggleFloatingFps()
                refreshInPlace()
            },
            TileDef("⊕", "Aim", gtPrefs.crosshair.enabled) {
                controller.toggleCrosshair()
                refreshInPlace()
            },
            TileDef("🎮", "KeyMap", false) {
                close()
                controller.openKeyMapperEditor()
            },
            TileDef("Hz", rrLabel, gtPrefs.refreshRateLockHz > 0) {
                controller.cycleRefreshRateLock()
                refreshInPlace()
            },
            TileDef("📷", "Tangkap", false) {
                close()
                controller.captureScreenshot()
            },
            TileDef(if (controller.isScreenRecording) "⏹" else "🎥", if (controller.isScreenRecording) "Stop" else "Rekam", controller.isScreenRecording) {
                controller.toggleScreenRecording()
                if (controller.isScreenRecording) close() else refreshInPlace()
            },
            TileDef("🔕", "DND", gtPrefs.autoDnd) {
                controller.toggleDnd()
                refreshInPlace()
            },
            TileDef("👆", "Touch+", gtPrefs.touchBoost) {
                controller.toggleTouchBoost()
                refreshInPlace()
            },
            TileDef("☀", "Kunci", gtPrefs.disableAutoBrightness) {
                controller.toggleBrightnessLock()
                refreshInPlace()
            }
        )

        val tileMargin = context.dpInt(2.5f)
        tiles.forEachIndexed { idx, t ->
            val activeBg = if (t.icon == "⏹") Color.argb(225, 255, 69, 58) else Color.argb(215, 13, 132, 255)
            val tileView = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(context.dpInt(3f), context.dpInt(7f), context.dpInt(3f), context.dpInt(7f))
                background = createGlassDrawable(
                    if (t.active) activeBg else Color.argb(28, 255, 255, 255),
                    0,
                    0,
                    context.dp(13f)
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
                    textSize = 13.5f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                })
                addView(TextView(context).apply {
                    text = t.label
                    textSize = 9.5f
                    setSingleLine(true)
                    setTextColor(if (t.active) Color.WHITE else Color.argb(210, 225, 232, 245))
                    gravity = Gravity.CENTER
                })
            }
            grid.addView(tileView)
        }
        return grid
    }

    private fun buildMediaRow(): LinearLayout {
        val mediaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpInt(9f), context.dpInt(5f), context.dpInt(9f), context.dpInt(5f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(13f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(6f) }
        }
        mediaRow.addView(TextView(context).apply {
            text = "♪ Musik"
            textSize = 11f
            setTextColor(Color.argb(215, 230, 236, 248))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        mediaRow.addView(mediaBtn("⏮") { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) })
        mediaRow.addView(mediaBtn("⏯") { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) })
        mediaRow.addView(mediaBtn("⏭") { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) })
        return mediaRow
    }

    fun updateTelemetry(t: LiveTelemetry) {
        if (!attached || pickerMode) return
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
        pickerMode = false
        fpsBadgeTv = null
        metaInfoTv = null
        fpsStatsTv = null
        fpsGraphView = null
        onPanelClosed()
    }

    private fun mediaBtn(symbol: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = symbol
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = createGlassDrawable(Color.argb(30, 255, 255, 255), 0, 0, context.dp(9f))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(32f), context.dpInt(28f)).apply {
                marginStart = context.dpInt(5f)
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

    private fun loadAllLaunchableApps(): List<QuickApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_ALL) }.getOrDefault(emptyList())
        return resolved
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
            .mapNotNull { ri ->
                runCatching {
                    QuickApp(ri.activityInfo.packageName, ri.activityInfo.name, ri.loadLabel(pm).toString(), ri.loadIcon(pm))
                }.getOrNull()
            }
    }

    private fun loadQuickFloatingApps(pinned: List<String>): List<QuickApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_ALL) }.getOrDefault(emptyList())
        val byPkg = resolved.filter { it.activityInfo.packageName != context.packageName }
            .associateBy { it.activityInfo.packageName }

        val list = if (pinned.isNotEmpty()) {
            pinned.mapNotNull { byPkg[it] }
        } else {
            // Smart default popular chat/social/browser apps first instead of random A-Z apps!
            val preferred = listOf(
                "com.whatsapp",
                "org.telegram.messenger",
                "com.discord",
                "com.android.chrome",
                "com.google.android.youtube",
                "com.zhiliaoapp.musically",
                "com.instagram.android",
                "com.spotify.music"
            )
            val defaults = preferred.mapNotNull { byPkg[it] }
            if (defaults.isNotEmpty()) {
                defaults
            } else {
                resolved.filter { it.activityInfo.packageName != context.packageName }
                    .sortedBy { it.loadLabel(pm).toString().lowercase() }
                    .take(8)
            }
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

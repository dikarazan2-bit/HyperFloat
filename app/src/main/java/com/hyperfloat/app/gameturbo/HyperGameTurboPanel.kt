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
import android.graphics.RectF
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
import kotlin.math.cos
import kotlin.math.sin

/**
 * Compact, sleek Xiaomi HyperOS 2.0 Game Turbo dark-glass overlay panel.
 *
 * - Compact WRAP_CONTENT height (zero wasted empty bottom space!)
 * - Crisp monochrome HyperOS vector icons drawn via Canvas (zero emojis!)
 * - Landscape 2-column compact layout (~436dp wide) with all 12 quick controls
 * - Built-in In-Game Floating App Picker ("Atur" / "+") synced with Game Turbo & Smart Sidebar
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

    private var fpsBadgeTv: TextView? = null
    private var metaInfoTv: TextView? = null
    private var fpsStatsTv: TextView? = null
    private var fpsGraphView: FpsSparklineView? = null

    private val panelParams = WindowManager.LayoutParams(
        context.dpInt(310f),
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

        val maxPanelH = (safe.height() * if (isLandscape) 0.88f else 0.76f).toInt().coerceAtLeast(context.dpInt(210f))
        val radius = context.dp(22f)
        val container = MaxHeightFrameLayout(context, maxPanelH).apply {
            background = createGlassDrawable(
                Color.argb(240, 16, 19, 27),
                Color.argb(56, 255, 255, 255),
                context.dpInt(1f),
                radius
            )
            elevation = context.dp(20f)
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
            buildLandscapeDashboard(hyperPrefs, gtPrefs, activeGame)
        } else {
            buildPortraitDashboard(hyperPrefs, gtPrefs, activeGame)
        }

        val containerChildHeight = if (pickerMode) maxPanelH else FrameLayout.LayoutParams.WRAP_CONTENT
        container.addView(
            innerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                containerChildHeight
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

        val targetWidthDp = when {
            pickerMode -> if (isLandscape) 340f else 310f
            isLandscape -> 436f
            else -> 312f
        }
        val panelW = context.dpInt(targetWidthDp).coerceAtMost(safe.width() - context.dpInt(16f))

        panelParams.width = panelW
        panelParams.height = if (pickerMode) maxPanelH else WindowManager.LayoutParams.WRAP_CONTENT
        val isRight = side == SidebarSide.RIGHT
        panelParams.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        panelParams.x = (if (isRight) (sw - safe.right) else safe.left) + context.dpInt(10f)
        panelParams.y = 0

        if (!pickerMode) {
            updateTelemetry(telemetry)
        }

        if (!attached) {
            if (animateIn) {
                container.translationX = if (isRight) panelW.toFloat() * 0.2f else -panelW.toFloat() * 0.2f
                container.alpha = 0f
            }
            runCatching {
                windowManager.addView(panelRoot, panelParams)
                attached = true
                if (animateIn) {
                    container.animate().translationX(0f).alpha(1f).setDuration(170).start()
                }
            }
        } else {
            runCatching { windowManager.updateViewLayout(panelRoot, panelParams) }
        }
    }

    // -------------------------------------------------------------------------
    // COMPACT LANDSCAPE 2-COLUMN DASHBOARD (Zero wasted bottom void!)
    // -------------------------------------------------------------------------
    private fun buildLandscapeDashboard(
        hyperPrefs: HyperPrefs,
        gtPrefs: GameTurboPrefs,
        activeGame: ActiveGameSession?
    ): View {
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val columns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(context.dpInt(10f), context.dpInt(9f), context.dpInt(10f), context.dpInt(9f))
        }

        // LEFT COLUMN: Telemetry, FPS Graph, Mode Bar, Brightness + Volume, Media Controls
        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.94f).apply {
                marginEnd = context.dpInt(8f)
            }
        }
        leftCol.addView(buildHeaderRow(activeGame, compact = true))
        leftCol.addView(buildFpsGraphCard(graphHeightDp = 30f))
        leftCol.addView(buildModeRow(hyperPrefs))
        leftCol.addView(buildBrightnessAndVolumeCard())
        leftCol.addView(buildMediaRow(hyperPrefs))

        // RIGHT COLUMN: Quick Floating Apps + 3x4 (12-Tile) Vector Grid + Tablet/iPad View bar
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.06f)
        }
        rightCol.addView(buildFloatingAppsSection(hyperPrefs, topMarginDp = 0f))
        rightCol.addView(buildActionTileGrid(hyperPrefs, gtPrefs))
        rightCol.addView(buildViewModeRow(hyperPrefs, gtPrefs))

        columns.addView(leftCol)
        columns.addView(rightCol)
        scroll.addView(columns)
        return scroll
    }

    // -------------------------------------------------------------------------
    // COMPACT PORTRAIT DASHBOARD
    // -------------------------------------------------------------------------
    private fun buildPortraitDashboard(
        hyperPrefs: HyperPrefs,
        gtPrefs: GameTurboPrefs,
        activeGame: ActiveGameSession?
    ): View {
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(12f), context.dpInt(10f), context.dpInt(12f), context.dpInt(10f))
        }
        content.addView(buildHeaderRow(activeGame, compact = false))
        content.addView(buildFpsGraphCard(graphHeightDp = 34f))
        content.addView(buildModeRow(hyperPrefs))
        content.addView(buildFloatingAppsSection(hyperPrefs, topMarginDp = 7f))
        content.addView(buildBrightnessAndVolumeCard())
        content.addView(buildActionTileGrid(hyperPrefs, gtPrefs))
        content.addView(buildViewModeRow(hyperPrefs, gtPrefs))
        content.addView(buildMediaRow(hyperPrefs))
        scroll.addView(content)
        return scroll
    }

    // -------------------------------------------------------------------------
    // IN-PANEL FLOATING APP PICKER
    // -------------------------------------------------------------------------
    private fun buildAppPickerView(hyperPrefs: HyperPrefs): View {
        val allApps = loadAllLaunchableApps()
        val selected = hyperPrefs.pinnedPackages.toMutableList()

        val rootCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(12f), context.dpInt(10f), context.dpInt(12f), context.dpInt(10f))
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dpInt(8f) }
        }
        val countSubtitle = TextView(context).apply {
            text = "${selected.size} dipilih (Game Turbo & Sidebar)"
            textSize = 10.5f
            setTextColor(Color.argb(185, 200, 212, 232))
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = "Pilih Aplikasi Mengambang"
                textSize = 13.5f
                paint.isFakeBoldText = true
                setTextColor(Color.WHITE)
            })
            addView(countSubtitle)
        }
        val doneBtn = TextView(context).apply {
            text = "Simpan"
            textSize = 11.5f
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
            setPadding(context.dpInt(12f), context.dpInt(6f), context.dpInt(12f), context.dpInt(6f))
            background = createGlassDrawable(Color.parseColor("#0D84FF"), 0, 0, context.dp(10f))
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

        val sortedApps = allApps.sortedByDescending { it.packageName in selected }
        val sq = context.dp(9f)
        val iconPx = context.dpInt(30f)

        sortedApps.forEach { app ->
            val checkBadge = TextView(context).apply {
                textSize = 11f
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(context.dpInt(24f), context.dpInt(24f))
            }

            fun updateBadgeStyle(checked: Boolean) {
                checkBadge.text = if (checked) "✓" else "+"
                checkBadge.setTextColor(if (checked) Color.WHITE else Color.argb(175, 210, 220, 236))
                checkBadge.background = createGlassDrawable(
                    if (checked) Color.parseColor("#0D84FF") else Color.argb(30, 255, 255, 255),
                    0,
                    0,
                    context.dp(12f)
                )
            }
            updateBadgeStyle(app.packageName in selected)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dpInt(8f), context.dpInt(5f), context.dpInt(8f), context.dpInt(5f))
                background = createGlassDrawable(Color.argb(18, 255, 255, 255), 0, 0, context.dp(11f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dpInt(4f) }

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
                        marginEnd = context.dpInt(9f)
                    }
                })
                addView(TextView(context).apply {
                    text = app.label
                    textSize = 12.5f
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
                    countSubtitle.text = "${selected.size} dipilih (Game Turbo & Sidebar)"
                }
            }
            listCol.addView(row)
        }

        listScroll.addView(listCol)
        rootCol.addView(listScroll)
        return rootCol
    }

    // -------------------------------------------------------------------------
    // COMPACT DASHBOARD SECTIONS (Zero emojis!)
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
            textSize = if (compact) 12.5f else 14f
            paint.isFakeBoldText = true
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(context).apply {
            textSize = if (compact) 9.5f else 10.5f
            setTextColor(Color.argb(185, 198, 210, 230))
        }.also { metaInfoTv = it })

        val fpsBadge = TextView(context).apply {
            textSize = if (compact) 11.5f else 13.5f
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#30D158"))
            setPadding(context.dpInt(7f), context.dpInt(3.5f), context.dpInt(7f), context.dpInt(3.5f))
            background = createGlassDrawable(Color.argb(38, 48, 209, 88), 0, 0, context.dp(9f))
        }.also { fpsBadgeTv = it }

        headerRow.addView(titleCol)
        headerRow.addView(fpsBadge)
        return headerRow
    }

    private fun buildFpsGraphCard(graphHeightDp: Float): LinearLayout {
        val graphCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dpInt(8f), context.dpInt(5f), context.dpInt(8f), context.dpInt(5f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(5f) }
        }
        graphCard.addView(TextView(context).apply {
            textSize = 9.5f
            setTextColor(Color.argb(195, 206, 218, 236))
        }.also { fpsStatsTv = it })
        graphCard.addView(FpsSparklineView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dpInt(graphHeightDp)
            ).apply { topMargin = context.dpInt(2f) }
        }.also { fpsGraphView = it })
        return graphCard
    }

    private fun buildModeRow(hyperPrefs: HyperPrefs): LinearLayout {
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(5f) }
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
                text = mode.label
                textSize = 10.5f
                paint.isFakeBoldText = selected
                gravity = Gravity.CENTER
                setSingleLine(true)
                setTextColor(if (selected) Color.WHITE else Color.argb(185, 218, 226, 238))
                setPadding(context.dpInt(4f), context.dpInt(6f), context.dpInt(4f), context.dpInt(6f))
                background = createGlassDrawable(
                    if (selected) accent else Color.argb(26, 255, 255, 255),
                    0,
                    0,
                    context.dp(10f)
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
            ).apply { bottomMargin = context.dpInt(4f) }
        }
        headerRow.addView(TextView(context).apply {
            text = "Jendela Mengambang"
            textSize = 10f
            setTextColor(Color.argb(185, 198, 210, 230))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(TextView(context).apply {
            text = "Atur"
            textSize = 10f
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#4DA3FF"))
            setPadding(context.dpInt(8f), context.dpInt(2.5f), context.dpInt(8f), context.dpInt(2.5f))
            background = createGlassDrawable(Color.argb(32, 13, 132, 255), 0, 0, context.dp(9f))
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
        val iconSize = context.dpInt(32f)
        val sq = context.dp(9.5f)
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
                    marginEnd = context.dpInt(6f)
                }
                setOnClickListener {
                    close()
                    onLaunchFloatingTarget(LaunchTarget.InstalledApp(app.packageName, app.activityName, app.label))
                }
            }
            appsRow.addView(iv)
        }
        appsRow.addView(TextView(context).apply {
            text = "+"
            textSize = 16f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setTextColor(Color.argb(220, 235, 240, 250))
            background = createGlassDrawable(Color.argb(34, 255, 255, 255), 0, 0, sq)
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
            setPadding(context.dpInt(8f), context.dpInt(4f), context.dpInt(8f), context.dpInt(4f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(5f) }
        }

        val glyphSz = context.dpInt(16f)

        // Brightness row
        val brightRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brightRow.addView(TurboGlyphView(context, Glyph.SUN, Color.argb(225, 240, 244, 252)).apply {
            layoutParams = LinearLayout.LayoutParams(glyphSz, glyphSz).apply { marginEnd = context.dpInt(5f) }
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
            }
            volRow.addView(TurboGlyphView(context, Glyph.VOLUME, Color.argb(225, 240, 244, 252)).apply {
                layoutParams = LinearLayout.LayoutParams(glyphSz, glyphSz).apply { marginEnd = context.dpInt(5f) }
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

    private fun buildActionTileGrid(hyperPrefs: HyperPrefs, gtPrefs: GameTurboPrefs): GridLayout {
        val grid = GridLayout(context).apply {
            columnCount = 4
            rowCount = 3
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(6f) }
        }

        val rrLabel = if (gtPrefs.refreshRateLockHz == 0) "Auto Hz" else "${gtPrefs.refreshRateLockHz}Hz"
        val tiles = listOf(
            TileDef(Glyph.BOOST, "Boost", false) {
                controller.boostMemoryNow()
            },
            TileDef(Glyph.BYPASS, "Bypass", gtPrefs.bypassCharging) {
                controller.toggleBypassCharging()
                refreshInPlace()
            },
            TileDef(Glyph.DANMAKU, "Danmaku", gtPrefs.danmakuEnabled) {
                controller.toggleDanmaku()
                refreshInPlace()
            },
            TileDef(Glyph.FPS, "FPS", gtPrefs.showFloatingFps) {
                controller.toggleFloatingFps()
                refreshInPlace()
            },
            TileDef(Glyph.AIM, "Aim", gtPrefs.crosshair.enabled) {
                controller.toggleCrosshair()
                refreshInPlace()
            },
            TileDef(Glyph.KEYMAP, "KeyMap", false) {
                close()
                controller.openKeyMapperEditor()
            },
            TileDef(Glyph.HZ, rrLabel, gtPrefs.refreshRateLockHz > 0) {
                controller.cycleRefreshRateLock()
                refreshInPlace()
            },
            TileDef(Glyph.SCREENSHOT, "Tangkap", false) {
                close()
                controller.captureScreenshot()
            },
            TileDef(
                if (controller.isScreenRecording) Glyph.STOP else Glyph.RECORD,
                if (controller.isScreenRecording) "Stop" else "Rekam",
                controller.isScreenRecording
            ) {
                controller.toggleScreenRecording()
                if (controller.isScreenRecording) close() else refreshInPlace()
            },
            TileDef(Glyph.DND, "DND", gtPrefs.autoDnd) {
                controller.toggleDnd()
                refreshInPlace()
            },
            TileDef(Glyph.TOUCH, "Touch+", gtPrefs.touchBoost) {
                controller.toggleTouchBoost()
                refreshInPlace()
            },
            TileDef(Glyph.LOCK, "Kunci", gtPrefs.disableAutoBrightness) {
                controller.toggleBrightnessLock()
                refreshInPlace()
            }
        )

        val tileMargin = context.dpInt(2.2f)
        val iconPx = context.dpInt(18f)
        tiles.forEachIndexed { idx, t ->
            val activeBg = if (t.glyph == Glyph.STOP) Color.argb(225, 255, 69, 58) else Color.argb(215, 13, 132, 255)
            val tint = if (t.active) Color.WHITE else Color.argb(225, 232, 238, 248)
            val tileView = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(context.dpInt(2f), context.dpInt(6.5f), context.dpInt(2f), context.dpInt(6f))
                background = createGlassDrawable(
                    if (t.active) activeBg else Color.argb(26, 255, 255, 255),
                    0,
                    0,
                    context.dp(11f)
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
                addView(TurboGlyphView(context, t.glyph, tint).apply {
                    layoutParams = LinearLayout.LayoutParams(iconPx, iconPx).apply {
                        bottomMargin = context.dpInt(3f)
                    }
                })
                addView(TextView(context).apply {
                    text = t.label
                    textSize = 9f
                    setSingleLine(true)
                    setTextColor(if (t.active) Color.WHITE else Color.argb(200, 220, 228, 242))
                    gravity = Gravity.CENTER
                })
            }
            grid.addView(tileView)
        }
        return grid
    }

    private fun buildViewModeRow(hyperPrefs: HyperPrefs, gtPrefs: GameTurboPrefs): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpInt(6f), context.dpInt(4f), context.dpInt(6f), context.dpInt(4f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(11f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(5f) }
        }
        card.addView(TextView(context).apply {
            text = "View"
            textSize = 9.5f
            paint.isFakeBoldText = true
            setTextColor(Color.argb(195, 206, 218, 236))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dpInt(4f) }
        })
        GameViewMode.entries.forEach { vm ->
            val selected = gtPrefs.viewMode == vm
            card.addView(TextView(context).apply {
                text = vm.shortLabel
                textSize = 9f
                paint.isFakeBoldText = selected
                gravity = Gravity.CENTER
                setSingleLine(true)
                setTextColor(if (selected) Color.WHITE else Color.argb(195, 218, 226, 240))
                setPadding(context.dpInt(2f), context.dpInt(4.5f), context.dpInt(2f), context.dpInt(4.5f))
                background = createGlassDrawable(
                    if (selected) Color.parseColor("#0D84FF") else Color.argb(24, 255, 255, 255),
                    0,
                    0,
                    context.dp(8f)
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(context.dpInt(1.5f), 0, context.dpInt(1.5f), 0)
                }
                setOnClickListener {
                    HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
                    controller.setGameViewMode(vm)
                    refreshInPlace()
                }
            })
        }
        return card
    }

    private fun buildMediaRow(hyperPrefs: HyperPrefs): LinearLayout {
        val mediaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpInt(5f), context.dpInt(4f), context.dpInt(6f), context.dpInt(4f))
            background = createGlassDrawable(Color.argb(24, 255, 255, 255), 0, 0, context.dp(11f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(5f) }
        }
        val afkBtn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(context.dpInt(6f), context.dpInt(4.5f), context.dpInt(7f), context.dpInt(4.5f))
            background = createGlassDrawable(
                Color.argb(46, 13, 132, 255),
                Color.argb(72, 77, 163, 255),
                context.dpInt(0.75f),
                context.dp(8.5f)
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dpInt(4f)
            }
            addView(TurboGlyphView(context, Glyph.SCREEN_OFF, Color.WHITE).apply {
                layoutParams = LinearLayout.LayoutParams(context.dpInt(13.5f), context.dpInt(13.5f)).apply {
                    marginEnd = context.dpInt(4.5f)
                }
            })
            addView(TextView(context).apply {
                text = "Layar Mati"
                textSize = 9.5f
                paint.isFakeBoldText = true
                setSingleLine(true)
                setTextColor(Color.WHITE)
            })
            setOnClickListener {
                HyperHaptics.trigger(context, hyperPrefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
                close()
                controller.enterAfkScreenOffMode(hyperPrefs.hapticsEnabled)
            }
        }
        mediaRow.addView(afkBtn)
        mediaRow.addView(mediaBtn(Glyph.PREV) { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) })
        mediaRow.addView(mediaBtn(Glyph.PLAY_PAUSE) { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) })
        mediaRow.addView(mediaBtn(Glyph.NEXT) { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) })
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
            "%d%%  •  %.1f°C  •  %s",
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

    private fun mediaBtn(glyph: Glyph, onClick: () -> Unit): FrameLayout {
        return FrameLayout(context).apply {
            background = createGlassDrawable(Color.argb(30, 255, 255, 255), 0, 0, context.dp(8f))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(27f), context.dpInt(24f)).apply {
                marginStart = context.dpInt(3.5f)
            }
            addView(
                TurboGlyphView(context, glyph, Color.WHITE),
                FrameLayout.LayoutParams(context.dpInt(13.5f), context.dpInt(13.5f), Gravity.CENTER)
            )
            setOnClickListener { onClick() }
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now + 10, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private enum class Glyph {
        BOOST, BYPASS, DANMAKU, FPS, AIM, KEYMAP, HZ, SCREENSHOT,
        RECORD, STOP, DND, TOUCH, LOCK, SUN, VOLUME, PREV, PLAY_PAUSE, NEXT, SCREEN_OFF
    }

    private data class TileDef(val glyph: Glyph, val label: String, val active: Boolean, val onClick: () -> Unit)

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
     * Constrains container maximum height while letting WRAP_CONTENT hug content tightly with zero empty space!
     */
    private class MaxHeightFrameLayout(context: Context, private val maxH: Int) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cappedSpec = MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, cappedSpec)
        }
    }

    /**
     * Crisp monochrome HyperOS 2.0 Canvas vector glyphs (zero cartoony emojis!).
     */
    private class TurboGlyphView(
        context: Context,
        private val glyph: Glyph,
        tintColor: Int
    ) : View(context) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(1.65f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = tintColor
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = tintColor
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tintColor
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            textSize = context.dp(11.5f)
        }
        private val path = Path()
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = minOf(w, h) * 0.40f
            path.reset()

            when (glyph) {
                Glyph.BOOST -> {
                    // Speedometer gauge arc + needle
                    rect.set(cx - r, cy - r * 0.85f, cx + r, cy + r * 1.15f)
                    canvas.drawArc(rect, 195f, 150f, false, stroke)
                    canvas.drawLine(cx, cy + r * 0.25f, cx + r * 0.55f, cy - r * 0.42f, stroke)
                    canvas.drawCircle(cx, cy + r * 0.25f, r * 0.14f, fill)
                }
                Glyph.BYPASS -> {
                    // Clean lightning bolt
                    path.moveTo(cx + r * 0.12f, cy - r)
                    path.lineTo(cx - r * 0.55f, cy + r * 0.08f)
                    path.lineTo(cx + r * 0.04f, cy + r * 0.08f)
                    path.lineTo(cx - r * 0.14f, cy + r)
                    path.lineTo(cx + r * 0.55f, cy - r * 0.10f)
                    path.lineTo(cx - r * 0.04f, cy - r * 0.10f)
                    path.close()
                    canvas.drawPath(path, fill)
                }
                Glyph.DANMAKU -> {
                    // Clean chat bubble + 2 lines
                    rect.set(cx - r, cy - r * 0.8f, cx + r, cy + r * 0.6f)
                    canvas.drawRoundRect(rect, r * 0.35f, r * 0.35f, stroke)
                    canvas.drawLine(cx - r * 0.45f, cy - r * 0.22f, cx + r * 0.45f, cy - r * 0.22f, stroke)
                    canvas.drawLine(cx - r * 0.45f, cy + r * 0.16f, cx + r * 0.15f, cy + r * 0.16f, stroke)
                }
                Glyph.FPS -> {
                    // 3 telemetry bars
                    val bw = r * 0.32f
                    canvas.drawRoundRect(cx - r * 0.85f, cy + r * 0.05f, cx - r * 0.85f + bw, cy + r * 0.85f, bw / 2f, bw / 2f, fill)
                    canvas.drawRoundRect(cx - bw / 2f, cy - r * 0.45f, cx + bw / 2f, cy + r * 0.85f, bw / 2f, bw / 2f, fill)
                    canvas.drawRoundRect(cx + r * 0.85f - bw, cy - r * 0.85f, cx + r * 0.85f, cy + r * 0.85f, bw / 2f, bw / 2f, fill)
                }
                Glyph.AIM -> {
                    // Precision crosshair
                    canvas.drawCircle(cx, cy, r * 0.72f, stroke)
                    canvas.drawLine(cx, cy - r, cx, cy - r * 0.42f, stroke)
                    canvas.drawLine(cx, cy + r * 0.42f, cx, cy + r, stroke)
                    canvas.drawLine(cx - r, cy, cx - r * 0.42f, cy, stroke)
                    canvas.drawLine(cx + r * 0.42f, cy, cx + r, cy, stroke)
                    canvas.drawCircle(cx, cy, r * 0.14f, fill)
                }
                Glyph.KEYMAP -> {
                    // Minimal gamepad outline
                    rect.set(cx - r, cy - r * 0.62f, cx + r, cy + r * 0.62f)
                    canvas.drawRoundRect(rect, r * 0.45f, r * 0.45f, stroke)
                    canvas.drawLine(cx - r * 0.55f, cy, cx - r * 0.15f, cy, stroke)
                    canvas.drawLine(cx - r * 0.35f, cy - r * 0.2f, cx - r * 0.35f, cy + r * 0.2f, stroke)
                    canvas.drawCircle(cx + r * 0.32f, cy - r * 0.12f, r * 0.11f, fill)
                    canvas.drawCircle(cx + r * 0.52f, cy + r * 0.14f, r * 0.11f, fill)
                }
                Glyph.HZ -> {
                    val fm = textPaint.fontMetrics
                    val baseY = cy - (fm.ascent + fm.descent) / 2f
                    canvas.drawText("Hz", cx, baseY, textPaint)
                }
                Glyph.SCREENSHOT -> {
                    // Viewfinder crop corners
                    val d = r * 0.42f
                    canvas.drawLine(cx - r, cy - r, cx - r + d, cy - r, stroke)
                    canvas.drawLine(cx - r, cy - r, cx - r, cy - r + d, stroke)
                    canvas.drawLine(cx + r, cy - r, cx + r - d, cy - r, stroke)
                    canvas.drawLine(cx + r, cy - r, cx + r, cy - r + d, stroke)
                    canvas.drawLine(cx - r, cy + r, cx - r + d, cy + r, stroke)
                    canvas.drawLine(cx - r, cy + r, cx - r, cy + r - d, stroke)
                    canvas.drawLine(cx + r, cy + r, cx + r - d, cy + r, stroke)
                    canvas.drawLine(cx + r, cy + r, cx + r, cy + r - d, stroke)
                    canvas.drawCircle(cx, cy, r * 0.25f, stroke)
                }
                Glyph.RECORD -> {
                    canvas.drawCircle(cx, cy, r * 0.85f, stroke)
                    canvas.drawCircle(cx, cy, r * 0.42f, fill)
                }
                Glyph.STOP -> {
                    rect.set(cx - r * 0.62f, cy - r * 0.62f, cx + r * 0.62f, cy + r * 0.62f)
                    canvas.drawRoundRect(rect, r * 0.2f, r * 0.2f, fill)
                }
                Glyph.DND -> {
                    // Clean crescent moon
                    path.addCircle(cx, cy, r * 0.78f, Path.Direction.CW)
                    val cut = Path().apply { addCircle(cx + r * 0.36f, cy - r * 0.26f, r * 0.66f, Path.Direction.CW) }
                    path.op(cut, Path.Op.DIFFERENCE)
                    canvas.drawPath(path, fill)
                }
                Glyph.TOUCH -> {
                    // Concentric touch waves
                    canvas.drawCircle(cx, cy, r * 0.22f, fill)
                    canvas.drawCircle(cx, cy, r * 0.56f, stroke)
                    rect.set(cx - r * 0.92f, cy - r * 0.92f, cx + r * 0.92f, cy + r * 0.92f)
                    canvas.drawArc(rect, 210f, 120f, false, stroke)
                    canvas.drawArc(rect, 30f, 120f, false, stroke)
                }
                Glyph.LOCK -> {
                    // Padlock outline
                    rect.set(cx - r * 0.68f, cy - r * 0.12f, cx + r * 0.68f, cy + r * 0.88f)
                    canvas.drawRoundRect(rect, r * 0.24f, r * 0.24f, stroke)
                    rect.set(cx - r * 0.42f, cy - r * 0.85f, cx + r * 0.42f, cy + r * 0.15f)
                    canvas.drawArc(rect, 180f, 180f, false, stroke)
                    canvas.drawCircle(cx, cy + r * 0.36f, r * 0.13f, fill)
                }
                Glyph.SUN -> {
                    canvas.drawCircle(cx, cy, r * 0.44f, stroke)
                    for (i in 0 until 8) {
                        val a = Math.toRadians(i * 45.0)
                        val x1 = cx + (r * 0.70f * cos(a)).toFloat()
                        val y1 = cy + (r * 0.70f * sin(a)).toFloat()
                        val x2 = cx + (r * 0.98f * cos(a)).toFloat()
                        val y2 = cy + (r * 0.98f * sin(a)).toFloat()
                        canvas.drawLine(x1, y1, x2, y2, stroke)
                    }
                }
                Glyph.VOLUME -> {
                    path.moveTo(cx - r * 0.85f, cy - r * 0.28f)
                    path.lineTo(cx - r * 0.40f, cy - r * 0.28f)
                    path.lineTo(cx + r * 0.08f, cy - r * 0.72f)
                    path.lineTo(cx + r * 0.08f, cy + r * 0.72f)
                    path.lineTo(cx - r * 0.40f, cy + r * 0.28f)
                    path.lineTo(cx - r * 0.85f, cy + r * 0.28f)
                    path.close()
                    canvas.drawPath(path, fill)
                    rect.set(cx - r * 0.10f, cy - r * 0.48f, cx + r * 0.58f, cy + r * 0.48f)
                    canvas.drawArc(rect, -50f, 100f, false, stroke)
                    rect.set(cx - r * 0.05f, cy - r * 0.78f, cx + r * 0.90f, cy + r * 0.78f)
                    canvas.drawArc(rect, -52f, 104f, false, stroke)
                }
                Glyph.PREV -> {
                    canvas.drawLine(cx - r * 0.62f, cy - r * 0.58f, cx - r * 0.62f, cy + r * 0.58f, stroke)
                    path.moveTo(cx + r * 0.65f, cy - r * 0.58f)
                    path.lineTo(cx - r * 0.30f, cy)
                    path.lineTo(cx + r * 0.65f, cy + r * 0.58f)
                    path.close()
                    canvas.drawPath(path, fill)
                }
                Glyph.PLAY_PAUSE -> {
                    path.moveTo(cx - r * 0.72f, cy - r * 0.58f)
                    path.lineTo(cx + r * 0.05f, cy)
                    path.lineTo(cx - r * 0.72f, cy + r * 0.58f)
                    path.close()
                    canvas.drawPath(path, fill)
                    canvas.drawLine(cx + r * 0.35f, cy - r * 0.55f, cx + r * 0.35f, cy + r * 0.55f, stroke)
                    canvas.drawLine(cx + r * 0.75f, cy - r * 0.55f, cx + r * 0.75f, cy + r * 0.55f, stroke)
                }
                Glyph.NEXT -> {
                    path.moveTo(cx - r * 0.65f, cy - r * 0.58f)
                    path.lineTo(cx + r * 0.30f, cy)
                    path.lineTo(cx - r * 0.65f, cy + r * 0.58f)
                    path.close()
                    canvas.drawPath(path, fill)
                    canvas.drawLine(cx + r * 0.62f, cy - r * 0.58f, cx + r * 0.62f, cy + r * 0.58f, stroke)
                }
                Glyph.SCREEN_OFF -> {
                    // Clean monochrome power / screen-off glyph
                    rect.set(cx - r * 0.80f, cy - r * 0.72f, cx + r * 0.80f, cy + r * 0.88f)
                    canvas.drawArc(rect, -52f, 284f, false, stroke)
                    canvas.drawLine(cx, cy - r * 0.96f, cx, cy - r * 0.14f, stroke)
                }
            }
        }
    }

    /**
     * Smooth HyperOS-style glowing Canvas FPS line graph.
     */
    private class FpsSparklineView(context: Context) : View(context) {
        private var samples: List<Int> = emptyList()
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(1.8f)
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
            color = Color.argb(34, 255, 255, 255)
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
                val y = h - norm * (h - context.dp(5f)) - context.dp(2.5f)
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

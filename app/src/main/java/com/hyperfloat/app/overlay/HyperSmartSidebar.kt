package com.hyperfloat.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.hyperfloat.app.MainActivity
import com.hyperfloat.app.model.AppletType
import com.hyperfloat.app.model.HyperPrefs
import com.hyperfloat.app.model.LaunchTarget
import com.hyperfloat.app.model.SidebarSide
import com.hyperfloat.app.model.SidebarVisibilityMode
import com.hyperfloat.app.physics.HyperHaptics
import kotlin.math.abs

/**
 * Authentic Xiaomi HyperOS Smart Sidebar (Bilah Sisi Pintar).
 *
 * - Ultra-clean edge indicator pill with optional true Auto-Hide & Game-Aware visibility (Always / Game Only / Outside Game)
 * - Long-press handle to reposition vertically along screen edge
 * - Swipe inward (or tap) to slide open frosted vertical capsule clipped cleanly to 30dp radius
 * - Real installed/pinned Android apps prioritized at top with smooth squircle icons & ellipsized labels
 * - Compact built-in quick tools + Settings button cleanly grouped at bottom
 */
@SuppressLint("ClickableViewAccessibility")
class HyperSmartSidebar(
    private val context: Context,
    private val windowManager: WindowManager,
    private var prefs: HyperPrefs,
    private val onLaunchTarget: (LaunchTarget) -> Unit,
    private val onPersistYFraction: (Float) -> Unit,
    private val isGameSessionActive: () -> Boolean = { false },
    private val onOpenGameTurboPanel: () -> Unit = {}
) {
    private var handleAttached = false
    private var panelAttached = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val handleRoot = FrameLayout(context)
    private val handlePill = View(context)

    private val autoFadeHandleRunnable = Runnable {
        if (prefs.sidebarAutoHide) {
            val edgeShift = if (prefs.sidebarSide == SidebarSide.RIGHT) context.dp(6f) else -context.dp(6f)
            handlePill.animate()
                .alpha(0.04f)
                .scaleX(0.45f)
                .translationX(edgeShift)
                .setDuration(380)
                .start()
        } else {
            handlePill.animate()
                .alpha((prefs.sidebarOpacity * 0.45f).coerceIn(0.22f, 0.55f))
                .scaleX(1f)
                .translationX(0f)
                .setDuration(360)
                .start()
        }
    }

    private val handleParams = WindowManager.LayoutParams(
        context.dpInt(18f),
        context.dpInt(80f),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        applyCutoutFullscreen(this)
    }

    private val panelRoot = FrameLayout(context)
    private val panelParams = WindowManager.LayoutParams(
        context.dpInt(82f),
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT
    ).apply {
        applyCutoutFullscreen(this)
    }

    init {
        buildHandleView()
        setupHandleGestures()
    }

    private fun screenWidth(): Int = windowManager.screenSizePx(context).first
    private fun screenHeight(): Int = windowManager.screenSizePx(context).second

    private fun buildHandleView() {
        val pillW = context.dpInt(4f)
        val pillH = context.dpInt(60f)
        handlePill.background = createGlassDrawable(
            fillColor = Color.argb(215, 244, 247, 252),
            strokeColor = Color.argb(105, 16, 20, 28),
            strokeWidthPx = context.dpInt(0.8f),
            cornerRadiusPx = context.dp(3f)
        )
        handleRoot.addView(
            handlePill,
            FrameLayout.LayoutParams(pillW, pillH, Gravity.CENTER)
        )
    }

    private fun wakeHandleAndScheduleFade() {
        mainHandler.removeCallbacks(autoFadeHandleRunnable)
        handlePill.animate()
            .alpha(prefs.sidebarOpacity.coerceIn(0.5f, 1f))
            .scaleX(1f)
            .translationX(0f)
            .setDuration(130)
            .start()
        mainHandler.postDelayed(autoFadeHandleRunnable, 2600L)
    }

    private fun shouldShowHandleNow(): Boolean {
        if (!prefs.sidebarEnabled) return false
        val inGame = isGameSessionActive()
        return when (prefs.sidebarVisibilityMode) {
            SidebarVisibilityMode.ALWAYS -> true
            SidebarVisibilityMode.GAME_ONLY -> inGame
            SidebarVisibilityMode.OUTSIDE_GAME_ONLY -> !inGame
        }
    }

    fun onGameSessionChanged() {
        if (shouldShowHandleNow()) {
            showHandle()
        } else {
            hideAll()
        }
    }

    private fun setupHandleGestures() {
        var downRawX = 0f
        var downRawY = 0f
        var startY = 0
        var longPressed = false
        var swipedOpen = false

        val longPressRunnable = Runnable {
            longPressed = true
            HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
            handlePill.animate().scaleX(1.5f).scaleY(1.12f).setDuration(120).start()
        }

        handleRoot.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    wakeHandleAndScheduleFade()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startY = handleParams.y
                    longPressed = false
                    swipedOpen = false
                    mainHandler.postDelayed(longPressRunnable, 340L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!longPressed && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (longPressed) {
                        val sh = screenHeight()
                        val minY = (sh * 0.10f).toInt()
                        val maxY = (sh * 0.84f).toInt()
                        handleParams.y = (startY + dy).toInt().safeCoerceIn(minY, maxY)
                        runCatching { windowManager.updateViewLayout(handleRoot, handleParams) }
                    } else if (!swipedOpen) {
                        val swipeInward = if (prefs.sidebarSide == SidebarSide.RIGHT) -dx else dx
                        if (swipeInward > context.dp(16f)) {
                            swipedOpen = true
                            openPanel()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    handlePill.animate().scaleX(1f).scaleY(1f).setDuration(120).start()

                    if (longPressed) {
                        val frac = (handleParams.y.toFloat() / screenHeight().coerceAtLeast(1)).coerceIn(0.12f, 0.84f)
                        onPersistYFraction(frac)
                    } else if (!swipedOpen && abs(event.rawX - downRawX) < touchSlop && abs(event.rawY - downRawY) < touchSlop) {
                        openPanel()
                    }
                    true
                }
                else -> false
            }
        }
    }

    fun showHandle() {
        if (!shouldShowHandleNow()) {
            hideAll()
            return
        }
        updateHandleLayoutParams()
        handleRoot.visibility = View.VISIBLE
        if (!handleAttached) {
            runCatching {
                windowManager.addView(handleRoot, handleParams)
                handleAttached = true
            }
        } else {
            runCatching { windowManager.updateViewLayout(handleRoot, handleParams) }
        }
        wakeHandleAndScheduleFade()
    }

    fun updatePrefs(newPrefs: HyperPrefs) {
        prefs = newPrefs
        if (!shouldShowHandleNow()) {
            hideAll()
        } else {
            showHandle()
            if (panelAttached) {
                closePanel()
                openPanel()
            }
        }
    }

    private fun updateHandleLayoutParams() {
        val isRight = prefs.sidebarSide == SidebarSide.RIGHT
        handleParams.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.TOP
        handleParams.x = 0
        handleParams.y = (screenHeight() * prefs.sidebarYFraction).toInt()
    }

    fun openPanel() {
        if (isGameSessionActive()) {
            handleRoot.visibility = View.INVISIBLE
            onOpenGameTurboPanel()
            return
        }
        if (panelAttached) return
        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)

        // Hide edge handle while panel is open so it never overlaps the sidebar capsule
        handleRoot.visibility = View.INVISIBLE

        panelRoot.removeAllViews()
        val dark = prefs.darkChrome
        val bgAlpha = (prefs.sidebarOpacity * 242).toInt().coerceIn(185, 248)
        val fill = if (dark) Color.argb(bgAlpha, 24, 27, 35) else Color.argb(bgAlpha, 248, 250, 254)
        val stroke = if (dark) Color.argb(52, 255, 255, 255) else Color.argb(30, 0, 0, 0)
        val capsuleRadius = context.dp(30f)

        val container = FrameLayout(context).apply {
            background = createGlassDrawable(fill, stroke, context.dpInt(1f), capsuleRadius)
            elevation = context.dp(18f)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, capsuleRadius)
                }
            }
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(context.dpInt(16f))
            clipToPadding = false
            setPadding(context.dpInt(8f), context.dpInt(14f), context.dpInt(8f), context.dpInt(14f))
        }

        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // 1. User's Installed / Pinned Android Apps FIRST (just like authentic Xiaomi HyperOS!)
        val apps = loadSidebarApps()
        apps.forEach { app ->
            list.addView(
                createAppIconRow(app.label, app.icon, dark) {
                    closePanel()
                    onLaunchTarget(LaunchTarget.InstalledApp(app.packageName, app.activityName, app.label))
                }
            )
        }

        // Subtle divider between installed apps and built-in quick tools
        val divider = View(context).apply {
            setBackgroundColor(if (dark) Color.argb(46, 255, 255, 255) else Color.argb(30, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(38f), context.dpInt(1f)).apply {
                topMargin = context.dpInt(6f)
                bottomMargin = context.dpInt(8f)
            }
        }
        list.addView(divider)

        // Manual HyperOS Game Turbo quick shortcut
        list.addView(
            createQuickToolRow(
                symbol = "🎮",
                accentColor = Color.parseColor("#FF6A00"),
                label = "Turbo",
                dark = dark
            ) {
                closePanel()
                handleRoot.visibility = View.INVISIBLE
                onOpenGameTurboPanel()
            }
        )

        // 2. Built-in Instant Floating Applets (clean subtle tinted icons)
        val appletMeta = listOf(
            Triple(AppletType.BROWSER, "🌐", Color.parseColor("#0D84FF")),
            Triple(AppletType.NOTES, "✎", Color.parseColor("#FF9F0A")),
            Triple(AppletType.CALCULATOR, "±", Color.parseColor("#30D158"))
        )
        appletMeta.forEach { (applet, symbol, color) ->
            list.addView(
                createQuickToolRow(
                    symbol = symbol,
                    accentColor = color,
                    label = applet.title.removePrefix("Hyper "),
                    dark = dark
                ) {
                    closePanel()
                    onLaunchTarget(LaunchTarget.BuiltInApplet(applet))
                }
            )
        }

        // 3. Edit / Add Apps shortcut (+) at bottom just like HyperOS Sidebar
        list.addView(
            createQuickToolRow(
                symbol = "+",
                accentColor = if (dark) Color.argb(50, 255, 255, 255) else Color.argb(26, 0, 0, 0),
                label = "Atur",
                dark = dark,
                useSolidTint = false
            ) {
                closePanel()
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        )

        scroll.addView(list)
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
                closePanel()
                true
            } else {
                false
            }
        }

        val isRight = prefs.sidebarSide == SidebarSide.RIGHT
        val sw = screenWidth()
        val sh = screenHeight()
        val isLandscape = sw > sh
        val maxPanelH = (sh * if (isLandscape) 0.82f else 0.56f).toInt().coerceAtLeast(context.dpInt(160f))
        val topMargin = if (isLandscape) context.dpInt(14f) else context.dpInt(58f)
        val bottomMargin = if (isLandscape) context.dpInt(14f) else context.dpInt(52f)

        panelParams.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.TOP
        panelParams.x = context.dpInt(10f)
        panelParams.y = (if (isLandscape) (sh - maxPanelH) / 2 else (sh * prefs.sidebarYFraction).toInt() - maxPanelH / 3)
            .safeCoerceIn(topMargin, sh - maxPanelH - bottomMargin)
        panelParams.height = maxPanelH
        applyWindowSurfaceBlur(panelParams, false, 0)

        container.translationX = if (isRight) context.dp(82f) else -context.dp(82f)
        container.alpha = 0f

        runCatching {
            windowManager.addView(panelRoot, panelParams)
            panelAttached = true
            container.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(190)
                .start()
        }
    }

    fun closePanel(restoreHandle: Boolean = true) {
        if (panelAttached) {
            runCatching { windowManager.removeViewImmediate(panelRoot) }
            panelAttached = false
        }
        if (restoreHandle) {
            restoreHandleVisibility()
        }
    }

    fun restoreHandleVisibility() {
        if (!shouldShowHandleNow()) {
            hideAll()
            return
        }
        if (handleAttached) {
            handleRoot.visibility = View.VISIBLE
            wakeHandleAndScheduleFade()
        }
    }

    fun hideAll() {
        mainHandler.removeCallbacks(autoFadeHandleRunnable)
        closePanel(restoreHandle = false)
        if (handleAttached) {
            runCatching { windowManager.removeViewImmediate(handleRoot) }
            handleAttached = false
        }
    }

    private fun createAppIconRow(
        label: String,
        icon: Drawable,
        dark: Boolean,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, context.dpInt(5f), 0, context.dpInt(6f))
            setOnClickListener { onClick() }
        }
        val squircleRadius = context.dp(13f)
        val iv = ImageView(context).apply {
            setImageDrawable(icon)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, squircleRadius)
                }
            }
            layoutParams = LinearLayout.LayoutParams(context.dpInt(44f), context.dpInt(44f))
        }
        val title = createCleanLabel(label, dark)
        row.addView(iv)
        row.addView(title)
        return row
    }

    private fun createQuickToolRow(
        symbol: String,
        accentColor: Int,
        label: String,
        dark: Boolean,
        useSolidTint: Boolean = true,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, context.dpInt(5f), 0, context.dpInt(6f))
            setOnClickListener { onClick() }
        }
        val bgColor = if (useSolidTint) {
            Color.argb(46, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        } else {
            accentColor
        }
        val fgColor = if (useSolidTint) accentColor else if (dark) Color.WHITE else Color.parseColor("#1D2129")

        val iconBox = TextView(context).apply {
            text = symbol
            textSize = 18f
            setTextColor(fgColor)
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
            background = createGlassDrawable(bgColor, 0, 0, context.dp(13f))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(44f), context.dpInt(44f))
        }
        val title = createCleanLabel(label, dark)
        row.addView(iconBox)
        row.addView(title)
        return row
    }

    private fun createCleanLabel(textValue: String, dark: Boolean): TextView {
        return TextView(context).apply {
            text = textValue
            textSize = 9.5f
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setTextColor(if (dark) Color.argb(225, 240, 244, 250) else Color.argb(220, 28, 32, 40))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(64f), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dpInt(3f)
            }
        }
    }

    private data class SidebarAppEntry(
        val packageName: String,
        val activityName: String,
        val label: String,
        val icon: Drawable
    )

    private fun loadSidebarApps(): List<SidebarAppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())

        val byPkg = resolved
            .filter { it.activityInfo.packageName != context.packageName }
            .associateBy { it.activityInfo.packageName }

        val chosen = if (prefs.pinnedPackages.isNotEmpty()) {
            prefs.pinnedPackages.mapNotNull { byPkg[it] }
        } else {
            resolved
                .filter { it.activityInfo.packageName != context.packageName }
                .sortedBy { it.loadLabel(pm).toString().lowercase() }
                .take(10)
        }

        return chosen.mapNotNull { ri ->
            runCatching {
                SidebarAppEntry(
                    packageName = ri.activityInfo.packageName,
                    activityName = ri.activityInfo.name,
                    label = ri.loadLabel(pm).toString(),
                    icon = ri.loadIcon(pm)
                )
            }.getOrNull()
        }
    }
}

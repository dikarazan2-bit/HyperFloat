package com.hyperfloat.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
import com.hyperfloat.app.physics.HyperHaptics
import kotlin.math.abs

/**
 * Authentic Xiaomi HyperOS Smart Sidebar (Bilah Sisi Pintar).
 *
 * - Subtle edge indicator pill anchored to left or right edge
 * - Long-press to reposition vertically along the edge
 * - Swipe inward (or tap) to open frosted-glass blurred floating dock
 * - Shows built-in HyperOS quick tools + user's pinned/favorite installed Android apps
 */
@SuppressLint("ClickableViewAccessibility")
class HyperSmartSidebar(
    private val context: Context,
    private val windowManager: WindowManager,
    private var prefs: HyperPrefs,
    private val onLaunchTarget: (LaunchTarget) -> Unit,
    private val onPersistYFraction: (Float) -> Unit
) {
    private var handleAttached = false
    private var panelAttached = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // Edge Handle View
    private val handleRoot = FrameLayout(context)
    private val handlePill = View(context)

    private val handleParams = WindowManager.LayoutParams(
        context.dpInt(18f),
        context.dpInt(78f),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    )

    // Expanded Frosted Panel View
    private val panelRoot = FrameLayout(context)
    private val panelParams = WindowManager.LayoutParams(
        context.dpInt(72f),
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
        PixelFormat.TRANSLUCENT
    )

    init {
        buildHandleView()
        setupHandleGestures()
    }

    private fun screenHeight(): Int = context.resources.displayMetrics.heightPixels

    private fun buildHandleView() {
        val pillW = context.dpInt(4.5f)
        val pillH = context.dpInt(56f)
        handlePill.background = createGlassDrawable(
            fillColor = Color.argb(180, 238, 242, 250),
            strokeColor = Color.argb(95, 20, 24, 34),
            strokeWidthPx = context.dpInt(0.8f),
            cornerRadiusPx = context.dp(3f)
        )
        handleRoot.addView(
            handlePill,
            FrameLayout.LayoutParams(pillW, pillH, Gravity.CENTER)
        )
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
                        val minY = (sh * 0.12f).toInt()
                        val maxY = (sh * 0.84f).toInt()
                        handleParams.y = (startY + dy).toInt().coerceIn(minY, maxY)
                        runCatching { windowManager.updateViewLayout(handleRoot, handleParams) }
                    } else if (!swipedOpen) {
                        val swipeInward = if (prefs.sidebarSide == SidebarSide.RIGHT) -dx else dx
                        if (swipeInward > context.dp(18f)) {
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
        if (!prefs.sidebarEnabled) {
            hideAll()
            return
        }
        updateHandleLayoutParams()
        if (!handleAttached) {
            runCatching {
                windowManager.addView(handleRoot, handleParams)
                handleAttached = true
            }
        } else {
            runCatching { windowManager.updateViewLayout(handleRoot, handleParams) }
        }
    }

    fun updatePrefs(newPrefs: HyperPrefs) {
        prefs = newPrefs
        if (!prefs.sidebarEnabled) {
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
        handlePill.alpha = prefs.sidebarOpacity.coerceIn(0.4f, 1f)
    }

    fun openPanel() {
        if (panelAttached) return
        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)

        panelRoot.removeAllViews()
        val dark = prefs.darkChrome
        val bgAlpha = (prefs.sidebarOpacity * 240).toInt().coerceIn(130, 245)
        val fill = if (dark) Color.argb(bgAlpha, 26, 28, 34) else Color.argb(bgAlpha, 246, 248, 252)
        val stroke = if (dark) Color.argb(55, 255, 255, 255) else Color.argb(30, 0, 0, 0)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(context.dpInt(8f), context.dpInt(12f), context.dpInt(8f), context.dpInt(12f))
            background = createGlassDrawable(fill, stroke, context.dpInt(1.2f), context.dp(28f))
            elevation = context.dp(18f)
        }

        // Scrollable list of applets + pinned/favorite installed apps
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // 1. Built-in HyperOS Quick Tools (always available, zero-Shizuku instant floating)
        val appletColors = mapOf(
            AppletType.BROWSER to Color.parseColor("#0D84FF"),
            AppletType.NOTES to Color.parseColor("#FF9F0A"),
            AppletType.CALCULATOR to Color.parseColor("#30D158")
        )
        val appletBadges = mapOf(
            AppletType.BROWSER to "WEB",
            AppletType.NOTES to "NOTE",
            AppletType.CALCULATOR to "123"
        )
        AppletType.entries.forEach { applet ->
            list.addView(
                createAppletRow(
                    badgeText = appletBadges[applet] ?: "APP",
                    badgeColor = appletColors[applet] ?: Color.parseColor("#0D84FF"),
                    label = applet.title.removePrefix("Hyper "),
                    dark = dark
                ) {
                    closePanel()
                    onLaunchTarget(LaunchTarget.BuiltInApplet(applet))
                }
            )
        }

        // Divider
        val divider = View(context).apply {
            setBackgroundColor(if (dark) Color.argb(42, 255, 255, 255) else Color.argb(28, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(36f), context.dpInt(1f)).apply {
                topMargin = context.dpInt(6f)
                bottomMargin = context.dpInt(8f)
            }
        }
        list.addView(divider)

        // 2. Installed Apps (pinned first, or top launchable apps)
        val apps = loadSidebarApps()
        apps.forEach { app ->
            list.addView(
                createAppIconRow(app.label, app.icon, dark) {
                    closePanel()
                    onLaunchTarget(LaunchTarget.InstalledApp(app.packageName, app.activityName, app.label))
                }
            )
        }

        // 3. Settings shortcut at bottom
        list.addView(
            createAppletRow(
                badgeText = "⚙",
                badgeColor = if (dark) Color.argb(65, 255, 255, 255) else Color.argb(40, 0, 0, 0),
                label = "Atur",
                dark = dark
            ) {
                closePanel()
                val intent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        )

        scroll.addView(list)
        val maxPanelH = (screenHeight() * 0.56f).toInt()
        container.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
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
        panelParams.gravity = (if (isRight) Gravity.END else Gravity.START) or Gravity.TOP
        panelParams.x = context.dpInt(10f)
        panelParams.y = ((screenHeight() * prefs.sidebarYFraction).toInt() - context.dpInt(120f))
            .coerceIn(context.dpInt(56f), (screenHeight() - maxPanelH - context.dpInt(48f)).coerceAtLeast(context.dpInt(56f)))
        panelParams.height = maxPanelH
        applyWindowSurfaceBlur(panelParams, prefs.blurEnabled, context.dpInt(28f))

        // Slide-in spring feel
        container.translationX = if (isRight) context.dp(72f) else -context.dp(72f)
        container.alpha = 0f

        runCatching {
            windowManager.addView(panelRoot, panelParams)
            panelAttached = true
            container.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(200)
                .start()
        }
    }

    fun closePanel() {
        if (!panelAttached) return
        runCatching { windowManager.removeViewImmediate(panelRoot) }
        panelAttached = false
    }

    fun hideAll() {
        closePanel()
        if (handleAttached) {
            runCatching { windowManager.removeViewImmediate(handleRoot) }
            handleAttached = false
        }
    }

    private fun createAppletRow(
        badgeText: String,
        badgeColor: Int,
        label: String,
        dark: Boolean,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, context.dpInt(5f), 0, context.dpInt(5f))
            setOnClickListener { onClick() }
        }
        val iconBox = TextView(context).apply {
            text = badgeText
            textSize = if (badgeText.length > 2) 10f else 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
            background = createGlassDrawable(badgeColor, 0, 0, context.dp(14f))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(44f), context.dpInt(44f))
        }
        val title = TextView(context).apply {
            text = label
            textSize = 9.5f
            maxLines = 1
            gravity = Gravity.CENTER
            setTextColor(if (dark) Color.argb(215, 240, 244, 250) else Color.argb(215, 28, 32, 40))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(56f), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dpInt(3f)
            }
        }
        row.addView(iconBox)
        row.addView(title)
        return row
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
            setPadding(0, context.dpInt(5f), 0, context.dpInt(5f))
            setOnClickListener { onClick() }
        }
        val iv = ImageView(context).apply {
            setImageDrawable(icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(context.dpInt(44f), context.dpInt(44f))
        }
        val title = TextView(context).apply {
            text = label
            textSize = 9.5f
            maxLines = 1
            gravity = Gravity.CENTER
            setTextColor(if (dark) Color.argb(215, 240, 244, 250) else Color.argb(215, 28, 32, 40))
            layoutParams = LinearLayout.LayoutParams(context.dpInt(56f), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dpInt(3f)
            }
        }
        row.addView(iv)
        row.addView(title)
        return row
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
                .take(8)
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

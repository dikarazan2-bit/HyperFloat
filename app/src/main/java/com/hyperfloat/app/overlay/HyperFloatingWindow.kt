package com.hyperfloat.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.hyperfloat.app.model.AppletType
import com.hyperfloat.app.model.HyperPrefs
import com.hyperfloat.app.model.LaunchTarget
import com.hyperfloat.app.model.MiniCorner
import com.hyperfloat.app.model.WindowMode
import com.hyperfloat.app.physics.HyperHaptics
import com.hyperfloat.app.physics.WindowBoundsSpring
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Authentic Xiaomi HyperOS 2.0 Floating Window overlay controller.
 *
 * - Frameless crystal-clear Mini Window (full-resolution GPU-scaled miniature screen, zero text clutter)
 * - Authentic Xiaomi HyperOS Floating Icon side-edge dock (real app icon in a frosted curved edge tab)
 * - Zero-delay 120Hz corner resizing (freezes VirtualDisplay relayout until finger release)
 * - Never applies FLAG_BLUR_BEHIND so the home screen / game behind stays 100% sharp!
 */
@SuppressLint("ClickableViewAccessibility")
class HyperFloatingWindow(
    val windowId: String,
    val target: LaunchTarget,
    private val context: Context,
    private val windowManager: WindowManager,
    private val dropZoneOverlay: HyperDropZoneOverlay,
    private var prefs: HyperPrefs,
    private val contentHost: WindowContentHost,
    private val callbacks: Callbacks,
    initialLandscape: Boolean = false
) {
    interface Callbacks {
        fun onRequestFocus(window: HyperFloatingWindow)
        fun onRequestClose(window: HyperFloatingWindow)
        fun onRequestMaximize(window: HyperFloatingWindow)
        fun onRequestSplit(window: HyperFloatingWindow, topHalf: Boolean)
        fun onPickAvailableMiniCorner(window: HyperFloatingWindow, preferred: MiniCorner): MiniCorner
        fun onModeChanged(window: HyperFloatingWindow, mode: WindowMode)
        fun onOrientationToggled(window: HyperFloatingWindow, isLandscape: Boolean) {}
    }

    interface WindowContentHost {
        val view: View
        val supportsBackKey: Boolean get() = false
        val needsSoftKeyboardFocus: Boolean get() = true
        fun onBeforeZReorder() {}
        fun onAfterZReorder() {}
        fun onResizeStarted() {}
        fun onResized(widthPx: Int, heightPx: Int) {}
        fun onOrientationChanged(landscape: Boolean) {}
        fun onDpiChanged(dpi: Int) {}
        fun onModeChanged(mode: WindowMode) {}
        fun onBackPressed() {}
        fun onMaximizeRequested(): Boolean = false
        fun onDestroy() {}
    }

    var mode: WindowMode = WindowMode.FLOATING
        private set

    var isLandscapeContent: Boolean = initialLandscape
        private set

    var assignedMiniCorner: MiniCorner = MiniCorner.TOP_RIGHT
        private set

    private var attached = false
    private var menuVisible = false
    private var isWindowFocusable = false

    private fun screenWidth(): Int = windowManager.screenSizePx(context).first
    private fun screenHeight(): Int = windowManager.screenSizePx(context).second

    private var savedFloatX = 0
    private var savedFloatY = 0
    private var savedFloatW = 0
    private var savedFloatH = 0

    private val layoutParams = WindowManager.LayoutParams(
        0,
        0,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        applyCutoutFullscreen(this)
    }

    // Root container clipped cleanly to HyperOS squircle radius (or edge-dock curve)
    private val rootContainer: FrameLayout = FrameLayout(context).apply {
        clipToOutline = true
        elevation = context.dp(22f)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                when (mode) {
                    WindowMode.MINI -> outline.setRoundRect(0, 0, view.width, view.height, context.dp(20f))
                    WindowMode.DOCKED_LEFT, WindowMode.DOCKED_RIGHT -> {
                        // Edge dock drawable itself provides exact asymmetric edge rounding
                        outline.setRect(0, 0, view.width, view.height)
                    }
                    WindowMode.FLOATING -> outline.setRoundRect(0, 0, view.width, view.height, context.dp(prefs.cornerRadiusDp))
                }
            }
        }
    }

    private val borderOverlay = View(context).apply {
        isClickable = false
        isFocusable = false
    }

    private val chromeColumn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    // Compact HyperOS 2.0 Top Bar
    private val topBar = FrameLayout(context)
    private val threeDotHandle = HyperThreeDotHandleView(context)
    private val titleHint = TextView(context).apply {
        text = target.displayName
        textSize = 11f
        alpha = 0f
        setSingleLine(true)
    }

    private val contentSlot: FrameLayout = object : FrameLayout(context) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                callbacks.onRequestFocus(this@HyperFloatingWindow)
                if (menuVisible) hideActionCapsule()
                if (contentHost.needsSoftKeyboardFocus && target is LaunchTarget.BuiltInApplet) {
                    setFocusableState(true)
                }
            }
            return false
        }
    }

    // Slim Bottom Handle Zone
    private val bottomBar = FrameLayout(context)
    private val bottomPill = View(context)

    // Curved Corner Resize Arcs + hit targets
    private val cornerArcsView = HyperCornerArcsView(context)
    private val bottomLeftGrabber = View(context)
    private val bottomRightGrabber = View(context)

    private var actionCapsuleMenu: HyperActionCapsuleMenu? = null

    // Clean, frameless Mini Window touch shield (no text badge clutter!)
    private val miniTouchShield = FrameLayout(context).apply {
        visibility = View.GONE
    }

    // Authentic Xiaomi HyperOS Side-Edge Floating Icon (real app icon in curved frosted edge tab!)
    private val dockedEdgeView = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private val dockedChevron = TextView(context).apply {
        textSize = 13f
        gravity = Gravity.CENTER
        paint.isFakeBoldText = true
    }

    private val boundsSpring = WindowBoundsSpring(
        onBoundsUpdate = { x, y, w, h ->
            layoutParams.x = x
            layoutParams.y = y
            layoutParams.width = w.coerceAtLeast(context.dpInt(44f))
            layoutParams.height = h.coerceAtLeast(context.dpInt(54f))
            updateWindowLayoutSafe()
        },
        onEnd = {
            if (mode == WindowMode.FLOATING) {
                contentHost.onResized(layoutParams.width, layoutParams.height)
            }
        }
    )

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var lastMiniTapTime = 0L

    init {
        buildViewHierarchy()
        applyThemeAndPrefs()
        setupTopBarGestures()
        setupBottomBarGestures()
        setupCornerResizeGestures()
        setupMiniAndDockedGestures()
    }

    private fun buildViewHierarchy() {
        val topBarH = context.dpInt(24f)
        val bottomBarH = context.dpInt(18f)

        // Top Bar
        topBar.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            topBarH
        )
        topBar.addView(
            threeDotHandle,
            FrameLayout.LayoutParams(context.dpInt(72f), topBarH, Gravity.CENTER)
        )
        topBar.addView(
            titleHint,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            ).apply { marginStart = context.dpInt(14f) }
        )

        // Content Slot
        contentSlot.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        )
        contentSlot.addView(
            contentHost.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        rootContainer.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && isWindowFocusable) {
                setFocusableState(false)
            }
            false
        }

        // Bottom Bar
        bottomBar.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            bottomBarH
        )
        bottomBar.addView(
            bottomPill,
            FrameLayout.LayoutParams(context.dpInt(58f), context.dpInt(3.8f), Gravity.CENTER)
        )

        chromeColumn.addView(topBar)
        chromeColumn.addView(contentSlot)
        chromeColumn.addView(bottomBar)

        rootContainer.addView(
            chromeColumn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        rootContainer.addView(
            cornerArcsView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        rootContainer.addView(
            borderOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val grabSize = context.dpInt(36f)
        rootContainer.addView(
            bottomLeftGrabber,
            FrameLayout.LayoutParams(grabSize, grabSize, Gravity.BOTTOM or Gravity.START)
        )
        rootContainer.addView(
            bottomRightGrabber,
            FrameLayout.LayoutParams(grabSize, grabSize, Gravity.BOTTOM or Gravity.END)
        )

        // Clean frameless Mini Window touch interceptor (no text pill obscuring the app!)
        rootContainer.addView(
            miniTouchShield,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Build HyperOS Floating Icon edge-dock view with real app icon
        buildDockedIconContent(dockLeft = false)
        rootContainer.addView(
            dockedEdgeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        rootContainer.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                if (menuVisible) hideActionCapsule()
                setFocusableState(false)
            }
            false
        }
    }

    private fun buildDockedIconContent(dockLeft: Boolean) {
        dockedEdgeView.removeAllViews()
        val dark = prefs.darkChrome
        val bg = if (dark) Color.argb(215, 28, 30, 38) else Color.argb(232, 248, 250, 254)
        val stroke = if (dark) Color.argb(65, 255, 255, 255) else Color.argb(38, 0, 0, 0)
        dockedEdgeView.background = createEdgeDockDrawable(
            fillColor = bg,
            strokeColor = stroke,
            strokeWidthPx = context.dpInt(1.2f),
            innerRadiusPx = context.dp(24f),
            dockLeft = dockLeft
        )
        dockedEdgeView.setPadding(
            if (dockLeft) context.dpInt(6f) else context.dpInt(8f),
            context.dpInt(6f),
            if (dockLeft) context.dpInt(8f) else context.dpInt(6f),
            context.dpInt(6f)
        )

        val iconView = createFloatingIconView()
        dockedChevron.text = if (dockLeft) "›" else "‹"
        dockedChevron.setTextColor(if (dark) Color.argb(175, 240, 244, 250) else Color.argb(175, 30, 34, 44))
        val chevronLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            if (dockLeft) marginStart = context.dpInt(2f) else marginEnd = context.dpInt(2f)
        }

        if (dockLeft) {
            dockedEdgeView.addView(iconView)
            dockedEdgeView.addView(dockedChevron, chevronLp)
        } else {
            dockedEdgeView.addView(dockedChevron, chevronLp)
            dockedEdgeView.addView(iconView)
        }
    }

    private fun createFloatingIconView(): View {
        val iconSize = context.dpInt(36f)
        val squircleRadius = context.dp(10f)

        val installedTarget = target as? LaunchTarget.InstalledApp
        if (installedTarget != null) {
            val drawable = runCatching {
                context.packageManager.getApplicationIcon(installedTarget.packageName)
            }.getOrNull()
            if (drawable != null) {
                return ImageView(context).apply {
                    setImageDrawable(drawable)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, squircleRadius)
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                }
            }
        }

        // Crisp colored squircle icon for built-in applets
        val (badge, colorHex) = when (target) {
            is LaunchTarget.BuiltInApplet -> when (target.appletType) {
                AppletType.BROWSER -> "WEB" to "#0D84FF"
                AppletType.NOTES -> "NOTE" to "#FF9F0A"
                AppletType.CALCULATOR -> "123" to "#30D158"
            }
            is LaunchTarget.InstalledApp -> target.displayName.take(2).uppercase() to "#0D84FF"
        }

        return TextView(context).apply {
            text = badge
            textSize = if (badge.length > 2) 9.5f else 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
            background = createGlassDrawable(Color.parseColor(colorHex), 0, 0, squircleRadius)
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
        }
    }

    fun applyPrefs(newPrefs: HyperPrefs) {
        val dpiChanged = newPrefs.windowDpi != this.prefs.windowDpi
        this.prefs = newPrefs
        applyThemeAndPrefs()
        rootContainer.invalidateOutline()
        updateWindowLayoutSafe()
        if (dpiChanged) {
            contentHost.onDpiChanged(newPrefs.windowDpi)
        }
    }

    private fun applyThemeAndPrefs() {
        val dark = prefs.darkChrome
        val isDocked = mode == WindowMode.DOCKED_LEFT || mode == WindowMode.DOCKED_RIGHT
        val chromeBg = if (isDocked) Color.TRANSPARENT
        else if (dark) Color.parseColor("#181A20") else Color.parseColor("#F6F8FC")
        val barBg = if (dark) Color.parseColor("#1D2028") else Color.parseColor("#EFF2F7")
        val borderColor = if (dark) Color.argb(64, 255, 255, 255) else Color.argb(38, 0, 0, 0)
        val pillColor = if (dark) Color.argb(145, 255, 255, 255) else Color.argb(120, 30, 35, 45)

        rootContainer.setBackgroundColor(chromeBg)
        topBar.setBackgroundColor(barBg)
        bottomBar.setBackgroundColor(barBg)
        titleHint.setTextColor(if (dark) Color.argb(180, 230, 235, 245) else Color.argb(180, 35, 40, 50))
        threeDotHandle.darkTheme = dark

        bottomPill.background = createGlassDrawable(pillColor, 0, 0, context.dp(3f))
        val activeRadius = if (mode == WindowMode.MINI) context.dp(20f) else context.dp(prefs.cornerRadiusDp)
        borderOverlay.visibility = if (isDocked) View.GONE else View.VISIBLE
        borderOverlay.background = createGlassDrawable(
            Color.TRANSPARENT,
            borderColor,
            context.dpInt(1.2f),
            activeRadius
        )

        cornerArcsView.darkTheme = dark
        cornerArcsView.cornerRadiusPx = context.dp(prefs.cornerRadiusDp)
        cornerArcsView.arcsVisible = prefs.showCornerArcs && mode == WindowMode.FLOATING

        if (isDocked) {
            buildDockedIconContent(dockLeft = mode == WindowMode.DOCKED_LEFT)
        }

        // CRITICAL: Never use FLAG_BLUR_BEHIND (which blurs the whole home screen/game!).
        // Only apply localized window surface blur when docked as a translucent edge icon.
        applyWindowSurfaceBlur(
            layoutParams,
            enabled = isDocked && prefs.blurEnabled,
            blurRadiusPx = if (isDocked) context.dpInt(20f) else 0
        )
    }

    private fun computeDefaultFloatBounds(sw: Int, sh: Int): Pair<Int, Int> {
        val isScreenLandscape = sw > sh
        return if (isLandscapeContent) {
            if (isScreenLandscape) {
                val maxW = (sw * 0.56f).toInt().coerceAtLeast(context.dpInt(240f))
                val defaultW = (sw * 0.50f).toInt().safeCoerceIn(context.dpInt(260f), minOf(context.dpInt(430f), maxW))
                val maxH = (sh - context.dpInt(28f)).coerceAtLeast(context.dpInt(160f))
                val defaultH = (defaultW * 9f / 16f + context.dpInt(44f)).toInt().safeCoerceIn(context.dpInt(174f), maxH)
                defaultW to defaultH
            } else {
                val maxW = (sw - context.dpInt(20f)).coerceAtLeast(context.dpInt(240f))
                val defaultW = (sw * 0.88f).toInt().safeCoerceIn(context.dpInt(276f), minOf(context.dpInt(380f), maxW))
                val maxH = (sh * 0.45f).toInt().coerceAtLeast(context.dpInt(180f))
                val defaultH = (defaultW * 9f / 16f + context.dpInt(44f)).toInt().safeCoerceIn(context.dpInt(188f), maxH)
                defaultW to defaultH
            }
        } else {
            if (isScreenLandscape) {
                // Sleek portrait-proportioned floating window on top of landscape games (e.g. Mobile Legends)
                val maxH = (sh - context.dpInt(28f)).coerceAtLeast(context.dpInt(180f))
                val defaultH = (sh * 0.82f).toInt().safeCoerceIn(context.dpInt(220f), maxH)
                val maxW = (sw * 0.44f).toInt().coerceAtLeast(context.dpInt(170f))
                val defaultW = (defaultH * 0.62f).toInt().safeCoerceIn(context.dpInt(175f), maxW)
                defaultW to defaultH
            } else {
                val maxW = (sw - context.dpInt(24f)).coerceAtLeast(context.dpInt(200f))
                val maxH = (sh - context.dpInt(120f)).coerceAtLeast(context.dpInt(280f))
                val defaultW = (sw * 0.74f).toInt().safeCoerceIn(context.dpInt(248f), minOf(context.dpInt(360f), maxW))
                val defaultH = (sh * 0.56f).toInt().safeCoerceIn(context.dpInt(360f), minOf(context.dpInt(580f), maxH))
                defaultW to defaultH
            }
        }
    }

    fun attach(offsetIndex: Int = 0) {
        if (attached) return
        val sw = screenWidth()
        val sh = screenHeight()
        val isLandscape = sw > sh

        val (defaultW, defaultH) = computeDefaultFloatBounds(sw, sh)
        val offsetPx = offsetIndex * context.dpInt(20f)
        val marginX = context.dpInt(10f)
        val marginTop = if (isLandscape) context.dpInt(14f) else context.dpInt(44f)
        val marginBottom = if (isLandscape) context.dpInt(14f) else context.dpInt(56f)

        savedFloatW = defaultW
        savedFloatH = defaultH
        // In Landscape (e.g. gaming), spawn on the LEFT side just like Xiaomi HyperOS!
        val initialX = if (isLandscape) {
            context.dpInt(28f) + offsetPx
        } else {
            (sw - defaultW) / 2 + offsetPx
        }
        savedFloatX = initialX.safeCoerceIn(marginX, sw - defaultW - marginX)
        savedFloatY = (if (isLandscape) (sh - defaultH) / 2 + offsetPx else (sh - defaultH) / 3 + offsetPx)
            .safeCoerceIn(marginTop, sh - defaultH - marginBottom)

        val startW = (defaultW * 0.80f).toInt()
        val startH = (defaultH * 0.80f).toInt()
        val startX = savedFloatX + (defaultW - startW) / 2
        val startY = savedFloatY + (defaultH - startH) / 2

        layoutParams.x = startX
        layoutParams.y = startY
        layoutParams.width = startW
        layoutParams.height = startH

        runCatching {
            windowManager.addView(rootContainer, layoutParams)
            attached = true
        }

        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
        boundsSpring.animateTo(
            startX, startY, startW, startH,
            savedFloatX, savedFloatY, savedFloatW, savedFloatH,
            preset = prefs.springPreset
        ) {
            contentHost.onResized(savedFloatW, savedFloatH)
        }
    }

    fun bringToFront() {
        if (!attached) return
        contentHost.onBeforeZReorder()
        runCatching {
            windowManager.removeViewImmediate(rootContainer)
            windowManager.addView(rootContainer, layoutParams)
        }
        contentHost.onAfterZReorder()
    }

    fun setFocusableState(focusable: Boolean) {
        if (isWindowFocusable == focusable) return
        isWindowFocusable = focusable
        layoutParams.flags = if (focusable) {
            (layoutParams.flags and
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() and
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()) or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            (layoutParams.flags or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) and
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL.inv() and
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH.inv()
        }
        updateWindowLayoutSafe()
    }

    // -------------------------------------------------------------------------
    // 1. TOP BAR & 3-DOT CAPSULE GESTURES (Move, Menu, Corner Mini, Side Icon Dock)
    // -------------------------------------------------------------------------
    private fun setupTopBarGestures() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var isDragging = false
        var activeCornerCue: MiniCorner? = null
        var activeEdgeDockSide: Int = 0 // -1 left, +1 right, 0 none

        topBar.setOnTouchListener { _, event ->
            if (mode != WindowMode.FLOATING) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    boundsSpring.cancel()
                    callbacks.onRequestFocus(this)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = layoutParams.x
                    startY = layoutParams.y
                    isDragging = false
                    activeCornerCue = null
                    activeEdgeDockSide = 0
                    threeDotHandle.isPressedOrDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && hypot(dx, dy) > touchSlop) {
                        isDragging = true
                        if (menuVisible) hideActionCapsule()
                        threeDotHandle.isPressedOrDragging = true
                        titleHint.animate().alpha(0.85f).setDuration(140).start()
                        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
                    }
                    if (isDragging) {
                        val sw = screenWidth()
                        val sh = screenHeight()
                        layoutParams.x = (startX + dx).toInt()
                            .safeCoerceIn(-layoutParams.width / 2, sw - layoutParams.width / 2)
                        layoutParams.y = (startY + dy).toInt()
                            .safeCoerceIn(context.dpInt(12f), sh - context.dpInt(64f))
                        updateWindowLayoutSafe()

                        val cornerZoneW = sw * 0.26f
                        val cornerZoneH = sh * 0.22f
                        val edgeZonePx = context.dp(24f)

                        val detectedCorner = when {
                            event.rawY < cornerZoneH && event.rawX < cornerZoneW -> MiniCorner.TOP_LEFT
                            event.rawY < cornerZoneH && event.rawX > sw - cornerZoneW -> MiniCorner.TOP_RIGHT
                            else -> null
                        }

                        val detectedEdge = if (detectedCorner == null && event.rawY >= cornerZoneH) {
                            when {
                                event.rawX <= edgeZonePx -> -1
                                event.rawX >= sw - edgeZonePx -> 1
                                else -> 0
                            }
                        } else {
                            0
                        }

                        if (detectedCorner != activeCornerCue || detectedEdge != activeEdgeDockSide) {
                            activeCornerCue = detectedCorner
                            activeEdgeDockSide = detectedEdge
                            when {
                                detectedCorner != null -> {
                                    HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                                    dropZoneOverlay.show(
                                        HyperDropZoneOverlay.Cue.GhostRect(computeMiniBounds(detectedCorner), "Mini Window")
                                    )
                                }
                                detectedEdge != 0 -> {
                                    HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                                    val tabW = context.dp(56f)
                                    val tabH = context.dp(62f)
                                    val edgeTopMin = if (sw > sh) context.dp(18f) else context.dp(72f)
                                    val edgeTopMax = sh - tabH - (if (sw > sh) context.dp(18f) else context.dp(96f))
                                    val top = (event.rawY - tabH / 2f).safeCoerceIn(edgeTopMin, edgeTopMax)
                                    val left = if (detectedEdge < 0) 0f else sw - tabW
                                    dropZoneOverlay.show(
                                        HyperDropZoneOverlay.Cue.GhostRect(
                                            RectF(left, top, left + tabW, top + tabH),
                                            "Ikon Tepi"
                                        )
                                    )
                                }
                                else -> dropZoneOverlay.hide()
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    threeDotHandle.isPressedOrDragging = false
                    titleHint.animate().alpha(0f).setDuration(160).start()
                    dropZoneOverlay.hide()

                    if (!isDragging) {
                        toggleActionCapsule()
                    } else if (activeCornerCue != null) {
                        savedFloatX = startX
                        savedFloatY = startY
                        savedFloatW = layoutParams.width
                        savedFloatH = layoutParams.height
                        enterMiniMode(preferredCorner = activeCornerCue!!)
                    } else if (activeEdgeDockSide != 0) {
                        savedFloatX = startX
                        savedFloatY = startY
                        savedFloatW = layoutParams.width
                        savedFloatH = layoutParams.height
                        enterDockedEdge(leftSide = activeEdgeDockSide < 0, preferredY = event.rawY.toInt())
                    } else {
                        val sw = screenWidth()
                        val sh = screenHeight()
                        val pad = context.dpInt(8f)
                        val topMin = if (sw > sh) context.dpInt(10f) else context.dpInt(32f)
                        val clampedX = layoutParams.x.safeCoerceIn(pad, sw - layoutParams.width - pad)
                        val clampedY = layoutParams.y.safeCoerceIn(topMin, sh - layoutParams.height - pad)
                        savedFloatX = clampedX
                        savedFloatY = clampedY
                        savedFloatW = layoutParams.width
                        savedFloatH = layoutParams.height
                        if (clampedX != layoutParams.x || clampedY != layoutParams.y) {
                            boundsSpring.animateTo(
                                layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                                clampedX, clampedY, layoutParams.width, layoutParams.height,
                                preset = prefs.springPreset
                            )
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2. BOTTOM PILL GESTURES (Drag DOWN -> Fullscreen, Drag UP -> Dismiss)
    // -------------------------------------------------------------------------
    private fun setupBottomBarGestures() {
        var downRawY = 0f
        var startY = 0
        var startH = 0
        var state = 0

        val maxThreshold = context.dp(72f)
        val closeThreshold = context.dp(58f)

        bottomBar.setOnTouchListener { _, event ->
            if (mode != WindowMode.FLOATING) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    boundsSpring.cancel()
                    callbacks.onRequestFocus(this)
                    if (menuVisible) hideActionCapsule()
                    contentHost.onResizeStarted()
                    downRawY = event.rawY
                    startY = layoutParams.y
                    startH = layoutParams.height
                    state = 0
                    bottomPill.animate().scaleX(1.18f).scaleY(1.25f).setDuration(100).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downRawY
                    if (dy > 0f) {
                        val stretch = (dy * 0.42f).toInt()
                        layoutParams.height = (startH + stretch).coerceAtMost(screenHeight() - context.dpInt(48f))
                        updateWindowLayoutSafe()

                        if (dy >= maxThreshold && state != 1) {
                            state = 1
                            HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                            val pad = context.dp(10f)
                            dropZoneOverlay.show(
                                HyperDropZoneOverlay.Cue.GhostRect(
                                    RectF(pad, context.dp(28f), screenWidth() - pad, screenHeight() - pad),
                                    "Lepas untuk Layar Penuh"
                                )
                            )
                        } else if (dy < maxThreshold && state == 1) {
                            state = 0
                            dropZoneOverlay.hide()
                        }
                    } else {
                        val lift = (dy * 0.55f).toInt()
                        layoutParams.y = (startY + lift).coerceAtLeast(context.dpInt(18f))
                        val progress = (abs(dy) / closeThreshold).coerceIn(0f, 1f)
                        rootContainer.alpha = 1f - progress * 0.35f
                        updateWindowLayoutSafe()

                        val nowReady = abs(dy) >= closeThreshold
                        if (nowReady && state != -1) {
                            state = -1
                            HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                        } else if (!nowReady && state == -1) {
                            state = 0
                        }
                        if (abs(dy) > context.dp(18f)) {
                            dropZoneOverlay.show(HyperDropZoneOverlay.Cue.TopDismiss(active = nowReady))
                        } else {
                            dropZoneOverlay.hide()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    bottomPill.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    dropZoneOverlay.hide()
                    rootContainer.alpha = 1f

                    when (state) {
                        1 -> triggerMaximizeAnimation()
                        -1 -> triggerDismissAnimation()
                        else -> {
                            boundsSpring.animateTo(
                                layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                                layoutParams.x, startY, layoutParams.width, startH,
                                preset = prefs.springPreset
                            )
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. CURVED CORNER RESIZE ARCS (Zero-Delay GPU Stretch + Settle Resize)
    // -------------------------------------------------------------------------
    private fun setupCornerResizeGestures() {
        attachCornerResizer(bottomLeftGrabber, isLeft = true)
        attachCornerResizer(bottomRightGrabber, isLeft = false)
    }

    private fun attachCornerResizer(grabber: View, isLeft: Boolean) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var startW = 0
        var startH = 0
        var shrinkToMiniReady = false

        grabber.setOnTouchListener { _, event ->
            if (mode != WindowMode.FLOATING) return@setOnTouchListener false

            val minW = context.dpInt(if (isLandscapeContent) 215f else 195f)
            val minH = context.dpInt(if (isLandscapeContent) 148f else 210f)
            val miniSnapThresholdW = context.dpInt(if (isLandscapeContent) 196f else 178f)
            val minDragW = context.dpInt(if (isLandscapeContent) 150f else 136f)
            val minDragH = context.dpInt(if (isLandscapeContent) 106f else 195f)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    boundsSpring.cancel()
                    callbacks.onRequestFocus(this)
                    if (menuVisible) hideActionCapsule()
                    contentHost.onResizeStarted()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = layoutParams.x
                    startY = layoutParams.y
                    startW = layoutParams.width
                    startH = layoutParams.height
                    shrinkToMiniReady = false
                    if (isLeft) cornerArcsView.activeLeft = true else cornerArcsView.activeRight = true
                    HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    val sw = screenWidth()
                    val sh = screenHeight()

                    val isLandscapeScreen = sw > sh
                    val maxW = if (isLandscapeContent) {
                        (sw * if (isLandscapeScreen) 0.72f else 0.94f).toInt().coerceAtLeast(context.dpInt(220f))
                    } else {
                        (sw * if (isLandscapeScreen) 0.56f else 0.90f).toInt().coerceAtLeast(context.dpInt(160f))
                    }
                    val maxH = if (isLandscapeContent) {
                        (sh * if (isLandscapeScreen) 0.78f else 0.52f).toInt().coerceAtLeast(context.dpInt(156f))
                    } else {
                        (sh * if (isLandscapeScreen) 0.90f else 0.80f).toInt().coerceAtLeast(context.dpInt(200f))
                    }
                    val aspect = if (isLandscapeContent) {
                        (startH.toFloat() / startW.coerceAtLeast(1).toFloat()).coerceIn(0.56f, 0.76f)
                    } else {
                        (startH.toFloat() / startW.coerceAtLeast(1).toFloat()).coerceIn(1.45f, 1.85f)
                    }

                    val rawNewW = if (isLeft) startW - dx else startW + dx
                    val rawNewH = startH + dy

                    val scaleX = rawNewW.toFloat() / startW.coerceAtLeast(1).toFloat()
                    val scaleY = rawNewH.toFloat() / startH.coerceAtLeast(1).toFloat()
                    val unifiedScale = (scaleX + scaleY) * 0.5f

                    val maxScaleByW = maxW.toFloat() / startW.coerceAtLeast(1).toFloat()
                    val maxScaleByH = maxH.toFloat() / startH.coerceAtLeast(1).toFloat()
                    val minScale = minDragW.toFloat() / startW.coerceAtLeast(1).toFloat()
                    val clampedScale = unifiedScale.safeCoerceIn(minScale, minOf(maxScaleByW, maxScaleByH))

                    val clampedW = (startW * clampedScale).toInt().safeCoerceIn(minDragW, maxW)
                    val clampedH = (clampedW * aspect).toInt().safeCoerceIn(minDragH, maxH)

                    layoutParams.width = clampedW
                    layoutParams.height = clampedH
                    if (isLeft) {
                        layoutParams.x = (startX + (startW - clampedW))
                            .safeCoerceIn(context.dpInt(6f), sw - clampedW - context.dpInt(6f))
                    }
                    updateWindowLayoutSafe()

                    val wantMini = clampedW < miniSnapThresholdW
                    if (wantMini != shrinkToMiniReady) {
                        shrinkToMiniReady = wantMini
                        if (wantMini) {
                            HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                            dropZoneOverlay.show(
                                HyperDropZoneOverlay.Cue.GhostRect(computeMiniBounds(MiniCorner.TOP_RIGHT), "Mini Window")
                            )
                        } else {
                            dropZoneOverlay.hide()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cornerArcsView.activeLeft = false
                    cornerArcsView.activeRight = false
                    dropZoneOverlay.hide()

                    if (shrinkToMiniReady) {
                        savedFloatX = startX
                        savedFloatY = startY
                        savedFloatW = startW
                        savedFloatH = startH
                        enterMiniMode(MiniCorner.TOP_RIGHT)
                    } else {
                        val aspect = if (isLandscapeContent) {
                            (startH.toFloat() / startW.coerceAtLeast(1).toFloat()).coerceIn(0.56f, 0.76f)
                        } else {
                            (startH.toFloat() / startW.coerceAtLeast(1).toFloat()).coerceIn(1.45f, 1.85f)
                        }
                        val finalW = layoutParams.width.coerceAtLeast(minW)
                        val finalH = (finalW * aspect).toInt().coerceAtLeast(minH)
                        savedFloatX = layoutParams.x
                        savedFloatY = layoutParams.y
                        savedFloatW = finalW
                        savedFloatH = finalH
                        boundsSpring.animateTo(
                            layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                            savedFloatX, savedFloatY, finalW, finalH,
                            preset = prefs.springPreset
                        ) {
                            contentHost.onResized(finalW, finalH)
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. MINI WINDOW & HYPEROS FLOATING ICON SIDE-DOCK GESTURES
    // -------------------------------------------------------------------------
    private fun setupMiniAndDockedGestures() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var isDragging = false
        var overTrash = false
        var velocityTracker: VelocityTracker? = null

        miniTouchShield.setOnTouchListener { _, event ->
            if (mode != WindowMode.MINI) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    boundsSpring.cancel()
                    callbacks.onRequestFocus(this)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = layoutParams.x
                    startY = layoutParams.y
                    isDragging = false
                    overTrash = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && hypot(dx, dy) > touchSlop) {
                        isDragging = true
                        dropZoneOverlay.show(HyperDropZoneOverlay.Cue.MiniTrash(hovered = false))
                    }
                    if (isDragging) {
                        layoutParams.x = (startX + dx).toInt()
                        layoutParams.y = (startY + dy).toInt()
                        updateWindowLayoutSafe()

                        val nowOverTrash = dropZoneOverlay.isInMiniTrashZone(
                            event.rawX, event.rawY, screenWidth(), screenHeight()
                        )
                        if (nowOverTrash != overTrash) {
                            overTrash = nowOverTrash
                            if (nowOverTrash) {
                                HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                            }
                            dropZoneOverlay.show(HyperDropZoneOverlay.Cue.MiniTrash(hovered = nowOverTrash))
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.addMovement(event)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    dropZoneOverlay.hide()

                    if (!isDragging) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastMiniTapTime < 280L) {
                            lastMiniTapTime = 0L
                            triggerMaximizeAnimation()
                        } else {
                            lastMiniTapTime = now
                            exitMiniToFloating()
                        }
                    } else if (overTrash) {
                        triggerDismissAnimation()
                    } else {
                        val sw = screenWidth()
                        val edgeTuckMargin = context.dpInt(20f)
                        when {
                            layoutParams.x < -edgeTuckMargin -> enterDockedEdge(leftSide = true, preferredY = layoutParams.y)
                            layoutParams.x + layoutParams.width > sw + edgeTuckMargin -> enterDockedEdge(leftSide = false, preferredY = layoutParams.y)
                            else -> {
                                val projectedCx = layoutParams.x + layoutParams.width / 2f + vx * 0.14f
                                val projectedCy = layoutParams.y + layoutParams.height / 2f + vy * 0.14f
                                val preferred = when {
                                    projectedCx < sw / 2f && projectedCy < screenHeight() / 2f -> MiniCorner.TOP_LEFT
                                    projectedCx >= sw / 2f && projectedCy < screenHeight() / 2f -> MiniCorner.TOP_RIGHT
                                    projectedCx < sw / 2f -> MiniCorner.BOTTOM_LEFT
                                    else -> MiniCorner.BOTTOM_RIGHT
                                }
                                val chosenCorner = callbacks.onPickAvailableMiniCorner(this, preferred)
                                assignedMiniCorner = chosenCorner
                                val target = computeMiniBounds(chosenCorner)
                                HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
                                boundsSpring.animateTo(
                                    layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                                    target.left.toInt(), target.top.toInt(), target.width().toInt(), target.height().toInt(),
                                    velocityX = vx * 0.35f,
                                    velocityY = vy * 0.35f,
                                    preset = prefs.springPreset
                                )
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }

        // HyperOS Floating Icon Edge Tab: Tap/swipe inward -> restore, drag vertically -> reposition, drag to X -> close
        var dockDownX = 0f
        var dockDownY = 0f
        var dockStartX = 0
        var dockStartY = 0
        var dockMoved = false
        var dockOverTrash = false

        dockedEdgeView.setOnTouchListener { _, event ->
            if (mode != WindowMode.DOCKED_LEFT && mode != WindowMode.DOCKED_RIGHT) return@setOnTouchListener false
            val isLeft = mode == WindowMode.DOCKED_LEFT
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dockDownX = event.rawX
                    dockDownY = event.rawY
                    dockStartX = layoutParams.x
                    dockStartY = layoutParams.y
                    dockMoved = false
                    dockOverTrash = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dockDownX
                    val dy = event.rawY - dockDownY
                    if (!dockMoved && hypot(dx, dy) > touchSlop) {
                        dockMoved = true
                        dropZoneOverlay.show(HyperDropZoneOverlay.Cue.MiniTrash(hovered = false))
                    }
                    if (dockMoved) {
                        layoutParams.x = (dockStartX + dx).toInt()
                        val sh = screenHeight()
                        val yMin = if (screenWidth() > sh) context.dpInt(18f) else context.dpInt(56f)
                        val yMax = sh - context.dpInt(76f)
                        layoutParams.y = (dockStartY + dy).toInt().safeCoerceIn(yMin, yMax)
                        updateWindowLayoutSafe()

                        val nowOverTrash = dropZoneOverlay.isInMiniTrashZone(
                            event.rawX, event.rawY, screenWidth(), screenHeight()
                        )
                        if (nowOverTrash != dockOverTrash) {
                            dockOverTrash = nowOverTrash
                            if (nowOverTrash) {
                                HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                            }
                            dropZoneOverlay.show(HyperDropZoneOverlay.Cue.MiniTrash(hovered = nowOverTrash))
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dropZoneOverlay.hide()
                    val pullInward = if (isLeft) (event.rawX - dockDownX) else (dockDownX - event.rawX)
                    when {
                        dockOverTrash -> triggerDismissAnimation()
                        !dockMoved || pullInward > context.dp(42f) -> exitMiniToFloating()
                        else -> {
                            // Snap cleanly back flush against left or right edge
                            val snapLeft = event.rawX < screenWidth() / 2f
                            enterDockedEdge(leftSide = snapLeft, preferredY = layoutParams.y)
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    // -------------------------------------------------------------------------
    // MODE TRANSITIONS
    // -------------------------------------------------------------------------
    fun enterMiniMode(preferredCorner: MiniCorner = MiniCorner.TOP_RIGHT) {
        if (menuVisible) hideActionCapsule()
        setFocusableState(false)

        val chosen = callbacks.onPickAvailableMiniCorner(this, preferredCorner)
        assignedMiniCorner = chosen
        mode = WindowMode.MINI

        // Notify host BEFORE shrinking so VirtualDisplay stays locked at full phone resolution!
        contentHost.onModeChanged(mode)
        callbacks.onModeChanged(this, mode)

        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
        cornerArcsView.arcsVisible = false
        bottomLeftGrabber.visibility = View.GONE
        bottomRightGrabber.visibility = View.GONE
        dockedEdgeView.visibility = View.GONE
        chromeColumn.visibility = View.VISIBLE
        miniTouchShield.visibility = View.VISIBLE
        applyThemeAndPrefs()
        rootContainer.invalidateOutline()

        val targetRect = computeMiniBounds(chosen)
        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)

        boundsSpring.animateTo(
            layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
            targetRect.left.toInt(), targetRect.top.toInt(), targetRect.width().toInt(), targetRect.height().toInt(),
            preset = prefs.springPreset
        )
    }

    private fun enterDockedEdge(leftSide: Boolean, preferredY: Int = layoutParams.y) {
        if (menuVisible) hideActionCapsule()
        setFocusableState(false)
        mode = if (leftSide) WindowMode.DOCKED_LEFT else WindowMode.DOCKED_RIGHT

        contentHost.onModeChanged(mode)
        callbacks.onModeChanged(this, mode)

        chromeColumn.visibility = View.GONE
        miniTouchShield.visibility = View.GONE
        dockedEdgeView.visibility = View.VISIBLE
        applyThemeAndPrefs()
        rootContainer.invalidateOutline()

        val tabW = context.dpInt(58f)
        val tabH = context.dpInt(56f)
        val sw = screenWidth()
        val sh = screenHeight()
        val targetX = if (leftSide) 0 else sw - tabW
        val yMin = if (sw > sh) context.dpInt(18f) else context.dpInt(72f)
        val yMax = sh - tabH - (if (sw > sh) context.dpInt(18f) else context.dpInt(72f))
        val targetY = preferredY.safeCoerceIn(yMin, yMax)

        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)

        boundsSpring.animateTo(
            layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
            targetX, targetY, tabW, tabH,
            preset = prefs.springPreset
        )
    }

    fun exitMiniToFloating() {
        mode = WindowMode.FLOATING
        dockedEdgeView.visibility = View.GONE
        miniTouchShield.visibility = View.GONE
        chromeColumn.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        bottomLeftGrabber.visibility = View.VISIBLE
        bottomRightGrabber.visibility = View.VISIBLE
        applyThemeAndPrefs()
        rootContainer.invalidateOutline()

        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
        callbacks.onModeChanged(this, mode)
        contentHost.onModeChanged(mode)

        boundsSpring.animateTo(
            layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
            savedFloatX, savedFloatY, savedFloatW, savedFloatH,
            preset = prefs.springPreset
        ) {
            contentHost.onResized(savedFloatW, savedFloatH)
        }
    }

    private fun triggerMaximizeAnimation() {
        if (menuVisible) hideActionCapsule()
        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
        val sw = screenWidth()
        val sh = screenHeight()

        boundsSpring.animateTo(
            layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
            0, 0, sw, sh,
            preset = prefs.springPreset
        ) {
            val handledByHost = contentHost.onMaximizeRequested()
            if (!handledByHost) {
                callbacks.onRequestMaximize(this)
            }
            callbacks.onRequestClose(this)
        }
    }

    fun triggerDismissAnimation() {
        if (menuVisible) hideActionCapsule()
        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.DISMISS)
        rootContainer.animate()
            .alpha(0f)
            .scaleX(0.76f)
            .scaleY(0.76f)
            .translationY(-context.dp(36f))
            .setDuration(170)
            .withEndAction {
                callbacks.onRequestClose(this)
            }
            .start()
    }

    private fun toggleActionCapsule() {
        if (menuVisible) hideActionCapsule() else showActionCapsule()
    }

    fun toggleContentOrientation() {
        isLandscapeContent = !isLandscapeContent
        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
        contentHost.onOrientationChanged(isLandscapeContent)
        callbacks.onOrientationToggled(this, isLandscapeContent)

        val sw = screenWidth()
        val sh = screenHeight()
        val isScreenLandscape = sw > sh
        val (newW, newH) = computeDefaultFloatBounds(sw, sh)

        val marginX = context.dpInt(10f)
        val marginTop = if (isScreenLandscape) context.dpInt(14f) else context.dpInt(44f)
        val marginBottom = if (isScreenLandscape) context.dpInt(14f) else context.dpInt(56f)

        val centerX = layoutParams.x + layoutParams.width / 2
        val centerY = layoutParams.y + layoutParams.height / 2
        savedFloatW = newW
        savedFloatH = newH
        savedFloatX = (centerX - newW / 2).safeCoerceIn(marginX, sw - newW - marginX)
        savedFloatY = (centerY - newH / 2).safeCoerceIn(marginTop, sh - newH - marginBottom)

        when (mode) {
            WindowMode.FLOATING -> {
                boundsSpring.animateTo(
                    layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                    savedFloatX, savedFloatY, savedFloatW, savedFloatH,
                    preset = prefs.springPreset
                ) {
                    contentHost.onResized(savedFloatW, savedFloatH)
                }
            }
            WindowMode.MINI -> {
                val rect = computeMiniBounds(assignedMiniCorner)
                boundsSpring.animateTo(
                    layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                    rect.left.toInt(), rect.top.toInt(), rect.width().toInt(), rect.height().toInt(),
                    preset = prefs.springPreset
                )
            }
            WindowMode.DOCKED_LEFT, WindowMode.DOCKED_RIGHT -> Unit
        }
    }

    private fun showActionCapsule() {
        if (menuVisible) return
        menuVisible = true
        threeDotHandle.isMenuOpen = true
        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)

        val menu = HyperActionCapsuleMenu(
            context = context,
            darkTheme = prefs.darkChrome,
            showBackButton = contentHost.supportsBackKey,
            isLandscape = isLandscapeContent,
            onBack = {
                HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
                contentHost.onBackPressed()
            },
            onToggleOrientation = {
                hideActionCapsule()
                toggleContentOrientation()
            },
            onSplitTop = {
                hideActionCapsule()
                callbacks.onRequestSplit(this, topHalf = true)
            },
            onSplitBottom = {
                hideActionCapsule()
                callbacks.onRequestSplit(this, topHalf = false)
            },
            onFullscreen = {
                hideActionCapsule()
                triggerMaximizeAnimation()
            },
            onMinimize = {
                hideActionCapsule()
                enterMiniMode()
            },
            onClose = {
                hideActionCapsule()
                triggerDismissAnimation()
            }
        ).apply {
            alpha = 0f
            scaleX = 0.85f
            scaleY = 0.85f
        }
        actionCapsuleMenu = menu
        rootContainer.addView(
            menu,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = context.dpInt(28f) }
        )
        menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).start()
    }

    private fun hideActionCapsule() {
        if (!menuVisible) return
        menuVisible = false
        threeDotHandle.isMenuOpen = false
        val menu = actionCapsuleMenu ?: return
        actionCapsuleMenu = null
        menu.animate()
            .alpha(0f)
            .scaleX(0.88f)
            .scaleY(0.88f)
            .setDuration(120)
            .withEndAction { rootContainer.removeView(menu) }
            .start()
    }

    fun onScreenConfigurationChanged() {
        if (!attached) return
        boundsSpring.cancel()
        val sw = screenWidth()
        val sh = screenHeight()
        val isLandscape = sw > sh

        // Re-compute safe floating bounds for the new orientation so nothing goes off-screen
        val (newFloatW, newFloatH) = computeDefaultFloatBounds(sw, sh)

        val marginX = context.dpInt(10f)
        val marginTop = if (isLandscape) context.dpInt(14f) else context.dpInt(44f)
        val marginBottom = if (isLandscape) context.dpInt(14f) else context.dpInt(56f)

        savedFloatW = newFloatW
        savedFloatH = newFloatH
        val targetFloatX = if (isLandscape) context.dpInt(28f) else (sw - newFloatW) / 2
        val targetFloatY = if (isLandscape) (sh - newFloatH) / 2 else (sh - newFloatH) / 3
        savedFloatX = targetFloatX.safeCoerceIn(marginX, sw - newFloatW - marginX)
        savedFloatY = targetFloatY.safeCoerceIn(marginTop, sh - newFloatH - marginBottom)

        when (mode) {
            WindowMode.FLOATING -> {
                boundsSpring.animateTo(
                    layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                    savedFloatX, savedFloatY, savedFloatW, savedFloatH,
                    preset = prefs.springPreset
                ) {
                    contentHost.onResized(savedFloatW, savedFloatH)
                }
            }
            WindowMode.MINI -> {
                val rect = computeMiniBounds(assignedMiniCorner)
                boundsSpring.animateTo(
                    layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                    rect.left.toInt(), rect.top.toInt(), rect.width().toInt(), rect.height().toInt(),
                    preset = prefs.springPreset
                )
            }
            WindowMode.DOCKED_LEFT, WindowMode.DOCKED_RIGHT -> {
                val leftSide = mode == WindowMode.DOCKED_LEFT
                val tabW = context.dpInt(58f)
                val tabH = context.dpInt(56f)
                val tx = if (leftSide) 0 else sw - tabW
                val yMin = if (isLandscape) context.dpInt(18f) else context.dpInt(72f)
                val yMax = sh - tabH - yMin
                val ty = layoutParams.y.safeCoerceIn(yMin, yMax)
                boundsSpring.animateTo(
                    layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
                    tx, ty, tabW, tabH,
                    preset = prefs.springPreset
                )
            }
        }
    }

    private fun computeMiniBounds(corner: MiniCorner): RectF {
        val safe = windowManager.safeUsableBounds(context)
        val sw = screenWidth().toFloat()
        val sh = screenHeight().toFloat()
        val isLandscapeScreen = sw > sh

        val miniW: Float
        val miniH: Float
        if (isLandscapeContent) {
            // Sleek horizontal 16:9 Mini Game Window (HyperOS 2.0 Landscape Game Mini Window — zero vertical black bars!)
            miniW = context.dp(if (isLandscapeScreen) 176f else 188f)
            miniH = (miniW * 9f / 16f).coerceAtLeast(context.dp(96f))
        } else {
            val floatAspect = if (savedFloatW > 0 && savedFloatH > 0) {
                (savedFloatH.toFloat() / savedFloatW.toFloat()).coerceIn(1.45f, 1.85f)
            } else {
                1.65f
            }
            miniH = context.dp(if (isLandscapeScreen) 148f else 174f)
            miniW = (miniH / floatAspect).coerceAtLeast(context.dp(82f))
        }

        val marginX = context.dp(14f)
        val marginTop = context.dp(if (isLandscapeScreen) 14f else 48f)
        val marginBottom = context.dp(if (isLandscapeScreen) 18f else 88f)

        val safeLeft = safe.left.toFloat() + marginX
        val safeRight = (safe.right.toFloat() - miniW - marginX).coerceAtLeast(safeLeft)
        val safeTop = safe.top.toFloat() + marginTop
        val safeBottom = (safe.bottom.toFloat() - miniH - marginBottom).coerceAtLeast(safeTop)

        val left = when (corner) {
            MiniCorner.TOP_LEFT, MiniCorner.BOTTOM_LEFT -> safeLeft
            MiniCorner.TOP_RIGHT, MiniCorner.BOTTOM_RIGHT -> safeRight
        }
        val top = when (corner) {
            MiniCorner.TOP_LEFT, MiniCorner.TOP_RIGHT -> safeTop
            MiniCorner.BOTTOM_LEFT, MiniCorner.BOTTOM_RIGHT -> safeBottom
        }
        return RectF(left, top, left + miniW, top + miniH)
    }

    private fun updateWindowLayoutSafe() {
        if (!attached) return
        runCatching {
            windowManager.updateViewLayout(rootContainer, layoutParams)
        }
    }

    fun destroy() {
        boundsSpring.cancel()
        dropZoneOverlay.hide()
        contentHost.onDestroy()
        if (attached) {
            runCatching { windowManager.removeViewImmediate(rootContainer) }
            attached = false
        }
    }
}

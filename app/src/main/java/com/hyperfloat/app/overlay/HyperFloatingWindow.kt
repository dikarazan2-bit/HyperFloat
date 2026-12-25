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
import android.widget.LinearLayout
import android.widget.TextView
import com.hyperfloat.app.model.HyperPrefs
import com.hyperfloat.app.model.LaunchTarget
import com.hyperfloat.app.model.MiniCorner
import com.hyperfloat.app.model.WindowMode
import com.hyperfloat.app.physics.HyperHaptics
import com.hyperfloat.app.physics.WindowBoundsSpring
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Authentic Xiaomi HyperOS 2.0 Floating Window overlay controller.
 *
 * Implements:
 * - Top 3-dot capsule handle (tap -> action capsule menu, drag -> move / corner snap to mini)
 * - Bottom pill handle (drag down -> fullscreen with ghost preview, drag up -> close window)
 * - Bottom-left & bottom-right curved corner resize arcs (aspect-flexible + shrink-to-mini)
 * - Mini Window mode (tap -> restore, double-tap -> fullscreen, flick -> velocity spring to 4 corners,
 *   drag off side edge -> tucked side dock tab, drag to bottom trash -> close)
 * - Smart focusable toggling so typing works in inputs without stealing focus when idle.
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
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onRequestFocus(window: HyperFloatingWindow)
        fun onRequestClose(window: HyperFloatingWindow)
        fun onRequestMaximize(window: HyperFloatingWindow)
        fun onRequestSplit(window: HyperFloatingWindow, topHalf: Boolean)
        fun onPickAvailableMiniCorner(window: HyperFloatingWindow, preferred: MiniCorner): MiniCorner
        fun onModeChanged(window: HyperFloatingWindow, mode: WindowMode)
    }

    interface WindowContentHost {
        val view: View
        val supportsBackKey: Boolean get() = false
        fun onResized(widthPx: Int, heightPx: Int) {}
        fun onModeChanged(mode: WindowMode) {}
        fun onBackPressed() {}
        fun onMaximizeRequested(): Boolean = false
        fun onDestroy() {}
    }

    var mode: WindowMode = WindowMode.FLOATING
        private set

    var assignedMiniCorner: MiniCorner = MiniCorner.TOP_RIGHT
        private set

    private var attached = false
    private var menuVisible = false
    private var isWindowFocusable = false

    // Screen dimensions
    private fun screenWidth(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHeight(): Int = context.resources.displayMetrics.heightPixels

    // Saved floating dimensions so restoring from Mini Window returns to exact prior size/position
    private var savedFloatX = 0
    private var savedFloatY = 0
    private var savedFloatW = 0
    private var savedFloatH = 0

    // WindowManager LayoutParams
    private val layoutParams = WindowManager.LayoutParams(
        0,
        0,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
    }

    // Root container clipped to smooth HyperOS squircle/rounded corner radius
    private val rootContainer: FrameLayout = FrameLayout(context).apply {
        clipToOutline = true
        elevation = context.dp(22f)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = when (mode) {
                    WindowMode.MINI -> context.dp(18f)
                    WindowMode.DOCKED_LEFT, WindowMode.DOCKED_RIGHT -> context.dp(22f)
                    WindowMode.FLOATING -> context.dp(prefs.cornerRadiusDp)
                }
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
    }

    private val borderOverlay = View(context).apply {
        isClickable = false
        isFocusable = false
    }

    // Main vertical layout: Top Bar + Content + Bottom Gesture Zone
    private val chromeColumn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    // Top bar with centered 3-dot capsule
    private val topBar = FrameLayout(context)
    private val threeDotHandle = HyperThreeDotHandleView(context)
    private val titleHint = TextView(context).apply {
        text = target.displayName
        textSize = 11f
        alpha = 0f // fades in subtly during drag
        setSingleLine(true)
    }

    // Content slot
    private val contentSlot = FrameLayout(context)

    // Bottom handle zone
    private val bottomBar = FrameLayout(context)
    private val bottomPill = View(context)

    // Corner resize arcs + invisible grab hit-targets
    private val cornerArcsView = HyperCornerArcsView(context)
    private val bottomLeftGrabber = View(context)
    private val bottomRightGrabber = View(context)

    // Action capsule popup (anchored below top bar)
    private var actionCapsuleMenu: HyperActionCapsuleMenu? = null

    // Mini window touch interceptor overlay (captures tap, double-tap, drag, flick)
    private val miniTouchShield = FrameLayout(context).apply {
        visibility = View.GONE
    }
    private val miniCornerBadge = TextView(context).apply {
        text = target.displayName.take(12)
        textSize = 10f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(context.dpInt(8f), context.dpInt(2f), context.dpInt(8f), context.dpInt(2f))
        background = createGlassDrawable(Color.argb(165, 18, 20, 26), 0, 0, context.dp(10f))
    }

    // Docked edge tab view (shown when mini window is tucked into side edge)
    private val dockedEdgeView = FrameLayout(context).apply {
        visibility = View.GONE
    }
    private val dockedLabel = TextView(context).apply {
        text = target.displayName.take(2).uppercase()
        textSize = 13f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        paint.isFakeBoldText = true
    }

    private val boundsSpring = WindowBoundsSpring(
        onBoundsUpdate = { x, y, w, h ->
            layoutParams.x = x
            layoutParams.y = y
            layoutParams.width = w.coerceAtLeast(context.dpInt(36f))
            layoutParams.height = h.coerceAtLeast(context.dpInt(48f))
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
        val topBarH = context.dpInt(28f)
        val bottomBarH = context.dpInt(22f)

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

        // Tap inside content requests keyboard focus & closes action capsule if open
        contentSlot.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                callbacks.onRequestFocus(this)
                if (menuVisible) hideActionCapsule()
                setFocusableState(true)
            }
            false
        }

        // Bottom Bar with HyperOS Pill
        bottomBar.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            bottomBarH
        )
        bottomBar.addView(
            bottomPill,
            FrameLayout.LayoutParams(context.dpInt(64f), context.dpInt(4.2f), Gravity.CENTER)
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

        // Curved Corner Resize Arcs (non-touchable visual layer)
        rootContainer.addView(
            cornerArcsView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Hairline Glass Border
        rootContainer.addView(
            borderOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Invisible comfortable touch grabbers at bottom-left and bottom-right corners (38dp x 38dp)
        val grabSize = context.dpInt(38f)
        rootContainer.addView(
            bottomLeftGrabber,
            FrameLayout.LayoutParams(grabSize, grabSize, Gravity.BOTTOM or Gravity.START)
        )
        rootContainer.addView(
            bottomRightGrabber,
            FrameLayout.LayoutParams(grabSize, grabSize, Gravity.BOTTOM or Gravity.END)
        )

        // Mini-window touch shield
        miniTouchShield.addView(
            miniCornerBadge,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = context.dpInt(8f) }
        )
        rootContainer.addView(
            miniTouchShield,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Docked edge tab
        dockedEdgeView.addView(
            dockedLabel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        rootContainer.addView(
            dockedEdgeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Outside touch releases keyboard focus back to underlying apps
        rootContainer.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                if (menuVisible) hideActionCapsule()
                setFocusableState(false)
            }
            false
        }
    }

    fun applyPrefs(newPrefs: HyperPrefs) {
        this.prefs = newPrefs
        applyThemeAndPrefs()
        rootContainer.invalidateOutline()
        updateWindowLayoutSafe()
    }

    private fun applyThemeAndPrefs() {
        val dark = prefs.darkChrome
        val chromeBg = if (dark) Color.parseColor("#F0181A20") else Color.parseColor("#F5F6F8FC")
        val barBg = if (dark) Color.parseColor("#1D2028") else Color.parseColor("#EFF2F7")
        val borderColor = if (dark) Color.argb(56, 255, 255, 255) else Color.argb(34, 0, 0, 0)
        val pillColor = if (dark) Color.argb(135, 255, 255, 255) else Color.argb(115, 30, 35, 45)

        rootContainer.setBackgroundColor(chromeBg)
        topBar.setBackgroundColor(barBg)
        bottomBar.setBackgroundColor(barBg)
        titleHint.setTextColor(if (dark) Color.argb(180, 230, 235, 245) else Color.argb(180, 35, 40, 50))
        threeDotHandle.darkTheme = dark

        bottomPill.background = createGlassDrawable(pillColor, 0, 0, context.dp(3f))
        borderOverlay.background = createGlassDrawable(
            Color.TRANSPARENT,
            borderColor,
            context.dpInt(1.2f),
            context.dp(prefs.cornerRadiusDp)
        )

        cornerArcsView.darkTheme = dark
        cornerArcsView.cornerRadiusPx = context.dp(prefs.cornerRadiusDp)
        cornerArcsView.arcsVisible = prefs.showCornerArcs && mode == WindowMode.FLOATING

        dockedEdgeView.background = createGlassDrawable(
            Color.argb(235, 13, 132, 255),
            Color.argb(95, 255, 255, 255),
            context.dpInt(1.5f),
            context.dp(22f)
        )

        applyBlurBehind(layoutParams, prefs.blurEnabled, context.dpInt(18f))
    }

    fun attach(offsetIndex: Int = 0) {
        if (attached) return
        val sw = screenWidth()
        val sh = screenHeight()

        // HyperOS 2.0 default portrait floating window proportions (~74% width, ~56% height)
        val defaultW = (sw * 0.74f).toInt().coerceIn(context.dpInt(248f), context.dpInt(360f))
        val defaultH = (sh * 0.56f).toInt().coerceIn(context.dpInt(380f), context.dpInt(580f))
        val offsetPx = offsetIndex * context.dpInt(22f)

        savedFloatW = defaultW
        savedFloatH = defaultH
        savedFloatX = ((sw - defaultW) / 2 + offsetPx).coerceIn(context.dpInt(10f), sw - defaultW - context.dpInt(10f))
        savedFloatY = ((sh - defaultH) / 3 + offsetPx).coerceIn(context.dpInt(44f), sh - defaultH - context.dpInt(60f))

        // Start slightly scaled down and spring pop open (HyperOS launch animation)
        val startW = (defaultW * 0.78f).toInt()
        val startH = (defaultH * 0.78f).toInt()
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
        runCatching {
            windowManager.removeViewImmediate(rootContainer)
            windowManager.addView(rootContainer, layoutParams)
        }
    }

    fun setFocusableState(focusable: Boolean) {
        if (isWindowFocusable == focusable) return
        isWindowFocusable = focusable
        layoutParams.flags = if (focusable) {
            (layoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            (layoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) and
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH.inv()
        }
        updateWindowLayoutSafe()
    }

    // -------------------------------------------------------------------------
    // 1. TOP BAR & 3-DOT CAPSULE GESTURES (Move, Tap Menu, Corner Snap to Mini)
    // -------------------------------------------------------------------------
    private fun setupTopBarGestures() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var isDragging = false
        var activeCornerCue: MiniCorner? = null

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
                            .coerceIn(-layoutParams.width / 3, sw - (layoutParams.width * 2) / 3)
                        layoutParams.y = (startY + dy).toInt()
                            .coerceIn(context.dpInt(24f), sh - context.dpInt(80f))
                        updateWindowLayoutSafe()

                        // HyperOS signature: Dragging top handle into top-left or top-right corner previews Mini Window!
                        val cornerZoneW = sw * 0.28f
                        val cornerZoneH = sh * 0.22f
                        val detectedCorner = when {
                            event.rawY < cornerZoneH && event.rawX < cornerZoneW -> MiniCorner.TOP_LEFT
                            event.rawY < cornerZoneH && event.rawX > sw - cornerZoneW -> MiniCorner.TOP_RIGHT
                            else -> null
                        }
                        if (detectedCorner != activeCornerCue) {
                            activeCornerCue = detectedCorner
                            if (detectedCorner != null) {
                                HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                                val rect = computeMiniBounds(detectedCorner)
                                dropZoneOverlay.show(
                                    HyperDropZoneOverlay.Cue.GhostRect(rect, "Mini Window")
                                )
                            } else {
                                dropZoneOverlay.hide()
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
                        // Tap on 3-dot pill toggles HyperOS 2.0 Action Capsule Menu
                        toggleActionCapsule()
                    } else if (activeCornerCue != null) {
                        // Save pre-drag position and spring smoothly into Mini Window
                        savedFloatX = startX
                        savedFloatY = startY
                        savedFloatW = layoutParams.width
                        savedFloatH = layoutParams.height
                        enterMiniMode(preferredCorner = activeCornerCue!!)
                    } else {
                        // Keep within comfortable screen margins with gentle spring bounce
                        val sw = screenWidth()
                        val sh = screenHeight()
                        val pad = context.dpInt(8f)
                        val clampedX = layoutParams.x.coerceIn(pad, (sw - layoutParams.width - pad).coerceAtLeast(pad))
                        val clampedY = layoutParams.y.coerceIn(context.dpInt(32f), (sh - layoutParams.height - pad).coerceAtLeast(context.dpInt(32f)))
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
        var state = 0 // 0=neutral, 1=maximize_ready, -1=close_ready

        val maxThreshold = context.dp(72f)
        val closeThreshold = context.dp(58f)

        bottomBar.setOnTouchListener { _, event ->
            if (mode != WindowMode.FLOATING) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    boundsSpring.cancel()
                    callbacks.onRequestFocus(this)
                    if (menuVisible) hideActionCapsule()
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
                        // Rubber-band stretch downward toward fullscreen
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
                        // Dragging UP: smoothly lifts window and shows dismiss cue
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
                            // Spring snap back cleanly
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
    // 3. CURVED CORNER RESIZE ARCS (Bottom-Left & Bottom-Right Live Resize)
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

        val minW = context.dpInt(195f)
        val minH = context.dpInt(210f)
        val miniSnapThresholdW = context.dpInt(178f)

        grabber.setOnTouchListener { _, event ->
            if (mode != WindowMode.FLOATING) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    boundsSpring.cancel()
                    callbacks.onRequestFocus(this)
                    if (menuVisible) hideActionCapsule()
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

                    val maxW = (sw * 0.94f).toInt()
                    val maxH = (sh * 0.84f).toInt()

                    val rawNewW = if (isLeft) startW - dx else startW + dx
                    val rawNewH = startH + dy

                    val clampedW = rawNewW.coerceIn(context.dpInt(140f), maxW)
                    val clampedH = rawNewH.coerceIn(context.dpInt(160f), maxH)

                    layoutParams.width = clampedW
                    layoutParams.height = clampedH
                    if (isLeft) {
                        layoutParams.x = (startX + (startW - clampedW)).coerceIn(context.dpInt(6f), sw - clampedW - context.dpInt(6f))
                    }
                    updateWindowLayoutSafe()

                    // Shrink-to-Mini detection (iconic HyperOS gesture!)
                    val wantMini = rawNewW < miniSnapThresholdW
                    if (wantMini != shrinkToMiniReady) {
                        shrinkToMiniReady = wantMini
                        if (wantMini) {
                            HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.THRESHOLD_CROSS)
                            val targetCorner = if (layoutParams.x + layoutParams.width / 2 < sw / 2) {
                                MiniCorner.TOP_LEFT
                            } else {
                                MiniCorner.TOP_RIGHT
                            }
                            dropZoneOverlay.show(
                                HyperDropZoneOverlay.Cue.GhostRect(computeMiniBounds(targetCorner), "Mini Window")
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
                        val corner = if (layoutParams.x + layoutParams.width / 2 < screenWidth() / 2) {
                            MiniCorner.TOP_LEFT
                        } else {
                            MiniCorner.TOP_RIGHT
                        }
                        enterMiniMode(corner)
                    } else {
                        val finalW = layoutParams.width.coerceAtLeast(minW)
                        val finalH = layoutParams.height.coerceAtLeast(minH)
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
    // 4. MINI WINDOW & SIDE-EDGE DOCK GESTURES (Velocity Flick, Tap, Trash, Tuck)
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
                            // Double-tap Mini Window -> Fullscreen!
                            lastMiniTapTime = 0L
                            triggerMaximizeAnimation()
                        } else {
                            // Single tap -> Restore to full Floating Window!
                            lastMiniTapTime = now
                            exitMiniToFloating()
                        }
                    } else if (overTrash) {
                        triggerDismissAnimation()
                    } else {
                        // Check if dragged past left or right edge -> Tuck into side edge dock!
                        val sw = screenWidth()
                        val edgeTuckMargin = context.dpInt(24f)
                        when {
                            layoutParams.x < -edgeTuckMargin -> enterDockedEdge(leftSide = true)
                            layoutParams.x + layoutParams.width > sw + edgeTuckMargin -> enterDockedEdge(leftSide = false)
                            else -> {
                                // Predict destination corner from current position + fling velocity (Folme physics!)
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

        // Docked Edge Tab: Tap to pop right back into Floating Window (or drag vertically)
        var dockDownY = 0f
        var dockStartY = 0
        var dockMoved = false

        dockedEdgeView.setOnTouchListener { _, event ->
            if (mode != WindowMode.DOCKED_LEFT && mode != WindowMode.DOCKED_RIGHT) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dockDownY = event.rawY
                    dockStartY = layoutParams.y
                    dockMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - dockDownY
                    if (abs(dy) > touchSlop) dockMoved = true
                    if (dockMoved) {
                        layoutParams.y = (dockStartY + dy).toInt()
                            .coerceIn(context.dpInt(64f), screenHeight() - context.dpInt(140f))
                        updateWindowLayoutSafe()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dockMoved) {
                        exitMiniToFloating()
                    }
                    true
                }
                else -> false
            }
        }
    }

    // -------------------------------------------------------------------------
    // MODE TRANSITIONS (Floating <-> Mini <-> Docked Edge <-> Fullscreen / Close)
    // -------------------------------------------------------------------------
    fun enterMiniMode(preferredCorner: MiniCorner = MiniCorner.TOP_RIGHT) {
        if (menuVisible) hideActionCapsule()
        setFocusableState(false)

        val chosen = callbacks.onPickAvailableMiniCorner(this, preferredCorner)
        assignedMiniCorner = chosen
        mode = WindowMode.MINI

        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
        cornerArcsView.arcsVisible = false
        bottomLeftGrabber.visibility = View.GONE
        bottomRightGrabber.visibility = View.GONE
        dockedEdgeView.visibility = View.GONE
        chromeColumn.visibility = View.VISIBLE
        miniTouchShield.visibility = View.VISIBLE
        rootContainer.invalidateOutline()

        val targetRect = computeMiniBounds(chosen)
        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
        callbacks.onModeChanged(this, mode)
        contentHost.onModeChanged(mode)

        boundsSpring.animateTo(
            layoutParams.x, layoutParams.y, layoutParams.width, layoutParams.height,
            targetRect.left.toInt(), targetRect.top.toInt(), targetRect.width().toInt(), targetRect.height().toInt(),
            preset = prefs.springPreset
        )
    }

    private fun enterDockedEdge(leftSide: Boolean) {
        mode = if (leftSide) WindowMode.DOCKED_LEFT else WindowMode.DOCKED_RIGHT
        chromeColumn.visibility = View.GONE
        miniTouchShield.visibility = View.GONE
        dockedEdgeView.visibility = View.VISIBLE
        rootContainer.invalidateOutline()

        val tabW = context.dpInt(44f)
        val tabH = context.dpInt(64f)
        val targetX = if (leftSide) -context.dpInt(8f) else screenWidth() - tabW + context.dpInt(8f)
        val targetY = layoutParams.y.coerceIn(context.dpInt(72f), screenHeight() - context.dpInt(140f))

        HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.SNAP_CONFIRM)
        callbacks.onModeChanged(this, mode)
        contentHost.onModeChanged(mode)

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
        cornerArcsView.arcsVisible = prefs.showCornerArcs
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

    // -------------------------------------------------------------------------
    // 3-DOT ACTION CAPSULE POPUP
    // -------------------------------------------------------------------------
    private fun toggleActionCapsule() {
        if (menuVisible) hideActionCapsule() else showActionCapsule()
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
            onBack = {
                HyperHaptics.trigger(context, prefs.hapticsEnabled, HyperHaptics.Type.LIGHT_TICK)
                contentHost.onBackPressed()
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
            ).apply { topMargin = context.dpInt(32f) }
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

    private fun computeMiniBounds(corner: MiniCorner): RectF {
        val sw = screenWidth().toFloat()
        val sh = screenHeight().toFloat()
        val isLandscapeWindow = savedFloatW > savedFloatH
        val miniW = context.dp(if (isLandscapeWindow) 172f else 108f)
        val miniH = context.dp(if (isLandscapeWindow) 104f else 182f)
        val marginX = context.dp(14f)
        val marginTop = context.dp(56f)
        val marginBottom = context.dp(96f)

        val left = when (corner) {
            MiniCorner.TOP_LEFT, MiniCorner.BOTTOM_LEFT -> marginX
            MiniCorner.TOP_RIGHT, MiniCorner.BOTTOM_RIGHT -> sw - miniW - marginX
        }
        val top = when (corner) {
            MiniCorner.TOP_LEFT, MiniCorner.TOP_RIGHT -> marginTop
            MiniCorner.BOTTOM_LEFT, MiniCorner.BOTTOM_RIGHT -> sh - miniH - marginBottom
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

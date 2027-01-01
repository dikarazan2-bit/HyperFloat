package com.hyperfloat.app.applets

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.hyperfloat.app.model.LaunchTarget
import com.hyperfloat.app.model.WindowMode
import com.hyperfloat.app.overlay.HyperFloatingWindow
import com.hyperfloat.app.overlay.createGlassDrawable
import com.hyperfloat.app.overlay.dp
import com.hyperfloat.app.overlay.dpInt
import com.hyperfloat.app.root.PrivilegedBridge
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hosts ANY installed third-party Android app inside the HyperOS Floating Window!
 *
 * - Keeps VirtualDisplay at full crisp phone resolution (min shortSide 720px @ 320dpi)
 * - Freezes VirtualDisplay resizing during active corner drag & in MINI/DOCKED mode
 *   so GPU scaling stays 120Hz with ZERO resize lag/delay!
 * - Dispatches touch events asynchronously on a dedicated ordered single-thread executor
 *   with deviceId=0 and SOURCE_TOUCHSCREEN for 100% reliable Android 10–16 input injection.
 */
@SuppressLint("ClickableViewAccessibility")
class VirtualDisplayAppHost(
    private val context: Context,
    private val target: LaunchTarget.InstalledApp,
    private val darkTheme: Boolean,
    initialDpi: Int = 380,
    initialLandscape: Boolean = false
) : HyperFloatingWindow.WindowContentHost {

    private val root = FrameLayout(context)
    private val ipcExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var virtualDisplayId: Int = -1
    @Volatile
    private var frameRendered: Boolean = false
    @Volatile
    private var destroyed: Boolean = false
    @Volatile
    private var isZReordering: Boolean = false
    @Volatile
    private var landscapeMode: Boolean = initialLandscape

    private var renderSurface: Surface? = null
    private var surfaceTextureRef: SurfaceTexture? = null
    private var textureViewRef: TextureView? = null
    private var loadingOverlayRef: View? = null
    private var currentMode: WindowMode = WindowMode.FLOATING
    private var isActivelyResizing: Boolean = false

    // Crisp Full HD 1080p logical canvas (Portrait 1080x1920 or Landscape 1920x1080 for 16:9 games!)
    @Volatile
    private var vdWidth = if (initialLandscape) 1920 else 1080
    @Volatile
    private var vdHeight = if (initialLandscape) 1080 else 1920
    @Volatile
    private var vdDpi = initialDpi.coerceIn(260, 460)

    override val view: View get() = root
    override val supportsBackKey: Boolean get() = virtualDisplayId >= 0

    init {
        root.setBackgroundColor(if (darkTheme) Color.parseColor("#14161D") else Color.parseColor("#F4F6FA"))
        val state = PrivilegedBridge.state.value
        val canUseRoot = state.mode != com.hyperfloat.app.model.BackendMode.SHIZUKU_ONLY
        if (!PrivilegedBridge.isReady() && canUseRoot) {
            PrivilegedBridge.requestRoot(context)
        }
        val latest = PrivilegedBridge.state.value
        val bindingInProgress = latest.rootStatus == com.hyperfloat.app.root.RootStatus.CHECKING ||
            latest.rootStatus == com.hyperfloat.app.root.RootStatus.BINDING ||
            latest.shizukuStatus == com.hyperfloat.app.shizuku.ShizukuStatus.BINDING

        if (PrivilegedBridge.isReady() || bindingInProgress || canUseRoot) {
            setupVirtualDisplayTexture()
        } else {
            setupFallbackFreeformCard()
        }
    }

    private fun computeVirtualResolution(viewW: Int, viewH: Int): Pair<Int, Int> {
        val safeW = viewW.coerceAtLeast(100)
        val safeH = viewH.coerceAtLeast(100)
        return if (landscapeMode) {
            // Crisp Full HD 16:9 landscape canvas (1920x1080) so landscape games like Roblox/MLBB fill 100% with zero vertical black bars
            val targetW = 1920
            val aspect = (safeH.toFloat() / safeW.toFloat()).coerceIn(0.46f, 0.68f)
            val targetH = (((targetW * aspect).roundToInt() / 2) * 2).coerceIn(900, 1280)
            targetW to targetH
        } else {
            // Strictly portrait at native 1080p width so icons/text stay razor-sharp & never rotate sideways
            val targetW = 1080
            val aspect = (safeH.toFloat() / safeW.toFloat()).coerceIn(1.45f, 2.15f)
            val targetH = (((targetW * aspect).roundToInt() / 2) * 2).coerceIn(1560, 2320)
            targetW to targetH
        }
    }

    private var watchdogWakeRunnable: Runnable? = null
    private var watchdogRetryRunnable: Runnable? = null
    @Volatile
    private var surfaceUpdateCount: Int = 0

    private fun setupVirtualDisplayTexture() {
        val textureView = TextureView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isOpaque = false
            isClickable = true
            isFocusable = false
        }
        textureViewRef = textureView

        // Subtle loading + manual reload button shown ONLY until an app actually renders on the display!
        val statusText = TextView(context).apply {
            text = "Memuat ${target.displayName}..."
            textSize = 12.5f
            setTextColor(if (darkTheme) Color.argb(190, 230, 236, 248) else Color.argb(190, 30, 34, 44))
            gravity = Gravity.CENTER
            isClickable = false
        }
        val retryBtn = TextView(context).apply {
            text = "Muat Ulang"
            textSize = 12f
            paint.isFakeBoldText = true
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = createGlassDrawable(Color.parseColor("#0D84FF"), 0, 0, context.dp(14f))
            setPadding(context.dpInt(16f), context.dpInt(8f), context.dpInt(16f), context.dpInt(8f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpInt(12f) }
            setOnClickListener {
                visibility = View.GONE
                statusText.text = "Membuka ulang ${target.displayName}..."
                val id = virtualDisplayId
                if (id >= 0 && !destroyed) {
                    ipcExecutor.execute { forceWakeAppOnDisplay(id) }
                    scheduleRetryButtonWatchdog(id, statusText, this)
                }
            }
        }
        val loadingBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = false
            isFocusable = false
            addView(statusText)
            addView(retryBtn)
        }
        loadingOverlayRef = loadingBox

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                // If we already have a live VirtualDisplay from before a Z-order bringToFront, re-attach it!
                val existingSt = surfaceTextureRef
                if (virtualDisplayId >= 0 && existingSt != null && existingSt !== st) {
                    runCatching { textureView.setSurfaceTexture(existingSt) }
                    return
                }

                surfaceTextureRef = st
                val (w, h) = computeVirtualResolution(width, height)
                vdWidth = w
                vdHeight = h
                st.setDefaultBufferSize(vdWidth, vdHeight)

                val surface = Surface(st)
                renderSurface = surface

                ipcExecutor.execute {
                    var service = PrivilegedBridge.getDisplayService()
                    var tries = 0
                    while (service == null && tries < 45 && !destroyed) {
                        runCatching { Thread.sleep(100L) }
                        service = PrivilegedBridge.getDisplayService()
                        tries++
                    }

                    if (destroyed) return@execute

                    if (service != null) {
                        val id = runCatching {
                            service.createVirtualDisplay(
                                "HyperFloat_${target.packageName}",
                                vdWidth,
                                vdHeight,
                                vdDpi,
                                surface
                            )
                        }.getOrDefault(-1)

                        if (id >= 0) {
                            virtualDisplayId = id
                            frameRendered = false
                            surfaceUpdateCount = 0
                            runCatching {
                                service.launchOrMoveTaskToDisplay(
                                    target.packageName,
                                    target.activityName,
                                    target.taskId,
                                    id
                                )
                            }

                            // Verify whether a real task is on displayId (empty VirtualDisplay sends 1 blank frame!)
                            val hasTaskNow = runCatching {
                                service.runShellCommand("__HAS_TASK_ON_DISPLAY__:$id") == "1"
                            }.getOrDefault(false)
                            if (hasTaskNow) {
                                frameRendered = true
                                root.post {
                                    cancelWatchdogs()
                                    loadingOverlayRef?.visibility = View.GONE
                                }
                                return@execute
                            }

                            // Non-blocking watchdogs on main thread (never stall touch/resize on ipcExecutor!)
                            root.post {
                                if (destroyed || virtualDisplayId != id) return@post

                                // Watchdog #1 (900ms): verify via IActivityTaskManager; if no task on displayId, force-launch!
                                watchdogWakeRunnable?.let { root.removeCallbacks(it) }
                                val wakeRun = Runnable {
                                    if (!destroyed && virtualDisplayId == id) {
                                        ipcExecutor.execute {
                                            val svc = PrivilegedBridge.getDisplayService() ?: return@execute
                                            val alive = runCatching {
                                                svc.runShellCommand("__HAS_TASK_ON_DISPLAY__:$id") == "1"
                                            }.getOrDefault(false)
                                            if (alive) {
                                                frameRendered = true
                                                root.post {
                                                    cancelWatchdogs()
                                                    loadingOverlayRef?.visibility = View.GONE
                                                }
                                            } else {
                                                forceWakeAppOnDisplay(id)
                                            }
                                        }
                                    }
                                }
                                watchdogWakeRunnable = wakeRun
                                root.postDelayed(wakeRun, 900L)

                                // Watchdog #2 (2200ms): if still no real task on displayId, reveal 1-tap Reload button
                                scheduleRetryButtonWatchdog(id, statusText, retryBtn, delayMs = 2200L)
                            }
                            return@execute
                        }
                    }

                    root.post {
                        if (!destroyed) {
                            root.removeAllViews()
                            setupFallbackFreeformCard()
                        }
                    }
                }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                surfaceTextureRef = st
                st.setDefaultBufferSize(vdWidth, vdHeight)
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                // Keep SurfaceTexture & VirtualDisplay alive during Z-order bringToFront()!
                if (isZReordering && virtualDisplayId >= 0) {
                    return false
                }
                surfaceTextureRef = null
                releaseVirtualDisplay()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                // Ignore the 1st-2nd initial blank frames SurfaceFlinger pushes when VirtualDisplay attaches!
                surfaceUpdateCount++
                if (!frameRendered && surfaceUpdateCount >= 3) {
                    frameRendered = true
                    root.post {
                        cancelWatchdogs()
                        loadingOverlayRef?.visibility = View.GONE
                    }
                }
            }
        }

        // Forward touches mapped accurately to VirtualDisplay with deviceId=0 and SOURCE_TOUCHSCREEN
        var lastFocusPokeMs = 0L
        textureView.setOnTouchListener { v, event ->
            val id = virtualDisplayId
            val service = PrivilegedBridge.getDisplayService()
            if (id >= 0 && service != null && v.width > 0 && v.height > 0) {
                val scaleX = vdWidth.toFloat() / v.width.toFloat()
                val scaleY = vdHeight.toFloat() / v.height.toFloat()

                val pointerCount = event.pointerCount
                val props = Array(pointerCount) { idx ->
                    MotionEvent.PointerProperties().also {
                        event.getPointerProperties(idx, it)
                        it.toolType = MotionEvent.TOOL_TYPE_FINGER
                    }
                }
                val coords = Array(pointerCount) { idx ->
                    MotionEvent.PointerCoords().also {
                        event.getPointerCoords(idx, it)
                        it.x = (it.x * scaleX).coerceIn(0f, (vdWidth - 1).toFloat())
                        it.y = (it.y * scaleY).coerceIn(0f, (vdHeight - 1).toFloat())
                        it.pressure = if (it.pressure <= 0f) 1f else it.pressure
                        it.size = if (it.size <= 0f) 1f else it.size
                    }
                }

                // deviceId = 0 is critical on Android 13–16 so InputDispatcher doesn't bind event to Display 0!
                val mapped = MotionEvent.obtain(
                    event.downTime,
                    event.eventTime,
                    event.action,
                    pointerCount,
                    props,
                    coords,
                    event.metaState,
                    event.buttonState,
                    1f,
                    1f,
                    0,
                    0,
                    InputDevice.SOURCE_TOUCHSCREEN,
                    0
                )

                val shouldFocusDisplay = event.actionMasked == MotionEvent.ACTION_DOWN &&
                    (event.eventTime - lastFocusPokeMs > 1200L)
                if (shouldFocusDisplay) {
                    lastFocusPokeMs = event.eventTime
                }

                ipcExecutor.execute {
                    if (shouldFocusDisplay) {
                        runCatching { service.runShellCommand("__FOCUS_DISPLAY__:$id") }
                    }
                    runCatching { service.injectMotionEvent(id, mapped) }
                    mapped.recycle()
                }
                true
            } else {
                false
            }
        }

        root.addView(textureView)
        root.addView(
            loadingBox,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun scheduleRetryButtonWatchdog(
        displayId: Int,
        statusText: TextView,
        retryBtn: TextView,
        delayMs: Long = 1600L
    ) {
        watchdogRetryRunnable?.let { root.removeCallbacks(it) }
        val retryRun = Runnable {
            if (!frameRendered && !destroyed && virtualDisplayId == displayId) {
                statusText.text = "${target.displayName} belum merespons"
                retryBtn.visibility = View.VISIBLE
            }
        }
        watchdogRetryRunnable = retryRun
        root.postDelayed(retryRun, delayMs)
    }

    private fun cancelWatchdogs() {
        watchdogWakeRunnable?.let { root.removeCallbacks(it) }
        watchdogRetryRunnable?.let { root.removeCallbacks(it) }
        watchdogWakeRunnable = null
        watchdogRetryRunnable = null
    }

    private fun forceWakeAppOnDisplay(displayId: Int) {
        val svc = PrivilegedBridge.getDisplayService() ?: return
        runCatching {
            val comp = svc.runShellCommand(
                "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER ${target.packageName} | tail -n 1"
            ).trim()
            if (comp.contains("/")) {
                svc.runShellCommand(
                    "am start --display $displayId --windowingMode 1 -f 0x10000000 --activity-multiple-task -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $comp"
                )
            } else {
                svc.runShellCommand(
                    "am start --display $displayId --windowingMode 1 -f 0x10000000 --activity-multiple-task -a android.intent.action.MAIN -c android.intent.category.LAUNCHER ${target.packageName}"
                )
            }
        }
    }

    override fun onBeforeZReorder() {
        isZReordering = true
    }

    override fun onAfterZReorder() {
        isZReordering = false
    }

    private fun setupFallbackFreeformCard() {
        val bgColor = if (darkTheme) Color.parseColor("#181A20") else Color.parseColor("#F5F7FB")
        val textPrimary = if (darkTheme) Color.parseColor("#F4F6FA") else Color.parseColor("#1A1D24")
        val textSecondary = if (darkTheme) Color.parseColor("#9BA2B0") else Color.parseColor("#5C6472")

        root.setBackgroundColor(bgColor)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(context.dpInt(20f), context.dpInt(20f), context.dpInt(20f), context.dpInt(20f))
        }

        val iconDrawable = runCatching {
            context.packageManager.getApplicationIcon(target.packageName)
        }.getOrNull()

        if (iconDrawable != null) {
            col.addView(
                ImageView(context).apply {
                    setImageDrawable(iconDrawable)
                    layoutParams = LinearLayout.LayoutParams(context.dpInt(58f), context.dpInt(58f))
                }
            )
        }

        col.addView(
            TextView(context).apply {
                text = target.displayName
                textSize = 16f
                paint.isFakeBoldText = true
                setTextColor(textPrimary)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dpInt(12f) }
            }
        )

        col.addView(
            TextView(context).apply {
                text = "Izinkan Root (Prioritas #1) atau Shizuku untuk menjalankan ${target.displayName} secara langsung di jendela HyperOS ini."
                textSize = 12f
                setTextColor(textSecondary)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dpInt(8f); bottomMargin = context.dpInt(16f) }
            }
        )

        col.addView(
            createHyperButton(
                label = "Hubungkan Root (Prioritas #1)",
                bgColor = Color.parseColor("#0D84FF"),
                fgColor = Color.WHITE
            ) {
                PrivilegedBridge.requestRoot(context)
                Toast.makeText(
                    context,
                    "Meminta akses Root (Magisk / KernelSU / APatch)...",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )

        col.addView(
            createHyperButton(
                label = "Hubungkan Shizuku / Freeform",
                bgColor = if (darkTheme) Color.argb(38, 255, 255, 255) else Color.argb(22, 0, 0, 0),
                fgColor = textPrimary
            ) {
                PrivilegedBridge.requestShizuku()
                launchInNativeFreeform()
            }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = context.dpInt(8f)
            }
        )

        root.addView(
            col,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun createHyperButton(label: String, bgColor: Int, fgColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 13f
            paint.isFakeBoldText = true
            setTextColor(fgColor)
            gravity = Gravity.CENTER
            background = createGlassDrawable(bgColor, 0, 0, context.dp(14f))
            setPadding(context.dpInt(16f), context.dpInt(11f), context.dpInt(16f), context.dpInt(11f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("PrivateApi")
    private fun launchInNativeFreeform() {
        val intent = context.packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        } ?: return

        val dm = context.resources.displayMetrics
        val w = (dm.widthPixels * 0.76f).toInt()
        val h = (dm.heightPixels * 0.56f).toInt()
        val left = (dm.widthPixels - w) / 2
        val top = (dm.heightPixels - h) / 3
        val bounds = Rect(left, top, left + w, top + h)

        val options = ActivityOptions.makeBasic().apply {
            setLaunchBounds(bounds)
            runCatching {
                val method = ActivityOptions::class.java.getMethod(
                    "setLaunchWindowingMode",
                    Int::class.javaPrimitiveType
                )
                method.invoke(this, 5)
            }
        }
        runCatching {
            context.startActivity(intent, options.toBundle())
        }.onFailure {
            runCatching { context.startActivity(intent) }
        }
    }

    override fun onResizeStarted() {
        isActivelyResizing = true
    }

    override fun onResized(widthPx: Int, heightPx: Int) {
        isActivelyResizing = false
        if (currentMode != WindowMode.FLOATING) return
        val id = virtualDisplayId
        val minHeightPx = if (landscapeMode) 110 else 220
        if (id >= 0 && widthPx > 180 && heightPx > minHeightPx) {
            val contentH = (heightPx - context.dpInt(44f)).coerceAtLeast(minHeightPx)
            val (newW, newH) = computeVirtualResolution(widthPx, contentH)
            if (abs(newW - vdWidth) >= 48 || abs(newH - vdHeight) >= 48) {
                vdWidth = newW
                vdHeight = newH
                surfaceTextureRef?.setDefaultBufferSize(vdWidth, vdHeight)
                ipcExecutor.execute {
                    runCatching {
                        PrivilegedBridge.getDisplayService()?.resizeVirtualDisplay(id, newW, newH, vdDpi)
                    }
                }
            }
        }
    }

    override fun onOrientationChanged(landscape: Boolean) {
        if (landscapeMode == landscape) return
        landscapeMode = landscape
        vdWidth = if (landscape) 1920 else 1080
        vdHeight = if (landscape) 1080 else 1920
        surfaceTextureRef?.setDefaultBufferSize(vdWidth, vdHeight)
        val id = virtualDisplayId
        if (id >= 0 && !destroyed) {
            val targetW = vdWidth
            val targetH = vdHeight
            ipcExecutor.execute {
                runCatching {
                    PrivilegedBridge.getDisplayService()?.resizeVirtualDisplay(id, targetW, targetH, vdDpi)
                }
            }
        }
    }

    override fun onDpiChanged(dpi: Int) {
        val clamped = dpi.coerceIn(260, 460)
        if (clamped == vdDpi) return
        vdDpi = clamped
        val id = virtualDisplayId
        if (id >= 0 && !destroyed) {
            ipcExecutor.execute {
                runCatching {
                    PrivilegedBridge.getDisplayService()?.resizeVirtualDisplay(id, vdWidth, vdHeight, vdDpi)
                }
            }
        }
    }

    override fun onModeChanged(mode: WindowMode) {
        currentMode = mode
        surfaceTextureRef?.setDefaultBufferSize(vdWidth, vdHeight)
    }

    override fun onBackPressed() {
        val id = virtualDisplayId
        if (id >= 0) {
            ipcExecutor.execute {
                runCatching {
                    PrivilegedBridge.getDisplayService()?.injectKeyEvent(id, KeyEvent.KEYCODE_BACK)
                }
            }
        }
    }

    override fun onMaximizeRequested(): Boolean {
        val id = virtualDisplayId
        val service = PrivilegedBridge.getDisplayService()
        if (id >= 0 && service != null) {
            ipcExecutor.execute {
                runCatching {
                    service.moveAppToDefaultDisplay(target.packageName, target.activityName)
                }
            }
            return true
        }
        val intent = context.packageManager.getLaunchIntentForPackage(target.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent != null) {
            runCatching { context.startActivity(intent) }
            return true
        }
        return false
    }

    override fun onDestroy() {
        destroyed = true
        isZReordering = false
        cancelWatchdogs()
        releaseVirtualDisplay()
        ipcExecutor.shutdown()
    }

    private fun releaseVirtualDisplay() {
        val id = virtualDisplayId
        virtualDisplayId = -1
        if (id >= 0) {
            if (!ipcExecutor.isShutdown) {
                runCatching {
                    ipcExecutor.execute {
                        runCatching { PrivilegedBridge.getDisplayService()?.releaseVirtualDisplay(id) }
                    }
                }
            } else {
                Thread {
                    runCatching { PrivilegedBridge.getDisplayService()?.releaseVirtualDisplay(id) }
                }.start()
            }
        }
        renderSurface?.release()
        renderSurface = null
    }
}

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
    private val darkTheme: Boolean
) : HyperFloatingWindow.WindowContentHost {

    private val root = FrameLayout(context)
    private val ipcExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var virtualDisplayId: Int = -1
    private var renderSurface: Surface? = null
    private var surfaceTextureRef: SurfaceTexture? = null
    private var currentMode: WindowMode = WindowMode.FLOATING
    private var isActivelyResizing: Boolean = false

    // Full logical phone resolution (never shrunk to tiny mini-window px!)
    @Volatile
    private var vdWidth = 720
    @Volatile
    private var vdHeight = 1280
    private val vdDpi = 320

    override val view: View get() = root
    override val supportsBackKey: Boolean get() = virtualDisplayId >= 0

    init {
        root.setBackgroundColor(if (darkTheme) Color.parseColor("#14161D") else Color.parseColor("#F4F6FA"))
        val state = PrivilegedBridge.state.value
        val bindingInProgress = state.rootStatus == com.hyperfloat.app.root.RootStatus.CHECKING ||
            state.rootStatus == com.hyperfloat.app.root.RootStatus.BINDING ||
            state.shizukuStatus == com.hyperfloat.app.shizuku.ShizukuStatus.BINDING

        if (PrivilegedBridge.isReady() || bindingInProgress) {
            setupVirtualDisplayTexture()
        } else {
            setupFallbackFreeformCard()
        }
    }

    private fun computeVirtualResolution(viewW: Int, viewH: Int): Pair<Int, Int> {
        val safeW = viewW.coerceAtLeast(100)
        val safeH = viewH.coerceAtLeast(100)
        // Always keep VirtualDisplay strictly portrait (width < height) so portrait apps never rotate 90° sideways
        val targetW = 720
        val aspect = (safeH.toFloat() / safeW.toFloat()).coerceIn(1.45f, 2.15f)
        val targetH = (((targetW * aspect).roundToInt() / 2) * 2).coerceIn(1044, 1548)
        return targetW to targetH
    }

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

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                surfaceTextureRef = st
                val (w, h) = computeVirtualResolution(width, height)
                vdWidth = w
                vdHeight = h
                st.setDefaultBufferSize(vdWidth, vdHeight)

                val surface = Surface(st)
                renderSurface = surface

                ipcExecutor.execute {
                    // Wait briefly if RootService / Shizuku is still finishing its cold bind
                    var service = PrivilegedBridge.getDisplayService()
                    var tries = 0
                    while (service == null && tries < 25) {
                        runCatching { Thread.sleep(100L) }
                        service = PrivilegedBridge.getDisplayService()
                        tries++
                    }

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
                            runCatching {
                                service.launchOrMoveTaskToDisplay(
                                    target.packageName,
                                    target.activityName,
                                    target.taskId,
                                    id
                                )
                            }
                            return@execute
                        }
                    }

                    root.post {
                        root.removeAllViews()
                        setupFallbackFreeformCard()
                    }
                }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                surfaceTextureRef = st
                // Keep exact buffer size so GPU bilinear scaling is instant (0ms delay!) during drag & mini mode.
                st.setDefaultBufferSize(vdWidth, vdHeight)
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                surfaceTextureRef = null
                releaseVirtualDisplay()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }

        // Forward touches mapped accurately to VirtualDisplay with deviceId=0 and SOURCE_TOUCHSCREEN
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

                ipcExecutor.execute {
                    runCatching { service.injectMotionEvent(id, mapped) }
                    mapped.recycle()
                }
                true
            } else {
                false
            }
        }

        root.addView(textureView)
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
        if (id >= 0 && widthPx > 220 && heightPx > 220) {
            val contentH = (heightPx - context.dpInt(44f)).coerceAtLeast(220)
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
        releaseVirtualDisplay()
        ipcExecutor.shutdown()
    }

    private fun releaseVirtualDisplay() {
        val id = virtualDisplayId
        virtualDisplayId = -1
        if (id >= 0) {
            ipcExecutor.execute {
                runCatching { PrivilegedBridge.getDisplayService()?.releaseVirtualDisplay(id) }
            }
        }
        renderSurface?.release()
        renderSurface = null
    }
}

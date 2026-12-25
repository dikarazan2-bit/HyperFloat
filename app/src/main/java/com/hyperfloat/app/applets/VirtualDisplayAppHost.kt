package com.hyperfloat.app.applets

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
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
import com.hyperfloat.app.shizuku.ShizukuBridge

/**
 * Hosts ANY installed third-party Android app inside the HyperOS Floating Window!
 *
 * - When Shizuku VirtualDisplay is connected: renders the real live app onto a TextureView
 *   with full multi-touch & Back key injection + dynamic VirtualDisplay resizing!
 * - When Shizuku is not active yet: displays a clean HyperOS App Card with 1-tap
 *   Android Native Freeform launcher + Shizuku quick-connect trigger.
 */
@SuppressLint("ClickableViewAccessibility")
class VirtualDisplayAppHost(
    private val context: Context,
    private val target: LaunchTarget.InstalledApp,
    private val darkTheme: Boolean
) : HyperFloatingWindow.WindowContentHost {

    private val root = FrameLayout(context)
    private var virtualDisplayId: Int = -1
    private var renderSurface: Surface? = null
    private var vdWidth = 720
    private var vdHeight = 1280
    private var vdDpi = 320

    override val view: View get() = root
    override val supportsBackKey: Boolean get() = virtualDisplayId >= 0

    init {
        if (ShizukuBridge.isReady()) {
            setupVirtualDisplayTexture()
        } else {
            setupFallbackFreeformCard()
        }
    }

    private fun setupVirtualDisplayTexture() {
        val textureView = TextureView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isOpaque = true
        }

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                vdWidth = width.coerceAtLeast(360)
                vdHeight = height.coerceAtLeast(480)
                vdDpi = (context.resources.displayMetrics.densityDpi * 0.72f).toInt().coerceIn(200, 360)
                st.setDefaultBufferSize(vdWidth, vdHeight)

                val surface = Surface(st)
                renderSurface = surface

                val service = ShizukuBridge.displayService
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
                            service.launchAppOnDisplay(target.packageName, target.activityName, id)
                        }
                    } else {
                        root.removeAllViews()
                        setupFallbackFreeformCard()
                    }
                }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                if (virtualDisplayId >= 0 && width > 120 && height > 120) {
                    vdWidth = width
                    vdHeight = height
                    st.setDefaultBufferSize(vdWidth, vdHeight)
                    runCatching {
                        ShizukuBridge.displayService?.resizeVirtualDisplay(virtualDisplayId, vdWidth, vdHeight, vdDpi)
                    }
                }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                releaseVirtualDisplay()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }

        // Forward touches scaled accurately to the VirtualDisplay coordinate space
        textureView.setOnTouchListener { v, event ->
            val id = virtualDisplayId
            val service = ShizukuBridge.displayService
            if (id >= 0 && service != null && v.width > 0 && v.height > 0) {
                val scaleX = vdWidth.toFloat() / v.width.toFloat()
                val scaleY = vdHeight.toFloat() / v.height.toFloat()

                val pointerCount = event.pointerCount
                val props = Array(pointerCount) { idx ->
                    MotionEvent.PointerProperties().also { event.getPointerProperties(idx, it) }
                }
                val coords = Array(pointerCount) { idx ->
                    MotionEvent.PointerCoords().also {
                        event.getPointerCoords(idx, it)
                        it.x *= scaleX
                        it.y *= scaleY
                    }
                }

                val mapped = MotionEvent.obtain(
                    event.downTime,
                    event.eventTime,
                    event.action,
                    pointerCount,
                    props,
                    coords,
                    event.metaState,
                    event.buttonState,
                    event.xPrecision,
                    event.yPrecision,
                    event.deviceId,
                    event.edgeFlags,
                    event.source,
                    event.flags
                )
                runCatching { service.injectMotionEvent(id, mapped) }
                mapped.recycle()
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
                text = "Aktifkan Shizuku untuk menjalankan ${target.displayName} secara langsung di dalam jendela HyperOS ini (VirtualDisplay), atau luncurkan via Freeform Android."
                textSize = 12f
                setTextColor(textSecondary)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dpInt(8f); bottomMargin = context.dpInt(16f) }
            }
        )

        // Button 1: Launch in Android Native Freeform
        col.addView(
            createHyperButton(
                label = "Buka di Freeform Android",
                bgColor = Color.parseColor("#0D84FF"),
                fgColor = Color.WHITE
            ) {
                launchInNativeFreeform()
            }
        )

        // Button 2: Request Shizuku Permission
        col.addView(
            createHyperButton(
                label = "Hubungkan Shizuku",
                bgColor = if (darkTheme) Color.argb(38, 255, 255, 255) else Color.argb(22, 0, 0, 0),
                fgColor = textPrimary
            ) {
                ShizukuBridge.requestPermission()
                Toast.makeText(
                    context,
                    "Buka aplikasi Shizuku lalu izinkan HyperFloat untuk mode VirtualDisplay penuh.",
                    Toast.LENGTH_SHORT
                ).show()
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
            // Reflectively request WINDOWING_MODE_FREEFORM (5)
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

    override fun onResized(widthPx: Int, heightPx: Int) {
        if (virtualDisplayId >= 0 && widthPx > 140 && heightPx > 160) {
            vdWidth = widthPx
            vdHeight = (heightPx - context.dpInt(50f)).coerceAtLeast(160)
            runCatching {
                ShizukuBridge.displayService?.resizeVirtualDisplay(virtualDisplayId, vdWidth, vdHeight, vdDpi)
            }
        }
    }

    override fun onModeChanged(mode: WindowMode) = Unit

    override fun onBackPressed() {
        if (virtualDisplayId >= 0) {
            runCatching {
                ShizukuBridge.displayService?.injectKeyEvent(virtualDisplayId, KeyEvent.KEYCODE_BACK)
            }
        }
    }

    override fun onMaximizeRequested(): Boolean {
        val service = ShizukuBridge.displayService
        if (virtualDisplayId >= 0 && service != null) {
            runCatching {
                service.moveAppToDefaultDisplay(target.packageName, target.activityName)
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
    }

    private fun releaseVirtualDisplay() {
        val id = virtualDisplayId
        virtualDisplayId = -1
        if (id >= 0) {
            runCatching { ShizukuBridge.displayService?.releaseVirtualDisplay(id) }
        }
        renderSurface?.release()
        renderSurface = null
    }
}

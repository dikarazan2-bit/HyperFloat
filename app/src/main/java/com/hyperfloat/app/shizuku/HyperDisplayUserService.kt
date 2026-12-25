package com.hyperfloat.app.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Build
import android.os.SystemClock
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.Keep
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs inside Shizuku's privileged shell/ADB process (UID 2000).
 * Creates trusted VirtualDisplays and injects touch/key input directly into
 * third-party apps rendered inside HyperOS floating windows.
 */
@Keep
class HyperDisplayUserService : IHyperDisplayService.Stub {

    private val displays = ConcurrentHashMap<Int, VirtualDisplay>()
    private var serviceContext: Context? = null

    @Keep
    constructor() {
        initHiddenApi()
    }

    @Keep
    constructor(context: Context) {
        this.serviceContext = context
        initHiddenApi()
    }

    private fun initHiddenApi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
        }
    }

    @SuppressLint("PrivateApi")
    private fun obtainContext(): Context? {
        serviceContext?.let { return it }
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val currentAt = atClass.getMethod("currentActivityThread").invoke(null)
                ?: atClass.getMethod("systemMain").invoke(null)
            atClass.getMethod("getSystemContext").invoke(currentAt) as? Context
        }.getOrNull().also { serviceContext = it }
    }

    override fun destroy() {
        displays.values.forEach { vd -> runCatching { vd.release() } }
        displays.clear()
        kotlin.system.exitProcess(0)
    }

    override fun createVirtualDisplay(
        name: String,
        width: Int,
        height: Int,
        dpi: Int,
        surface: Surface?
    ): Int {
        if (surface == null || width <= 0 || height <= 0) return -1
        val ctx = obtainContext() ?: return -1
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return -1

        // Combine standard public/own-content flags with Android's trusted + touch flags
        val flagTrusted = 1 shl 10 // DisplayManager.VIRTUAL_DISPLAY_FLAG_TRUSTED
        val flagSupportsTouch = 1 shl 6 // DisplayManager.VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
        val flagDestroyOnRemoval = 1 shl 8
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            flagTrusted or
            flagSupportsTouch or
            flagDestroyOnRemoval

        val vd = runCatching {
            dm.createVirtualDisplay(name, width, height, dpi.coerceIn(120, 640), surface, flags)
        }.getOrElse {
            // Fallback without trusted flag on restricted builds
            runCatching {
                dm.createVirtualDisplay(
                    name,
                    width,
                    height,
                    dpi.coerceIn(120, 640),
                    surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                )
            }.getOrNull()
        } ?: return -1

        val displayId = vd.display.displayId
        displays[displayId] = vd
        return displayId
    }

    override fun resizeVirtualDisplay(displayId: Int, width: Int, height: Int, dpi: Int) {
        val vd = displays[displayId] ?: return
        runCatching {
            vd.resize(width.coerceAtLeast(160), height.coerceAtLeast(160), dpi.coerceIn(120, 640))
        }
    }

    override fun releaseVirtualDisplay(displayId: Int) {
        val vd = displays.remove(displayId) ?: return
        runCatching { vd.release() }
    }

    override fun launchAppOnDisplay(packageName: String, activityName: String?, displayId: Int): Boolean {
        if (displayId < 0) return false
        return runCatching {
            val cmd = if (!activityName.isNullOrBlank()) {
                arrayOf(
                    "am", "start",
                    "--display", displayId.toString(),
                    "-a", "android.intent.action.MAIN",
                    "-c", "android.intent.category.LAUNCHER",
                    "-n", "$packageName/$activityName",
                    "--windowingMode", "1"
                )
            } else {
                arrayOf(
                    "cmd", "activity", "start-activity",
                    "--display", displayId.toString(),
                    "-a", "android.intent.action.MAIN",
                    "-c", "android.intent.category.LAUNCHER",
                    packageName
                )
            }
            val proc = Runtime.getRuntime().exec(cmd)
            proc.waitFor() == 0
        }.getOrDefault(false)
    }

    override fun moveAppToDefaultDisplay(packageName: String, activityName: String?): Boolean {
        return runCatching {
            val cmd = if (!activityName.isNullOrBlank()) {
                arrayOf(
                    "am", "start",
                    "--display", "0",
                    "-n", "$packageName/$activityName",
                    "--windowingMode", "1"
                )
            } else {
                arrayOf("monkey", "-p", packageName, "-c", "android.intent.category.LAUNCHER", "1")
            }
            val proc = Runtime.getRuntime().exec(cmd)
            proc.waitFor() == 0
        }.getOrDefault(false)
    }

    @SuppressLint("PrivateApi")
    override fun injectMotionEvent(displayId: Int, event: MotionEvent?) {
        if (event == null || displayId < 0) return
        runCatching {
            val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            setDisplayId.invoke(event, displayId)
            injectInputEvent(event)
        }
    }

    @SuppressLint("PrivateApi")
    override fun injectKeyEvent(displayId: Int, keyCode: Int) {
        if (displayId < 0) return
        runCatching {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
            val up = KeyEvent(now, now + 15, KeyEvent.ACTION_UP, keyCode, 0)
            val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            setDisplayId.invoke(down, displayId)
            setDisplayId.invoke(up, displayId)
            injectInputEvent(down)
            injectInputEvent(up)
        }
    }

    @SuppressLint("PrivateApi")
    private fun injectInputEvent(event: InputEvent) {
        val imClass = InputManager::class.java
        val instance = imClass.getMethod("getInstance").invoke(null) ?: return
        val injectMethod = imClass.getMethod(
            "injectInputEvent",
            InputEvent::class.java,
            Int::class.javaPrimitiveType
        )
        // INJECT_INPUT_EVENT_MODE_ASYNC = 0
        injectMethod.invoke(instance, event, 0)
    }
}

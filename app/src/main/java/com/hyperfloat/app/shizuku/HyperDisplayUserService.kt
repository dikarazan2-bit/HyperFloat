package com.hyperfloat.app.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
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
 * third-party apps rendered inside HyperOS floating windows across Android 10–16.
 */
@Keep
class HyperDisplayUserService : IHyperDisplayService.Stub {

    private val displays = ConcurrentHashMap<Int, VirtualDisplay>()
    private var serviceContext: Context? = null
    private var exitProcessOnDestroy: Boolean = true

    @Volatile
    private var cachedInjectorTarget: Any? = null

    @Volatile
    private var cachedInjectMethod: java.lang.reflect.Method? = null

    @Keep
    constructor() {
        initHiddenApi()
    }

    @Keep
    constructor(context: Context) {
        this.serviceContext = context
        initHiddenApi()
    }

    @Keep
    constructor(context: Context, exitProcessOnDestroy: Boolean) {
        this.serviceContext = context
        this.exitProcessOnDestroy = exitProcessOnDestroy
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

    fun releaseAll() {
        displays.values.forEach { vd -> runCatching { vd.release() } }
        displays.clear()
    }

    override fun destroy() {
        releaseAll()
        if (exitProcessOnDestroy) {
            kotlin.system.exitProcess(0)
        }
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

        val flagSupportsTouch = 1 shl 6 // VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
        val flagDestroyOnRemoval = 1 shl 8 // VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
        val flagTrusted = 1 shl 10 // VIRTUAL_DISPLAY_FLAG_TRUSTED
        val flagOwnDisplayGroup = 1 shl 11 // VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP
        val flagAlwaysUnlocked = 1 shl 12 // VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED
        val flagOwnFocus = 1 shl 14 // VIRTUAL_DISPLAY_FLAG_OWN_FOCUS (Android 14–16)

        // Intentionally OMIT VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS (hides status/nav bar)
        // and OMIT VIRTUAL_DISPLAY_FLAG_ROTATES_WITH_CONTENT (prevents 90-deg sideways rotation on resize).
        val fullFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            flagSupportsTouch or
            flagDestroyOnRemoval or
            flagTrusted or
            flagOwnDisplayGroup or
            flagAlwaysUnlocked or
            flagOwnFocus

        val mediumFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            flagSupportsTouch or
            flagDestroyOnRemoval or
            flagTrusted

        val basicFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

        val safeDpi = dpi.coerceIn(160, 480)
        val vd = runCatching { dm.createVirtualDisplay(name, width, height, safeDpi, surface, fullFlags) }
            .recoverCatching { dm.createVirtualDisplay(name, width, height, safeDpi, surface, mediumFlags) }
            .recoverCatching { dm.createVirtualDisplay(name, width, height, safeDpi, surface, basicFlags) }
            .getOrNull() ?: return -1

        val displayId = vd.display.displayId
        displays[displayId] = vd
        return displayId
    }

    override fun resizeVirtualDisplay(displayId: Int, width: Int, height: Int, dpi: Int) {
        val vd = displays[displayId] ?: return
        runCatching {
            vd.resize(width.coerceAtLeast(360), height.coerceAtLeast(360), dpi.coerceIn(160, 480))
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
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            setDisplayId.invoke(event, displayId)
            injectInputEvent(event)
        }.onFailure {
            Log.e(TAG, "injectMotionEvent failed on display=$displayId", it)
        }
    }

    @SuppressLint("PrivateApi")
    override fun injectKeyEvent(displayId: Int, keyCode: Int) {
        if (displayId < 0) return
        runCatching {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            val up = KeyEvent(now, now + 15, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            setDisplayId.invoke(down, displayId)
            setDisplayId.invoke(up, displayId)
            injectInputEvent(down)
            injectInputEvent(up)
        }.onFailure {
            Log.e(TAG, "injectKeyEvent failed on display=$displayId", it)
        }
    }

    /**
     * Resolves input injection across Android 10–16:
     * 1. Android 14–16: android.hardware.input.InputManagerGlobal.getInstance().injectInputEvent(ev, 0)
     * 2. Universal Binder fallback: IInputManager.Stub.asInterface(ServiceManager.getService("input")).injectInputEvent(ev, 0)
     * 3. Android 10–13: android.hardware.input.InputManager.getInstance().injectInputEvent(ev, 0)
     */
    @SuppressLint("PrivateApi")
    private fun injectInputEvent(event: InputEvent) {
        val target = cachedInjectorTarget
        val method = cachedInjectMethod
        if (target != null && method != null) {
            method.invoke(target, event, 0)
            return
        }

        // Strategy 1: InputManagerGlobal (Android 14 / 15 / 16)
        runCatching {
            val imgClass = Class.forName("android.hardware.input.InputManagerGlobal")
            val instance = imgClass.getMethod("getInstance").invoke(null)
            if (instance != null) {
                val m = imgClass.getMethod(
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
                cachedInjectorTarget = instance
                cachedInjectMethod = m
                m.invoke(instance, event, 0)
                return
            }
        }

        // Strategy 2: Direct IInputManager binder via ServiceManager
        runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, "input") as? IBinder
            if (binder != null) {
                val stubClass = Class.forName("android.hardware.input.IInputManager\$Stub")
                val iim = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                if (iim != null) {
                    val m = iim.javaClass.getMethod(
                        "injectInputEvent",
                        InputEvent::class.java,
                        Int::class.javaPrimitiveType
                    )
                    cachedInjectorTarget = iim
                    cachedInjectMethod = m
                    m.invoke(iim, event, 0)
                    return
                }
            }
        }

        // Strategy 3: Legacy InputManager.getInstance() (Android 10–13)
        val imClass = InputManager::class.java
        val instance = imClass.getMethod("getInstance").invoke(null) ?: return
        val m = imClass.getMethod(
            "injectInputEvent",
            InputEvent::class.java,
            Int::class.javaPrimitiveType
        )
        cachedInjectorTarget = instance
        cachedInjectMethod = m
        m.invoke(instance, event, 0)
    }

    override fun runShellCommand(command: String?): String {
        if (command.isNullOrBlank()) return ""
        return runCatching {
            val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            out.trim()
        }.getOrDefault("")
    }

    override fun getTopPackageName(): String {
        // Fast, reliable foreground package lookup across Android 10–16
        return runCatching {
            val cmd = "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -n 2"
            val out = runShellCommand(cmd)
            val match = Regex("([a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+)/").find(out)
            match?.groupValues?.getOrNull(1) ?: run {
                val winOut = runShellCommand("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -n 2")
                Regex("([a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+)/").find(winOut)?.groupValues?.getOrNull(1) ?: ""
            }
        }.getOrDefault("")
    }

    @SuppressLint("PrivateApi")
    override fun injectTouchAction(displayId: Int, action: Int, x: Float, y: Float, downTime: Long) {
        runCatching {
            val now = SystemClock.uptimeMillis()
            val dt = if (downTime > 0L) downTime else now
            val props = arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            })
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
            })
            val ev = MotionEvent.obtain(
                dt, now, action, 1, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
            )
            if (displayId > 0) {
                val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
                setDisplayId.invoke(ev, displayId)
            }
            injectInputEvent(ev)
            ev.recycle()
        }.onFailure {
            Log.e(TAG, "injectTouchAction failed", it)
        }
    }

    companion object {
        private const val TAG = "HyperDisplayUserService"
    }
}

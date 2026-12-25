package com.hyperfloat.app.shizuku

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.Keep
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs inside Shizuku (UID 2000) or libsu RootService (UID 0).
 *
 * Key Android 14–16 stability guarantees:
 * - Always resolves ActivityThread.getSystemContext() ("android") so UID 0 & UID 2000 pass AppOps checkPackage().
 * - Uses fast IActivityTaskManager.getTasks(1) (0.2ms, zero fork/exec) for getTopPackageName().
 * - Moves existing Recents tasks via IActivityTaskManager.moveRootTaskToDisplay() with multi-strategy am start fallback.
 * - Uses InputManagerGlobal -> IInputManager -> InputManager for Android 10–16 touch injection.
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

    @Volatile
    private var cachedAtmService: Any? = null

    @Keep
    constructor() {
        initHiddenApi()
    }

    @Keep
    constructor(context: Context) {
        this.serviceContext = null // Always prefer systemContext ("android") for DisplayManager UID check
        initHiddenApi()
    }

    @Keep
    constructor(context: Context?, exitProcessOnDestroy: Boolean) {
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
    private fun obtainSystemContext(): Context? {
        serviceContext?.let {
            if (it.packageName == "android") return it
        }
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val currentAt = atClass.getMethod("currentActivityThread").invoke(null)
                ?: atClass.getMethod("systemMain").invoke(null)
            val sysCtx = atClass.getMethod("getSystemContext").invoke(currentAt) as? Context
            sysCtx
        }.getOrNull()?.also { serviceContext = it } ?: serviceContext
    }

    @SuppressLint("PrivateApi")
    private fun obtainActivityTaskManager(): Any? {
        cachedAtmService?.let { return it }
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, "activity_task") as? IBinder
                ?: return null
            val stubClass = Class.forName("android.app.IActivityTaskManager\$Stub")
            stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        }.getOrNull()?.also { cachedAtmService = it }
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
        val ctx = obtainSystemContext() ?: return -1
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return -1

        val flagSecure = 1 shl 2 // VIRTUAL_DISPLAY_FLAG_SECURE (prevents black frames on FLAG_SECURE windows)
        val flagSupportsTouch = 1 shl 6 // VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
        val flagDestroyOnRemoval = 1 shl 8 // VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
        val flagTrusted = 1 shl 10 // VIRTUAL_DISPLAY_FLAG_TRUSTED
        val flagAlwaysUnlocked = 1 shl 12 // VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED
        val flagOwnFocus = 1 shl 14 // VIRTUAL_DISPLAY_FLAG_OWN_FOCUS (Android 14–16)

        // NOTE: Intentionally omit VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP (1 << 11) because
        // creating an independent display group outside VirtualDeviceManager can leave its
        // DisplayPowerController asleep (0 rendered frames) after 1–2 create/release cycles!
        val fullFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            flagSecure or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            flagSupportsTouch or
            flagDestroyOnRemoval or
            flagTrusted or
            flagAlwaysUnlocked or
            flagOwnFocus

        val mediumFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            flagSecure or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            flagSupportsTouch or
            flagDestroyOnRemoval or
            flagTrusted

        val basicFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

        val safeDpi = dpi.coerceIn(160, 480)
        val vd = runCatching { dm.createVirtualDisplay(name, width, height, safeDpi, surface, fullFlags) }
            .onFailure { Log.w(TAG, "createVirtualDisplay(fullFlags) failed: ${it.message}") }
            .recoverCatching { dm.createVirtualDisplay(name, width, height, safeDpi, surface, mediumFlags) }
            .onFailure { Log.w(TAG, "createVirtualDisplay(mediumFlags) failed: ${it.message}") }
            .recoverCatching { dm.createVirtualDisplay(name, width, height, safeDpi, surface, basicFlags) }
            .onFailure { Log.e(TAG, "createVirtualDisplay(basicFlags) failed", it) }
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
        return launchOrMoveTaskToDisplay(packageName, activityName, -1, displayId)
    }

    @SuppressLint("PrivateApi")
    override fun launchOrMoveTaskToDisplay(
        packageName: String,
        activityName: String?,
        taskId: Int,
        displayId: Int
    ): Boolean {
        if (displayId < 0) return false

        // Wait briefly so WindowManagerService finishes attaching the new DisplayContent & SurfaceControl
        // (and when launched from Launcher3 Recents, finishes releasing its Recents transition lock).
        runCatching { Thread.sleep(if (taskId > 0) 240L else 160L) }

        if (taskId > 0) {
            val moved = tryMoveTaskToDisplay(taskId, displayId)
            val resumedFromRecents = tryStartTaskFromRecents(taskId, displayId)
            if (moved || resumedFromRecents) {
                if (!resumedFromRecents) {
                    // moveRootTaskToDisplay moved a stopped Recents task without resuming it; wake it now.
                    runCatching { Thread.sleep(80L) }
                    wakePackageOnDisplay(packageName, activityName, displayId, multipleTask = false)
                }
                return true
            }
        }

        // Standard launch (from Smart Sidebar, Control Center, or if Recents move failed)
        if (wakePackageOnDisplay(packageName, activityName, displayId, multipleTask = false)) {
            return true
        }

        // Final fallback: force a fresh task instance directly on displayId
        return wakePackageOnDisplay(packageName, null, displayId, multipleTask = true)
    }

    @SuppressLint("PrivateApi")
    private fun buildDisplayOptionsBundle(displayId: Int): Bundle {
        val options = ActivityOptions.makeBasic()
        options.setLaunchDisplayId(displayId)
        runCatching {
            ActivityOptions::class.java
                .getMethod("setCallerDisplayId", Int::class.javaPrimitiveType)
                .invoke(options, displayId)
        }
        runCatching {
            ActivityOptions::class.java
                .getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                .invoke(options, 1) // WINDOWING_MODE_FULLSCREEN inside the VirtualDisplay
        }
        return options.toBundle()
    }

    @SuppressLint("PrivateApi")
    private fun tryStartTaskFromRecents(taskId: Int, displayId: Int): Boolean {
        return runCatching {
            val atm = obtainActivityTaskManager() ?: return false
            val bundle = buildDisplayOptionsBundle(displayId)
            val m = atm.javaClass.getMethod(
                "startActivityFromRecents",
                Int::class.javaPrimitiveType,
                Bundle::class.java
            )
            val result = (m.invoke(atm, taskId, bundle) as? Int) ?: -1
            // ActivityManager.START_SUCCESS == 0, START_TASK_TO_FRONT == 2, START_DELIVERED_TO_TOP == 3
            result >= 0
        }.getOrElse {
            Log.w(TAG, "startActivityFromRecents($taskId -> $displayId) failed: ${it.message}")
            false
        }
    }

    @SuppressLint("PrivateApi")
    private fun resolveLauncherComponent(packageName: String): ComponentName? {
        obtainSystemContext()?.let { ctx ->
            val resolved = runCatching {
                ctx.packageManager.getLaunchIntentForPackage(packageName)?.component
            }.getOrNull()
            if (resolved != null) return resolved
        }
        val brief = runShellCommand(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $packageName | tail -n 1"
        )
        if (brief.contains("/")) {
            return ComponentName.unflattenFromString(brief.trim())
        }
        return null
    }

    @SuppressLint("PrivateApi")
    private fun tryStartActivityDirect(
        component: ComponentName,
        displayId: Int,
        multipleTask: Boolean
    ): Boolean {
        val ctx = obtainSystemContext() ?: return false
        return runCatching {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setComponent(component)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (multipleTask) {
                    addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                }
            }
            val bundle = buildDisplayOptionsBundle(displayId)
            val userHandle = runCatching {
                UserHandle::class.java.getMethod("of", Int::class.javaPrimitiveType).invoke(null, 0) as UserHandle
            }.getOrElse { android.os.Process.myUserHandle() }

            val startAsUser = Context::class.java.getMethod(
                "startActivityAsUser",
                Intent::class.java,
                Bundle::class.java,
                UserHandle::class.java
            )
            startAsUser.invoke(ctx, intent, bundle, userHandle)
            true
        }.getOrElse {
            Log.w(TAG, "startActivityAsUser($component -> $displayId) failed: ${it.message}")
            false
        }
    }

    private fun wakePackageOnDisplay(
        packageName: String,
        activityName: String?,
        displayId: Int,
        multipleTask: Boolean
    ): Boolean {
        val launcherComp = resolveLauncherComponent(packageName)

        // Prefer the resolved MAIN/LAUNCHER component unless an explicit non-blank activity was requested
        // (and on multipleTask force-wake, ALWAYS use the clean MAIN/LAUNCHER entry point).
        val primaryComp = when {
            !activityName.isNullOrBlank() && !multipleTask -> ComponentName(packageName, activityName)
            launcherComp != null -> launcherComp
            else -> null
        }

        // Fast path (~2ms): direct in-process startActivityAsUser with launchDisplayId + callerDisplayId
        if (primaryComp != null && tryStartActivityDirect(primaryComp, displayId, multipleTask)) {
            return true
        }
        if (launcherComp != null && launcherComp != primaryComp &&
            tryStartActivityDirect(launcherComp, displayId, multipleTask)
        ) {
            return true
        }

        // Shell fallback via am start (works across UID 2000 Shizuku / restricted contexts)
        val primaryStr = primaryComp?.flattenToShortString()
        val launcherStr = launcherComp?.flattenToShortString()

        if (primaryStr != null) {
            val args = mutableListOf(
                "am", "start",
                "--display", displayId.toString(),
                "--windowingMode", "1",
                "--activity-new-task"
            )
            if (multipleTask) args.add("--activity-multiple-task")
            args.add("-n")
            args.add(primaryStr)
            if (execAndCheck(args.toTypedArray())) return true
        }

        if (launcherStr != null && launcherStr != primaryStr) {
            val args = mutableListOf(
                "am", "start",
                "--display", displayId.toString(),
                "--windowingMode", "1",
                "--activity-new-task"
            )
            if (multipleTask) args.add("--activity-multiple-task")
            args.add("-n")
            args.add(launcherStr)
            if (execAndCheck(args.toTypedArray())) return true
        }

        val fallbackArgs = mutableListOf(
            "am", "start",
            "--display", displayId.toString(),
            "--windowingMode", "1",
            "--activity-new-task"
        )
        if (multipleTask) fallbackArgs.add("--activity-multiple-task")
        fallbackArgs.addAll(
            listOf(
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER",
                packageName
            )
        )
        return execAndCheck(fallbackArgs.toTypedArray())
    }

    @SuppressLint("PrivateApi")
    private fun tryMoveTaskToDisplay(taskId: Int, displayId: Int): Boolean {
        return runCatching {
            val atm = obtainActivityTaskManager() ?: return false
            val m = atm.javaClass.getMethod(
                "moveRootTaskToDisplay",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            m.invoke(atm, taskId, displayId)
            runCatching {
                val focus = atm.javaClass.getMethod("setFocusedTask", Int::class.javaPrimitiveType)
                focus.invoke(atm, taskId)
            }
            true
        }.getOrElse {
            Log.w(TAG, "moveRootTaskToDisplay($taskId -> $displayId) failed: ${it.message}")
            false
        }
    }

    @SuppressLint("PrivateApi")
    private fun findTaskIdForPackage(packageName: String): Int {
        return runCatching {
            val atm = obtainActivityTaskManager() ?: return -1
            val tasks = getRecentTasksList(atm, 12)
            for (task in tasks) {
                val basePkg = extractTaskPackage(task)
                if (basePkg == packageName) {
                    val idField = runCatching { task.javaClass.getField("taskId").getInt(task) }
                        .recoverCatching { task.javaClass.getField("id").getInt(task) }
                        .getOrDefault(-1)
                    if (idField > 0) return idField
                }
            }
            -1
        }.getOrDefault(-1)
    }

    private fun execAndCheck(cmd: Array<String>): Boolean {
        return runCatching {
            val proc = ProcessBuilder(*cmd)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            val code = proc.waitFor()
            if (code != 0 || out.contains("Error", ignoreCase = true)) {
                Log.w(TAG, "execAndCheck failed (code=$code): ${cmd.joinToString(" ")} -> $out")
                false
            } else {
                true
            }
        }.getOrElse {
            Log.w(TAG, "execAndCheck threw: ${it.message}")
            false
        }
    }

    override fun moveAppToDefaultDisplay(packageName: String, activityName: String?): Boolean {
        val existingTask = findTaskIdForPackage(packageName)
        if (existingTask > 0) {
            val moved = tryMoveTaskToDisplay(existingTask, 0)
            val resumed = tryStartTaskFromRecents(existingTask, 0)
            if (moved || resumed) {
                if (!resumed) {
                    wakePackageOnDisplay(packageName, activityName, 0, multipleTask = false)
                }
                return true
            }
        }
        return wakePackageOnDisplay(packageName, activityName, 0, multipleTask = false)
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
        // Fast direct sysfs read optimization for FPS polling without spawning sh process
        if (command == "__READ_FPS__") {
            val nodes = arrayOf(
                "/sys/class/drm/sde-crtc-0/measured_fps",
                "/sys/class/graphics/fb0/measured_fps",
                "/sys/devices/virtual/graphics/fb0/measured_fps",
                "/sys/class/drm/card0-DSI-1/measured_fps"
            )
            for (path in nodes) {
                val f = File(path)
                if (f.canRead()) {
                    return runCatching { f.readText().trim() }.getOrDefault("")
                }
            }
            return ""
        }
        return runCatching {
            val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            out.trim()
        }.getOrDefault("")
    }

    /**
     * Lightning-fast (<0.3ms, zero fork/exec) foreground package lookup via IActivityTaskManager.getTasks(1).
     * Completely eliminates dumpsys activity Binder starvation & crashes!
     */
    @SuppressLint("PrivateApi")
    override fun getTopPackageName(): String {
        val atm = obtainActivityTaskManager()
        if (atm != null) {
            val tasks = getRecentTasksList(atm, 2)
            for (task in tasks) {
                // Only inspect display 0 (ignore our own VirtualDisplays!)
                val dispId = runCatching { task.javaClass.getField("displayId").getInt(task) }.getOrDefault(0)
                if (dispId == 0) {
                    val pkg = extractTaskPackage(task)
                    if (pkg.isNotBlank()) return pkg
                }
            }
        }
        return ""
    }

    @Suppress("UNCHECKED_CAST")
    private fun getRecentTasksList(atm: Any, maxNum: Int): List<Any> {
        return runCatching {
            val m = atm.javaClass.methods.firstOrNull { it.name == "getTasks" && it.parameterTypes.size == 1 }
            if (m != null) {
                (m.invoke(atm, maxNum) as? List<Any>) ?: emptyList()
            } else {
                val m3 = atm.javaClass.methods.firstOrNull { it.name == "getTasks" && it.parameterTypes.size == 3 }
                if (m3 != null) {
                    (m3.invoke(atm, maxNum, false, false) as? List<Any>) ?: emptyList()
                } else {
                    emptyList()
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun extractTaskPackage(task: Any): String {
        return runCatching {
            val topComp = runCatching { task.javaClass.getField("topActivity").get(task) }.getOrNull()
                ?: runCatching { task.javaClass.getField("baseActivity").get(task) }.getOrNull()
            val pkg = topComp?.javaClass?.getMethod("getPackageName")?.invoke(topComp) as? String
            pkg.orEmpty()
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

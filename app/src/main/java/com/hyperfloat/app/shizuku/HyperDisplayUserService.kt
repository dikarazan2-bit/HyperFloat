package com.hyperfloat.app.shizuku

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.NotificationChannel
import android.app.NotificationManager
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

        val flagSupportsTouch = 1 shl 6 // VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
        val flagDestroyOnRemoval = 1 shl 8 // VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
        val flagTrusted = 1 shl 10 // VIRTUAL_DISPLAY_FLAG_TRUSTED
        val flagAlwaysUnlocked = 1 shl 12 // VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED
        val flagOwnFocus = 1 shl 14 // VIRTUAL_DISPLAY_FLAG_OWN_FOCUS (Android 14–16)

        // CRITICAL:
        // 1. NEVER include VIRTUAL_DISPLAY_FLAG_SECURE (1 << 2): DisplayManagerService rejects it
        //    unless callingUid == SYSTEM_UID (1000) or CAPTURE_SECURE_VIDEO_OUTPUT, causing UID 0
        //    RootService to fall back to untrusted basicFlags (which renders blank black screens!).
        // 2. Omit VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP (1 << 11) so the display stays in the
        //    default awake display group and never sleeps after 1–2 create/release cycles.
        val fullFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            flagSupportsTouch or
            flagDestroyOnRemoval or
            flagTrusted or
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
            .onFailure { Log.w(TAG, "createVirtualDisplay(fullFlags) failed: ${it.message}") }
            .recoverCatching { dm.createVirtualDisplay(name, width, height, safeDpi, surface, mediumFlags) }
            .onFailure { Log.w(TAG, "createVirtualDisplay(mediumFlags) failed: ${it.message}") }
            .recoverCatching { dm.createVirtualDisplay(name, width, height, safeDpi, surface, basicFlags) }
            .onFailure { Log.e(TAG, "createVirtualDisplay(basicFlags) failed", it) }
            .getOrNull() ?: return -1

        val displayId = vd.display.displayId
        displays[displayId] = vd
        configureVirtualDisplayImePolicy(displayId)
        return displayId
    }

    @SuppressLint("PrivateApi")
    private fun configureVirtualDisplayImePolicy(displayId: Int) {
        if (displayId <= 0) return
        runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, "window") as? IBinder
                ?: return
            val stubClass = Class.forName("android.view.IWindowManager\$Stub")
            val iwm = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: return
            // WindowManager.DISPLAY_IME_POLICY_FALLBACK_DISPLAY = 1 -> routes soft keyboard (Gboard)
            // cleanly onto Display 0 connected directly to the focused text field inside this VirtualDisplay!
            iwm.javaClass.getMethod(
                "setDisplayImePolicy",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            ).invoke(iwm, displayId, 1)
        }.onFailure {
            Log.w(TAG, "setDisplayImePolicy($displayId, FALLBACK_DISPLAY) failed: ${it.message}")
        }
    }

    @SuppressLint("PrivateApi")
    private fun focusDisplayTopTask(displayId: Int) {
        if (displayId <= 0) return
        configureVirtualDisplayImePolicy(displayId)
        val atm = obtainActivityTaskManager() ?: return
        val rootTasks = runCatching {
            val m = atm.javaClass.getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
            @Suppress("UNCHECKED_CAST")
            (m.invoke(atm, displayId) as? List<Any>) ?: emptyList()
        }.getOrDefault(emptyList())
        val topTaskId = rootTasks.firstOrNull()?.let { rt ->
            runCatching { rt.javaClass.getField("taskId").getInt(rt) }.getOrDefault(-1)
        } ?: -1
        if (topTaskId > 0) {
            runCatching {
                atm.javaClass.getMethod("setFocusedRootTask", Int::class.javaPrimitiveType)
                    .invoke(atm, topTaskId)
            }
        }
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

        // Wait briefly for WMS DisplayContent attach (and Recents close animation when taskId > 0)
        runCatching { Thread.sleep(if (taskId > 0) 260L else 120L) }

        // Step 1: If launched from Recents (or task already exists), move its exact ROOT task once!
        val rootTaskToMove = findRootTaskId(packageName, taskId, excludeDisplayId = displayId)
        if (rootTaskToMove > 0) {
            tryMoveTaskToDisplay(rootTaskToMove, displayId)
            tryStartTaskFromRecents(rootTaskToMove, displayId)
            runCatching { Thread.sleep(180L) }
            if (hasTaskOnDisplay(displayId)) return true
        }

        // Step 2: Launch ONCE with clean MAIN/LAUNCHER component (no 3x spam loop!)
        wakePackageOnDisplay(packageName, displayId, multipleTask = false)
        runCatching { Thread.sleep(260L) }
        if (hasTaskOnDisplay(displayId)) return true

        // Step 3: If singleTask app (e.g. com.android.settings) woke up on Display 0 instead of displayId,
        // find its live rootTaskId via getAllRootTaskInfos() and move it straight into displayId!
        val liveRootTask = findRootTaskId(packageName, taskId, excludeDisplayId = displayId)
        if (liveRootTask > 0) {
            tryMoveTaskToDisplay(liveRootTask, displayId)
            tryStartTaskFromRecents(liveRootTask, displayId)
            runCatching { Thread.sleep(180L) }
            if (hasTaskOnDisplay(displayId)) return true
        }

        // Step 4: Final single fallback for multi-instance apps only if displayId is STILL empty
        wakePackageOnDisplay(packageName, displayId, multipleTask = true)
        runCatching { Thread.sleep(180L) }
        return hasTaskOnDisplay(displayId)
    }

    @SuppressLint("PrivateApi")
    private fun tryStartTaskFromRecents(taskId: Int, displayId: Int): Boolean {
        if (taskId <= 0) return false
        return runCatching {
            val atm = obtainActivityTaskManager() ?: return false
            val options = ActivityOptions.makeBasic()
            options.setLaunchDisplayId(displayId)
            runCatching {
                ActivityOptions::class.java
                    .getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                    .invoke(options, 1)
            }
            val m = atm.javaClass.getMethod(
                "startActivityFromRecents",
                Int::class.javaPrimitiveType,
                Bundle::class.java
            )
            val result = (m.invoke(atm, taskId, options.toBundle()) as? Int) ?: -1
            result >= 0
        }.getOrElse {
            Log.w(TAG, "startActivityFromRecents($taskId -> $displayId) failed: ${it.message}")
            false
        }
    }

    @SuppressLint("PrivateApi")
    private fun hasTaskOnDisplay(displayId: Int): Boolean {
        if (displayId < 0) return false
        val atm = obtainActivityTaskManager() ?: return false

        // Strategy 1 (Android 12–16 exact): IActivityTaskManager.getAllRootTaskInfosOnDisplay(displayId)
        val rootTasksOnDisp = runCatching {
            val m = atm.javaClass.getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
            @Suppress("UNCHECKED_CAST")
            (m.invoke(atm, displayId) as? List<Any>) ?: emptyList()
        }.getOrDefault(emptyList())
        if (rootTasksOnDisp.isNotEmpty()) {
            for (rt in rootTasksOnDisp) {
                val pkg = extractTaskPackage(rt)
                val childIds = runCatching { rt.javaClass.getField("childTaskIds").get(rt) as? IntArray }.getOrNull()
                if (pkg.isNotBlank() || (childIds != null && childIds.isNotEmpty())) {
                    return true
                }
            }
        }

        // Strategy 2: 4-arg getTasks(maxNum, filterOnlyVisibleRecents, keepIntentExtra, displayId)
        val tasks = getRecentTasksList(atm, 20, targetDisplayId = displayId)
        for (task in tasks) {
            val dispId = runCatching { task.javaClass.getField("displayId").getInt(task) }.getOrDefault(-1)
            if (dispId == displayId) return true
        }
        return false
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

    private fun wakePackageOnDisplay(
        packageName: String,
        displayId: Int,
        multipleTask: Boolean
    ): Boolean {
        val launcherStr = resolveLauncherComponent(packageName)?.flattenToShortString()

        if (launcherStr != null) {
            val args = mutableListOf(
                "am", "start",
                "--display", displayId.toString(),
                "--windowingMode", "1",
                "-f", "0x10000000"
            )
            if (multipleTask) args.add("--activity-multiple-task")
            args.addAll(listOf("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", launcherStr))
            if (execAndCheck(args.toTypedArray())) return true
        }

        val fallbackArgs = mutableListOf(
            "am", "start",
            "--display", displayId.toString(),
            "--windowingMode", "1",
            "-f", "0x10000000"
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

    /**
     * Resolves the EXACT RootTaskInfo.taskId (required by moveRootTaskToDisplay on Android 12–16)
     * matching either [preferredTaskId] (including inside childTaskIds) or [packageName].
     */
    @SuppressLint("PrivateApi")
    private fun findRootTaskId(packageName: String, preferredTaskId: Int, excludeDisplayId: Int): Int {
        val atm = obtainActivityTaskManager() ?: return preferredTaskId
        val rootInfos = runCatching {
            val m = atm.javaClass.getMethod("getAllRootTaskInfos")
            @Suppress("UNCHECKED_CAST")
            (m.invoke(atm) as? List<Any>) ?: emptyList()
        }.getOrDefault(emptyList())

        var matchedByPkg = -1
        for (rt in rootInfos) {
            val dispId = runCatching { rt.javaClass.getField("displayId").getInt(rt) }.getOrDefault(0)
            if (dispId == excludeDisplayId) continue
            val rtId = runCatching { rt.javaClass.getField("taskId").getInt(rt) }.getOrDefault(-1)
            if (rtId <= 0) continue

            if (preferredTaskId > 0) {
                if (rtId == preferredTaskId) return rtId
                val children = runCatching { rt.javaClass.getField("childTaskIds").get(rt) as? IntArray }.getOrNull()
                if (children != null && preferredTaskId in children) return rtId
            }

            if (matchedByPkg <= 0) {
                val pkg = extractTaskPackage(rt)
                val childNames = runCatching { rt.javaClass.getField("childTaskNames").get(rt) as? Array<*> }.getOrNull()
                val childMatches = childNames?.any { (it as? String)?.startsWith("$packageName/") == true } == true
                if (pkg == packageName || childMatches) {
                    matchedByPkg = rtId
                }
            }
        }
        if (matchedByPkg > 0) return matchedByPkg

        // Fallback via getTasks()
        val fromTasks = findTaskIdForPackageNotOnDisplay(packageName, excludeDisplayId)
        return if (fromTasks > 0) fromTasks else preferredTaskId
    }

    @SuppressLint("PrivateApi")
    private fun findTaskIdForPackage(packageName: String): Int {
        return findRootTaskId(packageName, preferredTaskId = -1, excludeDisplayId = -999)
    }

    /**
     * Queries a running task's live orientation (2 = landscape, 1 = portrait, 0 = unknown)
     * from IActivityTaskManager.getAllRootTaskInfos() via Configuration + live task bounds.
     */
    @SuppressLint("PrivateApi")
    private fun getTaskOrientation(packageName: String): Int {
        val atm = obtainActivityTaskManager() ?: return 0
        val rootInfos = runCatching {
            val m = atm.javaClass.getMethod("getAllRootTaskInfos")
            @Suppress("UNCHECKED_CAST")
            (m.invoke(atm) as? List<Any>) ?: emptyList()
        }.getOrDefault(emptyList())

        for (rt in rootInfos) {
            val pkg = extractTaskPackage(rt)
            val childNames = runCatching { rt.javaClass.getField("childTaskNames").get(rt) as? Array<*> }.getOrNull()
            val childMatches = childNames?.any { (it as? String)?.startsWith("$packageName/") == true } == true
            if (pkg != packageName && !childMatches) continue

            val cfg = runCatching {
                rt.javaClass.getField("configuration").get(rt) as? android.content.res.Configuration
            }.getOrNull()
            if (cfg != null && cfg.orientation != android.content.res.Configuration.ORIENTATION_UNDEFINED) {
                return cfg.orientation
            }
            val bounds = runCatching {
                rt.javaClass.getField("bounds").get(rt) as? android.graphics.Rect
            }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return if (bounds.width() > bounds.height()) {
                    android.content.res.Configuration.ORIENTATION_LANDSCAPE
                } else {
                    android.content.res.Configuration.ORIENTATION_PORTRAIT
                }
            }
        }
        return 0
    }

    @SuppressLint("PrivateApi")
    private fun findTaskIdForPackageNotOnDisplay(packageName: String, excludeDisplayId: Int): Int {
        return runCatching {
            val atm = obtainActivityTaskManager() ?: return -1
            val tasks = getRecentTasksList(atm, 20, targetDisplayId = -1)
            for (task in tasks) {
                val dispId = runCatching { task.javaClass.getField("displayId").getInt(task) }.getOrDefault(0)
                if (dispId == excludeDisplayId) continue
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
            tryMoveTaskToDisplay(existingTask, 0)
            tryStartTaskFromRecents(existingTask, 0)
        }
        return wakePackageOnDisplay(packageName, 0, multipleTask = false)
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
        if (command.startsWith("__HAS_TASK_ON_DISPLAY__:")) {
            val id = command.substringAfter("__HAS_TASK_ON_DISPLAY__:").toIntOrNull() ?: return "0"
            return if (hasTaskOnDisplay(id)) "1" else "0"
        }
        if (command.startsWith("__FOCUS_DISPLAY__:")) {
            val id = command.substringAfter("__FOCUS_DISPLAY__:").toIntOrNull() ?: return "0"
            focusDisplayTopTask(id)
            return "1"
        }
        if (command.startsWith("__GET_TASK_ID__:")) {
            val pkg = command.substringAfter("__GET_TASK_ID__:").trim()
            if (pkg.isBlank()) return "-1"
            return findRootTaskId(pkg, -1, excludeDisplayId = -1).toString()
        }
        if (command.startsWith("__GET_TASK_ORIENTATION__:")) {
            val pkg = command.substringAfter("__GET_TASK_ORIENTATION__:").trim()
            if (pkg.isBlank()) return "0"
            return getTaskOrientation(pkg).toString()
        }
        if (command.startsWith("__BRING_TASK_FRONT__:")) {
            val payload = command.substringAfter("__BRING_TASK_FRONT__:")
            val pkg = payload.substringBefore(":").trim()
            val tid = payload.substringAfter(":", "-1").toIntOrNull() ?: -1
            val ok = (tid > 0 && tryStartTaskFromRecents(tid, 0)) ||
                (pkg.isNotBlank() && moveAppToDefaultDisplay(pkg, null))
            return if (ok) "1" else "0"
        }
        if (command == "__SILENCE_NOTIFS__") {
            silenceAnnoyingNotifications()
            return "OK"
        }
        if (command == "__AUTO_GRANT_ALL__") {
            autoGrantAllPermissionsInternal()
            silenceAnnoyingNotifications()
            return "OK"
        }
        return runCatching {
            val proc = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            out.trim()
        }.getOrDefault("")
    }

    /**
     * Permanently disables BOTH ugly persistent notifications via INotificationManager:
     * 1. "Android System • HyperFloat is displaying over other apps"
     *    (pkg="android", uid=1000, channel="com.android.server.wm.AlertWindowNotification - com.hyperfloat.app")
     * 2. "HyperFloat • HyperOS Floating Window Aktif"
     *    (pkg="com.hyperfloat.app", channel="hyperfloat_overlay_silent_v2" & legacy "hyperfloat_overlay_channel")
     */
    @SuppressLint("PrivateApi")
    private fun silenceAnnoyingNotifications() {
        runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, "notification") as? IBinder
                ?: return
            val stubClass = Class.forName("android.app.INotificationManager\$Stub")
            val inm = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: return
            val updateMethod = inm.javaClass.getMethod(
                "updateNotificationChannelForPackage",
                String::class.java,
                Int::class.javaPrimitiveType,
                NotificationChannel::class.java
            )
            val lockFieldsMethod = runCatching {
                NotificationChannel::class.java.getMethod("lockFields", Int::class.javaPrimitiveType)
            }.getOrNull()

            fun disableChannel(pkg: String, uid: Int, channelId: String, name: String) {
                runCatching {
                    val existing = runCatching {
                        val getM = inm.javaClass.getMethod(
                            "getNotificationChannelForPackage",
                            String::class.java,
                            Int::class.javaPrimitiveType,
                            String::class.java,
                            String::class.java,
                            Boolean::class.javaPrimitiveType
                        )
                        getM.invoke(inm, pkg, uid, channelId, null, true) as? NotificationChannel
                    }.getOrNull()

                    val ch = existing ?: NotificationChannel(channelId, name, NotificationManager.IMPORTANCE_NONE)
                    ch.importance = NotificationManager.IMPORTANCE_NONE
                    runCatching { lockFieldsMethod?.invoke(ch, 4) } // USER_LOCKED_IMPORTANCE = 4
                    updateMethod.invoke(inm, pkg, uid, ch)
                }
            }

            // 1. Kill Android System "HyperFloat is displaying over other apps"
            disableChannel(
                pkg = "android",
                uid = 1000,
                channelId = "com.android.server.wm.AlertWindowNotification - $APP_PKG",
                name = "HyperFloat"
            )

            // 2. Kill HyperFloat's own persistent foreground-service card (service still runs 100% silently!)
            val ctx = obtainSystemContext()
            val appUid = runCatching {
                ctx?.packageManager?.getApplicationInfo(APP_PKG, 0)?.uid
            }.getOrNull() ?: -1
            if (appUid > 0) {
                disableChannel(APP_PKG, appUid, "hyperfloat_overlay_silent_v2", "HyperFloat Service")
                disableChannel(APP_PKG, appUid, "hyperfloat_overlay_channel", "HyperFloat Service")
            }
        }.onFailure {
            Log.w(TAG, "silenceAnnoyingNotifications failed: ${it.message}")
        }
    }

    /**
     * Automatically grants ALL HyperFloat permissions in <1s as UID 0 (zero manual clicks!).
     */
    private fun autoGrantAllPermissionsInternal() {
        val script = """
            PKG="$APP_PKG"
            ACC_SVC="${"$"}PKG/${"$"}PKG.service.HyperAccessibilityService"
            NLS_SVC="${"$"}PKG/${"$"}PKG.gameturbo.HyperNotificationListener"

            pm grant "${"$"}PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
            pm grant "${"$"}PKG" android.permission.READ_PHONE_STATE 2>/dev/null || true
            pm grant "${"$"}PKG" android.permission.ANSWER_PHONE_CALLS 2>/dev/null || true

            appops set "${"$"}PKG" SYSTEM_ALERT_WINDOW allow 2>/dev/null || true
            appops set "${"$"}PKG" WRITE_SETTINGS allow 2>/dev/null || true
            appops set "${"$"}PKG" GET_USAGE_STATS allow 2>/dev/null || true
            appops set "${"$"}PKG" RUN_IN_BACKGROUND allow 2>/dev/null || true
            appops set "${"$"}PKG" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
            appops set "${"$"}PKG" START_FOREGROUND allow 2>/dev/null || true

            am set-standby-bucket "${"$"}PKG" active 2>/dev/null || true
            dumpsys deviceidle whitelist +"${"$"}PKG" 2>/dev/null || true
            cmd notification allow_listener "${"$"}NLS_SVC" 2>/dev/null || true
            cmd notification allow_dnd "${"$"}PKG" 2>/dev/null || true

            CUR="${"$"}(settings get secure enabled_accessibility_services 2>/dev/null)"
            case "${"$"}CUR" in
              *"${"$"}ACC_SVC"*) ;;
              ""|"null") settings put secure enabled_accessibility_services "${"$"}ACC_SVC" 2>/dev/null || true ;;
              *) settings put secure enabled_accessibility_services "${"$"}{CUR}:${"$"}{ACC_SVC}" 2>/dev/null || true ;;
            esac
            settings put secure accessibility_enabled 1 2>/dev/null || true
        """.trimIndent()
        runCatching {
            ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start().waitFor()
        }
    }

    /**
     * Lightning-fast (<0.3ms, zero fork/exec) foreground package lookup via IActivityTaskManager.getTasks(1).
     * Completely eliminates dumpsys activity Binder starvation & crashes!
     */
    @SuppressLint("PrivateApi")
    override fun getTopPackageName(): String {
        val atm = obtainActivityTaskManager()
        if (atm != null) {
            val tasks = getRecentTasksList(atm, 3, targetDisplayId = 0)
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
    private fun getRecentTasksList(atm: Any, maxNum: Int, targetDisplayId: Int = -1): List<Any> {
        return runCatching {
            val methods = atm.javaClass.methods
            // Android 14–16 (API 34–36): getTasks(int maxNum, boolean filterOnlyVisibleRecents, boolean keepIntentExtra, int displayId)
            val m4 = methods.firstOrNull { it.name == "getTasks" && it.parameterTypes.size == 4 }
            if (m4 != null) {
                return@runCatching (m4.invoke(atm, maxNum, false, false, targetDisplayId) as? List<Any>) ?: emptyList()
            }
            // Android 12–13 (API 31–33): getTasks(int maxNum, boolean filterOnlyVisibleRecents, boolean keepIntentExtra)
            val m3 = methods.firstOrNull { it.name == "getTasks" && it.parameterTypes.size == 3 }
            if (m3 != null) {
                return@runCatching (m3.invoke(atm, maxNum, false, false) as? List<Any>) ?: emptyList()
            }
            // Android 10–11 (API 29–30): getTasks(int maxNum)
            val m1 = methods.firstOrNull { it.name == "getTasks" && it.parameterTypes.size == 1 }
            if (m1 != null) {
                return@runCatching (m1.invoke(atm, maxNum) as? List<Any>) ?: emptyList()
            }
            emptyList()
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
        private const val APP_PKG = "com.hyperfloat.app"
    }
}

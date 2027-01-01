package com.hyperfloat.app.overlay

import android.content.Context
import android.content.Intent
import android.view.WindowManager
import android.widget.Toast
import com.hyperfloat.app.applets.BuiltInAppletFactory
import com.hyperfloat.app.applets.VirtualDisplayAppHost
import com.hyperfloat.app.model.HyperPrefs
import com.hyperfloat.app.model.LaunchTarget
import com.hyperfloat.app.model.MiniCorner
import com.hyperfloat.app.model.WindowMode
import com.hyperfloat.app.service.HyperAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class ActiveWindowSummary(
    val windowId: String,
    val title: String,
    val mode: WindowMode
)

/**
 * Coordinates up to 2 simultaneous HyperOS 2.0 Floating Windows, managing:
 * - Z-order focus switching
 * - HyperOS 2.0 max-2-window slot policy
 * - Smart non-overlapping Mini Window corner assignment
 * - Split screen handoff via HyperAccessibilityService
 */
class HyperWindowManager(
    private val context: Context,
    private val windowManager: WindowManager,
    private var prefs: HyperPrefs
) {
    private val dropZoneOverlay = HyperDropZoneOverlay(context, windowManager)
    private val windows = mutableListOf<HyperFloatingWindow>()

    private val _activeWindows = MutableStateFlow<List<ActiveWindowSummary>>(emptyList())
    val activeWindows: StateFlow<List<ActiveWindowSummary>> = _activeWindows.asStateFlow()

    var onUserMaximizedPackage: ((String) -> Unit)? = null
    var onPersistLandscapePackages: ((Set<String>) -> Unit)? = null

    fun hasFloatingPackage(packageName: String): Boolean {
        return windows.any { (it.target as? LaunchTarget.InstalledApp)?.packageName == packageName }
    }

    private val callbacks = object : HyperFloatingWindow.Callbacks {
        override fun onRequestFocus(window: HyperFloatingWindow) {
            val idx = windows.indexOf(window)
            if (idx >= 0 && idx < windows.lastIndex) {
                windows.removeAt(idx)
                windows.add(window)
                window.bringToFront()
                publishState()
            }
        }

        override fun onRequestClose(window: HyperFloatingWindow) {
            closeWindow(window.windowId)
        }

        override fun onRequestMaximize(window: HyperFloatingWindow) {
            when (val t = window.target) {
                is LaunchTarget.InstalledApp -> {
                    onUserMaximizedPackage?.invoke(t.packageName)
                    val intent = context.packageManager.getLaunchIntentForPackage(t.packageName)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (intent != null) runCatching { context.startActivity(intent) }
                }
                is LaunchTarget.BuiltInApplet -> {
                    Toast.makeText(context, "${t.displayName} diperluas", Toast.LENGTH_SHORT).show()
                }
            }
        }

        override fun onRequestSplit(window: HyperFloatingWindow, topHalf: Boolean) {
            val acc = HyperAccessibilityService.instance
            if (acc != null) {
                // First maximize/launch app, then toggle Android system split screen
                when (val t = window.target) {
                    is LaunchTarget.InstalledApp -> {
                        val intent = context.packageManager.getLaunchIntentForPackage(t.packageName)?.apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        if (intent != null) runCatching { context.startActivity(intent) }
                    }
                    is LaunchTarget.BuiltInApplet -> Unit
                }
                acc.triggerSplitScreen()
                closeWindow(window.windowId)
            } else {
                Toast.makeText(
                    context,
                    "Aktifkan HyperFloat Accessibility di Pengaturan untuk Split Screen otomatis.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        override fun onPickAvailableMiniCorner(
            window: HyperFloatingWindow,
            preferred: MiniCorner
        ): MiniCorner {
            val occupied = windows
                .filter { it !== window && it.mode == WindowMode.MINI }
                .map { it.assignedMiniCorner }
                .toSet()

            if (preferred !in occupied) return preferred

            val fallbackOrder = when (preferred) {
                MiniCorner.TOP_RIGHT -> listOf(MiniCorner.TOP_LEFT, MiniCorner.BOTTOM_RIGHT, MiniCorner.BOTTOM_LEFT)
                MiniCorner.TOP_LEFT -> listOf(MiniCorner.TOP_RIGHT, MiniCorner.BOTTOM_LEFT, MiniCorner.BOTTOM_RIGHT)
                MiniCorner.BOTTOM_RIGHT -> listOf(MiniCorner.BOTTOM_LEFT, MiniCorner.TOP_RIGHT, MiniCorner.TOP_LEFT)
                MiniCorner.BOTTOM_LEFT -> listOf(MiniCorner.BOTTOM_RIGHT, MiniCorner.TOP_LEFT, MiniCorner.TOP_RIGHT)
            }
            return fallbackOrder.firstOrNull { it !in occupied } ?: preferred
        }

        override fun onModeChanged(window: HyperFloatingWindow, mode: WindowMode) {
            publishState()
        }

        override fun onOrientationToggled(window: HyperFloatingWindow, isLandscape: Boolean) {
            val pkg = (window.target as? LaunchTarget.InstalledApp)?.packageName ?: return
            val updated = if (isLandscape) prefs.landscapePackages + pkg else prefs.landscapePackages - pkg
            prefs = prefs.copy(landscapePackages = updated)
            onPersistLandscapePackages?.invoke(updated)
            Toast.makeText(
                context,
                if (isLandscape) "Mode Lanskap 16:9 aktif (disimpan untuk ${window.target.displayName})"
                else "Mode Potret aktif",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * Detects whether a launched app/game should start in 16:9 Landscape floating & mini mode:
     * 1. User's remembered toggle in HyperPrefs.landscapePackages
     * 2. Live running task orientation/bounds (catches Roblox/games currently in landscape)
     * 3. Manifest launch activity screenOrientation (LANDSCAPE / SENSOR_LANDSCAPE / REVERSE / USER)
     */
    private fun detectInitialLandscape(target: LaunchTarget): Boolean {
        if (target !is LaunchTarget.InstalledApp) return false
        val pkg = target.packageName
        if (pkg in prefs.landscapePackages) return true

        val liveOrient = runCatching {
            com.hyperfloat.app.root.PrivilegedBridge.getDisplayService()
                ?.runShellCommand("__GET_TASK_ORIENTATION__:$pkg")
                ?.trim()
        }.getOrNull()
        if (liveOrient == "2") return true
        if (liveOrient == "1") return false

        return runCatching {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return@runCatching false
            val resolved = context.packageManager.resolveActivity(launchIntent, 0) ?: return@runCatching false
            when (resolved.activityInfo.screenOrientation) {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> true
                else -> false
            }
        }.getOrDefault(false)
    }

    fun launch(target: LaunchTarget) {
        // If already open, focus & restore it!
        val existing = windows.firstOrNull { it.target.id == target.id }
        if (existing != null) {
            if (existing.mode != WindowMode.FLOATING) {
                existing.exitMiniToFloating()
            }
            callbacks.onRequestFocus(existing)
            return
        }

        // Enforce HyperOS 2.0 window cap (default 2 simultaneous floating windows)
        val cap = prefs.maxFloatingWindows.coerceIn(1, 2)
        if (windows.size >= cap) {
            val oldest = windows.first()
            closeWindow(oldest.windowId)
        }

        val initialLandscape = detectInitialLandscape(target)

        val contentHost: HyperFloatingWindow.WindowContentHost = when (target) {
            is LaunchTarget.BuiltInApplet -> BuiltInAppletFactory.create(context, target.appletType, prefs.darkChrome)
            is LaunchTarget.InstalledApp -> VirtualDisplayAppHost(
                context = context,
                target = target,
                darkTheme = prefs.darkChrome,
                initialDpi = prefs.windowDpi,
                initialLandscape = initialLandscape
            )
        }

        val window = HyperFloatingWindow(
            windowId = UUID.randomUUID().toString(),
            target = target,
            context = context,
            windowManager = windowManager,
            dropZoneOverlay = dropZoneOverlay,
            prefs = prefs,
            contentHost = contentHost,
            callbacks = callbacks,
            initialLandscape = initialLandscape
        )

        val offsetIdx = windows.size
        windows.add(window)
        window.attach(offsetIndex = offsetIdx)
        publishState()
    }

    fun updatePrefs(newPrefs: HyperPrefs) {
        prefs = newPrefs
        windows.forEach { it.applyPrefs(newPrefs) }
        // Trim excess if user lowered cap from 2 -> 1
        while (windows.size > prefs.maxFloatingWindows.coerceIn(1, 2)) {
            closeWindow(windows.first().windowId)
        }
    }

    fun onScreenConfigurationChanged() {
        windows.forEach { it.onScreenConfigurationChanged() }
    }

    fun closeWindow(windowId: String) {
        val idx = windows.indexOfFirst { it.windowId == windowId }
        if (idx >= 0) {
            val w = windows.removeAt(idx)
            w.destroy()
            publishState()
        }
    }

    fun closeAll() {
        val copy = windows.toList()
        windows.clear()
        copy.forEach { it.destroy() }
        dropZoneOverlay.hide()
        publishState()
    }

    private fun publishState() {
        _activeWindows.value = windows.map {
            ActiveWindowSummary(it.windowId, it.target.displayName, it.mode)
        }
    }
}

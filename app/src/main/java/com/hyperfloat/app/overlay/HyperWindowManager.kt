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

        val contentHost: HyperFloatingWindow.WindowContentHost = when (target) {
            is LaunchTarget.BuiltInApplet -> BuiltInAppletFactory.create(context, target.appletType, prefs.darkChrome)
            is LaunchTarget.InstalledApp -> VirtualDisplayAppHost(context, target, prefs.darkChrome, prefs.windowDpi)
        }

        val window = HyperFloatingWindow(
            windowId = UUID.randomUUID().toString(),
            target = target,
            context = context,
            windowManager = windowManager,
            dropZoneOverlay = dropZoneOverlay,
            prefs = prefs,
            contentHost = contentHost,
            callbacks = callbacks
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

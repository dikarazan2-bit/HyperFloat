package com.hyperfloat.app.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/**
 * Optional AccessibilityService enabling:
 * - Real Android Split Screen toggling from the HyperOS 2.0 3-dot capsule
 * - Hardware key interception (VOL+/VOL-) for the Game Turbo Key Mapper
 */
class HyperAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        if (HyperOverlayService.isServiceWanted(this) &&
            !HyperOverlayService.isRunning.value &&
            android.provider.Settings.canDrawOverlays(this)
        ) {
            HyperOverlayService.startService(this)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank()) {
                windowStateChangedListener?.invoke(pkg)
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null) {
            val handled = keyEventInterceptor?.invoke(event) ?: false
            if (handled) return true
        }
        return super.onKeyEvent(event)
    }

    override fun onDestroy() {
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        super.onDestroy()
    }

    fun triggerSplitScreen(): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun triggerGlobalBack(): Boolean {
        return runCatching {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }.getOrDefault(false)
    }

    companion object {
        @Volatile
        private var instanceRef: WeakReference<HyperAccessibilityService>? = null

        @Volatile
        var keyEventInterceptor: ((KeyEvent) -> Boolean)? = null

        @Volatile
        var windowStateChangedListener: ((String) -> Unit)? = null

        val instance: HyperAccessibilityService?
            get() = instanceRef?.get()

        fun isEnabled(): Boolean = instanceRef?.get() != null
    }
}

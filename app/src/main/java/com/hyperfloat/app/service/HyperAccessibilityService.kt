package com.hyperfloat.app.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/**
 * Optional AccessibilityService enabling real Android Split Screen toggling
 * when triggered from the HyperOS 2.0 3-dot capsule action menu.
 */
class HyperAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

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

        val instance: HyperAccessibilityService?
            get() = instanceRef?.get()

        fun isEnabled(): Boolean = instanceRef?.get() != null
    }
}

package com.hyperfloat.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import com.hyperfloat.app.xposed.HyperFreeformHook

/**
 * Receives redirected system Freeform launches from HyperFreeformHook (LSPosed)
 * or implicit LMOFreeform START_FREEFORM broadcasts and launches the app inside
 * HyperFloat's HyperOS 2.0 Floating Window.
 */
class LmoFreeformRedirectReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != HyperFreeformHook.ACTION_EXTERNAL_LAUNCH &&
            action != "com.libremobileos.freeform.START_FREEFORM"
        ) {
            return
        }
        if (!Settings.canDrawOverlays(context)) return

        val pkg = intent.getStringExtra("packageName")?.trim().orEmpty()
        if (pkg.isBlank() || pkg == context.packageName) return
        val act = intent.getStringExtra("activityName")?.trim()?.takeIf { it.isNotEmpty() }
        val taskId = intent.getIntExtra("taskId", -1)

        // Deduplicate if both Launcher3 and LMOFreeform hooks fire for the same tap
        val now = SystemClock.uptimeMillis()
        if (pkg == lastLaunchedPkg && (now - lastLaunchTimeMs) < 500L) return
        lastLaunchedPkg = pkg
        lastLaunchTimeMs = now

        val label = runCatching {
            val ai = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))

        HyperOverlayService.launchApp(context, pkg, act, label, taskId)
    }

    companion object {
        @Volatile
        private var lastLaunchedPkg: String = ""

        @Volatile
        private var lastLaunchTimeMs: Long = 0L
    }
}

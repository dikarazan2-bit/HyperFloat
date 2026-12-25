package com.hyperfloat.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Automatically revives HyperOverlayService after:
 * - Device boot (BOOT_COMPLETED)
 * - In-place APK update (MY_PACKAGE_REPLACED)
 * - Aggressive Clear-All / LMKD task removal (ACTION_REVIVE_SERVICE)
 *
 * Respects explicit user stop (if the user tapped "Matikan", does NOT auto-restart).
 */
class HyperKeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != ACTION_REVIVE_SERVICE
        ) {
            return
        }

        if (!HyperOverlayService.isServiceWanted(context)) return
        if (!Settings.canDrawOverlays(context)) return
        if (HyperOverlayService.isRunning.value) return

        HyperOverlayService.startService(context)
    }

    companion object {
        const val ACTION_REVIVE_SERVICE = "com.hyperfloat.action.REVIVE_SERVICE"
    }
}

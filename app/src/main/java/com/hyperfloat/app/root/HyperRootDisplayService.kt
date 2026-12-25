package com.hyperfloat.app.root

import android.content.Intent
import android.os.IBinder
import com.hyperfloat.app.shizuku.HyperDisplayUserService
import com.topjohnwu.superuser.ipc.RootService

/**
 * Runs as UID 0 (Root) via libsu RootService (works with Magisk, KernelSU, SukiSU/BjiiSu, APatch).
 *
 * CRITICAL: Passes null context to HyperDisplayUserService so it resolves ActivityThread.getSystemContext()
 * ("android" package) instead of "com.hyperfloat.app" — avoiding Android 14–16's
 * SecurityException("Package com.hyperfloat.app does not belong to 0") inside DisplayManagerService!
 */
class HyperRootDisplayService : RootService() {

    private var binderImpl: HyperDisplayUserService? = null

    override fun onBind(intent: Intent): IBinder {
        val impl = binderImpl ?: HyperDisplayUserService(
            context = null,
            exitProcessOnDestroy = false
        ).also { binderImpl = it }
        return impl
    }

    override fun onUnbind(intent: Intent): Boolean {
        binderImpl?.releaseAll()
        return false
    }

    override fun onDestroy() {
        binderImpl?.releaseAll()
        binderImpl = null
        super.onDestroy()
    }
}

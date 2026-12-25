package com.hyperfloat.app.root

import android.content.Intent
import android.os.IBinder
import com.hyperfloat.app.shizuku.HyperDisplayUserService
import com.topjohnwu.superuser.ipc.RootService

/**
 * Runs as UID 0 (Root) via libsu RootService (works with Magisk, KernelSU, SukiSU/BjiiSu, APatch).
 * Exposes the exact same IHyperDisplayService AIDL interface as Shizuku — with zero need for
 * Wireless Debugging or Shizuku daemon restarts!
 */
class HyperRootDisplayService : RootService() {

    private var binderImpl: HyperDisplayUserService? = null

    override fun onBind(intent: Intent): IBinder {
        val impl = binderImpl ?: HyperDisplayUserService(
            context = applicationContext,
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

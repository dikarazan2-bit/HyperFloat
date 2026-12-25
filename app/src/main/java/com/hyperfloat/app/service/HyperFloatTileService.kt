package com.hyperfloat.app.service

import android.content.Intent
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.hyperfloat.app.root.PrivilegedBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Quick Settings Tile ("HyperFloat") — works even WITHOUT LSPosed!
 * Tap in Quick Settings to immediately pop the current foreground app into a HyperOS 2.0 Floating Window.
 */
class HyperFloatTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (HyperOverlayService.isRunning.value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = "HyperFloat"
            subtitle = "Jendela Mengambang"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Izinkan Overlay dulu di aplikasi HyperFloat", Toast.LENGTH_SHORT).show()
            return
        }

        // Collapse shade & pop current foreground app into HyperFloat!
        scope.launch {
            val topPkg = PrivilegedBridge.getDisplayService()?.let { svc ->
                runCatching { svc.getTopPackageName() }.getOrDefault("")
            }.orEmpty()

            withContext(Dispatchers.Main) {
                if (topPkg.isNotBlank() &&
                    topPkg != packageName &&
                    topPkg != "com.android.launcher3" &&
                    topPkg != "com.android.systemui"
                ) {
                    val pm = packageManager
                    val label = runCatching {
                        pm.getApplicationLabel(pm.getApplicationInfo(topPkg, 0)).toString()
                    }.getOrDefault(topPkg.substringAfterLast('.'))
                    val launchAct = pm.getLaunchIntentForPackage(topPkg)?.component?.className
                    HyperOverlayService.launchApp(applicationContext, topPkg, launchAct, label)
                } else {
                    HyperOverlayService.startService(applicationContext)
                    Toast.makeText(applicationContext, "HyperFloat Smart Sidebar aktif", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

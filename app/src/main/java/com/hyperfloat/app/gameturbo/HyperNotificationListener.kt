package com.hyperfloat.app.gameturbo

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class DanmakuMessage(
    val packageName: String,
    val appName: String,
    val sender: String,
    val text: String
)

/**
 * Listens for incoming notifications during active gaming sessions and emits them
 * to DanmakuOverlay as sleek non-intrusive scrolling bullet comments.
 */
class HyperNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        if (com.hyperfloat.app.service.HyperOverlayService.isServiceWanted(this) &&
            !com.hyperfloat.app.service.HyperOverlayService.isRunning.value &&
            android.provider.Settings.canDrawOverlays(this)
        ) {
            com.hyperfloat.app.service.HyperOverlayService.startService(this)
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || !danmakuActive) return
        if (sbn.isOngoing || sbn.packageName == packageName) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()

        if (title.isBlank() && text.isBlank()) return

        val appName = runCatching {
            val ai = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(sbn.packageName.substringAfterLast('.'))

        _messages.tryEmit(
            DanmakuMessage(
                packageName = sbn.packageName,
                appName = appName,
                sender = title,
                text = text
            )
        )
    }

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        var danmakuActive: Boolean = false

        private val _messages = MutableSharedFlow<DanmakuMessage>(extraBufferCapacity = 24)
        val messages: SharedFlow<DanmakuMessage> = _messages.asSharedFlow()

        fun emitSystemBanner(title: String, body: String) {
            _messages.tryEmit(
                DanmakuMessage(
                    packageName = "com.hyperfloat.app",
                    appName = "Game Turbo",
                    sender = title,
                    text = body
                )
            )
        }
    }
}

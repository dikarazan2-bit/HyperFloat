package com.hyperfloat.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.hyperfloat.app.MainActivity
import com.hyperfloat.app.R
import com.hyperfloat.app.gameturbo.ActiveGameSession
import com.hyperfloat.app.gameturbo.GameSessionController
import com.hyperfloat.app.gameturbo.GameTurboPrefsStore
import com.hyperfloat.app.gameturbo.HyperGameTurboPanel
import com.hyperfloat.app.model.AppletType
import com.hyperfloat.app.model.HyperPrefsStore
import com.hyperfloat.app.model.LaunchTarget
import com.hyperfloat.app.overlay.ActiveWindowSummary
import com.hyperfloat.app.overlay.HyperSmartSidebar
import com.hyperfloat.app.overlay.HyperWindowManager
import com.hyperfloat.app.root.PrivilegedBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Persistent foreground service hosting:
 * - HyperOS 2.0 Smart Sidebar & Multi-Floating Windows (up to 2)
 * - HyperOS Game Turbo Engine (Auto-Detect Games, FPS HUD, Graph, Danmaku, Call Overlay, Crosshair, Key Mapper)
 */
class HyperOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var prefsStore: HyperPrefsStore
    private lateinit var gameTurboPrefsStore: GameTurboPrefsStore
    private lateinit var windowManager: WindowManager
    private lateinit var hyperWindowManager: HyperWindowManager
    private lateinit var smartSidebar: HyperSmartSidebar
    private lateinit var gameSessionController: GameSessionController
    private lateinit var gameTurboPanel: HyperGameTurboPanel

    override fun onCreate() {
        super.onCreate()
        prefsStore = HyperPrefsStore(this)
        gameTurboPrefsStore = GameTurboPrefsStore(this)
        PrivilegedBridge.init(this, prefsStore.current.backendMode)

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        hyperWindowManager = HyperWindowManager(this, windowManager, prefsStore.current)
        gameSessionController = GameSessionController(
            context = this,
            windowManager = windowManager,
            prefsStore = gameTurboPrefsStore,
            scope = scope,
            onAutoFloatExternalApp = { pkg, label, taskId ->
                if (Settings.canDrawOverlays(this)) {
                    hyperWindowManager.launch(LaunchTarget.InstalledApp(pkg, null, label, taskId))
                }
            },
            isPackageCurrentlyFloating = { pkg ->
                hyperWindowManager.hasFloatingPackage(pkg)
            }
        )
        hyperWindowManager.onUserMaximizedPackage = { pkg ->
            gameSessionController.suppressAutoFloat(pkg, 10_000L)
        }
        hyperWindowManager.onPersistLandscapePackages = { next ->
            prefsStore.update { it.copy(landscapePackages = next) }
        }

        gameTurboPanel = HyperGameTurboPanel(
            context = this,
            windowManager = windowManager,
            controller = gameSessionController,
            getHyperPrefs = { prefsStore.current },
            onUpdatePinnedPackages = { newPinned ->
                prefsStore.update { it.copy(pinnedPackages = newPinned) }
            },
            onLaunchFloatingTarget = { target -> hyperWindowManager.launch(target) },
            onPanelClosed = { smartSidebar.restoreHandleVisibility() }
        )

        smartSidebar = HyperSmartSidebar(
            context = this,
            windowManager = windowManager,
            prefs = prefsStore.current,
            onLaunchTarget = { target -> hyperWindowManager.launch(target) },
            onPersistYFraction = { frac ->
                prefsStore.update { it.copy(sidebarYFraction = frac) }
            },
            isGameSessionActive = { gameSessionController.activeSession.value != null },
            onOpenGameTurboPanel = { gameTurboPanel.open(prefsStore.current.sidebarSide) }
        )

        // Wire Key Mapper hardware key interception & instant Auto-Float link detection via AccessibilityService
        HyperAccessibilityService.keyEventInterceptor = { event ->
            gameSessionController.keyMapper.onHardwareKeyEvent(event)
        }
        HyperAccessibilityService.windowStateChangedListener = { pkg ->
            gameSessionController.onWindowStateChanged(pkg)
        }

        startForegroundCompat()
        if (Settings.canDrawOverlays(this)) {
            smartSidebar.showHandle()
            gameSessionController.start { telemetry ->
                gameTurboPanel.updateTelemetry(telemetry)
            }
            // Silence "HyperFloat is displaying over other apps" + FGS card once WindowManager posts it
            Handler(Looper.getMainLooper()).postDelayed({
                PrivilegedBridge.silenceAnnoyingNotifications()
            }, 900L)
        }

        scope.launch {
            prefsStore.state.collect { prefs ->
                PrivilegedBridge.setBackendMode(this@HyperOverlayService, prefs.backendMode)
                hyperWindowManager.updatePrefs(prefs)
                if (Settings.canDrawOverlays(this@HyperOverlayService)) {
                    smartSidebar.updatePrefs(prefs)
                }
            }
        }

        scope.launch {
            hyperWindowManager.activeWindows.collect { list ->
                _activeWindows.value = list
            }
        }

        scope.launch {
            gameSessionController.activeSession.collect { session ->
                _activeGame.value = session
                if (Settings.canDrawOverlays(this@HyperOverlayService)) {
                    smartSidebar.onGameSessionChanged()
                }
            }
        }

        activeInstance = this
        _isRunning.value = true
    }

    private var explicitlyStopped = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                explicitlyStopped = true
                setServiceWanted(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                explicitlyStopped = false
                setServiceWanted(this, true)
            }
            ACTION_LAUNCH_APP -> {
                explicitlyStopped = false
                setServiceWanted(this, true)
                val pkg = intent.getStringExtra(EXTRA_PACKAGE)
                val act = intent.getStringExtra(EXTRA_ACTIVITY)
                val label = intent.getStringExtra(EXTRA_LABEL) ?: pkg.orEmpty()
                val taskId = intent.getIntExtra(EXTRA_TASK_ID, -1)
                if (!pkg.isNullOrBlank() && Settings.canDrawOverlays(this)) {
                    hyperWindowManager.launch(LaunchTarget.InstalledApp(pkg, act, label, taskId))
                    Handler(Looper.getMainLooper()).postDelayed({
                        PrivilegedBridge.silenceAnnoyingNotifications()
                    }, 700L)
                }
            }
            ACTION_LAUNCH_APPLET -> {
                explicitlyStopped = false
                setServiceWanted(this, true)
                val typeName = intent.getStringExtra(EXTRA_APPLET_TYPE)
                val applet = runCatching { AppletType.valueOf(typeName ?: "") }.getOrNull()
                if (applet != null && Settings.canDrawOverlays(this)) {
                    hyperWindowManager.launch(LaunchTarget.BuiltInApplet(applet))
                }
            }
            ACTION_CLOSE_ALL -> {
                hyperWindowManager.closeAll()
            }
            ACTION_REFRESH_PREFS -> {
                prefsStore.reload()
                val latest = prefsStore.current
                PrivilegedBridge.setBackendMode(this, latest.backendMode)
                hyperWindowManager.updatePrefs(latest)
                if (Settings.canDrawOverlays(this)) {
                    smartSidebar.updatePrefs(latest)
                }
                gameTurboPrefsStore.reload()
                gameSessionController.onPrefsUpdated()
            }
            ACTION_OPEN_GAME_TURBO -> {
                if (Settings.canDrawOverlays(this)) {
                    smartSidebar.closePanel()
                    gameTurboPanel.open(prefsStore.current.sidebarSide)
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // If user swiped HyperFloat in Recents or tapped "Clear all", revive automatically!
        if (!explicitlyStopped && isServiceWanted(this)) {
            scheduleRevive(this, delayMs = 700L)
        }
    }

    override fun onDestroy() {
        _isRunning.value = false
        _activeWindows.value = emptyList()
        _activeGame.value = null
        if (activeInstance === this) activeInstance = null
        HyperAccessibilityService.keyEventInterceptor = null
        HyperAccessibilityService.windowStateChangedListener = null
        gameTurboPanel.close()
        gameSessionController.stop()
        smartSidebar.hideAll()
        hyperWindowManager.closeAll()
        scope.cancel()
        if (!explicitlyStopped && isServiceWanted(this)) {
            scheduleRevive(this, delayMs = 1000L)
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Settings.canDrawOverlays(this)) {
            smartSidebar.closePanel()
            gameTurboPanel.close()
            smartSidebar.showHandle()
            hyperWindowManager.onScreenConfigurationChanged()
            Handler(Looper.getMainLooper()).postDelayed({
                if (Settings.canDrawOverlays(this)) {
                    smartSidebar.showHandle()
                    hyperWindowManager.onScreenConfigurationChanged()
                }
            }, 160L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Remove legacy noisy IMPORTANCE_LOW channel if present
        runCatching { nm.deleteNotificationChannel("hyperfloat_overlay_channel") }
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, HyperOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_hyperfloat)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Matikan", stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "hyperfloat_overlay_silent_v2"
        private const val NOTIF_ID = 2001

        const val ACTION_START = "com.hyperfloat.action.START"
        const val ACTION_STOP = "com.hyperfloat.action.STOP"
        const val ACTION_LAUNCH_APP = "com.hyperfloat.action.LAUNCH_APP"
        const val ACTION_LAUNCH_APPLET = "com.hyperfloat.action.LAUNCH_APPLET"
        const val ACTION_CLOSE_ALL = "com.hyperfloat.action.CLOSE_ALL"
        const val ACTION_REFRESH_PREFS = "com.hyperfloat.action.REFRESH_PREFS"
        const val ACTION_OPEN_GAME_TURBO = "com.hyperfloat.action.OPEN_GAME_TURBO"

        const val EXTRA_PACKAGE = "extra_package"
        const val EXTRA_ACTIVITY = "extra_activity"
        const val EXTRA_LABEL = "extra_label"
        const val EXTRA_TASK_ID = "extra_task_id"
        const val EXTRA_APPLET_TYPE = "extra_applet_type"

        @Volatile
        private var activeInstance: HyperOverlayService? = null

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _activeWindows = MutableStateFlow<List<ActiveWindowSummary>>(emptyList())
        val activeWindows: StateFlow<List<ActiveWindowSummary>> = _activeWindows.asStateFlow()

        private val _activeGame = MutableStateFlow<ActiveGameSession?>(null)
        val activeGame: StateFlow<ActiveGameSession?> = _activeGame.asStateFlow()

        private fun safeDispatch(context: Context, intent: Intent) {
            if (_isRunning.value) {
                runCatching { context.startService(intent) }
                    .onFailure { runCatching { context.startForegroundService(intent) } }
            } else {
                runCatching { context.startForegroundService(intent) }
                    .onFailure {
                        // Fallback when Android 14-16 blocks background FGS start from cold BroadcastReceiver
                        runCatching { context.startService(intent) }
                    }
            }
        }

        fun startService(context: Context) {
            setServiceWanted(context, true)
            val intent = Intent(context, HyperOverlayService::class.java).setAction(ACTION_START)
            safeDispatch(context, intent)
        }

        fun stopService(context: Context) {
            setServiceWanted(context, false)
            val intent = Intent(context, HyperOverlayService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        fun launchApplet(context: Context, applet: AppletType) {
            val intent = Intent(context, HyperOverlayService::class.java).apply {
                action = ACTION_LAUNCH_APPLET
                putExtra(EXTRA_APPLET_TYPE, applet.name)
            }
            safeDispatch(context, intent)
        }

        fun launchApp(context: Context, packageName: String, activityName: String?, label: String, taskId: Int = -1) {
            val running = activeInstance
            if (running != null && Settings.canDrawOverlays(running)) {
                Handler(Looper.getMainLooper()).post {
                    running.hyperWindowManager.launch(
                        LaunchTarget.InstalledApp(packageName, activityName, label, taskId)
                    )
                }
                return
            }
            val intent = Intent(context, HyperOverlayService::class.java).apply {
                action = ACTION_LAUNCH_APP
                putExtra(EXTRA_PACKAGE, packageName)
                putExtra(EXTRA_ACTIVITY, activityName)
                putExtra(EXTRA_LABEL, label)
                putExtra(EXTRA_TASK_ID, taskId)
            }
            safeDispatch(context, intent)
        }

        fun openGameTurboPanel(context: Context) {
            val intent = Intent(context, HyperOverlayService::class.java).setAction(ACTION_OPEN_GAME_TURBO)
            safeDispatch(context, intent)
        }

        fun closeAllWindows(context: Context) {
            if (!_isRunning.value) return
            val intent = Intent(context, HyperOverlayService::class.java).setAction(ACTION_CLOSE_ALL)
            context.startService(intent)
        }

        fun notifyPrefsChanged(context: Context) {
            if (!_isRunning.value) return
            val intent = Intent(context, HyperOverlayService::class.java).setAction(ACTION_REFRESH_PREFS)
            context.startService(intent)
        }

        private const val KEEP_ALIVE_PREFS = "hyperfloat_keepalive"
        private const val KEY_SERVICE_WANTED = "service_wanted"

        fun isServiceWanted(context: Context): Boolean {
            return context.applicationContext
                .getSharedPreferences(KEEP_ALIVE_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_SERVICE_WANTED, true)
        }

        fun setServiceWanted(context: Context, wanted: Boolean) {
            context.applicationContext
                .getSharedPreferences(KEEP_ALIVE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SERVICE_WANTED, wanted)
                .apply()
        }

        fun scheduleRevive(context: Context, delayMs: Long = 800L) {
            val appCtx = context.applicationContext
            val reviveIntent = Intent(appCtx, HyperKeepAliveReceiver::class.java).apply {
                action = HyperKeepAliveReceiver.ACTION_REVIVE_SERVICE
            }
            val pi = PendingIntent.getBroadcast(
                appCtx,
                7701,
                reviveIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager
            val triggerAt = android.os.SystemClock.elapsedRealtime() + delayMs
            runCatching {
                am?.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }.onFailure {
                runCatching { appCtx.sendBroadcast(reviveIntent) }
            }
        }
    }
}

package com.hyperfloat.app.gameturbo

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import com.hyperfloat.app.root.PrivilegedBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

data class ActiveGameSession(
    val packageName: String,
    val gameName: String
)

private data class SavedSystemSnapshot(
    val autoBrightness: String,
    val headsup: String,
    val threeFinger: String,
    val bypassCharge: String,
    val peakRefreshRate: String,
    val minRefreshRate: String,
    val dndPrevFilter: Int,
    val prevOverrideSize: String = "",
    val prevOverrideDensity: String = ""
)

private data class AfkSavedState(
    val peakRefreshRate: String,
    val minRefreshRate: String,
    val applied60Hz: Boolean,
    val appliedBypass: Boolean,
    val prevBypassValue: String
)

/**
 * Orchestrates the entire HyperOS Game Turbo lifecycle:
 * - Auto-detects foreground game launch / exit via Root/Shizuku (or Accessibility)
 * - Snapshots pre-game system state, applies all GameSpace tweaks, and restores cleanly on exit
 * - Manages AFK Screen-Off Farming (AMOLED blackout + temporary 60Hz + temporary Bypass Charging)
 * - Auto-Floats external links & login apps (Facebook / Browser / OAuth) launched from inside a game
 * - Manages Tablet/iPad View (wm size aspect ratio), Floating FPS, Crosshair, Danmaku, Call Overlay, Key Mapper & Post-Game Summary
 * - Provides 1-tap safe disable/restore of stock io.chaldeaprjkt.gamespace via Root!
 */
class GameSessionController(
    private val context: Context,
    private val windowManager: WindowManager,
    val prefsStore: GameTurboPrefsStore,
    private val scope: CoroutineScope,
    private val onAutoFloatExternalApp: (packageName: String, label: String, taskId: Int) -> Unit = { _, _, _ -> },
    private val isPackageCurrentlyFloating: (String) -> Boolean = { false }
) {
    val telemetryEngine = GameTelemetryEngine(context, scope)
    val telemetry: StateFlow<LiveTelemetry> = telemetryEngine.telemetry

    val fpsOverlay = FloatingFpsOverlay(context, windowManager)
    val crosshairOverlay = CustomCrosshairOverlay(context, windowManager)
    val danmakuOverlay = DanmakuOverlay(context, windowManager)
    val callOverlay = MinimalCallOverlay(context, windowManager)
    val summaryOverlay = PostGameSummaryOverlay(context, windowManager)
    val keyMapper = KeyMapperManager(context, windowManager, prefsStore)
    val afkOverlay = AfkScreenOffOverlay(context, windowManager)

    private val _activeSession = MutableStateFlow<ActiveGameSession?>(null)
    val activeSession: StateFlow<ActiveGameSession?> = _activeSession.asStateFlow()

    private val _currentMode = MutableStateFlow(prefsStore.current.defaultMode)
    val currentMode: StateFlow<GamePerformanceMode> = _currentMode.asStateFlow()

    private var monitorJob: Job? = null
    private var telemetryObserverJob: Job? = null
    private var danmakuJob: Job? = null
    private var snapshot: SavedSystemSnapshot? = null
    private var afkSavedState: AfkSavedState? = null
    private var afkWakeLock: PowerManager.WakeLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var heatWarnedInSession = false

    @Volatile
    private var activeGameTaskId: Int = -1

    @Volatile
    private var autoFloatGraceUntilMs: Long = 0L

    private val autoFloatInFlight = AtomicBoolean(false)
    private val autoFloatCooldownUntil = ConcurrentHashMap<String, Long>()
    private var cachedBrowserPackages: Set<String> = emptySet()
    private var cachedLauncherPackages: Set<String> = emptySet()
    private var cachedPackagesLoadedAtMs: Long = 0L

    @Volatile
    private var sizeOverrideApplied = false

    @Volatile
    private var densityOverrideApplied = false

    private val displayOverrideApplied: Boolean
        get() = sizeOverrideApplied || densityOverrideApplied

    private var onTelemetryTick: ((LiveTelemetry) -> Unit)? = null

    private val callMonitor = GameCallMonitor(
        context = context,
        onRinging = {
            if (_activeSession.value != null) {
                callOverlay.showIncomingCall(prefsStore.current.callMode)
            }
        },
        onCallIdleOrOffhook = {
            callOverlay.hide()
        }
    )

    fun start(onTelemetryUpdate: (LiveTelemetry) -> Unit) {
        onTelemetryTick = onTelemetryUpdate
        // Safety recovery: if a previous crash left our wm size/density override behind, restore immediately
        scope.launch(Dispatchers.IO) {
            runShell(
                "if [ -f $WM_OVERRIDE_MARKER ]; then wm size reset; wm density reset; rm -f $WM_OVERRIDE_MARKER; fi"
            )
            refreshPackageCategoryCaches()
        }
        startObservers()
        startForegroundPolling()
    }

    fun stop() {
        monitorJob?.cancel()
        telemetryObserverJob?.cancel()
        danmakuJob?.cancel()
        if (afkOverlay.isActive) {
            exitAfkScreenOffMode()
        }
        if (_activeSession.value != null) {
            exitGameSession(showSummary = false)
        } else if (displayOverrideApplied) {
            sizeOverrideApplied = false
            densityOverrideApplied = false
            resetDisplayOverrideStatic()
        }
        fpsOverlay.hide()
        crosshairOverlay.hide()
        danmakuOverlay.hide()
        callOverlay.hide()
        summaryOverlay.hide()
        keyMapper.destroy()
        callMonitor.stop()
    }

    fun onPrefsUpdated() {
        val prefs = prefsStore.current
        val active = _activeSession.value != null
        crosshairOverlay.update(prefs.crosshair, active)
        HyperNotificationListener.danmakuActive = active && prefs.danmakuEnabled
        if (active) {
            if (prefs.showFloatingFps && !afkOverlay.isActive) fpsOverlay.show() else fpsOverlay.hide()
            scope.launch(Dispatchers.IO) {
                if (prefs.viewMode != GameViewMode.DEFAULT || prefs.gameDpiOverride > 0) {
                    applyDisplayOverrideInternal(prefs.viewMode, prefs.gameDpiOverride)
                } else if (displayOverrideApplied) {
                    restoreDisplayOverrideInternal(snapshot)
                }
            }
        }
    }

    private fun startObservers() {
        telemetryObserverJob?.cancel()
        telemetryObserverJob = scope.launch(Dispatchers.Main.immediate) {
            telemetry.collect { t ->
                fpsOverlay.update(t)
                afkOverlay.updateTelemetry(t)
                onTelemetryTick?.invoke(t)

                // Thermal Heat Warning check
                val prefs = prefsStore.current
                if (_activeSession.value != null && !heatWarnedInSession && t.batteryTempC >= prefs.heatWarningTempC) {
                    heatWarnedInSession = true
                    HyperNotificationListener.emitSystemBanner(
                        "Peringatan Suhu",
                        String.format(Locale.US, "Suhu %.1f°C! %s", t.batteryTempC, if (prefs.heatAutoBatteryMode) "Beralih ke mode Hemat." else "")
                    )
                    if (prefs.heatAutoBatteryMode) {
                        setPerformanceMode(GamePerformanceMode.BATTERY)
                    }
                }
            }
        }

        danmakuJob?.cancel()
        danmakuJob = scope.launch(Dispatchers.Main.immediate) {
            HyperNotificationListener.messages.collect { msg ->
                if (_activeSession.value != null && prefsStore.current.danmakuEnabled && !afkOverlay.isActive) {
                    danmakuOverlay.postDanmaku(msg)
                }
            }
        }
    }

    private fun startForegroundPolling() {
        monitorJob?.cancel()
        monitorJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                if (prefsStore.current.enabled) {
                    val topPkg = PrivilegedBridge.getDisplayService()?.let { svc ->
                        runCatching { svc.getTopPackageName() }.getOrDefault("")
                    }.orEmpty()

                    if (topPkg.isNotBlank() && topPkg != context.packageName) {
                        val isGame = isRegisteredGame(topPkg)
                        val current = _activeSession.value
                        if (isGame && current?.packageName != topPkg) {
                            val label = resolveAppLabel(topPkg)
                            withContext(Dispatchers.Main.immediate) {
                                enterGameSession(topPkg, label)
                            }
                        } else if (!isGame && current != null) {
                            // First try Auto-Float if the game opened a link / browser / FB login app!
                            if (prefsStore.current.autoFloatGameLinks && tryAutoFloatExternalPackage(topPkg, current)) {
                                delay(1200L)
                                continue
                            }
                            // Wait during grace period right after an auto-float transition
                            if (SystemClock.elapsedRealtime() < autoFloatGraceUntilMs) {
                                delay(1000L)
                                continue
                            }
                            // Ignore brief system overlays like SystemUI / PermissionController
                            val isSystemTransient = topPkg == "com.android.systemui" ||
                                topPkg.contains("permissioncontroller") ||
                                topPkg.contains("incallui")
                            if (!isSystemTransient) {
                                withContext(Dispatchers.Main.immediate) {
                                    exitGameSession(showSummary = prefsStore.current.showPostGameSummary)
                                }
                            }
                        }
                    }
                } else if (_activeSession.value != null) {
                    withContext(Dispatchers.Main.immediate) {
                        exitGameSession(showSummary = false)
                    }
                }
                delay(2000L)
            }
        }
    }

    fun isRegisteredGame(packageName: String): Boolean {
        val prefs = prefsStore.current
        if (packageName in prefs.excludedGamePackages) return false
        if (packageName in prefs.customGamePackages) return true
        if (!prefs.autoDetectGames) return false
        return runCatching {
            val ai = context.packageManager.getApplicationInfo(packageName, 0)
            ai.category == ApplicationInfo.CATEGORY_GAME
        }.getOrDefault(false)
    }

    private fun resolveAppLabel(packageName: String): String {
        return runCatching {
            val ai = context.packageManager.getApplicationInfo(packageName, 0)
            context.packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(packageName.substringAfterLast('.'))
    }

    @Suppress("DEPRECATION")
    private fun enterGameSession(packageName: String, gameName: String) {
        if (_activeSession.value != null) exitGameSession(showSummary = false)

        val prefs = prefsStore.current
        _activeSession.value = ActiveGameSession(packageName, gameName)
        _currentMode.value = prefs.defaultMode
        heatWarnedInSession = false
        activeGameTaskId = -1

        keyMapper.activeGamePackage = packageName
        HyperNotificationListener.danmakuActive = prefs.danmakuEnabled
        telemetryEngine.startSession()
        callMonitor.start()

        if (prefs.showFloatingFps) fpsOverlay.show()
        crosshairOverlay.update(prefs.crosshair, gameActive = true)

        if (prefs.stayAwake) {
            runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "HyperFloat:GameStayAwake")
                wakeLock?.acquire(4 * 60 * 60 * 1000L)
            }
        }

        scope.launch(Dispatchers.IO) {
            activeGameTaskId = findLiveTaskId(packageName)
            refreshPackageCategoryCaches()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val prevDnd = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL

            val prevOverrideSize = parseWmOverrideValue(runShell("wm size"))
            val prevOverrideDensity = parseWmOverrideValue(runShell("wm density"))

            snapshot = SavedSystemSnapshot(
                autoBrightness = runShell("settings get system screen_brightness_mode"),
                headsup = runShell("settings get global heads_up_notifications_enabled"),
                threeFinger = runShell("settings get system three_fingers_swipe_action"),
                bypassCharge = runShell("settings get system bypass_charge_enabled"),
                peakRefreshRate = runShell("settings get system peak_refresh_rate"),
                minRefreshRate = runShell("settings get system min_refresh_rate"),
                dndPrevFilter = prevDnd,
                prevOverrideSize = prevOverrideSize,
                prevOverrideDensity = prevOverrideDensity
            )

            // Apply per-session system tweaks via Root / Shizuku
            applyGameModeCommand(packageName, prefs.defaultMode, prefs.useAngleDriver)

            if (prefs.viewMode != GameViewMode.DEFAULT || prefs.gameDpiOverride > 0) {
                applyDisplayOverrideInternal(prefs.viewMode, prefs.gameDpiOverride)
            }
            if (prefs.disableAutoBrightness) {
                runShell("settings put system screen_brightness_mode 0")
            }
            if (prefs.danmakuEnabled) {
                runShell("settings put global heads_up_notifications_enabled 0")
            }
            if (prefs.disableThreeFingerScreenshot) {
                runShell("settings put system three_fingers_swipe_action 0")
            }
            if (prefs.bypassCharging) {
                setBypassChargingSystem(true)
            }
            if (prefs.touchBoost) {
                runShell("setprop persist.sys.touchboost_enable 1")
            }
            if (prefs.refreshRateLockHz > 0) {
                runShell("settings put system peak_refresh_rate ${prefs.refreshRateLockHz}.0")
                runShell("settings put system min_refresh_rate ${prefs.refreshRateLockHz}.0")
            }
            if (prefs.autoDnd && nm?.isNotificationPolicyAccessGranted == true) {
                runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY) }
            }
            if (prefs.boostMemoryOnLaunch) {
                freeBackgroundMemoryMb()
            }
            if (prefs.clearCacheOnLaunch) {
                runShell("rm -rf /data/data/$packageName/cache/* /data/user/0/$packageName/cache/*")
            }
        }

        val viewTag = if (prefs.viewMode != GameViewMode.DEFAULT) " • ${prefs.viewMode.shortLabel}" else ""
        HyperNotificationListener.emitSystemBanner("Game Turbo Aktif", "$gameName • ${prefs.defaultMode.label}$viewTag")
    }

    private fun exitGameSession(showSummary: Boolean) {
        val session = _activeSession.value ?: return
        val summary = telemetryEngine.buildSessionSummary(session.gameName, session.packageName)

        if (afkOverlay.isActive) {
            exitAfkScreenOffMode()
        }

        _activeSession.value = null
        activeGameTaskId = -1
        keyMapper.activeGamePackage = null
        keyMapper.closeEditor()
        HyperNotificationListener.danmakuActive = false

        telemetryEngine.stop()
        callMonitor.stop()
        fpsOverlay.hide()
        crosshairOverlay.hide()
        danmakuOverlay.hide()
        callOverlay.hide()

        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null

        val saved = snapshot
        snapshot = null
        scope.launch(Dispatchers.IO) {
            if (displayOverrideApplied) {
                restoreDisplayOverrideInternal(saved)
            }
            if (saved != null) {
                restoreSetting("system", "screen_brightness_mode", saved.autoBrightness)
                restoreSetting("global", "heads_up_notifications_enabled", saved.headsup)
                restoreSetting("system", "three_fingers_swipe_action", saved.threeFinger)
                if (prefsStore.current.bypassCharging) setBypassChargingSystem(false)
                restoreSetting("system", "bypass_charge_enabled", saved.bypassCharge)
                restoreSetting("system", "peak_refresh_rate", saved.peakRefreshRate)
                restoreSetting("system", "min_refresh_rate", saved.minRefreshRate)
                if (prefsStore.current.touchBoost) {
                    runShell("setprop persist.sys.touchboost_enable 0")
                }
                if (prefsStore.current.autoDnd) {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    if (nm?.isNotificationPolicyAccessGranted == true) {
                        runCatching { nm.setInterruptionFilter(saved.dndPrevFilter) }
                    }
                }
            }
        }

        if (showSummary && summary.durationSec >= 5L) {
            summaryOverlay.show(summary)
        }
    }

    // -------------------------------------------------------------------------
    // AFK SCREEN-OFF FARMING (AMOLED BLACKOUT + TEMP 60HZ + TEMP BYPASS CHARGING)
    // -------------------------------------------------------------------------
    @Suppress("DEPRECATION")
    fun enterAfkScreenOffMode(hapticsEnabled: Boolean) {
        if (afkOverlay.isActive) return
        val prefs = prefsStore.current
        val apply60 = prefs.afkAuto60Hz
        val applyBypass = prefs.afkAutoBypassCharging && !prefs.bypassCharging

        // Hide floating FPS pill while AFK so 100% of AMOLED pixels go pitch black
        fpsOverlay.hide()

        // Ensure WakeLock stays held even if user triggered AFK outside a registered game
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            afkWakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "HyperFloat:AfkFarming")
            afkWakeLock?.acquire(6 * 60 * 60 * 1000L)
        }

        scope.launch(Dispatchers.IO) {
            val prevPeak = if (apply60) runShell("settings get system peak_refresh_rate") else ""
            val prevMin = if (apply60) runShell("settings get system min_refresh_rate") else ""
            val prevBypass = if (applyBypass) runShell("settings get system bypass_charge_enabled") else ""

            afkSavedState = AfkSavedState(
                peakRefreshRate = prevPeak,
                minRefreshRate = prevMin,
                applied60Hz = apply60,
                appliedBypass = applyBypass,
                prevBypassValue = prevBypass
            )

            if (apply60) {
                runShell("settings put system peak_refresh_rate 60.0")
                runShell("settings put system min_refresh_rate 60.0")
            }
            if (applyBypass) {
                setBypassChargingSystem(true)
            }
        }

        afkOverlay.show(
            gameName = _activeSession.value?.gameName,
            is60HzActive = apply60,
            isBypassActive = prefs.afkAutoBypassCharging || prefs.bypassCharging,
            haptics = hapticsEnabled,
            onUnlock = { exitAfkScreenOffMode() }
        )
    }

    fun exitAfkScreenOffMode() {
        afkOverlay.hide(notifyCallback = false)
        runCatching {
            if (afkWakeLock?.isHeld == true) afkWakeLock?.release()
        }
        afkWakeLock = null

        val savedAfk = afkSavedState
        afkSavedState = null
        if (savedAfk != null) {
            scope.launch(Dispatchers.IO) {
                if (savedAfk.applied60Hz) {
                    restoreSetting("system", "peak_refresh_rate", savedAfk.peakRefreshRate)
                    restoreSetting("system", "min_refresh_rate", savedAfk.minRefreshRate)
                }
                if (savedAfk.appliedBypass && !prefsStore.current.bypassCharging) {
                    setBypassChargingSystem(false)
                    restoreSetting("system", "bypass_charge_enabled", savedAfk.prevBypassValue)
                }
            }
        }

        if (_activeSession.value != null && prefsStore.current.showFloatingFps) {
            fpsOverlay.show()
        }
    }

    // -------------------------------------------------------------------------
    // AUTO-FLOAT EXTERNAL LINKS & OAUTH LOGIN APPS WHILE GAMING
    // -------------------------------------------------------------------------
    fun onWindowStateChanged(packageName: String) {
        val current = _activeSession.value ?: return
        val prefs = prefsStore.current
        if (!prefs.enabled || !prefs.autoFloatGameLinks) return
        if (!isEligibleForAutoFloat(packageName, current.packageName, prefs)) return

        scope.launch(Dispatchers.IO) {
            tryAutoFloatExternalPackage(packageName, current)
        }
    }

    fun suppressAutoFloat(packageName: String, durationMs: Long = 10_000L) {
        autoFloatCooldownUntil[packageName] = SystemClock.elapsedRealtime() + durationMs
    }

    private fun isEligibleForAutoFloat(pkg: String, activeGamePkg: String, prefs: GameTurboPrefs): Boolean {
        if (pkg.isBlank() || pkg == activeGamePkg || pkg == context.packageName) return false
        if (isRegisteredGame(pkg)) return false
        if (isPackageCurrentlyFloating(pkg)) return false

        val now = SystemClock.elapsedRealtime()
        val cool = autoFloatCooldownUntil[pkg] ?: 0L
        if (now < cool) return false

        if (isSystemOrLauncherPackage(pkg)) return false
        if (prefs.autoFloatAllAppsFromGame) return true
        return isBrowserOrLoginPackage(pkg)
    }

    private fun tryAutoFloatExternalPackage(pkg: String, session: ActiveGameSession): Boolean {
        val prefs = prefsStore.current
        if (!isEligibleForAutoFloat(pkg, session.packageName, prefs)) return false
        if (!autoFloatInFlight.compareAndSet(false, true)) return false

        try {
            val targetTaskId = findLiveTaskId(pkg)
            val gameTaskId = findLiveTaskId(session.packageName).takeIf { it > 0 } ?: activeGameTaskId
            // CRITICAL: Only move genuine standalone tasks (never touch dialogs/CustomTabs inside the game's own task!)
            if (targetTaskId <= 0 || targetTaskId == gameTaskId) {
                return false
            }

            val now = SystemClock.elapsedRealtime()
            autoFloatGraceUntilMs = now + 4500L
            autoFloatCooldownUntil[pkg] = now + 6500L

            // Bring the game right back to fullscreen on Display 0
            if (gameTaskId > 0) {
                runShell("__BRING_TASK_FRONT__:${session.packageName}:$gameTaskId")
            }

            val label = resolveAppLabel(pkg)
            scope.launch(Dispatchers.Main.immediate) {
                onAutoFloatExternalApp(pkg, label, targetTaskId)
                HyperNotificationListener.emitSystemBanner("Auto-Float Link", "$label dibuka mengambang")
            }
            return true
        } finally {
            autoFloatInFlight.set(false)
        }
    }

    private fun findLiveTaskId(packageName: String): Int {
        val out = runShell("__GET_TASK_ID__:$packageName").trim()
        return out.toIntOrNull() ?: -1
    }

    private fun refreshPackageCategoryCaches() {
        val now = SystemClock.elapsedRealtime()
        if (now - cachedPackagesLoadedAtMs < 5 * 60 * 1000L && cachedBrowserPackages.isNotEmpty()) return
        cachedPackagesLoadedAtMs = now
        val pm = context.packageManager

        val browsers = runCatching {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                .addCategory(Intent.CATEGORY_BROWSABLE)
            pm.queryIntentActivities(webIntent, PackageManager.MATCH_ALL)
                .mapNotNull { it.activityInfo?.packageName }
                .filter { it != context.packageName && !it.contains("resolver") }
                .toSet()
        }.getOrDefault(emptySet())

        val launchers = runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            pm.queryIntentActivities(homeIntent, PackageManager.MATCH_ALL)
                .mapNotNull { it.activityInfo?.packageName }
                .toSet()
        }.getOrDefault(emptySet())

        cachedBrowserPackages = browsers
        cachedLauncherPackages = launchers
    }

    private fun isSystemOrLauncherPackage(pkg: String): Boolean {
        if (pkg in cachedLauncherPackages) return true
        val lower = pkg.lowercase(Locale.ROOT)
        return lower == "android" ||
            lower == "com.android.systemui" ||
            lower == "com.android.settings" ||
            lower == "com.libremobileos.freeform" ||
            lower == STOCK_GAMESPACE_PKG ||
            lower.contains("launcher") ||
            lower.contains("trebuchet") ||
            lower.contains("inputmethod") ||
            lower.contains("keyboard") ||
            lower.contains("gboard") ||
            lower.contains("permissioncontroller") ||
            lower.contains("packageinstaller") ||
            lower.contains("incallui") ||
            lower.contains("telecom") ||
            lower.contains("dialer") ||
            lower.contains("gms") ||
            lower.contains("vending")
    }

    private fun isBrowserOrLoginPackage(pkg: String): Boolean {
        if (pkg in cachedBrowserPackages) return true
        val lower = pkg.lowercase(Locale.ROOT)
        if (pkg in KNOWN_LINK_AND_LOGIN_PACKAGES) return true
        return lower.contains("browser") || lower.contains("chrome") || lower.contains("firefox")
    }

    // -------------------------------------------------------------------------
    // LIVE PANEL CONTROLS
    // -------------------------------------------------------------------------
    fun setPerformanceMode(mode: GamePerformanceMode) {
        _currentMode.value = mode
        prefsStore.update { it.copy(defaultMode = mode) }
        val pkg = _activeSession.value?.packageName ?: return
        scope.launch(Dispatchers.IO) {
            applyGameModeCommand(pkg, mode, prefsStore.current.useAngleDriver)
        }
    }

    fun setScreenBrightness(value: Int) {
        scope.launch(Dispatchers.IO) {
            if (Settings.System.canWrite(context)) {
                runCatching {
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
                }
            } else {
                runShell("settings put system screen_brightness_mode 0 && settings put system screen_brightness $value")
            }
        }
    }

    fun boostMemoryNow() {
        scope.launch(Dispatchers.IO) {
            val freedMb = freeBackgroundMemoryMb()
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Boost RAM: ${freedMb.coerceAtLeast(18)} MB dibebaskan", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun toggleBypassCharging() {
        val next = !prefsStore.current.bypassCharging
        prefsStore.update { it.copy(bypassCharging = next) }
        scope.launch(Dispatchers.IO) { setBypassChargingSystem(next) }
    }

    fun toggleDanmaku() {
        val next = !prefsStore.current.danmakuEnabled
        prefsStore.update { it.copy(danmakuEnabled = next) }
        HyperNotificationListener.danmakuActive = (_activeSession.value != null) && next
        scope.launch(Dispatchers.IO) {
            runShell("settings put global heads_up_notifications_enabled ${if (next) 0 else 1}")
        }
    }

    fun toggleFloatingFps() {
        val next = !prefsStore.current.showFloatingFps
        prefsStore.update { it.copy(showFloatingFps = next) }
        if (next) fpsOverlay.show() else fpsOverlay.hide()
    }

    fun toggleCrosshair() {
        val next = !prefsStore.current.crosshair.enabled
        prefsStore.update { it.copy(crosshair = it.crosshair.copy(enabled = next)) }
        crosshairOverlay.update(prefsStore.current.crosshair, gameActive = true)
    }

    fun openKeyMapperEditor() {
        val pkg = _activeSession.value?.packageName ?: "global_game_profile"
        keyMapper.openEditor(pkg)
    }

    fun cycleRefreshRateLock() {
        val options = listOf(0, 60, 90, 120)
        val idx = options.indexOf(prefsStore.current.refreshRateLockHz).coerceAtLeast(0)
        val nextHz = options[(idx + 1) % options.size]
        prefsStore.update { it.copy(refreshRateLockHz = nextHz) }
        scope.launch(Dispatchers.IO) {
            if (nextHz == 0) {
                runShell("settings delete system min_refresh_rate && settings put system peak_refresh_rate 120.0")
            } else {
                runShell("settings put system peak_refresh_rate ${nextHz}.0 && settings put system min_refresh_rate ${nextHz}.0")
            }
        }
    }

    @Volatile
    var isScreenRecording: Boolean = false
        private set

    fun toggleScreenRecording() {
        if (isScreenRecording) {
            isScreenRecording = false
            scope.launch(Dispatchers.IO) {
                runShell("pkill -INT screenrecord || killall -2 screenrecord")
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Rekaman layar disimpan ke Movies/", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            isScreenRecording = true
            scope.launch(Dispatchers.IO) {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val outPath = "/sdcard/Movies/HyperTurbo_$stamp.mp4"
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Merekam layar dimulai (maks 3 menit)...", Toast.LENGTH_SHORT).show()
                }
                runShell("mkdir -p /sdcard/Movies && (screenrecord --time-limit 180 $outPath >/dev/null 2>&1 &)")
            }
        }
    }

    fun toggleDnd() {
        val next = !prefsStore.current.autoDnd
        prefsStore.update { it.copy(autoDnd = next) }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm?.isNotificationPolicyAccessGranted == true) {
            runCatching {
                nm.setInterruptionFilter(
                    if (next) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    else NotificationManager.INTERRUPTION_FILTER_ALL
                )
            }
        } else {
            scope.launch(Dispatchers.IO) {
                runShell("cmd notification set_dnd ${if (next) "priority" else "off"}")
            }
        }
    }

    fun toggleTouchBoost() {
        val next = !prefsStore.current.touchBoost
        prefsStore.update { it.copy(touchBoost = next) }
        val v = if (next) 1 else 0
        scope.launch(Dispatchers.IO) {
            runShell("setprop persist.sys.touchboost_enable $v")
        }
    }

    fun toggleBrightnessLock() {
        val next = !prefsStore.current.disableAutoBrightness
        prefsStore.update { it.copy(disableAutoBrightness = next) }
        val mode = if (next) 0 else 1
        scope.launch(Dispatchers.IO) {
            if (Settings.System.canWrite(context)) {
                runCatching {
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
                }
            } else {
                runShell("settings put system screen_brightness_mode $mode")
            }
        }
    }

    fun captureScreenshot() {
        scope.launch(Dispatchers.IO) {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outPath = "/sdcard/Pictures/Screenshots/HyperTurbo_$stamp.png"
            runShell("mkdir -p /sdcard/Pictures/Screenshots && screencap -p $outPath")
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Screenshot disimpan ke Pictures/Screenshots", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun setGameViewMode(mode: GameViewMode) {
        prefsStore.update { it.copy(viewMode = mode) }
        val dpi = prefsStore.current.gameDpiOverride
        scope.launch(Dispatchers.IO) {
            if (PrivilegedBridge.getDisplayService() == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Butuh Root / Shizuku aktif untuk ubah rasio layar", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            if (mode == GameViewMode.DEFAULT && dpi == 0) {
                restoreDisplayOverrideInternal(snapshot, forceReset = true)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Layar kembali normal (Asli)", Toast.LENGTH_SHORT).show()
                }
            } else {
                val appliedRes = applyDisplayOverrideInternal(mode, dpi)
                withContext(Dispatchers.Main) {
                    val msg = if (appliedRes != null) {
                        "${mode.label} aktif ($appliedRes) • tombol tetap 1:1"
                    } else {
                        "${mode.label} diterapkan"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun applyDisplayOverrideInternal(mode: GameViewMode, gameDpi: Int): String? {
        val svc = PrivilegedBridge.getDisplayService() ?: return null
        var appliedRes: String? = null

        if (mode != GameViewMode.DEFAULT) {
            val physical = parsePhysicalDisplaySize(runShell("wm size"))
            if (physical != null) {
                val (physShort, physLong) = physical
                // Keep physShort 1:1 with native panel height in landscape so UI/buttons stay 1:1 physical size
                // and GPU renders fewer pixels (higher FPS + cooler) while widening vertical camera FoV!
                val rawTargetLong = (physShort * mode.aspectRatio).roundToInt()
                val evenTargetLong = ((rawTargetLong / 2) * 2).coerceIn(physShort, physLong)
                if (evenTargetLong < physLong) {
                    val resStr = "${physShort}x${evenTargetLong}"
                    runCatching { svc.runShellCommand("wm size $resStr") }
                    appliedRes = resStr
                    sizeOverrideApplied = true
                }
            }
        } else if (sizeOverrideApplied) {
            val prevSize = snapshot?.prevOverrideSize.orEmpty()
            if (prevSize.isBlank()) {
                runShell("wm size reset")
            } else {
                runShell("wm size $prevSize")
            }
            sizeOverrideApplied = false
        }

        if (gameDpi > 0) {
            val clampedDpi = gameDpi.coerceIn(280, 540)
            runCatching { svc.runShellCommand("wm density $clampedDpi") }
            densityOverrideApplied = true
        } else if (densityOverrideApplied) {
            val prevDpi = snapshot?.prevOverrideDensity.orEmpty()
            if (prevDpi.isBlank()) {
                runShell("wm density reset")
            } else {
                runShell("wm density $prevDpi")
            }
            densityOverrideApplied = false
        }

        if (displayOverrideApplied) {
            runShell("touch $WM_OVERRIDE_MARKER")
        } else {
            runShell("rm -f $WM_OVERRIDE_MARKER")
        }
        return appliedRes
    }

    private fun restoreDisplayOverrideInternal(saved: SavedSystemSnapshot?, forceReset: Boolean = false) {
        val hadSize = sizeOverrideApplied || forceReset
        val hadDensity = densityOverrideApplied || forceReset
        sizeOverrideApplied = false
        densityOverrideApplied = false

        val prevSize = saved?.prevOverrideSize.orEmpty()
        val prevDpi = saved?.prevOverrideDensity.orEmpty()
        if (hadSize) {
            if (prevSize.isBlank()) runShell("wm size reset") else runShell("wm size $prevSize")
        }
        if (hadDensity) {
            if (prevDpi.isBlank()) runShell("wm density reset") else runShell("wm density $prevDpi")
        }
        runShell("rm -f $WM_OVERRIDE_MARKER")
    }

    private fun parsePhysicalDisplaySize(wmSizeOutput: String): Pair<Int, Int>? {
        val m = Regex("""Physical\s+size:\s*(\d+)x(\d+)""", RegexOption.IGNORE_CASE).find(wmSizeOutput)
            ?: return null
        val a = m.groupValues[1].toIntOrNull() ?: return null
        val b = m.groupValues[2].toIntOrNull() ?: return null
        if (a <= 0 || b <= 0) return null
        return Pair(minOf(a, b), maxOf(a, b))
    }

    private fun parseWmOverrideValue(wmOutput: String): String {
        val m = Regex("""Override\s+(?:size|density):\s*([0-9xX]+)""", RegexOption.IGNORE_CASE).find(wmOutput)
        return m?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun applyGameModeCommand(pkg: String, mode: GamePerformanceMode, useAngle: Boolean) {
        runShell("cmd game mode ${mode.cmdName} $pkg")
        if (useAngle) {
            runShell("device_config put game_overlay $pkg mode=${mode.gameManagerMode},useAngle=true")
        }
    }

    private fun setBypassChargingSystem(enable: Boolean) {
        val v = if (enable) 1 else 0
        runShell("settings put system bypass_charge_enabled $v")
        // Also try common Xiaomi / Qualcomm / MTK kernel bypass nodes via Root
        val chargeSuspend = if (enable) 1 else 0
        val chargeEnable = if (enable) 0 else 1
        runShell(
            "if [ -w /sys/class/power_supply/battery/input_suspend ]; then echo $chargeSuspend > /sys/class/power_supply/battery/input_suspend; " +
                "elif [ -w /sys/class/power_supply/battery/charging_enabled ]; then echo $chargeEnable > /sys/class/power_supply/battery/charging_enabled; fi"
        )
    }

    private fun freeBackgroundMemoryMb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
        val before = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
        val activeGame = _activeSession.value?.packageName
        am.runningAppProcesses?.forEach { proc ->
            if (proc.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                val pkg = proc.pkgList?.firstOrNull() ?: proc.processName
                if (pkg != context.packageName && pkg != activeGame) {
                    runCatching { am.killBackgroundProcesses(pkg) }
                }
            }
        }
        runShell("am kill-all")
        val after = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
        return ((after - before) / (1024L * 1024L)).coerceAtLeast(0L)
    }

    private fun restoreSetting(namespace: String, key: String, original: String) {
        val trimmed = original.trim()
        if (trimmed.isEmpty() || trimmed == "null") {
            runShell("settings delete $namespace $key")
        } else {
            runShell("settings put $namespace $key $trimmed")
        }
    }

    private fun runShell(cmd: String): String {
        val svc = PrivilegedBridge.getDisplayService() ?: return ""
        return runCatching { svc.runShellCommand(cmd) }.getOrDefault("")
    }

    companion object {
        const val STOCK_GAMESPACE_PKG = "io.chaldeaprjkt.gamespace"
        const val WM_OVERRIDE_MARKER = "/data/local/tmp/.hyperfloat_wm_override"

        private val KNOWN_LINK_AND_LOGIN_PACKAGES = setOf(
            "com.facebook.katana",
            "com.facebook.lite",
            "com.facebook.orca",
            "com.discord",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.thunderdog.challegram",
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.twitter.android",
            "com.instagram.android",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.google.android.youtube",
            "jp.naver.line.android",
            "com.vkontakte.android",
            "com.tencent.mm",
            "com.tencent.mobileqq"
        )

        fun resetDisplayOverrideStatic(): Boolean {
            val svc = PrivilegedBridge.getDisplayService() ?: return false
            return runCatching {
                svc.runShellCommand("wm size reset; wm density reset; rm -f $WM_OVERRIDE_MARKER")
                true
            }.getOrDefault(false)
        }

        fun isStockGameSpaceInstalled(context: Context): Boolean {
            return runCatching {
                context.packageManager.getApplicationInfo(STOCK_GAMESPACE_PKG, PackageManager.MATCH_DISABLED_COMPONENTS)
                true
            }.getOrDefault(false)
        }

        fun isStockGameSpaceEnabled(context: Context): Boolean {
            return runCatching {
                val ai = context.packageManager.getApplicationInfo(STOCK_GAMESPACE_PKG, PackageManager.MATCH_DISABLED_COMPONENTS)
                ai.enabled
            }.getOrDefault(false)
        }

        fun disableStockGameSpace(): Boolean {
            val svc = PrivilegedBridge.getDisplayService() ?: return false
            val out = runCatching {
                svc.runShellCommand("pm disable-user --user 0 $STOCK_GAMESPACE_PKG")
            }.getOrDefault("")
            return out.contains("disabled", ignoreCase = true)
        }

        fun restoreStockGameSpace(): Boolean {
            val svc = PrivilegedBridge.getDisplayService() ?: return false
            val out = runCatching {
                svc.runShellCommand("pm enable $STOCK_GAMESPACE_PKG")
            }.getOrDefault("")
            return out.contains("enabled", ignoreCase = true)
        }
    }
}

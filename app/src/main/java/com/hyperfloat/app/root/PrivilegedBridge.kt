package com.hyperfloat.app.root

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.hyperfloat.app.model.BackendMode
import com.hyperfloat.app.shizuku.IHyperDisplayService
import com.hyperfloat.app.shizuku.ShizukuBridge
import com.hyperfloat.app.shizuku.ShizukuStatus
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class RootStatus(val label: String) {
    UNKNOWN("Belum diperiksa"),
    CHECKING("Memeriksa akses Root..."),
    BINDING("Menghubungkan RootService (UID 0)..."),
    CONNECTED("Root Aktif (UID 0 — Prioritas Utama)"),
    DENIED("Akses Root ditolak / tidak tersedia")
}

enum class ActiveBackend(val label: String) {
    NONE("Belum terhubung (Mode Applet & Freeform)"),
    ROOT("Aktif via ROOT (Prioritas #1)"),
    SHIZUKU("Aktif via Shizuku (Cadangan #2)")
}

data class PrivilegedState(
    val mode: BackendMode = BackendMode.AUTO_ROOT_FIRST,
    val rootStatus: RootStatus = RootStatus.UNKNOWN,
    val shizukuStatus: ShizukuStatus = ShizukuStatus.NOT_RUNNING,
    val activeBackend: ActiveBackend = ActiveBackend.NONE
)

/**
 * Unified privileged VirtualDisplay & input-injection bridge.
 *
 * Priority order (in AUTO_ROOT_FIRST):
 *   1. Root via libsu RootService (UID 0 — Magisk / KernelSU / SukiSU / APatch)
 *   2. Shizuku UserService (UID 2000 — fallback when Root is unavailable)
 */
object PrivilegedBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(PrivilegedState())
    val state: StateFlow<PrivilegedState> = _state.asStateFlow()

    private val _permissionsTick = MutableStateFlow(0)
    val permissionsTick: StateFlow<Int> = _permissionsTick.asStateFlow()

    @Volatile
    private var rootDisplayService: IHyperDisplayService? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var autoSetupCompleted = false

    private var shizukuObserverStarted = false
    private var rootBindInFlight = false
    private var rootRetryAttempt = 0
    private val retryDelaysMs = longArrayOf(4000L, 8000L, 15000L, 25000L)

    private val rootBindTimeoutRunnable = Runnable {
        if (rootBindInFlight && !isRootConnected()) {
            rootBindInFlight = false
            scope.launch(Dispatchers.IO) { evictNonRootCachedShell() }
            updateRootStatus(RootStatus.DENIED)
            scheduleRootRetry()
        }
    }

    private val rootRetryRunnable = Runnable {
        val ctx = appContext ?: return@Runnable
        val mode = _state.value.mode
        if (mode != BackendMode.SHIZUKU_ONLY && !isRootConnected()) {
            checkAndBindRoot(ctx, forceReprobe = true)
        }
    }

    private val rootConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            mainHandler.removeCallbacks(rootBindTimeoutRunnable)
            mainHandler.removeCallbacks(rootRetryRunnable)
            rootBindInFlight = false
            rootRetryAttempt = 0
            if (service != null && service.pingBinder()) {
                val binder = IHyperDisplayService.Stub.asInterface(service)
                rootDisplayService = binder
                updateRootStatus(RootStatus.CONNECTED)
                if (!autoSetupCompleted) {
                    autoSetupCompleted = true
                    scope.launch(Dispatchers.IO) {
                        runCatching { binder.runShellCommand("__AUTO_GRANT_ALL__") }
                        _permissionsTick.value = _permissionsTick.value + 1
                    }
                } else {
                    silenceAnnoyingNotifications()
                }
            } else {
                rootDisplayService = null
                updateRootStatus(RootStatus.DENIED)
                scheduleRootRetry()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mainHandler.removeCallbacks(rootBindTimeoutRunnable)
            rootBindInFlight = false
            rootDisplayService = null
            updateRootStatus(RootStatus.UNKNOWN)
            scheduleRootRetry(immediateMs = 2500L)
        }
    }

    fun silenceAnnoyingNotifications() {
        val svc = getDisplayService() ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { svc.runShellCommand("__SILENCE_NOTIFS__") }
        }
    }

    fun runAutoGrantAll() {
        val svc = getDisplayService() ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { svc.runShellCommand("__AUTO_GRANT_ALL__") }
            _permissionsTick.value = _permissionsTick.value + 1
        }
    }

    fun init(context: Context, mode: BackendMode) {
        appContext = context.applicationContext
        _state.value = _state.value.copy(mode = mode)

        if (!shizukuObserverStarted) {
            shizukuObserverStarted = true
            ShizukuBridge.init()
            scope.launch {
                ShizukuBridge.status.collect { st ->
                    _state.value = _state.value.copy(shizukuStatus = st)
                    recomputeActiveBackend()
                }
            }
        } else {
            ShizukuBridge.refreshStatus()
        }

        if (mode == BackendMode.AUTO_ROOT_FIRST || mode == BackendMode.ROOT_ONLY) {
            checkAndBindRoot(context.applicationContext)
        } else {
            recomputeActiveBackend()
        }
    }

    fun setBackendMode(context: Context, mode: BackendMode) {
        appContext = context.applicationContext
        _state.value = _state.value.copy(mode = mode)
        if (mode == BackendMode.AUTO_ROOT_FIRST || mode == BackendMode.ROOT_ONLY) {
            if (!isRootConnected()) {
                rootRetryAttempt = 0
                checkAndBindRoot(context.applicationContext, forceReprobe = true)
            }
        }
        if (mode == BackendMode.AUTO_ROOT_FIRST || mode == BackendMode.SHIZUKU_ONLY) {
            ShizukuBridge.refreshStatus()
        }
        recomputeActiveBackend()
    }

    fun requestRoot(context: Context) {
        appContext = context.applicationContext
        rootRetryAttempt = 0
        checkAndBindRoot(context.applicationContext, forceReprobe = true)
    }

    fun requestShizuku() {
        ShizukuBridge.requestPermission()
    }

    fun refresh(context: Context) {
        appContext = context.applicationContext
        val mode = _state.value.mode
        if (mode != BackendMode.SHIZUKU_ONLY && !isRootConnected()) {
            rootRetryAttempt = 0
            checkAndBindRoot(context.applicationContext, forceReprobe = true)
        }
        ShizukuBridge.refreshStatus()
        recomputeActiveBackend()
    }

    /**
     * Returns the active IHyperDisplayService strictly respecting Root > Shizuku priority.
     */
    fun getDisplayService(): IHyperDisplayService? {
        val mode = _state.value.mode
        val rootSvc = rootDisplayService?.takeIf { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }
        val shizukuSvc = ShizukuBridge.displayService?.takeIf { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }

        return when (mode) {
            BackendMode.AUTO_ROOT_FIRST -> rootSvc ?: shizukuSvc
            BackendMode.ROOT_ONLY -> rootSvc
            BackendMode.SHIZUKU_ONLY -> shizukuSvc
        }
    }

    fun isReady(): Boolean = getDisplayService() != null

    private fun isRootConnected(): Boolean {
        val svc = rootDisplayService ?: return false
        return runCatching { svc.asBinder().pingBinder() }.getOrDefault(false)
    }

    /**
     * CRITICAL libsu fix:
     * When HyperOverlayService starts early during boot before KernelSU / BjiiSu finishes
     * loading its allowlist, libsu falls back to a non-root /system/bin/sh and CACHES it
     * as the process-wide MainShell forever. Closing any non-root cached shell ensures the
     * next probe actually invokes `su` fresh instead of returning stale DENIED forever!
     */
    private fun evictNonRootCachedShell() {
        runCatching {
            val cached = Shell.getCachedShell()
            if (cached != null && !cached.isRoot) {
                cached.close()
            }
        }
    }

    private fun scheduleRootRetry(immediateMs: Long? = null) {
        val mode = _state.value.mode
        if (mode == BackendMode.SHIZUKU_ONLY || isRootConnected()) return
        val delay = immediateMs ?: run {
            if (rootRetryAttempt >= retryDelaysMs.size) return
            retryDelaysMs[rootRetryAttempt++]
        }
        mainHandler.removeCallbacks(rootRetryRunnable)
        mainHandler.postDelayed(rootRetryRunnable, delay)
    }

    private fun checkAndBindRoot(context: Context, forceReprobe: Boolean = false) {
        if (isRootConnected()) {
            updateRootStatus(RootStatus.CONNECTED)
            return
        }
        if (rootBindInFlight && !forceReprobe) return
        mainHandler.removeCallbacks(rootRetryRunnable)
        mainHandler.removeCallbacks(rootBindTimeoutRunnable)
        rootBindInFlight = true
        updateRootStatus(RootStatus.CHECKING)
        mainHandler.postDelayed(rootBindTimeoutRunnable, 16000L)

        // Evict any poisoned non-root cached shell on background thread, then probe `su` fresh
        scope.launch(Dispatchers.IO) {
            evictNonRootCachedShell()
            Shell.getShell { shell ->
                if (shell.isRoot) {
                    mainHandler.post {
                        updateRootStatus(RootStatus.BINDING)
                        val intent = Intent(context, HyperRootDisplayService::class.java)
                        runCatching {
                            RootService.bind(intent, rootConnection)
                        }.onFailure {
                            mainHandler.removeCallbacks(rootBindTimeoutRunnable)
                            rootBindInFlight = false
                            updateRootStatus(RootStatus.DENIED)
                            scheduleRootRetry()
                        }
                    }
                } else {
                    // NEVER keep a non-root shell cached in libsu's MainShell!
                    runCatching { shell.close() }
                    mainHandler.post {
                        mainHandler.removeCallbacks(rootBindTimeoutRunnable)
                        rootBindInFlight = false
                        updateRootStatus(RootStatus.DENIED)
                        scheduleRootRetry()
                    }
                }
            }
        }
    }

    private fun updateRootStatus(status: RootStatus) {
        _state.value = _state.value.copy(rootStatus = status)
        recomputeActiveBackend()
    }

    private fun recomputeActiveBackend() {
        val cur = _state.value
        val rootAlive = isRootConnected()
        val shizukuAlive = ShizukuBridge.isReady()

        val active = when (cur.mode) {
            BackendMode.AUTO_ROOT_FIRST -> when {
                rootAlive -> ActiveBackend.ROOT
                shizukuAlive -> ActiveBackend.SHIZUKU
                else -> ActiveBackend.NONE
            }
            BackendMode.ROOT_ONLY -> if (rootAlive) ActiveBackend.ROOT else ActiveBackend.NONE
            BackendMode.SHIZUKU_ONLY -> if (shizukuAlive) ActiveBackend.SHIZUKU else ActiveBackend.NONE
        }
        _state.value = cur.copy(activeBackend = active)
    }
}

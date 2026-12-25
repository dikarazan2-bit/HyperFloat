package com.hyperfloat.app.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.hyperfloat.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

enum class ShizukuStatus(val label: String) {
    NOT_RUNNING("Shizuku belum aktif"),
    PERMISSION_REQUIRED("Perlu izin Shizuku"),
    BINDING("Menghubungkan VirtualDisplay..."),
    CONNECTED("VirtualDisplay Aktif (Semua Aplikasi)")
}

/**
 * Manages Shizuku binder lifecycle, permission requests, and the privileged
 * IHyperDisplayService connection.
 */
object ShizukuBridge {

    private const val REQUEST_CODE = 10042

    private val _status = MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    @Volatile
    var displayService: IHyperDisplayService? = null
        private set

    private var listenersRegistered = false

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, HyperDisplayUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("hyperdisplay")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null && service.pingBinder()) {
                displayService = IHyperDisplayService.Stub.asInterface(service)
                _status.value = ShizukuStatus.CONNECTED
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            displayService = null
            refreshStatus()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        displayService = null
        _status.value = ShizukuStatus.NOT_RUNNING
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    bindDisplayService()
                } else {
                    _status.value = ShizukuStatus.PERMISSION_REQUIRED
                }
            }
        }

    fun init() {
        if (!listenersRegistered) {
            listenersRegistered = true
            runCatching {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionResultListener)
            }
        }
        refreshStatus()
    }

    fun refreshStatus() {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            displayService = null
            _status.value = ShizukuStatus.NOT_RUNNING
            return
        }

        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        if (!granted) {
            _status.value = ShizukuStatus.PERMISSION_REQUIRED
            return
        }

        if (displayService != null && runCatching { displayService!!.asBinder().pingBinder() }.getOrDefault(false)) {
            _status.value = ShizukuStatus.CONNECTED
        } else {
            bindDisplayService()
        }
    }

    fun requestPermission() {
        runCatching {
            if (!Shizuku.pingBinder()) {
                _status.value = ShizukuStatus.NOT_RUNNING
                return
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindDisplayService()
            } else {
                Shizuku.requestPermission(REQUEST_CODE)
            }
        }
    }

    private fun bindDisplayService() {
        _status.value = ShizukuStatus.BINDING
        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }.onFailure {
            _status.value = ShizukuStatus.PERMISSION_REQUIRED
        }
    }

    fun isReady(): Boolean = displayService != null && _status.value == ShizukuStatus.CONNECTED
}

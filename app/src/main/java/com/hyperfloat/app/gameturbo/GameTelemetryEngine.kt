package com.hyperfloat.app.gameturbo

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.view.Choreographer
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
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.roundToInt

data class LiveTelemetry(
    val fps: Int = 0,
    val fpsHistory: List<Int> = emptyList(),
    val minFps: Int = 0,
    val avgFps: Float = 0f,
    val maxFps: Int = 0,
    val stabilityPct: Int = 100,
    val batteryPct: Int = 100,
    val batteryTempC: Float = 32f,
    val isCharging: Boolean = false,
    val pingMs: Int = -1,
    val ramAvailMb: Long = 0L,
    val ramTotalMb: Long = 0L
)

/**
 * Collects real-time FPS (via kernel DRM/fb0 measured_fps when Root/Shizuku is active,
 * falling back to Choreographer frame cadence), battery level & temperature, network ping,
 * and RAM usage for the HyperOS Game Turbo Panel and Post-Game Session Summary.
 */
class GameTelemetryEngine(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val _telemetry = MutableStateFlow(LiveTelemetry())
    val telemetry: StateFlow<LiveTelemetry> = _telemetry.asStateFlow()

    private var samplingJob: Job? = null
    private var pingJob: Job? = null
    private var running = false

    // Rolling session metrics
    private val historyBuffer = ArrayDeque<Int>(48)
    private var sessionFpsSum = 0L
    private var sessionFpsCount = 0
    private var sessionMinFps = Int.MAX_VALUE
    private var sessionMaxFps = 0
    private var sessionPeakTempC = 0f
    private var sessionStartBatteryPct = -1
    private var sessionStartTimeMs = 0L

    // Choreographer fallback counter
    @Volatile
    private var frameCount = 0
    private var lastFrameWindowMs = 0L
    private var lastChoreoFps = 60

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            frameCount++
            val now = SystemClock.uptimeMillis()
            if (lastFrameWindowMs == 0L) {
                lastFrameWindowMs = now
            } else if (now - lastFrameWindowMs >= 1000L) {
                val elapsed = (now - lastFrameWindowMs).coerceAtLeast(1L)
                lastChoreoFps = ((frameCount * 1000f) / elapsed).roundToInt().coerceIn(1, 144)
                frameCount = 0
                lastFrameWindowMs = now
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun startSession() {
        stop()
        running = true
        historyBuffer.clear()
        sessionFpsSum = 0L
        sessionFpsCount = 0
        sessionMinFps = Int.MAX_VALUE
        sessionMaxFps = 0
        sessionPeakTempC = 0f
        sessionStartTimeMs = SystemClock.elapsedRealtime()
        frameCount = 0
        lastFrameWindowMs = 0L

        val initialBat = readBatteryInfo()
        sessionStartBatteryPct = initialBat.first

        scope.launch(Dispatchers.Main.immediate) {
            runCatching { Choreographer.getInstance().postFrameCallback(frameCallback) }
        }

        samplingJob = scope.launch(Dispatchers.IO) {
            while (isActive && running) {
                val realFps = readKernelFpsOrFallback()
                val (batPct, tempC, charging) = readBatteryInfo()
                val (availMb, totalMb) = readRamMb()

                if (realFps > 0) {
                    if (historyBuffer.size >= 40) historyBuffer.removeFirst()
                    historyBuffer.addLast(realFps)
                    sessionFpsSum += realFps
                    sessionFpsCount++
                    if (realFps < sessionMinFps) sessionMinFps = realFps
                    if (realFps > sessionMaxFps) sessionMaxFps = realFps
                }
                if (tempC > sessionPeakTempC) sessionPeakTempC = tempC

                val hist = historyBuffer.toList()
                val avg = if (sessionFpsCount > 0) sessionFpsSum.toFloat() / sessionFpsCount else realFps.toFloat()
                val stability = computeStabilityPct(hist, avg)

                _telemetry.value = _telemetry.value.copy(
                    fps = realFps,
                    fpsHistory = hist,
                    minFps = if (sessionMinFps == Int.MAX_VALUE) realFps else sessionMinFps,
                    avgFps = avg,
                    maxFps = sessionMaxFps,
                    stabilityPct = stability,
                    batteryPct = batPct,
                    batteryTempC = tempC,
                    isCharging = charging,
                    ramAvailMb = availMb,
                    ramTotalMb = totalMb
                )
                delay(1000L)
            }
        }

        pingJob = scope.launch(Dispatchers.IO) {
            while (isActive && running) {
                val ping = measureTcpPingMs()
                _telemetry.value = _telemetry.value.copy(pingMs = ping)
                delay(3000L)
            }
        }
    }

    fun buildSessionSummary(gameName: String, packageName: String): GameSessionSummary {
        val durSec = ((SystemClock.elapsedRealtime() - sessionStartTimeMs) / 1000L).coerceAtLeast(1L)
        val cur = _telemetry.value
        val batUsed = if (sessionStartBatteryPct >= 0) {
            (sessionStartBatteryPct - cur.batteryPct).coerceAtLeast(0)
        } else {
            0
        }
        return GameSessionSummary(
            gameName = gameName,
            packageName = packageName,
            durationSec = durSec,
            avgFps = cur.avgFps,
            minFps = cur.minFps,
            maxFps = cur.maxFps,
            stabilityPct = cur.stabilityPct,
            batteryUsedPct = batUsed,
            peakTempC = sessionPeakTempC.coerceAtLeast(cur.batteryTempC)
        )
    }

    fun stop() {
        running = false
        samplingJob?.cancel()
        pingJob?.cancel()
        samplingJob = null
        pingJob = null
    }

    private fun readKernelFpsOrFallback(): Int {
        val svc = PrivilegedBridge.getDisplayService()
        if (svc != null) {
            val cmd = "for p in " +
                "/sys/class/drm/sde-crtc-0/measured_fps " +
                "/sys/class/graphics/fb0/measured_fps " +
                "/sys/devices/virtual/graphics/fb0/measured_fps " +
                "/sys/class/drm/card0-DSI-1/measured_fps; do " +
                "if [ -r \"\$p\" ]; then cat \"\$p\"; break; fi; done"
            val out = runCatching { svc.runShellCommand(cmd) }.getOrDefault("")
            val num = Regex("([0-9]+(?:\\.[0-9]+)?)").find(out)?.groupValues?.getOrNull(1)?.toFloatOrNull()
            if (num != null && num in 1f..165f) {
                return num.roundToInt()
            }
        }
        return lastChoreoFps
    }

    private fun readBatteryInfo(): Triple<Int, Float, Boolean> {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 320) ?: 320
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return Triple(pct, tempTenths / 10f, charging)
    }

    private fun readRamMb(): Pair<Long, Long> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L to 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return (info.availMem / (1024L * 1024L)) to (info.totalMem / (1024L * 1024L))
    }

    private fun measureTcpPingMs(): Int {
        return runCatching {
            val start = SystemClock.elapsedRealtime()
            Socket().use { s ->
                s.connect(InetSocketAddress("1.1.1.1", 443), 1800)
            }
            (SystemClock.elapsedRealtime() - start).toInt().coerceIn(1, 999)
        }.getOrDefault(-1)
    }

    private fun computeStabilityPct(samples: List<Int>, avg: Float): Int {
        if (samples.size < 3 || avg <= 1f) return 100
        val meanAbsDev = samples.map { abs(it - avg) }.average().toFloat()
        return (100f - (meanAbsDev / avg) * 100f).roundToInt().coerceIn(0, 100)
    }
}

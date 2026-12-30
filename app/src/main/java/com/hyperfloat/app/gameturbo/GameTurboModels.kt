package com.hyperfloat.app.gameturbo

import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class GamePerformanceMode(val label: String, val cmdName: String, val gameManagerMode: Int) {
    BATTERY("Hemat", "battery", 3),
    BALANCED("Seimbang", "standard", 1),
    PERFORMANCE("Wild Boost", "performance", 2)
}

enum class CallHandlingMode(val label: String) {
    OVERLAY_ONLY("Banner Mini (Manual)"),
    AUTO_REJECT("Tolak Otomatis (3 dtk)"),
    AUTO_ANSWER("Terima Otomatis (3 dtk)"),
    DEFAULT_SYSTEM("Bawaan Sistem")
}

enum class CrosshairStyle(val label: String) {
    DOT("Titik"),
    CROSS("Salib"),
    CIRCLE_DOT("Lingkaran"),
    SCOPE("Scope")
}

data class CrosshairConfig(
    val enabled: Boolean = false,
    val style: CrosshairStyle = CrosshairStyle.CROSS,
    val sizeDp: Float = 26f,
    val colorHex: String = "#00FF88",
    val alpha: Float = 0.88f,
    val offsetXDp: Float = 0f,
    val offsetYDp: Float = 0f
)

data class TapMappingPoint(
    val id: String,
    val keyCode: Int,
    val label: String,
    val xFraction: Float,
    val yFraction: Float
) {
    companion object {
        fun keyLabel(keyCode: Int): String = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> "VOL+"
            KeyEvent.KEYCODE_VOLUME_DOWN -> "VOL-"
            else -> KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_").take(6)
        }
    }
}

data class GameSessionSummary(
    val gameName: String,
    val packageName: String,
    val durationSec: Long,
    val avgFps: Float,
    val minFps: Int,
    val maxFps: Int,
    val stabilityPct: Int,
    val batteryUsedPct: Int,
    val peakTempC: Float
)

enum class GameViewMode(
    val label: String,
    val shortLabel: String,
    val aspectRatio: Float,
    val description: String
) {
    DEFAULT("Asli", "Asli", 0f, "Rasio bawaan HP"),
    WIDE_16_9("16:9 Wide", "16:9", 16f / 9f, "Sedikit lebih luas, minim black bar"),
    TABLET_16_10("16:10 Tablet", "16:10", 16f / 10f, "Kamera luas seimbang ala tablet"),
    PRO_3_2("3:2 Pro", "3:2", 3f / 2f, "Kamera lebih jauh untuk MOBA"),
    IPAD_4_3("4:3 iPad View", "4:3", 4f / 3f, "Kamera paling jauh ala iPad")
}

data class GameTurboPrefs(
    val enabled: Boolean = true,
    val autoDetectGames: Boolean = true,
    val customGamePackages: Set<String> = emptySet(),
    val excludedGamePackages: Set<String> = emptySet(),
    val defaultMode: GamePerformanceMode = GamePerformanceMode.PERFORMANCE,
    val disableAutoBrightness: Boolean = true,
    val disableThreeFingerScreenshot: Boolean = true,
    val autoDnd: Boolean = false,
    val stayAwake: Boolean = true,
    val danmakuEnabled: Boolean = true,
    val callMode: CallHandlingMode = CallHandlingMode.OVERLAY_ONLY,
    val bypassCharging: Boolean = false,
    val touchBoost: Boolean = false,
    val boostMemoryOnLaunch: Boolean = true,
    val clearCacheOnLaunch: Boolean = false,
    val heatWarningTempC: Float = 43.0f,
    val heatAutoBatteryMode: Boolean = true,
    val showFloatingFps: Boolean = true,
    val showPostGameSummary: Boolean = true,
    val refreshRateLockHz: Int = 0, // 0 = Auto, 60, 90, 120
    val useAngleDriver: Boolean = false,
    val viewMode: GameViewMode = GameViewMode.DEFAULT,
    val gameDpiOverride: Int = 0, // 0 = Asli (tombol 1:1), 280..540 = custom DPI saat bermain
    val afkAuto60Hz: Boolean = true,
    val afkAutoBypassCharging: Boolean = true,
    val autoFloatGameLinks: Boolean = true,
    val autoFloatAllAppsFromGame: Boolean = false,
    val crosshair: CrosshairConfig = CrosshairConfig(),
    val tapMappingsByPackage: Map<String, List<TapMappingPoint>> = emptyMap()
)

class GameTurboPrefsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<GameTurboPrefs> = _state.asStateFlow()
    val current: GameTurboPrefs get() = _state.value

    fun reload() {
        _state.value = load()
    }

    private fun load(): GameTurboPrefs {
        val mode = runCatching {
            GamePerformanceMode.valueOf(prefs.getString(KEY_DEFAULT_MODE, GamePerformanceMode.PERFORMANCE.name)!!)
        }.getOrDefault(GamePerformanceMode.PERFORMANCE)

        val callMode = runCatching {
            CallHandlingMode.valueOf(prefs.getString(KEY_CALL_MODE, CallHandlingMode.OVERLAY_ONLY.name)!!)
        }.getOrDefault(CallHandlingMode.OVERLAY_ONLY)

        val crossStyle = runCatching {
            CrosshairStyle.valueOf(prefs.getString(KEY_CROSS_STYLE, CrosshairStyle.CROSS.name)!!)
        }.getOrDefault(CrosshairStyle.CROSS)

        val viewMode = runCatching {
            GameViewMode.valueOf(prefs.getString(KEY_VIEW_MODE, GameViewMode.DEFAULT.name)!!)
        }.getOrDefault(GameViewMode.DEFAULT)

        val customGames = (prefs.getString(KEY_CUSTOM_GAMES, "") ?: "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val excludedGames = (prefs.getString(KEY_EXCLUDED_GAMES, "") ?: "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

        val mappings = parseTapMappings(prefs.getString(KEY_TAP_MAPPINGS, "{}") ?: "{}")

        val rawGameDpi = prefs.getInt(KEY_GAME_DPI, 0)
        val safeGameDpi = if (rawGameDpi <= 0) 0 else rawGameDpi.coerceIn(280, 540)

        return GameTurboPrefs(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            autoDetectGames = prefs.getBoolean(KEY_AUTO_DETECT, true),
            customGamePackages = customGames,
            excludedGamePackages = excludedGames,
            defaultMode = mode,
            disableAutoBrightness = prefs.getBoolean(KEY_NO_AUTO_BRIGHT, true),
            disableThreeFingerScreenshot = prefs.getBoolean(KEY_NO_3FINGER, true),
            autoDnd = prefs.getBoolean(KEY_AUTO_DND, false),
            stayAwake = prefs.getBoolean(KEY_STAY_AWAKE, true),
            danmakuEnabled = prefs.getBoolean(KEY_DANMAKU, true),
            callMode = callMode,
            bypassCharging = prefs.getBoolean(KEY_BYPASS_CHARGE, false),
            touchBoost = prefs.getBoolean(KEY_TOUCH_BOOST, false),
            boostMemoryOnLaunch = prefs.getBoolean(KEY_BOOST_MEM, true),
            clearCacheOnLaunch = prefs.getBoolean(KEY_CLEAR_CACHE, false),
            heatWarningTempC = prefs.getFloat(KEY_HEAT_TEMP, 43.0f).coerceIn(38f, 50f),
            heatAutoBatteryMode = prefs.getBoolean(KEY_HEAT_BATTERY, true),
            showFloatingFps = prefs.getBoolean(KEY_FLOATING_FPS, true),
            showPostGameSummary = prefs.getBoolean(KEY_POST_SUMMARY, true),
            refreshRateLockHz = prefs.getInt(KEY_RR_LOCK, 0),
            useAngleDriver = prefs.getBoolean(KEY_USE_ANGLE, false),
            viewMode = viewMode,
            gameDpiOverride = safeGameDpi,
            afkAuto60Hz = prefs.getBoolean(KEY_AFK_AUTO_60HZ, true),
            afkAutoBypassCharging = prefs.getBoolean(KEY_AFK_AUTO_BYPASS, true),
            autoFloatGameLinks = prefs.getBoolean(KEY_AUTO_FLOAT_LINKS, true),
            autoFloatAllAppsFromGame = prefs.getBoolean(KEY_AUTO_FLOAT_ALL, false),
            crosshair = CrosshairConfig(
                enabled = prefs.getBoolean(KEY_CROSS_ENABLED, false),
                style = crossStyle,
                sizeDp = prefs.getFloat(KEY_CROSS_SIZE, 26f).coerceIn(12f, 54f),
                colorHex = prefs.getString(KEY_CROSS_COLOR, "#00FF88") ?: "#00FF88",
                alpha = prefs.getFloat(KEY_CROSS_ALPHA, 0.88f).coerceIn(0.25f, 1.0f),
                offsetXDp = prefs.getFloat(KEY_CROSS_OX, 0f).coerceIn(-60f, 60f),
                offsetYDp = prefs.getFloat(KEY_CROSS_OY, 0f).coerceIn(-60f, 60f)
            ),
            tapMappingsByPackage = mappings
        )
    }

    fun update(transform: (GameTurboPrefs) -> GameTurboPrefs) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putBoolean(KEY_AUTO_DETECT, next.autoDetectGames)
            .putString(KEY_CUSTOM_GAMES, next.customGamePackages.joinToString(","))
            .putString(KEY_EXCLUDED_GAMES, next.excludedGamePackages.joinToString(","))
            .putString(KEY_DEFAULT_MODE, next.defaultMode.name)
            .putBoolean(KEY_NO_AUTO_BRIGHT, next.disableAutoBrightness)
            .putBoolean(KEY_NO_3FINGER, next.disableThreeFingerScreenshot)
            .putBoolean(KEY_AUTO_DND, next.autoDnd)
            .putBoolean(KEY_STAY_AWAKE, next.stayAwake)
            .putBoolean(KEY_DANMAKU, next.danmakuEnabled)
            .putString(KEY_CALL_MODE, next.callMode.name)
            .putBoolean(KEY_BYPASS_CHARGE, next.bypassCharging)
            .putBoolean(KEY_TOUCH_BOOST, next.touchBoost)
            .putBoolean(KEY_BOOST_MEM, next.boostMemoryOnLaunch)
            .putBoolean(KEY_CLEAR_CACHE, next.clearCacheOnLaunch)
            .putFloat(KEY_HEAT_TEMP, next.heatWarningTempC)
            .putBoolean(KEY_HEAT_BATTERY, next.heatAutoBatteryMode)
            .putBoolean(KEY_FLOATING_FPS, next.showFloatingFps)
            .putBoolean(KEY_POST_SUMMARY, next.showPostGameSummary)
            .putInt(KEY_RR_LOCK, next.refreshRateLockHz)
            .putBoolean(KEY_USE_ANGLE, next.useAngleDriver)
            .putString(KEY_VIEW_MODE, next.viewMode.name)
            .putInt(KEY_GAME_DPI, if (next.gameDpiOverride <= 0) 0 else next.gameDpiOverride.coerceIn(280, 540))
            .putBoolean(KEY_AFK_AUTO_60HZ, next.afkAuto60Hz)
            .putBoolean(KEY_AFK_AUTO_BYPASS, next.afkAutoBypassCharging)
            .putBoolean(KEY_AUTO_FLOAT_LINKS, next.autoFloatGameLinks)
            .putBoolean(KEY_AUTO_FLOAT_ALL, next.autoFloatAllAppsFromGame)
            .putBoolean(KEY_CROSS_ENABLED, next.crosshair.enabled)
            .putString(KEY_CROSS_STYLE, next.crosshair.style.name)
            .putFloat(KEY_CROSS_SIZE, next.crosshair.sizeDp)
            .putString(KEY_CROSS_COLOR, next.crosshair.colorHex)
            .putFloat(KEY_CROSS_ALPHA, next.crosshair.alpha)
            .putFloat(KEY_CROSS_OX, next.crosshair.offsetXDp)
            .putFloat(KEY_CROSS_OY, next.crosshair.offsetYDp)
            .putString(KEY_TAP_MAPPINGS, serializeTapMappings(next.tapMappingsByPackage))
            .apply()
    }

    private fun serializeTapMappings(map: Map<String, List<TapMappingPoint>>): String {
        val root = JSONObject()
        map.forEach { (pkg, list) ->
            val arr = JSONArray()
            list.forEach { pt ->
                arr.put(JSONObject().apply {
                    put("id", pt.id)
                    put("keyCode", pt.keyCode)
                    put("label", pt.label)
                    put("x", pt.xFraction.toDouble())
                    put("y", pt.yFraction.toDouble())
                })
            }
            root.put(pkg, arr)
        }
        return root.toString()
    }

    private fun parseTapMappings(raw: String): Map<String, List<TapMappingPoint>> {
        val out = mutableMapOf<String, List<TapMappingPoint>>()
        runCatching {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val arr = root.optJSONArray(pkg) ?: continue
                val list = mutableListOf<TapMappingPoint>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    list.add(
                        TapMappingPoint(
                            id = o.optString("id", "pt_$i"),
                            keyCode = o.optInt("keyCode", KeyEvent.KEYCODE_VOLUME_UP),
                            label = o.optString("label", "VOL+"),
                            xFraction = o.optDouble("x", 0.75).toFloat().coerceIn(0.04f, 0.96f),
                            yFraction = o.optDouble("y", 0.72).toFloat().coerceIn(0.04f, 0.96f)
                        )
                    )
                }
                if (list.isNotEmpty()) out[pkg] = list
            }
        }
        return out
    }

    companion object {
        private const val PREFS_NAME = "hyperfloat_gameturbo_prefs"
        private const val KEY_ENABLED = "gt_enabled"
        private const val KEY_AUTO_DETECT = "gt_auto_detect"
        private const val KEY_CUSTOM_GAMES = "gt_custom_games"
        private const val KEY_EXCLUDED_GAMES = "gt_excluded_games"
        private const val KEY_DEFAULT_MODE = "gt_default_mode"
        private const val KEY_NO_AUTO_BRIGHT = "gt_no_auto_bright"
        private const val KEY_NO_3FINGER = "gt_no_3finger"
        private const val KEY_AUTO_DND = "gt_auto_dnd"
        private const val KEY_STAY_AWAKE = "gt_stay_awake"
        private const val KEY_DANMAKU = "gt_danmaku"
        private const val KEY_CALL_MODE = "gt_call_mode"
        private const val KEY_BYPASS_CHARGE = "gt_bypass_charge"
        private const val KEY_TOUCH_BOOST = "gt_touch_boost"
        private const val KEY_BOOST_MEM = "gt_boost_mem"
        private const val KEY_CLEAR_CACHE = "gt_clear_cache"
        private const val KEY_HEAT_TEMP = "gt_heat_temp"
        private const val KEY_HEAT_BATTERY = "gt_heat_battery"
        private const val KEY_FLOATING_FPS = "gt_floating_fps"
        private const val KEY_POST_SUMMARY = "gt_post_summary"
        private const val KEY_RR_LOCK = "gt_rr_lock"
        private const val KEY_USE_ANGLE = "gt_use_angle"
        private const val KEY_VIEW_MODE = "gt_view_mode"
        private const val KEY_GAME_DPI = "gt_game_dpi"
        private const val KEY_AFK_AUTO_60HZ = "gt_afk_auto_60hz"
        private const val KEY_AFK_AUTO_BYPASS = "gt_afk_auto_bypass"
        private const val KEY_AUTO_FLOAT_LINKS = "gt_auto_float_links"
        private const val KEY_AUTO_FLOAT_ALL = "gt_auto_float_all"
        private const val KEY_CROSS_ENABLED = "gt_cross_enabled"
        private const val KEY_CROSS_STYLE = "gt_cross_style"
        private const val KEY_CROSS_SIZE = "gt_cross_size"
        private const val KEY_CROSS_COLOR = "gt_cross_color"
        private const val KEY_CROSS_ALPHA = "gt_cross_alpha"
        private const val KEY_CROSS_OX = "gt_cross_ox"
        private const val KEY_CROSS_OY = "gt_cross_oy"
        private const val KEY_TAP_MAPPINGS = "gt_tap_mappings"
    }
}

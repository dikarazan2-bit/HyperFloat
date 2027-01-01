package com.hyperfloat.app.model

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class WindowMode {
    FLOATING,
    MINI,
    DOCKED_LEFT,
    DOCKED_RIGHT
}

enum class MiniCorner {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT
}

enum class SidebarSide {
    LEFT,
    RIGHT
}

enum class SidebarVisibilityMode(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    ALWAYS("Selalu Tampil", "Selalu", "Tampil di luar maupun di dalam game"),
    GAME_ONLY("Hanya di Game", "Game Saja", "Sembunyi di luar game, otomatis muncul saat masuk game"),
    OUTSIDE_GAME_ONLY("Kecuali di Game", "Luar Game", "Tampil normal di luar game, otomatis sembunyi saat masuk game")
}

enum class SpringPreset(
    val label: String,
    val stiffness: Float,
    val dampingRatio: Float
) {
    SNAPPY("HyperOS Snappy", 480f, 0.78f),
    SMOOTH("HyperOS Smooth", 320f, 0.88f),
    BOUNCY("HyperOS Bouncy", 420f, 0.65f)
}

enum class AppletType(val title: String, val subtitle: String) {
    BROWSER("Hyper Browser", "Mini browser mengambang"),
    NOTES("Hyper Notes", "Catatan cepat mengambang"),
    CALCULATOR("Kalkulator", "Kalkulator cepat HyperOS")
}

sealed class LaunchTarget {
    abstract val id: String
    abstract val displayName: String

    data class InstalledApp(
        val packageName: String,
        val activityName: String?,
        override val displayName: String,
        val taskId: Int = -1
    ) : LaunchTarget() {
        override val id: String get() = "app:$packageName"
    }

    data class BuiltInApplet(
        val appletType: AppletType
    ) : LaunchTarget() {
        override val id: String get() = "applet:${appletType.name}"
        override val displayName: String get() = appletType.title
    }
}

data class InstalledAppInfo(
    val packageName: String,
    val activityName: String,
    val label: String
)

enum class BackendMode(val label: String, val shortLabel: String) {
    AUTO_ROOT_FIRST("Otomatis (Prioritas Root > Shizuku)", "Auto (Root)"),
    ROOT_ONLY("Root Saja (Magisk / KernelSU / APatch)", "Root"),
    SHIZUKU_ONLY("Shizuku Saja", "Shizuku")
}

data class HyperPrefs(
    val sidebarEnabled: Boolean = true,
    val sidebarSide: SidebarSide = SidebarSide.RIGHT,
    val sidebarYFraction: Float = 0.36f,
    val sidebarOpacity: Float = 0.92f,
    val sidebarAutoHide: Boolean = false,
    val sidebarVisibilityMode: SidebarVisibilityMode = SidebarVisibilityMode.ALWAYS,
    val cornerRadiusDp: Float = 24f,
    val blurEnabled: Boolean = true,
    val showCornerArcs: Boolean = true,
    val maxFloatingWindows: Int = 2,
    val springPreset: SpringPreset = SpringPreset.SNAPPY,
    val hapticsEnabled: Boolean = true,
    val darkChrome: Boolean = true,
    val backendMode: BackendMode = BackendMode.AUTO_ROOT_FIRST,
    val windowDpi: Int = 380,
    val pinnedPackages: List<String> = emptyList(),
    val landscapePackages: Set<String> = emptySet()
)

class HyperPrefsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<HyperPrefs> = _state.asStateFlow()

    val current: HyperPrefs get() = _state.value

    fun reload() {
        _state.value = load()
    }

    private fun load(): HyperPrefs {
        val side = runCatching {
            SidebarSide.valueOf(prefs.getString(KEY_SIDEBAR_SIDE, SidebarSide.RIGHT.name)!!)
        }.getOrDefault(SidebarSide.RIGHT)

        val visibilityMode = runCatching {
            SidebarVisibilityMode.valueOf(
                prefs.getString(KEY_SIDEBAR_VISIBILITY_MODE, SidebarVisibilityMode.ALWAYS.name)!!
            )
        }.getOrDefault(SidebarVisibilityMode.ALWAYS)

        val spring = runCatching {
            SpringPreset.valueOf(prefs.getString(KEY_SPRING_PRESET, SpringPreset.SNAPPY.name)!!)
        }.getOrDefault(SpringPreset.SNAPPY)

        val backend = runCatching {
            BackendMode.valueOf(prefs.getString(KEY_BACKEND_MODE, BackendMode.AUTO_ROOT_FIRST.name)!!)
        }.getOrDefault(BackendMode.AUTO_ROOT_FIRST)

        val pinnedRaw = prefs.getString(KEY_PINNED_PACKAGES, "") ?: ""
        val pinned = pinnedRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }

        val landscapeRaw = prefs.getString(KEY_LANDSCAPE_PACKAGES, "") ?: ""
        val landscapePkgs = landscapeRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

        return HyperPrefs(
            sidebarEnabled = prefs.getBoolean(KEY_SIDEBAR_ENABLED, true),
            sidebarSide = side,
            sidebarYFraction = prefs.getFloat(KEY_SIDEBAR_Y, 0.36f).coerceIn(0.12f, 0.84f),
            sidebarOpacity = prefs.getFloat(KEY_SIDEBAR_OPACITY, 0.92f).coerceIn(0.45f, 1.0f),
            sidebarAutoHide = prefs.getBoolean(KEY_SIDEBAR_AUTO_HIDE, false),
            sidebarVisibilityMode = visibilityMode,
            cornerRadiusDp = prefs.getFloat(KEY_CORNER_RADIUS, 24f).coerceIn(12f, 32f),
            blurEnabled = prefs.getBoolean(KEY_BLUR_ENABLED, true),
            showCornerArcs = prefs.getBoolean(KEY_CORNER_ARCS, true),
            maxFloatingWindows = prefs.getInt(KEY_MAX_WINDOWS, 2).coerceIn(1, 2),
            springPreset = spring,
            hapticsEnabled = prefs.getBoolean(KEY_HAPTICS, true),
            darkChrome = prefs.getBoolean(KEY_DARK_CHROME, true),
            backendMode = backend,
            windowDpi = prefs.getInt(KEY_WINDOW_DPI, 380).coerceIn(260, 460),
            pinnedPackages = pinned,
            landscapePackages = landscapePkgs
        )
    }

    fun update(transform: (HyperPrefs) -> HyperPrefs) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit()
            .putBoolean(KEY_SIDEBAR_ENABLED, next.sidebarEnabled)
            .putString(KEY_SIDEBAR_SIDE, next.sidebarSide.name)
            .putFloat(KEY_SIDEBAR_Y, next.sidebarYFraction)
            .putFloat(KEY_SIDEBAR_OPACITY, next.sidebarOpacity)
            .putBoolean(KEY_SIDEBAR_AUTO_HIDE, next.sidebarAutoHide)
            .putString(KEY_SIDEBAR_VISIBILITY_MODE, next.sidebarVisibilityMode.name)
            .putFloat(KEY_CORNER_RADIUS, next.cornerRadiusDp)
            .putBoolean(KEY_BLUR_ENABLED, next.blurEnabled)
            .putBoolean(KEY_CORNER_ARCS, next.showCornerArcs)
            .putInt(KEY_MAX_WINDOWS, next.maxFloatingWindows)
            .putString(KEY_SPRING_PRESET, next.springPreset.name)
            .putBoolean(KEY_HAPTICS, next.hapticsEnabled)
            .putBoolean(KEY_DARK_CHROME, next.darkChrome)
            .putString(KEY_BACKEND_MODE, next.backendMode.name)
            .putInt(KEY_WINDOW_DPI, next.windowDpi.coerceIn(260, 460))
            .putString(KEY_PINNED_PACKAGES, next.pinnedPackages.joinToString(","))
            .putString(KEY_LANDSCAPE_PACKAGES, next.landscapePackages.joinToString(","))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "hyperfloat_prefs"
        private const val KEY_SIDEBAR_ENABLED = "sidebar_enabled"
        private const val KEY_SIDEBAR_SIDE = "sidebar_side"
        private const val KEY_SIDEBAR_Y = "sidebar_y_fraction"
        private const val KEY_SIDEBAR_OPACITY = "sidebar_opacity"
        private const val KEY_SIDEBAR_AUTO_HIDE = "sidebar_auto_hide"
        private const val KEY_SIDEBAR_VISIBILITY_MODE = "sidebar_visibility_mode"
        private const val KEY_CORNER_RADIUS = "corner_radius_dp"
        private const val KEY_BLUR_ENABLED = "blur_enabled"
        private const val KEY_CORNER_ARCS = "show_corner_arcs"
        private const val KEY_MAX_WINDOWS = "max_floating_windows"
        private const val KEY_SPRING_PRESET = "spring_preset"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_DARK_CHROME = "dark_chrome"
        private const val KEY_BACKEND_MODE = "backend_mode"
        private const val KEY_WINDOW_DPI = "window_dpi"
        private const val KEY_PINNED_PACKAGES = "pinned_packages"
        private const val KEY_LANDSCAPE_PACKAGES = "landscape_packages"
    }
}

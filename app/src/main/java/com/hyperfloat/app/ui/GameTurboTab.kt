package com.hyperfloat.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.hyperfloat.app.gameturbo.CallHandlingMode
import com.hyperfloat.app.gameturbo.CrosshairStyle
import com.hyperfloat.app.gameturbo.GamePerformanceMode
import com.hyperfloat.app.gameturbo.GameSessionController
import com.hyperfloat.app.gameturbo.GameTurboPrefs
import com.hyperfloat.app.gameturbo.GameTurboPrefsStore
import com.hyperfloat.app.gameturbo.GameViewMode
import com.hyperfloat.app.gameturbo.HyperNotificationListener
import com.hyperfloat.app.model.InstalledAppInfo
import com.hyperfloat.app.service.HyperOverlayService
import com.hyperfloat.app.ui.theme.HyperBlue
import com.hyperfloat.app.ui.theme.HyperGreen
import com.hyperfloat.app.ui.theme.HyperOrange
import com.hyperfloat.app.ui.theme.HyperRed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GameTurboTab(
    modifier: Modifier,
    gtPrefsStore: GameTurboPrefsStore
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gtPrefs by gtPrefsStore.state.collectAsState()
    val activeGame by HyperOverlayService.activeGame.collectAsState()

    var stockInstalled by remember { mutableStateOf(GameSessionController.isStockGameSpaceInstalled(context)) }
    var stockEnabled by remember { mutableStateOf(GameSessionController.isStockGameSpaceEnabled(context)) }
    var showAddGamePicker by remember { mutableStateOf(false) }
    var detectedGames by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }
    var allApps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }

    val callPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> }

    val hasCallPerms = ContextCompat.checkSelfPermission(
        context, Manifest.permission.READ_PHONE_STATE
    ) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED

    val updateGt: ((GameTurboPrefs) -> GameTurboPrefs) -> Unit = { transform ->
        gtPrefsStore.update(transform)
        HyperOverlayService.notifyPrefsChanged(context)
    }

    LaunchedEffect(gtPrefs.customGamePackages, gtPrefs.excludedGamePackages, gtPrefs.autoDetectGames) {
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_ALL) }.getOrDefault(emptyList())
            val apps = resolved
                .filter { it.activityInfo.packageName != context.packageName }
                .map {
                    InstalledAppInfo(
                        packageName = it.activityInfo.packageName,
                        activityName = it.activityInfo.name,
                        label = it.loadLabel(pm).toString()
                    )
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }

            val games = apps.filter { app ->
                if (app.packageName in gtPrefs.excludedGamePackages) return@filter false
                if (app.packageName in gtPrefs.customGamePackages) return@filter true
                if (!gtPrefs.autoDetectGames) return@filter false
                runCatching {
                    pm.getApplicationInfo(app.packageName, 0).category == ApplicationInfo.CATEGORY_GAME
                }.getOrDefault(false)
            }
            allApps = apps
            detectedGames = games
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. HERO HYPEROS GAME TURBO CARD
        item {
            val heroBrush = Brush.linearGradient(
                if (gtPrefs.enabled) listOf(Color(0xFFFF6A00), Color(0xFFE52D27))
                else listOf(Color(0xFF282C37), Color(0xFF1C1F28))
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(heroBrush)
                    .padding(20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "HyperOS Game Turbo",
                                color = Color.White,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = activeGame?.let { "Sedang aktif di: ${it.gameName}" }
                                    ?: "Auto-deteksi game + Pengganti GameSpace",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 12.5.sp
                            )
                        }
                        Switch(
                            checked = gtPrefs.enabled,
                            onCheckedChange = { v -> updateGt { it.copy(enabled = v) } },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFFFF6A00),
                                checkedTrackColor = Color.White
                            )
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            if (Settings.canDrawOverlays(context)) {
                                HyperOverlayService.openGameTurboPanel(context)
                            } else {
                                Toast.makeText(context, "Izinkan Overlay dulu di tab Beranda", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                    ) {
                        Icon(Icons.Rounded.SportsEsports, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Buka Panel Game Turbo Sekarang")
                    }
                }
            }
        }

        // 2. REPLACE STOCK GAMESPACE (io.chaldeaprjkt.gamespace) VIA ROOT
        item {
            GtSectionTitle("Ganti GameSpace Bawaan (Root)")
            Spacer(modifier = Modifier.height(8.dp))
            GtCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "io.chaldeaprjkt.gamespace",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = when {
                                !stockInstalled -> "Tidak terpasang di perangkat ini"
                                stockEnabled -> "Status: Aktif — ketuk untuk nonaktifkan & pakai HyperFloat"
                                else -> "Status: Dinonaktifkan ✓ (Digantikan oleh HyperFloat)"
                            },
                            fontSize = 12.sp,
                            color = if (!stockEnabled && stockInstalled) HyperGreen else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (stockInstalled) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val ok = if (stockEnabled) {
                                        GameSessionController.disableStockGameSpace()
                                    } else {
                                        GameSessionController.restoreStockGameSpace()
                                    }
                                    val refreshed = GameSessionController.isStockGameSpaceEnabled(context)
                                    withContext(Dispatchers.Main) {
                                        stockEnabled = refreshed
                                        Toast.makeText(
                                            context,
                                            if (ok) {
                                                if (!refreshed) "GameSpace bawaan dinonaktifkan!" else "GameSpace bawaan diaktifkan kembali!"
                                            } else {
                                                "Butuh akses Root aktif di tab Beranda"
                                            },
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (stockEnabled) HyperRed else HyperGreen,
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(if (stockEnabled) "Nonaktifkan" else "Pulihkan", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 3. GAME LIBRARY
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GtSectionTitle("Perpustakaan Game (${detectedGames.size})")
                Button(
                    onClick = { showAddGamePicker = !showAddGamePicker },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (showAddGamePicker) "Tutup" else "Tambah Game", fontSize = 12.sp)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            GtCard {
                if (detectedGames.isEmpty()) {
                    Text(
                        text = "Belum ada game terdeteksi. Ketuk 'Tambah Game' untuk menambahkan manual.",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    detectedGames.forEachIndexed { idx, game ->
                        if (idx > 0) GtDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(game.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(game.packageName, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = {
                                val intent = context.packageManager.getLaunchIntentForPackage(game.packageName)
                                if (intent != null) runCatching { context.startActivity(intent) }
                            }) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Mainkan", tint = HyperGreen)
                            }
                            IconButton(onClick = {
                                updateGt {
                                    it.copy(
                                        customGamePackages = it.customGamePackages - game.packageName,
                                        excludedGamePackages = it.excludedGamePackages + game.packageName
                                    )
                                }
                            }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Hapus", tint = HyperRed)
                            }
                        }
                    }
                }

                if (showAddGamePicker) {
                    GtDivider()
                    Text(
                        text = "Ketuk aplikasi untuk ditambahkan ke Game Turbo:",
                        fontSize = 12.sp,
                        color = HyperBlue,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                    val candidates = allApps.filter { app -> detectedGames.none { it.packageName == app.packageName } }.take(18)
                    candidates.forEach { app ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    updateGt {
                                        it.copy(
                                            customGamePackages = it.customGamePackages + app.packageName,
                                            excludedGamePackages = it.excludedGamePackages - app.packageName
                                        )
                                    }
                                    Toast.makeText(context, "${app.label} ditambahkan ke Game Turbo", Toast.LENGTH_SHORT).show()
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(app.label, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = HyperBlue, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // 3.5. KAMERA LUAS / TABLET VIEW (IPAD VIEW - ROOT WM SIZE)
        item {
            GtSectionTitle("Kamera Luas / Tablet View (iPad View)")
            Spacer(modifier = Modifier.height(8.dp))
            GtCard {
                Text(
                    text = "Rasio Layar Saat Bermain (Tombol Tetap 1:1)",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "Menyesuaikan lebar rasio (1080p native) agar kamera game seperti MLBB otomatis lebih jauh ala tablet/iPad tanpa mengecilkan ukuran tombol, lebih ringan di GPU, dan otomatis normal saat keluar game.",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GameViewMode.entries.forEach { vm ->
                        FilterChip(
                            selected = gtPrefs.viewMode == vm,
                            onClick = { updateGt { it.copy(viewMode = vm) } },
                            label = { Text(vm.label, fontSize = 12.sp) }
                        )
                    }
                }
                Text(
                    text = "Aktif: ${gtPrefs.viewMode.label} — ${gtPrefs.viewMode.description}",
                    fontSize = 11.5.sp,
                    color = if (gtPrefs.viewMode != GameViewMode.DEFAULT) HyperBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )

                GtDivider()

                GtToggle(
                    title = "Kustom DPI Saat Bermain (Opsional)",
                    subtitle = "Biarkan nonaktif (Asli) agar ukuran tombol & overlay tetap 1:1",
                    checked = gtPrefs.gameDpiOverride > 0
                ) { enabled ->
                    updateGt { it.copy(gameDpiOverride = if (enabled) 420 else 0) }
                }

                if (gtPrefs.gameDpiOverride > 0) {
                    GtSlider(
                        title = "DPI Game",
                        valueText = "${gtPrefs.gameDpiOverride} dpi",
                        value = gtPrefs.gameDpiOverride.toFloat(),
                        range = 280f..540f
                    ) { v ->
                        updateGt { it.copy(gameDpiOverride = (v.roundToInt() / 10) * 10) }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        updateGt { it.copy(viewMode = GameViewMode.DEFAULT, gameDpiOverride = 0) }
                        scope.launch(Dispatchers.IO) {
                            val ok = GameSessionController.resetDisplayOverrideStatic()
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    context,
                                    if (ok) "Resolusi & DPI layar dikembalikan normal!" else "Preferensi direset (butuh Root/Shizuku untuk reset layar)",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("Reset Layar Normal Sekarang", fontSize = 12.sp)
                }
            }
        }

        // 3.7. MODE AFK LAYAR MATI & AUTO-FLOAT LINK / LOGIN GAME
        item {
            GtSectionTitle("AFK Farming & Auto-Float Link Game")
            Spacer(modifier = Modifier.height(8.dp))
            GtCard {
                GtToggle(
                    title = "AFK: Otomatis Turun ke 60Hz",
                    subtitle = "Saat Mode Layar Mati aktif turun ke 60Hz biar adem, otomatis balik semula saat dibuka",
                    checked = gtPrefs.afkAuto60Hz
                ) { v -> updateGt { it.copy(afkAuto60Hz = v) } }
                GtDivider()
                GtToggle(
                    title = "AFK: Auto Bypass Charging",
                    subtitle = "Otomatis hentikan isi baterai saat AFK (colok charger) & kembali normal saat dibuka",
                    checked = gtPrefs.afkAutoBypassCharging
                ) { v -> updateGt { it.copy(afkAutoBypassCharging = v) } }
                GtDivider()
                GtToggle(
                    title = "Auto-Float Link & Login Game (FB / Web)",
                    subtitle = "Saat link web atau login Facebook dibuka dari dalam game, otomatis muncul di jendela mengambang agar game tetap jalan",
                    checked = gtPrefs.autoFloatGameLinks
                ) { v -> updateGt { it.copy(autoFloatGameLinks = v) } }
                if (gtPrefs.autoFloatGameLinks) {
                    GtDivider()
                    GtToggle(
                        title = "Auto-Float Semua Aplikasi dari Game",
                        subtitle = "Selain Browser & FB/Sosmed, semua aplikasi lain yang dipanggil dari game juga ikut dibuka mengambang",
                        checked = gtPrefs.autoFloatAllAppsFromGame
                    ) { v -> updateGt { it.copy(autoFloatAllAppsFromGame = v) } }
                }
            }
        }

        // 4. PERFORMA & SESSION TWEAKS
        item {
            GtSectionTitle("Performa & Otomatisasi Saat Bermain")
            Spacer(modifier = Modifier.height(8.dp))
            GtCard {
                Text("Mode Performa Default", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GamePerformanceMode.entries.forEach { mode ->
                        FilterChip(
                            selected = gtPrefs.defaultMode == mode,
                            onClick = { updateGt { it.copy(defaultMode = mode) } },
                            label = { Text(mode.label, fontSize = 12.sp) }
                        )
                    }
                }
                GtDivider()

                Text("Kunci Refresh Rate", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Auto", 60 to "60Hz", 90 to "90Hz", 120 to "120Hz").forEach { (hz, label) ->
                        FilterChip(
                            selected = gtPrefs.refreshRateLockHz == hz,
                            onClick = { updateGt { it.copy(refreshRateLockHz = hz) } },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
                GtDivider()

                GtToggle("Auto-Deteksi Game", "Aktifkan Game Turbo otomatis saat game dibuka", gtPrefs.autoDetectGames) { v ->
                    updateGt { it.copy(autoDetectGames = v) }
                }
                GtDivider()
                GtToggle("Bypass Charging", "Hentikan isi baterai & alirkan daya langsung saat main (Root)", gtPrefs.bypassCharging) { v ->
                    updateGt { it.copy(bypassCharging = v) }
                }
                GtDivider()
                GtToggle("Touch Boost (High Polling)", "Aktifkan respons sentuh cepat saat main (jika didukung kernel)", gtPrefs.touchBoost) { v ->
                    updateGt { it.copy(touchBoost = v) }
                }
                GtDivider()
                GtToggle("Driver Grafis ANGLE", "Aktifkan ANGLE melalui Game Overlay API", gtPrefs.useAngleDriver) { v ->
                    updateGt { it.copy(useAngleDriver = v) }
                }
                GtDivider()
                GtToggle("Matikan Kecerahan Otomatis", "Kunci brightness saat bermain & kembalikan saat keluar", gtPrefs.disableAutoBrightness) { v ->
                    updateGt { it.copy(disableAutoBrightness = v) }
                }
                GtDivider()
                GtToggle("Matikan Screenshot 3 Jari", "Cegah salah tangkap layar saat bermain", gtPrefs.disableThreeFingerScreenshot) { v ->
                    updateGt { it.copy(disableThreeFingerScreenshot = v) }
                }
                GtDivider()
                GtToggle("Stay Awake & Auto DND", "Jaga layar tetap menyala selama game berjalan", gtPrefs.stayAwake) { v ->
                    updateGt { it.copy(stayAwake = v) }
                }
                GtDivider()
                GtToggle("Boost RAM & Bersihkan Cache", "Bebaskan RAM latar belakang saat game diluncurkan", gtPrefs.boostMemoryOnLaunch) { v ->
                    updateGt { it.copy(boostMemoryOnLaunch = v) }
                }
                GtDivider()
                GtToggle("Floating FPS HUD & Ringkasan Sesi", "Tampilkan FPS live di layar & ringkasan setelah main", gtPrefs.showFloatingFps) { v ->
                    updateGt { it.copy(showFloatingFps = v, showPostGameSummary = v) }
                }
                GtDivider()
                Column(modifier = Modifier.padding(vertical = 6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Batas Peringatan Panas", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("${gtPrefs.heatWarningTempC.roundToInt()}°C", fontSize = 13.sp, color = HyperOrange, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = gtPrefs.heatWarningTempC,
                        onValueChange = { v -> updateGt { it.copy(heatWarningTempC = v) } },
                        valueRange = 38f..50f
                    )
                }
            }
        }

        // 5. DANMAKU NOTIFICATIONS & CALL OVERLAY
        item {
            GtSectionTitle("Notifikasi Danmaku & Panggilan")
            Spacer(modifier = Modifier.height(8.dp))
            GtCard {
                GtToggle("Notifikasi Danmaku (Teks Berjalan)", "Ubah notifikasi masuk jadi teks melayang & matikan pop-up heads-up", gtPrefs.danmakuEnabled) { v ->
                    updateGt { it.copy(danmakuEnabled = v) }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (HyperNotificationListener.isConnected) "Akses Notifikasi: Aktif ✓" else "Akses Notifikasi diperlukan untuk Danmaku",
                        fontSize = 12.sp,
                        color = if (HyperNotificationListener.isConnected) HyperGreen else HyperOrange
                    )
                    OutlinedButton(
                        onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Atur", fontSize = 12.sp)
                    }
                }
                GtDivider()

                Text("Penanganan Panggilan Saat Bermain", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CallHandlingMode.entries.forEach { cm ->
                        FilterChip(
                            selected = gtPrefs.callMode == cm,
                            onClick = { updateGt { it.copy(callMode = cm) } },
                            label = { Text(cm.label, fontSize = 11.5.sp) }
                        )
                    }
                }
                if (!hasCallPerms) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Button(
                        onClick = {
                            callPermLauncher.launch(
                                arrayOf(
                                    Manifest.permission.READ_PHONE_STATE,
                                    Manifest.permission.ANSWER_PHONE_CALLS
                                )
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Izinkan Akses Panggilan (Banner Mini)", fontSize = 12.sp)
                    }
                }
            }
        }

        // 6. CUSTOM CROSSHAIR STUDIO
        item {
            GtSectionTitle("Custom Crosshair Overlay")
            Spacer(modifier = Modifier.height(8.dp))
            GtCard {
                GtToggle("Aktifkan Crosshair Saat Bermain", "Tampilkan crosshair kustom di tengah layar game", gtPrefs.crosshair.enabled) { v ->
                    updateGt { it.copy(crosshair = it.crosshair.copy(enabled = v)) }
                }
                GtDivider()
                Text("Bentuk Crosshair", fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrosshairStyle.entries.forEach { st ->
                        FilterChip(
                            selected = gtPrefs.crosshair.style == st,
                            onClick = { updateGt { it.copy(crosshair = it.crosshair.copy(style = st)) } },
                            label = { Text(st.label, fontSize = 12.sp) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Warna Crosshair", fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf("#00FF88", "#FF3B30", "#0D84FF", "#FFD60A", "#FFFFFF").forEach { hex ->
                        val selected = gtPrefs.crosshair.colorHex.equals(hex, ignoreCase = true)
                        val parsed = Color(android.graphics.Color.parseColor(hex))
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(parsed)
                                .border(
                                    width = if (selected) 3.dp else 1.dp,
                                    color = if (selected) HyperBlue else Color.Gray.copy(alpha = 0.4f),
                                    shape = CircleShape
                                )
                                .clickable { updateGt { it.copy(crosshair = it.crosshair.copy(colorHex = hex)) } },
                            contentAlignment = Alignment.Center
                        ) {
                            if (selected) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                GtSlider("Ukuran Crosshair", "${gtPrefs.crosshair.sizeDp.roundToInt()} dp", gtPrefs.crosshair.sizeDp, 14f..50f) { v ->
                    updateGt { it.copy(crosshair = it.crosshair.copy(sizeDp = v)) }
                }
                GtSlider("Opasitas Crosshair", "${(gtPrefs.crosshair.alpha * 100).roundToInt()}%", gtPrefs.crosshair.alpha, 0.25f..1.0f) { v ->
                    updateGt { it.copy(crosshair = it.crosshair.copy(alpha = v)) }
                }
            }
        }
    }
}

@Composable
private fun GtSectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp)
    )
}

@Composable
private fun GtCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            content()
        }
    }
}

@Composable
private fun GtDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .height(0.75.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    )
}

@Composable
private fun GtToggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(text = subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun GtSlider(title: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(text = valueText, fontSize = 12.5.sp, color = HyperBlue, fontWeight = FontWeight.SemiBold)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

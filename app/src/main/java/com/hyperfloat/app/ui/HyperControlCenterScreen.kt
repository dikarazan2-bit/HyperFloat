package com.hyperfloat.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hyperfloat.app.model.AppletType
import com.hyperfloat.app.model.BackendMode
import com.hyperfloat.app.model.HyperPrefs
import com.hyperfloat.app.model.HyperPrefsStore
import com.hyperfloat.app.model.InstalledAppInfo
import com.hyperfloat.app.model.SidebarSide
import com.hyperfloat.app.model.SidebarVisibilityMode
import com.hyperfloat.app.model.SpringPreset
import com.hyperfloat.app.root.ActiveBackend
import com.hyperfloat.app.root.PrivilegedBridge
import com.hyperfloat.app.root.PrivilegedState
import com.hyperfloat.app.root.RootStatus
import com.hyperfloat.app.service.HyperAccessibilityService
import com.hyperfloat.app.service.HyperOverlayService
import com.hyperfloat.app.shizuku.ShizukuStatus
import com.hyperfloat.app.ui.theme.HyperBlue
import com.hyperfloat.app.ui.theme.HyperGreen
import com.hyperfloat.app.ui.theme.HyperOrange
import com.hyperfloat.app.ui.theme.HyperRed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun HyperControlCenterScreen(prefsStore: HyperPrefsStore) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val prefs by prefsStore.state.collectAsState()
    val serviceRunning by HyperOverlayService.isRunning.collectAsState()
    val activeWindows by HyperOverlayService.activeWindows.collectAsState()
    val privilegedState by PrivilegedBridge.state.collectAsState()
    val permissionsTick by PrivilegedBridge.permissionsTick.collectAsState()

    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasAccessibility by remember { mutableStateOf(HyperAccessibilityService.isEnabled()) }
    var hasNotifPerm by remember { mutableStateOf(checkNotifPermission(context)) }
    var selectedTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(permissionsTick) {
        if (permissionsTick > 0) {
            kotlinx.coroutines.delay(250L)
            hasOverlayPerm = Settings.canDrawOverlays(context)
            hasAccessibility = HyperAccessibilityService.isEnabled()
            hasNotifPerm = checkNotifPermission(context)
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPerm = granted
    }

    // Refresh permissions whenever returning from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPerm = Settings.canDrawOverlays(context)
                hasAccessibility = HyperAccessibilityService.isEnabled()
                hasNotifPerm = checkNotifPermission(context)
                PrivilegedBridge.refresh(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val updatePrefs: ((HyperPrefs) -> HyperPrefs) -> Unit = { transform ->
        prefsStore.update(transform)
        HyperOverlayService.notifyPrefsChanged(context)
    }

    val gtPrefsStore = remember { com.hyperfloat.app.gameturbo.GameTurboPrefsStore(context) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp
            ) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = "Beranda") },
                    label = { Text("Beranda") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.SportsEsports, contentDescription = "Game Turbo") },
                    label = { Text("Turbo") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Apps, contentDescription = "Aplikasi") },
                    label = { Text("Aplikasi") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Rounded.Tune, contentDescription = "Gaya") },
                    label = { Text("Gaya") }
                )
            }
        }
    ) { padding ->
        when (selectedTab) {
            0 -> HomeTab(
                modifier = Modifier.padding(padding),
                serviceRunning = serviceRunning,
                activeWindowCount = activeWindows.size,
                maxWindows = prefs.maxFloatingWindows,
                hasOverlayPerm = hasOverlayPerm,
                hasAccessibility = hasAccessibility,
                hasNotifPerm = hasNotifPerm,
                backendMode = prefs.backendMode,
                privilegedState = privilegedState,
                onSelectBackendMode = { mode ->
                    updatePrefs { it.copy(backendMode = mode) }
                    PrivilegedBridge.setBackendMode(context, mode)
                },
                onToggleService = { enable ->
                    if (enable) {
                        if (!Settings.canDrawOverlays(context)) {
                            openOverlaySettings(context)
                        } else {
                            HyperOverlayService.startService(context)
                        }
                    } else {
                        HyperOverlayService.stopService(context)
                    }
                },
                onLaunchApplet = { applet ->
                    if (!Settings.canDrawOverlays(context)) {
                        openOverlaySettings(context)
                    } else {
                        HyperOverlayService.launchApplet(context, applet)
                    }
                },
                onCloseAllWindows = { HyperOverlayService.closeAllWindows(context) },
                onRequestOverlay = { openOverlaySettings(context) },
                onRequestRoot = { PrivilegedBridge.requestRoot(context) },
                onRequestShizuku = { PrivilegedBridge.requestShizuku() },
                onRequestAccessibility = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                },
                onRequestNotif = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            )
            1 -> GameTurboTab(
                modifier = Modifier.padding(padding),
                gtPrefsStore = gtPrefsStore
            )
            2 -> AppsTab(
                modifier = Modifier.padding(padding),
                pinnedPackages = prefs.pinnedPackages,
                onTogglePin = { pkg ->
                    updatePrefs { current ->
                        val next = if (pkg in current.pinnedPackages) {
                            current.pinnedPackages - pkg
                        } else {
                            current.pinnedPackages + pkg
                        }
                        current.copy(pinnedPackages = next)
                    }
                },
                onLaunchApp = { app ->
                    if (!Settings.canDrawOverlays(context)) {
                        openOverlaySettings(context)
                    } else {
                        HyperOverlayService.launchApp(
                            context,
                            app.packageName,
                            app.activityName,
                            app.label
                        )
                    }
                }
            )
            3 -> StyleAndGesturesTab(
                modifier = Modifier.padding(padding),
                prefs = prefs,
                onUpdatePrefs = updatePrefs
            )
        }
    }
}

@Composable
private fun HomeTab(
    modifier: Modifier,
    serviceRunning: Boolean,
    activeWindowCount: Int,
    maxWindows: Int,
    hasOverlayPerm: Boolean,
    hasAccessibility: Boolean,
    hasNotifPerm: Boolean,
    backendMode: BackendMode,
    privilegedState: PrivilegedState,
    onSelectBackendMode: (BackendMode) -> Unit,
    onToggleService: (Boolean) -> Unit,
    onLaunchApplet: (AppletType) -> Unit,
    onCloseAllWindows: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestRoot: () -> Unit,
    onRequestShizuku: () -> Unit,
    onRequestAccessibility: () -> Unit,
    onRequestNotif: () -> Unit
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column {
                Text(
                    text = "HyperFloat",
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "HyperOS 2.0 Floating Window • ${privilegedState.activeBackend.label}",
                    fontSize = 13.5.sp,
                    color = if (privilegedState.activeBackend == ActiveBackend.ROOT) HyperGreen
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Hero Master Control Card
        item {
            val gradient = Brush.linearGradient(
                if (serviceRunning) listOf(Color(0xFF0D84FF), Color(0xFF3E63FF))
                else listOf(Color(0xFF282C37), Color(0xFF1C1F28))
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(gradient)
                    .padding(20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (serviceRunning) "Smart Sidebar & Window Aktif" else "Layanan Floating Nonaktif",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = if (serviceRunning) {
                                    "Jendela aktif: $activeWindowCount / $maxWindows • Geser tepi layar"
                                } else {
                                    "Aktifkan untuk memunculkan Smart Sidebar HyperOS"
                                },
                                color = Color.White.copy(alpha = 0.82f),
                                fontSize = 12.5.sp
                            )
                        }
                        Switch(
                            checked = serviceRunning,
                            onCheckedChange = onToggleService,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = HyperBlue,
                                checkedTrackColor = Color.White
                            )
                        )
                    }

                    if (activeWindowCount > 0) {
                        OutlinedButton(
                            onClick = onCloseAllWindows,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Tutup Semua Jendela ($activeWindowCount)")
                        }
                    }
                }
            }
        }

        // Instant Playground — Test HyperOS Floating Windows Immediately!
        item {
            SectionTitle("Coba Langsung (Instan Tanpa Root/Shizuku)")
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickAppletTile(
                    modifier = Modifier.weight(1f),
                    title = "Browser",
                    icon = Icons.Rounded.Language,
                    accent = HyperBlue,
                    onClick = { onLaunchApplet(AppletType.BROWSER) }
                )
                QuickAppletTile(
                    modifier = Modifier.weight(1f),
                    title = "Notes",
                    icon = Icons.Rounded.EditNote,
                    accent = HyperOrange,
                    onClick = { onLaunchApplet(AppletType.NOTES) }
                )
                QuickAppletTile(
                    modifier = Modifier.weight(1f),
                    title = "Kalkulator",
                    icon = Icons.Rounded.Calculate,
                    accent = HyperGreen,
                    onClick = { onLaunchApplet(AppletType.CALCULATOR) }
                )
            }
        }

        // Backend Priority Selector (Root > Shizuku)
        item {
            SectionTitle("Mode Engine VirtualDisplay (Prioritas Root > Shizuku)")
            Spacer(modifier = Modifier.height(8.dp))
            HyperCard {
                Text(
                    text = backendMode.label,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BackendMode.entries.forEach { mode ->
                        FilterChip(
                            selected = backendMode == mode,
                            onClick = { onSelectBackendMode(mode) },
                            label = { Text(mode.shortLabel, fontSize = 12.5.sp) }
                        )
                    }
                }
            }
        }

        // Permissions & VirtualDisplay Engine Checklist
        item {
            SectionTitle("Izin & Engine Sistem")
            Spacer(modifier = Modifier.height(8.dp))
            HyperCard {
                PermissionRow(
                    title = "Tampil di Atas Aplikasi (Wajib)",
                    subtitle = if (hasOverlayPerm) "Diizinkan — Overlay & Sidebar siap" else "Ketuk untuk mengizinkan overlay",
                    granted = hasOverlayPerm,
                    actionLabel = if (hasOverlayPerm) "Aktif" else "Izinkan",
                    onClick = onRequestOverlay
                )
                HyperDivider()
                PermissionRow(
                    title = "Root Engine (Prioritas #1)",
                    subtitle = privilegedState.rootStatus.label,
                    granted = privilegedState.rootStatus == RootStatus.CONNECTED,
                    actionLabel = if (privilegedState.rootStatus == RootStatus.CONNECTED) "Aktif" else "Minta Root",
                    onClick = onRequestRoot
                )
                HyperDivider()
                PermissionRow(
                    title = "Shizuku Engine (Cadangan #2)",
                    subtitle = if (privilegedState.activeBackend == ActiveBackend.ROOT) {
                        "Tidak diperlukan saat Root aktif (${privilegedState.shizukuStatus.label})"
                    } else {
                        privilegedState.shizukuStatus.label
                    },
                    granted = privilegedState.shizukuStatus == ShizukuStatus.CONNECTED,
                    actionLabel = if (privilegedState.shizukuStatus == ShizukuStatus.CONNECTED) "Terhubung" else "Hubungkan",
                    onClick = onRequestShizuku
                )
                HyperDivider()
                PermissionRow(
                    title = "Aksesibilitas (Split Screen)",
                    subtitle = if (hasAccessibility) "Aktif — Split Top/Bottom siap" else "Opsional untuk tombol Split di menu 3 titik",
                    granted = hasAccessibility,
                    actionLabel = if (hasAccessibility) "Aktif" else "Atur",
                    onClick = onRequestAccessibility
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    HyperDivider()
                    PermissionRow(
                        title = "Notifikasi Layanan",
                        subtitle = if (hasNotifPerm) "Diizinkan" else "Menjaga layanan tetap stabil di latar belakang",
                        granted = hasNotifPerm,
                        actionLabel = if (hasNotifPerm) "Aktif" else "Izinkan",
                        onClick = onRequestNotif
                    )
                }
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val isSystemPrivApp = remember(ctx) {
                    val info = ctx.applicationInfo
                    val isSys = (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    val isPriv = info.sourceDir.orEmpty().contains("priv-app")
                    isSys && isPriv
                }
                if (isSystemPrivApp) {
                    HyperDivider()
                    PermissionRow(
                        title = "Mode System Priv-App",
                        subtitle = "Terpasang di /system/priv-app via Modul KernelSU — izin otomatis aktif",
                        granted = true,
                        actionLabel = "System",
                        onClick = {}
                    )
                }
            }
        }

        // System Freeform Replacer (Lunaris OS / LMOFreeform LSPosed Hook + QS Tile)
        item {
            val lsposedActive = remember { com.hyperfloat.app.xposed.HyperXposedStatus.isModuleActive() }
            SectionTitle("Ganti Freeform Sistem (Lunaris OS / LMOFreeform)")
            Spacer(modifier = Modifier.height(8.dp))
            HyperCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (lsposedActive) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = if (lsposedActive) HyperGreen else HyperOrange,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (lsposedActive) "Hook LSPosed Aktif ✓" else "Hook LSPosed Belum Aktif",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (lsposedActive) HyperGreen else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (lsposedActive) {
                                "Tombol Freeform di Recent Apps & Notifikasi kini langsung membuka HyperFloat (0ms)."
                            } else {
                                "Buka LSPosed → Aktifkan HyperFloat → Centang: LMOFreeform (com.libremobileos.freeform), Launcher3, & SystemUI → Reboot."
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HyperDivider()
                Text(
                    text = "Tip tanpa LSPosed: Tambahkan tile Quick Settings 'HyperFloat' di panel notifikasi untuk langsung mengambangkan aplikasi yang sedang terbuka dalam 1 ketukan.",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun AppsTab(
    modifier: Modifier,
    pinnedPackages: List<String>,
    onTogglePin: (String) -> Unit,
    onLaunchApp: (InstalledAppInfo) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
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
            }.getOrDefault(emptyList())
        }
    }

    val filtered = remember(apps, query, pinnedPackages) {
        val base = if (query.isBlank()) apps else apps.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
        base.sortedByDescending { it.packageName in pinnedPackages }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Text(
            text = "Aplikasi Sidebar & Game Turbo",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = "Pin (${pinnedPackages.size} dipilih) untuk tampil di Smart Sidebar & Jendela Cepat Game Turbo",
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Cari aplikasi...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            items(filtered, key = { it.packageName }) { app ->
                val isPinned = app.packageName in pinnedPackages
                val appIconBitmap = remember(app.packageName) {
                    runCatching {
                        val d = context.packageManager.getApplicationIcon(app.packageName)
                        val bmp = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
                        val c = android.graphics.Canvas(bmp)
                        d.setBounds(0, 0, 96, 96)
                        d.draw(c)
                        bmp.asImageBitmap()
                    }.getOrNull()
                }
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (appIconBitmap != null) {
                            androidx.compose.foundation.Image(
                                bitmap = appIconBitmap,
                                contentDescription = app.label,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HyperBlue.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = app.label.take(2).uppercase(),
                                    color = HyperBlue,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.label,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.5.sp,
                                maxLines = 1
                            )
                            Text(
                                text = if (isPinned) "Tampil di Sidebar & Game Turbo ✓" else app.packageName,
                                fontSize = 11.sp,
                                color = if (isPinned) HyperGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        IconButton(onClick = { onTogglePin(app.packageName) }) {
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = "Pin ke Sidebar & Game Turbo",
                                tint = if (isPinned) HyperBlue else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onLaunchApp(app) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "Buka Floating",
                                tint = HyperBlue
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StyleAndGesturesTab(
    modifier: Modifier,
    prefs: HyperPrefs,
    onUpdatePrefs: ((HyperPrefs) -> HyperPrefs) -> Unit
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = "Gaya & Fisika HyperOS",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
        }

        // Smart Sidebar Config
        item {
            SectionTitle("Smart Sidebar")
            Spacer(modifier = Modifier.height(8.dp))
            HyperCard {
                ToggleRow(
                    title = "Aktifkan Smart Sidebar",
                    subtitle = "Tampilkan bilah tepi untuk akses cepat",
                    checked = prefs.sidebarEnabled,
                    onCheckedChange = { v -> onUpdatePrefs { it.copy(sidebarEnabled = v) } }
                )
                HyperDivider()
                ToggleRow(
                    title = "Auto-Hide Bilah Tepi",
                    subtitle = "Sembunyikan garis tepi otomatis saat diam (tetap bisa digeser dari tepi)",
                    checked = prefs.sidebarAutoHide,
                    onCheckedChange = { v -> onUpdatePrefs { it.copy(sidebarAutoHide = v) } }
                )
                HyperDivider()
                Column(modifier = Modifier.padding(vertical = 8.dp)) {
                    Text("Kondisi Tampil Sidebar", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = prefs.sidebarVisibilityMode.description,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SidebarVisibilityMode.entries.forEach { mode ->
                            FilterChip(
                                selected = prefs.sidebarVisibilityMode == mode,
                                onClick = { onUpdatePrefs { it.copy(sidebarVisibilityMode = mode) } },
                                label = { Text(mode.shortLabel, fontSize = 12.5.sp) }
                            )
                        }
                    }
                }
                HyperDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Posisi Tepi", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = prefs.sidebarSide == SidebarSide.LEFT,
                            onClick = { onUpdatePrefs { it.copy(sidebarSide = SidebarSide.LEFT) } },
                            label = { Text("Kiri") }
                        )
                        FilterChip(
                            selected = prefs.sidebarSide == SidebarSide.RIGHT,
                            onClick = { onUpdatePrefs { it.copy(sidebarSide = SidebarSide.RIGHT) } },
                            label = { Text("Kanan") }
                        )
                    }
                }
                HyperDivider()
                SliderRow(
                    title = "Transparansi Sidebar",
                    valueText = "${(prefs.sidebarOpacity * 100).roundToInt()}%",
                    value = prefs.sidebarOpacity,
                    range = 0.45f..1.0f,
                    onChange = { v -> onUpdatePrefs { it.copy(sidebarOpacity = v) } }
                )
            }
        }

        // Floating Window Chrome & Physics
        item {
            SectionTitle("Jendela & Animasi Spring")
            Spacer(modifier = Modifier.height(8.dp))
            HyperCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Maksimal Floating Window", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                        Text("HyperOS 2.0 mendukung hingga 2 sekaligus", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = prefs.maxFloatingWindows == 1,
                            onClick = { onUpdatePrefs { it.copy(maxFloatingWindows = 1) } },
                            label = { Text("1") }
                        )
                        FilterChip(
                            selected = prefs.maxFloatingWindows == 2,
                            onClick = { onUpdatePrefs { it.copy(maxFloatingWindows = 2) } },
                            label = { Text("2") }
                        )
                    }
                }
                HyperDivider()
                SliderRow(
                    title = "Radius Sudut Jendela",
                    valueText = "${prefs.cornerRadiusDp.roundToInt()} dp",
                    value = prefs.cornerRadiusDp,
                    range = 14f..30f,
                    onChange = { v -> onUpdatePrefs { it.copy(cornerRadiusDp = v) } }
                )
                HyperDivider()
                SliderRow(
                    title = "Skala / DPI Isi Jendela (Makin kecil = makin lega)",
                    valueText = "${prefs.windowDpi} dpi",
                    value = prefs.windowDpi.toFloat(),
                    range = 280f..440f,
                    onChange = { v -> onUpdatePrefs { it.copy(windowDpi = (v / 10f).roundToInt() * 10) } }
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = prefs.windowDpi in 310..350,
                        onClick = { onUpdatePrefs { it.copy(windowDpi = 330) } },
                        label = { Text("Lega (330)") }
                    )
                    FilterChip(
                        selected = prefs.windowDpi in 360..400,
                        onClick = { onUpdatePrefs { it.copy(windowDpi = 380) } },
                        label = { Text("HyperOS (380)") }
                    )
                    FilterChip(
                        selected = prefs.windowDpi >= 410,
                        onClick = { onUpdatePrefs { it.copy(windowDpi = 420) } },
                        label = { Text("Standar (420)") }
                    )
                }
                HyperDivider()
                ToggleRow(
                    title = "Efek Blur Latar (Android 12+)",
                    subtitle = "Frosted glass blur ala HyperOS pada sidebar & jendela",
                    checked = prefs.blurEnabled,
                    onCheckedChange = { v -> onUpdatePrefs { it.copy(blurEnabled = v) } }
                )
                HyperDivider()
                ToggleRow(
                    title = "Garis Lengkung Resize Sudut Bawah",
                    subtitle = "Indikator lengkung khas HyperOS di pojok bawah kiri/kanan",
                    checked = prefs.showCornerArcs,
                    onCheckedChange = { v -> onUpdatePrefs { it.copy(showCornerArcs = v) } }
                )
                HyperDivider()
                ToggleRow(
                    title = "Chrome Gelap (Dark Glass)",
                    subtitle = "Gunakan bingkai gelap transparan pada jendela mengambang",
                    checked = prefs.darkChrome,
                    onCheckedChange = { v -> onUpdatePrefs { it.copy(darkChrome = v) } }
                )
                HyperDivider()
                ToggleRow(
                    title = "Getaran Haptic HyperOS",
                    subtitle = "Feedback halus saat snap sudut, resize & fullscreen",
                    checked = prefs.hapticsEnabled,
                    onCheckedChange = { v -> onUpdatePrefs { it.copy(hapticsEnabled = v) } }
                )
                HyperDivider()
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    Text("Karakter Fisika Spring (Folme)", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SpringPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = prefs.springPreset == preset,
                                onClick = { onUpdatePrefs { it.copy(springPreset = preset) } },
                                label = { Text(preset.label.removePrefix("HyperOS ")) }
                            )
                        }
                    }
                }
            }
        }

        // Gesture Guide Cheat Sheet
        item {
            SectionTitle("Panduan Gestur HyperOS")
            Spacer(modifier = Modifier.height(8.dp))
            HyperCard {
                GestureGuideRow("Ketuk kapsul 3 titik atas", "Buka menu cepat: Split Atas/Bawah, Layar Penuh, Mini, Tutup")
                HyperDivider()
                GestureGuideRow("Seret kapsul atas ke pojok atas", "Snap otomatis menjadi Mini Window dengan preview ghost")
                HyperDivider()
                GestureGuideRow("Tarik pill bawah ke BAWAH", "Perluas langsung ke Layar Penuh (Fullscreen)")
                HyperDivider()
                GestureGuideRow("Tarik pill bawah ke ATAS", "Tutup jendela mengambang dengan animasi spring")
                HyperDivider()
                GestureGuideRow("Tarik sudut lengkung bawah", "Ubah ukuran bebas (tarik sangat kecil -> otomatis Mini)")
                HyperDivider()
                GestureGuideRow("Mini Window: Ketuk / 2× Ketuk", "Ketuk untuk kembali normal • 2× ketuk untuk Layar Penuh")
                HyperDivider()
                GestureGuideRow("Mini Window: Lempar / Tepi / X", "Lempar ke 4 sudut • Dorong ke tepi untuk sembunyikan • Tarik ke X untuk tutup")
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp)
    )
}

@Composable
private fun HyperCard(content: @Composable () -> Unit) {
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
private fun HyperDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .height(0.75.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    )
}

@Composable
private fun QuickAppletTile(
    modifier: Modifier,
    title: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = accent, modifier = Modifier.size(24.dp))
            }
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = if (granted) HyperGreen else HyperOrange,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Button(
            onClick = onClick,
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (granted) HyperGreen.copy(alpha = 0.16f) else HyperBlue,
                contentColor = if (granted) HyperGreen else Color.White
            )
        ) {
            Text(text = actionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
            Text(text = subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.padding(vertical = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
            Text(text = valueText, fontSize = 13.sp, color = HyperBlue, fontWeight = FontWeight.SemiBold)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun GestureGuideRow(gesture: String, effect: String) {
    Column(modifier = Modifier.padding(vertical = 6.dp)) {
        Text(text = gesture, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = HyperBlue)
        Text(text = effect, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun openOverlaySettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun checkNotifPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
}

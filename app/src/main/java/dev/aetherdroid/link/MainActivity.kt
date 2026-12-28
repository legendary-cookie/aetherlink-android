package dev.aetherdroid.link

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.math.roundToInt

// Unified AetherDroid / AetherLink Theme Palette (Dark & Light — WCAG AA/AAA verified)
data class AetherPalette(
    val isLight: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val border: Color,
    val accent: Color,
    val accentFg: Color,
    val online: Color,
    val warn: Color,
    val danger: Color,
    val text: Color,
    val muted: Color,
)

private val DarkPalette = AetherPalette(
    isLight = false,
    bg = Color(0xFF17191E),
    surface = Color(0xFF22252B),
    surfaceAlt = Color(0xFF2B2F37),
    border = Color(0xFF343840),
    accent = Color(0xFF36A9F4),
    accentFg = Color(0xFF0A1016),
    online = Color(0xFF34D399),
    warn = Color(0xFFFBBF24),
    danger = Color(0xFFDC2626),
    text = Color(0xFFF1F3F5),
    muted = Color(0xFF9AA3B0),
)

private val LightPalette = AetherPalette(
    isLight = true,
    bg = Color(0xFFF3F5F8),
    surface = Color(0xFFFFFFFF),
    surfaceAlt = Color(0xFFE9EDF3),
    border = Color(0xFFD3DAE4),
    accent = Color(0xFF0B74C4),
    accentFg = Color(0xFFFFFFFF),
    online = Color(0xFF15803D),
    warn = Color(0xFFB45309),
    danger = Color(0xFFB91C1C),
    text = Color(0xFF131720),
    muted = Color(0xFF5A6577),
)

private val LocalAetherPalette = staticCompositionLocalOf { DarkPalette }

enum class InputMode(val label: String) {
    DirectTouch("Touch"),
    VirtualGamepad("Gamepad"),
    Touchpad("Touchpad"),
    ViewOnly("View only"),
    ExternalController("Controller"),
}

enum class QualityPreset(val label: String, val bitrate: Int, val sizeArg: String, val fps: Int) {
    Low30("540p30", 2_000_000, "960x540", 30),
    Hd30("720p30", 3_500_000, "1280x720", 30),
    Hd60("720p60", 6_000_000, "1280x720", 60),
    Fhd30("1080p30", 6_500_000, "1920x1080", 30),
    Fhd60("1080p60", 10_000_000, "1920x1080", 60),
}

enum class PreviewRefresh(val label: String, val ms: Long) {
    Off("Off", 0L),
    Fast5s("5s", 5_000L),
    Normal10s("10s", 10_000L),
    Eco30s("30s", 30_000L),
}

class MainActivity : ComponentActivity() {
    var externalKeyHandler: ((Int) -> Unit)? = null
    var externalAxisHandler: ((Float, Float) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initHost = intent.getStringExtra("host") ?: "http://127.0.0.1:47290"
        val initCode = intent.getStringExtra("pair_code") ?: ""
        val initToken = intent.getStringExtra("token") ?: ""
        val initTab = intent.getIntExtra("tab", 0)
        val initGridCols = intent.getIntExtra("grid_cols", 2).coerceIn(1, 3)
        val initTheme = intent.getStringExtra("theme")
        val autoStream = intent.getBooleanExtra("auto_stream", false)
        val autoDesktop = intent.getBooleanExtra("auto_desktop", false)

        val prefs = getSharedPreferences("aetherlink_v6", Context.MODE_PRIVATE)
        val initCertPin = intent.getStringExtra("cert_pin") ?: prefs.getString("tls_pin", "").orEmpty()
        val startLight = when (initTheme) {
            "light" -> true
            "dark" -> false
            else -> prefs.getBoolean("light_theme", false)
        }
        enableEdgeToEdge(
            statusBarStyle = if (startLight) SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            else SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        setContent {
            var isLight by remember { mutableStateOf(startLight) }
            val pal = if (isLight) LightPalette else DarkPalette
            CompositionLocalProvider(LocalAetherPalette provides pal) {
                MaterialTheme(
                    colorScheme = if (isLight) {
                        lightColorScheme(
                            background = pal.bg,
                            surface = pal.surface,
                            primary = pal.accent,
                            onPrimary = pal.accentFg,
                            onBackground = pal.text,
                            onSurface = pal.text,
                        )
                    } else {
                        darkColorScheme(
                            background = pal.bg,
                            surface = pal.surface,
                            primary = pal.accent,
                            onPrimary = pal.accentFg,
                            onBackground = pal.text,
                            onSurface = pal.text,
                        )
                    }
                ) {
                    AetherLinkRoot(
                        activity = this,
                        initHost = initHost,
                        initCode = initCode,
                        initToken = initToken,
                        initCertPin = initCertPin,
                        initTab = initTab,
                        initGridCols = initGridCols,
                        autoStream = autoStream,
                        autoDesktop = autoDesktop,
                        isLight = isLight,
                        onSaveCertPin = { pin -> prefs.edit().putString("tls_pin", pin).apply() },
                        onToggleTheme = {
                            isLight = !isLight
                            prefs.edit().putBoolean("light_theme", isLight).apply()
                        },
                    )
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) {
            externalKeyHandler?.invoke(keyCode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent?): Boolean {
        if (event != null && (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
            val x = event.getAxisValue(MotionEvent.AXIS_X)
            val y = event.getAxisValue(MotionEvent.AXIS_Y)
            if (kotlin.math.abs(x) > 0.15f || kotlin.math.abs(y) > 0.15f) {
                externalAxisHandler?.invoke(x, y)
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }
}

private fun hasExternalControllerConnected(ctx: Context): Boolean {
    val im = ctx.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return false
    return im.inputDeviceIds.any { id ->
        val dev = im.getInputDevice(id) ?: return@any false
        val src = dev.sources
        ((src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) && !dev.isVirtual
    }
}

private fun setImmersiveOrientation(activity: Activity, landscape: Boolean, immersive: Boolean) {
    activity.requestedOrientation = if (landscape) {
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    } else {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
    if (immersive) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
private fun AetherLinkRoot(
    activity: MainActivity,
    initHost: String,
    initCode: String,
    initToken: String,
    initCertPin: String,
    initTab: Int,
    initGridCols: Int,
    autoStream: Boolean,
    autoDesktop: Boolean,
    isLight: Boolean,
    onSaveCertPin: (String) -> Unit,
    onToggleTheme: () -> Unit,
) {
    val p = LocalAetherPalette.current
    var tab by remember { mutableIntStateOf(initTab) }
    var hostName by remember { mutableStateOf("Gaming PC") }
    var hostUrl by remember { mutableStateOf(initHost) }
    var pairingCode by remember { mutableStateOf(initCode) }
    var token by remember { mutableStateOf(initToken) }
    var certPin by remember { mutableStateOf(initCertPin) }
    var hostOnline by remember { mutableStateOf(false) }
    var networkRttMs by remember { mutableLongStateOf(0L) }
    var hwEncoder by remember { mutableStateOf("auto") }
    var statusNote by remember { mutableStateOf("Pair with AetherDroid Desktop to start streaming.") }

    var instances by remember { mutableStateOf<List<RemoteInstance>>(emptyList()) }
    var thumbnails by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    var monitors by remember { mutableStateOf<List<RemoteMonitor>>(emptyList()) }
    var activeInstance by remember { mutableStateOf<RemoteInstance?>(null) }
    var activeDesktop by remember { mutableStateOf(autoDesktop) }
    var showBatchSheet by remember { mutableStateOf(false) }
    var previewRefresh by remember { mutableStateOf(PreviewRefresh.Fast5s) }
    var recentSessions by remember { mutableStateOf<List<String>>(emptyList()) }

    val scope = rememberCoroutineScope()
    val client = remember(hostUrl, token, certPin) {
        AetherLinkClient(hostUrl.trimEnd('/'), token.trim(), certPin.trim().ifBlank { null })
    }

    LaunchedEffect(activeInstance?.id, activeDesktop) {
        val inst = activeInstance
        when {
            activeDesktop -> setImmersiveOrientation(activity, landscape = true, immersive = true)
            inst != null -> setImmersiveOrientation(activity, landscape = inst.width >= inst.height, immersive = true)
            else -> setImmersiveOrientation(activity, landscape = false, immersive = false)
        }
    }

    LaunchedEffect(Unit) {
        if (pairingCode.length == 6 && token.isBlank()) {
            runCatching { client.completePairing(pairingCode, Build.MODEL) }
                .onSuccess {
                    token = it.sessionToken
                    hostOnline = true
                    statusNote = "Paired as ${it.role}"
                }
                .onFailure { statusNote = "Pairing failed: ${it.message}" }
        }
    }

    // Host state + instance list poller
    LaunchedEffect(token, hostUrl, certPin) {
        if (token.isBlank()) return@LaunchedEffect
        val c = AetherLinkClient(hostUrl.trimEnd('/'), token.trim(), certPin.trim().ifBlank { null })
        while (true) {
            runCatching { c.ping() }.onSuccess { ping ->
                networkRttMs = ping.rttMs
                hwEncoder = ping.hwEncoder
                hostOnline = true
            }.onFailure { hostOnline = false }

            runCatching { c.listInstances() }.onSuccess { list ->
                instances = list
                hostOnline = true
                statusNote = "${list.size} devices · RTT ${networkRttMs}ms"
                val running = list.filter { it.state == "running" || it.state == "afk_headless" }
                if (autoStream && activeInstance == null && !activeDesktop && running.isNotEmpty()) {
                    activeInstance = running.first()
                }
            }
            if (monitors.isEmpty()) {
                runCatching { c.listMonitors() }.onSuccess { monitors = it }
            }
            delay(4000)
        }
    }

    // Dedicated adaptive thumbnail refresher for running instances (respects user refresh interval, ZERO stopped polling!)
    LaunchedEffect(token, hostUrl, certPin, previewRefresh, activeInstance, activeDesktop, instances.size) {
        if (token.isBlank() || activeInstance != null || activeDesktop) return@LaunchedEffect
        val c = AetherLinkClient(hostUrl.trimEnd('/'), token.trim(), certPin.trim().ifBlank { null })
        while (true) {
            val running = instances.filter { it.state == "running" || it.state == "afk_headless" }
            if (running.isNotEmpty() && (previewRefresh != PreviewRefresh.Off || thumbnails.isEmpty())) {
                val nextThumbs = thumbnails.toMutableMap()
                for (r in running) {
                    runCatching { c.fetchThumbnailJpeg(r.id, 68) }.getOrNull()?.let { bmp ->
                        nextThumbs[r.id] = bmp
                    }
                }
                thumbnails = nextThumbs
            }
            if (previewRefresh == PreviewRefresh.Off) break
            delay(previewRefresh.ms)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = p.bg) {
        when {
            activeInstance != null -> {
                ImmersiveAndroidStreamScreen(
                    activity = activity,
                    client = client,
                    token = token,
                    pinnedCertSha256 = certPin.trim().ifBlank { null },
                    inst = activeInstance!!,
                    networkRttMs = networkRttMs,
                    onExit = {
                        recentSessions = (listOf(activeInstance!!.name) + recentSessions).distinct().take(6)
                        activeInstance = null
                    },
                )
            }
            activeDesktop -> {
                ImmersiveDesktopStreamScreen(
                    client = client,
                    token = token,
                    pinnedCertSha256 = certPin.trim().ifBlank { null },
                    monitors = monitors,
                    networkRttMs = networkRttMs,
                    hwEncoder = hwEncoder,
                    onExit = {
                        recentSessions = (listOf("Windows Desktop ($hostName)") + recentSessions).distinct().take(6)
                        activeDesktop = false
                    },
                )
            }
            else -> {
                Scaffold(
                    containerColor = p.bg,
                    bottomBar = { AetherBottomNav(selected = tab, onSelect = { tab = it }) },
                ) { pad ->
                    Box(modifier = Modifier.fillMaxSize().padding(pad)) {
                        when (tab) {
                            0 -> CompactHomeTab(
                                hostName = hostName,
                                hostOnline = hostOnline,
                                networkRttMs = networkRttMs,
                                hwEncoder = hwEncoder,
                                instances = instances,
                                thumbnails = thumbnails,
                                isLight = isLight,
                                onToggleTheme = onToggleTheme,
                                onViewAll = { tab = 1 },
                                onPair = { tab = 3 },
                                onStream = { activeInstance = it },
                                onOpenDesktop = { activeDesktop = true },
                                onStartStop = { inst, running ->
                                    scope.launch {
                                        runCatching { client.controlInstance(inst.id, if (running) "stop" else "start") }
                                        delay(1000)
                                        runCatching { client.listInstances() }.onSuccess { instances = it }
                                    }
                                },
                            )
                            1 -> AfkDevicesGridTab(
                                hostName = hostName,
                                initGridCols = initGridCols,
                                instances = instances,
                                thumbnails = thumbnails,
                                previewRefresh = previewRefresh,
                                onChangeRefresh = { previewRefresh = it },
                                onPair = { tab = 3 },
                                onStream = { activeInstance = it },
                                onStartStop = { inst, running ->
                                    scope.launch {
                                        runCatching { client.controlInstance(inst.id, if (running) "stop" else "start") }
                                        delay(1000)
                                        runCatching { client.listInstances() }.onSuccess { instances = it }
                                    }
                                },
                                onOpenBatch = { showBatchSheet = true },
                            )
                            2 -> SessionsTab(
                                hostName = hostName,
                                hostOnline = hostOnline,
                                hwEncoder = hwEncoder,
                                networkRttMs = networkRttMs,
                                instances = instances,
                                recentSessions = recentSessions,
                                onStream = { activeInstance = it },
                                onOpenDesktop = { activeDesktop = true },
                            )
                            3 -> SettingsTab(
                                hostName = hostName,
                                hostUrl = hostUrl,
                                pairingCode = pairingCode,
                                token = token,
                                certPin = certPin,
                                statusNote = statusNote,
                                isLight = isLight,
                                onToggleTheme = onToggleTheme,
                                onHostNameChange = { hostName = it },
                                onHostUrlChange = { newUrl ->
                                    if (newUrl != hostUrl) {
                                        hostUrl = newUrl
                                        token = ""
                                        hostOnline = false
                                        instances = emptyList()
                                        thumbnails = emptyMap()
                                    }
                                },
                                onCodeChange = { pairingCode = it },
                                onTokenChange = { token = it },
                                onCertPinChange = { newPin ->
                                    certPin = newPin
                                    onSaveCertPin(newPin.trim())
                                },
                                onPair = {
                                    scope.launch {
                                        runCatching { client.completePairing(pairingCode.trim(), Build.MODEL) }
                                            .onSuccess {
                                                token = it.sessionToken
                                                hostOnline = true
                                                statusNote = "Paired as ${it.role}"
                                                tab = 0
                                            }
                                            .onFailure { statusNote = "Pairing failed: ${it.message}" }
                                    }
                                },
                            )
                        }
                    }
                }

                if (showBatchSheet) {
                    BatchManagementDialog(
                        instances = instances,
                        onDismiss = { showBatchSheet = false },
                        onBatchStartAll = {
                            scope.launch {
                                val stopped = instances.filter { it.state != "running" && it.state != "afk_headless" }.map { it.id }
                                if (stopped.isNotEmpty()) runCatching { client.batchStart(stopped, 5) }
                                showBatchSheet = false
                            }
                        },
                        onBatchRestartRunning = {
                            scope.launch {
                                val running = instances.filter { it.state == "running" || it.state == "afk_headless" }.map { it.id }
                                if (running.isNotEmpty()) runCatching { client.batchRestart(running, 3) }
                                showBatchSheet = false
                            }
                        },
                        onBatchStopAll = {
                            scope.launch {
                                runCatching { client.batchStop() }
                                delay(800)
                                runCatching { client.listInstances() }.onSuccess { instances = it }
                                showBatchSheet = false
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AetherBottomNav(selected: Int, onSelect: (Int) -> Unit) {
    val p = LocalAetherPalette.current
    val items = listOf(
        Triple(0, "Home", Icons.Rounded.Home),
        Triple(1, "Devices", Icons.Rounded.GridView),
        Triple(2, "Sessions", Icons.Rounded.SportsEsports),
        Triple(3, "Settings", Icons.Rounded.Settings),
    )
    Surface(color = p.bg) {
        Column {
            HorizontalDivider(color = p.border.copy(alpha = 0.55f), thickness = 0.5.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .height(58.dp)
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEach { (idx, label, icon) ->
                    val active = selected == idx
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable { onSelect(idx) },
                    ) {
                        Icon(
                            icon,
                            contentDescription = label,
                            tint = if (active) p.accent else p.muted,
                            modifier = Modifier.size(21.dp),
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            label,
                            color = if (active) p.accent else p.muted,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 1. Compact OSLink-Class Home Tab (zero oversized hero card, immediate multi-device access, zero duplication)
 */
@Composable
private fun CompactHomeTab(
    hostName: String,
    hostOnline: Boolean,
    networkRttMs: Long,
    hwEncoder: String,
    instances: List<RemoteInstance>,
    thumbnails: Map<String, Bitmap>,
    isLight: Boolean,
    onToggleTheme: () -> Unit,
    onViewAll: () -> Unit,
    onPair: () -> Unit,
    onStream: (RemoteInstance) -> Unit,
    onOpenDesktop: () -> Unit,
    onStartStop: (RemoteInstance, Boolean) -> Unit,
) {
    val p = LocalAetherPalette.current
    val runningList = instances.filter { it.state == "running" || it.state == "afk_headless" }
    val runningFirst = runningList.firstOrNull()
    val otherInstances = instances.filter { it.id != runningFirst?.id }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 18.dp),
    ) {
        // Compact Top Bar
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Link, contentDescription = null, tint = p.accent, modifier = Modifier.size(20.dp))
                    Text("AetherLink", color = p.text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(onClick = onToggleTheme, modifier = Modifier.size(38.dp)) {
                        Icon(
                            if (isLight) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                            contentDescription = "Toggle theme",
                            tint = p.muted,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onPair, modifier = Modifier.size(38.dp)) {
                        Icon(Icons.Rounded.Add, contentDescription = "Pair host", tint = p.text, modifier = Modifier.size(21.dp))
                    }
                }
            }
        }

        // Compact Host Status Strip (clean flat surface elevation — NO heavy outline borders!)
        item {
            Surface(
                color = p.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().clickable { onViewAll() },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                        Box(
                            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(p.bg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.DesktopWindows, contentDescription = null, tint = p.accent, modifier = Modifier.size(19.dp))
                        }
                        Column {
                            Text(hostName, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(if (hostOnline) p.online else p.muted))
                                val qual = when {
                                    !hostOnline -> "Offline · Tap + to pair"
                                    networkRttMs in 1..25 -> "Excellent · ${runningList.size}/${instances.size} running"
                                    networkRttMs in 26..80 -> "Good · ${runningList.size}/${instances.size} running"
                                    else -> "Connected · ${runningList.size}/${instances.size} running"
                                }
                                Text(
                                    qual,
                                    color = if (hostOnline) p.online else p.muted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                    TextButton(onClick = onOpenDesktop, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                        Text("Desktop", color = p.accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Compact Quick Resume Horizontal Card (replaces oversized 16:9 card!)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Quick resume", color = p.muted, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                Text(
                    "Monitor all (${instances.size})",
                    color = p.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { onViewAll() },
                )
            }
        }

        item {
            if (runningFirst != null) {
                val thumb = thumbnails[runningFirst.id]
                val _enc = hwEncoder
                Surface(
                    color = p.surface,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().clickable { onStream(runningFirst) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(120.dp)
                                .height(68.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(p.bg),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (thumb != null) {
                                Image(
                                    bitmap = thumb.asImageBitmap(),
                                    contentDescription = runningFirst.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = p.muted, modifier = Modifier.size(26.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(4.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xC814171D))
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            ) {
                                Text("LIVE", color = Color(0xFF34D399), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(runningFirst.name, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${runningFirst.width}×${runningFirst.height} · Ready to stream", color = p.muted, fontSize = 12.sp)
                            Text("Tap to resume session", color = p.online, fontSize = 11.5.sp)
                        }
                        Surface(
                            color = p.accent,
                            shape = CircleShape,
                            modifier = Modifier.size(36.dp).clickable { onStream(runningFirst) },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Stream", tint = p.accentFg, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            } else {
                Surface(
                    color = p.surface,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (hostOnline) "No running devices" else "Connect your PC", color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(
                                if (hostOnline) "Start any device below to stream." else "Enter a 6-digit code from AetherDroid.",
                                color = p.muted,
                                fontSize = 12.sp,
                            )
                        }
                        if (!hostOnline) {
                            Button(
                                onClick = onPair,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentFg),
                            ) { Text("Pair", fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp) }
                        }
                    }
                }
            }
        }

        // Immediate Multi-Device List (Zero scrolling needed to reach your devices!)
        if (otherInstances.isNotEmpty()) {
            item {
                Text("Other devices", color = p.muted, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
            }
            items(otherInstances, key = { it.id }) { inst ->
                val running = inst.state == "running" || inst.state == "afk_headless"
                CompactDeviceListRow(
                    icon = Icons.Rounded.PhoneAndroid,
                    title = inst.name,
                    subtitle = if (running) "Running · Tap to stream" else "Stopped · ${inst.vcpus} cores · ${inst.ramMb / 1024} GB",
                    subtitleColor = if (running) p.online else p.muted,
                    trailingLabel = if (running) "Open" else "Start",
                    onClick = { if (running) onStream(inst) else onStartStop(inst, false) },
                )
            }
        }
    }
}

@Composable
private fun CompactDeviceListRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    subtitleColor: Color,
    trailingLabel: String? = null,
    onClick: () -> Unit,
) {
    val p = LocalAetherPalette.current
    Surface(
        color = p.surface,
        shape = RoundedCornerShape(11.dp),
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier.size(34.dp).clip(RoundedCornerShape(7.dp)).background(p.bg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = p.muted, modifier = Modifier.size(19.dp))
                }
                Column {
                    Text(title, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = subtitleColor, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (trailingLabel != null) {
                Text(trailingLabel, color = p.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 6.dp))
            } else {
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * 2. OSLink-Class Multi-Instance AFK Monitoring Tab (2-col / 3-col / List, Search, Filter, Refresh Interval, Batch)
 */
@Composable
private fun AfkDevicesGridTab(
    hostName: String,
    initGridCols: Int,
    instances: List<RemoteInstance>,
    thumbnails: Map<String, Bitmap>,
    previewRefresh: PreviewRefresh,
    onChangeRefresh: (PreviewRefresh) -> Unit,
    onPair: () -> Unit,
    onStream: (RemoteInstance) -> Unit,
    onStartStop: (RemoteInstance, Boolean) -> Unit,
    onOpenBatch: () -> Unit,
) {
    val p = LocalAetherPalette.current
    var gridCols by remember { mutableIntStateOf(initGridCols) } // 1=List, 2=2-col, 3=3-col
    var filterMode by remember { mutableStateOf("All") } // All | Running | Stopped
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val onlineCnt = instances.count { it.state == "running" || it.state == "afk_headless" }
    val filtered = remember(instances, filterMode, searchQuery) {
        instances.filter { inst ->
            val running = inst.state == "running" || inst.state == "afk_headless"
            val fOk = when (filterMode) {
                "Running" -> running
                "Stopped" -> !running
                else -> true
            }
            val qOk = searchQuery.isBlank() || inst.name.contains(searchQuery, ignoreCase = true)
            fOk && qOk
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header + Layout Switcher (2x / 3x / List) + Search + Batch
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Devices", color = p.text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("$hostName · $onlineCnt/${instances.size} online", color = p.online, fontSize = 11.5.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Search, contentDescription = "Search", tint = if (searchOpen) p.accent else p.muted, modifier = Modifier.size(20.dp))
                }
                // Cycle 2-col -> 3-col -> List
                Surface(
                    color = p.surface,
                    shape = RoundedCornerShape(7.dp),
                    border = BorderStroke(1.dp, p.border),
                    modifier = Modifier.clickable {
                        gridCols = when (gridCols) {
                            2 -> 3
                            3 -> 1
                            else -> 2
                        }
                    },
                ) {
                    Text(
                        when (gridCols) {
                            3 -> "3×"
                            2 -> "2×"
                            else -> "List"
                        },
                        color = p.accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
                IconButton(onClick = onOpenBatch, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Layers, contentDescription = "Batch", tint = p.muted, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onPair, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add", tint = p.text, modifier = Modifier.size(20.dp))
                }
            }
        }

        if (searchOpen) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Filter devices…", color = p.muted, fontSize = 13.sp) },
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Filter Chips + Preview Refresh Rate Selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("All", "Running", "Stopped").forEach { fm ->
                    val active = filterMode == fm
                    Surface(
                        color = if (active) p.accent else p.surface,
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.dp, if (active) p.accent else p.border),
                        modifier = Modifier.clickable { filterMode = fm },
                    ) {
                        Text(
                            fm,
                            color = if (active) p.accentFg else p.text,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            // Preview refresh rate pill
            Surface(
                color = p.surface,
                shape = RoundedCornerShape(7.dp),
                border = BorderStroke(1.dp, p.border),
                modifier = Modifier.clickable {
                    val entries = PreviewRefresh.entries
                    onChangeRefresh(entries[(entries.indexOf(previewRefresh) + 1) % entries.size])
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = p.muted, modifier = Modifier.size(13.dp))
                    Text(previewRefresh.label, color = p.muted, fontSize = 11.sp)
                }
            }
        }

        // Grid or Compact List
        if (gridCols == 1) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(filtered, key = { it.id }) { inst ->
                    val running = inst.state == "running" || inst.state == "afk_headless"
                    CompactDeviceListRow(
                        icon = Icons.Rounded.PhoneAndroid,
                        title = inst.name,
                        subtitle = if (running) "Running · ${inst.width}×${inst.height}" else "Stopped",
                        subtitleColor = if (running) p.online else p.muted,
                        trailingLabel = if (running) "Stream" else "Start",
                        onClick = { if (running) onStream(inst) else onStartStop(inst, false) },
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridCols),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(filtered, key = { it.id }) { inst ->
                    val running = inst.state == "running" || inst.state == "afk_headless"
                    val thumb = thumbnails[inst.id]
                    val isDense = gridCols >= 3
                    Surface(
                        color = p.surface,
                        shape = RoundedCornerShape(11.dp),
                        modifier = Modifier.fillMaxWidth().clickable {
                            if (running) onStream(inst) else onStartStop(inst, false)
                        },
                    ) {
                        Column(modifier = Modifier.padding(if (isDense) 6.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(if (isDense) 4f / 3f else 16f / 10f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(p.bg),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (running && thumb != null) {
                                    Image(
                                        bitmap = thumb.asImageBitmap(),
                                        contentDescription = inst.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Icon(
                                        Icons.Rounded.PhoneAndroid,
                                        contentDescription = null,
                                        tint = p.muted,
                                        modifier = Modifier.size(if (isDense) 20.dp else 24.dp),
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (running) p.online else p.muted)
                                )
                            }
                            Text(
                                inst.name,
                                color = p.text,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = if (isDense) 11.5.sp else 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (running) "Running" else "Stopped",
                                color = if (running) p.online else p.muted,
                                fontSize = if (isDense) 10.sp else 11.sp,
                            )
                        }
                    }
                }
            }
        }

        // Compact Batch Management Bar (borderless clean surface)
        Surface(
            color = p.surface,
            shape = RoundedCornerShape(11.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).clickable { onOpenBatch() },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Layers, contentDescription = null, tint = p.text, modifier = Modifier.size(18.dp))
                    Text("Batch start, restart & stop", color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun BatchManagementDialog(
    instances: List<RemoteInstance>,
    onDismiss: () -> Unit,
    onBatchStartAll: () -> Unit,
    onBatchRestartRunning: () -> Unit,
    onBatchStopAll: () -> Unit,
) {
    val p = LocalAetherPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface,
        title = { Text("Batch management", color = p.text, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${instances.size} devices configured on host.", color = p.muted, fontSize = 13.sp)
                Button(
                    onClick = onBatchStartAll,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentFg),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Start all stopped devices", fontWeight = FontWeight.SemiBold) }
                OutlinedButton(
                    onClick = onBatchRestartRunning,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, p.border),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Restart running devices", color = p.text) }
                OutlinedButton(
                    onClick = onBatchStopAll,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, p.danger),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Stop all running devices", color = p.danger) }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = p.muted) }
        },
    )
}

/**
 * 3. Sessions Tab
 */
@Composable
private fun SessionsTab(
    hostName: String,
    hostOnline: Boolean,
    hwEncoder: String,
    networkRttMs: Long,
    instances: List<RemoteInstance>,
    recentSessions: List<String>,
    onStream: (RemoteInstance) -> Unit,
    onOpenDesktop: () -> Unit,
) {
    val p = LocalAetherPalette.current
    val running = instances.filter { it.state == "running" || it.state == "afk_headless" }
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 18.dp),
    ) {
        item { Text("Remote sessions", color = p.text, fontWeight = FontWeight.Bold, fontSize = 18.sp) }
        item {
            val _enc = hwEncoder
            CompactDeviceListRow(
                icon = Icons.Rounded.DesktopWindows,
                title = "Windows Remote Desktop",
                subtitle = if (hostOnline) "$hostName · Low-latency stream · ${networkRttMs}ms" else "Host offline",
                subtitleColor = if (hostOnline) p.accent else p.muted,
                trailingLabel = "Connect",
                onClick = onOpenDesktop,
            )
        }
        if (running.isNotEmpty()) {
            item { Text("Active instances", color = p.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            items(running) { inst ->
                CompactDeviceListRow(
                    icon = Icons.Rounded.SportsEsports,
                    title = inst.name,
                    subtitle = "H.264 HW · ${inst.width}×${inst.height}",
                    subtitleColor = p.online,
                    trailingLabel = "Play",
                    onClick = { onStream(inst) },
                )
            }
        }
        if (recentSessions.isNotEmpty()) {
            item { Text("Recent", color = p.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            items(recentSessions) { name ->
                Surface(
                    color = p.surface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, p.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(name, color = p.text, fontSize = 13.sp, modifier = Modifier.padding(11.dp))
                }
            }
        }
    }
}

/**
 * 4. Settings & Host Pairing Tab (Includes Dark/Light theme switch)
 */
@Composable
private fun SettingsTab(
    hostName: String,
    hostUrl: String,
    pairingCode: String,
    token: String,
    certPin: String,
    statusNote: String,
    isLight: Boolean,
    onToggleTheme: () -> Unit,
    onHostNameChange: (String) -> Unit,
    onHostUrlChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onCertPinChange: (String) -> Unit,
    onPair: () -> Unit,
) {
    val p = LocalAetherPalette.current
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 22.dp),
    ) {
        item {
            Text("Settings & pairing", color = p.text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(statusNote, color = p.muted, fontSize = 12.5.sp)
        }
        item {
            Surface(
                color = p.surface,
                shape = RoundedCornerShape(9.dp),
                border = BorderStroke(1.dp, p.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Appearance", color = p.text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text(if (isLight) "Light theme" else "Dark theme", color = p.muted, fontSize = 12.sp)
                    }
                    Switch(checked = isLight, onCheckedChange = { onToggleTheme() })
                }
            }
        }
        item {
            OutlinedTextField(
                value = hostName,
                onValueChange = onHostNameChange,
                label = { Text("Host label") },
                shape = RoundedCornerShape(8.dp),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            OutlinedTextField(
                value = hostUrl,
                onValueChange = onHostUrlChange,
                label = { Text("AetherDroid host URL") },
                shape = RoundedCornerShape(8.dp),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = pairingCode,
                    onValueChange = onCodeChange,
                    label = { Text("6-digit pairing code") },
                    shape = RoundedCornerShape(8.dp),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onPair,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentFg),
                    modifier = Modifier.height(54.dp),
                ) { Text("Pair", fontWeight = FontWeight.SemiBold) }
            }
        }
        item {
            OutlinedTextField(
                value = token,
                onValueChange = onTokenChange,
                label = { Text("Active session token") },
                visualTransformation = PasswordVisualTransformation(),
                shape = RoundedCornerShape(8.dp),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            OutlinedTextField(
                value = certPin,
                onValueChange = onCertPinChange,
                label = { Text("TLS SHA-256 fingerprint (optional LAN Wi-Fi pin)") },
                placeholder = { Text("64-hex SHA-256 from AetherDroid Desktop") },
                shape = RoundedCornerShape(8.dp),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * 5. Zero-Crop Landscape Remote Gaming Screen (v0.6.0)
 * - Exact BoxWithConstraints Fit calculation (0% top/bottom crop on 19.3:9 S22 Ultra!) + Fill/1:1/Zoom modes
 * - Real Movable Left & Right Analog Sticks (thumb knob slides smoothly inside ring, springs back on release)
 * - D-Pad + L1/R1/L2/R2 + Start/Select + A/B/X/Y + Per-game layout persistence + External controller auto-hide + View-Only
 */
@Composable
private fun ImmersiveAndroidStreamScreen(
    activity: MainActivity,
    client: AetherLinkClient,
    token: String,
    pinnedCertSha256: String?,
    inst: RemoteInstance,
    networkRttMs: Long,
    onExit: () -> Unit,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("aetherlink_game_profiles", Context.MODE_PRIVATE) }
    val profKey = remember(inst.name) { inst.name.lowercase().replace(" ", "_") }
    val isLandscapeGame = inst.width >= inst.height

    val externalControllerConnected = remember { mutableStateOf(hasExternalControllerConnected(ctx)) }
    var quality by remember { mutableStateOf(QualityPreset.Hd60) }
    var scaleMode by remember {
        val saved = prefs.getString("${profKey}_scale_mode", DisplayScaleMode.Fit.name)
        mutableStateOf(DisplayScaleMode.entries.find { it.name == saved } ?: DisplayScaleMode.Fit)
    }
    var zoomFactor by remember { mutableFloatStateOf(1.25f) }
    var inputMode by remember {
        mutableStateOf(
            when {
                externalControllerConnected.value -> InputMode.ExternalController
                isLandscapeGame -> InputMode.VirtualGamepad
                else -> InputMode.DirectTouch
            }
        )
    }
    var showMenu by remember { mutableStateOf(false) }
    var editLayout by remember { mutableStateOf(false) }
    var showRightStick by remember { mutableStateOf(prefs.getBoolean("${profKey}_rstick", false)) }
    var showDpad by remember { mutableStateOf(prefs.getBoolean("${profKey}_dpad", false)) }
    var overlayAlpha by remember { mutableFloatStateOf(prefs.getFloat("${profKey}_alpha", 0.78f)) }
    var buttonScale by remember { mutableFloatStateOf(prefs.getFloat("${profKey}_bscale", 1.0f)) }
    var stickOffset by remember {
        mutableStateOf(Offset(prefs.getFloat("${profKey}_lx", 0f), prefs.getFloat("${profKey}_ly", 0f)))
    }
    var rStickOffset by remember {
        mutableStateOf(Offset(prefs.getFloat("${profKey}_rsx", 0f), prefs.getFloat("${profKey}_rsy", 0f)))
    }
    var dpadOffset by remember {
        mutableStateOf(Offset(prefs.getFloat("${profKey}_dpx", 0f), prefs.getFloat("${profKey}_dpy", 0f)))
    }
    var padOffset by remember {
        mutableStateOf(Offset(prefs.getFloat("${profKey}_rx", 0f), prefs.getFloat("${profKey}_ry", 0f)))
    }
    var forcePortrait by remember { mutableStateOf(!isLandscapeGame) }
    var profileToast by remember { mutableStateOf("") }

    // Strictly bounded priority-preserving single-consumer FIFO input queue (replaces Channel.UNLIMITED):
    // drops only stale CONTINUOUS moves/stick updates under backpressure and NEVER drops ESSENTIAL
    // touch/key/button releases or final closeWithRelease().
    val inputQueue = remember(inst.id) {
        val dispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "AetherLink-InputFIFO").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        BoundedInputQueue(
            dispatcher = dispatcher,
            maxCapacity = 64,
            essentialReserve = 32,
            onCloseDispatcher = { dispatcher.close() },
        )
    }

    // Live simultaneous gamepad state dispatched via /api/v1/instances/{id}/gamepad (slots 6..=9)
    var gpSeq by remember { mutableIntStateOf(0) }
    var gpButtons by remember { mutableIntStateOf(0) }
    var gpLx by remember { mutableIntStateOf(0) }
    var gpLy by remember { mutableIntStateOf(0) }
    var gpRx by remember { mutableIntStateOf(0) }
    var gpRy by remember { mutableIntStateOf(0) }
    var gpLt by remember { mutableIntStateOf(0) }
    var gpRt by remember { mutableIntStateOf(0) }

    fun pushGamepadPacket(priority: InputPriority = InputPriority.ESSENTIAL) {
        gpSeq = (gpSeq + 1) and 0xFFFF
        val seq = gpSeq
        val btns = gpButtons
        val lx = gpLx
        val ly = gpLy
        val rx = gpRx
        val ry = gpRy
        val lt = gpLt
        val rt = gpRt
        inputQueue.enqueue(priority) {
            client.sendGamepad(inst.id, seq, btns, lx, ly, rx, ry, lt, rt)
        }
    }

    var telemetry by remember { mutableStateOf(StreamTelemetry()) }
    var audioTelemetry by remember { mutableStateOf(AudioTelemetry()) }
    var audioMuted by remember { mutableStateOf(false) }
    var useJpegFallback by remember { mutableStateOf(false) }
    var jpegFrame by remember { mutableStateOf<Bitmap?>(null) }
    var streamState by remember { mutableStateOf("Connecting") }

    // Synchronized remote guest audio player (DEF-LINK-001)
    val audioPlayer = remember(inst.id, token, pinnedCertSha256) {
        AudioStreamPlayer(
            streamUrl = client.instanceAudioUrl(inst.id),
            token = token,
            pinnedCertSha256 = pinnedCertSha256,
            videoClockProvider = { telemetry.streamClockUs to telemetry.streamElapsedUs },
            onTelemetry = { audioTelemetry = it },
        )
    }
    DisposableEffect(audioPlayer) {
        audioPlayer.start()
        onDispose { audioPlayer.stop() }
    }
    LaunchedEffect(audioPlayer, audioMuted) {
        audioPlayer.setMuted(audioMuted)
    }

    fun saveGameProfile() {
        prefs.edit()
            .putString("${profKey}_scale_mode", scaleMode.name)
            .putBoolean("${profKey}_rstick", showRightStick)
            .putBoolean("${profKey}_dpad", showDpad)
            .putFloat("${profKey}_alpha", overlayAlpha)
            .putFloat("${profKey}_bscale", buttonScale)
            .putFloat("${profKey}_lx", stickOffset.x)
            .putFloat("${profKey}_ly", stickOffset.y)
            .putFloat("${profKey}_rsx", rStickOffset.x)
            .putFloat("${profKey}_rsy", rStickOffset.y)
            .putFloat("${profKey}_dpx", dpadOffset.x)
            .putFloat("${profKey}_dpy", dpadOffset.y)
            .putFloat("${profKey}_rx", padOffset.x)
            .putFloat("${profKey}_ry", padOffset.y)
            .apply()
    }

    fun exportProfileJson(): String = org.json.JSONObject().apply {
        put("scale_mode", scaleMode.name)
        put("rstick", showRightStick)
        put("dpad", showDpad)
        put("alpha", overlayAlpha.toDouble())
        put("bscale", buttonScale.toDouble())
        put("lx", stickOffset.x.toDouble())
        put("ly", stickOffset.y.toDouble())
        put("rsx", rStickOffset.x.toDouble())
        put("rsy", rStickOffset.y.toDouble())
        put("dpx", dpadOffset.x.toDouble())
        put("dpy", dpadOffset.y.toDouble())
        put("rx", padOffset.x.toDouble())
        put("ry", padOffset.y.toDouble())
    }.toString()

    fun importProfileJson(raw: String): Boolean = runCatching {
        val obj = org.json.JSONObject(raw)
        DisplayScaleMode.entries.find { it.name == obj.optString("scale_mode") }?.let { scaleMode = it }
        showRightStick = obj.optBoolean("rstick", showRightStick)
        showDpad = obj.optBoolean("dpad", showDpad)
        overlayAlpha = obj.optDouble("alpha", overlayAlpha.toDouble()).toFloat().coerceIn(0.25f, 1.0f)
        buttonScale = obj.optDouble("bscale", buttonScale.toDouble()).toFloat().coerceIn(0.75f, 1.35f)
        stickOffset = Offset(obj.optDouble("lx", 0.0).toFloat(), obj.optDouble("ly", 0.0).toFloat())
        rStickOffset = Offset(obj.optDouble("rsx", 0.0).toFloat(), obj.optDouble("rsy", 0.0).toFloat())
        dpadOffset = Offset(obj.optDouble("dpx", 0.0).toFloat(), obj.optDouble("dpy", 0.0).toFloat())
        padOffset = Offset(obj.optDouble("rx", 0.0).toFloat(), obj.optDouble("ry", 0.0).toFloat())
        saveGameProfile()
        true
    }.getOrDefault(false)

    // Periodic live AIMD stream-quality feedback loop to host daemon
    LaunchedEffect(inst.id, streamState) {
        while (streamState == "Live") {
            delay(4000)
            val total = (telemetry.fps.coerceAtLeast(1) * 4) + telemetry.droppedFrames
            val loss = (telemetry.droppedFrames.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)
            runCatching { client.reportStreamQuality(inst.id, networkRttMs.toInt(), loss) }
        }
    }

    // Enqueue final release-inputs and close the bounded FIFO queue on dispose so every pending
    // essential transition finishes in order, releaseInputs runs LAST, and stale moves are dropped.
    DisposableEffect(inst.id) {
        onDispose {
            inputQueue.closeWithRelease { client.releaseInputs(inst.id) }
        }
    }

    // Wire external Bluetooth / USB controller events through the same FIFO input queue
    DisposableEffect(inst.id) {
        activity.externalKeyHandler = { kc ->
            val mapped = when (kc) {
                KeyEvent.KEYCODE_BUTTON_A -> (inst.width * 0.84).toInt() to (inst.height * 0.78).toInt()
                KeyEvent.KEYCODE_BUTTON_B -> (inst.width * 0.91).toInt() to (inst.height * 0.68).toInt()
                KeyEvent.KEYCODE_BUTTON_X -> (inst.width * 0.77).toInt() to (inst.height * 0.68).toInt()
                KeyEvent.KEYCODE_BUTTON_Y -> (inst.width * 0.84).toInt() to (inst.height * 0.58).toInt()
                KeyEvent.KEYCODE_BUTTON_L1 -> (inst.width * 0.14).toInt() to (inst.height * 0.28).toInt()
                KeyEvent.KEYCODE_BUTTON_R1 -> (inst.width * 0.86).toInt() to (inst.height * 0.28).toInt()
                else -> null
            }
            if (mapped != null) {
                inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendTap(inst.id, mapped.first, mapped.second) }
            }
        }
        activity.externalAxisHandler = { ax, ay ->
            val cx = (inst.width * 0.16).toInt()
            val cy = (inst.height * 0.74).toInt()
            val tx = (cx + (ax * 140f).toInt()).coerceIn(0, (inst.width - 1).coerceAtLeast(0))
            val ty = (cy + (ay * 140f).toInt()).coerceIn(0, (inst.height - 1).coerceAtLeast(0))
            inputQueue.enqueue(InputPriority.CONTINUOUS) { client.sendSwipe(inst.id, cx, cy, tx, ty, 90) }
        }
        onDispose {
            activity.externalKeyHandler = null
            activity.externalAxisHandler = null
        }
    }

    LaunchedEffect(forcePortrait) {
        setImmersiveOrientation(activity, landscape = !forcePortrait, immersive = true)
    }

    LaunchedEffect(useJpegFallback, inst.id) {
        if (!useJpegFallback) return@LaunchedEffect
        var failures = 0
        while (useJpegFallback) {
            val t0 = System.currentTimeMillis()
            val bmp = runCatching { client.fetchThumbnailJpeg(inst.id, 72) }.getOrNull()
            if (bmp != null) {
                jpegFrame = bmp
                failures = 0
                streamState = "Live"
                telemetry = StreamTelemetry("JPEG fallback", 10, System.currentTimeMillis() - t0, bmp.width, bmp.height, true)
            } else {
                failures++
                streamState = "Reconnecting"
                if (failures >= 5) jpegFrame = null
            }
            delay(80)
        }
    }

    val streamUrl = remember(inst.id, quality) { client.instanceH264Url(inst.id, quality.bitrate, quality.sizeArg) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val videoBox = remember(containerW, containerH, inst.width, inst.height, scaleMode, zoomFactor) {
            StreamMath.computeVideoBox(containerW, containerH, inst.width, inst.height, scaleMode, zoomFactor)
        }
        val videoWdp = with(density) { videoBox.width.toDp() }
        val videoHdp = with(density) { videoBox.height.toDp() }

        // Real simultaneous multi-touch capture layer (strictly disabled in ViewOnly & EditLayout modes!)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(inst.id, editLayout, inputMode, videoBox) {
                    if (editLayout || inputMode == InputMode.ViewOnly) return@pointerInput
                    val activePointers = mutableMapOf<Long, Pair<Int, Pair<Int, Int>>>()
                    var lastMoveMs = 0L
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val batch = mutableListOf<TouchPointPayload>()
                            val now = System.currentTimeMillis()
                            var hasDown = false
                            var hasUp = false
                            for (chg in event.changes) {
                                val pid = chg.id.value
                                val mapped = StreamMath.mapScreenToGuest(
                                    chg.position.x,
                                    chg.position.y,
                                    videoBox,
                                    inst.width,
                                    inst.height,
                                )
                                if (chg.pressed && !chg.previousPressed) {
                                    if (mapped != null) {
                                        val usedSlots = activePointers.values.map { it.first }.toSet()
                                        val slot = (0..4).firstOrNull { it !in usedSlots } ?: 0
                                        activePointers[pid] = slot to mapped
                                        batch.add(TouchPointPayload(slot, mapped.first, mapped.second, "down"))
                                        hasDown = true
                                    }
                                } else if (!chg.pressed && chg.previousPressed) {
                                    val prev = activePointers.remove(pid)
                                    if (prev != null) {
                                        val pt = mapped ?: prev.second
                                        batch.add(TouchPointPayload(prev.first, pt.first, pt.second, "up", 0))
                                        hasUp = true
                                    }
                                } else if (chg.pressed) {
                                    val prev = activePointers[pid]
                                    if (prev != null && mapped != null && now - lastMoveMs >= 24L) {
                                        activePointers[pid] = prev.first to mapped
                                        batch.add(TouchPointPayload(prev.first, mapped.first, mapped.second, "move"))
                                    }
                                }
                            }
                            if (batch.isNotEmpty()) {
                                if (!hasDown && !hasUp) lastMoveMs = now
                                val sendList = batch.toList()
                                val prio = when {
                                    hasUp -> InputPriority.ESSENTIAL_RELEASE
                                    hasDown -> InputPriority.ESSENTIAL
                                    else -> InputPriority.CONTINUOUS
                                }
                                inputQueue.enqueue(prio) { client.sendMultiTouch(inst.id, sendList) }
                            }
                        }
                    }
                },
        ) {
            // 1. EXACT ZERO-CROP Hardware-Decoded H.264 Video SurfaceView!
            if (!useJpegFallback) {
                key(streamUrl) {
                    AndroidView(
                        factory = { context ->
                            SurfaceView(context).apply {
                                var player: H264StreamPlayer? = null
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(h: SurfaceHolder) {
                                        player?.stop()
                                        player = H264StreamPlayer(
                                            streamUrl = streamUrl,
                                            token = token,
                                            surface = h.surface,
                                            width = inst.width,
                                            height = inst.height,
                                            onStats = { st ->
                                                telemetry = st
                                                streamState = "Live"
                                            },
                                            onFallbackNeeded = { useJpegFallback = true },
                                            pinnedCertSha256 = pinnedCertSha256,
                                        ).also { it.start() }
                                    }
                                    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
                                    override fun surfaceDestroyed(h: SurfaceHolder) {
                                        player?.stop()
                                        player = null
                                    }
                                })
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.Center)
                            .requiredSize(width = videoWdp, height = videoHdp),
                    )
                }
            } else if (jpegFrame != null) {
                Image(
                    bitmap = jpegFrame!!.asImageBitmap(),
                    contentDescription = "Live Android Stream",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .requiredSize(width = videoWdp, height = videoHdp),
                )
            }

            if (streamState != "Live" && jpegFrame == null) {
                Text("$streamState to ${inst.name}…", color = DarkPalette.muted, modifier = Modifier.align(Alignment.Center))
            }

            // 2. Compact Top Status Pill (never blocks game HUD — sleek 28dp translucent capsule)
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xB814171D))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                    .clickable { showMenu = !showMenu }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                val dotCol = when (streamState) {
                    "Live" -> DarkPalette.online
                    "Reconnecting" -> DarkPalette.warn
                    else -> DarkPalette.muted
                }
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotCol))
                Text(
                    if (streamState == "Live") {
                        val fpsDisp = if (telemetry.fps > 0) "${telemetry.fps} FPS" else quality.label
                        "${telemetry.height}p · $fpsDisp · ${networkRttMs}ms · ${scaleMode.label}"
                    } else {
                        streamState
                    },
                    color = DarkPalette.text,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                Icon(Icons.Rounded.Settings, contentDescription = "Session menu", tint = DarkPalette.text, modifier = Modifier.size(14.dp))
            }

            // 3. Full Pro Movable Virtual Gamepad (auto-hidden in ViewOnly / ExternalController / DirectTouch)
            if (inputMode == InputMode.VirtualGamepad) {
                // Shoulder & Trigger Buttons (L1/L2 top-left, R1/R2 top-right) with cutout safe-area insets
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .displayCutoutPadding()
                        .padding(start = 18.dp, top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ShoulderPill("L1", overlayAlpha) {
                        inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendTap(inst.id, (inst.width * 0.14).toInt(), (inst.height * 0.25).toInt()) }
                    }
                    ShoulderPill("L2", overlayAlpha) {
                        gpLt = 240; pushGamepadPacket(InputPriority.ESSENTIAL)
                        scope.launch { delay(90); gpLt = 0; pushGamepadPacket(InputPriority.ESSENTIAL_RELEASE) }
                    }
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .displayCutoutPadding()
                        .padding(end = 18.dp, top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ShoulderPill("R2", overlayAlpha) {
                        gpRt = 240; pushGamepadPacket(InputPriority.ESSENTIAL)
                        scope.launch { delay(90); gpRt = 0; pushGamepadPacket(InputPriority.ESSENTIAL_RELEASE) }
                    }
                    ShoulderPill("R1", overlayAlpha) {
                        inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendTap(inst.id, (inst.width * 0.86).toInt(), (inst.height * 0.25).toInt()) }
                    }
                }

                // Subtle Select / Start center-bottom pills cleared cleanly above system navigation bar
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ShoulderPill("SELECT", overlayAlpha * 0.85f) {
                        inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendKey(inst.id, 4) }
                    }
                    ShoulderPill("START", overlayAlpha * 0.85f) {
                        inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendKey(inst.id, 82) }
                    }
                }

                // REAL MOVABLE LEFT ANALOG STICK wired to persistent gRPC gamepad slots (6..=9)
                MovableAnalogStick(
                    label = "L",
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .padding(start = 24.dp, bottom = 22.dp)
                        .offset { IntOffset(stickOffset.x.roundToInt(), stickOffset.y.roundToInt()) },
                    sizeDp = 112.dp * buttonScale,
                    alpha = overlayAlpha,
                    editLayout = editLayout,
                    onMoveControl = { stickOffset += it },
                    onVectorChanged = { nx, ny ->
                        gpLx = (nx * 32767f).roundToInt().coerceIn(-32767, 32767)
                        gpLy = (-ny * 32767f).roundToInt().coerceIn(-32767, 32767)
                        val isRelease = gpLx == 0 && gpLy == 0
                        pushGamepadPacket(if (isRelease) InputPriority.ESSENTIAL_RELEASE else InputPriority.CONTINUOUS)
                    },
                )

                // Optional D-Pad (movable in editLayout mode!)
                if (showDpad) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 20.dp)
                            .offset { IntOffset(dpadOffset.x.roundToInt(), dpadOffset.y.roundToInt()) }
                            .size(96.dp * buttonScale)
                            .pointerInput(editLayout) {
                                if (!editLayout) return@pointerInput
                                detectDragGestures { _, d -> dpadOffset += d }
                            },
                    ) {
                        val b = 30.dp * buttonScale
                        OverlayButton("▲", Alignment.TopCenter, b, overlayAlpha) {
                            inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendKey(inst.id, 19) }
                        }
                        OverlayButton("▼", Alignment.BottomCenter, b, overlayAlpha) {
                            inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendKey(inst.id, 20) }
                        }
                        OverlayButton("◀", Alignment.CenterStart, b, overlayAlpha) {
                            inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendKey(inst.id, 21) }
                        }
                        OverlayButton("▶", Alignment.CenterEnd, b, overlayAlpha) {
                            inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendKey(inst.id, 22) }
                        }
                    }
                }

                // Optional Right Analog Stick (movable in editLayout mode + live gamepad right stick!)
                if (showRightStick) {
                    MovableAnalogStick(
                        label = "R",
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .navigationBarsPadding()
                            .displayCutoutPadding()
                            .padding(end = 186.dp, bottom = 22.dp)
                            .offset { IntOffset(rStickOffset.x.roundToInt(), rStickOffset.y.roundToInt()) },
                        sizeDp = 92.dp * buttonScale,
                        alpha = overlayAlpha,
                        editLayout = editLayout,
                        onMoveControl = { rStickOffset += it },
                        onVectorChanged = { nx, ny ->
                            gpRx = (nx * 32767f).roundToInt().coerceIn(-32767, 32767)
                            gpRy = (-ny * 32767f).roundToInt().coerceIn(-32767, 32767)
                            val isRelease = gpRx == 0 && gpRy == 0
                            pushGamepadPacket(if (isRelease) InputPriority.ESSENTIAL_RELEASE else InputPriority.CONTINUOUS)
                        },
                    )
                }

                // Right A/B/X/Y Cluster (draggable in editLayout mode + wired to gamepad packet!)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .padding(end = 24.dp, bottom = 18.dp)
                        .offset { IntOffset(padOffset.x.roundToInt(), padOffset.y.roundToInt()) }
                        .size(144.dp * buttonScale)
                        .pointerInput(editLayout) {
                            if (!editLayout) return@pointerInput
                            detectDragGestures { _, d -> padOffset += d }
                        },
                ) {
                    val btnSz = 46.dp * buttonScale
                    OverlayButton("Y", Alignment.TopCenter, btnSz, overlayAlpha) {
                        gpButtons = gpButtons or 0x8000; pushGamepadPacket(InputPriority.ESSENTIAL)
                        scope.launch { delay(80); gpButtons = gpButtons and 0x8000.inv(); pushGamepadPacket(InputPriority.ESSENTIAL_RELEASE) }
                    }
                    OverlayButton("X", Alignment.CenterStart, btnSz, overlayAlpha) {
                        gpButtons = gpButtons or 0x4000; pushGamepadPacket(InputPriority.ESSENTIAL)
                        scope.launch { delay(80); gpButtons = gpButtons and 0x4000.inv(); pushGamepadPacket(InputPriority.ESSENTIAL_RELEASE) }
                    }
                    OverlayButton("B", Alignment.CenterEnd, btnSz, overlayAlpha) {
                        gpButtons = gpButtons or 0x2000; pushGamepadPacket(InputPriority.ESSENTIAL)
                        scope.launch { delay(80); gpButtons = gpButtons and 0x2000.inv(); pushGamepadPacket(InputPriority.ESSENTIAL_RELEASE) }
                    }
                    OverlayButton("A", Alignment.BottomCenter, btnSz, overlayAlpha) {
                        gpButtons = gpButtons or 0x1000; pushGamepadPacket(InputPriority.ESSENTIAL)
                        scope.launch { delay(80); gpButtons = gpButtons and 0x1000.inv(); pushGamepadPacket(InputPriority.ESSENTIAL_RELEASE) }
                    }
                }
            }

            // 4. Floating Session Control Menu
            if (showMenu) {
                Surface(
                    color = Color(0xF017191E),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, DarkPalette.border),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 40.dp)
                        .widthIn(max = 500.dp)
                        .padding(horizontal = 14.dp),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column {
                                Text(inst.name, color = DarkPalette.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(
                                    "RTT ${networkRttMs}ms · Dec ${telemetry.decodeMs}ms · Audio ${if (audioMuted) "Muted" else if (audioTelemetry.connected) "${audioTelemetry.bufferMs}ms" else audioTelemetry.source} · A/V ${audioTelemetry.avOffsetMs}ms · ${telemetry.fps} FPS",
                                    color = DarkPalette.muted,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                )
                            }
                            IconButton(onClick = { showMenu = false }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = DarkPalette.muted)
                            }
                        }

                        // Scaling Mode (Fit / Fill / 1:1 / Zoom)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Display", color = DarkPalette.muted, fontSize = 11.sp)
                            DisplayScaleMode.entries.forEach { sm ->
                                FilterChip(
                                    selected = scaleMode == sm,
                                    onClick = { scaleMode = sm; saveGameProfile() },
                                    label = { Text(sm.label, fontSize = 11.sp) },
                                )
                            }
                        }

                        // Quality Presets
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Stream", color = DarkPalette.muted, fontSize = 11.sp)
                            QualityPreset.entries.forEach { q ->
                                FilterChip(
                                    selected = quality == q,
                                    onClick = { quality = q; useJpegFallback = false },
                                    label = { Text(q.label, fontSize = 11.sp) },
                                )
                            }
                        }

                        // Input Mode + Extra Controls
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf(InputMode.DirectTouch, InputMode.VirtualGamepad, InputMode.ViewOnly, InputMode.ExternalController).forEach { m ->
                                FilterChip(
                                    selected = inputMode == m,
                                    onClick = { inputMode = m },
                                    label = { Text(m.label, fontSize = 11.sp) },
                                )
                            }
                        }

                        if (inputMode == InputMode.VirtualGamepad) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(
                                    selected = showRightStick,
                                    onClick = { showRightStick = !showRightStick; saveGameProfile() },
                                    label = { Text("Right Stick", fontSize = 11.sp) },
                                )
                                FilterChip(
                                    selected = showDpad,
                                    onClick = { showDpad = !showDpad; saveGameProfile() },
                                    label = { Text("D-Pad", fontSize = 11.sp) },
                                )
                                Text("Alpha", color = DarkPalette.muted, fontSize = 10.5.sp)
                                Slider(
                                    value = overlayAlpha,
                                    onValueChange = { overlayAlpha = it },
                                    onValueChangeFinished = { saveGameProfile() },
                                    valueRange = 0.25f..1.0f,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Size", color = DarkPalette.muted, fontSize = 10.5.sp)
                                Slider(
                                    value = buttonScale,
                                    onValueChange = { buttonScale = it },
                                    onValueChangeFinished = { saveGameProfile() },
                                    valueRange = 0.75f..1.35f,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(
                                    onClick = {
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("aetherlink-profile", exportProfileJson()))
                                        profileToast = "Profile exported"
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) { Text("Export", fontSize = 10.5.sp) }
                                OutlinedButton(
                                    onClick = {
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val raw = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                                        profileToast = if (importProfileJson(raw)) "Profile imported" else "Invalid JSON"
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) { Text("Import", fontSize = 10.5.sp) }
                            }
                            if (profileToast.isNotEmpty()) {
                                Text(profileToast, color = DarkPalette.accent, fontSize = 10.5.sp)
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                IconButton(onClick = { audioMuted = !audioMuted }, modifier = Modifier.size(36.dp)) {
                                    Icon(
                                        if (audioMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = if (audioMuted) "Unmute audio" else "Mute audio",
                                        tint = if (audioMuted) DarkPalette.warn else DarkPalette.online,
                                    )
                                }
                                IconButton(onClick = { inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendKey(inst.id, 4) } }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = DarkPalette.text)
                                }
                                IconButton(onClick = { inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendKey(inst.id, 3) } }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Rounded.Home, contentDescription = "Home", tint = DarkPalette.text)
                                }
                                IconButton(onClick = { forcePortrait = !forcePortrait }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Rounded.ScreenRotation, contentDescription = "Rotate", tint = DarkPalette.accent)
                                }
                                IconButton(
                                    onClick = {
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                                        if (txt.isNotBlank()) scope.launch { runCatching { client.sendClipboard(inst.id, txt) } }
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(Icons.Rounded.ContentPaste, contentDescription = "Sync clipboard", tint = DarkPalette.text)
                                }
                                IconButton(onClick = { editLayout = !editLayout; showMenu = false }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Rounded.OpenWith, contentDescription = "Reposition controls", tint = if (editLayout) DarkPalette.accent else DarkPalette.text)
                                }
                            }
                            Button(
                                onClick = onExit,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = DarkPalette.danger, contentColor = Color.White),
                            ) { Text("Disconnect", fontSize = 11.5.sp) }
                        }
                    }
                }
            }

            if (editLayout) {
                Button(
                    onClick = { editLayout = false; saveGameProfile() },
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = DarkPalette.accent, contentColor = DarkPalette.accentFg),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
                ) { Text("Save per-game layout", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

/**
 * True Movable Analog Stick: inner thumb knob slides smoothly inside the ring and springs back on release!
 */
@Composable
private fun MovableAnalogStick(
    label: String,
    modifier: Modifier,
    sizeDp: Dp,
    alpha: Float,
    editLayout: Boolean,
    onMoveControl: (Offset) -> Unit,
    onVectorChanged: (Float, Float) -> Unit,
) {
    val density = LocalDensity.current
    val maxRadiusPx = with(density) { (sizeDp * 0.31f).toPx() }
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    var lastSentMs by remember { mutableLongStateOf(0L) }

    // Sculpted ergonomic translucent analog stick (OSLink / Steam Link / Backbone polish)
    Box(
        modifier = modifier
            .size(sizeDp)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    listOf(
                        Color(0xFF0E1117).copy(alpha = 0.52f * alpha),
                        Color(0xFF1F2633).copy(alpha = 0.34f * alpha),
                    )
                )
            )
            .border(1.2.dp, Color.White.copy(alpha = 0.24f * alpha), CircleShape)
            .pointerInput(editLayout, maxRadiusPx) {
                var accum = Offset.Zero
                detectDragGestures(
                    onDragStart = { accum = Offset.Zero; knobOffset = Offset.Zero },
                    onDrag = { _, drag ->
                        if (editLayout) {
                            onMoveControl(drag)
                        } else {
                            accum += drag
                            val vec = StreamMath.computeAnalogVector(accum.x, accum.y, maxRadiusPx)
                            knobOffset = Offset(vec.knobDx, vec.knobDy)
                            val now = System.currentTimeMillis()
                            if ((vec.normX != 0f || vec.normY != 0f) && now - lastSentMs >= 95L) {
                                lastSentMs = now
                                onVectorChanged(vec.normX, vec.normY)
                            }
                        }
                    },
                    onDragEnd = {
                        if (!editLayout) {
                            onVectorChanged(0f, 0f)
                            knobOffset = Offset.Zero
                        }
                    },
                    onDragCancel = {
                        if (!editLayout) onVectorChanged(0f, 0f)
                        knobOffset = Offset.Zero
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // Inner recessed guide ring
        Box(
            modifier = Modifier
                .size(sizeDp * 0.72f)
                .clip(CircleShape)
                .border(0.8.dp, Color.White.copy(alpha = 0.12f * alpha), CircleShape)
        )
        // Sculpted Sliding Thumb Cap with soft metallic sheen
        Box(
            modifier = Modifier
                .offset { IntOffset(knobOffset.x.roundToInt(), knobOffset.y.roundToInt()) }
                .size(sizeDp * 0.42f)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color(0xFF3A4454).copy(alpha = 0.78f * alpha),
                            Color(0xFF1B202A).copy(alpha = 0.82f * alpha),
                        )
                    )
                )
                .border(1.2.dp, Color.White.copy(alpha = 0.48f * alpha), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = Color.White.copy(alpha = 0.90f * alpha), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ShoulderPill(label: String, alpha: Float, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF28303E).copy(alpha = 0.68f * alpha),
                        Color(0xFF141820).copy(alpha = 0.72f * alpha),
                    )
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.28f * alpha), RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White.copy(alpha = 0.92f * alpha), fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
    }
}

@Composable
private fun BoxScope.OverlayButton(
    label: String,
    align: Alignment,
    size: Dp,
    alpha: Float,
    onClick: () -> Unit,
) {
    val accentRing = when (label) {
        "A" -> Color(0xFF4ADE80)
        "B" -> Color(0xFFF87171)
        "X" -> Color(0xFF60A5FA)
        "Y" -> Color(0xFFFBBF24)
        else -> Color.White
    }
    Box(
        modifier = Modifier
            .align(align)
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF2C3442).copy(alpha = 0.72f * alpha),
                        Color(0xFF141820).copy(alpha = 0.78f * alpha),
                    )
                )
            )
            .border(1.4.dp, accentRing.copy(alpha = 0.55f * alpha), CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White.copy(alpha = 0.95f * alpha), fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

/**
 * 6. Full Interactive Remote Desktop Screen (v0.6.0)
 * - Exact Fit rendering + Pinch-to-Zoom & Pan
 * - Left click, Right click (long press or toggle), Double click, Scroll Up/Down, Keyboard text & Windows hotkeys!
 */
@Composable
private fun ImmersiveDesktopStreamScreen(
    client: AetherLinkClient,
    token: String,
    pinnedCertSha256: String?,
    monitors: List<RemoteMonitor>,
    networkRttMs: Long,
    hwEncoder: String,
    onExit: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var selectedMonitor by remember { mutableIntStateOf(0) }
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var rightClickMode by remember { mutableStateOf(false) }
    var showKeyboardSheet by remember { mutableStateOf(false) }
    var keyboardText by remember { mutableStateOf("") }
    var useFallback by remember { mutableStateOf(false) }
    var fallbackBmp by remember { mutableStateOf<Bitmap?>(null) }
    var denied by remember { mutableStateOf(false) }
    var telemetry by remember { mutableStateOf(StreamTelemetry()) }
    var desktopAudioMuted by remember { mutableStateOf(false) }

    // Synchronized Windows desktop loopback audio player (DEF-LINK-001)
    val desktopAudioPlayer = remember(token, pinnedCertSha256) {
        AudioStreamPlayer(
            streamUrl = client.desktopAudioUrl(),
            token = token,
            pinnedCertSha256 = pinnedCertSha256,
            videoClockProvider = { telemetry.streamClockUs to telemetry.streamElapsedUs },
        )
    }
    DisposableEffect(desktopAudioPlayer) {
        desktopAudioPlayer.start()
        onDispose { desktopAudioPlayer.stop() }
    }
    LaunchedEffect(desktopAudioPlayer, desktopAudioMuted) {
        desktopAudioPlayer.setMuted(desktopAudioMuted)
    }

    val url = remember(selectedMonitor) {
        client.desktopH264Url(selectedMonitor, 1280, 720, 30, 6_000_000)
    }

    LaunchedEffect(useFallback) {
        if (!useFallback) return@LaunchedEffect
        while (useFallback) {
            val bmp = runCatching { client.fetchDesktopFrame() }.getOrNull()
            if (bmp != null) {
                fallbackBmp = bmp
                denied = false
            } else {
                denied = true
            }
            delay(500)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val cw = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val ch = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val box = remember(cw, ch) { StreamMath.computeVideoBox(cw, ch, 1280, 720, DisplayScaleMode.Fit) }
        val drawWdp = with(density) { box.width.toDp() }
        val drawHdp = with(density) { box.height.toDp() }

        fun toNorm(off: Offset): Pair<Float, Float>? =
            StreamMath.mapZoomedScreenToNorm(off.x, off.y, cw, ch, box, scale, pan.x, pan.y)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(selectedMonitor, rightClickMode, box, scale, pan) {
                    detectTapGestures(
                        onTap = { off ->
                            toNorm(off)?.let { (nx, ny) ->
                                val act = if (rightClickMode) "right_click" else "left_click"
                                scope.launch { runCatching { client.sendDesktopInput(selectedMonitor, act, nx, ny) } }
                            }
                        },
                        onDoubleTap = { off ->
                            toNorm(off)?.let { (nx, ny) ->
                                scope.launch { runCatching { client.sendDesktopInput(selectedMonitor, "double_click", nx, ny) } }
                            }
                        },
                        onLongPress = { off ->
                            toNorm(off)?.let { (nx, ny) ->
                                scope.launch { runCatching { client.sendDesktopInput(selectedMonitor, "right_click", nx, ny) } }
                            }
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, panDelta, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 3f)
                        pan = if (scale > 1f) pan + panDelta else Offset.Zero
                    }
                },
        ) {
            if (!useFallback) {
                key(url) {
                    AndroidView(
                        factory = { context ->
                            SurfaceView(context).apply {
                                var player: H264StreamPlayer? = null
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(h: SurfaceHolder) {
                                        player?.stop()
                                        player = H264StreamPlayer(
                                            streamUrl = url,
                                            token = token,
                                            surface = h.surface,
                                            width = 1280,
                                            height = 720,
                                            onStats = { telemetry = it },
                                            onFallbackNeeded = { useFallback = true },
                                            pinnedCertSha256 = pinnedCertSha256,
                                        ).also { it.start() }
                                    }
                                    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
                                    override fun surfaceDestroyed(h: SurfaceHolder) {
                                        player?.stop()
                                        player = null
                                    }
                                })
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.Center)
                            .requiredSize(drawWdp, drawHdp)
                            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = pan.x, translationY = pan.y),
                    )
                }
            } else if (fallbackBmp != null) {
                Image(
                    bitmap = fallbackBmp!!.asImageBitmap(),
                    contentDescription = "Windows Desktop",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .requiredSize(drawWdp, drawHdp)
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = pan.x, translationY = pan.y),
                )
            } else if (denied) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = DarkPalette.accent, modifier = Modifier.size(34.dp))
                    Text("Full Desktop Mode Protected", color = DarkPalette.text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Authorize Full Windows Desktop Mode in AetherDroid Desktop → Remote.", color = DarkPalette.muted, fontSize = 13.sp)
                    Button(
                        onClick = onExit,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DarkPalette.accent, contentColor = DarkPalette.accentFg),
                    ) { Text("Back", fontWeight = FontWeight.SemiBold) }
                }
            }

            // Minimal Non-Obstructive Top Remote Desktop Pill (clean user-facing status; technical encoder moved to diagnostics)
            val _enc = hwEncoder
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xC814171D))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(DarkPalette.online))
                Text(
                    if (telemetry.fps > 0) "${telemetry.fps} FPS · ${networkRttMs}ms" else "Connected · ${networkRttMs}ms",
                    color = DarkPalette.text,
                    fontSize = 11.sp,
                )
                TextButton(
                    onClick = { rightClickMode = !rightClickMode },
                    contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                    modifier = Modifier.height(26.dp),
                ) {
                    Text(if (rightClickMode) "R-Click" else "L-Click", color = if (rightClickMode) DarkPalette.warn else DarkPalette.accent, fontSize = 10.5.sp)
                }
                IconButton(
                    onClick = { scope.launch { runCatching { client.sendDesktopInput(selectedMonitor, "scroll", wheelDelta = 240) } } },
                    modifier = Modifier.size(26.dp),
                ) { Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Scroll up", tint = DarkPalette.text, modifier = Modifier.size(16.dp)) }
                IconButton(
                    onClick = { scope.launch { runCatching { client.sendDesktopInput(selectedMonitor, "scroll", wheelDelta = -240) } } },
                    modifier = Modifier.size(26.dp),
                ) { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Scroll down", tint = DarkPalette.text, modifier = Modifier.size(16.dp)) }
                IconButton(
                    onClick = { desktopAudioMuted = !desktopAudioMuted },
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(
                        if (desktopAudioMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (desktopAudioMuted) "Unmute desktop audio" else "Mute desktop audio",
                        tint = if (desktopAudioMuted) DarkPalette.warn else DarkPalette.online,
                        modifier = Modifier.size(15.dp),
                    )
                }
                IconButton(
                    onClick = { showKeyboardSheet = !showKeyboardSheet },
                    modifier = Modifier.size(26.dp),
                ) { Icon(Icons.Rounded.Keyboard, contentDescription = "Keyboard", tint = if (showKeyboardSheet) DarkPalette.accent else DarkPalette.text, modifier = Modifier.size(15.dp)) }
                if (monitors.size > 1) {
                    TextButton(
                        onClick = { selectedMonitor = (selectedMonitor + 1) % monitors.size; useFallback = false },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp),
                    ) { Text("M${selectedMonitor + 1}", color = DarkPalette.accent, fontSize = 10.5.sp) }
                }
                TextButton(
                    onClick = { scale = 1f; pan = Offset.Zero },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    modifier = Modifier.height(26.dp),
                ) { Text("1:1", color = DarkPalette.muted, fontSize = 10.5.sp) }
                IconButton(onClick = onExit, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close desktop", tint = Color(0xFFF87171), modifier = Modifier.size(15.dp))
                }
            }

            // Floating Remote Keyboard & Windows Hotkeys Bar
            if (showKeyboardSheet) {
                Surface(
                    color = Color(0xF017191E),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, DarkPalette.border),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp, start = 16.dp, end = 16.dp)
                        .widthIn(max = 520.dp),
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = keyboardText,
                                onValueChange = { keyboardText = it },
                                placeholder = { Text("Type text to Windows…", fontSize = 12.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    val txt = keyboardText
                                    if (txt.isNotEmpty()) {
                                        scope.launch { runCatching { client.sendDesktopInput(selectedMonitor, "keys", text = txt) } }
                                        keyboardText = ""
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = DarkPalette.accent, contentColor = DarkPalette.accentFg),
                            ) { Text("Send", fontSize = 12.sp) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("esc" to "Esc", "enter" to "Enter", "backspace" to "Bksp", "tab" to "Tab", "win" to "Win", "alt_tab" to "Alt+Tab", "ctrl_c" to "Ctrl+C", "ctrl_v" to "Ctrl+V").forEach { (k, lbl) ->
                                Surface(
                                    color = DarkPalette.surface,
                                    shape = RoundedCornerShape(6.dp),
                                    border = BorderStroke(1.dp, DarkPalette.border),
                                    modifier = Modifier.clickable {
                                        scope.launch { runCatching { client.sendDesktopInput(selectedMonitor, "keys", hotkey = k) } }
                                    },
                                ) {
                                    Text(lbl, color = DarkPalette.text, fontSize = 10.5.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

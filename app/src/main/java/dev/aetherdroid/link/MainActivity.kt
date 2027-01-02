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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.Executors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

internal val DarkPalette = AetherPalette(
    isLight = false,
    bg = Color(0xFF12151B),
    surface = Color(0xFF191D25),
    surfaceAlt = Color(0xFF222733),
    border = Color(0xFF2A3140),
    accent = Color(0xFF2E9BFF),
    accentFg = Color(0xFF081018),
    online = Color(0xFF34D399),
    warn = Color(0xFFF5B942),
    danger = Color(0xFFDC3545),
    text = Color(0xFFF2F5F9),
    muted = Color(0xFF8792A4),
)

internal val LightPalette = AetherPalette(
    isLight = true,
    bg = Color(0xFFF4F6F9),
    surface = Color(0xFFFFFFFF),
    surfaceAlt = Color(0xFFE9EEF5),
    border = Color(0xFFD0D8E4),
    accent = Color(0xFF0066CC),
    accentFg = Color(0xFFFFFFFF),
    online = Color(0xFF047857),
    warn = Color(0xFFB45309),
    danger = Color(0xFFB91C1C),
    text = Color(0xFF141923),
    muted = Color(0xFF5D697E),
)

internal val LocalAetherPalette = staticCompositionLocalOf { DarkPalette }

enum class InputMode(val label: String) {
    DirectTouch("Touch"),
    VirtualGamepad("Gamepad"),
    Touchpad("Touchpad"),
    KeyboardMouse("KB + Mouse"),
    ViewOnly("View only"),
    ExternalController("Controller"),
}

enum class QualityPreset(val label: String, val bitrate: Int, val sizeArg: String, val fps: Int) {
    Low30("540p30", 2_000_000, "960x540", 30),
    Hd30("720p30", 3_500_000, "1280x720", 30),
    Hd60("720p60", 6_000_000, "1280x720", 60),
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
    initCertPin: String = "",
    initTab: Int,
    initGridCols: Int,
    autoStream: Boolean,
    autoDesktop: Boolean,
    isLight: Boolean,
    onSaveCertPin: (String) -> Unit = {},
    onToggleTheme: () -> Unit,
) {
    val p = LocalAetherPalette.current
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(initTab) }
    val initialLoad = remember { SavedHostsStore.loadResult(ctx) }
    var storeCorruptError by remember {
        mutableStateOf((initialLoad as? SavedHostsLoadResult.DecryptionFailed)?.reason)
    }
    val initialSaved = remember {
        if (initToken.isBlank() && initCode.isBlank()) {
            (initialLoad as? SavedHostsLoadResult.Ok)?.hosts?.firstOrNull()
        } else null
    }
    var savedHosts by remember {
        mutableStateOf((initialLoad as? SavedHostsLoadResult.Ok)?.hosts ?: emptyList())
    }
    var hostName by remember { mutableStateOf(initialSaved?.hostName ?: "Gaming PC") }
    var hostUrl by remember { mutableStateOf(initialSaved?.hostUrl ?: initHost) }
    var pairingCode by remember { mutableStateOf(initCode) }
    var token by remember { mutableStateOf(initialSaved?.sessionToken ?: initToken) }
    var certPin by remember { mutableStateOf(initialSaved?.certPin ?: initCertPin) }
    var hostOnline by remember { mutableStateOf(false) }
    var networkRttMs by remember { mutableLongStateOf(0L) }
    var networkTransport by remember { mutableStateOf("Checking…") }
    var reconnectCount by remember { mutableIntStateOf(0) }
    var networkEpoch by remember { mutableIntStateOf(0) }
    var hwEncoder by remember { mutableStateOf("auto") }
    var statusNote by remember { mutableStateOf("Pair with AetherDroid Desktop to start streaming.") }

    fun saveHostSafely(host: SavedHost) {
        runCatching { SavedHostsStore.saveAndSelect(ctx, host) }
            .onSuccess {
                savedHosts = it
                storeCorruptError = null
            }
            .onFailure { err ->
                storeCorruptError = err.message ?: "Saved hosts encrypted store cannot be decrypted."
                statusNote = "Connected, but saved-host storage needs reset before saving."
            }
    }

    var instances by remember { mutableStateOf<List<RemoteInstance>>(emptyList()) }
    var thumbnails by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    var monitors by remember { mutableStateOf<List<RemoteMonitor>>(emptyList()) }
    var activeInstance by remember { mutableStateOf<RemoteInstance?>(null) }
    var activeDesktop by remember { mutableStateOf(autoDesktop) }
    var showBatchSheet by remember { mutableStateOf(false) }
    var previewRefresh by remember { mutableStateOf(PreviewRefresh.Fast5s) }
    var recentSessions by remember { mutableStateOf<List<String>>(emptyList()) }
    var discoveredHosts by remember { mutableStateOf<List<DiscoveredHost>>(emptyList()) }
    val scope = rememberCoroutineScope()
    var isScanningLan by remember { mutableStateOf(false) }
    var authExpired by remember { mutableStateOf(false) }

    DisposableEffect(ctx) {
        var discoveryJob: kotlinx.coroutines.Job? = null
        val monitor = NetworkMonitor(ctx) {
            scope.launch(Dispatchers.Main) {
                reconnectCount += 1
                networkEpoch += 1
                if (!hostOnline || token.isBlank()) {
                    discoveryJob?.cancel()
                    discoveryJob = scope.launch {
                        val found = withContext(Dispatchers.IO) { LanDiscovery.discoverHosts(1200) }
                        if (found.isNotEmpty()) discoveredHosts = found
                    }
                }
            }
        }
        networkTransport = monitor.currentTransportLabel()
        monitor.start()
        onDispose {
            discoveryJob?.cancel()
            monitor.stop()
        }
    }
    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@rememberLauncherForActivityResult
        val parsed = PairingUri.parse(raw)
        if (parsed == null) {
            statusNote = "Invalid AetherLink QR code."
        } else {
            // P1-01: Keep QR target host/pin strictly local until completePairing succeeds so an
            // untrusted QR code can NEVER cause the poller to leak the existing host's session token
            // or overwrite the pinned certificate of a previously paired host.
            val targetHostName = parsed.hostName
            val targetUrl = "https://${parsed.host}:${parsed.tlsPort}"
            val targetPin = parsed.certSha256
            val targetCode = parsed.code
            statusNote = "Pairing with $targetHostName…"
            scope.launch {
                val c = AetherLinkClient(targetUrl, "", targetPin)
                runCatching { c.completePairing(targetCode, Build.MODEL) }
                    .onSuccess {
                        hostName = targetHostName
                        hostUrl = targetUrl
                        pairingCode = targetCode
                        certPin = targetPin
                        token = it.sessionToken
                        hostOnline = true
                        onSaveCertPin(targetPin)
                        saveHostSafely(
                            SavedHost(
                                hostName = targetHostName,
                                hostUrl = targetUrl,
                                sessionToken = it.sessionToken,
                                certPin = targetPin,
                                lastConnectedMs = System.currentTimeMillis(),
                            ),
                        )
                        statusNote = "Paired with $targetHostName as ${it.role}"
                        tab = 0
                    }
                    .onFailure { err ->
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        statusNote = "Pairing failed: ${err.message}"
                    }
            }
        }
    }
    val startQrScan = {
        val opts = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan AetherDroid Desktop QR code")
            setBeepEnabled(false)
            setOrientationLocked(false)
        }
        qrLauncher.launch(opts)
    }
    val cameraPermLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startQrScan()
        } else {
            statusNote = "Camera permission denied. Enable Camera in Settings or use Scan LAN / Manual."
        }
    }
    val launchQrScanner = {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            ctx,
            android.Manifest.permission.CAMERA,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            startQrScan()
        } else {
            cameraPermLauncher.launch(android.Manifest.permission.CAMERA)
        }
    }

    val effectiveCertPin = certPin.trim().ifBlank { null }
    val client = remember(hostUrl, token, effectiveCertPin) {
        AetherLinkClient(hostUrl.trimEnd('/'), token.trim(), effectiveCertPin)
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
                    saveHostSafely(
                        SavedHost(
                            hostName = hostName,
                            hostUrl = hostUrl,
                            sessionToken = it.sessionToken,
                            certPin = certPin,
                            lastConnectedMs = System.currentTimeMillis(),
                        ),
                    )
                    statusNote = "Paired as ${it.role}"
                }
                .onFailure { statusNote = "Pairing failed: ${it.message}" }
        }
    }

    // Host state + instance list poller
    LaunchedEffect(token, hostUrl, effectiveCertPin, networkEpoch) {
        networkTransport = NetworkMonitor(ctx) {}.currentTransportLabel()
        if (token.isBlank()) return@LaunchedEffect
        authExpired = false
        val c = AetherLinkClient(hostUrl.trimEnd('/'), token.trim(), effectiveCertPin)
        while (true) {
            var unauthorized = false
            runCatching { c.ping() }.onSuccess { ping ->
                networkRttMs = ping.rttMs
                hwEncoder = ping.hwEncoder
                hostOnline = true
                authExpired = false
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                hostOnline = false
                if (err.message?.contains("401") == true || err.message?.contains("Unauthorized", ignoreCase = true) == true) {
                    unauthorized = true
                } else {
                    statusNote = "Reconnecting to $hostName…"
                }
            }
            if (unauthorized) {
                authExpired = true
                statusNote = "Session expired or revoked — tap Pair to reconnect."
                break
            }

            runCatching { c.listInstances() }.onSuccess { list ->
                instances = list
                hostOnline = true
                statusNote = "${list.size} devices · RTT ${networkRttMs}ms"
                val running = list.filter { it.state == "running" || it.state == "afk_headless" }
                if (autoStream && activeInstance == null && !activeDesktop && running.isNotEmpty()) {
                    activeInstance = running.first()
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (err.message?.contains("401") == true) {
                    authExpired = true
                    hostOnline = false
                    statusNote = "Session expired or revoked — tap Pair to reconnect."
                }
            }
            if (authExpired) break
            if (monitors.isEmpty()) {
                runCatching { c.listMonitors() }.onSuccess { monitors = it }
            }
            delay(4000)
        }
    }

    // Dedicated adaptive thumbnail refresher for running instances (respects user refresh interval, ZERO stopped polling!)
    LaunchedEffect(token, hostUrl, effectiveCertPin, previewRefresh, activeInstance, activeDesktop, instances.size) {
        if (token.isBlank() || activeInstance != null || activeDesktop) return@LaunchedEffect
        val c = AetherLinkClient(hostUrl.trimEnd('/'), token.trim(), effectiveCertPin)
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
                    pinnedCertSha256 = effectiveCertPin,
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
                    pinnedCertSha256 = effectiveCertPin,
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
                    Column(modifier = Modifier.fillMaxSize().padding(pad)) {
                        storeCorruptError?.let { errMsg ->
                            Surface(
                                color = Color(0xFFB71C1C),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = errMsg,
                                        color = Color.White,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    )
                                    TextButton(
                                        onClick = {
                                            SavedHostsStore.resetCorruptStore(ctx)
                                            savedHosts = emptyList()
                                            storeCorruptError = null
                                            statusNote = "Saved host store reset. You can now pair and save PCs."
                                        },
                                    ) {
                                        Text("Reset Corrupt Store", color = Color.White)
                                    }
                                }
                            }
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (tab) {
                            0 -> CompactHomeTab(
                                hostName = hostName,
                                hostOnline = hostOnline,
                                networkRttMs = networkRttMs,
                                networkTransport = networkTransport,
                                tlsPinned = effectiveCertPin != null,
                                reconnectCount = reconnectCount,
                                hwEncoder = hwEncoder,
                                statusNote = statusNote,
                                instances = instances,
                                thumbnails = thumbnails,
                                isLight = isLight,
                                onToggleTheme = onToggleTheme,
                                onViewAll = { tab = 1 },
                                onPair = { tab = 3 },
                                onStream = { activeInstance = it },
                                onOpenDesktop = { activeDesktop = true },
                                onScanQr = launchQrScanner,
                                discoveredHosts = discoveredHosts,
                                isScanningLan = isScanningLan,
                                savedHosts = savedHosts,
                                onScanLan = {
                                    if (!isScanningLan) {
                                        isScanningLan = true
                                        statusNote = "Scanning local network for AetherDroid PCs..."
                                        scope.launch {
                                            val found = withContext(Dispatchers.IO) {
                                                LanDiscovery.discoverHosts(1200)
                                            }
                                            discoveredHosts = found
                                            isScanningLan = false
                                            statusNote = if (found.isEmpty()) {
                                                "No AetherDroid PCs found on LAN."
                                            } else {
                                                "Found ${found.size} PC(s) on LAN."
                                            }
                                        }
                                    }
                                },
                                onSelectDiscoveredHost = { h ->
                                    hostName = h.hostName
                                    hostUrl = "https://${h.ip}:${h.tlsPort}"
                                    certPin = h.certSha256
                                    onSaveCertPin(h.certSha256)
                                    token = ""
                                    hostOnline = false
                                    statusNote = "Selected ${h.hostName} (${h.ip}). Enter 6-digit code to pair."
                                    tab = 3
                                },
                                onSelectSavedHost = { h ->
                                    hostName = h.hostName
                                    hostUrl = h.hostUrl
                                    token = h.sessionToken
                                    certPin = h.certPin
                                    onSaveCertPin(h.certPin)
                                    saveHostSafely(
                                        h.copy(lastConnectedMs = System.currentTimeMillis()),
                                    )
                                    statusNote = "Connecting to ${h.hostName}..."
                                },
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
                                onPair = {
                                    scope.launch {
                                        runCatching { client.completePairing(pairingCode.trim(), Build.MODEL) }
                                            .onSuccess {
                                                token = it.sessionToken
                                                hostOnline = true
                                                saveHostSafely(
                                                    SavedHost(
                                                        hostName = hostName,
                                                        hostUrl = hostUrl,
                                                        sessionToken = it.sessionToken,
                                                        certPin = certPin,
                                                        lastConnectedMs = System.currentTimeMillis(),
                                                    ),
                                                )
                                                statusNote = "Paired as ${it.role}"
                                                tab = 0
                                            }
                                            .onFailure { statusNote = "Pairing failed: ${it.message}" }
                                    }
                                },
                                certPin = certPin,
                                networkRttMs = networkRttMs,
                                networkTransport = networkTransport,
                                reconnectCount = reconnectCount,
                                hostOnline = hostOnline,
                                onCertPinChange = { newPin ->
                                    certPin = newPin
                                    onSaveCertPin(newPin)
                                },
                                discoveredHosts = discoveredHosts,
                                isScanningLan = isScanningLan,
                                onScanLan = {
                                    if (!isScanningLan) {
                                        isScanningLan = true
                                        statusNote = "Scanning local network for AetherDroid PCs..."
                                        scope.launch {
                                            val found = withContext(Dispatchers.IO) {
                                                LanDiscovery.discoverHosts(1200)
                                            }
                                            discoveredHosts = found
                                            isScanningLan = false
                                            statusNote = if (found.isEmpty()) {
                                                "No AetherDroid PCs found on LAN."
                                            } else {
                                                "Found ${found.size} PC(s) on LAN."
                                            }
                                        }
                                    }
                                },
                                onSelectDiscoveredHost = { h ->
                                    hostName = h.hostName
                                    hostUrl = "https://${h.ip}:${h.tlsPort}"
                                    certPin = h.certSha256
                                    onSaveCertPin(h.certSha256)
                                    token = ""
                                    hostOnline = false
                                    statusNote = "Selected ${h.hostName} (${h.ip}). Enter 6-digit code to pair."
                                },
                                onApplyPairingUri = { payload ->
                                    hostName = payload.hostName
                                    val newUrl = "https://${payload.host}:${payload.tlsPort}"
                                    hostUrl = newUrl
                                    pairingCode = payload.code
                                    certPin = payload.certSha256
                                    onSaveCertPin(payload.certSha256)
                                    scope.launch {
                                        val c = AetherLinkClient(newUrl, "", payload.certSha256)
                                        runCatching { c.completePairing(payload.code, Build.MODEL) }
                                            .onSuccess {
                                                token = it.sessionToken
                                                hostOnline = true
                                                saveHostSafely(
                                                    SavedHost(
                                                        hostName = payload.hostName,
                                                        hostUrl = newUrl,
                                                        sessionToken = it.sessionToken,
                                                        certPin = payload.certSha256,
                                                        lastConnectedMs = System.currentTimeMillis(),
                                                    ),
                                                )
                                                statusNote = "Paired with ${payload.hostName} as ${it.role}"
                                                tab = 0
                                            }
                                            .onFailure { statusNote = "Pairing failed: ${it.message}" }
                                    }
                                },
                                savedHosts = savedHosts,
                                onSelectSavedHost = { h ->
                                    hostName = h.hostName
                                    hostUrl = h.hostUrl
                                    token = h.sessionToken
                                    certPin = h.certPin
                                    onSaveCertPin(h.certPin)
                                    saveHostSafely(
                                        h.copy(lastConnectedMs = System.currentTimeMillis()),
                                    )
                                    statusNote = "Switched to ${h.hostName}"
                                    tab = 0
                                },
                                onDeleteSavedHost = { h ->
                                    savedHosts = SavedHostsStore.deleteHost(ctx, h.hostUrl)
                                    statusNote = "Removed ${h.hostName}"
                                },
                            )
                        }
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
internal fun AetherBottomNav(selected: Int, onSelect: (Int) -> Unit) {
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
internal fun CompactHomeTab(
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
    onScanQr: () -> Unit = {},
    discoveredHosts: List<DiscoveredHost> = emptyList(),
    isScanningLan: Boolean = false,
    savedHosts: List<SavedHost> = emptyList(),
    onScanLan: () -> Unit = {},
    onSelectDiscoveredHost: (DiscoveredHost) -> Unit = {},
    onSelectSavedHost: (SavedHost) -> Unit = {},
    statusNote: String = "",
    networkTransport: String = "Wi-Fi",
    tlsPinned: Boolean = false,
    reconnectCount: Int = 0,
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
                            val tlsLabel = if (tlsPinned) "TLS Pinned" else "Unpinned"
                            Text(
                                "$networkTransport · ${networkRttMs}ms · $tlsLabel · $reconnectCount reconnects",
                                color = p.muted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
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
                            val highFontScale = LocalDensity.current.fontScale >= 1.25f
                            if (highFontScale) {
                                // Compact non-crowding status dot at 125%-200% font scale (Agent 4 Visual QA fix)
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(6.dp)
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xD60E1116))
                                        .semantics { contentDescription = "Running" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF34D399)),
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(5.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xD60E1116))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                        .semantics { contentDescription = "Running" },
                                ) {
                                    Text("● RUNNING", color = Color(0xFF34D399), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(runningFirst.name, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${runningFirst.width}×${runningFirst.height} · Ready", color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Tap to resume", color = p.online, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(if (hostOnline) "No running devices" else "Connect your PC", color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                                Text(
                                    if (hostOnline) "Start any device below to stream." else "Scan local Wi-Fi or reconnect to a remembered PC.",
                                    color = p.muted,
                                    fontSize = 12.sp,
                                )
                            }
                            if (!hostOnline) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(
                                        onClick = onScanQr,
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentFg),
                                    ) { Text("Scan QR", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) }
                                    Button(
                                        onClick = onScanLan,
                                        enabled = !isScanningLan,
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = p.bg, contentColor = p.text),
                                    ) { Text(if (isScanningLan) "Scanning…" else "Scan LAN", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) }
                                    TextButton(
                                        onClick = onPair,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    ) { Text("Manual", color = p.muted, fontSize = 12.sp) }
                                }
                            }
                        }
                        if (!hostOnline && statusNote.isNotBlank() && statusNote != "Pair with AetherDroid Desktop to start streaming.") {
                            Text(statusNote, color = p.warn, fontSize = 11.5.sp)
                        }
                        if (!hostOnline && discoveredHosts.isNotEmpty()) {
                            Text("Nearby PCs", color = p.muted, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp)
                            discoveredHosts.forEach { h ->
                                Surface(
                                    color = p.bg,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth().clickable { onSelectDiscoveredHost(h) },
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(h.hostName, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            Text("${h.ip}:${h.tlsPort} · ${h.instanceCount} instances", color = p.muted, fontSize = 11.5.sp)
                                        }
                                        Text("Pair", color = p.accent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                        if (!hostOnline && savedHosts.isNotEmpty()) {
                            Text("Remembered PCs", color = p.muted, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp)
                            savedHosts.take(3).forEach { h ->
                                Surface(
                                    color = p.bg,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth().clickable { onSelectSavedHost(h) },
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(h.hostName, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            Text(h.hostUrl, color = p.muted, fontSize = 11.5.sp)
                                        }
                                        Text("Connect", color = p.accent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    }
                                }
                            }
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
internal fun AfkDevicesGridTab(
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
                    subtitle = "Ready to play · ${inst.width}×${inst.height}",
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
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(name, color = p.text, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
                }
            }
        }
    }
}

/**
 * 4. Settings & Host Pairing Tab (Includes Dark/Light theme switch)
 */
@Composable
internal fun SettingsTab(
    hostName: String,
    hostUrl: String,
    pairingCode: String,
    token: String,
    statusNote: String,
    isLight: Boolean,
    onToggleTheme: () -> Unit,
    onHostNameChange: (String) -> Unit,
    onHostUrlChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onPair: () -> Unit,
    certPin: String = "",
    networkRttMs: Long = 0L,
    networkTransport: String = "Unknown",
    reconnectCount: Int = 0,
    hostOnline: Boolean = false,
    onCertPinChange: (String) -> Unit = {},
    discoveredHosts: List<DiscoveredHost> = emptyList(),
    isScanningLan: Boolean = false,
    onScanLan: () -> Unit = {},
    onSelectDiscoveredHost: (DiscoveredHost) -> Unit = {},
    onApplyPairingUri: (PairingUriPayload) -> Unit = {},
    savedHosts: List<SavedHost> = emptyList(),
    onSelectSavedHost: (SavedHost) -> Unit = {},
    onDeleteSavedHost: (SavedHost) -> Unit = {},
) {
    val p = LocalAetherPalette.current
    var pairUriInput by remember { mutableStateOf("") }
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
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Connection diagnostics", color = p.text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    val tlsStatus = if (certPin.isNotBlank()) "Pinned (SHA-256)" else "Unpinned"
                    Text(
                        "Status: ${if (hostOnline) "Online" else "Offline"} · Transport: $networkTransport",
                        color = p.muted,
                        fontSize = 12.sp,
                    )
                    Text(
                        "RTT: ${networkRttMs}ms · TLS: $tlsStatus · Reconnects: $reconnectCount",
                        color = p.muted,
                        fontSize = 12.sp,
                    )
                }
            }
        }
        if (savedHosts.isNotEmpty()) {
            item {
                Surface(
                    color = p.surface,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Remembered PCs", color = p.text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        savedHosts.forEach { h ->
                            Surface(
                                color = p.bg,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().clickable { onSelectSavedHost(h) },
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(h.hostName, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text(h.hostUrl, color = p.muted, fontSize = 11.5.sp)
                                    }
                                    TextButton(onClick = { onDeleteSavedHost(h) }) {
                                        Text("Forget", color = p.muted, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            Surface(
                color = p.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("LAN discovery", color = p.text, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text("Find AetherDroid PCs on local Wi-Fi", color = p.muted, fontSize = 12.sp)
                        }
                        Button(
                            onClick = onScanLan,
                            enabled = !isScanningLan,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentFg),
                        ) {
                            Text(if (isScanningLan) "Scanning..." else "Scan LAN", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    discoveredHosts.forEach { h ->
                        Surface(
                            color = p.bg,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().clickable { onSelectDiscoveredHost(h) },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(h.hostName, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Text("${h.ip}:${h.tlsPort} · ${h.instanceCount} instances", color = p.muted, fontSize = 11.5.sp)
                                }
                                Text("Select", color = p.accent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = pairUriInput,
                        onValueChange = { raw ->
                            pairUriInput = raw
                            PairingUri.parse(raw)?.let { parsed ->
                                pairUriInput = ""
                                onApplyPairingUri(parsed)
                            }
                        },
                        label = { Text("Quick pair URI (aetherlink://pair?...)") },
                        shape = RoundedCornerShape(8.dp),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        item {
            Surface(
                color = p.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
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
    pinnedCertSha256: String? = null,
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
    var padOffset by remember {
        mutableStateOf(Offset(prefs.getFloat("${profKey}_rx", 0f), prefs.getFloat("${profKey}_ry", 0f)))
    }
    var forcePortrait by remember { mutableStateOf(!isLandscapeGame) }

    var telemetry by remember { mutableStateOf(StreamTelemetry()) }
    var useJpegFallback by remember { mutableStateOf(false) }
    var jpegFrame by remember { mutableStateOf<Bitmap?>(null) }
    var streamState by remember { mutableStateOf("Connecting") }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }

    fun saveGameProfile() {
        prefs.edit()
            .putString("${profKey}_scale_mode", scaleMode.name)
            .putBoolean("${profKey}_rstick", showRightStick)
            .putBoolean("${profKey}_dpad", showDpad)
            .putFloat("${profKey}_alpha", overlayAlpha)
            .putFloat("${profKey}_bscale", buttonScale)
            .putFloat("${profKey}_lx", stickOffset.x)
            .putFloat("${profKey}_ly", stickOffset.y)
            .putFloat("${profKey}_rx", padOffset.x)
            .putFloat("${profKey}_ry", padOffset.y)
            .apply()
    }

    // Unified v1.0: Strictly bounded single-consumer sequential FIFO input queue with non-dropping
    // ESSENTIAL_RELEASE guarantee so keys/touches/sticks can NEVER stick under heavy backpressure.
    val inputDispatcher = remember(inst.id) {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "AetherLink-InputFIFO").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }
    val inputQueue = remember(inst.id) {
        BoundedInputQueue(
            dispatcher = inputDispatcher,
            onCloseDispatcher = { inputDispatcher.close() },
        )
    }

    var audioTelemetry by remember { mutableStateOf(AudioTelemetry()) }
    var audioMuted by remember { mutableStateOf(false) }
    val videoClockRef = remember { java.util.concurrent.atomic.AtomicReference(VideoClockSnapshot()) }
    val audioPlayer = remember(inst.id, token, pinnedCertSha256) {
        AudioStreamPlayer(
            streamUrl = client.instanceAudioUrl(inst.id),
            token = token,
            pinnedCertSha256 = pinnedCertSha256,
            videoClockProvider = {
                val snap = videoClockRef.get()
                snap.serverStartClockUs to snap.currentExpectedElapsedUs()
            },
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

    // Single FIFO input gate enforcing ViewOnly & EditLayout blocks across touch, virtual gamepad,
    // external controller, Back/Home, and Clipboard actions.
    fun enqueueInput(priority: InputPriority = InputPriority.ESSENTIAL, block: suspend () -> Unit) {
        if (inputMode == InputMode.ViewOnly || editLayout) return
        inputQueue.enqueue(priority, null, block)
    }

    LaunchedEffect(inputMode) {
        if (inputMode == InputMode.ViewOnly) {
            inputQueue.enqueue(InputPriority.ESSENTIAL_RELEASE, "release-all") { client.releaseInputs(inst.id) }
        }
    }

    LaunchedEffect(inst.id, streamState) {
        while (streamState == "Live") {
            delay(4000)
            val total = (telemetry.fps.coerceAtLeast(1) * 4) + telemetry.droppedFrames
            val loss = (telemetry.droppedFrames.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)
            runCatching { client.reportStreamQuality(inst.id, networkRttMs.toInt(), loss) }
        }
    }

    DisposableEffect(inst.id) {
        onDispose {
            inputQueue.closeWithRelease { client.releaseInputs(inst.id) }
        }
    }

    // Wire external Bluetooth / USB controller events (strictly blocked in ViewOnly & EditLayout modes!)
    DisposableEffect(inst.id, inputMode, editLayout) {
        activity.externalKeyHandler = { kc ->
            if (inputMode != InputMode.ViewOnly && !editLayout) {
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
        }
        activity.externalAxisHandler = { ax, ay ->
            if (inputMode != InputMode.ViewOnly && !editLayout) {
                val cx = (inst.width * 0.16).toInt()
                val cy = (inst.height * 0.74).toInt()
                val tx = (cx + (ax * 140f).toInt()).coerceIn(0, (inst.width - 1).coerceAtLeast(0))
                val ty = (cy + (ay * 140f).toInt()).coerceIn(0, (inst.height - 1).coerceAtLeast(0))
                inputQueue.enqueue(InputPriority.CONTINUOUS) { client.sendSwipe(inst.id, cx, cy, tx, ty, 90) }
            }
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

        // Touch/Swipe capture layer (strictly disabled in ViewOnly & EditLayout modes!)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(inst.id, editLayout, inputMode, videoBox) {
                    if (editLayout || inputMode == InputMode.ViewOnly) return@pointerInput
                    detectTapGestures { offset ->
                        StreamMath.mapScreenToGuest(offset.x, offset.y, videoBox, inst.width, inst.height)?.let { (x, y) ->
                            inputQueue.enqueue(InputPriority.ESSENTIAL) { client.sendTap(inst.id, x, y) }
                        }
                    }
                }
                .pointerInput(inst.id, editLayout, inputMode, videoBox) {
                    if (editLayout || inputMode == InputMode.ViewOnly) return@pointerInput
                    detectDragGestures(
                        onDragStart = { dragStart = it; dragEnd = it },
                        onDrag = { change, _ -> dragEnd = change.position },
                        onDragEnd = {
                            val s = dragStart
                            val e = dragEnd
                            if (s != null && e != null) {
                                val p1 = StreamMath.mapScreenToGuest(s.x, s.y, videoBox, inst.width, inst.height)
                                val p2 = StreamMath.mapScreenToGuest(e.x, e.y, videoBox, inst.width, inst.height)
                                if (p1 != null && p2 != null) {
                                    inputQueue.enqueue(InputPriority.ESSENTIAL) {
                                        client.sendSwipe(inst.id, p1.first, p1.second, p2.first, p2.second)
                                    }
                                }
                            }
                            dragStart = null
                            dragEnd = null
                        },
                    )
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
                                            onVideoClockAnchor = { anchor -> videoClockRef.set(anchor) },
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

            // 2. Auto-Hiding Top Session Pill (safe-area protected, collapses to tiny pull handle during play!)
            var topBarExpanded by remember { mutableStateOf(true) }
            LaunchedEffect(topBarExpanded, showMenu, editLayout) {
                if (topBarExpanded && !showMenu && !editLayout) {
                    delay(3500)
                    topBarExpanded = false
                }
            }

            if (topBarExpanded || showMenu || editLayout) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xCC12151B))
                        .border(0.5.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                        .clickable { showMenu = !showMenu }
                        .padding(horizontal = 11.dp, vertical = 5.dp),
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
                    Icon(Icons.Rounded.Tune, contentDescription = "Session menu", tint = DarkPalette.text, modifier = Modifier.size(14.dp))
                }
            } else {
                // Whisper-small translucent pull tab so game titles are never covered
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x8812151B))
                        .clickable { topBarExpanded = true }
                        .padding(horizontal = 18.dp, vertical = 4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(26.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.55f))
                    )
                }
            }

            // 3. Full Pro Movable Virtual Gamepad (Display-Cutout & Nav-Bar Safe-Area Protected!)
            if (inputMode == InputMode.VirtualGamepad) {
                // Shoulder & Trigger Buttons (L1/L2 top-left, R1/R2 top-right — cutout safe!)
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .displayCutoutPadding()
                        .padding(start = 18.dp, top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ShoulderPill("L1", overlayAlpha) {
                        enqueueInput { client.sendTap(inst.id, (inst.width * 0.14).toInt(), (inst.height * 0.25).toInt()) }
                    }
                    ShoulderPill("L2", overlayAlpha) {
                        enqueueInput { client.sendTap(inst.id, (inst.width * 0.22).toInt(), (inst.height * 0.25).toInt()) }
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
                        enqueueInput { client.sendTap(inst.id, (inst.width * 0.78).toInt(), (inst.height * 0.25).toInt()) }
                    }
                    ShoulderPill("R1", overlayAlpha) {
                        enqueueInput { client.sendTap(inst.id, (inst.width * 0.86).toInt(), (inst.height * 0.25).toInt()) }
                    }
                }

                // View / Menu pills with guaranteed clearance above Android system gesture / nav bar!
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 26.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ShoulderPill("VIEW", overlayAlpha * 0.85f) {
                        enqueueInput { client.sendKey(inst.id, 4) }
                    }
                    ShoulderPill("MENU", overlayAlpha * 0.85f) {
                        enqueueInput { client.sendKey(inst.id, 82) }
                    }
                }

                // REAL MOVABLE LEFT ANALOG STICK (cutout + nav-bar safe)
                MovableAnalogStick(
                    label = "L",
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .displayCutoutPadding()
                        .navigationBarsPadding()
                        .padding(start = 24.dp, bottom = 22.dp)
                        .offset { IntOffset(stickOffset.x.roundToInt(), stickOffset.y.roundToInt()) },
                    sizeDp = 112.dp * buttonScale,
                    alpha = overlayAlpha,
                    editLayout = editLayout,
                    onMoveControl = { delta ->
                        val next = stickOffset + delta
                        stickOffset = Offset(
                            next.x.coerceIn(-40f, (containerW * 0.30f).coerceAtLeast(60f)),
                            next.y.coerceIn(-(containerH * 0.42f).coerceAtLeast(80f), 24f),
                        )
                    },
                    onVectorChanged = { nx, ny ->
                        val cx = (inst.width * 0.16).toInt()
                        val cy = (inst.height * 0.74).toInt()
                        val tx = (cx + (nx * 165f).toInt()).coerceIn(0, (inst.width - 1).coerceAtLeast(0))
                        val ty = (cy + (ny * 165f).toInt()).coerceIn(0, (inst.height - 1).coerceAtLeast(0))
                        enqueueInput { client.sendSwipe(inst.id, cx, cy, tx, ty, 110) }
                    },
                )

                // Optional D-Pad (when toggled in session menu)
                if (showDpad) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 20.dp)
                            .size(96.dp * buttonScale),
                    ) {
                        val b = 30.dp * buttonScale
                        OverlayButton("▲", Alignment.TopCenter, b, overlayAlpha) {
                            enqueueInput { client.sendKey(inst.id, 19) }
                        }
                        OverlayButton("▼", Alignment.BottomCenter, b, overlayAlpha) {
                            enqueueInput { client.sendKey(inst.id, 20) }
                        }
                        OverlayButton("◀", Alignment.CenterStart, b, overlayAlpha) {
                            enqueueInput { client.sendKey(inst.id, 21) }
                        }
                        OverlayButton("▶", Alignment.CenterEnd, b, overlayAlpha) {
                            enqueueInput { client.sendKey(inst.id, 22) }
                        }
                    }
                }

                // Optional Right Analog Stick (for camera / twin-stick games)
                if (showRightStick) {
                    MovableAnalogStick(
                        label = "R",
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 186.dp, bottom = 22.dp),
                        sizeDp = 92.dp * buttonScale,
                        alpha = overlayAlpha,
                        editLayout = false,
                        onMoveControl = {},
                        onVectorChanged = { nx, ny ->
                            val cx = (inst.width * 0.65).toInt()
                            val cy = (inst.height * 0.50).toInt()
                            val tx = (cx + (nx * 180f).toInt()).coerceIn(0, (inst.width - 1).coerceAtLeast(0))
                            val ty = (cy + (ny * 150f).toInt()).coerceIn(0, (inst.height - 1).coerceAtLeast(0))
                            enqueueInput { client.sendSwipe(inst.id, cx, cy, tx, ty, 90) }
                        },
                    )
                }

                // Right A/B/X/Y Cluster (cutout + nav-bar safe, draggable in editLayout mode!)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .displayCutoutPadding()
                        .navigationBarsPadding()
                        .padding(end = 24.dp, bottom = 18.dp)
                        .offset { IntOffset(padOffset.x.roundToInt(), padOffset.y.roundToInt()) }
                        .size(144.dp * buttonScale)
                        .pointerInput(editLayout, containerW, containerH) {
                            if (!editLayout) return@pointerInput
                            detectDragGestures { _, d ->
                                val next = padOffset + d
                                padOffset = Offset(
                                    next.x.coerceIn(-(containerW * 0.30f).coerceAtLeast(60f), 40f),
                                    next.y.coerceIn(-(containerH * 0.42f).coerceAtLeast(80f), 24f),
                                )
                            }
                        },
                ) {
                    val btnSz = 46.dp * buttonScale
                    OverlayButton("Y", Alignment.TopCenter, btnSz, overlayAlpha) {
                        enqueueInput { client.sendTap(inst.id, (inst.width * 0.84).toInt(), (inst.height * 0.58).toInt()) }
                    }
                    OverlayButton("X", Alignment.CenterStart, btnSz, overlayAlpha) {
                        enqueueInput { client.sendTap(inst.id, (inst.width * 0.76).toInt(), (inst.height * 0.68).toInt()) }
                    }
                    OverlayButton("B", Alignment.CenterEnd, btnSz, overlayAlpha) {
                        enqueueInput { client.sendTap(inst.id, (inst.width * 0.92).toInt(), (inst.height * 0.68).toInt()) }
                    }
                    OverlayButton("A", Alignment.BottomCenter, btnSz, overlayAlpha) {
                        enqueueInput { client.sendTap(inst.id, (inst.width * 0.84).toInt(), (inst.height * 0.78).toInt()) }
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
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            val inputAllowed = inputMode != InputMode.ViewOnly && !editLayout
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                IconButton(
                                    enabled = inputAllowed,
                                    onClick = { enqueueInput { client.sendKey(inst.id, 4) } },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = if (inputAllowed) DarkPalette.text else DarkPalette.muted.copy(alpha = 0.45f))
                                }
                                IconButton(
                                    enabled = inputAllowed,
                                    onClick = { enqueueInput { client.sendKey(inst.id, 3) } },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(Icons.Rounded.Home, contentDescription = "Home", tint = if (inputAllowed) DarkPalette.text else DarkPalette.muted.copy(alpha = 0.45f))
                                }
                                IconButton(onClick = { forcePortrait = !forcePortrait }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Rounded.ScreenRotation, contentDescription = "Rotate", tint = DarkPalette.accent)
                                }
                                IconButton(
                                    enabled = inputAllowed,
                                    onClick = {
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                                        if (txt.isNotBlank()) enqueueInput { client.sendClipboard(inst.id, txt) }
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(Icons.Rounded.ContentPaste, contentDescription = "Sync clipboard", tint = if (inputAllowed) DarkPalette.text else DarkPalette.muted.copy(alpha = 0.45f))
                                }
                                IconButton(onClick = { audioMuted = !audioMuted }, modifier = Modifier.size(36.dp)) {
                                    Icon(
                                        if (audioMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = if (audioMuted) "Unmute audio" else "Mute audio",
                                        tint = if (audioMuted) DarkPalette.warn else DarkPalette.online,
                                    )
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
                Surface(
                    color = Color(0xEB12151B),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.16f)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 26.dp, start = 16.dp, end = 16.dp)
                        .widthIn(max = 520.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Size", color = DarkPalette.muted, fontSize = 11.sp)
                            Slider(
                                value = buttonScale,
                                onValueChange = { buttonScale = it },
                                valueRange = 0.75f..1.35f,
                                modifier = Modifier.weight(1f),
                            )
                            Text("Opacity", color = DarkPalette.muted, fontSize = 11.sp)
                            Slider(
                                value = overlayAlpha,
                                onValueChange = { overlayAlpha = it },
                                valueRange = 0.20f..0.95f,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { showRightStick = false; showDpad = false }) {
                                    Text("ARPG", color = DarkPalette.text, fontSize = 11.sp)
                                }
                                TextButton(onClick = { showRightStick = true; showDpad = true }) {
                                    Text("FPS", color = DarkPalette.text, fontSize = 11.sp)
                                }
                                TextButton(onClick = {
                                    stickOffset = Offset.Zero
                                    padOffset = Offset.Zero
                                    buttonScale = 1.0f
                                    overlayAlpha = 0.78f
                                }) {
                                    Text("Reset", color = DarkPalette.muted, fontSize = 11.sp)
                                }
                            }
                            Button(
                                onClick = { editLayout = false; saveGameProfile() },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = DarkPalette.accent, contentColor = DarkPalette.accentFg),
                            ) { Text("Save layout", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * True Movable Analog Stick: inner thumb knob slides smoothly inside the ring and springs back on release!
 */
@Composable
internal fun MovableAnalogStick(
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
                            val vec = StreamMath.computeAnalogVector(accum.x, accum.y, maxRadiusPx)
                            if (vec.normX != 0f || vec.normY != 0f) {
                                onVectorChanged(vec.normX, vec.normY)
                            }
                            knobOffset = Offset.Zero
                        }
                    },
                    onDragCancel = { knobOffset = Offset.Zero },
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
internal fun ShoulderPill(label: String, alpha: Float, onClick: () -> Unit) {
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
internal fun BoxScope.OverlayButton(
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
    pinnedCertSha256: String? = null,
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
    val desktopVideoClockRef = remember { java.util.concurrent.atomic.AtomicReference(VideoClockSnapshot()) }
    val desktopAudioPlayer = remember(token, pinnedCertSha256) {
        AudioStreamPlayer(
            streamUrl = client.desktopAudioUrl(),
            token = token,
            pinnedCertSha256 = pinnedCertSha256,
            videoClockProvider = {
                val snap = desktopVideoClockRef.get()
                snap.serverStartClockUs to snap.currentExpectedElapsedUs()
            },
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
                                            onVideoClockAnchor = { anchor -> desktopVideoClockRef.set(anchor) },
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
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xC812151B))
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

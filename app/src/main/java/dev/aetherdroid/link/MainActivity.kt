package dev.aetherdroid.link

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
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
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Exact Unified AetherDroid / AetherLink Blueprint Palette (#17191E · #22252B · #343840 · #36A9F4 · #F1F3F5)
private val AetherBg = Color(0xFF17191E)
private val AetherSurface = Color(0xFF22252B)
private val AetherSurfaceHover = Color(0xFF2C3038)
private val AetherBorder = Color(0xFF343840)
private val AetherAccent = Color(0xFF36A9F4)
private val AetherAccentFg = Color(0xFF0B1117)
private val AetherOnline = Color(0xFF34D399)
private val AetherWarn = Color(0xFFFBBF24)
private val AetherDanger = Color(0xFFDC2626)
private val AetherText = Color(0xFFF1F3F5)
private val AetherMuted = Color(0xFF9AA3B0)

enum class InputMode(val label: String) {
    DirectTouch("Direct touch"),
    Touchpad("Touchpad"),
    VirtualGamepad("Virtual gamepad"),
    KeyboardMouse("Keyboard & mouse"),
    ExternalController("External controller"),
}

enum class QualityPreset(val label: String, val bitrate: Int, val sizeArg: String, val fps: Int) {
    Hd60("720p · 60 FPS", 6_000_000, "1280x720", 60),
    Fhd60("1080p · 60 FPS", 10_000_000, "1920x1080", 60),
    Low30("540p · 30 FPS", 2_000_000, "960x540", 30),
}

class MainActivity : ComponentActivity() {
    var externalKeyHandler: ((Int) -> Unit)? = null
    var externalAxisHandler: ((Float, Float) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initHost = intent.getStringExtra("host") ?: "http://127.0.0.1:47290"
        val initCode = intent.getStringExtra("pair_code") ?: ""
        val initToken = intent.getStringExtra("token") ?: ""
        val initTab = intent.getIntExtra("tab", 0)
        val autoStream = intent.getBooleanExtra("auto_stream", false)
        val autoDesktop = intent.getBooleanExtra("auto_desktop", false)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = AetherBg,
                    surface = AetherSurface,
                    primary = AetherAccent,
                    onPrimary = AetherAccentFg,
                    onBackground = AetherText,
                    onSurface = AetherText,
                ),
            ) {
                AetherLinkRoot(
                    activity = this,
                    initHost = initHost,
                    initCode = initCode,
                    initToken = initToken,
                    initTab = initTab,
                    autoStream = autoStream,
                    autoDesktop = autoDesktop,
                )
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
    initTab: Int,
    autoStream: Boolean,
    autoDesktop: Boolean,
) {
    var tab by remember { mutableIntStateOf(initTab) } // 0=Home, 1=Devices, 2=Sessions, 3=Settings
    var hostName by remember { mutableStateOf("Gaming PC") }
    var hostUrl by remember { mutableStateOf(initHost) }
    var pairingCode by remember { mutableStateOf(initCode) }
    var token by remember { mutableStateOf(initToken) }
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
    var recentSessions by remember { mutableStateOf<List<String>>(emptyList()) }

    val scope = rememberCoroutineScope()
    val client = remember(hostUrl, token) { AetherLinkClient(hostUrl.trimEnd('/'), token.trim()) }

    // Manage portrait vs immersive landscape orientation automatically
    LaunchedEffect(activeInstance?.id, activeDesktop) {
        val inst = activeInstance
        when {
            activeDesktop -> setImmersiveOrientation(activity, landscape = true, immersive = true)
            inst != null -> setImmersiveOrientation(activity, landscape = inst.width >= inst.height, immersive = true)
            else -> setImmersiveOrientation(activity, landscape = false, immersive = false)
        }
    }

    // Auto-pair if launched with 6-digit code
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

    // Sync host state, true RTT via /api/v1/ping, instances & running thumbnails (ZERO polling for stopped!)
    LaunchedEffect(token, hostUrl) {
        if (token.isBlank()) return@LaunchedEffect
        val c = AetherLinkClient(hostUrl.trimEnd('/'), token.trim())
        while (true) {
            runCatching { c.ping() }.onSuccess { p ->
                networkRttMs = p.rttMs
                hwEncoder = p.hwEncoder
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
                // Only fetch thumbnails when not inside fullscreen stream
                if (activeInstance == null && !activeDesktop) {
                    val nextThumbs = thumbnails.toMutableMap()
                    for (r in running) {
                        runCatching { c.fetchThumbnailJpeg(r.id, 70) }.getOrNull()?.let { bmp ->
                            nextThumbs[r.id] = bmp
                        }
                    }
                    thumbnails = nextThumbs
                }
            }
            if (monitors.isEmpty()) {
                runCatching { c.listMonitors() }.onSuccess { monitors = it }
            }
            delay(4000)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = AetherBg) {
        when {
            activeInstance != null -> {
                ImmersiveAndroidStreamScreen(
                    activity = activity,
                    client = client,
                    token = token,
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
                    containerColor = AetherBg,
                    bottomBar = {
                        AetherBottomNav(selected = tab, onSelect = { tab = it })
                    },
                ) { pad ->
                    Box(modifier = Modifier.fillMaxSize().padding(pad)) {
                        when (tab) {
                            0 -> HomeTab(
                                hostName = hostName,
                                hostOnline = hostOnline,
                                networkRttMs = networkRttMs,
                                instances = instances,
                                thumbnails = thumbnails,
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
                            1 -> DevicesGridTab(
                                hostName = hostName,
                                instances = instances,
                                thumbnails = thumbnails,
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
    val items = listOf(
        Triple(0, "Home", Icons.Rounded.Home),
        Triple(1, "Devices", Icons.Rounded.Devices),
        Triple(2, "Sessions", Icons.Rounded.SportsEsports),
        Triple(3, "Settings", Icons.Rounded.Settings),
    )
    Surface(color = AetherBg, border = BorderStroke(1.dp, AetherBorder)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(62.dp)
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
                        tint = if (active) AetherAccent else AetherMuted,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        label,
                        color = if (active) AetherAccent else AetherMuted,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/**
 * 1. OSLink-Inspired Home Tab (matches media_1798391242018_836133ad.png)
 */
@Composable
private fun HomeTab(
    hostName: String,
    hostOnline: Boolean,
    networkRttMs: Long,
    instances: List<RemoteInstance>,
    thumbnails: Map<String, Bitmap>,
    onViewAll: () -> Unit,
    onPair: () -> Unit,
    onStream: (RemoteInstance) -> Unit,
    onOpenDesktop: () -> Unit,
    onStartStop: (RemoteInstance, Boolean) -> Unit,
) {
    val runningFirst = instances.firstOrNull { it.state == "running" || it.state == "afk_headless" }
    val otherInstances = instances.filter { it.id != runningFirst?.id }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 20.dp),
    ) {
        // Header: AetherLink + Bell + Add
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Link, contentDescription = null, tint = AetherAccent, modifier = Modifier.size(22.dp))
                    Text("AetherLink", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = onViewAll, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.NotificationsNone, contentDescription = "Notifications", tint = AetherMuted, modifier = Modifier.size(21.dp))
                    }
                    IconButton(onClick = onPair, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.Add, contentDescription = "Pair host", tint = AetherText, modifier = Modifier.size(22.dp))
                    }
                }
            }
        }

        // Connected Computer Card
        item {
            Surface(
                color = AetherSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, AetherBorder),
                modifier = Modifier.fillMaxWidth().clickable { onViewAll() },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(AetherBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.DesktopWindows, contentDescription = null, tint = AetherAccent, modifier = Modifier.size(22.dp))
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(hostName, color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(if (hostOnline) AetherOnline else AetherMuted))
                                Text(
                                    if (hostOnline) "Online · ${instances.size} instances" + if (networkRttMs > 0) " · ${networkRttMs}ms" else ""
                                    else "Offline · Tap + to pair",
                                    color = if (hostOnline) AetherOnline else AetherMuted,
                                    fontSize = 12.5.sp,
                                )
                            }
                        }
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = AetherMuted)
                }
            }
        }

        // Quick Resume Section
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Quick resume", color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
                Text(
                    "View all",
                    color = AetherAccent,
                    fontSize = 13.sp,
                    modifier = Modifier.clickable { onViewAll() },
                )
            }
        }

        item {
            if (runningFirst != null) {
                val thumb = thumbnails[runningFirst.id]
                Surface(
                    color = AetherSurface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AetherBorder),
                    modifier = Modifier.fillMaxWidth().clickable { onStream(runningFirst) },
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(AetherBg),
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
                                Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = AetherMuted, modifier = Modifier.size(34.dp))
                            }
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xBB17191E))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(AetherOnline))
                                Text("Running", color = AetherText, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                            }
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x9917191E))
                                    .border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume", tint = Color.White, modifier = Modifier.size(28.dp))
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(runningFirst.name, color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text("Android 14 · $hostName", color = AetherMuted, fontSize = 12.5.sp)
                            }
                            IconButton(onClick = { onStartStop(runningFirst, true) }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Rounded.MoreHoriz, contentDescription = "Options", tint = AetherMuted)
                            }
                        }
                    }
                }
            } else {
                Surface(
                    color = AetherSurface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AetherBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(if (hostOnline) "No running instances" else "Connect your PC", color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                            Text(
                                if (hostOnline) "Start any Android device below to stream." else "Enter a 6-digit code from AetherDroid Desktop.",
                                color = AetherMuted,
                                fontSize = 12.5.sp,
                            )
                        }
                        if (!hostOnline) {
                            Button(
                                onClick = onPair,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AetherAccent, contentColor = AetherAccentFg),
                            ) { Text("Pair", fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
            }
        }

        // Your Devices Section
        item {
            Text("Your devices", color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
        }

        items(otherInstances) { inst ->
            val running = inst.state == "running" || inst.state == "afk_headless"
            CompactDeviceListRow(
                icon = Icons.Rounded.PhoneAndroid,
                title = inst.name,
                subtitle = if (running) "Running · Tap to stream" else "Stopped",
                subtitleColor = if (running) AetherOnline else AetherMuted,
                onClick = { if (running) onStream(inst) else onStartStop(inst, false) },
            )
        }

        item {
            CompactDeviceListRow(
                icon = Icons.Rounded.DesktopWindows,
                title = hostName,
                subtitle = "Remote desktop available",
                subtitleColor = AetherMuted,
                onClick = onOpenDesktop,
            )
        }
    }
}

@Composable
private fun CompactDeviceListRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    subtitleColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        color = AetherSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, AetherBorder),
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(AetherBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = AetherMuted, modifier = Modifier.size(20.dp))
                }
                Column {
                    Text(title, color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                    Text(subtitle, color = subtitleColor, fontSize = 12.sp)
                }
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = AetherMuted)
        }
    }
}

/**
 * 2. OSLink-Inspired Multi-Instance 2-Column Grid Tab (matches media_1798391253558_b886ca84.png)
 */
@Composable
private fun DevicesGridTab(
    hostName: String,
    instances: List<RemoteInstance>,
    thumbnails: Map<String, Bitmap>,
    onPair: () -> Unit,
    onStream: (RemoteInstance) -> Unit,
    onStartStop: (RemoteInstance, Boolean) -> Unit,
    onOpenBatch: () -> Unit,
) {
    val onlineCnt = instances.count { it.state == "running" || it.state == "afk_headless" }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Devices", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Row {
                IconButton(onClick = onOpenBatch, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Tune, contentDescription = "Batch", tint = AetherMuted)
                }
                IconButton(onClick = onPair, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add", tint = AetherText)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(hostName, color = AetherText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = AetherMuted, modifier = Modifier.size(18.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$onlineCnt online", color = AetherOnline, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Icon(Icons.Rounded.GridView, contentDescription = null, tint = AetherAccent, modifier = Modifier.size(18.dp))
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            items(instances, key = { it.id }) { inst ->
                val running = inst.state == "running" || inst.state == "afk_headless"
                val thumb = thumbnails[inst.id]
                Surface(
                    color = AetherSurface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AetherBorder),
                    modifier = Modifier.fillMaxWidth().clickable {
                        if (running) onStream(inst) else onStartStop(inst, false)
                    },
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 10f)
                                .clip(RoundedCornerShape(6.dp))
                                .background(AetherBg),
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
                                Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = AetherMuted, modifier = Modifier.size(26.dp))
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(inst.name, color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(if (running) AetherOnline else AetherMuted))
                                Text(
                                    if (running) "Running" else "Stopped",
                                    color = if (running) AetherOnline else AetherMuted,
                                    fontSize = 11.5.sp,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Batch Management Bar (matches blueprint)
        Surface(
            color = AetherSurface,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, AetherBorder),
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).clickable { onOpenBatch() },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.Layers, contentDescription = null, tint = AetherText, modifier = Modifier.size(19.dp))
                    Text("Batch management", color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = AetherMuted)
            }
        }
    }
}

@Composable
private fun BatchManagementDialog(
    instances: List<RemoteInstance>,
    onDismiss: () -> Unit,
    onBatchStartAll: () -> Unit,
    onBatchStopAll: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AetherSurface,
        title = { Text("Batch management", color = AetherText, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${instances.size} devices configured on host.", color = AetherMuted, fontSize = 13.sp)
                Button(
                    onClick = onBatchStartAll,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AetherAccent, contentColor = AetherAccentFg),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Start all stopped devices", fontWeight = FontWeight.SemiBold) }
                OutlinedButton(
                    onClick = onBatchStopAll,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, AetherBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Stop all running devices", color = AetherText) }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = AetherMuted) }
        },
    )
}

/**
 * 3. Sessions Tab (Active Sessions + Remote Desktop Launcher + Transport Diagnostics)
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
    val running = instances.filter { it.state == "running" || it.state == "afk_headless" }
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 20.dp),
    ) {
        item {
            Text("Remote sessions", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
        item {
            CompactDeviceListRow(
                icon = Icons.Rounded.DesktopWindows,
                title = "Windows Remote Desktop",
                subtitle = if (hostOnline) "$hostName · H.264 ($hwEncoder) · RTT ${networkRttMs}ms" else "Host offline",
                subtitleColor = if (hostOnline) AetherAccent else AetherMuted,
                onClick = onOpenDesktop,
            )
        }
        if (running.isNotEmpty()) {
            item { Text("Active instances", color = AetherMuted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
            items(running) { inst ->
                CompactDeviceListRow(
                    icon = Icons.Rounded.SportsEsports,
                    title = inst.name,
                    subtitle = "Hardware H.264 stream ready · ${inst.width}×${inst.height}",
                    subtitleColor = AetherOnline,
                    onClick = { onStream(inst) },
                )
            }
        }
        if (recentSessions.isNotEmpty()) {
            item { Text("Recent", color = AetherMuted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
            items(recentSessions) { name ->
                Surface(
                    color = AetherSurface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, AetherBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(name, color = AetherText, fontSize = 13.5.sp, modifier = Modifier.padding(12.dp))
                }
            }
        }
    }
}

/**
 * 4. Settings & Host Pairing Tab
 */
@Composable
private fun SettingsTab(
    hostName: String,
    hostUrl: String,
    pairingCode: String,
    token: String,
    statusNote: String,
    onHostNameChange: (String) -> Unit,
    onHostUrlChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onPair: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 24.dp),
    ) {
        item {
            Text("Settings & pairing", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Spacer(Modifier.height(2.dp))
            Text(statusNote, color = AetherMuted, fontSize = 13.sp)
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
                    colors = ButtonDefaults.buttonColors(containerColor = AetherAccent, contentColor = AetherAccentFg),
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
    }
}

/**
 * 5. Immersive LANDSCAPE Remote Gaming Screen (matches media_1798391265811_ed4bba19.jpg)
 * Powered by native Android MediaCodec hardware H.264 decoding onto SurfaceView (with JPEG fallback).
 */
@Composable
private fun ImmersiveAndroidStreamScreen(
    activity: MainActivity,
    client: AetherLinkClient,
    token: String,
    inst: RemoteInstance,
    networkRttMs: Long,
    onExit: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLandscapeGame = inst.width >= inst.height

    var quality by remember { mutableStateOf(QualityPreset.Hd60) }
    var inputMode by remember {
        mutableStateOf(if (isLandscapeGame) InputMode.VirtualGamepad else InputMode.DirectTouch)
    }
    var showMenu by remember { mutableStateOf(false) }
    var editLayout by remember { mutableStateOf(false) }
    var overlayAlpha by remember { mutableFloatStateOf(0.75f) }
    var buttonScale by remember { mutableFloatStateOf(1.0f) }
    var stickOffset by remember { mutableStateOf(Offset.Zero) }
    var padOffset by remember { mutableStateOf(Offset.Zero) }
    var forcePortrait by remember { mutableStateOf(!isLandscapeGame) }

    var telemetry by remember { mutableStateOf(StreamTelemetry()) }
    var useJpegFallback by remember { mutableStateOf(false) }
    var jpegFrame by remember { mutableStateOf<Bitmap?>(null) }
    var streamState by remember { mutableStateOf("Connecting") }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }

    // Wire external Bluetooth / USB controller events
    DisposableEffect(inst.id) {
        activity.externalKeyHandler = { kc ->
            val mapped = when (kc) {
                KeyEvent.KEYCODE_BUTTON_A -> (inst.width * 0.84).toInt() to (inst.height * 0.78).toInt()
                KeyEvent.KEYCODE_BUTTON_B -> (inst.width * 0.91).toInt() to (inst.height * 0.68).toInt()
                KeyEvent.KEYCODE_BUTTON_X -> (inst.width * 0.77).toInt() to (inst.height * 0.68).toInt()
                KeyEvent.KEYCODE_BUTTON_Y -> (inst.width * 0.84).toInt() to (inst.height * 0.58).toInt()
                else -> null
            }
            if (mapped != null) {
                scope.launch { runCatching { client.sendTap(inst.id, mapped.first, mapped.second) } }
            }
        }
        activity.externalAxisHandler = { ax, ay ->
            val cx = (inst.width * 0.16).toInt()
            val cy = (inst.height * 0.74).toInt()
            val maxX = (inst.width - 1).coerceAtLeast(0)
            val maxY = (inst.height - 1).coerceAtLeast(0)
            val tx = (cx + (ax * 140f).toInt()).coerceIn(0, maxX)
            val ty = (cy + (ay * 140f).toInt()).coerceIn(0, maxY)
            scope.launch { runCatching { client.sendSwipe(inst.id, cx, cy, tx, ty, 90) } }
        }
        onDispose {
            activity.externalKeyHandler = null
            activity.externalAxisHandler = null
        }
    }

    LaunchedEffect(forcePortrait) {
        setImmersiveOrientation(activity, landscape = !forcePortrait, immersive = true)
    }

    // Fallback JPEG loop ONLY if MediaCodec H.264 stream fails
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

    fun mapToGuest(offset: Offset, boxW: Float, boxH: Float): Pair<Int, Int>? {
        val imgW = inst.width.toFloat().coerceAtLeast(1f)
        val imgH = inst.height.toFloat().coerceAtLeast(1f)
        val scale = minOf(boxW / imgW, boxH / imgH)
        val drawW = imgW * scale
        val drawH = imgH * scale
        val left = (boxW - drawW) / 2f
        val top = (boxH - drawH) / 2f
        if (offset.x < left || offset.x >= left + drawW || offset.y < top || offset.y >= top + drawH) {
            return null
        }
        val maxX = (inst.width - 1).coerceAtLeast(0)
        val maxY = (inst.height - 1).coerceAtLeast(0)
        val gx = (((offset.x - left) / drawW) * inst.width).toInt().coerceIn(0, maxX)
        val gy = (((offset.y - top) / drawH) * inst.height).toInt().coerceIn(0, maxY)
        return gx to gy
    }

    val streamUrl = remember(inst.id, quality) { client.instanceH264Url(inst.id, quality.bitrate, quality.sizeArg) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(inst.id, editLayout) {
                if (editLayout) return@pointerInput
                detectTapGestures { offset ->
                    mapToGuest(offset, size.width.toFloat(), size.height.toFloat())?.let { (x, y) ->
                        scope.launch { runCatching { client.sendTap(inst.id, x, y) } }
                    }
                }
            }
            .pointerInput(inst.id, editLayout) {
                if (editLayout) return@pointerInput
                detectDragGestures(
                    onDragStart = { dragStart = it; dragEnd = it },
                    onDrag = { change, _ -> dragEnd = change.position },
                    onDragEnd = {
                        val s = dragStart
                        val e = dragEnd
                        if (s != null && e != null) {
                            val p1 = mapToGuest(s, size.width.toFloat(), size.height.toFloat())
                            val p2 = mapToGuest(e, size.width.toFloat(), size.height.toFloat())
                            if (p1 != null && p2 != null) {
                                scope.launch { runCatching { client.sendSwipe(inst.id, p1.first, p1.second, p2.first, p2.second) } }
                            }
                        }
                        dragStart = null
                        dragEnd = null
                    },
                )
            },
    ) {
        // 1. Hardware-Decoded H.264 Edge-to-Edge Video SurfaceView (or JPEG fallback)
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
                        .fillMaxSize()
                        .aspectRatio(inst.width.toFloat() / inst.height.toFloat().coerceAtLeast(1f)),
                )
            }
        } else if (jpegFrame != null) {
            Image(
                bitmap = jpegFrame!!.asImageBitmap(),
                contentDescription = "Live Android Stream",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (streamState != "Live" && jpegFrame == null) {
            Text(
                "$streamState to ${inst.name}…",
                color = AetherMuted,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 2. Tiny Top Status Pill (matches media_1798391265811_ed4bba19.jpg: "● 1080p · 60 FPS  📶  ⚙")
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 10.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xC017191E))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                .clickable { showMenu = !showMenu }
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val dotCol = when (streamState) {
                "Live" -> AetherOnline
                "Reconnecting" -> AetherWarn
                else -> AetherMuted
            }
            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotCol))
            Text(
                if (streamState == "Live") {
                    val fpsDisp = if (telemetry.fps > 0) "${telemetry.fps} FPS" else quality.label
                    "${telemetry.height}p · $fpsDisp · ${networkRttMs}ms"
                } else {
                    streamState
                },
                color = AetherText,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Icon(Icons.Rounded.Wifi, contentDescription = null, tint = AetherOnline, modifier = Modifier.size(14.dp))
            Icon(Icons.Rounded.Settings, contentDescription = "Session menu", tint = AetherText, modifier = Modifier.size(15.dp))
        }

        // 3. Translucent Customizable Pro Gamepad Overlay (only in VirtualGamepad mode!)
        if (inputMode == InputMode.VirtualGamepad) {
            val stickSz = (104.dp * buttonScale)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 26.dp, bottom = 22.dp)
                    .offset { IntOffset(stickOffset.x.roundToInt(), stickOffset.y.roundToInt()) }
                    .size(stickSz)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f * overlayAlpha))
                    .border(1.5.dp, Color.White.copy(alpha = 0.35f * overlayAlpha), CircleShape)
                    .pointerInput(inst.id, editLayout) {
                        var delta = Offset.Zero
                        detectDragGestures(
                            onDragStart = { delta = Offset.Zero },
                            onDrag = { _, d ->
                                if (editLayout) {
                                    stickOffset += d
                                } else {
                                    delta += d
                                }
                            },
                            onDragEnd = {
                                if (!editLayout) {
                                    val cx = (inst.width * 0.16).toInt()
                                    val cy = (inst.height * 0.74).toInt()
                                    val maxX = (inst.width - 1).coerceAtLeast(0)
                                    val maxY = (inst.height - 1).coerceAtLeast(0)
                                    val tx = (cx + (delta.x * 2.0f).toInt().coerceIn(-180, 180)).coerceIn(0, maxX)
                                    val ty = (cy + (delta.y * 2.0f).toInt().coerceIn(-180, 180)).coerceIn(0, maxY)
                                    scope.launch { runCatching { client.sendSwipe(inst.id, cx, cy, tx, ty, 120) } }
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(42.dp * buttonScale).clip(CircleShape).background(Color.White.copy(alpha = 0.25f * overlayAlpha)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("L", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }

            // Right A/B/X/Y Cluster (48dp touch targets, draggable in editLayout mode!)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 24.dp, bottom = 18.dp)
                    .offset { IntOffset(padOffset.x.roundToInt(), padOffset.y.roundToInt()) }
                    .size(148.dp * buttonScale)
                    .pointerInput(editLayout) {
                        if (!editLayout) return@pointerInput
                        detectDragGestures { _, d -> padOffset += d }
                    },
            ) {
                val btnSz = 48.dp * buttonScale
                OverlayButton("Y", Alignment.TopCenter, btnSz, overlayAlpha) {
                    scope.launch { runCatching { client.sendTap(inst.id, (inst.width * 0.84).toInt(), (inst.height * 0.58).toInt()) } }
                }
                OverlayButton("X", Alignment.CenterStart, btnSz, overlayAlpha) {
                    scope.launch { runCatching { client.sendTap(inst.id, (inst.width * 0.76).toInt(), (inst.height * 0.68).toInt()) } }
                }
                OverlayButton("B", Alignment.CenterEnd, btnSz, overlayAlpha) {
                    scope.launch { runCatching { client.sendTap(inst.id, (inst.width * 0.92).toInt(), (inst.height * 0.68).toInt()) } }
                }
                OverlayButton("A", Alignment.BottomCenter, btnSz, overlayAlpha) {
                    scope.launch { runCatching { client.sendTap(inst.id, (inst.width * 0.84).toInt(), (inst.height * 0.78).toInt()) } }
                }
            }
        }

        // 4. Compact Floating Session Menu (opened on tapping top pill)
        if (showMenu) {
            Surface(
                color = Color(0xEC17191E),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, AetherBorder),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 48.dp)
                    .widthIn(max = 460.dp)
                    .padding(horizontal = 16.dp),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(inst.name, color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                            Text(
                                "RTT ${networkRttMs}ms · Decode ${telemetry.decodeMs}ms · ${telemetry.codec} · ${telemetry.fps} FPS",
                                color = AetherMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            )
                        }
                        IconButton(onClick = { showMenu = false }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close", tint = AetherMuted)
                        }
                    }

                    // Quality presets
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        QualityPreset.entries.forEach { q ->
                            FilterChip(
                                selected = quality == q,
                                onClick = { quality = q; useJpegFallback = false },
                                label = { Text(q.label, fontSize = 11.5.sp) },
                            )
                        }
                    }

                    // Input mode selector
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(InputMode.DirectTouch, InputMode.VirtualGamepad, InputMode.Touchpad, InputMode.ExternalController).forEach { m ->
                            FilterChip(
                                selected = inputMode == m,
                                onClick = { inputMode = m },
                                label = { Text(m.label.substringBefore(" "), fontSize = 11.5.sp) },
                            )
                        }
                    }

                    // Quick Android nav + Clipboard + Rotate + Edit Gamepad + Disconnect
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(onClick = { scope.launch { runCatching { client.sendKey(inst.id, 4) } } }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = AetherText)
                            }
                            IconButton(onClick = { scope.launch { runCatching { client.sendKey(inst.id, 3) } } }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Rounded.Home, contentDescription = "Home", tint = AetherText)
                            }
                            IconButton(onClick = { scope.launch { runCatching { client.sendKey(inst.id, 187) } } }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Rounded.CropSquare, contentDescription = "Recents", tint = AetherText)
                            }
                            IconButton(onClick = { forcePortrait = !forcePortrait }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Rounded.ScreenRotation, contentDescription = "Rotate", tint = AetherAccent)
                            }
                            IconButton(
                                onClick = {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                                    if (txt.isNotBlank()) scope.launch { runCatching { client.sendClipboard(inst.id, txt) } }
                                },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = "Sync clipboard", tint = AetherText)
                            }
                            IconButton(onClick = { editLayout = !editLayout; showMenu = false }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Rounded.OpenWith, contentDescription = "Reposition gamepad", tint = if (editLayout) AetherAccent else AetherText)
                            }
                        }
                        Button(
                            onClick = onExit,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AetherDanger, contentColor = Color.White),
                        ) { Text("Disconnect", fontSize = 12.sp) }
                    }

                    if (inputMode == InputMode.VirtualGamepad) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Opacity", color = AetherMuted, fontSize = 11.5.sp)
                            Slider(value = overlayAlpha, onValueChange = { overlayAlpha = it }, valueRange = 0.2f..1.0f, modifier = Modifier.weight(1f))
                            Text("Size", color = AetherMuted, fontSize = 11.5.sp)
                            Slider(value = buttonScale, onValueChange = { buttonScale = it }, valueRange = 0.75f..1.3f, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (editLayout) {
            Button(
                onClick = { editLayout = false },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AetherAccent, contentColor = AetherAccentFg),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
            ) { Text("Save gamepad positions", fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun BoxScope.OverlayButton(
    label: String,
    align: Alignment,
    size: androidx.compose.ui.unit.Dp,
    alpha: Float,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .align(align)
            .size(size)
            .clip(CircleShape)
            .background(Color(0xFF17191E).copy(alpha = 0.65f * alpha))
            .border(1.5.dp, Color.White.copy(alpha = 0.5f * alpha), CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

/**
 * 6. Immersive LANDSCAPE Remote Desktop Screen (matches media_1798391275072_d4e5902d.jpg)
 * Hardware AMF/NVENC/QSV H.264 streaming + multi-monitor selector + pinch-to-zoom & pan.
 */
@Composable
private fun ImmersiveDesktopStreamScreen(
    client: AetherLinkClient,
    token: String,
    monitors: List<RemoteMonitor>,
    networkRttMs: Long,
    hwEncoder: String,
    onExit: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedMonitor by remember { mutableIntStateOf(0) }
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var useFallback by remember { mutableStateOf(false) }
    var fallbackBmp by remember { mutableStateOf<Bitmap?>(null) }
    var denied by remember { mutableStateOf(false) }
    var telemetry by remember { mutableStateOf(StreamTelemetry()) }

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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(selectedMonitor) {
                detectTapGestures { offset ->
                    val nx = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    val ny = (offset.y / size.height.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    scope.launch { runCatching { client.sendDesktopClick(selectedMonitor, nx, ny) } }
                }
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
                        .fillMaxSize()
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = pan.x, translationY = pan.y),
                )
            }
        } else if (fallbackBmp != null) {
            Image(
                bitmap = fallbackBmp!!.asImageBitmap(),
                contentDescription = "Windows Desktop",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = pan.x, translationY = pan.y),
            )
        } else if (denied) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = AetherAccent, modifier = Modifier.size(34.dp))
                Text("Full Desktop Mode Protected", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Authorize Full Windows Desktop Mode in AetherDroid Desktop → Remote.", color = AetherMuted, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = onExit,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AetherAccent, contentColor = AetherAccentFg),
                ) { Text("Back", fontWeight = FontWeight.SemiBold) }
            }
        }

        // Compact Top Floating Desktop Control Pill (matches media_1798391275072_d4e5902d.jpg)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xC817191E))
                .border(1.dp, AetherBorder, RoundedCornerShape(16.dp))
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(AetherOnline))
            Text(
                "$hwEncoder · ${telemetry.fps} FPS · ${networkRttMs}ms",
                color = AetherText,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
            if (monitors.size > 1) {
                TextButton(
                    onClick = { selectedMonitor = (selectedMonitor + 1) % monitors.size; useFallback = false },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Text("Display ${selectedMonitor + 1}", color = AetherAccent, fontSize = 11.sp)
                }
            }
            TextButton(
                onClick = { scale = 1f; pan = Offset.Zero },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                modifier = Modifier.height(28.dp),
            ) {
                Text("1:1", color = AetherMuted, fontSize = 11.sp)
            }
            IconButton(onClick = onExit, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close desktop", tint = Color(0xFFF87171), modifier = Modifier.size(16.dp))
            }
        }
    }
}

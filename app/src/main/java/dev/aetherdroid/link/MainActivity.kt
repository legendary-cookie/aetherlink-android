package dev.aetherdroid.link

import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Unified Aether Brand Palette (matches AetherDroid Desktop 1-to-1)
private val AetherBase = Color(0xFF0B0D12)
private val AetherSurface = Color(0xFF161B25)
private val AetherSurfaceElev = Color(0xFF1E2534)
private val AetherBorder = Color(0xFF263044)
private val AetherPrimary = Color(0xFF818CF8)   // Indigo
private val AetherAccent = Color(0xFF38BDF8)    // Cyan
private val AetherOnline = Color(0xFF34D399)    // Emerald
private val AetherText = Color(0xFFF1F5F9)
private val AetherMuted = Color(0xFF8E9BB0)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initHost = intent.getStringExtra("host") ?: "http://127.0.0.1:47290"
        val initCode = intent.getStringExtra("pair_code") ?: ""
        val initToken = intent.getStringExtra("token") ?: ""
        val autoStream = intent.getBooleanExtra("auto_stream", false)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = AetherPrimary,
                    secondary = AetherAccent,
                    background = AetherBase,
                    surface = AetherSurface,
                    onPrimary = Color.White,
                    onBackground = AetherText,
                    onSurface = AetherText,
                ),
            ) {
                AetherLinkApp(initHost, initCode, initToken, autoStream)
            }
        }
    }
}

@Composable
fun AetherLinkApp(
    initHost: String,
    initCode: String,
    initToken: String,
    autoStream: Boolean,
) {
    var hostUrl by remember { mutableStateOf(initHost) }
    var token by remember { mutableStateOf(initToken) }
    var pairingCode by remember { mutableStateOf(initCode) }
    var hostOnline by remember { mutableStateOf(false) }
    var statusNote by remember { mutableStateOf("Pair with AetherDroid Desktop to stream") }
    var tab by remember { mutableStateOf(0) } // 0=Home, 1=Devices, 2=Desktop, 3=Settings
    var instances by remember { mutableStateOf<List<RemoteInstance>>(emptyList()) }
    var featuredPreview by remember { mutableStateOf<Bitmap?>(null) }
    var activeInstance by remember { mutableStateOf<RemoteInstance?>(null) }
    var liveFrame by remember { mutableStateOf<Bitmap?>(null) }
    var desktopFrame by remember { mutableStateOf<Bitmap?>(null) }
    var frameLatencyMs by remember { mutableStateOf(0L) }
    var showGamepad by remember { mutableStateOf(true) }
    var showToolbar by remember { mutableStateOf(true) }
    var overlayAlpha by remember { mutableStateOf(0.75f) }
    var streamState by remember { mutableStateOf("Connecting") }
    val scope = rememberCoroutineScope()

    val client = remember(hostUrl, token) { AetherLinkClient(hostUrl.trimEnd('/'), token.trim()) }

    // Auto-pair if launched with a 6-digit code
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

    // Fetch instances + optional live preview for the featured card
    LaunchedEffect(token) {
        if (token.isNotBlank()) {
            val c = AetherLinkClient(hostUrl.trimEnd('/'), token.trim())
            runCatching { c.listInstances() }.onSuccess { list ->
                instances = list
                hostOnline = true
                statusNote = "${list.size} Android devices synced"
                val onlineFirst = list.firstOrNull { it.state == "running" || it.state == "afk_headless" }
                if (onlineFirst != null) {
                    featuredPreview = runCatching { c.fetchFrame(onlineFirst.id) }.getOrNull()
                    if (autoStream && activeInstance == null) {
                        activeInstance = onlineFirst
                    }
                }
            }.onFailure { hostOnline = false }
        }
    }

    // Live Android Instance streaming loop with explicit Connecting/Live/Reconnecting states
    LaunchedEffect(activeInstance?.id, token) {
        val inst = activeInstance ?: return@LaunchedEffect
        val c = AetherLinkClient(hostUrl.trimEnd('/'), token.trim())
        var consecutiveFailures = 0
        streamState = "Connecting"
        while (activeInstance?.id == inst.id) {
            val t0 = System.currentTimeMillis()
            val bmp = runCatching { c.fetchFrame(inst.id) }.getOrNull()
            if (bmp != null) {
                liveFrame = bmp
                frameLatencyMs = System.currentTimeMillis() - t0
                consecutiveFailures = 0
                streamState = "Live"
            } else {
                consecutiveFailures += 1
                streamState = if (liveFrame == null) "Connecting" else "Reconnecting"
                if (consecutiveFailures >= 5) {
                    liveFrame = null
                    streamState = "Reconnecting"
                }
            }
            delay(75)
        }
    }

    // Full Windows Desktop Mode streaming loop (clears stale frame if revoked!)
    LaunchedEffect(tab, token) {
        if (tab != 2 || token.isBlank()) {
            desktopFrame = null
            return@LaunchedEffect
        }
        val c = AetherLinkClient(hostUrl.trimEnd('/'), token.trim())
        while (tab == 2) {
            desktopFrame = runCatching { c.fetchDesktopFrame() }.getOrNull()
            delay(500)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = AetherBase) {
        if (activeInstance != null) {
            ImmersiveStreamScreen(
                inst = activeInstance!!,
                frame = liveFrame,
                latencyMs = frameLatencyMs,
                streamState = streamState,
                showGamepad = showGamepad,
                showToolbar = showToolbar,
                overlayAlpha = overlayAlpha,
                onToggleGamepad = { showGamepad = !showGamepad },
                onToggleToolbar = { showToolbar = !showToolbar },
                onTap = { x, y -> scope.launch { runCatching { client.sendTap(activeInstance!!.id, x, y) } } },
                onSwipe = { x1, y1, x2, y2 -> scope.launch { runCatching { client.sendSwipe(activeInstance!!.id, x1, y1, x2, y2) } } },
                onKey = { kc -> scope.launch { runCatching { client.sendKey(activeInstance!!.id, kc) } } },
                onExit = { activeInstance = null; liveFrame = null },
            )
        } else {
            Scaffold(
                containerColor = AetherBase,
                topBar = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(AetherSurface)
                                    .border(1.dp, AetherBorder, RoundedCornerShape(9.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Link, contentDescription = null, tint = AetherPrimary, modifier = Modifier.size(20.dp))
                            }
                            Text("AetherLink", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        }

                        // Subtle host status pill (no oversized pill buttons!)
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(AetherSurface)
                                .border(1.dp, AetherBorder, RoundedCornerShape(20.dp))
                                .clickable {
                                    scope.launch {
                                        runCatching { client.listInstances() }.onSuccess {
                                            instances = it
                                            hostOnline = true
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (hostOnline) AetherOnline else AetherMuted),
                            )
                            Text(
                                if (hostOnline) "Host Online" else "Offline",
                                color = AetherText,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                },
                bottomBar = {
                    AetherBottomBar(selected = tab, onSelect = { tab = it })
                },
            ) { pad ->
                Box(modifier = Modifier.fillMaxSize().padding(pad)) {
                    when (tab) {
                        0 -> HomeDashboard(
                            instances = instances,
                            featuredPreview = featuredPreview,
                            onStream = { activeInstance = it },
                            onStartStop = { inst, isOnline ->
                                scope.launch {
                                    runCatching { client.controlInstance(inst.id, if (isOnline) "stop" else "start") }
                                    delay(900)
                                    runCatching { client.listInstances() }.onSuccess { instances = it }
                                }
                            },
                            onOpenDesktop = { tab = 2 },
                            onOpenPair = { tab = 3 },
                        )
                        1 -> DevicesListScreen(
                            instances = instances,
                            onStream = { activeInstance = it },
                            onStartStop = { inst, isOnline ->
                                scope.launch {
                                    runCatching { client.controlInstance(inst.id, if (isOnline) "stop" else "start") }
                                    delay(900)
                                    runCatching { client.listInstances() }.onSuccess { instances = it }
                                }
                            },
                        )
                        2 -> RemoteDesktopScreen(frame = desktopFrame)
                        3 -> PairAndSettingsScreen(
                            hostUrl = hostUrl,
                            pairingCode = pairingCode,
                            token = token,
                            statusNote = statusNote,
                            onHostChange = { newUrl ->
                                if (newUrl != hostUrl) {
                                    hostUrl = newUrl
                                    // Clear credentials & cached previews on host change (security H4)
                                    token = ""
                                    hostOnline = false
                                    instances = emptyList()
                                    featuredPreview = null
                                    desktopFrame = null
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
        }
    }
}

@Composable
private fun AetherBottomBar(selected: Int, onSelect: (Int) -> Unit) {
    val items = listOf(
        Triple(0, "Home", Icons.Rounded.Home),
        Triple(1, "Devices", Icons.Rounded.SportsEsports),
        Triple(2, "Desktop", Icons.Rounded.DesktopWindows),
        Triple(3, "Settings", Icons.Rounded.Settings),
    )
    Column(modifier = Modifier.fillMaxWidth().background(AetherSurface).navigationBarsPadding()) {
        HorizontalDivider(color = AetherBorder, thickness = 1.dp)
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { (idx, label, icon) ->
                val isSel = selected == idx
                val tint = if (isSel) AetherPrimary else AetherMuted
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable { onSelect(idx) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (isSel) {
                        Box(
                            modifier = Modifier
                                .width(28.dp)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(AetherPrimary),
                        )
                        Spacer(Modifier.height(6.dp))
                    } else {
                        Spacer(Modifier.height(9.dp))
                    }
                    Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.height(3.dp))
                    Text(label, color = tint, fontSize = 11.sp, fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
private fun HomeDashboard(
    instances: List<RemoteInstance>,
    featuredPreview: Bitmap?,
    onStream: (RemoteInstance) -> Unit,
    onStartStop: (RemoteInstance, Boolean) -> Unit,
    onOpenDesktop: () -> Unit,
    onOpenPair: () -> Unit,
) {
    val featured = instances.firstOrNull { it.state == "running" || it.state == "afk_headless" }
        ?: instances.firstOrNull()

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
    ) {
        // 1. HERO FEATURED DEVICE CARD (matches concept_mobile_aetherlink 1-to-1!)
        item {
            if (featured != null) {
                val online = featured.state == "running" || featured.state == "afk_headless"
                Card(
                    colors = CardDefaults.cardColors(containerColor = AetherSurface),
                    border = BorderStroke(1.dp, AetherBorder),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        // 16:10 Live Preview Surface with centered circular Play CTA
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 10f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(Color(0xFF141B2D), Color(0xFF1E1B4B), Color(0xFF0F172A)),
                                    ),
                                )
                                .clickable {
                                    if (online) onStream(featured) else onStartStop(featured, false)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (featuredPreview != null && online) {
                                Image(
                                    bitmap = featuredPreview.asImageBitmap(),
                                    contentDescription = "Live Device Preview",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                                Box(modifier = Modifier.fillMaxSize().background(Color(0x440B0D12)))
                            }

                            // Top-left live status badge
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(12.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color(0xBB0B0D12))
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (online) AetherOnline else AetherMuted),
                                )
                                Text(
                                    if (online) "Live · ${featured.width}×${featured.height}" else "Standby",
                                    color = AetherText,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }

                            // Centered Circular Play Button with Indigo Ring
                            Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xAA161B25))
                                    .border(2.5.dp, AetherPrimary, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.PlayArrow,
                                    contentDescription = "Play",
                                    tint = Color.White,
                                    modifier = Modifier.size(36.dp),
                                )
                            }
                        }

                        // Device Title & Human-Readable Subtitle (no raw RSS/enum jargon!)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(featured.name, color = AetherText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (online) AetherOnline else AetherMuted),
                                    )
                                }
                                Text(
                                    if (online) "Ready to stream · Android 14 · ${featured.mode.replaceFirstChar { it.uppercase() }}"
                                    else "Tap Play to power on · Android 14",
                                    color = AetherMuted,
                                    fontSize = 13.sp,
                                )
                            }
                            FilledTonalIconButton(
                                onClick = { onStartStop(featured, online) },
                                colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = AetherSurfaceElev),
                            ) {
                                Icon(
                                    if (online) Icons.Rounded.Stop else Icons.Rounded.PowerSettingsNew,
                                    contentDescription = "Power",
                                    tint = if (online) Color(0xFFF87171) else AetherPrimary,
                                )
                            }
                        }
                    }
                }
            } else {
                Card(
                    colors = CardDefaults.cardColors(containerColor = AetherSurface),
                    border = BorderStroke(1.dp, AetherBorder),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.PhonelinkSetup, contentDescription = null, tint = AetherPrimary, modifier = Modifier.size(40.dp))
                        Text("Connect Your AetherDroid PC", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text("Enter a 6-digit pairing code from AetherDroid Desktop to stream Android games anywhere.", color = AetherMuted, fontSize = 13.sp)
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = onOpenPair,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AetherPrimary),
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Pair with Host", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // 2. HORIZONTAL DEVICE CAROUSEL ("ALL DEVICES" — matches concept_mobile_aetherlink!)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("ALL DEVICES", color = AetherMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(instances) { inst ->
                        val online = inst.state == "running" || inst.state == "afk_headless"
                        CarouselDeviceCard(
                            title = inst.name,
                            subtitle = if (online) "Online · ${inst.mode}" else "Standby",
                            online = online,
                            icon = Icons.Rounded.PhoneAndroid,
                            onClick = { if (online) onStream(inst) else onStartStop(inst, false) },
                        )
                    }
                    item {
                        CarouselDeviceCard(
                            title = "Windows Desktop",
                            subtitle = "Remote desktop",
                            online = true,
                            icon = Icons.Rounded.DesktopWindows,
                            onClick = onOpenDesktop,
                        )
                    }
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = AetherSurface.copy(alpha = 0.6f)),
                            border = BorderStroke(1.dp, AetherPrimary.copy(alpha = 0.45f)),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.width(146.dp).height(152.dp).clickable { onOpenPair() },
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = AetherPrimary, modifier = Modifier.size(30.dp))
                                Spacer(Modifier.height(8.dp))
                                Text("Pair Host", color = AetherPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CarouselDeviceCard(
    title: String,
    subtitle: String,
    online: Boolean,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = AetherSurface),
        border = BorderStroke(1.dp, AetherBorder),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.width(156.dp).height(152.dp).clickable { onClick() },
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(AetherSurfaceElev),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = if (online) AetherAccent else AetherMuted, modifier = Modifier.size(28.dp))
            }
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, color = AetherText, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(if (online) AetherOnline else AetherMuted))
                }
                Text(subtitle, color = AetherMuted, fontSize = 11.5.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun DevicesListScreen(
    instances: List<RemoteInstance>,
    onStream: (RemoteInstance) -> Unit,
    onStartStop: (RemoteInstance, Boolean) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
    ) {
        items(instances) { inst ->
            val online = inst.state == "running" || inst.state == "afk_headless"
            Card(
                colors = CardDefaults.cardColors(containerColor = AetherSurface),
                border = BorderStroke(1.dp, if (online) AetherPrimary.copy(alpha = 0.6f) else AetherBorder),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(if (online) AetherOnline else AetherMuted))
                            Text(inst.name, color = AetherText, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                        Text(
                            "${if (online) "Running" else "Standby"} · ${inst.width}×${inst.height} · ${inst.mode.replaceFirstChar { it.uppercase() }}",
                            color = AetherMuted,
                            fontSize = 12.5.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { onStartStop(inst, online) },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = AetherSurfaceElev),
                        ) { Text(if (online) "Stop" else "Start", color = AetherText, fontSize = 13.sp) }
                        if (online) {
                            Button(
                                onClick = { onStream(inst) },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AetherPrimary),
                            ) { Text("Play", fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteDesktopScreen(frame: Bitmap?) {
    Box(
        modifier = Modifier.fillMaxSize().padding(16.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black).border(1.dp, AetherBorder, RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (frame != null) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = "Windows Desktop",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(24.dp)) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = AetherPrimary, modifier = Modifier.size(36.dp))
                Text("Full Desktop Mode Protected", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Disabled by default. Authorize Full Desktop Mode in AetherDroid Desktop → AetherLink.", color = AetherMuted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun PairAndSettingsScreen(
    hostUrl: String,
    pairingCode: String,
    token: String,
    statusNote: String,
    onHostChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onPair: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Host & Pairing", color = AetherText, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(statusNote, color = AetherMuted, fontSize = 13.sp)

        OutlinedTextField(
            value = hostUrl,
            onValueChange = onHostChange,
            label = { Text("AetherDroid Host URL") },
            shape = RoundedCornerShape(12.dp),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = pairingCode,
                onValueChange = onCodeChange,
                label = { Text("6-Digit Pairing Code") },
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onPair,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AetherPrimary),
                modifier = Modifier.height(54.dp),
            ) {
                Text("Pair", fontWeight = FontWeight.SemiBold)
            }
        }
        OutlinedTextField(
            value = token,
            onValueChange = onTokenChange,
            label = { Text("Active Session Token") },
            visualTransformation = PasswordVisualTransformation(),
            shape = RoundedCornerShape(12.dp),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ImmersiveStreamScreen(
    inst: RemoteInstance,
    frame: Bitmap?,
    latencyMs: Long,
    streamState: String,
    showGamepad: Boolean,
    showToolbar: Boolean,
    overlayAlpha: Float,
    onToggleGamepad: () -> Unit,
    onToggleToolbar: () -> Unit,
    onTap: (Int, Int) -> Unit,
    onSwipe: (Int, Int, Int, Int) -> Unit,
    onKey: (Int) -> Unit,
    onExit: () -> Unit,
) {
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }

    // Map container pointer coordinates strictly into the ContentScale.Fit rendered video rect (fixes P1 letterboxing!)
    fun mapToGuest(offset: Offset, boxW: Float, boxH: Float): Pair<Int, Int>? {
        val imgW = (frame?.width ?: inst.width).toFloat().coerceAtLeast(1f)
        val imgH = (frame?.height ?: inst.height).toFloat().coerceAtLeast(1f)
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(inst.id, frame?.width, frame?.height) {
                detectTapGestures { offset ->
                    mapToGuest(offset, size.width.toFloat(), size.height.toFloat())?.let { (x, y) ->
                        onTap(x, y)
                    }
                }
            }
            .pointerInput(inst.id, frame?.width, frame?.height) {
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
                                onSwipe(p1.first, p1.second, p2.first, p2.second)
                            }
                        }
                        dragStart = null
                        dragEnd = null
                    },
                )
            },
    ) {
        if (frame != null) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = "Live Android Stream",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text(
                if (streamState == "Reconnecting") "Reconnecting to ${inst.name}…" else "Connecting to ${inst.name}…",
                color = AetherMuted,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Top Floating Frosted Pill (Stardesk / Remote Gaming reference!)
        if (showToolbar) {
            val statusColor = when (streamState) {
                "Live" -> AetherOnline
                "Reconnecting" -> Color(0xFFFBBF24)
                else -> AetherMuted
            }
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xCC161B25))
                    .border(1.dp, AetherBorder, RoundedCornerShape(24.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                Spacer(Modifier.width(4.dp))
                Text(
                    if (streamState == "Live") "${inst.name} · ${latencyMs}ms" else "${inst.name} · $streamState",
                    color = AetherText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                )
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = onToggleGamepad, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.SportsEsports, contentDescription = "Gamepad", tint = if (showGamepad) AetherPrimary else AetherMuted, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = { onKey(4) }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = AetherText, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = { onKey(3) }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Home, contentDescription = "Home", tint = AetherText, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = { onKey(187) }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.CropSquare, contentDescription = "Recents", tint = AetherText, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onToggleToolbar, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.VisibilityOff, contentDescription = "Hide Toolbar", tint = AetherMuted, modifier = Modifier.size(19.dp))
                }
                IconButton(onClick = onExit, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Exit", tint = Color(0xFFF87171), modifier = Modifier.size(20.dp))
                }
            }
        }

        // Translucent Pro Gaming Overlay (L/R sticks + A/B/X/Y diamond + LT/RT triggers)
        if (showGamepad) {
            // Left Interactive Virtual Analog Stick (sends directional swipe to live Android instance!)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 24.dp, bottom = 28.dp)
                    .size(96.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f * overlayAlpha))
                    .border(1.5.dp, Color.White.copy(alpha = 0.35f * overlayAlpha), CircleShape)
                    .pointerInput(inst.id) {
                        var delta = Offset.Zero
                        detectDragGestures(
                            onDragStart = { delta = Offset.Zero },
                            onDrag = { _, dragAmount -> delta += dragAmount },
                            onDragEnd = {
                                val cx = (inst.width * 0.18).toInt()
                                val cy = (inst.height * 0.72).toInt()
                                val dx = (delta.x * 2.2f).toInt().coerceIn(-180, 180)
                                val dy = (delta.y * 2.2f).toInt().coerceIn(-180, 180)
                                onSwipe(cx, cy, (cx + dx).coerceIn(0, inst.width), (cy + dy).coerceIn(0, inst.height))
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(40.dp).clip(CircleShape).background(AetherPrimary.copy(alpha = 0.55f * overlayAlpha)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("L", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }

            // Right A/B/X/Y Diamond Cluster (48dp touch targets)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 20.dp, bottom = 24.dp)
                    .size(144.dp),
            ) {
                PadButton("Y", Alignment.TopCenter, overlayAlpha) { onTap((inst.width * 0.82).toInt(), (inst.height * 0.58).toInt()) }
                PadButton("X", Alignment.CenterStart, overlayAlpha) { onTap((inst.width * 0.74).toInt(), (inst.height * 0.68).toInt()) }
                PadButton("B", Alignment.CenterEnd, overlayAlpha) { onTap((inst.width * 0.90).toInt(), (inst.height * 0.68).toInt()) }
                PadButton("A", Alignment.BottomCenter, overlayAlpha) { onTap((inst.width * 0.82).toInt(), (inst.height * 0.78).toInt()) }
            }
        }

        // Subtle toolbar hide/show handle (when toolbar is hidden, show floating restore chip)
        if (!showToolbar) {
            IconButton(
                onClick = onToggleToolbar,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(10.dp)
                    .clip(CircleShape)
                    .background(Color(0xAA161B25)),
            ) {
                Icon(Icons.Rounded.Tune, contentDescription = "Show Controls", tint = AetherText, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun BoxScope.PadButton(label: String, align: Alignment, alpha: Float, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .align(align)
            .size(48.dp)
            .clip(CircleShape)
            .background(Color(0xFF161B25).copy(alpha = 0.7f * alpha))
            .border(1.5.dp, AetherPrimary.copy(alpha = 0.8f * alpha), CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

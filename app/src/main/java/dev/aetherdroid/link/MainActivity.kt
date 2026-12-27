package dev.aetherdroid.link

import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                AetherLinkApp()
            }
        }
    }
}

@Composable
fun AetherLinkApp() {
    var hostUrl by remember { mutableStateOf("http://10.0.2.2:47290") }
    var token by remember { mutableStateOf("") }
    var pairingCode by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf("Disconnected — pair with a 6-digit code or enter host token") }
    var instances by remember { mutableStateOf<List<RemoteInstance>>(emptyList()) }
    var activeInstance by remember { mutableStateOf<RemoteInstance?>(null) }
    var liveFrame by remember { mutableStateOf<Bitmap?>(null) }
    val scope = rememberCoroutineScope()

    val client = remember(hostUrl, token) { AetherLinkClient(hostUrl.trimEnd('/'), token.trim()) }

    LaunchedEffect(activeInstance, token) {
        val inst = activeInstance ?: return@LaunchedEffect
        while (activeInstance?.id == inst.id) {
            liveFrame = runCatching { client.fetchFrame(inst.id) }.getOrNull()
            delay(250)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0B0F17)) {
        if (activeInstance != null) {
            val inst = activeInstance!!
            Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${inst.name} (${inst.mode})", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { activeInstance = null; liveFrame = null }) { Text("Back") }
                }
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color.Black)
                        .pointerInput(inst.id) {
                            detectTapGestures { offset ->
                                val x = (offset.x / size.width * 1280f).toInt()
                                val y = (offset.y / size.height * 720f).toInt()
                                scope.launch { runCatching { client.sendTap(inst.id, x, y) } }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = liveFrame
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Remote Emulator Stream",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    } else {
                        Text("Connecting to Emulator Mode stream...", color = Color.Gray)
                    }
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("AetherLink Companion", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                Text(statusMsg, color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall)

                OutlinedTextField(
                    value = hostUrl,
                    onValueChange = { hostUrl = it },
                    label = { Text("AetherDroid Host URL") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = pairingCode,
                        onValueChange = { pairingCode = it },
                        label = { Text("6-Digit Pair Code") },
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = {
                        scope.launch {
                            runCatching { client.completePairing(pairingCode.trim(), Build.MODEL) }
                                .onSuccess {
                                    token = it.sessionToken
                                    statusMsg = "Paired as ${it.role} (${it.deviceId.take(8)})"
                                }
                                .onFailure { statusMsg = "Pairing failed: ${it.message}" }
                        }
                    }) { Text("Pair") }
                }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("Session / Bearer Token") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = {
                    scope.launch {
                        runCatching { client.listInstances() }
                            .onSuccess {
                                instances = it
                                statusMsg = "Connected — ${it.size} instance(s)"
                            }
                            .onFailure { statusMsg = "Refresh failed: ${it.message}" }
                    }
                }) { Text("Refresh Instances") }

                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    items(instances) { inst ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column {
                                    Text(inst.name, style = MaterialTheme.typography.titleSmall)
                                    Text("${inst.state} · ${inst.mode} · ${inst.vcpus}vCPU / ${inst.ramMb}MB", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(onClick = { scope.launch { runCatching { client.controlInstance(inst.id, "start") } } }) { Text("Start") }
                                    Button(onClick = { activeInstance = inst }) { Text("Stream") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

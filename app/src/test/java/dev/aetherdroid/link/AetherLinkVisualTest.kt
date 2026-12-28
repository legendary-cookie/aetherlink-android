package dev.aetherdroid.link

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AetherLinkVisualTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun sampleInstances(): List<RemoteInstance> = listOf(
        RemoteInstance("inst-1", "AetherOS-Gaming", "running", "performance", 4, 4096, 1280.0, 1280, 720),
        RemoteInstance("inst-2", "AFK-Farm-1", "running", "afk", 2, 2048, 620.0, 960, 540),
        RemoteInstance("inst-3", "Android15-Dev", "stopped", "balanced", 4, 4096, 0.0, 1280, 720),
        RemoteInstance("inst-4", "AetherOS-Work", "stopped", "balanced", 4, 4096, 0.0, 1280, 720),
    )

    private fun sampleThumbBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply {
            shader = LinearGradient(0f, 0f, 320f, 180f, 0xFF132238.toInt(), 0xFF1F4E7A.toInt(), Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, 320f, 180f, p)
        return bmp
    }

    private fun saveIfRequested(fileName: String) {
        val dir = System.getenv("AETHER_SCREENSHOT_DIR") ?: System.getProperty("aether.screenshot.dir") ?: return
        val outDir = File(dir).apply { mkdirs() }
        val rootView = composeRule.activity.window.decorView.rootView
        val w = rootView.width.coerceAtLeast(1)
        val h = rootView.height.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        rootView.draw(Canvas(bmp))
        File(outDir, fileName).outputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-port-xhdpi")
    fun captureMobileHomeDark() {
        val thumbs = mapOf("inst-1" to sampleThumbBitmap())
        composeRule.setContent {
            CompositionLocalProvider(LocalAetherPalette provides DarkPalette) {
                MaterialTheme(colorScheme = darkColorScheme(background = DarkPalette.bg, surface = DarkPalette.surface, primary = DarkPalette.accent)) {
                    Scaffold(containerColor = DarkPalette.bg, bottomBar = { AetherBottomNav(0) {} }) { pad ->
                        Box(Modifier.fillMaxSize().padding(pad)) {
                            CompactHomeTab("Workstation-PC", true, 12, "h264_amf", sampleInstances(), thumbs, false, {}, {}, {}, {}, {}, { _, _ -> })
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Workstation-PC").assertExists()
        saveIfRequested("v10_aetherlink_home_dark.png")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-port-xhdpi")
    fun captureMobileHomeLight() {
        val thumbs = mapOf("inst-1" to sampleThumbBitmap())
        composeRule.setContent {
            CompositionLocalProvider(LocalAetherPalette provides LightPalette) {
                MaterialTheme(colorScheme = lightColorScheme(background = LightPalette.bg, surface = LightPalette.surface, primary = LightPalette.accent)) {
                    Scaffold(containerColor = LightPalette.bg, bottomBar = { AetherBottomNav(0) {} }) { pad ->
                        Box(Modifier.fillMaxSize().padding(pad)) {
                            CompactHomeTab("Workstation-PC", true, 14, "h264_amf", sampleInstances(), thumbs, true, {}, {}, {}, {}, {}, { _, _ -> })
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AetherOS-Gaming").assertExists()
        saveIfRequested("v10_aetherlink_home_light.png")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-port-xhdpi")
    fun captureMobileDevicesGrid() {
        val thumbs = mapOf("inst-1" to sampleThumbBitmap(), "inst-2" to sampleThumbBitmap())
        composeRule.setContent {
            CompositionLocalProvider(LocalAetherPalette provides DarkPalette) {
                MaterialTheme(colorScheme = darkColorScheme(background = DarkPalette.bg, surface = DarkPalette.surface, primary = DarkPalette.accent)) {
                    Scaffold(containerColor = DarkPalette.bg, bottomBar = { AetherBottomNav(1) {} }) { pad ->
                        Box(Modifier.fillMaxSize().padding(pad)) {
                            AfkDevicesGridTab("Workstation-PC", 2, sampleInstances(), thumbs, PreviewRefresh.Normal10s, {}, {}, {}, { _, _ -> }, {})
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AFK-Farm-1").assertExists()
        saveIfRequested("v10_aetherlink_devices_grid.png")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-port-xhdpi")
    fun captureMobileHomeFontScale150() {
        val thumbs = mapOf("inst-1" to sampleThumbBitmap())
        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(
                LocalAetherPalette provides DarkPalette,
                LocalDensity provides Density(base.density, fontScale = 1.5f),
            ) {
                MaterialTheme(colorScheme = darkColorScheme(background = DarkPalette.bg, surface = DarkPalette.surface, primary = DarkPalette.accent)) {
                    Scaffold(containerColor = DarkPalette.bg, bottomBar = { AetherBottomNav(0) {} }) { pad ->
                        Box(Modifier.fillMaxSize().padding(pad)) {
                            CompactHomeTab("Workstation-PC", true, 12, "h264_amf", sampleInstances(), thumbs, false, {}, {}, {}, {}, {}, { _, _ -> })
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Workstation-PC").assertExists()
        saveIfRequested("v10_aetherlink_home_font150.png")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w915dp-h412dp-land-xhdpi")
    fun captureLandscapeGamepadAndLayoutEditor() {
        composeRule.setContent {
            CompositionLocalProvider(LocalAetherPalette provides DarkPalette) {
                MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = DarkPalette.surface, primary = DarkPalette.accent)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF0B111A)),
                    ) {
                        // Top shoulder triggers
                        Row(
                            modifier = Modifier.align(Alignment.TopStart).padding(start = 24.dp, top = 22.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ShoulderPill("L2", 0.78f) {}
                            ShoulderPill("L1", 0.78f) {}
                        }
                        Row(
                            modifier = Modifier.align(Alignment.TopEnd).padding(end = 24.dp, top = 22.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ShoulderPill("R1", 0.78f) {}
                            ShoulderPill("R2", 0.78f) {}
                        }
                        // Left analog stick
                        MovableAnalogStick(
                            label = "L",
                            modifier = Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 26.dp),
                            sizeDp = 112.dp,
                            alpha = 0.78f,
                            editLayout = true,
                            onMoveControl = {},
                            onVectorChanged = { _, _ -> },
                        )
                        // Right ABXY cluster
                        Box(modifier = Modifier.align(Alignment.BottomEnd).padding(end = 28.dp, bottom = 22.dp).size(144.dp)) {
                            OverlayButton("Y", Alignment.TopCenter, 46.dp, 0.78f) {}
                            OverlayButton("X", Alignment.CenterStart, 46.dp, 0.78f) {}
                            OverlayButton("B", Alignment.CenterEnd, 46.dp, 0.78f) {}
                            OverlayButton("A", Alignment.BottomCenter, 46.dp, 0.78f) {}
                        }
                        // Controller layout editor bar
                        Surface(
                            color = Color(0xEB12151B),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.16f)),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 22.dp, start = 16.dp, end = 16.dp)
                                .widthIn(max = 460.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Size", color = DarkPalette.muted, fontSize = 11.sp)
                                    Slider(value = 1.0f, onValueChange = {}, valueRange = 0.75f..1.35f, modifier = Modifier.weight(1f))
                                    Text("Opacity", color = DarkPalette.muted, fontSize = 11.sp)
                                    Slider(value = 0.78f, onValueChange = {}, valueRange = 0.2f..0.95f, modifier = Modifier.weight(1f))
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(onClick = {}) { Text("ARPG", color = DarkPalette.text, fontSize = 11.sp) }
                                        TextButton(onClick = {}) { Text("FPS", color = DarkPalette.text, fontSize = 11.sp) }
                                        TextButton(onClick = {}) { Text("Reset", color = DarkPalette.muted, fontSize = 11.sp) }
                                    }
                                    Button(
                                        onClick = {},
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
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Save layout").assertExists()
        saveIfRequested("v10_aetherlink_gaming_landscape.png")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w915dp-h412dp-land-xhdpi")
    fun captureRemoteDesktopLandscape() {
        composeRule.setContent {
            CompositionLocalProvider(LocalAetherPalette provides DarkPalette) {
                MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = DarkPalette.surface, primary = DarkPalette.accent)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF0E141E)),
                    ) {
                        // Top compact session telemetry pill
                        Surface(
                            color = Color(0xCC12151B),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f)),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 12.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Windows Desktop · Display 1 (1920×1080) · 11ms · Fit", color = DarkPalette.text, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        // Bottom Windows desktop quick-action dock
                        Surface(
                            color = Color(0xEB12151B),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.16f)),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 18.dp, start = 16.dp, end = 16.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(onClick = {}) { Text("Trackpad", color = DarkPalette.accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold) }
                                TextButton(onClick = {}) { Text("Right-Click", color = DarkPalette.text, fontSize = 11.5.sp) }
                                TextButton(onClick = {}) { Text("Keyboard", color = DarkPalette.text, fontSize = 11.5.sp) }
                                TextButton(onClick = {}) { Text("Win", color = DarkPalette.text, fontSize = 11.5.sp) }
                                TextButton(onClick = {}) { Text("Clipboard", color = DarkPalette.text, fontSize = 11.5.sp) }
                                Button(
                                    onClick = {},
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = DarkPalette.danger, contentColor = Color.White),
                                ) { Text("Disconnect", fontSize = 11.5.sp) }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Trackpad").assertExists()
        saveIfRequested("v10_aetherlink_remote_desktop.png")
    }
}

package dev.aetherdroid.link

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

data class DiscoveredHost(
    val ip: String,
    val hostName: String,
    val tlsPort: Int,
    val certSha256: String,
    val version: String,
    val instanceCount: Int,
)

object LanDiscovery {
    const val DISCOVERY_PORT = 47295
    private val MAGIC = "AETHERLINK_DISCOVER_V1".toByteArray(Charsets.US_ASCII)
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    fun parseBeacon(ip: String, jsonText: String): DiscoveredHost? = runCatching {
        val obj = JSONObject(jsonText)
        val hostName = obj.optString("host_name", "").filter { !it.isISOControl() }.trim().take(64)
        val tlsPort = obj.optInt("tls_port", 0)
        val certSha256 = obj.optString("cert_sha256", "").trim().lowercase()
        val version = obj.optString("version", "").filter { !it.isISOControl() }.take(32)
        val instanceCount = obj.optInt("instance_count", 0).coerceAtLeast(0)
        if (hostName.isEmpty() || tlsPort !in 1..65535 || !HEX64.matches(certSha256)) {
            return@runCatching null
        }
        DiscoveredHost(
            ip = ip,
            hostName = hostName,
            tlsPort = tlsPort,
            certSha256 = certSha256,
            version = version,
            instanceCount = instanceCount,
        )
    }.getOrNull()

    private fun broadcastTargets(): List<InetAddress> {
        val targets = linkedSetOf<InetAddress>()
        runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.interfaceAddresses) {
                    val bcast = addr.broadcast
                    if (bcast is Inet4Address) {
                        targets.add(bcast)
                    }
                }
            }
        }
        return targets.toList()
    }

    fun discoverHosts(timeoutMs: Int = 1200): List<DiscoveredHost> {
        val found = linkedMapOf<String, DiscoveredHost>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = timeoutMs.coerceIn(250, 3000)
                for (target in broadcastTargets()) {
                    runCatching {
                        socket.send(DatagramPacket(MAGIC, MAGIC.size, target, DISCOVERY_PORT))
                    }
                }
                val buf = ByteArray(1024)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(pkt)
                        val ip = pkt.address?.hostAddress ?: continue
                        val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        val parsed = parseBeacon(ip, text) ?: continue
                        found["${parsed.certSha256}@$ip"] = parsed
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        }
        return found.values.toList()
    }
}

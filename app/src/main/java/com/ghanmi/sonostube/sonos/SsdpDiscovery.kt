package com.ghanmi.sonostube.sonos

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Finds Sonos players with SSDP (UPnP discovery): an M-SEARCH multicast to 239.255.255.250:1900.
 * Returns the IP addresses of players that answered.
 */
class SsdpDiscovery(private val context: Context) {

    suspend fun discover(timeoutMs: Int = 3000): Set<String> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("sonostube-ssdp").apply {
            setReferenceCounted(false)
            acquire()
        }
        val found = LinkedHashSet<String>()
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 400
                socket.broadcast = true
                val group = InetAddress.getByName("239.255.255.250")
                val targets = listOf(
                    "urn:schemas-upnp-org:device:ZonePlayer:1",
                    "urn:schemas-upnp-org:device:ZonePlayer:1",
                )
                for (st in targets) {
                    val msg = ("M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 1\r\n" +
                        "ST: $st\r\n\r\n").toByteArray()
                    socket.send(DatagramPacket(msg, msg.size, group, 1900))
                }
                val buf = ByteArray(2048)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        val text = String(pkt.data, 0, pkt.length)
                        if (text.contains("Sonos", ignoreCase = true) || text.contains("ZonePlayer")) {
                            pkt.address?.hostAddress?.let { found += it }
                        }
                    } catch (_: SocketTimeoutException) {
                        // keep listening until deadline
                    }
                }
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
        found
    }
}

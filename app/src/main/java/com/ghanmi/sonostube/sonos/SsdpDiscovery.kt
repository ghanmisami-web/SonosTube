package com.ghanmi.sonostube.sonos

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Finds Sonos players on the Wi-Fi network.
 * 1) SSDP (UPnP M-SEARCH multicast), sent explicitly on the Wi-Fi interface so phones with
 *    mobile data enabled don't send it out over the cellular link.
 * 2) Fallback: scan the Wi-Fi subnet for the Sonos control port (1400) — works even when the
 *    router or the phone's firmware filters multicast.
 */
class SsdpDiscovery(private val context: Context) {

    data class WifiInfo(val network: Network, val address: Inet4Address, val prefix: Int, val ifaceName: String?)

    var lastLog: String = ""
        private set
    private var blocked = false

    fun wifi(): WifiInfo? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        val nets = listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()
        for (n in nets.distinct()) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            val lp = cm.getLinkProperties(n) ?: continue
            val la = lp.linkAddresses.firstOrNull { it.address is Inet4Address } ?: continue
            return WifiInfo(n, la.address as Inet4Address, la.prefixLength, lp.interfaceName)
        }
        return null
    }

    suspend fun discover(timeoutMs: Int = 2500): Set<String> {
        val info = wifi()
        if (info == null) { lastLog = "No Wi-Fi network"; return emptySet() }
        val lan = context.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == android.content.pm.PackageManager.PERMISSION_GRANTED
        val nearby = android.os.Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") == android.content.pm.PackageManager.PERMISSION_GRANTED
        val log = StringBuilder("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), local-network perm: $lan, nearby: $nearby. " +
            "Phone ${info.address.hostAddress}/${info.prefix} on ${info.ifaceName}. ")
        blocked = false
        val found = LinkedHashSet<String>()
        for (bound in listOf(true, false)) {
            try {
                found += ssdp(info, timeoutMs, bound)
                log.append("SSDP${if (bound) "" else " (unbound)"}: ${found.size}. ")
                break
            } catch (e: Exception) {
                log.append("SSDP${if (bound) "" else " (unbound)"} error: ${e.message}. ")
                if (e.message?.contains("EPERM") == true) blocked = true
            }
        }
        if (found.isEmpty()) {
            val scanned = runCatching { scanSubnet(info, bound = true).ifEmpty { scanSubnet(info, bound = false) } }.getOrElse { log.append("Scan error: ${it.message}. "); emptySet() }
            found += scanned
            log.append("Port scan: ${scanned.size}.")
        }
        if (blocked && found.isEmpty()) {
            log.append(" Android is blocking this app's local network access: allow Wi-Fi/network access for SonosTube in the phone's app settings, grant 'Nearby devices', and turn off any VPN.")
        }
        lastLog = log.toString()
        return found
    }

    private suspend fun ssdp(info: WifiInfo, timeoutMs: Int, bound: Boolean): Set<String> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("sonostube-ssdp").apply { setReferenceCounted(false); acquire() }
        val found = LinkedHashSet<String>()
        try {
            MulticastSocket(null as java.net.SocketAddress?).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(if (bound) info.address else null, 0))
                if (bound) runCatching { info.network.bindSocket(socket) }
                if (bound) info.ifaceName?.let { name ->
                    runCatching { NetworkInterface.getByName(name)?.let { socket.networkInterface = it } }
                }
                socket.timeToLive = 4
                socket.soTimeout = 300
                val group = InetAddress.getByName("239.255.255.250")
                val msg = ("M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 1\r\n" +
                    "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n").toByteArray()
                repeat(3) { socket.send(DatagramPacket(msg, msg.size, group, 1900)) }
                val buf = ByteArray(2048)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        val text = String(pkt.data, 0, pkt.length)
                        if (text.contains("Sonos", true) || text.contains("ZonePlayer")) {
                            pkt.address?.hostAddress?.let { found += it }
                        }
                    } catch (_: SocketTimeoutException) {
                    }
                }
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
        found
    }

    /** Probes every host of the Wi-Fi subnet (max /22) for TCP port 1400, the Sonos control port. */
    private suspend fun scanSubnet(info: WifiInfo, bound: Boolean): Set<String> = coroutineScope {
        val ip = info.address.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
        val prefix = info.prefix.coerceIn(22, 30)
        val mask = (0xffffffffL shl (32 - prefix)) and 0xffffffffL
        val net = ip and mask
        val count = (1L shl (32 - prefix)) - 2
        val sem = Semaphore(64)
        val factory = if (bound) info.network.socketFactory else javax.net.SocketFactory.getDefault()
        (1..count).map { i ->
            async(Dispatchers.IO) {
                val host = net + i
                if (host == ip) return@async null
                val addr = "${(host shr 24) and 0xff}.${(host shr 16) and 0xff}.${(host shr 8) and 0xff}.${host and 0xff}"
                sem.withPermit {
                    try {
                        (factory.createSocket() as Socket).use { s ->
                            s.connect(InetSocketAddress(addr, 1400), 500)
                        }
                        addr
                    } catch (e: Exception) {
                        if (e.message?.contains("EPERM") == true) blocked = true
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull().toSet()
    }
}

package com.ghanmi.sonostube.sonos

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Minimal UPnP SOAP client for the Sonos local control API (http://<ip>:1400). */
class SoapClient {
    private fun build(network: android.net.Network?): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .apply { if (network != null) socketFactory(network.socketFactory) }
        .build()

    @Volatile private var http: OkHttpClient = build(null)
    @Volatile private var boundNetwork: android.net.Network? = null

    /** Routes all speaker traffic over the Wi-Fi network (phones with mobile data may otherwise pick cellular). */
    fun useNetwork(network: android.net.Network?) {
        if (network == boundNetwork) return
        boundNetwork = network
        http = build(network)
    }

    private val xmlType = "text/xml; charset=\"utf-8\"".toMediaType()

    enum class Service(val path: String, val urn: String) {
        AV_TRANSPORT("/MediaRenderer/AVTransport/Control", "urn:schemas-upnp-org:service:AVTransport:1"),
        RENDERING("/MediaRenderer/RenderingControl/Control", "urn:schemas-upnp-org:service:RenderingControl:1"),
        GROUP_RENDERING("/MediaRenderer/GroupRenderingControl/Control", "urn:schemas-upnp-org:service:GroupRenderingControl:1"),
        CONTENT_DIRECTORY("/MediaServer/ContentDirectory/Control", "urn:schemas-upnp-org:service:ContentDirectory:1"),
        ZONE_TOPOLOGY("/ZoneGroupTopology/Control", "urn:schemas-upnp-org:service:ZoneGroupTopology:1"),
    }

    /**
     * Calls [action] and returns the leaf values of the response (already XML-unescaped).
     * Argument order matters for Sonos, hence the List of pairs.
     */
    suspend fun call(
        baseUrl: String,
        service: Service,
        action: String,
        args: List<Pair<String, String>> = emptyList(),
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val body = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
            append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
            append("<u:").append(action).append(" xmlns:u=\"").append(service.urn).append("\">")
            for ((k, v) in args) {
                append('<').append(k).append('>').append(XmlUtil.escape(v)).append("</").append(k).append('>')
            }
            append("</u:").append(action).append("></s:Body></s:Envelope>")
        }
        val req = Request.Builder()
            .url(baseUrl.trimEnd('/') + service.path)
            .header("SOAPACTION", "\"${service.urn}#$action\"")
            .post(body.toRequestBody(xmlType))
            .build()
        try {
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val code = XmlUtil.firstTag(text, "errorCode")
                    throw SonosException("$action failed (HTTP ${resp.code}${code?.let { ", UPnP error $it" } ?: ""})")
                }
                XmlUtil.leafValues(text)
            }
        } catch (e: IOException) {
            throw SonosException("Speaker unreachable: ${e.message}", e)
        }
    }

    suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw SonosException("GET $url -> HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            throw SonosException("Speaker unreachable: ${e.message}", e)
        }
    }
}

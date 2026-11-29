package com.ghanmi.sonostube.sonos

/**
 * Builds Sonos queue items that make the *speaker itself* stream a YouTube Music track
 * through the YouTube Music service the user linked in the official Sonos app
 * (Sonos music service id 284). The phone never touches the audio stream:
 * Sonos fetches it from Google with the user's own authorised YouTube Music account.
 */
class YouTubeMusicOnSonos(private val client: SonosClient) {

    companion object {
        const val SID = 284
        const val SERVICE_TYPE = 72711 // SID * 256 + 7
        private const val DESC = "SA_RINCON${SERVICE_TYPE}_X_#Svc${SERVICE_TYPE}-0-Token"
    }

    data class LinkStatus(val linked: Boolean, val serial: String, val source: String, val flags: String = "8224")

    @Volatile private var cached: Pair<String, LinkStatus>? = null

    /**
     * Detects whether YouTube Music is linked on the household and finds its account serial (sn).
     * 1) /status/accounts on the speaker  2) any YouTube Music item in Sonos Favorites.
     */
    suspend fun linkStatus(p: SonosPlayer, force: Boolean = false): LinkStatus {
        cached?.let { (uuid, s) -> if (!force && uuid == p.uuid) return s }
        val fromAccounts = runCatching {
            val xml = client.accountsXml(p)
            Regex("<Account\\b([^>]*)>", RegexOption.IGNORE_CASE).findAll(xml)
                .map { it.groupValues[1] }
                .firstOrNull { attrs ->
                    Regex("Type=\"$SERVICE_TYPE\"").containsMatchIn(attrs) && !attrs.contains("Deleted=\"1\"")
                }
                ?.let { attrs -> Regex("SerialNum=\"(\\d+)\"").find(attrs)?.groupValues?.get(1) ?: "0" }
        }.getOrNull()
        val status = if (fromAccounts != null) {
            LinkStatus(true, fromAccounts, "speaker accounts")
        } else {
            val fav = runCatching { client.favorites(p) }.getOrDefault(emptyList())
                .firstOrNull { it.uri.contains("sid=$SID") || it.metadata.contains("Svc$SERVICE_TYPE") }
            val sn = fav?.uri?.let { Regex("[?&]sn=(\\d+)").find(it)?.groupValues?.get(1) }
            val flags = fav?.uri?.let { Regex("[?&]flags=(\\d+)").find(it)?.groupValues?.get(1) }
            if (fav != null) LinkStatus(true, sn ?: "0", "favorites", flags ?: "8224")
            else LinkStatus(false, "0", "not found")
        }
        cached = p.uuid to status
        return status
    }

    /** Queue item for a YouTube Music track (YouTube video id). */
    fun trackItem(videoId: String, title: String, artist: String, album: String, serial: String, flags: String = "8224"): Pair<String, String> {
        val encoded = "track%3a$videoId"
        val uri = "x-sonos-http:$encoded?sid=$SID&flags=$flags&sn=$serial"
        val meta = "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" " +
            "xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">" +
            "<item id=\"00032020$encoded\" parentID=\"-1\" restricted=\"true\">" +
            "<dc:title>${XmlUtil.escape(title)}</dc:title>" +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class>" +
            "<dc:creator>${XmlUtil.escape(artist)}</dc:creator>" +
            "<upnp:album>${XmlUtil.escape(album.ifBlank { "YouTube Music" })}</upnp:album>" +
            "<upnp:albumArtURI>${XmlUtil.escape("https://i.ytimg.com/vi/$videoId/hqdefault.jpg")}</upnp:albumArtURI>" +
            "<desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">$DESC</desc>" +
            "</item></DIDL-Lite>"
        return uri to meta
    }
}

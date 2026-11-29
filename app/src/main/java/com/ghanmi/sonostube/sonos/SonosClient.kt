package com.ghanmi.sonostube.sonos

import com.ghanmi.sonostube.sonos.SoapClient.Service
import java.util.concurrent.ConcurrentHashMap

/**
 * Speaks the official Sonos local UPnP/SOAP control interface.
 * All transport/queue commands must be sent to the group coordinator.
 */
class SonosClient(val soap: SoapClient = SoapClient()) {

    private val modelCache = ConcurrentHashMap<String, String>()

    // ---------------------------------------------------------------- topology

    data class DeviceInfo(val uuid: String, val roomName: String, val modelName: String)

    suspend fun deviceInfo(ip: String): DeviceInfo {
        val xml = soap.get("http://$ip:1400/xml/device_description.xml")
        val v = XmlUtil.leafValues(xml)
        val udn = v["UDN"].orEmpty().removePrefix("uuid:")
        val model = v["modelName"] ?: v["displayName"] ?: "Sonos"
        modelCache[udn] = model
        return DeviceInfo(udn, v["roomName"] ?: "Sonos", model)
    }

    /** Reads the whole household topology from any one reachable player. */
    suspend fun topology(anyIp: String): List<SonosGroup> {
        val res = soap.call("http://$anyIp:1400", Service.ZONE_TOPOLOGY, "GetZoneGroupState")
        val state = res["ZoneGroupState"].orEmpty()
        val groups = parseZoneGroups(state)
        // Fill in model names (cached device description lookups).
        return groups.map { g ->
            val members = g.members.map { p ->
                val model = modelCache[p.uuid] ?: runCatching { deviceInfo(p.ip).modelName }.getOrDefault("Sonos")
                p.copy(modelName = model)
            }
            val coord = members.firstOrNull { it.uuid == g.coordinator.uuid } ?: members.first()
            SonosGroup(g.id, coord, members)
        }
    }

    private fun parseZoneGroups(state: String): List<SonosGroup> {
        val parser = android.util.Xml.newPullParser()
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(java.io.StringReader(state))
        val groups = ArrayList<SonosGroup>()
        var groupId = ""; var coordinator = ""
        var members = ArrayList<SonosPlayer>()
        var event = parser.eventType
        while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                when (parser.name) {
                    "ZoneGroup" -> {
                        groupId = parser.getAttributeValue(null, "ID") ?: ""
                        coordinator = parser.getAttributeValue(null, "Coordinator") ?: ""
                        members = ArrayList()
                    }
                    "ZoneGroupMember" -> {
                        val invisible = parser.getAttributeValue(null, "Invisible") == "1"
                        val uuid = parser.getAttributeValue(null, "UUID") ?: ""
                        val location = parser.getAttributeValue(null, "Location") ?: ""
                        val ip = Regex("http://([^:/]+)").find(location)?.groupValues?.get(1) ?: ""
                        val name = parser.getAttributeValue(null, "ZoneName") ?: "Sonos"
                        if (!invisible && ip.isNotEmpty() && uuid.isNotEmpty()) {
                            members += SonosPlayer(uuid, name, "Sonos", ip, groupId, coordinator)
                        }
                    }
                    // Satellites (bonded surrounds/subs) are nested and intentionally ignored.
                }
            } else if (event == org.xmlpull.v1.XmlPullParser.END_TAG && parser.name == "ZoneGroup") {
                if (members.isNotEmpty()) {
                    val coord = members.firstOrNull { it.uuid == coordinator } ?: members.first()
                    val ordered = listOf(coord) + members.filter { it.uuid != coord.uuid }
                    groups += SonosGroup(groupId, coord, ordered)
                }
            }
            event = parser.next()
        }
        return groups.sortedBy { it.coordinator.roomName.lowercase() }
    }

    // ---------------------------------------------------------------- transport

    private fun av(p: SonosPlayer) = p.baseUrl
    private val inst = "InstanceID" to "0"

    suspend fun play(c: SonosPlayer) { soap.call(av(c), Service.AV_TRANSPORT, "Play", listOf(inst, "Speed" to "1")) }
    suspend fun pause(c: SonosPlayer) { soap.call(av(c), Service.AV_TRANSPORT, "Pause", listOf(inst)) }
    suspend fun stop(c: SonosPlayer) { soap.call(av(c), Service.AV_TRANSPORT, "Stop", listOf(inst)) }
    suspend fun next(c: SonosPlayer) { soap.call(av(c), Service.AV_TRANSPORT, "Next", listOf(inst)) }
    suspend fun previous(c: SonosPlayer) { soap.call(av(c), Service.AV_TRANSPORT, "Previous", listOf(inst)) }

    suspend fun seek(c: SonosPlayer, positionMs: Long) {
        soap.call(av(c), Service.AV_TRANSPORT, "Seek",
            listOf(inst, "Unit" to "REL_TIME", "Target" to XmlUtil.formatDuration(positionMs)))
    }

    /** Jumps to queue position [trackNumber] (1-based). */
    suspend fun playQueueTrack(c: SonosPlayer, trackNumber: Int) {
        useQueue(c)
        soap.call(av(c), Service.AV_TRANSPORT, "Seek",
            listOf(inst, "Unit" to "TRACK_NR", "Target" to trackNumber.toString()))
        play(c)
    }

    suspend fun setPlayMode(c: SonosPlayer, mode: PlayMode) {
        soap.call(av(c), Service.AV_TRANSPORT, "SetPlayMode", listOf(inst, "NewPlayMode" to mode.toSonos()))
    }

    suspend fun useQueue(c: SonosPlayer) {
        soap.call(av(c), Service.AV_TRANSPORT, "SetAVTransportURI",
            listOf(inst, "CurrentURI" to "x-rincon-queue:${c.uuid}#0", "CurrentURIMetaData" to ""))
    }

    suspend fun setUri(c: SonosPlayer, uri: String, metadata: String) {
        soap.call(av(c), Service.AV_TRANSPORT, "SetAVTransportURI",
            listOf(inst, "CurrentURI" to uri, "CurrentURIMetaData" to metadata))
    }

    suspend fun clearQueue(c: SonosPlayer) {
        soap.call(av(c), Service.AV_TRANSPORT, "RemoveAllTracksFromQueue", listOf(inst))
    }

    /** Returns the queue position of the first enqueued track. */
    suspend fun addToQueue(c: SonosPlayer, uri: String, metadata: String, asNext: Boolean = false): Int {
        val r = soap.call(av(c), Service.AV_TRANSPORT, "AddURIToQueue", listOf(
            inst,
            "EnqueuedURI" to uri,
            "EnqueuedURIMetaData" to metadata,
            "DesiredFirstTrackNumberEnqueued" to "0",
            "EnqueueAsNext" to if (asNext) "1" else "0",
        ))
        return r["FirstTrackNumberEnqueued"]?.toIntOrNull() ?: 1
    }

    suspend fun removeFromQueue(c: SonosPlayer, trackNumber: Int) {
        soap.call(av(c), Service.AV_TRANSPORT, "RemoveTrackFromQueue",
            listOf(inst, "ObjectID" to "Q:0/$trackNumber", "UpdateID" to "0"))
    }

    suspend fun nowPlaying(c: SonosPlayer, volumeOf: List<SonosPlayer>): NowPlaying {
        val pos = soap.call(av(c), Service.AV_TRANSPORT, "GetPositionInfo", listOf(inst))
        val tr = soap.call(av(c), Service.AV_TRANSPORT, "GetTransportInfo", listOf(inst))
        val settings = runCatching {
            soap.call(av(c), Service.AV_TRANSPORT, "GetTransportSettings", listOf(inst))
        }.getOrDefault(emptyMap())
        val meta = pos["TrackMetaData"].orEmpty()
        val entry = if (meta.startsWith("<")) runCatching { XmlUtil.parseDidl(meta, c.baseUrl).firstOrNull() }.getOrNull() else null
        // Radio streams carry the current song in r:streamContent
        val stream = if (meta.startsWith("<")) runCatching { XmlUtil.leafValues(meta)["streamContent"] }.getOrNull() else null
        val volume = runCatching { groupVolume(c, volumeOf) }.getOrDefault(0)
        val state = when (tr["CurrentTransportState"]) {
            "PLAYING" -> TransportState.PLAYING
            "PAUSED_PLAYBACK" -> TransportState.PAUSED
            "STOPPED" -> TransportState.STOPPED
            "TRANSITIONING" -> TransportState.TRANSITIONING
            else -> TransportState.UNKNOWN
        }
        val uri = pos["TrackURI"].orEmpty()
        val special = when {
            uri.startsWith("x-sonos-htastream:") -> "TV"
            uri.startsWith("x-rincon-stream:") -> "Line-in"
            else -> null
        }
        return NowPlaying(
            title = special ?: entry?.title?.takeIf { it.isNotBlank() } ?: stream.orEmpty(),
            artist = entry?.artist.orEmpty(),
            album = entry?.album.orEmpty(),
            artUrl = entry?.artUrl,
            trackNumber = pos["Track"]?.toIntOrNull() ?: 0,
            positionMs = XmlUtil.parseDuration(pos["RelTime"]),
            durationMs = XmlUtil.parseDuration(pos["TrackDuration"]),
            state = state,
            playMode = PlayMode.fromSonos(settings["PlayMode"] ?: "NORMAL"),
            volume = volume,
            trackUri = pos["TrackURI"].orEmpty(),
        )
    }

    /** Raw transport info for diagnostics. */
    suspend fun rawInfo(c: SonosPlayer): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        runCatching { soap.call(av(c), Service.AV_TRANSPORT, "GetPositionInfo", listOf(inst)) }
            .onSuccess { m -> m.forEach { (k, v) -> out["Pos.$k"] = v } }.onFailure { out["Pos.error"] = it.message ?: "" }
        runCatching { soap.call(av(c), Service.AV_TRANSPORT, "GetMediaInfo", listOf(inst)) }
            .onSuccess { m -> m.forEach { (k, v) -> out["Media.$k"] = v } }.onFailure { out["Media.error"] = it.message ?: "" }
        runCatching { soap.call(av(c), Service.AV_TRANSPORT, "GetTransportInfo", listOf(inst)) }
            .onSuccess { m -> m.forEach { (k, v) -> out["Transport.$k"] = v } }
        return out
    }

    // ---------------------------------------------------------------- volume

    suspend fun volume(p: SonosPlayer): Int {
        val r = soap.call(p.baseUrl, Service.RENDERING, "GetVolume", listOf(inst, "Channel" to "Master"))
        return r["CurrentVolume"]?.toIntOrNull() ?: 0
    }

    suspend fun setVolume(p: SonosPlayer, v: Int) {
        soap.call(p.baseUrl, Service.RENDERING, "SetVolume",
            listOf(inst, "Channel" to "Master", "DesiredVolume" to v.coerceIn(0, 100).toString()))
    }

    /** Group volume for multi-room groups, room volume otherwise. */
    suspend fun groupVolume(c: SonosPlayer, members: List<SonosPlayer>): Int {
        if (members.size <= 1) return volume(c)
        soap.call(c.baseUrl, Service.GROUP_RENDERING, "SnapshotGroupVolume", listOf(inst))
        val r = soap.call(c.baseUrl, Service.GROUP_RENDERING, "GetGroupVolume", listOf(inst))
        return r["CurrentVolume"]?.toIntOrNull() ?: 0
    }

    suspend fun setGroupVolume(c: SonosPlayer, members: List<SonosPlayer>, v: Int) {
        if (members.size <= 1) return setVolume(c, v)
        soap.call(c.baseUrl, Service.GROUP_RENDERING, "SnapshotGroupVolume", listOf(inst))
        soap.call(c.baseUrl, Service.GROUP_RENDERING, "SetGroupVolume",
            listOf(inst, "DesiredVolume" to v.coerceIn(0, 100).toString()))
    }

    // ---------------------------------------------------------------- grouping

    /** Adds [player] to the group led by [coordinator]. */
    suspend fun join(player: SonosPlayer, coordinator: SonosPlayer) {
        soap.call(player.baseUrl, Service.AV_TRANSPORT, "SetAVTransportURI",
            listOf(inst, "CurrentURI" to "x-rincon:${coordinator.uuid}", "CurrentURIMetaData" to ""))
    }

    /** Removes [player] from its group. */
    suspend fun leave(player: SonosPlayer) {
        soap.call(player.baseUrl, Service.AV_TRANSPORT, "BecomeCoordinatorOfStandaloneGroup", listOf(inst))
    }

    // ---------------------------------------------------------------- content

    suspend fun browse(p: SonosPlayer, objectId: String, count: Int = 200): List<MediaEntry> {
        val r = soap.call(p.baseUrl, Service.CONTENT_DIRECTORY, "Browse", listOf(
            "ObjectID" to objectId,
            "BrowseFlag" to "BrowseDirectChildren",
            "Filter" to "*",
            "StartingIndex" to "0",
            "RequestedCount" to count.toString(),
            "SortCriteria" to "",
        ))
        return XmlUtil.parseDidl(r["Result"].orEmpty(), p.baseUrl)
    }

    suspend fun favorites(p: SonosPlayer) = browse(p, "FV:2")
    suspend fun sonosPlaylists(p: SonosPlayer) = browse(p, "SQ:")
    suspend fun queue(p: SonosPlayer) = browse(p, "Q:0", 500)

    /** Plays a Sonos favorite (radio/stream, track, album or playlist). */
    suspend fun playFavorite(c: SonosPlayer, fav: MediaEntry) {
        val itemId = Regex("<item id=\"([^\"]+)\"").find(fav.metadata)?.groupValues?.get(1)
        val sid = Regex("SA_RINCON(\\d+)_").find(fav.metadata)?.groupValues?.get(1)?.toIntOrNull()?.div(256)
        val uri = fav.uri.ifBlank {
            if (itemId == null) throw SonosException("This favorite can only be started from the Sonos app")
            "x-rincon-cpcontainer:$itemId" + (sid?.let { "?sid=$it" } ?: "")
        }
        val queueFirst = uri.startsWith("x-rincon-cpcontainer:") || uri.startsWith("x-sonos-spotify:") ||
            uri.startsWith("file:") || uri.startsWith("x-file-cifs:") ||
            (uri.startsWith("x-sonos-http:") && !fav.upnpClass.contains("audioBroadcast"))
        val direct: suspend () -> Unit = { setUri(c, uri, fav.metadata); play(c) }
        val queued: suspend () -> Unit = { replaceQueueAndPlay(c, listOf(uri to fav.metadata)) }
        try {
            if (queueFirst) queued() else direct()
        } catch (e: SonosException) {
            // Radio stations (Sonos Radio, TuneIn…) must be set directly; containers must be queued.
            if (queueFirst) direct() else queued()
        }
    }

    suspend fun playSonosPlaylist(c: SonosPlayer, pl: MediaEntry) {
        val meta = didlContainer(pl.id, pl.title)
        replaceQueueAndPlay(c, listOf(pl.uri to meta))
    }

    /**
     * Replaces the queue with [items] and starts playback as soon as the first one is in,
     * then appends the rest.
     */
    suspend fun replaceQueueAndPlay(c: SonosPlayer, items: List<Pair<String, String>>, startIndex: Int = 0) {
        if (items.isEmpty()) return
        clearQueue(c)
        val first = items[startIndex.coerceIn(0, items.lastIndex)]
        addToQueue(c, first.first, first.second)
        useQueue(c)
        play(c)
        val rest = items.filterIndexed { i, _ -> i != startIndex }
        // Items before the start index go after it, preserving the listening order from the start.
        for ((uri, meta) in rest.drop(startIndex) + rest.take(startIndex)) {
            runCatching { addToQueue(c, uri, meta) }
        }
    }

    private fun didlContainer(id: String, title: String) =
        "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" " +
            "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">" +
            "<item id=\"${XmlUtil.escape(id)}\" parentID=\"SQ:\" restricted=\"true\"><dc:title>${XmlUtil.escape(title)}</dc:title>" +
            "<upnp:class>object.container.playlistContainer</upnp:class>" +
            "<desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">RINCON_AssociatedZPUDN</desc></item></DIDL-Lite>"

    // ---------------------------------------------------------------- accounts

    /** Raw /status/accounts document (may be restricted on recent firmware). */
    suspend fun accountsXml(p: SonosPlayer): String = soap.get("${p.baseUrl}/status/accounts")
}

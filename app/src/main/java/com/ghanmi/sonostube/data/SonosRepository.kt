package com.ghanmi.sonostube.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.ghanmi.sonostube.sonos.MediaEntry
import com.ghanmi.sonostube.sonos.NowPlaying
import com.ghanmi.sonostube.sonos.PlayMode
import com.ghanmi.sonostube.sonos.RepeatMode
import com.ghanmi.sonostube.sonos.SonosClient
import com.ghanmi.sonostube.sonos.SonosGroup
import com.ghanmi.sonostube.sonos.SonosPlayer
import com.ghanmi.sonostube.sonos.SonosException
import com.ghanmi.sonostube.sonos.YouTubeMusicOnSonos
import com.ghanmi.sonostube.sonos.SsdpDiscovery
import com.ghanmi.sonostube.youtube.YtItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class DiscoveryState { IDLE, SEARCHING, FOUND, NONE_FOUND, NO_WIFI }

/**
 * Single source of truth for the Sonos household: discovery, selected group,
 * live now-playing state (polled), queue and commands.
 */
class SonosRepository(
    private val context: Context,
    private val prefs: AppPrefs,
) {
    val client = SonosClient()
    val ytm = YouTubeMusicOnSonos(client)
    private val ssdp = SsdpDiscovery(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commandLock = Mutex()

    private val _groups = MutableStateFlow<List<SonosGroup>>(emptyList())
    val groups: StateFlow<List<SonosGroup>> = _groups.asStateFlow()

    private val _selectedUuid = MutableStateFlow(prefs.lastSpeakerUuid)
    val selectedUuid: StateFlow<String?> = _selectedUuid.asStateFlow()

    private val _discovery = MutableStateFlow(DiscoveryState.IDLE)
    val discovery: StateFlow<DiscoveryState> = _discovery.asStateFlow()

    private val _nowPlaying = MutableStateFlow(NowPlaying())
    val nowPlaying: StateFlow<NowPlaying> = _nowPlaying.asStateFlow()

    private val _queue = MutableStateFlow<List<MediaEntry>>(emptyList())
    val queue: StateFlow<List<MediaEntry>> = _queue.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _ytmLinked = MutableStateFlow<Boolean?>(null)
    val ytmLinked: StateFlow<Boolean?> = _ytmLinked.asStateFlow()

    private val _diagnostics = MutableStateFlow("")
    val diagnostics: StateFlow<String> = _diagnostics.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var pollJob: Job? = null
    private var pollers = 0
    private var lastQueueTrack = -1

    init {
        watchNetwork()
    }

    /** The group that contains the selected player (commands go to its coordinator). */
    fun selectedGroup(): SonosGroup? {
        val uuid = _selectedUuid.value ?: return null
        return _groups.value.firstOrNull { g -> g.members.any { it.uuid == uuid } }
    }

    private val errorLog = ArrayDeque<String>()
    private fun emit(msg: String) {
        _messages.tryEmit(msg)
        synchronized(errorLog) { errorLog.addLast(msg); while (errorLog.size > 10) errorLog.removeFirst() }
    }

    /** Plain-text report of what the speakers actually return, for troubleshooting. */
    suspend fun diagnosticsReport(): String = buildString {
        appendLine("SonosTube ${com.ghanmi.sonostube.BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE}")
        appendLine("YTM template: ${prefs.ytmTemplate} · sn: ${prefs.ytmSerial} · desc: ${prefs.ytmDesc}")
        for (g in _groups.value) {
            val c = g.coordinator
            appendLine("\n== ${g.name} (${c.modelName} ${c.ip}) ==")
            runCatching { client.rawInfo(c) }.getOrDefault(emptyMap()).forEach { (k, v) ->
                appendLine("$k: ${v.take(900)}")
            }
        }
        val c = selectedGroup()?.coordinator ?: _groups.value.firstOrNull()?.coordinator
        if (c != null) {
            appendLine("\n== Favorites ==")
            runCatching { client.favorites(c) }.onSuccess { favs ->
                favs.forEach { f -> appendLine("- ${f.title} | class=${f.upnpClass}\n  uri=${f.uri}\n  md=${f.metadata.take(700)}") }
            }.onFailure { appendLine("error: ${it.message}") }
            appendLine("\n== Accounts ==")
            appendLine(runCatching { client.accountsXml(c).take(1500) }.getOrElse { "error: ${it.message}" })
        }
        appendLine("\n== Recent messages ==")
        synchronized(errorLog) { errorLog.forEach { appendLine("- $it") } }
        appendLine("\n== Discovery ==\n${_diagnostics.value}")
    }

    // ------------------------------------------------------------ discovery

    fun refresh() = scope.launch { discover() }

    suspend fun discover(extraIp: String? = null) {
        val wifi = ssdp.wifi()
        if (wifi == null) {
            _discovery.value = DiscoveryState.NO_WIFI
            _connected.value = false
            _diagnostics.value = "Phone is not on Wi-Fi"
            return
        }
        client.soap.useNetwork(wifi.network)
        _discovery.value = DiscoveryState.SEARCHING
        val ips = LinkedHashSet<String>()
        extraIp?.let { ips += it }
        prefs.lastSpeakerIp?.let { ips += it }
        // Re-use players we already know (fast path, also when multicast is filtered)
        _groups.value.flatMap { it.members }.forEach { ips += it.ip }
        var topo = tryTopology(ips)
        var log = ""
        if (topo.isNullOrEmpty()) {
            val found = runCatching { ssdp.discover() }.getOrDefault(emptySet())
            log = ssdp.lastLog
            topo = tryTopology(found)
            if (topo.isNullOrEmpty() && found.isNotEmpty()) log += " Port 1400 open on ${found.joinToString()} but no Sonos reply."
        }
        if (topo.isNullOrEmpty()) {
            _groups.value = emptyList()
            _connected.value = false
            _discovery.value = DiscoveryState.NONE_FOUND
            _diagnostics.value = log.ifBlank { "Phone ${wifi.address.hostAddress}/${wifi.prefix}" }
            return
        }
        _diagnostics.value = log
        _groups.value = topo
        scanAllRoomsForYtm()
        _discovery.value = DiscoveryState.FOUND
        val all = topo.flatMap { it.members }
        val sel = _selectedUuid.value
        if (sel == null || all.none { it.uuid == sel }) {
            select(all.first())
        } else {
            all.firstOrNull { it.uuid == sel }?.let { prefs.lastSpeakerIp = it.ip }
            _connected.value = true
            checkYtmLink()
        }
    }

    private suspend fun tryTopology(ips: Collection<String>): List<SonosGroup>? {
        for (ip in ips) {
            val t = runCatching { client.topology(ip) }.getOrNull()
            if (!t.isNullOrEmpty()) return t
        }
        return null
    }

    /** Manual fallback: the user types the speaker IP (Sonos app → Settings → System → About My System). */
    fun connectByIp(ip: String) = scope.launch {
        discover(ip.trim())
        if (_groups.value.isEmpty()) emit("No Sonos speaker answered at ${ip.trim()}")
    }

    private suspend fun reloadTopology() {
        val any = selectedGroup()?.coordinator?.ip ?: _groups.value.firstOrNull()?.coordinator?.ip ?: return
        runCatching { client.topology(any) }.onSuccess { if (it.isNotEmpty()) _groups.value = it }
    }

    fun select(player: SonosPlayer) {
        _selectedUuid.value = player.uuid
        prefs.lastSpeakerUuid = player.uuid
        prefs.lastSpeakerIp = player.ip
        _connected.value = true
        lastQueueTrack = -1
        scope.launch { checkYtmLink(force = true); pollOnce() }
    }

    private suspend fun checkYtmLink(force: Boolean = false) {
        val c = selectedGroup()?.coordinator ?: return
        _ytmLinked.value = runCatching { ytm.linkStatus(c, force).linked }.getOrNull()
    }

    private fun watchNetwork() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch { delay(1500); discover() }
            }
            override fun onLost(network: Network) {
                _connected.value = false
                _discovery.value = DiscoveryState.NO_WIFI
                emit("Wi-Fi disconnected — Sonos control paused")
            }
        })
    }

    // ------------------------------------------------------------ polling

    /** Call from screens/services that need live state; balanced by [stopPolling]. */
    @Synchronized
    fun startPolling() {
        pollers++
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            var failures = 0
            while (isActive) {
                val ok = pollOnce()
                failures = if (ok) 0 else failures + 1
                if (failures == 3) {
                    _connected.value = false
                    emit("Speaker not responding — reconnecting…")
                    discover()
                }
                delay(if (failures > 3) 5000 else 1000)
            }
        }
    }

    @Synchronized
    fun stopPolling() {
        pollers = (pollers - 1).coerceAtLeast(0)
        if (pollers == 0) { pollJob?.cancel(); pollJob = null }
    }

    private suspend fun pollOnce(): Boolean {
        val g = selectedGroup() ?: return false
        return try {
            val np = client.nowPlaying(g.coordinator, g.members)
            _nowPlaying.value = np
            learnYtm(np.trackUri)
            _connected.value = true
            if (np.trackNumber != lastQueueTrack) {
                lastQueueTrack = np.trackNumber
                refreshQueue()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private val _ytmTemplate = MutableStateFlow(prefs.ytmTemplate)
    val ytmTemplate: StateFlow<String?> = _ytmTemplate.asStateFlow()

    /** Captures the real YouTube Music URI format from a song started in the Sonos app. */
    private fun learnYtm(uri: String) {
        if (!uri.contains("sid=${YouTubeMusicOnSonos.SID}")) return
        val tpl = ytm.templateFrom(uri) ?: return
        if (tpl != prefs.ytmTemplate) {
            prefs.ytmTemplate = tpl
            prefs.ytmSerial = null
            _ytmTemplate.value = tpl
            _ytmLinked.value = true
            emit("Learned your Sonos YouTube Music format — search playback is ready")
        }
    }

    /**
     * Learns from a YouTube Music *song* saved as a Sonos Favorite: its URI and the account token (desc)
     * are exactly what this household's speakers accept.
     */
    suspend fun learnFromFavorites(favs: List<com.ghanmi.sonostube.sonos.MediaEntry>) {
        for (fav in favs) {
            val isYtm = fav.uri.contains("sid=${YouTubeMusicOnSonos.SID}") || fav.metadata.contains("${YouTubeMusicOnSonos.SERVICE_TYPE}")
            if (!isYtm || fav.uri.startsWith("x-rincon-cpcontainer")) continue
            val tpl = ytm.templateFrom(fav.uri) ?: continue
            // The 11-char id the favorite uses, so we can swap it everywhere in its metadata too.
            val id = Regex("(%3a|:)([A-Za-z0-9_-]{11})(?=[.?%&]|$)").findAll(fav.uri).lastOrNull()?.groupValues?.get(2) ?: continue
            val desc = Regex("<desc[^>]*>([^<]+)</desc>").find(fav.metadata)?.groupValues?.get(1)
            val mdTpl = fav.metadata.takeIf { it.isNotBlank() }?.replace(id, "{ID}")
            if (tpl != prefs.ytmTemplate || mdTpl != prefs.ytmMetaTemplate) {
                prefs.ytmTemplate = tpl
                prefs.ytmDesc = desc
                prefs.ytmMetaTemplate = mdTpl
                _ytmTemplate.value = tpl
                _ytmLinked.value = true
                emit("Learned your Sonos YouTube Music format from “${fav.title}”")
            }
            return
        }
    }

    /** Metadata for [t] built from the learned favorite (title/artist swapped), or null. */
    private fun learnedMeta(t: YtItem): String? {
        val tpl = prefs.ytmMetaTemplate ?: return null
        fun esc(x: String) = com.ghanmi.sonostube.sonos.XmlUtil.escape(x)
        return tpl.replace("{ID}", t.id)
            .replace(Regex("<dc:title>[^<]*</dc:title>"), "<dc:title>${esc(t.title)}</dc:title>")
            .replace(Regex("<dc:creator>[^<]*</dc:creator>"), "<dc:creator>${esc(t.subtitle)}</dc:creator>")
            .replace(Regex("<upnp:albumArtURI>[^<]*</upnp:albumArtURI>"), "<upnp:albumArtURI>${esc("https://i.ytimg.com/vi/${t.id}/hqdefault.jpg")}</upnp:albumArtURI>")
    }

    /** Checks every room (not only the selected one) for a YouTube Music track to learn from. */
    fun scanAllRoomsForYtm() = scope.launch {
        groups.value.firstOrNull()?.coordinator?.let { c ->
            runCatching { learnFromFavorites(client.favorites(c)) }
        }
        for (g in _groups.value) {
            runCatching { client.nowPlaying(g.coordinator, listOf(g.coordinator)) }
                .onSuccess { learnYtm(it.trackUri) }
        }
    }

    suspend fun refreshQueue() {
        val g = selectedGroup() ?: return
        runCatching { client.queue(g.coordinator) }.onSuccess { _queue.value = it }
    }

    // ------------------------------------------------------------ commands

    private fun command(label: String, block: suspend (SonosGroup) -> Unit) = scope.launch {
        val g = selectedGroup()
        if (g == null) { emit("Select a Sonos speaker first"); return@launch }
        commandLock.withLock {
            try {
                block(g)
                pollOnce()
            } catch (e: Exception) {
                emit("$label: ${e.message}")
            }
        }
    }

    fun playPause() = command("Play/Pause") { g ->
        if (_nowPlaying.value.isPlaying) pauseOrStop(g)
        else try {
            client.play(g.coordinator)
        } catch (e: Exception) {
            if (e.message?.contains("701") == true) emit("Nothing to play on ${g.name} — pick a song or favorite first")
            else throw e
        }
    }
    fun play() = command("Play") { client.play(it.coordinator) }
    fun pause() = command("Pause") { pauseOrStop(it) }

    private suspend fun pauseOrStop(g: SonosGroup) {
        if (_nowPlaying.value.isLiveInput) {
            emit("TV / line-in audio can't be paused. Pick something to play instead.")
            return
        }
        try {
            client.pause(g.coordinator)
        } catch (e: Exception) {
            client.stop(g.coordinator) // some sources (radio) only support Stop
        }
    }
    fun next() = command("Next") { client.next(it.coordinator) }
    fun previous() = command("Previous") { client.previous(it.coordinator) }
    fun seek(ms: Long) = command("Seek") { client.seek(it.coordinator, ms) }

    fun setVolume(v: Int) {
        _nowPlaying.value = _nowPlaying.value.copy(volume = v)
        command("Volume") { client.setGroupVolume(it.coordinator, it.members, v) }
    }

    fun adjustVolume(delta: Int) = setVolume((_nowPlaying.value.volume + delta).coerceIn(0, 100))

    fun setPlayerVolume(p: SonosPlayer, v: Int) = scope.launch {
        runCatching { client.setVolume(p, v) }.onFailure { emit("Volume: ${it.message}") }
    }

    suspend fun playerVolume(p: SonosPlayer): Int = runCatching { client.volume(p) }.getOrDefault(0)

    fun toggleShuffle() = command("Shuffle") { g ->
        val m = _nowPlaying.value.playMode
        client.setPlayMode(g.coordinator, m.copy(shuffle = !m.shuffle))
    }

    fun cycleRepeat() = command("Repeat") { g ->
        val m = _nowPlaying.value.playMode
        val r = when (m.repeat) { RepeatMode.OFF -> RepeatMode.ALL; RepeatMode.ALL -> RepeatMode.ONE; RepeatMode.ONE -> RepeatMode.OFF }
        client.setPlayMode(g.coordinator, PlayMode(m.shuffle, r))
    }

    fun playQueueIndex(index: Int) = command("Queue") { client.playQueueTrack(it.coordinator, index + 1) }

    fun removeFromQueue(index: Int) = command("Queue") {
        client.removeFromQueue(it.coordinator, index + 1); refreshQueue()
    }

    fun clearQueue() = command("Queue") { client.clearQueue(it.coordinator); refreshQueue() }

    // ------------------------------------------------------------ YouTube Music on Sonos

    /**
     * Adds a YouTube Music track, finding the Sonos account serial (sn) that works for this household.
     * New Sonos firmware no longer publishes it locally, so we try the known one first, then probe.
     */
    @Volatile private var directPlay = false

    private suspend fun addYtm(c: SonosPlayer, t: YtItem, asNext: Boolean): Boolean {
        runCatching { learnFromFavorites(client.favorites(c)) }
        val tpl = prefs.ytmTemplate
        if (tpl != null) {
            val (uri, built) = ytm.trackItem(t.id, t.title, t.subtitle, "", "", template = tpl, desc = prefs.ytmDesc)
            val meta = learnedMeta(t) ?: built
            try {
                client.addToQueue(c, uri, meta, asNext)
            } catch (e: Exception) {
                // Same way Sonos starts a favorite: set it as the current source (single track).
                if (asNext) throw e
                client.setUri(c, uri, meta)
                client.play(c)
                directPlay = true
            }
            return true
        }
        val link = ytm.linkStatus(c)
        val known = listOfNotNull(prefs.ytmSerial, link.serial.takeIf { link.linked })
        val candidates = (known + (0..15).map { it.toString() }).distinct()
        var lastError: Exception? = null
        for (sn in candidates) {
            val (uri, meta) = ytm.trackItem(t.id, t.title, t.subtitle, "", sn, link.flags)
            try {
                client.addToQueue(c, uri, meta, asNext)
                if (prefs.ytmSerial != sn) prefs.ytmSerial = sn
                _ytmLinked.value = true
                return true
            } catch (e: Exception) {
                lastError = e
                if (prefs.ytmSerial == sn) prefs.ytmSerial = null
            }
        }
        throw SonosException(
            "Sonos refused the track (${lastError?.message}). One-time setup: in the official Sonos app open any " +
                "YouTube Music SONG, tap ••• → Add to Sonos Favorites, then try again here."
        )
    }

    /** Replace the queue with [tracks] and start at [start]. Sonos streams via its linked YTM account. */
    fun playYouTube(tracks: List<YtItem>, start: Int = 0) = command("YouTube Music") { g ->
        if (tracks.isEmpty()) return@command
        val c = g.coordinator
        val begin = start.coerceIn(0, tracks.lastIndex)
        directPlay = false
        client.clearQueue(c)
        addYtm(c, tracks[begin], false)
        if (directPlay) {
            emit("Playing on ${g.name} (this Sonos only accepts one YouTube Music track at a time)")
            return@command
        }
        client.useQueue(c)
        client.play(c)
        lastQueueTrack = -1
        for (t in tracks.drop(begin + 1) + tracks.take(begin)) runCatching { addYtm(c, t, false) }
        refreshQueue()
    }

    fun enqueueYouTube(tracks: List<YtItem>, asNext: Boolean) = command("Add to queue") { g ->
        var added = 0
        for (t in tracks) {
            if (added == 0) { addYtm(g.coordinator, t, asNext); added++ }
            else if (runCatching { addYtm(g.coordinator, t, asNext) }.isSuccess) added++
        }
        refreshQueue()
        emit(if (added == 1) "Added to queue" else "Added $added tracks")
    }

    // ------------------------------------------------------------ Sonos library

    suspend fun favorites(): List<MediaEntry> {
        val c = selectedGroup()?.coordinator ?: return emptyList()
        return client.favorites(c).also { runCatching { learnFromFavorites(it) } }
    }

    suspend fun sonosPlaylists(): List<MediaEntry> {
        val c = selectedGroup()?.coordinator ?: return emptyList()
        return client.sonosPlaylists(c)
    }

    fun playFavorite(e: MediaEntry) = command("Favorite") { client.playFavorite(it.coordinator, e); refreshQueue() }
    fun playSonosPlaylist(e: MediaEntry) = command("Playlist") { client.playSonosPlaylist(it.coordinator, e); refreshQueue() }

    // ------------------------------------------------------------ grouping

    fun join(player: SonosPlayer, coordinator: SonosPlayer) = scope.launch {
        runCatching { client.join(player, coordinator) }
            .onFailure { emit("Group: ${it.message}") }
        delay(800); reloadTopology()
    }

    fun ungroup(player: SonosPlayer) = scope.launch {
        runCatching { client.leave(player) }
            .onFailure { emit("Ungroup: ${it.message}") }
        delay(800); reloadTopology()
    }
}

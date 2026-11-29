package com.ghanmi.sonostube.sonos

/** One physical Sonos player (a "zone"/room) found on the LAN. */
data class SonosPlayer(
    val uuid: String,            // RINCON_xxxxxxxxxxxx01400
    val roomName: String,
    val modelName: String,
    val ip: String,
    val groupId: String,
    val coordinatorUuid: String,
    val reachable: Boolean = true,
) {
    val baseUrl: String get() = "http://$ip:1400"
    val isCoordinator: Boolean get() = uuid == coordinatorUuid
}

/** A Sonos group: one coordinator that owns the queue/transport + zero or more members. */
data class SonosGroup(
    val id: String,
    val coordinator: SonosPlayer,
    val members: List<SonosPlayer>,
) {
    val name: String
        get() = if (members.size <= 1) coordinator.roomName
        else coordinator.roomName + " + " + (members.size - 1)
}

enum class TransportState { PLAYING, PAUSED, STOPPED, TRANSITIONING, UNKNOWN }

enum class RepeatMode { OFF, ALL, ONE }

data class PlayMode(val shuffle: Boolean, val repeat: RepeatMode) {
    fun toSonos(): String = when {
        !shuffle && repeat == RepeatMode.OFF -> "NORMAL"
        !shuffle && repeat == RepeatMode.ALL -> "REPEAT_ALL"
        !shuffle && repeat == RepeatMode.ONE -> "REPEAT_ONE"
        shuffle && repeat == RepeatMode.OFF -> "SHUFFLE_NOREPEAT"
        shuffle && repeat == RepeatMode.ALL -> "SHUFFLE"
        else -> "SHUFFLE_REPEAT_ONE"
    }

    companion object {
        fun fromSonos(s: String): PlayMode = when (s.uppercase()) {
            "REPEAT_ALL" -> PlayMode(false, RepeatMode.ALL)
            "REPEAT_ONE" -> PlayMode(false, RepeatMode.ONE)
            "SHUFFLE_NOREPEAT" -> PlayMode(true, RepeatMode.OFF)
            "SHUFFLE" -> PlayMode(true, RepeatMode.ALL)
            "SHUFFLE_REPEAT_ONE" -> PlayMode(true, RepeatMode.ONE)
            else -> PlayMode(false, RepeatMode.OFF)
        }
    }
}

/** Generic DIDL-Lite entry returned by ContentDirectory (favorites, playlists, queue) or built by us. */
data class MediaEntry(
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val artUrl: String? = null,
    val uri: String = "",
    /** DIDL-Lite metadata to send with the URI (unescaped XML). */
    val metadata: String = "",
    val isContainer: Boolean = false,
    val upnpClass: String = "",
)

/** Snapshot of what the group coordinator is doing right now. */
data class NowPlaying(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artUrl: String? = null,
    val trackNumber: Int = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val state: TransportState = TransportState.UNKNOWN,
    val playMode: PlayMode = PlayMode(false, RepeatMode.OFF),
    val volume: Int = 0,
    val muted: Boolean = false,
    val trackUri: String = "",
) {
    val isPlaying: Boolean get() = state == TransportState.PLAYING || state == TransportState.TRANSITIONING
    val isYouTubeMusic: Boolean get() = trackUri.contains("sid=284")
    /** TV (HDMI/optical) or line-in audio: Sonos can't pause these, only stop/switch source. */
    val isLiveInput: Boolean get() = trackUri.startsWith("x-sonos-htastream:") || trackUri.startsWith("x-rincon-stream:")
}

class SonosException(message: String, cause: Throwable? = null) : Exception(message, cause)

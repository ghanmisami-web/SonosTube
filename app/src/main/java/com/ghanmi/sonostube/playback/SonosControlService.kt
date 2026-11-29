package com.ghanmi.sonostube.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.ghanmi.sonostube.MainActivity
import com.ghanmi.sonostube.R
import com.ghanmi.sonostube.SonosTubeApp
import com.ghanmi.sonostube.sonos.NowPlaying
import com.ghanmi.sonostube.sonos.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps a MediaSession for the remote Sonos group: notification controls, lock-screen controls,
 * Bluetooth/headset media buttons, and hardware volume keys mapped to the Sonos volume
 * (remote playback). Audio itself is played by the Sonos speaker, never by the phone.
 */
class SonosControlService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var session: MediaSession
    private lateinit var volumeProvider: VolumeProvider
    private val repo get() = SonosTubeApp.instance.sonos
    private var artUrl: String? = null
    private var art: Bitmap? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        volumeProvider = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, repo.nowPlaying.value.volume) {
            override fun onSetVolumeTo(volume: Int) {
                repo.setVolume(volume); currentVolume = volume
            }
            override fun onAdjustVolume(direction: Int) {
                val v = (repo.nowPlaying.value.volume + direction * 2).coerceIn(0, 100)
                repo.setVolume(v); currentVolume = v
            }
        }
        session = MediaSession(this, "SonosTube").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = repo.play().let { }
                override fun onPause() = repo.pause().let { }
                override fun onSkipToNext() = repo.next().let { }
                override fun onSkipToPrevious() = repo.previous().let { }
                override fun onSeekTo(pos: Long) = repo.seek(pos).let { }
                override fun onStop() = repo.pause().let { }
            })
            setPlaybackToRemote(volumeProvider)
            setSessionActivity(contentIntent())
            isActive = true
        }
        repo.startPolling()
        scope.launch { repo.nowPlaying.collectLatest { update(it) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> repo.playPause()
            ACTION_NEXT -> repo.next()
            ACTION_PREV -> repo.previous()
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
        }
        if (!foreground) goForeground(buildNotification(repo.nowPlaying.value))
        return START_STICKY
    }

    private fun goForeground(n: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIF_ID, n)
            }
            foreground = true
        } catch (e: Exception) {
            // Background start restrictions: fall back to a normal notification.
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
        }
    }

    private suspend fun update(np: NowPlaying) {
        if (np.artUrl != artUrl) {
            artUrl = np.artUrl
            art = np.artUrl?.let { loadArt(it) }
        }
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, np.title.ifBlank { "Sonos" })
                .putString(MediaMetadata.METADATA_KEY_ARTIST, np.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, np.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, np.durationMs)
                .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                .build()
        )
        val state = when {
            np.isPlaying -> PlaybackState.STATE_PLAYING
            np.title.isNotBlank() -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP
                )
                .setState(state, np.positionMs, if (np.isPlaying) 1f else 0f, SystemClock.elapsedRealtime())
                .build()
        )
        volumeProvider.currentVolume = np.volume
        val n = buildNotification(np)
        // Like Spotify: keep the controls (notification + lock screen) alive while something is loaded,
        // playing or paused, even when the app is closed. Sonos keeps playing on its own regardless.
        if (!foreground) goForeground(n)
        else getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    private suspend fun loadArt(url: String): Bitmap? = try {
        val req = ImageRequest.Builder(this).data(url).size(512).allowHardware(false).build()
        val result = imageLoader.execute(req)
        ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
    } catch (e: Exception) {
        null
    }

    private fun buildNotification(np: NowPlaying): Notification {
        val group = repo.selectedGroup()?.name ?: "Sonos"
        val playIcon = if (np.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val repeatHint = if (np.playMode.repeat != RepeatMode.OFF) " · repeat" else ""
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(np.title.ifBlank { "Nothing playing" })
            .setContentText(listOf(np.artist, "on $group$repeatHint").filter { it.isNotBlank() }.joinToString(" — "))
            .setLargeIcon(art)
            .setContentIntent(contentIntent())
            .setDeleteIntent(actionIntent(ACTION_STOP))
            .setOnlyAlertOnce(true)
            .setOngoing(np.isPlaying)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_previous), "Previous", actionIntent(ACTION_PREV)).build())
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, playIcon), "Play/Pause", actionIntent(ACTION_PLAY_PAUSE)).build())
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_next), "Next", actionIntent(ACTION_NEXT)).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun actionIntent(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(), Intent(this, SonosControlService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
    }

    /** Swiping the app away from Recents must not stop the controls. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        repo.stopPolling()
        session.isActive = false
        session.release()
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "sonos_playback"
        private const val NOTIF_ID = 42
        const val ACTION_PLAY_PAUSE = "com.ghanmi.sonostube.PLAY_PAUSE"
        const val ACTION_NEXT = "com.ghanmi.sonostube.NEXT"
        const val ACTION_PREV = "com.ghanmi.sonostube.PREV"
        const val ACTION_STOP = "com.ghanmi.sonostube.STOP"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, SonosControlService::class.java))
            } catch (e: Exception) {
                // Not allowed from background; will start next time the app is in foreground.
            }
        }
    }
}

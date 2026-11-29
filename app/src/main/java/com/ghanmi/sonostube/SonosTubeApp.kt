package com.ghanmi.sonostube

import android.app.Application
import com.ghanmi.sonostube.data.AppPrefs
import com.ghanmi.sonostube.data.SecureStore
import com.ghanmi.sonostube.data.SonosRepository
import com.ghanmi.sonostube.youtube.YouTubeApi

/** Manual dependency container (no DI framework needed for an app this size). */
class SonosTubeApp : Application() {
    lateinit var prefs: AppPrefs
        private set
    lateinit var secure: SecureStore
        private set
    lateinit var sonos: SonosRepository
        private set
    lateinit var youtube: YouTubeApi
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        secure = SecureStore(this)
        sonos = SonosRepository(this, prefs)
        youtube = YouTubeApi { secure.get(KEY_YT_API) }
    }

    companion object {
        const val KEY_YT_API = "youtube_api_key"
        lateinit var instance: SonosTubeApp
            private set
    }
}

package com.ghanmi.sonostube.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghanmi.sonostube.SonosTubeApp
import com.ghanmi.sonostube.sonos.MediaEntry
import com.ghanmi.sonostube.youtube.ResultKind
import com.ghanmi.sonostube.youtube.YtItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

data class LoadState<T>(val loading: Boolean = false, val data: T? = null, val error: String? = null)

data class YtCollection(val kind: ResultKind, val id: String, val title: String, val thumb: String?)

class MainViewModel : ViewModel() {
    private val app = SonosTubeApp.instance
    val sonos = app.sonos
    private val yt = app.youtube

    // ---- API key / account
    private val _hasApiKey = MutableStateFlow(!app.secure.get(SonosTubeApp.KEY_YT_API).isNullOrBlank())
    val hasApiKey: StateFlow<Boolean> = _hasApiKey.asStateFlow()

    fun saveApiKey(key: String) {
        app.secure.put(SonosTubeApp.KEY_YT_API, key.trim())
        _hasApiKey.value = key.isNotBlank()
        loadHome(force = true)
    }

    /** Logout: forget the API key, selected speaker and search history. */
    fun logout() {
        app.secure.clearAll()
        app.prefs.recentSearches = emptyList()
        _hasApiKey.value = false
        _trending.value = LoadState()
        _recent.value = emptyList()
    }

    // ---- Home
    private val _trending = MutableStateFlow(LoadState<List<YtItem>>())
    val trending: StateFlow<LoadState<List<YtItem>>> = _trending.asStateFlow()

    private val _favorites = MutableStateFlow(LoadState<List<MediaEntry>>())
    val favorites: StateFlow<LoadState<List<MediaEntry>>> = _favorites.asStateFlow()

    private val _playlists = MutableStateFlow(LoadState<List<MediaEntry>>())
    val playlists: StateFlow<LoadState<List<MediaEntry>>> = _playlists.asStateFlow()

    fun loadHome(force: Boolean = false) {
        if (!_hasApiKey.value) return
        if (!force && _trending.value.data != null) return
        viewModelScope.launch {
            _trending.value = LoadState(loading = true)
            _trending.value = try {
                val region = Locale.getDefault().country.ifBlank { "US" }
                LoadState(data = yt.trendingMusic(region))
            } catch (e: Exception) {
                LoadState(error = e.message)
            }
        }
    }

    fun loadLibrary() {
        viewModelScope.launch {
            _favorites.value = LoadState(loading = true, data = _favorites.value.data)
            _favorites.value = try { LoadState(data = sonos.favorites()) } catch (e: Exception) { LoadState(error = e.message) }
            _playlists.value = try { LoadState(data = sonos.sonosPlaylists()) } catch (e: Exception) { LoadState(error = e.message) }
        }
    }

    // ---- Search
    val query = MutableStateFlow("")
    val kind = MutableStateFlow(ResultKind.SONG)
    private val _results = MutableStateFlow(LoadState<List<YtItem>>())
    val results: StateFlow<LoadState<List<YtItem>>> = _results.asStateFlow()
    private val _recent = MutableStateFlow(app.prefs.recentSearches)
    val recent: StateFlow<List<String>> = _recent.asStateFlow()
    private var searchJob: Job? = null

    fun onQueryChange(q: String) {
        query.value = q
        searchJob?.cancel()
        if (q.isBlank()) { _results.value = LoadState(); return }
        searchJob = viewModelScope.launch {
            delay(450) // debounce: saves API quota
            runSearch()
        }
    }

    fun setKind(k: ResultKind) {
        kind.value = k
        if (query.value.isNotBlank()) { searchJob?.cancel(); searchJob = viewModelScope.launch { runSearch() } }
    }

    fun submit() {
        val q = query.value.trim()
        if (q.isBlank()) return
        val list = (listOf(q) + _recent.value.filter { it != q }).take(10)
        _recent.value = list; app.prefs.recentSearches = list
        searchJob?.cancel(); searchJob = viewModelScope.launch { runSearch() }
    }

    private suspend fun runSearch() {
        _results.value = LoadState(loading = true, data = _results.value.data)
        _results.value = try {
            LoadState(data = yt.search(query.value.trim(), kind.value))
        } catch (e: Exception) {
            LoadState(error = e.message)
        }
    }

    // ---- Collections (playlist / artist)
    private val _collection = MutableStateFlow<YtCollection?>(null)
    val collection: StateFlow<YtCollection?> = _collection.asStateFlow()
    private val _collectionTracks = MutableStateFlow(LoadState<List<YtItem>>())
    val collectionTracks: StateFlow<LoadState<List<YtItem>>> = _collectionTracks.asStateFlow()

    fun openCollection(item: YtItem) {
        val c = YtCollection(item.kind, item.id, item.title, item.thumbnail)
        _collection.value = c
        viewModelScope.launch {
            _collectionTracks.value = LoadState(loading = true)
            _collectionTracks.value = try {
                LoadState(data = if (c.kind == ResultKind.PLAYLIST) yt.playlistTracks(c.id) else yt.artistTracks(c.id))
            } catch (e: Exception) {
                LoadState(error = e.message)
            }
        }
    }

    // ---- Playback hand-off
    // Sonos only plays YouTube Music items whose (opaque) IDs come from Google's Sonos service, which only the
    // official Sonos app can obtain. So search results are handed to the Sonos app; once saved as a Sonos
    // Favorite they appear in SonosTube's Library and play from here.
    private val _handoff = MutableStateFlow<String?>(null)
    val handoff: StateFlow<String?> = _handoff.asStateFlow()

    fun playSong(item: YtItem, @Suppress("UNUSED_PARAMETER") context: List<YtItem> = emptyList()) {
        _handoff.value = listOf(item.title, item.subtitle).filter { it.isNotBlank() && it != "Artist" }.joinToString(" ")
    }
    fun handoffCollection(title: String) { _handoff.value = title }
    fun dismissHandoff() { _handoff.value = null }

    fun playNext(item: YtItem) = playSong(item)
    fun addToQueue(item: YtItem) = playSong(item)
}

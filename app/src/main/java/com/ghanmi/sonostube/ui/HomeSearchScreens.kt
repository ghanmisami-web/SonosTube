package com.ghanmi.sonostube.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ghanmi.sonostube.data.DiscoveryState
import com.ghanmi.sonostube.youtube.ResultKind
import com.ghanmi.sonostube.youtube.YtItem

@Composable
fun HomeScreen(vm: MainViewModel, onOpenSpeakers: () -> Unit, onOpenLibrary: () -> Unit) {
    val hasKey by vm.hasApiKey.collectAsState()
    val trending by vm.trending.collectAsState()
    val favorites by vm.favorites.collectAsState()
    val discovery by vm.sonos.discovery.collectAsState()
    val linked by vm.sonos.ytmLinked.collectAsState()
    val groups by vm.sonos.groups.collectAsState()
    val selected by vm.sonos.selectedUuid.collectAsState()
    val group = groups.firstOrNull { g -> g.members.any { it.uuid == selected } }

    LaunchedEffect(hasKey) { vm.loadHome() }
    LaunchedEffect(group?.coordinator?.uuid) { if (group != null) vm.loadLibrary() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Text("SonosTube", style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 4.dp))
            Text("YouTube Music, played by your Sonos", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(12.dp))
        }
        item {
            when {
                discovery == DiscoveryState.NO_WIFI -> InfoCard(Icons.Rounded.WifiOff, "Not on Wi-Fi",
                    "Connect your phone to the same Wi-Fi network as your Sonos speakers.")
                group == null && discovery == DiscoveryState.SEARCHING -> InfoCard(Icons.Rounded.Speaker,
                    "Looking for Sonos speakers…", "Searching your local network.")
                group == null -> InfoCard(Icons.Rounded.Speaker, "No speaker selected",
                    "No Sonos speaker found yet. Make sure it is powered on and on this Wi-Fi.") {
                    FilledTonalButton(onClick = onOpenSpeakers) { Text("Open speakers") }
                }
                else -> InfoCard(Icons.Rounded.Speaker, "Playing to ${group.name}",
                    group.members.joinToString(" · ") { "${it.roomName} (${it.modelName})" }) {
                    FilledTonalButton(onClick = onOpenSpeakers) { Text("Change speaker") }
                }
            }
        }
        if (group != null && linked == false) {
            item {
                InfoCard(Icons.Rounded.LinkOff, "Link YouTube Music in the Sonos app",
                    "Sonos streams YouTube Music with the account you add in the official Sonos app: " +
                        "Settings → Services & Voice → Add a service → YouTube Music. " +
                        "Tip: save one YouTube Music song as a Sonos Favorite so this app can detect the account.")
            }
        } else if (group != null && linked == true) {
            item { InfoCard(Icons.Rounded.Link, "YouTube Music linked", "Your Sonos household has a YouTube Music account. Search and play away.") }
        }
        if (!hasKey) {
            item {
                InfoCard(Icons.Rounded.Key, "Enable search", "Add a free YouTube Data API key (Library → Settings) to search the YouTube Music catalog.") {
                    FilledTonalButton(onClick = onOpenLibrary) { Text("Add key") }
                }
            }
        }
        val favs = favorites.data.orEmpty()
        if (favs.isNotEmpty()) {
            item { SectionTitle("Sonos Favorites") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(favs) { f ->
                        Column(Modifier.width(132.dp).clickable { vm.sonos.playFavorite(f) }) {
                            Artwork(f.artUrl, 132.dp, shape = RoundedCornerShape(12.dp))
                            Spacer(Modifier.height(6.dp))
                            Text(f.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        if (hasKey) {
            item { SectionTitle("Trending music") }
            when {
                trending.loading -> item { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() } }
                trending.error != null -> item { CenterMessage(trending.error!!) }
                else -> {
                    val list = trending.data.orEmpty()
                    itemsIndexed(list) { _, t ->
                        MediaRow(t.title, t.subtitle, t.thumbnail, onClick = { vm.playSong(t, list) },
                            actions = songActions(vm, t))
                    }
                }
            }
        }
    }
}

fun songActions(vm: MainViewModel, t: YtItem) = listOf(
    RowAction("Play now") { vm.sonos.playYouTube(listOf(t)) },
    RowAction("Play next") { vm.playNext(t) },
    RowAction("Add to queue") { vm.addToQueue(t) },
)

@Composable
fun SearchScreen(vm: MainViewModel, onOpenCollection: () -> Unit) {
    val q by vm.query.collectAsState()
    val kind by vm.kind.collectAsState()
    val res by vm.results.collectAsState()
    val recent by vm.recent.collectAsState()
    val hasKey by vm.hasApiKey.collectAsState()

    Column(Modifier.fillMaxSize()) {
        Text("Search", style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 12.dp))
        OutlinedTextField(
            value = q, onValueChange = vm::onQueryChange,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("Songs, albums, artists, playlists") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (q.isNotEmpty()) IconButton(onClick = { vm.onQueryChange("") }) { Icon(Icons.Rounded.Clear, "Clear") } },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.submit() }),
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(ResultKind.SONG to "Songs", ResultKind.PLAYLIST to "Albums & playlists", ResultKind.ARTIST to "Artists").forEach { (k, label) ->
                FilterChip(selected = kind == k, onClick = { vm.setKind(k) }, label = { Text(label) })
            }
        }
        if (!hasKey) {
            InfoCard(Icons.Rounded.Key, "API key needed", "Add your YouTube Data API key in Library → Settings to enable search.")
            return@Column
        }
        LazyColumn(Modifier.weight(1f)) {
            if (q.isBlank()) {
                if (recent.isNotEmpty()) item { SectionTitle("Recent searches") }
                items(recent) { r ->
                    Row(Modifier.fillMaxWidth().clickable { vm.onQueryChange(r); vm.submit() }.padding(16.dp, 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(16.dp)); Text(r)
                    }
                }
            } else {
                if (res.loading) item { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() } }
                res.error?.let { e -> item { CenterMessage(e) } }
                val list = res.data.orEmpty()
                if (!res.loading && res.error == null && list.isEmpty()) item { CenterMessage("No results") }
                items(list, key = { it.kind.name + it.id }) { item ->
                    when (item.kind) {
                        ResultKind.SONG -> MediaRow(item.title, item.subtitle, item.thumbnail,
                            onClick = { vm.playSong(item, list) }, actions = songActions(vm, item))
                        ResultKind.PLAYLIST -> MediaRow(item.title, "Playlist · ${item.subtitle}", item.thumbnail,
                            onClick = { vm.openCollection(item); onOpenCollection() })
                        ResultKind.ARTIST -> MediaRow(item.title, "Artist", item.thumbnail, circleArt = true,
                            onClick = { vm.openCollection(item); onOpenCollection() })
                    }
                }
            }
        }
    }
}

@Composable
fun CollectionScreen(vm: MainViewModel) {
    val c by vm.collection.collectAsState()
    val tracks by vm.collectionTracks.collectAsState()
    val col = c ?: return
    val list = tracks.data.orEmpty()
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Artwork(col.thumb, 200.dp, shape = if (col.kind == ResultKind.ARTIST) androidx.compose.foundation.shape.CircleShape else RoundedCornerShape(16.dp))
                Spacer(Modifier.height(16.dp))
                Text(col.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { if (list.isNotEmpty()) vm.sonos.playYouTube(list) }, enabled = list.isNotEmpty()) {
                        Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Play all")
                    }
                    FilledTonalButton(onClick = { vm.sonos.enqueueYouTube(list, asNext = false) }, enabled = list.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, null); Spacer(Modifier.width(6.dp)); Text("Add to queue")
                    }
                }
            }
        }
        if (tracks.loading) item { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() } }
        tracks.error?.let { e -> item { CenterMessage(e) } }
        itemsIndexed(list) { i, t ->
            MediaRow(t.title, t.subtitle, t.thumbnail, onClick = { vm.sonos.playYouTube(list, i) }, actions = songActions(vm, t))
        }
    }
}

package com.ghanmi.sonostube.ui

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ghanmi.sonostube.data.DiscoveryState
import kotlinx.coroutines.launch
import com.ghanmi.sonostube.sonos.SonosGroup
import com.ghanmi.sonostube.sonos.SonosPlayer

@Composable
fun LibraryScreen(vm: MainViewModel) {
    val favorites by vm.favorites.collectAsState()
    val playlists by vm.playlists.collectAsState()
    val hasKey by vm.hasApiKey.collectAsState()
    var keyDialog by remember { mutableStateOf(false) }
    var logoutDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.loadLibrary() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Library", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { vm.loadLibrary() }) { Icon(Icons.Rounded.Refresh, "Refresh") }
            }
            Text("Your Sonos Favorites and playlists, including YouTube Music items saved in the Sonos app.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp))
        }
        item { SectionTitle("Sonos Favorites") }
        if (favorites.loading && favorites.data == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() } }
        favorites.error?.let { item { CenterMessage(it) } }
        val favs = favorites.data.orEmpty()
        if (!favorites.loading && favs.isEmpty() && favorites.error == null) item { CenterMessage("No favorites on this household yet") }
        items(favs) { f ->
            MediaRow(f.title, f.artist.ifBlank { serviceLabel(f.uri) }, f.artUrl, onClick = { vm.sonos.playFavorite(f) })
        }
        item { SectionTitle("Sonos Playlists") }
        val pls = playlists.data.orEmpty()
        if (pls.isEmpty()) item { CenterMessage("No Sonos playlists") }
        items(pls) { p -> MediaRow(p.title, "Sonos playlist", p.artUrl, onClick = { vm.sonos.playSonosPlaylist(p) }) }

        item { SectionTitle("Settings & account") }
        item {
            InfoCard(Icons.Rounded.Key, "YouTube Data API key",
                if (hasKey) "Saved securely (encrypted with Android Keystore)." else "Needed for catalog search. Free from Google Cloud Console → YouTube Data API v3 → Credentials.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { keyDialog = true }) { Text(if (hasKey) "Replace key" else "Add key") }
                    if (hasKey) OutlinedButton(onClick = { logoutDialog = true }) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, null); Spacer(Modifier.width(6.dp)); Text("Log out")
                    }
                }
            }
        }
        item {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val pm = ctx.getSystemService(android.os.PowerManager::class.java)
            val exempt = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
            InfoCard(Icons.Rounded.Info, "Background controls",
                if (exempt) "Unrestricted — notification and lock-screen controls keep working when the app is closed."
                else "Allow SonosTube to run in the background so the notification and lock-screen controls stay available after you close the app. " +
                    "On Xiaomi also enable Autostart (Settings → Apps → SonosTube → Autostart).") {
                if (!exempt) FilledTonalButton(onClick = {
                    runCatching {
                        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:" + ctx.packageName)))
                    }
                }) { Text("Allow background") }
            }
        }
        item {
            InfoCard(Icons.Rounded.Info, "How playback works",
                "Your Sonos speaker streams each song directly from YouTube Music using the account linked in the official Sonos app " +
                    "(this app never sees your Google password, and no audio passes through your phone). This app searches the catalog, " +
                    "builds the Sonos queue and controls playback. A YouTube Music Premium account is required by Sonos for on-demand playback.")
        }
    }

    if (keyDialog) {
        var key by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { keyDialog = false },
            title = { Text("YouTube Data API key") },
            text = {
                OutlinedTextField(key, { key = it }, singleLine = true, label = { Text("API key") },
                    visualTransformation = PasswordVisualTransformation())
            },
            confirmButton = { TextButton(onClick = { vm.saveApiKey(key); keyDialog = false }, enabled = key.length > 20) { Text("Save") } },
            dismissButton = { TextButton(onClick = { keyDialog = false }) { Text("Cancel") } },
        )
    }
    if (logoutDialog) {
        AlertDialog(
            onDismissRequest = { logoutDialog = false },
            title = { Text("Log out?") },
            text = { Text("Removes the stored API key and search history from this phone. Your Sonos YouTube Music link is managed in the Sonos app.") },
            confirmButton = { TextButton(onClick = { vm.logout(); logoutDialog = false }) { Text("Log out") } },
            dismissButton = { TextButton(onClick = { logoutDialog = false }) { Text("Cancel") } },
        )
    }
}

private fun serviceLabel(uri: String): String = when {
    uri.contains("sid=284") -> "YouTube Music"
    uri.contains("sid=9") || uri.contains("spotify") -> "Spotify"
    uri.contains("sid=254") || uri.contains("tunein") -> "TuneIn radio"
    uri.startsWith("x-sonosapi-stream") || uri.startsWith("x-rincon-mp3radio") -> "Radio"
    else -> "Sonos favorite"
}

@Composable
fun SpeakersScreen(vm: MainViewModel) {
    val groups by vm.sonos.groups.collectAsState()
    val selected by vm.sonos.selectedUuid.collectAsState()
    val discovery by vm.sonos.discovery.collectAsState()
    val diagnostics by vm.sonos.diagnostics.collectAsState()
    var groupFor by remember { mutableStateOf<SonosGroup?>(null) }
    var ipDialog by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Speakers", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                if (discovery == DiscoveryState.SEARCHING) CircularProgressIndicator(Modifier.size(24.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                IconButton(onClick = { vm.sonos.refresh() }) { Icon(Icons.Rounded.Refresh, "Rescan") }
            }
            Text(
                when (discovery) {
                    DiscoveryState.NO_WIFI -> "Not connected to Wi-Fi."
                    DiscoveryState.NONE_FOUND -> "No Sonos speakers found on this network. Check they're on the same Wi-Fi (not a guest network) and tap rescan."
                    DiscoveryState.SEARCHING -> "Searching the local network…"
                    else -> "${groups.sumOf { it.members.size }} speakers in ${groups.size} groups"
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (discovery == DiscoveryState.NONE_FOUND || groups.isEmpty()) {
                if (diagnostics.isNotBlank()) {
                    Text(diagnostics, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                InfoCard(Icons.Rounded.Speaker, "Connect by IP address",
                    "Find the speaker's IP in the Sonos app: Settings → System → About my system (\"IP address\"), then enter it here.") {
                    FilledTonalButton(onClick = { ipDialog = true }) { Text("Enter IP address") }
                }
            }
        }
        items(groups, key = { it.id }) { g ->
            GroupCard(vm, g, selected, onGroup = { groupFor = g })
        }
        item {
            val np by vm.sonos.nowPlaying.collectAsState()
            val tpl by vm.sonos.ytmTemplate.collectAsState()
            Text(
                "YouTube Music format: " + (tpl ?: "not learned yet — play any YouTube Music song from the Sonos app") +
                    "\nCurrent source: " + np.trackUri.ifBlank { "—" },
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            FilledTonalButton(
                onClick = {
                    scope.launch {
                        val text = vm.sonos.diagnosticsReport()
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, text)
                        }
                        ctx.startActivity(android.content.Intent.createChooser(send, "Share diagnostics"))
                    }
                },
                modifier = Modifier.padding(horizontal = 16.dp),
            ) { Text("Share diagnostics") }
        }
    }

    if (ipDialog) {
        var ip by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { ipDialog = false },
            title = { Text("Speaker IP address") },
            text = {
                OutlinedTextField(ip, { ip = it }, singleLine = true, label = { Text("e.g. 192.168.1.42") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri))
            },
            confirmButton = {
                TextButton(onClick = { vm.sonos.connectByIp(ip); ipDialog = false },
                    enabled = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(ip.trim())) { Text("Connect") }
            },
            dismissButton = { TextButton(onClick = { ipDialog = false }) { Text("Cancel") } },
        )
    }

    groupFor?.let { g ->
        val others = groups.flatMap { it.members }.filter { p -> g.members.none { it.uuid == p.uuid } }
        AlertDialog(
            onDismissRequest = { groupFor = null },
            title = { Text("Add rooms to ${g.coordinator.roomName}") },
            text = {
                Column {
                    if (others.isEmpty()) Text("All rooms are already in this group.")
                    others.forEach { p ->
                        TextButton(onClick = { vm.sonos.join(p, g.coordinator); groupFor = null }) {
                            Text("${p.roomName} (${p.modelName})")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { groupFor = null }) { Text("Done") } },
        )
    }
}

@Composable
private fun GroupCard(vm: MainViewModel, g: SonosGroup, selected: String?, onGroup: () -> Unit) {
    val isSelected = g.members.any { it.uuid == selected }
    Surface(
        onClick = { vm.sonos.select(g.coordinator) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (g.members.size > 1) Icons.Rounded.SpeakerGroup else Icons.Rounded.Speaker, null)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(g.name, style = MaterialTheme.typography.titleMedium)
                    Text(if (isSelected) "Selected · connected" else "Available — tap to select",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (isSelected) Icon(Icons.Rounded.CheckCircle, "Selected", tint = MaterialTheme.colorScheme.primary)
            }
            g.members.forEach { p -> MemberRow(vm, p, canLeave = g.members.size > 1) }
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = onGroup) { Text("Group rooms…") }
        }
    }
}

@Composable
private fun MemberRow(vm: MainViewModel, p: SonosPlayer, canLeave: Boolean) {
    var volume by remember(p.uuid) { mutableFloatStateOf(-1f) }
    LaunchedEffect(p.uuid) { volume = vm.sonos.playerVolume(p).toFloat() }
    Column(Modifier.padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.roomName, style = MaterialTheme.typography.bodyLarge)
                Text("${p.modelName} · ${p.ip}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (canLeave) TextButton(onClick = { vm.sonos.ungroup(p) }) { Text("Ungroup") }
        }
        if (volume >= 0f) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(18.dp))
                Slider(value = volume, onValueChange = { volume = it },
                    onValueChangeFinished = { vm.sonos.setPlayerVolume(p, volume.toInt()) },
                    valueRange = 0f..100f, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

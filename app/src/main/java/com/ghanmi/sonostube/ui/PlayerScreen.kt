package com.ghanmi.sonostube.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import com.ghanmi.sonostube.sonos.RepeatMode

@Composable
fun PlayerScreen(vm: MainViewModel, onOpenSpeakers: () -> Unit) {
    val np by vm.sonos.nowPlaying.collectAsState()
    val queue by vm.sonos.queue.collectAsState()
    val groups by vm.sonos.groups.collectAsState()
    val selected by vm.sonos.selectedUuid.collectAsState()
    val connected by vm.sonos.connected.collectAsState()
    val group = groups.firstOrNull { g -> g.members.any { it.uuid == selected } }

    var seeking by remember { mutableStateOf<Float?>(null) }
    var volDrag by remember { mutableStateOf<Float?>(null) }
    val artScale by animateFloatAsState(if (np.isPlaying) 1f else 0.9f, label = "art")

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val artSize = (maxWidth - 48.dp).coerceAtMost(420.dp)
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(12.dp))
                    AssistChip(
                        onClick = onOpenSpeakers,
                        label = { Text(if (connected) (group?.name ?: "Choose speaker") else "Reconnecting…") },
                        leadingIcon = { Icon(Icons.Rounded.Speaker, null, Modifier.size(18.dp)) },
                    )
                    Spacer(Modifier.height(16.dp))
                    Artwork(np.artUrl, artSize, Modifier.scale(artScale), RoundedCornerShape(20.dp))
                    Spacer(Modifier.height(24.dp))
                    Text(np.title.ifBlank { "Nothing playing" }, style = MaterialTheme.typography.headlineSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                    Text(listOf(np.artist, np.album).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(12.dp))

                    val dur = np.durationMs.coerceAtLeast(1L).toFloat()
                    Slider(
                        value = seeking ?: np.positionMs.toFloat().coerceAtMost(dur),
                        onValueChange = { seeking = it },
                        onValueChangeFinished = { seeking?.let { vm.sonos.seek(it.toLong()) }; seeking = null },
                        valueRange = 0f..dur,
                        enabled = np.durationMs > 0,
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(fmt((seeking ?: np.positionMs.toFloat()).toLong()), style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.weight(1f))
                        Text(fmt(np.durationMs), style = MaterialTheme.typography.labelSmall)
                    }
                    Spacer(Modifier.height(8.dp))

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        val on = MaterialTheme.colorScheme.primary
                        val off = MaterialTheme.colorScheme.onSurfaceVariant
                        IconButton(onClick = { vm.sonos.toggleShuffle() }) {
                            Icon(Icons.Rounded.Shuffle, "Shuffle", tint = if (np.playMode.shuffle) on else off)
                        }
                        IconButton(onClick = { vm.sonos.previous() }, Modifier.size(56.dp)) {
                            Icon(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(36.dp))
                        }
                        FilledIconButton(
                            onClick = { vm.sonos.playPause() }, modifier = Modifier.size(76.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = Color.White),
                        ) {
                            AnimatedContent(np.isPlaying, label = "play") { playing ->
                                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", Modifier.size(40.dp))
                            }
                        }
                        IconButton(onClick = { vm.sonos.next() }, Modifier.size(56.dp)) {
                            Icon(Icons.Rounded.SkipNext, "Next", Modifier.size(36.dp))
                        }
                        IconButton(onClick = { vm.sonos.cycleRepeat() }) {
                            Icon(if (np.playMode.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Repeat",
                                tint = if (np.playMode.repeat != RepeatMode.OFF) on else off)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(
                            value = volDrag ?: np.volume.toFloat(),
                            onValueChange = { volDrag = it },
                            onValueChangeFinished = { volDrag?.let { vm.sonos.setVolume(it.toInt()) }; volDrag = null },
                            valueRange = 0f..100f,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("Tip: your phone's volume buttons control the Sonos volume.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            SectionTitle("Queue · ${queue.size}") {
                if (queue.isNotEmpty()) TextButton(onClick = { vm.sonos.clearQueue() }) { Text("Clear") }
            }
        }
        if (queue.isEmpty()) item { CenterMessage("The queue is empty. Search for something to play.") }
        itemsIndexed(queue) { i, e ->
            MediaRow(
                e.title, e.artist, e.artUrl,
                onClick = { vm.sonos.playQueueIndex(i) },
                highlighted = i + 1 == np.trackNumber,
                actions = listOf(
                    RowAction("Play") { vm.sonos.playQueueIndex(i) },
                    RowAction("Remove from queue") { vm.sonos.removeFromQueue(i) },
                ),
            )
        }
        item { Spacer(Modifier.width(1.dp).height(24.dp)) }
    }
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

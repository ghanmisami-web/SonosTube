package com.ghanmi.sonostube.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

fun openSonosApp(ctx: android.content.Context, query: String) {
    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Song", query))
    val pm = ctx.packageManager
    val intent = listOf("com.sonos.acr2", "com.sonos.acr").firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) }
        ?: android.content.Intent(android.content.Intent.ACTION_VIEW,
            android.net.Uri.parse("https://play.google.com/store/apps/details?id=com.sonos.acr2"))
    runCatching { ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("home", "Home", Icons.Rounded.Home),
    Tab("search", "Search", Icons.Rounded.Search),
    Tab("library", "Library", Icons.Rounded.LibraryMusic),
    Tab("speakers", "Speakers", Icons.Rounded.Speaker),
)

private fun NavHostController.goTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
fun AppRoot(vm: MainViewModel = viewModel()) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val np by vm.sonos.nowPlaying.collectAsState()
    val groups by vm.sonos.groups.collectAsState()
    val selected by vm.sonos.selectedUuid.collectAsState()
    val groupName = groups.firstOrNull { g -> g.members.any { it.uuid == selected } }?.name
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) { vm.sonos.messages.collect { snackbar.showSnackbar(it) } }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { vm.loadLibrary() }
    }
    val handoff by vm.handoff.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    handoff?.let { query ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.dismissHandoff() },
            title = { Text("Save it in the Sonos app") },
            text = {
                Text("Sonos only plays YouTube Music items picked inside the official Sonos app. " +
                    "Tap Open Sonos, paste in Sonos Search (the name is copied), then tap ♥ Add to Sonos Favorites. " +
                    "Come back here: it appears in Home and Library and plays from SonosTube.\n\n“$query”")
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    vm.dismissHandoff()
                    openSonosApp(ctx, query)
                }) { Text("Open Sonos") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { vm.dismissHandoff() }) { Text("Cancel") } },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (route != "player") {
                Column {
                    if (np.title.isNotBlank() || groupName != null) {
                        MiniPlayer(np, groupName,
                            onOpen = { nav.navigate("player") },
                            onPlayPause = { vm.sonos.playPause() },
                            onNext = { vm.sonos.next() })
                    }
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        tabs.forEach { t ->
                            NavigationBarItem(
                                selected = route == t.route,
                                onClick = { nav.goTab(t.route) },
                                icon = { Icon(t.icon, t.label) },
                                label = { Text(t.label) },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = "home", modifier = Modifier.fillMaxSize().padding(padding)) {
            composable("home") { HomeScreen(vm, onOpenSpeakers = { nav.goTab("speakers") }, onOpenLibrary = { nav.goTab("library") }) }
            composable("search") { SearchScreen(vm, onOpenCollection = { nav.navigate("collection") }) }
            composable("library") { LibraryScreen(vm) }
            composable("speakers") { SpeakersScreen(vm) }
            composable("collection") { CollectionScreen(vm) }
            composable(
                "player",
                enterTransition = { slideInVertically { it } + fadeIn() },
                exitTransition = { slideOutVertically { it } + fadeOut() },
            ) { PlayerScreen(vm, onOpenSpeakers = { nav.navigate("speakers") }) }
        }
    }
}

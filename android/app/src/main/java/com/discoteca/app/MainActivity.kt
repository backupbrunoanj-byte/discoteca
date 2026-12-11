package com.discoteca.app

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.security.MessageDigest

/** Mesmo cálculo do servidor: sha1("artist:" + nome em minúsculas), primeiros 8 bytes em hex. */
fun artistIdFor(name: String): String =
    MessageDigest.getInstance("SHA-1").digest(("artist:" + name.lowercase()).toByteArray())
        .take(8).joinToString("") { "%02x".format(it) }

class MainActivity : ComponentActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller = mutableStateOf<MediaController?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Green,
                    onPrimary = Color.Black,
                    secondaryContainer = Color(0xFF2A2A2A),
                    background = Color(0xFF121212),
                    surface = Color(0xFF121212),
                ),
            ) {
                App(controller.value)
            }
        }
    }

    // A tela se conecta ao serviço de reprodução só enquanto está visível.
    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener(
            { controller.value = runCatching { future.get() }.getOrNull() },
            ContextCompat.getMainExecutor(this),
        )
    }

    override fun onStop() {
        controller.value = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }
}

// ---------------- navegação ----------------

sealed interface Route {
    // abas
    data object Albums : Route
    data object Artists : Route
    data object Search : Route

    // telas empilhadas
    data class AlbumR(val album: Album) : Route
    data class AlbumById(val id: String) : Route
    data class ArtistR(val id: String) : Route
    data object Now : Route
    data object Queue : Route
    data object Settings : Route
}

private data class Tab(val route: Route, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Route.Albums, "Álbuns", Ic.Disc),
    Tab(Route.Artists, "Artistas", Ic.Person),
    Tab(Route.Search, "Buscar", Ic.Search),
)

@Composable
private fun App(controller: MediaController?) {
    val ctx = LocalContext.current
    var server by remember { mutableStateOf(Prefs.server(ctx)) }
    var token by remember { mutableStateOf(Prefs.token(ctx)) }
    val api = remember(server, token) { if (server.isBlank()) null else Api(server, token) }

    var tab by remember { mutableStateOf<Route>(Route.Albums) }
    val stack = remember { mutableStateListOf<Route>().apply { if (server.isBlank()) add(Route.Settings) } }
    val top = stack.lastOrNull() ?: tab
    fun push(r: Route) = stack.add(r)
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }

    // Dados das abas ficam aqui para não recarregar ao voltar de outra tela.
    var albums by remember(api) { mutableStateOf<List<Album>?>(null) }
    var albumsError by remember(api) { mutableStateOf<String?>(null) }
    var albumsReload by remember { mutableIntStateOf(0) }
    var artists by remember(api) { mutableStateOf<List<Artist>?>(null) }
    var artistsError by remember(api) { mutableStateOf<String?>(null) }
    var artistsReload by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    val albumsGrid = rememberLazyGridState()

    LaunchedEffect(api, albumsReload) {
        if (api == null) return@LaunchedEffect
        albumsError = null
        try { albums = api.albums() } catch (e: Exception) { albumsError = e.message ?: e.toString() }
    }
    LaunchedEffect(api, artistsReload, tab) {
        if (api == null || tab != Route.Artists || (artists != null && artistsReload == 0)) return@LaunchedEffect
        artistsError = null
        try { artists = api.artists() } catch (e: Exception) { artistsError = e.message ?: e.toString() }
    }

    val ui = rememberPlayerUi(controller)
    BackHandler(enabled = stack.isNotEmpty() && !(top == Route.Settings && api == null)) { pop() }

    val fullScreen = top == Route.Now || top == Route.Queue || (top == Route.Settings && api == null)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!fullScreen) {
                Column {
                    if (ui.hasItem) MiniPlayer(ui, controller) { push(Route.Now) }
                    NavigationBar(containerColor = Color.Black) {
                        tabs.forEach { t ->
                            NavigationBarItem(
                                selected = stack.isEmpty() && tab == t.route,
                                onClick = { tab = t.route; stack.clear() },
                                icon = { Icon(t.icon, contentDescription = null) },
                                label = { Text(t.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = Color.White,
                                    selectedTextColor = Color.White,
                                    indicatorColor = Color(0xFF2A2A2A),
                                    unselectedIconColor = Muted,
                                    unselectedTextColor = Muted,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (api == null || top == Route.Settings) {
                SettingsScreen(server, token, canGoBack = api != null, onBack = { pop() }) { srv, tok ->
                    Prefs.save(ctx, srv, tok)
                    server = srv
                    token = tok
                    stack.clear()
                }
                return@Box
            }
            when (val r = top) {
                Route.Albums -> AlbumsScreen(
                    api, albums, albumsError, albumsGrid,
                    onReload = { albumsReload++ },
                    onOpen = { push(Route.AlbumR(it)) },
                    onSettings = { push(Route.Settings) },
                )

                Route.Artists -> ArtistsScreen(api, artists, artistsError, onReload = { artistsReload++ }) { push(Route.ArtistR(it.id)) }

                Route.Search -> SearchScreen(
                    api, searchQuery, { searchQuery = it }, controller, ui,
                    onAlbum = { push(Route.AlbumR(it)) },
                    onArtist = { push(Route.ArtistR(it.id)) },
                    onAlbumId = { push(Route.AlbumById(it)) },
                )

                is Route.AlbumR -> AlbumScreen(api, r.album, controller, ui, onBack = { pop() }) { name ->
                    push(Route.ArtistR(artistIdFor(name)))
                }

                is Route.AlbumById -> {
                    val a = albums?.firstOrNull { it.id == r.id }
                    if (a != null) {
                        AlbumScreen(api, a, controller, ui, onBack = { pop() }) { name -> push(Route.ArtistR(artistIdFor(name))) }
                    } else {
                        Loading()
                    }
                }

                is Route.ArtistR -> ArtistScreen(api, r.id, controller, onBack = { pop() }) { push(Route.AlbumR(it)) }

                Route.Now -> NowPlayingScreen(ui, controller, onClose = { pop() }, onQueue = { push(Route.Queue) })

                Route.Queue -> QueueScreen(ui, controller, onBack = { pop() })

                Route.Settings -> Unit
            }
        }
    }
}

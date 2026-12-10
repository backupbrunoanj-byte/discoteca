package com.discoteca.app

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Green = Color(0xFF1DB954)
private val Muted = Color(0xFF9A9A9A)
private val Card = Color(0xFF2A2A2A)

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

// ---------------- estado ----------------

private sealed interface Screen {
    data object Albums : Screen
    data class AlbumDetail(val album: Album) : Screen
    data object Settings : Screen
}

private class PlayerUi {
    var title by mutableStateOf<String?>(null)
    var artist by mutableStateOf("")
    var artwork by mutableStateOf<Uri?>(null)
    var isPlaying by mutableStateOf(false)
    var hasNext by mutableStateOf(false)
    var currentId by mutableStateOf<String?>(null)
}

@Composable
private fun rememberPlayerUi(c: MediaController?): PlayerUi {
    val ui = remember { PlayerUi() }
    DisposableEffect(c) {
        if (c == null) return@DisposableEffect onDispose {}
        fun sync() {
            val md = c.mediaMetadata
            ui.title = md.title?.toString()
            ui.artist = md.artist?.toString() ?: ""
            ui.artwork = md.artworkUri
            ui.isPlaying = c.isPlaying
            ui.hasNext = c.hasNextMediaItem()
            ui.currentId = c.currentMediaItem?.mediaId
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = sync()
        }
        c.addListener(listener)
        sync()
        onDispose { c.removeListener(listener) }
    }
    return ui
}

// ---------------- app ----------------

@Composable
private fun App(controller: MediaController?) {
    val ctx = LocalContext.current
    var server by remember { mutableStateOf(Prefs.server(ctx)) }
    var token by remember { mutableStateOf(Prefs.token(ctx)) }
    val api = remember(server, token) { if (server.isBlank()) null else Api(server, token) }

    var screen by remember { mutableStateOf<Screen>(if (server.isBlank()) Screen.Settings else Screen.Albums) }

    // Estado da lista de álbuns fica aqui para não recarregar ao voltar de um álbum.
    var albums by remember(api) { mutableStateOf<List<Album>?>(null) }
    var albumsError by remember(api) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val gridState = rememberLazyGridState()

    LaunchedEffect(api, reload) {
        if (api == null) return@LaunchedEffect
        albumsError = null
        try {
            albums = api.albums()
        } catch (e: Exception) {
            albumsError = e.message ?: e.toString()
        }
    }

    val ui = rememberPlayerUi(controller)

    BackHandler(enabled = screen != Screen.Albums && api != null) { screen = Screen.Albums }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = { if (ui.title != null) MiniPlayer(ui, controller) },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (val s = screen) {
                Screen.Settings -> SettingsScreen(server, token) { srv, tok ->
                    Prefs.save(ctx, srv, tok)
                    server = srv
                    token = tok
                    screen = Screen.Albums
                }

                Screen.Albums -> api?.let {
                    AlbumsScreen(
                    api = it,
                    albums = albums,
                    error = albumsError,
                    gridState = gridState,
                    onReload = { reload++ },
                    onOpen = { screen = Screen.AlbumDetail(it) },
                    onSettings = { screen = Screen.Settings },
                    )
                }

                is Screen.AlbumDetail -> api?.let {
                    AlbumScreen(
                    api = it,
                    album = s.album,
                    controller = controller,
                    currentId = ui.currentId,
                    onBack = { screen = Screen.Albums },
                    )
                }
            }
        }
    }
}

// ---------------- telas ----------------

@Composable
private fun SettingsScreen(initialServer: String, initialToken: String, onSave: (String, String) -> Unit) {
    var server by remember { mutableStateOf(initialServer) }
    var token by remember { mutableStateOf(initialToken) }
    var status by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Servidor", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("Endereço do Discoteca no CasaOS. Ex.: 192.168.0.10:8099", color = Muted)
        OutlinedTextField(
            value = server,
            onValueChange = { server = it },
            label = { Text("Endereço") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("Token (opcional)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Row {
            OutlinedButton(
                enabled = server.isNotBlank() && !testing,
                onClick = {
                    scope.launch {
                        testing = true
                        status = try {
                            val (t, a) = Api(server, token).status()
                            "✓ Conectado: $t faixas, $a álbuns"
                        } catch (e: Exception) {
                            "✗ Falhou: ${e.message ?: e}"
                        }
                        testing = false
                    }
                },
            ) { Text("Testar") }
            Spacer(Modifier.width(12.dp))
            Button(enabled = server.isNotBlank(), onClick = { onSave(server.trim(), token.trim()) }) {
                Text("Salvar")
            }
        }
        status?.let { Text(it) }
    }
}

@Composable
private fun AlbumsScreen(
    api: Api,
    albums: List<Album>?,
    error: String?,
    gridState: LazyGridState,
    onReload: () -> Unit,
    onOpen: (Album) -> Unit,
    onSettings: () -> Unit,
) {
    var query by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Discoteca", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onReload) { Text("↻", fontSize = 20.sp) }
            TextButton(onClick = onSettings) { Text("⚙", fontSize = 20.sp) }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Buscar álbum ou artista") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        when {
            error != null -> Column(Modifier.fillMaxSize().padding(24.dp)) {
                Text("Não foi possível conectar: $error", color = Color(0xFFE5534B))
                Spacer(Modifier.height(12.dp))
                Row {
                    Button(onClick = onReload) { Text("Tentar de novo") }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(onClick = onSettings) { Text("Configurar") }
                }
            }

            albums == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }

            albums.isEmpty() -> Text(
                "Biblioteca vazia. Escolha as pastas na página do Discoteca no CasaOS.",
                color = Muted, modifier = Modifier.padding(24.dp),
            )

            else -> {
                val q = query.trim().lowercase()
                val list = if (q.isEmpty()) albums else albums.filter {
                    q in it.name.lowercase() || q in it.artist.lowercase()
                }
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(150.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(list, key = { it.id }) { a ->
                        Column(Modifier.clickable { onOpen(a) }) {
                            Cover(api, a, Modifier.fillMaxWidth().aspectRatio(1f))
                            Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            Text(a.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumScreen(
    api: Api,
    album: Album,
    controller: MediaController?,
    currentId: String?,
    onBack: () -> Unit,
) {
    var tracks by remember(album.id) { mutableStateOf<List<Track>?>(null) }
    var error by remember(album.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(album.id) {
        try {
            tracks = api.albumTracks(album.id)
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            TextButton(onClick = onBack, modifier = Modifier.padding(4.dp)) { Text("← Voltar") }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(api, album, Modifier.size(220.dp))
                Spacer(Modifier.height(14.dp))
                Text(album.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text(listOf(album.artist, album.year).filter { it.isNotBlank() }.joinToString(" · "), color = Muted)
                Spacer(Modifier.height(14.dp))
                Button(
                    enabled = !tracks.isNullOrEmpty() && controller != null,
                    onClick = { playAlbum(controller, api, album, tracks!!, 0) },
                ) { Text("▶  Tocar") }
                Spacer(Modifier.height(8.dp))
            }
        }
        error?.let { msg -> item { Text("Erro: $msg", color = Color(0xFFE5534B), modifier = Modifier.padding(24.dp)) } }
        itemsIndexed(tracks.orEmpty(), key = { _, t -> t.id }) { i, t ->
            Row(
                Modifier.fillMaxWidth()
                    .clickable { playAlbum(controller, api, album, tracks!!, i) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (t.track > 0) "${t.track}" else "•", color = Muted, modifier = Modifier.width(32.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        t.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (t.id == currentId) Green else Color.Unspecified,
                    )
                    Text("${t.artist} · ${t.format.uppercase()}", fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(formatTime(t.duration), color = Muted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun MiniPlayer(ui: PlayerUi, c: MediaController?) {
    var progress by remember { mutableFloatStateOf(0f) }
    // Atualiza a barra 1x por segundo, e só enquanto toca com a tela visível.
    LaunchedEffect(c, ui.isPlaying, ui.currentId) {
        while (c != null) {
            val d = c.duration
            progress = if (d > 0) c.currentPosition.toFloat() / d else 0f
            if (!ui.isPlaying) break
            delay(1000)
        }
    }
    Surface(color = Color(0xFF282828)) {
        Column {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Green,
                trackColor = Card,
            )
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = ui.artwork,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(46.dp).clip(RoundedCornerShape(4.dp)).background(Card),
                )
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(ui.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(ui.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 13.sp)
                }
                TextButton(onClick = {
                    c ?: return@TextButton
                    if (c.isPlaying) {
                        c.pause()
                    } else {
                        if (c.playbackState == Player.STATE_IDLE) c.prepare() // após a parada por inatividade
                        c.play()
                    }
                }) { Text(if (ui.isPlaying) "⏸" else "▶", fontSize = 22.sp) }
                TextButton(enabled = ui.hasNext, onClick = { c?.seekToNextMediaItem() }) {
                    Text("⏭", fontSize = 22.sp)
                }
            }
        }
    }
}

@Composable
private fun Cover(api: Api, album: Album, modifier: Modifier) {
    AsyncImage(
        model = if (album.hasCover) api.coverUrl(album.id) else null,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(Card),
    )
}

// ---------------- reprodução ----------------

private fun playAlbum(c: MediaController?, api: Api, album: Album, tracks: List<Track>, index: Int) {
    c ?: return
    val artwork = if (album.hasCover) Uri.parse(api.coverUrl(album.id)) else null
    val items = tracks.map { t ->
        val uri = Uri.parse(api.streamUrl(t.id))
        MediaItem.Builder()
            .setMediaId(t.id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setAlbumTitle(t.album)
                    .setArtworkUri(artwork)
                    .build(),
            )
            .build()
    }
    c.setMediaItems(items, index, 0L)
    c.prepare()
    c.play()
}

private fun formatTime(seconds: Double): String {
    val s = seconds.toInt()
    return "%d:%02d".format(s / 60, s % 60)
}

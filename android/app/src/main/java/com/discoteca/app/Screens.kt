@file:OptIn(ExperimentalMaterial3Api::class)

package com.discoteca.app

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

// ---------------- componentes comuns ----------------

@Composable
fun Cover(url: String?, modifier: Modifier, shape: Shape = RoundedCornerShape(6.dp), placeholder: ImageVector = Ic.Disc) {
    Box(modifier.clip(shape).background(CardBg), contentAlignment = Alignment.Center) {
        Icon(placeholder, contentDescription = null, tint = Color(0xFF555555), modifier = Modifier.fillMaxSize(0.4f))
        if (url != null) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
fun AlbumCard(api: Api, a: Album, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick)) {
        Cover(if (a.hasCover) api.coverUrl(a.id) else null, Modifier.fillMaxWidth().aspectRatio(1f))
        Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        Text(listOf(a.artist, a.year).filter { it.isNotBlank() }.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 12.sp)
    }
}

@Composable
fun ArtistCard(api: Api, ar: Artist, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(
            ar.coverAlbumId.takeIf { it.isNotEmpty() }?.let(api::coverUrl),
            Modifier.fillMaxWidth().aspectRatio(1f), CircleShape, Ic.Person,
        )
        Text(ar.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        Text("${ar.albumCount} " + if (ar.albumCount == 1) "álbum" else "álbuns", color = Muted, fontSize = 12.sp)
    }
}

@Composable
fun TrackRow(
    api: Api,
    t: Track,
    number: String,
    playing: Boolean,
    c: MediaController?,
    showAlbum: Boolean = false,
    showCover: Boolean = false,
    onGoAlbum: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCover) {
            Cover(api.coverUrl(t.albumId), Modifier.size(44.dp), RoundedCornerShape(4.dp))
            Spacer(Modifier.width(12.dp))
        } else {
            Text(number, color = if (playing) Green else Muted, modifier = Modifier.width(32.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (playing) Green else Color.Unspecified)
            Text(
                (if (showAlbum) "${t.artist} · ${t.album}" else t.artist) + " · ${t.format.uppercase()}",
                fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Text(formatSeconds(t.duration), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
        Box {
            IconBtn(Ic.More, "Mais opções", tint = Muted, size = 20.dp) { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Tocar a seguir") }, onClick = { menu = false; playNext(ctx, c, api, t) })
                DropdownMenuItem(text = { Text("Adicionar à fila") }, onClick = { menu = false; addToQueue(ctx, c, api, t) })
                if (onGoAlbum != null) DropdownMenuItem(text = { Text("Ir para o álbum") }, onClick = { menu = false; onGoAlbum() })
            }
        }
    }
}

@Composable
fun PlayActions(onPlay: () -> Unit, onShuffle: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(Green).clickable(onClick = onPlay),
            contentAlignment = Alignment.Center,
        ) { Icon(Ic.Play, "Tocar", tint = Color.Black, modifier = Modifier.size(30.dp)) }
        OutlinedButton(onClick = onShuffle) {
            Icon(Ic.Shuffle, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Aleatório")
        }
    }
}

@Composable
fun ErrorBox(msg: String, onRetry: () -> Unit, onSettings: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(24.dp)) {
        Text("Não foi possível conectar: $msg", color = Color(0xFFE5534B))
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onRetry) { Text("Tentar de novo") }
            if (onSettings != null) OutlinedButton(onClick = onSettings) { Text("Configurar") }
        }
    }
}

@Composable
fun Loading() {
    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Green) }
}

@Composable
fun ScreenHeader(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        actions()
    }
}

// ---------------- Álbuns ----------------

enum class AlbumSort(val label: String) { ARTIST("Artista"), NAME("Nome"), YEAR("Ano") }

@Composable
fun AlbumsScreen(
    api: Api,
    albums: List<Album>?,
    error: String?,
    gridState: LazyGridState,
    onReload: () -> Unit,
    onOpen: (Album) -> Unit,
    onSettings: () -> Unit,
) {
    var sort by rememberSaveable { mutableStateOf(AlbumSort.ARTIST) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Álbuns") {
            IconBtn(Ic.Refresh, "Recarregar", onClick = onReload)
            IconBtn(Ic.Gear, "Configurações", onClick = onSettings)
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumSort.entries.forEach { s ->
                FilterChip(selected = sort == s, onClick = { sort = s }, label = { Text(s.label) })
            }
        }
        when {
            error != null -> ErrorBox(error, onReload, onSettings)
            albums == null -> Loading()
            albums.isEmpty() -> Text("Biblioteca vazia. Escolha as pastas na página /admin do servidor.", color = Muted, modifier = Modifier.padding(24.dp))
            else -> {
                val list = remember(albums, sort) {
                    when (sort) {
                        AlbumSort.ARTIST -> albums // o servidor já manda nesta ordem
                        AlbumSort.NAME -> albums.sortedBy { it.name.lowercase() }
                        AlbumSort.YEAR -> albums.sortedByDescending { it.year }
                    }
                }
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(150.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(list, key = { it.id }) { a -> AlbumCard(api, a) { onOpen(a) } }
                }
            }
        }
    }
}

// ---------------- Artistas ----------------

@Composable
fun ArtistsScreen(api: Api, artists: List<Artist>?, error: String?, onReload: () -> Unit, onOpen: (Artist) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Artistas") { IconBtn(Ic.Refresh, "Recarregar", onClick = onReload) }
        when {
            error != null -> ErrorBox(error, onReload)
            artists == null -> Loading()
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(130.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(artists, key = { it.id }) { ar -> ArtistCard(api, ar) { onOpen(ar) } }
            }
        }
    }
}

// ---------------- Álbum ----------------

@Composable
fun AlbumScreen(api: Api, album: Album, c: MediaController?, ui: PlayerUi, onBack: () -> Unit, onArtist: (String) -> Unit) {
    var tracks by remember(album.id) { mutableStateOf<List<Track>?>(null) }
    var error by remember(album.id) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(album.id, reload) {
        error = null
        try {
            tracks = api.albumTracks(album.id)
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
          Column {
            IconBtn(Ic.Back, "Voltar", onClick = onBack)
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(if (album.hasCover) api.coverUrl(album.id) else null, Modifier.size(230.dp))
                Spacer(Modifier.height(16.dp))
                Text(album.name, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(album.artist, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { onArtist(album.artist) }.padding(vertical = 4.dp))
                val formats = tracks?.map { it.format.uppercase() }?.distinct()?.joinToString(", ").orEmpty()
                Text(
                    listOf(album.year, "${album.trackCount} faixas", formatSeconds(album.duration), formats).filter { it.isNotBlank() }.joinToString(" · "),
                    color = Muted, fontSize = 13.sp,
                )
                Spacer(Modifier.height(14.dp))
                PlayActions(
                    onPlay = { tracks?.let { playTracks(c, api, it, 0, shuffle = false) } },
                    onShuffle = { tracks?.let { playTracks(c, api, it, 0, shuffle = true) } },
                )
                Spacer(Modifier.height(8.dp))
            }
          }
        }
        error?.let { msg -> item { ErrorBox(msg, { reload++ }) } }
        if (tracks == null && error == null) item { Loading() }
        val list = tracks.orEmpty()
        itemsIndexed(list, key = { _, t -> t.id }) { i, t ->
            TrackRow(api, t, if (t.track > 0) "${t.track}" else "${i + 1}", t.id == ui.currentId, c) { playTracks(c, api, list, i) }
        }
    }
}

// ---------------- Artista ----------------

@Composable
fun ArtistScreen(api: Api, artistId: String, c: MediaController?, onBack: () -> Unit, onAlbum: (Album) -> Unit) {
    var detail by remember(artistId) { mutableStateOf<ArtistDetail?>(null) }
    var error by remember(artistId) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(artistId, reload) {
        error = null
        try {
            detail = api.artist(artistId)
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
    }
    val d = detail
    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        state = rememberLazyGridState(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                IconBtn(Ic.Back, "Voltar", onClick = onBack)
                when {
                    error != null -> ErrorBox(error!!, { reload++ })
                    d == null -> Loading()
                    else -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Cover(
                            d.artist.coverAlbumId.takeIf { it.isNotEmpty() }?.let(api::coverUrl),
                            Modifier.size(180.dp), CircleShape, Ic.Person,
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(d.artist.name, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text("${d.artist.albumCount} álbuns · ${d.artist.trackCount} faixas", color = Muted, fontSize = 13.sp)
                        Spacer(Modifier.height(14.dp))
                        PlayActions(
                            onPlay = { playTracks(c, api, d.tracks, 0, shuffle = false) },
                            onShuffle = { playTracks(c, api, d.tracks, 0, shuffle = true) },
                        )
                        Text("Álbuns", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth().padding(top = 20.dp))
                    }
                }
            }
        }
        if (d != null) items(d.albums, key = { it.id }) { a -> AlbumCard(api, a) { onAlbum(a) } }
    }
}

// ---------------- Buscar ----------------

@Composable
fun SearchScreen(
    api: Api,
    query: String,
    onQuery: (String) -> Unit,
    c: MediaController?,
    ui: PlayerUi,
    onAlbum: (Album) -> Unit,
    onArtist: (Artist) -> Unit,
    onAlbumId: (String) -> Unit,
) {
    var result by remember { mutableStateOf<SearchResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.isEmpty()) {
            result = null
            return@LaunchedEffect
        }
        delay(300) // espera parar de digitar
        error = null
        try {
            result = api.search(q)
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
          Column {
            ScreenHeader("Buscar")
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text("Música, artista ou álbum") },
                leadingIcon = { Icon(Ic.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconBtn(Ic.Close, "Limpar", tint = Muted) { onQuery("") } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
          }
        }
        error?.let { msg -> item { Text("Erro: $msg", color = Color(0xFFE5534B), modifier = Modifier.padding(16.dp)) } }
        val r = result
        if (query.isBlank()) {
            item { Text("Busque por música, artista ou álbum.", color = Muted, modifier = Modifier.padding(16.dp)) }
        } else if (r != null && r.artists.isEmpty() && r.albums.isEmpty() && r.tracks.isEmpty()) {
            item { Text("Nada encontrado para \"$query\".", color = Muted, modifier = Modifier.padding(16.dp)) }
        }
        if (r != null) {
            if (r.artists.isNotEmpty()) {
                item { SectionTitle("Artistas") }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(r.artists, key = { it.id }) { ar -> Box(Modifier.width(120.dp)) { ArtistCard(api, ar) { onArtist(ar) } } }
                    }
                }
            }
            if (r.albums.isNotEmpty()) {
                item { SectionTitle("Álbuns") }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(r.albums, key = { it.id }) { a -> Box(Modifier.width(140.dp)) { AlbumCard(api, a) { onAlbum(a) } } }
                    }
                }
            }
            if (r.tracks.isNotEmpty()) {
                item { SectionTitle("Músicas") }
                itemsIndexed(r.tracks, key = { _, t -> "t" + t.id }) { i, t ->
                    TrackRow(
                        api, t, "${i + 1}", t.id == ui.currentId, c,
                        showAlbum = true, showCover = true,
                        onGoAlbum = { onAlbumId(t.albumId) },
                    ) { playTracks(c, api, r.tracks, i) }
                }
            }
        }
    }
}

// ---------------- Configurações ----------------

private val cacheOptions = listOf(0 to "Desligado", 512 to "512 MB", 1024 to "1 GB", 2048 to "2 GB", 5120 to "5 GB")

@Composable
fun SettingsScreen(initialServer: String, initialToken: String, canGoBack: Boolean, onBack: () -> Unit, onSave: (String, String) -> Unit) {
    val ctx = LocalContext.current
    var server by remember { mutableStateOf(initialServer) }
    var token by remember { mutableStateOf(initialToken) }
    var status by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var cacheMb by remember { mutableIntStateOf(Prefs.cacheMb(ctx)) }
    val cacheUsed = remember { File(ctx.filesDir, "media-cache").walk().filter { it.isFile }.sumOf { it.length() } }
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (canGoBack) IconBtn(Ic.Back, "Voltar", onClick = onBack)
            Text("Configurações", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
        Text("Servidor", fontWeight = FontWeight.Bold)
        Text("Endereço do Discoteca no CasaOS. Ex.: 192.168.0.10:8099", color = Muted, fontSize = 13.sp)
        OutlinedTextField(
            value = server, onValueChange = { server = it }, label = { Text("Endereço") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token, onValueChange = { token = it }, label = { Text("Token (opcional)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
            Button(enabled = server.isNotBlank(), onClick = { onSave(server.trim(), token.trim()) }) { Text("Salvar") }
        }
        status?.let { Text(it) }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Cache de músicas", fontWeight = FontWeight.Bold)
        Text(
            "Músicas já ouvidas ficam guardadas no celular e não são baixadas de novo. " +
                "Em uso: ${"%.0f".format(cacheUsed / 1048576.0)} MB.",
            color = Muted, fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            cacheOptions.forEach { (mb, label) ->
                FilterChip(selected = cacheMb == mb, onClick = { cacheMb = mb; Prefs.setCacheMb(ctx, mb) }, label = { Text(label, fontSize = 12.sp) })
            }
        }
        TextButton(onClick = {
            Prefs.setClearCacheRequested(ctx, true)
            Toast.makeText(ctx, "O cache será limpo na próxima vez que o app abrir", Toast.LENGTH_LONG).show()
        }) { Text("Limpar cache") }
        Text("Mudanças no cache valem depois de fechar o app (remover dos recentes) e abrir de novo.", color = Muted, fontSize = 12.sp)

        Spacer(Modifier.weight(1f))
        Text("Discoteca ${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 12.sp)
    }
}

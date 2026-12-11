package com.discoteca.app

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

val Green = Color(0xFF1DB954)
val Muted = Color(0xFFA7A7A7)
val CardBg = Color(0xFF242424)

// ---------------- estado do player, espelhado do MediaController ----------------

class PlayerUi {
    var hasItem by mutableStateOf(false)
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var album by mutableStateOf("")
    var artwork by mutableStateOf<Uri?>(null)
    var isPlaying by mutableStateOf(false)
    var shuffle by mutableStateOf(false)
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    var currentId by mutableStateOf<String?>(null)
    var durationMs by mutableLongStateOf(0L)
    var hasNext by mutableStateOf(false)

    /** Muda a cada evento do player; telas que mostram a fila leem isto para se atualizar. */
    var version by mutableIntStateOf(0)
}

@Composable
fun rememberPlayerUi(c: MediaController?): PlayerUi {
    val ui = remember { PlayerUi() }
    DisposableEffect(c) {
        if (c == null) return@DisposableEffect onDispose {}
        fun sync() {
            val md = c.mediaMetadata
            ui.hasItem = c.currentMediaItem != null
            ui.title = md.title?.toString() ?: ""
            ui.artist = md.artist?.toString() ?: ""
            ui.album = md.albumTitle?.toString() ?: ""
            ui.artwork = md.artworkUri
            ui.isPlaying = c.isPlaying
            ui.shuffle = c.shuffleModeEnabled
            ui.repeat = c.repeatMode
            ui.currentId = c.currentMediaItem?.mediaId
            ui.durationMs = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
            ui.hasNext = c.hasNextMediaItem()
            ui.version++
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

/** Posição atual, atualizada 2x por segundo só enquanto toca e a tela está visível. */
@Composable
fun rememberPosition(c: MediaController?, ui: PlayerUi): State<Long> {
    val pos = remember { mutableLongStateOf(0L) }
    LaunchedEffect(c, ui.isPlaying, ui.currentId) {
        while (c != null) {
            pos.longValue = c.currentPosition
            if (!ui.isPlaying) break
            delay(500)
        }
    }
    return pos
}

fun formatTime(ms: Long): String {
    val s = (ms / 1000).toInt()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun formatSeconds(seconds: Double) = formatTime((seconds * 1000).toLong())

// ---------------- componentes ----------------

@Composable
fun IconBtn(icon: ImageVector, desc: String, tint: Color = Color.White, size: Dp = 24.dp, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = desc, tint = if (enabled) tint else tint.copy(alpha = 0.35f), modifier = Modifier.size(size))
    }
}

@Composable
fun PlayButton(isPlaying: Boolean, size: Dp, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(Color.White).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (isPlaying) Ic.Pause else Ic.Play, contentDescription = if (isPlaying) "Pausar" else "Tocar", tint = Color.Black, modifier = Modifier.size(size * 0.55f))
    }
}

@Composable
fun MiniPlayer(ui: PlayerUi, c: MediaController?, onOpen: () -> Unit) {
    val pos by rememberPosition(c, ui)
    Surface(color = Color(0xFF2A2A2A), shape = RoundedCornerShape(8.dp), modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = ui.artwork, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(4.dp)).background(CardBg),
                )
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(ui.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(ui.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 13.sp)
                }
                IconBtn(if (ui.isPlaying) Ic.Pause else Ic.Play, "Tocar/Pausar", size = 30.dp) { togglePlay(c) }
                IconBtn(Ic.Next, "Próxima", enabled = ui.hasNext) { c?.seekToNextMediaItem() }
            }
            LinearProgressIndicator(
                progress = { if (ui.durationMs > 0) (pos.toFloat() / ui.durationMs).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(2.dp),
                color = Color.White,
                trackColor = Color(0xFF4D4D4D),
            )
            Spacer(Modifier.height(4.dp))
        }
    }
}

// ---------------- tela "tocando agora" ----------------

@Composable
fun NowPlayingScreen(ui: PlayerUi, c: MediaController?, onClose: () -> Unit, onQueue: () -> Unit) {
    val pos by rememberPosition(c, ui)
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = ui.durationMs

    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Ic.Down, "Fechar", onClick = onClose)
            Text("Tocando agora", Modifier.weight(1f), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            IconBtn(Ic.Queue, "Fila", onClick = onQueue)
        }
        Spacer(Modifier.weight(0.5f))
        AsyncImage(
            model = ui.artwork, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp).aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(CardBg),
        )
        Spacer(Modifier.weight(0.5f))
        Column(Modifier.fillMaxWidth()) {
            Text(ui.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(ui.artist, color = Muted, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(12.dp))
        Slider(
            value = dragging ?: if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { f -> if (dur > 0) c?.seekTo((f * dur).toLong()) }
                dragging = null
            },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color(0xFF4D4D4D)),
        )
        Row(Modifier.fillMaxWidth()) {
            Text(formatTime(dragging?.let { (it * dur).toLong() } ?: pos), color = Muted, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            Text(formatTime(dur), color = Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Ic.Shuffle, "Aleatório", tint = if (ui.shuffle) Green else Color.White) { c?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
            IconBtn(Ic.Prev, "Anterior", size = 36.dp) { c?.seekToPrevious() }
            PlayButton(ui.isPlaying, 68.dp) { togglePlay(c) }
            IconBtn(Ic.Next, "Próxima", size = 36.dp, enabled = ui.hasNext) { c?.seekToNextMediaItem() }
            IconBtn(
                if (ui.repeat == Player.REPEAT_MODE_ONE) Ic.RepeatOne else Ic.Repeat,
                "Repetir",
                tint = if (ui.repeat != Player.REPEAT_MODE_OFF) Green else Color.White,
            ) { cycleRepeat(c) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ---------------- fila ----------------

@Composable
fun QueueScreen(ui: PlayerUi, c: MediaController?, onBack: () -> Unit) {
    val upcoming = remember(ui.version, c) { c?.let { upcomingIndices(it) } ?: emptyList() }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Ic.Back, "Voltar", onClick = onBack)
                Text("Fila", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (upcoming.isNotEmpty()) TextButton(onClick = { clearUpcoming(c) }) { Text("Limpar") }
            }
        }
        if (c == null || !ui.hasItem) {
            item { Text("Nada tocando.", color = Muted, modifier = Modifier.padding(24.dp)) }
            return@LazyColumn
        }
        item { SectionTitle("Tocando agora") }
        item { QueueRow(c, c.currentMediaItemIndex, current = true, onClick = {}, onRemove = null) }
        item {
            SectionTitle(
                if (upcoming.isEmpty()) {
                    if (ui.repeat == Player.REPEAT_MODE_ALL) "Fim da fila: volta ao início" else "Fim da fila"
                } else "A seguir (${upcoming.size})",
            )
        }
        items(upcoming) { idx ->
            QueueRow(c, idx, current = false, onClick = { c.seekToDefaultPosition(idx); c.play() }, onRemove = { c.removeMediaItem(idx) })
        }
    }
}

@Composable
private fun QueueRow(c: MediaController, index: Int, current: Boolean, onClick: () -> Unit, onRemove: (() -> Unit)?) {
    if (index < 0 || index >= c.mediaItemCount) return
    val md = c.getMediaItemAt(index).mediaMetadata
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = md.artworkUri, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(4.dp)).background(CardBg),
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(md.title?.toString() ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (current) Green else Color.Unspecified)
            Text(md.artist?.toString() ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, fontSize = 13.sp)
        }
        if (onRemove != null) IconBtn(Ic.Close, "Remover da fila", tint = Muted, size = 20.dp, onClick = onRemove)
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 8.dp))
}

package dev.xvreye.tv.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.xvreye.tv.Device
import dev.xvreye.tv.Net
import dev.xvreye.tv.R
import dev.xvreye.tv.connect
import dev.xvreye.tv.net.Aspects
import dev.xvreye.tv.net.DvripError
import dev.xvreye.tv.net.Thumbs
import dev.xvreye.tv.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Channels of one recorder as a grid of picture cards. OK opens the live view; Menu (or the Info key) opens that channel's recordings.
 * The grid scrolls vertically, every row reads left to right, so the D-pad needs no tricks. Back returns to the recorder list.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalTvMaterial3Api::class)
@Composable
fun DeviceScreen(d: Device, onBack: () -> Unit, onLive: (Int) -> Unit, onPlayback: (Int) -> Unit, onEdit: () -> Unit, onCount: (Int) -> Unit) {
    var count by remember { mutableStateOf(ChannelCounts.byDevice[d.id]) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(d, attempt) {
        error = null
        withContext(Dispatchers.IO) {
            try { d.connect().use { count = it.channelCount; ChannelCounts.byDevice[d.id] = it.channelCount; onCount(it.channelCount) } }
            catch (e: DvripError) { error = e.userMessage() }
            catch (e: Exception) { error = t(R.string.no_conn_dev, d.name) }
        }
    }
    val grid = remember { FocusRequester() }
    val retry = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().padding(ScreenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(d.name, style = MaterialTheme.typography.headlineLarge)
                Net.used[d.id]?.let { Text(t(R.string.via_label, it.label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Button({ tick++ }) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text(t(R.string.refresh_thumbs)) }
            Spacer(Modifier.width(12.dp))
            Button(onEdit) { Icon(Icons.Default.Edit, null); Spacer(Modifier.width(8.dp)); Text(t(R.string.edit_device)) }
        }
        Spacer(Modifier.height(16.dp))
        val n = count
        when {
            error != null -> Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.ErrorOutline, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.error)
                Text(error!!, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp))
                Button({ attempt++ }, Modifier.focusRequester(retry)) { Text(t(R.string.retry)) }
                LaunchedEffect(error) { runCatching { retry.requestFocus() } }
            }
            n == null -> Text("…", style = MaterialTheme.typography.headlineMedium)
            else -> {
                LazyVerticalGrid(GridCells.Fixed(4), Modifier.weight(1f).focusRequester(grid).focusRestorer(), contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    items((0 until n).toList(), key = { it }) { ch -> ChannelCard(d, ch, tick, onLive, onPlayback) }
                }
                Text(t(R.string.tv_hint_grid), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LaunchedEffect(n) { runCatching { grid.requestFocus() } }
            }
        }
    }
}

/** Channel card: sub-stream thumbnail (fetched when the card appears, kept in memory) and the channel name. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ChannelCard(d: Device, ch: Int, tick: Int, onLive: (Int) -> Unit, onPlayback: (Int) -> Unit) {
    var bmp by remember(d.id, ch) { mutableStateOf(Thumbs.get(d.id, ch)) }
    var aspect by remember(d.id, ch) { mutableStateOf(Aspects.cached(d.id, ch)) }
    LaunchedEffect(d.id, ch) { Aspects.get(d, ch)?.let { aspect = it } }
    var state by remember(d.id, ch) { mutableStateOf(if (bmp != null) 1 else 0) }          // 0 loading, 1 ready, 2 no picture
    LaunchedEffect(d.id, ch, tick) {
        if (tick == 0 && bmp == null && Thumbs.recentlyFailed(d.id, ch)) { state = 2; return@LaunchedEffect }
        if (bmp == null) state = 0
        val b = Thumbs.load(d, ch)
        if (b != null) { bmp = b; state = 1 } else if (bmp == null) state = 2
    }
    Card(onClick = { onLive(ch) }, Modifier.fillMaxWidth().onKeyEvent { e ->
        if (e.type == KeyEventType.KeyUp && (e.key == Key.Menu || e.key == Key.Info || e.key == Key.Bookmark)) { onPlayback(ch); true } else false
    }, scale = CardDefaults.scale(focusedScale = 1.08f), border = CardDefaults.border(focusedBorder = FocusRing)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).background(Color.Black), Alignment.Center) {
            val b = bmp
            if (b != null) Image(b.asImageBitmap(), t(R.string.ch_preview, ch + 1), Modifier.aspectRatio(aspect ?: (b.width.toFloat() / b.height), matchHeightConstraintsFirst = true), contentScale = ContentScale.FillBounds)
            else if (state == 0) Text("…", color = Color(0x99FFFFFF), style = MaterialTheme.typography.titleLarge)
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.VideocamOff, null, tint = Color(0x99FFFFFF)); Text(t(R.string.no_picture), style = MaterialTheme.typography.bodyMedium, color = Color(0x99FFFFFF))
            }
        }
        Text(t(R.string.channel_n, ch + 1), Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium)
    }
}

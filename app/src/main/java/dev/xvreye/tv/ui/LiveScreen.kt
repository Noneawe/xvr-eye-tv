package dev.xvreye.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.History
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.xvreye.tv.Device
import dev.xvreye.tv.Prefs
import dev.xvreye.tv.R
import dev.xvreye.tv.net.Source
import dev.xvreye.tv.net.Status
import dev.xvreye.tv.net.StreamJob
import dev.xvreye.tv.t

private val DigitKeys = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)

/**
 * Full-screen live picture of one channel, with no controls on top of it until asked for.
 *  - Left / Right, CH+ / CH-, or a number key: change channel.
 *  - OK, Up or Down: show the control bar (it hides after 6 s without a key press; Back hides it at once, a second Back leaves).
 * The bar holds: previous / next channel, recordings of this channel, HD / SD, fit / fill.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun LiveScreen(d: Device, startChannel: Int, onBack: () -> Unit, onRecordings: (Int) -> Unit) {
    val ctx = LocalContext.current
    val count = ChannelCounts.byDevice[d.id] ?: (startChannel + 1)
    var ch by remember { mutableIntStateOf(startChannel) }
    var hd by remember { mutableStateOf(!Prefs.defaultSd(ctx)) }
    var fill by remember(ch) { mutableStateOf(Prefs.scale(ctx, d.id, ch) == "FILL") }
    val sub = !hd
    val job = remember(d, ch, sub) { StreamJob(d) }
    DisposableEffect(job) { job.play(Source.Live(ch, sub)); onDispose { job.stop() } }

    var bar by remember { mutableStateOf(false) }
    var keys by remember { mutableIntStateOf(0) }
    var label by remember { mutableStateOf(true) }                                // channel name, shown for a moment after every change
    LaunchedEffect(ch, hd) { label = true; kotlinx.coroutines.delay(3000); label = false }
    LaunchedEffect(bar, keys) { if (bar) { kotlinx.coroutines.delay(6000); bar = false } }
    val root = remember { FocusRequester() }
    val firstButton = remember { FocusRequester() }
    LaunchedEffect(bar) { runCatching { if (bar) firstButton.requestFocus() else root.requestFocus() } }
    LaunchedEffect(job.status) { if (job.status == Status.Error) bar = true }      // the retry button lives in the bar
    BackHandler(enabled = bar) { bar = false }
    fun go(delta: Int) { if (count > 1) ch = (ch + delta).mod(count) }

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(root).focusable().onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        keys++
        val digit = DigitKeys.indexOf(e.key)
        when {
            e.key == Key.ChannelUp -> { go(1); true }
            e.key == Key.ChannelDown -> { go(-1); true }
            digit in 0 until count && !bar -> { ch = digit; true }
            bar -> false                                                           // the bar uses ordinary focus movement
            e.key == Key.DirectionRight -> { go(1); true }
            e.key == Key.DirectionLeft -> { go(-1); true }
            e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.DirectionUp || e.key == Key.DirectionDown -> { bar = true; true }
            else -> false
        }
    }) {
        VideoSurface(job, Modifier.fillMaxSize(), cover = fill)
        val scrim = Color(0xE0000000)
        if (label || bar || job.status == Status.Error) Row(Modifier.align(Alignment.TopStart).padding(ScreenPadding)) {
            Text(t(R.string.channel_n, ch + 1) + "  ·  " + (if (hd) "HD" else "SD"), Modifier.pill(), style = MaterialTheme.typography.titleLarge, color = Color.White)
        }
        if (bar) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(260.dp).background(Brush.verticalGradient(listOf(Color.Transparent, scrim))))
            Column(Modifier.align(Alignment.BottomCenter).padding(ScreenPadding), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val err = job.status == Status.Error
                    if (err) Button({ job.play(Source.Live(ch, sub)) }, Modifier.focusRequester(firstButton)) { Text(t(R.string.retry)) }
                    Button({ go(-1) }, if (err) Modifier else Modifier.focusRequester(firstButton), enabled = count > 1) { Icon(Icons.AutoMirrored.Filled.NavigateBefore, null); Text(t(R.string.channel_n, (ch - 1).mod(count) + 1)) }
                    Button({ go(1) }, enabled = count > 1) { Text(t(R.string.channel_n, (ch + 1).mod(count) + 1)); Icon(Icons.AutoMirrored.Filled.NavigateNext, null) }
                    Button({ onRecordings(ch) }) { Icon(Icons.Default.History, null); Spacer(Modifier.width(8.dp)); Text(t(R.string.recordings)) }
                    Button({ hd = !hd }) { Text(if (hd) "HD → SD" else "SD → HD") }
                    Button({ fill = !fill; Prefs.setScale(ctx, d.id, ch, if (fill) "FILL" else "AUTO") }) {
                        Icon(Icons.Default.AspectRatio, null); Spacer(Modifier.width(8.dp)); Text(if (fill) t(R.string.tv_fit) else t(R.string.scale_fill))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(t(R.string.tv_hint_live), style = MaterialTheme.typography.bodyMedium, color = Color(0xCCFFFFFF))
            }
        }
    }
}

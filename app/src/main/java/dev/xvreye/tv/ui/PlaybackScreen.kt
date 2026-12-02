package dev.xvreye.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.*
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
import dev.xvreye.tv.connect
import dev.xvreye.tv.net.DvripError
import dev.xvreye.tv.net.Source
import dev.xvreye.tv.net.Status
import dev.xvreye.tv.net.StreamJob
import dev.xvreye.tv.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val speeds = listOf("0.5×" to -1, "1×" to 0, "2×" to 1, "5×" to 3, "11×" to 4)
private val speedRates = doubleArrayOf(0.5, 1.0, 2.0, 5.1, 11.0)      // measured on the test NVR (Fast 1/3/4, Slow 1)
private val DayFmt get() = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", java.util.Locale.getDefault())

/**
 * Recordings of one channel on one day, full screen.
 * Remote: Left / Right seek (hold to go faster: 10 s, 30 s, 1 min, 5 min per step; the jump is sent when the key rests), OK pause / resume,
 * Up / Down show the control bar, play / pause / fast-forward / rewind / next keys work at any time. Back hides the bar, then leaves.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PlaybackScreen(d: Device, startChannel: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val count = ChannelCounts.byDevice[d.id] ?: (startChannel + 1)
    var ch by remember { mutableIntStateOf(startChannel) }
    var day by remember { mutableStateOf(LocalDate.now()) }
    var minutes by remember { mutableStateOf<IntArray?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var started by remember { mutableStateOf(false) }
    var wantSub by remember { mutableStateOf(Prefs.defaultSd(ctx)) }
    var subOk by remember { mutableStateOf(true) }
    val sub = wantSub && subOk
    var speedIdx by remember { mutableIntStateOf(1) }
    var lastPos by remember { mutableStateOf<LocalDateTime?>(null) }
    var resumeAt by remember { mutableStateOf<LocalDateTime?>(null) }
    var scrub by remember { mutableStateOf<LocalDateTime?>(null) }
    val job = remember(d) { StreamJob(d) }
    DisposableEffect(job) { onDispose { job.stop() } }
    LaunchedEffect(job.position) { job.position?.let { lastPos = it } }

    fun startAt(t: LocalDateTime) { job.play(Source.Playback(ch, t, sub)); started = true; speedIdx = 1 }
    fun nowPos(): LocalDateTime? = job.positionNow(speedRates[speedIdx]) ?: lastPos
    fun seekTo(t: LocalDateTime) {
        val c = t.coerceIn(day.atStartOfDay(), minOf(LocalDateTime.now(), day.plusDays(1).atStartOfDay().minusSeconds(1)))
        if (!started) startAt(c) else job.seek(c)
    }
    fun switchChannel(delta: Int) { if (count > 1) { resumeAt = if (started) nowPos() else null; ch = (ch + delta).mod(count) } }

    // load the day map of this channel and day; start playing at the wanted time, or close to the newest recording
    LaunchedEffect(ch, day) {
        job.stop(); started = false; minutes = null; loadError = null; speedIdx = 1; scrub = null
        var map: IntArray? = null
        withContext(Dispatchers.IO) {
            try {
                d.connect().use {
                    map = it.recordBitmap(ch, day)
                    if (SubInfo.byDevice[d.id] == null) SubInfo.byDevice[d.id] = runCatching { it.subRecorded() }.getOrNull() ?: BooleanArray(0)
                }
                val si = SubInfo.byDevice[d.id]
                subOk = si == null || si.isEmpty() || si.getOrElse(ch) { true }
            } catch (e: DvripError) { loadError = e.userMessage() } catch (e: Exception) { loadError = t(R.string.no_conn_dev2) }
        }
        minutes = map
        val m = map ?: return@LaunchedEffect
        val want = resumeAt; resumeAt = null
        val last = m.indexOfLast { it != 0 }
        when {
            want != null && want.toLocalDate() == day && m[want.hour * 60 + want.minute] != 0 -> startAt(want)
            last >= 0 -> startAt(day.atStartOfDay().plusMinutes(maxOf(m.indexOfFirst { it != 0 }, last - 5).toLong()))
        }
    }

    // scrubbing: the position moves on screen at once, the seek is sent when the key has rested for a moment
    LaunchedEffect(scrub) { scrub?.let { delay(700); scrub = null; seekTo(it) } }
    fun scrubBy(dir: Int, repeat: Int) {
        val base = scrub ?: nowPos() ?: return
        val step = when { repeat < 4 -> 10L; repeat < 12 -> 30L; repeat < 24 -> 60L; else -> 300L }
        scrub = base.plusSeconds(dir * step)
    }
    fun nextRec(): LocalDateTime? {
        val m = minutes ?: return null
        val cur = (nowPos()?.takeIf { it.toLocalDate() == day }?.let { it.hour * 60 + it.minute } ?: -1)
        val i = (cur + 1 until 1440).firstOrNull { m[it] != 0 && (it == 0 || m[it - 1] == 0) } ?: return null
        return day.atStartOfDay().plusMinutes(i.toLong())
    }
    fun prevRec(): LocalDateTime? {
        val m = minutes ?: return null
        val cur = (nowPos()?.takeIf { it.toLocalDate() == day }?.let { it.hour * 60 + it.minute } ?: 1440) - 1
        val i = (cur downTo 0).firstOrNull { m[it] != 0 && (it == 0 || m[it - 1] == 0) } ?: return null
        return day.atStartOfDay().plusMinutes(i.toLong())
    }
    fun togglePlay() {
        when {
            !started -> minutes?.indexOfFirst { it != 0 }?.takeIf { it >= 0 }?.let { startAt(day.atStartOfDay().plusMinutes(it.toLong())) }
            job.status == Status.Paused -> job.resume()
            job.status == Status.Ended -> startAt(lastPos ?: day.atStartOfDay())
            else -> job.pause()
        }
    }
    val playing = started && job.status != Status.Paused && job.status != Status.Ended

    var bar by remember { mutableStateOf(true) }
    var keys by remember { mutableIntStateOf(0) }
    LaunchedEffect(bar, keys, job.status) { if (bar && job.status == Status.Playing) { delay(7000); bar = false } }   // never hide the bar while nothing plays
    val root = remember { FocusRequester() }
    val playButton = remember { FocusRequester() }
    LaunchedEffect(bar) { runCatching { if (bar) playButton.requestFocus() else root.requestFocus() } }
    BackHandler(enabled = bar) { bar = false }
    val stripVisible = bar || scrub != null || job.status != Status.Playing

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(root).focusable().onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        keys++
        when (e.key) {
            Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> { togglePlay(); true }
            Key.MediaFastForward -> { scrubBy(1, 12); true }
            Key.MediaRewind -> { scrubBy(-1, 12); true }
            Key.MediaNext -> { nextRec()?.let { seekTo(it) }; true }
            Key.MediaPrevious -> { prevRec()?.let { seekTo(it) }; true }
            Key.ChannelUp -> { switchChannel(1); true }
            Key.ChannelDown -> { switchChannel(-1); true }
            else -> if (bar) false else when (e.key) {
                Key.DirectionRight -> { scrubBy(1, e.nativeKeyEvent.repeatCount); true }
                Key.DirectionLeft -> { scrubBy(-1, e.nativeKeyEvent.repeatCount); true }
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { togglePlay(); bar = true; true }
                Key.DirectionUp, Key.DirectionDown -> { bar = true; true }
                else -> false
            }
        }
    }) {
        VideoSurface(job, Modifier.fillMaxSize())
        if (minutes != null && minutes!!.none { it != 0 } && loadError == null)
            Text(t(R.string.tv_no_rec_day), Modifier.align(Alignment.Center).pill(), style = MaterialTheme.typography.headlineSmall, color = Color.White)
        loadError?.let { Text(it, Modifier.align(Alignment.Center).pill(), style = MaterialTheme.typography.headlineSmall, color = Color.White) }
        Row(Modifier.align(Alignment.TopStart).padding(ScreenPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(t(R.string.channel_n, ch + 1) + "  ·  " + (if (sub) "SD" else "HD") + "  ·  " + speeds[speedIdx].first, Modifier.pill(), style = MaterialTheme.typography.titleLarge, color = Color.White)
            Text(day.format(DayFmt), Modifier.pill(), style = MaterialTheme.typography.titleLarge, color = Color.White)
        }
        if (stripVisible) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(if (bar) 400.dp else 170.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xEE000000)))))
            Column(Modifier.align(Alignment.BottomCenter).padding(ScreenPadding), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TvTimeline(minutes, job.position?.takeIf { it.toLocalDate() == day } ?: lastPos?.takeIf { it.toLocalDate() == day }, scrub, Modifier.fillMaxWidth())
                if (bar) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button({ prevRec()?.let { seekTo(it) } }) { Icon(Icons.Default.SkipPrevious, t(R.string.tv_prev_rec)) }
                        Button({ nowPos()?.let { seekTo(it.minusSeconds(10)) } }, enabled = started) { Icon(Icons.Default.Replay10, t(R.string.back_10)) }
                        Button({ togglePlay() }, Modifier.focusRequester(playButton), enabled = minutes != null) {
                            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) t(R.string.pause) else t(R.string.play)); Spacer(Modifier.width(6.dp))
                            Text(if (playing) t(R.string.pause) else t(R.string.play))
                        }
                        Button({ nowPos()?.let { seekTo(it.plusSeconds(10)) } }, enabled = started) { Icon(Icons.Default.Forward10, t(R.string.fwd_10)) }
                        Button({ nextRec()?.let { seekTo(it) } }, enabled = nextRec() != null) { Icon(Icons.Default.SkipNext, t(R.string.next_rec)) }
                        Spacer(Modifier.width(24.dp))
                        Button({ speedIdx = (speedIdx + 1) % speeds.size; if (started) job.speed(speeds[speedIdx].second) }, enabled = started) { Text(speeds[speedIdx].first) }
                        Button({ wantSub = !sub; if (started) startAt(nowPos() ?: day.atStartOfDay()) }, enabled = subOk || sub) { Text(if (sub) "SD → HD" else "HD → SD") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button({ day = day.minusDays(1) }) { Icon(Icons.AutoMirrored.Filled.NavigateBefore, t(R.string.prev_day)); Text(t(R.string.prev_day)) }
                        Button({ day = day.plusDays(1) }, enabled = day < LocalDate.now()) { Text(t(R.string.next_day)); Icon(Icons.AutoMirrored.Filled.NavigateNext, t(R.string.next_day)) }
                        Spacer(Modifier.width(24.dp))
                        Button({ switchChannel(-1) }, enabled = count > 1) { Icon(Icons.AutoMirrored.Filled.NavigateBefore, null); Text(t(R.string.channel_n, (ch - 1).mod(count) + 1)) }
                        Button({ switchChannel(1) }, enabled = count > 1) { Text(t(R.string.channel_n, (ch + 1).mod(count) + 1)); Icon(Icons.AutoMirrored.Filled.NavigateNext, null) }
                    }
                    Text(t(R.string.tv_hint_play), style = MaterialTheme.typography.bodyMedium, color = Color(0xCCFFFFFF))
                }
            }
        }
    }
}

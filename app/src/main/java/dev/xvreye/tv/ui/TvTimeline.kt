package dev.xvreye.tv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.xvreye.tv.R
import dev.xvreye.tv.t
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val Clock = DateTimeFormatter.ofPattern("HH:mm:ss")

/**
 * The day as one bar (24 h): recorded minutes are filled, events (motion) are orange, the white mark is the playback position, the yellow mark is
 * the position the remote is scrubbing to. With [zoomSpan] > 0 a second, magnified bar shows [zoomSpan] minutes from minute [zoomStart] of the day
 * (the frame in the day bar marks that window). [minutes] is the recorder's per-minute day map (0 = nothing recorded).
 */
@Composable
fun TvTimeline(
    minutes: IntArray?, position: LocalDateTime?, scrub: LocalDateTime?, modifier: Modifier = Modifier, focused: Boolean = false,
    zoomStart: Int = 0, zoomSpan: Int = 0,
) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Text(position?.format(Clock) ?: "--:--:--", style = MaterialTheme.typography.titleLarge)
                if (zoomSpan > 0) Text(
                    "%02d:%02d – %02d:%02d".format(zoomStart / 60, zoomStart % 60, (zoomStart + zoomSpan) / 60 % 24, (zoomStart + zoomSpan) % 60),
                    style = MaterialTheme.typography.titleMedium, color = Color(0xFF9CC3FF),
                )
            }
            if (focused && scrub == null) Text(t(R.string.tv_timeline_hint), style = MaterialTheme.typography.bodyMedium, color = Color(0xCCFFFFFF))
            if (scrub != null) Text(t(R.string.tv_seek_to, scrub.format(Clock)), style = MaterialTheme.typography.titleLarge, color = Color(0xFFFFD54F))
        }
        Spacer(Modifier.height(6.dp))
        TimeBar(minutes, position, scrub, 0, 1440, 180, window = if (zoomSpan > 0) zoomStart to zoomSpan else null) { "%02d".format(it / 60 % 24) }
        if (zoomSpan > 0) {
            Spacer(Modifier.height(8.dp))
            val tick = if (zoomSpan >= 60) 10 else if (zoomSpan >= 15) 5 else 1
            TimeBar(minutes, position, scrub, zoomStart, zoomSpan, tick, window = null) { "%02d:%02d".format(it / 60 % 24, it % 60) }
        }
    }
}

/** One bar showing [span] minutes from minute [start] of the day; ticks every [tick] minutes; [window] is drawn as a frame (the zoomed part). */
@Composable
private fun TimeBar(
    minutes: IntArray?, position: LocalDateTime?, scrub: LocalDateTime?, start: Int, span: Int, tick: Int,
    window: Pair<Int, Int>?, label: (Int) -> String,
) {
    val measure = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Color(0xFFB8BEC8), fontSize = 16.sp)
    Canvas(Modifier.fillMaxWidth().height(44.dp)) {
        val w = size.width; val barH = 14.dp.toPx(); val r = CornerRadius(barH / 2)
        fun x(min: Float) = w * (min - start) / span
        drawRoundRect(Color(0xFF3A414C), Offset.Zero, Size(w, barH), r)
        if (minutes != null) {
            val end = minOf(1440, start + span)
            var m = start
            while (m < end) {
                if (minutes[m] == 0) { m++; continue }
                var e = m; while (e < end && minutes[e] != 0) e++
                drawRect(Color(0xFF5B9DFF), Offset(x(m.toFloat()), 0f), Size(w * (e - m) / span, barH))
                m = e
            }
            // events (motion, bit 1 of the minute value): orange, taller than the recording so they can be seen and jumped to
            m = start
            while (m < end) {
                if (minutes[m] and 2 == 0) { m++; continue }
                var e = m; while (e < end && minutes[e] and 2 != 0) e++
                drawRect(Color(0xFFFF9800), Offset(x(m.toFloat()), -3.dp.toPx()), Size(maxOf(w * (e - m) / span, 3.dp.toPx()), barH + 6.dp.toPx()))
                m = e
            }
        }
        var t = (start + tick - 1) / tick * tick
        while (t <= start + span) {
            val tx = x(t.toFloat())
            drawLine(Color(0xFF6B7380), Offset(tx, barH), Offset(tx, barH + 6.dp.toPx()), 2f)
            val txt = measure.measure(label(t), labelStyle)
            drawText(txt, topLeft = Offset((tx - txt.size.width / 2f).coerceIn(0f, w - txt.size.width), barH + 8.dp.toPx()))
            t += tick
        }
        window?.let { (ws, wl) ->
            drawRect(Color.White, Offset(x(ws.toFloat()), -5.dp.toPx()), Size(maxOf(w * wl / span, 4.dp.toPx()), barH + 10.dp.toPx()), style = Stroke(3f))
        }
        fun mark(t: LocalDateTime, c: Color) {
            val v = t.hour * 60 + t.minute + t.second / 60f
            if (v < start || v > start + span) return
            drawLine(c, Offset(x(v), -4.dp.toPx()), Offset(x(v), barH + 4.dp.toPx()), 6f)
        }
        position?.let { mark(it, Color.White) }
        scrub?.let { mark(it, Color(0xFFFFD54F)) }
    }
}

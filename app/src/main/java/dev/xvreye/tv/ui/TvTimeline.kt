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
 * The day as one bar (24 h): recorded minutes are filled, the white mark is the playback position, the yellow mark is the position the remote is
 * scrubbing to. It is a display only; seeking is done with the remote keys (Left / Right) or the previous / next recording buttons.
 * [minutes] is the recorder's per-minute day map (0 = nothing recorded).
 */
@Composable
fun TvTimeline(minutes: IntArray?, position: LocalDateTime?, scrub: LocalDateTime?, modifier: Modifier = Modifier) {
    val measure = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Color(0xFFB8BEC8), fontSize = 16.sp)
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(position?.format(Clock) ?: "--:--:--", style = MaterialTheme.typography.titleLarge)
            if (scrub != null) Text(t(R.string.tv_seek_to, scrub.format(Clock)), style = MaterialTheme.typography.titleLarge, color = Color(0xFFFFD54F))
        }
        Spacer(Modifier.height(6.dp))
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val w = size.width; val barH = 14.dp.toPx(); val r = CornerRadius(barH / 2)
            drawRoundRect(Color(0xFF3A414C), Offset.Zero, Size(w, barH), r)
            if (minutes != null) {
                var m = 0
                while (m < 1440) {
                    if (minutes[m] == 0) { m++; continue }
                    var e = m; while (e < 1440 && minutes[e] != 0) e++
                    drawRect(Color(0xFF5B9DFF), Offset(w * m / 1440f, 0f), Size(w * (e - m) / 1440f, barH))
                    m = e
                }
            }
            for (h in 0..24 step 3) {
                val x = w * h / 1440f * 60f
                drawLine(Color(0xFF6B7380), Offset(x, barH), Offset(x, barH + 6.dp.toPx()), 2f)
                val txt = measure.measure("%02d".format(h % 24), labelStyle)
                drawText(txt, topLeft = Offset((x - txt.size.width / 2f).coerceIn(0f, w - txt.size.width), barH + 8.dp.toPx()))
            }
            fun mark(t: LocalDateTime, c: Color) {
                val x = w * (t.hour * 60 + t.minute + t.second / 60f) / 1440f
                drawLine(c, Offset(x, -4.dp.toPx()), Offset(x, barH + 4.dp.toPx()), 6f)
            }
            position?.let { mark(it, Color.White) }
            scrub?.let { mark(it, Color(0xFFFFD54F)) }
        }
    }
}

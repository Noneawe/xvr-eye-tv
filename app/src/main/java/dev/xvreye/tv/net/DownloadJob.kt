package dev.xvreye.tv.net

import dev.xvreye.tv.R
import dev.xvreye.tv.t

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.xvreye.tv.Device
import dev.xvreye.tv.connect
import org.json.JSONObject
import java.io.IOException
import java.time.Duration
import java.time.LocalDateTime

/**
 * Saves a time range of one channel (main stream) from the recorder's disk to an MP4 file.
 * Uses the recorder's file list and ByName download (DownloadStart, data messages until a zero-length one; PLAYBACK_SPEC.md, CONFIRMED).
 * The data arrives faster than real time. The device never crosses a file boundary, so each recorded file gets its own session.
 * The clip may start a few seconds before [begin] (the first key frame).
 */
class DownloadJob(private val device: Device, ctx: Context, private val channel: Int, private val begin: LocalDateTime, private val end: LocalDateTime, private val sub: Boolean = false) {
    var progress by mutableFloatStateOf(0f); private set
    var finished by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set

    private val clip = ClipWriter(ctx.applicationContext, "K${channel + 1}" + if (sub) "_SD" else "", dev.xvreye.tv.Prefs.recordAudio(ctx))
    @Volatile private var cancelled = false
    @Volatile private var session: Session? = null

    fun start() { Thread(::run, "download").apply { isDaemon = true }.start() }

    fun cancel() { cancelled = true; session?.close() }

    private fun run() {
        var err: String? = null
        try {
            val files = device.connect().use { it.listFiles(channel, begin, end, sub) }
            if (files.isEmpty()) { err = t(R.string.dl_none); return }
            val total = Duration.between(begin, end).seconds.coerceAtLeast(1).toFloat()
            for (f in files) {
                if (cancelled) break
                val from = maxOf(begin, f.begin); val to = minOf(end, f.end)
                if (!to.isAfter(from.plusSeconds(1))) continue
                val to2 = if (Duration.between(from, to).seconds < 10) minOf(f.end, from.plusSeconds(10)) else to
                device.connect().use { s ->
                    session = s
                    act(s, "Claim", f.name, from, to2)
                    s.recvJson().also { if (it.optInt("Ret", -1) != 100) throw DvripError(it.optInt("Ret", -1), "claim") }
                    act(s, "DownloadStart", f.name, from, to2)
                    val parser = FrameParser { t, d, off, len, ts ->
                        when (t) {
                            0xFC, 0xFE -> {
                                clip.feedVideo(true, d, off + 16, len - 16, ts)
                                if (ts != null) progress = (Duration.between(begin, ts).seconds / total).coerceIn(0f, 1f)
                            }
                            0xFD -> clip.feedVideo(false, d, off + 8, len - 8, null)
                            0xFA -> clip.feedAudio(d, off, len)
                        }
                    }
                    while (!cancelled) {
                        val (_, body) = s.recv()
                        if (body.isEmpty()) break
                        parser.feed(body)
                    }
                }
                session = null
            }
            progress = 1f
        } catch (e: Throwable) {
            if (!cancelled) err = if (e is DvripError) e.userMessage() else if (e is IOException) t(R.string.conn_cut) else e.toString()
        } finally {
            val saved = clip.close()
            message = when {
                err != null -> if (clip.frames > 0) "$err. $saved" else err
                cancelled -> if (clip.frames > 0) t(R.string.dl_aborted) + ". " + saved else t(R.string.dl_aborted)
                else -> saved
            }
            finished = true
        }
    }

    private fun act(s: Session, action: String, name: String, b: LocalDateTime, e: LocalDateTime) {
        val par = JSONObject().put("PlayMode", "ByName").put("FileName", name).put("StreamType", if (sub) 1 else 0).put("Value", 0).put("TransMode", "TCP")
        s.send(if (action == "Claim") MSG_PLAY_CLAIM else MSG_PLAY_START, JSONObject().put("Name", "OPPlayBack").put("SessionID", s.sidStr)
            .put("OPPlayBack", JSONObject().put("Action", action).put("Parameter", par)
                .put("StartTime", b.format(TS_FMT)).put("EndTime", e.format(TS_FMT))))
    }
}

package dev.xvreye.tv.net

import dev.xvreye.tv.R
import dev.xvreye.tv.t

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.xvreye.tv.Device
import dev.xvreye.tv.connect
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime

sealed interface Source {
    data class Live(val channel: Int, val sub: Boolean) : Source
    data class Playback(val channel: Int, val from: LocalDateTime, val sub: Boolean = false) : Source
}

enum class Status { Idle, Connecting, Playing, Paused, Ended, Error }

/** Hardware H.264/H.265 decoder fed with Annex-B access units; renders straight to [surface]. */
private class VideoDecoder(private val surface: Surface, private val onSize: (Int, Int) -> Unit) {
    private var codec: MediaCodec? = null
    private var pts = 0L
    private val info = MediaCodec.BufferInfo()

    private var waitKey = false

    /**
     * [patient] = wait for the decoder (normal speed: show every frame). Not patient (fast playback): never hold up the network read; when the
     * decoder is behind, drop frames up to the next key frame so the picture stays clean and the stream (and any recording) keeps full speed.
     */
    fun feed(d: ByteArray, off: Int, len: Int, key: Boolean, patient: Boolean = true) {
        if (!patient && waitKey && !key) return
        if (codec == null) {
            if (!key) return
            val mime = if (detectHevc(d, off, len)) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val f = MediaFormat.createVideoFormat(mime, 1920, 1080).apply { setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 shl 20) }
            codec = MediaCodec.createDecoderByType(mime).also { it.configure(f, surface, null, 0); it.start() }
        }
        val c = codec ?: return
        // Never drop a frame: a missing reference frame corrupts the picture until the next key frame.
        // Wait for a free input buffer, keep draining output so the decoder can make progress.
        var idx = c.dequeueInputBuffer(if (patient) 10_000 else if (key) 50_000 else 1_000)
        var tries = 0
        while (idx < 0 && patient && tries++ < 300 && !Thread.currentThread().isInterrupted) { drain(c); idx = c.dequeueInputBuffer(10_000) }
        if (idx < 0) { if (!patient) waitKey = true; drain(c); return }
        if (key) waitKey = false
        if (idx >= 0) {
            val ib = c.getInputBuffer(idx)!!
            ib.clear()
            val n = minOf(len, ib.capacity())
            ib.put(d, off, n)
            c.queueInputBuffer(idx, 0, n, pts, 0)
            pts += 40_000
        }
        drain(c)
    }

    private fun drain(c: MediaCodec) {
        while (true) {
            val o = c.dequeueOutputBuffer(info, 0)
            when {
                o >= 0 -> c.releaseOutputBuffer(o, true)
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> c.outputFormat.let { onSize(it.getInteger(MediaFormat.KEY_WIDTH), it.getInteger(MediaFormat.KEY_HEIGHT)) }
                else -> break
            }
        }
    }

    /** Drop queued data after a seek so old reference frames cannot corrupt the picture. */
    fun reset() { runCatching { codec?.flush() }; waitKey = false }

    fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
    }
}

/**
 * One live or playback stream on its own TCP session. Compose observes [status], [position], [videoSize].
 * Control calls come from the UI thread; the socket is read on a worker thread.
 */
class StreamJob(private val device: Device) {
    var status by mutableStateOf(Status.Idle); private set
    var error by mutableStateOf<String?>(null); private set
    var position by mutableStateOf<LocalDateTime?>(null); private set
    var videoSize by mutableStateOf<Pair<Int, Int>?>(null); private set
    /** Aspect to draw the picture with (sub streams are stretched to the main stream's aspect); null = use the decoded size. */
    var displayAspect by mutableStateOf<Float?>(null); private set

    private var surface: Surface? = null
    private var want: Source? = null
    private var worker: Thread? = null
    @Volatile private var session: Session? = null
    /** After a Locate: ignore frames until a key frame near this time arrives (the old GOP may still be in flight). */
    @Volatile private var gate: LocalDateTime? = null
    @Volatile private var clip: ClipWriter? = null
    /** Fast playback chosen: the decoder may drop frames, the recording may not. */
    @Volatile private var fastMode = false
    var recording by mutableStateOf(false); private set
    /** Start of the current recording (elapsedRealtime ms) and whether it carries sound: for the REC pill. */
    var recStartMs by mutableLongStateOf(0L); private set
    var recAudio by mutableStateOf(false); private set
    /** Set when a recording ended (by the user or because the stream stopped): a short Polish status for a snackbar. */
    var savedNote by mutableStateOf<String?>(null)
    @Volatile private var posStamp = 0L
    @Volatile private var playWindow: Pair<LocalDateTime, LocalDateTime>? = null

    fun play(source: Source) {
        stopWorker()
        want = source
        position = null; gate = null; fastMode = false
        displayAspect = null
        val sub = (source as? Source.Live)?.sub ?: (source as? Source.Playback)?.sub ?: false
        val ch = (source as? Source.Live)?.channel ?: (source as? Source.Playback)?.channel ?: 0
        if (sub) {
            displayAspect = Aspects.cached(device.id, ch)
            if (displayAspect == null) Thread({ val a = kotlinx.coroutines.runBlocking { Aspects.get(device, ch) }; if (want === source) displayAspect = a }, "aspect").apply { isDaemon = true }.start()
        }
        if (surface != null) startWorker()
    }

    fun attach(s: Surface) { surface = s; if (want != null && worker == null) startWorker() }
    fun detach() { stopWorker(); surface = null; if (status != Status.Error) status = Status.Idle }
    fun stop() { want = null; stopWorker(); if (clip != null) stopRecording(); status = Status.Idle }

    private fun stopWorker() {
        val w = worker ?: return
        session?.close()
        w.interrupt()
        runCatching { w.join(1500) }
        worker = null
    }

    private fun startWorker() {
        val src = want ?: return
        val surf = surface ?: return
        status = Status.Connecting; error = null
        worker = Thread({ run(src, surf) }, "stream").also { it.isDaemon = true; it.start() }
    }

    private fun run(src: Source, surf: Surface) {
        var s: Session? = null
        val dec = VideoDecoder(surf) { w, h -> videoSize = w to h }
        try {
            s = device.connect(); session = s
            val parser = FrameParser { t, d, off, len, ts ->
                when (t) {
                    0xFC, 0xFE -> {
                        val g = gate
                        if (g != null) {
                            if (ts == null || ts.isBefore(g.minusSeconds(20)) || ts.isAfter(g.plusSeconds(60))) return@FrameParser
                            gate = null; dec.reset()
                        }
                        dec.feed(d, off + 16, len - 16, true, !fastMode); clip?.feedVideo(true, d, off + 16, len - 16, ts)
                        if (ts != null) { position = ts; posStamp = android.os.SystemClock.elapsedRealtime() }; if (status != Status.Paused) status = Status.Playing
                    }
                    0xFD -> if (gate == null) { dec.feed(d, off + 8, len - 8, false, !fastMode); clip?.feedVideo(false, d, off + 8, len - 8, null) }
                    0xFA -> if (gate == null) clip?.feedAudio(d, off, len)
                }
            }
            val dataMsg = if (src is Source.Live) MSG_MON_DATA else MSG_PLAY_DATA
            when (src) {
                is Source.Live -> {
                    val par = JSONObject().put("Channel", src.channel).put("CombinMode", "NONE")
                        .put("StreamType", if (src.sub) "Extra1" else "Main").put("TransMode", "TCP")
                    monitorAct(s, MSG_MON_CLAIM, "Claim", par)
                    s.recvJson().also { if (it.optInt("Ret", -1) != 100) throw DvripError(it.optInt("Ret", -1), "claim") }
                    monitorAct(s, MSG_MON_START, "Start", par)
                }
                is Source.Playback -> {
                    val end = src.from.toLocalDate().plusDays(1).atStartOfDay().minusSeconds(1)
                    playWindow = src.from to end
                    playAct(s, src.channel, if (src.sub) 1 else 0, "Claim", src.from, end)
                    s.recvJson().also { if (it.optInt("Ret", -1) != 100) throw DvripError(it.optInt("Ret", -1), "claim") }
                    playAct(s, src.channel, if (src.sub) 1 else 0, "Start", src.from, end)
                }
            }
            while (!Thread.currentThread().isInterrupted) {
                val (msg, body) = s.recv()
                if (msg == dataMsg) {
                    if (body.isEmpty()) { if (src is Source.Playback) status = Status.Ended; if (src is Source.Playback) break else continue }
                    parser.feed(body)
                }
            }
        } catch (e: Throwable) {
            if (session === s && s?.closed != true) {   // closed by stopWorker() = not an error
                error = if (e is DvripError) e.userMessage() else if (e is IOException) t(R.string.no_conn_dev2) else e.toString()
                status = Status.Error
            }
        } finally {
            dec.release(); s?.close()
            if (session === s) session = null
            if (clip != null) stopRecording()
        }
    }

    private fun monitorAct(s: Session, msg: Int, act: String, par: JSONObject) =
        s.send(msg, JSONObject().put("Name", "OPMonitor").put("SessionID", s.sidStr)
            .put("OPMonitor", JSONObject().put("Action", act).put("Parameter", par)))

    // ---- playback control (no reply is sent by the device for these) ----
    private val dummyName = "/idea0/2015-10-20/001/00.00.00-00.00.09[H][@bff][0].h264"
    private fun playAct(s: Session, ch: Int, stream: Int, act: String, begin: LocalDateTime, end: LocalDateTime, value: Int = 0) {
        val par = JSONObject().put("PlayMode", "ByTime").put("FileName", dummyName).put("Channel", ch)
            .put("StreamType", stream).put("Value", value).put("TransMode", "TCP")
        s.send(MSG_PLAY_START.let { if (act == "Claim") MSG_PLAY_CLAIM else it }, JSONObject().put("Name", "OPPlayBack").put("SessionID", s.sidStr)
            .put("OPPlayBack", JSONObject().put("Action", act).put("Parameter", par)
                .put("StartTime", begin.format(TS_FMT)).put("EndTime", end.format(TS_FMT))), channel = ch)
    }

    private fun ctl(act: String, at: LocalDateTime? = null, value: Int = 0) {
        val src = want as? Source.Playback ?: return
        val s = session ?: return
        val (b, e) = playWindow ?: return
        val begin = at ?: position ?: b
        Thread { runCatching { playAct(s, src.channel, if (src.sub) 1 else 0, act, begin, e, value) } }.start()
    }

    /** Start saving what this stream shows to an MP4 (video only). The file begins at the next key frame. */
    fun startRecording(ctx: android.content.Context) {
        if (clip != null) return
        val ch = (want as? Source.Live)?.channel ?: (want as? Source.Playback)?.channel ?: return
        val sub = (want as? Source.Live)?.sub ?: (want as? Source.Playback)?.sub ?: false
        recAudio = dev.xvreye.tv.Prefs.recordAudio(ctx); recStartMs = android.os.SystemClock.elapsedRealtime()
        clip = ClipWriter(ctx.applicationContext, "K${ch + 1}" + if (sub) "_SD" else "", recAudio); recording = true
    }

    fun stopRecording() {
        val c = clip ?: return
        clip = null; recording = false
        savedNote = c.close()
    }

    /**
     * Where playback is now. [position] is the time of the last key frame (up to a few seconds old), so while playing the time since that frame
     * arrived is added, at [rate] times real time (1.0 normal; Fast/Slow rates are measured values, see PLAYBACK_SPEC.md).
     */
    fun positionNow(rate: Double = 1.0): LocalDateTime? {
        val p = position ?: return null
        if (status != Status.Playing) return p
        val ms = (android.os.SystemClock.elapsedRealtime() - posStamp).coerceIn(0, 15_000)
        return p.plusNanos((ms * 1_000_000 * rate).toLong())
    }

    fun pause() { ctl("Pause"); status = Status.Paused }
    fun resume() { ctl("Continue"); status = Status.Playing }
    fun seek(t: LocalDateTime) {
        val (b, e) = playWindow ?: return
        val to = if (t.isBefore(b.toLocalDate().atStartOfDay())) b else t
        if (to.isAfter(e)) return
        position = to; gate = to; posStamp = android.os.SystemClock.elapsedRealtime()
        ctl("Locate", to)
    }
    /** level -4..4: >0 Fast, <=0 Slow (device rule, PLAYBACK_SPEC.md). */
    fun speed(level: Int) { fastMode = level > 0; ctl(if (level > 0) "Fast" else "Slow", value = kotlin.math.abs(level)) }
}

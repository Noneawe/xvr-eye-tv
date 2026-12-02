package dev.xvreye.tv.net

import dev.xvreye.tv.R
import dev.xvreye.tv.t

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** True if the first NAL unit is an H.265 VPS (the codec is not named in the DVRIP frame header). */
internal fun detectHevc(d: ByteArray, off: Int, len: Int): Boolean {
    for (i in off until minOf(off + len - 4, off + 64)) {
        if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) return ((d[i + 3].toInt() shr 1) and 0x3F) == 32
    }
    return false
}

/**
 * Writes a DVRIP stream to an MP4 file: video (H.264/H.265 as received) and, when [withAudio] and the stream has G.711 audio, AAC audio.
 * Feed every frame in order; the file starts at the first key frame.
 *
 * Time base = recording time, not wall time: while the recorder plays faster than real time (Fast, downloads) it still sends every video and
 * audio frame, so the clip plays at normal speed and shows the whole recorded span. The clock is the audio sample count (exact: 40 ms per
 * G.711 frame); without audio it is an estimated frame rate from the key frame times (1 s resolution).
 * Saved in Movies/XMEye (Android 10+) or the app's own Movies folder (older Android).
 */
class ClipWriter(private val ctx: Context, private val label: String, private val withAudio: Boolean = true) {
    private class Video(val data: ByteArray, val key: Boolean, val pts: Long)
    private class Audio(val pcm: ByteArray, val pts: Long)

    private var muxer: MediaMuxer? = null
    private var vTrack = -1
    private var aTrack = -1
    private var aEnc: MediaCodec? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var file: File? = null
    private val pendingVideo = ArrayList<Video>()
    private val pendingAudio = ArrayList<Audio>()
    private var seenKey = false
    private var closed = false
    private var hevc = false
    // clock
    private var lastVideoPts = -1L
    private var fps = 25.0
    private var firstKeyTs: LocalDateTime? = null
    private var videoCount = 0
    private var audioRate = 0
    private var audioSamples = 0L
    private var audioOriginUs = -1L
    private val encInfo = MediaCodec.BufferInfo()

    var frames = 0; private set
    var hasAudio = false; private set
    var error: String? = null; private set
    var location: String = ""; private set

    private fun audioClockUs() = audioOriginUs + audioSamples * 1_000_000L / audioRate

    @Synchronized
    fun feedVideo(key: Boolean, d: ByteArray, off: Int, len: Int, ts: LocalDateTime?) {
        if (closed || error != null) return
        if (!seenKey) { if (!key) return; seenKey = true }
        if (key && ts != null) {
            val f0 = firstKeyTs
            if (f0 == null) firstKeyTs = ts
            else { val secs = Duration.between(f0, ts).seconds; if (secs >= 3) fps = (videoCount / secs.toDouble()).coerceIn(5.0, 60.0) }
        }
        val step = (1_000_000 / fps).toLong()
        var pts = if (lastVideoPts < 0) 0L else lastVideoPts + step
        if (audioOriginUs >= 0) pts = maxOf(audioClockUs(), lastVideoPts + 1000)      // audio is the clock once it runs
        lastVideoPts = pts; videoCount++
        val v = Video(d.copyOfRange(off, off + len), key, pts)
        if (muxer == null) { pendingVideo += v; tryStart(false) } else writeVideo(v)
    }

    @Synchronized
    fun feedAudio(d: ByteArray, off: Int, len: Int) {
        if (closed || error != null || !withAudio || !seenKey) return
        val (rate, pcm) = G711.decodeFrame(d, off, len) ?: return
        if (audioRate == 0) { if (G711.aacConfig(rate) == null) return; audioRate = rate; audioOriginUs = maxOf(lastVideoPts, 0L) }
        if (rate != audioRate) return
        val a = Audio(pcm, audioClockUs()); audioSamples += pcm.size / 2
        if (muxer == null) { pendingAudio += a; tryStart(false) } else writeAudio(a)
    }

    /** Finish the file. Returns a short Polish status for the UI. */
    @Synchronized
    fun close(): String {
        if (closed) return location
        if (muxer == null && pendingVideo.isNotEmpty() && error == null) tryStart(true)
        closed = true
        val ok = frames > 0 && error == null
        aEnc?.let { enc ->
            runCatching {
                val i = enc.dequeueInputBuffer(50_000)
                if (i >= 0) enc.queueInputBuffer(i, 0, 0, if (audioRate > 0) audioClockUs() else 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drainAudio(untilEos = true)
            }
        }
        try { muxer?.stop() } catch (_: Exception) { }
        cleanup(delete = !ok)
        return if (ok) t(R.string.clip_saved, location) + if (hasAudio) "" else t(R.string.clip_no_audio) else (error ?: t(R.string.clip_none))
    }

    // ---- start of the file ----
    private fun tryStart(force: Boolean) {
        if (pendingVideo.isEmpty()) return
        // wait for the first audio frame, but never hold more than ~60 video frames (stream without audio)
        if (!force && withAudio && pendingAudio.isEmpty() && pendingVideo.size < 60) return
        try { begin(pendingVideo[0].data) } catch (e: Exception) { error = t(R.string.clip_cant, e.message ?: ""); cleanup(delete = true); return }
        pendingVideo.forEach { writeVideo(it) }; pendingVideo.clear()
        pendingAudio.forEach { writeAudio(it) }; pendingAudio.clear()
    }

    private fun writeVideo(v: Video) {
        if (error != null) return
        val info = MediaCodec.BufferInfo().apply { set(0, v.data.size, v.pts, if (v.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) }
        try { muxer!!.writeSampleData(vTrack, ByteBuffer.wrap(v.data), info); frames++ } catch (e: Exception) { error = t(R.string.clip_write_err, e.message ?: "") }
    }

    private fun writeAudio(a: Audio) {
        val enc = aEnc ?: return
        try {
            var pos = 0
            while (pos < a.pcm.size) {
                var i = enc.dequeueInputBuffer(20_000)
                var tries = 0
                while (i < 0 && tries++ < 50) { drainAudio(false); i = enc.dequeueInputBuffer(20_000) }
                if (i < 0) return
                val ib = enc.getInputBuffer(i)!!; ib.clear()
                val n = minOf(ib.capacity(), a.pcm.size - pos)
                ib.put(a.pcm, pos, n)
                enc.queueInputBuffer(i, 0, n, a.pts + pos / 2L * 1_000_000L / audioRate, 0)
                pos += n
            }
            drainAudio(false)
        } catch (e: Exception) { error = t(R.string.clip_audio_err, e.message ?: "") }
    }

    private fun drainAudio(untilEos: Boolean) {
        val enc = aEnc ?: return
        val limit = System.currentTimeMillis() + 2000
        while (true) {
            val o = enc.dequeueOutputBuffer(encInfo, if (untilEos) 50_000 else 0)
            when {
                o >= 0 -> {
                    val eos = encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (encInfo.size > 0 && encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val ob = enc.getOutputBuffer(o)!!; ob.position(encInfo.offset); ob.limit(encInfo.offset + encInfo.size)
                        muxer?.writeSampleData(aTrack, ob, encInfo)
                    }
                    enc.releaseOutputBuffer(o, false)
                    if (eos) return
                }
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {}
                else -> if (!untilEos || System.currentTimeMillis() > limit) return
            }
        }
    }

    private fun cleanup(delete: Boolean) {
        runCatching { aEnc?.stop() }; runCatching { aEnc?.release() }; aEnc = null
        runCatching { muxer?.release() }; muxer = null
        runCatching { pfd?.close() }; pfd = null
        val u = uri
        if (u != null) {
            if (delete) runCatching { ctx.contentResolver.delete(u, null, null) }
            else runCatching { ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) }
        }
        if (delete) file?.delete()
    }

    private fun begin(first: ByteArray) {
        hevc = detectHevc(first, 0, first.size)
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val (w, h) = probeSize(mime, first) ?: throw IllegalStateException("nie rozpoznano rozmiaru obrazu")
        val fmt = MediaFormat.createVideoFormat(mime, w, h)
        val sets = parameterSets(first, hevc)
        if (hevc) fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sets.values.fold(ByteArray(0)) { a, b -> a + b }))
        else { sets[7]?.let { fmt.setByteBuffer("csd-0", ByteBuffer.wrap(it)) }; sets[8]?.let { fmt.setByteBuffer("csd-1", ByteBuffer.wrap(it)) } }
        val name = "XMEye_${label}_${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))}.mp4"
        val m: MediaMuxer
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/XMEye"); put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val u = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException(t(R.string.no_gallery))
            uri = u
            pfd = ctx.contentResolver.openFileDescriptor(u, "rw")
            m = MediaMuxer(pfd!!.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            location = "Movies/XMEye/$name"
        } else {
            val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
            dir.mkdirs(); file = File(dir, name)
            m = MediaMuxer(file!!.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            location = file!!.path
        }
        vTrack = m.addTrack(fmt)
        if (withAudio && audioRate > 0 && pendingAudio.isNotEmpty()) {
            val asc = G711.aacConfig(audioRate)!!
            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, audioRate, 1).apply { setByteBuffer("csd-0", ByteBuffer.wrap(asc)) }
            aTrack = m.addTrack(af)
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            enc.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, audioRate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 32_000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start(); aEnc = enc; hasAudio = true
        }
        m.start(); muxer = m
    }

    /** NAL units that decoders need up front, each with a 4-byte start code. H.264: type 7 SPS, 8 PPS. H.265: 32 VPS, 33 SPS, 34 PPS. */
    private fun parameterSets(d: ByteArray, hevc: Boolean): Map<Int, ByteArray> {
        val out = linkedMapOf<Int, ByteArray>()
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 3 < d.size) { if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) { starts += i + 3; i += 3 } else i++ }
        for ((k, s) in starts.withIndex()) {
            var e = if (k + 1 < starts.size) starts[k + 1] - 3 else d.size
            while (e > s && d[e - 1].toInt() == 0) e--
            val type = if (hevc) (d[s].toInt() shr 1) and 0x3F else d[s].toInt() and 0x1F
            val want = if (hevc) type in 32..34 else type == 7 || type == 8
            if (want && type !in out) out[type] = byteArrayOf(0, 0, 0, 1) + d.copyOfRange(s, e)
            if (out.size >= 3 || (!hevc && out.size >= 2)) break
        }
        if (out.isEmpty()) throw IllegalStateException("brak SPS/PPS w klatce kluczowej")
        return out
    }

    /** Decode one key frame in a throw-away decoder just to learn the picture size. */
    private fun probeSize(mime: String, d: ByteArray): Pair<Int, Int>? {
        val c = MediaCodec.createDecoderByType(mime)
        try {
            c.configure(MediaFormat.createVideoFormat(mime, 1920, 1080).apply { setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 shl 20) }, null, null, 0)
            c.start()
            val info = MediaCodec.BufferInfo()
            var queued = false
            val end = System.currentTimeMillis() + 4000
            while (System.currentTimeMillis() < end) {
                if (!queued) {
                    val i = c.dequeueInputBuffer(20_000)
                    if (i >= 0) { val n = minOf(d.size, c.getInputBuffer(i)!!.capacity()); c.getInputBuffer(i)!!.apply { clear(); put(d, 0, n) }; c.queueInputBuffer(i, 0, n, 0, 0); queued = true }
                }
                val o = c.dequeueOutputBuffer(info, 50_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    val w = if (f.containsKey("crop-right")) f.getInteger("crop-right") - f.getInteger("crop-left") + 1 else f.getInteger(MediaFormat.KEY_WIDTH)
                    val h = if (f.containsKey("crop-bottom")) f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1 else f.getInteger(MediaFormat.KEY_HEIGHT)
                    return w to h
                }
                if (o >= 0) c.releaseOutputBuffer(o, false)
            }
            return null
        } finally { runCatching { c.stop() }; runCatching { c.release() } }
    }
}

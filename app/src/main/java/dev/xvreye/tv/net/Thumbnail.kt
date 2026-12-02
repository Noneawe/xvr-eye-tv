package dev.xvreye.tv.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.LruCache
import dev.xvreye.tv.Device
import dev.xvreye.tv.connect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Channel thumbnails: the first key frame of the channel's sub stream, decoded on the phone. (The recorder's own snapshot command, OPSNAP, is
 * unreliable: docs/protocol/PLAYBACK_SPEC.md.) Pictures are kept in memory only, never written to disk.
 */
object Thumbs {
    private val cache = LruCache<String, Bitmap>(24)
    private val gate = Semaphore(3)          // a few recorder sessions at once, not one per channel
    private val failedAt = HashMap<String, Long>()
    fun get(deviceId: String, ch: Int): Bitmap? = cache.get("$deviceId/$ch")
    /** A channel that sent no picture lately (no camera): do not open a session for it again for 5 minutes, unless the user refreshes. */
    fun recentlyFailed(deviceId: String, ch: Int): Boolean = synchronized(failedAt) { System.currentTimeMillis() - (failedAt["$deviceId/$ch"] ?: 0L) < 300_000 }

    /** Fetch a fresh picture (null when the channel sends none within ~9 s, e.g. no camera). Result is cached. */
    suspend fun load(d: Device, ch: Int): Bitmap? = gate.withPermit {
        val bmp = withContext(Dispatchers.IO) { runCatching { grab(d, ch) }.getOrNull() }
        if (bmp != null) { cache.put("${d.id}/$ch", bmp); synchronized(failedAt) { failedAt.remove("${d.id}/$ch") } }
        else synchronized(failedAt) { failedAt["${d.id}/$ch"] = System.currentTimeMillis() }
        bmp
    }

    private suspend fun grab(d: Device, ch: Int): Bitmap? = frameOf(d, ch, "Extra1")?.let { decode(it) }

    /** Display aspect of the channel's MAIN stream from its first key frame (used when the encode config cannot be read). Costs one short main-stream session. */
    suspend fun mainAspect(d: Device, ch: Int): Float? = gate.withPermit {
        withContext(Dispatchers.IO) {
            runCatching { frameOf(d, ch, "Main")?.let { sizeOf(it) }?.let { (w, h) -> w.toFloat() / h } }.getOrNull()
        }
    }

    /** First key frame (Annex-B access unit) of a live stream, or null if none arrives within ~9 s. [stream] is the OPMonitor StreamType: "Main" or "Extra1". */
    private suspend fun frameOf(d: Device, ch: Int, stream: String): ByteArray? = coroutineScope {
        val s = d.connect()
        val watchdog = launch { delay(9_000); s.close() }          // recv() blocks; closing the socket ends it
        try {
            val par = JSONObject().put("Channel", ch).put("CombinMode", "NONE").put("StreamType", stream).put("TransMode", "TCP")
            fun act(msg: Int, a: String) = s.send(msg, JSONObject().put("Name", "OPMonitor").put("SessionID", s.sidStr)
                .put("OPMonitor", JSONObject().put("Action", a).put("Parameter", par)))
            act(MSG_MON_CLAIM, "Claim")
            if (s.recvJson().optInt("Ret", -1) != 100) return@coroutineScope null
            act(MSG_MON_START, "Start")
            var frame: ByteArray? = null
            val parser = FrameParser { t, data, off, len, _ -> if (frame == null && (t == 0xFC || t == 0xFE)) frame = data.copyOfRange(off + 16, off + len) }
            while (frame == null) { val (m, body) = s.recv(); if (m == MSG_MON_DATA && body.isNotEmpty()) parser.feed(body) }
            frame
        } catch (_: java.io.IOException) { null }
        finally { watchdog.cancel(); s.close() }
    }

    /** Picture size of one key frame (a throw-away decoder reports it in its output format). */
    private fun sizeOf(au: ByteArray): Pair<Int, Int>? {
        val mime = if (hevc(au)) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val c = MediaCodec.createDecoderByType(mime)
        try {
            c.configure(MediaFormat.createVideoFormat(mime, 1920, 1080).apply { setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 shl 20) }, null, null, 0)
            c.start()
            val info = MediaCodec.BufferInfo()
            var queued = false
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end) {
                if (!queued) {
                    val i = c.dequeueInputBuffer(20_000)
                    if (i >= 0) { val ib = c.getInputBuffer(i)!!; ib.clear(); val n = minOf(au.size, ib.capacity()); ib.put(au, 0, n); c.queueInputBuffer(i, 0, n, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); queued = true }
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

    private fun hevc(d: ByteArray): Boolean {
        for (i in 0 until minOf(d.size - 4, 64)) if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) return ((d[i + 3].toInt() shr 1) and 0x3F) == 32
        return false
    }

    /** Decode one key frame in ByteBuffer mode and turn the YUV picture into a small bitmap. */
    private fun decode(au: ByteArray): Bitmap? {
        val mime = if (hevc(au)) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val c = MediaCodec.createDecoderByType(mime)
        try {
            c.configure(MediaFormat.createVideoFormat(mime, 704, 576).apply { setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 shl 20) }, null, null, 0)
            c.start()
            val info = MediaCodec.BufferInfo()
            var queued = false
            val end = System.currentTimeMillis() + 4_000
            while (System.currentTimeMillis() < end) {
                if (!queued) {
                    val i = c.dequeueInputBuffer(20_000)
                    if (i >= 0) {
                        val ib = c.getInputBuffer(i)!!; ib.clear(); val n = minOf(au.size, ib.capacity()); ib.put(au, 0, n)
                        c.queueInputBuffer(i, 0, n, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)     // one frame: flush it out
                        queued = true
                    }
                }
                val o = c.dequeueOutputBuffer(info, 50_000)
                if (o >= 0) {
                    val img = c.getOutputImage(o)
                    val bmp = if (img != null && info.size > 0) toBitmap(img) else null
                    img?.close(); c.releaseOutputBuffer(o, false)
                    if (bmp != null) return bmp
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return null
                }
            }
            return null
        } finally { runCatching { c.stop() }; runCatching { c.release() } }
    }

    private fun toBitmap(img: Image): Bitmap? {
        val crop = img.cropRect
        val w = crop.width() and 1.inv(); val h = crop.height() and 1.inv()
        if (w <= 0 || h <= 0) return null
        val nv21 = ByteArray(w * h * 3 / 2)
        val yp = img.planes[0]; val up = img.planes[1]; val vp = img.planes[2]
        var pos = 0
        for (row in 0 until h) {
            val base = (row + crop.top) * yp.rowStride + crop.left * yp.pixelStride
            for (col in 0 until w) nv21[pos++] = yp.buffer.get(base + col * yp.pixelStride)
        }
        for (row in 0 until h / 2) for (col in 0 until w / 2) {
            val ui = (row + crop.top / 2) * up.rowStride + (col + crop.left / 2) * up.pixelStride
            val vi = (row + crop.top / 2) * vp.rowStride + (col + crop.left / 2) * vp.pixelStride
            nv21[pos++] = vp.buffer.get(vi); nv21[pos++] = up.buffer.get(ui)
        }
        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 80, out)
        val bytes = out.toByteArray()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })
    }
}

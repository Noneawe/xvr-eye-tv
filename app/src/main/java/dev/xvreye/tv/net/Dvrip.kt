package dev.xvreye.tv.net

import dev.xvreye.tv.R
import dev.xvreye.tv.t

import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// Message ids and shapes follow docs/protocol/COMMAND_INDEX.md of the research project (CONFIRMED rows only).
const val MSG_LOGIN = 1000
const val MSG_KEEPALIVE = 1006
const val MSG_KEEPALIVE_REPLY = 1007
const val MSG_MON_START = 1410
const val MSG_MON_CLAIM = 1413
const val MSG_MON_DATA = 1412
const val MSG_PLAY_START = 1420
const val MSG_PLAY_DATA = 1422
const val MSG_PLAY_CLAIM = 1424
const val MSG_SEARCH_BY_TIME = 1444
const val MSG_FILE_QUERY = 1440

val TS_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

class RecFile(val name: String, val begin: LocalDateTime, val end: LocalDateTime)

/** The recorder did not answer a request in time (some firmwares ignore commands they do not know instead of replying). */
class ResponseTimeout(what: String) : IOException("no reply to $what")

class DvripError(val ret: Int, what: String) : IOException("$what (Ret $ret)") {
    /** Short Polish text for the UI. Only codes seen on real recorders are named. */
    fun userMessage(): String = when (ret) {
        106 -> t(R.string.dvrip_106)
        107 -> t(R.string.dvrip_107)
        103 -> t(R.string.dvrip_103)
        119 -> t(R.string.dvrip_119)
        else -> message ?: t(R.string.dvrip_other, ret)
    }
}

fun sofiaHash(password: String): String {
    val d = MessageDigest.getInstance("MD5").digest(password.toByteArray())
    val c = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    return buildString { for (i in 0 until 16 step 2) append(c[((d[i].toInt() and 255) + (d[i + 1].toInt() and 255)) % 62]) }
}

/** One TCP connection to a recorder. One OPMonitor or OPPlayBack per session; use a new session per stream. */
class Session(host: String, port: Int, user: String, password: String, timeoutMs: Int = 8000) : Closeable {
    private val sock = Socket()
    private val inp: DataInputStream
    private val sendLock = Any()
    private var seq = 0
    @Volatile var closed = false
        private set
    var sid = 0
        private set
    var channelCount = 0
        private set
    var keepAliveSec = 20
        private set

    init {
        try {
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(host, port), timeoutMs)
            sock.soTimeout = timeoutMs
            inp = DataInputStream(sock.getInputStream().buffered(1 shl 16))
            send(MSG_LOGIN, JSONObject().put("EncryptType", "MD5").put("LoginType", "DVRIP-Web")
                .put("PassWord", sofiaHash(password)).put("UserName", user))
            val r = recvJson()
            val ret = r.optInt("Ret", -1)
            if (ret != 100) throw DvripError(ret, "login")
            sid = Integer.parseUnsignedInt(r.getString("SessionID").removePrefix("0x"), 16)
            channelCount = r.optInt("ChannelNum", 0)
            keepAliveSec = r.optInt("AliveInterval", 20).coerceIn(5, 60)
            sock.soTimeout = 0   // paused playback sends nothing; the keepalive thread detects a dead link
        } catch (e: Throwable) {
            close(); throw e
        }
        Thread({
            while (!closed) {
                try { Thread.sleep(keepAliveSec * 500L) } catch (_: InterruptedException) { break }
                if (closed) break
                try { send(MSG_KEEPALIVE, JSONObject().put("Name", "KeepAlive").put("SessionID", sidStr)) } catch (_: IOException) { break }
            }
        }, "dvrip-keepalive").apply { isDaemon = true }.start()
    }

    val sidStr get() = "0x%08X".format(sid)

    /** [channel] goes into header byte 12; by-time playback reads its channel from there. */
    fun send(msg: Int, payload: JSONObject, channel: Int = 0) {
        val body = payload.toString().toByteArray() + byteArrayOf(0x0a, 0)
        val b = ByteBuffer.allocate(20 + body.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xFF.toByte()).put(0).putShort(0).putInt(sid).putInt(seq).put(channel.toByte()).put(0)
            .putShort(msg.toShort()).putInt(body.size).put(body)
        synchronized(sendLock) { seq++; sock.getOutputStream().apply { write(b.array()); flush() } }
    }

    fun recv(): Pair<Int, ByteArray> {
        val h = ByteArray(20)
        while (true) {
            inp.readFully(h)
            val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val msg = bb.getShort(14).toInt() and 0xFFFF
            val n = bb.getInt(16)
            if (n < 0 || n > (1 shl 24)) throw IOException("bad body length $n")
            val body = ByteArray(n).also { inp.readFully(it) }
            if (msg != MSG_KEEPALIVE_REPLY) return msg to body
        }
    }

    /**
     * One reply with a time limit. The socket otherwise has no timeout (a paused stream is silent), so a request the recorder never answers would
     * wait forever. After a timeout the session is closed: a late reply would be read as the answer to the next request.
     */
    fun recvJsonTimed(what: String, ms: Int = 8000): JSONObject {
        sock.soTimeout = ms
        try { return recvJson() }
        catch (_: java.net.SocketTimeoutException) { close(); throw ResponseTimeout(what) }
        finally { if (!closed) sock.soTimeout = 0 }
    }

    fun recvJson(): JSONObject {
        val (_, body) = recv()
        return if (body.isEmpty()) JSONObject() else JSONObject(String(body).trimEnd('\u0000', '\n'))
    }

    /** The device's own per-minute record map of one day: 1440 values 0..15 (0 none, bit 0 recorded, bit 1 motion). */
    fun recordBitmap(channel: Int, day: LocalDate): IntArray {
        val d0 = day.atStartOfDay()
        val q = JSONObject().put("BeginTime", d0.format(TS_FMT)).put("EndTime", d0.plusDays(1).minusSeconds(1).format(TS_FMT))
            .put("HighChannel", 0).put("LowChannel", 1 shl channel).put("HighStreamType", "0x00000000")
            .put("LowStreamType", "0x00000000").put("Sync", 0).put("Type", "h264").put("Event", "*")
        send(MSG_SEARCH_BY_TIME, JSONObject().put("Name", "OPFileQuery").put("SessionID", sidStr).put("OPFileQuery", q))
        val (_, body) = recv()
        if (body.isNotEmpty() && body[0] == '{'.code.toByte()) {
            throw DvripError(JSONObject(String(body).trimEnd('\u0000', '\n')).optInt("Ret", -1), "search by time")
        }
        if (body.size < 4) return IntArray(1440)   // empty body = nothing recorded that day
        val bb = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        val n = bb.getInt(0)
        for (i in 0 until n) {
            val off = 4 + i * 724
            if (off + 724 > body.size) break
            if (bb.getInt(off) == channel) {
                val out = IntArray(1440)
                for (k in 0 until 720) { val v = body[off + 4 + k].toInt() and 255; out[2 * k] = v and 15; out[2 * k + 1] = v shr 4 }
                return out
            }
        }
        return IntArray(1440)
    }

    /** Recorded files overlapping [begin, end] on a 0-based channel; pages of 64 by re-querying from the last start time. */
    fun listFiles(channel: Int, begin: LocalDateTime, end: LocalDateTime, sub: Boolean = false): List<RecFile> {
        val out = ArrayList<RecFile>(); val seen = HashSet<String>(); var cur = begin
        while (true) {
            val q = JSONObject().put("BeginTime", cur.format(TS_FMT)).put("EndTime", end.format(TS_FMT)).put("Channel", channel)
                .put("DriverTypeMask", "0x0000FFFF").put("Event", "*").put("StreamType", if (sub) "0x00000001" else "0x00000000").put("Type", "h264")
            send(MSG_FILE_QUERY, JSONObject().put("Name", "OPFileQuery").put("SessionID", sidStr).put("OPFileQuery", q))
            val r = recvJson(); val ret = r.optInt("Ret", -1)
            if (ret == 119) break
            if (ret != 100) throw DvripError(ret, "file query")
            val items = r.optJSONArray("OPFileQuery") ?: break
            var added = 0
            for (i in 0 until items.length()) {
                val o = items.getJSONObject(i); val n = o.getString("FileName")
                if (seen.add(n)) { added++; out += RecFile(n, LocalDateTime.parse(o.getString("BeginTime"), TS_FMT), LocalDateTime.parse(o.getString("EndTime"), TS_FMT)) }
            }
            if (items.length() < 64 || added == 0) break
            cur = LocalDateTime.parse(items.getJSONObject(items.length() - 1).getString("BeginTime"), TS_FMT)
        }
        return out
    }

    /** Per channel: does the recorder keep a sub-stream recording (config ExtRecord, RecordMode ConfigRecord)? null if the account may not read it. */
    fun subRecorded(): BooleanArray? {
        send(1042, JSONObject().put("Name", "ExtRecord").put("SessionID", sidStr))
        val r = recvJson()
        if (r.optInt("Ret", -1) != 100) return null
        val a = r.optJSONArray("ExtRecord") ?: return null
        return BooleanArray(a.length()) { a.optJSONObject(it)?.optString("RecordMode") == "ConfigRecord" }
    }

    override fun close() {
        closed = true
        runCatching { sock.close() }
    }
}

/** Splits the concatenated A/V byte stream of messages 1412/1422 into frames. Garbage is skipped up to the next frame prefix. */
class FrameParser(private val onFrame: (type: Int, data: ByteArray, off: Int, len: Int, ts: LocalDateTime?) -> Unit) {
    private var buf = ByteArray(1 shl 18)
    private var n = 0

    private fun u32(i: Int) = (buf[i].toInt() and 255) or ((buf[i + 1].toInt() and 255) shl 8) or
        ((buf[i + 2].toInt() and 255) shl 16) or ((buf[i + 3].toInt() and 255) shl 24)
    private fun u16(i: Int) = (buf[i].toInt() and 255) or ((buf[i + 1].toInt() and 255) shl 8)
    private fun isPrefix(i: Int): Boolean {
        if (buf[i].toInt() != 0 || buf[i + 1].toInt() != 0 || buf[i + 2].toInt() != 1) return false
        return (buf[i + 3].toInt() and 255) in intArrayOf(0xFC, 0xFD, 0xFE, 0xFA, 0xF9)
    }

    fun feed(chunk: ByteArray) {
        if (n + chunk.size > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, n + chunk.size))
        System.arraycopy(chunk, 0, buf, n, chunk.size); n += chunk.size
        var i = 0
        while (n - i >= 8) {
            if (!isPrefix(i)) {   // resync
                var j = i + 1
                while (j + 4 <= n && !isPrefix(j)) j++
                i = j
                continue
            }
            val t = buf[i + 3].toInt() and 255
            val big = t == 0xFC || t == 0xFE
            if (n - i < (if (big) 16 else 8)) break
            val len = when (t) {
                0xFC, 0xFE -> u32(i + 12) + 16
                0xFD -> u32(i + 4) + 8
                else -> u16(i + 6) + 8
            }
            if (len < 8 || len > (1 shl 24)) { i += 4; continue }
            if (n - i < len) break
            val ts = if (big) {
                val v = u32(i + 8)
                runCatching { LocalDateTime.of((v ushr 26) + 2000, (v ushr 22) and 15, (v ushr 17) and 31, (v ushr 12) and 31, (v ushr 6) and 63, v and 63) }.getOrNull()
            } else null
            onFrame(t, buf, i, len, ts)
            i += len
        }
        if (i > 0) { System.arraycopy(buf, i, buf, 0, n - i); n -= i }
    }
}

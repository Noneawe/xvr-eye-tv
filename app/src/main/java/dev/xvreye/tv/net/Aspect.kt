package dev.xvreye.tv.net

import android.content.Context
import dev.xvreye.tv.Device
import dev.xvreye.tv.connect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Display aspect ratio of a channel's MAIN stream. Many sub streams are stored squeezed (704x576, 4:3) although the picture is 16:9; the viewer
 * stretches the sub stream to the main aspect so both look the same. Sources, in order: the value remembered from earlier (kept across app starts),
 * the channel's encode config (main resolution name), and, for recorders that do not offer that config (older firmware answers 607) or accounts
 * without the right to read it, the size of the main stream's first key frame. Null only if none of these works.
 */
object Aspects {
    private val known = HashMap<String, Float>()
    private val missing = HashSet<String>()
    private var store: android.content.SharedPreferences? = null

    fun init(ctx: Context) { store = ctx.applicationContext.getSharedPreferences("aspects", Context.MODE_PRIVATE) }

    /** Main-stream resolution name -> display aspect. Only names whose shape is certain (verified: 4M = 2560x1440, 3M = 2304x1296, D1 = 704x576). */
    fun aspectOf(name: String?): Float? = when (name) {
        "720P", "1080P", "1080N", "3M", "4M", "6M", "8M", "4K" -> 16f / 9f
        "D1", "CIF", "VGA", "HD1", "960P", "1_3M" -> 4f / 3f
        else -> null
    }

    @Synchronized fun cached(id: String, ch: Int): Float? =
        known["$id/$ch"] ?: store?.getFloat("$id/$ch", 0f)?.takeIf { it > 0f }?.also { known["$id/$ch"] = it }

    suspend fun get(d: Device, ch: Int): Float? {
        val key = "${d.id}/$ch"
        cached(d.id, ch)?.let { return it }
        synchronized(this) { if (key in missing) return null }
        var a = withContext(Dispatchers.IO) {
            try {
                d.connect().use { s ->
                    val enc = s.configGet("NetUse.DigitalEncode.[$ch]") as? JSONArray
                    aspectOf(enc?.optJSONObject(0)?.optJSONObject("MainFormat")?.optJSONObject("Video")?.optString("Resolution"))
                }
            } catch (_: Exception) { null }
        }
        if (a == null) a = Thumbs.mainAspect(d, ch)                 // no config: measure the main stream itself
        synchronized(this) {
            if (a != null) { known[key] = a; store?.edit()?.putFloat(key, a)?.apply() } else missing += key
        }
        return a
    }
}

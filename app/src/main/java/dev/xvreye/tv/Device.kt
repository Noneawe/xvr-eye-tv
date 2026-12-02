package dev.xvreye.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Device(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** Ways to reach the recorder, tried by rule and in this order (see [candidates]). At least one. */
    val addresses: List<Address>,
    val user: String = "admin",
    val password: String = "",
    /** Channel count learned at the last login (0 = never connected); recorders differ, so it is kept per recorder. */
    val channels: Int = 0,
) {
    val host get() = addresses.firstOrNull()?.host ?: ""
    val port get() = addresses.firstOrNull()?.port ?: 34567
}

/**
 * Saved recorders in app-private SharedPreferences (allowBackup is off).
 * ponytail: passwords are stored in plain text inside the app sandbox; move to Keystore-backed storage before any release.
 */
class DeviceStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("devices", Context.MODE_PRIVATE)

    fun all(): List<Device> {
        val a = JSONArray(prefs.getString("list", "[]"))
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val addrs = o.optJSONArray("addresses")?.let { arr ->
                (0 until arr.length()).map { k ->
                    val x = arr.getJSONObject(k)
                    Address(x.optString("label"), x.getString("host"), x.optInt("port", 34567),
                        runCatching { AddrKind.valueOf(x.optString("kind", "ALWAYS")) }.getOrDefault(AddrKind.ALWAYS), x.optString("ssid"))
                }
            } ?: listOf(Address("Adres", o.getString("host"), o.optInt("port", 34567)))     // older format: one host and port
            Device(o.getString("id"), o.getString("name"), addrs, o.getString("user"), o.getString("pass"), o.optInt("channels", 0))
        }
    }

    fun save(list: List<Device>) {
        val a = JSONArray()
        list.forEach { d ->
            val addrs = JSONArray()
            d.addresses.forEach { addrs.put(JSONObject().put("label", it.label).put("host", it.host).put("port", it.port).put("kind", it.kind.name).put("ssid", it.ssid)) }
            a.put(JSONObject().put("id", d.id).put("name", d.name).put("user", d.user).put("pass", d.password).put("channels", d.channels).put("addresses", addrs))
        }
        prefs.edit().putString("list", a.toString()).apply()
    }
}

/** App settings. Recording sound is on by default. */
object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun recordAudio(c: Context) = p(c).getBoolean("rec_audio", true)
    fun setRecordAudio(c: Context, v: Boolean) = p(c).edit().putBoolean("rec_audio", v).apply()
    /** Lock the app behind the phone's biometrics / screen lock at start and after 30 s in the background. */
    fun appLock(c: Context) = p(c).getBoolean("app_lock", false)
    fun setAppLock(c: Context, v: Boolean) = p(c).edit().putBoolean("app_lock", v).apply()
    /** App language tag ("" = follow the phone). */
    fun lang(c: Context): String = p(c).getString("lang", "") ?: ""
    fun setLang(c: Context, v: String) = p(c).edit().putString("lang", v).apply()

    /** App theme: SYSTEM (follow the phone), LIGHT or DARK. */
    fun theme(c: Context): String = p(c).getString("theme", "SYSTEM") ?: "SYSTEM"
    fun setTheme(c: Context, v: String) = p(c).edit().putString("theme", v).apply()
    /** How the full-size live picture is scaled, per recorder and channel: AUTO, R169, R43 or FILL. */
    fun scale(c: Context, deviceId: String, ch: Int): String = p(c).getString("scale/$deviceId/$ch", "AUTO") ?: "AUTO"
    fun setScale(c: Context, deviceId: String, ch: Int, v: String) = p(c).edit().putString("scale/$deviceId/$ch", v).apply()
    /** Default stream of the full-size live view and of playback: sub stream (SD, saves data) unless the user picks HD in the view. */
    fun defaultSd(c: Context) = p(c).getBoolean("default_sd", true)
    fun setDefaultSd(c: Context, v: Boolean) = p(c).edit().putBoolean("default_sd", v).apply()
}

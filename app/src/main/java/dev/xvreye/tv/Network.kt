package dev.xvreye.tv

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.xvreye.tv.net.DvripError
import dev.xvreye.tv.net.Session
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** What the phone is connected to right now. [ssid] is null when not on Wi-Fi or when Android hides it (no location permission or location off). */
data class NetState(val wifi: Boolean = false, val ssid: String? = null, val vpn: Boolean = false, val mobile: Boolean = false)

/** When an address may be used: always, only on a named Wi-Fi network, only while a VPN is active, or only on mobile data (no Wi-Fi). */
enum class AddrKind { ALWAYS, WIFI, VPN, MOBILE }

data class Address(val label: String, val host: String, val port: Int = 34567, val kind: AddrKind = AddrKind.ALWAYS, val ssid: String = "")

fun Address.matches(n: NetState): Boolean = when (kind) {
    AddrKind.ALWAYS -> true
    AddrKind.VPN -> n.vpn
    AddrKind.MOBILE -> n.mobile
    AddrKind.WIFI -> n.wifi && ssid.isNotBlank() && n.ssid == ssid     // SSIDs are case-sensitive
}

/** An address to try. [matched] = its rule fits the current network (otherwise it is a last-resort attempt with a short timeout). */
data class Candidate(val address: Address, val matched: Boolean)

/**
 * Order in which the addresses of one recorder are tried: addresses whose rule fits the network first, in the user's order, but addresses that
 * failed recently go behind the others of their group; non-matching addresses come last. Pure function (unit tested).
 */
fun candidates(addresses: List<Address>, state: NetState, recentlyFailed: Set<Address> = emptySet()): List<Candidate> {
    val (match, rest) = addresses.partition { it.matches(state) }
    fun order(l: List<Address>) = l.filter { it !in recentlyFailed } + l.filter { it in recentlyFailed }
    return order(match).map { Candidate(it, true) } + order(rest).map { Candidate(it, false) }
}

/** Network awareness: current [NetState], the address each recorder was last reached on, and recently failed addresses. */
object Net {
    var state by mutableStateOf(NetState())
        private set
    /** Recorder id -> address of the last successful connection (for the UI). */
    val used = mutableStateMapOf<String, Address>()
    private val failed = HashMap<Address, Long>()
    private const val FAIL_MEMORY_MS = 30_000L
    private var app: Context? = null
    private var cm: ConnectivityManager? = null
    private val main = Handler(Looper.getMainLooper())
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = post()
        override fun onLost(network: Network) = post()
        override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) = post()
    }
    private fun post() { main.post { refresh() } }

    fun init(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        cm = app!!.getSystemService(ConnectivityManager::class.java)
        refresh()
    }

    /** Start / stop listening to network changes (call from onStart / onStop). */
    fun start() { runCatching { cm?.registerNetworkCallback(NetworkRequest.Builder().build(), callback) }; refresh() }
    fun stop() { runCatching { cm?.unregisterNetworkCallback(callback) } }

    fun hasLocationPermission(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    fun refresh() {
        val c = app ?: return; val m = cm ?: return
        var vpn = false; var wifi = false; var cell = false
        for (n in m.allNetworks) {
            val caps = m.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpn = true
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) cell = true
        }
        val ssid = if (wifi) runCatching {
            val s = c.getSystemService(WifiManager::class.java).connectionInfo?.ssid
            if (s == null || s == WifiManager.UNKNOWN_SSID || s == "<unknown ssid>") null else s.removeSurrounding("\"")
        }.getOrNull() else null
        state = NetState(wifi = wifi, ssid = ssid, vpn = vpn, mobile = cell && !wifi)
    }

    fun markFailed(a: Address) { synchronized(failed) { failed[a] = System.currentTimeMillis() } }
    fun markOk(d: Device, a: Address) { synchronized(failed) { failed.remove(a) }; main.post { used[d.id] = a } }
    fun recentlyFailed(): Set<Address> = synchronized(failed) {
        val now = System.currentTimeMillis(); failed.entries.removeAll { now - it.value > FAIL_MEMORY_MS }; failed.keys.toSet()
    }
}

/**
 * Open a DVRIP session using the first address of this recorder that works on the current network. A recorder that answers but refuses the
 * login (wrong password, no right) ends the search at once: trying other addresses would not help.
 */
fun Device.connect(): Session {
    var last: IOException? = null
    for ((a, matched) in candidates(addresses, Net.state, Net.recentlyFailed())) {
        try {
            val s = Session(a.host, a.port, user, password, if (matched) 3500 else 2000)
            Net.markOk(this, a); return s
        } catch (e: DvripError) { Net.markOk(this, a); throw e }
        catch (e: IOException) { Net.markFailed(a); last = e }
    }
    throw last ?: IOException("brak adresu")
}

/** Result of [probe]: the address that answered and the connect time. */
data class Reach(val address: Address, val ms: Long, val matched: Boolean)

/** Cheap reachability check (TCP connect only, no login, so it uses no recorder session). */
fun Device.probe(timeoutMs: Int = 2000): Reach? {
    for ((a, matched) in candidates(addresses, Net.state, Net.recentlyFailed())) {
        val t0 = System.currentTimeMillis()
        try { Socket().use { it.connect(InetSocketAddress(a.host, a.port), timeoutMs) }; return Reach(a, System.currentTimeMillis() - t0, matched) }
        catch (_: IOException) { Net.markFailed(a) }
    }
    return null
}

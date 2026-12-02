package dev.xvreye.tv

import dev.xvreye.tv.net.FrameParser
import dev.xvreye.tv.net.G711
import dev.xvreye.tv.Address
import dev.xvreye.tv.AddrKind
import dev.xvreye.tv.NetState
import dev.xvreye.tv.candidates
import dev.xvreye.tv.net.sofiaHash
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DvripTest {
    private fun iframe(payload: ByteArray, ts: Int): ByteArray =
        ByteBuffer.allocate(16 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf(0, 0, 1, 0xFC.toByte())).put(byteArrayOf(0, 0, 0, 0)).putInt(ts).putInt(payload.size).put(payload).array()

    private fun pframe(payload: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf(0, 0, 1, 0xFD.toByte())).putInt(payload.size).put(payload).array()

    @Test fun parserSplitsFramesAcrossArbitraryChunksAndReadsTimestamp() {
        // 2026-11-09 12:34:56 packed as the recorder does
        val ts = ((26 shl 26) or (11 shl 22) or (9 shl 17) or (12 shl 12) or (34 shl 6) or 56)
        val stream = iframe(byteArrayOf(0, 0, 0, 1, 0x67, 1, 2, 3), ts) + pframe(byteArrayOf(9, 9, 9)) + pframe(byteArrayOf(8))
        val got = mutableListOf<Triple<Int, Int, String?>>()
        val p = FrameParser { t, _, _, len, time -> got += Triple(t, len, time?.toString()) }
        stream.toList().chunked(5).forEach { p.feed(it.toByteArray()) }
        assertEquals(listOf(0xFC, 0xFD, 0xFD), got.map { it.first })
        assertEquals(listOf(24, 11, 9), got.map { it.second })
        assertEquals("2026-11-09T12:34:56", got[0].third)
    }

    @Test fun parserSkipsGarbageBeforeFrame() {
        val got = mutableListOf<Int>()
        val p = FrameParser { t, _, _, _, _ -> got += t }
        p.feed(byteArrayOf(5, 5, 5, 5, 5, 5, 5, 5, 5) + pframe(byteArrayOf(1, 2)))
        assertEquals(listOf(0xFD), got)
    }

    @Test fun g711MatchesPythonTables() {
        // values from xmeye_dvrip._alaw / _ulaw
        assertEquals(PY_ALAW.toList(), listOf(0, 1, 0x55, 0x80, 0xD5, 0xFF).map { G711.alawTable[it].toInt() })
        assertEquals(PY_ULAW.toList(), listOf(0, 1, 0x55, 0x80, 0xD5, 0xFF).map { G711.ulawTable[it].toInt() })
    }

    @Test fun aacConfigFor8kMono() {
        assertArrayEquals(byteArrayOf(0x15, 0x88.toByte()), G711.aacConfig(8000))
    }

    private val home = Address("Dom", "192.168.1.10", kind = AddrKind.WIFI, ssid = "HomeNet")
    private val vpn = Address("VPN", "10.8.0.5", kind = AddrKind.VPN)
    private val any = Address("Zawsze", "nvr.example.org")
    private val all = listOf(home, vpn, any)

    @Test fun addressRulesPickByNetwork() {
        fun first(n: NetState) = candidates(all, n).map { it.address.label to it.matched }
        // on the named Wi-Fi: Dom, then the always-address; the VPN address does not match and goes last as a fallback
        assertEquals(listOf("Dom" to true, "Zawsze" to true, "VPN" to false), first(NetState(wifi = true, ssid = "HomeNet")))
        // another Wi-Fi with VPN on: VPN first (list order), then Zawsze; Dom is only a last-resort attempt
        assertEquals(listOf("VPN" to true, "Zawsze" to true, "Dom" to false), first(NetState(wifi = true, ssid = "Other", vpn = true)))
        // SSID hidden by Android: the Wi-Fi rule must NOT match
        assertEquals(false, candidates(all, NetState(wifi = true, ssid = null)).first { it.address == home }.matched)
        // SSIDs are case-sensitive
        assertEquals(false, candidates(all, NetState(wifi = true, ssid = "homenet")).first { it.address == home }.matched)
        // mobile data only
        assertEquals(listOf("Zawsze" to true, "Dom" to false, "VPN" to false), first(NetState(mobile = true)))
    }

    @Test fun recentlyFailedAddressGoesBehindItsGroup() {
        val order = candidates(all, NetState(wifi = true, ssid = "HomeNet", vpn = true), recentlyFailed = setOf(home)).map { it.address.label }
        assertEquals(listOf("VPN", "Zawsze", "Dom"), order)   // Dom matched but failed lately: after the other matching ones
    }

    @Test fun sofiaHashMatchesPythonClient() {
        assertEquals(EXPECTED_EMPTY, sofiaHash(""))
    }
    companion object {
        val PY_ALAW = intArrayOf(-5504, -5248, -8, 5504, 8, 848)
        val PY_ULAW = intArrayOf(-32124, -31100, -716, 32124, 716, 0)
        const val EXPECTED_EMPTY = "tlJwpbo6" }
}

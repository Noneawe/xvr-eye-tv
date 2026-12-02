package dev.xvreye.tv.net

/** G.711 decoding and the little DVRIP audio-frame facts the clip writer needs (codes as in docs/protocol: 14 = G711A, 10 = G711U). */
object G711 {
    private fun alaw(v: Int): Int {
        val a = v xor 0x55
        var t = (a and 0x0F) shl 4
        val seg = (a and 0x70) shr 4
        t = if (seg == 0) t + 8 else (t + 0x108) shl (seg - 1)
        return if (a and 0x80 != 0) t else -t
    }

    private fun ulaw(v: Int): Int {
        val u = v.inv() and 0xFF
        val t = (((u and 0x0F) shl 3) + 0x84) shl ((u and 0x70) shr 4)
        return if (u and 0x80 != 0) 0x84 - t else t - 0x84
    }

    val alawTable = ShortArray(256) { alaw(it).toShort() }
    val ulawTable = ShortArray(256) { ulaw(it).toShort() }

    /** DVRIP audio frame (prefix `00 00 01 FA`): codec byte at +4, sample-rate index at +5, payload from +8. -> 16-bit little-endian PCM, or null. */
    fun decodeFrame(d: ByteArray, off: Int, len: Int): Pair<Int, ByteArray>? {
        val table = when (d[off + 4].toInt() and 255) { 14 -> alawTable; 10 -> ulawTable; else -> return null }
        val rates = intArrayOf(4000, 8000, 11025, 16000, 20000, 22050, 32000, 44100, 48000)
        val idx = d[off + 5].toInt() and 255
        if (idx !in 1..rates.size || len <= 8) return null
        val n = len - 8
        val pcm = ByteArray(n * 2)
        for (i in 0 until n) { val s = table[d[off + 8 + i].toInt() and 255].toInt(); pcm[2 * i] = s.toByte(); pcm[2 * i + 1] = (s shr 8).toByte() }
        return rates[idx - 1] to pcm
    }

    /** AAC-LC AudioSpecificConfig (2 bytes) for a mono stream; null if the rate has no standard index here. */
    fun aacConfig(rate: Int): ByteArray? {
        val idx = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000).indexOf(rate)
        if (idx < 0) return null
        val v = (2 shl 11) or (idx shl 7) or (1 shl 3)
        return byteArrayOf((v shr 8).toByte(), v.toByte())
    }
}

package pl.safegps.app

import java.nio.ByteBuffer

/** Compact transport of an unchanged signed packet. */
object DataSmsCodec {
    const val PORT = 49321
    private const val HEADER = 50
    const val MAX_BYTES = 120
    private val kinds = listOf("ACK", "GPS", "LOC", "ERR", "STOP", "OK", "LOH")
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun bytes(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    fun encode(p: PairProtocol.Packet): ByteArray? {
        if (PairProtocol.parse(p.encode(), p.time) != p || p.payload.any { it.code !in 33..126 }) return null
        val payload = p.payload.toByteArray(Charsets.US_ASCII)
        if (HEADER + payload.size > MAX_BYTES) return null
        return try {
            ByteBuffer.allocate(HEADER + payload.size)
                .put(0x53.toByte()).put(kinds.indexOf(p.kind).toByte())
                .put(bytes(p.id)).put(bytes(p.nonce)).putLong(p.time)
                .put(bytes(p.signature)).put(payload).array()
        } catch (_: Exception) { null }
    }

    fun decode(raw: ByteArray, now: Long): PairProtocol.Packet? {
        if (raw.size !in (HEADER + 1)..MAX_BYTES) return null
        return try {
            val b = ByteBuffer.wrap(raw)
            if (b.get() != 0x53.toByte()) return null
            val kind = kinds.getOrNull(b.get().toInt()) ?: return null
            val id = ByteArray(12).also { b.get(it) }
            val nonce = ByteArray(12).also { b.get(it) }
            val time = b.long
            val sig = ByteArray(16).also { b.get(it) }
            val payload = ByteArray(b.remaining()).also { b.get(it) }
            if (payload.any { (it.toInt() and 255) !in 33..126 }) return null
            val p = PairProtocol.Packet(kind, hex(id), hex(nonce), time, String(payload, Charsets.US_ASCII), hex(sig))
            PairProtocol.parse(p.encode(), now)
        } catch (_: Exception) { null }
    }
}

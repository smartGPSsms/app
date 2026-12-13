import pl.safegps.app.PairProtocol as P
import pl.safegps.app.DataSmsCodec as C
import pl.safegps.app.SmsMode
import pl.safegps.app.SmsChannel

fun main() {
    val now = 1800000000L
    val id = P.randomHex(12); val nonce = P.randomHex(12); val key = P.randomHex(32)
    val payloads = listOf("ACK" to "-", "ACK" to P.modelPayload("X".repeat(60)),
        "GPS" to "-", "LOC" to "-89.123456,179.987654,100000,900,100", "LOH" to "52.123456,21.123456,10,2,70", "ERR" to "NO_FIX",
        "STOP" to "-", "OK" to "-")
    var count = 0
    fun test(ok: Boolean) { check(ok); count++ }
    for ((kind,payload) in payloads) {
        val packet = P.packet(kind,id,nonce,now,payload,key)
        val raw = C.encode(packet)!!
        test(raw.size <= C.MAX_BYTES)
        test(C.decode(raw,now) == packet)
        test(P.verify(C.decode(raw,now)!!,key))
        test(C.decode(raw,now+301) == null)
        test(C.decode(raw.copyOf(49),now) == null)
        val tampered = raw.copyOf().also { it[34] = (it[34].toInt() xor 1).toByte() }
        test(!P.verify(C.decode(tampered,now)!!,key))
    }
    test(SmsMode.read(null) == SmsMode.AUTO)
    test(SmsMode.AUTO.primary() == SmsChannel.DATA)
    test(SmsMode.AUTO.allows(SmsChannel.NORMAL))
    test(!SmsMode.DATA.allows(SmsChannel.NORMAL))
    test(!SmsMode.NORMAL.allows(SmsChannel.DATA))
    test(P.allows("SHARE","OK") && !P.allows("PENDING","OK"))
    test(P.allows("VIEW", "LOH") && !P.allows("SHARE", "LOH"))
    test(P.parse(P.packet("LOH",id,nonce,now,"bad",key).encode(),now) == null)
    println("$count assertions passed")
}

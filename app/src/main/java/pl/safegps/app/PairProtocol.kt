package pl.safegps.app

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object PairProtocol {
    const val INVITE_TTL = 900L
    const val INVITE_PAGE = "https://smartgpssms.github.io/app/"
    private const val APP_LINK = "safegps://pair/open?token="
    const val MESSAGE_TTL = 300L
    data class Invite(val id: String, val key: String, val number: String, val expires: Long, val modelAck: Boolean = false) {
        fun encode() = "${if (modelAck) "SG3PAIR" else "SG2PAIR"}|$id|$key|$number|$expires"
    }
    data class Packet(val kind: String, val id: String, val nonce: String, val time: Long, val payload: String, val signature: String) {
        fun unsigned() = "SG2 $kind $id $nonce $time $payload"
        fun encode() = "${unsigned()} $signature"
    }
    data class Fix(val latitude: Double, val longitude: Double, val accuracy: Int, val age: Long, val battery: Int)
    fun allows(role: String, kind: String): Boolean = when (role) {
        "PENDING" -> kind == "ACK"
        "VIEW" -> kind in setOf("LOC", "LOH", "ERR", "STOP")
        "SHARE" -> kind in setOf("GPS", "STOP", "OK")
        else -> false
    }
    fun now() = System.currentTimeMillis() / 1000
    fun randomHex(bytes: Int) = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun hex(s: String, n: Int) = s.length == n && s.all { it in '0'..'9' || it in 'a'..'f' }
    fun validNumber(n: String) = Regex("^\\+[1-9][0-9]{6,14}$").matches(n)
    fun parseInvite(s: String, now: Long): Invite? {
        if (s.length > 200) return null
        val a = s.split('|'); if (a.size != 5 || a[0] !in setOf("SG2PAIR", "SG3PAIR")) return null
        val expiry = a[4].toLongOrNull() ?: return null
        if (!hex(a[1], 24) || !hex(a[2], 64) || !validNumber(a[3]) || expiry !in now..(now + INVITE_TTL + 60)) return null
        return Invite(a[1], a[2], a[3], expiry, a[0] == "SG3PAIR")
    }
    // The URL fragment is not transmitted to the web server.
    fun inviteUrl(invite: Invite): String =
        INVITE_PAGE + "#invite=" + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(invite.encode().toByteArray(Charsets.UTF_8))

    fun parseInviteInput(raw: String, now: Long): Invite? {
        val token = when {
            raw.startsWith(INVITE_PAGE + "#invite=") -> raw.removePrefix(INVITE_PAGE + "#invite=")
            raw.startsWith(APP_LINK) -> raw.removePrefix(APP_LINK)
            else -> return parseInvite(raw, now)
        }
        if (!Regex("^[A-Za-z0-9_-]{1,270}$").matches(token)) return null
        return try {
            val bytes = java.util.Base64.getUrlDecoder().decode(token)
            if (java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != token) return null
            parseInvite(String(bytes, Charsets.UTF_8), now)
        } catch (_: IllegalArgumentException) { null }
    }

    // Optional authenticated model label. Legacy invitations keep the original "-" ACK.
    fun modelPayload(model: String): String {
        val clean = model.replace(Regex("[^A-Za-z0-9 ._-]"), " ").trim()
            .replace(Regex(" +"), "_").take(60).trim('_')
        return if (clean.isBlank()) "-" else "M_" + clean
    }
    fun ackModel(payload: String): String? =
        if (Regex("^M_[A-Za-z0-9._-]{1,60}$").matches(payload))
            payload.removePrefix("M_").replace('_', ' ').trim().takeIf { it.isNotBlank() }
        else null
    private fun sign(s: String, key: String): String {
        val raw = key.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val mac = Mac.getInstance("HmacSHA256"); mac.init(SecretKeySpec(raw, "HmacSHA256"))
        return mac.doFinal(s.toByteArray(Charsets.UTF_8)).take(16).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun packet(kind: String, id: String, nonce: String, time: Long, payload: String, key: String): Packet {
        val p = Packet(kind, id, nonce, time, payload, "")
        return p.copy(signature = sign(p.unsigned(), key))
    }
    fun parse(s: String, now: Long): Packet? {
        if (s.length > 350) return null
        val a = s.trim().split(' '); if (a.size != 7 || a[0] != "SG2") return null
        val t = a[4].toLongOrNull() ?: return null
        if (a[1] !in setOf("ACK", "GPS", "LOC", "ERR", "STOP", "OK", "LOH") || !hex(a[2], 24) || !hex(a[3], 24) || !hex(a[6], 32) || t !in (now - MESSAGE_TTL)..(now + 60)) return null
        if (a[1] in setOf("LOC", "LOH") && fix(a[5]) == null) return null
        if (a[1] == "ACK" && a[5] != "-" && ackModel(a[5]) == null) return null
        if (a[1] !in setOf("LOC", "LOH", "ERR", "ACK") && a[5] != "-") return null
        if (a[1] == "ERR" && a[5] !in setOf("NO_FIX", "UNAVAILABLE", "BUSY")) return null
        return Packet(a[1], a[2], a[3], t, a[5], a[6])
    }
    fun verify(p: Packet, key: String): Boolean = hex(key, 64) && MessageDigest.isEqual(sign(p.unsigned(), key).toByteArray(), p.signature.toByteArray())
    fun fix(payload: String): Fix? {
        val a = payload.split(','); if (a.size != 5) return null
        val lat = a[0].toDoubleOrNull() ?: return null; val lon = a[1].toDoubleOrNull() ?: return null
        val acc = a[2].toIntOrNull() ?: return null; val age = a[3].toLongOrNull() ?: return null; val bat = a[4].toIntOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0 || acc !in -1..100000 || age !in 0..900 || bat !in -1..100) return null
        return Fix(lat, lon, acc, age, bat)
    }
}

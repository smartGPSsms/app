package pl.safegps.app

import java.security.MessageDigest
import java.security.SecureRandom

object Protocol {
    enum class Command { GPS, STATUS, PING }
    private val pattern = Regex("^(GPS|STATUS|PING) ([A-Fa-f0-9]{32})$")
    fun parse(body: String, token: String): Command? {
        if (body.length > 64 || token.length != 32) return null
        val m = pattern.matchEntire(body.trim()) ?: return null
        if (!MessageDigest.isEqual(m.groupValues[2].uppercase().toByteArray(), token.toByteArray())) return null
        return Command.valueOf(m.groupValues[1])
    }
    fun newToken(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02X".format(it.toInt() and 255) }
    fun validNumber(number: String) = Regex("^\\+[1-9][0-9]{6,14}$").matches(number)
    fun allowedTime(now: Long, last: Long): Boolean = last == 0L || now - last >= 60_000L
}

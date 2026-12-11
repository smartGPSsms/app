package pl.safegps.app

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class Config(context: Context) {
    private val p = context.getSharedPreferences("parent_config", Context.MODE_PRIVATE)
    val configured get() = p.contains("pinHash")
    val enabled get() = p.getBoolean("enabled", false)
    val token get() = p.getString("token", "")!!
    val numbers get() = p.getStringSet("numbers", emptySet())!!.toSet()
    val revision get() = p.getLong("revision", 0)
    val lastRequest get() = p.getLong("lastRequest", 0)
    val event get() = p.getString("event", "Brak zapytan")!!
    private fun encode(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun decode(s: String) = Base64.decode(s, Base64.NO_WRAP)
    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
    }
    fun create(pin: String): Boolean {
        if (configured || !Regex("[0-9]{6,12}").matches(pin)) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return p.edit().putString("salt", encode(salt)).putString("pinHash", encode(hash(pin, salt))).putString("token", Protocol.newToken()).commit()
    }
    fun verify(pin: String): Boolean {
        if (!configured || !Regex("[0-9]{6,12}").matches(pin)) return false
        val now = System.currentTimeMillis()
        if (now < p.getLong("lockedUntil", 0)) return false
        val ok = MessageDigest.isEqual(hash(pin, decode(p.getString("salt", "")!!)), decode(p.getString("pinHash", "")!!))
        val attempts = p.getInt("attempts", 0) + 1
        p.edit().putInt("attempts", if (ok || attempts >= 5) 0 else attempts).putLong("lockedUntil", if (!ok && attempts >= 5) now + 60_000 else 0).commit()
        return ok
    }
    fun save(numbers: Set<String>, enabled: Boolean, rotate: Boolean): Boolean {
        if (!configured || numbers.size > 5 || numbers.any { !Protocol.validNumber(it) } || (enabled && numbers.isEmpty())) return false
        val e = p.edit().putStringSet("numbers", numbers).putBoolean("enabled", enabled).putLong("revision", revision + 1)
        if (rotate) e.putString("token", Protocol.newToken())
        return e.commit()
    }
    fun markRequest(now: Long) = p.edit().putLong("lastRequest", now).commit()
    fun record(message: String) { p.edit().putString("event", message).apply() }
}

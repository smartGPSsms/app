package pl.safegps.app

import android.content.Context
import org.json.JSONObject

/** All writes occur on the main thread (activity, receiver, job). No location history. */
class PairStore(context: Context) {
    val prefs = context.getSharedPreferences("pairs_v2", Context.MODE_PRIVATE)
    data class Pair(val id: String, val key: String, val role: String, val number: String, val name: String,
                    val expires: Long = 0, val lastRequest: Long = 0, val outstanding: String = "", val requested: Long = 0,
                    val result: String = "", val resultTime: Long = 0, val event: String = "", val ownNumber: String = "", val modelAck: Boolean = false)
    var ownNumber: String
        get() = prefs.getString("ownNumber", "")!!
        set(value) { prefs.edit().putString("ownNumber", value).apply() }
    fun get(id: String): Pair? { return try {
        val j = JSONObject(prefs.getString("p_$id", null) ?: return null)
        Pair(id, j.getString("key"), j.getString("role"), j.getString("number"), j.getString("name"), j.optLong("expires"), j.optLong("lastRequest"), j.optString("outstanding"), j.optLong("requested"), j.optString("result"), j.optLong("resultTime"), j.optString("event"), j.optString("ownNumber"), j.optBoolean("modelAck"))
    } catch (_: Exception) { null } }
    fun all() = prefs.all.keys.filter { it.startsWith("p_") }.mapNotNull { get(it.removePrefix("p_")) }.sortedBy { it.name }
    fun save(p: Pair): Boolean {
        val j = JSONObject().put("key", p.key).put("role", p.role).put("number", p.number).put("name", p.name).put("expires", p.expires).put("lastRequest", p.lastRequest).put("outstanding", p.outstanding).put("requested", p.requested).put("result", p.result).put("resultTime", p.resultTime).put("event", p.event).put("ownNumber", p.ownNumber).put("modelAck", p.modelAck)
        return prefs.edit().putString("p_${p.id}", j.toString()).commit()
    }
    fun remove(id: String): Boolean = prefs.edit().remove("p_$id").putBoolean("revoked_$id", true).commit()
    fun revoked(id: String) = prefs.getBoolean("revoked_$id", false)
    // Deduplication survives app restarts, bounded by the signed message freshness window.
    fun consume(p: Pair, packet: PairProtocol.Packet, now: Long): Boolean {
        val k = "seen_${p.id}_${packet.nonce}"
        if (prefs.contains(k)) return false
        val e = prefs.edit()
        for ((key, value) in prefs.all) if (key.startsWith("seen_") && value is Long && value < now - 420) e.remove(key)
        return e.putLong(k, now).putString("p_${p.id}", JSONObject(prefs.getString("p_${p.id}", "{}")!!).put("lastRequest", now).put("event", "Otrzymano zapytanie o położenie").toString()).commit()
    }
}

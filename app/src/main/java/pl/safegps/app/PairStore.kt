package pl.safegps.app

import android.content.Context
import org.json.JSONObject
import org.json.JSONArray

/** All writes occur on the main thread (activity, receiver, job). No location history. */
class PairStore(context: Context) {
    val prefs = context.getSharedPreferences("pairs_v2", Context.MODE_PRIVATE)
    data class Pair(val id: String, val key: String, val role: String, val number: String, val name: String,
                    val expires: Long = 0, val lastRequest: Long = 0, val outstanding: String = "", val requested: Long = 0,
                    val result: String = "", val resultTime: Long = 0, val event: String = "", val ownNumber: String = "", val modelAck: Boolean = false, val lastChannel: String = "")
    var smsMode: SmsMode
        get() = SmsMode.read(prefs.getString("sms_mode", null))
        set(value) { prefs.edit().putString("sms_mode", value.name).apply() }

    // Activity metadata only, no location coordinates or message bodies.
    private fun history(): JSONArray = try {
        JSONArray(prefs.getString("sharing_history", "[]") ?: "[]")
    } catch (_: Exception) { JSONArray() }

    fun audit(p: Pair, event: String) {
        val old = history()
        val updated = JSONArray().put(JSONObject().put("time", PairProtocol.now()).put("name", p.name)
            .put("number", p.number).put("event", event))
        for (i in 0 until minOf(old.length(), 49)) updated.put(old.optJSONObject(i))
        prefs.edit().putString("sharing_history", updated.toString()).commit()
    }

    fun activityHistory(): List<String> {
        val arr = history()
        return (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            val time = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.optLong("time") * 1000))
            "$time · ${item.optString("name")} (${item.optString("number")})\n${item.optString("event")}"
        }
    }

    fun seen(p: Pair, nonce: String) = prefs.contains("seen_${p.id}_$nonce")

    var ownNumber: String
        get() = prefs.getString("ownNumber", "")!!
        set(value) { prefs.edit().putString("ownNumber", value).apply() }
    fun get(id: String): Pair? { return try {
        val j = JSONObject(prefs.getString("p_$id", null) ?: return null)
        Pair(id, j.getString("key"), j.getString("role"), j.getString("number"), j.getString("name"), j.optLong("expires"), j.optLong("lastRequest"), j.optString("outstanding"), j.optLong("requested"), j.optString("result"), j.optLong("resultTime"), j.optString("event"), j.optString("ownNumber"), j.optBoolean("modelAck"), j.optString("lastChannel"))
    } catch (_: Exception) { null } }
    fun all() = prefs.all.keys.filter { it.startsWith("p_") }.mapNotNull { get(it.removePrefix("p_")) }.sortedBy { it.name }
    fun save(p: Pair): Boolean {
        val j = JSONObject().put("key", p.key).put("role", p.role).put("number", p.number).put("name", p.name).put("expires", p.expires).put("lastRequest", p.lastRequest).put("outstanding", p.outstanding).put("requested", p.requested).put("result", p.result).put("resultTime", p.resultTime).put("event", p.event).put("ownNumber", p.ownNumber).put("modelAck", p.modelAck).put("lastChannel", p.lastChannel)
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

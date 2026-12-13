package pl.safegps.app

import android.content.Context
import org.json.JSONObject
import org.json.JSONArray

/** Main-thread writes; history only on VIEW and only for explicitly authorized LOH responses. */
class PairStore(context: Context) {
    val prefs = context.getSharedPreferences("pairs_v2", Context.MODE_PRIVATE)
    data class Pair(val id: String, val key: String, val role: String, val number: String, val name: String,
                    val expires: Long = 0, val lastRequest: Long = 0, val outstanding: String = "", val requested: Long = 0,
                    val result: String = "", val resultTime: Long = 0, val event: String = "", val ownNumber: String = "", val modelAck: Boolean = false, val lastChannel: String = "", val allowHistory: Boolean = false, val historyConsentReviewed: Boolean = false, val autoFallbackFor: String = "", val fallbackSentFor: String = "")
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

    // Local, bounded diagnostic codes only; never save SMS body, coordinates, keys or numbers.
    fun diagnostic(event: String) {
        val old = try { JSONArray(prefs.getString("transport_diagnostics", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val fresh = JSONArray().put(java.text.DateFormat.getDateTimeInstance().format(java.util.Date()) + " · " + event)
        for (i in 0 until minOf(old.length(), 59)) fresh.put(old.optString(i))
        prefs.edit().putString("transport_diagnostics", fresh.toString()).apply()
    }
    fun diagnostics(): List<String> {
        val arr = try { JSONArray(prefs.getString("transport_diagnostics", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        return (0 until arr.length()).map { arr.optString(it) }
    }

    fun seen(p: Pair, nonce: String) = prefs.contains("seen_${p.id}_$nonce")

    var ownNumber: String
        get() = prefs.getString("ownNumber", "")!!
        set(value) { prefs.edit().putString("ownNumber", value).apply() }
    fun get(id: String): Pair? { return try {
        val j = JSONObject(prefs.getString("p_$id", null) ?: return null)
        Pair(id, j.getString("key"), j.getString("role"), j.getString("number"), j.getString("name"), j.optLong("expires"), j.optLong("lastRequest"), j.optString("outstanding"), j.optLong("requested"), j.optString("result"), j.optLong("resultTime"), j.optString("event"), j.optString("ownNumber"), j.optBoolean("modelAck"), j.optString("lastChannel"), j.optBoolean("allowHistory"), j.optBoolean("historyConsentReviewed", j.optBoolean("allowHistory")), j.optString("autoFallbackFor"), j.optString("fallbackSentFor"))
    } catch (_: Exception) { null } }
    fun all() = prefs.all.keys.filter { it.startsWith("p_") }.mapNotNull { get(it.removePrefix("p_")) }.sortedBy { it.name }
    private fun json(p: Pair) = JSONObject().put("key", p.key).put("role", p.role).put("number", p.number).put("name", p.name).put("expires", p.expires).put("lastRequest", p.lastRequest).put("outstanding", p.outstanding).put("requested", p.requested).put("result", p.result).put("resultTime", p.resultTime).put("event", p.event).put("ownNumber", p.ownNumber).put("modelAck", p.modelAck).put("lastChannel", p.lastChannel).put("allowHistory", p.allowHistory).put("historyConsentReviewed", p.historyConsentReviewed).put("autoFallbackFor", p.autoFallbackFor).put("fallbackSentFor", p.fallbackSentFor)
    fun save(p: Pair): Boolean = prefs.edit().putString("p_${p.id}", json(p).toString()).commit()
    data class HistoryPoint(val nonce: String, val measured: Long, val received: Long, val fix: PairProtocol.Fix)
    companion object {
        const val HISTORY_LIMIT = 500
        const val HISTORY_DAYS = 90L
    }
    private fun rawLocations(id: String): JSONArray = try {
        JSONArray(prefs.getString("locations_$id", "[]") ?: "[]")
    } catch (_: Exception) { JSONArray() }
    private fun retained(id: String, now: Long): JSONArray {
        val old = rawLocations(id)
        val out = JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optLong("received") in (now - HISTORY_DAYS * 86400)..(now + 60) &&
                PairProtocol.fix(item.optString("payload")) != null && out.length() < HISTORY_LIMIT) out.put(item)
        }
        return out
    }
    fun locations(id: String): List<HistoryPoint> {
        if (get(id)?.role != "VIEW") return emptyList()
        val arr = retained(id, PairProtocol.now())
        if (arr.length() != rawLocations(id).length()) prefs.edit().putString("locations_$id", arr.toString()).apply()
        return (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            val fix = PairProtocol.fix(item.optString("payload")) ?: return@mapNotNull null
            HistoryPoint(item.optString("nonce"), item.optLong("measured"), item.optLong("received"), fix)
        }.sortedByDescending { it.measured }
    }
    fun clearLocations(id: String): Boolean {
        if (get(id)?.role != "VIEW") return false
        return prefs.edit().remove("locations_$id").commit()
    }
    fun saveResponse(p: Pair, packet: PairProtocol.Packet, channel: SmsChannel, now: Long): Boolean {
        val current = get(p.id)?.takeIf { it.role == "VIEW" && it.outstanding == packet.nonce } ?: return false
        if (packet.kind !in setOf("LOC", "LOH", "ERR") || now - current.requested !in 0..600) return false
        val fix = if (packet.kind == "ERR") null else PairProtocol.fix(packet.payload) ?: return false
        val next = current.copy(outstanding = "", result = if (fix != null) packet.payload else current.result,
            resultTime = if (fix != null) packet.time else current.resultTime,
            event = when (packet.kind) {
                "LOH" -> "Odebrano pozycję i zapisano historię"
                "LOC" -> "Odebrano pozycję (bez zgody na historię w odpowiedzi)"
                else -> "Brak nowej pozycji: " + when (packet.payload) { "NO_FIX" -> "GPS nie ustalił położenia"; "UNAVAILABLE" -> "lokalizacja niedostępna na drugim telefonie"; else -> "drugi telefon zajęty" }
            }, lastChannel = channel.name)
        val edit = prefs.edit().putString("p_${p.id}", json(next).toString())
        if (packet.kind == "LOH" && fix != null) {
            val old = retained(p.id, now)
            val out = JSONArray().put(JSONObject().put("nonce", packet.nonce).put("measured", packet.time - fix.age)
                .put("received", now).put("payload", packet.payload))
            for (i in 0 until old.length()) {
                val item = old.optJSONObject(i) ?: continue
                if (item.optString("nonce") != packet.nonce && out.length() < HISTORY_LIMIT) out.put(item)
            }
            edit.putString("locations_${p.id}", out.toString())
        }
        return edit.commit()
    }
    fun remove(id: String): Boolean = prefs.edit().remove("p_$id").remove("locations_$id").putBoolean("revoked_$id", true).commit()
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

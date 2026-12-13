package pl.safegps.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/** Main-thread transport policy. Location acquisition and consent checks remain in LocationJob. */
object SmsTransport {
    const val FALLBACK_SECONDS = 90L
    private data class Reply(val packet: PairProtocol.Packet, val created: Long)
    private val normalRequested = mutableMapOf<String, Long>()
    // Short-lived response in memory only, never persisted as location history.
    private val dataReplies = mutableMapOf<String, Reply>()
    private fun key(id: String, nonce: String) = "$id:$nonce"
    private fun prune() {
        val cutoff = PairProtocol.now() - PairProtocol.MESSAGE_TTL
        normalRequested.entries.removeAll { it.value < cutoff }
        dataReplies.entries.removeAll { it.value.created < cutoff }
    }
    fun forget(id: String) {
        normalRequested.keys.removeAll { it.startsWith("$id:") }
        dataReplies.keys.removeAll { it.startsWith("$id:") }
    }

    fun ackPayload(p: PairStore.Pair): String {
        val model = Build.MODEL.orEmpty().ifBlank { "Telefon" }
        val maker = Build.MANUFACTURER.orEmpty()
        val label = if (maker.isBlank() || model.startsWith(maker, ignoreCase = true)) model else "$maker $model"
        return if (p.modelAck) PairProtocol.modelPayload(label) else "-"
    }

    // Revocation is immediate locally. AUTO uses normal SMS for compatibility
    // with older installations and for the explicit termination message.
    fun sendStop(c: Context, p: PairStore.Pair, packet: PairProtocol.Packet): Boolean {
        val mode = PairStore(c).smsMode
        val channel = if (mode == SmsMode.DATA) SmsChannel.DATA else SmsChannel.NORMAL
        return Platform.send(c, p.number, -1, packet.encode(), channel)
    }

    private fun jobId(id: String) = 0x40000000 or (id.hashCode() and 0x3fffffff)
    fun cancelFallback(c: Context, id: String) {
        val scheduler = c.getSystemService(JobScheduler::class.java)
        val job = scheduler.getPendingJob(jobId(id))
        if (job?.extras?.getString("pair") == id) scheduler.cancel(jobId(id))
    }
    fun scheduleFallback(c: Context, p: PairStore.Pair): Boolean = try {
        val scheduler = c.getSystemService(JobScheduler::class.java)
        val id = jobId(p.id)
        val existing = scheduler.getPendingJob(id)
        if (existing != null && existing.extras.getString("pair") != p.id) false
        else {
            val extras = PersistableBundle().apply { putString("pair", p.id); putString("nonce", p.outstanding) }
            val job = JobInfo.Builder(id, ComponentName(c, SmsFallbackJob::class.java))
                .setMinimumLatency(FALLBACK_SECONDS * 1000)
                .setOverrideDeadline((FALLBACK_SECONDS + 30) * 1000)
                .setExtras(extras).build()
            scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
        }
    } catch (_: Exception) { false }

    fun sendRequest(c: Context, p: PairStore.Pair, packet: PairProtocol.Packet): String {
        val store = PairStore(c)
        val mode = store.smsMode
        val channel = mode.primary()
        val ok = Platform.send(c, p.number, -1, packet.encode(), channel)
        val label = if (packet.kind == "ACK") "Parowanie" else "Zapytanie"
        if (mode == SmsMode.AUTO) {
            if (!ok) {
                store.diagnostic("TX $label DATA: API odrzuciło wysyłkę; próba zwykłego SMS")
                val normal = Platform.send(c, p.number, -1, packet.encode(), SmsChannel.NORMAL)
                if (packet.kind == "ACK") store.get(p.id)?.let { store.save(it.copy(outstanding = "")) }
                return if (normal) "$label: zwykły SMS (fallback)" else "Nie udało się przekazać SMS"
            }
            val current = store.get(p.id)?.takeIf { it.outstanding == packet.nonce }
            if (current == null || !store.save(current.copy(autoFallbackFor = packet.nonce))) return "$label: Data SMS; nie udało się zapisać stanu fallbacku"
            val scheduled = scheduleFallback(c, p)
            store.diagnostic("TX $label DATA: przekazano do API; fallback ${if (scheduled) "zaplanowany" else "niezaplanowany przez system"}")
            return if (scheduled) "$label: Data SMS; fallback po braku odpowiedzi"
                else "$label: Data SMS; system nie zaplanował fallbacku"
        }
        store.diagnostic("TX $label ${channel.label}: ${if (ok) "przekazano do API" else "błąd API"}")
        return if (ok) "$label: ${channel.label}" else "Nie udało się przekazać SMS"
    }

    fun reply(c: Context, p: PairStore.Pair, sub: Int, packet: PairProtocol.Packet, incoming: SmsChannel): Boolean {
        prune()
        val store = PairStore(c)
        val mode = store.smsMode
        val k = key(p.id, packet.nonce)
        val alternate = normalRequested.remove(k) != null
        val channel = if (alternate && mode == SmsMode.AUTO) SmsChannel.NORMAL else incoming
        if (!mode.allows(channel) || !Platform.noticeReady(c)) return false
        if (channel == SmsChannel.DATA && mode == SmsMode.AUTO) dataReplies[k] = Reply(packet, PairProtocol.now())
        var sentVia = channel
        var sent = Platform.send(c, p.number, sub, packet.encode(), channel)
        if (!sent && channel == SmsChannel.DATA && mode == SmsMode.AUTO) {
            sentVia = SmsChannel.NORMAL
            dataReplies.remove(k)
            sent = Platform.send(c, p.number, sub, packet.encode(), sentVia)
        }
        val event = if (sent) "Odpowiedź ${packet.kind} przekazana: ${sentVia.label}" else "Błąd wysyłania odpowiedzi"
        store.diagnostic("TX ${packet.kind}: ${sentVia.label}; ${if (sent) "przekazano do API" else "błąd API"}")
        store.audit(p, event)
        store.get(p.id)?.takeIf { it.role == "SHARE" }?.let {
            store.save(it.copy(event = event, lastChannel = if (sent) sentVia.name else it.lastChannel))
        }
        return sent
    }

    // Same signed request, same nonce: do not acquire location again.
    fun duplicateNormal(c: Context, p: PairStore.Pair, sub: Int, request: PairProtocol.Packet) {
        prune()
        val store = PairStore(c)
        if (store.smsMode != SmsMode.AUTO || !Platform.noticeReady(c)) return
        val k = key(p.id, request.nonce)
        val cached = dataReplies.remove(k)
        if (cached == null) {
            // If acquisition has not finished, the original job may answer on NORMAL.
            normalRequested[k] = PairProtocol.now()
            return
        }
        if (cached.packet.kind in setOf("LOC", "LOH") && (!Platform.locationReady(c) || !Platform.locationOn(c))) return
        if (cached.packet.kind == "LOH" && !p.allowHistory) return
        if (!Platform.notice(c, false, "Ponowienie odpowiedzi dla ${p.name} (${p.number})")) return
        val sent = Platform.send(c, p.number, sub, cached.packet.encode(), SmsChannel.NORMAL)
        store.audit(p, if (sent) "Ponowiono odpowiedź zwykłym SMS (bez ponownej lokalizacji)" else "Nie udało się ponowić odpowiedzi")
        if (sent) store.get(p.id)?.takeIf { it.role == "SHARE" }?.let {
            store.save(it.copy(lastChannel = SmsChannel.NORMAL.name, event = "Ponowiono odpowiedź zwykłym SMS"))
        }
    }
}

class SmsFallbackJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.extras.getString("pair") ?: return false
        val nonce = params.extras.getString("nonce") ?: return false
        SmsFallback.run(this, id, nonce)
        return false
    }
    override fun onStopJob(params: JobParameters) = false
}

/** Both the scheduled job and the foreground timer use this one main-thread,
 * persisted guard. It never schedules a second location request or changes consent. */
object SmsFallback {
    fun due(p: PairStore.Pair, mode: SmsMode, nonce: String, now: Long): Boolean =
        mode == SmsMode.AUTO && p.role in setOf("VIEW", "SHARE") &&
            nonce.isNotBlank() && p.outstanding == nonce && p.autoFallbackFor == nonce &&
            p.fallbackSentFor != nonce && now - p.requested in SmsTransport.FALLBACK_SECONDS..PairProtocol.MESSAGE_TTL &&
            (p.role != "SHARE" || now <= p.expires)

    fun run(c: Context, id: String, nonce: String) {
        val store = PairStore(c)
        val p = store.get(id) ?: return
        val now = PairProtocol.now()
        if (!due(p, store.smsMode, nonce, now) || !Platform.smsReady(c)) return
        // Commit before sending: the UI timer and JobScheduler cannot both send.
        if (!store.save(p.copy(fallbackSentFor = nonce))) return
        val kind = if (p.role == "VIEW") "GPS" else "ACK"
        val payload = if (kind == "ACK") SmsTransport.ackPayload(p) else "-"
        val packet = PairProtocol.packet(kind, p.id, nonce, p.requested, payload, p.key)
        val ok = Platform.send(c, p.number, -1, packet.encode(), SmsChannel.NORMAL)
        store.diagnostic("TX fallback NORMAL: " + if (ok) "przekazano do API" else "błąd API")
        store.get(id)?.takeIf { it.outstanding == nonce }?.let {
            store.save(it.copy(outstanding = if (kind == "ACK") "" else nonce,
                event = if (ok) "Brak odpowiedzi Data SMS — wysłano zwykły SMS" else "Nie udało się wysłać awaryjnego SMS"))
        }
        // Do not cancel the running JobService here: its onStartJob returns false.
    }
}

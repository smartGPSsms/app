package pl.safegps.app

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import java.util.Locale

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val store = PairStore(context)
        // No contents, sender or timestamp of unrelated SMS retained. This counter records
        // only that Android invoked our receiver, independent of successful PDU parsing.
        val prefs = context.getSharedPreferences("receiver_diagnostics", Context.MODE_PRIVATE)
        prefs.edit().putLong("broadcast_count", prefs.getLong("broadcast_count", 0) + 1).apply()
        if (!Platform.has(context, android.Manifest.permission.RECEIVE_SMS)) {
            store.diagnostic("RX: odbiornik wywołany, brak uprawnienia RECEIVE_SMS"); return
        }
        try {
            receive(context, intent, store)
        } catch (_: Exception) {
            store.diagnostic("RX: wyjątek podczas obsługi wiadomości")
        }
    }

    private fun receive(context: Context, intent: Intent, store: PairStore) {
        val sms = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (_: Exception) {
            store.diagnostic("RX: Android przekazał niepoprawne PDU"); return
        }
        if (sms.isNullOrEmpty() || sms.any { it == null }) {
            store.diagnostic("RX: brak poprawnych części SMS"); return
        }
        val body = sms.joinToString("") { it.messageBody.orEmpty() }
        if (!body.trimStart().startsWith("SG2 ")) return
        store.diagnostic("RX zwykły SMS: odebrano pakiet SafeGPS (${sms.size} części)")
        val raw = sms.first().originatingAddress ?: run { store.diagnostic("RX: brak nadawcy"); return }
        if (sms.any { it.originatingAddress != raw }) { store.diagnostic("RX: niespójny nadawca części"); return }
        val country = context.getSystemService(TelephonyManager::class.java).networkCountryIso.orEmpty().ifBlank { "PL" }.uppercase(Locale.ROOT)
        val from = if (PairProtocol.validNumber(raw)) raw else PhoneNumberUtils.formatNumberToE164(raw, country)
            ?: run { store.diagnostic("RX: nie można znormalizować numeru"); return }
        val now = PairProtocol.now()
        val packet = PairProtocol.parse(body, now) ?: run { store.diagnostic("RX: odrzucono format lub czas wiadomości"); return }
        store.diagnostic("RX: rozpoznano typ ${packet.kind}")
        val p = store.get(packet.id) ?: run { store.diagnostic("RX ${packet.kind}: nieznane lub usunięte powiązanie"); return }
        if (!PairProtocol.allows(p.role, packet.kind)) { store.diagnostic("RX: typ niedozwolony dla roli"); return }
        if (!PairProtocol.verify(packet, p.key)) { store.diagnostic("RX: nieprawidłowy podpis"); return }
        if (p.role == "PENDING") {
            if (packet.kind == "ACK" && now <= p.expires && from != p.ownNumber) {
                val name = if (p.modelAck) PairProtocol.ackModel(packet.payload) ?: from else p.name
                val saved = store.save(p.copy(role = "VIEW", number = from, name = name, expires = 0, event = "Zaakceptowano zaproszenie"))
                store.diagnostic(if (saved) "RX ACK: potwierdzono parowanie" else "RX ACK: błąd zapisu parowania")
            } else store.diagnostic("RX ACK: zaproszenie wygasło lub nieprawidłowy nadawca")
            return
        }
        if (p.number != from) { store.diagnostic("RX: numer nadawcy niezgodny z parą"); return }
        if (packet.kind == "STOP") {
            val removed = store.remove(p.id)
            if (removed && p.role == "SHARE") store.audit(p, "Drugi telefon zakończył udostępnianie")
            store.diagnostic(if (removed) "RX STOP: zakończono parowanie" else "RX STOP: błąd zapisu"); return
        }
        if (p.role == "VIEW") {
            if (packet.kind in setOf("LOC", "LOH", "ERR")) {
                if (p.outstanding != packet.nonce || now - p.requested !in 0..600) {
                    store.diagnostic("RX: brak pasującego aktywnego żądania")
                } else if (store.saveResponse(p, packet, now)) {
                    store.diagnostic("RX ${packet.kind}: zapisano wynik" + if (packet.kind == "ERR") " · ${packet.payload}" else if (packet.kind == "LOH") " i historię" else " bez historii")
                } else store.diagnostic("RX: błąd zapisu wyniku")
            }
            return
        }
        if (p.role != "SHARE" || packet.kind != "GPS") return
        if (!Platform.has(context, android.Manifest.permission.SEND_SMS)) { store.diagnostic("GPS: brak uprawnienia do wysłania odpowiedzi"); return }
        if (!Platform.noticeReady(context)) { store.diagnostic("GPS: brak wymaganych powiadomień"); return }
        if (p.lastRequest != 0L && now - p.lastRequest < 60) { store.diagnostic("GPS: limit jednego zapytania na minutę"); return }
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(LocationJob.ID) != null || LocationJob.busy) { store.diagnostic("GPS: pomiar już w toku"); return }
        if (!store.consume(p, packet, now)) { store.diagnostic("GPS: duplikat lub błąd zapisu"); return }
        store.audit(p, "Otrzymano zapytanie o położenie: zwykły SMS")
        store.diagnostic("GPS: zaakceptowano żądanie")
        val sub = intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", intent.getIntExtra("subscription", -1))
        val extras = PersistableBundle().apply { putString("id", p.id); putString("from", from); putString("nonce", packet.nonce); putInt("sub", sub); putLong("requested", now) }
        val job = JobInfo.Builder(LocationJob.ID, ComponentName(context, LocationJob::class.java)).setOverrideDeadline(0).setExtras(extras).build()
        try {
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                store.diagnostic("GPS: błąd planowania zadania")
                store.get(p.id)?.let { store.save(it.copy(event = "Nie udało się zaplanować zapytania")) }
            } else store.diagnostic("GPS: zaplanowano pomiar")
        } catch (_: Exception) { store.diagnostic("GPS: system odrzucił zadanie"); store.get(p.id)?.let { store.save(it.copy(event = "System odrzucił zapytanie")) } }
    }
}

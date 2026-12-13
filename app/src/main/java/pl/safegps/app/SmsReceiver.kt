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
        val channel = when (intent.action) {
            Telephony.Sms.Intents.SMS_RECEIVED_ACTION -> SmsChannel.NORMAL
            Telephony.Sms.Intents.DATA_SMS_RECEIVED_ACTION -> SmsChannel.DATA
            else -> return
        }
        if (!Platform.has(context, android.Manifest.permission.RECEIVE_SMS)) return
        val sms = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (_: Exception) { return }
        if (sms.isNullOrEmpty()) return
        val store = PairStore(context)
        val raw = sms.first().originatingAddress ?: return
        if (sms.any { it.originatingAddress != raw }) return
        val country = context.getSystemService(TelephonyManager::class.java).networkCountryIso.orEmpty().ifBlank { "PL" }.uppercase(Locale.ROOT)
        val from = if (PairProtocol.validNumber(raw)) raw else PhoneNumberUtils.formatNumberToE164(raw, country) ?: return
        val now = PairProtocol.now()
        val body = if (channel == SmsChannel.NORMAL) sms.joinToString("") { it.messageBody.orEmpty() } else ""
        if (channel == SmsChannel.NORMAL && !body.trimStart().startsWith("SG2 ")) return
        store.diagnostic("RX ${channel.label}: odebrano pakiet SafeGPS")
        val packet = if (channel == SmsChannel.DATA) {
            if (sms.size != 1) { store.diagnostic("RX DATA: niepoprawna liczba części"); return }
            val bytes = sms.first().userData ?: run { store.diagnostic("RX DATA: brak danych"); return }
            DataSmsCodec.decode(bytes, now)
        } else PairProtocol.parse(body, now)
        if (packet == null) { store.diagnostic("RX ${channel.label}: odrzucono format lub czas wiadomości"); return }
        val p = store.get(packet.id) ?: run { store.diagnostic("RX: nieznane lub usunięte powiązanie"); return }
        if (!PairProtocol.allows(p.role, packet.kind)) { store.diagnostic("RX: typ niedozwolony dla roli"); return }
        if (!PairProtocol.verify(packet, p.key)) { store.diagnostic("RX: nieprawidłowy podpis"); return }
        // Authenticated termination remains accepted regardless of transport preference.
        if (packet.kind != "STOP" && !store.smsMode.allows(channel)) { store.diagnostic("RX: kanał niedozwolony przez ustawienia"); return }
        if (p.role == "PENDING") {
            if (packet.kind == "ACK" && now <= p.expires && from != p.ownNumber) {
                val name = if (p.modelAck) PairProtocol.ackModel(packet.payload) ?: from else p.name
                val saved = store.save(p.copy(role = "VIEW", number = from, name = name, expires = 0, event = "Zaakceptowano zaproszenie", lastChannel = channel.name))
                if (saved && channel == SmsChannel.DATA) {
                    val ok = PairProtocol.packet("OK", p.id, packet.nonce, now, "-", p.key)
                    Platform.send(context, from, -1, ok.encode(), channel)
                }
            }
            return
        }
        if (p.number != from) { store.diagnostic("RX: numer nadawcy niezgodny z parą"); return }
        if (packet.kind == "STOP") {
            if (store.remove(p.id)) {
                if (p.role == "SHARE") store.audit(p, "Drugi telefon zakończył udostępnianie")
                SmsTransport.cancelFallback(context, p.id)
                SmsTransport.forget(p.id)
            }
            return
        }
        if (p.role == "SHARE" && packet.kind == "OK") {
            if (p.outstanding == packet.nonce && now - p.requested in 0..PairProtocol.MESSAGE_TTL) {
                if (store.save(p.copy(outstanding = "", event = "Potwierdzono parowanie: ${channel.label}", lastChannel = channel.name)))
                    SmsTransport.cancelFallback(context, p.id)
            }
            return
        }
        if (p.role == "VIEW") {
            if (packet.kind in setOf("LOC", "LOH", "ERR")) {
                if (p.outstanding != packet.nonce || now - p.requested !in 0..600) {
                    store.diagnostic("RX ${packet.kind}: brak pasującego aktywnego żądania (duplikat, opóźnienie lub nowe żądanie)")
                } else if (store.saveResponse(p, packet, channel, now)) {
                    store.diagnostic("RX ${packet.kind}: zapisano wynik" + if (packet.kind == "ERR") " · ${packet.payload}" else if (packet.kind == "LOH") " i historię" else " bez historii")
                    SmsTransport.cancelFallback(context, p.id)
                } else store.diagnostic("RX ${packet.kind}: nie udało się zapisać wyniku")
            }
            return
        }
        if (p.role != "SHARE" || packet.kind != "GPS") return
        if (!Platform.smsReady(context) || !Platform.noticeReady(context)) { store.diagnostic("GPS: brak uprawnień SMS lub wymaganych powiadomień"); return }
        val sub = intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", intent.getIntExtra("subscription", -1))
        if (store.seen(p, packet.nonce)) {
            if (channel == SmsChannel.NORMAL) SmsTransport.duplicateNormal(context, p, sub, packet)
            return
        }
        if (p.lastRequest != 0L && now - p.lastRequest < 60) { store.diagnostic("GPS: limit jednego zapytania na minutę"); return }
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(LocationJob.ID) != null || LocationJob.busy) { store.diagnostic("GPS: pomiar już w toku"); return }
        if (!store.consume(p, packet, now)) return
        store.audit(p, "Otrzymano zapytanie o położenie: ${channel.label}")
        store.diagnostic("GPS: zaakceptowano żądanie i zaplanowano pomiar")
        val extras = PersistableBundle().apply { putString("id", p.id); putString("from", from); putString("nonce", packet.nonce); putInt("sub", sub); putLong("requested", now); putString("channel", channel.name) }
        val job = JobInfo.Builder(LocationJob.ID, ComponentName(context, LocationJob::class.java)).setOverrideDeadline(0).setExtras(extras).build()
        try { if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) store.get(p.id)?.let { store.save(it.copy(event = "Nie udało się zaplanować zapytania")) } } catch (_: Exception) { store.get(p.id)?.let { store.save(it.copy(event = "System odrzucił zapytanie")) } }
    }
}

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
        if (!Platform.smsReady(context)) return
        val sms = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (_: Exception) { return }
        if (sms.isNullOrEmpty()) return
        val raw = sms.first().originatingAddress ?: return
        if (sms.any { it.originatingAddress != raw }) return
        val country = context.getSystemService(TelephonyManager::class.java).networkCountryIso.orEmpty().ifBlank { "PL" }.uppercase(Locale.ROOT)
        val from = if (PairProtocol.validNumber(raw)) raw else PhoneNumberUtils.formatNumberToE164(raw, country) ?: return
        val now = PairProtocol.now()
        val packet = if (channel == SmsChannel.DATA) {
            if (sms.size != 1) return
            DataSmsCodec.decode(sms.first().userData ?: return, now)
        } else PairProtocol.parse(sms.joinToString("") { it.messageBody.orEmpty() }, now)
        if (packet == null) return
        val store = PairStore(context); val p = store.get(packet.id) ?: return
        if (!PairProtocol.allows(p.role, packet.kind) || !PairProtocol.verify(packet, p.key)) return
        // Authenticated termination remains accepted regardless of transport preference.
        if (packet.kind != "STOP" && !store.smsMode.allows(channel)) return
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
        if (p.number != from) return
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
            if (packet.kind in setOf("LOC", "ERR") && p.outstanding == packet.nonce && now - p.requested in 0..600) {
                if (store.save(p.copy(outstanding = "", result = if (packet.kind == "LOC") packet.payload else "", resultTime = if (packet.kind == "LOC") packet.time else 0, event = if (packet.kind == "LOC") "Odebrano pozycję" else "Brak pozycji: ${packet.payload}", lastChannel = channel.name)))
                    SmsTransport.cancelFallback(context, p.id)
            }
            return
        }
        if (p.role != "SHARE" || packet.kind != "GPS" || !Platform.noticeReady(context)) return
        val sub = intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", intent.getIntExtra("subscription", -1))
        if (store.seen(p, packet.nonce)) {
            if (channel == SmsChannel.NORMAL) SmsTransport.duplicateNormal(context, p, sub, packet)
            return
        }
        if (p.lastRequest != 0L && now - p.lastRequest < 60) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(LocationJob.ID) != null || LocationJob.busy) return
        if (!store.consume(p, packet, now)) return
        store.audit(p, "Otrzymano zapytanie o położenie: ${channel.label}")
        val extras = PersistableBundle().apply { putString("id", p.id); putString("from", from); putString("nonce", packet.nonce); putInt("sub", sub); putLong("requested", now); putString("channel", channel.name) }
        val job = JobInfo.Builder(LocationJob.ID, ComponentName(context, LocationJob::class.java)).setOverrideDeadline(0).setExtras(extras).build()
        try { if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) store.get(p.id)?.let { store.save(it.copy(event = "Nie udało się zaplanować zapytania")) } } catch (_: Exception) { store.get(p.id)?.let { store.save(it.copy(event = "System odrzucił zapytanie")) } }
    }
}

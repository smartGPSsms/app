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
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION || !Platform.smsReady(context)) return
        val sms = try { Telephony.Sms.Intents.getMessagesFromIntent(intent) } catch (_: Exception) { return }
        if (sms.isNullOrEmpty()) return
        val raw = sms.first().originatingAddress ?: return
        if (sms.any { it.originatingAddress != raw }) return
        val country = context.getSystemService(TelephonyManager::class.java).networkCountryIso.orEmpty().ifBlank { "PL" }.uppercase(Locale.ROOT)
        val from = if (PairProtocol.validNumber(raw)) raw else PhoneNumberUtils.formatNumberToE164(raw, country) ?: return
        val now = PairProtocol.now()
        val packet = PairProtocol.parse(sms.joinToString("") { it.messageBody.orEmpty() }, now) ?: return
        val store = PairStore(context); val p = store.get(packet.id) ?: return
        if (!PairProtocol.allows(p.role, packet.kind) || !PairProtocol.verify(packet, p.key)) return
        if (p.role == "PENDING") {
            if (packet.kind == "ACK" && now <= p.expires && from != p.ownNumber) {
                val name = if (p.modelAck) PairProtocol.ackModel(packet.payload) ?: from else p.name
                store.save(p.copy(role = "VIEW", number = from, name = name, expires = 0, event = "Zaakceptowano zaproszenie"))
            }
            return
        }
        if (p.number != from) return
        if (packet.kind == "STOP") { store.remove(p.id); return }
        if (p.role == "VIEW") {
            if (packet.kind in setOf("LOC", "ERR") && p.outstanding == packet.nonce && now - p.requested in 0..600) {
                store.save(p.copy(outstanding = "", result = if (packet.kind == "LOC") packet.payload else "", resultTime = if (packet.kind == "LOC") packet.time else 0, event = if (packet.kind == "LOC") "Odebrano pozycję" else "Brak pozycji: ${packet.payload}"))
            }
            return
        }
        if (p.role != "SHARE" || packet.kind != "GPS" || !Platform.noticeReady(context)) return
        if (p.lastRequest != 0L && now - p.lastRequest < 60) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(LocationJob.ID) != null || LocationJob.busy) return
        if (!store.consume(p, packet, now)) return
        val sub = intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", intent.getIntExtra("subscription", -1))
        val extras = PersistableBundle().apply { putString("id", p.id); putString("from", from); putString("nonce", packet.nonce); putInt("sub", sub); putLong("requested", now) }
        val job = JobInfo.Builder(LocationJob.ID, ComponentName(context, LocationJob::class.java)).setOverrideDeadline(0).setExtras(extras).build()
        try { if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) store.get(p.id)?.let { store.save(it.copy(event = "Nie udało się zaplanować zapytania")) } } catch (_: Exception) { store.get(p.id)?.let { store.save(it.copy(event = "System odrzucił zapytanie")) } }
    }
}

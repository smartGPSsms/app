package pl.safegps.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager

/** Explicit, non-exported callback. No SMS body, recipient, key or location is recorded. */
class SmsSendResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val kind = intent.getStringExtra("kind")?.takeIf { it in setOf("ACK", "GPS", "LOC", "LOH", "ERR", "STOP", "SMS") } ?: return
        val part = intent.getIntExtra("part", 0)
        val total = intent.getIntExtra("total", 0)
        if (total < 1 || part !in 1..total) return
        PairStore(context).diagnostic("TX $kind · część $part/$total: " + describe(resultCode))
    }

    companion object {
        const val ACTION = "pl.safegps.app.SMS_SEND_RESULT"
        fun describe(code: Int): String = when (code) {
            Activity.RESULT_OK -> "Android potwierdził wysłanie (nie dostarczenie)"
            SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "błąd ogólny wysyłania (kod $code)"
            SmsManager.RESULT_ERROR_RADIO_OFF -> "modem wyłączony (kod $code)"
            SmsManager.RESULT_ERROR_NULL_PDU -> "brak PDU (kod $code)"
            SmsManager.RESULT_ERROR_NO_SERVICE -> "brak usługi sieciowej (kod $code)"
            SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "limit wysyłania SMS (kod $code)"
            SmsManager.RESULT_ERROR_FDN_CHECK_FAILURE -> "ograniczenie FDN karty SIM (kod $code)"
            else -> "Android zgłosił błąd wysyłania (kod $code)"
        }
    }
}

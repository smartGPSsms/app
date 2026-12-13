package pl.safegps.app

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.UUID

/** Explicit, non-exported callbacks. No message bodies, phone numbers or coordinates in diagnostics. */
class SmsSendResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val delivery = when (intent.action) {
            SENT -> false
            DELIVERY -> true
            else -> return
        }
        val id = intent.getStringExtra("tx") ?: return
        val kind = intent.getStringExtra("kind") ?: return
        val part = intent.getIntExtra("part", 0)
        val total = intent.getIntExtra("total", 0)
        if (part !in 1..total || total !in 1..20) return
        PairStore(context).diagnostic("TX $kind #$id ${part}/$total: " + outcome(delivery, resultCode))
    }

    companion object {
        private const val SENT = "pl.safegps.app.SMS_SENT"
        private const val DELIVERY = "pl.safegps.app.SMS_DELIVERY"

        fun newId() = UUID.randomUUID().toString()

        fun outcome(delivery: Boolean, code: Int): String = when {
            delivery && code == Activity.RESULT_OK -> "DELIVERY_REPORT"
            delivery -> "DELIVERY_REPORT code=$code"
            code == Activity.RESULT_OK -> "SENT"
            else -> "FAILED code=$code"
        }

        fun callback(c: Context, id: String, kind: String, part: Int, total: Int, delivery: Boolean): PendingIntent {
            val action = if (delivery) DELIVERY else SENT
            // Extras are not part of PendingIntent identity. A unique URI is essential
            // for concurrent messages, multipart messages and delayed callbacks.
            val i = Intent(c, SmsSendResultReceiver::class.java).apply {
                this.action = action
                data = Uri.parse("safegps-callback://sms/$id/$part/${if (delivery) "delivery" else "sent"}")
                putExtra("tx", id)
                putExtra("kind", kind)
                putExtra("part", part)
                putExtra("total", total)
            }
            return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        }
    }
}

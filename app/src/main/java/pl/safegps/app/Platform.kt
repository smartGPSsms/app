package pl.safegps.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

object Platform {
    const val CHANNEL = "location_requests"
    const val NOTICE = 801
    fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    fun smsReady(c: Context) = has(c, Manifest.permission.RECEIVE_SMS) && has(c, Manifest.permission.SEND_SMS)
    fun locationReady(c: Context) = has(c, Manifest.permission.ACCESS_FINE_LOCATION) && (Build.VERSION.SDK_INT < 29 || has(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION))
    fun locationOn(c: Context): Boolean {
        val lm = c.getSystemService(LocationManager::class.java)
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
    fun channel(c: Context): NotificationManager {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Zapytania o lokalizacje", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Informacja o pobieraniu i udostepnianiu lokalizacji rodzicowi" })
        return nm
    }
    fun noticeReady(c: Context): Boolean {
        val nm = channel(c)
        return nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL).importance != NotificationManager.IMPORTANCE_NONE && (Build.VERSION.SDK_INT < 33 || has(c, Manifest.permission.POST_NOTIFICATIONS))
    }
    fun notice(c: Context, active: Boolean, message: String): Boolean {
        if (!noticeReady(c)) return false
        val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("SafeGPS – lokalizacja").setContentText(message).setContentIntent(pi).setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(active).setAutoCancel(!active)
        if (!active) n.setTimeoutAfter(120_000)
        return try { channel(c).notify(NOTICE, n.build()); true } catch (_: SecurityException) { false }
    }
    fun battery(c: Context) = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).let { if (it in 0..100) "$it%" else "?" }
    @Suppress("DEPRECATION")
    fun send(c: Context, to: String, sub: Int, message: String, channel: SmsChannel = SmsChannel.NORMAL): Boolean {
        if (!has(c, Manifest.permission.SEND_SMS) || !PairProtocol.validNumber(to)) return false
        return try {
            val manager = if (SubscriptionManager.isValidSubscriptionId(sub)) {
                if (Build.VERSION.SDK_INT >= 31) c.getSystemService(SmsManager::class.java).createForSubscriptionId(sub) else SmsManager.getSmsManagerForSubscriptionId(sub)
            } else SmsManager.getDefault()
            if (channel == SmsChannel.DATA) {
                val packet = PairProtocol.parse(message, PairProtocol.now()) ?: return false
                val bytes = DataSmsCodec.encode(packet) ?: return false
                manager.sendDataMessage(to, null, DataSmsCodec.PORT.toShort(), bytes, null, null)
                return true
            }
            val parts = manager.divideMessage(message)
            if (parts.size == 1) manager.sendTextMessage(to, null, parts[0], null, null)
            else manager.sendMultipartTextMessage(to, null, parts, null, null)
            true // accepted by API, NOT carrier delivery confirmation
        } catch (_: Exception) { false }
    }
}

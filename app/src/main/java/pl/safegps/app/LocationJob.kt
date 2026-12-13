package pl.safegps.app

import android.app.job.JobParameters
import android.app.job.JobService
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Locale

class LocationJob : JobService() {
    companion object { const val ID = 731; private const val TIMEOUT = 35_000L; private const val MAX_CACHE = 15 * 60_000L; var busy = false; private set }
    private val handler = Handler(Looper.getMainLooper())
    private var running: JobParameters? = null
    private var lm: LocationManager? = null
    private var best: Location? = null
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (running == null) return
            if (age(location) <= 15_000 && (best == null || age(best!!) > 15_000 || location.accuracy < best!!.accuracy)) best = location
            if (age(location) <= 15_000 && location.hasAccuracy() && location.accuracy <= 40f) finish()
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Android") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
    private fun age(l: Location) = ((SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L).coerceAtLeast(0L)
    private fun pair(p: JobParameters): PairStore.Pair? {
        val id = p.extras.getString("id") ?: return null
        val c = PairStore(this).get(id) ?: return null
        val elapsed = PairProtocol.now() - p.extras.getLong("requested")
        return c.takeIf { it.role == "SHARE" && it.number == p.extras.getString("from") && elapsed in 0..180 && Platform.smsReady(this) }
    }
    override fun onStartJob(params: JobParameters): Boolean {
        val p = pair(params) ?: run { PairStore(this).diagnostic("GPS: zadanie nieaktualne lub brak uprawnień"); return false }
        if (!Platform.noticeReady(this)) { PairStore(this).diagnostic("GPS: brak wymaganych powiadomień"); return false }
        if (!Platform.locationReady(this) || !Platform.locationOn(this)) {
            reply(params, "ERR", "UNAVAILABLE"); return false
        }
        if (!Platform.notice(this, true, "${p.name} (${p.number}) prosi o położenie" + if (p.allowHistory) " · zgoda na historię" else "")) return false
        PairStore(this).diagnostic("GPS: rozpoczęto pomiar")
        running = params; best = null; busy = true
        lm = getSystemService(LocationManager::class.java)
        var registered = false
        try {
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                try {
                    if (lm?.isProviderEnabled(provider) != true) continue
                    val last = lm?.getLastKnownLocation(provider)
                    if (last != null && age(last) <= MAX_CACHE && (best == null || age(last) < age(best!!))) best = last
                    lm?.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    registered = true
                } catch (_: IllegalArgumentException) {} catch (_: SecurityException) {}
            }
        } catch (_: Exception) {}
        handler.postDelayed({ finish() }, if (registered) TIMEOUT else 0L)
        return true
    }
    private fun reply(p: JobParameters, kind: String, payload: String): Boolean {
        val c = pair(p) ?: return false
        val nonce = p.extras.getString("nonce") ?: return false
        val responseKind = if (kind == "LOC" && c.allowHistory) "LOH" else kind
        val packet = PairProtocol.packet(responseKind, c.id, nonce, PairProtocol.now(), payload, c.key)
        val ok = Platform.send(this, c.number, p.extras.getInt("sub", -1), packet.encode())
        val store = PairStore(this)
        store.diagnostic("TX $responseKind: " + (if (ok) "przekazano do API" else "błąd API") + if (kind == "ERR") " · $payload" else "")
        store.audit(c, if (ok) "Odpowiedź $responseKind przekazana: zwykły SMS" else "Błąd wysyłania odpowiedzi")
        store.save(c.copy(event = if (ok) "Odpowiedź przekazana do modemu" else "Błąd wysyłania SMS"))
        return ok
    }
    private fun finish() {
        val p = running ?: return
        val l = best?.takeIf { age(it) <= MAX_CACHE }
        stopUpdates()
        val allowed = pair(p) != null && Platform.locationReady(this) && Platform.locationOn(this) && Platform.noticeReady(this)
        var ok = false
        if (allowed) {
            if (l == null) ok = reply(p, "ERR", "NO_FIX") else {
                val coord = String.format(Locale.US, "%.6f,%.6f", l.latitude, l.longitude)
                val accuracy = if (l.hasAccuracy()) l.accuracy.toInt().coerceIn(0,100000) else -1
                val battery = Platform.battery(this).removeSuffix("%").toIntOrNull() ?: -1
                ok = reply(p, "LOC", "$coord,$accuracy,${age(l)/1000},$battery")
            }
        }
        if (!Platform.notice(this, false, if (ok) "Zakończono zapytanie (SMS przekazany)" else "Zapytanie zakończone bez wysłania pozycji")) Platform.channel(this).cancel(Platform.NOTICE)
        jobFinished(p, false)
    }
    private fun stopUpdates() {
        handler.removeCallbacksAndMessages(null)
        try { lm?.removeUpdates(listener) } catch (_: Exception) {}
        lm = null; running = null; best = null; busy = false
    }
    override fun onStopJob(params: JobParameters): Boolean {
        stopUpdates(); Platform.channel(this).cancel(Platform.NOTICE); return false
    }
    override fun onDestroy() { stopUpdates(); Platform.channel(this).cancel(Platform.NOTICE); super.onDestroy() }
}

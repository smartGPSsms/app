package pl.safegps.app

import android.app.job.JobParameters
import android.app.job.JobService
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Locale

class LocationJob : JobService() {
    companion object { const val ID = 731; private const val TIMEOUT = 35_000L; var busy = false; private set }
    private val handler = Handler(Looper.getMainLooper())
    private var running: JobParameters? = null
    private var lm: LocationManager? = null
    private var best: Location? = null
    private var started = 0L
    private var receivedCandidate = false
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (running == null) return
            consider(location)
            if (LocationSelection.goodEnough(candidate(location))) finish("dokładna pozycja")
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Android") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
    private fun age(l: Location) = ((SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L).coerceAtLeast(0L)
    private fun candidate(l: Location) = LocationSelection.Candidate(age(l),
        if (l.hasAccuracy() && l.accuracy.isFinite() && l.accuracy >= 0f) l.accuracy else null)
    private fun consider(l: Location) {
        if (!l.latitude.isFinite() || !l.longitude.isFinite() || l.latitude !in -90.0..90.0 || l.longitude !in -180.0..180.0) return
        val incoming = candidate(l)
        if (!LocationSelection.valid(incoming)) return
        if (!receivedCandidate) {
            receivedCandidate = true
            PairStore(this).diagnostic("GPS: dostępna pozycja (dokładność " +
                (incoming.accuracy?.let { "${it.toInt()} m" } ?: "nieznana") + ")")
        }
        if (LocationSelection.prefer(incoming, best?.let { candidate(it) })) best = Location(l)
    }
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
        started = SystemClock.elapsedRealtime(); receivedCandidate = false
        MeasurementDiagnostics.start(this)
        // Arm timeout before registering providers. No further acquisition after completion.
        handler.postDelayed({ finish("limit 35 s") }, TIMEOUT)
        lm = getSystemService(LocationManager::class.java)
        var registered = false
        try {
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                try {
                    if (lm?.isProviderEnabled(provider) != true) continue
                    val last = lm?.getLastKnownLocation(provider)
                    if (last != null) consider(last)
                    lm?.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    registered = true
                } catch (_: IllegalArgumentException) {} catch (_: SecurityException) {}
            }
        } catch (_: Exception) {}
        PairStore(this).diagnostic(if (registered) "GPS: nasłuchiwanie dostawców lokalizacji" else "GPS: brak dostępnych dostawców")
        if (!registered) handler.post { finish("brak dostawców") }
        else if (best?.let { LocationSelection.goodEnough(candidate(it)) } == true)
            handler.post { finish("świeża dokładna pozycja z pamięci") }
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
    private fun finish(reason: String) {
        val p = running ?: return
        val store = PairStore(this)
        val duration = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L) / 1000
        val l = best?.takeIf { LocationSelection.valid(candidate(it)) }
        stopUpdates()
        store.diagnostic("GPS: zakończenie po ${duration}s · $reason")
        var ok = false
        try {
            // Recheck the live relationship, permissions and notification before releasing any position.
            val allowed = pair(p) != null && Platform.noticeReady(this)
            if (allowed) {
                if (!Platform.locationReady(this) || !Platform.locationOn(this)) {
                    ok = reply(p, "ERR", "UNAVAILABLE")
                } else if (l == null) {
                    ok = reply(p, "ERR", "NO_FIX")
                } else {
                    val coord = String.format(Locale.US, "%.6f,%.6f", l.latitude, l.longitude)
                    val accuracy = candidate(l).accuracy?.toInt()?.coerceIn(0,100000) ?: -1
                    val ageSeconds = (age(l)/1000).coerceAtMost(900)
                    val battery = Platform.battery(this).removeSuffix("%").toIntOrNull() ?: -1
                    store.diagnostic("GPS: wynik " + (if (accuracy in 0..40) "dokładny" else "przybliżony") +
                        " · dokładność " + (if (accuracy >= 0) "$accuracy m" else "nieznana") + " · wiek ${ageSeconds}s")
                    ok = reply(p, "LOC", "$coord,$accuracy,$ageSeconds,$battery")
                }
            } else store.diagnostic("GPS: nie wysłano wyniku — cofnięta zgoda, brak powiadomień lub nieaktualne zadanie")
        } catch (_: Exception) {
            store.diagnostic("GPS: błąd podczas zakończenia pomiaru")
        } finally {
            if (!Platform.notice(this, false, if (ok) "Zakończono zapytanie (SMS przekazany)" else "Zapytanie zakończone bez wysłania pozycji")) Platform.channel(this).cancel(Platform.NOTICE)
            MeasurementDiagnostics.end(this, if (ok) "RESPONSE_SUBMITTED" else "NO_RESPONSE")
            jobFinished(p, false)
        }
    }
    private fun stopUpdates() {
        handler.removeCallbacksAndMessages(null)
        try { lm?.removeUpdates(listener) } catch (_: Exception) {}
        lm = null; running = null; best = null; busy = false
    }
    override fun onStopJob(params: JobParameters): Boolean {
        val reason = if (Build.VERSION.SDK_INT >= 31) params.stopReason else -1
        val label = when (reason) {
            13 -> "zatrzymanie sklasyfikowane jako działanie użytkownika"
            3 -> "limit czasu zadania"
            4 -> "stan urządzenia"
            10 -> "limit pracy zadań"
            11 -> "ograniczenie pracy w tle"
            else -> "inna lub nieznana przyczyna"
        }
        PairStore(this).diagnostic("GPS: Android przerwał zadanie (kod $reason, $label)")
        MeasurementDiagnostics.end(this, "SYSTEM_STOP")
        // Respect OS/user cancellation; do not start a new measurement or try to keep the job alive.
        // On interruption, no location is released. The viewer can request again.
        stopUpdates()
        Platform.notice(this, false, "Pomiar lokalizacji przerwany przez system")
        return false
    }
    override fun onDestroy() {
        if (running != null) {
            PairStore(this).diagnostic("GPS: usługa została zakończona przed wynikiem")
            MeasurementDiagnostics.end(this, "SERVICE_DESTROYED")
            stopUpdates()
            Platform.notice(this, false, "Pomiar lokalizacji przerwany")
        } else stopUpdates()
        super.onDestroy()
    }
}

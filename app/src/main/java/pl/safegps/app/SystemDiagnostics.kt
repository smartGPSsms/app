package pl.safegps.app

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.job.JobScheduler
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.TelephonyManager
import java.text.DateFormat
import java.util.Date

/** Read-only system checks, no location requests, SMS or changes to device settings. */
object SystemDiagnostics {
    enum class Level(val symbol: String) { OK("✓ OK"), WARN("⚠ UWAGA"), PROBLEM("✕ PROBLEM"), INFO("ℹ INFO") }
    data class Check(val label: String, val level: Level, val detail: String)
    data class Report(val header: String, val checks: List<Check>, val measurement: List<String>,
                      val exits: List<String>, val events: List<String>) {
        val problems get() = checks.filter { it.level == Level.PROBLEM || it.level == Level.WARN }
        fun asText() = buildString {
            appendLine(header)
            appendLine("\nGOTOWOŚĆ TELEFONU")
            checks.forEach { appendLine("${it.level.symbol} ${it.label}: ${it.detail}") }
            appendLine("\nPROBLEMY I OSTRZEŻENIA")
            if (problems.isEmpty()) appendLine("Brak wykrytych problemów w sprawdzanych ustawieniach.")
            else problems.forEach { appendLine("${it.level.symbol} ${it.label}: ${it.detail}") }
            appendLine("\nOSTATNI POMIAR")
            measurement.forEach { appendLine(it) }
            appendLine("\nZAKOŃCZENIA PROCESU")
            exits.forEach { appendLine(it) }
            appendLine("\nZDARZENIA SMS I GPS")
            if (events.isEmpty()) appendLine("Brak zapisanych zdarzeń.") else events.forEach { appendLine(it) }
        }
    }

    private fun date(time: Long) = DateFormat.getDateTimeInstance().format(Date(time))
    fun collect(c: Context, version: String): Report {
        val checks = mutableListOf<Check>()
        val store = PairStore(c)
        val pairs = store.all()
        val sharing = pairs.any { it.role == "SHARE" }
        val viewing = pairs.any { it.role == "VIEW" }
        val now = System.currentTimeMillis()
        val role = when { sharing && viewing -> "A + B"; sharing -> "B — udostępnianie"; viewing -> "A — opiekun"; else -> "brak aktywnych par" }
        fun add(label: String, level: Level, detail: String) { checks.add(Check(label, level, detail)) }
        fun probe(label: String, needed: Boolean = true, bad: Level = Level.PROBLEM,
                  yes: String = "dostępne", no: String = "niedostępne", test: () -> Boolean) {
            try {
                val ok = test()
                add(label, if (ok) Level.OK else if (needed) bad else Level.INFO,
                    if (ok) yes else if (needed) no else "$no (niewymagane dla aktualnej roli)")
            } catch (_: Exception) { add(label, Level.INFO, "nie można sprawdzić") }
        }
        probe("Odbieranie SMS", no = "brak uprawnienia") { Platform.has(c, Manifest.permission.RECEIVE_SMS) }
        probe("Wysyłanie SMS", no = "brak uprawnienia") { Platform.has(c, Manifest.permission.SEND_SMS) }
        probe("Rejestracja odbiornika SMS", yes = "aktywny, zarejestrowany w manifeście", no = "odbiornik wyłączony lub niepoprawnie zarejestrowany") {
            val name = android.content.ComponentName(c, SmsReceiver::class.java)
            val info = c.packageManager.getReceiverInfo(name, 0)
            val state = c.packageManager.getComponentEnabledSetting(name)
            val enabled = state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && info.enabled)
            enabled && info.exported && info.permission == "android.permission.BROADCAST_SMS"
        }
        val receiverCount = c.getSharedPreferences("receiver_diagnostics", Context.MODE_PRIVATE).getLong("broadcast_count", 0)
        add("Wywołania odbiornika SMS", Level.INFO, "$receiverCount od wprowadzenia licznika (bez danych zwykłych wiadomości)")
        probe("Telefonia", no = "brak obsługi telefonii") {
            c.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        }
        probe("Karta SIM", bad = Level.WARN, yes = "SIM gotowa (nie potwierdza dostarczenia SMS)",
            no = "domyślna SIM nie jest gotowa lub brak karty") {
            c.getSystemService(TelephonyManager::class.java).simState == TelephonyManager.SIM_STATE_READY
        }
        probe("Dokładna lokalizacja", sharing, no = "brak uprawnienia") { Platform.has(c, Manifest.permission.ACCESS_FINE_LOCATION) }
        probe("Lokalizacja w tle", sharing, no = "brak uprawnienia") {
            Build.VERSION.SDK_INT < 29 || Platform.has(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
        probe("Lokalizacja systemowa", sharing, no = "wyłączona") { Platform.locationOn(c) }
        val lm = c.getSystemService(LocationManager::class.java)
        probe("Dostawca GPS", sharing, Level.WARN, "włączony", "wyłączony lub niedostępny") { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }
        probe("Dostawca sieciowy", sharing, Level.WARN, "włączony", "wyłączony lub niedostępny") { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }
        probe("Powiadomienia lokalizacji", sharing, no = "zablokowane") { Platform.noticeReady(c) }
        val pm = c.getSystemService(PowerManager::class.java)
        probe("Ograniczenie pracy w tle", sharing, Level.WARN, "Android nie zgłasza ograniczenia", "Android zgłasza ograniczenie pracy w tle") {
            !c.getSystemService(ActivityManager::class.java).isBackgroundRestricted
        }
        // Battery optimization is normal Android behavior, not itself proof of a fault.
        try { add("Optymalizacja baterii", Level.INFO, if (pm.isIgnoringBatteryOptimizations(c.packageName)) "aplikacja wyłączona z optymalizacji" else "standardowa optymalizacja Androida aktywna") }
        catch (_: Exception) { add("Optymalizacja baterii", Level.INFO, "nie można sprawdzić") }
        probe("Tryb oszczędzania energii", sharing, Level.WARN, "wyłączony", "aktywny") { !pm.isPowerSaveMode }
        probe("Tryb Doze", sharing, Level.WARN, "nieaktywny w chwili kontroli", "aktywny w chwili kontroli") { !pm.isDeviceIdleMode }
        probe("Automatyczna data i czas", bad = Level.WARN, yes = "włączona", no = "wyłączona; błędny zegar może powodować odrzucanie SMS") {
            Settings.Global.getInt(c.contentResolver, Settings.Global.AUTO_TIME, 0) == 1
        }
        add("Ograniczenia producenta", Level.INFO, "ustawienia autostartu i zarządzania RAM producenta nie są w pełni dostępne przez API Androida")
        add("Parowania", Level.INFO, "obserwowane: ${pairs.count { it.role == "VIEW" }}, udostępnianie: ${pairs.count { it.role == "SHARE" }}")
        val missingConsent = pairs.count { it.role == "SHARE" && !it.historyConsentReviewed }
        if (missingConsent > 0) add("Zgoda na historię", Level.WARN, "$missingConsent powiązań oczekuje na decyzję")
        val pending = pairs.filter { it.role == "VIEW" && it.outstanding.isNotBlank() }
        val expired = pending.count { now/1000 - it.requested > 90 }
        if (expired > 0) add("Odpowiedzi SMS", Level.WARN, "$expired zapytań bez odpowiedzi od ponad 90 s")
        else if (pending.isNotEmpty()) add("Odpowiedzi SMS", Level.INFO, "${pending.size} zapytań oczekuje")
        val s = MeasurementDiagnostics.snapshot(c)
        val state = MeasurementDiagnostics.status(s, LocationJob.busy, now)
        val measurement = mutableListOf<String>()
        val stateText = when (state) {
            "NONE" -> "Brak pomiaru zarejestrowanego przez nową diagnostykę"
            "RUNNING" -> "Pomiar w toku"
            "OVERDUE" -> "Pomiar trwa dłużej niż oczekiwano"
            "INTERRUPTED" -> "Poprzedni pomiar nie ma zapisanego zakończenia (możliwe zabicie procesu lub restart)"
            "SYSTEM_STOP" -> "Android przerwał pomiar"
            "SERVICE_DESTROYED" -> "Usługa zakończyła się przed wynikiem"
            "RESPONSE_SUBMITTED" -> "Odpowiedź przekazana do API SMS (nie oznacza dostarczenia)"
            "NO_RESPONSE" -> "Pomiar zakończony bez przekazania odpowiedzi do API SMS"
            else -> "Nieznany stan pomiaru"
        }
        measurement.add(stateText)
        if (s.started > 0) measurement.add("Start: ${date(s.started)}")
        if (s.finished > 0) measurement.add("Koniec: ${date(s.finished)}")
        if (state in setOf("OVERDUE", "INTERRUPTED", "SYSTEM_STOP", "SERVICE_DESTROYED", "NO_RESPONSE"))
            add("Ostatni pomiar", Level.WARN, stateText)
        try {
            val queued = c.getSystemService(JobScheduler::class.java).getPendingJob(LocationJob.ID) != null
            measurement.add("Zadanie lokalizacji: " + if (queued) "obecne w JobScheduler" else "brak oczekującego zadania")
        } catch (_: Exception) { measurement.add("JobScheduler: nie można sprawdzić") }
        val exits = exitHistory(c)
        if (exits.second > 0) add("Historia procesu", Level.WARN, "${exits.second} niedawnych zarejestrowanych zakończeń z powodu błędu, pamięci lub zasobów (nie dowodzi związku z pomiarem)")
        return Report("SafeGPS v$version · $role\n${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\nRaport: ${date(now)}",
            checks, measurement, exits.first, store.diagnostics())
    }

    private fun exitHistory(c: Context): Pair<List<String>, Int> {
        if (Build.VERSION.SDK_INT < 30) return listOf("Historia zakończeń procesu dostępna od Androida 11; na tym telefonie dostępny jest trwały stan pomiaru.") to 0
        return try {
            val am = c.getSystemService(ActivityManager::class.java)
            val items = am.getHistoricalProcessExitReasons(c.packageName, 0, 10)
            var suspicious = 0
            val cutoff = System.currentTimeMillis() - 7 * 86400_000L
            val lines = items.map { e ->
                val label = when (e.reason) {
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "brak pamięci"
                    ApplicationExitInfo.REASON_CRASH -> "awaria aplikacji"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "awaria natywna"
                    ApplicationExitInfo.REASON_ANR -> "aplikacja nie odpowiadała (ANR)"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "nadmierne zużycie zasobów"
                    ApplicationExitInfo.REASON_USER_REQUESTED -> "zakończenie na żądanie użytkownika/systemu"
                    ApplicationExitInfo.REASON_SIGNALED -> "zakończenie sygnałem systemowym"
                    ApplicationExitInfo.REASON_EXIT_SELF -> "proces zakończył się sam"
                    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "zmiana uprawnień"
                    16 -> "aktualizacja aplikacji"
                    ApplicationExitInfo.REASON_OTHER -> "inna przyczyna"
                    else -> "przyczyna nieokreślona"
                }
                if (e.timestamp >= cutoff && e.reason in setOf(ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_CRASH,
                    ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE)) suspicious++
                "${date(e.timestamp)} · $label (kod ${e.reason})"
            }
            (if (lines.isEmpty()) listOf("Android nie udostępnił zapisów zakończeń procesu.") else lines) to suspicious
        } catch (_: Exception) { listOf("Nie można odczytać historii zakończeń procesu.") to 0 }
    }
}

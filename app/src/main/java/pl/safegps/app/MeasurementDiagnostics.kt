package pl.safegps.app

import android.content.Context
import java.util.UUID

/** Diagnostic metadata only. Never resumes a measurement or stores a location. */
object MeasurementDiagnostics {
    private val processToken = UUID.randomUUID().toString()
    private const val PREFS = "measurement_diagnostics"
    data class Snapshot(val started: Long, val finished: Long, val state: String, val sameProcess: Boolean)
    fun start(c: Context) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("started", System.currentTimeMillis()).putLong("finished", 0)
            .putString("state", "RUNNING").putString("process", processToken).commit()
    }
    fun end(c: Context, state: String) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("state", "") != "RUNNING" || p.getString("process", "") != processToken) return
        p.edit().putString("state", state).putLong("finished", System.currentTimeMillis()).commit()
    }
    fun snapshot(c: Context): Snapshot {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Snapshot(p.getLong("started", 0), p.getLong("finished", 0),
            p.getString("state", "").orEmpty(), p.getString("process", "") == processToken)
    }
    fun status(s: Snapshot, busy: Boolean, now: Long): String = when {
        s.started == 0L -> "NONE"
        s.state == "RUNNING" && (!s.sameProcess || !busy) -> "INTERRUPTED"
        s.state == "RUNNING" && now - s.started > 60_000L -> "OVERDUE"
        else -> s.state
    }
}

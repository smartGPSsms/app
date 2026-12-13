package pl.safegps.app

/** Ranking only; no Android APIs or location collection. */
object LocationSelection {
    const val MAX_AGE_MS = 15 * 60_000L
    const val FRESH_MS = 15_000L
    const val TARGET_METERS = 40f
    data class Candidate(val ageMs: Long, val accuracy: Float?)
    fun valid(c: Candidate) = c.ageMs in 0..MAX_AGE_MS
    private fun accuracy(c: Candidate) = c.accuracy?.takeIf { it.isFinite() && it >= 0f } ?: Float.POSITIVE_INFINITY
    fun goodEnough(c: Candidate) = valid(c) && c.ageMs <= FRESH_MS && accuracy(c) <= TARGET_METERS
    fun prefer(next: Candidate, current: Candidate?): Boolean {
        if (!valid(next)) return false
        if (current == null || !valid(current)) return true
        val nextFresh = next.ageMs <= FRESH_MS
        val currentFresh = current.ageMs <= FRESH_MS
        if (nextFresh != currentFresh) return nextFresh
        if (!nextFresh) {
            // With stale candidates, prioritize recency to avoid mistaking an old accurate fix for current.
            if (next.ageMs != current.ageMs) return next.ageMs < current.ageMs
        }
        val n = accuracy(next); val c = accuracy(current)
        return n < c || (n == c && next.ageMs < current.ageMs)
    }
}

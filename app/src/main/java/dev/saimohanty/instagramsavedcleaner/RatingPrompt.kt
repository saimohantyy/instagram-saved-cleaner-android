package dev.saimohanty.instagramsavedcleaner

/** Same trigger/snooze/cap rules as extension v1.4 rating prompt. */
object RatingPrompt {
    const val SNOOZE_MS = 60L * 24 * 60 * 60 * 1000
    const val MAX_SHOWS = 2
    fun shouldShow(
        completedRuns: Int, lifetimeUnsaved: Int, lastRunCount: Int,
        shows: Int, dismissedAt: Long, rateClickedAt: Long, now: Long
    ): Boolean {
        if (rateClickedAt > 0) return false
        if (shows >= MAX_SHOWS) return false
        if (completedRuns < 2) return false
        if (lastRunCount < 50 && lifetimeUnsaved < 150) return false
        if (dismissedAt > 0 && now - dismissedAt < SNOOZE_MS) return false
        return true
    }
}

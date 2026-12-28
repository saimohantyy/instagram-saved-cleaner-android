package dev.saimohanty.instagramsavedcleaner

/** Pure pacing/state helpers, unit-tested. Safe Mode is the default. */
object Pacing {
    const val SAFE_MS = 1200
    const val NORMAL_MS = 700
    const val TURBO_MS = 350
    const val MAX_CONSECUTIVE_FAILURES = 5
    const val RATE_LIMIT_PAUSE_SECONDS = 60

    fun failureDelayMs(speedMs: Int): Int = maxOf(speedMs, 3000)
    fun shouldBlock(consecutiveFailures: Int): Boolean =
        consecutiveFailures >= MAX_CONSECUTIVE_FAILURES
    fun isInstagramHost(host: String?): Boolean {
        if (host == null) return false
        val h = host.lowercase()
        return h == "instagram.com" || h.endsWith(".instagram.com")
    }
}

/** Pure UI state rules from Sai's 0.1.0 device test, unit-tested. */
object UiRules {
    fun allSelected(selected: Int, total: Int): Boolean = total > 0 && selected >= total
    fun canStart(running: Boolean, collectionsLoaded: Boolean): Boolean =
        !running && collectionsLoaded
    fun tabEnabled(running: Boolean, tabIndex: Int): Boolean = !running || tabIndex == 1
}

package dev.saimohanty.instagramsavedcleaner

/** Pure pacing/state helpers, unit-tested. Safe Mode is the default. */
object Pacing {
    const val SAFE_MS = 1200
    const val NORMAL_MS = 700
    const val TURBO_MS = 350
    const val MAX_CONSECUTIVE_FAILURES = 3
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
    fun shouldAutoLoad(loggedIn: Boolean, loaded: Boolean, loading: Boolean, running: Boolean): Boolean =
        loggedIn && !loaded && !loading && !running
    fun shouldLogProgress(lastLogged: Int, done: Int): Boolean = done > lastLogged
    fun tabEnabled(running: Boolean, tabIndex: Int, blocked: Boolean = false): Boolean =
        !running || tabIndex == 1 || (blocked && tabIndex == 0)
}

/** Per-post retry + circuit breaker policy (mirrored in engine.js), unit-tested.
 *  A post is retried up to 3 times (3s/8s/20s) before it counts as one
 *  failure; 3 consecutive exhausted posts trip the breaker and pause the
 *  run for manual Resume instead of burning through the list. */
object RetryPolicy {
    const val UNSAVE_TIMEOUT_MS = 30_000
    const val MAX_RETRIES = 3
    val RETRY_DELAYS_MS = listOf(3_000, 8_000, 20_000)
    const val CIRCUIT_BREAKER_FAILURES = 3
    val FATAL_KINDS = setOf("checkpoint", "login", "token")
    fun retryDelayMs(retryIndex: Int): Int =
        RETRY_DELAYS_MS.getOrElse(retryIndex) { RETRY_DELAYS_MS.last() }
    fun shouldRetry(kind: String, retriesDone: Int): Boolean =
        kind !in FATAL_KINDS && kind != "rate_limit" && retriesDone < MAX_RETRIES
    fun shouldTrip(consecutiveExhausted: Int): Boolean =
        consecutiveExhausted >= CIRCUIT_BREAKER_FAILURES
}

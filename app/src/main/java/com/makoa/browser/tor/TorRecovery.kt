package com.makoa.browser.tor

/**
 * Pure auto-recovery policy for Tor disconnects (unit-tested).
 *
 * While the user wants Tor on, an unexpected drop (service
 * killed, control connection lost, bootstrap stalled) schedules
 * a restart with capped exponential backoff instead of sitting
 * in Off/Error until the user notices. Config errors (invalid
 * bridge lines) never auto-retry: restarting cannot fix them.
 */
object TorRecoveryPolicy {

    /** Backoff before restart attempt [attempt] (1-based), ms. */
    fun backoffMs(attempt: Int): Long = when {
        attempt <= 1 -> 2_000L
        attempt == 2 -> 5_000L
        attempt == 3 -> 10_000L
        attempt == 4 -> 20_000L
        attempt == 5 -> 40_000L
        else -> 60_000L
    }

    /** Bootstrap with no progress for this long = stalled. */
    const val BOOTSTRAP_STALL_MS = 90_000L

    /** Health checks while On: control/circuit probe interval. */
    const val HEALTH_INTERVAL_MS = 10_000L

    /** Consecutive failed health probes before restart. */
    const val HEALTH_FAILURES_BEFORE_RESTART = 3

    /** Stable-On time after which the backoff counter resets. */
    const val STABLE_RESET_MS = 60_000L

    /** Errors restarting cannot fix (user must change settings). */
    fun isConfigError(message: String): Boolean =
        message.startsWith("Bridge lines invalid") ||
            message.startsWith("Bridges are on but") ||
            message.startsWith("Transport not supported") ||
            message.contains("selection", ignoreCase = true) &&
            message.contains("bridge", ignoreCase = true)
}

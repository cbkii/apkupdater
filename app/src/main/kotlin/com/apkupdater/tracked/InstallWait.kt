package com.apkupdater.tracked

/** Identity is per handoff, even when retrying the same APK. */
internal data class InstallAttempt(val pkg: String, val id: String)

internal enum class InstallState { WAITING, CONFIRMED, SUPERSEDED }

// The installer may return before it starts its own queue. Allow slow confirmations,
// renew the idle window on real progress, and always leave the UI a way out.
internal const val INSTALL_IDLE_MS = 2 * 60_000L
internal const val INSTALL_LIMIT_MS = 15 * 60_000L

internal suspend fun awaitInstalls(
    attempts: Collection<InstallAttempt>,
    now: () -> Long,
    inspect: suspend (InstallAttempt) -> InstallState,
    pause: suspend (Long) -> Unit,
    settled: (InstallAttempt, InstallState) -> Unit
): Set<InstallAttempt> {
    val remaining = attempts.toMutableSet()
    val start = now()
    var lastProgress = start
    var interval = 500L
    while (remaining.isNotEmpty()) {
        for (attempt in remaining.toList()) {
            val state = inspect(attempt)
            if (state == InstallState.WAITING) continue
            remaining.remove(attempt)
            if (state == InstallState.CONFIRMED) {
                lastProgress = now()
                interval = 500L
            }
            settled(attempt, state)
        }
        val deadline = minOf(start + INSTALL_LIMIT_MS, lastProgress + INSTALL_IDLE_MS)
        val left = deadline - now()
        if (remaining.isEmpty() || left <= 0L) break
        pause(minOf(interval, left))
        interval = minOf(5_000L, interval * 2)
    }
    return remaining
}

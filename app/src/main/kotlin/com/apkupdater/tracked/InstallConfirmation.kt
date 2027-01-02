package com.apkupdater.tracked

import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

internal data class InstallerLaunch(val intent: Intent, val attempt: InstallAttempt)

// Shared across screens and sync workers. Don't take the catalogue/network lock
// while hashing. A receipt lets another observer recognise an already consumed result.
private val locks = Array(16) { Any() }
private fun lockFor(pkg: String) = locks[pkg.hashCode() and 15]
private const val MAX_AGE_MS = 24 * 60 * 60_000L
private val changes = MutableStateFlow(0L)
internal fun installerChanged() { changes.update { it + 1 } }
private val Tracked.state get() = app.getSharedPreferences("tracked", 0)

internal fun Tracked.recordHandoff(review: Review): InstallAttempt {
    val o = review.offer
    val key = "pending:${o.pkg}"
    val attempt = InstallAttempt(o.pkg, UUID.randomUUID().toString())
    synchronized(lockFor(o.pkg)) {
        check(state.edit().putString(key, review.sha)
            .putString("$key:id", attempt.id)
            .putLong("$key:started", System.currentTimeMillis())
            .putString("$key:origin", o.provider.takeIf { it.startsWith("tg:") } ?: o.sourceTitle)
            .putLong("$key:since", installed(o.pkg)?.lastUpdateTime ?: 0L)
            .putStringSet("$key:parts", review.parts).commit())
    }
    return attempt
}

private fun SharedPreferences.Editor.clearAttempt(key: String) =
    remove(key).remove("$key:id").remove("$key:started").remove("$key:origin")
        .remove("$key:since").remove("$key:parts")

internal fun Tracked.abandonLaunch(attempt: InstallAttempt) = synchronized(lockFor(attempt.pkg)) {
    val key = "pending:${attempt.pkg}"
    if (state.getString("$key:id", null) == attempt.id) state.edit().clearAttempt(key).apply()
}

internal fun Tracked.pendingPackages() = state.all.keys.mapNotNull {
    it.removePrefix("pending:").takeIf { pkg -> it.startsWith("pending:") && ':' !in pkg }
}

/** Only changed, matching installed bytes prove success. An activity result is a wake-up hint. */
internal fun Tracked.checkInstall(pkg: String, expected: InstallAttempt? = null): InstallState {
    val key = "pending:$pkg"
    val prefs = state
    val sha = synchronized(lockFor(pkg)) {
        val id = prefs.getString("$key:id", null)
        if (expected != null && expected.id != id) {
            return if (prefs.getString("confirmed:$pkg", null) == expected.id) InstallState.CONFIRMED
            else InstallState.SUPERSEDED
        }
        val digest = prefs.getString(key, null) ?: return InstallState.SUPERSEDED
        val now = System.currentTimeMillis()
        // Older previews did not timestamp their pending records. Give them one recovery window.
        if (!prefs.contains("$key:started")) prefs.edit().putLong("$key:started", now).apply()
        if (now - prefs.getLong("$key:started", now) > MAX_AGE_MS) {
            prefs.edit().clearAttempt(key).apply()
            return InstallState.SUPERSEDED
        }
        val before = prefs.getLong("$key:since", -1)
        val current = installed(pkg) ?: return InstallState.WAITING
        if (before < 0 || current.lastUpdateTime == before) return InstallState.WAITING
        val paths = current.applicationInfo ?: return InstallState.WAITING
        val parts = prefs.getStringSet("$key:parts", emptySet()).orEmpty()
        val matched = try {
            if (parts.isEmpty()) fileHash(File(paths.sourceDir)) == digest
            else {
                val files = listOf(paths.sourceDir) + paths.splitSourceDirs.orEmpty()
                files.size >= 2 && files.all { fileHash(File(it)) in parts }
            }
        } catch (_: java.io.IOException) {
            return InstallState.WAITING
        } catch (_: SecurityException) {
            return InstallState.WAITING
        }
        if (installed(pkg)?.lastUpdateTime != current.lastUpdateTime) return InstallState.WAITING
        if (!matched) {
            // A different file landed. Do not repeatedly hash it while waiting for our update.
            prefs.edit().putLong("$key:since", current.lastUpdateTime).apply()
            return InstallState.WAITING
        }
        val history = (listOf("$now $digest") + history(pkg)).distinct().take(8)
        prefs.edit().putString("via:$digest", prefs.getString("$key:origin", ""))
            .putString("history:$pkg", history.joinToString("\n"))
            .putString("confirmed:$pkg", id).clearAttempt(key).apply()
        digest
    }
    installerChanged()
    markInstalled(pkg, sha)
    return InstallState.CONFIRMED
}

internal suspend fun Tracked.awaitConfirmation(
    attempts: Collection<InstallAttempt>, settled: (InstallAttempt, InstallState) -> Unit
): Set<InstallAttempt> {
    var generation = changes.value
    return awaitInstalls(attempts, SystemClock::elapsedRealtime,
        inspect = { withContext(Dispatchers.IO) { checkInstall(it.pkg, it) } },
        pause = { ms ->
            withTimeoutOrNull(ms) { changes.first { it != generation } }
            generation = changes.value
        }, settled = settled)
}

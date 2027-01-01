package com.apkupdater.worker

import com.apkupdater.tracked.Policies

import android.content.Context
import com.apkupdater.tracked.code
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.prefs.Prefs
import com.apkupdater.repository.UpdatesRepository
import com.apkupdater.util.UpdatesNotification
import com.apkupdater.util.millisUntilHour
import okhttp3.OkHttpClient
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.concurrent.TimeUnit
import kotlin.random.Random


class UpdatesWorker(
    context: Context,
    workerParams: WorkerParameters
): CoroutineWorker(context, workerParams), KoinComponent {

    companion object: KoinComponent {
        private const val TAG = "UpdatesWorker"
        private val prefs: Prefs by inject()

        fun cancel(workManager: WorkManager) = workManager.cancelUniqueWork(TAG)

        fun launch(workManager: WorkManager) {
            val request = PeriodicWorkRequestBuilder<UpdatesWorker>(getDays(), TimeUnit.DAYS)
                .setInitialDelay(
                    millisUntilHour(prefs.alarmHour.get()) + randomDelay(),
                    TimeUnit.MILLISECONDS
                ).build()
            workManager.enqueueUniquePeriodicWork(TAG, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        private fun randomDelay() = if (prefs.useApkMirror.get())
            Random.nextLong(0, 59 * 60 * 1_000)
        else
            Random.nextLong(-5 * 60 * 1_000, 5 * 60 * 1_000)

        private fun getDays() = when(prefs.alarmFrequency.get()) {
            0 -> 1L
            1 -> 3L
            2 -> 7L
            else -> 1L
        }
    }

    private val updatesRepository: UpdatesRepository by inject()
    private val notification: UpdatesNotification by inject()
    private val okHttpClient: OkHttpClient by inject()

    override suspend fun doWork(): Result {
        // Skipped versions are not counted (build 179). The Updates tab never listed them, so a
        // notification saying "5 updates" opened a list of 3 — and a version skipped for good kept
        // the notification coming back after every scheduled check.
        val tracked = com.apkupdater.tracked.Tracked(applicationContext)
        val skipped = prefs.ignoredVersions.get().toHashSet()
        var last: List<AppUpdate> = emptyList()
        updatesRepository.updates().collect { found ->
            last = found
        }
        val ordinary = last.filter { Policies.permits(it) && it.id !in skipped && !it.watched }
        val state=applicationContext.getSharedPreferences("update-notices",0)
        val revisions=ordinary.map { it.id.toString() }.toSet()
        if (revisions.isNotEmpty() && revisions!=state.getStringSet("ordinary",emptySet())) {
            notification.showUpdateNotification(ordinary.size)
        }
        state.edit().putStringSet("ordinary",revisions).apply()
        // Once, from the complete answer — the flow emits after every source, and the names would
        // otherwise be re-posted nine times as the list grows.
        if (prefs.notifyWatched.get()) {
            notification.showWatchedNotification(last.filter { it.watched && Policies.permits(it) }.map { it.name }.distinct())
        }
        if (tracked.scheduled) {
            try {
                val before = tracked.cache()?.items.orEmpty().filter { it.issue.isEmpty() }.map { it.key }.toSet()
                val fresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { tracked.refresh() }
                    .items.filter { Policies.rank(it)!=Int.MAX_VALUE && !it.verification.endsWith(" review") && it.issue.isEmpty() && it.key !in before && tracked.last(it).isBlank() &&
                        (it.code == 0L || it.code >= (tracked.installed(it.pkg)?.code() ?: Long.MAX_VALUE)) && !tracked.skipped(it) && !tracked.pinned(it.pkg) }
                val already=state.getStringSet("tracked",emptySet()).orEmpty()
                val newApps=fresh.filter { it.key !in already }.map {it.pkg}.distinct()
                if (newApps.isNotEmpty()) {
                    notification.showTrackedNotification(newApps.size)
                    state.edit().putStringSet("tracked",(fresh.map {it.key}+already).distinct().take(300).toSet()).apply()
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { /* Private feed failures must not affect regular checks. */ }
        }
        // Release idle connections so Android doesn't count the app as "background active"
        okHttpClient.connectionPool.evictAll()
        return Result.success()
    }

}

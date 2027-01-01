package com.apkupdater.tracked

import com.apkupdater.data.ui.AppInstalled
import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.data.ui.Q8BSource

// Share the same order between app details and the native feed. Never promote
// a held or incompatible file over a permitted, compatible alternative.
fun Tracked.ranked(items: List<Offer>) = items.filter {
    it.stage != "empty" && Policies.rank(it) != Int.MAX_VALUE
}.sortedWith(compareBy<Offer> {
    when {
        skipped(it) -> 6
        it.issue == "Installed file" -> 3
        it.issue.isNotBlank() -> 5
        it.hint.startsWith("Lower") || last(it).startsWith("Held") -> 4
        it.verification.endsWith(" review") -> 2
        else -> 0
    }
}.thenBy { Policies.rank(it) }.thenByDescending { it.code })

fun Tracked.updatesFor(apps: List<AppInstalled>): List<AppUpdate> {
    val snapshot = refresh(eligible=apps.map { it.packageName }.toSet())
    return cards(apps,snapshot)
}

fun Tracked.cards(apps: List<AppInstalled>,snapshot: Snapshot): List<AppUpdate> {
    if (snapshot.problems.isNotEmpty() && (snapshot.items.none { it.issue.isBlank() } || snapshot.problems.any { it.startsWith("Q8B is checking") }))
        error("Private source unavailable. See Settings → Sources.")
    val inventory = apps.associateBy { it.packageName }
    return snapshot.items.groupBy { it.pkg }.mapNotNull { (pkg, items) ->
        val app = inventory[pkg] ?: return@mapNotNull null
        val offers = ranked(items).filter { !skipped(it) && it.issue != "Installed file" &&
            (it.code >= app.versionCode || it.code==0L && !it.remote && !it.hint.startsWith("Unchanged")) && it.issue.isBlank() && !last(it).startsWith("Held") }
        val best = offers.firstOrNull() ?: return@mapNotNull null
        val status = when {
            best.verification.endsWith(" review") -> "Review compatibility"
            best.code == app.versionCode -> "Same code · file differs"
            best.code==0L -> "Verify version"
            else -> "Newer version"
        }
        AppUpdate(app.name, pkg, best.version.ifBlank { best.label }, app.version,
            best.code, app.versionCode, Q8BSource, iconUri = app.iconUri,
            whatsNew = listOf(best.publisher, best.label, status, best.verification,
                best.evidence).filter(String::isNotBlank).distinct().joinToString(" · "),
            reviewOffer = best, id = ("review:" + best.key).hashCode())
    }
}

package com.apkupdater.tracked

import com.apkupdater.data.ui.AppInstalled
import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.data.ui.CustomServerSource

// Share the same order between app details and the native feed. Never promote
// a held or incompatible file over a permitted, compatible alternative.
fun Tracked.ranked(items: List<Offer>) = items.filter {
    it.stage != "empty" && Policies.rank(it) != Int.MAX_VALUE
}.sortedWith(compareBy<Offer> {
    when {
        skipped(it) -> 6
        it.issue == "Installed file" -> 3
        it.issue.isNotBlank() && !it.recoverable -> 5
        it.hint.startsWith("Lower") -> 4
        it.verification.endsWith(" review") || it.cert==PUBLIC_TEST -> 2
        else -> 0
    }
}.thenBy { Policies.rank(it) }.thenByDescending { it.learned }.thenByDescending { it.code })

fun Tracked.updatesFor(apps: List<AppInstalled>): List<AppUpdate> {
    val snapshot = refresh(eligible=apps.map { it.packageName }.toSet())
    return cards(apps,snapshot)
}

val Offer.recoverable get() = remote && (issue.isBlank() || issue.startsWith("Stale")) &&
    code>0 && bytes in 1..629145600 && Tracked.hex64.matches(revision) && Tracked.hex64.matches(cert)
val Offer.actionable get() = recoverable || !remote && issue.isEmpty() && !local

fun Tracked.cards(apps: List<AppInstalled>,snapshot: Snapshot): List<AppUpdate> {
    if (snapshot.problems.isNotEmpty() && (snapshot.items.none { it.actionable }))
        error("Private source unavailable. See Settings → Sources.")
    val inventory = apps.associateBy { it.packageName }
    return snapshot.items.groupBy { it.pkg }.mapNotNull { (pkg, items) ->
        val app = inventory[pkg] ?: return@mapNotNull null
        if(Policies.book.behaviourFor(pkg)=="Monitor")return@mapNotNull null
        val offers = ranked(items).filter { !skipped(it) && it.issue != "Installed file" &&
            (it.code>0 || !it.remote && !it.hint.startsWith("Unchanged")) && it.actionable }
        val best = offers.firstOrNull { it.code>app.versionCode && !it.verification.endsWith(" review") && it.cert!=PUBLIC_TEST }
            ?: offers.firstOrNull() ?: return@mapNotNull null
        val status = when {
            best.issue.isNotBlank() -> "Revalidate before download"
            best.cert==PUBLIC_TEST -> "High risk · public test key"
            best.verification=="signer review" -> "Different signer · Android may reject"
            best.verification.endsWith(" review") -> "Review compatibility"
            best.code == app.versionCode -> best.hint.ifBlank{"Same code · file differs"}
            best.code in 1 until app.versionCode -> "Older build"
            best.code==0L -> "Verify version"
            else -> "Newer version"
        }
        AppUpdate(app.name, pkg, best.version.ifBlank { best.label }, app.version,
            best.code, app.versionCode, CustomServerSource, iconUri = app.iconUri,
            whatsNew = listOf(best.sourceTitle, best.editionName, status, best.verification).filter(String::isNotBlank).distinct().joinToString(" · "),
            reviewOffer = best, id = ("review:" + best.key).hashCode())
    }
}

internal fun health(rows:List<Offer>,checked:Long,skip:(Offer)->Boolean):Set<String> = buildSet {
    if(rows.isEmpty())return@buildSet
    val now=System.currentTimeMillis()/1000
    if(rows.any{it.failures>=2})add("Repeated failures")
    if(rows.any{it.failures>0 && it.lastSuccess>0 && now-it.lastSuccess>30*86400})add("Long inactive")
    if(rows.any{it.issue.startsWith("Stale") || it.lastSuccess>0 && now-it.lastSuccess>7*86400} ||
        checked>0 && now-checked/1000>7*86400)add("Stale")
    if(rows.any{it.stage in listOf("browser","mirror") && it.issue.isNotEmpty()})add("Check mirrors")
    if(rows.any{it.stage=="mismatch" || it.verification.endsWith(" review")})add("Check match")
    if(rows.any{it.stage=="empty"})add("Unmatched")
    if(rows.any(skip))add("Skipped release")
    if(rows.any{it.stage=="monitor"})add("Monitoring only")
    if(isNotEmpty() && rows.any{it.actionable && !skip(it) && it.issue.isBlank() && it.failures==0})
        add("Alternative available")
}

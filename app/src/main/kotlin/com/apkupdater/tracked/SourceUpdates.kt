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
        Policies.book.preferredProvider(it.pkg)==it.provider || Policies.book.preferredEdition(it.pkg)==it.variantId -> -1
        it.issue == "Installed file" -> 3
        it.issue.isNotBlank() && !it.recoverable -> 5
        it.hint.startsWith("Lower") -> 4
        it.verification.endsWith(" review") || it.cert==PUBLIC_TEST -> 2
        else -> 0
    }
}.thenByDescending { o -> Policies.book.preferredEdition(o.pkg)==o.variantId }
    .thenBy { Policies.rank(it) }.thenByDescending { it.learned }.thenByDescending { it.code })

fun Tracked.updatesFor(apps: List<AppInstalled>,target:String?=null, incomplete:(String)->Unit={}): List<AppUpdate> {
    // A targeted retry is not a new inventory. Keep other apps' rules and offers.
    val snapshot = if(target==null)refresh(eligible=apps.map { it.packageName }.toSet())
        else if(apps.any { it.packageName==target })refresh(only=target) else return emptyList()
    if(snapshot.problems.isNotEmpty()){
        val messages=snapshot.problems
        incomplete(when{
            messages.any{it.contains("budget",true) || it.contains("cooldown",true)} ->
                "Some sources are waiting for their request limit to reset. Earlier results may still appear."
            else -> "Some sources on ${Policies.serverName} couldn’t be checked. Earlier results may still appear."
        })
    }
    return cards(apps,snapshot)
}

val Offer.recoverable get() = remote && (issue.isBlank() || issue.startsWith("Stale")) &&
    code>0 && bytes in 1..629145600 && Tracked.hex64.matches(revision) && Tracked.hex64.matches(cert)
val Offer.actionable get() = recoverable || !remote && issue.isEmpty() && !local

fun Tracked.cards(apps: List<AppInstalled>,snapshot: Snapshot): List<AppUpdate> {
    if (snapshot.problems.isNotEmpty() && (snapshot.items.none { it.actionable }))
        error("Private source unavailable. See Settings → Sources.")
    val inventory = apps.associateBy { it.packageName }
    return snapshot.items.groupBy { it.pkg }.flatMap { (pkg, items) ->
        val app = inventory[pkg] ?: return@flatMap emptyList()
        if(Policies.book.behaviourFor(pkg)=="Monitor")return@flatMap emptyList()
        val base=baseline(pkg,items) ?: return@flatMap emptyList()
        val rules=Policies.book.rules(pkg)
        val eligible=upgrades(items.filter{Policies.rank(it)!=Int.MAX_VALUE},base,rules).filterNot(::skipped)
        ranked(eligible).distinctBy { it.key }.map { best ->
        AppUpdate(app.name, pkg, best.version.ifBlank { best.label }, base.name,
            best.code, base.code, CustomServerSource, iconUri = app.iconUri,
            whatsNew = "",
            reviewOffer = best, id = ("review:" + best.key).hashCode())
        }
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

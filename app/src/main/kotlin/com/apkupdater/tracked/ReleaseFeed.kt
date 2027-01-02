package com.apkupdater.tracked

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.apkupdater.data.ui.AppUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// A comparison never becomes an AppUpdate. Only the repository can supply a real upgrade.
internal enum class ReleaseLight { READY, CHECK, RISK }
internal data class ReleaseLabel(val signal: ReleaseLight, val label: String)
internal data class Comparison(
    val title: String, val base: InstalledEdition, val offer: Offer, val finding: ReleaseLabel,
    val cached: Boolean = false, val monitor: Boolean = false
) {
    val older = offer.olderThan(base)
    val order = when {
        older -> 2
        offer.packageConflict -> 3
        offer.actionable && finding.signal != ReleaseLight.RISK -> 0
        progression(base.name,offer.reportedVersion) != null || offer.code>0 -> 1
        else -> 3
    }
}
internal data class ReleaseRequest(val pkg: String, val requested: Offer? = null, val highlighted: String? = null)
internal data class FeedRow(
    val pkg: String, val options: List<AppUpdate>, val alternatives: List<Comparison>
)
internal data class FeedEvidence(
    val byApp: Map<String, List<Comparison>> = emptyMap(),
    val issues: List<String> = emptyList()
)

internal fun feedRows(updates: List<AppUpdate>, skipped: List<AppUpdate>, evidence: FeedEvidence): List<FeedRow> {
    val cards = (updates + skipped).groupBy { it.packageName }
    val keys = updates.map { it.packageName }.toMutableSet()
    val live = keys.toSet()
    keys += evidence.byApp.keys
    keys += skipped.map { it.packageName }
    return keys.map { pkg ->
        val options = cards[pkg].orEmpty()
        val known = options.mapNotNull { it.reviewOffer?.key }.toSet()
        val comparison = evidence.byApp[pkg].orEmpty().filterNot { it.offer.key in known }.sortedBy { it.order }
        FeedRow(pkg, options, comparison)
    }.sortedBy { row ->
        row.pkg !in live && row.alternatives.firstOrNull()?.older==true
    }
}

internal fun finding(o: Offer, base: InstalledEdition, kind: ResultKind): ReleaseLabel = when {
    kind == ResultKind.Downgrade -> ReleaseLabel(ReleaseLight.RISK, "DOWNGRADE")
    o.packageConflict -> ReleaseLabel(ReleaseLight.RISK, "Other package")
    o.cert == PUBLIC_TEST -> ReleaseLabel(ReleaseLight.RISK, "Public test key")
    o.cert.isNotBlank() && base.signer.isNotBlank() && o.cert != base.signer ->
        ReleaseLabel(ReleaseLight.RISK, "Different signer")
    o.needsSiteCheck -> ReleaseLabel(ReleaseLight.CHECK, "Browser check")
    o.stage=="browser" && o.issue.contains("queued",true) -> ReleaseLabel(ReleaseLight.CHECK, "Download queued")
    o.verification.endsWith(" review") -> ReleaseLabel(ReleaseLight.CHECK, "Check certificate")
    o.issue.startsWith("Stale") -> ReleaseLabel(ReleaseLight.CHECK, "Recheck file")
    kind == ResultKind.Rebuild -> ReleaseLabel(ReleaseLight.CHECK, "Same version or build")
    kind == ResultKind.Unverified -> ReleaseLabel(ReleaseLight.CHECK, "Listed only")
    kind == ResultKind.Upgrade -> ReleaseLabel(ReleaseLight.READY, "Matching update")
    base.variant.isNotBlank() && o.variantId != base.variant -> ReleaseLabel(ReleaseLight.CHECK, "Different edition")
    else -> ReleaseLabel(ReleaseLight.CHECK, "Check compatibility")
}

internal val Offer.needsSiteCheck: Boolean get() =
    !actionable && issue.contains("owner verification", ignoreCase = true)

internal val Offer.editionForDisplay: String get() = displayEdition.trim().takeUnless {
    it.isBlank() || it.equals(sourceTitle, true) || it.equals(publisher, true) || it == "Edition unconfirmed"
} ?: "Edition not listed"

internal val Offer.shownVersion: String get() = reportedVersion.ifBlank { "Version not listed" }

internal fun AppUpdate.sourceLine(): String {
    val origin = reviewOffer?.sourceTitle ?: displayName(source.id)
    val project = releaseMeta?.repo.orEmpty()
    return if (project.isBlank() || origin.contains(project, true)) origin else "$origin · $project"
}

internal fun AppUpdate.editionLine(): String {
    reviewOffer?.let { return it.editionForDisplay }
    val edition = listOfNotNull(releaseMeta?.edition, releaseMeta?.flavour)
        .filter(String::isNotBlank).distinct().joinToString(" · ")
    if (edition.isNotEmpty()) return edition
    val train = version.track()
    return when {
        train != "stable" -> train.replaceFirstChar { it.uppercase() } + " · Edition not listed"
        isPreRelease -> "Preview · Edition not listed"
        else -> "Edition not listed"
    }
}

// Fetch only locally retained files/listings. A new policy generation cannot reuse an old permission.
internal fun Tracked.feedEvidence(): FeedEvidence {
    val snap = if (enabled) cache() else null
    if (snap == null) return FeedEvidence()
    val alternatives = snap.items.groupBy { it.pkg }.mapNotNull { (pkg, rows) ->
        if (pkg !in Policies.following || !Policies.active(pkg)) return@mapNotNull null
        val visible = ranked(rows).filterNot(::skipped).distinctBy { it.key }
        if (visible.isEmpty()) return@mapNotNull null
        val appInfo = installed(pkg) ?: return@mapNotNull null
        val base = Policies.baseline(pkg)?.takeIf {
            it.at == appInfo.lastUpdateTime && it.code == appInfo.code() && it.name == appInfo.versionName.orEmpty()
        } ?: baseline(pkg, visible) ?: return@mapNotNull null
        val name = Policies.inventoryApp(pkg)?.name ?: runCatching {
            appInfo.applicationInfo?.loadLabel(app.packageManager)?.toString()
        }.getOrNull() ?: pkg
        val monitor = Policies.book.behaviourFor(pkg) == "Monitor"
        val rules = Policies.book.rules(pkg)
        val options = otherReleases(visible, base, rules).map { (offer, _) ->
            val kind = classify(offer, base, rules)
            val status = if (kind == ResultKind.Upgrade) ReleaseLabel(ReleaseLight.CHECK, "Check version rules")
                else finding(offer, base, kind)
            Comparison(name, base, offer, status, cachedReview(offer) != null, monitor)
        }
        if (options.isEmpty()) null else pkg to options
    }.sortedBy { it.second.first().title.lowercase() }.toMap()
    return FeedEvidence(alternatives, snap.problems.distinct())
}

@Composable internal fun rememberFeed(checking: Boolean, revision: Int): FeedEvidence {
    val context = LocalContext.current
    val store = remember(context) { Tracked(context) }
    val epoch by Policies.epoch.collectAsStateWithLifecycle()
    val result by produceState<Pair<Long, FeedEvidence>?>(null, epoch, checking, revision) {
        if (!checking) {
            val generation = epoch
            val rows = withContext(Dispatchers.IO) {
                try { store.feedEvidence() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { FeedEvidence(issues = listOf("Couldn’t read saved releases. Check again.")) }
            }
            value = generation to rows
        }
    }
    return result?.takeIf { it.first == epoch }?.second ?: FeedEvidence()
}

internal fun Offer.sameFileAs(previous: Offer) =
    key == previous.key && provider == previous.provider && version == previous.version &&
    code == previous.code && cert == previous.cert && bytes == previous.bytes &&
    displayEdition == previous.displayEdition && variantId == previous.variantId

// A listing can gain verified metadata, but cannot contradict what was already shown.
internal fun Offer.matchesResolved(file: Offer): Boolean {
    if (pkg != file.pkg || provider != file.provider || label != file.label || origin != file.origin) return false
    if (cert.isNotBlank() && cert != file.cert || code > 0 && code != file.code) return false
    if (Tracked.hex64.matches(revision) && revision != file.revision) return false
    val advertised = reportedVersion
    if (advertised.isNotBlank() && advertised != file.reportedVersion && progression(advertised,file.reportedVersion) != 0) return false
    if (listing?.edition?.isNotBlank()==true && listing.edition != file.listing?.edition) return false
    if (listing?.variant?.isNotBlank()==true && listing.variant != file.listing?.variant) return false
    if (channel?.advertised?.isNotBlank()==true && channel.advertised != file.channel?.advertised) return false
    return true
}


internal val Offer.packageConflict get() = stage=="mismatch" ||
    !actionable && (issue.contains("Different package",true) || issue.contains("check package mapping",true))

// The publisher's /file/ selectors expire after one click. Use a public file page
// or the release's version picker, never copy an opaque transfer link.
internal val Offer.publicMirror: String? get() = listing?.mirror?.takeIf {
    provider=="RockMods" && needsSiteCheck && !packageConflict &&
        it.matches(Regex("""https://devuploads\.com/[a-zA-Z0-9_-]{5,32}(?:\.html)?"""))
}

internal val Offer.webPage:String get() {
    publicMirror?.let { return it }
    val v=listing?.version.orEmpty()
    if (provider=="RockMods" && v.isNotBlank() &&
        origin.matches(Regex("""https://www\.rockmods\.net/apps/[a-zA-Z0-9_-]+"""))) {
        val page=listing?.downloadPage.orEmpty()
        val prefix=origin.replace("/apps/","/download/")
        if (page.substringBefore('?') in setOf(prefix,prefix+"/")
            && page.substringAfter('?', "").matches(Regex("""version=[a-zA-Z0-9.()+_%-]{1,160}"""))
            && runCatching{java.net.URLDecoder.decode(page.substringAfter("?version="),"UTF-8").trim(' ')==v}.getOrDefault(false)) return page
    }
    if (provider=="RockMods" && !packageConflict &&
        origin.matches(Regex("""https://www\.rockmods\.net/apps/[a-zA-Z0-9_-]+""")) &&
        v.matches(Regex("""[a-zA-Z0-9.()+ _-]{1,52}""")))
        return origin.replace("/apps/","/download/")+"?version="+java.net.URLEncoder.encode(v,"UTF-8")
    return post.ifBlank { origin }
}

internal fun Offer.siteAdvice(now:Long):String {
    val wait=retryAfter-now
    val site=if(publicMirror!=null)"DevUploads" else "The site"
    val retry=if(wait in 1..86400)" Server retry in ${(wait+59)/60} min." else ""
    return "$site needs a browser check. Save the file, then tap Import APK.$retry"
}

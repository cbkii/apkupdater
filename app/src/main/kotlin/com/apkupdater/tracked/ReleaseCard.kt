package com.apkupdater.tracked

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.apkupdater.data.ui.ApkMirrorSource
import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.data.ui.Link
import com.apkupdater.ui.component.*
import com.apkupdater.util.formatBytes
import com.apkupdater.viewmodel.UpdatesViewModel

@Composable internal fun ReleaseSignal(finding: ReleaseLabel) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    val ink = when (finding.signal) {
        ReleaseLight.READY -> if (dark) Color(0xFF87DEA4) else Color(0xFF115829)
        ReleaseLight.CHECK -> if (dark) Color(0xFFFFCD75) else Color(0xFF714600)
        ReleaseLight.RISK -> if (dark) Color(0xFFFFB4AB) else Color(0xFF96211E)
    }
    Row(Modifier.background(ink.copy(alpha = 0.10f), MaterialTheme.shapes.small)
        .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).background(ink, CircleShape))
        Text(finding.label, color = ink, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

internal fun AppUpdate.updateFinding(): ReleaseLabel = when {
    reviewOffer?.cert == PUBLIC_TEST -> ReleaseLabel(ReleaseLight.RISK, "Public test key")
    reviewOffer?.verification?.endsWith(" review") == true -> ReleaseLabel(ReleaseLight.CHECK, "Check certificate")
    reviewOffer?.issue?.startsWith("Stale") == true -> ReleaseLabel(ReleaseLight.CHECK, "Recheck file")
    reviewOffer != null -> ReleaseLabel(ReleaseLight.READY, "Matching update")
    else -> ReleaseLabel(ReleaseLight.READY, "Newer version")
}

@Composable internal fun ReleaseCard(
    modifier: Modifier, row: FeedRow, update: AppUpdate?, once: Boolean,
    vm: UpdatesViewModel, busy: Boolean, compare: () -> Unit, download: (Offer) -> Unit,
    install: () -> Unit, skip: () -> Unit, info: () -> Unit, uninstall: () -> Unit
) {
    val manual = if (update == null) row.alternatives.first() else null
    val pkg = row.pkg
    val title = update?.name ?: manual!!.title
    val from = update?.oldVersion ?: manual!!.base.name
    val file = update?.reviewOffer ?: manual?.offer
    val version = update?.version ?: file!!.shownVersion
    val origin = update?.sourceLine() ?: file!!.sourceTitle
    val edition = update?.editionLine() ?: file!!.editionForDisplay
    val size = file?.sizeText()?.takeUnless { it == "Size unknown" || it == "Size not listed" }?.replace(" on DevUploads"," listed")
        ?: update?.link?.fileSize?.takeIf { it > 0 }?.let(::formatBytes)
    val active = update?.isInstalling == true
    val browser = update != null && (update.link is Link.Url && update.link.link.isBlank() ||
        update.source == ApkMirrorSource && (!vm.isApkMirrorDirect(update) || vm.isApkMirrorPaused(update)))
    val finding = when {
        manual != null -> manual.finding
        browser -> ReleaseLabel(ReleaseLight.CHECK, "Download on website")
        else -> update!!.updateFinding()
    }
    val canFetch = manual != null && !manual.monitor && file?.packageConflict != true && file?.stage != "monitor"
    val old = manual?.older == true
    val conflict = file?.packageConflict == true
    val site = manual!=null && !manual.monitor && !manual.cached && (file?.publicMirror!=null ||
        conflict && file?.origin?.startsWith("https://www.rockmods.net/apps/")==true)
    val context=androidx.compose.ui.platform.LocalContext.current
    var confirm by remember(pkg, file, from) { mutableStateOf(false) }
    fun proceed(){
        when {
            site -> openWebsite(context,file.webPage)
            update != null -> install()
            canFetch -> download(manual.offer)
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},
        title={Text("Review a downgrade?")},
        text={Text("$title\nInstalled  $from\nOffered  $version · $origin\n\n"+
            (if(conflict)"The publisher lists another package. You can open its page, but this file cannot update the installed app."
             else "This release is older or has a lower Android build number. Android may reject it. Continuing does not install it or add it to Update All."))},
        dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}},
        confirmButton={TextButton(enabled=!busy,onClick={confirm=false;proceed()}){
            Text(if(site)"Open page" else "Review file")
        }})
    TvFocusCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(enabled = !active, onClickLabel = "Compare releases", onClick = compare),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LoadingImageApp(pkg, Modifier.size(36.dp), padding = 1.dp)
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(title.ifBlank { pkg }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold)
                            ReleaseSignal(finding)
                        }
                        Text(from.ifBlank { "Installed" } + " → " + version,
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    }
                }
                TvCardMoreButton(pkg, info, uninstall, enabled = !active, skipRelease = if (update != null) skip else null)
            }
            Text(listOfNotNull(origin, edition.takeUnless { it.equals(origin,true) },size).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val note = when {
                once -> "Selected once"
                manual?.monitor == true -> "Watch only"
                conflict -> "Different package · site only"
                file?.needsSiteCheck == true -> "Save in browser, then Compare → Import APK"
                update != null && !vm.isBatchInstallable(update) -> "Individual update only"
                else -> null
            }
            if(note!=null) Text(note,style=MaterialTheme.typography.labelMedium)
            if (active) DownloadProgress(update.progress, update.total)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (active) {
                    OutlinedButton(onClick = { vm.userCancelInstall(update.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Cancel download")
                    }
                } else {
                    if (update != null && file == null && !browser) TvDownloadButton(update, vm::downloadToFolder)
                    OutlinedButton(onClick = compare, modifier = Modifier.weight(1f)) { Text("Compare") }
                    if (update != null || canFetch || site) {
                        val colors = if(old) ButtonDefaults.buttonColors(
                            containerColor=MaterialTheme.colorScheme.errorContainer,
                            contentColor=MaterialTheme.colorScheme.onErrorContainer) else ButtonDefaults.buttonColors()
                        Button(onClick = { if(old) confirm=true else proceed() },
                            colors=colors, enabled = !busy, modifier = Modifier.weight(if (update != null || old || site || file?.needsSiteCheck==true) 1.45f else 1f)) {
                            Text(when {
                                old -> "Downgrade…"
                                site && conflict -> "View listing"
                                site -> "Open mirror"
                                browser -> "Open source"
                                update != null -> "Update"
                                manual?.cached == true -> "View APK"
                                file?.needsSiteCheck == true || file?.issue?.contains("retry",true)==true -> "Retry download"
                                else -> "Download"
                            }, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun ReleaseSummary(ready: List<AppUpdate>, evidence: FeedEvidence, failed: Boolean) {
    val packages = ready.filterNot { it.isInstalled }.map { it.packageName }.toSet()
    val extra = evidence.byApp.keys.count { it !in packages }
    var explain by remember { mutableStateOf(false) }
    val count = if (packages.size == 1) "1 update" else "${packages.size} updates"
    val label = listOfNotNull(count, if (extra > 0) "$extra to compare" else null,
        if (failed) "Check failed" else if (evidence.issues.isNotEmpty()) "Source issues" else null)
    TextButton(onClick = { explain = true }, modifier = Modifier.fillMaxWidth()) {
        Text(label.joinToString(" · "), style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Outlined.Info, contentDescription = "How to read release labels", modifier = Modifier.size(18.dp))
    }
    if (explain) AlertDialog(onDismissRequest = { explain = false },
        title = { Text("Which release should I use?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ReleaseSignal(ReleaseLabel(ReleaseLight.READY, "Newer version"))
                Text("Matches your update rules. The downloaded file still needs checking.")
                ReleaseSignal(ReleaseLabel(ReleaseLight.CHECK, "Compare first"))
                Text("A different edition, rebuild or listing needs a decision. Download to inspect the file.")
                ReleaseSignal(ReleaseLabel(ReleaseLight.RISK, "Compatibility risk"))
                Text("DOWNGRADE marks an older version or Android build. These appear last and never enter Update All. Other red labels warn about signing or package conflicts.")
                Text("Comparison files never enter Update All. The badge counts apps with matching updates.")
                if (failed) Text("Check failed. These are saved results. Retry from Home.")
                evidence.issues.forEach { Note(Channels.notice(it)) }
            }
        },
        confirmButton = { TextButton(onClick = { explain = false }) { Text("Got it") } }
    )
}

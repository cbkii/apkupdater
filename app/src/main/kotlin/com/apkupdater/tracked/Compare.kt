package com.apkupdater.tracked

import android.content.Intent
import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.viewmodel.UpdatesViewModel
import com.apkupdater.util.formatBytes
import android.net.Uri
import android.content.pm.PackageManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun Section(title:String, body:@Composable ColumnScope.()->Unit){
    var open by remember { mutableStateOf(false) }
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().clickable{open=!open}.padding(vertical=13.dp),verticalAlignment=Alignment.CenterVertically){
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
        Text(if(open)"−" else "+",color=MaterialTheme.colorScheme.primary)
    }
    if(open)Column(verticalArrangement=Arrangement.spacedBy(6.dp),content=body)
}
@Composable internal fun Note(s:String){
    if(s.isNotBlank())Text(s,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable fun FileSummary(r:Review){
    val pm=LocalContext.current.packageManager
    val name=remember(r.offer.pkg){runCatching{pm.getApplicationLabel(pm.getApplicationInfo(r.offer.pkg,0)).toString()}.getOrDefault(r.offer.pkg)}
    Text(name,style=MaterialTheme.typography.titleLarge)
    Text(r.version.ifBlank{r.offer.version},style=MaterialTheme.typography.headlineSmall)
    Note(listOf(r.offer.sourceTitle,r.offer.displayEdition).distinctBy{it.lowercase()}.joinToString(" · "))

    val high=r.result.severity==Severity.HIGH
    Surface(color=if(high)MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,shape=MaterialTheme.shapes.medium){
        Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(r.result.severity.title+" · "+r.result.prediction,style=MaterialTheme.typography.titleSmall)
            r.result.findings.filter{it.severity!=Severity.INFO}.sortedByDescending{it.severity}.distinctBy{it.text}.forEach{
                Text(it.text,style=MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
@Composable fun PermissionChanges(added:List<String>,removed:List<String>){
    val pm=LocalContext.current.packageManager
    Section("Permissions · ${added.size} added · ${removed.size} removed"){
        for((mark,keys) in listOf("+" to added,"−" to removed))for(key in keys){
            val description=remember(key){runCatching{pm.getPermissionInfo(key,0).loadLabel(pm).toString()}.getOrDefault(key)}
            Text("$mark $description",style=MaterialTheme.typography.bodyMedium)
            if(key!=description)Note(key)
        }
    }
}
@Composable fun FileEvidence(r:Review){
    if(!r.bundle && r.result.handoff)PermissionChanges(r.added,r.removed)
    Section("Signing & technical evidence"){
        Note(r.offer.pkg)
        Note(r.report)
        r.result.findings.filter{it.severity==Severity.INFO}.forEach{Note(it.text)}
        Note(r.components)
        Note("Signature schemes · "+r.schemes.ifEmpty{"See split checks"})
        if(r.cert.isNotBlank())Note("Certificate SHA-256\n"+r.cert)
        Note("File SHA-256\n"+r.sha)
        Note("${r.file.length()} bytes")
    }
}
private fun Offer.verdict(cert:String)=when{
    this.cert==PUBLIC_TEST->"High risk · Public test key"
    this.cert.isNotEmpty() && cert.isNotEmpty() && this.cert!=cert->"High risk · Different signing certificate. Android may reject this update."
    verification.endsWith(" review")->"Caution · "+verification.removeSuffix(" review")
    this.cert.isNotEmpty() && this.cert==cert->"Matching signer"
    else->"Not verified"
}
@Composable internal fun Link(label:String,url:String){
    val c=LocalContext.current
    if(url.startsWith("https://"))TextButton(onClick={openWebsite(c,url)}){Text(label)}
}

internal fun openWebsite(c:android.content.Context,url:String){
    if(url.startsWith("https://"))
        runCatching { c.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }.onFailure {
            android.widget.Toast.makeText(c,"No app to open link",android.widget.Toast.LENGTH_SHORT).show()
        }
}

@Composable private fun CompareTable(rows:List<Offer>,installed:String,code:Long,cert:String,base:Set<String>,baseline:Offer?){
    var only by remember {mutableStateOf(false)}
    val data=listOf(
        "Version" to (listOf(installed)+rows.map{it.version}),
        "Edition" to (listOf(baseline?.editionForDisplay.orEmpty())+rows.map{it.editionForDisplay}),
        "Source" to (listOf(baseline?.sourceTitle?:"Device")+rows.map{it.sourceTitle}),
        "Publisher" to (listOf(baseline?.sourceTitle.orEmpty())+rows.map{it.channel?.original.orEmpty().ifBlank{it.sourceTitle}}),
        "Listed ABI" to (listOf(baseline?.listing?.abi.orEmpty())+rows.map{it.listing?.abi.orEmpty()}),
        "Mod credit" to (listOf(baseline?.listing?.credit.orEmpty())+rows.map{it.listing?.credit.orEmpty()}),
        "Signing" to (listOf("Baseline")+rows.map{it.verdict(cert)}),
        "Build" to (listOf("Installed")+rows.map{if(it.code==0L)"Unknown" else compareBuild(code,it.code,it.issue=="Installed file")}),
        "Permissions" to (listOf("${base.size} requested")+rows.map{o->o.facts?.let{"+${(it.permissions-base).size}  −${(base-it.permissions.toSet()).size}"}.orEmpty()}),
        "Markers" to (listOf(baseline?.facts?.markers.orEmpty().joinToString())+rows.map{it.facts?.markers.orEmpty().joinToString()}),
        "Size" to (listOf(baseline?.sizeText().orEmpty())+rows.map{it.sizeText()}),
        "Published" to (listOf(baseline?.releaseDate.orEmpty())+rows.map{it.releaseDate})
    )
    Row(verticalAlignment=Alignment.CenterVertically){
        Text("Differences only",Modifier.weight(1f));Switch(only,{only=it})
    }
    BoxWithConstraints(Modifier.fillMaxWidth()){
    val span=(maxWidth/(rows.size+1)).coerceIn(104.dp,175.dp)
    Column(Modifier.horizontalScroll(rememberScrollState())){
        Row{(listOf("Installed")+rows.indices.map{"Release ${it+1}"}).forEach{
            Text(it,Modifier.width(span),style=MaterialTheme.typography.titleSmall)
        }}
        data.filter{it.second.any(String::isNotBlank) && (!only || it.second.distinct().size>1)}.forEach{(key,values)->
            Text(key,Modifier.padding(top=9.dp),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
            Row(Modifier.height(IntrinsicSize.Min)){
                values.forEachIndexed{i,v->
                    val diff=i>0 && v.isNotBlank() && v!=values.first()
                    Text(v.ifBlank{"Unknown"},Modifier.width(span).fillMaxHeight().background(
                        if(diff)MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant
                    ).padding(6.dp),color=if(diff)MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
}
@Composable fun Releases(store:Tracked,pkg:String,rows:List<Offer>,busy:Boolean,
    download:(Offer)->Unit,pick:(Offer,Boolean)->Unit,skip:(Offer)->Unit,change:(Rule)->Unit,only:String?=null,
    vm: UpdatesViewModel?=null, options:List<AppUpdate> = emptyList(), selectedKey:String?=null, highlighted:String?=null, close:()->Unit={}){
    val pm=store.app.packageManager
    val app=remember(pkg){pm.getPackageInfo(pkg,PackageManager.GET_PERMISSIONS)}
    val permissions=app.requestedPermissions.orEmpty().toSet()
    val cert by produceState("",pkg){value=withContext(Dispatchers.IO){store.installedSigner(pkg)}}
    val rule=Policies.book.apps[pkg]?:Rule()
    val installed by produceState<InstalledEdition?>(null,pkg,rows){
        value=withContext(Dispatchers.IO){store.baseline(pkg,rows)}
    }
    val rules=Policies.book.rules(pkg)
    val eligible=installed?.let{upgrades(rows,it,rules)}.orEmpty()
    val states=rows.associateWith{o->
        val result=installed?.let{classify(o,it,rules)}?:ResultKind.Unverified
        if(result==ResultKind.Upgrade && o !in eligible)ResultKind.Alternative else result
    }
    val baseline=rows.firstOrNull{states[it]==ResultKind.Installed}

    var chosen by remember(pkg,rows){mutableStateOf(emptySet<String>())}
    val selected=rows.filter{it.key in chosen}
    var comparing by remember{mutableStateOf(false)}
    if(comparing && selected.isNotEmpty()){
        Dialog({comparing=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.fillMaxSize()){
                Column(Modifier.safeDrawingPadding().padding(12.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        NavigateUp { comparing=false }
                        Text("Compare editions",style=MaterialTheme.typography.titleLarge)
                    }
                    Column(Modifier.verticalScroll(rememberScrollState())){
                        CompareTable(selected,app.versionName.orEmpty(),app.code(),cert,permissions,baseline)
                    }
                }
            }
        }
    }
    val ordered=rows.filter{only==null || it.key==only}.distinctBy{it.key}.sortedBy {
        when {
            it.key==selectedKey || it.key==highlighted -> 0
            states[it]==ResultKind.Installed || it.issue=="Installed file" -> 4
            store.skipped(it) -> 3
            states[it]==ResultKind.Upgrade -> 1
            else -> 2
        }
    }
    ordered.forEach{o->key(o.key){
        val skipped=store.skipped(o)
        val downloaded by produceState(false,o.key){value=withContext(Dispatchers.IO){store.cachedReview(o)!=null}}
        val checked=o.key in chosen
        val preferred=rule.preferredVariant==o.variantId || rule.preferredVariant.isEmpty() && Policies.rank(o)<0 && (installed?.variant.isNullOrBlank() || installed?.variant==o.variantId)
        val status=states.getValue(o)
        val candidate=options.singleOrNull { it.reviewOffer?.sameFileAs(o)==true }
        val signal=when {
            status==ResultKind.Installed || o.issue=="Installed file" || skipped -> null
            status==ResultKind.Upgrade && vm!=null && candidate==null -> ReleaseLabel(ReleaseLight.CHECK,"Recheck availability")
            else -> installed?.let{finding(o,it,status)}
        }
        OutlinedCard(Modifier.fillMaxWidth()){
            Column(Modifier.padding(horizontal=12.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        if(signal!=null)ReleaseSignal(signal)
                        else Note(if(skipped)"Skipped" else if(status==ResultKind.Installed || o.issue=="Installed file")"Installed" else "Checking…")
                        if(o.key==selectedKey)Note("Selected for update")
                        else if(o.key==highlighted && ordered.size>1 && ordered.count{it.issue!="Installed file"}>1)Note("Shown in Updates")
                        else if(preferred)Note("Preferred")
                        Text(o.shownVersion,style=MaterialTheme.typography.titleLarge)
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        if(only==null){
                        if(checked)TextButton(onClick={comparing=true}){Text("Compare ${chosen.size}")}
                        else if(o!=baseline)Text("Select",style=MaterialTheme.typography.labelSmall)
                        if(o!=baseline)Checkbox(checked,{chosen=if(it)chosen+o.key else chosen-o.key})
                        }
                    }
                    var menu by remember{mutableStateOf(false)}
                    Box {
                        IconButton(onClick={menu=true}){Icon(Icons.Default.MoreVert,"Release options")}
                        DropdownMenu(menu,{menu=false}){
                            val variant=o.displayEdition
                            val id=o.variantId
                            val source=o.sourceTitle
                            val options=listOf(
                                "Prefer edition · $variant" to "First among matching upgrades. No edition switch.",
                                "Restrict to $variant" to "Hide competing variants across sources.",
                                "Prefer source · $source" to "Check here first. Allow other permitted sources.",
                                "Restrict to $source" to "No fallback to other sources.",
                                "Exclude this variant" to "Hide future releases of $variant.",
                                (if(skipped)"Undo skip" else "Skip this release") to "Applies to this file only.",
                                "Import APK for this release" to "Check a file against this listing.",
                                "Browse all files" to "Choose a file without assuming its source.")
                            options.forEachIndexed{action,(title,note)->DropdownMenuItem(
                                text={Column{Text(title); Note(note)}},
                                enabled=!busy && (action !in listOf(0,1,4) || o.code>0 && o.cert.isNotBlank()) &&
                                    (action!=5 || o.revision.isNotBlank()),
                                onClick={
                                    menu=false
                                    when(action){
                                        6,7->pick(o,action==7)
                                        5->skip(o)
                                        else->change(when(action){
                                            0->rule.copy(preferredVariant=id,variantName=variant,favourite="")
                                            1->rule.copy(preferredVariant=id,onlyVariant=id,variantName=variant,favourite="")
                                            2->rule.copy(preferredSource=o.provider)
                                            3->rule.copy(onlySource=o.provider,preferredSource=o.provider)
                                            else->rule.copy(excludedVariants=rule.excludedVariants+id,
                                                preferredVariant=rule.preferredVariant.takeUnless{it==id}.orEmpty(),
                                                onlyVariant=rule.onlyVariant.takeUnless{it==id}.orEmpty())
                                        })
                                    }
                                })
                            }
                        }
                    }
                }
                if(status==ResultKind.Alternative && signal?.signal!=ReleaseLight.RISK && !o.needsSiteCheck && o.code>0)
                    installed?.let{otherReason(o,it,status)}?.takeIf{it!=o.issue && it!=signal?.label}?.let{Note(it)}
                Text(o.editionForDisplay,style=MaterialTheme.typography.titleSmall)
                Text(listOf(o.channel?.original.orEmpty(),o.sourceTitle).filter{it.isNotBlank()}.distinct().joinToString(" via "),style=MaterialTheme.typography.bodyMedium)
                Note(o.releaseDetails)
                o.listing?.let { info->
                    if(info.credit.isNotBlank() && only==null)Note("Modified by "+info.credit)
                }
                if(o.issue.contains("Different edition"))Note("This edition differs from the installed one. Download to check signing and compatibility.")
                val verdict=o.verdict(cert)
                if(o.packageConflict)Note("The listed package does not match this app. Check the source mapping.")
                else if(status==ResultKind.Downgrade)Note("Older than installed. Manual review only. Android may refuse a downgrade.")
                else if(signal?.signal==ReleaseLight.RISK)Note("Android may refuse an in-place update.")
                else if(verdict!="Not verified" && signal?.signal!=ReleaseLight.READY)Note(verdict)
                if(o.needsSiteCheck && !o.packageConflict && !skipped && store.canSend(o)){
                    Note(o.siteAdvice(System.currentTimeMillis()/1000))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        val context=LocalContext.current
                        Button(enabled=!busy,onClick={openWebsite(context,o.webPage)},modifier=Modifier.weight(1f)){
                            Text(if(o.publicMirror!=null)"Open mirror" else "Open site")
                        }
                        OutlinedButton(enabled=!busy,onClick={pick(o,false)},modifier=Modifier.weight(1f)){Text("Import APK")}
                    }
                }
                else if(!o.packageConflict && o.issue.isNotBlank() && o.issue!="Installed file" && !o.issue.startsWith("listing · Different edition"))
                    Note(if(o.issue.startsWith("Stale")) "Cached listing · recheck before use" else o.issue)
                Row(verticalAlignment=Alignment.CenterVertically){
                    if(status!=ResultKind.Installed && o.issue!="Installed file" && !skipped && !o.packageConflict)
                        if(o.needsSiteCheck)TextButton(enabled=!busy && store.canSend(o),onClick={download(o)}){
                            Text("Retry server")
                        }else Button(enabled=!busy && store.canSend(o),onClick={download(o)}){
                            Text(when{
                                downloaded->"View downloaded APK"
                                status==ResultKind.Downgrade->"Review older APK"
                                o.actionable || o.stage=="alternative" || o.issue.contains("Different edition")->"Download APK"
                                else->"Retry download"
                            })
                        }
                    Link(if(o.post.isNotBlank())"Post" else if(o.packageConflict)"View listing" else "Source",
                        if(o.packageConflict)o.webPage else o.post.ifBlank{o.origin})
                }
                if(only==null && vm!=null && candidate!=null && !skipped)
                    ReleasePreference(vm,candidate,o.key==selectedKey,busy,close)
                if(only==null)Section("What changed"){
                    o.listing?.let { info->
                        if(info.claims.isNotEmpty()){
                            Text("Advertised by RockMods",style=MaterialTheme.typography.labelLarge)
                            info.claims.forEach{Note("• $it")}
                        }
                    }
                    if(status==ResultKind.Upgrade)Note(o.hint)
                    if(o.code>0)Text("Android build · ${app.code()} → ${o.code}")
                    val facts=o.facts
                    if(facts==null)Note("Review the APK to check permissions and signing.")
                    else{
                        Note("Modification markers · "+facts.markers.joinToString().ifBlank{"None confirmed"})
                        Note(facts.versions.joinToString())
                        Note("Markers alone do not establish which features are enabled.")
                        PermissionChanges((facts.permissions-permissions).sorted(),(permissions-facts.permissions.toSet()).sorted())
                    }
                }
                Section("Source & verification"){
                    Link("Original publisher",o.channel?.originalPost.orEmpty())
                    Link("Download location",o.channel?.location.orEmpty().ifBlank{o.origin})
                    Note("${o.stage} · ${o.verification}")
                    Note(store.last(o))
                    o.facts?.let{Note("${it.components} components · ${it.abi.joinToString()} · ${it.embedded} embedded · ${it.schemes.joinToString()}")}
                    o.listing?.let { info->
                        Note(listOf(info.version,info.variant,info.abi,info.size).filter{it.isNotBlank()}
                            .joinToString(" · ").let{if(it.isBlank())"" else "Website listing · $it"})
                        if(info.options.size>1)Note("Download options · "+info.options.joinToString(" / "))
                    }
                    Note(o.evidence)
                    Note(o.cert);Note(o.revision)
                }
            }
        }
    }}
}

@Composable private fun ReleasePreference(vm:UpdatesViewModel, offer:AppUpdate, chosen:Boolean, busy:Boolean, close:()->Unit) {
    val active = !busy && !offer.isInstalling && !vm.queue.busy
    val preferred = Policies.book.preferredProvider(offer.packageName)==offer.providerId()
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        if(!chosen) OutlinedButton(enabled=active,onClick={vm.chooseOnce(offer);close()}) { Text("Use once") }
        if(!preferred) TextButton(enabled=active,onClick={vm.prefer(offer);close()}) { Text("Prefer source") }
        else Note("Preferred source")
    }
}

// Show native providers alongside companion releases without fabricating a catalogue offer.
@Composable internal fun NativeComparison(vm:UpdatesViewModel, options:List<AppUpdate>, selected:AppUpdate?,
                                         busy:Boolean,close:()->Unit) {
    val state by vm.state().collectAsState()
    val showSkipped by vm.showSkipped.collectAsState()
    val pkg=options.firstOrNull()?.packageName
    val skipped=if(!showSkipped || pkg==null) emptyList() else
        state.skipped().filter { it.packageName==pkg && !it.watched && Policies.isUpgrade(it) }
    (options+skipped).filter { it.reviewOffer==null }.sortedBy { it!=selected }.forEach { item ->
        key(item.choice()) {
            val chosen=item.choice()==selected?.choice()
            OutlinedCard(Modifier.fillMaxWidth()){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    if(item in skipped) Note("Skipped") else ReleaseSignal(item.updateFinding())
                    if(chosen)Note("Selected for update")
                    Text(item.version,style=MaterialTheme.typography.titleLarge)
                    Text(item.editionLine(),style=MaterialTheme.typography.titleSmall)
                    Text("From "+item.sourceLine())
                    Note(listOfNotNull(item.link.fileSize.takeIf{it>0}?.let(::formatBytes), item.arch,
                        item.updateDate).filter{it.isNotBlank()}.joinToString(" · "))
                    if(item in skipped)TextButton(enabled=!busy,onClick={vm.ignoreVersion(item.id,false);close()}) {Text("Undo skip")}
                    else {
                        if(!vm.isBatchInstallable(item))Note("Update individually")
                        ReleasePreference(vm,item,chosen,busy,close)
                    }
                    if(item.whatsNew.isNotBlank())Section("What’s new"){Note(item.whatsNew)}
                    if(item.sourceUrl.isNotBlank())Link("Source",item.sourceUrl)
                }
            }
        }
    }
}

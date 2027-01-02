package com.apkupdater.tracked

import android.content.Intent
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
    if(url.startsWith("https://"))TextButton(onClick={
        runCatching { c.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }.onFailure {
            android.widget.Toast.makeText(c,"No app to open link",android.widget.Toast.LENGTH_SHORT).show()
        }
    }){Text(label)}
}

@Composable private fun CompareTable(rows:List<Offer>,installed:String,code:Long,cert:String,base:Set<String>,baseline:Offer?){
    var only by remember {mutableStateOf(false)}
    val data=listOf(
        "Version" to (listOf(installed)+rows.map{it.version}),
        "Edition" to (listOf(baseline?.displayEdition.orEmpty())+rows.map{it.displayEdition}),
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
    download:(Offer)->Unit,pick:(Offer,Boolean)->Unit,skip:(Offer)->Unit,change:(Rule)->Unit,only:String?=null){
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
    rows.filter{only==null || it.key==only}.forEach{o->key(o.key){
        val skipped=store.skipped(o)
        val downloaded by produceState(false,o.key){value=withContext(Dispatchers.IO){store.cachedReview(o)!=null}}
        val checked=o.key in chosen
        val preferred=rule.preferredVariant==o.variantId || rule.preferredVariant.isEmpty() && Policies.rank(o)<0 && (installed?.variant.isNullOrBlank() || installed?.variant==o.variantId)
        val status=states.getValue(o)
        OutlinedCard(Modifier.fillMaxWidth()){
            Column(Modifier.padding(horizontal=12.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(listOfNotNull(if(skipped)"Skipped" else null,if(preferred)"Preferred" else null,when(status){
                            ResultKind.Alternative->"Other release"
                            ResultKind.Upgrade->"Update available"
                            ResultKind.Downgrade->"Older version"
                            ResultKind.Rebuild->"Same version"
                            else->status.name
                        }).joinToString(" · "),
                            style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                        Text(o.version.ifBlank{"Version unknown"},style=MaterialTheme.typography.titleLarge)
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
                installed?.let{otherReason(o,it,status)}?.takeIf{it!=o.issue && !it.startsWith("Different signer") && status!=ResultKind.Rebuild}?.let{Note(it)}
                if(!o.displayEdition.equals(o.sourceTitle,true))Text(o.displayEdition,style=MaterialTheme.typography.titleSmall)
                Text(listOf(o.channel?.original.orEmpty(),o.sourceTitle).filter{it.isNotBlank()}.distinct().joinToString(" via "),style=MaterialTheme.typography.bodyMedium)
                Note(o.releaseDetails)
                o.listing?.let { info->
                    if(info.credit.isNotBlank() && only==null)Note("Modified by "+info.credit)
                }
                if(o.issue.contains("Different edition"))Note("This edition differs from the installed one. Download to check signing and compatibility.")
                val verdict=o.verdict(cert)
                Text(verdict,color=if(verdict.startsWith("High"))MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    style=MaterialTheme.typography.labelLarge)
                if(o.issue.isNotBlank() && o.issue!="Installed file" && !o.issue.startsWith("listing · Different edition"))
                    Note(if(o.issue.startsWith("Stale")) "Cached listing · recheck before use" else o.issue)
                Row(verticalAlignment=Alignment.CenterVertically){
                    if(status!=ResultKind.Installed && o.issue!="Installed file" && !skipped && o.stage!="mismatch")
                        Button(enabled=!busy && store.canSend(o),onClick={download(o)}){
                            Text(when{
                                downloaded->"View downloaded APK"
                                o.actionable || o.stage=="alternative" || o.issue.contains("Different edition")->"Download APK"
                                else->"Retry download"
                            })
                        }
                    Link(if(o.post.isNotBlank())"Post" else "Source",o.post.ifBlank{o.origin})
                }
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

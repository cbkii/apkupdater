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
@Composable private fun Note(s:String){
    if(s.isNotBlank())Text(s,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable fun FileSummary(r:Review){
    Text(r.offer.pkg,style=MaterialTheme.typography.titleMedium)
    Text(r.version.ifBlank{r.offer.version},style=MaterialTheme.typography.headlineSmall)
    Note(r.offer.sourceTitle+" · "+r.offer.editionName)
    Text(r.report,style=MaterialTheme.typography.titleSmall)
    val high=r.result.severity==Severity.HIGH
    Surface(color=if(high)MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,shape=MaterialTheme.shapes.medium){
        Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(r.result.severity.title+" · "+r.result.prediction,style=MaterialTheme.typography.titleSmall)
            r.result.findings.sortedByDescending{it.severity}.forEach{Text(it.text,style=MaterialTheme.typography.bodyMedium)}
        }
    }
}
@Composable fun PermissionChanges(added:List<String>,removed:List<String>){
    val pm=LocalContext.current.packageManager
    Section("${added.size} permissions added · ${removed.size} removed"){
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
        Note(r.components)
        Note("Signature schemes · "+r.schemes.ifEmpty{"See split checks"})
        if(r.cert.isNotBlank())Note("Certificate SHA-256\n"+r.cert)
        Note("File SHA-256\n"+r.sha)
        Note("${r.file.length()} bytes")
    }
}
private fun Offer.sizeText()=if(bytes>0)"%.1f MiB".format(bytes/1048576.0) else "Size unknown"
private fun Offer.verdict(cert:String)=when{
    this.cert==PUBLIC_TEST->"High risk · Public test key"
    this.cert.isNotEmpty() && cert.isNotEmpty() && this.cert!=cert->"High risk · Different signer. Android may reject the update."
    verification.endsWith(" review")->"Caution · "+verification.removeSuffix(" review")
    this.cert.isNotEmpty() && this.cert==cert->"Matching signer"
    else->"Not verified"
}
@Composable private fun Link(label:String,url:String){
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
        "Edition" to (listOf(baseline?.editionName.orEmpty())+rows.map{it.editionName}),
        "Source" to (listOf(baseline?.sourceTitle?:"Device")+rows.map{it.sourceTitle}),
        "Publisher" to (listOf(baseline?.sourceTitle.orEmpty())+rows.map{it.channel?.original.orEmpty().ifBlank{it.sourceTitle}}),
        "Signing" to (listOf("Baseline")+rows.map{it.verdict(cert)}),
        "Build" to (listOf("Installed")+rows.map{if(it.code==0L)"Unknown" else compareBuild(code,it.code,it.issue=="Installed file")}),
        "Permissions" to (listOf("${base.size} requested")+rows.map{o->o.facts?.let{"+${(it.permissions-base).size}  −${(base-it.permissions.toSet()).size}"}.orEmpty()}),
        "Markers" to (listOf(baseline?.facts?.markers.orEmpty().joinToString())+rows.map{it.facts?.markers.orEmpty().joinToString()}),
        "Size" to (listOf(baseline?.sizeText().orEmpty())+rows.map{it.sizeText()}),
        "Published" to (listOf(baseline?.publication.orEmpty())+rows.map{it.publication})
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
        data.filter{!only || it.second.distinct().size>1}.forEach{(key,values)->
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
    refresh:()->Unit,download:(Offer)->Unit,pick:(Offer,Boolean)->Unit,skip:(Offer)->Unit,change:(Rule)->Unit){
    val pm=store.app.packageManager
    val app=remember(pkg){pm.getPackageInfo(pkg,PackageManager.GET_PERMISSIONS)}
    val permissions=app.requestedPermissions.orEmpty().toSet()
    val cert by produceState("",pkg){value=withContext(Dispatchers.IO){store.installedSigner(pkg)}}
    val rule=Policies.book.apps[pkg]?:Rule()
    val baseline=rows.firstOrNull{it.issue=="Installed file"}
    var chosen by remember(pkg,rows){mutableStateOf(emptySet<String>())}
    val selected=rows.filter{it.key in chosen}
    var comparing by remember{mutableStateOf(false)}
    if(comparing && selected.isNotEmpty()){
        Dialog({comparing=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.fillMaxSize()){
                Column(Modifier.safeDrawingPadding().padding(12.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={comparing=false}){Text("Back")}
                        Text("Compare editions",style=MaterialTheme.typography.titleLarge)
                    }
                    Column(Modifier.verticalScroll(rememberScrollState())){
                        CompareTable(selected,app.versionName.orEmpty(),app.code(),cert,permissions,baseline)
                    }
                }
            }
        }
    }
    rows.forEachIndexed{index,o->key(o.key){
        val skipped=store.skipped(o)
        val checked=o.key in chosen
        val preferred=Policies.rank(o)<0
        val status=when{
            skipped->"Skipped"
            o.issue=="Installed file"->"Installed"
            o.code==0L->"Unverified"
            o.code>app.code()->"Newer"
            o.code==app.code()->"Rebuild"
            else->"Older"
        }
        OutlinedCard(Modifier.fillMaxWidth()){
            Column(Modifier.padding(horizontal=12.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(listOf(if(preferred)"Preferred" else if(o==baseline)"Baseline" else if(index==0 && o.issue.isBlank())"Top result" else "Alternative",status).joinToString(" · "),
                            style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                        Text(o.version.ifBlank{"Version unknown"},style=MaterialTheme.typography.titleLarge)
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        if(checked)TextButton(onClick={comparing=true}){Text("Compare ${chosen.size}")}
                        else if(o!=baseline)Text("Select",style=MaterialTheme.typography.labelSmall)
                        if(o!=baseline)Checkbox(checked,{chosen=if(it)chosen+o.key else chosen-o.key})
                    }
                    var menu by remember{mutableStateOf(false)}
                    Box {
                        IconButton(onClick={menu=true}){Icon(Icons.Default.MoreVert,"Release options")}
                        DropdownMenu(menu,{menu=false}){
                            val options=listOf("Prefer edition","Only this edition","Prefer source","Only this source","Ignore match",
                                if(skipped)"Restore revision" else "Skip revision","Associate downloaded APK","Choose any file")
                            options.forEach{opt->DropdownMenuItem(text={Text(opt)},enabled=!busy,onClick={
                                menu=false
                                when(opt){
                                    "Associate downloaded APK","Choose any file"->pick(o,opt=="Choose any file")
                                    "Restore revision","Skip revision"->skip(o)
                                    else->change(when(opt){
                                        "Prefer edition"->rule.copy(favourite=o.choice)
                                        "Only this edition"->rule.copy(exclusive=o.choice,favourite=o.choice)
                                        "Prefer source"->rule.copy(order=listOf(o.provider)+(Policies.configured(pkg)-o.provider))
                                        "Only this source"->rule.copy(deny=rule.deny+(providers-o.provider))
                                        else->rule.copy(ignore=rule.ignore+o.choice)
                                    })
                                }
                            })}
                        }
                    }
                }
                Text(o.editionName,style=MaterialTheme.typography.titleSmall)
                Text(listOf(o.channel?.original.orEmpty(),o.sourceTitle).filter{it.isNotBlank()}.distinct().joinToString(" via "),style=MaterialTheme.typography.bodyMedium)
                Note(listOf(o.sizeText(),o.publication).filter{it.isNotBlank()}.joinToString(" · "))
                val verdict=o.verdict(cert)
                Text(verdict,color=if(verdict.startsWith("High"))MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    style=MaterialTheme.typography.labelLarge)
                if(o.issue.isNotBlank() && o.issue!="Installed file")
                    Note(if(o.issue.startsWith("Stale")) "Cached listing · recheck before use" else o.issue)
                Row(verticalAlignment=Alignment.CenterVertically){
                    if(!o.actionable && o.issue!="Installed file" && !skipped)
                        FilledTonalButton(enabled=!busy && store.enabled,onClick=refresh){Text("Retry check")}
                    if(o.actionable && !skipped)FilledTonalButton(enabled=!busy && store.enabled,onClick={download(o)}){Text(if(o.issue.isBlank()) "Download & verify" else "Retry download")}
                    Link(if(o.post.isNotBlank())"Post" else "Source",o.post.ifBlank{o.origin})
                }
                Section("What changed"){
                    Note(o.hint)
                    if(o.code>0)Text(compareBuild(app.code(),o.code,o.issue=="Installed file"))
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
                    Text(o.sourceTitle)
                    Link("Original publisher",o.channel?.originalPost.orEmpty())
                    Link("Download location",o.channel?.location.orEmpty().ifBlank{o.origin})
                    Note("${o.stage} · ${o.verification}")
                    Note(store.last(o))
                    o.facts?.let{Note("${it.components} components · ${it.abi.joinToString()} · ${it.embedded} embedded · ${it.schemes.joinToString()}")}
                    Note(o.evidence)
                    Note(o.cert);Note(o.revision)
                }
            }
        }
    }}
}

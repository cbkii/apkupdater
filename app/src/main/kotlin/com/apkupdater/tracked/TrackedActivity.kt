package com.apkupdater.tracked

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

class TrackedActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme=if(isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { TrackedScreen(remember { Tracked(this) }) { finish() } }
            }
        }
    }
}

@Composable fun TrackedButton() {
    val context=LocalContext.current
    TextButton(onClick={context.startActivity(Intent(context,TrackedActivity::class.java))}){Text("Tracked")}
}

@Composable private fun TrackedScreen(store:Tracked, close:()->Unit) {
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val prefs=remember {context.getSharedPreferences("tracked",Context.MODE_PRIVATE)}
    var config by remember { mutableStateOf(store.server.isEmpty() && store.followed().isEmpty()) }
    var policy by remember {mutableStateOf(false)}
    var snapshot by remember { mutableStateOf(store.cache()) }
    var message by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<Job?>(null) }
    var review by remember { mutableStateOf<Review?>(null) }
    var filter by remember { mutableStateOf("") }
    var category by remember {mutableStateOf("All")}
    var revision by remember { mutableIntStateOf(0) }
    var manual by remember {mutableStateOf<Offer?>(null)}
    var installer by remember {mutableStateOf(prefs.getString("installer2","Always ask")!!)}
    val apps by produceState<List<Pair<String,String>>>(emptyList()) {
        value=withContext(Dispatchers.IO){
            val pm=store.app.packageManager
            pm.getInstalledApplications(0).map { it.packageName to it.loadLabel(pm).toString() }.sortedBy { it.second.lowercase() }
        }
    }
    val busy=task!=null
    fun job(start:String,block:suspend ()->Unit) {
        if(task!=null)return
        message=start
        val pending=scope.launch(start=CoroutineStart.LAZY) {
            try {block()}
            catch(e:CancellationException){message="Cancelled"}
            catch(_:com.jcraft.jsch.JSchException){message="SSH failed. Check Tailscale and pairing."}
            catch(_:Exception){message="Could not complete verification. Check the package, space and connection."}
            finally {task=null}
        }
        task=pending
        pending.start()
    }
    fun refresh(only:String="")=job("Checking permitted sources…") {
        snapshot=withContext(Dispatchers.IO){store.refresh(only)}
        message=if(snapshot?.problems.isNullOrEmpty())"Check finished" else "Some checks need attention"
        revision++
    }
    fun update(p:String,rule:Rule) {
        Policies.change(p,rule)
        snapshot=snapshot?.let {it.copy(items=it.items.filter { o-> Policies.rank(o)!=Int.MAX_VALUE })}
        message="Saved locally. Check to sync decisions."
        revision++
    }
    fun back(){
        when{
            task!=null -> task?.cancel()
            review!=null -> review=null
            policy -> policy=false
            config -> config=false
            else -> close()
        }
    }
    BackHandler {back()}
    val filePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri ->
        val o=manual
        if(o!=null && uri!=null)job("Inspecting chosen file…"){
            review=withContext(Dispatchers.IO){store.importFile(o,uri)}
            message=""
        }
    }
    val handoff=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        val active=review
        if(active!=null)job("Checking installed file…"){
            var found=false
            repeat(4){
                if(!found) {
                    found=withContext(Dispatchers.IO){store.confirmPending(active.offer.pkg)}
                    if(!found)delay(450)
                }
            }
            if(found){
                review=null
                snapshot=null;store.clearCatalog()
                message="Installed file confirmed. Check to refresh."
            }else message="Cancelled or installation unconfirmed. Check after the installer finishes."
            revision++
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=12.dp)){
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={back()}){Text(if(busy)"Stop" else "Back")}
            if(review==null && !policy){
                TextButton(enabled=!busy,onClick={policy=true;message=""}){Text("Policies")}
                TextButton(enabled=!busy,onClick={config=!config;message=""}){Text(if(config)"List" else "Sources")}
                Button(enabled=!busy,onClick={config=false;refresh()}){Text("Check")}
            }
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
        val active=review
        if(policy){
            PolicyEditor(apps){policy=false;message=it;snapshot=store.cache();revision++}
        }else if(active!=null) {
            var via by remember(active){mutableStateOf(if(active.bundle)"App Manager" else installer)}
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text(active.offer.pkg,style=MaterialTheme.typography.titleLarge)
                Text(active.offer.publisher+" • "+active.offer.label)
                Text(active.report)
                if(active.allowed){
                    val choices=if(active.bundle)listOf("App Manager") else installerOptions.drop(1)
                    Choices(choices,via,"Install via"){via=it}
                    Button(enabled=!busy && via in choices,onClick={
                        job("Rechecking file and installer…"){
                            val target=runCatching {withContext(Dispatchers.IO){store.installer(active,via)}}.getOrNull()
                            if(target==null)message="Installer unavailable or checks changed. Review the source or choose another installer."
                            else {message="Waiting for your decision";handoff.launch(target)}
                        }
                    }){Text("Open installer for review")}
                }
                TextButton(enabled=!busy,onClick={active.file.delete();review=null;message="File discarded"}){Text("Discard file")}
                Spacer(Modifier.height(30.dp))
            }
        }else if(config){
            Choices(installerOptions,installer,"Tracked installer"){installer=it;prefs.edit().putString("installer2",it).apply()}
            Sources(store,busy) { snapshot=store.cache();message=it;revision++ }
        }else{
            val snap=snapshot
            if(store.conflict)Button(enabled=!busy,onClick={store.keepLocal();refresh()}){Text("Replace server rules with local choices")}
            Text(snap?.let {"Checked "+DateFormat.getDateTimeInstance().format(Date(it.checked))} ?: "Tap Check to load releases.",style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(filter,{filter=it},singleLine=true,label={Text("Find an app or publisher")},modifier=Modifier.fillMaxWidth())
            val names=remember(apps){apps.toMap()}
            val groups=remember(snap,revision,category,filter,names){
                val items=snap?.items.orEmpty().groupBy {it.pkg}
                (items.keys+Policies.managed.intersect(names.keys)+Policies.book.apps.keys.intersect(names.keys)).mapNotNull {pkg->
                    val rows=items[pkg].orEmpty().filter {it.stage!="empty" && Policies.rank(it)!=Int.MAX_VALUE}
                    if(!("$pkg ${names[pkg]} "+rows.joinToString {it.publisher+" "+it.label}).contains(filter.trim(),true))return@mapNotNull null
                    val ordered=rows.sortedWith(compareBy<Offer> {
                        when {
                            store.skipped(it)->6
                            it.issue=="Installed file"->3
                            it.issue.isNotBlank()->5
                            it.verification.endsWith(" review") || store.last(it).startsWith("Held")->4
                            it.code>0 && it.code<(store.installed(pkg)?.code() ?: 0)->4
                            else->0
                        }
                    }.thenBy {Policies.rank(it)}.thenByDescending {it.code})
                    val available=ordered.any {it.issue.isEmpty() && !store.skipped(it) && !it.verification.endsWith(" review") && !it.hint.startsWith("Lower") && !store.last(it).startsWith("Held")}
                    val paused=Policies.sources(pkg).isEmpty()
                    if(when(category){"Ready"->!available || paused;"Needs review"->ordered.none { it.issue.isNotBlank() && it.issue!="Installed file" || it.verification.endsWith(" review") }
                        "Paused"->!paused;else->false})null else Triple(pkg,ordered,available && !paused)
                }.sortedWith(compareByDescending<Triple<String,List<Offer>,Boolean>> {it.third}.thenBy {names[it.first]?:it.first})
            }
            Choices(listOf("All","Ready","Needs review","Paused"),category,"${groups.size} apps"){category=it}
            LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=10.dp)){
                items(snap?.problems.orEmpty()){Text(it,color=MaterialTheme.colorScheme.error)}
                items(groups,key={it.first}){(pkg,rows,_) ->
                    var expanded by remember {mutableStateOf(false)}
                    val pinned=remember(revision){store.pinned(pkg)}
                    val allowed=remember(revision){Policies.sources(pkg)}
                    val rule=Policies.book.apps[pkg]?:Rule()
                    Card(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                            Text(names[pkg]?:pkg,style=MaterialTheme.typography.titleLarge)
                            Text(pkg+" • "+(store.installed(pkg)?.versionName?:"Absent"),style=MaterialTheme.typography.bodySmall)
                            Text(if(allowed.isEmpty())"Paused or excluded" else if(rule.favourite.isNotEmpty())"Preferred • "+rule.favourite.substringBeforeLast("|").replace("|"," · ") else "First eligible • "+allowed.first(),color=MaterialTheme.colorScheme.primary)
                            Row {
                                TextButton(enabled=!busy,onClick={expanded=!expanded}){Text(if(expanded)"Less" else "Details (${rows.size})")}
                                TextButton(enabled=!busy,onClick={store.toggle("pin:$pkg");revision++}){Text(if(pinned)"Resume" else "Pause")}
                                TextButton(enabled=!busy && allowed.isNotEmpty(),onClick={refresh(pkg)}){Text("Retry")}
                            }
                            if(expanded){
                                val publicKey by produceState(false,pkg,revision){
                                    value=withContext(Dispatchers.IO){store.installedSigner(pkg)==PUBLIC_TEST}
                                }
                                if(publicKey)Text("Installed with the public Android test key. Check publisher independently.",color=MaterialTheme.colorScheme.error)
                                Text("Allowed • "+allowed.joinToString(" → "))
                                Text("Rules • "+Policies.book.rules(pkg).joinToString {it.mode}.ifBlank {"default"})
                                store.history(pkg).forEach {Text("Confirmed • "+it.take(27),style=MaterialTheme.typography.bodySmall)}
                                TextButton(enabled=!busy,onClick={store.resetSkipped(pkg);update(pkg,rule.copy(favourite="",exclusive="",ignore=emptySet()))}){Text("Reset match decisions")}
                            }
                            if(rows.isEmpty())Text(if(snap==null)"Not checked yet" else "No eligible release in this check")
                            (if(expanded)rows else rows.take(1)).forEach {o->
                                HorizontalDivider()
                                val skipped=remember(o,revision){store.skipped(o)}
                                Text(o.publisher+" • "+o.label,style=MaterialTheme.typography.titleMedium)
                                Text(o.version.ifBlank {"Version unverified"}+" • "+o.date)
                                Text(when{
                                    skipped->"Skipped"
                                    o.issue.isNotBlank()->o.issue
                                    store.last(o).isNotBlank()->store.last(o)
                                    else->o.hint
                                },color=MaterialTheme.colorScheme.primary)
                                if(expanded){
                                    Text("${o.stage} • ${o.verification} • ${o.bytes/1048576} MiB")
                                    Text(if(Policies.rank(o)<0)"Preferred match" else "Priority ${Policies.rank(o)+1} • compatible offers listed first")
                                    if(o.evidence.isNotBlank())Text(o.evidence)
                                }
                                if(o.issue.isEmpty() && !skipped)Button(enabled=!busy,onClick={
                                    job("Downloading…"){
                                        var last=0L
                                        val result=withContext(Dispatchers.IO){
                                            val running=currentCoroutineContext()
                                            store.review(o){n->
                                                running.ensureActive()
                                                if(n-last>=1048576 || n==o.bytes){last=n;message=if(n==o.bytes)"Verifying…" else "Downloading ${n*100/o.bytes}%"}
                                            }
                                        }
                                        store.record(result);review=result;message="";revision++
                                    }
                                }){Text("Download & verify")}
                                Row {
                                    if(o.origin.isNotBlank())TextButton(onClick={
                                        runCatching {context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(o.origin)))}.onFailure {message="No browser available"}
                                    }){Text("Source")}
                                    if(o.revision.isNotEmpty())TextButton(enabled=!busy,onClick={store.skip(o);revision++}){Text(if(skipped)"Restore" else "Skip")}
                                    if(expanded && !skipped)TextButton(enabled=!busy,onClick={manual=o;filePicker.launch(arrayOf("*/*"))}){Text("Import APK")}
                                }
                                if(expanded)Choices(listOf("Confirm / prefer","Only this edition","Prefer publisher","Only this provider","Ignore this match"),"Choose","Match"){
                                    update(pkg,when(it){
                                        "Only this edition"->rule.copy(exclusive=o.choice,favourite=o.choice)
                                        "Prefer publisher"->rule.copy(order=listOf(o.provider)+(allowed-o.provider))
                                        "Only this provider"->rule.copy(deny=rule.deny+(providers-o.provider))
                                        "Ignore this match"->rule.copy(ignore=rule.ignore+o.choice)
                                        else->rule.copy(favourite=o.choice)
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Sources(store:Tracked,busy:Boolean,changed:(String)->Unit) {
    var scheduled by remember {mutableStateOf(store.scheduled)}
    val clipboard=LocalClipboardManager.current
    var url by remember {mutableStateOf("")}
    var assets by remember {mutableStateOf(emptyList<Asset>())}
    var search by remember {mutableStateOf("")}
    var page by remember {mutableIntStateOf(0)}
    var listing by remember {mutableStateOf(false)}
    var pkg by remember {mutableStateOf("")}
    var links by remember {mutableStateOf(store.followed())}
    var correcting by remember {mutableStateOf<Follow?>(null)}
    var server by remember {mutableStateOf(store.server)}
    var connected by remember {mutableStateOf(store.server.isNotBlank())}
    var publicKey by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    var apps by remember {mutableStateOf(emptyList<Pair<String,String>>())}
    LaunchedEffect(Unit) {
        apps=withContext(Dispatchers.IO) {
            val pm=store.app.packageManager
            pm.getInstalledApplications(0).map { it.packageName to it.loadLabel(pm).toString() }.sortedBy { it.second.lowercase() }
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("GitHub APK assets",style=MaterialTheme.typography.headlineSmall)
        Text("Paste a direct APK link or browse a release page. /releases follows the latest release. A tag stays fixed.")
        OutlinedTextField(url,{url=it;assets=emptyList()},label={Text("GitHub release or APK link")},modifier=Modifier.fillMaxWidth())
        if(runCatching { Asset.release(url) }.isSuccess) {
            Button(enabled=!busy && !listing,onClick={
                listing=true
                val entered=url
                scope.launch {
                    try {
                        val choices=withContext(Dispatchers.IO) { store.browse(entered) }
                        if(url==entered) {
                            assets=choices;search="";page=0
                            changed(if(choices.isEmpty()) "No APKs found." else "Select the exact edition and architecture.")
                        }
                    } catch(e:CancellationException){throw e}
                    catch(_:Exception){changed("Cannot list assets. Check the release URL and GitHub API availability.")}
                    finally {listing=false}
                }
            }){ Text(if(listing)"Loading…" else "Browse APKs") }
        }
        if(assets.isNotEmpty()) {
            OutlinedTextField(search,{search=it;page=0},singleLine=true,label={Text("Find filename or edition")},modifier=Modifier.fillMaxWidth())
            val hits=assets.filter { it.file.contains(search.trim(),true) }
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text("${hits.size} matches")
                TextButton(enabled=page>0,onClick={page--}){Text("Previous")}
                TextButton(enabled=(page+1)*6<hits.size,onClick={page++}){Text("Next")}
            }
            hits.drop(page*6).take(6).forEach { asset ->
                TextButton(onClick={url=asset.subscription;assets=emptyList();changed("Select the installed app below.")}) { Text(asset.file) }
            }
        }
        OutlinedTextField(pkg,{pkg=it},singleLine=true,label={Text("Installed app or package")},modifier=Modifier.fillMaxWidth())
        if(pkg.isNotBlank() && apps.none { it.first==pkg }) {
            apps.filter { it.first.contains(pkg,true)||it.second.contains(pkg,true) }.take(5).forEach { a ->
                TextButton(onClick={pkg=a.first}){Text("${a.second} · ${a.first}")}
            }
        }
        Button(enabled=!busy,onClick={
            if(store.installed(pkg)==null)changed("Select an installed application.")
            else if(runCatching {Asset.parse(url)}.isFailure)changed("Use a github.com release download link ending in .apk")
            else {
                store.follow(links.filter {it!=correcting}+Follow(pkg,Asset.parse(url).subscription))
                correcting=null
                links=store.followed();url="";pkg="";changed("Tracking saved. Tap Check.")
            }
        }){Text(if(correcting==null)"Track asset" else "Replace mapping")}
        if(correcting!=null)TextButton(onClick={correcting=null;url="";pkg=""}){Text("Cancel correction")}
        links.forEach { sub ->
            Text(sub.pkg+"\n"+sub.url,style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=!busy,onClick={correcting=sub;url=sub.url;pkg="";changed("Choose the correct package above and replace the mapping.")}){Text("Correct match")}
            TextButton(enabled=!busy,onClick={store.follow(links-sub);links=store.followed();changed("Stopped tracking that asset")}) {Text("Remove")}
        }
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Switch(scheduled,{store.toggle("schedule");scheduled=store.scheduled})
            Text("Include in scheduled checks", Modifier.padding(start=8.dp))
        }
        Text("Also enable scheduled checks in APKUpdater settings. Files stay on the server until you request them.")
        HorizontalDivider()
        Text("Private repository",style=MaterialTheme.typography.headlineSmall)
        Text("When paired, Check sends managed package versions, public signing fingerprints, source choices, tracked GitHub links and review history to your server. The phone keeps its own private key.")
        OutlinedTextField(server,{server=it},label={Text("Server pairing code")},modifier=Modifier.fillMaxWidth(),maxLines=3)
        Button(enabled=!busy,onClick={
            scope.launch {
                val pair=server.trim()
                runCatching {
                    PrivateSSH.parse(pair)
                    withContext(Dispatchers.IO){PrivateSSH.publicKey()}
                }.onSuccess {
                    publicKey=it;store.server=pair;store.clearCatalog();connected=true
                    changed("Approve this public key on your server, then tap Check.")
                }.onFailure {changed("Check pairing code and Android Keystore.")}
            }
        }){Text(if(connected)"Show app public key" else "Set up pairing")}
        if(publicKey.isNotBlank()) {
            TextButton(onClick={clipboard.setText(AnnotatedString(publicKey));changed("App public key copied")}) {Text("Copy app public key")}
        }
        if(connected)TextButton(enabled=!busy,onClick={
            store.forgetServer();server="";publicKey="";connected=false;changed("Local pairing removed. Revoke the key on your server.")
        }){Text("Forget server and local key")}
        Text("Tracked packages default to private and asset sources. A standard or selected policy can opt back into stores. Pausing applies to the whole package.")
    }
}

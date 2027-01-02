package com.apkupdater.tracked

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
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

enum class Panel { DETAILS, SOURCES, RULES, INSTALL, SCHEDULE, LOCAL }

@Composable fun SourceSheet(selected:String="", panel:Panel=Panel.DETAILS, incoming:Uri?=null, close:()->Unit) {
    val context=LocalContext.current
    androidx.compose.ui.window.Dialog(onDismissRequest=close,
        properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Details(remember { Tracked(context) },selected,panel,incoming,close)
        }
    }
}

@Composable private fun Details(store:Tracked,selected:String,panel:Panel,incoming:Uri?,close:()->Unit) {

    val scope=rememberCoroutineScope()
    val context=LocalContext.current

    var config by remember {mutableStateOf(panel==Panel.SOURCES)}
    var policy by remember {mutableStateOf(panel==Panel.RULES)}
    val prefs=remember {context.getSharedPreferences("tracked",Context.MODE_PRIVATE)}
    var snapshot by remember { mutableStateOf(store.cache()) }
    var message by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<Job?>(null) }
    var review by remember { mutableStateOf<Review?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var manualKey by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf<String?>(null)}
    var installer by remember {mutableStateOf(prefs.getString("installer2","Always ask")!!)}

    val apps by produceState<List<Pair<String,String>>>(emptyList(),policy,config) {
        if(policy || config) value=withContext(Dispatchers.IO) {
            val pm=store.app.packageManager
            pm.getInstalledApplications(0).map {it.packageName to it.loadLabel(pm).toString()}.sortedBy {it.second.lowercase()}
        }
    }
    val busy=task!=null
    fun job(start:String,block:suspend ()->Unit) {
        if(task!=null)return
        message=start
        val pending=scope.launch(start=CoroutineStart.LAZY) {
            try {block()}
            catch(e:CancellationException){message="Cancelled"}
            catch(_:PrivateSSH.Busy){message="${Policies.serverName} is busy. Retry after the current check."}
            catch(_:com.jcraft.jsch.JSchException){message="SSH failed. Check your network and pairing."}
            catch(e:ImportError){message=e.explanation}
            catch(_:java.util.zip.ZipException){message="Invalid archive. Select a complete APK or split bundle."}
            catch(_:SecurityException){message="File permission expired. Choose the file again."}
            catch(_:Exception){message="Could not complete verification. Check the package, space and connection."}
            finally {task=null}
        }
        task=pending
        pending.start()
    }
    fun refresh(only:String="")=job("Checking permitted sources…") {
        snapshot=runInterruptible(Dispatchers.IO){store.refresh(only)}
        message=if(snapshot?.problems.isNullOrEmpty())"Check finished" else "Some checks need attention"
        revision++
    }
    fun update(p:String,rule:Rule) {
        Policies.change(p,rule)
        snapshot=store.cache()
        message="Saved on this device. Sync pending if connected."
        revision++
    }
    fun back(){
        when{
            task!=null -> task?.cancel()
            review!=null -> review=null

            policy && panel!=Panel.RULES -> policy=false
            config && panel!=Panel.SOURCES -> config=false
            else -> close()
        }
    }
    BackHandler {back()}
    fun inspect(o:Offer?,uri:Uri)=job("Reading and verifying APK…"){
        review=runInterruptible(Dispatchers.IO){store.importFile(o,uri)}
        message=""
    }
    val filePicker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val key=manualKey
        manualKey=null
        val o=key?.let{v->store.cache()?.items?.singleOrNull{it.key==v}}
        if(key!=null && o==null){message="Listing changed. Select the release again.";return@rememberLauncherForActivityResult}
        if(result.resultCode==android.app.Activity.RESULT_OK)result.data?.data?.let{inspect(o,it)}
    }
    fun pick(o:Offer?,any:Boolean){
        manualKey=o?.key
        val i=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        if(!any)i.putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("application/vnd.android.package-archive","application/zip",
            "application/octet-stream","application/x-apks","application/x-xapk"))
        if(android.os.Build.VERSION.SDK_INT>=26)i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
            android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents","primary:Download"))
        runCatching{filePicker.launch(i)}.onFailure{message="No file picker available. Share the APK from Files."}
    }
    LaunchedEffect(incoming){if(incoming!=null)inspect(null,incoming)}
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
                store.markInstalled(active);snapshot=store.cache();store.scheduleSync()
                message="Installed file confirmed. Check to refresh."
            }else message="Cancelled or installation unconfirmed. Check after the installer finishes."
            revision++
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=12.dp)){
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={back()}){Text(if(busy)"Stop" else "Back")}

            if(panel==Panel.DETAILS && review==null && !policy && !config){
                TextButton(enabled=!busy,onClick={policy=true;message=""}){Text("Sources")}
                TextButton(enabled=!busy,onClick={config=true;message=""}){Text("GitHub asset")}
            }
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
        val active=review

        if(panel==Panel.INSTALL){
            Choices(installerOptions,installer,"Verified files"){installer=it;prefs.edit().putString("installer2",it).apply()}
            Text("Applies to reviewed APKs. Android confirms each installation.")
        }else if(panel==Panel.SCHEDULE){
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            var enabled by remember {mutableStateOf(store.scheduled)}
            Switch(enabled,{store.toggle("schedule");enabled=store.scheduled})
            Text("Include in scheduled checks", Modifier.padding(start=8.dp))
        }
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            var before by remember {mutableStateOf(prefs.getBoolean("refreshBefore",false))}
            Switch(before,{before=it;prefs.edit().putBoolean("refreshBefore",it).apply()})
            Text("Refresh before download",Modifier.padding(start=8.dp))
        }
        Text("Off by default. Failed transfers still get one targeted recovery attempt.")
        Text("Also enable scheduled checks in APKUpdater settings. Files stay on the server until you request them.")

        }else if(policy){
            if(selected.isNotEmpty())SourceOrderDialog(setOf(selected),apps.firstOrNull{it.first==selected}?.second.orEmpty()){policy=false;revision++}
            else PolicyEditor(selected,apps){ if(panel==Panel.RULES) close() else {policy=false;message=it;snapshot=store.cache();revision++} }
        }else if(active!=null) {
            var via by remember(active){mutableStateOf(if(active.bundle)"App Manager" else installer)}
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                FileSummary(active)
                if(active.result.handoff && store.canSend(active.offer)){
                    val choices=if(active.bundle)listOf("App Manager") else installerOptions.drop(1)
                    Choices(choices,via,"Install via"){via=it}
                    Button(enabled=!busy && via in choices,onClick={
                        job("Rechecking file and installer…"){
                            val target=withContext(Dispatchers.IO){store.installer(active,via)}
                            message="Waiting for your decision"
                            try{handoff.launch(target)}
                            catch(_:android.content.ActivityNotFoundException){message="$via unavailable. Check app visibility or choose another installer."}
                        }
                    }){Text("Open installer for review")}
                }
                else if(active.result.handoff) Text("Check tracking, source restrictions and paused or skipped releases before installing.")
                FileEvidence(active)
                TextButton(enabled=!busy,onClick={
                    if(active.file.delete()){review=null;revision++;message="Local copy removed"}else message="Could not remove copy"
                }){Text("Discard cached copy")}
                Spacer(Modifier.height(30.dp))
            }
        }else if(panel==Panel.LOCAL){
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("Import local APK",style=MaterialTheme.typography.headlineSmall)
                Text("Choose an APK or a complete split bundle. Compare with installed apps without contacting a server.")
                Row {
                    Button(enabled=!busy,onClick={pick(null,false)}){Text("Choose APK")}
                    TextButton(enabled=!busy,onClick={pick(null,true)}){Text("Show all files")}
                }
                Text("To match a download to a specific release, open its menu and choose Associate downloaded APK.",style=MaterialTheme.typography.bodySmall)
                val files=remember(revision){store.savedImports()}
                if(files.isNotEmpty())Text("Cached copies",style=MaterialTheme.typography.titleMedium)
                files.forEach{file->
                    val pkg by produceState("",file){value=withContext(Dispatchers.IO){runCatching{store.detect(file)}.getOrDefault("Unreadable file")}}
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        TextButton(modifier=Modifier.weight(1f),enabled=!busy,onClick={
                            job("Verifying…"){review=runInterruptible(Dispatchers.IO){store.localReview(file)};message=""}
                        }){Text(pkg+" · "+android.text.format.Formatter.formatShortFileSize(context,file.length()))}
                        TextButton(enabled=!busy,onClick={if(file.delete())revision++ else message="Could not remove copy"}){Text("Delete")}
                    }
                }
            }
        }else if(config){

            Sources(store,busy,selected,apps) {snapshot=store.cache();message=it;revision++}
        }else{
            val pkg=selected
            val snap=snapshot
            val pm=store.app.packageManager
            val name=remember(pkg){runCatching {pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()}.getOrDefault(pkg)}
            val rows=remember(snap,revision){store.ranked(snap?.items.orEmpty().filter {it.pkg==pkg})}
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                if(!store.enabled)Text("Enable ${Policies.serverName} in Settings → Sources to check for releases.")
                val issues=health(snap?.items.orEmpty().filter{it.pkg==pkg},store.cacheTime(),store::skipped)
                if(issues.isNotEmpty()){
                    Text(issues.joinToString(" · "),style=MaterialTheme.typography.bodyMedium)
                    TextButton(enabled=!busy && store.enabled,onClick={refresh(pkg)}){Text("Retry this app")}
                }
                if(store.conflict)Button(enabled=!busy,onClick={store.keepLocal();refresh()}){Text("Replace server rules with local choices")}

                snap?.takeIf {it.checked>0}?.let {Text("Last check · "+DateFormat.getDateTimeInstance().format(Date(it.checked)),style=MaterialTheme.typography.bodySmall)}
                    var expanded by remember {mutableStateOf(false)}
                    val pinned=remember(revision){store.pinned(pkg)}
                    val allowed=remember(revision){Policies.sources(pkg)}
                    val rule=Policies.book.apps[pkg]?:Rule()
                    Card(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                            Text(name,style=MaterialTheme.typography.titleLarge)
                            Text("Installed · "+(store.installed(pkg)?.versionName?:"Unknown")+" · "+(Policies.baseline(pkg)?.title?.takeIf{it.isNotBlank()} ?: rows.firstOrNull{it.issue=="Installed file"}?.editionName?:"Edition unknown"),style=MaterialTheme.typography.bodyMedium)
                            Text(if(allowed.isEmpty())"Paused or excluded" else if(rule.favourite.isNotEmpty())"Preferred • "+displayName(rule.favourite.substringBefore("|")) else "Priority · "+displayName(allowed.first()),color=MaterialTheme.colorScheme.primary)
                            if(rule.preferredVariant.isNotEmpty())Text((if(rule.onlyVariant.isNotEmpty())"Only variant · " else "Preferred variant · ")+rule.variantName)
                            if(rule.preferredSource.isNotEmpty())Text((if(rule.onlySource.isNotEmpty())"Only source · " else "Preferred source · ")+displayName(rule.preferredSource))
                            if(rule.excludedVariants.isNotEmpty())Text("Excluded variants · "+rule.excludedVariants.size)
                            if(rule!=rule.clearMatch())TextButton(enabled=!busy,onClick={update(pkg,rule.clearMatch())}){Text("Reset matching rules")}
                            Row {
                                TextButton(enabled=!busy,onClick={expanded=!expanded}){Text(if(expanded)"Less" else "History")}
                                TextButton(enabled=!busy,onClick={store.toggle("pin:$pkg");revision++}){Text(if(pinned)"Resume" else "Pause")}
                                TextButton(enabled=!busy && store.enabled && allowed.isNotEmpty(),onClick={refresh(pkg)}){Text("Refresh")}
                            }
                            if(expanded){
                                val publicKey by produceState(false,pkg,revision){
                                    value=withContext(Dispatchers.IO){store.installedSigner(pkg)==PUBLIC_TEST}
                                }
                                if(publicKey)Text("Installed with the public Android test key. Check publisher independently.",color=MaterialTheme.colorScheme.error)
                                Text(pkg)
                                snap?.problems?.forEach {Text(Channels.notice(it),color=MaterialTheme.colorScheme.error)}
                                Text("${allowed.size} eligible sources")
                                Text("Rules • "+Policies.book.rules(pkg).joinToString {it.mode}.ifBlank {"default"})
                                store.history(pkg).forEach {
                                    val at=it.substringBefore(" ").toLongOrNull()
                                    val whenText=at?.let { t -> DateFormat.getDateTimeInstance().format(Date(t)) }.orEmpty()
                                    val hash=it.substringAfter(" ").substringBefore(" ")
                                    Text("Confirmed · "+whenText+" · "+displayName(prefs.getString("via:$hash",hash.take(12)).orEmpty()),style=MaterialTheme.typography.bodySmall)
                                }
                                TextButton(enabled=!busy,onClick={store.resetSkipped(pkg);update(pkg,rule.clearMatch())}){Text("Reset match decisions")}
                            }
                            if(rows.isEmpty())Text(if(pkg !in Policies.managed)"Add a GitHub asset or configure a server source for this app." else if(snap==null)"Not checked yet" else "No eligible release in this check")
                        }
                    }
                    Releases(store,pkg,rows,busy,refresh={refresh(pkg)},download={o->
                        job("Downloading from ${o.sourceTitle}…"){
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
                    },pick=::pick,skip={store.skip(it);revision++},change={update(pkg,it)})
            }
        }
    }
}

@Composable private fun Sources(store:Tracked,busy:Boolean,selected:String,apps:List<Pair<String,String>>,changed:(String)->Unit) {
    val clipboard=LocalClipboardManager.current
    var url by remember {mutableStateOf("")}
    var assets by remember {mutableStateOf(emptyList<Asset>())}
    var search by remember {mutableStateOf("")}
    var page by remember {mutableIntStateOf(0)}
    var listing by remember {mutableStateOf(false)}
    var pkg by remember {mutableStateOf(selected)}
    var links by remember {mutableStateOf(store.followed())}
    var correcting by remember {mutableStateOf<Follow?>(null)}
    var server by remember {mutableStateOf("")}
    var connected by remember {mutableStateOf(store.server.isNotBlank())}
    var publicKey by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {

        if(selected.isBlank()){
            var label by remember {mutableStateOf(Policies.serverName)}
            Text(if(connected) "Paired" else "Optional Debian companion server",style=MaterialTheme.typography.titleMedium)
            OutlinedTextField(label,{label=it.take(30)},label={Text("Server display name")},singleLine=true,modifier=Modifier.fillMaxWidth())
            TextButton(onClick={changed(if(Policies.rename(label))"Display name saved" else "Choose another name")}){Text("Save name")}
            var route by remember {mutableStateOf(store.lastRoute)}
            var address by remember {mutableStateOf(store.homeLan)}
            var editing by remember {mutableStateOf(false)}
            if(connected){
                val valid=address.isBlank() || ServerRoute.valid(address.trim())
                OutlinedTextField(address,{address=it.take(32);editing=true},
                    label={Text("Home LAN · server IPv4")},singleLine=true,isError=!valid,
                    supportingText={Text(if(valid)"Wi-Fi first on the home subnet. Blank uses Tailscale only."
                        else "Enter a private IPv4 address without a port.")},modifier=Modifier.fillMaxWidth())
                Row{
                    TextButton(enabled=!busy && valid && editing,onClick={
                        store.setLan(address.trim());editing=false;changed("Route saved. Test connection to verify.")
                    }){Text("Save LAN")}
                    TextButton(enabled=!busy,onClick={
                        store.setLan(null);address=store.homeLan;editing=false;changed("Using the paired server’s default")
                    }){Text("Use server default")}
                }
                if(route.isNotBlank())Text("Last connection · $route",style=MaterialTheme.typography.bodySmall)
            }
            TextButton(enabled=connected && !busy && !editing,onClick={
                scope.launch {
                    changed("Testing connection…")
                    val ok=withContext(Dispatchers.IO){runCatching {store.ping()}.getOrDefault(false)}
                    if(!editing)address=store.homeLan
                    route=store.lastRoute
                    changed(if(ok)"Authenticated · $route · protocol 2" else "Connection failed. Check pairing and network.")
                }
            }){Text("Test connection")}
        Text("When paired, Check sends managed package versions, public signing fingerprints, source choices, tracked GitHub links and review history to your server. The phone keeps its own private key.")
        if(!connected)OutlinedTextField(server,{server=it},label={Text("Server pairing code")},modifier=Modifier.fillMaxWidth(),maxLines=3)
        Button(enabled=!busy,onClick={
            scope.launch {
                val pair=if(connected)store.server else server.trim()
                runCatching {
                    PrivateSSH.parse(pair)
                    withContext(Dispatchers.IO){PrivateSSH.publicKey()}
                }.onSuccess {
                    publicKey=it
                    if(!connected) { store.server=pair;store.clearCatalog();connected=true;store.enabled=true }
                    changed("Approve this public key on your server, then tap Check.")
                }.onFailure {changed("Check pairing code and Android Keystore.")}
            }
        }){Text(if(connected)"Show app public key" else "Set up pairing")}
        if(publicKey.isNotBlank()) {
            TextButton(onClick={clipboard.setText(AnnotatedString(publicKey));changed("App public key copied")}) {Text("Copy app public key")}
        }
        var confirm by remember { mutableStateOf(false) }
        if(connected)TextButton(enabled=!busy,onClick={confirm=true}){Text("Forget server and local key")}
        if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Remove pairing?")},
            text={Text("This deletes this app’s key. Reconnecting will require approving a new key. Source exclusions stay on this phone.")},
            confirmButton={TextButton(onClick={
                store.forgetServer();server="";publicKey="";connected=false;confirm=false
                changed("Local pairing removed. Revoke the key on your server.")
            }){Text("Remove pairing")}},
            dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
        Text("Tracked packages default to private and asset sources. A standard or selected policy can opt back into stores. Pausing applies to the whole package.")

            HorizontalDivider()
        }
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
                store.enabled=true
                store.follow(links.filter {it!=correcting}+Follow(pkg,Asset.parse(url).subscription))
                correcting=null
                links=store.followed();url="";pkg="";changed("Tracking saved. Tap Check.")
            }
        }){Text(if(correcting==null)"Track asset" else "Replace mapping")}
        if(correcting!=null)TextButton(onClick={correcting=null;url="";pkg=""}){Text("Cancel correction")}
        links.filter {selected.isEmpty() || it.pkg==selected}.forEach { sub ->
            Text(sub.pkg+"\n"+sub.url,style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=!busy,onClick={correcting=sub;url=sub.url;pkg="";changed("Choose the correct package above and replace the mapping.")}){Text("Correct match")}
            TextButton(enabled=!busy,onClick={store.follow(links-sub);links=store.followed();changed("Stopped tracking that asset")}) {Text("Remove")}
        }
    }
}

@Composable fun SourcesAction(pkg:String,review:Boolean=false,name:String="") {
    var show by remember(pkg){ mutableStateOf(false) }
    if(show){
        if(review) SourceSheet(pkg){show=false}
        else SourceOrderDialog(setOf(pkg),name){show=false}
    }
    if(review) {
        FilledTonalButton(onClick={show=true}) { Text("Review") }
    } else {
        Policies.epoch.collectAsState().value
        val managed=pkg in Policies.managed || Policies.book.rules(pkg).isNotEmpty()
        val allowed=Policies.configured(pkg)
        val info=when {
            allowed.isEmpty() -> "Paused"
            managed -> allowed.first()
            else -> "Choose sources"
        }
        IconButton(onClick={show=true}){
            Icon(androidx.compose.ui.res.painterResource(when {
                    allowed.isEmpty() -> com.apkupdater.R.drawable.ic_appstore_off
                    managed -> com.apkupdater.R.drawable.ic_managed
                    else -> com.apkupdater.R.drawable.ic_rules
                }),
                "Update sources · $name · $info",
                modifier=Modifier.size(20.dp),tint=when {
                    allowed.isEmpty() -> MaterialTheme.colorScheme.error
                    managed -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.72f)
                })
        }
    }
}

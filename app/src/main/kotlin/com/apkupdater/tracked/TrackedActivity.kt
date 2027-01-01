package com.apkupdater.tracked

import android.content.Context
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
    var config by remember { mutableStateOf(store.server.isEmpty() && store.followed().isEmpty()) }
    var snapshot by remember { mutableStateOf(store.cache()) }
    var message by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<Job?>(null) }
    var review by remember { mutableStateOf<Review?>(null) }
    var filter by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    val busy=task!=null
    fun job(start:String, block:suspend ()->Unit) {
        if(task!=null)return
        message=start
        task=scope.launch {
            try {
                block()
            } catch(_:CancellationException){message="Cancelled"}
            catch(_:com.jcraft.jsch.JSchException){message="SSH failed. Check Tailscale, the server pin and app approval."}
            catch(_:java.net.SocketTimeoutException){message="Transfer timed out. Reconnect and tap Check."}
            catch(_:java.io.IOException){message="Could not read the complete APK. Check storage and connectivity."}
            catch(_:Exception){message="Could not verify this file. Tap Check to refresh, then retry."}
            finally {task=null}
        }
    }
    fun refresh()=job("Checking release assets and private repository…") {
        snapshot=withContext(Dispatchers.IO){store.refresh()}
        message="Checked • tap a file to verify its version"
        revision++
    }
    fun back() {
        when {
            task!=null -> task?.cancel()
            review!=null -> review=null
            config -> config=false
            else -> close()
        }
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=14.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={back()}) { Text(if(busy)"Cancel" else "Back") }
            if(review==null) {
                TextButton(enabled=!busy,onClick={ config=!config; message="" }) {
                    Text(if(config)"Updates" else "Sources")
                }
                Button(enabled=!busy,onClick={config=false; refresh()}) {Text("Check")}
            }
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotEmpty()) Text(message,style=MaterialTheme.typography.bodySmall)
        val selected=review
        if(selected!=null) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(selected.offer.pkg,style=MaterialTheme.typography.titleLarge)
                Text(selected.offer.publisher+" • "+selected.offer.label)
                Text(selected.report,Modifier.padding(vertical=12.dp))
                if(selected.allowed) Button(enabled=!busy,onClick={
                    job("Rechecking the selected APK…") {
                        val intent=withContext(Dispatchers.IO){store.installer(selected)}
                        context.startActivity(intent)
                        message="Handed to Android. Check again after installation."
                        review=null
                    }
                }) { Text("Review in Android installer") }
                TextButton(enabled=!busy,onClick={selected.file.delete();review=null;message="Local download discarded"}){Text("Discard file")}
            }
        } else if(config) {
            Sources(store,busy) { snapshot=store.cache();message=it;revision++ }
        } else {
            val snap=snapshot
            Text("Tracked updates", style=MaterialTheme.typography.headlineSmall)
            Text(snap?.let {"Last check • "+DateFormat.getDateTimeInstance().format(Date(it.checked))} ?: "Add an asset or pair a repository in Sources.",
                style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(filter,{filter=it},singleLine=true,label={Text("Filter apps or publishers")},modifier=Modifier.fillMaxWidth())
            val appNames by produceState<Map<String,String?>>(emptyMap(),snap) {
                value=withContext(Dispatchers.IO) {
                snap?.items.orEmpty().map { it.pkg }.distinct().associateWith { id ->
                    runCatching { store.installed(id)?.applicationInfo?.loadLabel(context.packageManager)?.toString() }.getOrNull()
                }
            }
            }
            val offers=remember(snap,filter,revision,appNames) {
                snap?.items.orEmpty().filter { "${appNames[it.pkg].orEmpty()} ${it.pkg} ${it.publisher} ${it.label}".contains(filter.trim(),true) }
                    .sortedBy { when { store.pinned(it.pkg)||store.skipped(it)->2; it.issue.isNotEmpty()->1; else->0 } }
            }
            LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=10.dp)) {
                items(snap?.problems.orEmpty()){Text(it,color=MaterialTheme.colorScheme.error)}
                items(offers) { o ->
                    val pkg=store.installed(o.pkg)
                    val pinned=remember(o,revision) { store.pinned(o.pkg) }
                    val skipped=remember(o,revision) { store.skipped(o) }
                    val state=when {
                        pinned -> "Pinned"
                        skipped -> "Skipped"
                        pkg==null -> "App missing"
                        o.issue.isNotBlank() -> o.issue
                        o.code>0 && o.code<pkg.code() -> "Older build"
                        else -> ""
                    }
                    val last=store.last(o)
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            val name=appNames[o.pkg]
                            Text(name ?: o.pkg,style=MaterialTheme.typography.titleMedium)
                            if(name!=null) Text(o.pkg,style=MaterialTheme.typography.bodySmall)
                            Text(o.publisher+" • "+o.label)
                            Text("Installed ${pkg?.versionName ?: "—"}"+if(o.version.isEmpty())"" else "  →  ${o.version}")
                            Text(o.date+"  "+if(o.bytes>0)"${o.bytes/1048576} MiB" else "",style=MaterialTheme.typography.bodySmall)
                            Text(when {
                                state.isNotEmpty()->state
                                last.isNotEmpty()->last
                                else->o.hint.ifEmpty { "Check file • version unverified" }
                            },color=MaterialTheme.colorScheme.primary)
                            if(state.isEmpty())Button(enabled=!busy,onClick={
                                job("Downloading…") {
                                    var done=0L
                                    val r=withContext(Dispatchers.IO) {
                                        val running=currentCoroutineContext()
                                        store.review(o) { n ->
                                            running.ensureActive()
                                            if(n-done>=1048576 || n==o.bytes) {
                                                done=n
                                                message=if(n==o.bytes)"Verifying APK…" else "Downloading ${n*100/o.bytes}%"
                                            }
                                        }
                                    }
                                    store.record(r)
                                    review=r
                                    message=""
                                    revision++
                                }
                            }) { Text("Download & verify") }
                            Row {
                                if(o.origin.isNotBlank())TextButton(onClick={
                                    runCatching {context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(o.origin)))}
                                        .onFailure {message="No browser available"}
                                }){Text("Source")}
                                TextButton(enabled=!busy,onClick={store.toggle("pin:${o.pkg}");revision++}){Text(if(pinned)"Unpin" else "Pin")}
                                if(o.revision.isNotEmpty())TextButton(enabled=!busy,onClick={store.toggle("skip:${o.key}");revision++}){Text(if(skipped)"Restore" else "Skip")}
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
                store.follow(links+Follow(pkg,Asset.parse(url).subscription))
                links=store.followed();url="";pkg="";changed("Tracking saved. Tap Check.")
            }
        }){Text("Track asset")}
        links.forEach { sub ->
            Text(sub.pkg+"\n"+sub.url,style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=!busy,onClick={store.follow(links-sub);links=store.followed();changed("Stopped tracking that asset")}) {Text("Remove")}
        }
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Switch(scheduled,{store.toggle("schedule");scheduled=store.scheduled})
            Text("Include in scheduled checks", Modifier.padding(start=8.dp))
        }
        Text("Also enable scheduled checks in APKUpdater settings. Files stay on the server until you request them.")
        HorizontalDivider()
        Text("Private repository",style=MaterialTheme.typography.headlineSmall)
        Text("Use the pairing code from your trusted server. The phone keeps its own private key.")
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
        Text("Tracked packages are excluded from ordinary installs and Update all. Review each file here. Pinning affects the entire package.")
    }
}

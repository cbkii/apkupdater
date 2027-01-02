package com.apkupdater.tracked

import android.content.Context
import com.apkupdater.util.openAppInfo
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
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

enum class Panel { DETAILS, SOURCES, RULES, INSTALL, SCHEDULE, LOCAL, LINKS, COMPARE, DEVICE }

@Composable fun SourceSheet(selected:String="", panel:Panel=Panel.DETAILS, incoming:Uri?=null, find:(()->Unit)?=null, serverCheck:(()->Unit)?=null, schedule:(()->Unit)?=null, checkOne:(suspend (String)->String)?=null,seeUpdates:(()->Unit)?=null,updates:com.apkupdater.viewmodel.UpdatesViewModel?=null, requested:Offer?=null, highlighted:String?=null,close:()->Unit) {
    val context=LocalContext.current
    androidx.compose.ui.window.Dialog(onDismissRequest=close,
        properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Details(remember { Tracked(context) },selected,panel,incoming,find,serverCheck,schedule,checkOne,seeUpdates,updates,requested,highlighted,close)
        }
    }
}

@Composable private fun Details(store:Tracked,selected:String,panel:Panel,incoming:Uri?,find:(()->Unit)?,serverCheck:(()->Unit)?,schedule:(()->Unit)?,checkOne:(suspend (String)->String)?,seeUpdates:(()->Unit)?,updates:com.apkupdater.viewmodel.UpdatesViewModel?,requested:Offer?,highlighted:String?,close:()->Unit) {

    val scope=rememberCoroutineScope()
    val context=LocalContext.current

    val config=panel==Panel.SOURCES
    val nav=remember{ServerNav()}
    val epoch by Policies.epoch.collectAsState()
    val showLinks=panel==Panel.LINKS
    var policy by remember {mutableStateOf(panel==Panel.RULES)}
    val prefs=remember {context.getSharedPreferences("tracked",Context.MODE_PRIVATE)}
    var snapshot by remember { mutableStateOf(store.cache()) }
    var message by remember { mutableStateOf("") }
    var handoffSite by remember { mutableStateOf<Offer?>(null) }
    var task by remember { mutableStateOf<Job?>(null) }
    var observing by remember { mutableStateOf<InstallAttempt?>(null) }
    var confirmedChoice by remember {mutableStateOf<Offer?>(null)}
    var review by remember { mutableStateOf<Review?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var manualKey by androidx.compose.runtime.saveable.rememberSaveable {mutableStateOf<String?>(null)}
    var installer by remember {mutableStateOf(prefs.getString("installer2","Always ask")!!)}

    val apps by produceState<List<Pair<String,String>>>(emptyList(),policy,showLinks) {
        if(policy && selected.isEmpty() || showLinks) value=withContext(Dispatchers.IO) {
            val pm=store.app.packageManager
            pm.getInstalledApplications(android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).map {it.packageName to it.loadLabel(pm).toString()}.sortedBy {it.second.lowercase()}
        }
    }
    val busy=task!=null
    fun job(start:String,block:suspend ()->Unit) {
        if(task!=null)return
        message=start
        val pending=scope.launch(start=CoroutineStart.LAZY) {
            try {block()}
            catch(e:CancellationException){message=if(observing!=null)"Check the installer for progress." else "Cancelled"}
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
        message="Preference saved"
        revision++
    }
    fun downloadFile(listed:Offer)=job("Preparing ${listed.sourceTitle}…"){
        val current = store.cache()?.items.orEmpty().singleOrNull { it.key == listed.key }
        if (current == null || !current.sameFileAs(listed) || !store.canSend(current) ||
            current.packageConflict || current.stage in setOf("monitor","empty") || store.installed(current.pkg) == null)
            throw ImportError("This release changed or is no longer available. Check the app again.")
        var o=current
        if(!current.actionable){
            if(!store.canSend(listed))throw ImportError("Check tracking and source settings.")
            message="Finding the file on ${listed.sourceTitle}…"
            val web=listed.provider=="RockMods"
            val checked=runInterruptible(Dispatchers.IO){store.refresh(only=listed.pkg,rockOnly=web,postKey=listed.channel?.requestKey.orEmpty())}
            snapshot=checked
            revision++
            if((web || !listed.channel?.requestKey.isNullOrBlank()) && checked.problems.isNotEmpty())throw ImportError(checked.problems.first())
            val match=store.ranked(checked.items.filter{it.pkg==listed.pkg}).singleOrNull{
                it.provider==listed.provider && it.label==listed.label && it.origin==listed.origin
            }?:throw ImportError("Listing changed. Choose the file from the refreshed results.")
            if(match.needsSiteCheck || match.packageConflict){
                if(!listed.matchesResolved(match) || !store.canSend(match))
                    throw ImportError("The listing changed. Choose the refreshed release.")
                if(match.webPage.startsWith("https://")){
                    handoffSite=match
                    message=""
                } else message="The publisher lists another package."
                return@job
            }
            if(!match.actionable)throw ImportError(match.issue.ifBlank{"No verified file yet. Open the source or import a download."})
            if(!listed.matchesResolved(match) || !store.canSend(match))
                throw ImportError("The file or edition changed. Choose the refreshed release again.")
            o=match
        }
        message="Downloading ${o.sourceTitle}…"
        var last=0L
        val result=withContext(Dispatchers.IO){
            val running=currentCoroutineContext()
            store.review(o){n->
                running.ensureActive()
                if(n-last>=1048576 || n==o.bytes){
                    last=n
                    message=if(n==o.bytes)"Verifying file…" else if(o.bytes>0)"Downloading ${n*100/o.bytes}%" else "Downloading ${n/1048576} MiB"
                }
            }
        }
        store.record(result);review=result;message="";revision++
    }
    fun back(){
        when{
            task!=null -> return
            config && nav.back() -> message=""
            review!=null -> review=null

            policy && panel!=Panel.RULES -> policy=false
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
    handoffSite?.let { item ->
        AlertDialog(onDismissRequest={handoffSite=null},
            title={Text(if(item.packageConflict)"Different package" else "Finish in the browser")},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("${item.shownVersion} · ${item.editionForDisplay}")
                Text(item.releaseDetails)
                Text(if(item.packageConflict)"This listing cannot update the installed app."
                    else item.siteAdvice(System.currentTimeMillis()/1000))
            }},
            confirmButton={TextButton(onClick={
                handoffSite=null
                if(store.canSend(item))openWebsite(context,item.webPage)
            }){Text(if(item.publicMirror!=null)"Open mirror" else "Open site")}},
            dismissButton={TextButton(onClick={handoffSite=null}){Text("Close")}})
    }
    LaunchedEffect(incoming){if(incoming!=null)inspect(null,incoming)}
    val handoff=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        installerChanged()
    }
    fun installedFile() {
        confirmedChoice=review?.offer?.takeIf{!it.local && it.recoverable}
        review=null
        observing=null
        snapshot=store.cache()
        message="Installed file confirmed."
        revision++
    }
    // A slow external installer can finish after the active wait or a Stop waiting tap.
    LaunchedEffect(epoch) {
        if (selected.isNotEmpty()) snapshot = withContext(Dispatchers.IO) { store.cache() }
    }
    LaunchedEffect(epoch, observing, busy) {
        val attempt = observing ?: return@LaunchedEffect
        if (!busy && review?.offer?.pkg == attempt.pkg &&
            prefs.getString("confirmed:${attempt.pkg}", null) == attempt.id) installedFile()
    }
    LaunchedEffect(review) { if (review == null) observing = null }
    val scroll=rememberScrollState()
    LaunchedEffect(review) { if (review != null) scroll.scrollTo(0) }
    // A Download tap carries the exact presented offer. No request is started by Compare.
    var handled by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(requested) {
        if (requested != null && !handled && requested.pkg == selected && panel == Panel.COMPARE) {
            handled = true
            downloadFile(requested)
        }
    }
    if(policy && selected.isNotEmpty()){
        SourceOrderDialog(setOf(selected),runCatching {context.packageManager.getApplicationLabel(
            context.packageManager.getApplicationInfo(selected,0)).toString()}.getOrDefault(selected)){
            policy=false;revision++;snapshot=store.cache()
        }
        return
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=12.dp)){
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.SpaceBetween) {
            NavigateUp(!busy, ::back)
            if(busy)CancelWork(if(observing!=null)"Stop waiting for installer" else "Cancel current operation") { task?.cancel() }

            if(panel==Panel.COMPARE && selected.isNotBlank() && review==null) {
                TextButton(enabled=!busy,onClick={policy=true;message=""}){Text("Update preferences")}
            }
            if(selected.isNotEmpty() && review==null) TextButton(enabled=!busy,onClick={context.openAppInfo(selected)}){Text("App info")}
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodyMedium,modifier=Modifier.padding(8.dp))
        val active=review

        if(panel==Panel.DEVICE){
            Column(Modifier.fillMaxWidth().verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("On-device access",style=MaterialTheme.typography.headlineSmall)
                LocalScanPanel()
            }
        }else if(showLinks){
            Column(Modifier.verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Linked APKs",style=MaterialTheme.typography.titleLarge)
                LinkedSources(store,selected,apps)
            }
        }else if(panel==Panel.INSTALL){
            Text("Default APK installer",style=MaterialTheme.typography.titleLarge)
            installerOptions.forEach { value->
                Surface(modifier=Modifier.fillMaxWidth(),onClick={installer=value;prefs.edit().putString("installer2",value).apply();Policies.changed()}){
                    Row(Modifier.padding(vertical=12.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        RadioButton(installer==value,null)
                        Column(Modifier.padding(start=12.dp)){
                            Text(value,style=MaterialTheme.typography.titleMedium)
                            Text(when(value){
                                "Always ask"->"Choose once per batch or individual update."
                                "App Manager"->"Includes supported split packages."
                                else->"Use the system confirmation screen."
                            },style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Text("App overrides take priority. Sources without file handoff use their native path.",style=MaterialTheme.typography.bodyMedium)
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
            PolicyEditor(selected,apps){ if(panel==Panel.RULES) close() else {policy=false;message=it;snapshot=store.cache();revision++} }
        }else if(active!=null) {
            var via by remember(active){mutableStateOf(if(active.bundle)"App Manager" else store.installerFor(active.offer.pkg))}
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                FileSummary(active)
                if(active.result.handoff && store.canSend(active.offer)){
                    val choices=if(active.bundle)listOf("App Manager") else installerOptions.drop(1)
                    var changeInstaller by remember(active){mutableStateOf(false)}
                    if(via !in choices)Text("Choose an installer",style=MaterialTheme.typography.titleMedium)
                    if(via in choices)
                    Button(enabled=!busy && via in choices,onClick={
                        job("Rechecking file and installer…"){
                            val target=withContext(Dispatchers.IO){store.installer(active,via)}
                            try {
                                handoff.launch(target.intent)
                            } catch (_: RuntimeException) {
                                withContext(Dispatchers.IO) { store.abandonLaunch(target.attempt) }
                                message="$via unavailable. Check app visibility or choose another installer."
                                return@job
                            }
                            observing=target.attempt
                            message="Waiting for $via. Stopping the wait does not cancel installation."
                            val pending=store.awaitConfirmation(listOf(target.attempt)) { _, result ->
                                if (result==InstallState.CONFIRMED) installedFile()
                                else {
                                    observing=null
                                    message="Installation not confirmed. Check the installed version."
                                }
                            }
                            if (pending.isNotEmpty()) message="Still awaiting confirmation. Check $via before retrying."
                        }
                    },modifier=Modifier.fillMaxWidth()){Text("Open in $via")}
                    if(choices.size>1 && via in choices)TextButton(onClick={changeInstaller=!changeInstaller}){
                        Text(if(changeInstaller)"Keep installer" else "Change installer")
                    }
                    if(via !in choices || changeInstaller)choices.forEach{choice->
                        OutlinedButton(onClick={via=choice;changeInstaller=false},enabled=!busy){Text(choice)}
                    }
                }
                else if(active.result.handoff) Text("Check tracking, source restrictions and paused or skipped releases before installing.")
                if(!active.offer.local && active.offer.recoverable){
                    val file=active.offer
                    val current=Policies.book.apps[file.pkg]?:Rule()
                    Section("Remember this choice"){
                        Note("A preference ranks matching updates. It never authorises a different edition.")
                        TextButton(enabled=!busy,onClick={update(file.pkg,current.copy(preferredSource=file.provider))}){
                            Text(if(current.preferredSource==file.provider)"Preferred source · ${file.sourceTitle}" else "Prefer source · ${file.sourceTitle}")
                        }
                        TextButton(enabled=!busy,onClick={update(file.pkg,current.copy(preferredVariant=file.variantId,variantName=file.variantTitle,favourite=""))}){
                            Text(if(current.preferredVariant==file.variantId)"Preferred edition · ${file.displayEdition}" else "Prefer edition · ${file.displayEdition}")
                        }
                    }
                }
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
                Text("To match a download to a specific release, open its menu and choose Import APK for this release.",style=MaterialTheme.typography.bodySmall)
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

            Sources(store,busy,nav,serverCheck,schedule,{refresh(it)}) {snapshot=store.cache();message=it;revision++}
        }else{
            val pkg=selected
            val snap=snapshot
            val pm=store.app.packageManager
            val name=remember(pkg){runCatching {pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()}.getOrDefault(pkg)}
            val rows=remember(snap,revision,epoch){store.ranked(snap?.items.orEmpty().filter {it.pkg==pkg})}
            val pinned=store.pinned(pkg)
            val allowed=Policies.configured(pkg)
            val rule=Policies.book.apps[pkg]?:Rule()
            val tracked=!Policies.ignored(pkg)
            val mode=Policies.book.behaviourFor(pkg)
            val actual=remember(pkg,epoch,revision){store.installed(pkg)}
            val edition=Policies.baseline(pkg)?.takeIf{it.at==actual?.lastUpdateTime}?.title?.takeIf{it.isNotBlank()}
                ?: rows.firstOrNull{it.issue=="Installed file"}?.editionName
            var expanded by remember{mutableStateOf(false)}
            val compare=panel==Panel.COMPARE
            val options=if(updates!=null){
                val state by updates.state().collectAsState()
                updates.choices.collectAsState().value
                state.updates().filter{it.packageName==pkg && !it.watched && !it.isInstalled && Policies.isUpgrade(it)}
            }else emptyList()
            val ready=updates?.recommended(options)
            val chosenOnce=updates?.choices?.value?.containsKey(pkg)==true
            val canCheck=checkOne!=null || (store.enabled && allowed.any{it in feeds} &&
                (pkg in Policies.managed || store.followed().any{it.pkg==pkg}))
            val handler=androidx.compose.ui.platform.LocalUriHandler.current
            val permission=rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()){}
            val label=when(mode){
                "Monitor"->"Watch only"
                "Manual"->"Update individually"
                "Pre-download"->"Prepare in advance"
                else->"Include in Update All"
            }
            var showAll by remember(pkg){mutableStateOf(compare)}
            Column(Modifier.verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    com.apkupdater.ui.component.LoadingImageApp(pkg,Modifier.size(52.dp),padding=1.dp)
                    Column(Modifier.weight(1f)){
                        Text(name,style=MaterialTheme.typography.titleLarge)
                        Text(listOfNotNull(edition,"${actual?.versionName?:"Unknown"} installed").joinToString(" · "),
                            style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if(actual==null){Text("App no longer installed");return@Column}
                confirmedChoice?.takeIf{it.pkg==pkg}?.let{file->
                    TextButton(onClick={update(pkg,rule.copy(preferredSource=file.provider));confirmedChoice=null}){
                        Text("Prefer ${file.sourceTitle} next time")
                    }
                }
                when {
                    !tracked -> {
                        Text("Ignored apps are left out of update checks.")
                        Button(enabled=!busy,onClick={Policies.track(setOf(pkg),true);snapshot=store.cache()}){Text("Track this app")}
                    }
                    pinned -> {
                        Text("Checks paused. Your choices are saved.")
                        Button(enabled=!busy,onClick={store.toggle("pin:$pkg");revision++}){Text("Resume checks")}
                    }
                    allowed.isEmpty()->Text("No sources enabled. Choose where to check in Update preferences.")
                    else -> {
                        if(compare && updates!=null){
                            Text("Compare releases",style=MaterialTheme.typography.titleMedium)
                            if(chosenOnce) {
                                TextButton(enabled=!busy,onClick={updates.clearChoice(pkg)}){Text("Use my usual choice")}
                            }
                            if(options.size>1)Note("Use once changes this update, including Update All. Prefer saves a source for next time.")
                        }
                        if(!compare && ready!=null){
                            Card(Modifier.fillMaxWidth()){
                                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                                    Text("${ready.version} available",style=MaterialTheme.typography.titleLarge)
                                    Text(listOfNotNull(ready.publisherLabel(),ready.reviewOffer?.displayEdition).distinct().joinToString(" · "))
                                    if(ready.reviewOffer?.verification?.endsWith(" review")==true)
                                        Text("Check the signing certificate before installing.",color=MaterialTheme.colorScheme.error)
                                    Button(enabled=!busy && !ready.isInstalling && !updates.isChecking.value,onClick={
                                        updates.install(ready,handler,permission)
                                        close()
                                        seeUpdates?.invoke()
                                    },modifier=Modifier.fillMaxWidth()){Text(if(ready.isInstalling)"Updating…" else "Update")}
                                    if(seeUpdates!=null)TextButton(onClick={close();seeUpdates()}){Text("View in Updates")}
                                }
                            }
                        }
                        if(canCheck && (!compare || checkOne!=null)){
                            val check:()->Unit={
                                if(checkOne==null)refresh(pkg) else job("Checking $name…"){
                                    message=checkOne(pkg)
                                    snapshot=store.cache()
                                    revision++
                                    scroll.scrollTo(0)
                                }
                            }
                            if(compare)TextButton(enabled=!busy,onClick=check){Text("Check again")}
                            else if(ready==null && rows.isEmpty())
                                Button(enabled=!busy,onClick=check,modifier=Modifier.fillMaxWidth()){Text("Check for updates")}
                            else OutlinedButton(enabled=!busy,onClick=check,modifier=Modifier.fillMaxWidth()){Text("Check for updates")}
                        }
                        if(showAll && updates!=null) {
                            NativeComparison(updates,options,ready,busy,close)
                        }
                        if(rows.isNotEmpty()){
                            val primary=rows.firstOrNull{it.issue!="Installed file" && !store.skipped(it)}
                            if(primary!=null && ready==null && !showAll){
                                Releases(store,pkg,rows,busy,download=::downloadFile,pick=::pick,
                                    skip={store.skip(it);revision++},change={update(pkg,it)},only=primary.key)
                            }
                            if(!compare)TextButton(onClick={showAll=!showAll}){
                                Text(if(showAll)"Hide releases" else "Compare releases")
                            }
                            if(showAll)Releases(store,pkg,rows,busy,download=::downloadFile,
                                pick=::pick,skip={store.skip(it);updates?.clearChoice(pkg);revision++},
                                change={update(pkg,it);updates?.clearChoice(pkg)},vm=updates,options=options,
                                selectedKey=ready?.reviewOffer?.key,highlighted=highlighted,close=close)
                        }else if(!compare && options.size>1) {
                            TextButton(onClick={showAll=!showAll}){Text(if(showAll)"Hide releases" else "Compare releases")}
                        }else if(compare && options.isEmpty()){
                            Text("No releases to compare. Check again or review your source settings.")
                        }else if(!canCheck && ready==null)Text("Link a source in Update preferences or check from Home.")
                    }
                }
                if(compare)return@Column
                if(store.conflict)OutlinedButton(enabled=!busy,onClick={store.keepLocal();refresh()}){Text("Replace server rules with local choices")}
                Text("Your choices",style=MaterialTheme.typography.titleMedium)
                Card(onClick={policy=true;message=""},enabled=!busy,modifier=Modifier.fillMaxWidth()){
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Text("Update preferences",style=MaterialTheme.typography.titleMedium)
                        Text(Policies.book.releaseFor(pkg).friendly(),style=MaterialTheme.typography.bodyMedium)
                        Text(listOfNotNull(allowed.firstOrNull()?.let{displayName(it)+" first"},label,store.installerFor(pkg)).joinToString(" · "),
                            color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
                        Text("Edit sources, edition and installer",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                    }
                }
                if(tracked && !pinned)TextButton(enabled=!busy,onClick={store.toggle("pin:$pkg");revision++}){Text("Pause checks")}
                if(rule.preferredVariant.isNotEmpty())Note("Preferred edition · "+rule.variantName)
                if(rule.onlySource.isNotEmpty())Note("Only "+displayName(rule.onlySource))
                if(find!=null && tracked && allowed.any{it in stores})TextButton(enabled=!busy && !pinned,onClick=find){Text("Search stores")}
                TextButton(enabled=!busy,onClick={expanded=!expanded}){Text(if(expanded)"Hide history" else "History and app details")}
                if(expanded){
                    val publicKey by produceState(false,pkg,revision){
                        value=withContext(Dispatchers.IO){store.installedSigner(pkg)==PUBLIC_TEST}
                    }
                    if(publicKey)Text("Installed with the public Android test key. Check publisher independently.",color=MaterialTheme.colorScheme.error)
                    Text(pkg)
                    val origin=remember(pkg,actual.lastUpdateTime){
                        runCatching {
                            if(android.os.Build.VERSION.SDK_INT>=30)pm.getInstallSourceInfo(pkg).installingPackageName
                            else @Suppress("DEPRECATION") pm.getInstallerPackageName(pkg)
                        }.getOrNull()
                    }
                    if(!origin.isNullOrBlank())Note("Installed by $origin")
                    val issues=health(rows,store.cacheTime(),store::skipped)+Upstreams.health(pkg)
                    if(issues.isNotEmpty())Note(issues.joinToString(" · "))
                    if(rule.excludedVariants.isNotEmpty())Note("Excluded editions · "+rule.excludedVariants.size.toString())
                    snap?.problems?.forEach {Text(Channels.notice(it),color=MaterialTheme.colorScheme.error)}
                    Text("${allowed.size} eligible sources")
                    Text("Rules • "+Policies.book.rules(pkg).joinToString {it.mode}.ifBlank {"default"})
                    store.history(pkg).forEach {
                        val at=it.substringBefore(" ").toLongOrNull()
                        val whenText=at?.let { t -> DateFormat.getDateTimeInstance().format(Date(t)) }.orEmpty()
                        val hash=it.substringAfter(" ").substringBefore(" ")
                        Text("Confirmed · "+whenText+" · "+displayName(prefs.getString("via:$hash",hash.take(12)).orEmpty()),style=MaterialTheme.typography.bodySmall)
                    }
                    if(rule!=rule.clearMatch())TextButton(enabled=!busy,onClick={update(pkg,rule.clearMatch())}){Text("Reset matching rules")}
                    if(rows.any(store::skipped))TextButton(enabled=!busy,onClick={store.resetSkipped(pkg);revision++}){Text("Undo all skips for this app")}
                }
                if(!busy)AppGroups(pkg,Policies.book){next->
                    runCatching { Policies.save(next) }.onSuccess { revision++;snapshot=store.cache() }
                        .onFailure { message="Could not save this correction" }
                }
                if(tracked)TextButton(enabled=!busy,onClick={Policies.track(setOf(pkg),false);snapshot=store.cache()}){Text("Stop tracking")}
            }
        }
    }
}

@Composable private fun Sources(store:Tracked,busy:Boolean,nav:ServerNav,check:(()->Unit)?,schedule:(()->Unit)?,refresh:(String)->Unit,changed:(String)->Unit) {
    val clipboard=LocalClipboardManager.current
    var server by remember {mutableStateOf("")}
    var connected by remember {mutableStateOf(store.server.isNotBlank())}
    var publicKey by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    if(connected)ServerPanel(store,busy,nav,check,schedule,refresh)
    if(!connected || nav.area==Area.PAIR){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(if(connected)"Pairing and name" else "Set up Custom Server",style=MaterialTheme.typography.headlineSmall)
            var label by remember {mutableStateOf(Policies.serverName)}
            Text(if(connected) "Paired" else "Optional Debian companion server",style=MaterialTheme.typography.titleMedium)
            OutlinedTextField(label,{label=it.take(30)},label={Text("Server display name")},singleLine=true,modifier=Modifier.fillMaxWidth())
            TextButton(onClick={changed(if(Policies.rename(label))"Display name saved" else "Choose another name")}){Text("Save name")}
            if(connected)TextButton(onClick={nav.area=Area.NETWORK}){Text("Test connection and set home Wi-Fi")}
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
                    if(!connected) { nav.area=Area.PAIR;store.server=pair;store.clearCatalog();connected=true;store.enabled=true }
                    changed("Copy the public key, approve it on Debian, then test the connection.")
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
                store.forgetServer();server="";publicKey="";connected=false;nav.area=Area.MAIN;confirm=false
                changed("Local pairing removed. Revoke the key on your server.")
            }){Text("Remove pairing")}},
            dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable fun SourcesAction(pkg:String,review:Boolean=false,name:String="") {
    var show by remember(pkg){ mutableStateOf(false) }
    if(show){
        if(review) SourceSheet(pkg,panel=Panel.COMPARE){show=false}
        else SourceOrderDialog(setOf(pkg),name){show=false}
    }
    if(review) {
        FilledTonalButton(onClick={show=true}) { Text("Compare") }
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

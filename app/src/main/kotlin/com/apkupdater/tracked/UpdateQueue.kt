package com.apkupdater.tracked

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.apkupdater.data.ui.AppUpdate
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.first
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File

fun transferError(e:Exception):String=when(e){
    is ImportError -> e.explanation
    is PrivateSSH.Busy -> "Server busy. Retry when the current check finishes."
    is PrivateSSH.Unavailable -> if(e.status<0)"Connection interrupted. Previous results retained. Check the connection and retry." else "Server command failed (${e.status}). Check Sources → connection and retry."
    is com.jcraft.jsch.JSchException -> "Check the private network and server pairing, then retry."
    is org.json.JSONException -> "Server response incomplete. Check server version and retry."
    is java.net.SocketTimeoutException -> "Transfer timed out. Check connectivity and retry."
    is java.io.InterruptedIOException, is InterruptedException -> "Interrupted. Retry when ready."
    is java.io.IOException -> "Transfer interrupted. Check storage and connection."
    else -> "Source or file validation failed (${e.javaClass.simpleName}). Refresh this application."
}

internal fun managerQueue(items:List<Intent>):Intent {
    require(items.isNotEmpty() && items.all{ it.component?.packageName==MANAGER })
    if(items.size==1)return items.single()
    val uris=items.mapTo(arrayListOf<Uri>()){requireNotNull(it.data)}
    require(uris.distinct().size==items.size && uris.all{it.scheme=="content"})
    return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        component=items.first().component
        type="application/vnd.android.package-archive"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
        clipData=ClipData.newRawUri("Updates",uris.first()).also{clip->
            uris.drop(1).forEach{clip.addItem(ClipData.Item(it))}
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

// Actions are foreground, user initiated and scoped to this ViewModel. No implicit
// retries after handing control to an installer. Only installed bytes count as success.
class UpdateQueue(
    private val store:Tracked,private val scope:CoroutineScope,
    private val standard:suspend (AppUpdate,(Long,Long)->Unit)->File,
    private val refresh:suspend (AppUpdate)->AppUpdate?,
    private val cancelStandard:(Int)->Unit,private val confirmed:(AppUpdate)->Unit
){
    private val results=mutableStateMapOf<AppUpdate,String>()
    private var count by mutableIntStateOf(0)
    private var task by mutableStateOf<Job?>(null)
    private var choose by mutableStateOf<CompletableDeferred<String>?>(null)
    private var warning by mutableStateOf<String?>(null)
    private var approval:CompletableDeferred<Unit>?=null
    private var request by mutableStateOf<Intent?>(null)
    private var waiting by mutableStateOf<CompletableDeferred<Boolean>?>(null)
    // Keep late receipts even if the progress dialog is dismissed.
    private val handedOff = mutableMapOf<InstallAttempt, AppUpdate>()
    private var retry=listOf<AppUpdate>()
    private var bulk=false
    private var status by mutableStateOf("")
    private val prefs=store.app.getSharedPreferences("tracked",0)
    val busy get()=task!=null
    val configured get()=android.os.Build.VERSION.SDK_INT>=28 && prefs.contains("installer2")

    private class AlreadyCurrent:Exception()
    private class Manual(val reason:String):Exception()

    private suspend fun acquire(u:AppUpdate):Review {
        var previous=-1L
        val job=currentCoroutineContext()
        fun progress(n:Long,total:Long){
            job.ensureActive()
            val part=if(total>0)n*100/total else n/1048576
            if(part!=previous){
                previous=part
                results[u]=if(total<=0)"Downloading $part MiB" else if(n==total)"Verifying" else "Downloading $part%"
            }
        }
        return withContext(Dispatchers.IO){
            Policies.gate(u)
            val o=u.reviewOffer
            if(o!=null){
                val rows=store.rawCache()?.items.orEmpty().filter{it.pkg==u.packageName && Policies.rank(it)!=Int.MAX_VALUE}
                val actual=store.baseline(u.packageName,rows)?:throw Manual("App no longer installed.")
                if(upgrades(rows,actual,Policies.book.rules(u.packageName)).none{it.key==o.key})
                    throw Manual("Listing changed. Check this app again.")
            }
            if(!Policies.isUpgrade(u))throw Manual("No matching upgrade. Open Apps for alternatives.")
            val installed=store.installed(u.packageName)?:throw ImportError("App no longer installed.")
            if(u.oldVersionCode>0 && installed.code()!=u.oldVersionCode){
                if(u.versionCode>0 && installed.code()>=u.versionCode)throw AlreadyCurrent()
                throw Manual("Installed version changed. Check for updates again.")
            }
            val r=if(o!=null){
                runInterruptible { store.review(o){progress(it,o.bytes)} }
            }else{
                val f=standard(u,::progress)
                val hash=fileHash(f)
                store.verify(Offer(u.packageName,u.source.name,u.version,u.sourceUrl,hash,f.length(),"",
                    code=u.versionCode,local=true),f,hash,standard=true)
            }
            job.ensureActive()
            r.result.blocking?.let{throw ImportError(it)}
            val code=if(r.bundle)r.splitCode else store.app.packageManager.getPackageArchiveInfo(r.file.path,0)?.code()
            if(code==null || u.versionCode>0 && code!=u.versionCode)
                throw ImportError("Version changed. Check for updates again.")
            if(r.bundle && (u.releaseMeta!=null && progression(r.splitName,u.version)!=0 || code<=installed.code() || r.cert!=store.installedSigner(u.packageName) ||
                    progression(installed.versionName.orEmpty(),r.splitName)?.let{it>0}!=true))
                throw Manual("Review the split set. A matching upgrade could not be verified.")
            if(!r.bundle){
                val file=store.app.packageManager.getPackageArchiveInfo(r.file.path,0)
                if(file==null || (u.releaseMeta!=null && progression(file.versionName.orEmpty(),u.version)!=0) ||
                    code<=installed.code() || progression(installed.versionName.orEmpty(),file.versionName.orEmpty())?.let{it>0}!=true ||
                    r.cert!=store.installedSigner(u.packageName) || o!=null && file.versionName!=o.version)
                    throw Manual("The APK is not a confirmed upgrade. Open Apps for alternatives.")
            }
            if(r.report=="Installed file")throw AlreadyCurrent()
            if(bulk && code<=installed.code())throw Manual("Review separately · version code is not newer")
            if(bulk && (r.result.severity==Severity.HIGH || !r.bundle && r.result.prediction=="Compatibility uncertain"))
                throw Manual("Review separately · "+(r.result.findings.maxByOrNull{it.severity}?.text?:r.result.prediction))
            if(o!=null)store.record(r)
            r
        }
    }

    private suspend fun prepare(original:AppUpdate,force:Boolean):Review {
        val offer=original.reviewOffer
        suspend fun fresh():AppUpdate {
            Policies.gate(original)
            results[original]="Refreshing "+original.source.name
            if(offer==null)return refresh(original)?.takeIf{it.packageName==original.packageName &&
                it.source==original.source && it.versionCode==original.versionCode && it.version==original.version}
                ?.copy(id=original.id) ?: throw Manual("Listing changed. Check this source again.")
            val updated=runInterruptible(Dispatchers.IO){store.refresh(offer.pkg)}
            val match=updated.items.firstOrNull {it.sourceKey==offer.sourceKey && it.actionable &&
                !store.skipped(it) && Policies.rank(it)!=Int.MAX_VALUE}
                ?:throw ImportError(updated.problems.firstOrNull()?:"Release unavailable. Check the source.")
            if(match.variantId!=offer.variantId || match.revision!=offer.revision || match.cert!=offer.cert || match.code!=offer.code || match.version!=offer.version)
                throw Manual("File changed. Check this app and choose the release again.")
            return original.copy(versionCode=match.code,version=match.version,reviewOffer=match)
        }
        val current=if(force)fresh() else original
        return try{acquire(current)}catch(e:Exception){
            currentCoroutineContext().ensureActive()
            if(force || e is CancellationException || e is Manual || e is AlreadyCurrent ||
                e is PrivateSSH.Busy || e is PrivateSSH.Unavailable || e is ImportError)throw e
            if(e !is java.io.IOException && e !is IllegalArgumentException && e !is com.jcraft.jsch.JSchException)throw e
            acquire(fresh())
        }
    }

    private val running=mutableStateMapOf<AppUpdate,Job>()
    private fun cancel(u:AppUpdate){
        running[u]?.cancel()
        if(u.reviewOffer==null)cancelStandard(u.id)
    }

    fun start(items:List<AppUpdate>,batch:Boolean,again:Boolean=false){
        if(task!=null || items.isEmpty())return
        bulk=batch
        results.clear()
        count=0
        retry=emptyList()
        val jobs=items.distinctBy{it.packageName}.sortedBy{it.packageName==store.app.packageName}
        jobs.forEach{results[it]="Queued"}
        task=scope.launch(start=CoroutineStart.LAZY){
            try {
                val routes=jobs.associateWith{store.installerFor(it.packageName)}
                val fallback=if(routes.values.any{it !in installerOptions.drop(1)})
                    CompletableDeferred<String>().also{choose=it}.await() else ""
                choose=null
                val ready=mutableMapOf<AppUpdate,Review>()
                status="Preparing ${jobs.size} update(s)"
                val limit=kotlinx.coroutines.sync.Semaphore(3)
                val before=prefs.getBoolean("refreshBefore",false)
                supervisorScope {
                    for(u in jobs){
                        val work=launch(start=CoroutineStart.LAZY){
                            try{
                                limit.withPermit {
                                    results[u]="Connecting"
                                    val r=prepare(u,before || again && u.reviewOffer?.recoverable!=true)
                                    if(!bulk && r.result.severity!=Severity.INFO){
                                        warning=r.result.findings.joinToString("\n"){it.text}
                                        CompletableDeferred<Unit>().also{approval=it}.await()
                                        warning=null
                                    }
                                    ensureActive()
                                    results[u]="Verified"
                                    ready[u]=r
                                }
                            }catch(e:CancellationException){
                                results[u]="Cancelled"
                                retry=retry+u
                                throw e
                            }catch(_:AlreadyCurrent){results[u]="Already current"}
                            catch(e:Manual){results[u]=e.reason}
                            catch(e:Exception){results[u]=transferError(e);retry=retry+u}
                            finally{running.remove(u);count++}
                        }
                        running[u]=work
                        work.start()
                    }
                }
                val groups=jobs.filter{it in ready}.groupBy{u->
                    val via=routes[u].takeIf{it in installerOptions.drop(1)}?:fallback
                    Triple(u.packageName==store.app.packageName,via,ready.getValue(u).bundle)
                }
                for((key,members) in groups.entries.sortedBy{it.key.first}){
                    val (_,via,split)=key
                    for(chunk in members.chunked(if(via=="App Manager" && !split)24 else 1)){
                        handoff(chunk.map{it to ready.getValue(it)},via)
                    }
                }
                summary()
            }catch(e:CancellationException){
                results.filterValues { it=="Verified" || it=="Queued" }.keys.forEach { results[it]="Stopped" }
                summary()
            }catch(e:Exception){status=transferError(e)}
            finally{task=null;running.clear();choose=null;request=null;waiting=null;warning=null;approval=null}
        }.also{it.start()}
    }

    private suspend fun handoff(chunk:List<Pair<AppUpdate,Review>>,via:String){
        status="Checking files for $via"
        val intents=linkedMapOf<AppUpdate,InstallerLaunch>()
        for((u,r) in chunk){
            try{
                val intent=runInterruptible(Dispatchers.IO){
                    Policies.gate(u)
                    if(u.reviewOffer!=null)store.baseline(u.packageName,listOf(r.offer))
                    if(!Policies.isUpgrade(u) || u.reviewOffer!=null && r.offer.variantId!=u.reviewOffer.variantId)
                        throw ImportError("Release or policy changed. Check again.")
                    if(Policies.book.behaviourFor(u.packageName)=="Monitor" || bulk && !Policies.batchEligible(u))throw ImportError("Update policy changed.")
                    store.installer(r,via,u.takeIf{it.reviewOffer==null})
                }
                intents[u]=intent
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                results[u]=transferError(e)
                retry=retry+u
            }
        }
        if(intents.isEmpty())return
        for(u in intents.keys.toList())if(!Policies.isUpgrade(u) || Policies.book.behaviourFor(u.packageName)=="Monitor" || bulk && !Policies.batchEligible(u)){
            val removed = intents.remove(u)
            if (removed != null) withContext(Dispatchers.IO) { store.abandonLaunch(removed.attempt) }
            results[u]="Source disabled before handoff"
        }
        if(intents.isEmpty())return
        val done=CompletableDeferred<Boolean>()
        waiting=done
        status="Waiting for $via"
        val launches = intents.values.map { it.intent }
        request = if (via=="App Manager") managerQueue(launches) else launches.first()
        if (!done.await()) {
            waiting = null
            for ((u, launch) in intents) {
                withContext(Dispatchers.IO) { store.abandonLaunch(launch.attempt) }
                results[u] = "Cannot open $via. Check installer visibility or choose another installer."
                retry = retry + u
            }
            return
        }
        for ((u, launch) in intents) {
            handedOff[launch.attempt] = u
            results[u] = "Awaiting installation"
        }
        status = "Waiting for $via to install"
        // Start observing immediately, even if the installer never returns a result.
        store.awaitConfirmation(intents.values.map { it.attempt }, ::settle)
        waiting = null
    }

    private fun summary() {
        val ok = results.values.count { it == "Installed" }
        val current = results.values.count { it == "Already current" }
        val pending = results.values.count { it == "Awaiting installation" }
        val other = results.size - ok - current - pending
        status = listOfNotNull("$ok installed", "$current current".takeIf { current > 0 },
            "$pending awaiting confirmation".takeIf { pending > 0 },
            "$other incomplete".takeIf { other > 0 }).joinToString(" · ")
    }

    private fun settle(attempt: InstallAttempt, outcome: InstallState) {
        if (outcome == InstallState.WAITING) return
        val u = handedOff.remove(attempt) ?: return
        if (outcome == InstallState.CONFIRMED) confirmed(u)
        if (results[u] == "Awaiting installation" && u !in handedOff.values) {
            results[u] = if (outcome == InstallState.CONFIRMED) "Installed" else "Not confirmed"
            if (!busy) summary()
        }
    }

    /** Called on foreground entry and system package changes, including after process death. */
    fun reconcile(pkg: String? = null) {
        scope.launch {
            val tracked = handedOff.keys.filter { pkg == null || it.pkg == pkg }
            val outcomes = withContext(Dispatchers.IO) {
                val packages = if (pkg == null) store.pendingPackages() else listOf(pkg)
                // Check the current handoff first, even if this queue still holds an
                // older attempt for the same package from a previous dialog.
                for (name in packages) store.checkInstall(name)
                tracked.associateWith { store.checkInstall(it.pkg, it) }
            }
            outcomes.forEach { (attempt, state) -> settle(attempt, state) }
        }
    }

    @Composable fun Panel(){
        val launcher=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){installerChanged()}
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(request, lifecycle){
            val intent=request?:return@LaunchedEffect
            // A completed group can leave its installer on top. Don't try to start
            // the next installer from a stopped activity.
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            if (intent !== request) return@LaunchedEffect
            request=null
            val launch = waiting ?: return@LaunchedEffect
            try {
                launcher.launch(intent)
                launch.complete(true)
            } catch (_: Exception) { launch.complete(false) }
        }
        if(results.isEmpty())return
        fun stop(){
            if(waiting!=null)return
            task?.cancel()
            running.keys.toList().forEach(::cancel)
        }
        AlertDialog(onDismissRequest={if(!busy)results.clear()},
            title={Text(if(choose!=null)"Choose installer" else status)},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(choose!=null)installerOptions.drop(1).forEach{v->
                        FilledTonalButton(onClick={choose?.complete(v)}){Text(v)}
                    }else{
                        if (waiting != null) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("Stopping the wait does not cancel the installer.")
                        } else if(busy){
                            LinearProgressIndicator(progress={count.toFloat()/results.size},modifier=Modifier.fillMaxWidth())
                            Text("$count of ${results.size} processed")
                        }
                        warning?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                        results.entries.sortedBy{if(it.key in running)0 else 1}.forEach{(u,msg)->
                            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                                Text(u.name+" · "+msg,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                                if(u in running && bulk)CancelWork("Cancel download") { cancel(u) }
                            }
                        }
                    }
                }
            },
            confirmButton={
                if(warning!=null)Button(onClick={approval?.complete(Unit)}){Text("Open installer")}
                else if(!busy)TextButton(onClick={results.clear()}){Text("Done")}
            },
            dismissButton={
                if(busy && waiting==null)CancelWork("Cancel remaining updates",::stop)
                if(waiting!=null)CancelWork("Stop waiting for installer") { task?.cancel() }
                if (!busy && results.values.any { it == "Awaiting installation" })
                    TextButton(onClick={reconcile()}){Text("Check status")}
                if(!busy && retry.isNotEmpty())TextButton(onClick={start(retry,bulk,true)}){Text("Retry incomplete")}
            })
    }
}

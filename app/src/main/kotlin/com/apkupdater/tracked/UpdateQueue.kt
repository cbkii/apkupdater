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
import java.io.File

fun transferError(e:Exception):String=when(e){
    is ImportError -> e.explanation
    is PrivateSSH.Busy -> "Server busy. Retry when the current check finishes."
    is PrivateSSH.Unavailable -> "Server command failed (${e.status}). Check Sources → connection and retry."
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
    private val cancelStandard:(Int)->Unit,private val confirmed:(AppUpdate)->Unit
){
    private val results=mutableStateMapOf<AppUpdate,String>()
    private var count by mutableIntStateOf(0)
    private var task by mutableStateOf<Job?>(null)
    private var current by mutableStateOf<AppUpdate?>(null)
    private var choose by mutableStateOf<CompletableDeferred<String>?>(null)
    private var warning by mutableStateOf<String?>(null)
    private var approval:CompletableDeferred<Unit>?=null
    private var request by mutableStateOf<Intent?>(null)
    private var waiting by mutableStateOf<CompletableDeferred<Boolean>?>(null)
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
            val code=store.app.packageManager.getPackageArchiveInfo(r.file.path,0)?.code()
            if(code==null || u.versionCode>0 && code!=u.versionCode)
                throw ImportError("Version changed. Check for updates again.")
            if(r.report=="Installed file")throw AlreadyCurrent()
            if(bulk && code<=installed.code())throw Manual("Review separately · version code is not newer")
            if(bulk && (r.result.severity==Severity.HIGH || r.result.prediction=="Compatibility uncertain"))
                throw Manual("Review separately · "+(r.result.findings.maxByOrNull{it.severity}?.text?:r.result.prediction))
            if(o!=null)store.record(r)
            r
        }
    }

    fun start(items:List<AppUpdate>,batch:Boolean){
        if(task!=null || items.isEmpty())return
        bulk=batch
        results.clear()
        count=0
        retry=emptyList()
        val jobs=items.distinctBy{it.packageName}
        jobs.forEach{results[it]="Queued"}
        task=scope.launch(start=CoroutineStart.LAZY){
            try {
                val via=prefs.getString("installer2","Always ask")?.takeIf{it in installerOptions.drop(1)}
                    ?:CompletableDeferred<String>().also{choose=it}.await()
                choose=null
                val ready=mutableListOf<Pair<AppUpdate,Review>>()
                status="Preparing ${jobs.size} update(s)"
                for(u in jobs){
                    current=u
                    results[u]="Connecting"
                    try{
                        val r=acquire(u)
                        if(!bulk && r.result.severity!=Severity.INFO){
                            warning=r.result.findings.joinToString("\n"){it.text}
                            CompletableDeferred<Unit>().also{approval=it}.await()
                            warning=null
                        }
                        results[u]="Verified"
                        ready.add(u to r)
                    }catch(e:CancellationException){throw e}
                    catch(_:AlreadyCurrent){results[u]="Already current"}
                    catch(e:Manual){results[u]=e.reason}
                    catch(e:Exception){
                        results[u]=transferError(e)
                        retry=retry+u
                    }
                    count++
                }
                current=null
                val chunks=ready.chunked(if(via=="App Manager")24 else 1)
                for(chunk in chunks)handoff(chunk,via)
                val ok=results.values.count{it=="Installed"}
                val currentCount=results.values.count{it=="Already current"}
                status="$ok installed"+(if(currentCount>0)" · $currentCount current" else "")+
                    " · ${jobs.size-ok-currentCount} incomplete"
            }catch(e:CancellationException){
                val pending=waiting!=null
                status=if(pending)"Check the installer for results" else "Cancelled"
                results.filterValues{it!="Installed"}.keys.forEach{results[it]=if(pending)"Not confirmed" else "Stopped"}
            }catch(e:Exception){status=transferError(e)}
            finally{task=null;current=null;choose=null;request=null;waiting=null;warning=null;approval=null}
        }.also{it.start()}
    }

    private suspend fun handoff(chunk:List<Pair<AppUpdate,Review>>,via:String){
        status="Checking files for $via"
        val intents=linkedMapOf<AppUpdate,Intent>()
        for((u,r) in chunk){
            try{
                val intent=runInterruptible(Dispatchers.IO){
                    Policies.gate(u)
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
        for(u in intents.keys.toList())if(!Policies.permits(u)){
            intents.remove(u)
            results[u]="Source disabled before handoff"
        }
        if(intents.isEmpty())return
        val done=CompletableDeferred<Boolean>()
        waiting=done
        status="Waiting for $via"
        request=if(via=="App Manager")managerQueue(intents.values.toList()) else intents.values.first()
        val launched=done.await()
        waiting=null
        status="Checking installed versions"
        val unresolved=intents.keys.toMutableSet()
        if(launched)for(i in 0..5){
            if(i>0)delay(800)
            for(u in unresolved.toList()){
                val ok=withContext(Dispatchers.IO){runCatching{store.confirmPending(u.packageName)}.getOrDefault(false)}
                if(ok){
                    unresolved.remove(u)
                    results[u]="Installed"
                    withContext(Dispatchers.IO){store.markInstalled(chunk.first { it.first==u }.second)}
                    confirmed(u)
                }
            }
            if(unresolved.isEmpty())break
        }
        if(unresolved.size<intents.size)store.scheduleSync()
        for(u in unresolved){
            results[u]=if(launched)"Cancelled or installation not confirmed" else "Cannot open $via. Check installer visibility or choose another installer."
            retry=retry+u
        }
    }

    @Composable fun Panel(){
        val launcher=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){waiting?.complete(true)}
        LaunchedEffect(request){
            val intent=request?:return@LaunchedEffect
            request=null
            try{launcher.launch(intent)}catch(_:Exception){waiting?.complete(false)}
        }
        if(results.isEmpty())return
        fun stop(){
            if(waiting!=null)return
            task?.cancel()
            current?.takeIf{it.reviewOffer==null}?.let{cancelStandard(it.id)}
        }
        AlertDialog(onDismissRequest={if(!busy)results.clear()},
            title={Text(if(choose!=null)"Choose installer" else status)},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(choose!=null)installerOptions.drop(1).forEach{v->
                        FilledTonalButton(onClick={choose?.complete(v)}){Text(v)}
                    }else{
                        if(busy){
                            LinearProgressIndicator(progress={count.toFloat()/results.size},modifier=Modifier.fillMaxWidth())
                            Text("$count of ${results.size} processed")
                        }
                        warning?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                        results.entries.sortedBy{if(it.key==current)0 else 1}.forEach{(u,msg)->
                            Text(u.name+" · "+msg,style=MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton={
                if(warning!=null)Button(onClick={approval?.complete(Unit)}){Text("Open installer")}
                else if(!busy)TextButton(onClick={results.clear()}){Text("Done")}
            },
            dismissButton={
                if(busy && waiting==null)TextButton(onClick=::stop){Text("Cancel")}
                if(waiting!=null)TextButton(onClick={task?.cancel()}){Text("Stop waiting")}
                if(!busy && retry.isNotEmpty())TextButton(onClick={start(retry,bulk)}){Text("Retry incomplete")}
            })
    }
}

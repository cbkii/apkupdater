package com.apkupdater.tracked

import android.text.format.Formatter
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

internal val serverFields=listOf("browserAttempts","reserveMiB","metadataMiB","metadataDays")
internal fun limitCommand(rev:String,values:List<String>,caps:List<Int>):String? {
    if(values.size!=4 || caps.size!=4 || !rev.matches(Regex("[a-f0-9]{64}")))return null
    val numbers=values.map{it.toIntOrNull()?:return null}
    if(numbers.indices.any{numbers[it] !in (if(it==1)caps[it]..32768 else 1..caps[it])})return null
    return "tune2 $rev "+numbers.joinToString(" ")
}

internal fun JSONArray.strings()=List(length()){getString(it)}
internal fun JSONObject.rows(name:String)=getJSONArray(name).let{a->List(a.length()){a.getJSONObject(it)}}

@Composable private fun Hint(text:String){
    Text(text,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable internal fun ServerPanel(store:Tracked,busy:Boolean,refresh:(String)->Unit) {
    val scope=rememberCoroutineScope()
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var running by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf("") }
    var synced by remember { mutableStateOf("") }
    var page by remember { mutableStateOf<Panel?>(null) }
    var app by remember { mutableStateOf("") }
    var order by remember { mutableStateOf(false) }
    val epoch by Policies.epoch.collectAsState()
    val enabled=store.enabled
    fun request(cmd:String){
        if(running!=null || !store.enabled || busy)return
        error="";synced=""
        val next=scope.launch(start=CoroutineStart.LAZY) {
            try{
                val result=runInterruptible(Dispatchers.IO){store.manage(cmd)}
                if(result.optString("ack")=="conflict"){
                    error="Server settings changed elsewhere. Reload status before editing again."
                }else{
                    status=result
                    if(result.optString("ack")=="saved")synced="Saved on Debian"
                }
            }catch(e:CancellationException){throw e}
            catch(_:PrivateSSH.Busy){error="Server busy. Reload when the check finishes."}
            catch(_:PrivateSSH.Unavailable){
                error=if(cmd=="manage2")"Management unavailable. Check Debian service 3.1.16 or later."
                    else "Change unconfirmed. Reload status before retrying."
            }catch(_:Exception){error="Status unavailable. Check the route and pairing, then reload."}
            finally{running=null}
        }
        running=next
        next.start()
    }
    LaunchedEffect(enabled,busy){if(enabled && !busy)request("manage2")}
    val ready=enabled && !busy && running==null
    val live=status
    val checked=store.cacheTime()
    val cache=remember(checked,epoch,live,busy){store.cache()}
    val profiles=remember(live){live?.rows("profiles").orEmpty().associateBy{it.getString("pkg")}}
    val queue=remember(live,epoch){
        live?.optJSONArray("progress")?.let{array->List(array.length()){array.getJSONObject(it)}}.orEmpty()
            .filter{it.getString("pkg") in Policies.following && Policies.allows(it.getString("pkg"),it.getString("source"))}
    }
    val packages=remember(live,cache,epoch){(profiles.keys+store.followed().map{it.pkg}+
        cache?.items.orEmpty().map{it.pkg}).sorted()}
    Surface(color=MaterialTheme.colorScheme.secondaryContainer,shape=MaterialTheme.shapes.medium){
        Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(when{
                !enabled->"Disabled in Sources"
                running!=null->if(live==null)"Connecting…" else "Syncing settings…"
                error.isNotEmpty()->if(live==null)"Paired · offline controls" else "Previous status"
                live!=null->"Debian "+live.getString("version")+" · "+store.lastRoute
                else->"Paired"
            },style=MaterialTheme.typography.titleMedium)
            if(live!=null)Text("Target · Android API "+live.getString("target").replace("/"," · "),style=MaterialTheme.typography.bodySmall)
            Text(if(checked>0)"Last acquisition · "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(checked))
                else "No acquisition recorded",style=MaterialTheme.typography.bodySmall)
            if(running!=null)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            if(synced.isNotBlank())Text(synced)
            Row{
                Button(enabled=ready,onClick={refresh("")}){Text("Check updates")}
                TextButton(enabled=ready,onClick={request("manage2")}){Text("Reload status")}
            }
        }
    }
    val notification=error.ifEmpty{synced}
    val context=store.app
    LaunchedEffect(notification){if(notification.isNotEmpty())
        android.widget.Toast.makeText(context,notification,android.widget.Toast.LENGTH_LONG).show()}
    if(store.conflict)Text("Sync conflict · review source policies before checking.",color=MaterialTheme.colorScheme.error)
    val writable=ready && error.isEmpty()
    Section("Telegram sources · "+Channels.names.size){
        TelegramSources(store,live,writable,::request)
    }
    Section("Suggested channels · "+(live?.optJSONArray("suggestions")?.length()?:0)){
        PublisherSuggestions(store,live,writable,::request)
    }
    Section("Apps and releases · "+packages.size){
        ServerApps(store,profiles,cache,packages,live?.getString("revision").orEmpty(),writable,::request,
            {app=it;page=Panel.DETAILS},{if(ready)refresh(it)})
    }
    if(live!=null)Section("Server results · "+queue.count{it.optString("stage")=="cached"}+" cached"){
        val now=System.currentTimeMillis()/1000
        var all by remember {mutableStateOf(false)}
        val pending=queue.filter{it.optString("stage")!="cached"}
        Hint("Last reported results for allowed sources. Queued work continues on a permitted check.")
        TextButton(onClick={all=!all}){Text(if(all)"Pending only" else "Show all · ${queue.size}")}
        if(!all && pending.isEmpty())Hint("No pending results reported")
        (if(all)queue else pending).forEach{row->
            val pkg=row.getString("pkg")
            val src=row.getString("source")
            val title=remember(pkg){runCatching{store.app.packageManager.run{
                getApplicationLabel(getApplicationInfo(pkg,0)).toString()}}.getOrDefault(pkg)}
            val retry=row.optLong("retry")
            val stage=when{
                row.optBoolean("queued")->"Queued"
                retry>now->"Retry after "+DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(retry*1000))
                else->when(row.getString("stage")){
                    "cached"->"Cached"
                    "monitor"->"Monitoring"
                    "mirror"->"Check mirrors"
                    "verification"->"Check verification"
                    else->"Listing only"
                }
            }
            Surface(onClick={app=pkg;page=Panel.DETAILS},modifier=Modifier.fillMaxWidth()){
                Column(Modifier.padding(vertical=7.dp)){
                    Text("$title · $stage",style=MaterialTheme.typography.titleSmall)
                    Hint(Channels.names[src]?.display ?: displayName(src))
                }
            }
        }
    }
    Section("All sources and policies"){
        TextButton(onClick={order=true}){Text("Edit priority and enabled sources")}

        TextButton(onClick={page=Panel.LINKS}){Text("Linked GitHub APKs · "+store.followed().size)}
        TextButton(onClick={page=Panel.RULES}){Text("Group rules and exclusions")}
        Hint("Per-app settings are in Apps and releases. Channel access stays on Debian.")
    }
    Section("Acquisition and scheduling"){
        TextButton(onClick={page=Panel.SCHEDULE}){Text("Scheduled checks and refresh behaviour")}
        live?.let {
            val s=it.getJSONObject("lastCheck")
            if(s.has("durationMs")){
                Text("Last server job · "+s.optInt("rows")+" results · "+s.optLong("durationMs")+" ms")
                Hint("${s.optInt("reused")} reused · ${s.optInt("attempted")} attempted · ${s.optInt("deferred")} deferred")
            }
            val wait=it.optLong("cooldown")
            Text(when{
                it.optBoolean("suspended")->"Telegram suspended · account review required"
                wait>0->"Telegram cooldown · ${(wait+59)/60} min remaining at last status"
                else->"Telegram · ${it.optInt("used")} of ${it.optInt("budget")} requests used in 24 h"
            })
            val mirrors=it.getJSONObject("mirrors")
            mirrors.keys().asSequence().filter{!it.startsWith(".") && !it.contains(':')}.sorted().forEach{host->
                val data=mirrors.getJSONObject(host)
                Hint("$host · ${data.optInt("ok")}/${data.optInt("n")} verified")
            }
        }
        cache?.problems.orEmpty().distinct().forEach{Text(Channels.notice(it))}
    }
    if(live!=null)Section("Storage and browser limits"){
        ServerLimits(live,store,writable,::request)
    }
    if(order)SourceOrderDialog(emptySet(),""){order=false}
    page?.let{SourceSheet(selected=app,panel=it){page=null;app=""}}
}

@Composable private fun ServerLimits(live:JSONObject,store:Tracked,ready:Boolean,submit:(String)->Unit) {
    fun size(bytes:Long)=Formatter.formatShortFileSize(store.app,bytes)
    val cache=live.getJSONObject("cache")
    Text("${size(live.getLong("free"))} free · ${cache.getInt("files")} cached APKs (${size(cache.getLong("bytes"))})")
    Hint("Listings · "+size(live.getJSONObject("listings").getLong("bytes"))+". Only disposable listing data expires under these limits.")
    val caps=serverFields.map(live.getJSONObject("caps")::getInt)
    val current=serverFields.map{live.getJSONObject("limits").getInt(it).toString()}
    var values by remember(live.getJSONObject("limits").toString()){mutableStateOf(current)}
    val labels=listOf("Browser attempts per check","Keep free (MiB)","Listing cache (MiB)","Keep listings (days)")
    labels.forEachIndexed{i,label->
        OutlinedTextField(values[i],{input->if(input.length<=5 && input.all{it in '0'..'9'})
            values=values.toMutableList().also{it[i]=input}},
            label={Text(label)},supportingText={Text(if(i==1)"${caps[i]}–32768" else "1–${caps[i]}")},
            singleLine=true,modifier=Modifier.fillMaxWidth(),
            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
    }
    val cmd=limitCommand(live.getString("revision"),values,caps)
    Row{
        Button(enabled=cmd!=null && values!=current && ready,onClick={cmd?.let(submit)}){Text("Save limits")}
        TextButton(onClick={values=caps.map{it.toString()}}){Text("Use server defaults")}
    }
    Hint("Changes apply to all paired devices on the next check. Telegram limits cannot be raised here.")
}

@Composable private fun ServerApps(store:Tracked,profiles:Map<String,JSONObject>,cache:Snapshot?,
        packages:List<String>,revision:String,ready:Boolean,submit:(String)->Unit,
        details:(String)->Unit,refresh:(String)->Unit){
    val pm=store.app.packageManager
    var query by remember {mutableStateOf("")}
    var selected by remember {mutableStateOf("")}
    val apps=remember(packages){packages.map{pkg->pkg to runCatching{
        pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()
    }.getOrDefault(pkg)}.sortedBy{it.second.lowercase()}}
    OutlinedTextField(query,{query=it;selected=""},label={Text("Find an app or package")},singleLine=true,modifier=Modifier.fillMaxWidth())
    if(selected.isBlank()){
        apps.filter{it.first.contains(query,true)||it.second.contains(query,true)}.forEach{(pkg,title)->
            val rows=cache?.items.orEmpty().filter{it.pkg==pkg && it.stage!="empty"}
            Surface(onClick={selected=pkg},modifier=Modifier.fillMaxWidth()){
                Column(Modifier.padding(vertical=8.dp)){
                    Text(title,style=MaterialTheme.typography.titleSmall)
                    Hint(when {
                        Policies.ignored(pkg)->"Ignored"
                        !Policies.active(pkg)->"Paused"
                        rows.isEmpty()->"No matching release in cache"
                        else->"${rows.size} listings · ${rows.count{it.actionable}} with download routes"
                    })
                }
            }
        }
    }else key(selected){
        val pkg=selected
        val profile=profiles[pkg]
        TextButton(onClick={selected=""}){Text("All server apps")}
        Text(apps.firstOrNull{it.first==pkg}?.second?:pkg,style=MaterialTheme.typography.titleMedium)
        Hint(pkg)
        Row{
            TextButton(onClick={details(pkg)}){Text("App settings")}
            TextButton(enabled=ready && Policies.active(pkg) && pkg in Policies.following,onClick={refresh(pkg)}){Text("Check app")}
        }
        store.ranked(cache?.items.orEmpty().filter{it.pkg==pkg}).forEach{o->
            Text(listOf(o.sourceTitle,o.version,o.displayEdition).filter{it.isNotBlank()}.distinct().joinToString(" · "))
            Hint(o.releaseDetails)
            if(o.issue.isNotBlank())Hint(o.issue)
        }
        if(profile!=null){
            profile.optString("rock").takeIf{it.isNotBlank()}?.let{Hint("RockMods · $it")}
            profile.optString("project").takeIf{it.isNotBlank()}?.let{Hint("Upstream · $it")}
            val terms=profile.getJSONArray("terms").strings()
            if(terms.isNotEmpty()){
                Text("Telegram search names",style=MaterialTheme.typography.titleSmall)
                Hint(terms.joinToString(" · "))
                val old=profile.getJSONArray("extra").strings()
                var raw by remember(old){mutableStateOf(old.joinToString(", "))}
                val extra=raw.split(',').map{it.trim()}.filter{it.isNotEmpty()}.distinct()
                val valid=extra.size<=6 && extra.all{it.length in 3..48 && it.count(Char::isLetterOrDigit)>=3 &&
                    it.all{c->c.isLetterOrDigit() || c in "_ .+()&'-"}}
                OutlinedTextField(raw,{raw=it.take(320)},label={Text("Additional names")},modifier=Modifier.fillMaxWidth(),
                    isError=!valid,supportingText={Text("Up to 6 comma-separated names. Clear to reset. Only approved searches change.")})
                Button(enabled=ready && valid && old!=extra,onClick={
                    val payload=JSONObject().put("pkg",pkg).put("add",JSONArray(extra)).toString()
                    val arg=Base64.encodeToString(payload.toByteArray(),Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    submit("alias2 $revision $arg")
                }){Text("Save search names")}
            }
        }
    }
}

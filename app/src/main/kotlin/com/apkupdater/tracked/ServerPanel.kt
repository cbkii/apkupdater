package com.apkupdater.tracked

import android.text.format.Formatter
import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.Alignment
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

@Composable internal fun Hint(text:String){
    Text(text,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

internal enum class Area(val label:String) {
    MAIN(""),NETWORK("Home Wi-Fi and routing"),CHANNELS("Telegram sources"),SUGGEST("Suggested channels"),
    APPS("Apps and releases"),RESULTS("Server results"),POLICIES("All sources and policies"),
    JOBS("Acquisition and scheduling"),LIMITS("Storage and browser limits"),PAIR("Pairing and name")
}
internal class ServerNav {
    var area by mutableStateOf(Area.MAIN)
    var selected by mutableStateOf("")
    fun back():Boolean {
        if(selected.isNotEmpty()){selected="";return true}
        if(area==Area.MAIN)return false
        area=Area.MAIN
        return true
    }
}

@Composable private fun Destination(title:String,detail:String,action:()->Unit){
    Surface(onClick=action,modifier=Modifier.fillMaxWidth()){
        Row(Modifier.padding(horizontal=6.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(title,style=MaterialTheme.typography.titleMedium)
                Hint(detail)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null)
        }
    }
    HorizontalDivider()
}

@Composable internal fun ServerPanel(store:Tracked,busy:Boolean,nav:ServerNav,check:(()->Unit)?,schedule:(()->Unit)?,refresh:(String)->Unit) {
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
    var confirmReplace by remember {mutableStateOf(false)}
    fun request(cmd:String){
        if(running!=null || !store.enabled || busy)return
        error="";synced=""
        val next=scope.launch(start=CoroutineStart.LAZY) {
            try{
                val result=runInterruptible(Dispatchers.IO){
                    if(cmd=="rules")store.syncRules()
                    store.manage(if(cmd=="rules")"manage2" else cmd)
                }
                if(result.optString("ack")=="conflict"){
                    error="Server settings changed elsewhere. Reload status before editing again."
                }else{
                    status=result
                    synced=when{
                        cmd=="rules"->"Rules confirmed by Debian"
                        result.optString("ack")=="saved"->"Saved on Debian"
                        nav.area==Area.NETWORK->"Authenticated via "+store.lastRoute
                        else->""
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:PrivateSSH.Busy){error="Server busy. Reload when the check finishes."}
            catch(_:PrivateSSH.Unavailable){
                error=if(cmd=="manage2")"Management unavailable. Check Debian service 3.1.16 or later."
                    else "Change unconfirmed. Reload status before retrying."
            }catch(_:Exception){error=if(store.conflict)"Rules changed on Debian. Review All sources and policies." else "Status unavailable. Check the route and pairing, then reload."}
            finally{running=null}
        }
        running=next
        next.start()
    }
    LaunchedEffect(enabled,busy,nav.area==Area.PAIR){if(enabled && !busy && nav.area!=Area.PAIR)request("manage2")}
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
    val area=nav.area
    if(area==Area.PAIR)return
    val writable=ready && error.isEmpty()
    val waiting=queue.count{it.optString("stage")!="cached"}
    val header=if(area==Area.MAIN)Policies.serverName else area.label
    Text(header,style=MaterialTheme.typography.headlineSmall)
    if(!enabled){
        Hint("Disabled. Existing rules and pairing are saved.")
        Button(onClick={store.enabled=true}){Text("Enable server")}
    }
    if(running!=null){
        Row(verticalAlignment=Alignment.CenterVertically){
            LinearProgressIndicator(Modifier.weight(1f))
            CancelWork("Cancel server request"){running?.cancel();error="Stopped waiting. Reload to confirm server state."}
        }
    }
    if(error.isNotBlank()) {
        Text(error,color=MaterialTheme.colorScheme.error)
        Row{
            TextButton(enabled=ready,onClick={request("manage2")}){Text("Retry status")}
            if(area!=Area.NETWORK)TextButton(onClick={nav.area=Area.NETWORK}){Text("Check route")}
        }
    }
    if(synced.isNotBlank() && area!=Area.MAIN)Text(synced,style=MaterialTheme.typography.labelLarge)
    val mainScroll=rememberScrollState()
    val listScroll=rememberScrollState()
    val scroll=key(area,nav.selected){
        when{
            area==Area.MAIN->mainScroll
            area==Area.APPS && nav.selected.isBlank()->listScroll
            else->rememberScrollState()
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(6.dp)){
    if(area==Area.MAIN){
    Surface(color=MaterialTheme.colorScheme.surfaceContainer,shape=MaterialTheme.shapes.medium){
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
            Row{
                Button(enabled=ready,onClick={if(check!=null)check() else refresh("")}){Text("Check updates")}
                TextButton(enabled=ready,onClick={request("manage2")}){Text("Reload status")}
            }
        }
    }
    fun go(to:Area){
        nav.area=to
        synced=""
    }
    @Composable fun entry(to:Area,detail:String){Destination(to.label,detail){go(to)}}
    val missing=if(running!=null)"Loading…" else "Needs a connection · tap for help"
    entry(Area.NETWORK,if(store.homeLan.isBlank())"Tailscale only" else if(store.router.isNotBlank())"Home router saved · Tailscale fallback" else "Choose a home network")
    entry(Area.CHANNELS,"${Channels.names.size} configured · switches and order")
    entry(Area.SUGGEST,live?.optJSONArray("suggestions")?.let{"${it.length()} leads · review a pilot"}?:missing)
    entry(Area.APPS,"${packages.size} apps · search names and releases")
    entry(Area.RESULTS,if(live==null)missing else "${queue.size-waiting} cached · $waiting pending")
    entry(Area.POLICIES,if(store.conflict)"Resolve a rule conflict" else "Priority, linked APKs and sync")
    entry(Area.JOBS,"Schedule, Telegram budget and mirrors")
    entry(Area.LIMITS,live?.let{Formatter.formatShortFileSize(store.app,it.getLong("free"))+" free · edit limits"}?:missing)
    entry(Area.PAIR,"Rename, show public key or disconnect")
    }
    if(area==Area.NETWORK)HomeNetwork(store,ready,{request("manage2")},live)
    if(area==Area.POLICIES){
    if(store.conflict)Text("Sync conflict · review source policies before checking.",color=MaterialTheme.colorScheme.error)
        Destination("Source priority","Reorder or enable sources across providers"){order=true}
        Destination("Linked GitHub APKs","${store.followed().size} links · add or edit"){page=Panel.LINKS}
        Destination("Group rules and exclusions","Manage, import or undo"){page=Panel.RULES}
        Button(enabled=ready && !Policies.invalid,onClick={
            if(store.conflict)confirmReplace=true else request("rules")
        }){Text(if(store.conflict)"Resolve conflict" else "Sync rules now")}
        if(confirmReplace)AlertDialog(onDismissRequest={confirmReplace=false},title={Text("Use this phone’s rules?")},
            text={Text("Replace the server’s last synced rules with this phone’s choices. Review local policies first.")},
            confirmButton={TextButton(onClick={confirmReplace=false;store.keepLocal();request("rules")}){Text("Use phone rules")}},
            dismissButton={TextButton(onClick={confirmReplace=false}){Text("Cancel")}})
    }
    if(area==Area.CHANNELS){
        TelegramSources(store,live,writable,::request)
        if(store.conflict || Policies.invalid)Destination("Review source policies","Resolve rule conflicts before sync"){nav.area=Area.POLICIES}
        Destination("Suggested channels","Check for additional publisher leads"){nav.area=Area.SUGGEST}
        Destination("All source priorities","Move channels relative to websites and developers"){order=true}
    }
    if(area==Area.SUGGEST)PublisherSuggestions(store,live,writable,::request)
    if(area==Area.APPS){
        ServerApps(store,profiles,cache,packages,live?.getString("revision").orEmpty(),writable,::request,
            {app=it;page=Panel.DETAILS},{if(ready)refresh(it)},nav,{app=it;page=Panel.COMPARE})
    }
    if(live!=null && area==Area.RESULTS){
        val now=System.currentTimeMillis()/1000
        var all by remember {mutableStateOf(false)}
        if(queue.isEmpty())TextButton(enabled=ready,onClick={if(check!=null)check() else refresh("")}){Text("Check updates")}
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
            Surface(onClick={app=pkg;page=Panel.COMPARE},modifier=Modifier.fillMaxWidth()){
                Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f).padding(vertical=7.dp)){
                    Text("$title · $stage",style=MaterialTheme.typography.titleSmall)
                    Hint(Channels.names[src]?.display ?: displayName(src))
                    cache?.items?.firstOrNull{it.pkg==pkg && it.provider==src}?.let{offer->
                        Hint(listOf(offer.version,offer.displayEdition,offer.issue).filter(String::isNotBlank).joinToString(" · "))
                    }
                }
                if(row.optString("stage")!="cached" && retry<=now)TextButton(enabled=ready,onClick={refresh(pkg)}){Text("Retry")}
                else Text(if(retry>now)"Details" else "Compare",color=MaterialTheme.colorScheme.primary)
                }
            }
            HorizontalDivider()
        }
    }
    if(area==Area.JOBS){
        Destination("Acquisition preferences","Include server checks · refresh before download"){page=Panel.SCHEDULE}
        if(schedule!=null)Destination("Android update schedule","Open Update Checks to set timing",schedule)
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
    if(live!=null && area==Area.LIMITS){
        ServerLimits(live,store,writable,::request)
    }
    if(live==null && running==null && area in listOf(Area.LIMITS,Area.RESULTS,Area.SUGGEST)){
        Destination("Connection settings","Check the server address and home network"){nav.area=Area.NETWORK}
    }
    Spacer(Modifier.height(20.dp))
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
        details:(String)->Unit,refresh:(String)->Unit,nav:ServerNav,compare:(String)->Unit){
    val pm=store.app.packageManager
    var query by remember {mutableStateOf("")}
    var selected by nav::selected
    val apps=remember(packages){packages.map{pkg->pkg to runCatching{
        pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()
    }.getOrDefault(pkg)}.sortedBy{it.second.lowercase()}}
    OutlinedTextField(query,{query=it;selected=""},label={Text("Find an app or package")},singleLine=true,modifier=Modifier.fillMaxWidth())
    if(selected.isBlank()){
        val matches=apps.filter{it.first.contains(query,true)||it.second.contains(query,true)}
        if(matches.isEmpty())Hint(if(query.isBlank())"No server apps loaded. Check the connection or add a linked APK." else "No matching apps. Try another name or package.")
        matches.forEach{(pkg,title)->
            val rows=cache?.items.orEmpty().filter{it.pkg==pkg && it.stage!="empty"}
            Surface(onClick={selected=pkg},modifier=Modifier.fillMaxWidth()){
                Column(Modifier.padding(vertical=8.dp)){
                    Text(title,style=MaterialTheme.typography.titleSmall)
                    Hint(when {
                        Policies.ignored(pkg)->"Ignored"
                        !Policies.active(pkg)->"Paused"
                        rows.isEmpty()->"No matching release in cache"
                        else->"${rows.size} releases · ${rows.count{it.actionable}} ready to review"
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
        if(pkg !in Policies.following || !Policies.active(pkg))Hint("Open App settings to track or resume this app first.")
        val releases=store.ranked(cache?.items.orEmpty().filter{it.pkg==pkg})
        if(releases.isNotEmpty())Button(onClick={compare(pkg)}){Text("Compare and download · ${releases.size}")}
        releases.forEach{o->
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
                var raw by remember(pkg,old){mutableStateOf(old.joinToString(", "))}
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

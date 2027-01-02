package com.apkupdater.tracked

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

// Change only Telegram slots. Keep projects, website fallbacks and stores in their original positions.
internal fun reorderChannels(full:List<String>,channels:List<String>):List<String>{
    require(channels.distinct().size==channels.size && channels.all{it.startsWith("tg:") && it in full})
    val next=channels.iterator()
    return full.map{if(it in channels)next.next() else it}
}

@Composable internal fun TelegramSources(store:Tracked,live:JSONObject?,ready:Boolean,submit:(String)->Unit){
    val epoch by Policies.epoch.collectAsState()
    val full=Policies.book.priority("")
    val ids=full.filter{it in Channels.names}
    var order by remember(ids){mutableStateOf(ids)}
    var off by remember(Policies.book.disabled,ids){mutableStateOf(ids.filter{it in Policies.book.disabled}.toSet())}
    val original=ids.filter{it in Policies.book.disabled}.toSet()
    val changed=order!=ids || off!=original
    var saved by remember {mutableStateOf("")}
    val small=MaterialTheme.typography.bodySmall
    Text("Global order within Telegram. App rules and source restrictions still apply.",style=small)
    if(ids.isEmpty())Text("Reload status to load configured channels.")
    else {
        PriorityList(order.filter{it !in off},order,{""},partial={key->
            val c=Channels.names.getValue(key)
            listOf(if(key in off)"Off" else if(c.fallbackFor.isNotBlank())"Web fallback" else if(c.pilotPkg.isNotBlank())"Pilot" else "On",
                key.removePrefix("tg:")).joinToString(" · ")
        },move={key,delta->order=orderMove(order,key,delta);saved=""},
            toggle={key,on->off=if(on)off-key else off+key;saved=""})
        Row{
            Button(enabled=changed && !Policies.invalid,onClick={
                val book=Policies.book
                val updated=book.copy(order=if(ids==order)book.order else reorderChannels(full,order),
                    disabled=(book.disabled-ids.toSet())+off)
                runCatching{Policies.save(updated)}.onSuccess{saved="Saved on phone · sync requested"}
                    .onFailure{saved="Save failed. Check source policies."}
            }){Text("Save channels")}
            if(changed)TextButton(onClick={order=ids;off=original;saved=""}){Text("Reset edits")}
            else TextButton(enabled=ready && !store.conflict && !Policies.invalid,onClick={saved="";submit("rules")}){Text("Confirm sync")}
        }
        if(saved.isNotBlank())Text(saved,style=small)
        val mapped=live?.rows("profiles")?.filter{it.getJSONArray("terms").length()>0}?.map{it.getString("pkg")}.orEmpty()
        val apps=remember(epoch,ids,mapped){ids.associateWith{k->mapped.count{it in Policies.following && Policies.allows(it,k)}}}
        val results=live?.optJSONArray("progress")?.let{list->List(list.length()){list.getJSONObject(it)}}.orEmpty()
        ids.forEach{key->
            val c=Channels.names.getValue(key)
            val hits=results.filter{it.optString("source")==key && Policies.allows(it.optString("pkg"),key)}
            if(live!=null)Text(c.name+" · ${apps[key]} mapped apps · ${hits.count{it.optString("stage")=="cached"}} cached",style=small)
        }
    }
    live?.optJSONObject("pilot")?.takeIf{it.has("id")}?.let{pilot->
        Text("Pilot · "+pilot.getString("pkg"))
        TextButton(enabled=ready,onClick={submit("pilot2 "+live.getString("revision")+" 0 stop")}){Text("Stop pilot")}
    }

}

@Composable internal fun PublisherSuggestions(store:Tracked,live:JSONObject?,ready:Boolean,submit:(String)->Unit) {
    if(live?.has("suggestions")!=true){
        Text("Reload status with Debian companion 3.1.16 or later.")
        return
    }
    val small=MaterialTheme.typography.bodySmall
    val rows=live.rows("suggestions")
    val prefs=remember{store.app.getSharedPreferences("channel-review",Context.MODE_PRIVATE)}
    val prefKey=remember(store.server){java.security.MessageDigest.getInstance("SHA-256").digest(store.server.toByteArray()).hex()}
    var hidden by remember(prefKey){mutableStateOf(prefs.getStringSet(prefKey,emptySet()).orEmpty())}
    fun update(ids:Set<String>){hidden=ids;prefs.edit().putStringSet(prefKey,ids).apply()}
    var all by remember{mutableStateOf(false)}
    val active=live.getJSONObject("pilot").optString("id")
    val eligible=live.rows("profiles").filter{it.getJSONArray("terms").length()>0}.map{it.getString("pkg")}
        .filter{it in Policies.following && Policies.active(it)}
    val titles=remember(eligible){eligible.associateWith{pkg->runCatching{store.app.packageManager.run{
        getApplicationLabel(getApplicationInfo(pkg,0)).toString()
    }}.getOrDefault(pkg)}}
    Text("Evidence from permitted searches, forwarded releases and private source leads. A reference does not verify the signer.",style=small)
    if(rows.isEmpty())Text("No additional publisher references found.")
    if(hidden.isNotEmpty())TextButton(onClick={all=!all}){Text(if(all)"Hide dismissed" else "Show dismissed")}
    if(active.isNotEmpty())Text("One pilot active. Stop it under Telegram sources before choosing another.")
    for(item in rows){
        val id=item.getString("id")
        if(!all && id in hidden)continue
        key(id){
            val known=item.getBoolean("reviewed")
            val name=item.getString("name")
            val observed=item.getJSONArray("observed").strings()
            val targets=item.getJSONArray("targets").strings()
            val gaps=item.getJSONArray("gaps").strings()
            val hits=item.getInt("hits")
            val handle=item.optString("handle")
            val options=(gaps+observed+targets+eligible.sortedBy{titles[it]}).distinct().filter{it in eligible}
            val suggestion=(gaps+observed+targets).firstOrNull{it in options}.orEmpty()
            var pkg by remember(options,suggestion){mutableStateOf(suggestion)}
            var pick by remember {mutableStateOf(false)}
            var confirm by remember {mutableStateOf(false)}
            Surface(shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.surfaceContainer){
                Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Text(name,style=MaterialTheme.typography.titleMedium)
                    Text((if(handle.isNotBlank())"@$handle · " else "")+"ID $id",style=small)
                    Text(if(hits>0)"$hits forwarded posts · ${item.getInt("files")} with APKs"
                         else "Private lead · no forwarded APK evidence yet",style=small)
                    if(item.optLong("last")>0)Text("Latest reference · "+java.text.DateFormat.getDateInstance().format(java.util.Date(item.getLong("last")*1000)),style=small)
                    if(observed.isNotEmpty())Text("Observed · "+observed.joinToString{titles[it]?:it},style=small)
                    if(gaps.isNotEmpty())Text("Missing cached files · "+gaps.joinToString{titles[it]?:it},style=small)
                    else if(targets.isNotEmpty())Text("Suggested checks · "+targets.joinToString{titles[it]?:it},style=small)
                    if(!known)Text("Publisher reference only · requires host review",style=small)
                    if(active==id)Text("Active pilot",color=MaterialTheme.colorScheme.primary)
                    if(known && active.isBlank() && options.isEmpty())Text("Track an app with Telegram search names to review a pilot.",style=small)
                    if(known && active.isBlank() && id !in hidden && options.isNotEmpty()){
                        Box{
                            OutlinedButton(onClick={pick=true}){Text(if(pkg.isBlank())"Choose a tracked app" else "App · "+titles[pkg]+" ▾")}
                            DropdownMenu(expanded=pick,onDismissRequest={pick=false}){
                                options.forEach{p->DropdownMenuItem(text={Text(titles[p]?:p)},onClick={pkg=p;pick=false})}
                            }
                        }
                    }
                    Row{
                        if(known && active.isBlank() && id !in hidden && options.isNotEmpty())
                            Button(enabled=ready && pkg.isNotEmpty(),onClick={confirm=true}){Text("Review pilot")}
                        if(active!=id)TextButton(onClick={update(if(id in hidden)hidden-id else hidden+id)}){
                            Text(if(id in hidden)"Restore" else "Dismiss")
                        }
                    }
                }
            }
            if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Approve one source?")},
                text={Text("Allow $name ($id) only for ${titles[pkg]} ($pkg) on this service. The next permitted check uses the existing account and budget. No join or installation. Stop under Telegram sources.")},
                confirmButton={TextButton(enabled=ready,onClick={
                    confirm=false
                    submit("pilot2 "+live.getString("revision")+" $id $pkg")
                }){Text("Approve pilot")}},
                dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
        }
    }
}

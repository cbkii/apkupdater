package com.apkupdater.tracked

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.apkupdater.data.ui.AppInstalled

typealias Tags=Map<String,Set<String>>
data class Facets(val picks:Tags=emptyMap(),val group:String=""){
    fun accepts(values:Tags)=picks.all{(key,wanted)->wanted.isEmpty() || values[key].orEmpty().any{it in wanted}}
    fun toggle(key:String,value:String):Facets{
        val old=picks[key].orEmpty()
        val next=if(value in old)old-value else old+value
        return copy(picks=if(next.isEmpty())picks-key else picks+(key to next))
    }
}
data class Preset(val name:String,val facets:Facets,val query:String)
fun appTags(a:AppInstalled,offers:List<Offer>,store:Tracked,updates:Set<String>):Tags{
    val p=a.packageName
    val config=Policies.configured(p)
    val rules=Policies.book.rules(p)
    val grouped=Policies.book.groups.filterValues{p in it.packages}.keys
    val exact=offers.firstOrNull{it.issue=="Installed file"}
    val paused=store.pinned(p) || rules.any{it.mode=="paused"}
    val preferred=rules.lastOrNull{it.order.isNotEmpty() || it.favourite.isNotEmpty()}
    val owned=store.history(p).firstOrNull()?.substringAfter(" ","")?.substringBefore(" ").orEmpty()
    val origin=a.installedFrom.ifBlank{a.installer}.ifBlank{"Unknown"}
    val local=owned.isNotEmpty() && store.app.getSharedPreferences("tracked",0).getString("via:$owned","")=="Local file"
    val distribution=when{
        exact?.facts?.markers.orEmpty().any{it.contains("revanced",true)}->"Modified"
        exact?.provider=="Mod asset"->"Modified"
        exact?.provider=="Project"->"Developer"
        exact?.provider=="Direct asset" && exact.label.contains("fork",true)->"Custom fork"
        a.installedFrom in stores || a.installer in setOf("com.android.vending","org.fdroid.fdroid","com.amazon.venezia")->"Store"
        else->"Unknown"
    }
    return linkedMapOf(
        "Tracking" to buildSet{add(if(Policies.ignored(p))"Ignored" else "Tracked");if(paused)add("Paused")},
        "Update behaviour" to setOf(if(Policies.ignored(p))"Ignored" else Policies.book.behaviourFor(p)),
        "Update health" to (health(offers,store.cacheTime(),store::skipped)+Upstreams.health(p)),
        "App type" to buildSet{add(if(a.system)"System" else "User");if(a.updatedSystem)add("Updated system");if(a.disabled)add("Disabled")},
        "Distribution" to setOf(distribution),
        "Update status" to buildSet{
            if(p in updates || Policies.baseline(p)?.let{base->base.code==a.versionCode && base.name==a.version && !paused && !Policies.ignored(p) && Policies.book.behaviourFor(p)!="Monitor" &&
                upgrades(offers.filter{Policies.rank(it)!=Int.MAX_VALUE},base,rules).any{!store.skipped(it)}}==true)add("Update available")
            if(Policies.baseline(p)?.let { b->offers.any{classify(it,b,rules)==ResultKind.Rebuild} }==true)add("Changed rebuild")
            if(offers.any{it.verification.contains("review")})add("Review required")
            if(offers.any{it.issue.isNotEmpty() && it.issue!="Installed file" && it.stage!="empty"})add("Failed check")
            if(isEmpty())add(when{exact!=null->"Current";offers.isNotEmpty()->"No verified update";else->"No check recorded"})
        },
        "Source policy" to buildSet{
            add(if(Policies.book.sources(p,p in Policies.managed).size<providers.size)"Restricted" else "Unrestricted")
            if("Play" !in config)add("No Play")
            if(p in Policies.book.apps)add("Custom override")
            if(preferred!=null)add("Preferred source")
            if(p in Policies.managed && offers.none{it.stage!="empty"})add("Unmatched")
            addAll(rules.map{it.mode}.filter{it!="inherit"})
        },
        "On-device access" to Signal.values().filter { it.name in deviceSignals && it.name in Evidence.forApp(p) }
            .map { it.reason }.toSet().ifEmpty { setOf("No scan match") },
        "Smart groups" to Policies.book.memberships(p).keys.ifEmpty{setOf("Unclassified")},
        "Groups" to grouped.ifEmpty{setOf("Ungrouped")},
        "Configured sources" to (config+if(config.any{it in feeds})listOf("server") else emptyList()).toSet(),
        "Available sources" to offers.filter{it.stage!="empty"}.map{it.provider}.toSet(),
        "Installation origin" to (setOf(origin)+if(local)setOf("Local file") else emptySet()),
        "Installer" to setOf(a.installer.ifBlank{"Unknown"})
    )
}
fun tagName(s:String)=if(s=="server")Policies.serverName else displayName(s)
@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable fun FacetSheet(index:Map<String,Tags>,count:Int,current:Facets,query:String,
    apply:(Facets,String)->Unit,close:()->Unit){
    val prefs=LocalContext.current.getSharedPreferences("filters",0)
    val gson=PolicyCodec.gson
    var presets by remember{mutableStateOf(runCatching{gson.fromJson(prefs.getString("saved","[]"),Array<Preset>::class.java).toList()}.getOrDefault(emptyList()))}
    fun store(next:List<Preset>){presets=next;prefs.edit().putString("saved",gson.toJson(next)).apply()}
    var name by remember{mutableStateOf("")}
    val groups=index.values.firstOrNull()?.keys.orEmpty()
    val data=remember(index){groups.associateWith{g->index.values.flatMap{it[g].orEmpty()}.distinct().sortedBy{tagName(it)}}}
    ModalBottomSheet(onDismissRequest=close,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().padding(horizontal=18.dp).imePadding()){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("$count matching",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                TextButton(onClick={apply(Facets(),"")}){Text("Reset")}
                Button(onClick=close){Text("Show")}
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom=24.dp)){
                Text("Any within a section · All across sections",style=MaterialTheme.typography.bodySmall)
                Section("Group by · "+current.group.ifBlank{"None"}){
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        (listOf("")+groups).forEach{key->
                            FilterChip(current.group==key,{apply(current.copy(group=key),query)},{Text(key.ifBlank{"None"})})
                        }
                    }
                }
                for(key in groups){
                    val picked=current.picks[key].orEmpty()
                    Section(key+if(picked.isEmpty())"" else " · "+picked.joinToString{tagName(it)}){
                        if(key=="On-device access")LocalScanPanel()
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            (data[key].orEmpty()+picked).distinct().forEach{v->
                                FilterChip(v in picked,{apply(current.toggle(key,v),query)},{Text(tagName(v))})
                            }
                        }
                    }
                }
                Section("Saved filters · ${presets.size}"){
                    presets.forEach{preset->
                        Row{
                            TextButton(modifier=Modifier.weight(1f),onClick={apply(preset.facets,preset.query)}){Text(preset.name)}
                            TextButton(onClick={store(presets-preset)}){Text("Remove")}
                        }
                    }
                    OutlinedTextField(name,{name=it.take(36)},label={Text("Preset name")},singleLine=true)
                    TextButton(enabled=name.isNotBlank(),onClick={store(presets.filter{it.name!=name}+Preset(name,current,query));name=""}){Text("Save current filters")}
                }
            }
        }
    }
}

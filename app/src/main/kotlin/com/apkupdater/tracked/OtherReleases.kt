package com.apkupdater.tracked

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun otherReason(o:Offer, base:InstalledEdition, kind:ResultKind):String? = when {
    kind==ResultKind.Installed || kind==ResultKind.Upgrade || o.issue=="Installed file" -> null
    kind==ResultKind.Downgrade -> if(o.code<base.code)"Older Android build" else "Older version"
    kind==ResultKind.Rebuild -> "Same version or build · review changes"
    o.code<=0 && o.issue.contains("Browser queued") -> "Download pending · refresh this app"
    o.code<=0 -> o.issue.ifBlank{"Unverified listing"}.take(100)
    o.cert.isNotBlank() && base.signer.isNotBlank() && o.cert!=base.signer -> "Different signer · Android may refuse"
    o.cert==PUBLIC_TEST -> "Public signing key"
    base.variant.isNotEmpty() && o.variantId!=base.variant -> "Different edition"
    base.variant.isEmpty() && o.provider!="Project" -> "Installed edition unconfirmed"
    else -> "Check version, compatibility or matching rules"
}

internal fun otherReleases(rows:List<Offer>,base:InstalledEdition,rules:List<Rule>):List<Pair<Offer,String>> {
    val eligible=upgrades(rows,base,rules)
    return rows.mapNotNull { o->
        val result=classify(o,base,rules)
        val reason=if(result==ResultKind.Upgrade && o !in eligible)"Conflicting builds"
            else otherReason(o,base,result)
        reason?.let{o to it}
    }.sortedBy{(o,_)->when{
        o.code>base.code && progression(base.name,o.version)==1 -> 0
        o.code<=0 -> 1
        else -> 2
    }}
}

private data class ManualApp(val pkg:String,val title:String,val from:String,val offer:Offer,val reason:String)
private data class Results(val apps:List<ManualApp>,val issues:List<String>)

// Outside the update feed and installer queues. Uses the last permitted snapshot only.
@Composable fun OtherReleases(checking:Boolean) {
    val context=LocalContext.current
    val store=remember(context){Tracked(context)}
    val tick by Policies.epoch.collectAsStateWithLifecycle()
    var open by remember {mutableStateOf(false)}
    var selected by remember {mutableStateOf("")}
    val results by produceState(Results(emptyList(),emptyList()),tick,checking,selected){
        if(checking || selected.isNotEmpty())return@produceState
        value=withContext(Dispatchers.IO){
            val snap=if(store.enabled)store.cache() else null
            val rows=snap?.items.orEmpty().groupBy{it.pkg}.mapNotNull{(pkg,offers)->
                if(!Policies.active(pkg) || pkg !in Policies.following || Policies.book.behaviourFor(pkg)=="Monitor")return@mapNotNull null
                val app=store.installed(pkg)?:return@mapNotNull null
                val base=Policies.baseline(pkg)?.takeIf{it.at==app.lastUpdateTime}?:return@mapNotNull null
                val permitted=store.ranked(offers).filterNot(store::skipped)
                val (o,why)=otherReleases(permitted,base,Policies.book.rules(pkg)).firstOrNull()?:return@mapNotNull null
                val title=runCatching{app.applicationInfo?.loadLabel(context.packageManager)?.toString()}.getOrNull()?:pkg
                ManualApp(pkg,title,base.name,o,why)
            }.sortedWith(compareBy({it.offer.code==0L},{it.reason.startsWith("Older")},{it.title.lowercase()}))
            Results(rows,snap?.problems.orEmpty().distinct())
        }
    }
    if(results.apps.isEmpty() && results.issues.isEmpty() && !open)return
    val label=if(results.apps.isEmpty())"Check source issues" else "Compare other releases · ${results.apps.size} apps"
    TextButton(onClick={open=true},modifier=Modifier.fillMaxWidth()){Text(label)}
    if(open){
        if(selected.isNotEmpty())SourceSheet(selected){selected=""}
        else Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.fillMaxSize()){
                Column(Modifier.safeDrawingPadding().padding(horizontal=16.dp)){
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Text("Other releases",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
                        TextButton(onClick={open=false}){Text("Done")}
                    }
                    Text("Manual review only · excluded from Update All",style=MaterialTheme.typography.bodyMedium)
                    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(vertical=10.dp)){
                        items(results.apps,key={it.pkg}){item->
                            OutlinedCard(onClick={selected=item.pkg},modifier=Modifier.fillMaxWidth()){
                                Column(Modifier.padding(12.dp)){
                                    Text(item.title,style=MaterialTheme.typography.titleMedium)
                                    val v=item.offer.version
                                    Text((if(v.isBlank())"Installed ${item.from}" else "${item.from} → $v")+" · "+item.offer.sourceTitle,
                                        style=MaterialTheme.typography.bodyMedium)
                                    Text(item.reason,color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        items(results.issues){Text(Channels.notice(it),style=MaterialTheme.typography.bodySmall)}
                    }
                }
            }
        }
    }
}

package com.apkupdater.tracked

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

private fun SmartRule.correct(pkg:String,pick:String)=copy(
    include=if(pick=="Include")include+pkg else include-pkg,
    exclude=if(pick=="Exclude")exclude+pkg else exclude-pkg)

@Composable internal fun AppGroups(pkg:String,book:Book,change:(Book)->Unit){
    val matches=book.memberships(pkg)
    val facts=Evidence.forApp(pkg)
    Section("Smart groups · "+matches.keys.firstOrNull().orEmpty().ifEmpty{"Unclassified"}+
        if(matches.size>1)" +${matches.size-1}" else ""){
        Text("Corrections stay with this app. Automatic follows the evidence.",style=MaterialTheme.typography.bodySmall)
        var others by remember(pkg){ mutableStateOf(false) }
        for((name,rule) in book.smart.entries.sortedBy{it.key !in matches}){
            if(!others && name !in matches && pkg !in rule.exclude && pkg !in rule.include)continue
            key(name){
                val state=when(pkg){in rule.include->"Include";in rule.exclude->"Exclude";else->"Automatic"}
                Choices(listOf("Automatic","Include","Exclude"),state,name){pick->
                    change(book.copy(smart=book.smart+(name to rule.correct(pkg,pick))))
                }
                if(!rule.enabled)Text("Group off")
                else if(name in matches || state!="Automatic")Text(rule.explain(pkg,facts),style=MaterialTheme.typography.bodySmall)
            }
        }
        TextButton(onClick={others=!others}) { Text(if(others)"Show matches only" else "Change other groups") }
    }
}

@Composable internal fun SmartEditor(book:Book,installed:Map<String,String>,save:(Book)->Unit){
    var selected by remember{mutableStateOf<String?>(null)}
    var title by remember{mutableStateOf("")}
    var rule by remember{mutableStateOf(SmartRule())}
    var deleting by remember{mutableStateOf(false)}
    var query by remember{mutableStateOf("")}
    fun open(name:String){
        title=name;selected=name;rule=book.smart[name]?:SmartRule();deleting=false;query=""
    }
    fun build(remove:Boolean=false):Book{
        val groups=linkedMapOf<String,SmartRule>()
        for((k,v) in book.smart)if(k!=selected)groups[k]=v else if(!remove)groups[title.trim()]=rule
        if(selected=="")groups[title.trim()]=rule
        return book.copy(smart=groups)
    }
    val current=selected
    if(current==null){
        Section("On-device access"){ LocalScanPanel() }
        Text("Apps can belong to several groups. The first matching order leads. Explicit priorities win and disabled sources stay off.")
        if(Channels.expand(book.order)!=feeds)Text("Your custom global order takes priority over group suggestions.",color=MaterialTheme.colorScheme.primary)
        OutlinedTextField(query,{query=it},label={Text("Find group")},singleLine=true)
        book.smart.filterKeys{it.contains(query,true)}.forEach { (name,group)->
            val count=installed.keys.count{group.matches(it,Evidence.forApp(it))}
            Row(verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={open(name)},modifier=Modifier.weight(1f)){
                    Text(name+" · "+if(group.enabled)count else "Off")
                }
                if(book.smart.keys.first()!=name)TextButton(onClick={
                    save(book.copy(smart=linkedMapOf(name to group)+(book.smart-name)))
                }){Text("Move first")}
            }
        }
        TextButton(onClick={open("")}){Text("New smart group")}
        return
    }
    Row(verticalAlignment=Alignment.CenterVertically){
        NavigateUp{selected=null}
        Text("Edit smart group",style=MaterialTheme.typography.titleMedium)
        Spacer(Modifier.weight(1f))
        Switch(rule.enabled,{rule=rule.copy(enabled=it)},modifier=Modifier.semantics{contentDescription="Enable group"})
    }
    OutlinedTextField(title,{title=it.take(64)},label={Text("Group name")},singleLine=true)
    val next=build()
    val matches=installed.keys.filter{rule.matches(it,Evidence.forApp(it))}
    val affected=remember(next,book,installed){installed.keys.count{
        book.sources(it,it in Policies.managed)!=next.sources(it,it in Policies.managed)
    }}
    Text("${matches.size} matching · $affected source lists change")
    Row {
        Button(enabled=next!=book && title.isNotBlank() && title.trim()!="Unclassified" &&
                (title.trim()==current || title.trim() !in book.smart),onClick={save(next)}){Text("Save")}
        if(current.isNotBlank()) TextButton(onClick={if(deleting)save(build(true)) else deleting=true}){
            Text(if(deleting)"Confirm removal" else "Delete")
        }
    }
    Section("Match any · ${rule.signals.size} signals"){
        for(signal in Signal.values()){
            val on=signal.name in rule.signals
            Row(verticalAlignment=Alignment.CenterVertically){
                Checkbox(on,{rule=rule.copy(signals=if(it)rule.signals+signal.name else rule.signals-signal.name)})
                Text(signal.reason)
            }
        }
    }
    Section("Members & corrections"){
        OutlinedTextField(query,{query=it},label={Text("Search all installed apps")},singleLine=true)
        val list=if(query.isBlank())matches else installed.keys.filter{it.contains(query,true)||installed[it].orEmpty().contains(query,true)}
        if(list.size>25)Text("First 25 of ${list.size} · refine search")
        list.take(25).forEach{pkg->key(pkg){
            val state=when(pkg){in rule.include->"Include";in rule.exclude->"Exclude";else->"Automatic"}
            Choices(listOf("Automatic","Include","Exclude"),state,installed[pkg]?:pkg){rule=rule.correct(pkg,it)}
            Text(pkg,style=MaterialTheme.typography.bodySmall)
        }}
    }
    Section("Source defaults"){
        val order=(Channels.expand(rule.order)+providers).distinct().filter{it in providers}
        val off=Channels.expand(rule.off).toSet()
        Text("Applies within allowed sources. Never activates a provider or tracks an app.")
        TextButton(onClick={rule=rule.copy(order=emptyList(),off=emptySet())}){Text("Use inherited sources")}
        PriorityList(order-off,order,{""},move={s,by->rule=rule.copy(order=orderMove(order,s,by))},
            toggle={s,on->rule=rule.copy(off=if(on)off-s else off+s)})
    }
}

@Composable internal fun LocalScanPanel(){
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val current by LocalScan.snapshot.collectAsState()
    val busy by LocalScan.busy.collectAsState()
    val message by LocalScan.message.collectAsState()
    val picker=androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ){ uri-> if(uri!=null)scope.launch{LocalScan.update(context,source=uri)} }
    val small=MaterialTheme.typography.bodySmall
    if(current==null)Text("On Magisk 31, add APKUpdater in Superuser → + before scanning. This scan stays on your device.",style=small)
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    current?.let { scan->
        val date=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT)
        Text((if(scan.imported)"Imported · " else "Root scan completed · ")+date.format(java.util.Date(scan.time)),style=MaterialTheme.typography.labelLarge)
        Text(listOf("M" to "Magisk", "V" to "Vector / LSPosed", "G" to "Superuser").joinToString("\n"){ (id,title)->
            val total=when(id){"M"->scan.modules.size;"V"->scan.vector;else->scan.grants}
            val count=scan.matches.count{(pkg,_)->Evidence.forApp(pkg).any{it in deviceSignals && it.startsWith(id)}}
            if(id !in scan.available)"$title unavailable" else "$title · $total records · "+if(count==1)"1 app" else "$count apps"
        },style=small)
        Text("${scan.matches.size} app matches at scan time",color=MaterialTheme.colorScheme.primary)
        Text("Enabled means configured. Refresh after changing modules or grants. Shared UIDs are excluded.",style=small)
        if(scan.modules.isNotEmpty())Section("Installed Magisk modules"){
            for((id,state) in scan.modules.toSortedMap())Text("$id · $state",style=small)
        }
    }
    if(message.isNotBlank())Text(message,style=small,color=MaterialTheme.colorScheme.error)
    Row(verticalAlignment=Alignment.CenterVertically){
        Button(enabled=!busy,onClick={scope.launch{LocalScan.update(context)}}){
            Text(if(busy)"Scanning…" else if(current==null)"Scan with root" else "Refresh scan")
        }
        if(current!=null)TextButton(enabled=!busy,onClick={scope.launch{LocalScan.update(context,true)}}){Text("Clear scan")}
    }
    TextButton(enabled=!busy,onClick={picker.launch(arrayOf("text/plain","application/octet-stream"))}){
        Text("Import device scan")
    }
    Text("Choose a trusted local scan from Termux if APKUpdater has no root access.",style=small)
}

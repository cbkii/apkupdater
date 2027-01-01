package com.apkupdater.tracked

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun Choices(options:List<String>, value:String, label:String, change:(String)->Unit) {
    var open by remember {mutableStateOf(false)}
    Box {
        OutlinedButton(onClick={open=true}) {Text("$label · $value")}
        DropdownMenu(expanded=open,onDismissRequest={open=false}) {
            options.forEach { s -> DropdownMenuItem(text={ Text(s) },onClick={open=false;change(s)}) }
        }
    }
}

@Composable private fun OrderEditor(initial:List<String>,changed:(List<String>)->Unit) {
    val list=(initial+providers).distinct()
    Text("Priority · tap to move first. Store choices apply to Update all. Restrictions always win.")
    list.forEachIndexed { i,v -> TextButton(onClick={changed(listOf(v)+(initial-v))},contentPadding=PaddingValues(2.dp)) { Text("${i+1}  $v ↑") } }
    TextButton(onClick={changed(emptyList())}) {Text("Use inherited order")}
}

@Composable fun PolicyEditor(selected:String, apps:List<Pair<String,String>>,done:(String)->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var book by remember {mutableStateOf(Policies.book)}
    var group by remember {mutableStateOf("")}
    var title by remember {mutableStateOf("")}
    var members by remember {mutableStateOf(setOf(selected).filter { it.isNotBlank() }.toSet())}
    var rule by remember {mutableStateOf(book.apps[selected] ?: Rule())}
    var query by remember {mutableStateOf(selected)}
    var page by remember {mutableIntStateOf(0)}
    var edit by remember {mutableStateOf(if(selected.isEmpty()) "" else "apps")}
    var feedback by remember {mutableStateOf("")}
    var incoming by remember {mutableStateOf<Book?>(null)}
    var include by remember {mutableStateOf(emptySet<String>())}
    var strategy by remember {mutableStateOf("Merge · keep existing")}
    var confirm by remember {mutableStateOf("")}
    val installed=remember(apps){apps.toMap()}
    val save:(Book)->Unit={next ->
        runCatching {check(book==Policies.book);Policies.save(next)}
            .onSuccess { done("Policies saved on device. Tap Check to sync.") }
            .onFailure {feedback="Invalid policy or concurrent change. Reopen policies."}
    }
    val load=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri:Uri? ->
        if(uri!=null) scope.launch {
            runCatching {withContext(Dispatchers.IO){
                val text=requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use {
                    val buf=CharArray(1048577)
                    var n=0
                    while(n<buf.size){val count=it.read(buf,n,buf.size-n);if(count<0)break;n+=count}
                    require(n in 1..1048576);String(buf,0,n)
                }
                PolicyCodec.read(text)
            }}.onSuccess { incoming=it;include=it.groups.keys;feedback="" }
                .onFailure {feedback="Invalid policy file. Choose a v2 JSON or HMA export under 1 MiB."}
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri!=null)scope.launch {
            feedback=runCatching {withContext(Dispatchers.IO){
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use {it.write(PolicyCodec.gson.toJson(book))}
            };"Exported policies. Keep this file private."}.getOrElse {"Export failed"}
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("Source policies",style=MaterialTheme.typography.headlineSmall)
        Text("All group restrictions apply together. A preference cannot override an exclusion.")
        Text(feedback,color=MaterialTheme.colorScheme.primary)
        val imported=incoming
        if(imported!=null){
            Text("Import preview · ${imported.apps.size} overrides")
            imported.groups.forEach { (key,g) ->
                TextButton(onClick={include=if(key in include)include-key else include+key}) {
                    Text((if(key in include)"✓ " else "○ ")+key+" · ${g.packages.size} apps, ${g.packages.count {it !in installed}} absent · ${g.rule.mode}")
                }
            }
            val selected=imported.copy(groups=imported.groups.filterKeys {it in include})
            Choices(listOf("Merge · keep existing","Merge · use incoming","Replace all"),strategy,"Conflicts"){strategy=it}
            val after=if(strategy=="Replace all")selected else book.merge(selected,strategy=="Merge · use incoming")
            Text("${include.intersect(book.groups.keys).size} group conflicts, ${book.apps.keys.intersect(selected.apps.keys).size} app conflicts. Result · ${after.groups.size} groups, ${after.apps.size} overrides.")
            Text("HMA templates import membership only. Absent apps stay dormant. Replace removes omitted policies.")
            Button(onClick={save(after)}) {Text("Apply preview")}
            TextButton(onClick={incoming=null}){Text("Cancel")}
        } else if(edit.isEmpty()){
            Row {
                TextButton(onClick={load.launch(arrayOf("*/*"))}){Text("Import")}
                TextButton(onClick={export.launch("Source-policies-v2.json")}){Text("Export")}
                TextButton(onClick={confirm="undo"}){Text("Undo")}
            }
            if(confirm=="undo"){
                val old=Policies.previous()
                if(old!=null)Button(onClick={save(old)}){Text("Restore previous ${old.groups.size} groups and ${old.apps.size} overrides")}
                else Text("No prior edit")
            }
            TextButton(onClick={edit="global";rule=Rule(order=book.order)}){Text("Global source priority")}
            TextButton(onClick={edit="group"}){Text("+ Create group")}
            TextButton(onClick={edit="apps"}){Text("Select apps · bulk override")}
            book.groups.forEach { (n,g) ->
                TextButton(onClick={edit="group";group=n;title=n;members=g.packages;rule=g.rule}){
                    Text("$n · ${g.packages.size} · ${g.rule.mode}")
                }
            }
            Text("Overrides · ${book.apps.size}")
            book.apps.forEach { (pkg,r)->
                TextButton(onClick={edit="apps";members=setOf(pkg);rule=r}){Text("${installed[pkg] ?: pkg} · ${r.mode}")}
            }
        } else {
            if(edit=="global"){
                OrderEditor(rule.order){rule=rule.copy(order=it)}
                Button(onClick={save(book.copy(order=rule.order))}){Text("Save priority")}
            } else {
                if(edit=="group") OutlinedTextField(title,{title=it},label={Text("Group name")},singleLine=true)
                Choices(modes,rule.mode,"Eligibility"){rule=rule.copy(mode=it)}
                Text("Developer uses configured project and direct links. Modified uses mod feeds and your direct links. Selected starts with no sources.")
                if(rule.mode=="selected")providers.forEach {s->
                    TextButton(onClick={rule=rule.copy(allow=if(s in rule.allow)rule.allow-s else rule.allow+s)}){Text((if(s in rule.allow)"✓ " else "○ ")+s)}
                }
                Choices(listOf("Keep exclusions","Exclude Play","Clear exclusions"),if("Play" in rule.deny)"Exclude Play" else "Keep exclusions","Restrictions"){
                    rule=when(it){"Exclude Play"->rule.copy(deny=rule.deny+"Play");"Clear exclusions"->rule.copy(deny=emptySet());else->rule}
                }
                var priority by remember {mutableStateOf(false)}
                TextButton(onClick={priority=!priority}){Text("Priority · "+rule.order.joinToString(" → ").ifEmpty {"inherited"})}
                if(priority)OrderEditor(rule.order){rule=rule.copy(order=it)}
                if(rule.favourite.isNotEmpty() || rule.exclusive.isNotEmpty() || rule.ignore.isNotEmpty()){
                    fun label(value:String)=value.split("|").filter(String::isNotEmpty).joinToString(" · ")
                    if(rule.favourite.isNotEmpty())Text("Preferred · "+label(rule.favourite))
                    if(rule.exclusive.isNotEmpty())Text("Only · "+label(rule.exclusive))
                    if(rule.ignore.isNotEmpty())Text("${rule.ignore.size} ignored")
                    TextButton(onClick={rule=rule.copy(favourite="",exclusive="",ignore=emptySet())}){Text("Clear match decisions")}
                }
                OutlinedTextField(query,{query=it;page=0},label={Text("Search installed or enter package")},singleLine=true)
                val hits=remember(query,apps,book){
                    (apps.map {it.first}+book.groups.values.flatMap { it.packages }+book.apps.keys+
                        listOf(query.trim()).filter(::validPackage)).distinct().filter {it!="com.android.shell" &&
                        (it.contains(query.trim(),true)||installed[it].orEmpty().contains(query.trim(),true))}
                }
                Row {
                    TextButton(onClick={members=members+hits}){Text("Select ${hits.size}")}
                    TextButton(onClick={members=emptySet()}){Text("Clear")}
                    TextButton(enabled=page>0,onClick={page--}){Text("Prev")}
                    TextButton(enabled=page*8+8<hits.size,onClick={page++}){Text("Next")}
                }
                hits.drop(page*8).take(8).forEach {p->
                    TextButton(onClick={members=if(p in members)members-p else members+p}) {
                        Text((if(p in members)"✓ " else "○ ")+(installed[p]?:"Absent")+" · $p\n"+Policies.sources(p).joinToString().ifBlank {"Paused"})
                    }
                }
                if(edit=="apps"){
                    Button(enabled=members.isNotEmpty(),onClick={save(book.copy(apps=book.apps+members.associateWith{rule}))}){Text(if(members.size==1)"Apply to this app" else "Apply to ${members.size} apps")}
                    TextButton(onClick={save(book.copy(apps=book.apps-members))}){Text("Remove selected overrides")}
                }else {
                    val valid=title.isNotBlank() && (title==group || title !in book.groups)
                    Button(enabled=valid,onClick={save(book.copy(groups=(book.groups-group)+(title to Group(members,rule))))}){Text("Save group · ${members.size} apps")}
                    if(group.isNotEmpty()){
                        TextButton(onClick={group="";title+=" copy"}){Text("Duplicate")}
                        TextButton(onClick={if(confirm=="delete")save(book.copy(groups=book.groups-group)) else confirm="delete"}){Text(if(confirm=="delete")"Confirm delete" else "Delete group")}
                    }
                }
            }
        }
        TextButton(onClick={done("No changes saved")}){Text("Cancel")}
        Spacer(Modifier.height(40.dp))
    }
}

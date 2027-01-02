package com.apkupdater.tracked

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.apkupdater.data.ui.*

import kotlin.math.abs

fun displayName(s:String)=when(s){
    "Play"->"Google Play"
    "Project"->"Developer project"
    "Direct asset"->"GitHub APK links"
    "Mod asset"->"GitHub mod builds"
    "Telegram"->"Telegram"
    "Other Telegram"->"Other Telegram"
    "ApkMirror"->"APKMirror"
    "ApkPure"->"APKPure"
    else->Channels.names[s]?.display ?: s
}

private val logos=listOf(ApkMirrorSource,GitHubSource,FdroidSource,IzzySource,AptoideSource,
    ApkPureSource,GitLabSource,PlaySource,RuStoreSource,AppGallerySource).associateBy{it.name}

@Composable private fun Logo(source:String){
    val id=logos[source]?.resourceId
    if(id!=null) Icon(painterResource(id),null,Modifier.size(22.dp),tint=MaterialTheme.colorScheme.primary)
    else Icon(when(Channels.names[source]?.family ?: source){
        "Telegram","Other Telegram"->Icons.AutoMirrored.Filled.Send
        "Direct asset"->Icons.Default.Link
        "Project"->Icons.Default.Code
        "Mod asset"->Icons.Default.Build
        else->Icons.Default.Language
    },null,Modifier.size(22.dp),tint=MaterialTheme.colorScheme.primary)
}

@Composable internal fun PriorityList(
    active:List<String>,order:List<String>,reason:(String)->String, partial:(String)->String={""},
    move:(String,Int)->Unit,toggle:(String,Boolean)->Unit
){
    val latest by rememberUpdatedState(move)

    if(active.isEmpty())Text("No eligible source. Checks are off.",color=MaterialTheme.colorScheme.error)
    order.forEachIndexed {i,name->
        val on=name in active
        val rank=active.indexOf(name)
        val block=reason(name)
        val title=displayName(name)

        key(name){
            var dragging by remember {mutableStateOf(false)}
            Surface(color=when{
                dragging->MaterialTheme.colorScheme.primaryContainer
                on->MaterialTheme.colorScheme.surfaceContainer
                else->MaterialTheme.colorScheme.surfaceContainerLow
            },shape=MaterialTheme.shapes.medium,modifier=Modifier.fillMaxWidth()){
                Row(Modifier.heightIn(min=64.dp).padding(end=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(36.dp,64.dp).semantics {contentDescription="Drag $title"}
                        .pointerInput(name) {
                            var dy=0f
                            detectVerticalDragGestures(
                                onDragStart={dy=0f;dragging=true},
                                onDragEnd={dragging=false},onDragCancel={dragging=false}
                            ){change,delta->
                                change.consume()
                                dy+=delta
                                val step=68.dp.toPx()
                                if(abs(dy)>step*.66f){
                                    val by=if(dy>0)1 else -1
                                    latest(name,by)
                                    dy-=step*by
                                }
                            }
                        },contentAlignment=Alignment.Center){Icon(Icons.Default.DragHandle,null)}

                    Logo(name)
                    Column(Modifier.weight(1f).padding(horizontal=8.dp,vertical=6.dp)){
                        Text(if(on)"${rank+1}. $title" else title,style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                        val hint=partial(name).ifBlank {block.ifBlank {when{
                            !on->"Off"
                            rank==0->"First choice"
                            else->"Fallback $rank"
                        }}}
                        Text(hint,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(enabled=i>0,onClick={move(name,-1)},modifier=Modifier.width(48.dp)){
                            Icon(Icons.Default.KeyboardArrowUp,"Move $title up")
                        }
                        IconButton(enabled=i<order.lastIndex,onClick={move(name,1)},modifier=Modifier.width(48.dp)){
                            Icon(Icons.Default.KeyboardArrowDown,"Move $title down")
                        }
                    Switch(on,{toggle(name,it)},modifier=Modifier.semantics { contentDescription=title })
                }
            }
        }
    }
}

@Composable fun SourceOrderDialog(targets:Set<String>,name:String,onClose:()->Unit){
    val global=targets.isEmpty()
    val original=remember {Policies.book}
    val pkg=targets.singleOrNull()
    val revision by Policies.epoch.collectAsState()
    val storesAtOpen=remember {Policies.available().intersect(stores.toSet())}
    var draft by remember {mutableStateOf(original)}
    var enabledStores by remember {mutableStateOf(storesAtOpen)}
    var error by remember {mutableStateOf("")}
    var links by remember {mutableStateOf(false)}
    val context=androidx.compose.ui.platform.LocalContext.current
    val store=remember {Tracked(context)}
    var pack by remember {mutableStateOf(false)}
    val scroll=rememberScrollState()

    var bulkPreview by remember {mutableStateOf(false)}
    var confirm by remember {mutableStateOf("")}

    val available=Policies.available()
    val order=draft.priority(targets.firstOrNull().orEmpty())
    val enabled=(enabledStores+feeds)-draft.disabled
    val allowed=remember(draft,revision,targets,enabledStores){
        if(global)listOf(order.filter {it in enabled})
        else targets.map { p->draft.sources(p,p in Policies.managed).filter {it in enabled} }
    }
    val active=remember(allowed,order){val union=allowed.flatten().toSet();order.filter{it in union}}
    val edited=draft!=original || enabledStores!=storesAtOpen
    val groups=remember(original,targets){original.groups.filterValues {g->targets.any {it in g.packages}}}
    val groupDefaults=remember(groups){
        (providers-groups.values.map {g-> Book(apps=mapOf("x" to g.rule)).sources("x").toSet()}
            .fold(providers.toSet()){a,b->a.intersect(b)}).toSet()
    }
    fun reason(s:String):String = when {
        global->""
        s !in enabled->"Off globally"
        s in groupDefaults && s !in active->"Group default · Off"
        s in groupDefaults && s in active->"App override · On"
        else->""
    }
    fun exclusive(s:String)=targets.any {p->draft.apps[p]?.let{r->listOf(r.exclusive,r.onlySource).any{it.isNotEmpty() && it.substringBefore("|")!=s}}==true}
    fun toggle(s:String,on:Boolean){
        if(global || on && s !in enabled){
            if(s in stores)enabledStores=if(on)enabledStores+s else enabledStores-s
            draft=draft.copy(disabled=if(on)draft.disabled-s else if(s in feeds)draft.disabled+s else draft.disabled)
        }
        if(!global){
            draft=draft.editSources(targets,s,on,Policies.managed)
        }
    }
    fun save(){
        if(Policies.book!=original || storesAtOpen!=Policies.available().intersect(stores.toSet())){
            error="Sources changed. Reopen before saving.";return
        }
        runCatching {
            if(enabledStores!=storesAtOpen)Policies.setStores(enabledStores)
            Policies.save(draft)
            if(pkg!=null && draft.apps[pkg]?.upstream!=original.apps[pkg]?.upstream)Upstreams.pending(pkg)
        }.onSuccess{onClose()}.onFailure{if(enabledStores!=storesAtOpen)Policies.setStores(storesAtOpen);error="Could not save these rules."}
    }
    fun back(){ if(links)links=false else onClose() }
    Dialog(onDismissRequest=::back,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=14.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    NavigateUp(action=::back)
                    Text(if(links)"Add source" else if(global)"Global sources" else if(pkg!=null)"Update preferences" else "Update sources",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)

                }
                if(bulkPreview)AlertDialog(onDismissRequest={bulkPreview=false},
                    title={Text("Apply to ${targets.size} apps?")},
                    text={Text("${targets.count{draft.apps[it]!=original.apps[it]}} overrides change. ${allowed.count{it.isEmpty()}} apps will have no enabled sources. Tracking is unchanged."+
                        if(draft.disabled!=original.disabled || enabledStores!=storesAtOpen)" Global provider switches also change." else "")},
                    confirmButton={TextButton(onClick={bulkPreview=false;save()}){Text("Apply")}},
                    dismissButton={TextButton(onClick={bulkPreview=false}){Text("Cancel")}})
                if(confirm.isNotEmpty())AlertDialog(onDismissRequest={confirm=""},
                    title={Text("Enable "+displayName(confirm)+"?")},
                    text={Text(buildString {
                        if(confirm !in enabled)append("This also enables the provider globally for other tracked apps whose rules allow it. ")
                        if(exclusive(confirm))append("This clears the conflicting source restriction for your selection. ")
                        append("Nothing changes until you save.")
                    })},
                    confirmButton={TextButton(onClick={toggle(confirm,true);confirm=""}){Text("Enable on save")}},
                    dismissButton={TextButton(onClick={confirm=""}){Text("Cancel")}})

                if(pack)PackDialog(draft,targets,{pack=false}){draft=it;pack=false}
                if(!global){
                    Text(name.ifBlank{pkg.orEmpty()},style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)

                    if(groups.isNotEmpty())Text("Group · "+groups.keys.joinToString(),style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                    val ignored=targets.count{Policies.ignored(it)}
                    if(ignored>0) Text(if(pkg!=null)"Ignored · Track in Apps to check" else "$ignored ignored · rules only",
                        color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.bodyMedium)
                    else if(pkg!=null && !Policies.active(pkg)) Text("Paused · Resume in Details")
                }
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
                if(!links)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    TextButton(enabled=edited,onClick={draft=original;enabledStores=storesAtOpen}){Text("Reset")}
                    if(!global)TextButton(enabled=targets.any{it in draft.apps},onClick={draft=draft.resetSources(targets)}){Text("Use defaults")}
                    Spacer(Modifier.weight(1f))
                    Button(onClick={if(targets.size>1)bulkPreview=true else save()},enabled=edited){Text(if(targets.size>1)"Save · ${targets.size}" else "Save")}
                }
                HorizontalDivider()
                Column(Modifier.weight(1f).verticalScroll(if(links)rememberScrollState() else scroll),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    if(pkg!=null){
                        if(links){
                            LinkedSources(store,pkg,emptyList())
                            return@Column
                        }
                    }
                    var versions by remember{mutableStateOf(false)}
                    val common=targets.map{draft.apps[it]?.release}.distinct()
                    val selected=if(global)draft.releases else common.singleOrNull()
                    ReleaseEntry(when{
                        pkg!=null -> draft.releaseFor(pkg).friendly()+if(selected==null)" · From "+draft.releaseOrigin(pkg) else ""
                        common.size>1 -> "Mixed · change selected apps"
                        else -> selected?.friendly()?:"Inherited"
                    }){versions=true}
                    if(versions)ReleaseEditor(if(global)"Global defaults" else name.ifBlank{"${targets.size} selected apps"},
                        selected,if(global)ReleaseRule() else if(pkg!=null)draft.copy(apps=draft.apps-pkg).releaseFor(pkg) else draft.releases,
                        pkg.orEmpty(),rule=pkg?.let{draft.apps[it]?:Rule()},nested=true,dismiss={versions=false}){value,mapping->
                            draft=if(global)draft.copy(releases=value?:ReleaseRule()) else draft.withSettings(targets){(mapping?:it).copy(release=value)}
                            versions=false
                    }
                    val modes = targets.map{draft.apps[it]?.behaviour ?: inherited}.distinct()
                    val installers = targets.map{draft.apps[it]?.installer ?: inherited}.distinct()
                    val modeNow=pkg?.let{draft.behaviourFor(it)}
                    if(pkg!=null){
                        Text("How to update",style=MaterialTheme.typography.titleMedium,modifier=Modifier.padding(top=10.dp))
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text("Include in Update All")
                                Text(when(modeNow){
                                    "Monitor"->"Watch only · downloads off"
                                    "Pre-download"->"Prepare downloads in advance"
                                    "Manual"->"Update this app separately"
                                    else->"Only newer versions of your edition"
                                },style=MaterialTheme.typography.bodySmall)
                            }
                            Switch(modeNow in listOf("Update All","Pre-download"),{
                                val behaviour=if(it)"Update All" else "Manual"
                                draft=draft.withSettings(targets){r->r.copy(behaviour=behaviour)}
                            },modifier=Modifier.semantics{contentDescription="Include in Update All"})
                        }
                    }
                    @Composable fun advancedOptions(){
                    Choices(if(global) behaviours else listOf(inherited)+behaviours,
                        if(global)draft.behaviour else modes.singleOrNull()?:"Mixed","Updates"){mode->
                        draft=if(global)draft.copy(behaviour=mode) else draft.withSettings(targets){it.copy(behaviour=mode)}
                    }
                    if(!global)Choices(listOf(inherited)+installerOptions,installers.singleOrNull()?:"Mixed","Installer"){via->
                        draft=draft.withSettings(targets){it.copy(installer=via)}
                    }
                    val policy=pkg?.let{draft.behaviourFor(it)} ?: modes.singleOrNull() ?: draft.behaviour
                    Text(when(policy){
                        "Monitor"->"Watch releases without downloading."
                        "Manual"->"Update individually. Excluded from Update All."
                        "Pre-download"->"Prepare on the server when caching is enabled. Included in Update All."
                        "Update All"->"Include compatible releases in Update All."
                        else->"Use inherited settings."
                    },style=MaterialTheme.typography.bodySmall)
                    if(!global)TextButton(onClick={pack=true}){Text("Source pack · "+if(pkg==null)"Import" else "Import or export")}
                    }
                    if(pkg==null)advancedOptions() else {
                        val default=context.getSharedPreferences("tracked",android.content.Context.MODE_PRIVATE).getString("installer2","Always ask")
                        Section("More options · "+(draft.installerFor(pkg)?:default)){advancedOptions()}
                        Text("Where to look",style=MaterialTheme.typography.titleMedium,modifier=Modifier.padding(top=12.dp))
                        Text("Top choice first. Drag or use the arrows to reorder.",style=MaterialTheme.typography.bodySmall)
                    }
                    PriorityList(active,order,::reason,partial={s->
                        val n=allowed.count {s in it}
                        if(n in 1 until allowed.size)"$n of ${allowed.size} enabled"
                        else if(s in active && s in feeds && s !in available)"Requires ${Policies.serverName}"
                        else if(pkg!=null && pkg !in Policies.managed && s in feeds && s in active)"Needs setup"
                        else ""
                    },move={s,delta->
                        val order=orderMove(order,s,delta)
                        draft=if(global)draft.copy(order=order)
                        else draft.copy(apps=draft.apps+targets.associateWith {p->(draft.apps[p]?:Rule()).copy(order=order,preferredSource="")})
                    },toggle={s,on->
                        when {
                            !global && on && (s !in enabled || exclusive(s))->confirm=s
                            else->toggle(s,on)
                        }
                    })
                    if(pkg!=null){
                        val count=remember(revision){store.followed().count{it.pkg==pkg}}
                        Text("${active.count{it in available}} enabled · "+if(draft.apps[pkg]?.let{it!=it.inheritSources()}==true)"App overrides" else "Inherited settings",
                            style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.primary)
                        OutlinedButton(enabled=!edited,onClick={links=!links}){
                            Text(when(count){0->"Add source";1->"Add source · 1 linked APK";else->"Add source · $count linked APKs"})
                        }
                        if(edited)Text("Save or reset before editing links.",style=MaterialTheme.typography.bodySmall)
                    }
                }

            }
        }
    }
}

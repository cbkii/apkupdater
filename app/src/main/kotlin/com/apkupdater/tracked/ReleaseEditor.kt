package com.apkupdater.tracked

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable internal fun ReleaseEntry(label:String,enabled:Boolean=true,open:()->Unit){
    OutlinedCard(onClick=open,enabled=enabled,modifier=Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp)){
            Text("Which releases?",style=MaterialTheme.typography.titleMedium)
            Hint(label)
        }
    }
}
@Composable private fun Field(title:String,value:String,limit:Int=60,change:(String)->Unit){
    OutlinedTextField(value,{change(it.take(limit))},singleLine=true,label={Text(title)},modifier=Modifier.fillMaxWidth())
}
@Composable private fun Flip(label:String,value:Boolean,change:(Boolean)->Unit){
    Row(verticalAlignment=Alignment.CenterVertically){
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
        Switch(value,change)
    }
}
@Composable internal fun ReleaseEditor(
    target:String, current:ReleaseRule?, inherited:ReleaseRule, pkg:String="", rule:Rule?=null,
    nested:Boolean=false, dismiss:()->Unit, apply:(ReleaseRule?,Rule?)->Unit
){
    var draft by remember{mutableStateOf(current?:inherited)}
    var own by remember{mutableStateOf(current!=null)}
    var resetMixed by remember{mutableStateOf(false)}
    var mapping by remember{mutableStateOf(rule)}
    var filters by remember{mutableStateOf(draft.filters.isNotEmpty())}
    var limits by remember{mutableStateOf(draft.minimum.isNotEmpty() || draft.maximum.isNotEmpty() || draft.branch.isNotBlank() || draft.days!=0 || draft.deferUntil!=0L)}
    var advanced by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf(false)}
    var project by remember{mutableStateOf(false)}
    var exemplars by remember{mutableStateOf(false)}
    val context=LocalContext.current
    val old=remember(pkg){if(pkg.isBlank())"" else Tracked(context).installed(pkg)?.versionName.orEmpty()}
    val samples=remember(pkg){
        if(pkg.isBlank())emptyList() else (Upstreams.samples(pkg)+Tracked(context).cache()?.items.orEmpty()
            .filter{it.pkg==pkg && it.stage!="empty"}.map{it.metadata()}).distinct().take(60)
    }
    val valid=remember(draft){runCatching{draft.validate()}.isSuccess}
    val changed=(if(own)draft else null)!=current || mapping!=rule || resetMixed
    fun edit(value:ReleaseRule){own=true;draft=value}
    Dialog(onDismissRequest=dismiss,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal=14.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    NavigateUp(action=dismiss)
                    Text("Which releases?",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    Button(enabled=changed && valid,onClick={apply(if(own)draft else null,mapping)}){Text(if(nested)"Apply" else "Save")}
                }
                Text(target,style=MaterialTheme.typography.titleMedium,maxLines=2)
                Hint((if(!own)"Using defaults · " else "")+draft.friendly())
                if(!valid)Text("Check the range, channel, release or filter pattern.",color=MaterialTheme.colorScheme.error)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    if(old.isNotBlank())Text("Installed · $old",color=MaterialTheme.colorScheme.primary)
                    val currentTrain=old.track()
                    val releaseOptions=linkedMapOf("Installed" to if(old.isNotEmpty() && currentTrain!="stable")"Keep my $currentTrain releases" else "Keep my current release type")
                    if(old.isBlank() || currentTrain!="stable" || draft.channel=="Stable")releaseOptions["Stable"]="Stable releases only"
                    releaseOptions["Beta"]="Beta releases"
                    releaseOptions.forEach{(channel,label)->
                        Surface(onClick={edit(draft.copy(channel=channel))},modifier=Modifier.fillMaxWidth(),
                            shape=MaterialTheme.shapes.medium,color=if(draft.channel==channel)MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer){
                            Row(Modifier.padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                                RadioButton(draft.channel==channel,null)
                                Column(Modifier.padding(start=12.dp,top=6.dp,bottom=6.dp)){
                                    Text(label,style=MaterialTheme.typography.titleSmall)
                                    val latest=remember(samples,old,draft,channel){
                                        runCatching{draft.copy(channel=channel).pick(samples,old)}.getOrNull()
                                    }
                                    Hint(when{
                                        latest!=null->"Example from saved releases · "+latest.version
                                        channel=="Installed"->"Stay on the release type you already use."
                                        channel=="Stable"->"Wait for a stable version newer than yours."
                                        else->"Preview versions may be less reliable."
                                    })
                                }
                            }
                        }
                    }
                    if(draft.channel !in releaseOptions)Hint("Custom choice · "+draft.channel)
                    Hint("Only matching upgrades can enter Update All. Other editions remain separate.")
                    if(own)TextButton(onClick={own=false;resetMixed=nested && pkg.isBlank();draft=inherited;limits=false;filters=false}){Text("Use inherited settings")}
                    HorizontalDivider()
                    TextButton(onClick={advanced=!advanced}){Text(if(advanced)"Hide advanced rules" else "More options · timing, versions and files")}
                    if(advanced){
                    Choices(trains,draft.channel,"Release type"){edit(draft.copy(channel=it))}
                    if(draft.channel=="Custom")Field("Channel keyword",draft.custom,40){edit(draft.copy(custom=it))}
                    Choices(strategies,draft.strategy,"Version"){edit(draft.copy(strategy=it))}
                    when(draft.strategy){
                        "Latest compatible"->Hint("Get the latest matching version.")
                        "Previous release"->Hint("Stay one release behind the latest.")
                        "Exact version"->Field("Version to follow",draft.pin){edit(draft.copy(pin=it))}
                        "Lag"->Choices((1..30).map{it.toString()},draft.lag.toString(),"Releases behind"){edit(draft.copy(lag=it.toInt()))}
                        "Previous minor"->Hint("Newest compatible release on the previous minor version.")
                        "Publisher latest"->Hint("Only a release marked latest by the publisher.")
                    }
                    if(draft.history())Hint("This needs enough release history from one source.")
                    TextButton(onClick={limits=!limits}){Text(if(limits)"Hide version limits" else "Branch, range and timing")}
                    if(limits){
                        Field("Branch prefix · e.g. 2.8",draft.branch){edit(draft.copy(branch=it))}
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            Box(Modifier.weight(1f)){Field("Minimum",draft.minimum){edit(draft.copy(minimum=it))}}
                            Box(Modifier.weight(1f)){Field("Maximum",draft.maximum){edit(draft.copy(maximum=it))}}
                        }
                        var days by remember(draft.days){mutableStateOf(draft.days.takeIf{it>0}?.toString()?:"")}
                        Field("Minimum age in days · 0–365",days,3){s->if(s.all{it in '0'..'9'}){days=s;edit(draft.copy(days=s.toIntOrNull()?:0))}}
                        val now=System.currentTimeMillis()/1000
                        if(draft.deferUntil>now)Hint("Deferred until "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(draft.deferUntil*1000)))
                        Choices(listOf("Off","1 day","3 days","7 days","14 days","30 days"),if(draft.deferUntil>now)"Active" else "Off","Defer"){
                            edit(draft.copy(deferUntil=it.substringBefore(' ').toLongOrNull()?.let{days->now+days*86400}?:0))
                        }
                    }
                    Choices(sorts,draft.sort,"Sort by"){edit(draft.copy(sort=it))}
                    Flip("Try compatible history when a release fails filters",draft.fallback){edit(draft.copy(fallback=it))}
                    TextButton(onClick={filters=!filters}){Text(if(filters)"Hide filters" else "Filter releases and files")}
                    if(filters){
                        draft.filters.forEachIndexed{i,f->
                            fun update(filter:ReleaseFilter)=edit(draft.copy(filters=draft.filters.toMutableList().apply{set(i,filter)}))
                            HorizontalDivider()
                            Choices(fields,f.field,if(f.exclude)"Exclude" else "Include"){update(f.copy(field=it))}
                            Field(if(f.regex)"Pattern" else "Contains",f.text,100){update(f.copy(text=it))}
                            Flip("Exclude matches",f.exclude){update(f.copy(exclude=it))}
                            Flip("Advanced · regular expression",f.regex){update(f.copy(regex=it))}
                            if(f.regex)Hint("Use anchors, character classes and one quantifier. Groups, alternation and backreferences are unavailable.")
                            TextButton(onClick={edit(draft.copy(filters=draft.filters.filterIndexed{n,_->n!=i}))}){Text("Remove filter")}
                        }
                        if(draft.filters.size<8)OutlinedButton(onClick={edit(draft.copy(filters=draft.filters+ReleaseFilter()))}){Text("Add filter")}
                    }
                    }
                    if(pkg.isNotEmpty()){
                        HorizontalDivider()
                        TextButton(onClick={preview=!preview}){Text(if(preview)"Hide examples" else "Preview matches · ${samples.size} saved examples")}
                        if(preview){
                        if(samples.isEmpty())Hint("Check this app first to see examples. No provider request is made here.")
                        else if(valid){
                            Hint("Tap a file or edition to reuse its pattern. Preview checks release rules only.")
                            val proposed=remember(draft,samples){samples.groupBy{it.group.substringBefore('|')}.values.mapNotNull{draft.pick(it,old)}}
                            for(m in samples.take(if(exemplars)60 else 5)){
                                val token=familyPattern(m.file).ifBlank{m.edition}.take(100)
                                val why=draft.reason(m,old)?:when{
                                    m.score<0->"Incompatible architecture"
                                    progression(old,m.version)!=1->"Not a proven newer version"
                                    m in proposed->"Matches · verify APK before install"
                                    else->"Not selected · history, priority or tie"
                                }
                                Surface(onClick={
                                    filters=true
                                    edit(draft.copy(filters=draft.filters+ReleaseFilter(if(m.file.isNotBlank() && familyPattern(m.file).isNotBlank())"Filename" else "Edition",token)))
                                },enabled=token.isNotBlank() && draft.filters.size<8,modifier=Modifier.fillMaxWidth()){
                                    Column(Modifier.padding(vertical=8.dp)){
                                        Text(listOf(m.version,m.file.ifBlank{m.edition}).filter{it.isNotBlank()}.joinToString(" · "),maxLines=3)
                                        Hint(why)
                                        if(validRepo(m.repo) && m.tag.isNotBlank())Link("View release","https://github.com/"+m.repo+"/releases/tag/"+android.net.Uri.encode(m.tag))
                                    }
                                }
                            }
                            if(samples.size>5)TextButton(onClick={exemplars=!exemplars}){Text(if(exemplars)"Show less" else "Show more")}
                        }
                        }
                        mapping?.let{r->
                            HorizontalDivider()
                            TextButton(onClick={project=!project}){Text(if(project)"Close GitHub suggestions" else "GitHub project · find or correct")}
                            if(project)RepositoryPicker(pkg,r){mapping=it}
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}
@Composable private fun RepositoryPicker(pkg:String,rule:Rule,change:(Rule)->Unit){
    HorizontalDivider()
    Text("GitHub project",style=MaterialTheme.typography.titleMedium)
    if(!Policies.canDiscover(pkg)){Hint("Discovery requires a tracked, enabled app and an allowed GitHub source.");return}
    val list=Upstreams.leads(pkg).filter{it.repo.lowercase() !in rule.declined}
    var raw by remember(rule.upstream){mutableStateOf(rule.upstream)}
    val repo=githubPath(raw).ifBlank{raw}
    val pinned=Upstreams.linked(pkg)
    if(pinned.isNotEmpty()){
        Hint("Linked project · $pinned. Manage the link in Update sources.")
        return
    }
    val known=com.apkupdater.data.github.GitHubApps.firstOrNull{it.packageName==pkg}
    Hint(when{
        rule.upstream.isNotEmpty()->"Your selection · "+rule.upstream
        known!=null->"Built-in · "+known.user+"/"+known.repo
        list.isEmpty()->"No verified repository yet. Edit a mapping below or check GitHub."
        else->"A reference is not proof of publisher identity."
    })
    for(lead in list){
        Text(lead.repo,style=MaterialTheme.typography.titleSmall)
        Hint(lead.reason)
        Link("Open project","https://github.com/"+lead.repo)
        Row{
            TextButton(onClick={change(rule.copy(upstream=lead.repo))}){Text("Use project")}
            TextButton(enabled=rule.declined.size<32,onClick={change(rule.copy(declined=rule.declined+lead.repo.lowercase(),upstream=rule.upstream.takeUnless{it==lead.repo}.orEmpty()))}){Text("Dismiss")}
        }
    }
    Field("Owner/repository or GitHub URL",raw,220){raw=it.trim()}
    if(raw.isNotBlank() && !validRepo(repo))Hint("Enter a GitHub repository, without a release path.")
    TextButton(enabled=validRepo(repo) && repo!=rule.upstream,onClick={change(rule.copy(upstream=repo,declined=rule.declined-repo.lowercase()))}){Text("Use this project")}
    if(rule.upstream.isNotBlank() || rule.declined.isNotEmpty())TextButton(onClick={change(rule.copy(upstream="",declined=emptySet()))}){Text("Reset project choices")}
}

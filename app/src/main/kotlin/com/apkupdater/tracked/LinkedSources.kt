package com.apkupdater.tracked

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.apkupdater.data.github.GitProvider
import com.apkupdater.data.github.parseRepoUrl
import com.apkupdater.prefs.Prefs
import kotlinx.coroutines.*
import org.koin.compose.koinInject

internal fun List<Follow>.matches(o:Offer)=any { sub ->
    sub.pkg==o.pkg && Asset.parse(sub.url).let { it.page==o.origin && it.file==o.label }
}

internal fun mergeFollows(old:List<Follow>,added:List<Follow>):List<Follow> =
    (old+added).map { link ->
        require(validPackage(link.pkg))
        link.copy(url=Asset.parse(link.url).subscription)
    }.distinctBy {
        val a=Asset.parse(it.url)
        listOf(it.pkg,a.owner.lowercase(),a.repo.lowercase(),a.tag,a.file)
    }.also { list -> require(list.groupingBy{it.pkg}.eachCount().values.all{it<=40}) }

internal fun importLinks(text:String)=text.lineSequence().filter{it.startsWith("apk-link-v1 ")}.map {
    val parts=it.split(" ")
    require(parts.size==3 && validPackage(parts[1]))
    Follow(parts[1],Asset.parse(parts[2]).subscription)
}.toList()

internal fun Tracked.installerFor(pkg:String)=Policies.book.installerFor(pkg)
    ?:app.getSharedPreferences("tracked",0).getString("installer2",null) ?: installerOptions.first()

internal fun linkMode(asset:Asset)=asset.tag?.let{"Pinned · $it"} ?: "Latest · matching filename"

@Composable
internal fun LinkedSources(store:Tracked,selected:String,apps:List<Pair<String,String>>){
    val prefs=koinInject<Prefs>()
    val scope=rememberCoroutineScope()
    val epoch by Policies.epoch.collectAsState()
    val links=remember(epoch){store.followed()}
    val repos=remember(epoch){prefs.customGitRepos.get()}
    var input by remember {mutableStateOf("")}
    var pkg by remember {mutableStateOf(selected)}
    var editing by remember {mutableStateOf<Follow?>(null)}
    var remove by remember {mutableStateOf<Follow?>(null)}
    var status by remember {mutableStateOf("")}
    var files by remember {mutableStateOf(emptyList<Asset>())}
    var filter by remember {mutableStateOf("")}
    var limit by remember {mutableIntStateOf(6)}
    var tag by remember {mutableStateOf("")}
    var loading by remember {mutableStateOf<Job?>(null)}
    val address=sourceAddress(input)
    val page=remember(address){runCatching{Asset.release(address)}.getOrNull()}
    val direct=remember(address){runCatching{Asset.parse(address)}.getOrNull()}
    val repo=remember(address){
        if(address.matches(Regex("https://(github|gitlab)[.]com/[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+")))
            parseRepoUrl(address.removeSuffix(".git"))?.takeIf{it.user !in listOf(".","..") && it.repo !in listOf(".","..")} else null
    }
    fun reset(){
        input="";editing=null;pkg=selected;files=emptyList();tag="";filter="";limit=6
    }
    if(selected.isBlank()){
        OutlinedTextField(pkg,{pkg=it;status=""},label={Text("Installed app or package")},singleLine=true,modifier=Modifier.fillMaxWidth())
        if(pkg.isNotBlank() && apps.none{it.first==pkg}){
            apps.filter{it.first.contains(pkg,true)||it.second.contains(pkg,true)}.take(5).forEach { (id,title) ->
                TextButton(onClick={pkg=id}){Text("$title · $id")}
            }
        }
    }else{
        repos.filter{it.installedPackageName==selected}.forEach {
            Text("${it.user}/${it.repo} · ${if(it.platform==GitProvider.GITHUB)"GitHub" else "GitLab"}",
                style=MaterialTheme.typography.titleSmall)
        }
    }
    val valid=pkg.isNotEmpty() && (pkg==selected || apps.any{it.first==pkg})
    if(valid && input.isBlank() && "HOOK" in Evidence.forApp(pkg) && editing==null) {
        TextButton(onClick={input="https://github.com/Xposed-Modules-Repo/$pkg";status="Check the repository and signer before following."}){
            Text("Try Xposed Modules Repository")
        }
    }
    OutlinedTextField(input,{input=it;files=emptyList();status="";tag="";filter="";limit=6},
        keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(
            keyboardType=androidx.compose.ui.text.input.KeyboardType.Uri,autoCorrectEnabled=false),
        label={Text("Repository, release or APK URL")},enabled=loading==null,modifier=Modifier.fillMaxWidth(),
        supportingText={Text(if(input.isBlank())"GitHub or GitLab repository · GitHub APK"
            else if(page==null && repo==null && direct==null)"Use an HTTPS repository or GitHub release link."
            else "Check the edition and architecture before saving.")},maxLines=3)
    if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.primary)
    if(repo!=null && editing==null){
        val source=if(repo.platform==GitProvider.GITHUB)"GitHub" else "GitLab"
        OutlinedButton(enabled=valid && loading==null,onClick={
            val current=prefs.customGitRepos.get()
            val found=current.firstOrNull{it.platform==repo.platform && it.user.equals(repo.user,true) && it.repo.equals(repo.repo,true)}
            status=when{
                found!=null && found.installedPackageName!=pkg->"Already linked. Edit this repository in Settings."
                found!=null->"Already linked to this app."
                else->{
                    prefs.customGitRepos.put(current+repo.copy(installedPackageName=pkg))
                    Policies.changed()
                    val allowed=Policies.allows(pkg,source)
                    reset()
                    if(allowed)"Repository linked." else "Saved. Check tracking and $source in Update sources."
                }
            }
        }){Text("Follow repository · $source")}
    }
    if(page!=null && files.isEmpty()){
        val canBrowse=valid && Policies.active(pkg) &&
            "Direct asset" in Policies.book.sources(pkg,pkg in Policies.managed) &&
            store.app.getSharedPreferences("tracked",0).getBoolean("enabled3",true)
        if(loading==null)OutlinedButton(enabled=canBrowse,onClick={
            status=""
            loading=scope.launch {
                try{
                    val (release,choices)=runInterruptible(Dispatchers.IO){store.browse(address)}
                    tag=release
                    files=choices
                    val title=apps.find{it.first==pkg}?.second ?: runCatching{
                        val pm=store.app.packageManager
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()
                    }.getOrDefault("")
                    val words=listOf(title,pkg.substringAfterLast('.'),page.repo).filter{it.length>3}
                    files=files.sortedByDescending{a->words.count{a.file.contains(it,true)}}
                    if(files.isEmpty())status="No APK assets in this release."
                } catch(e:CancellationException){throw e}
                catch(_:Exception){status="Could not read this release. Check GitHub access and retry."}
                finally{loading=null}
            }
        }){Text("Choose a GitHub APK")}
        else CancelWork("Cancel lookup") { loading?.cancel() }
        if(valid && !canBrowse)Text(if(!Policies.active(pkg))"Resume tracking to look up release files." else "Enable GitHub APK links to browse assets.",style=MaterialTheme.typography.bodySmall)
    }
    if(files.isNotEmpty()){
        val hits=files.filter{it.file.contains(filter.trim(),true)}
        OutlinedTextField(filter,{filter=it;limit=6},singleLine=true,label={Text("Search ${files.size} APKs")})
        hits.take(limit).forEach { a ->
            TextButton(onClick={input=a.subscription;files=emptyList()}){Text(a.file)}
        }
        if(hits.size>limit)TextButton(onClick={limit+=8}){Text("More results")}
        if(hits.isEmpty())Text("No matching APKs")
    }
    if(direct!=null){
        val actual=direct.tag ?: tag.takeIf{it.isNotEmpty()}
        var pin by remember(direct){mutableStateOf(direct.tag!=null)}
        val chosen=direct.copy(tag=if(pin)actual else null)
        Text("${chosen.owner}/${chosen.repo}",style=MaterialTheme.typography.titleMedium)
        Text(chosen.file,style=MaterialTheme.typography.bodyMedium)
        if(actual!=null)Choices(listOf("Latest matching file","Only $actual"),
            if(pin)"Only $actual" else "Latest matching file","Follow"){pin=it!="Latest matching file"}
        else Text("Follow latest matching file",style=MaterialTheme.typography.labelLarge)
        Text("Acquired by "+if(store.server.isBlank())"Android" else Policies.serverName)
        if(pkg !in Policies.managed)Text("Linking protects this app from unselected stores. Tracking stays unchanged.",
            style=MaterialTheme.typography.bodySmall)
        Button(enabled=valid,onClick={
            val current=store.followed()
            if(editing!=null && editing !in current){status="Links changed. Reopen this app.";return@Button}
            val keep=current.filterNot{it==editing}
            val next=runCatching {mergeFollows(keep,listOf(Follow(pkg,chosen.subscription)))}.getOrNull()
            if(next==null || next.size==keep.size){status=if(next==null)"Check the link and subscription limit." else "Already linked.";return@Button}
            store.follow(next)
            status=when{
                Policies.ignored(pkg)->"Saved. Track this app to check it."
                !store.enabled->"Saved. Enable ${Policies.serverName} in Sources to check links."
                !Policies.allows(pkg,"Direct asset")->"Saved. GitHub APK links are off for this app."
                else->"Saved. Check for updates to refresh."
            }
            reset()
        }){Text(if(editing==null)"Link APK" else "Save changes")}
    }
    if(editing!=null)TextButton(enabled=loading==null,onClick={reset();status=""}){Text("Cancel edit")}
    links.filter{selected.isBlank() || it.pkg==selected}.forEach { sub->
        val a=Asset.parse(sub.url)
        OutlinedCard(Modifier.fillMaxWidth()){
            Column(Modifier.padding(12.dp)){
                Text("${a.owner}/${a.repo}",style=MaterialTheme.typography.titleMedium)
                if(selected.isBlank())Text(sub.pkg,style=MaterialTheme.typography.bodySmall)
                Text(a.file)
                Text(linkMode(a),color=MaterialTheme.colorScheme.primary)
                Row {
                    TextButton(enabled=loading==null,onClick={reset();editing=sub;input=sub.url;pkg=sub.pkg;status=""}){Text("Edit")}
                    TextButton(onClick={remove=sub}){Text("Remove")}
                }
            }
        }
    }
    remove?.let{sub->AlertDialog(onDismissRequest={remove=null},title={Text("Remove APK link?")},
        text={Text(Asset.parse(sub.url).file)},confirmButton={TextButton(onClick={
            store.follow(store.followed()-sub);remove=null;if(editing==sub)reset()
        }){Text("Remove")}},dismissButton={TextButton(onClick={remove=null}){Text("Cancel")}})}
}

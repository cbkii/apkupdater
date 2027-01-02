package com.apkupdater.tracked

import android.content.Context
import com.apkupdater.data.ui.AppUpdate
import com.google.gson.Gson
import com.google.gson.JsonParser

val stores=listOf("Play","GitHub","GitLab","F-Droid (Main)","F-Droid (Izzy)","ApkPure","ApkMirror","Aptoide","RuStore","AppGallery")
val legacyFeeds=listOf("Telegram","RockMods","Other Telegram","Project","Mod asset","Direct asset")
val feeds get()=Channels.expand(legacyFeeds)
val providers get()=feeds+stores
val modes=listOf("inherit","standard","modified","developer","selected","no-play","paused")
val behaviours=listOf("Monitor","Manual","Update All","Pre-download")
val inherited="Inherit"
data class Rule(
    val mode:String="inherit",val allow:Set<String> = emptySet(),val deny:Set<String> = emptySet(),
    val order:List<String> = emptyList(), val favourite:String="",val exclusive:String="",
    val ignore:Set<String> = emptySet(),
    val sourceOverrides:Set<String> = emptySet(),
    val behaviour:String=inherited, val installer:String=inherited,
    val preferredVariant:String="", val onlyVariant:String="", val variantName:String="",
    val release:ReleaseRule?=null,val upstream:String="",val declined:Set<String> = emptySet(),
    val excludedVariants:Set<String> = emptySet(), val preferredSource:String="", val onlySource:String=""
)
data class Group(val packages:Set<String> = emptySet(), val rule:Rule=Rule())
data class Book(val schema:Int=2, val groups:Map<String,Group> = emptyMap(),
    val apps:Map<String,Rule> = emptyMap(),val order:List<String> = feeds, val disabled:Set<String> = emptySet(),val individual:Boolean=false, val behaviour:String="Update All",
    val smart:Map<String,SmartRule> = initialSmart(),val releases:ReleaseRule=ReleaseRule()) {
    fun releaseFor(pkg:String)=rules(pkg).lastOrNull{it.release!=null}?.release?:releases
    fun releaseOrigin(pkg:String)=if(apps[pkg]?.release!=null)"App" else
        groups.entries.lastOrNull{pkg in it.value.packages && it.value.rule.release!=null}?.key?:"Global"
    fun behaviourFor(pkg:String)=rules(pkg).lastOrNull{it.behaviour!=inherited}?.behaviour ?: behaviour
    fun installerFor(pkg:String)=rules(pkg).lastOrNull{it.installer!=inherited}?.installer
    fun withSettings(pkgs:Set<String>,change:(Rule)->Rule):Book =
        copy(apps=apps+pkgs.associateWith{change(apps[it]?:Rule())})
    fun resolved():Book{
        if(individual || Channels.names.isEmpty())return this
        fun Rule.convert():Rule=copy(
            deny=Channels.expand(deny).toSet(),allow=Channels.expand(allow).toSet(),
            sourceOverrides=Channels.expand(sourceOverrides).toSet(),order=Channels.expand(order),
            exclusive=Channels.choice(exclusive),favourite=Channels.choice(favourite),
            ignore=ignore.map(Channels::choice).toSet())
        return copy(individual=true,disabled=Channels.expand(disabled).toSet(),order=Channels.expand(order),
            groups=groups.mapValues{it.value.copy(rule=it.value.rule.convert())},apps=apps.mapValues{it.value.convert()})
    }
    fun rules(pkg:String)=groups.values.filter {pkg in it.packages}.map {it.rule}+listOfNotNull(apps[pkg])
    fun preferredProvider(pkg:String)=rules(pkg).lastOrNull{it.preferredSource.isNotBlank()}?.preferredSource
    fun preferredEdition(pkg:String)=rules(pkg).lastOrNull{it.preferredVariant.isNotBlank()}?.preferredVariant
    fun priority(pkg:String):List<String> {
        val chain=rules(pkg)
        val manual=chain.asReversed().flatMap { Channels.expand(it.order) }
        val global=Channels.expand(order)
        val defaults=if(global==feeds && manual.isEmpty())memberships(pkg).values.flatMap{Channels.expand(it.order)} else emptyList()
        val all=providers
        return (listOfNotNull(chain.lastOrNull{it.preferredSource.isNotBlank()}?.preferredSource)+manual+defaults+global+all).distinct().filter{it in all}
    }
    fun sources(pkg:String,tracked:Boolean=false):List<String> {
        val chain=rules(pkg)
        val priority=priority(pkg)
        val off=memberships(pkg).values.flatMap { Channels.expand(it.off) }.toSet()
        return priority.filter { s ->
            if(chain.any{it.onlySource.isNotBlank() && it.onlySource!=s})return@filter false
            val channel=Channels.names[s]
            if(channel!=null && channel.pilotPkg.isNotBlank() && channel.pilotPkg!=pkg)return@filter false
            val family=channel?.family
            if(s in disabled || family in disabled && family!="RockMods")return@filter false
            // Only an explicit per-app decision overrides an inherited source default.
            val own=apps[pkg]
            if(own!=null && s in own.sourceOverrides && s !in own.deny)
                return@filter chain.all { it.exclusive.isBlank() || Channels.choice(it.exclusive).substringBefore("|")==s }
            s !in off && (!tracked || s in feeds || chain.any {it.mode=="standard" || it.mode=="selected" && s in it.allow}) &&
            chain.all { r ->
                s !in r.deny && (family=="RockMods" || family !in r.deny) && (r.exclusive.isEmpty() || r.exclusive.substringBefore("|") in listOf(s,family)) && when(r.mode) {
                    "inherit" -> true
                    "standard" -> s in stores
                    "modified" -> s in feeds && s!="Project"
                    "developer" -> s in listOf("Project","Direct asset")
                    "selected" -> s in r.allow || family!="RockMods" && family in r.allow
                    "no-play" -> s!="Play"
                    else -> false
                }
            }
        }
    }
    fun merge(incoming:Book,replaceConflicts:Boolean):Book {
        val (first,last)=if(replaceConflicts) this to incoming else incoming to this
        return last.copy(smart=first.smart+last.smart,groups=first.groups+last.groups,apps=first.apps+last.apps,order=last.order,disabled=first.disabled+last.disabled)
    }
    fun validate():Book {
        releases.validate()
        require(smart.size<=64)
        smart.forEach { (name,rule)->
            require(name.isNotBlank() && name.length<=64 && name.none(Char::isISOControl) && name!="Unclassified")
            rule.validate()
        }
        require(behaviour in behaviours)
        require(schema==2 && groups.size<=200 && apps.size<=5000 && (order+disabled).all(Channels::valid))
        groups.forEach { (k,g) ->
            require(k.isNotBlank() && k.length<=110 && k.none(Char::isISOControl))
            require(g.packages.size<=5000 && g.packages.all(::validPackage))
        }
        require(apps.keys.all(::validPackage))
        (apps.values+groups.values.map {it.rule}).forEach {r ->
            r.release?.validate()
            require(r.declined.size<=32 && (r.declined+listOfNotNull(r.upstream.takeIf{it.isNotEmpty()})).all{validRepo(it)})
            require(r.behaviour in behaviours+inherited && r.installer in installerOptions+inherited)
            require(r.mode in modes && (r.allow+r.deny+r.order+r.sourceOverrides).all(Channels::valid))
            require(r.excludedVariants.size<=80 && r.variantName.length<=100)
            require((r.excludedVariants+listOf(r.preferredVariant,r.onlyVariant)).all{it.isEmpty() || Tracked.hex64.matches(it)})
            require(listOf(r.preferredSource,r.onlySource).all{it.isEmpty() || Channels.valid(it)})
            require(r.favourite.length<=512 && r.exclusive.length<=512 && r.ignore.all {it.length<=512})
        }
        return this
    }
}
fun validPackage(p:String)=p.length<=220 && p.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)*"))
object PolicyCodec {
    val gson=Gson()
    fun read(text:String):Book {
        val o=JsonParser.parseString(text).asJsonObject
        if(o.has("templates")){
            val entries=o.getAsJsonObject("templates").entrySet().filter { it.value.asJsonObject.has("appList") }
            return Book(groups=entries.associate { (name,v) ->
                name to Group(v.asJsonObject.getAsJsonArray("appList").map { it.asString }
                    .filter {validPackage(it) && it!="com.android.shell"}.toSet())
            }).validate()
        }
        require(o.get("schema").asInt==2 && o.has("groups") && o.has("apps"))
        return gson.fromJson(o,Book::class.java).validate().resolved()
    }
}

object Policies {
    private lateinit var prefs:android.content.SharedPreferences
    @Volatile var serverName="Custom Server"
        private set
    fun rename(text:String):Boolean {
        val name=text.trim().ifBlank{"Custom Server"}
        if(name.length>30 || name.any {it.isISOControl()} || providers.any{it.equals(name,true)})return false
        prefs.edit().putString("serverLabel",name).apply()
        serverName=name
        changed()
        return true
    }
    @Volatile var book=Book()
        get()=field.resolved()
        private set
    @Volatile var managed:Set<String> = emptySet()
        private set
    @Volatile var invalid=false
        private set
    @Volatile var following:Set<String> = emptySet()
        private set
    @Volatile var installed:Set<String> = emptySet()
        private set
    @Volatile private var storePrefs:com.apkupdater.prefs.Prefs?=null
    @Volatile private var switches:Set<String> = providers.toSet()
    private var onEdit:()->Unit = {}
    @Volatile private var inventoryVersions:Map<String,com.apkupdater.data.ui.AppInstalled> = emptyMap()
    // A repository already supplied its public index. Compare locally only,
    // without adding ignored packages to update checks or upload lists.
    internal fun catalogueInventory(source:String)=inventoryVersions.filterKeys {
        source in configured(it)
    }
    fun inventory(pkgs:Set<String>){installed=pkgs}
    fun versions(apps:List<com.apkupdater.data.ui.AppInstalled>){
        val previous=inventoryVersions
        inventoryVersions=apps.associateBy{it.packageName}
        // Package broadcasts are already coalesced. Also notice replacements made
        // while the process was stopped. Never start catalogue acquisition here.
        if(!invalid && installedSyncNeeded() && (previous.isEmpty() || managed.any{
            previous[it]?.lastUpdateTime!=inventoryVersions[it]?.lastUpdateTime
        })) onEdit()
    }
    internal fun installedSyncNeeded():Boolean {
        val acknowledged=prefs.getStringSet("syncedBuilds",null)
        return managed.any { pkg ->
            val current=inventoryVersions[pkg]
            pkg in following && active(pkg) && when {
                current==null -> acknowledged?.any{it.startsWith("$pkg:")}==true
                acknowledged==null -> true
                else -> "$pkg:${current.lastUpdateTime}" !in acknowledged
            }
        }
    }
    fun ignored(pkg:String)=pkg in installed && pkg !in following
    fun active(pkg:String)=!ignored(pkg) && !invalid && !prefs.getBoolean("pin:$pkg",false)
    fun global()=switches - book.disabled
    fun available()=switches
    fun storeChanges(notify:Boolean=true){
        storePrefs?.let { s->
            val enabled=s.providerPrefs().filterValues { it.get() }.keys
            switches=enabled+if(prefs.getBoolean("enabled3", !prefs.getString("server","").isNullOrBlank() ||
                    prefs.getString("links","[]")!="[]")) feeds else emptyList()
        }
        if(notify){changed();onEdit()}
    }
    fun setStores(allowed:Set<String>){
        storePrefs?.providerPrefs()?.forEach{(name,p)->if(p.get()!=(name in allowed))p.put(name in allowed)}
        storeChanges(false)
    }
    fun configure(context:Context,s:com.apkupdater.prefs.Prefs) {
        storePrefs=s
        storeChanges(false)
        inventory(context.packageManager.getInstalledApplications(android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).mapTo(hashSetOf()){it.packageName})
        if(prefs.getStringSet("following4",null)==null){
            val chosen=prefs.getStringSet("protected",emptySet()).orEmpty()+Tracked(context).followed().map{it.pkg}+
                book.apps.keys+s.watchedApps.get().map{it.packageName}+s.customGitRepos.get().map{it.installedPackageName.ifBlank {it.packageName}}+
                s.installRecords.get().map{it.packageName}
            following=initialTracking(chosen,s.ignoredApps.get())
            check(prefs.edit().putStringSet("following4",following).commit())
        }
        val store=Tracked(context)
        onEdit={store.scheduleSync()}
    }
    @Synchronized fun track(targets:Set<String>,enable:Boolean){
        val next=changeTracking(following,targets.intersect(installed),enable)
        if(next==following)return
        check(prefs.edit().putStringSet("following4",next).commit())
        following=next
        changed()
        onEdit()
    }
    val epoch=kotlinx.coroutines.flow.MutableStateFlow(0L)
    fun changed(){epoch.value++}
    internal fun linkedGithub(pkg:String)=storePrefs?.customGitRepos?.get()?.firstOrNull{
        it.installedPackageName==pkg && it.platform==com.apkupdater.data.github.GitProvider.GITHUB
    }?.let{it.user+"/"+it.repo}.orEmpty()
    fun canDiscover(pkg:String)=pkg in following && pkg in installed && inventoryVersions[pkg]?.disabled==false &&
        allows(pkg,"GitHub")
    internal fun inventoryApp(pkg:String)=inventoryVersions[pkg]
    fun init(c:Context){
        Upstreams.init(c)
        load(c.getSharedPreferences("tracked",Context.MODE_PRIVATE))
        Evidence.init(c)
    }
    @Synchronized internal fun load(storage:android.content.SharedPreferences) {
        baselines.clear()
        inventoryVersions=emptyMap()
        prefs=storage
        serverName=prefs.getString("serverLabel","Custom Server")?:"Custom Server"
        runCatching{Channels.read(storage.getString("channels5","[]")!!)}.onFailure{Channels.read("[]")}
        following=storage.getStringSet("following4",emptySet()).orEmpty().toSet()
        installed=emptySet()
        switches=providers.toSet()
        storePrefs=null
        onEdit={}
        managed=emptySet()
        book=Book()
        invalid=false
        runCatching {
            val prior=prefs.getStringSet("protected",emptySet()).orEmpty()
            val links=PolicyCodec.gson.fromJson(prefs.getString("links","[]"),Array<Follow>::class.java).toList().map { it.pkg }
            protect(prior+links)
            prefs.getString("policy2",null)?.let {book=PolicyCodec.read(it)}
        }.onFailure { invalid=true }
    }
    @Synchronized fun protect(pkgs:Collection<String>) {
        val next=prefs.getStringSet("retained",emptySet()).orEmpty()+managed+pkgs
        if(next!=managed) {
            if(next!=prefs.getStringSet("retained",emptySet()))check(prefs.edit().putStringSet("retained",next).commit())
            managed=next;changed()
        }
    }
    @Synchronized fun save(value:Book) {
        val checked=value.validate().resolved()
        check(prefs.edit().putString("before2",PolicyCodec.gson.toJson(book))
            .putString("policy2",PolicyCodec.gson.toJson(checked)).commit())
        book=checked; invalid=false;changed();onEdit()
    }
    fun previous()=prefs.getString("before2",null)?.let {PolicyCodec.read(it)}
    fun change(pkg:String,rule:Rule)=save(book.copy(apps=book.apps+(pkg to rule)))
    private val baselines=java.util.concurrent.ConcurrentHashMap<String,InstalledEdition>()
    fun baseline(pkg:String):InstalledEdition? = baselines[pkg] ?: prefs.getString("edition:$pkg",null)?.let {
        runCatching{PolicyCodec.gson.fromJson(it,InstalledEdition::class.java)}.getOrNull()?.also { b->baselines[pkg]=b }
    }
    @Synchronized fun bind(pkg:String,b:InstalledEdition){
        check(prefs.edit().putString("edition:$pkg",PolicyCodec.gson.toJson(b)).commit())
        baselines[pkg]=b
    }
    fun configured(pkg:String):List<String>{
        val preferred=book.preferredProvider(pkg)
        return book.sources(pkg,pkg in managed).filter{it in switches}.sortedBy{it!=preferred}
    }
    fun sources(pkg:String)=if(!active(pkg)) emptyList() else configured(pkg)
    fun allows(pkg:String,s:String)=s in sources(pkg)
    fun <T> eligible(items:List<T>, source:String, packageOf:(T)->String) =
        items.filter { allows(packageOf(it),source) }
    fun requirePlay(pkgs:Collection<String>) {
        check(pkgs.all {allows(it,"Play")}) { "Play request no longer allowed" }
    }
    fun batchChoice(cards:List<AppUpdate>)=choose(cards.filter { !it.isInstalled && batchEligible(it) })

    fun pending(cards:List<AppUpdate>)=cards.filter { !it.isInstalled && !it.watched && isUpgrade(it) }
        .groupBy { it.packageName }.values.mapNotNull(::choose)

    fun recommend(cards:List<AppUpdate>)=choose(cards.filter { !it.watched && !it.isInstalled && isUpgrade(it) })

    private fun choose(allowed:List<AppUpdate>):AppUpdate? {
        val pkg=allowed.firstOrNull()?.packageName ?: return null
        require(allowed.all { it.packageName==pkg })
        val order=book.priority(pkg)
        return allowed.minWithOrNull(compareByDescending<AppUpdate>{u->
            u.reviewOffer?.let {o->book.preferredEdition(pkg)==o.variantId}==true
        }.thenBy {
            val provider=it.reviewOffer?.provider ?: it.source.name
            if(book.preferredProvider(pkg)==provider) -2
            else if(it.reviewOffer?.let(::rank)==-1)-1 else order.indexOf(provider)
                .takeIf{index->index>=0} ?: Int.MAX_VALUE
        }.thenByDescending{it.reviewOffer?.learned==true || it.installedFrom==it.source.name}
            .thenByDescending{it.versionCode})
    }
    fun batchEligible(u:AppUpdate):Boolean {
        if(u.watched || !isUpgrade(u) || book.behaviourFor(u.packageName) !in listOf("Update All","Pre-download"))return false
        val o=u.reviewOffer?:return u.versionCode<=0 || u.oldVersionCode<=0 || u.versionCode>u.oldVersionCode
        return o.actionable && (o.code==0L || o.code>u.oldVersionCode) &&
            !o.verification.endsWith(" review") && o.cert!=PUBLIC_TEST &&
            !prefs.getBoolean("pin:"+u.packageName,false)
    }
    fun isUpgrade(u:AppUpdate):Boolean {
        if(!permits(u) || book.behaviourFor(u.packageName)=="Monitor")return false
        if(u.watched)return true
        val pkg=u.packageName
        val rules=book.rules(pkg)
        val current=inventoryVersions[pkg]
        if(current!=null && (u.oldVersionCode>0 && current.versionCode!=u.oldVersionCode ||
            u.oldVersion.isNotBlank() && current.version!=u.oldVersion))return false
        val offer=u.reviewOffer
        val mode=book.releaseFor(pkg)
        val meta=offer?.metadata()?:u.releaseMeta?:ReleaseMeta(u.version.orEmpty(),notes=u.whatsNew.orEmpty(),file=(u.link as? com.apkupdater.data.ui.Link.Url)?.link.orEmpty().substringAfterLast('/'),abi=u.arch.orEmpty(),preview=u.isPreRelease)
        if(!mode.accepts(meta,u.oldVersion.orEmpty()))return false
        if(offer==null){
            if(u.source.name=="GitHub"){
                val selected=linkedGithub(pkg).ifBlank{book.apps[pkg]?.upstream.orEmpty()}
                if(selected.isNotBlank() && !meta.repo.equals(selected,true))return false
                if(meta.automatic && !Upstreams.confirmed(pkg).equals(meta.repo,true))return false
                if(meta.repo.isNotBlank() && meta.repo.lowercase() in book.apps[pkg]?.declined.orEmpty())return false
            }
            if(rules.any{it.onlyVariant.isNotBlank() || it.preferredVariant.isNotBlank() || it.excludedVariants.isNotEmpty()})return false
            if(pkg in managed && baseline(pkg)?.variant?.isNotEmpty()==true)return false
            return standardUpgrade(u)
        }
        val base=baseline(pkg)?:return false
        if(current!=null && current.lastUpdateTime!=base.at)return false
        return u.versionCode==offer.code && base.code==u.oldVersionCode && base.name==u.oldVersion &&
            classify(offer,base,rules)==ResultKind.Upgrade
    }
    fun permits(update:AppUpdate):Boolean {
        if(update.source!=com.apkupdater.data.ui.CustomServerSource) return update.reviewOffer==null && allows(update.packageName,update.source.name)
        val offer=update.reviewOffer ?: return false
        if(offer.provider=="Direct asset" && !runCatching {
            PolicyCodec.gson.fromJson(prefs.getString("links","[]"),Array<Follow>::class.java).toList().matches(offer)
        }.getOrDefault(false))return false
        return offer.pkg==update.packageName && rank(offer)!=Int.MAX_VALUE &&
            prefs.getBoolean("enabled3",true) && !prefs.getBoolean("skip:"+offer.key,false) &&
            !prefs.getBoolean("skip:${offer.pkg}|${offer.publisher}|${offer.label}|${offer.revision}",false) &&
            offer.revision !in prefs.getStringSet("skips:"+offer.pkg,emptySet()).orEmpty()
    }
    fun gate(update:AppUpdate){check(permits(update) && book.behaviourFor(update.packageName)!="Monitor"){"Source no longer allowed"}}
    fun allowQuery(text:String,source:String):Boolean {
        val q=text.trim()
        if(invalid || source !in global())return false
        return Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z0-9_]+)+").findAll(UriText.decode(q)).all {
            allows(it.value,source)
        }
    }
    private val queues=java.util.concurrent.ConcurrentHashMap<Int,AppUpdate>()
    fun recheckRequest(id:Int?) { if(id!=null)queues[id]?.let(::gate) }
    fun start(update:AppUpdate) {gate(update);queues[update.id]=update}
    fun recheck(id:Int,pkg:String){
        val u=queues[id]
        if(u==null)check(sources(pkg).containsAll(stores)) else {check(u.packageName==pkg);gate(u)}
    }
    fun rank(o:Offer):Int {
        val chain=book.rules(o.pkg)
        val pos=sources(o.pkg).indexOf(o.provider)
        if(pos<0)return Int.MAX_VALUE
        if(o.code>0 && chain.any{it.blocksVariant(o.variantId)})return Int.MAX_VALUE
        if(chain.any {it.ignore.any{key->Channels.choice(key)==o.choice} || it.exclusive.isNotEmpty() && Channels.choice(it.exclusive)!=o.choice})return Int.MAX_VALUE
        return if(book.preferredProvider(o.pkg)==o.provider) -2
            else if(chain.any {Channels.choice(it.favourite)==o.choice}) -1 else pos
    }
}
val Offer.provider:String get()=when {
    channel!=null -> channel.key
    publisher.startsWith("tg:")->publisher
    publisher in listOf("Other Telegram","Telegram") && Channels.names.values.count{it.family==publisher}==1 ->
        Channels.names.values.single{it.family==publisher}.key
    download.isNotEmpty() -> "Direct asset"
    publisher.startsWith("Telegram") -> "Telegram"
    publisher in listOf("Project","Mod asset","Direct asset") -> publisher
    publisher=="Official" -> "Project"
    publisher.startsWith("Rock",true) -> "RockMods"
    publisher=="Other Telegram" -> publisher
    publisher.equals("github",true) -> "Mod asset"
    else -> "Unknown"
}
val Offer.choice get()="$provider|"+(if(provider.startsWith("tg:"))"Broadcast" else label)+"|"+if(provider=="Direct asset") origin else ""


private object UriText {
    fun decode(q:String)=runCatching { java.net.URLDecoder.decode(q,"UTF-8") }.getOrDefault(q)
}

package com.apkupdater.tracked

import android.content.Context
import com.apkupdater.data.ui.AppUpdate
import com.google.gson.Gson
import com.google.gson.JsonParser

val stores=listOf("Play","GitHub","GitLab","F-Droid (Main)","F-Droid (Izzy)","ApkPure","ApkMirror","Aptoide","RuStore","AppGallery")
val feeds=listOf("Telegram","RockMods","Other Telegram","Project","Mod asset","Direct asset")
val providers=feeds+stores
val modes=listOf("inherit","standard","modified","developer","selected","no-play","paused")
data class Rule(
    val mode:String="inherit",val allow:Set<String> = emptySet(),val deny:Set<String> = emptySet(),
    val order:List<String> = emptyList(), val favourite:String="",val exclusive:String="",
    val ignore:Set<String> = emptySet(),
    val sourceOverrides:Set<String> = emptySet()
)
data class Group(val packages:Set<String> = emptySet(), val rule:Rule=Rule())
data class Book(val schema:Int=2, val groups:Map<String,Group> = emptyMap(),
    val apps:Map<String,Rule> = emptyMap(),val order:List<String> = feeds, val disabled:Set<String> = emptySet()) {
    fun rules(pkg:String)=groups.values.filter {pkg in it.packages}.map {it.rule}+listOfNotNull(apps[pkg])
    fun priority(pkg:String)=(rules(pkg).asReversed().flatMap {it.order}+order+providers).distinct()
    fun sources(pkg:String,tracked:Boolean=false):List<String> {
        val chain=rules(pkg)
        val priority=priority(pkg)
        return priority.filter { s ->
            if(s in disabled) return@filter false
            // Only an explicit per-app decision overrides an inherited source default.
            val own=apps[pkg]
            if(own!=null && s in own.sourceOverrides && s !in own.deny)
                return@filter chain.all { it.exclusive.isBlank() || it.exclusive.substringBefore("|")==s }
            (!tracked || s in feeds || chain.any {it.mode=="standard" || it.mode=="selected" && s in it.allow}) &&
            chain.all { r ->
                s !in r.deny && (r.exclusive.isEmpty() || r.exclusive.substringBefore("|")==s) && when(r.mode) {
                    "inherit" -> true
                    "standard" -> s in stores
                    "modified" -> s in feeds && s!="Project"
                    "developer" -> s in listOf("Project","Direct asset")
                    "selected" -> s in r.allow
                    "no-play" -> s!="Play"
                    else -> false
                }
            }
        }
    }
    fun merge(incoming:Book,replaceConflicts:Boolean):Book {
        val (first,last)=if(replaceConflicts) this to incoming else incoming to this
        return Book(groups=first.groups+last.groups,apps=first.apps+last.apps,order=last.order,disabled=first.disabled+last.disabled)
    }
    fun validate():Book {
        require(schema==2 && groups.size<=200 && apps.size<=5000 && (order+disabled).all {it in providers})
        groups.forEach { (k,g) ->
            require(k.isNotBlank() && k.length<=110 && k.none(Char::isISOControl))
            require(g.packages.size<=5000 && g.packages.all(::validPackage))
        }
        require(apps.keys.all(::validPackage))
        (apps.values+groups.values.map {it.rule}).forEach {r ->
            require(r.mode in modes && (r.allow+r.deny+r.order+r.sourceOverrides).all {it in providers})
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
        return gson.fromJson(o,Book::class.java).validate()
    }
}

object Policies {
    private lateinit var prefs:android.content.SharedPreferences
    @Volatile var book=Book()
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
    fun inventory(pkgs:Set<String>){installed=pkgs}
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
    fun init(c:Context)=load(c.getSharedPreferences("tracked",Context.MODE_PRIVATE))
    @Synchronized internal fun load(storage:android.content.SharedPreferences) {
        prefs=storage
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
        val checked=value.validate()
        check(prefs.edit().putString("before2",PolicyCodec.gson.toJson(book))
            .putString("policy2",PolicyCodec.gson.toJson(checked)).commit())
        book=checked; invalid=false;changed();onEdit()
    }
    fun previous()=prefs.getString("before2",null)?.let {PolicyCodec.read(it)}
    fun change(pkg:String,rule:Rule)=save(book.copy(apps=book.apps+(pkg to rule)))
    fun configured(pkg:String)=book.sources(pkg,pkg in managed).filter {it in switches}
    fun sources(pkg:String)=if(!active(pkg)) emptyList() else configured(pkg)
    fun allows(pkg:String,s:String)=s in sources(pkg)
    fun <T> eligible(items:List<T>, source:String, packageOf:(T)->String) =
        items.filter { allows(packageOf(it),source) }
    fun requirePlay(pkgs:Collection<String>) {
        check(pkgs.all {allows(it,"Play")}) { "Play request no longer allowed" }
    }
    fun batchChoice(cards:List<AppUpdate>):AppUpdate? {
        val allowed=cards.filter(::permits).filter { it.reviewOffer==null }
        val pkg=allowed.firstOrNull()?.packageName ?: return null
        require(allowed.all { it.packageName==pkg })
        val order=book.rules(pkg).asReversed().flatMap {it.order}+book.order
        for(name in order)allowed.firstOrNull {it.source.name==name}?.let {return it}
        return allowed.firstOrNull {it.installedFrom==it.source.name} ?: allowed.first()
    }
    fun permits(update:AppUpdate):Boolean {
        if(update.source.name!="Q8B") return update.reviewOffer==null && allows(update.packageName,update.source.name)
        val offer=update.reviewOffer ?: return false
        return offer.pkg==update.packageName && rank(offer)!=Int.MAX_VALUE &&
            prefs.getBoolean("enabled3",true) && !prefs.getBoolean("skip:"+offer.key,false) &&
            !prefs.getBoolean("skip:${offer.pkg}|${offer.publisher}|${offer.label}|${offer.revision}",false) &&
            offer.revision !in prefs.getStringSet("skips:"+offer.pkg,emptySet()).orEmpty()
    }
    fun gate(update:AppUpdate){check(permits(update)){"Source no longer allowed"}}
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
        if(pos<0 || chain.any {o.choice in it.ignore || it.exclusive.isNotEmpty() && it.exclusive!=o.choice})return Int.MAX_VALUE
        return if(chain.any {it.favourite==o.choice}) -1 else pos
    }
}
val Offer.provider:String get()=when {
    download.isNotEmpty() -> "Direct asset"
    publisher.startsWith("Telegram") -> "Telegram"
    publisher in listOf("Project","Mod asset","Direct asset") -> publisher
    publisher=="Official" -> "Project"
    publisher.startsWith("Rock",true) -> "RockMods"
    publisher=="Other Telegram" -> publisher
    publisher.equals("github",true) -> "Mod asset"
    else -> "Unknown"
}
val Offer.choice get()="$provider|$label|"+if(provider=="Direct asset") origin else ""


private object UriText {
    fun decode(q:String)=runCatching { java.net.URLDecoder.decode(q,"UTF-8") }.getOrDefault(q)
}

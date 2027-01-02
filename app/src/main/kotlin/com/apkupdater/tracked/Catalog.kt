package com.apkupdater.tracked

import android.content.Context
import kotlinx.coroutines.launch
import android.content.pm.PackageManager
import com.google.gson.Gson
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private class PolicyLimit:Exception()

data class Follow(val pkg:String, val url:String)
data class Offer(
    val pkg:String, val publisher:String, val label:String, val origin:String,
    val revision:String, val bytes:Long, val date:String, val issue:String="",
    val code:Long=0, val version:String="", val download:String="", val cert:String="", val hint:String="",val stage:String="metadata",
    val evidence:String="",val verification:String="unverified",val local:Boolean=false,val channel:Channel?=null,val facts:Facts?=null,
    val serverVariant:String?=null,val serverState:String?=null,
    val learned:Boolean=false,val failures:Int=0,val lastSuccess:Long=0,
    val predecessor:String?=null,val listing:ListingInfo?=null,val releaseInfo:ReleaseMeta?=null,val retryAfter:Long=0
) {
    val remote get() = download.isEmpty() && !local
    val sourceKey get() = "$pkg|$publisher|$label|$origin"
    val key get() = "$sourceKey|$revision"
}
data class Snapshot(val checked:Long, val items:List<Offer>, val problems:List<String>)

class Tracked(context:Context) {
    val app=context.applicationContext
    private val prefs=app.getSharedPreferences("tracked",Context.MODE_PRIVATE)
    private val gson get()=codec
    var enabled:Boolean
        get()=prefs.getBoolean("enabled3",server.isNotBlank() || prefs.getString("links","[]")!="[]")
        set(value){ prefs.edit().putBoolean("enabled3",value).apply(); Policies.storeChanges() }
    val scheduled get()=prefs.getBoolean("schedule",false)
    var server:String
        get()=prefs.getString("server","").orEmpty()
        set(v) { prefs.edit().putString("server",v).apply(); Policies.storeChanges(false) }
    val homeLan get()=prefs.getString("homeLan",null)?:prefs.getString("lanHint","").orEmpty()
    val homeClient get()=prefs.getString("lanClient","").orEmpty()
    val router get()=prefs.getString("homeRouter","").orEmpty()
    val defaultLan get()=prefs.getString("lanHint","").orEmpty()
    val lastRoute get()=prefs.getString("lastRoute","").orEmpty()
    fun connectedVia(route:String){
        if(lastRoute!=route)prefs.edit().putString("lastRoute",route).apply()
    }
    fun setLan(value:String?,network:String=""){
        require(value.isNullOrEmpty() || ServerRoute.valid(value))
        require(network.isEmpty() || (ServerRoute.valid(network.substringBefore("/")) &&
            (network.substringAfter("/").toIntOrNull()?:0) in 8..30))
        check(prefs.edit().putString("homeLan",value).putString("homeRouter",network).commit())
    }
    internal fun rememberHome(host:String,wifi:ServerRoute.Wifi){
        if(homeLan==host && router.isEmpty() && homeClient==wifi.device && wifi.key.isNotBlank())
            prefs.edit().putString("homeRouter",wifi.key).apply()
    }
    fun followed()=gson.fromJson(prefs.getString("links","[]"),Array<Follow>::class.java).toList()
    fun follow(links:List<Follow>) {
        val next=mergeFollows(emptyList(),links)
        val previous=followed()
        if(previous==next)return
        Policies.protect(next.map { it.pkg })
        val editor=prefs.edit().putString("links",gson.toJson(next))
        rawCache()?.let { snap ->
            val kept=snap.items.filter { it.provider!="Direct asset" || next.matches(it) }
            if(kept.size!=snap.items.size)editor.putString("catalog",gson.toJson(snap.copy(items=kept)))
        }
        editor.apply()
        Policies.storeChanges()
    }
    fun cache():Snapshot? = if(!prefs.getBoolean("tracked2",false)) null else rawCache()?.let { snap ->
        snap.copy(items=snap.items.filter { o -> Policies.rank(o)!=Int.MAX_VALUE || o.stage=="empty" })
    }
    fun cacheTime()=prefs.getLong("lastAcquisition",0)
    fun clearCatalog(){ prefs.edit().remove("catalog").apply(); Policies.changed() }
    fun protectedPackages()=followed().map { it.pkg }.toSet()+prefs.getStringSet("protected",emptySet()).orEmpty()
    fun last(o:Offer):String {
        val installed=installed(o.pkg) ?: return ""
        val key="checked:"+o.key
        if(prefs.getLong("at:"+o.key,-1L)!=installed.lastUpdateTime) return ""
        return prefs.getString(key,"").orEmpty().takeUnless{it.startsWith("Held")}.orEmpty()
    }
    fun record(review:Review) {
        val o=review.offer
        prefs.edit().putString("checked:"+o.key,review.report.lineSequence().take(2).joinToString(" • "))
            .putLong("at:"+o.key,installed(o.pkg)?.lastUpdateTime ?: 0L).apply()
    }
    // The catalogue lock can be held during a long server check. Never hold up
    // installer confirmation, UI progress or the next package while waiting for it.
    internal fun markInstalled(pkg:String,sha:String) {
        syncScope.launch {
            synchronized(lock) {
                val prior=rawCache()
                if (prior != null && prior.items.any { it.pkg==pkg && it.revision==sha }) {
                    val next=prior.copy(items=prior.items.map {
                        if(it.pkg==pkg && it.revision==sha)it.copy(issue="Installed file") else it
                    })
                    prefs.edit().putString("catalog",gson.toJson(next)).apply()
                }
                baseline(pkg,prior?.items.orEmpty())
            }
            Policies.changed()
            scheduleSync()
        }
    }
    fun pinned(pkg:String)=prefs.getBoolean("pin:$pkg",false)
    fun skipped(o:Offer)=o.revision in prefs.getStringSet("skips:"+o.pkg,emptySet()).orEmpty() || prefs.getBoolean("skip:${o.key}",false) || prefs.getBoolean("skip:${o.pkg}|${o.publisher}|${o.label}|${o.revision}",false)
    fun resetSkipped(p:String) {
        val edit=prefs.edit().remove("skips:$p")
        prefs.all.keys.filter {it.startsWith("skip:$p|")}.forEach {edit.remove(it)}
        edit.apply()
    }
    fun toggle(key:String) {
        prefs.edit().putBoolean(key,!prefs.getBoolean(key,false)).apply()
        Policies.changed()
        if(key.startsWith("pin:"))scheduleSync()
    }
    fun forgetServer(){
        PrivateSSH.forget()
        prefs.edit().remove("homeLan").remove("upstream2").remove("homeRouter").remove("lanHint").remove("lanClient").remove("lastRoute")
            .remove("syncDigest").remove("syncedBuilds").remove("lastWork").remove("limits").remove("brief3").remove("server").remove("catalog").remove("syncToken").remove("conflict").apply()
        Policies.storeChanges()
    }
    @Suppress("DEPRECATION")
    fun installed(pkg:String)=try { app.packageManager.getPackageInfo(pkg,0) }
        catch (_:PackageManager.NameNotFoundException){null}

    fun browse(url:String):Pair<String,List<Asset>> {
        val ref=Asset.release(url)
        val release=github(ref)
        require(!release.getBoolean("draft") && (ref.tag==null || release.getString("tag_name")==ref.tag))
        val files=release.getJSONArray("assets")
        return release.getString("tag_name") to (0 until files.length()).mapNotNull { index ->
            val row=files.getJSONObject(index)
            if(row.getString("state")!="uploaded") return@mapNotNull null
            val file=row.getString("name")
            runCatching { Asset.parse(ref.copy(file=file).subscription) }.getOrNull()
        }.distinct().sortedBy { it.file.lowercase() }
    }

    private fun describe(o:Offer, previous:Snapshot?):Offer {
        if(o.stage=="monitor")return o.copy(hint="Monitoring only")
        if(o.issue.isNotEmpty() && !o.recoverable) return o
        val pkg=installed(o.pkg) ?: return o.copy(issue="App missing")
        val file=pkg.applicationInfo?.sourceDir?.let(::File)
        if(file!=null && file.length()==o.bytes && hex64.matches(o.revision)) {
            val cacheKey="installed:${o.pkg}"
            val hash=if(prefs.getLong(cacheKey+":at",-1L)==pkg.lastUpdateTime)
                prefs.getString(cacheKey,null) else runCatching { fileHash(file) }.getOrNull()?.also {
                    prefs.edit().putLong(cacheKey+":at",pkg.lastUpdateTime).putString(cacheKey,it).apply()
                }
            if(hash==o.revision) return o.copy(issue="Installed file")
        }
        if(o.remote) return o.copy(hint=when{
            o.code>pkg.code()->"Higher version code • verify APK"
            o.code<pkg.code()->"Lower code • Android may reject this build"
            o.evidence.contains("Repeated build number")->"Rolling build · different file"
            o.evidence.contains("Updated file ·")->"Rebuilt · version code unchanged"
            else->"Same code • verify file"
        })
        val old=previous?.items?.firstOrNull { it.sourceKey==o.sourceKey }
        val hint=when {
            old==null -> "First check • verify version"
            old.revision!=o.revision -> "Asset changed • verify version"
            old.hint.startsWith("Asset changed") -> old.hint
            else -> "Unchanged since last check • verify version"
        }
        return o.copy(hint=hint)
    }

    internal fun manage(command:String):JSONObject {
        val spec=server
        check(enabled && spec.isNotBlank())
        if(command=="manage2" && !prefs.contains("lanHint")) handshake(spec)
        val result=request(spec,command)
        check(spec==server && enabled)
        if(command=="manage2" || command.startsWith("pilot2 ")) synchronized(lock){
            check(spec==server && enabled)
            enrich(result,rawCache())
            if(command.startsWith("pilot2 ") && result.optString("ack")=="saved")scheduleSync()
        }
        return result
    }

    fun ping()=synchronized(lock){
        if(!enabled || server.isBlank())return@synchronized false
        val response=request(server,"profiles2")
        enrich(response,rawCache())
        response.getInt("schema")==2
    }
    // Cache only the parsed record. Never memoize permission or eligibility decisions.
    private var parsed:Pair<String,Snapshot>?=null
    @Synchronized fun rawCache():Snapshot? {
        val text=prefs.getString("catalog",null) ?: run {parsed=null;return null}
        parsed?.let{if(it.first==text)return it.second}
        return gson.fromJson(text,Snapshot::class.java).also {parsed=text to it}
    }
    fun diagnostics():List<String> = buildList {
        prefs.getString("lastWork",null)?.let { raw ->
            val s=JSONObject(raw)
            if(s.has("durationMs")) {
                add("Last server job · ${s.optLong("durationMs")/1000}s · ${s.optInt("rows")} results")
                add("${s.optInt("reused")} reused · ${s.optInt("reassessed")} reassessed · ${s.optInt("deferred")} deferred")
                add("${s.optInt("browser")} browser attempts · ${s.optInt("channels")} channels checked")
            }
        }
        prefs.getString("limits",null)?.let { raw ->
            val s=JSONObject(raw)
            add("Server limits · ${s.optInt("browserAttempts")} browser attempts · ${s.optInt("reserveMiB")} MiB free reserve")
            add("Metadata · ${s.optInt("metadataMiB")} MiB · ${s.optInt("metadataDays")} days")
        }
    }
    private fun catalog(spec:String,hello:JSONObject,token:String,only:String,rockOnly:Boolean,postKey:String):JSONObject {
        if(rockOnly && (only.isBlank() || !hello.optBoolean("recovery") || !hello.optBoolean("rock4") || !Policies.allows(only,"RockMods")))
            throw ImportError("Check RockMods access and update the companion to 3.1.18.")
        if(postKey.isNotEmpty() && (only.isBlank() || rockOnly || !hex64.matches(postKey) ||
            !hello.optBoolean("post4") || !hello.optBoolean("recovery")))
            throw ImportError("Refresh this app and check the companion version before downloading this post.")
        val target=if(only.isBlank())"" else " $only"
        if(!hello.optBoolean("recovery"))
            return request(spec,(if(hello.optBoolean("compact"))"catalog3 " else "catalog2 ")+token+target)
        val id=java.util.UUID.randomUUID().toString().replace("-","")
        return try {
            if(postKey.isNotEmpty())request(spec,"post4 $token $id$target $postKey")
            else request(spec,(if(rockOnly)"rock4" else "catalog4")+" $token $id$target")
        } catch(e:Exception) {
            // A broken stream may have lost the reply. Only read this exact
            // completed check. Never reissue provider work or retry rejection.
            if(!enabled || spec!=server || Thread.currentThread().isInterrupted ||
                e is PrivateSSH.Busy || e is PrivateSSH.Unavailable && e.status>=0 ||
                e !is java.io.IOException && e !is org.json.JSONException) throw e
            try { request(spec,"recover4 $token $id") } catch(_:Exception){ throw e }
        }
    }
    internal fun discoveryAvailable()=prefs.getBoolean("upstream2",false)
    internal fun locateRepo(pkg:String,data:String):JSONObject {
        val spec=server
        check(enabled && discoveryAvailable() && Policies.canDiscover(pkg))
        return request(spec,"upstream2 $data").also{check(enabled && server==spec && Policies.canDiscover(pkg))}
    }
    private fun request(spec:String,cmd:String):JSONObject=PrivateSSH.request(this,spec,cmd){wire ->
        val stream=if(cmd.startsWith("post4 ") || cmd.startsWith("rock4 ") || cmd.startsWith("catalog3 ") || cmd.startsWith("catalog4 ") || cmd.startsWith("recover4 "))java.util.zip.GZIPInputStream(wire) else wire
        val buf=ByteArray(1048577)
        var total=0
        while(total<buf.size) {
            val n=stream.read(buf,total,buf.size-total)
            if(n<0)break
            total+=n
        }
        require(total in 1 until buf.size)
        JSONObject(String(buf,0,total,Charsets.UTF_8)).also {
            require(it.getInt("schema")==2)
            if(cmd.startsWith("profiles") && spec==server){
                val lan=it.optString("homeLan").takeIf(ServerRoute::valid).orEmpty()
                val device=it.optString("homeClient").takeIf(ServerRoute::valid).orEmpty()
                prefs.edit().putString("limits",it.optJSONObject("limits")?.toString())
                    .putString("lastWork",it.optJSONObject("lastCheck")?.toString()).putBoolean("brief3",it.optBoolean("compact"))
                    .putBoolean("upstream2",it.optBoolean("upstream2")).putString("lanHint",lan).putString("lanClient",device).apply()
            }
        }
    }
    private fun handshake(spec:String):JSONObject {
        if(prefs.getBoolean("brief3",false)){
            try{return request(spec,"profiles3")}catch(e:PrivateSSH.Unavailable){
                if(e.status<=0)throw e
            }
        }
        return request(spec,"profiles2")
    }
    val conflict get()=prefs.contains("conflict")
    fun keepLocal(){
        prefs.edit().putString("syncToken",prefs.getString("conflict","")).remove("conflict").apply()
    }
    fun history(pkg:String)=prefs.getString("history:"+pkg,"").orEmpty().lines().filter {it.isNotBlank()}
    private fun sync(spec:String,profiles:Set<String>,links:List<Follow>,eligible:Set<String>?,hello:JSONObject):String {
        val level=hello.optInt("smart")
        val proofs=hello.optJSONArray("compareInstalled")
        val compare=(0 until (proofs?.length()?:0)).map{proofs!!.getString(it)}.toSet()
        val smart=level>=1
        val existing=rawCache()?.items.orEmpty().groupBy{it.pkg}
        val items=JSONObject()
        val builds=mutableSetOf<String>()
        for(p in profiles+links.map {it.pkg}){
            val current=installed(p) ?: continue
            checkInstall(p)
            val chain=Policies.book.rules(p)
            val exclusive=chain.map { Channels.choice(it.exclusive) }.filter { it.isNotEmpty() }.distinct()
            val sources=if(exclusive.size>1 || eligible!=null && p !in eligible)emptyList() else Policies.sources(p).filter { if(p in profiles) it in feeds else it=="Direct asset" }
            val descriptors=org.json.JSONArray()
            if("Direct asset" in sources)for(sub in links.filter {it.pkg==p}){
                val asset=Asset.parse(sub.url)
                val probe=Offer(p,"Direct asset",asset.file,asset.page,"",0,"")
                if(Policies.rank(probe)==Int.MAX_VALUE)continue
                descriptors.put(JSONObject().put("repo",asset.owner+"/"+asset.repo)
                    .put("tag",asset.tag.orEmpty()).put("file",asset.file))
            }
            val skipped=prefs.getStringSet("skips:$p",emptySet()).orEmpty().toList().takeLast(40)
            val row=JSONObject()
            val baseline=baseline(p,existing[p].orEmpty(),compareFile=p in compare && sources.isNotEmpty())
            check(baseline!=null && baseline.at==current.lastUpdateTime && baseline.code==current.code())
            builds+="$p:${baseline.at}"
            if(level>=2){
                val skipVariants=chain.flatMap{it.excludedVariants}.distinct()
                row.put("installedName",current.versionName.orEmpty().take(160))
                    .put("installedVariant",baseline.variant)
                    .put("installedSha",baseline.sha)
                    .put("variantOnly",chain.lastOrNull{it.onlyVariant.isNotBlank()}?.onlyVariant.orEmpty())
                    .put("variantPrefer",chain.lastOrNull{it.preferredVariant.isNotBlank()}?.preferredVariant.orEmpty())
                    .put("variantExclude",org.json.JSONArray(skipVariants))
            }
            if(smart)row.put("behaviour",when(Policies.book.behaviourFor(p)){
                "Monitor"->"monitor"; "Manual"->"manual"; "Pre-download"->"preload"; else->"batch"
            })
            if(Channels.names.isNotEmpty())row.put("individual",true)
            val release=Policies.book.releaseFor(p)
            if(hello.optBoolean("releaseRules") && release!=ReleaseRule())row.put("releaseRule",JSONObject(gson.toJson(release)))
            items.put(p,row.put("links",descriptors).put("sources",org.json.JSONArray(if(!smart && Policies.book.behaviourFor(p)=="Monitor")emptyList() else sources))
                .put("only",exclusive.firstOrNull().orEmpty())
                .put("ignore",org.json.JSONArray(chain.flatMap {it.ignore}.map(Channels::choice).distinct()))
                .put("prefer",Channels.choice(chain.lastOrNull {it.favourite.isNotEmpty()}?.favourite.orEmpty()))
                .put("signer",baseline.signer).put("code",current.code()).put("skip",org.json.JSONArray(skipped.sorted()))
                .put("history",org.json.JSONArray(history(p))))
        }
        val body=JSONObject().put("schema",2).put("base",prefs.getString("syncToken","")).put("items",items)
        if(smart)body.put("device",JSONObject().put("sdk",android.os.Build.VERSION.SDK_INT)
            .put("abi",org.json.JSONArray(android.os.Build.SUPPORTED_ABIS.toList())))
        val prior=body.getString("base")
        val digest=MessageDigest.getInstance("SHA-256").digest(
            (items.toString()+"|"+(body.optJSONObject("device")?.toString()?:"")).toByteArray()).hex()
        if(!conflict && hex64.matches(prior) && hello.optString("token")==prior &&
            hello.optBoolean("syncCurrent") && prefs.getString("syncDigest",null)==digest){
            if(prefs.getStringSet("syncedBuilds",null)!=builds)prefs.edit().putStringSet("syncedBuilds",builds).apply()
            return prior
        }
        // Deduplicate inherited rules only for peers advertising this extension.
        if(hello.optBoolean("releaseRules")){
            val rules=linkedMapOf<String,Int>()
            val table=org.json.JSONArray()
            for(pkg in items.keys()){
                val item=items.getJSONObject(pkg)
                val value=item.optJSONObject("releaseRule")?:continue
                item.put("releaseRule",rules.getOrPut(value.toString()){table.put(value);table.length()-1})
            }
            if(table.length()>0)body.put("releaseTable",table)
        }
        val enc=android.util.Base64.encodeToString(body.toString().toByteArray(),11)
        if(enc.length>48000)throw PolicyLimit()
        check(enabled && !Thread.currentThread().isInterrupted)
        val ack=request(spec,"sync2 $enc")
        val token=ack.getString("token")
        require(hex64.matches(token) && spec==server)
        if(ack.getBoolean("conflict")){
            prefs.edit().putString("conflict",token).apply()
            error("Policy conflict")
        }
        prefs.edit().putString("syncToken",token).putString("syncDigest",digest).putStringSet("syncedBuilds",builds).remove("conflict").apply()
        return token
    }
    fun skip(o:Offer) {
        val key="skips:${o.pkg}"
        val old=prefs.getStringSet(key,emptySet()).orEmpty()
        prefs.edit().remove("skip:${o.pkg}|${o.publisher}|${o.label}|${o.revision}").putBoolean("skip:${o.key}",!skipped(o))
            .putStringSet(key,if(skipped(o))old-o.revision else old+o.revision).apply()
        Policies.changed()
        scheduleSync()
    }
    fun syncRules()=synchronized(lock){
        check(enabled && server.isNotBlank() && !Policies.invalid && !conflict)
        val spec=server
        val capabilities=handshake(spec).also{directory(it)}
        val profiles=capabilities.getJSONArray("packages")
        val packages=(0 until profiles.length()).map{profiles.getString(it)}.toSet()
        Policies.protect(packages)
        sync(spec,packages,followed(),null,capabilities)
    }
    // A short coalesced policy write. No catalogue check or acquisition.
    fun scheduleSync(){
        if(!enabled || server.isBlank())return
        val generation=syncGeneration.incrementAndGet()
        syncScope.launch {
            kotlinx.coroutines.delay(650)
            synchronized(lock){
                if(syncGeneration.get()!=generation || !enabled || server.isBlank() || conflict || Policies.invalid)return@synchronized
                runCatching {syncRules()}.onFailure { android.util.Log.i("APKUpdater","Rules pending next check") }
            }
        }
    }
    fun refresh(only:String="",eligible:Set<String>?=null,rockOnly:Boolean=false,postKey:String=""):Snapshot = synchronized(lock) {
        check(enabled && !Policies.invalid) { "Invalid source rules" }
        val spec=server
        val links=followed()
        val items=mutableListOf<Offer>()
        val errors=mutableListOf<String>()
        val previous=cache()
        val startBook=Policies.book
        val selection=Policies.following
        val enabledBefore=Policies.global()
        if(only.isNotEmpty())items+=previous?.items.orEmpty().filter { it.pkg!=only }
        val responses=mutableMapOf<String,Result<JSONObject>>()
        if(spec.isBlank()) for (sub in links) {
            if(only.isNotEmpty() && sub.pkg!=only || eligible!=null && sub.pkg !in eligible)continue
            val a=Asset.parse(sub.url)
            val probe=Offer(sub.pkg,"GitHub · ${a.owner}/${a.repo}",a.file,a.page,"",0,"",download=a.subscription)
            if(Policies.rank(probe)==Int.MAX_VALUE)continue
            try {
                val release=responses.getOrPut(a.api) { runCatching { github(a) } }.getOrThrow()
                val assets=release.getJSONArray("assets")
                val row=(0 until assets.length()).map { assets.getJSONObject(it) }
                    .single { it.getString("name")==a.file && it.getString("state")=="uploaded" }
                val tag=release.getString("tag_name")
                require(!release.getBoolean("draft") && (a.tag==null || tag==a.tag))
                val date=row.getString("updated_at")
                val size=row.getLong("size")
                val sha=if(row.isNull("digest")) "" else row.getString("digest")
                val revision=assetRevision(sha,row.getLong("id"),date,size)
                items+=Offer(sub.pkg,"GitHub · ${a.owner}/${a.repo}",a.file,a.page,revision,size,date,
                    download=a.download(tag))
            } catch (_:Exception) {
                errors+="${a.file} • missing asset or GitHub unavailable. Check the URL and API limits."
                previous?.items?.filter { it.pkg==sub.pkg && it.origin==a.page && it.label==a.file }
                    ?.forEach { items+=it.copy(issue="Stale • retry GitHub") }
            }
        }
        if(spec.isNotBlank()) try {
            check(enabled && !Thread.currentThread().isInterrupted)
            val hello=handshake(spec).also{directory(it)}
            val profiles=hello.getJSONArray("packages")
            val managed=(0 until profiles.length()).map { profiles.getString(it) }.toSet()
            Policies.protect(managed)
            val token=sync(spec,managed,links,eligible,hello)
            val requested=managed+links.map { it.pkg }
            check(links==followed() && enabled && startBook==Policies.book && selection==Policies.following && enabledBefore.intersect(stores.toSet())==Policies.global().intersect(stores.toSet()) && !Thread.currentThread().isInterrupted)
            val data=if(only.isEmpty() || only in requested)
                catalog(spec,hello,token,only,rockOnly,postKey)
            else JSONObject().put("offers",org.json.JSONArray()).put("errors",org.json.JSONArray()).put("token",token)
            require(data.getString("token")==token)
            data.optJSONObject("lastCheck")?.let { prefs.edit().putString("lastWork",it.toString()).apply() }
            directory(data)
            val missing=data.getJSONArray("errors")
            for(i in 0 until missing.length()) errors+=missing.getString(i).take(140)
            val offers=data.getJSONArray("offers")
            val remote=mutableListOf<Offer>()
            for(i in 0 until offers.length()) try {
                val r=offers.getJSONObject(i)
                val pkg=r.getString("pkg")
                require(pkg in requested)
                if(installed(pkg)==null) continue
                val issue=r.getString("issue")
                if(r.getString("source")=="Direct asset"){
                    require(links.any { it.pkg==pkg && Asset.parse(it.url).let { a->
                        a.page==r.getString("link") && a.file==r.getString("edition")
                    } })
                }
                val link=r.getString("link")
                require(link.isBlank() || link.startsWith("https://"))
                val entry=Offer(pkg,r.getString("source"),r.getString("edition"),link,
                    r.getString("sha"),r.getLong("size"),r.getString("date"),issue,
                    r.getLong("code"),r.getString("version"),cert=r.getString("cert"),stage=r.getString("stage"),evidence=r.getString("evidence"),verification=r.getString("verification"),
                    channel=r.optJSONObject("channel")?.let{gson.fromJson(it.toString(),Channel::class.java)},
                    releaseInfo=r.optJSONObject("releaseInfo")?.let{gson.fromJson(it.toString(),ReleaseMeta::class.java)},serverVariant=r.optString("variant"),predecessor=r.optString("predecessor"),serverState=r.optString("eligibility"),
                    learned=r.optBoolean("learned"),failures=r.optInt("failures"),lastSuccess=r.optLong("lastSuccess"),
                    listing=if(r.getString("source")=="RockMods" && link.startsWith("https://www.rockmods.net/apps/"))
                        r.optJSONObject("listing")?.let{gson.fromJson(it.toString(),ListingInfo::class.java)} else null,
                    retryAfter=r.optLong("retryAfter"),facts=r.optJSONObject("facts")?.let{gson.fromJson(it.toString(),Facts::class.java)})
                if(issue.isBlank() && entry.stage!="monitor")require(hex64.matches(entry.revision) && hex64.matches(entry.cert) &&
                    entry.bytes in 1..629145600 && entry.code>0)
                if(Policies.rank(entry)!=Int.MAX_VALUE)remote+=entry
            } catch(e:Exception) {
                errors+="Listing ${i+1} failed validation (${e.javaClass.simpleName}). Refresh this source."
            }
            for(pkg in requested) if((only.isEmpty() || only==pkg) && remote.none { it.pkg==pkg } && installed(pkg)!=null && Policies.active(pkg))
                remote+=if(errors.isEmpty())Offer(pkg,"Private repository","No release found","","",0,"","No matching listing",stage="empty")
                    else Offer(pkg,"Private repository","Check incomplete","","",0,"","Refresh this app to retry",stage="empty")
            check(spec==server)
            prefs.edit().putStringSet("protected",managed).apply()
            items+=remote
        } catch (error:Exception) {
            errors+=if(error is ImportError)error.explanation else if(error is PrivateSSH.Busy)"${Policies.serverName} is checking another request. Retry when it finishes." else if(error is PolicyLimit)"Too many active subscriptions for one sync. Reduce links or match decisions. Local restrictions retained." else if(conflict)"Policy conflict. Review local policies before replacing server preferences." else transferError(error)
            previous?.items?.filter { it.remote && (only.isEmpty() || it.pkg==only) }?.forEach {
                items+=if(error is PrivateSSH.Busy) it else if(it.recoverable)it.copy(issue="Stale • retry download") else it
            }
        }
        check(!Thread.currentThread().isInterrupted && spec==server && links==followed() && Policies.book==startBook)
        check(enabled)
        val snapshot=Snapshot(if(errors.isNotEmpty() && items.none { it.issue.isBlank() }) previous?.checked ?: 0L else System.currentTimeMillis(),items.distinctBy { it.key+"|"+it.version }.map { describe(it,previous) },errors)
        var learned=false
        snapshot.items.groupBy{it.pkg}.forEach{(p,rows)->
            val before=Policies.baseline(p)
            if(baseline(p,rows)!=before)learned=true
        }
        prefs.edit().putLong("lastAcquisition",snapshot.checked).putBoolean("tracked2",true).putString("catalog",gson.toJson(snapshot)).apply()
        if(learned)scheduleSync()
        Policies.changed()
        snapshot
    }

    fun fetch(o:Offer, target:File, progress:(Long)->Unit):String {
        require(Policies.book.behaviourFor(o.pkg)!="Monitor" && enabled && Policies.rank(o)!=Int.MAX_VALUE && o.actionable && !pinned(o.pkg) && !skipped(o) && cache()?.items?.any { it.key==o.key && it.actionable && it.bytes==o.bytes && it.cert==o.cert }==true)
        fun receive(stream:InputStream):String {
            val sum=MessageDigest.getInstance("SHA-256")
            var total=0L
            val buf=ByteArray(65536)
            target.outputStream().use { output ->
                while(true) {
                    val count=stream.read(buf)
                    if(count<0)break
                    total+=count
                    require(total<=o.bytes && enabled && !Thread.currentThread().isInterrupted && Policies.rank(o)!=Int.MAX_VALUE)
                    output.write(buf,0,count)
                    sum.update(buf,0,count)
                    progress(total)
                }
                output.fd.sync()
            }
            val sha=sum.digest().hex()
            require(total==o.bytes && (sha==o.revision || (!o.remote && o.revision.startsWith("metadata:"))))
            return sha
        }
        if(o.remote){
            val token=prefs.getString("syncToken","").orEmpty()
            if(conflict || !hex64.matches(token)) throw ImportError("Sync source preferences in Settings first.")
            val spec=server
            try {
                return PrivateSSH.request(this,spec,"fetch2 $token ${o.revision}",::receive)
            }catch(e:PrivateSSH.Unavailable){
                if(e.status<=0 || Thread.currentThread().isInterrupted)throw e
                val fresh=refresh(o.pkg)
                val match=fresh.items.firstOrNull {it.key==o.key && it.issue.isEmpty() && it.bytes==o.bytes && it.cert==o.cert}
                    ?:throw ImportError(fresh.problems.firstOrNull() ?: fresh.items.firstOrNull{it.pkg==o.pkg && it.publisher==o.publisher}?.issue?.takeIf{it.isNotBlank()} ?: "Release changed. Check updates to select the latest version.")
                check(spec==server && canSend(match))
                return PrivateSSH.request(this,spec,"fetch2 ${prefs.getString("syncToken","")} ${o.revision}",::receive)
            }
        }
        val a=Asset.parse(o.download)
        require(followed().any { it.pkg==o.pkg && Asset.parse(it.url).let { ref ->
            ref.page==o.origin && ref.file==a.file && ref.owner==a.owner && ref.repo==a.repo } })
        return http.newCall(Request.Builder().url(o.download).build()).execute().use { response ->
            require(response.isSuccessful && response.request.url.isHttps)
            receive(response.body.byteStream())
        }
    }

    companion object {
        private val syncScope=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.IO)
        private val syncGeneration=java.util.concurrent.atomic.AtomicLong()
        private val codec=Gson()
        private val lock=Any()
        val hex64=Regex("[0-9a-f]{64}")
        private val http by lazy { OkHttpClient.Builder().followSslRedirects(false)
            .connectTimeout(12,TimeUnit.SECONDS).readTimeout(40,TimeUnit.SECONDS)
            .callTimeout(6,TimeUnit.MINUTES).build() }
        private fun github(asset:Asset):JSONObject {
            val call=http.newCall(Request.Builder().url(asset.api).header("Accept","application/vnd.github+json").build())
            call.timeout().timeout(22,TimeUnit.SECONDS)
            return call.execute().use {
                require(it.isSuccessful && it.request.url.host=="api.github.com")
                val data=it.peekBody(8_388_609).bytes()
                require(data.size<=8_388_608)
                JSONObject(String(data,Charsets.UTF_8))
            }
        }
    }
}

fun ByteArray.hex():String {
    val digits="0123456789abcdef"
    return buildString(size*2){
        for(byte in this@hex){
            val v=byte.toInt() and 255
            append(digits[v ushr 4]);append(digits[v and 15])
        }
    }
}
fun fileHash(file:File):String {
    val digest=MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { stream ->
        val buf=ByteArray(65536)
        while(true) {
            val count=stream.read(buf)
            if(count<0)break
            digest.update(buf,0,count)
        }
    }
    return digest.digest().hex()
}

package com.apkupdater.tracked

import android.content.Context
import android.content.pm.PackageManager
import java.util.zip.ZipFile
import android.util.Base64
import com.apkupdater.data.ui.AppInstalled
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject

internal fun validRepo(s:String)=s.matches(Regex("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")) && s.split('/').none{it=="." || it==".."}
internal fun githubPath(url:String):String{
    val match=Regex("""(?i)^https://github\.com/([\w.-]+/[\w.-]+)(?:/.*)?$""").matchEntire(url.trim())?:return ""
    return match.groupValues[1].removeSuffix(".git").takeIf(::validRepo).orEmpty()
}
internal data class RepoLead(val repo:String="",val reason:String="",val verified:Boolean=false,val score:Int=0,val filename:String="")
internal object Upstreams {
    private lateinit var app:Context
    private val cache get()=app.getSharedPreferences("release-evidence",0)
    private val lock=Mutex()
    private val gson=PolicyCodec.gson
    fun linked(pkg:String)=Policies.linkedGithub(pkg)
    private fun time()=System.currentTimeMillis()/1000
    fun init(c:Context){app=c.applicationContext}
    private fun put(key:String,value:String){
        if(value.length>48000)return
        if(cache.getString(key,null)!=value)cache.edit().putString(key,value).apply()
    }
    fun record(pkg:String,source:String,items:List<ReleaseMeta>,selected:ReleaseMeta?){
        if(!::app.isInitialized || pkg !in Policies.following || !Policies.allows(pkg,source))return
        val old=Policies.inventoryApp(pkg)?.version.orEmpty()
        val rule=Policies.book.releaseFor(pkg)
        val issues=buildSet {
            if(items.any{it.blocked.startsWith("Repository moved")})add("Repository moved · review mapping")
            else if(items.any{it.blocked.isNotBlank() && it.blocked!="Not a higher Android build"})add("Missing or conflicting assets")
            if(items.any{progression(old,it.version)==1 && rule.reason(it,old)!=null})add("Newer release filtered")
            if(items.isNotEmpty() && selected==null && rule.filters.isNotEmpty() && items.none{rule.reason(it,old)==null})add("Check release filters")
            if(items.filter{it.score>=0 && rule.reason(it,old)==null}.groupBy{it.group}.values.any{g->g.count{it.score==g.maxOf{v->v.score}}>1})add("Ambiguous assets")
            if(items.maxOfOrNull{it.published}?.let{it>0 && time()-it>365*86400L}==true)add("Stale source")
        }
        val samples=(listOfNotNull(selected)+items).distinct().take(20).map{it.copy(group=source+"|"+it.group.ifBlank{it.version},notes=it.notes.take(512),selectedBy=null)}
        put("rows:$pkg:$source",gson.toJson(samples))
        put("health:$pkg:$source",issues.joinToString("|"))
    }
    private val indexes=listOf("F-Droid (Main)","F-Droid (Izzy)")
    private val history=indexes+listOf("GitHub","GitLab","Discovery")
    fun samples(pkg:String)=if(!::app.isInitialized)emptyList() else history.filter{Policies.allows(pkg,it)}.flatMap{
        runCatching{gson.fromJson(cache.getString("rows:$pkg:$it","[]"),Array<ReleaseMeta>::class.java).toList()}.getOrDefault(emptyList())
    }
    fun health(pkg:String):Set<String>{
        if(!::app.isInitialized || pkg !in Policies.following)return emptySet()
        return history.filter{Policies.allows(pkg,if(it=="Discovery")"GitHub" else it)}.flatMap{
            cache.getString("health:$pkg:$it","").orEmpty().split('|').filter(String::isNotBlank)
        }.toSet()
    }
    fun index(pkg:String,source:String,url:String,signed:Boolean){
        if(!::app.isInitialized || !Policies.canDiscover(pkg) || !Policies.allows(pkg,source))return
        val repo=githubPath(url)
        if(validRepo(repo))put("index:$pkg:$source","$repo|$signed|${Policies.inventoryApp(pkg)?.lastUpdateTime}")
        else cache.edit().remove("index:$pkg:$source").apply()
    }
    private fun key(pkg:String):String {
        val stamp=Policies.inventoryApp(pkg)?.lastUpdateTime
        val hints=listOf(cache.getString("package:$pkg",""))+indexes.filter{Policies.allows(pkg,it)}.map{cache.getString("index:$pkg:$it","")}
        return "$stamp|$hints|${Policies.book.apps[pkg]?.upstream}|${Policies.book.apps[pkg]?.declined}|${Evidence.forApp(pkg).sorted()}"
    }
    // Only unresolved, explicitly tracked packages are inspected. Never read application data.
    private fun projectUrl(pkg:String):String {
        if(!Policies.canDiscover(pkg))return ""
        val a=Policies.inventoryApp(pkg)?:return ""
        val slot="package:$pkg"
        val stored=cache.getString(slot,null)
        if(stored?.substringBefore('|')==a.lastUpdateTime.toString())return stored.substringAfter('|')
        val result=runCatching {
            val info=app.packageManager.getApplicationInfo(pkg,PackageManager.GET_META_DATA)
            val meta=info.metaData
            val urls=meta?.keySet().orEmpty().filter{it.contains(Regex("(?i)project|repository|source|homepage"))}
                .mapNotNull{meta?.getString(it)?.let(::githubPath)}.filter(::validRepo).distinct()
            if(urls.size==1)return@runCatching urls.single()
            if("MODULE" in Evidence.forApp(pkg))ZipFile(info.sourceDir).use{zip->
                val prop=zip.getEntry("module.prop")?:zip.getEntry("assets/module.prop")
                if(prop!=null && prop.size in 1..8192)zip.getInputStream(prop).bufferedReader().useLines{seq->
                    val address=seq.firstOrNull{it.startsWith("updateJson=")}?.substringAfter('=')?.trim().orEmpty()
                    return@runCatching githubPath(address.replace("https://raw.githubusercontent.com/","https://github.com/"))
                }
            }
            ""
        }.getOrDefault("")
        if(Policies.canDiscover(pkg))put(slot,"${a.lastUpdateTime}|$result")
        return result
    }
    private fun local(pkg:String):List<RepoLead>{
        val stamp=Policies.inventoryApp(pkg)?.lastUpdateTime
        val ref=cache.getString("package:$pkg",null).orEmpty()
        val project=ref.substringAfter('|',"")
        val extra=if(ref.substringBefore('|')==stamp.toString() && validRepo(project))
            listOf(RepoLead(project,"APK project metadata",false,65)) else emptyList()
        return extra+indexes.filter{Policies.allows(pkg,it)}.mapNotNull{src->
            val d=cache.getString("index:$pkg:$src",null)?.split('|')?:return@mapNotNull null
            if(d.size!=3 || d[2]!=stamp.toString() || !validRepo(d[0]))return@mapNotNull null
            val signed=d[1]=="true"
            RepoLead(d[0],src+if(signed)" · exact package and signing key" else " · package only",false,if(signed)70 else 45)
        }
    }
    fun leads(pkg:String):List<RepoLead>{
        if(!::app.isInitialized || !Policies.canDiscover(pkg))return emptyList()
        val dismissed=Policies.book.apps[pkg]?.declined.orEmpty()
        val remote=if(cache.getString("key:$pkg",null)==key(pkg) && cache.getLong("until:$pkg",0)>time())runCatching{
            gson.fromJson(cache.getString("leads:$pkg","[]"),Array<RepoLead>::class.java).toList()
        }.getOrDefault(emptyList()) else emptyList()
        return (remote+local(pkg)).filter{validRepo(it.repo) && it.repo.lowercase() !in dismissed}
            .sortedByDescending{it.score}.distinctBy{it.repo.lowercase()}
    }
    fun confirmed(pkg:String):String {
        if(Evidence.forApp(pkg).any{it in setOf("MOD","FORK")} || Policies.baseline(pkg)?.variant?.isNotBlank()==true ||
            Policies.book.rules(pkg).any{it.preferredVariant.isNotEmpty() || it.onlyVariant.isNotEmpty()})return ""
        return leads(pkg).singleOrNull{it.verified && assetFamily(it.filename).isNotBlank()}?.repo.orEmpty()
    }
    fun pending(pkg:String){
        if(!::app.isInitialized || !Policies.canDiscover(pkg))return
        CoroutineScope(SupervisorJob()+Dispatchers.IO).launch {
            val item=Policies.inventoryApp(pkg)?:return@launch
            discover(listOf(item))
        }
    }
    suspend fun discover(apps:List<AppInstalled>)=withContext(Dispatchers.IO){
        if(!::app.isInitialized || !lock.tryLock())return@withContext
        try{
            val store=Tracked(app)
            val online=store.enabled && store.server.isNotBlank() && store.discoveryAvailable()
            val existing=store.followed().map{it.pkg}.toSet()
            val unresolved=apps.filter{it.packageName !in existing && !it.disabled && Policies.canDiscover(it.packageName)}
                .sortedByDescending{local(it.packageName).isNotEmpty()}
            var budget=2
            for(a in unresolved){
                ensureActive()
                val pkg=a.packageName
                if(!Policies.canDiscover(pkg) || linked(pkg).isNotBlank() || !validPackage(pkg))continue
                projectUrl(pkg)
                if(!online)continue
                val snapshot=key(pkg)
                if(cache.getString("key:$pkg",null)==snapshot && cache.getLong("until:$pkg",0)>time())continue
                val rule=Policies.book.apps[pkg]
                val hints=local(pkg)
                val alone=rule?.upstream.orEmpty()
                val signals=Evidence.forApp(pkg)
                val hook=signals.any{it in setOf("HOOK","VECTOR_ON","VECTOR_OFF")}
                val open=signals.any{it in setOf("OPEN","INDEX","PROJECT")} || pkg.startsWith("io.github.")
                val module=signals.any{it in setOf("MODULE","MAGISK_ON","MAGISK_OFF")}
                if(hints.isEmpty() && alone.isEmpty() && !open && !hook && !module && rule?.declined.isNullOrEmpty() && !cache.contains("leads:$pkg"))continue
                val exact=Policies.baseline(pkg)?.takeIf{it.at==a.lastUpdateTime}
                val installed=exact?.sha?.takeIf{it.isNotEmpty()}?:if(hints.isNotEmpty() && a.signatureSha256.isNotBlank())
                    runCatching{
                        val apk=java.io.File(app.packageManager.getApplicationInfo(pkg,0).sourceDir)
                        if(apk.length() in 1L..33554432L)store.baseline(pkg,emptyList(),true)?.sha.orEmpty() else ""
                    }.getOrDefault("") else ""
                val payload=JSONObject().put("pkg",pkg).put("enabled",true).put("tracked",true)
                    .put("repo",alone).put("exclude",org.json.JSONArray(rule?.declined.orEmpty().toList()))
                    .put("hint",hints.firstOrNull()?.repo.orEmpty()).put("hook",hook).put("public",open)
                    .put("installed",installed)
                    .put("signer",a.signatureSha256.lowercase().replace(":",""))
                if(!Policies.canDiscover(pkg) || key(pkg)!=snapshot)continue
                val result=try{runInterruptible { store.locateRepo(pkg,Base64.encodeToString(payload.toString().toByteArray(),11)) }}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){break}
                if(!Policies.canDiscover(pkg) || key(pkg)!=snapshot)continue
                val rows=result.rows("leads").map{
                    RepoLead(it.getString("repo"),it.getString("reason").take(180),it.optBoolean("verified"),it.optInt("score"),it.optString("filename").take(220))
                }.filter{validRepo(it.repo)}
                cache.edit().putString("key:$pkg",snapshot).putString("leads:$pkg",gson.toJson(rows))
                    .putString("health:$pkg:Discovery",result.optString("notice").take(110))
                    .putLong("until:$pkg",time()+result.optInt("ttl",3600).coerceIn(300,604800)).apply()
                if(--budget<=0)break
            }
        }finally{lock.unlock()}
    }
}

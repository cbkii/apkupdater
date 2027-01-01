package com.apkupdater.tracked

import android.content.Context
import android.content.pm.PackageManager
import com.google.gson.Gson
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class Follow(val pkg:String, val url:String)
data class Offer(
    val pkg:String, val publisher:String, val label:String, val origin:String,
    val revision:String, val bytes:Long, val date:String, val issue:String="",
    val code:Long=0, val version:String="", val download:String="", val cert:String="", val hint:String=""
) {
    val remote get() = download.isEmpty()
    val sourceKey get() = "$pkg|$publisher|$label|$origin"
    val key get() = "$sourceKey|$revision"
}
data class Snapshot(val checked:Long, val items:List<Offer>, val problems:List<String>)

class Tracked(context:Context) {
    val app=context.applicationContext
    private val prefs=app.getSharedPreferences("tracked",Context.MODE_PRIVATE)
    private val gson get()=codec
    val scheduled get()=prefs.getBoolean("schedule",false)
    var server:String
        get()=prefs.getString("server","").orEmpty()
        set(v) { prefs.edit().putString("server",v).apply() }
    fun followed()=gson.fromJson(prefs.getString("links","[]"),Array<Follow>::class.java).toList()
    fun follow(links:List<Follow>) {
        prefs.edit().putString("links",gson.toJson(links.distinct())).apply()
        clearCatalog()
    }
    fun cache():Snapshot? = prefs.getString("catalog",null)?.let { gson.fromJson(it,Snapshot::class.java) }
    fun clearCatalog()=prefs.edit().remove("catalog").apply()
    fun protectedPackages()=followed().map { it.pkg }.toSet()+prefs.getStringSet("protected",emptySet()).orEmpty()
    fun last(o:Offer):String {
        val installed=installed(o.pkg) ?: return ""
        val key="checked:"+o.key
        if(prefs.getLong("at:"+o.key,-1L)!=installed.lastUpdateTime) return ""
        return prefs.getString(key,"").orEmpty()
    }
    fun record(review:Review) {
        val o=review.offer
        prefs.edit().putString("checked:"+o.key,review.report.lineSequence().take(2).joinToString(" • "))
            .putLong("at:"+o.key,installed(o.pkg)?.lastUpdateTime ?: 0L).apply()
    }
    fun pinned(pkg:String)=prefs.getBoolean("pin:$pkg",false)
    fun skipped(o:Offer)=prefs.getBoolean("skip:${o.key}",false)
    fun toggle(key:String) = prefs.edit().putBoolean(key,!prefs.getBoolean(key,false)).apply()
    fun forgetServer(){
        PrivateSSH.forget()
        prefs.edit().remove("server").remove("catalog").remove("protected").apply()
    }
    @Suppress("DEPRECATION")
    fun installed(pkg:String)=try { app.packageManager.getPackageInfo(pkg,0) }
        catch (_:PackageManager.NameNotFoundException){null}

    fun browse(url:String):List<Asset> {
        val ref=Asset.release(url)
        val release=github(ref)
        require(!release.getBoolean("draft") && (ref.tag==null || release.getString("tag_name")==ref.tag))
        val files=release.getJSONArray("assets")
        return (0 until files.length()).mapNotNull { index ->
            val row=files.getJSONObject(index)
            if(row.getString("state")!="uploaded") return@mapNotNull null
            val file=row.getString("name")
            runCatching { Asset.parse(ref.copy(file=file).subscription) }.getOrNull()
        }.distinct().sortedBy { it.file.lowercase() }
    }

    private fun describe(o:Offer, previous:Snapshot?):Offer {
        if(o.issue.isNotEmpty()) return o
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
        if(o.remote) return o.copy(hint=if(o.code>pkg.code()) "Higher version code • verify APK" else "Same code • verify file")
        val old=previous?.items?.firstOrNull { it.sourceKey==o.sourceKey }
        val hint=when {
            old==null -> "First check • verify version"
            old.revision!=o.revision -> "Asset changed • verify version"
            old.hint.startsWith("Asset changed") -> old.hint
            else -> "Unchanged since last check • verify version"
        }
        return o.copy(hint=hint)
    }

    fun refresh():Snapshot = synchronized(lock) {
        val spec=server
        val links=followed()
        val items=mutableListOf<Offer>()
        val errors=mutableListOf<String>()
        val previous=cache()
        val responses=mutableMapOf<String,Result<JSONObject>>()
        for (sub in links) {
            val a=Asset.parse(sub.url)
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
            val data=PrivateSSH.request(spec,"catalog"){ stream ->
                val buf=ByteArray(1048577)
                var total=0
                while(total<buf.size) {
                    val n=stream.read(buf,total,buf.size-total)
                    if(n<0) break
                    total+=n
                }
                require(total in 1 until buf.size)
                JSONObject(String(buf,0,total,Charsets.UTF_8))
            }
            require(data.getInt("schema")==1)
            val profiles=data.getJSONArray("packages")
            val managed=(0 until profiles.length()).map { profiles.getString(it) }.toSet()
            val missing=data.getJSONArray("errors")
            for(i in 0 until missing.length())errors+="${missing.getString(i)} unavailable • retry later"
            val offers=data.getJSONArray("offers")
            val remote=mutableListOf<Offer>()
            for(i in 0 until offers.length()) {
                val r=offers.getJSONObject(i)
                val pkg=r.getString("pkg")
                require(pkg in managed)
                if(installed(pkg)==null) continue
                val issue=r.getString("issue")
                val link=r.getString("link")
                require(link.isBlank() || link.startsWith("https://"))
                val entry=Offer(pkg,r.getString("source"),r.getString("edition"),link,
                    r.getString("sha"),r.getLong("size"),r.getString("date"),issue,
                    r.getLong("code"),r.getString("version"),cert=r.getString("cert"))
                if(issue.isBlank())require(hex64.matches(entry.revision) && hex64.matches(entry.cert) &&
                    entry.bytes in 1..629145600 && entry.code>0)
                remote+=entry
            }
            for(pkg in managed) if(remote.none { it.pkg==pkg } && installed(pkg)!=null)
                remote+=Offer(pkg,"Private repository","No release found","","",0,"","No matching listing")
            check(spec==server)
            prefs.edit().putStringSet("protected",managed).apply()
            items+=remote
        } catch (_:Exception) {
            errors+="Private repository unavailable. Check Tailscale, pairing and repository status."
            previous?.items?.filter { it.remote }?.forEach { items+=it.copy(issue="Stale • retry repository") }
        }
        check(spec==server && links==followed())
        val snapshot=Snapshot(System.currentTimeMillis(),items.distinctBy { it.key+"|"+it.version }.map { describe(it,previous) },errors)
        prefs.edit().putString("catalog",gson.toJson(snapshot)).apply()
        snapshot
    }

    fun fetch(o:Offer, target:File, progress:(Long)->Unit):String {
        require(o.issue.isBlank() && !pinned(o.pkg) && !skipped(o) && cache()?.items?.any { it.key==o.key && it.issue.isEmpty() && it.bytes==o.bytes && it.cert==o.cert }==true)
        fun receive(stream:InputStream):String {
            val sum=MessageDigest.getInstance("SHA-256")
            var total=0L
            val buf=ByteArray(65536)
            target.outputStream().use { output ->
                while(true) {
                    val count=stream.read(buf)
                    if(count<0)break
                    total+=count
                    require(total<=o.bytes)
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
        if(o.remote)return PrivateSSH.request(server,"fetch ${o.revision}",::receive)
        val a=Asset.parse(o.download)
        require(followed().any { it.pkg==o.pkg && Asset.parse(it.url).let { ref ->
            ref.page==o.origin && ref.file==a.file && ref.owner==a.owner && ref.repo==a.repo } })
        return http.newCall(Request.Builder().url(o.download).build()).execute().use { response ->
            require(response.isSuccessful && response.request.url.isHttps)
            receive(response.body.byteStream())
        }
    }

    companion object {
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

fun ByteArray.hex()=joinToString("") { "%02x".format(it.toInt() and 255) }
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

package com.apkupdater.tracked

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import com.apkupdater.data.ui.AppInstalled
import java.util.zip.ZipFile

/** No extra repository requests. Only exact, installed package IDs enter this private cache.
 * Local signals expire on package change. Repository matches expire independently. */
object Evidence {
    private val github by lazy { com.apkupdater.data.github.GitHubApps.groupBy{it.packageName} }
    private val gitlab by lazy { com.apkupdater.data.gitlab.GitLabApps.map{it.packageName}.toSet() }
    private var cache:SharedPreferences?=null
    @Volatile private var current:Map<String,Set<String>> = emptyMap()
    fun forApp(pkg:String)=current[pkg].orEmpty()

    @Synchronized fun init(context:Context) {
        val prefs=context.getSharedPreferences("classification1",0)
        LocalScan.load(context)
        cache=prefs
        current=combine(prefs)
    }
    private fun combine(prefs:SharedPreferences):Map<String,Set<String>> {
        val out=mutableMapOf<String,MutableSet<String>>()
        val now=System.currentTimeMillis()
        for((key,entry) in prefs.all){
            val values=(entry as? String)?.split('|') ?: continue
            if(values.size!=3)continue
            val origin=key.substringBefore(':')
            if(origin!="device" && now-(values.first().toLongOrNull()?:0) !in 0L..2592000000L)continue
            val pkg=key.substringAfter(':')
            val installed=prefs.getString("device:$pkg",null)?.substringBefore('|')?:continue
            if(origin!="device" && values[1]!=installed)continue
            if(values.last().isNotBlank())out.getOrPut(pkg){mutableSetOf()}.addAll(values.last().split(','))
        }
        LocalScan.snapshot.value?.matches?.forEach { (pkg,match)->
            if(prefs.getString("device:$pkg",null)?.substringBefore('|')==match.stamp.toString())
                out.getOrPut(pkg){mutableSetOf()}.addAll(match.at(now))
        }
        return out
    }
    private fun publish(prefs:SharedPreferences) {
        val next=combine(prefs)
        if(next!=current){current=next;Policies.changed()}
    }
    @Synchronized fun localChanged(){
        cache?.let { publish(it) }
        Policies.changed()
    }

    @Synchronized fun catalogue(source:String,checked:Map<String,Long>,hits:Map<String,Set<String>>){
        val prefs=cache?:return
        val edit=prefs.edit()
        val now=System.currentTimeMillis()
        for((pkg,stamp) in checked){
            if(prefs.getString("device:$pkg",null)?.substringBefore('|')!=stamp.toString())continue
            val key="$source:$pkg"
            val flags=hits[pkg].orEmpty().sorted().joinToString(",")
            val old=prefs.getString(key,null)
            if(flags.isEmpty()){if(old!=null)edit.remove(key)}
            else if(old?.substringAfter('|')!="$stamp|$flags" || now-(old.substringBefore('|').toLongOrNull()?:0)>86400000L)
                edit.putString(key,"$now|$stamp|$flags")
        }
        edit.apply()
        publish(prefs)
    }

    internal fun markers(zip:ZipFile):Set<String> = buildSet {
        fun has(name:String)=zip.getEntry(name)?.let{!it.isDirectory && it.size>0}==true
        if(has("META-INF/xposed/java_init.list") || has("META-INF/xposed/native_init.list") ||
            has("assets/xposed_init"))add("HOOK")
        if(has("assets/revanced_patches.json") || has("assets/revanced/patches.json"))add("MOD")
        if(has("assets/module.prop") || has("module.prop")){
            val entry=zip.getEntry("assets/module.prop")?:zip.getEntry("module.prop")
            if(entry.size in 1..8192){
                val keys=zip.getInputStream(entry).bufferedReader().useLines{lines->
                    lines.take(100).filter{it.contains('=') && it.substringAfter('=').isNotBlank()}
                        .map{it.substringBefore('=')}.toSet()
                }
                if(keys.containsAll(listOf("id","versionCode","name")))add("MODULE")
            }
        }
    }

    @Synchronized fun inventory(packages:List<PackageInfo>,apps:List<AppInstalled>,offers:List<Offer>){
        val prefs=cache?:return
        val edit=prefs.edit()
        val byPackage=apps.associateBy{it.packageName}
        val releases=offers.groupBy{it.pkg}
        prefs.all.keys.filter{it.substringAfter(':') !in byPackage}.forEach { edit.remove(it) }
        packages.forEach { info->
            val pkg=info.packageName
            val app=byPackage[pkg]?:return@forEach
            val metadata=info.applicationInfo?.metaData
            val old=prefs.getString("device:$pkg",null)
            val stamp=info.lastUpdateTime.toString()
            val markers=if(old?.substringBefore('|')==stamp)old.substringAfter('|').substringBefore('|')
            else if(app.system && !app.updatedSystem)""
            else runCatching { ZipFile(requireNotNull(info.applicationInfo?.sourceDir)).use{markers(it)}.joinToString(",") }.getOrDefault("")
            val facts=buildSet {
                if(markers.isNotBlank())addAll(markers.split(','))
                if(app.system)add("SYSTEM")
                if(pkg in github || pkg in gitlab)add("GIT")
                if(metadata?.getBoolean("xposedmodule")==true)add("HOOK")
                if(info.requestedPermissions?.contains("android.permission.ACCESS_SUPERUSER")==true)add("ROOT")
                if(app.installer in setOf("com.android.vending","com.amazon.venezia","org.fdroid.fdroid") ||
                    app.installedFrom in stores)add("STORE")
                val base=Policies.baseline(pkg)
                if(base!=null && base.at==info.lastUpdateTime && base.sha.isNotEmpty() && base.signer.isNotEmpty()){
                    for(o in releases[pkg].orEmpty().filter{it.revision==base.sha && it.cert==base.signer}){
                        if(o.provider=="Mod asset" || o.facts?.markers.orEmpty().any{it.contains("revanced",true)})add("MOD")
                        if(o.provider=="Project")add("PROJECT")
                        if(o.provider=="Project" && o.origin.startsWith("https://f-droid.org/"))add("INDEX")
                        if(o.origin.startsWith("https://github.com/")){
                            val repo=o.origin.removePrefix("https://github.com/").split('/')
                            val known=github[pkg].orEmpty().filter{it.repo.equals(repo.getOrNull(1),true)}
                            if(known.isNotEmpty() && known.none{it.user.equals(repo.first(),true)})add("FORK")
                        }
                        if(o.origin.startsWith("https://github.com/Xposed-Modules-Repo/",true))add("HOOK")
                    }
                }
            }
            val row="$stamp|$markers|"+facts.sorted().joinToString(",")
            if(row!=old)edit.putString("device:$pkg",row)
        }
        edit.apply()
        publish(prefs)
    }
}

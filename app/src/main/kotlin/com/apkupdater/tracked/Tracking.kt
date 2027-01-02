package com.apkupdater.tracked

import com.apkupdater.data.ui.AppInstalled
import com.apkupdater.prefs.Prefs

internal fun Prefs.providerPrefs()=mapOf(
    "GitHub" to useGitHub,"GitLab" to useGitLab,"F-Droid (Main)" to useFdroid,"F-Droid (Izzy)" to useIzzy,
    "ApkMirror" to useApkMirror,"ApkPure" to useApkPure,"Play" to usePlay,
    "Aptoide" to useAptoide,"RuStore" to useRuStore,"AppGallery" to useAppGallery
)

internal fun initialTracking(explicit:Collection<String>,ignored:Collection<String>) =
    explicit.filterTo(mutableSetOf()){it.isNotBlank()} - ignored.toSet()
internal fun changeTracking(old:Set<String>,targets:Set<String>,track:Boolean) =
    if(track) old+targets else old-targets

data class AppFilter(
    val tracked:Boolean?=null, val system:Boolean?=null, val disabled:Boolean=false,
    val store:Boolean=false, val source:String="", val policy:String=""
){
    fun matches(app:AppInstalled,query:String,allowed:List<String>,tags:Set<String>):Boolean {
        val text=query.trim()
        return (tracked==null || tracked!=app.ignored) && (system==null || system==app.system) &&
            (!disabled || app.disabled) && (!store || app.installer=="com.android.vending" || app.installer.startsWith("com.amazon")) &&
            (source.isEmpty() || source in allowed) && (policy.isEmpty() || policy in tags) &&
            (text.isEmpty() || app.name.contains(text,true) || app.packageName.contains(text,true))
    }
}
fun orderMove(list:List<String>,source:String,by:Int):List<String>{
    val from=list.indexOf(source)
    if(from<0 || from+by !in list.indices)return list
    return list.toMutableList().apply {removeAt(from);add(from+by,source)}
}
fun Rule.inheritSources()=copy(preferredSource="",onlySource="",mode="inherit",allow=emptySet(),deny=emptySet(),order=emptyList(),sourceOverrides=emptySet())
fun Book.withSwitch(pkg:String,source:String,on:Boolean,managed:Boolean):Book{
    val r=apps[pkg]?:Rule()
    val allowed=sources(pkg,managed)
    if((source in allowed)==on)return this
    val next=when{
        !on -> r.copy(deny=r.deny+source,sourceOverrides=r.sourceOverrides-source)
        else -> {
            val simple=r.copy(deny=r.deny-source,allow=r.allow+source)
            if(source in copy(apps=apps+(pkg to simple)).sources(pkg,managed))simple
            else r.copy(mode="selected",allow=allowed.toSet()+source,deny=r.deny-source)
        }
    }
    return copy(apps=apps+(pkg to next))
}
fun Book.resetSources(packages:Set<String>):Book{
    val next=apps.toMutableMap()
    packages.forEach { pkg ->
        val rule=next[pkg]?.inheritSources() ?: return@forEach
        if(rule==Rule())next.remove(pkg) else next[pkg]=rule
    }
    return copy(apps=next)
}


// Called only for explicit actions in the app-first editor. Changing a priority,
// restoring a backup or discovering a new profile never creates an exception.
fun Book.editSources(targets:Set<String>,source:String,on:Boolean,managed:Set<String>):Book{
    val changes=targets.mapNotNull {pkg->
        val old=apps[pkg]?:Rule()
        if((source in sources(pkg,pkg in managed))==on)return@mapNotNull null
        val next=if(on)old.copy(
            sourceOverrides=old.sourceOverrides+source,deny=old.deny-source,
            onlySource=old.onlySource.takeIf{it==source}.orEmpty(),
            exclusive=old.exclusive.takeIf{it.substringBefore("|")==source}.orEmpty()
        ) else old.copy(deny=old.deny+source,sourceOverrides=old.sourceOverrides-source)
        pkg to next
    }.toMap()
    return copy(apps=apps+changes)
}

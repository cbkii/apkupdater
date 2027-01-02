package com.apkupdater.tracked

import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

data class Channel(
    val key:String="", val family:String="", val name:String="",val title:String="",val username:String="",
    val pilotPkg:String="",val fallbackFor:String="", val post:String="",val published:Long=0,val original:String="",val originalPost:String="",
    val advertised:String="",val location:String="",val advertisedVersion:String?=null,val build:String?=null,
    val advertisedMB:String?=null, val sizeLabel:String?=null, val attachmentBytes:Long=0,
    val architectures:List<String>?=null, val requestKey:String?=null
){
    val display get()=if(username.isBlank() || name=="@$username")name else "$name · @$username"
}
data class Facts(val permissions:List<String> = emptyList(),val components:Int=0,val abi:List<String> = emptyList(),
    val schemes:List<String> = emptyList(),val sdk:Int=0,val embedded:Int=0,val markers:List<String> = emptyList(),
    val versions:List<String> = emptyList())
val Offer.sourceTitle:String get()=channel?.let{ Channels.names[it.key]?.display ?: it.display } ?: when {
    origin.startsWith("https://github.com/")->"GitHub · "+origin.removePrefix("https://github.com/").substringBefore('/')
    provider.startsWith("tg:")->displayName(provider)
    else->displayName(publisher)
}
val Offer.editionName:String get()=channel?.advertised?.takeIf{it.isNotBlank()} ?: label.takeUnless {
    it=="Broadcast" || it=="Approved release channel" } ?: "Edition unconfirmed"
val Offer.post:String get()=channel?.post?.takeIf{it.matches(Regex("https://t[.]me/(?:c/[0-9]+|[A-Za-z0-9_]+)/[0-9]+"))} ?: ""
val Offer.publication:String get()=channel?.published?.takeIf{it>0}?.let {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(Date(it*1000))
} ?: runCatching {
    val time=java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss",java.util.Locale.ROOT).apply{
        timeZone=java.util.TimeZone.getTimeZone("UTC")
    }.parse(date)!!
    val days=(System.currentTimeMillis()-time.time)/86400000
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(time)+when{
        days>0->" · $days d ago"
        days==0L->" · <1 d"
        else->""
    }
}.getOrDefault(date)

object Channels {
    @Volatile var names:Map<String,Channel> = emptyMap()
        private set
    fun read(raw:String){
        val all=PolicyCodec.gson.fromJson(raw,Array<Channel>::class.java).toList()
        require(all.size<=80 && all.map{it.key}.distinct().size==all.size)
        require(all.all {it.key.matches(Regex("tg:[0-9]{1,20}")) && it.family in legacyFeeds && it.name.isNotBlank()})
        names=all.associateBy{it.key}
    }
    fun expand(list:Collection<String>):List<String> = list.flatMap {s->
        val found=names.values.filter{it.family==s}.map{it.key}
        when{
            found.isEmpty()->listOf(s)
            s=="RockMods"->listOf(s)+(found-list.toSet())
            else->found-list.toSet()
        }
    }.distinct()
    fun notice(text:String):String {
        val key=text.substringBefore(" · ")
        if(key!="Other Telegram" && key!="Telegram")return text
        val found=names.values.filter{it.family==key}
        return if(found.isEmpty())text else found.joinToString{it.display}+text.removePrefix(key)
    }
    fun choice(value:String):String{
        val key=value.substringBefore("|")
        val child=names.values.singleOrNull{it.family==key && key in listOf("Telegram","Other Telegram")}
        return if(child!=null)"${child.key}|Broadcast|" else value
    }
    fun valid(s:String)=s in legacyFeeds || s in stores || s.matches(Regex("tg:[0-9]{1,20}"))
}
fun Tracked.directory(raw:JSONObject){
    val data=raw.optJSONArray("channels")?:return
    val text=data.toString()
    val prefs=app.getSharedPreferences("tracked",0)
    if(text!=prefs.getString("channels5","")){
        Channels.read(text)
        prefs.edit().putString("channels5",text).apply()
        Policies.storeChanges(false)
        Policies.changed()
    }
}
fun Tracked.enrich(raw:JSONObject,snapshot:Snapshot?):Snapshot? {
    directory(raw)
    if(snapshot==null)return null
    val entries=raw.optJSONArray("annotations")?:return snapshot
    val list=(0 until entries.length()).map{entries.getJSONObject(it)}
    val items=snapshot.items.map {o->
        val e=list.singleOrNull{it.optString("sha")==o.revision && it.optString("pkg")==o.pkg && it.optString("link")==o.origin &&
            (o.revision.isNotBlank() || o.version.isNotBlank() && o.version==it.optString("version"))}
            ?:return@map o
        o.copy(listing=if(o.publisher=="RockMods" && o.origin.startsWith("https://www.rockmods.net/apps/"))
            e.optJSONObject("listing")?.let{PolicyCodec.gson.fromJson(it.toString(),ListingInfo::class.java)}?:o.listing else o.listing,
            channel=e.optJSONObject("channel")?.let{PolicyCodec.gson.fromJson(it.toString(),Channel::class.java)}?:o.channel,
            facts=e.optJSONObject("facts")?.let{PolicyCodec.gson.fromJson(it.toString(),Facts::class.java)}?:o.facts)
    }
    if(items==snapshot.items)return snapshot
    val next=snapshot.copy(items=items)
    app.getSharedPreferences("tracked",0).edit().putString("catalog",PolicyCodec.gson.toJson(next)).apply()
    Policies.changed()
    return next
}

package com.apkupdater.tracked

import java.util.Locale
import java.util.TimeZone

internal val trains=listOf("Installed","Stable","Beta","RC","Alpha","Nightly","Canary","Custom")
internal val strategies=listOf("Latest compatible","Publisher latest","Previous release","Previous minor","Lag","Exact version")
internal val sorts=listOf("Version","Publication","Asset date","Source order")
internal val fields=listOf("Title","Tag","Notes","Version","Filename","Edition","Architecture","Flavour")

data class ReleaseFilter(val field:String="Filename",val text:String="",val exclude:Boolean=false,val regex:Boolean=false){
    fun pattern():Regex {
        require(field in fields && text.isNotBlank() && text.length<=100 && text.none(Char::isISOControl))
        if(!regex)return Regex(Regex.escape(text),RegexOption.IGNORE_CASE)
        // A small portable subset. No groups, backreferences or large repetition counts.
        require(text.all{it.code in 32..126} && text.none{it in "(){}|"} &&
            !Regex("""\\[0-9A-Za-z]""").containsMatchIn(text) && text.count{it in "*+?"}<=1)
        return Regex(text,RegexOption.IGNORE_CASE)
    }
}

data class ReleaseRule(
    val channel:String="Installed",val custom:String="",val strategy:String="Latest compatible",
    val lag:Int=1,val pin:String="",val branch:String="",val minimum:String="",val maximum:String="",
    val days:Int=0,val deferUntil:Long=0,val sort:String="Version",val fallback:Boolean=true,
    val filters:List<ReleaseFilter> = emptyList()
){
    fun validate(){
        require(channel in trains && strategy in strategies && sort in sorts)
        require(lag in 1..30 && days in 0..365 && deferUntil in 0..4102444800L)
        require(custom.length<=40 && custom.none(Char::isISOControl) && (channel!="Custom" || custom.isNotBlank()))
        require(branch.isEmpty() || branch.matches(Regex("""\d{1,12}(?:\.\d{1,12}){0,6}""")))
        for(s in listOf(minimum,maximum,pin))require(s.isEmpty() || s.length<=60 && s.none(Char::isISOControl) && versionParts(s)!=null)
        require(strategy!="Exact version" || pin.isNotEmpty())
        require(minimum.isEmpty() || maximum.isEmpty() || compareNumbers(minimum,maximum)?.let{it>=0}==true)
        require(filters.size<=8)
        filters.forEach{it.pattern()}
    }
    fun summary()=listOf(channel.takeUnless{it=="Custom"}?:custom,
        when(strategy){"Exact version"->pin;"Lag"->"$lag releases behind";else->strategy},
        branch.takeIf{it.isNotEmpty()}?.plus(".x"),if(days>0)"$days d minimum" else null,
        if(deferUntil>System.currentTimeMillis()/1000)"Deferred" else null,
        if(filters.isNotEmpty())"${filters.size} filters" else null).filterNotNull().joinToString(" · ")
}

internal fun ReleaseRule.friendly():String {
    val channelName=when(channel){"Installed"->"My current edition";"Custom"->custom;else->channel}
    val summary=mutableListOf(if(strategy=="Latest compatible")"Latest for ${channelName.replaceFirstChar { it.lowercase() }}" else "$channelName · $strategy")
    if(channel=="Installed" && strategy=="Latest compatible")summary[0]="Latest for my edition"
    if(days>0)summary+="Wait $days days"
    if(deferUntil>System.currentTimeMillis()/1000)summary+="Deferred"
    if(strategy=="Exact version")summary+=pin
    if(branch.isNotEmpty())summary+="Branch $branch"
    if(filters.isNotEmpty() || minimum.isNotEmpty() || maximum.isNotEmpty())summary+="Filters on"
    return summary.joinToString(" · ")
}

data class ReleaseMeta(val version:String="",val title:String="",val tag:String="",val notes:String="",
    val file:String="",val edition:String="",val abi:String="",val flavour:String="",val published:Long=0,
    val updated:Long=0,val latest:Boolean=false,val preview:Boolean=false,val code:Long=0,val blocked:String="",
    val group:String="",val repo:String="",val automatic:Boolean=false,val score:Int=0,val selectedBy:ReleaseRule?=null){
    fun field(name:String)=when(name){
        "Title"->title;"Tag"->tag;"Notes"->notes;"Version"->version;"Filename"->file;"Edition"->edition
        "Architecture"->abi;"Flavour"->flavour;else->""
    }
}
internal fun releaseTime(value:String?):Long {
    val raw=value.orEmpty().take(19).replace('T',' ').removeSuffix(" UTC")
    if(raw.length !in listOf(10,16,19))return 0
    return runCatching{java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss".take(raw.length),Locale.ROOT).apply{
        isLenient=false;timeZone=TimeZone.getTimeZone("UTC")
    }.parse(raw)!!.time/1000}.getOrDefault(0)
}

private val abiPatterns=linkedMapOf("arm64-v8a" to "arm64(?:[-_]?v8a)?|aarch64|v8a","armeabi-v7a" to "armeabi[-_]?v7a?|armv?7a?|v7a?",
    "x86_64" to "x86[-_]64|amd64|x64","x86" to "x86(?![-_]64)","armeabi" to "armeabi(?![-_]v7)|arm","riscv64" to "riscv64")
    .mapValues{Regex("(?i)(?<![a-z0-9])(?:${it.value})(?![a-z0-9])")}
internal fun architectures(file:String)=abiPatterns.filterValues{it.containsMatchIn(file)}.keys
internal fun assetScore(file:String,abis:List<String>):Int {
    val tags=architectures(file)
    if(tags.isEmpty())return if(file.contains("universal",true))1 else 0
    val index=abis.indexOfFirst{it in tags}
    return if(index<0)-1 else abis.size+1-index
}
// Retain flavour, publisher, package and ABI when aliasing a verified upstream.
internal fun assetFamily(file:String):String {
    if(!file.endsWith(".apk",true))return ""
    val stem=file.dropLast(4).lowercase()
    return Regex("""(?<![a-z0-9])v?\d+(?:\.\d+)+(?![a-z0-9])""").replace(stem,"-")
        .replace(Regex("[^a-z0-9]+"),"-").trim('-')
}
internal fun familyPattern(file:String)=file.split(Regex("""(?i)(?<![a-z0-9])v?\d+(?:\.\d+)+(?!\d)"""))
    .map{it.trim(' ','-','_','.').removeSuffix(".apk")}.filter{it.length>=3}.maxByOrNull{it.length}.orEmpty()

internal fun ReleaseRule.reason(m:ReleaseMeta,old:String,now:Long=System.currentTimeMillis()/1000):String? {
    if(m.blocked.isNotEmpty())return m.blocked
    if(m.score<0)return "Incompatible architecture"
    if(now<deferUntil)return "Deferred"
    val data=listOf(m.version,m.tag,m.file.removeSuffix(".apk")).joinToString(" ")
    val actual=data.track()
    if(channel=="Custom"){
        if(!data.contains(custom,true) && !m.title.contains(custom,true))return "Different channel"
    }else if(actual!=(if(channel=="Installed")old.track() else channel.lowercase()) || m.preview && actual=="stable")return "Different channel"
    if(strategy=="Exact version" && m.version.removePrefix("v")!=pin.removePrefix("v"))return "Outside pin"
    if(strategy=="Publisher latest" && !m.latest)return "Not publisher latest"
    if(branch.isNotBlank() && versionParts(m.version)?.take(branch.split('.').size)!=branch.split('.'))return "Outside branch"
    if(minimum.isNotBlank() && (compareNumbers(minimum,m.version)?:-1)<0)return "Below range"
    if(maximum.isNotBlank() && (compareNumbers(maximum,m.version)?:1)>0)return "Above range"
    if(days>0 && m.published<=0)return "Publication unknown"
    if(days>0 && now-maxOf(m.published,m.updated)<days*86400L)return "Too recent"
    for(f in filters){
        val text=m.field(f.field).take(2048)
        if(text.isBlank() || f.pattern().containsMatchIn(text)==f.exclude)return "Filter · "+f.field
    }
    return null
}

internal fun ReleaseRule.history()=strategy in listOf("Lag","Previous release","Previous minor")
internal fun ReleaseRule.pick(rows:List<ReleaseMeta>,old:String,now:Long=System.currentTimeMillis()/1000):ReleaseMeta? {
    val sorted=when(sort){
        "Publication"->rows.sortedByDescending{it.published}
        "Asset date"->rows.sortedByDescending{it.updated}
        "Source order"->rows
        else->rows.sortedWith{a,b->
            val aParts=versionParts(a.version)
            val bParts=versionParts(b.version)
            when {
                aParts==null || bParts==null->(bParts!=null).compareTo(aParts!=null)
                else->{
                    val n=compareNumbers(a.version,b.version)?:bParts.size.compareTo(aParts.size)
                    if(n!=0)n else {
                        val train=a.version.track().compareTo(b.version.track())
                        if(train!=0)train else progression(a.version,b.version)?:0
                    }
                }
            }
        }
    }
    val groups=sorted.groupBy{it.group.ifBlank{it.version}}
    val valid=mutableListOf<ReleaseMeta>()
    for(values in groups.values){
        val pass=values.filter{reason(it,old,now)==null && it.score>=0 &&
            (old=="?" || progression(old,it.version)?.let {n->n>0}==true) }
        val best=pass.maxOfOrNull{it.score}
        val one=pass.filter{it.score==best}.singleOrNull()
        if(one!=null)valid.add(one)
        else if(!fallback)return null
    }
    val unique=valid.filter{v->valid.none{other->
        v.code>0 && other.code>0 && (v.code==other.code && v.version!=other.version ||
            v.code>other.code && progression(other.version,v.version)==-1 ||
            v.code<other.code && progression(other.version,v.version)==1)
    }}
    val distinct=unique.distinctBy{it.version.removePrefix("v")}
    val top=distinct.firstOrNull()?:return null
    return when(strategy){
        "Previous release"->distinct.getOrNull(1)
        "Lag"->distinct.getOrNull(lag)
        "Previous minor"->{
            val line=versionParts(top.version)?.take(2)?:return null
            if(line.size!=2)return null
            distinct.firstOrNull {m->val v=versionParts(m.version)?.take(2)
                v!=null && v.size==2 && v!=line && compareNumbers(top.version,m.version)==-1}
        }
        else->top
    }
}
internal fun Offer.metadata()=releaseInfo ?: ReleaseMeta(version, label, group=provider+"|"+version, file=label.takeIf{it.endsWith(".apk",true)}.orEmpty(),
    edition=editionName,abi=facts?.abi.orEmpty().joinToString(),published=channel?.published?:0,code=code)

internal fun ReleaseRule.accepts(m:ReleaseMeta,old:String):Boolean {
    if(m.selectedBy!=null && m.selectedBy!=this)return false
    if(history() && m.selectedBy!=this)return false
    return reason(m,old)==null
}


internal fun <T> uniqueAsset(files:List<T>,abis:List<String>,name:(T)->String):T?{
    val scored=files.map{assetScore(name(it),abis) to it}.filter{it.first>=0}
    val top=scored.maxOfOrNull{it.first}?:return null
    return scored.singleOrNull{it.first==top}?.second
}
private val dotted=Regex("""(?i)(?<![a-z0-9])v?(\d+(?:\.\d+){1,7})(?:[-_. ]?(alpha|beta|rc|nightly|canary|dev|preview)[.-]?\d*)?""")
internal fun extractReleaseVersion(tag:String,file:String,title:String):String{
    val label=dotted.find(tag)?.value
    val apk=dotted.find(file)?.value
    if(label!=null && apk!=null && (compareNumbers(label,apk)!=0 ||
        label.track()!="stable" && apk.track()!="stable" && progression(label,apk)!=0))return ""
    if(label!=null)return if(tag.track()=="stable")label else tag
    return apk?:dotted.find(title)?.value?:tag.takeIf{it.matches(Regex("v?[0-9]+"))}.orEmpty()
}

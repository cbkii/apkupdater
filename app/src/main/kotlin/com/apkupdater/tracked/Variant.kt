package com.apkupdater.tracked

import android.os.Build
import java.io.File
import java.security.MessageDigest
import com.apkupdater.data.ui.AppUpdate

// The evidence is bound to the installed file, never to a row position, URL or check date.
data class InstalledEdition(
    val name:String="", val code:Long=0, val signer:String="", val at:Long=0,
    val variant:String="", val title:String="", val sha:String="", val abi:List<String> = emptyList()
)

private val numeric = Regex("""(?i)(?<![a-z0-9])v?(\d+(?:\.\d+)*)(?!\d)""")
private val train = Regex("""(?i)(?:^|[^a-z])(alpha|beta|nightly|preview|canary|rc|dev)(?![a-z])""")
internal fun String.track() = train.find(this)?.groupValues?.get(1)?.lowercase() ?: "stable"
internal fun versionParts(value:String) = numeric.find(value.take(160))?.groupValues?.get(1)?.split('.')?.map { it.trimStart('0').ifEmpty{"0"} }

// Compare components as decimal strings. No floating point, lexicographic or overflow shortcuts.
internal fun progression(old:String, next:String):Int? {
    if(old.track()!=next.track())return null
    val delta=compareNumbers(old,next)
    if(delta!=0 || old.track()=="stable")return delta
    val seq=Regex("""(?i)(alpha|beta|nightly|preview|canary|rc|dev)[ ._-]*(\d+)""")
    val x=seq.find(old)?.groupValues?.get(2)?.toLongOrNull()?:return 0
    val y=seq.find(next)?.groupValues?.get(2)?.toLongOrNull()?:return 0
    return y.compareTo(x)
}
internal fun compareNumbers(old:String, next:String):Int? {
    val a=versionParts(old) ?: return null
    val b=versionParts(next) ?: return null
    if(a.size==1 && b.size>1 || b.size==1 && a.size>1)return null
    for(i in 0 until maxOf(a.size,b.size)){
        val x=a.getOrNull(i)?:"0"
        val y=b.getOrNull(i)?:"0"
        val c=compareValuesBy(y,x,{it.length},{it})
        if(c!=0)return c
    }
    return 0
}

private val nameVersion = Regex("""(?i)(?<![a-z0-9])(?:v?\d+(?:\.\d+)+|build[-_ ]?\d+)(?![a-z0-9])""")
private fun norm(s:String)=nameVersion.replace(s.lowercase()," ").replace(Regex("[^a-z0-9]+")," ").trim()
val Offer.variantId:String get(){
    val original=channel?.originalPost.orEmpty().substringBeforeLast('/',"").ifBlank{channel?.original.orEmpty()}
    val edition=if(label=="Broadcast")channel?.advertised.orEmpty() else label
    val family=facts?.markers.orEmpty().filter{it in listOf("revanced","morphe","lspatch")}.sorted().joinToString(",")
    val identity=listOf(pkg,norm(original),norm(edition),family,version.track()).joinToString("|")
    return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).hex()
}
val Offer.variantTitle:String get()=listOf(channel?.original.orEmpty(),editionName).filter{it.isNotBlank()}.distinct().joinToString(" · ").take(72)
enum class ResultKind { Installed, Upgrade, Downgrade, Rebuild, Alternative, Unverified }

internal val Offer.reportedVersion:String get() = version.ifBlank {
    listing?.version.orEmpty().ifBlank { channel?.advertisedVersion.orEmpty() }
}

// A published version can prove it is older. It cannot prove an upgrade.
internal fun Offer.olderThan(base:InstalledEdition):Boolean =
    (code>0 && base.code>0 && code<base.code) || progression(base.name,reportedVersion)==-1

fun classify(o:Offer, base:InstalledEdition, rules:List<Rule>):ResultKind {
    if(base.sha.isNotBlank() && o.revision==base.sha)return ResultKind.Installed
    if(o.olderThan(base))return ResultKind.Downgrade
    if(o.code<=0 || base.code<=0)return ResultKind.Unverified
    val delta=progression(base.name,o.version)
    if(o.code==base.code || delta==0)return ResultKind.Rebuild
    if(delta==null || !o.recoverable || o.verification!="signature verified" ||
        base.signer!=o.cert || o.cert==PUBLIC_TEST || o.issue.isNotBlank() && !o.issue.startsWith("Stale"))return ResultKind.Alternative
    if(o.listing?.version?.let { it.isNotBlank() && progression(base.name,it)==-1 }==true)return ResultKind.Alternative
    val advertised=o.channel?.advertisedVersion.orEmpty()
    if(advertised.isNotBlank() && progression(advertised,o.version)!=0)return ResultKind.Alternative
    if(o.channel?.build?.toLongOrNull()?.let{it!=o.code}==true)return ResultKind.Alternative
    if(o.label=="Broadcast" && o.channel?.advertised.isNullOrBlank() && o.channel?.original.isNullOrBlank())return ResultKind.Unverified
    val id=o.variantId
    if(!o.serverVariant.isNullOrEmpty() && o.serverVariant!=id)return ResultKind.Unverified
    if(!o.serverState.isNullOrEmpty() && o.serverState!="Upgrade")return ResultKind.Alternative
    if(base.variant.isNotBlank() && base.variant!=id)return ResultKind.Alternative
    // A rolling feed often no longer lists the installed file. A predecessor
    // must reference the exact installed bytes and this exact edition.
    val linked=base.sha.isNotBlank() && o.predecessor==base.sha && o.serverVariant==id && o.serverState=="Upgrade"
    if(base.variant.isBlank() && o.provider!="Project" && !linked)return ResultKind.Alternative
    val abi=o.facts?.abi.orEmpty()
    if(abi.isNotEmpty() && base.abi.isNotEmpty() && abi.none{it in base.abi})return ResultKind.Alternative
    if(rules.any{it.blocksVariant(id) || it.preferredVariant.isNotEmpty() && it.preferredVariant!=id ||
        it.favourite.isNotEmpty() && Channels.choice(it.favourite)!=o.choice && base.variant.isBlank()})return ResultKind.Alternative
    return ResultKind.Upgrade
}

// A publisher can replace a build in place. Do not break a tie using date or source rank.
fun upgrades(rows:List<Offer>,base:InstalledEdition,rules:List<Rule>):List<Offer>{
    val candidates=rows.filter{classify(it,base,rules)==ResultKind.Upgrade &&
        Policies.book.releaseFor(it.pkg).accepts(it.metadata(),base.name)}
    return candidates.filter { candidate->
        candidates.none{other->candidate.code==other.code && candidate.revision!=other.revision ||
            candidate.variantId!=other.variantId ||
            candidate.code>other.code && progression(other.version,candidate.version)==-1 ||
            candidate.code<other.code && progression(other.version,candidate.version)==1}
    }
}

fun Rule.blocksVariant(id:String)=id in excludedVariants || onlyVariant.isNotEmpty() && onlyVariant!=id
fun Rule.clearMatch()=copy(favourite="",exclusive="",ignore=emptySet(),preferredVariant="",onlyVariant="",
    variantName="",excludedVariants=emptySet(),preferredSource="",onlySource="")

@Synchronized fun Tracked.baseline(pkg:String,rows:List<Offer>,compareFile:Boolean=false):InstalledEdition? {
    val appInfo=installed(pkg) ?: return null
    val saved=Policies.baseline(pkg)
    val same=saved!=null && saved.at==appInfo.lastUpdateTime && saved.code==appInfo.code() && saved.name==appInfo.versionName.orEmpty()
    if(same && saved.variant.isNotEmpty())return saved
    val path=appInfo.applicationInfo?.sourceDir?.let(::File) ?: return null
    val signer=if(same && saved.signer.isNotEmpty())saved.signer else installedSigner(pkg)
    val possible=rows.filter{it.pkg==pkg && it.code==appInfo.code() && it.cert==signer && it.bytes==path.length()}
    val sha=if(same && saved.sha.isNotEmpty())saved.sha else if(possible.isEmpty() && !compareFile)"" else
        runCatching{fileHash(path)}.getOrDefault("")
    val exact=possible.filter{it.revision==sha && sha.isNotBlank()}
    val match=exact.distinctBy{it.variantId}.singleOrNull()
    val result=InstalledEdition(appInfo.versionName.orEmpty(),appInfo.code(),signer,appInfo.lastUpdateTime,
        match?.variantId.orEmpty(),match?.variantTitle.orEmpty(),sha,Build.SUPPORTED_ABIS.toList())
    if(installed(pkg)?.lastUpdateTime!=result.at)return null
    if(saved!=result)Policies.bind(pkg,result)
    return result
}

fun standardUpgrade(u:AppUpdate):Boolean {
    val before=u.oldVersion.orEmpty()
    val after=u.version.orEmpty()
    if(u.oldVersionCode>0 && u.versionCode>0 && u.versionCode<=u.oldVersionCode)return false
    return progression(before,after)?.let{it>0}==true
}

package com.apkupdater.tracked

import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.data.ui.Link

/** Session only. A refreshed or removed file must never fall through to a different download. */
internal data class UpdateChoice(
    val pkg:String, val source:String, val version:String, val code:Long, val baseline:String,
    val baselineCode:Long, val file:String, val id:Int
) {
    fun sameInstallation(update:AppUpdate)=pkg==update.packageName &&
        baseline==update.oldVersion && baselineCode==update.oldVersionCode
}

internal fun AppUpdate.choice()=UpdateChoice(packageName,source.id,version,versionCode,oldVersion,oldVersionCode,
    reviewOffer?.key ?: when(val target=link){
        is Link.Url -> target.toString()
        is Link.Xapk -> target.toString()
        is Link.Splits -> target.parts.toString()
        else -> sourceUrl
    },id)

internal fun AppUpdate.providerId()=reviewOffer?.provider ?: source.id
internal fun AppUpdate.publisherLabel()=reviewOffer?.sourceTitle ?: source.name

/** [eligible] has already passed policy, edition, signer and version checks.
 * Resolve once for both UI and queue. A manual-only selection excludes the app from the batch.
 */
internal fun resolveChoice(eligible:List<AppUpdate>, requested:UpdateChoice?,
                           fallback:(List<AppUpdate>)->AppUpdate?):AppUpdate? {
    if(eligible.isEmpty())return null
    if(requested==null || eligible.none(requested::sameInstallation))return fallback(eligible)
    return eligible.singleOrNull{it.choice()==requested}
}

internal data class Coverage(val scope:String?, val failed:List<String>,val partial:String?,
                             val answered:Int, val cancelled:Boolean=false) {
    val complete get()=!cancelled && scope==null && failed.isEmpty() && partial==null && answered>0
    fun description():String?=when{
        cancelled -> "Check cancelled. Some results may be from a previous check."
        failed.isNotEmpty() -> "Couldn’t check "+failed.take(2).joinToString()+
            (if(failed.size>2)" and ${failed.size-2} more" else "")+". Earlier results may still appear."
        partial!=null -> partial
        answered==0 -> "No source answered. Check your sources and connection."
        scope!=null -> "Only $scope was checked."
        else -> null
    }
}

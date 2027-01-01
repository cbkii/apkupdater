package com.apkupdater.tracked

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.android.apksig.ApkVerifier
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

data class Review(val offer:Offer, val file:File, val sha:String, val report:String, val allowed:Boolean)

@Suppress("DEPRECATION")
fun PackageInfo.code()=if(Build.VERSION.SDK_INT>=28) longVersionCode else versionCode.toLong()

@Suppress("DEPRECATION")
private fun PackageInfo.signer():String {
    val signers=if(Build.VERSION.SDK_INT>=28) signingInfo?.apkContentsSigners else signatures
    return MessageDigest.getInstance("SHA-256").digest(requireNotNull(signers?.singleOrNull()).toByteArray()).hex()
}

fun Tracked.review(o:Offer,progress:(Long)->Unit):Review {
    val folder=File(app.cacheDir,"reviewed").apply { mkdirs() }
    folder.listFiles()?.filter { System.currentTimeMillis()-it.lastModified()>86_400_000 }?.forEach { it.delete() }
    val file=File.createTempFile("candidate-",".apk",folder)
    try {
        val hash=fetch(o,file,progress)
        return verify(o,file,hash)
    } catch(t:Throwable){
        file.delete()
        throw t
    }
}

@Suppress("DEPRECATION")
fun Tracked.verify(o:Offer,file:File,hash:String):Review {
    fun hold(why:String):Review=Review(o,file,hash,"Held • $why",false)
    if (Build.VERSION.SDK_INT<28) return hold("Android 9 or newer required")
    val flags=PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS
    val pm=app.packageManager
    val current=pm.getPackageInfo(o.pkg,flags)
    val next=pm.getPackageArchiveInfo(file.absolutePath,flags) ?: return hold("Cannot read Android manifest")
    if(next.packageName!=o.pkg)return hold("Package name differs")
    val info=next.applicationInfo ?: return hold("Missing application info")
    if(!current.splitNames.isNullOrEmpty() || !next.splitNames.isNullOrEmpty())return hold("Split installation requires review")
    if(info.minSdkVersion>Build.VERSION.SDK_INT || info.targetSdkVersion<24)return hold("Android version mismatch")
    if(next.sharedUserId!=current.sharedUserId)return hold("Shared UID requires review")
    ZipFile(file).use { archive ->
        val names=archive.entries().asSequence().map { it.name }.toList()
        if(names.size!=names.toSet().size || names.any { it.endsWith(".apk",true) || it.endsWith(".apks",true) })
            return hold("Duplicate entries or embedded package")
        val abis=names.filter { it.startsWith("lib/") && it.endsWith(".so") }.map { it.split('/')[1] }
        if(abis.isNotEmpty() && abis.none { it in Build.SUPPORTED_ABIS })return hold("CPU architecture mismatch")
    }
    val result=ApkVerifier.Builder(file).setMinCheckedPlatformVersion(Build.VERSION.SDK_INT)
        .setMaxCheckedPlatformVersion(Build.VERSION.SDK_INT).build().verify()
    if(!result.isVerified || result.signerCertificates.size!=1)return hold("APK signature invalid or ambiguous")
    val cert=MessageDigest.getInstance("SHA-256").digest(result.signerCertificates.single().encoded).hex()
    if(cert!=current.signer() || cert!=next.signer() || (o.remote && cert!=o.cert))
        return hold("Signer differs. Keep the installed app.")
    if(o.remote && (o.code!=next.code() || o.version!=next.versionName))return hold("Catalogue changed")
    val code=next.code()
    val same=code==current.code() && hash==fileHash(File(requireNotNull(current.applicationInfo).sourceDir))
    val nameOrder=namedBuild(current.versionName,next.versionName)
    val reason=when {
        !same && code==current.code() && nameOrder==1 -> "Higher version name • unchanged code"
        !same && code==current.code() && nameOrder==-1 -> "Held • older version name"
        else -> compareBuild(current.code(),code,same)
    }
    val added=next.requestedPermissions.orEmpty().toSet()-current.requestedPermissions.orEmpty().toSet()
    val report=buildString {
        appendLine(reason)
        appendLine("${current.versionName} (${current.code()}) → ${next.versionName} ($code)")
        appendLine("Package and signer match")
        if(next.sharedUserId!=null)appendLine("Existing shared UID retained")
        appendLine(if(added.isEmpty()) "No added permissions" else "New permissions\n"+added.sorted().joinToString("\n"))
        appendLine("Signer SHA-256\n$cert")
        appendLine("File SHA-256\n$hash")
        if(o.revision.startsWith("metadata:"))appendLine("GitHub provided no digest. Identity checked locally.")
        append("Check publisher, patch features and edition before proceeding.")
    }
    return Review(o,file,hash,report,!same && (code>current.code() || (code==current.code() && nameOrder!=-1)))
}

fun Tracked.installer(review:Review):Intent {
    val o=review.offer
    check(review.allowed && !skipped(o) && !pinned(o.pkg) && cache()?.items?.any { it.key==o.key && it.issue.isEmpty() && it.bytes==o.bytes && it.cert==o.cert }==true)
    check(fileHash(review.file)==review.sha)
    check(verify(o,review.file,review.sha)==review)
    val uri=FileProvider.getUriForFile(app, app.packageName+".files",review.file)
    return Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

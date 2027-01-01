package com.apkupdater.tracked

import android.content.Intent
import android.net.Uri
import java.nio.ByteBuffer
import com.android.apksig.apk.ApkUtils
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.android.apksig.ApkVerifier
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

data class Review(val offer:Offer, val file:File, val sha:String, val report:String, val allowed:Boolean,val bundle:Boolean=false,val parts:Set<String> = emptySet())

@Suppress("DEPRECATION")
fun PackageInfo.code()=if(Build.VERSION.SDK_INT>=28) longVersionCode else versionCode.toLong()

@Suppress("DEPRECATION")
private fun PackageInfo.signer():String {
    val signers=if(Build.VERSION.SDK_INT>=28) signingInfo?.apkContentsSigners else signatures
    return MessageDigest.getInstance("SHA-256").digest(requireNotNull(signers?.singleOrNull()).toByteArray()).hex()
}

@Suppress("DEPRECATION")
fun Tracked.installedSigner(pkg:String):String=runCatching {
    val flags=if(Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    app.packageManager.getPackageInfo(pkg,flags).signer()
}.getOrDefault("")

/** A successful activity return alone is not evidence of an install. */
fun Tracked.confirmPending(pkg:String):Boolean {
    val state=app.getSharedPreferences("tracked",0)
    val key="pending:$pkg"
    val update=state.getLong("$key:since",-1)
    val current=installed(pkg) ?: return false
    if(update<0 || current.lastUpdateTime==update)return false
    val paths=current.applicationInfo ?: return false
    val sha=state.getString(key,null) ?: return false
    val hashes=state.getStringSet("$key:parts",emptySet()).orEmpty()
    if(hashes.isEmpty()){
        if(fileHash(File(paths.sourceDir))!=sha)return false
    }else{
        val files=listOf(paths.sourceDir)+paths.splitSourceDirs.orEmpty()
        if(files.size<2 || files.any { fileHash(File(it)) !in hashes })return false
    }
    rememberInstall(pkg,"${System.currentTimeMillis()} $sha")
    state.edit().remove(key).remove("$key:parts").remove("$key:since").apply()
    return true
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
    if(file.extension=="apks") return bundleReview(o,file,hash,current)
    val next=pm.getPackageArchiveInfo(file.absolutePath,flags) ?: return hold("Cannot read Android manifest")
    if(next.packageName!=o.pkg)return hold("Package name differs")
    val info=next.applicationInfo ?: return hold("Missing application info")
    if(!next.splitNames.isNullOrEmpty())return hold("Select a full split archive in App Manager")
    if(info.minSdkVersion>Build.VERSION.SDK_INT || info.targetSdkVersion<24)return hold("Android version mismatch")
    if(next.sharedUserId!=current.sharedUserId)return hold("Shared UID requires review")
    var nested=0
    ZipFile(file).use { archive ->
        val names=archive.entries().asSequence().map { it.name }.toList()
        if(names.size!=names.toSet().size || names.size>85000)return hold("Ambiguous ZIP structure")
        nested=names.count { it.endsWith(".apk",true) || it.endsWith(".apks",true) }
        val abis=names.filter { it.startsWith("lib/") && it.endsWith(".so") }.map { it.split('/')[1] }
        if(abis.isNotEmpty() && abis.none { it in Build.SUPPORTED_ABIS })return hold("CPU architecture mismatch")
    }
    val result=ApkVerifier.Builder(file).setMinCheckedPlatformVersion(Build.VERSION.SDK_INT)
        .setMaxCheckedPlatformVersion(Build.VERSION.SDK_INT).build().verify()
    if(!result.isVerified || result.signerCertificates.size!=1)return hold("APK signature invalid or ambiguous")
    val cert=MessageDigest.getInstance("SHA-256").digest(result.signerCertificates.single().encoded).hex()
    val rotated=cert!=current.signer()
    val lineage=result.signingCertificateLineage?.certificatesInLineage.orEmpty()
    val chain=lineage.map { MessageDigest.getInstance("SHA-256").digest(it.encoded).hex() }
    if(rotated && (chain.indexOf(current.signer()) !in 0 until chain.indexOf(cert)))
        return hold("Different signer with no verified rotation. Android cannot update this package in place. Keep the installed edition.")
    if(cert!=next.signer() || (o.remote && cert!=o.cert))return hold("Signer evidence differs")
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
        appendLine(if(rotated)"Signing rotation found. Android must approve the lineage." else "Package and signer match")
        appendLine("Verified "+listOfNotNull(if(result.isVerifiedUsingV1Scheme)"v1" else null,if(result.isVerifiedUsingV2Scheme)"v2" else null,if(result.isVerifiedUsingV3Scheme)"v3" else null,if(result.isVerifiedUsingV31Scheme)"v3.1" else null).joinToString())
        if(nested>0)appendLine("$nested embedded packages. Outer signature checked only. Review their purpose.")
        if(cert==PUBLIC_TEST)appendLine("Public test key. Signing identity does not prove authorship.")
        if(!current.splitNames.isNullOrEmpty())appendLine("Installed app uses splits. Check that the replacement contains all required components.")
        if(next.sharedUserId!=null)appendLine("Existing shared UID retained")
        appendLine(if(added.isEmpty()) "No added permissions" else "New permissions\n"+added.sorted().joinToString("\n"))
        appendLine("Signer SHA-256\n$cert")
        appendLine("File SHA-256\n$hash")
        if(o.revision.startsWith("metadata:"))appendLine("GitHub provided no digest. Identity checked locally.")
        append("Check publisher, patch features and edition before proceeding.")
    }
    return Review(o,file,hash,report,!same && (code>current.code() || (code==current.code() && nameOrder!=-1)))
}

const val PUBLIC_TEST="a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc"
const val MANAGER="io.github.muntashirakon.AppManager"
val installerOptions=listOf("Always ask","Android system","App Manager")

private fun Tracked.bundleReview(o:Offer,file:File,hash:String,current:PackageInfo):Review {
    val folder=requireNotNull(file.parentFile)
    var code=-1L
    var count=0
    var bases=0
    val hashes=mutableSetOf<String>()
    var expanded=0L
    ZipFile(file).use { z ->
        val all=z.entries().asSequence().toList()
        require(all.size<=512 && all.map { it.name }.distinct().size==all.size)
        for(e in all) {
            require(!e.name.startsWith("/") && ".." !in e.name.split('/') && !e.name.contains('\\'))
            if(!e.name.endsWith(".apk",true)) {
                require(e.isDirectory || e.name in setOf("manifest.json","toc.pb","icon.png","info.json","meta.sai_v1.json","meta.sai_v2.json"))
                continue
            }
            require(++count<=128 && e.size in 1..629145600)
            expanded+=e.size
            require(expanded<=900000000)
            val part=File.createTempFile("split-",".apk",folder)
            try {
                z.getInputStream(e).use { input -> part.outputStream().use { out ->
                    val buf=ByteArray(65536)
                    var total=0L
                    while(true){val n=input.read(buf);if(n<0)break;total+=n;require(total<=e.size);out.write(buf,0,n)}
                    require(total==e.size)
                }}
                require(hashes.add(fileHash(part)))
                val verified=ApkVerifier.Builder(part).setMinCheckedPlatformVersion(Build.VERSION.SDK_INT)
                    .setMaxCheckedPlatformVersion(Build.VERSION.SDK_INT).build().verify()
                require(verified.isVerified && MessageDigest.getInstance("SHA-256").digest(verified.signerCertificates.single().encoded).hex()==current.signer())
                ZipFile(part).use { inner ->
                    val manifest=inner.getEntry("AndroidManifest.xml")
                    require(manifest.size in 1..4194304)
                    val bytes=inner.getInputStream(manifest).use { it.readBytes() }
                    require(ApkUtils.getPackageNameFromBinaryAndroidManifest(ByteBuffer.wrap(bytes))==o.pkg)
                    val version=ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(ByteBuffer.wrap(bytes))
                    require(version>=current.code() && (code<0 || code==version))
                    code=version
                    if(app.packageManager.getPackageArchiveInfo(part.path,0)!=null)bases++
                }
            } finally {part.delete()}
        }
    }
    require(count>=2 && bases>=1)
    return Review(o,file,hash,"$count APKs • code $code • package and signer checked per file. App Manager must select compatible splits. Verify the source and split set.\nSHA-256 $hash",true,true,hashes)
}

fun Tracked.importFile(base:Offer,uri:Uri):Review {
    require(enabled && Policies.rank(base)!=Int.MAX_VALUE && !pinned(base.pkg))
    val folder=File(app.cacheDir,"reviewed").apply {mkdirs()}
    var file=File.createTempFile("manual-",".apk",folder)
    try {
        requireNotNull(app.contentResolver.openInputStream(uri)).use {input ->
            file.outputStream().use { out ->
                var n=0L;val buf=ByteArray(65536)
                while(true){val count=input.read(buf);if(count<0)break;n+=count;require(n<=629145600);out.write(buf,0,count)}
                out.fd.sync()
            }
        }
        if(ZipFile(file).use { it.getEntry("AndroidManifest.xml")==null }) {
            val dest=File(file.path+"s")
            check(file.renameTo(dest));file=dest
        }
        val sha=fileHash(file)
        if(Tracked.hex64.matches(base.revision))require(base.revision==sha)
        val o=base.copy(local=true,revision=sha,bytes=file.length(),issue="",stage="manual")
        require(!skipped(o))
        return verify(o,file,sha)
    } catch(t:Throwable){file.delete();throw t}
}

@Suppress("DEPRECATION")
fun Tracked.installer(review:Review,via:String):Intent {
    val o=review.offer
    check(enabled && review.allowed && !skipped(o) && !pinned(o.pkg) && Policies.rank(o)!=Int.MAX_VALUE)
    check(o.local || cache()?.items?.any { it.key==o.key && it.issue.isEmpty() && it.bytes==o.bytes && it.cert==o.cert }==true)
    check(fileHash(review.file)==review.sha && verify(o,review.file,review.sha)==review)
    val uri=FileProvider.getUriForFile(app, app.packageName+".files",review.file)
    val intent=Intent(Intent.ACTION_VIEW).setDataAndType(uri,if(review.bundle)"application/octet-stream" else "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val matches=app.packageManager.queryIntentActivities(intent,PackageManager.MATCH_DEFAULT_ONLY).map {it.activityInfo}.filter { it.enabled && it.exported }
    val target=when(via) {
        "App Manager" -> matches.single {it.packageName==MANAGER && it.name=="$MANAGER.apk.installer.PackageInstallerActivity"}
        "Android system" -> matches.first { !review.bundle && it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM!=0 && it.packageName.endsWith("packageinstaller") }
        else -> error("Pick installer")
    }
    check(enabled && !skipped(o) && Policies.rank(o)!=Int.MAX_VALUE)
    val key="pending:${o.pkg}"
    check(app.getSharedPreferences("tracked",0).edit().putString(key,review.sha)
        .putLong("$key:since",requireNotNull(installed(o.pkg)).lastUpdateTime)
        .putStringSet("$key:parts",review.parts).commit())
    return intent.setClassName(target.packageName,target.name)
}

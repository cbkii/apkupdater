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

enum class Severity(val title:String){ INFO("Information"),CAUTION("Caution"),HIGH("High risk") }
data class Finding(val severity:Severity,val text:String)
data class Assessment(
    val findings:List<Finding> = emptyList(),
    val prediction:String="Android will check compatibility",
    val blocking:String?=null
){
    val severity get()=if(blocking!=null)Severity.HIGH else findings.maxOfOrNull{it.severity}?:Severity.INFO
    val handoff get()=blocking==null
}
fun assess(different:Boolean,rotated:Boolean,publicKey:Boolean,nested:Int,
           newerCodeRequired:Boolean,rebuilt:Boolean,modernOnly:Boolean,concerns:List<String> = emptyList()):Assessment{
    val mismatch=different && !rotated
    val warnings=buildList {
        if(mismatch)add(Finding(Severity.HIGH,"Different signing certificate. Android may reject an in-place update."))
        if(rotated)add(Finding(Severity.INFO,"Signing history includes the installed certificate. Android verifies rotation."))
        if(publicKey)add(Finding(Severity.HIGH,"Public test key. The signature cannot identify the publisher."))
        if(nested>0)add(Finding(Severity.CAUTION,"$nested embedded package(s). The outer signature does not verify their authors."))
        if(newerCodeRequired)add(Finding(Severity.CAUTION,"Lower Android version code. Android normally rejects downgrades."))
        if(rebuilt)add(Finding(Severity.CAUTION,"Same version code, different file. Feature changes are unconfirmed."))
        if(modernOnly)add(Finding(Severity.INFO,"Modern signature verified. No legacy v1 signature."))
        concerns.forEach { add(Finding(Severity.CAUTION,it)) }
    }
    return Assessment(warnings,when{
        mismatch || newerCodeRequired ->"In-place update unlikely"
        concerns.isNotEmpty() ->"Compatibility uncertain"
        else->"No known platform conflict"
    })
}
data class Review(
    val offer:Offer,val file:File,val sha:String,val report:String,val result:Assessment,
    val bundle:Boolean=false,val parts:Set<String> = emptySet(),
    val added:List<String> = emptyList(),val removed:List<String> = emptyList(),
    val version:String="",val cert:String="",val schemes:String="",val components:String="",val splitCode:Long=0L,val splitName:String=""
)
val Offer.standalone get()=local && publisher=="Local file"
fun Tracked.canSend(o:Offer):Boolean{
    if(!o.standalone && Policies.book.behaviourFor(o.pkg)=="Monitor")return false
    if(!o.standalone)return enabled && !skipped(o) && !pinned(o.pkg) && Policies.rank(o)!=Int.MAX_VALUE
    if(Policies.invalid || pinned(o.pkg) || skipped(o))return false
    // A manually opened local file never enters automated tracking or an update queue.
    // Source-bound matches still require an eligible source, independent of tracking.
    if(Policies.ignored(o.pkg) && Policies.book.rules(o.pkg).isEmpty() && o.pkg !in Policies.managed)return true
    if(!Policies.active(o.pkg))return false
    val rules=Policies.book.rules(o.pkg)
    if(rules.any{it.mode=="paused"} || rules.isNotEmpty() && Policies.configured(o.pkg).isEmpty())return false
    val matches=rawCache()?.items.orEmpty().filter{it.pkg==o.pkg && it.revision==o.revision}
    return when{
        matches.isNotEmpty()->matches.any{Policies.rank(it)!=Int.MAX_VALUE && !skipped(it)}
        else->rules.none {it.onlySource.isNotEmpty() || it.onlyVariant.isNotEmpty() || it.excludedVariants.isNotEmpty() || it.exclusive.isNotEmpty() || it.mode in listOf("selected","developer","modified")}
    }
}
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
    state.edit().putString("via:$sha",state.getString("$key:origin","")).remove("$key:origin").apply()
    rememberInstall(pkg,"${System.currentTimeMillis()} $sha")
    baseline(pkg,rawCache()?.items.orEmpty())
    scheduleSync()
    state.edit().remove(key).remove("$key:parts").remove("$key:since").apply()
    return true
}

fun Tracked.review(o:Offer,progress:(Long)->Unit):Review {
    val folder=File(app.cacheDir,"reviewed").apply { mkdirs() }
    folder.listFiles()?.filter { System.currentTimeMillis()-it.lastModified()>86_400_000 }?.forEach { it.delete() }
    check(canSend(o))
    val cached=File(folder,"verified-"+o.revision+".apk").takeIf{Tracked.hex64.matches(o.revision)}
    if(cached!=null && cached.isFile && cached.length()==o.bytes && fileHash(cached)==o.revision){
        return verify(o,cached,o.revision)
    }
    val file=File.createTempFile("candidate-",".apk",folder)
    try {
        val hash=fetch(o,file,progress)
        val checked=verify(o,file,hash)
        if(cached!=null && checked.result.blocking==null && file.renameTo(cached))return checked.copy(file=cached)
        return checked
    } catch(t:Throwable){
        file.delete()
        throw t
    }
}

@Suppress("DEPRECATION")
fun Tracked.verify(o:Offer,file:File,hash:String,standard:Boolean=false):Review {
    fun reject(why:String)=Review(o,file,hash,why,Assessment(blocking=why))
    if(Build.VERSION.SDK_INT<28)return reject("Android 9 or newer required")
    val flags=PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_PERMISSIONS or
        PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
    val pm=app.packageManager
    val current=try {pm.getPackageInfo(o.pkg,flags)}catch(_:PackageManager.NameNotFoundException){null}
    if(file.extension=="apks")return bundleReview(o,file,hash,current)
    val next=pm.getPackageArchiveInfo(file.absolutePath,flags)?:return reject("Cannot parse this APK. Select the complete download.")
    if(next.packageName!=o.pkg)return reject("Different package. Open separately with Import local APK.")
    val info=next.applicationInfo?:return reject("Missing application information")
    if(!next.splitNames.isNullOrEmpty())return reject("Incomplete set. Select the complete split archive.")
    val concerns=mutableListOf<String>()
    if(info.minSdkVersion>Build.VERSION.SDK_INT || info.targetSdkVersion<24)concerns+="Android version requirements differ."
    if(current!=null && next.sharedUserId!=current.sharedUserId)concerns+="Shared UID differs. Android may reject this update."
    val nested=ZipFile(file).use { archive->
        val names=archive.entries().asSequence().map{it.name}.toList()
        if(names.size!=names.toSet().size || names.size>85000)return reject("Ambiguous ZIP structure")
        val abis=names.filter{it.startsWith("lib/") && it.endsWith(".so")}.map{it.split('/')[1]}
        if(abis.isNotEmpty() && abis.none{it in Build.SUPPORTED_ABIS})concerns+="No matching native architecture."
        names.count {it.endsWith(".apk",true) || it.endsWith(".apks",true) || it.endsWith(".xapk",true)}
    }
    val result=ApkVerifier.Builder(file).setMinCheckedPlatformVersion(Build.VERSION.SDK_INT)
        .setMaxCheckedPlatformVersion(Build.VERSION.SDK_INT).build().verify()
    if(!result.isVerified || result.signerCertificates.size!=1)return reject("Cannot establish a valid signing identity.")
    val cert=MessageDigest.getInstance("SHA-256").digest(result.signerCertificates.single().encoded).hex()
    if(cert!=next.signer() || o.remote && cert!=o.cert)return reject("Signing evidence does not match this download.")
    if(o.remote && (o.code!=next.code() || o.version!=next.versionName))return reject("Catalogue identity changed. Refresh and retry.")
    val prior=current?.signer()
    val different=prior!=null && cert!=prior
    val chain=result.signingCertificateLineage?.certificatesInLineage.orEmpty().map{
        MessageDigest.getInstance("SHA-256").digest(it.encoded).hex()}
    val rotation=different && prior!=null && chain.indexOf(prior) in 0 until chain.indexOf(cert)
    val code=next.code()
    val same=current!=null && code==current.code() && hash==fileHash(File(requireNotNull(current.applicationInfo).sourceDir))
    val description=if(current==null)"New package" else compareBuild(current.code(),code,same)
    val now=current?.requestedPermissions.orEmpty().toSet()
    val requested=next.requestedPermissions.orEmpty().toSet()
    if(o.standalone)concerns+="Local file. Publisher not established by the file name."
    if(!standard && o.local && !o.standalone && o.cert.isBlank())concerns+="Associated by package. No publisher digest confirmed this file."
    val assessment=assess(different,rotation,cert==PUBLIC_TEST,nested,current!=null && code<current.code(),
        !same && current?.code()==code,!result.isVerifiedUsingV1Scheme,concerns)
    val schemes=listOfNotNull(if(result.isVerifiedUsingV1Scheme)"v1" else null,if(result.isVerifiedUsingV2Scheme)"v2" else null,
        if(result.isVerifiedUsingV3Scheme)"v3" else null,if(result.isVerifiedUsingV31Scheme)"v3.1" else null).joinToString()
    fun components(a:PackageInfo?)=listOf(a?.activities?.size,a?.providers?.size,a?.receivers?.size,a?.services?.size).sumOf{it?:0}
    return Review(o,file,hash,description,assessment,added=(requested-now).sorted(),removed=(now-requested).sorted(),
        version="${current?.versionName?:"Not installed"} → ${next.versionName}",cert=cert,schemes=schemes,
        components="${components(current)} → ${components(next)} components")
}

const val PUBLIC_TEST="a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc"
const val MANAGER="io.github.muntashirakon.AppManager"
val installerOptions=listOf("Always ask","Android system","App Manager")

private fun Tracked.bundleReview(o:Offer,file:File,hash:String,current:PackageInfo?):Review {
    val folder=requireNotNull(file.parentFile)
    var code=-1L
    var count=0
    var signer:String?=null
    var bases=0
    val baseVersions=mutableSetOf<String>()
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
                require(verified.isVerified)
                val cert=MessageDigest.getInstance("SHA-256").digest(verified.signerCertificates.single().encoded).hex()
                require(signer==null || signer==cert)
                signer=cert
                ZipFile(part).use { inner ->
                    val manifest=inner.getEntry("AndroidManifest.xml")
                    require(manifest.size in 1..4194304)
                    val bytes=inner.getInputStream(manifest).use { it.readBytes() }
                    require(ApkUtils.getPackageNameFromBinaryAndroidManifest(ByteBuffer.wrap(bytes))==o.pkg)
                    val version=ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(ByteBuffer.wrap(bytes))
                    require(code<0 || code==version)
                    code=version
                    app.packageManager.getPackageArchiveInfo(part.path,0)?.let {
                        bases++
                        it.versionName?.let(baseVersions::add)
                    }
                }
            } finally {part.delete()}
        }
    }
    require(count>=2 && bases>=1)
    val assessment=assess(current!=null && signer!=current.signer(),false,signer==PUBLIC_TEST,0,
        current!=null && code<current.code(),current?.code()==code,false,listOf("Select compatible splits in App Manager."))
    return Review(o,file,hash,"$count verified parts · code $code",assessment,true,hashes,cert=signer.orEmpty(),splitCode=code,splitName=baseVersions.singleOrNull().orEmpty())
}

class ImportError(val explanation:String):Exception()
private fun identify(file:File):String {
    return ZipFile(file).use {z->
        val manifest=z.getEntry("AndroidManifest.xml") ?: throw ImportError("Select an APK with an Android manifest.")
        if(manifest.size !in 1..4194304)throw ImportError("Manifest is missing or too large.")
        val bytes=z.getInputStream(manifest).use{it.readBytes()}
        ApkUtils.getPackageNameFromBinaryAndroidManifest(ByteBuffer.wrap(bytes))
    }
}
fun Tracked.detect(file:File):String {
    if(file.extension=="apk")return identify(file)
    return ZipFile(file).use {z->
        val part=z.entries().asSequence().firstOrNull{it.name.endsWith(".apk",true) && it.size in 1..629145600}
            ?:throw ImportError("No APK in this archive. Select the APK or its complete split set.")
        val temp=File.createTempFile("scan-",".apk",file.parentFile)
        try{
            z.getInputStream(part).use {input->temp.outputStream().use{out->input.copyTo(out)}}
            identify(temp)
        }finally{temp.delete()}
    }
}
fun Tracked.savedImports():List<File> = File(app.cacheDir,"reviewed/local").listFiles().orEmpty()
    .filter {it.name.matches(Regex("[0-9a-f]{64}\\.apks?"))}.sortedByDescending{it.lastModified()}
fun Tracked.localReview(file:File):Review{
    val digest=fileHash(file)
    if(file.nameWithoutExtension!=digest)throw ImportError("Cached copy changed. Discard and import again.")
    val pkg=detect(file)
    val known=rawCache()?.items.orEmpty().filter{it.pkg==pkg && it.revision==digest}
    val label=if(known.isEmpty())"No exact catalogue match" else "Identical bytes · "+known.map{it.sourceTitle}.distinct().joinToString()
    val offer=Offer(pkg,"Local file",label,"",digest,file.length(),"",local=true)
    return verify(offer,file,digest)
}
fun Tracked.importFile(base:Offer?,uri:Uri):Review {
    if(uri.scheme!="content")throw ImportError("Use the Android file picker to grant read access.")
    if(base!=null && (!enabled || Policies.rank(base)==Int.MAX_VALUE || pinned(base.pkg)))throw ImportError("Check tracking and source settings before associating this release.")
    val folder=File(app.cacheDir,if(base==null)"reviewed/local" else "reviewed").apply{mkdirs()}
    var file=File.createTempFile("manual-",".apk",folder)
    try {
        (app.contentResolver.openInputStream(uri)?:throw ImportError("No file returned. Choose a local copy.")).use {input ->
            file.outputStream().use {out->
                var n=0L;val buf=ByteArray(65536)
                while(true){
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    val count=input.read(buf)
                    if(count<0)break
                    n+=count
                    if(n>629145600)throw ImportError("File exceeds 600 MiB.")
                    out.write(buf,0,count)
                }
                out.fd.sync()
            }
        }
        if(ZipFile(file).use{it.getEntry("AndroidManifest.xml")==null}){
            val dest=File(file.path+"s")
            check(file.renameTo(dest));file=dest
        }
        val sha=fileHash(file)
        val pkg=detect(file)
        if(base==null){
            val saved=File(folder,sha+"."+file.extension)
            if(saved.exists() && fileHash(saved)==sha)file.delete() else check(file.renameTo(saved))
            return localReview(saved)
        }
        if(pkg!=base.pkg)throw ImportError("Package mismatch. Use Import local APK to review it independently.")
        if(Tracked.hex64.matches(base.revision) && base.revision!=sha)
            throw ImportError("SHA-256 differs. This file cannot be associated with this listing.")
        val o=base.copy(local=true,revision=sha,bytes=file.length(),issue="",stage="manual")
        if(skipped(o))throw ImportError("This revision is skipped. Restore it before review.")
        return verify(o,file,sha)
    }catch(t:Throwable){file.delete();throw t}
}

@Suppress("DEPRECATION")
fun Tracked.installer(review:Review,via:String,standard:com.apkupdater.data.ui.AppUpdate?=null):Intent {
    val o=review.offer
    fun permitted()=if(standard==null)canSend(o) else standard.packageName==o.pkg && standard.reviewOffer==null && o.local && Policies.permits(standard)
    if(!review.result.handoff || !permitted())throw ImportError("Review source and tracking settings before installing.")
    if(!o.local && cache()?.items?.none { it.key==o.key && it.actionable && it.bytes==o.bytes && it.cert==o.cert }!=false)throw ImportError("Listing changed. Refresh this app.")
    if(fileHash(review.file)!=review.sha || verify(o,review.file,review.sha,standard!=null)!=review)throw ImportError("File or installed version changed. Check for updates again.")
    val uri=FileProvider.getUriForFile(app, app.packageName+".files",review.file)
    val intent=Intent(Intent.ACTION_VIEW).setDataAndType(uri,if(review.bundle)"application/octet-stream" else "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    when(via) {
        // An implicit VIEW resolver can omit a non-default installer. Target
        // only the selected, documented component. Android enforces export.
        "App Manager" -> intent.setClassName(MANAGER,"$MANAGER.apk.installer.PackageInstallerActivity")
        "Android system" -> {
            val target=app.packageManager.queryIntentActivities(intent,PackageManager.MATCH_DEFAULT_ONLY)
                .map{it.activityInfo}.firstOrNull{
                    it.enabled && it.exported && !review.bundle &&
                        it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM!=0 &&
                        it.packageName.endsWith("packageinstaller")
                }?:throw ImportError("No compatible Android package installer. Check Installation settings.")
            intent.setClassName(target.packageName,target.name)
        }
        else -> throw ImportError("Choose an installer.")
    }
    check(permitted())
    val key="pending:${o.pkg}"
    check(app.getSharedPreferences("tracked",0).edit().putString(key,review.sha)
        .putString("$key:origin",o.provider.takeIf{it.startsWith("tg:")}?:o.sourceTitle)
        .putLong("$key:since",installed(o.pkg)?.lastUpdateTime ?: 0L)
        .putStringSet("$key:parts",review.parts).commit())
    return intent
}

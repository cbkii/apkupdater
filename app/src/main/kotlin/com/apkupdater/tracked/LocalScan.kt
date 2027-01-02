package com.apkupdater.tracked

import android.content.Context
import android.content.pm.PackageManager
import android.util.AtomicFile
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

internal data class DeviceApp(val pkg:String, val uid:Int, val stamp:Long, val moduleId:String?=null)
internal data class LocalMatch(val stamp:Long, val signals:Set<String>, val until:Long=0) {
    fun at(now:Long):Set<String> = if(until!=0L && until<=now/1000) signals-"GRANTED"-"GRANT_LIMITED" else signals
}
internal data class LocalSnapshot(
    val time:Long, val matches:Map<String,LocalMatch>, val available:Set<String>,
    val modules:Map<String,String>, val vector:Int, val grants:Int, val imported:Boolean=false
)

/** Bind policy rows to unique installed application identities in this Android user.
 * A module directory is not an APK. Never use fuzzy app names, scopes or process names. */
internal fun matchLocal(lines:List<String>, apps:List<DeviceApp>, now:Long):LocalSnapshot {
    require(lines.first()=="LOCAL1" && lines.last()=="END")
    val available=lines.filter{it.startsWith("OK ")}.map{it.removePrefix("OK ")}.toSet()
    require(available.isNotEmpty() && setOf("M","V","G").containsAll(available))
    val modules=linkedMapOf<String,String>()
    val vector=mutableMapOf<String,String>()
    val grants=mutableMapOf<Int,Long>()
    val limited=mutableSetOf<Int>()
    for(line in lines.drop(1).dropLast(1)){
        if(line.startsWith("OK "))continue
        val parts=line.split(' ')
        require(parts.size==3 && (if(parts.first()=="R")"G" else parts.first()) in available)
        val (kind,id,value)=parts
        when(kind){
            "M" -> {
                require(id.matches(Regex("[a-zA-Z][a-zA-Z0-9._-]{0,219}")) && value in setOf("enabled","disabled","removing"))
                require(modules.put(id,value)==null)
            }
            "V" -> if(validPackage(id) && value in setOf("0","1"))vector[id]=value
            "G","R" -> {
                if(kind=="R")limited.add(id.toInt())
                val expiry=value.toLong()
                if(expiry==0L || expiry>now/1000)grants[id.toInt()]=expiry
            }
        }
    }
    val uidCount=apps.groupingBy{it.uid}.eachCount()
    val matches=mutableMapOf<String,LocalMatch>()
    for(a in apps){
        val expiry=grants[a.uid]?.takeIf{a.uid%100000 in 10000..19999 && uidCount[a.uid]==1}
        val facts=buildSet{
            if(expiry!=null)add(if(a.uid in limited)"GRANT_LIMITED" else "GRANTED")
            when(vector[a.pkg]){
                "1"->add("VECTOR_ON")
                "0"->add("VECTOR_OFF")
            }
            val key=a.moduleId ?: a.pkg.takeIf{'.' in it}
            when(modules[key]){
                "enabled"->add("MAGISK_ON")
                "disabled"->add("MAGISK_OFF")
                "removing"->add("MAGISK_REMOVE")
            }
        }
        if(facts.isNotEmpty())matches[a.pkg]=LocalMatch(a.stamp,facts,expiry?:0)
    }
    return LocalSnapshot(now,matches,available,modules,vector.size,grants.size)
}

// User-selected, local snapshot. Never trust a UID from an imported file alone.
internal fun importLocal(lines:List<String>, apps:List<DeviceApp>, now:Long):LocalSnapshot {
    val time=lines.first().removePrefix("DEVICE1 ").toLong()
    require(lines.first()=="DEVICE1 $time" && now-time in 0..86_400_000L)
    val installed=apps.associateBy{it.pkg}
    val rows=lines.drop(1).map{ line->
        if(line.startsWith("G ") || line.startsWith("R ")){
            val tokens=line.split(' ')
            require(tokens.size==4 && installed[tokens[3]]?.uid==tokens[1].toInt())
            tokens.take(3).joinToString(" ")
        }else line
    }
    return matchLocal(rows,apps,time).copy(imported=true)
}

private class ScanFailure(val reason:String):Exception()

internal object LocalScan {
    val busy=MutableStateFlow(false)
    val message=MutableStateFlow("")
    val snapshot=MutableStateFlow<LocalSnapshot?>(null)
    private fun file(c:Context)=AtomicFile(File(c.noBackupFilesDir,"device-groups-v1.json"))

    fun load(c:Context){
        val storage=file(c)
        if(!storage.baseFile.exists())return
        runCatching {
            snapshot.value=PolicyCodec.gson.fromJson(storage.readFully().decodeToString(),LocalSnapshot::class.java)
        }.onFailure { message.value="Device scan unreadable. Scan again." }
    }

    private fun readManagers(c:Context):List<String> {
        val apk=c.applicationInfo.sourceDir
        require(apk.startsWith("/data/app/") && apk.endsWith(".apk") && apk.none{it=='\'' || it.isISOControl()})
        val cmd="CLASSPATH='$apk' exec /system/bin/timeout 12 /system/bin/app_process /system/bin com.apkupdater.tracked.DeviceReader"
        val process=try {
            ProcessBuilder("/system/bin/timeout","40","su","-c",cmd).redirectErrorStream(true).start()
        }catch(_:java.io.IOException){throw ScanFailure("Cannot start the root command. Use Import device scan.")}
        val lines=try{
            process.outputStream.close()
            val output=process.inputStream.bufferedReader().useLines{it.take(8193).toList()}
            check(output.size<=8192)
            val code=process.waitFor()
            if(code==124)throw ScanFailure("Root check timed out. Check the manager and retry.")
            if(code!=0 || "LOCAL1" !in output){
                if(output.any{it.contains("ClassNotFound") || it.contains("RuntimeException")})
                    throw ScanFailure("Android could not start the inventory reader. Use Import device scan.")
                throw ScanFailure("Root unavailable ($code). In Magisk 31, open Superuser → + and search for ${c.packageName}. Grant access there or import a device scan.")
            }
            output
        } finally { process.destroy() }
        check(lines.indexOf("END")>lines.indexOf("LOCAL1"))
        return lines.subList(lines.indexOf("LOCAL1"),lines.indexOf("END")+1).filter {
            it=="LOCAL1" || it=="END" || it.startsWith("OK ") || it.take(2) in setOf("M ","G ","R ","V ")
        }
    }

    private fun scan(c:Context,source:android.net.Uri?):LocalSnapshot {
        val lines=if(source==null)readManagers(c) else {
            require(source.scheme=="content")
            requireNotNull(c.contentResolver.openInputStream(source)).bufferedReader().use { stream ->
                val buffer=CharArray(262145)
                var n=0
                while(n<buffer.size){
                    val read=stream.read(buffer,n,buffer.size-n)
                    if(read<0)break
                    n+=read
                }
                require(n in 1 until buffer.size)
                String(buffer,0,n).trimEnd().lines()
            }
        }
        val now=System.currentTimeMillis()
        val packages=c.packageManager.getInstalledPackages(PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_ALL)
        val apps=packages.mapNotNull { info->
            val ai=info.applicationInfo?:return@mapNotNull null
            val pkg=info.packageName
            val id=if("MODULE" in Evidence.forApp(pkg)) runCatching {
                ZipFile(ai.sourceDir).use { zip->
                    val prop=zip.getEntry("assets/module.prop")?:zip.getEntry("module.prop")?:return@use null
                    if(prop.size !in 1..8192)return@use null
                    zip.getInputStream(prop).bufferedReader().useLines { rows->
                        rows.firstOrNull{it.startsWith("id=")}?.substringAfter('=')?.trim()
                    }
                }
            }.getOrNull() else null
            DeviceApp(pkg,ai.uid,info.lastUpdateTime,id)
        }
        check(apps.isNotEmpty())
        return if(source!=null)importLocal(lines,apps,now) else matchLocal(lines,apps,now)
    }

    suspend fun update(c:Context,clear:Boolean=false,source:android.net.Uri?=null)=withContext(Dispatchers.IO){
        if(!busy.compareAndSet(false,true))return@withContext
        try{
            val storage=file(c)
            val result=if(clear){
                storage.delete()
                check(!storage.baseFile.exists())
                null
            } else {
                val next=scan(c,source)
                val old=snapshot.value
                if(old!=null && (next.time<old.time || !next.available.containsAll(old.available)))
                    throw ScanFailure("Older or incomplete scan. Previous results kept.")
                val out=storage.startWrite()
                try {
                    out.write(PolicyCodec.gson.toJson(next).encodeToByteArray())
                    storage.finishWrite(out)
                }catch(e:Exception){storage.failWrite(out);throw e}
                next
            }
            snapshot.value=result
            message.value=""
            Evidence.localChanged()
        }catch(e:Exception){
            message.value=when {
                e is ScanFailure -> e.reason
                clear -> "Could not clear the scan."
                source!=null -> "Use a fresh device scan from this phone, less than 24 hours old."
                else -> "No complete manager results. Check manager availability or import a device scan."
            }
        } finally {busy.value=false}
    }
}

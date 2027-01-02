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
    fun at(now:Long):Set<String> = if(until!=0L && until<=now/1000) signals-"GRANTED" else signals
}
internal data class LocalSnapshot(
    val time:Long, val matches:Map<String,LocalMatch>, val available:Set<String>,
    val modules:Map<String,String>, val vector:Int, val grants:Int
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
    for(line in lines.drop(1).dropLast(1)){
        if(line.startsWith("OK "))continue
        val parts=line.split(' ')
        require(parts.size==3 && parts.first() in available)
        val (kind,id,value)=parts
        when(kind){
            "M" -> {
                require(id.matches(Regex("[a-zA-Z][a-zA-Z0-9._-]{0,219}")) && value in setOf("enabled","disabled","removing"))
                require(modules.put(id,value)==null)
            }
            "V" -> if(validPackage(id) && value in setOf("0","1"))vector[id]=value
            "G" -> {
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
            if(expiry!=null)add("GRANTED")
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

    private fun scan(c:Context):LocalSnapshot {
        val apk=c.applicationInfo.sourceDir
        require(apk.startsWith("/data/app/") && apk.endsWith(".apk") && apk.none{it=='\'' || it.isISOControl()})
        val cmd="CLASSPATH='$apk' exec /system/bin/timeout 12 /system/bin/app_process /system/bin com.apkupdater.tracked.DeviceReader"
        val process=ProcessBuilder("/system/bin/timeout","40","su","-c",cmd)
            .redirectErrorStream(true).start()
        val lines=try{
            process.outputStream.close()
            val output=process.inputStream.bufferedReader().useLines{it.take(8193).toList()}
            check(output.size<=8192 && process.waitFor()==0)
            output
        } finally { process.destroy() }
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
        return matchLocal(lines.dropWhile { it!="LOCAL1" }.takeWhile { it!="END" }.let { rows ->
            check("END" in lines); rows + "END"
        }.filter { it=="LOCAL1" || it=="END" || it.startsWith("OK ") || it.take(2) in setOf("M ","G ","V ") },apps,now)
    }

    suspend fun update(c:Context,clear:Boolean=false)=withContext(Dispatchers.IO){
        if(!busy.compareAndSet(false,true))return@withContext
        try{
            val storage=file(c)
            val result=if(clear){
                storage.delete()
                check(!storage.baseFile.exists())
                null
            } else {
                val next=scan(c)
                check(next.available.containsAll(snapshot.value?.available.orEmpty()))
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
            message.value=if(clear)"Could not clear the scan." else
                "Scan incomplete. Check root access and manager availability. Previous results kept."
        } finally {busy.value=false}
    }
}

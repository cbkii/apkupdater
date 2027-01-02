package com.apkupdater.tracked

import android.database.sqlite.SQLiteDatabase
import android.os.Process
import androidx.annotation.Keep
import java.io.File

/**
 * Short lived, read-only entry point launched only by the local Scan button.
 * No arguments, intents, remote configuration, manager scope lists or scripts.
 * Never start the Android application in this process.
 */
@Keep
object DeviceReader {
    private val id = Regex("[a-zA-Z][a-zA-Z0-9._-]{0,219}")
    private fun plain(file: File) = file.absolutePath == file.canonicalPath

    private fun modules(): List<String> {
        val root = File("/data/adb/modules")
        require(plain(root))
        return requireNotNull(root.listFiles()).mapNotNull { dir ->
            val prop = File(dir, "module.prop")
            if (!dir.isDirectory || !plain(dir) || !prop.isFile || !plain(prop)) return@mapNotNull null
            val key = moduleId(prop) ?: return@mapNotNull null
            val state = when {
                File(dir, "remove").exists() -> "removing"
                File(dir, "disable").exists() -> "disabled"
                else -> "enabled"
            }
            "M $key $state"
        }
    }

    private fun moduleId(prop: File): String? {
        if (prop.length() !in 1..65536) return null
        return prop.useLines { lines ->
            lines.firstOrNull { it.startsWith("id=") }?.substringAfter('=')?.trim()?.takeIf(id::matches)
        }
    }

    private fun vector(): List<String> {
        val path = File("/data/adb/lspd/config/modules_config.db")
        require(path.isFile && plain(path))
        // No default corruption handler. It can delete a database that fails to open.
        return SQLiteDatabase.openDatabase(path.path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS, { _ -> }).use { db ->
            check(db.isReadOnly)
            db.rawQuery("SELECT module_pkg_name,enabled FROM modules WHERE enabled IN (0,1)", null).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val pkg = c.getString(0) ?: continue
                        if (id.matches(pkg)) add("V $pkg ${c.getInt(1)}")
                    }
                }
            }
        }
    }

    private fun grants(): List<String> {
        val magisk = listOf("/debug_ramdisk/magisk","/sbin/magisk","/system/bin/magisk",
            "/system/xbin/magisk","/data/adb/magisk/magisk").first { File(it).canExecute() }
        val proc = ProcessBuilder(magisk, "--sqlite",
            "SELECT uid,until,policy FROM policies WHERE policy IN (2,3) UNION ALL SELECT -1,0,0").start()
        val marker = Regex("""uid=(-?\d+)\|until=(-?\d+)\|policy=([023])""")
        return try {
            val rows = proc.inputStream.bufferedReader().useLines { lines ->
                lines.take(4097).map { requireNotNull(marker.matchEntire(it)).groupValues }.toList()
            }
            check(proc.waitFor() == 0 && rows.size <= 4096 && rows.any { it[1] == "-1" })
            rows.filter { it[1] != "-1" }.map { (if (it[3]=="3") "R " else "G ") + "${it[1]} ${it[2]}" }
        } finally { proc.destroy() }
    }

    @JvmStatic fun main(args: Array<String>) {
        check(Process.myUid() == 0 && args.isEmpty())
        println("LOCAL1")
        for ((kind, read) in listOf("M" to ::modules, "V" to ::vector, "G" to ::grants)) {
            runCatching { read() }.onSuccess { rows ->
                rows.forEach(::println)
                println("OK $kind")
            }
        }
        println("END")
    }
}

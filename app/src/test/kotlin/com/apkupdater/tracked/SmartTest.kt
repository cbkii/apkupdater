package com.apkupdater.tracked

import org.junit.Assert.*
import org.junit.Test
import java.util.zip.*
import java.io.File

class SmartTest {
    private val pkg="com.example.tester"

    @Test fun overlapsAndCorrections(){
        val detected=Book().memberships(pkg,setOf("HOOK","SYSTEM","MOD"))
        assertEquals(listOf("Modified","Xposed modules","System & vendor"),detected.keys.toList())
        assertEquals(emptyMap<String,SmartRule>(),Book().memberships(pkg,setOf("BILLING")))
        assertFalse(SmartRule(setOf("MOD"),exclude=setOf(pkg)).matches(pkg,setOf("MOD")))
        assertTrue(SmartRule(include=setOf(pkg)).matches(pkg,emptySet()))
    }
    @Test fun importOlderAndRoundTrip(){
        val old=PolicyCodec.read("""{"schema":2,"apps":{},"groups":{}}""")
        assertTrue(old.smart.isNotEmpty())
        val custom=old.copy(smart=mapOf("My selection" to SmartRule(include=setOf(pkg),order=listOf("GitLab"),off=setOf("Play"))))
        assertEquals(custom,PolicyCodec.read(PolicyCodec.gson.toJson(custom)))
        assertEquals("GitLab",custom.priority(pkg).first())
        assertFalse("Play" in custom.sources(pkg))
        assertEquals("GitHub",custom.copy(apps=mapOf(pkg to Rule(order=listOf("GitHub")))).priority(pkg).first())
        assertFalse("Play" in custom.copy(smart=emptyMap(),apps=mapOf(pkg to Rule("no-play"))).sources(pkg))
        assertTrue(custom.copy(apps=mapOf(pkg to Rule("paused"))).sources(pkg).isEmpty())
    }
    @Test fun detectMarkersWithoutExecutingCode(){
        val f=File.createTempFile("metadata",".zip")
        try{
            ZipOutputStream(f.outputStream()).use { zip->
                mapOf("META-INF/xposed/java_init.list" to "example.Module","module.prop" to "id=a\nname=Test\nversionCode=1\nupdateJson=https://example.org/test").forEach{(entry,text)->
                    zip.putNextEntry(ZipEntry(entry));zip.write(text.toByteArray());zip.closeEntry()
                }
            }
            assertEquals(setOf("HOOK","MODULE"),ZipFile(f).use{ Evidence.markers(it) })
        }finally{f.delete()}
    }
}

package com.apkupdater.tracked

import org.junit.Assert.*
import org.junit.Test

class ReleaseTest {
    private fun row(v:String)=ReleaseMeta(v,tag="v$v",file="app-$v.apk")
    @Test fun previousMinorIsNotPreviousBuild(){
        val rows=listOf("2.26.11.4","2.25.8.9","2.26.13.7","2.25.12.1").map(::row)
        assertEquals("2.25.12.1",ReleaseRule(strategy="Previous minor").pick(rows,"2.25.3.1")?.version)
        assertNull(ReleaseRule(strategy="Previous minor").pick(rows.take(1),"2.25.3.1"))
        assertEquals("2.26.11.4",ReleaseRule(strategy="Previous release").pick(rows,"2.25.3.1")?.version)
        assertEquals("2.25.12.1",ReleaseRule(strategy="Lag",lag=2).pick(rows,"2.25.3.1")?.version)
    }
    @Test fun retainBetaAndRejectRepackaging(){
        val rows=listOf("6.9.0","6.8.3-beta","6.8.2-beta").map(::row)
        assertEquals("6.8.3-beta", ReleaseRule().pick(rows,"6.8.2-beta")?.version)
        assertNull(ReleaseRule(channel="Stable").pick(rows,"6.8.2-beta"))
        assertEquals(1,progression("1.3-rc.9","1.3-rc.10"))
        assertNull(ReleaseRule().pick(listOf(row("0.0.0-InCar")),"0.0.0-InCar"))
        assertNull(ReleaseRule().pick(listOf(row("583.0.0.39.55").copy(code=900000000)),"591.1.0.61.56"))
        assertNull(ReleaseRule().pick(listOf(row("2.0").copy(code=50),row("3.0").copy(code=40)),"1.0"))
    }
    @Test fun abiAndAmbiguousAssets(){
        val abis=listOf("arm64-v8a")
        val all=listOf("sample-x86_64.apk","sample-arm64-v8a.apk","sample-universal.apk")
        assertEquals(all[1],uniqueAsset(all,abis){it})
        assertNull(uniqueAsset(all+"second-arm64.apk",abis){it})
        assertNull(uniqueAsset(listOf(all[0]),abis){it})
        val twin=row("2.0")
        assertNull(ReleaseRule().pick(listOf(twin,twin.copy(file="other.apk")),"1.0"))
        assertEquals("2.0",ReleaseRule(filters=listOf(ReleaseFilter(text="app-"))).pick(listOf(twin,twin.copy(file="other.apk")),"1.0")?.version)
        assertEquals("v2.10",extractReleaseVersion("latest","example-v2.10-arm64.apk","Example"))
        assertEquals("",extractReleaseVersion("v2.10","example-v2.9-arm64.apk","Example"))
        assertEquals(assetFamily("sample-1.2-arm64.apk"),assetFamily("sample-v2.3-arm64.apk"))
        assertNotEquals(assetFamily("sample-1.2-arm64.apk"),assetFamily("sample-fork-2.3-arm64.apk"))
    }
    @Test fun publicationAndFallback(){
        val app=row("2.1").copy(published=100,latest=true)
        val bad=row("2.2").copy(published=220000)
        val items=listOf(bad,app)
        assertEquals(app,ReleaseRule(days=1).pick(items,"1.0",230000))
        assertNull(ReleaseRule(days=1,fallback=false).pick(items,"1.0",230000))
        assertNull(ReleaseRule(days=1).pick(listOf(row("3.0")),"1.0",230000))
        assertEquals(app,ReleaseRule(strategy="Publisher latest").pick(items,"1.0"))
        assertNull(ReleaseRule(deferUntil=230001).pick(items,"1.0",230000))
        assertEquals(app,ReleaseRule(branch="2.1",minimum="2.1",maximum="2.2").pick(items,"1.0"))
        assertEquals(app,ReleaseRule(strategy="Exact version",pin="2.1").pick(items,"1.0"))
        assertFalse(ReleaseRule(strategy="Lag").accepts(app,"1.0"))
    }
    @Test fun importInheritanceResetAndPatternSafety(){
        val p="org.example.demo"
        val grp=ReleaseRule(channel="Beta")
        val book=Book(groups=mapOf("Test" to Group(setOf(p),Rule(release=grp))),releases=ReleaseRule(days=2))
        assertEquals(grp,book.releaseFor(p))
        val changed=book.withSettings(setOf(p)){it.copy(release=ReleaseRule(days=4))}
        assertEquals(4,changed.releaseFor(p).days)
        assertEquals(2,changed.releaseFor("org.example.other").days)
        assertEquals(changed,PolicyCodec.read(PolicyCodec.gson.toJson(changed)))
        assertEquals(ReleaseRule(),PolicyCodec.read("""{"schema":2,"groups":{},"apps":{}}""").releases)
        for(text in listOf("(","[","(a+)+","a{100000}","\\1")){
            assertThrows(IllegalArgumentException::class.java){ReleaseFilter(text=text,regex=true).pattern()}
        }
        assertTrue(ReleaseFilter(text="^pro-.*[.]apk$",regex=true).pattern().matches("pro-1.5.apk"))
        assertEquals("sample/project",githubPath("https://github.com/sample/project/releases"))
        assertEquals("",githubPath("https://example.org/sample/project"))
    }
}

package com.apkupdater.tracked

import java.io.DataInputStream
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import org.junit.Assert.*
import org.junit.Test

class AssetTest {
    private val root="https://github.com/example/tools/releases"

    @Test fun exactTagAndLatest() {
        val file="app-arm64+beta.apk"
        val fixed=Asset.parse("$root/download/all/$file?download=1")
        assertEquals("all",fixed.tag)
        assertEquals(file,fixed.file)
        assertEquals(fixed,Asset.parse(fixed.subscription))
        assertEquals(fixed,Asset.release("$root/tag/all").copy(file=file))
        val latest=Asset.release(root).copy(file=file)
        assertNull(latest.tag)
        assertEquals(latest,Asset.parse(latest.subscription))
        assertEquals(latest,Asset.release("$root/latest/").copy(file=file))
        assertEquals(fixed.subscription,latest.download("all"))
    }

    @Test fun rejectAmbiguousAndForeignSources() {
        for(link in listOf("$root/download/all/..%2Ffile.apk","$root/download/all/a.apks",
            "$root/download/all/","$root/download/all/a.apk#other","http://github.com/a/b/releases/download/a/b.apk",
            "https://github.com@example.org/a/b/releases/download/a/b.apk",
            "https://other.example/a/b/releases/download/all/a.apk")) {
            assertTrue(runCatching { Asset.parse(link) }.isFailure)
        }
    }

    @Test fun linkedSourcesPreserveTagCaseAndIdentity(){
        val project=Asset.release("https://github.com/example/tools")
        assertEquals(project,Asset.release(root))
        assertEquals(project,Asset.release("https://GitHub.com/example/tools"))
        assertEquals("Case.APK",Asset.parse("HTTPS://GitHub.com/me/R/releases/download/Test/Case.APK").file)
        assertTrue(runCatching { Asset.release("https://github.com.example.org/a/b") }.isFailure)
        assertEquals(project,Asset.release("https://github.com/example/tools.git"))
        assertEquals("v1.git",Asset.release("$root/tag/v1.git").tag)
        val exact=project.copy(file="tool+arm64.apk",tag="v1")
        val a=Follow("com.example.Fork",exact.subscription)
        val duplicate=a.copy(url=a.url.replace("example/","EXAMPLE/")+"?download=1")
        val later=a.copy(url=exact.copy(tag=null).subscription)
        val tagged=a.copy(url=exact.copy(tag="V1").subscription)
        assertEquals(listOf(a,later,tagged),mergeFollows(listOf(a),listOf(duplicate,later,tagged)))
        val link=Offer(a.pkg,"Direct asset",exact.file,exact.page,"",0,"")
        assertTrue(listOf(a).matches(link))
        assertFalse(listOf(later).matches(link))
        assertFalse(listOf(a).matches(link.copy(pkg="com.example.fork")))
        assertEquals(listOf(a),importLinks("https://gitlab.com/example/test\napk-link-v1 ${a.pkg} ${a.url}\n"))
        assertTrue(runCatching{importLinks("apk-link-v1 ${a.pkg} https://example.com/file.apk")}.isFailure)
    }

    @Test fun rollingRelease() {
        fun revision(c:String,id:Long=1,time:String="day1")=assetRevision("sha256:"+c.repeat(64),id,time,100)
        assertNotEquals(revision("a"),revision("b"))
        assertEquals(revision("a"),revision("a",2,"day2"))
        assertNotEquals(assetRevision("",1,"day1",100),assetRevision("",2,"day1",100))
        assertNotEquals(assetRevision("",1,"day1",100),assetRevision("",1,"day2",100))
        assertTrue(runCatching {assetRevision("sha256:wrong",2,"day2",100)}.isFailure)
        assertTrue(runCatching {assetRevision("",2,"day2",Long.MAX_VALUE)}.isFailure)
    }

    @Test fun sameVersionDifferentBytes() {
        assertEquals("Same code • different build",compareBuild(2147483647,2147483647,false))
        assertEquals("Installed file",compareBuild(9,9,true))
        assertEquals("Older build",compareBuild(9,8,false))
        assertEquals("Newer build",compareBuild(9,10,false))
    }

    @Test fun compareModifiedBuildNames() {
        assertEquals(1, namedBuild("2026.9.1","2026.40.0"))
        assertEquals(-1, namedBuild("2026.40.0","2026.9.1"))
        assertEquals(0, namedBuild("v3.1","3.1.0"))
        assertNull(namedBuild("r1234-beta","r4444"))
    }

    @Test fun restrictedIdentity() {
        val keys=KeyPairGenerator.getInstance("RSA").apply {initialize(3072)}.generateKeyPair()
        val identity=AppIdentity(keys.public as RSAPublicKey,keys.private)
        assertEquals(407,identity.publicKeyBlob.size)
        val data="unit test".toByteArray()
        assertNull(identity.getSignature(data,"ssh-rsa"))
        for(bits in listOf(256,512)){
            val name="rsa-sha2-$bits"
            val input=DataInputStream(identity.getSignature(data,name)!!.inputStream())
            assertEquals(name,String(ByteArray(input.readInt()).also { input.readFully(it) }))
            val signature=ByteArray(input.readInt()).also { input.readFully(it) }
            val verifier=Signature.getInstance("SHA${bits}withRSA")
            verifier.initVerify(keys.public)
            verifier.update(data)
            assertTrue(verifier.verify(signature))
        }
        assertTrue(runCatching { PrivateSSH.parse("example 192.168.1.1 "+"x".repeat(500)) }.isFailure)
    }
}

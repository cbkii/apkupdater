package com.apkupdater.tracked

import android.net.Uri
import com.apkupdater.data.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mock

class ReleaseFeedTest {
    private val app = "org.example.mobile"
    private val installed = InstalledEdition("591.1.0.61.56",591,"a".repeat(64),sha="b".repeat(64))
    private val file = Offer(app,"Project","Example Plus","https://example.org/file",
        "f".repeat(64),77,"",code=592,version="592.0",cert=installed.signer,verification="signature verified")
    private fun comparison(o:Offer) = Comparison("Sample",installed,o,finding(o,installed,classify(o,installed,emptyList())))
    private fun card(pkg:String,offer:Offer?=null) = AppUpdate(
        "App",pkg,"592.0",installed.name,592,591,
        if(offer==null)GitHubSource else CustomServerSource,iconUri=mock(Uri::class.java),
        reviewOffer=offer,link=Link.Url("https://example.org/file.apk")
    )

    @Test fun oneCardPerAppWithoutPromotingAlternatives() {
        val second=file.copy(pkg="org.example.second",version="583.0.0.39.55")
        val different=file.copy(revision="3".repeat(64),cert="4".repeat(64))
        val native=card(app)
        val companion=card(app,file)
        val evidence=FeedEvidence(mapOf(second.pkg to listOf(comparison(second)),
            app to listOf(comparison(file),comparison(different))))
        val rows=feedRows(listOf(native,companion),emptyList(),evidence)
        assertEquals(listOf(app,second.pkg),rows.map{it.pkg})
        assertEquals(listOf(native,companion),rows[0].options)
        assertEquals(listOf(different),rows[0].alternatives.map{it.offer})
        assertTrue(rows[1].options.isEmpty())
        assertEquals(ReleaseLight.RISK,rows[1].alternatives.single().finding.signal)
        assertEquals(2,feedRows(emptyList(), emptyList(), evidence).size)
    }

    @Test fun signalsCannotSuggestAnUnsafeUpgrade(){
        assertEquals(ReleaseLight.READY,comparison(file).finding.signal)
        assertEquals(ReleaseLight.RISK,comparison(file.copy(version="583.0.0.39.55",code=999)).finding.signal)
        assertEquals(ReleaseLight.RISK,comparison(file.copy(code=586)).finding.signal)
        assertEquals(ReleaseLight.RISK,comparison(file.copy(cert=PUBLIC_TEST)).finding.signal)
        assertEquals(ReleaseLight.RISK,comparison(file.copy(cert="1".repeat(64))).finding.signal)
        assertEquals(ReleaseLight.CHECK,comparison(file.copy(code=591)).finding.signal)
        assertEquals(ReleaseLight.CHECK,comparison(file.copy(code=0,stage="browser")).finding.signal)
        assertEquals(ReleaseLight.CHECK,comparison(file.copy(issue="Stale")).finding.signal)
    }

    @Test fun listingAndDownloadKeepTheirDisplayedIdentity(){
        val listing=file.copy(code=0,version="",cert="",revision="",stage="listing",
            listing=ListingInfo(edition="Plus",variant="Dark",version=file.version))
        assertEquals("Plus · Dark",listing.displayEdition)
        assertEquals(file.version,listing.shownVersion)
        val match=file.copy(listing=listing.listing)
        assertTrue(listing.matchesResolved(match))
        assertFalse(listing.matchesResolved(match.copy(version="591.0")))
        assertFalse(listing.matchesResolved(match.copy(listing=listing.listing!!.copy(variant="Light"))))
        assertFalse(listing.matchesResolved(match.copy(origin="https://example.org/other")))
        assertFalse(listing.matchesResolved(match.copy(pkg="another.app")))
        assertTrue(file.sameFileAs(file.copy(failures=1)))
        assertFalse(file.sameFileAs(file.copy(revision="2".repeat(64))))
        assertFalse(file.sameFileAs(file.copy(cert=PUBLIC_TEST)))
        assertFalse(file.sameFileAs(file.copy(bytes=100)))
    }

    @Test fun pendingSiteCheckAndSourceAreNotAnEdition(){
        val site=file.copy(publisher="Example",label="Example",code=0,stage="browser",
            issue="browser · owner verification on example.org · open source or retry")
        assertTrue(site.needsSiteCheck)
        assertEquals("Browser check",comparison(site).finding.label)
        assertEquals("Edition not listed",site.editionForDisplay)
        assertEquals("Plus",site.copy(listing=ListingInfo(edition="Plus")).editionForDisplay)
    }

    @Test fun publicCardAndSizeSurviveBackoffButCannotOverrideAnApk(){
        val info = ListingInfo(variant="Mod 2",size="284.1 MB",sizeSource="DevUploads",
            mirror="https://devuploads.com/abcde123",version="6.110.2")
        val o=file.copy(publisher="RockMods",label="RockMods",stage="pending",issue="owner verification on devuploads.com",
            origin="https://www.rockmods.net/apps/demo-mod-apk",code=0,revision="",bytes=0,cert="",listing=info,retryAfter=161)
        assertEquals("284.1 MB on DevUploads",o.sizeText())
        assertEquals(info.mirror,o.webPage)
        assertTrue(o.siteAdvice(100).contains("2 min"))
        assertFalse(o.siteAdvice(161).contains("min."))
        assertFalse(o.actionable)
        assertTrue(o.copy(bytes=1048576).sizeText().endsWith("MiB"))
        listOf("http://devuploads.com/abcde","https://devuploads.com.evil.com/abcde",
            "https://devuploads.com/abcde?key=value","https://www.rockmods.net/file/token").forEach{
            val stale=o.copy(listing=info.copy(mirror=it))
            assertNull(stale.publicMirror)
            assertEquals("https://www.rockmods.net/download/demo-mod-apk?version=6.110.2",stale.webPage)
        }
        val mismatch=o.copy(issue="listing · Different package · check package mapping")
        assertEquals(ReleaseLight.RISK,comparison(mismatch).finding.signal)
        assertTrue(mismatch.packageConflict)
        assertEquals(o.origin,mismatch.webPage)
        val target="https://www.rockmods.net/download/demo-mod-apk?version=6.110.2%20"
        assertEquals(target,mismatch.copy(listing=info.copy(downloadPage=target)).webPage)
        assertEquals(o.origin,mismatch.copy(listing=info.copy(downloadPage=target+"&extra=yes")).webPage)
    }

    @Test fun olderOnlyAppsLastWithNoAutomaticFallback() {
        val old=file.copy(version="583.0.0.39.55",code=999,cert="5".repeat(64))
        val oldSite=old.copy(version="",code=0,revision="",cert="",bytes=0,
            listing=ListingInfo(version="2.0.6"),issue="listing · Different package",stage="listing")
        val other=file.copy(pkg="org.example.other",code=0,cert="",stage="listing")
        val paired=FeedEvidence(linkedMapOf(app to listOf(comparison(oldSite),comparison(old)),
            other.pkg to listOf(comparison(other))))
        val rows=feedRows(emptyList(),emptyList(),paired)
        assertEquals(app,rows.last().pkg)
        assertTrue(rows.last().alternatives.all{it.older && it.finding.label=="DOWNGRADE"})
        assertTrue(upgrades(listOf(oldSite,old),installed,emptyList()).isEmpty())
        val equal=file.copy(code=installed.code,version=installed.name)
        val mixed=feedRows(emptyList(),emptyList(),FeedEvidence(mapOf(app to
            listOf(comparison(old),comparison(equal)))))
        assertEquals(equal,mixed.single().alternatives.first().offer)
        assertFalse(mixed.single().alternatives.first().older)
        assertTrue(comparison(old.copy(version="592",code=590)).older)
        assertFalse(comparison(other.copy(version="")).older)
    }

    @Test fun advertisedPostCanBlockButNotQualifyForUpdates(){
        val c=Channel(name="Publisher",advertisedVersion="583.0.1",architectures=listOf("arm64"),advertisedMB="219.8")
        val posted=file.copy(revision="",version="",code=0,bytes=0,cert="",channel=c)
        assertEquals("219.8 MB listed",posted.sizeText())
        assertEquals("arm64",posted.advertisedAbi)
        assertTrue(comparison(posted).older)
        val next=posted.copy(channel=c.copy(advertisedVersion="592.0",attachmentBytes=1048576))
        assertEquals(ResultKind.Unverified,classify(next,installed,emptyList()))
        assertTrue(next.sizeText().endsWith("MiB attached"))
        assertFalse(comparison(next).older)
        assertTrue(upgrades(listOf(posted,next),installed,emptyList()).isEmpty())
    }

    @Test fun nativeSourceAndEditionShowEvidenceOrExplicitUnknown(){
        val native=card(app)
        assertEquals("Edition not listed",native.editionLine())
        val mapped=native.copy(releaseMeta=ReleaseMeta(edition="FOSS",flavour="Beta",repo="Org/Example"))
        assertEquals("GitHub · Org/Example",mapped.sourceLine())
        assertEquals("FOSS · Beta",mapped.editionLine())
    }
}

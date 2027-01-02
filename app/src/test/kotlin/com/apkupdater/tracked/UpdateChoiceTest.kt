package com.apkupdater.tracked

import android.net.Uri
import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.data.ui.Link
import com.apkupdater.data.ui.Source
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mock

class UpdateChoiceTest {
    private fun release(source:String, code:Long)=AppUpdate(
        "Sample", "example.app", "2.$code", "1.0", code, 1L,
        Source(source, 0), iconUri=mock(Uri::class.java), link=Link.Url("https://example.org/$code.apk")
    )
    @Test fun explicitSelectionIsSharedByCardAndBatchRegardlessOfOrder(){
        val a=release("GitHub",3)
        val b=release("F-Droid",2)
        for(rows in listOf(listOf(a,b),listOf(b,a))){
            assertEquals(b,resolveChoice(rows,b.choice()){a})
            assertEquals(a,resolveChoice(rows,null){a})
            assertNull(resolveChoice(rows,b.choice()){a}?.takeIf{it.source==a.source})
        }
    }
    @Test fun missingExcludedOrReplacedFileDoesNotSilentlySwitch(){
        val a=release("A",3)
        val b=release("B",2)
        val selected=b.choice()
        assertNull(resolveChoice(listOf(a),selected){a})
        assertNull(resolveChoice(listOf(a,b.copy(link=Link.Url("https://example.org/new.apk"))),selected){a})
        assertNull(resolveChoice(listOf(b,b),selected){a})
        assertNull(resolveChoice(emptyList(),selected){a})
    }
    @Test fun appPreferencesReplaceGroupPriorityButNeverEnableBlockedSources(){
        val pkg="example.app"
        val group=Group(setOf(pkg),Rule(preferredSource="GitHub", preferredVariant="stable"))
        val book=Book(groups=mapOf("sample" to group),disabled=setOf("Play"),
            apps=mapOf(pkg to Rule(preferredSource="GitLab",preferredVariant="beta")))
        assertEquals("GitLab",book.preferredProvider(pkg))
        assertEquals("beta",book.preferredEdition(pkg))
        assertEquals("GitLab",book.priority(pkg).first())
        assertFalse("Play" in book.sources(pkg))
        assertEquals("GitHub",book.copy(apps=emptyMap()).preferredProvider(pkg))
    }
    @Test fun laterInstallationReleasesTheOneTimeChoice(){
        val a=release("A",3)
        val b=release("B",2)
        val next=a.copy(oldVersion=b.version,oldVersionCode=b.versionCode)
        assertEquals(next,resolveChoice(listOf(next),b.choice()){next})
    }
    @Test fun failedLimitedAndTargetedChecksCannotClaimFullCoverage(){
        val full=Coverage(null,emptyList(),null,3)
        assertTrue(full.complete)
        assertNull(full.description())
        listOf(full.copy(scope="GitHub"),full.copy(failed=listOf("F-Droid")),
            full.copy(partial="Check deferred"),full.copy(answered=0),full.copy(cancelled=true)).forEach{
            assertFalse(it.complete)
            assertNotNull(it.description())
        }
    }
}

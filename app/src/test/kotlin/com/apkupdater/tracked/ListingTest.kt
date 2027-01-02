package com.apkupdater.tracked

import org.junit.Assert.*
import org.junit.Test

class ListingTest {
    private val original=Offer("org.example.app","RockMods","RockMods","https://www.rockmods.net/apps/example-mod-apk",
        "",0,"check time",version="5.0")
    @Test fun clientLimitsAreBoundToTheLastHostRevision(){
        val rev="a".repeat(64)
        val caps=listOf(3,1536,32,7)
        val values=listOf("2","2048","16","5")
        assertEquals("tune2 $rev 2 2048 16 5",limitCommand(rev,values,caps))
        assertNull(limitCommand("old",values,caps))
        for(i in values.indices){
            val bad=values.toMutableList()
            bad[i]=if(i==1)"1024" else "999"
            assertNull(limitCommand(rev,bad,caps))
        }
    }
    @Test fun pilotAndChannelReorderPreserveRestrictions(){
        val full=listOf("tg:10000","GitHub","RockMods","tg:20000","Play")
        assertEquals(listOf("tg:20000","GitHub","RockMods","tg:10000","Play"),
            reorderChannels(full,listOf("tg:20000","tg:10000")))
        val before=PolicyCodec.gson.toJson(Channels.names.values)
        try{
            Channels.read("""[{"key":"tg:10000","family":"Other Telegram","name":"Example","pilotPkg":"org.example.one"}]""")
            assertTrue("tg:10000" in Book().sources("org.example.one",true))
            assertFalse("tg:10000" in Book().sources("org.example.two",true))
            assertFalse("tg:10000" in Book(disabled=setOf("tg:10000")).sources("org.example.one",true))
            assertFalse("tg:10000" in Book(apps=mapOf("org.example.one" to Rule(onlySource="Project"))).sources("org.example.one",true))
        }finally{Channels.read(before)}
    }
    @Test fun listingIsNeverIdentityOrFileProof(){
        val decor=PolicyCodec.gson.fromJson("""{"edition":"Premium","variant":"Mod 2","abi":"Arm64","size":"15 MB"}""",ListingInfo::class.java)
        val lead=original.copy(listing=decor)
        assertEquals("Premium · Mod 2",lead.displayEdition)
        assertEquals("15 MB listed · Arm64",lead.releaseDetails)
        assertEquals(original.variantId,lead.variantId)
        assertEquals(original.key,lead.key)
        assertEquals(original.choice,lead.choice)
        assertFalse(lead.actionable)
        assertEquals(0L,lead.bytes)
        assertEquals(lead,PolicyCodec.gson.fromJson(PolicyCodec.gson.toJson(lead),Offer::class.java))
    }
    @Test fun preferActualBytesAndNeverInventSizeOrDate(){
        assertEquals("Size not listed",original.copy(listing=ListingInfo()).releaseDetails)
        val inspected=original.copy(bytes=2097152,listing=ListingInfo(size="1.9 MB",published="8 Jan 2026"))
        assertTrue(inspected.releaseDetails.endsWith("MiB · 8 Jan 2026"))
        assertFalse(inspected.sizeText().contains("listed"))
        assertEquals("RockMods",original.displayEdition)
        assertEquals("Size unknown",original.sizeText())
    }
}

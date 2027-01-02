package com.apkupdater.tracked

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SourcePackTest {
    private val channel = "tg:909090"
    private fun directory() = Channels.read("""[{"key":"$channel","name":"Private","family":"Telegram"}]""")
    @After fun clearDirectory() = Channels.read("[]")

    @Test fun roundTripRedactsPrivateFields() {
        directory()
        val initial = Book(apps = mapOf("a.App" to Rule(
            order = listOf(channel,"Direct asset"), deny = setOf("Play"),
            favourite = "Direct asset|personal.apk|https://example.org/private"
        )))
        val pack = SourcePack.from(initial,"a.App",true)
        val text = pack.encode()
        for (privateValue in listOf(channel,"a.App","Private","personal","https:"))
            assertFalse(text.contains(privateValue))
        assertEquals(listOf("channel-1"),pack.slots)
        assertEquals(listOf("Play"),pack.exclude)
        assertEquals(pack,SourcePack.parse(text))
        assertTrue(SourcePack.from(initial,"a.App",false).exclude.isEmpty())
    }

    @Test fun selectionAndRestrictions() {
        directory()
        val before = Book(order=listOf("Play","RockMods",channel),disabled=setOf("GitHub"),
            apps=mapOf("a.A" to Rule(sourceOverrides=setOf("Play"),ignore=setOf("A")),
                "a.B" to Rule(favourite="RockMods|RockMods|"),
                "a.C" to Rule(exclusive="Direct asset|test|"),
                "a.D" to Rule(mode="paused")))
        val pack = SourcePack(listOf("channel-1","RockMods","Play"),listOf("Play"))
        val after = pack.merge(before,setOf("a.A","a.B","a.C","a.D"),mapOf("channel-1" to channel))
        assertEquals(channel,after.sources("a.A").first())
        assertFalse("Play" in after.sources("a.A"))
        assertFalse("GitHub" in after.sources("a.A"))
        assertEquals(setOf("A"),after.apps["a.A"]?.ignore)
        assertTrue(after.sources("a.D").isEmpty())
        for (key in listOf("a.B","a.C","other.Package"))
            assertEquals(before.apps[key],after.apps[key])
        assertEquals(after,pack.merge(after,setOf("a.A"),mapOf("channel-1" to channel)))
    }

    @Test fun cannotWidenExistingRules() {
        directory()
        val pack=SourcePack(listOf("Play","RockMods","GitHub","channel-1"))
        for (mode in modes) for (managed in listOf(true,false)) {
            val book=Book(groups=mapOf("G" to Group(setOf("x"),Rule(mode=mode,allow=setOf("GitHub"),deny=setOf(channel)))))
            val next=pack.merge(book,setOf("x"),mapOf("channel-1" to channel))
            assertEquals(book.sources("x",managed).toSet(),next.sources("x",managed).toSet())
        }
    }

    @Test fun portableNoPlayAndPrivateExclusion() {
        val original=Book(groups=mapOf("local" to Group(setOf("x"),Rule(mode="no-play"))))
        val pack=SourcePack.from(original,"x",true)
        assertEquals(listOf("Play"),pack.exclude)
        val selected=Book(apps=mapOf("y" to Rule(sourceOverrides=setOf("Play"))))
        val next=pack.merge(selected,setOf("y"),emptyMap())
        assertFalse("Play" in next.sources("y"))
        assertTrue("Play" in next.sources("z"))
    }

    @Test fun strictParsingAndBinding() {
        val pack=SourcePack(listOf("channel-1","GitHub"),listOf("channel-1"))
        val raw=pack.encode()
        for(bad in listOf(raw+"{}",raw.replace("1,","2,"),raw.replace("GitHub","tg:123"),
                raw.replace("GitHub","channel-1"),raw.replace("GitHub","https://example.org"),
                raw.replaceFirst("{","{\"version\":1,"),raw.replaceFirst("{","{\"hidden\":1,"))) {
            assertTrue(bad,runCatching { SourcePack.parse(bad) }.isFailure)
        }
        assertTrue(runCatching { pack.merge(Book(),setOf("a"),emptyMap()) }.isFailure)
        assertTrue(runCatching { pack.merge(Book(),setOf("a"),mapOf("channel-1" to "Play")) }.isFailure)
    }
}

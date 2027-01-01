package com.apkupdater.tracked

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.mockito.Mockito.*
import com.apkupdater.util.play.PlayClientProvider
import com.apkupdater.repository.PlayRepository
import com.apkupdater.data.ui.*
import com.apkupdater.prefs.Prefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class PolicyTest {
    private val p="com.test.MixedCase"
    private val q="com.test.free"
    private val storage=mutableMapOf<String,Any?>()
    private val prefs=Proxy.newProxyInstance(javaClass.classLoader,
        arrayOf(SharedPreferences::class.java,SharedPreferences.Editor::class.java)) { self,m,a ->
        when {
            m.name=="edit" -> self
            m.name=="commit" -> true
            m.name=="apply" -> null
            m.name.startsWith("get") -> storage[a[0]] ?: a[1]
            m.name.startsWith("put") -> {storage[a[0] as String]=a[1];self}
            m.name=="remove" -> {storage.remove(a[0]);self}
            else -> error(m.name)
        }
    } as SharedPreferences
    @Before fun setup(){Policies.load(prefs)}
    private val b=Book(groups=mapOf("Team" to Group(setOf(p),Rule("no-play",deny=setOf("Play")))))
    @Test fun explicitAppChoiceOverridesOnlyItsGroupDefault(){
        val group=Book(groups=mapOf("mine" to Group(setOf(p,q),Rule("no-play"))))
        val before=group.copy(apps=mapOf(p to Rule(order=listOf("Play"))))
        assertFalse("Play" in before.sources(p))
        val selected=before.editSources(setOf(p),"Play",true,setOf(p,q))
        assertEquals("Play",selected.sources(p,true).first())
        assertFalse("Play" in selected.sources(q))
        assertEquals(group.groups,selected.groups)
        val saved=PolicyCodec.read(PolicyCodec.gson.toJson(selected))
        assertEquals(selected,saved)
        assertFalse("Play" in saved.resetSources(setOf(p)).sources(p))
        assertFalse("Play" in saved.editSources(setOf(p),"Play",false,emptySet()).sources(p))
        assertFalse("Play" in saved.copy(disabled=setOf("Play")).sources(p))
        assertFalse("GitHub" in saved.sources(p,true))
    }

    @Test fun installedOptInAndMigration(){
        val migrated=initialTracking(listOf(p,q,p,""),listOf(q))
        assertEquals(setOf(p),migrated)
        storage["following4"]=migrated
        Policies.load(prefs)
        Policies.inventory(setOf(p,q,"org.new"))
        assertFalse(Policies.ignored(p))
        assertTrue(Policies.ignored(q))
        assertFalse(Policies.allowQuery("org.new","Play"))
        assertTrue(Policies.sources(q).isEmpty())
        assertTrue(Policies.sources("org.new").isEmpty())
        assertTrue(Policies.allows("org.notInstalled","Play"))
        Policies.track(setOf(q),true)
        assertTrue(Policies.allows(q,"Play"))
        Policies.track(setOf(p),false)
        Policies.load(prefs)
        Policies.inventory(setOf(p,q))
        assertEquals(setOf(q),Policies.following)
        assertFalse(Policies.allows(p,"Play"))
        assertTrue(Policies.sources(p).isEmpty())
        assertThrows(IllegalStateException::class.java){Policies.requirePlay(listOf(p))}
    }

    @Test fun overridesDoNotCancelGroupOrGlobalRestrictions(){
        val direct=Book(apps=mapOf(p to Rule("modified",favourite="RockMods|edition|")))
        val allow=direct.withSwitch(p,"Play",true,true)
        assertTrue("Play" in allow.sources(p,true))
        assertFalse("GitHub" in allow.sources(p,true))
        assertFalse("Play" in allow.copy(groups=b.groups).withSwitch(p,"Play",true,true).sources(p,true))
        val off=allow.copy(disabled=setOf("Telegram"))
        assertFalse("Telegram" in off.sources(q))
        assertFalse("Play" in off.withSwitch(p,"Play",false,true).sources(p,true))
        assertFalse("Play" in allow.resetSources(setOf(p)).sources(p,true))
        assertEquals("RockMods|edition|",allow.resetSources(setOf(p)).apps[p]?.favourite)
        assertEquals(off,PolicyCodec.read(PolicyCodec.gson.toJson(off)))
        assertEquals(emptySet<String>(),PolicyCodec.read("""{"schema":2,"apps":{},"groups":{}}""").disabled)
    }

    @Test fun selectAllAcrossPages(){
        val inventory=(0..400).map {id->
            mock(AppInstalled::class.java).also {
                doReturn("org.test.app$id").`when`(it).packageName
                doReturn("Reader $id").`when`(it).name
                doReturn(id%3==0).`when`(it).system
                doReturn(id%2==0).`when`(it).disabled
                doReturn(id%5==0).`when`(it).ignored
            }
        }
        val filter=AppFilter(system=true,disabled=true,tracked=true,source="Play",policy="Custom")
        assertEquals(401,inventory.count{AppFilter().matches(it,"",emptyList(),emptySet())})
        val matches=inventory.filter{filter.matches(it,"ORG.TEST",listOf("Play"),setOf("Custom"))}.map{it.packageName}.toSet()
        assertEquals((0..400 step 6).filter{it%5!=0}.map{"org.test.app$it"}.toSet(),matches)
        assertFalse(filter.matches(inventory[6],"Reader",emptyList(),setOf("Custom")))
        assertFalse(filter.matches(inventory[6],"Reader",listOf("Play"),emptySet()))
        assertTrue(filter.matches(inventory[6],"reader 6",listOf("Play"),setOf("Custom")))
        val before=setOf("org.test.app1")
        assertEquals(before,changeTracking(changeTracking(before,matches,true),matches,false))
    }

    @Test fun sourceMoveAndIgnoredQueue(){
        val order=listOf("Play","GitLab","GitHub")
        assertEquals(order,orderMove(order,"Play",-1))
        assertEquals(listOf("GitLab","Play","GitHub"),orderMove(order,"Play",1))
        val card=mock(AppUpdate::class.java)
        doReturn(q).`when`(card).packageName
        doReturn(PlaySource).`when`(card).source
        Policies.inventory(setOf(q))
        assertFalse(Policies.permits(card))
        assertNull(Policies.batchChoice(listOf(card)))
        Policies.track(setOf(q),true)
        assertTrue(Policies.permits(card))
        Policies.track(setOf(q),false)
        assertThrows(IllegalStateException::class.java){Policies.gate(card)}
    }
    @Test fun importerRetainsDormantAndCase(){
        val json="""{"templates":{"Trial":{"appList":["com.test.MixedCase","com.test.MixedCase","com.android.shell","org.example.absent"]}}}"""
        val g=PolicyCodec.read(json).groups.getValue("Trial")
        assertEquals(setOf(p,"org.example.absent"),g.packages)
        assertTrue(g.rule.mode=="inherit")
    }
    @Test fun roundTripMergeRollback(){
        val input=PolicyCodec.read(PolicyCodec.gson.toJson(b))
        assertEquals(b,input)
        val x=Book(groups=mapOf("Team" to Group(setOf(q))))
        assertEquals(b,b.merge(x,false))
        assertEquals(x,b.merge(x,true))
        Policies.save(input);Policies.save(x);Policies.save(Policies.previous()!!)
        assertFalse(Policies.allows(p,"Play"))
    }
    @Test fun noFallbackThroughPriorityOrOverride(){
        val r=b.copy(apps=mapOf(p to Rule("selected",setOf("Play","RockMods"),order=listOf("Play"))))
        assertEquals(listOf("RockMods"),r.sources(p))
        assertTrue(r.copy(apps=mapOf(p to Rule("paused"))).sources(p).isEmpty())
        assertTrue(r.sources(q).containsAll(stores))
        assertTrue(r.sources(p.lowercase()).contains("Play"))
    }
    @Test fun upgradesAndDisconnect(){
        storage["links"]="""[{"pkg":"$p","url":"https://example.org/asset"}]"""
        storage["protected"]=setOf(q)
        Policies.load(prefs)
        storage.clearExcept("retained")
        Policies.load(prefs)
        assertEquals(setOf(p,q),Policies.managed)
        assertFalse(Policies.allows(p,"Play"));assertFalse(Policies.allows(q,"Play"))
        Policies.save(b); Policies.load(prefs)
        assertFalse(Policies.allows(p,"Play"))
    }
    private fun MutableMap<String,Any?>.clearExcept(k:String){keys.retainAll(setOf(k))}
    @Test fun requestsAndRetries(){
        Policies.save(b)
        val requests=mutableListOf<List<String>>()
        fun request(list:List<String>){Policies.requirePlay(list);requests.add(list)}
        val cache=listOf(p,q)
        val filtered=Policies.eligible(cache,"Play"){it}
        request(filtered)
        assertEquals(listOf(listOf(q)),requests)
        assertFalse(Policies.allowQuery(p,"Play"))
        assertFalse(Policies.allowQuery("https://example.test/apps?id=com.test%2EMixedCase","Play"))
        assertTrue(Policies.allowQuery("free maps","Play"))
        assertThrows(IllegalStateException::class.java){request(cache)}
        Policies.change(q,Rule("paused"))
        assertThrows(IllegalStateException::class.java){request(filtered)}
        assertEquals(1,requests.size)
    }
    @Test fun modesAndOrdering(){
        fun mode(m:String)=Book(apps=mapOf(p to Rule(m))).sources(p)
        assertEquals(stores,mode("standard"))
        assertEquals(listOf("Project","Direct asset"),mode("developer"))
        assertFalse(mode("modified").contains("Project"))
        assertTrue(mode("paused").isEmpty())
        assertTrue(mode("selected").isEmpty())
        assertTrue(mode("no-play").containsAll(stores-"Play"))
    }
    @Test fun matchFeedback(){
        val a=Offer(p,"Other Telegram","Publisher A","","",1,"")
        val alt=a.copy(label="Publisher B")
        Policies.change(p,Rule(favourite=a.choice,ignore=setOf(alt.choice)))
        assertEquals(-1,Policies.rank(a))
        assertEquals(Int.MAX_VALUE,Policies.rank(alt))
        Policies.change(p,Rule(exclusive=a.choice))
        assertEquals(listOf(a.provider),Policies.sources(p))
        assertEquals(Int.MAX_VALUE,Policies.rank(alt))
        storage["pin:$p"]=true
        assertEquals(Int.MAX_VALUE,Policies.rank(a))
    }
    @Test fun unknownSchemaFailsClosed(){
        storage["policy2"]="""{"schema":50,"apps":{},"groups":{}}"""
        Policies.load(prefs)
        assertTrue(Policies.invalid);assertTrue(Policies.sources(p).isEmpty())
        assertFalse(Policies.allowQuery("games","Play"))
    }
    @Test fun playRepositoryDoesNotTouchClientForExcludedPackages()=runBlocking {
        val client=mock(PlayClientProvider::class.java)
        val repository=PlayRepository(client,mock(Prefs::class.java))
        val app=mock(AppInstalled::class.java)
        doReturn(p).`when`(app).packageName
        Policies.save(b)
        assertTrue(repository.search(p).first().getOrThrow().isEmpty())
        assertTrue(repository.search("https://play.google.com/store/apps/details?id=$p").first().getOrThrow().isEmpty())
        assertTrue(repository.updates(listOf(app)).first().isEmpty())
        verifyNoInteractions(client)
    }
    @Test fun cachedBatchAndRequestAreRevoked(){
        val update=mock(AppUpdate::class.java)
        doReturn(p).`when`(update).packageName
        doReturn(PlaySource).`when`(update).source
        doReturn(123).`when`(update).id
        Policies.start(update)
        Policies.save(b)
        assertFalse(Policies.permits(update))
        assertThrows(IllegalStateException::class.java){Policies.recheckRequest(123)}
        assertThrows(IllegalStateException::class.java){Policies.recheck(123,p)}
    }
    @Test fun batchUsesPolicyThenInstalledProvenance(){
        fun choice(provider:Source)=mock(AppUpdate::class.java).also {
            doReturn(p).`when`(it).packageName
            doReturn(provider).`when`(it).source
            doReturn("Play").`when`(it).installedFrom
        }
        val play=choice(PlaySource)
        val github=choice(GitHubSource)
        val rows=listOf(github,play)
        assertSame(play,Policies.batchChoice(rows))
        Policies.change(p,Rule(order=listOf("GitHub")))
        assertSame(github,Policies.batchChoice(rows))
        Policies.save(b)
        assertSame(github,Policies.batchChoice(rows))
        assertNull(Policies.batchChoice(listOf(play)))
        Policies.change(p,Rule("paused"))
        assertNull(Policies.batchChoice(rows))
    }

    @Test fun pairedCardsFollowUnderlyingProviderAndNeverAutoInstall() {
        val card=mock(AppUpdate::class.java)
        val offer=Offer(p,"Telegram","Publisher","","digest",100,"")
        doReturn(offer).`when`(card).reviewOffer
        doReturn(p).`when`(card).packageName
        doReturn(Q8BSource).`when`(card).source
        Policies.protect(setOf(p))
        assertTrue(Policies.permits(card))
        assertNull(Policies.batchChoice(listOf(card)))
        Policies.change(p, Rule("developer"))
        assertFalse(Policies.permits(card))
        Policies.load(prefs)
        assertFalse(Policies.permits(card))
        assertFalse(Policies.allows(p,"Play"))
        Policies.change(p,Rule("modified"))
        assertTrue(Policies.permits(card))
        storage["enabled3"]=false
        assertFalse(Policies.permits(card))
        storage["enabled3"]=true
        storage["skips:$p"]=setOf("digest")
        assertFalse(Policies.permits(card))
    }
}

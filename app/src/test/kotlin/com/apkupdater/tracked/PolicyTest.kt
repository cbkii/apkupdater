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

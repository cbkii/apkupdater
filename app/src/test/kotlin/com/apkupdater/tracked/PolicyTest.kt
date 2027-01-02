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
    @Test fun syncOnlyAfterManagedPackageReplacement(){
        storage["following4"]=setOf(p)
        storage["protected"]=setOf(p)
        Policies.load(prefs)
        Policies.inventory(setOf(p,q))
        fun version(pkg:String,at:Long)=mock(AppInstalled::class.java).also{
            doReturn(pkg).`when`(it).packageName
            doReturn(at).`when`(it).lastUpdateTime
        }
        Policies.versions(listOf(version(p,1),version(q,1)))
        assertTrue(Policies.installedSyncNeeded())
        storage["syncedBuilds"]=setOf("$p:1")
        Policies.versions(listOf(version(p,1),version(q,2)))
        assertFalse(Policies.installedSyncNeeded())
        Policies.versions(listOf(version(p,3),version(q,2)))
        assertTrue(Policies.installedSyncNeeded())
        Policies.track(setOf(p),false)
        assertFalse(Policies.installedSyncNeeded())
    }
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
    @Test fun renamedServerKeepsIdentityAndPreferences(){
        val id=CustomServerSource.id
        storage["server"]="preserve"
        assertTrue(Policies.rename("Workshop"))
        Policies.load(prefs)
        assertEquals("Workshop",CustomServerSource.name)
        assertEquals(id,CustomServerSource.id)
        assertEquals("preserve",storage["server"])
        assertFalse(Policies.rename("Play"))
        assertTrue(Policies.rename(""))
        assertEquals("Custom Server",CustomServerSource.name)
    }
    @Test fun channelRankingIsIndependentOfFamilyAndHandle(){
        fun directory(title:String)=Channels.read("""[{"key":"tg:1","family":"RockMods","name":"$title"},{"key":"tg:2","family":"RockMods","name":"beta"}]""")
        try{
            directory("alpha")
            val b=Book(order=listOf("tg:2","RockMods","Project","tg:1"))
            assertEquals(listOf("tg:2","RockMods","Project","tg:1"),b.priority(p).take(4))
            val separate=b.editSources(setOf(p),"tg:1",false,setOf(p))
            directory("renamed")
            assertFalse("tg:1" in separate.sources(p,true))
            assertTrue("tg:2" in separate.sources(p,true))
            assertTrue("tg:1" in separate.sources(q,true))
        }finally{ Channels.read("[]") }
    }
    @Test fun warningsDoNotOverrideManualHandoff(){
        val flags=assess(true,false,true,1,true,true,true)
        assertEquals(Severity.HIGH,flags.severity)
        assertTrue(flags.handoff)
        assertTrue(flags.findings.any{it.text.contains("Different signing")})
        assertFalse(assess(true,true,false,0,false,false,true).findings.any{it.text.contains("Different signing")})
        assertTrue(assess(false,false,false,3,false,true,true).handoff)
        assertFalse(Assessment(blocking="invalid digest").handoff)
    }
    @Test fun presetsIntersectAcrossCategoriesAndUnionWithinThem(){
        val f=Facets().toggle("Tracking","Tracked").toggle("App type","Disabled").toggle("App type","System")
        val data=mapOf("Tracking" to setOf("Tracked"),"App type" to setOf("Disabled"))
        assertTrue(f.accepts(data))
        assertFalse(f.accepts(data- "Tracking"))
        assertFalse(f.toggle("App type","Disabled").accepts(data))
        val p=Preset("test",f,"query")
        assertEquals(p,PolicyCodec.gson.fromJson(PolicyCodec.gson.toJson(p),Preset::class.java))
    }
    @Test fun upgradeAndBulkBehavioursRetainSourceRules(){
        val old=PolicyCodec.read("""{"schema":2,"groups":{},"apps":{"com.test.free":{"deny":["Play"]}}}""")
        assertEquals("Update All",old.behaviourFor(q))
        val book=old.copy(groups=mapOf("team" to Group(setOf(p,q),Rule(behaviour="Monitor"))))
        val edited=book.withSettings(setOf(q)){it.copy(behaviour="Pre-download",installer="App Manager")}
        assertEquals("Monitor",edited.behaviourFor(p))
        assertEquals("Pre-download",edited.behaviourFor(q))
        assertEquals("App Manager",edited.installerFor(q))
        assertFalse("Play" in edited.sources(q))
        assertEquals(edited,PolicyCodec.read(PolicyCodec.gson.toJson(edited)))
        Policies.inventory(setOf(p,q))
        Policies.track(setOf(p,q),true)
        Policies.save(edited)
        val u=mock(AppUpdate::class.java)
        doReturn(p).`when`(u).packageName
        doReturn(GitHubSource).`when`(u).source
        assertFalse(Policies.batchEligible(u))
        assertThrows(IllegalStateException::class.java){Policies.gate(u)}
        doReturn(q).`when`(u).packageName
        assertFalse(Policies.batchEligible(u))
        doReturn("1.0").`when`(u).oldVersion
        doReturn("1.1").`when`(u).version
        assertTrue(Policies.batchEligible(u))
        Policies.change(q,Rule(behaviour="Manual"))
        assertFalse(Policies.batchEligible(u))
        Policies.gate(u)
    }

    @Test fun mixedSourceBatchRespectsOrderingAndWarnings(){
        Policies.inventory(setOf(p))
        Policies.track(setOf(p),true)
        val release=Offer(p,"Project","Example","https://example.org/","a".repeat(64),88,"",
            code=8,version="8.1",cert="f".repeat(64),verification="signature verified")
        Policies.bind(p,InstalledEdition("7.2",7,release.cert))
        fun card(src:Source,offer:Offer?=null)=mock(AppUpdate::class.java).also{
            doReturn(p).`when`(it).packageName
            doReturn(src).`when`(it).source
            doReturn(offer).`when`(it).reviewOffer
            doReturn("7.2").`when`(it).oldVersion
            doReturn("8.1").`when`(it).version
            doReturn(7L).`when`(it).oldVersionCode
            doReturn(8L).`when`(it).versionCode
        }
        val standard=card(GitHubSource)
        val server=card(CustomServerSource,release)
        Policies.save(Book(order=listOf("Project","GitHub")))
        assertSame(server,Policies.batchChoice(listOf(standard,server)))
        assertSame(standard,Policies.batchChoice(listOf(standard,card(CustomServerSource,release.copy(cert=PUBLIC_TEST)))))
        Policies.save(Book(order=listOf("GitHub","Project")))
        assertSame(standard,Policies.batchChoice(listOf(server,standard)))
        assertEquals(listOf(standard), Policies.pending(listOf(standard,server,standard)))
        Policies.save(Book(order=listOf("Project","GitHub"),behaviour="Manual"))
        assertSame(server,Policies.pending(listOf(standard,server)).single())
        assertNull(Policies.batchChoice(listOf(standard,server)))
        Policies.save(Book(order=listOf("Project","GitHub"),disabled=setOf("Project")))
        assertSame(standard,Policies.pending(listOf(server,standard)).single())
        assertSame(standard,Policies.batchChoice(listOf(server,standard)))
        Policies.save(Book(behaviour="Monitor"))
        assertTrue(Policies.pending(listOf(server,standard)).isEmpty())
        val tags=health(listOf(release,release.copy(failures=3,stage="mirror",issue="retry")),0){false}
        assertTrue(tags.containsAll(setOf("Check mirrors","Repeated failures","Alternative available")))
    }

    @Test fun eligibilityBeforeRankAndPersistentIdentity(){
        val release=Offer(p,"Mod asset","Original","https://example.org/a","1".repeat(64),77,"",
            code=11,version="591.2.0.61.56",cert="a".repeat(64),verification="signature verified")
        val edition=release.variantId
        val base=InstalledEdition("591.1.0.61.56",10,release.cert,9,edition,"Original","2".repeat(64),listOf("arm64-v8a"))
        val competitor=release.copy(label="Different edition",revision="3".repeat(64))
        val rule=Rule(preferredVariant=edition)
        Policies.bind(p,base)
        Policies.change(p,rule)
        Policies.load(prefs)
        assertEquals(base,Policies.baseline(p))
        assertEquals(rule,Policies.book.apps[p])
        val rules=Policies.book.rules(p)
        val downgrade=competitor.copy(version="583.0.0.39.55",code=999999)
        assertEquals(ResultKind.Downgrade,classify(downgrade,base,rules))
        assertEquals(ResultKind.Downgrade,classify(release.copy(code=9),base,rules))
        assertEquals(ResultKind.Rebuild,classify(release.copy(code=10),base,rules))
        assertEquals(ResultKind.Rebuild,classify(release.copy(version=base.name),base,rules))
        assertEquals(ResultKind.Alternative,classify(release.copy(cert="f".repeat(64)),base,rules))
        assertEquals(ResultKind.Alternative,classify(release.copy(facts=Facts(abi=listOf("x86"))),base,rules))
        assertEquals(ResultKind.Alternative,classify(competitor,base,listOf(Rule(preferredVariant=competitor.variantId))))
        assertTrue(upgrades(listOf(downgrade,competitor),base,rules).isEmpty())
        assertEquals(listOf(release),upgrades(listOf(competitor,release),base,rules))
        assertTrue(upgrades(listOf(release,release.copy(revision="4".repeat(64))),base,rules).isEmpty())
        assertTrue(upgrades(listOf(release),base,listOf(rule.copy(excludedVariants=setOf(edition)))).isEmpty())
        assertEquals(edition,release.copy(origin="https://example.org/b",publisher="RockMods").variantId)
        assertNotEquals(edition,competitor.variantId)
    }

    @Test fun rollingFeedRequiresLinkedInstalledBytesAndSeparatesManualOffers(){
        val base=InstalledEdition("5.2.13",5213,"a".repeat(64),sha="b".repeat(64))
        val raw=Offer(p,"RockMods","Edition","https://example.org/file","c".repeat(64),42,"",
            code=5404,version="5.4.4",cert=base.signer,verification="signature verified")
        val linked=raw.copy(predecessor=base.sha,serverVariant=raw.variantId,serverState="Upgrade")
        val mismatch=linked.copy(cert="d".repeat(64))
        val older=linked.copy(version="5.2.0")
        val pending=raw.copy(version="",code=0,issue="Browser queued")
        val installed=raw.copy(revision=base.sha)
        val all=listOf(mismatch,linked,older,pending,installed)
        val rules=emptyList<Rule>()
        assertEquals(listOf(linked),upgrades(all,base,rules))
        assertEquals(setOf(mismatch,older,pending),otherReleases(all,base,rules).map{it.first}.toSet())
        assertTrue(upgrades(listOf(raw),base,rules).isEmpty())
        assertTrue(upgrades(listOf(linked),base.copy(sha="e".repeat(64)),rules).isEmpty())
        assertTrue(upgrades(listOf(linked),base.copy(variant="f".repeat(64)),rules).isEmpty())
        assertTrue(upgrades(listOf(linked.copy(label="Other")),base,rules).isEmpty())
        assertTrue(upgrades(listOf(linked),base,listOf(Rule(excludedVariants=setOf(raw.variantId)))).isEmpty())
        assertTrue(upgrades(listOf(linked.copy(serverState="Alternative")),base,rules).isEmpty())
    }

    @Test fun competingBroadcastsDoNotReplaceAnInstalledBeta(){
        val c=Channel(key="tg:12345",advertised="beta · premium · arm64")
        val o=Offer(p,c.key,"Broadcast","https://example.org/","a".repeat(64),77,"",
            code=5459,version="6.10.0-beta",cert="b".repeat(64),verification="signature verified",channel=c)
        val base=InstalledEdition("6.8.2-beta",5458,o.cert,1,o.variantId)
        val rule=Rule(preferredVariant=o.variantId)
        val wrong=o.copy(channel=c.copy(advertised="beta · lite"))
        assertTrue(upgrades(listOf(wrong),base,listOf(rule)).isEmpty())
        assertEquals(listOf(o),upgrades(listOf(wrong,o),base,listOf(rule)))
        assertTrue(upgrades(listOf(o.copy(serverVariant="e".repeat(64))),base,listOf(rule)).isEmpty())
        assertTrue(upgrades(listOf(o.copy(channel=c.copy(advertisedVersion="5.9.0"))),base,listOf(rule)).isEmpty())
        assertNull(progression("1.0","unknown"))
        assertTrue(progression("6.8.2","6.10.0")!!>0)
        assertEquals(0,progression("v1.02.0","1.2"))
    }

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
            doReturn("1.1").`when`(it).version
            doReturn("1.0").`when`(it).oldVersion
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

    @Test fun mixedQueueUsesPriorityAndSeparatesWarnings(){
        fun card(offer:Offer?)=mock(AppUpdate::class.java).also{
            doReturn(offer).`when`(it).reviewOffer
            doReturn(p).`when`(it).packageName
            doReturn(1L).`when`(it).oldVersionCode
            doReturn("1.0").`when`(it).oldVersion
            doReturn("2.0").`when`(it).version
            doReturn(2L).`when`(it).versionCode
            doReturn(if(offer==null)GitHubSource else CustomServerSource).`when`(it).source
        }
        val offer=Offer(p,"Project","Publisher","","b".repeat(64),100,"",code=2,
            cert="a".repeat(64),verification="signature verified",version="2.0")
        Policies.bind(p,InstalledEdition("1.0",1,offer.cert))
        val store=card(null)
        val stale=card(offer.copy(issue="Stale • retry repository"))
        assertSame(stale,Policies.batchChoice(listOf(store,stale)))
        assertFalse(Policies.batchEligible(card(offer.copy(cert=PUBLIC_TEST))))
        assertFalse(Policies.batchEligible(card(offer.copy(code=1))))
        assertFalse(Policies.batchEligible(card(offer.copy(verification="signer review"))))
        assertFalse(Policies.batchEligible(card(offer.copy(issue="Different package"))))
        Policies.change(p,Rule(order=listOf("GitHub","Project")))
        assertSame(store,Policies.batchChoice(listOf(stale,store)))
        Policies.change(p,Rule(deny=setOf("GitHub","Project")))
        assertNull(Policies.batchChoice(listOf(stale,store)))
    }

    @Test fun malformedOfferCannotEnterBatch() {
        val card=mock(AppUpdate::class.java)
        val offer=Offer(p,"Telegram","Publisher","","digest",100,"")
        doReturn(offer).`when`(card).reviewOffer
        doReturn(p).`when`(card).packageName
        doReturn(CustomServerSource).`when`(card).source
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
    @Test fun discoveryStopsOnDisableIgnorePauseOrGroupDeny(){
        val app=mock(AppInstalled::class.java)
        doReturn(p).`when`(app).packageName
        Policies.inventory(setOf(p))
        Policies.versions(listOf(app))
        Policies.track(setOf(p),true)
        assertTrue(Policies.canDiscover(p))
        Policies.save(Book(disabled=setOf("GitHub")))
        assertFalse(Policies.canDiscover(p))
        Policies.save(Book(groups=mapOf("Private" to Group(setOf(p),Rule(deny=setOf("GitHub"))))))
        assertFalse(Policies.canDiscover(p))
        Policies.save(Book())
        doReturn(true).`when`(app).disabled
        assertFalse(Policies.canDiscover(p))
        doReturn(false).`when`(app).disabled
        Policies.track(setOf(p),false)
        assertFalse(Policies.canDiscover(p))
    }
}

package com.apkupdater.tracked

import org.junit.Assert.*
import org.junit.Test

class LocalScanTest {
    private val pkg="org.example.module"
    private val app=DeviceApp(pkg,10104,11,"my_module")
    private fun snapshot(vararg rows:String, inventory:List<DeviceApp> = listOf(app))=
        matchLocal(listOf("LOCAL1",*rows,"OK M","OK V","OK G","END"),inventory,100000)

    @Test fun combineWithoutReplacingCustomRules(){
        val scan=snapshot("M my_module disabled","V $pkg 1","G 10104 0","M independent enabled")
        val facts=scan.matches.getValue(pkg).signals
        assertEquals(setOf("MAGISK_OFF","VECTOR_ON","GRANTED"),facts)
        assertEquals(2,scan.modules.size)
        assertEquals(setOf("Root tools","Module companions","Xposed modules"),Book().memberships(pkg,facts).keys)
        assertFalse(SmartRule(setOf("ROOT"),exclude=setOf(pkg)).matches(pkg,facts))
        assertFalse(SmartRule(setOf("GRANTED")).matches(pkg,setOf("ROOT")))
        assertTrue(SmartRule(setOf("ROOT")).explain(pkg,facts).contains("Superuser allowed"))
        assertEquals(scan,PolicyCodec.gson.fromJson(PolicyCodec.gson.toJson(scan),LocalSnapshot::class.java))
    }

    @Test fun neverInferFromNamesSharedOrStaleUid(){
        val other=DeviceApp("com.example.fake",app.uid,22)
        assertTrue(snapshot("M module enabled","V org.example.Module 0","G 10104 0",
            inventory=listOf(app,other)).matches.isEmpty())
        assertTrue(snapshot("G 10104 98","G 110104 0","G 3493 0").matches.isEmpty())
        assertTrue(snapshot("G 10104 129").matches.getValue(pkg).at(130000).isEmpty())
        assertTrue(snapshot("G 10104 0").matches.getValue(pkg).at(130000).contains("GRANTED"))
    }

    @Test fun incompleteOutputIsNotAnEmptyScan(){
        for(lines in listOf(listOf("LOCAL1","OK M"),listOf("LOCAL1","END"),listOf("OK V","END"),
            listOf("LOCAL1","G 10104 0","OK V","END"))){
            assertTrue(runCatching{matchLocal(lines,listOf(app),100000)}.isFailure)
        }
        val partial=matchLocal(listOf("LOCAL1","V $pkg 0","OK V","END"),listOf(app),100000)
        assertEquals(setOf("VECTOR_OFF"),partial.matches.getValue(pkg).signals)
        assertEquals(setOf("V"),partial.available)
    }

    @Test fun pendingRemovalAndRevocation(){
        val current=snapshot("M my_module removing","G 10104 0")
        assertTrue("MAGISK_REMOVE" in current.matches.getValue(pkg).signals)
        assertTrue(snapshot().matches.isEmpty())
        assertFalse("MAGISK_ON" in current.matches.getValue(pkg).signals)
    }

    @Test fun restrictedGrantsAndLocalImport(){
        val lines=listOf("DEVICE1 100000","LOCAL1","R 10104 0 $pkg","OK G","END")
        val local=importLocal(lines,listOf(app),100001)
        assertTrue(local.imported)
        assertEquals(setOf("GRANT_LIMITED"),local.matches.getValue(pkg).signals)
        assertTrue(runCatching{importLocal(lines,listOf(app.copy(uid=10105)),100001)}.isFailure)
        assertTrue(runCatching{importLocal(lines,listOf(app),90_000_000)}.isFailure)
        assertTrue(runCatching{importLocal(lines,listOf(app),99000)}.isFailure)
        assertTrue(runCatching{importLocal(lines,listOf(app.copy(pkg="org.unknown")),100001)}.isFailure)
    }
}

package com.apkupdater.tracked

import org.junit.Assert.*
import org.junit.Test

class RouteTest {
    private val home="10.9.5.25"
    private val client="10.9.5.40"
    private val overlay="100.70.0.1"

    @Test fun privateDirectSubnetOnly(){
        assertTrue(ServerRoute.local(home,client,24,client))
        assertFalse(ServerRoute.local(home,client,24,"10.9.5.42"))
        assertFalse(ServerRoute.local(home,"10.9.4.40",24,""))
        assertFalse(ServerRoute.local(home,home,24,""))
        assertFalse(ServerRoute.local("10.9.5.255",client,24,""))
        for(s in listOf("localhost","::1","10.9.5.256","172.32.5.4",overlay,"127.0.0.1","10.09.5.1","example.org:22"))
            assertFalse(ServerRoute.valid(s))
    }

    @Test fun mobileUsesOverlayAndLanFallsBackOnlyBeforeExecution(){
        val calls=mutableListOf<String>()
        fun attempt(wifi:String?,fail:Boolean)=ServerRoute.connect(overlay,home,wifi){host,local->
            calls.add(host)
            if(local!=null && fail)throw java.net.SocketTimeoutException()
            host
        }
        assertEquals(overlay,attempt(null,false))
        assertEquals(home,attempt(client,false))
        assertEquals(overlay,attempt(client,true))
        assertEquals(listOf(overlay,home,home,overlay),calls)
        val e=runCatching { ServerRoute.connect(overlay,home,client){host,_->
            calls.add(host)
            throw java.util.concurrent.CancellationException()
        }}.exceptionOrNull()
        assertTrue(e is java.util.concurrent.CancellationException)
        assertEquals(home,calls.last())
    }

    @Test fun digestIsCanonical(){
        assertEquals("000f1080ff",byteArrayOf(0,15,16,-128,-1).hex())
    }
}

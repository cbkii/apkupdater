package com.apkupdater.tracked

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.LinkProperties
import java.net.Inet4Address

internal object ServerRoute {
    private fun octets(ip:String):List<Int>? {
        if(ip.length !in 7..15)return null
        val parts=ip.split('.').map{it.toIntOrNull()?:return null}
        return parts.takeIf{it.size==4 && it.all{v->v in 0..255} && it.joinToString(".")==ip}
    }

    fun valid(ip:String):Boolean {
        val p=octets(ip)?:return false
        return p[0]==10 || p[0]==172 && p[1] in 16..31 || p[0]==192 && p[1]==168
    }

    fun local(ip:String,device:String,prefix:Int,expected:String):Boolean {
        if(!valid(ip) || !valid(device) || prefix !in 8..30 || ip==device ||
            expected.isNotEmpty() && device!=expected)return false
        fun bits(s:String)=octets(s)!!.fold(0L){n,v->n*256+v}
        val mask=(1L shl (32-prefix))-1
        val host=bits(ip) and mask
        return host!=0L && host!=mask && (bits(ip) xor bits(device))<=mask
    }

    // Check only at connection time. No SSID, location, network callback or VPN bypass.
    @Suppress("DEPRECATION")
    fun wifiAddress(context:Context,host:String,expected:String):String? {
        if(!valid(host))return null
        val cm=context.getSystemService(ConnectivityManager::class.java)?:return null
        val active=cm.activeNetwork?:return null
        val caps=cm.getNetworkCapabilities(active)?:return null
        if(!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))return null
        val links=if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))cm.allNetworks.toList() else listOf(active)
        for(link in links){
            val wifi=cm.getNetworkCapabilities(link)?:continue
            if(!wifi.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || wifi.hasTransport(NetworkCapabilities.TRANSPORT_VPN))continue
            for(address in cm.getLinkProperties(link)?.linkAddresses.orEmpty()){
                if(address.address !is Inet4Address)continue
                val device=address.address.hostAddress?:continue
                if(local(host,device,address.prefixLength,expected))return device
            }
        }
        return null
    }

    // Fallback ends at authentication. Never replay exec, sync or a partial file.
    fun <T> connect(overlay:String,lan:String,wifi:String?,open:(String,String?)->T):T {
        if(wifi!=null && valid(lan)){
            try{return open(lan,wifi)}catch(e:Exception){
                if(Thread.currentThread().isInterrupted || e is InterruptedException ||
                    e is java.util.concurrent.CancellationException)throw e
                if(e !is java.io.IOException && e !is com.jcraft.jsch.JSchException)throw e
            }
        }
        return open(overlay,null)
    }
}

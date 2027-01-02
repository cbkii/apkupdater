package com.apkupdater.tracked

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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

    data class Wifi(val device:String,val prefix:Int,val gateway:String){
        val key get()=if(valid(gateway) && prefix in 8..30 && local(gateway,device,prefix,""))"$gateway/$prefix" else ""
    }

    fun matchesProfile(host:String,home:String):Boolean {
        val gateway=home.substringBefore("/")
        val prefix=home.substringAfter("/","").toIntOrNull()?:return false
        return home=="$gateway/$prefix" && local(host,gateway,prefix,"") && local(gateway,host,prefix,"")
    }

    fun reason(host:String,expected:String,home:String,wifi:Wifi?):String?=when {
        !valid(host)->"LAN is off"
        wifi==null->"No eligible Wi-Fi route"
        wifi.key.isBlank()->"Wi-Fi router unavailable"
        home.isEmpty() && expected.isEmpty()->"Choose a home Wi-Fi network"
        home.isNotBlank() && home!=wifi.key->"Different router or subnet"
        expected.isNotBlank() && expected!=wifi.device->"Phone address differs from the paired server’s rule"
        !local(host,wifi.device,wifi.prefix,expected)->"Server outside this Wi-Fi subnet"
        else->null
    }

    // Read only the active Wi-Fi path at connection time. No SSID, location or VPN bypass.
    @Suppress("DEPRECATION")
    fun wifi(context:Context):Wifi? {
        val cm=context.getSystemService(ConnectivityManager::class.java)?:return null
        val active=cm.activeNetwork?:return null
        val caps=cm.getNetworkCapabilities(active)?:return null
        if(!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))return null
        val links=if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))cm.allNetworks.toList() else listOf(active)
        return links.mapNotNull{link->
            val wifi=cm.getNetworkCapabilities(link)?:return@mapNotNull null
            if(!wifi.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                wifi.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                wifi.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return@mapNotNull null
            val props=cm.getLinkProperties(link)?:return@mapNotNull null
            val gateway=props.routes.filter{it.isDefaultRoute}.mapNotNull{(it.gateway as? Inet4Address)?.hostAddress}
                .distinct().singleOrNull()?:return@mapNotNull null
            val address=props.linkAddresses.singleOrNull{it.address is Inet4Address && local(gateway,it.address.hostAddress.orEmpty(),it.prefixLength,"")}
                ?:return@mapNotNull null
            Wifi(address.address.hostAddress.orEmpty(),address.prefixLength,gateway)
        }.singleOrNull()
    }

    fun current(context:Context)=try{wifi(context)}catch(_:SecurityException){null}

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

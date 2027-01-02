package com.apkupdater.tracked

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable internal fun HomeNetwork(store:Tracked,ready:Boolean,test:()->Unit,live:Any?){
    var network by remember(live){mutableStateOf(ServerRoute.current(store.app))}
    var address by remember {mutableStateOf(store.homeLan)}
    var use by remember {mutableStateOf(store.homeLan.isNotEmpty())}
    var identity by remember(store.router) {mutableStateOf(store.router)}
    var defaults by remember {mutableStateOf(false)}
    var result by remember {mutableStateOf("")}
    val profileValid=ServerRoute.matchesProfile(address,identity)
    val valid=ServerRoute.valid(address)
    val change=defaults || (if(use)address else "")!=store.homeLan || use && identity!=store.router
    val why=ServerRoute.reason(if(use)address else "",store.homeClient,identity,network)
    val small=MaterialTheme.typography.bodySmall
    Text("Use the local route only on matching Wi-Fi. Mobile data and other networks use Tailscale.",style=MaterialTheme.typography.bodyMedium)
    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
        Text("Prefer LAN at home",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        Switch(use,{use=it;result="";if(it && address.isBlank())address=store.defaultLan})
    }
    if(use){
        OutlinedTextField(address,{address=it.trim().take(15);defaults=false;result=""},
            label={Text("Server IPv4")},singleLine=true,isError=!valid,
            supportingText={Text(if(valid)"Use a stable private address." else "Enter a private IPv4 without a port.")},modifier=Modifier.fillMaxWidth())
        Text("Home Wi-Fi",style=MaterialTheme.typography.titleMedium)
        OutlinedTextField(identity,{identity=it.trim().take(18);result=""},label={Text("Router IPv4 / prefix")},
            placeholder={Text("192.168.1.1/24")},singleLine=true,isError=identity.isNotEmpty() && !profileValid,
            supportingText={Text(if(identity.isNotEmpty() && !profileValid)"Use the router on the same subnet as the server." else "Enter manually or use the Wi-Fi below.")},
            modifier=Modifier.fillMaxWidth())
        val wifi=network
        Text(if(wifi==null)"Current Wi-Fi unavailable" else "Now · ${wifi.gateway}/${wifi.prefix} · phone ${wifi.device}",style=small)
        if(store.homeClient.isNotEmpty())Text("The server expects this phone at ${store.homeClient}.",style=small)
        Hint("Router and subnet identify the network without location access. They can repeat elsewhere. The paired SSH key must still match.")
        OutlinedButton(onClick={
            network=ServerRoute.current(store.app)
            val now=network
            if(now==null || now.key.isEmpty())result="Connect to home Wi-Fi and try again."
            else if(!ServerRoute.local(address,now.device,now.prefix,store.homeClient))
                result="Wi-Fi does not match the server and phone addresses. Check the addresses first."
            else {identity=now.key;result=if(identity==store.router)"Already saved for this network" else "Ready to save this network"}
        }){Text("Use current Wi-Fi")}

    }
    Text(if(why==null)"Next connection · LAN first" else "Next connection · Tailscale",style=MaterialTheme.typography.titleMedium)
    if(why!=null && use)Hint(why)
    if(change && use && !profileValid)Hint("Choose a valid home router before saving.")
    if(store.lastRoute.isNotBlank())Hint("Last authenticated route · "+store.lastRoute)
    if(result.isNotBlank())Text(result,style=small)
    Button(enabled=ready && (!change || !use || valid && profileValid),onClick={
        if(change){
            if(runCatching{store.setLan(if(!use)"" else if(defaults)null else address,if(use)identity else "")}.isFailure){
                result="Unable to save this route. Check the addresses and try again."
                return@Button
            }
            result="Saved on this phone"
            defaults=false
        }
        network=ServerRoute.current(store.app)
        test()
    }){Text(if(change)"Save and test" else "Test connection")}
    TextButton(onClick={
        address=store.defaultLan
        use=address.isNotEmpty()
        identity=store.router
        defaults=use
        result=if(use)"Server address loaded. Save and test to apply." else "No suggested LAN address. Save to use Tailscale."
    }){Text("Load server default")}
    if(change)TextButton(onClick={address=store.homeLan;identity=store.router;use=address.isNotBlank();defaults=false;result=""}){Text("Discard changes")}
}

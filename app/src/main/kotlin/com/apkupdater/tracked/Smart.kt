package com.apkupdater.tracked

/** A signal describes one fact. It never changes tracking, the installed lineage or eligibility. */
enum class Signal(val reason:String,val strong:Boolean=true) {
    HOOK("Xposed entry point or module manifest"),
    MODULE("Module descriptor packaged with this APK"),
    ROOT("Root integration declared",false),
    MOD("Installed patch markers or exact mod build"),
    FORK("Matched release from a different repository owner",false),
    OPEN("Open-source catalogue and signing key"),
    INDEX("Listed in a community catalogue",false),
    GIT("Package in APKUpdater’s GitHub or GitLab index",false),
    PROJECT("Exact developer release"),
    PAID("Published purchase price"),
    IAP("Published in-app purchases"),
    SUB("Published subscription"),
    STORE("Reported store installer · origin unverified",false),
    SYSTEM("Android system or vendor package")
}

data class SmartRule(
    val signals:Set<String> = emptySet(),val order:List<String> = emptyList(),
    val off:Set<String> = emptySet(),val include:Set<String> = emptySet(),
    val exclude:Set<String> = emptySet(),val enabled:Boolean=true
) {
    fun matches(pkg:String, facts:Set<String>)=enabled && pkg !in exclude &&
        (pkg in include || signals.any { it in facts })
    fun explain(pkg:String,facts:Set<String>):String {
        if(pkg in exclude)return "Excluded by you"
        if(pkg in include)return "Included by you"
        val proof=Signal.values().filter{it.name in signals && it.name in facts}
        return (if(proof.any{it.strong})"High" else "Indicative")+" · "+proof.joinToString { it.reason }
    }
    fun validate(){
        require(signals.all { key->Signal.values().any{it.name==key} })
        require((off+order).all(Channels::valid) && order.size<=120)
        require((include+exclude).size<=5000 && (include+exclude).all(::validPackage) && include.intersect(exclude).isEmpty())
    }
}

fun initialSmart():Map<String,SmartRule>{
    val upstream=listOf("Project","Direct asset","GitHub","GitLab")
    val mods=listOf("Telegram","RockMods","Other Telegram","Mod asset")
    fun rule(order:List<String>,vararg signals:Signal)=SmartRule(signals.map{it.name}.toSet(),order)
    return linkedMapOf(
        "Custom forks" to rule(upstream,Signal.FORK),
        "Modified" to rule(mods,Signal.MOD),
        "Xposed modules" to rule(upstream,Signal.HOOK),
        "Module companions" to rule(upstream,Signal.MODULE),
        "Root tools" to rule(upstream,Signal.ROOT),
        "Paid & in-app purchases" to rule(mods,Signal.PAID,Signal.IAP,Signal.SUB),
        "Open source" to rule(listOf("F-Droid (Main)","F-Droid (Izzy)")+upstream,Signal.OPEN),
        "Community catalogue" to rule(emptyList(),Signal.INDEX),
        "Repository matches" to rule(listOf("GitHub","GitLab"),Signal.GIT),
        "Developer releases" to rule(upstream,Signal.PROJECT),
        "Store reported" to rule(emptyList(),Signal.STORE),
        "System & vendor" to rule(emptyList(),Signal.SYSTEM)
    )
}

fun Book.memberships(pkg:String, facts:Set<String> = Evidence.forApp(pkg)) =
    smart.filterValues { it.matches(pkg,facts) }

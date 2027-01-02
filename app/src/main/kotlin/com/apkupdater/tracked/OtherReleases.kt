package com.apkupdater.tracked

internal fun otherReason(o:Offer, base:InstalledEdition, kind:ResultKind):String? = when {
    kind==ResultKind.Installed || kind==ResultKind.Upgrade || o.issue=="Installed file" -> null
    kind==ResultKind.Downgrade -> if(o.code>0 && o.code<base.code)"Older Android build" else "Older version"
    kind==ResultKind.Rebuild -> "Same version or build · review changes"
    o.code<=0 && o.issue.contains("Browser queued") -> "Download pending · refresh this app"
    o.code<=0 -> o.issue.ifBlank{"Unverified listing"}.take(100)
    o.cert.isNotBlank() && base.signer.isNotBlank() && o.cert!=base.signer -> "Different signer · Android may refuse"
    o.cert==PUBLIC_TEST -> "Public signing key"
    base.variant.isNotEmpty() && o.variantId!=base.variant -> "Different edition"
    base.variant.isEmpty() && o.provider!="Project" -> "Installed edition unconfirmed"
    else -> "Check version, compatibility or matching rules"
}

internal fun otherReleases(rows:List<Offer>,base:InstalledEdition,rules:List<Rule>):List<Pair<Offer,String>> {
    val eligible=upgrades(rows,base,rules)
    return rows.mapNotNull { o->
        val result=classify(o,base,rules)
        val reason=if(result==ResultKind.Upgrade && o !in eligible)"Conflicting builds"
            else otherReason(o,base,result)
        reason?.let{o to it}
    }.sortedBy{(o,_)->when{
        o.code>base.code && progression(base.name,o.version)==1 -> 0
        o.code<=0 -> 1
        else -> 2
    }}
}

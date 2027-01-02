package com.apkupdater.tracked

/** Website descriptions are display evidence only. Never substitute them for APK facts or keys. */
data class ListingInfo(
    val edition:String="", val variant:String="", val abi:String="", val size:String="",
    val version:String="", val published:String="", val credit:String="",
    val claims:List<String> = emptyList(), val options:List<String> = emptyList()
)

internal val Offer.displayEdition:String get() = listing?.let {
    listOf(it.edition,it.variant).filter(String::isNotBlank).distinct().joinToString(" · ")
}?.takeIf(String::isNotBlank) ?: editionName

internal fun Offer.sizeText():String {
    if(bytes>0)return "%.1f MiB".format(bytes/1048576.0)
    val info=listing ?: return "Size unknown"
    return if(info.size.isNotBlank())"${info.size} listed" else "Size not listed"
}

internal val Offer.releaseDate:String get() = listing?.published ?: publication
internal val Offer.releaseDetails:String get() =
    listOf(sizeText(),listing?.abi.orEmpty(),releaseDate).filter(String::isNotBlank).joinToString(" · ")

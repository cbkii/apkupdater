package com.apkupdater.tracked

/** Website descriptions are display evidence only. Never substitute them for APK facts or keys. */
data class ListingInfo(
    val edition:String="", val variant:String="", val abi:String="", val size:String="",
    val version:String="", val published:String="", val credit:String="",
    val claims:List<String> = emptyList(), val options:List<String> = emptyList(),
    val mirror:String="", val sizeSource:String="", val downloadPage:String=""
)

internal val Offer.displayEdition:String get() = listing?.let {
    listOf(it.edition,it.variant).filter(String::isNotBlank).distinct().joinToString(" · ")
}?.takeIf(String::isNotBlank) ?: editionName

internal fun Offer.sizeText():String {
    if(bytes>0)return "%.1f MiB".format(bytes/1048576.0)
    channel?.let { c ->
        if (c.attachmentBytes>0) return "%.1f MiB attached".format(c.attachmentBytes/1048576.0)
        c.sizeLabel?.takeIf { it.matches(Regex("""\d{1,6}([.,]\d{1,3})? [KMG]i?B""")) }?.let { return "$it listed" }
        c.advertisedMB?.takeIf { it.matches(Regex("""\d{1,6}([.,]\d{1,3})?""")) }?.let { return "$it MB listed" }
    }
    val info=listing ?: return "Size unknown"
    return when {
        info.size.isBlank() -> "Size not listed"
        info.sizeSource=="DevUploads" -> "${info.size} on DevUploads"
        else -> "${info.size} listed"
    }
}

internal val Offer.releaseDate:String get() = listing?.published ?: publication
internal val Offer.advertisedAbi:String get() = listing?.abi?.takeIf(String::isNotBlank)
    ?: channel?.architectures.orEmpty().distinct().take(5).joinToString(" + ")
internal val Offer.releaseDetails:String get() =
    listOf(sizeText(),advertisedAbi,releaseDate).filter(String::isNotBlank).joinToString(" · ")

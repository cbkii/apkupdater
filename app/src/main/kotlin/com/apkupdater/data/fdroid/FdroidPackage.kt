package com.apkupdater.data.fdroid

data class FdroidPackage(
    val added:Long=0L,
    val apkName: String = "",
    val versionCode: Long = 0,
    val versionName: String = "",
    val minSdkVersion: Int = 0,
    val nativecode: List<String> = emptyList(),
    val hash: String = "",
    val signer:String? = null,
    val hashType: String = ""
)

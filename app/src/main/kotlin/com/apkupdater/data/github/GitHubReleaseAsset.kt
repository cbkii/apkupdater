package com.apkupdater.data.github

data class GitHubReleaseAsset(
    val size: Long,
    val browser_download_url: String, val updated_at:String?=null, val digest:String?=null
)

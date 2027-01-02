package com.apkupdater.tracked

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

// Android keyboards may title-case the domain. Preserve release and file case.
internal fun sourceAddress(text:String):String {
    val value=text.trim().trimEnd('/')
    val host=value.substringBefore("://").lowercase()+"://"+value.substringAfter("://").substringBefore('/').lowercase()
    return if(host in setOf("https://github.com","https://gitlab.com") && value.startsWith(host,true))
        host+value.drop(host.length) else value
}

private fun part(s: String) = URLEncoder.encode(s, "UTF-8").replace("+","%20")

/** One exact asset. A tag subscription never silently changes to another tag. */
data class Asset(val owner: String, val repo: String, val tag: String?, val file: String) {
    val api get() = "https://api.github.com/repos/$owner/$repo/releases/" +
        (tag?.let { "tags/" + part(it) } ?: "latest")
    val page get() = "https://github.com/$owner/$repo/releases/" +
        (tag?.let { "tag/" + part(it) } ?: "latest")
    fun download(actual: String) =
        "https://github.com/$owner/$repo/releases/download/${part(actual)}/${part(file)}"
    val subscription get() = tag?.let { download(it) } ?: "$page/download/${part(file)}"

    companion object {
        fun release(url:String): Asset {
            val page = sourceAddress(url).let {
                if(it.matches(Regex("https://github[.]com/[^/?#]+/[^/?#]+"))) it.removeSuffix(".git")+"/releases" else it
            }
            val pattern = Regex("https://github[.]com/([^/?#]+)/([^/?#]+)/releases(?:/(latest|tag/[^/?#]+))?")
            val match = requireNotNull(pattern.matchEntire(page))
            val (owner, repo, kind) = match.destructured
            val route = if (kind.startsWith("tag/")) "download/"+kind.substringAfter('/') else "latest/download"
            return parse("https://github.com/$owner/$repo/releases/$route/selection.apk")
        }

        fun parse(url: String): Asset {
            val u = URI(sourceAddress(url))
            require(u.scheme == "https" && u.rawAuthority == "github.com" && u.rawFragment == null)
            val path = u.rawPath.removePrefix("/").split('/').map {
                URLDecoder.decode(it.replace("+", "%2B"), "UTF-8")
            }
            require(path.size == 6 && path[2] == "releases")
            require(path.take(2).all { it.matches(Regex("[a-zA-Z0-9_.-]{1,100}")) && it !in listOf(".","..") })
            require(path[5].endsWith(".apk", true) && path[5].length in 5..240 &&
                path[5].none { it == '/' || it == '\\' || it.isISOControl() })
            val tag = when {
                path[3] == "latest" && path[4] == "download" -> null
                path[3] == "download" && path[4].length in 1..180 &&
                    path[4].split('/').all { it.isNotBlank() && it != ".." && it != "." } -> path[4]
                else -> error("Expected a release asset")
            }
            return Asset(path[0],path[1],tag,path[5])
        }
    }
}

fun compareBuild(installed: Long, candidate: Long, sameBytes: Boolean) = when {
    sameBytes -> "Installed file"
    candidate < installed -> "Older build"
    candidate == installed -> "Same code • different build"
    else -> "Newer build"
}

/** Keep modified apps with a fixed or saturated versionCode distinguishable. */
fun namedBuild(old:String?, next:String?):Int? {
    fun components(s:String?):List<Long>? {
        if(s==null || !s.matches(Regex("[vV]?[0-9]{1,12}([.][0-9]{1,12}){1,7}")))return null
        return s.trimStart('v','V').split('.').map(String::toLong)
    }
    val a=components(old) ?: return null
    val b=components(next) ?: return null
    for(i in 0 until maxOf(a.size,b.size)) {
        val order=(b.getOrNull(i) ?: 0L).compareTo(a.getOrNull(i) ?: 0L)
        if(order!=0)return order
    }
    return 0
}

fun assetRevision(digest: String, id: Long, time: String, size: Long): String {
    require(id > 0 && size in 1..629145600 && time.isNotBlank())
    if (digest.isEmpty()) return "metadata:$id/$time/$size"
    require(digest.matches(Regex("sha256:[a-f0-9]{64}")))
    return digest.removePrefix("sha256:")
}

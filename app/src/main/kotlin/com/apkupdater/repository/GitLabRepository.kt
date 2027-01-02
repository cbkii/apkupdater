package com.apkupdater.repository
import com.apkupdater.tracked.*

import android.net.Uri
import android.os.Build
import android.util.Log
import com.apkupdater.data.github.GitProvider
import com.apkupdater.data.github.matchesReleaseFilter
import com.apkupdater.data.gitlab.GitLabApp
import com.apkupdater.data.gitlab.GitLabApps
import com.apkupdater.data.gitlab.GitLabRelease
import com.apkupdater.data.ui.AppInstalled
import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.data.ui.GitLabSource
import com.apkupdater.data.ui.Link
import com.apkupdater.data.ui.getApp
import com.apkupdater.prefs.Prefs
import com.apkupdater.service.GitLabService
import com.apkupdater.util.combine
import com.apkupdater.util.compareVersionNames
import com.apkupdater.util.formatIsoDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow


class GitLabRepository(
    private val service: GitLabService,
    private val prefs: Prefs
) {

    private fun loadAllApps(): List<GitLabApp> {
        val custom = prefs.customGitRepos.get()
            .filter { it.platform == GitProvider.GITLAB }
            .map {
                GitLabApp(
                    packageName = it.installedPackageName.ifEmpty { it.packageName },
                    user = it.user,
                    repo = it.repo,
                    releaseInclude = it.releaseInclude.orEmpty(),
                    releaseExclude = it.releaseExclude.orEmpty()
                )
            }
        // Custom repos override hardcoded entries with same user/repo to prevent duplicates
        val customKeys = custom.map { "${it.user}/${it.repo}".lowercase() }.toSet()
        val filtered = GitLabApps.filter { "${it.user}/${it.repo}".lowercase() !in customKeys }
        return filtered + custom
    }

    suspend fun updates(apps: List<AppInstalled>) = flow {
        val checks = mutableListOf<Flow<List<AppUpdate>>>()
        val tally = FailureTally()
        loadAllApps().forEach { app ->
            val installedApp = apps.find { it.packageName == app.packageName }
            if (installedApp != null && !installedApp.disabled) {
                checks.add(checkApp(apps, app.user, app.repo, app.packageName, installedApp.version, null, app.releaseInclude, app.releaseExclude, tally))
            } // A project name alone is insufficient to link an installed package.
        }
        if (checks.isEmpty()) {
            emit(emptyList())
        } else {
            checks.combine { all -> emit(all.flatMap { it }) }.collect()
            tally.throwIfAllFailed(checks.size, "GitLab")
        }
    }

    private suspend fun checkApp(
        apps: List<AppInstalled>?,
        user: String,
        repo: String,
        packageName: String,
        currentVersion: String,
        extra: Regex?,
        releaseInclude: String = "",
        releaseExclude: String = "",
        tally: FailureTally? = null
    ) = flow {
        // The installed side through filterVersionTag too — see GitHubRepository.checkApp.
        if(!Policies.allows(packageName,"GitLab")){emit(emptyList());return@flow}
        val rule=Policies.book.releaseFor(packageName)
        val list=service.getReleases(user, repo)
            .filter { matchesReleaseFilter(it.name, it.tag_name, include = releaseInclude, exclude = releaseExclude) }
        val rows=list.flatMap{r->
            val links=(r.assets.sources.map{it.url}+r.assets.links.map{it.url}).filter{it.endsWith(".apk",true)}
                .ifEmpty{APK_LINK.findAll(r.description.orEmpty()).map{it.groupValues[1]}.toList()}
                .distinct().filter{extra==null || extra.matches(it)}
            links.ifEmpty{listOf("")}.map{url->
                val file=url.substringAfterLast('/')
                Triple(ReleaseMeta(extractReleaseVersion(r.tag_name,file,r.name.orEmpty()),r.name.orEmpty(),r.tag_name,
                    r.description.orEmpty().take(2048),file,abi=architectures(file).joinToString(),flavour=familyPattern(file),
                    group=r.tag_name,score=assetScore(file,Build.SUPPORTED_ABIS.toList()),published=releaseTime(r.released_at),
                    blocked=if(url.isBlank())"No matching APK" else ""),r,url)
            }
        }
        val selected=rule.pick(rows.map{it.first},currentVersion)
        if(apps!=null)Upstreams.record(packageName,"GitLab",rows.map{it.first},selected)
        if(selected!=null && Policies.allows(packageName,"GitLab")){
            val (_,release,raw)=rows.first{it.first===selected}
            val url=resolveApkUrl(raw,user,repo)
            if(url.isEmpty()){emit(emptyList());return@flow}
            val app = apps?.getApp(packageName)
            emit(listOf(
                AppUpdate(
                name = repo,
                packageName = packageName,
                version = selected.version,releaseMeta=selected.copy(selectedBy=rule),
                oldVersion = app?.version ?: "?",
                versionCode = 0L,
                oldVersionCode = app?.versionCode ?: 0L,
                source = GitLabSource,
                link = Link.Url(url),
                whatsNew = release.description.orEmpty(),
                iconUri = if (app == null) Uri.parse(release.author.avatar_url) else Uri.EMPTY,
                sourceUrl = "https://gitlab.com/$user/$repo/-/releases/${release.tag_name}",
                updateDate = formatIsoDate(release.released_at ?: "")
            )))
        } else {
            emit(emptyList())
        }
    }.catch {
        // A 404 is GitLab answering that this project is gone — an answer, not a failure to reach it.
        if ((it as? retrofit2.HttpException)?.code() != 404) tally?.record(it)
        emit(emptyList())
        Log.e("GitLabRepository", "Error fetching releases for $packageName.", it)
    }

    suspend fun search(text: String) = flow {
        // Tallied, so a GitLab that could not be reached reads as a failed source rather than as
        // "nothing found" — see GitHubRepository.search.
        val tally = FailureTally()
        val checks = mutableListOf<Flow<List<AppUpdate>>>()

        loadAllApps().forEach { app ->
            if (com.apkupdater.tracked.Policies.allows(app.packageName,"GitLab") &&
                (app.repo.contains(text, true) || app.user.contains(text, true) || app.packageName.contains(text, true))) {
                checks.add(checkApp(null, app.user, app.repo, app.packageName, "?", null, app.releaseInclude, app.releaseExclude, tally))
            }
        }

        if (checks.isEmpty()) {
            emit(Result.success(emptyList()))
        } else {
            checks.combine { all ->
                val r = all.flatMap { it }
                emit(Result.success(r))
            }.collect()
            tally.throwIfAllFailed(checks.size, "GitLab")
        }
    }.catch {
        emit(Result.failure(it))
        Log.e("GitLabRepository", "Error searching.", it)
    }

    /** One repository named in Search, known or not — see GitHubRepository.lookup. */
    suspend fun lookup(user: String, repo: String) = flow {
        val tally = FailureTally()
        val known = loadAllApps().find { it.user.equals(user, true) && it.repo.equals(repo, true) }
        checkApp(null, user, repo, known?.packageName ?: "$user/$repo", "?", null, known?.releaseInclude.orEmpty(), known?.releaseExclude.orEmpty(), tally)
            .collect { found ->
                tally.throwIfAllFailed(1, "GitLab")
                emit(Result.success(found))
            }
    }.catch {
        emit(Result.failure(it))
        Log.e("GitLabRepository", "Error looking up $user/$repo.", it)
    }

    /**
     * Finds the APK for a release, falling back to the release description.
     *
     * Not every project attaches the APK as a release asset: Aurora Store, for example, only
     * has the auto-generated source archives there and links the APKs from the description as
     * markdown with a project-relative `/uploads/<hash>/<file>.apk` path. Without this fallback
     * the update was still listed but carried an empty link, so Update did nothing and Download
     * failed with "no scheme was found for ".
     */
    private suspend fun resolveApkUrl(chosen:String,user:String,repo:String):String {
        if (chosen.startsWith("http", true)) return chosen
        if (!chosen.startsWith("/uploads/")) return ""

        // GitLab refuses anonymous requests to /<user>/<repo>/uploads/... (404) and to
        // /<user>/<repo>/-/uploads/... (403 → sign-in). Only the numeric-project form serves
        // the file, hence the extra lookup — done just for this fallback, not on every check.
        val id = runCatching { service.getProject(user, repo).id }.getOrNull()
        if (id == null || id == 0L) return ""
        return "https://gitlab.com/-/project/$id$chosen"
    }

    companion object {
        /** Markdown link target ending in .apk, e.g. `[name](/uploads/<hash>/app.apk)`. */
        private val APK_LINK = Regex("""\(([^)\s]+\.apk)\)""", RegexOption.IGNORE_CASE)
    }

}

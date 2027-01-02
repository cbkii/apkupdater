package com.apkupdater.repository

import android.net.Uri
import com.apkupdater.tracked.*
import android.os.Build
import android.util.Log
import com.apkupdater.BuildConfig
import com.apkupdater.data.github.GitHubApp
import com.apkupdater.data.github.GitHubApps
import com.apkupdater.data.snack.TextSnack
import com.apkupdater.data.github.GitHubRelease
import com.apkupdater.data.github.GitHubReleaseAsset
import com.apkupdater.data.github.GitProvider
import com.apkupdater.data.github.matchesReleaseFilter
import com.apkupdater.data.ui.AppInstalled
import com.apkupdater.data.ui.AppUpdate
import com.apkupdater.data.ui.GitHubSource
import com.apkupdater.data.ui.Link
import com.apkupdater.data.ui.getApp
import com.apkupdater.prefs.Prefs
import com.apkupdater.R
import com.apkupdater.service.GitHubService
import com.apkupdater.util.SnackBar
import com.apkupdater.util.Stringer
import com.apkupdater.util.combine
import com.apkupdater.util.compareVersionNames
import com.apkupdater.util.formatIsoDate
import retrofit2.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import java.util.Scanner
import java.util.concurrent.atomic.AtomicBoolean


class GitHubRepository(
    private val service: GitHubService,
    private val prefs: Prefs,
    private val snackBar: SnackBar,
    private val stringer: Stringer
) {

    companion object {
        /** Where this app's own releases live; the service's defaults say the same. */
        private const val SELF_USER = "DmitryN71"
        private const val SELF_REPO = "apkupdater"
    }

    // Prevents spamming the same GitHub error snackbar within a single refresh.
    // Reset at the start of every updates()/search() so a fresh refresh warns again.
    // Atomic: the per-repository checks run in parallel on IO threads, and with a plain field
    // several of them passed the test before any one of them set it — so running out of the
    // hourly limit queued a row of identical snackbars.
    private val errorWarned = AtomicBoolean(false)

    private fun loadAllApps(): List<GitHubApp> {
        // A custom repository the catalogue also knows takes the catalogue's file filter, and its
        // package while the user has linked none (build 187). Without the filter, husi — added by
        // hand — was offered its own plugins' APKs, which live in the same releases list. Where
        // the catalogue has several apps in one repository (Arcticons has four), only the entry
        // for the linked package can say which files are wanted; if none of them is linked, no
        // filter is taken.
        val custom = prefs.customGitRepos.get()
            .filter { it.platform == GitProvider.GITHUB }
            .map { repo ->
                val known = GitHubApps
                    .filter { it.user.equals(repo.user, true) && it.repo.equals(repo.repo, true) }
                    .let { same -> same.find { it.packageName == repo.installedPackageName } ?: same.singleOrNull() }
                GitHubApp(
                    packageName = repo.installedPackageName.ifEmpty { known?.packageName ?: repo.packageName },
                    user = repo.user,
                    repo = repo.repo,
                    extra = known?.extra,
                    releaseNameFilter = known?.releaseNameFilter,
                    releaseInclude = repo.releaseInclude.orEmpty(),
                    releaseExclude = repo.releaseExclude.orEmpty()
                )
            }
        // Linked custom repos override only their specific (user, repo, packageName) so a custom
        // entry for one channel of a multi-app repo (e.g. Brave Beta) does not hide other channels
        // (e.g. Brave Stable). Unlinked custom repos override the whole (user, repo).
        val unlinkedRepoKeys = custom
            .filter { it.packageName.contains("/") }
            .map { "${it.user}/${it.repo}".lowercase() }
            .toSet()
        val linkedKeys = custom
            .filter { !it.packageName.contains("/") }
            .map { "${it.user}/${it.repo}/${it.packageName}".lowercase() }
            .toSet()
        val filtered = GitHubApps.filter {
            val repoKey = "${it.user}/${it.repo}".lowercase()
            repoKey !in unlinkedRepoKeys && "$repoKey/${it.packageName.lowercase()}" !in linkedKeys
        }
        return filtered + custom
    }

    suspend fun updates(apps: List<AppInstalled>) = flow {
        errorWarned.set(false)
        val tally = FailureTally()
        val checks = mutableListOf<Flow<List<AppUpdate>>>()
        if (apps.any { it.packageName == BuildConfig.APPLICATION_ID && !it.disabled }) checks.add(selfCheck(tally))
        val allApps = loadAllApps().toMutableList()
        val known=allApps.mapTo(hashSetOf()){it.packageName}
        val discovered=mutableMapOf<String,String>()
        val mapped=prefs.customGitRepos.get().filter{it.platform==GitProvider.GITHUB}.map{it.installedPackageName}.toSet()
        Upstreams.discover(apps.filter{!it.disabled && (it.packageName !in known || !Policies.book.apps[it.packageName]?.upstream.isNullOrBlank())})
        for(app in apps){
            val pkg=app.packageName
            if(!Policies.canDiscover(pkg) || pkg in mapped)continue
            val explicit=Policies.book.apps[pkg]?.upstream.orEmpty()
            val repo=explicit.ifBlank{if(pkg in known)"" else Upstreams.confirmed(pkg)}
            if(validRepo(repo)){
                if(explicit.isBlank()){
                    val proof=Upstreams.leads(pkg).singleOrNull{it.verified && it.repo==repo}?:continue
                    discovered[pkg]=assetFamily(proof.filename).takeIf{it.isNotBlank()}?:continue
                }
                val existing=allApps.firstOrNull{it.packageName==pkg && "${it.user}/${it.repo}".equals(repo,true)}
                allApps.removeAll{it.packageName==pkg}
                allApps+=existing?:GitHubApp(pkg,repo.substringBefore('/'),repo.substringAfter('/'))
            }
        }
        allApps.forEach { app ->
            if (app.packageName != BuildConfig.APPLICATION_ID) {
                val installedApp = apps.find { it.packageName == app.packageName }
                if (installedApp != null && !installedApp.disabled &&
                    ("${app.user}/${app.repo}".lowercase() !in Policies.book.apps[app.packageName]?.declined.orEmpty())) {
                    checks.add(checkApp(
                        apps, app.user, app.repo, app.packageName, installedApp.version,
                        app.extra, app.releaseNameFilter, app.releaseInclude, app.releaseExclude, tally, discovered[app.packageName]
                    ))
                } // Unlinked repositories require an explicit package match.
            }
        }

        if (checks.isEmpty()) {
            emit(emptyList())
            return@flow
        }
        checks.combine { all ->
            emit(all.flatMap { it })
        }.collect()
        tally.throwIfAllFailed(checks.size, "GitHub")
    }.catch {
        handleGitHubError(it)
        Log.e("GitHubRepository", "Error fetching releases.", it)
        // Rethrown, not swallowed into an empty list: UpdatesRepository then counts this source as
        // failed and keeps its earlier cards. An empty answer here read as "no updates" — with
        // no network at all, a check of this one source said so on the screen.
        throw it
    }

    suspend fun search(text: String) = flow {
        errorWarned.set(false)
        // Tallied like updates(): each repository catches its own error, so without this a search
        // that hit the hourly limit on every request answered "nothing found" — reported by
        // Dmitry, searching for Happ from behind a VPN, whose address shares that limit.
        val tally = FailureTally()
        val checks = mutableListOf<Flow<List<AppUpdate>>>()
        val allApps = loadAllApps()

        allApps.forEach { app ->
            if (com.apkupdater.tracked.Policies.allows(app.packageName,"GitHub") &&
                (app.repo.contains(text, true) || app.user.contains(text, true) || app.packageName.contains(text, true))) {
                checks.add(checkApp(
                    null, app.user, app.repo, app.packageName, "?",
                    app.extra, app.releaseNameFilter, app.releaseInclude, app.releaseExclude, tally
                ))
            }
        }

        if (checks.isEmpty()) {
            emit(Result.success(emptyList()))
        } else {
            checks.combine { all ->
                val r = all.flatMap { it }
                emit(Result.success(r))
            }.collect()
            tally.throwIfAllFailed(checks.size, "GitHub")
        }
    }.catch {
        handleGitHubError(it)
        emit(Result.failure(it))
        Log.e("GitHubRepository", "Error searching.", it)
    }

    /**
     * One repository, named by the user in Search as a link or `owner/repo`, whether or not it is
     * in any list. A repository we already know keeps its package name and asset filter, so the
     * card matches the one an update check would show; an unknown one is labelled `owner/repo`,
     * the same placeholder a custom repository carries until it is linked to an installed app.
     *
     * A 404 is an answer — no such repository, or no release — and comes back empty. Anything
     * else fails the lookup, so Search can say GitHub did not answer instead of "nothing found".
     */
    suspend fun lookup(user: String, repo: String) = flow {
        errorWarned.set(false)
        val tally = FailureTally()
        val known = loadAllApps().find { it.user.equals(user, true) && it.repo.equals(repo, true) }
        checkApp(
            null, user, repo, known?.packageName ?: "$user/$repo", "?",
            known?.extra, known?.releaseNameFilter, known?.releaseInclude.orEmpty(), known?.releaseExclude.orEmpty(), tally
        )
            .collect { found ->
                tally.throwIfAllFailed(1, "GitHub")
                emit(Result.success(found))
            }
    }.catch {
        emit(Result.failure(it))
        Log.e("GitHubRepository", "Error looking up $user/$repo.", it)
    }

    private fun selfCheck(tally: FailureTally? = null) = flow {
        // The same two hazards as any other repository — see releaseCandidates — and the stakes
        // are higher here than anywhere else: a release the list happens to omit means nobody
        // hears about this app's own updates, and nobody could report that to us either. One
        // extra call per check, out of the sixty an hour an unauthenticated address gets, is
        // cheap insurance for that.
        if(!Policies.allows(BuildConfig.APPLICATION_ID,"GitHub")){emit(emptyList());return@flow}
        val listed = service.getReleases().filter { filterPreRelease(it) }
        if(!Policies.allows(BuildConfig.APPLICATION_ID,"GitHub")){emit(emptyList());return@flow}
        val latest = latestRelease(SELF_USER, SELF_REPO)
        val releases = (listed + listOfNotNull(latest))
            .distinctBy { it.tag_name }
            // assets[0] below would throw on a release published before its APK was uploaded.
            .filter { it.assets.isNotEmpty() }
        // Keyed on the build number inside the release title — "3.8.0 (154)" — which is the
        // very number the comparison below makes, rather than on the order GitHub returned.
        val newest = releases.maxByOrNull { getVersions(it.name).second }
        if (newest == null) {
            emit(emptyList())
            return@flow
        }
        val versions = getVersions(newest.name)
        val candidates=newest.assets.filter{it.browser_download_url.endsWith(".apk",true)}
        val apk=uniqueAsset(candidates,Build.SUPPORTED_ABIS.toList()){it.browser_download_url.substringAfterLast('/')}
        if(apk==null){emit(emptyList());return@flow}

        if (versions.second > BuildConfig.VERSION_CODE.toLong()) {
            emit(listOf(AppUpdate(
                name = "APKUpdater",
                packageName = BuildConfig.APPLICATION_ID,
                version = versions.first,
                oldVersion = BuildConfig.VERSION_NAME,
                versionCode = versions.second,
                oldVersionCode = BuildConfig.VERSION_CODE.toLong(),
                source = GitHubSource,
                link = Link.Url(apk.browser_download_url, apk.size),
                whatsNew = newest.body.orEmpty(),
                // This fork's own releases, not the parent project's — the link pointed at
                // rumboalla, where the tag being named does not exist.
                sourceUrl = "https://github.com/$SELF_USER/$SELF_REPO/releases/tag/${newest.tag_name}"
            )))
        } else {
            // We need to emit empty so it can be combined later
            emit(listOf())
        }
    }.catch {
        tally?.record(it)
        emit(emptyList())
        Log.e("GitHubRepository", "Error checking self-update.", it)
    }

    private fun checkApp(
        apps: List<AppInstalled>?,
        user: String,
        repo: String,
        packageName: String,
        currentVersion: String,
        extra: Regex?,
        releaseNameFilter: Regex? = null,
        releaseInclude: String = "",
        releaseExclude: String = "",
        tally: FailureTally? = null,
        family:String?=null
    ) = flow {
        val rule=Policies.book.releaseFor(packageName)
        val releases = candidates(user, repo,packageName,rule,extra,releaseNameFilter,releaseInclude,releaseExclude).map{row->
            if(family==null)row else Triple(row.first.copy(automatic=true,
                blocked=if(assetFamily(row.first.file)!=family)"Different file family" else row.first.blocked),row.second,row.third)
        }
        val winner=rule.pick(releases.map{it.first},currentVersion)
        if(apps!=null && Policies.allows(packageName,"GitHub"))Upstreams.record(packageName,"GitHub",releases.map{it.first},winner)
        val choice=releases.firstOrNull{it.first===winner}
        val newest=choice?.second
        // One line per repository, so that `Copy App Logs` answers "why does it still show the
        // old version?" outright. Without it, 154 could only be diagnosed by reading the source.
        Log.i(
            "GitHubRepository",
            "$user/$repo: ${releases.size} candidate(s), newest=${newest?.tag_name ?: "none"}, " +
                "installed=$currentVersion, preReleases=${!prefs.ignorePreRelease.get()}"
        )

        // Both sides through filterVersionTag. The installed versionName went in raw, and the
        // version library reads a string that does not start with a digit as no version at all,
        // so an app whose versionName is "v1.4.2" lost to the tag "v1.4.2" and was offered its
        // own version for ever.
        // compareVersionNames, not Version alone, since build 184: see there for 2.4.0-261013.
        if (newest != null && winner!=null && Policies.allows(packageName,"GitHub")) {
            val app = apps?.getApp(packageName)
            emit(listOf(AppUpdate(
                name = repo,
                packageName = packageName,
                version = winner.version, releaseMeta=winner.copy(selectedBy=rule),
                oldVersion = app?.version ?: "?",
                versionCode = 0L,
                oldVersionCode = app?.versionCode ?: 0L,
                source = GitHubSource,
                link = choice.third.let { Link.Url(it.browser_download_url, it.size) },
                whatsNew = newest.body.orEmpty(),
                iconUri = if (app == null) Uri.parse(newest.author.avatar_url) else Uri.EMPTY,
                sourceUrl = "https://github.com/$user/$repo/releases/tag/${newest.tag_name}",
                updateDate = formatIsoDate(newest.published_at ?: ""),
                // The one source that can say so outright. Reaching the list at all means the
                // user turned ignorePreRelease off, so the card says what they let through.
                isPreRelease = newest.prerelease
            )))
        } else {
            emit(emptyList())
        }
    }.catch {
        handleGitHubError(it)
        // A 404 is GitHub answering that this repository is gone — an answer, not a failure to
        // reach GitHub. Anything else counts towards "GitHub could not be reached at all".
        if (!(it is HttpException && it.code() == 404)) tally?.record(it)
        emit(emptyList())
        Log.e("GitHubRepository", "Error fetching releases for $packageName.", it)
    }

    private fun getVersions(name: String) = runCatching {
        val scanner = Scanner(name)
        val version = scanner.next()
        val versionCode = scanner.next().trim('(', ')').toLong()
        Pair(version, versionCode)
    }.getOrDefault(Pair(name, 0L))

    private suspend fun candidates(user:String,repo:String,pkg:String,rule:ReleaseRule,extra:Regex?,
        filter:Regex?,include:String,exclude:String):List<Triple<ReleaseMeta,GitHubRelease,GitHubReleaseAsset>>{
        fun allowed()=Policies.allows(pkg,"GitHub") && Policies.book.releaseFor(pkg)==rule &&
            ("$user/$repo".lowercase() !in Policies.book.apps[pkg]?.declined.orEmpty())
        if(!allowed())return emptyList()
        val latest=latestRelease(user,repo)
        if(!allowed())return emptyList()
        val list=if(rule.strategy=="Publisher latest")emptyList() else try{service.getReleases(user,repo)}
            catch(e:HttpException){if(latest==null || rule.history() || e.code() !in listOf(404,502,503))throw e else emptyList()}
        if(!allowed())return emptyList()
        val rows=list.map{if(latest!=null && it.tag_name==latest.tag_name)latest else it}
        return (rows+listOfNotNull(latest)).distinctBy{it.tag_name}.filterNot{it.draft}.flatMap{r->
            val tag=r.tag_name
            if(!matchesReleaseFilter(r.name.orEmpty(),tag,filter,include,exclude))return@flatMap emptyList()
            val apks=r.assets.filter{it.browser_download_url.endsWith(".apk",true) && filterExtra(it,extra)}
            apks.ifEmpty{listOf(GitHubReleaseAsset(0,""))}.map{a->
                val file=a.browser_download_url.substringAfterLast('/')
                val abi=architectures(file)
                val v=extractReleaseVersion(tag,file,r.name.orEmpty())
                val meta=ReleaseMeta(v,r.name.orEmpty().take(240),tag,r.body.orEmpty().take(2048),file,
                    edition=familyPattern(file),abi=abi.joinToString(),flavour=familyPattern(file),
                    published=releaseTime(r.published_at),updated=releaseTime(a.updated_at),latest=tag==latest?.tag_name,
                    preview=r.prerelease,group=tag,repo="$user/$repo",score=assetScore(file,Build.SUPPORTED_ABIS.toList()),
                    blocked=when{
                        file.isBlank()->"No matching APK"
                        githubPath(a.browser_download_url).let{it.isNotBlank() && !it.equals("$user/$repo",true)}->"Repository moved · review mapping"
                        v.isBlank()->"Conflicting version evidence"
                        file.contains("fdroid",true) && apks.any{!it.browser_download_url.substringAfterLast('/').contains("fdroid",true)}
                            && rule.filters.none{it.field=="Filename" && !it.exclude}->"Separate F-Droid edition"
                        else->""
                    })
                Triple(meta,r,a)
            }
        }
    }

    private suspend fun latestRelease(user: String, repo: String): GitHubRelease? = try {
        service.getLatestRelease(user, repo)
    } catch (c: CancellationException) {
        // Never swallow this one: it is how the stop-check button ends a running refresh.
        throw c
    } catch (t: Throwable) {
        if (t is HttpException && t.code() == 404) {
            Log.i("GitHubRepository", "No published release for $user/$repo.")
        } else {
            Log.w("GitHubRepository", "Latest-release lookup failed for $user/$repo.", t)
            handleGitHubError(t)
        }
        null
    }

    private fun filterPreRelease(release: GitHubRelease) = when {
        prefs.ignorePreRelease.get() && release.prerelease -> false
        else -> true
    }

    private fun filterExtra(asset: GitHubReleaseAsset, extra: Regex?) = when(extra) {
        null -> true
        else -> asset.browser_download_url.matches(extra)
    }

    private fun handleGitHubError(t: Throwable) {
        if (t !is HttpException) return
        val message = when (t.code()) {
            // Expired/revoked/invalid Personal Access Token → "Bad credentials"
            401 -> stringer.get(R.string.github_token_invalid)
            // Rate limit (authenticated or anonymous) or forbidden token scope
            403, 429 -> stringer.get(R.string.github_rate_limit)
            else -> return
        }
        if (!errorWarned.compareAndSet(false, true)) return
        snackBar.snackBar(message = TextSnack(message))
    }

}

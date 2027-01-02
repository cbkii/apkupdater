package com.apkupdater.repository

import android.content.Context
import com.apkupdater.tracked.Policies
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.apkupdater.prefs.Prefs
import com.apkupdater.transform.toAppInstalled
import com.apkupdater.util.installedFromMap

import com.apkupdater.util.pruneInstallRecords
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow


class AppsRepository(
	private val context: Context,
	private val prefs: Prefs
) {

	val releases by lazy { com.apkupdater.tracked.Tracked(context) }


	suspend fun getApps() = flow {
		val all = context.packageManager.getInstalledPackages(PackageManager.MATCH_ALL or PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.GET_META_DATA or PackageManager.GET_PERMISSIONS or getSignatureFlag())
		// Our own install records are pruned HERE, against the complete list and before any of
		// the filters below — prune against the filtered one and a system app hidden by the
		// "System" chip would lose its record on every visit to the tab.
		prefs.pruneInstallRecords(all.mapTo(HashSet()) { it.packageName })
		val installedFrom = prefs.installedFromMap()
		val identities = all.mapTo(hashSetOf()) { it.packageName }
        Policies.inventory(identities)
        val ignored = identities - Policies.following
        val apps = all.asSequence()
            .map { info ->
                val installer = runCatching { getInstallerPackageName(info.packageName) }.getOrDefault("")
                info.toAppInstalled(context, ignored, installer, installedFrom[info.packageName].orEmpty())
            }.sortedBy { it.name }.toList()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.apkupdater.tracked.Evidence.inventory(all,apps,runCatching { releases.rawCache()?.items.orEmpty() }.getOrDefault(emptyList()))
        }
        Policies.versions(apps)
        emit(Result.success(apps))
	}.catch {
		Log.e("AppsRepository", "Error getting apps.", it)
		emit(Result.failure(it))
	}

	@Suppress("DEPRECATION")
	private fun getSignatureFlag(): Int {
		return if (Build.VERSION.SDK_INT >= 28) {
			PackageManager.GET_SIGNING_CERTIFICATES
		} else {
			PackageManager.GET_SIGNATURES
		}
	}

	@Suppress("DEPRECATION")
	private fun getInstallerPackageName(packageName: String): String {
		return if (Build.VERSION.SDK_INT < 30) {
			context.packageManager.getInstallerPackageName(packageName).orEmpty()
		} else {
			context.packageManager.getInstallSourceInfo(packageName).installingPackageName.orEmpty()
		}
	}
}

package com.apkupdater.tracked

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.*

class InstallConfirmationTest {
    @get:Rule val dir = TemporaryFolder()
    private val pkg = "example.app"
    private val attempt = InstallAttempt(pkg, "launch-1")
    private val store = mock(Tracked::class.java)
    private val current = mock(PackageInfo::class.java)
    private val values = mutableMapOf<String,Any?>()
    private val key = "pending:$pkg"
    private lateinit var apk: File
    private val prefs = Proxy.newProxyInstance(javaClass.classLoader,
        arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)) { self, method, args ->
        when {
            method.name == "edit" -> self
            method.name == "contains" -> values.containsKey(args[0])
            method.name == "getAll" -> values.toMap()
            method.name.startsWith("get") -> values[args[0]] ?: args[1]
            method.name.startsWith("put") -> { values[args[0] as String] = args[1]; self }
            method.name == "remove" -> { values.remove(args[0]); self }
            method.name == "apply" -> null
            else -> error(method.name)
        }
    } as SharedPreferences

    @Before fun setup() {
        val app = mock(Context::class.java)
        doReturn(app).`when`(store).app
        doReturn(prefs).`when`(app).getSharedPreferences("tracked",0)
        doReturn(current).`when`(store).installed(pkg)
        doReturn(emptyList<String>()).`when`(store).history(pkg)
        apk = dir.newFile("base.apk").apply { writeText("expected") }
        current.applicationInfo = mock(ApplicationInfo::class.java).apply { sourceDir = apk.path }
        current.lastUpdateTime = 100
        values[key] = fileHash(apk)
        values["$key:id"] = attempt.id
        values["$key:since"] = 100L
        values["$key:started"] = System.currentTimeMillis()
    }

    @Test fun syncCanConfirmBeforeUiWithoutConsumingItsResult() {
        assertEquals(InstallState.WAITING,store.checkInstall(pkg,attempt))
        current.lastUpdateTime++
        assertEquals(listOf(pkg),store.pendingPackages())
        assertEquals(InstallState.CONFIRMED,store.checkInstall(pkg))
        assertEquals(InstallState.CONFIRMED,store.checkInstall(pkg,attempt))
        assertTrue(store.pendingPackages().isEmpty())
        verify(store,times(1)).markInstalled(pkg,fileHash(apk))
        assertTrue(values["history:$pkg"].toString().endsWith(fileHash(apk)))
    }

    @Test fun unrelatedReplacementAndTemporaryMissingFileDoNotSucceed() {
        current.lastUpdateTime++
        apk.writeText("unrelated")
        assertEquals(InstallState.WAITING,store.checkInstall(pkg,attempt))
        current.lastUpdateTime++
        apk.delete()
        assertEquals(InstallState.WAITING,store.checkInstall(pkg,attempt))
        apk.writeText("expected")
        assertEquals(InstallState.CONFIRMED,store.checkInstall(pkg,attempt))
    }

    @Test fun installedSplitsMustBelongToReviewedSet() {
        val split = dir.newFile("split.apk").apply { writeText("correct") }
        values["$key:parts"] = setOf(fileHash(apk),fileHash(split),"unused-architecture")
        current.applicationInfo!!.splitSourceDirs = arrayOf(split.path)
        current.lastUpdateTime++
        split.writeText("wrong")
        assertEquals(InstallState.WAITING,store.checkInstall(pkg,attempt))
        split.writeText("correct")
        current.lastUpdateTime++
        assertEquals(InstallState.CONFIRMED,store.checkInstall(pkg,attempt))
    }

    @Test fun failedLaunchCannotEraseOrConfirmNewAttempt() {
        values["$key:id"] = "launch-2"
        store.abandonLaunch(attempt)
        current.lastUpdateTime++
        assertEquals(InstallState.SUPERSEDED,store.checkInstall(pkg,attempt))
        assertEquals(InstallState.CONFIRMED,store.checkInstall(pkg,attempt.copy(id="launch-2")))
    }

    @Test fun expiredHandoffDoesNotClaimSubsequentInstall() {
        values["$key:started"] = 1L
        current.lastUpdateTime++
        assertEquals(InstallState.SUPERSEDED,store.checkInstall(pkg,attempt))
        assertTrue(store.pendingPackages().isEmpty())
        assertNull(values["history:$pkg"])
    }
}

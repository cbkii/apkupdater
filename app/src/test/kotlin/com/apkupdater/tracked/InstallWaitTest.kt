package com.apkupdater.tracked

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class InstallWaitTest {
    private val a = InstallAttempt("one", "first")
    private val b = InstallAttempt("two", "second")
    private var clock = 0L
    private val settled = mutableListOf<Pair<InstallAttempt,InstallState>>()
    private val checks = mutableMapOf<InstallAttempt,Int>()

    private fun run(vararg attempts: InstallAttempt, inspect: (InstallAttempt) -> InstallState) =
        runBlocking {
            awaitInstalls(attempts.toList(), { clock }, {
                checks[it] = (checks[it] ?: 0) + 1
                inspect(it)
            }, {
                assertTrue(it in 1..5_000L)
                clock += it
            }) { attempt, state -> settled.add(attempt to state) }
        }

    @Test fun returnBeforeInstallFinishesAndNoFurtherCallback() {
        assertTrue(run(a) {
            if (clock < 45_000) InstallState.WAITING else InstallState.CONFIRMED
        }.isEmpty())
        assertEquals(listOf(a to InstallState.CONFIRMED), settled)
        assertTrue(clock in 45_000..50_000)
    }

    @Test fun outOfOrderBatchResetsIdleTimerAndNeverRechecksFinishedItems() {
        val left = run(a,b,b) {
            if (clock >= (if (it==a) 170_000L else 95_000L)) InstallState.CONFIRMED
            else InstallState.WAITING
        }
        assertTrue(left.isEmpty())
        assertEquals(listOf(b,a), settled.map { it.first })
        assertTrue(checks.getValue(a) > checks.getValue(b))
    }

    @Test fun timeoutLeavesOnlyOutstandingPackagesPending() {
        val left = run(a,b) { if (it==a) InstallState.CONFIRMED else InstallState.WAITING }
        assertEquals(setOf(b),left)
        assertEquals(1,checks[a])
        assertEquals(INSTALL_IDLE_MS,clock)
        assertTrue(checks.getValue(b) < 35)
        assertEquals(listOf(a to InstallState.CONFIRMED),settled)
        assertTrue(run(b) { InstallState.CONFIRMED }.isEmpty())
    }

    @Test fun supersededAttemptCannotClaimRetry() {
        val next = a.copy(id="retry")
        assertTrue(run(a,next) {
            if (it == next) InstallState.CONFIRMED else InstallState.SUPERSEDED
        }.isEmpty())
        assertEquals(listOf(a to InstallState.SUPERSEDED, next to InstallState.CONFIRMED), settled)
        assertEquals(0L,clock)
    }

    @Test fun steadyProgressStillHasAHardLimit() {
        val jobs = (1..24).map { InstallAttempt("pkg$it", it.toString()) }
        val left = run(*jobs.toTypedArray()) {
            if (clock >= it.id.toInt()*90_000L) InstallState.CONFIRMED else InstallState.WAITING
        }
        assertEquals(INSTALL_LIMIT_MS,clock)
        assertEquals(14,left.size)
    }
}

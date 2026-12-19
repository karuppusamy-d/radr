package com.radr.app.navigation

import com.radr.app.sidecar.WatchNodeCache
import com.radr.app.sidecar.runWithIpcTimeout
import com.radr.app.sidecar.sendWithSingleRetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationWakeLockAndTransportTest {

    @Test
    fun wakeLockControllerAcquiresRenewsAndReleasesSafely() {
        var nowMs = 1_000L
        var held = false
        val acquires = mutableListOf<Long>()
        var releases = 0
        val controller = NavigationWakeLockController(
            acquireLock = { timeout ->
                held = true
                acquires.add(timeout)
            },
            releaseLock = {
                held = false
                releases += 1
            },
            isLockHeld = { held },
            monotonicClockMs = { nowMs },
            timeoutMs = 30_000L,
            renewIntervalMs = 5_000L,
        )

        controller.onSessionActive()
        assertEquals(listOf(30_000L), acquires)

        // Repeated ticks before renew interval do not re-acquire.
        nowMs = 5_999L
        controller.onSessionActive()
        assertEquals(1, acquires.size)

        // Once renew interval passes, acquire refreshes the timeout.
        nowMs = 6_000L
        controller.onSessionActive()
        assertEquals(2, acquires.size)

        // Release clears state and repeated inactive calls are no-ops.
        controller.onSessionInactive()
        assertEquals(1, releases)
        controller.onSessionInactive()
        assertEquals(1, releases)

        // Reactivating after release acquires immediately.
        nowMs = 6_100L
        controller.onSessionActive()
        assertEquals(3, acquires.size)
    }

    @Test
    fun watchNodeCacheHonorsTtlAndTargetedInvalidation() {
        var nowMs = 10_000L
        val cache = WatchNodeCache(ttlMs = 30_000L, monotonicClockMs = { nowMs })
        assertNull(cache.getIfFresh())

        cache.put("node-1")
        assertEquals("node-1", cache.getIfFresh())

        // Invalidating a different node keeps the cached entry.
        cache.invalidate("node-other")
        assertEquals("node-1", cache.getIfFresh())

        nowMs = 39_999L
        assertEquals("node-1", cache.getIfFresh())

        // TTL expiry evicts the node.
        nowMs = 40_000L
        assertNull(cache.getIfFresh())

        cache.put("node-2")
        cache.invalidate("node-2")
        assertNull(cache.getIfFresh())

        cache.put("node-3")
        cache.invalidate()
        assertNull(cache.getIfFresh())
    }

    @Test
    fun sendWithSingleRetryRetriesOnceForBothFreshAndCachedNodes() = runTest {
        var nowMs = 0L
        val cache = WatchNodeCache(ttlMs = 30_000L, monotonicClockMs = { nowMs })
        var resolveCalls = 0
        val sentTo = mutableListOf<String>()

        // Fresh resolution fails once, invalidates, re-resolves, and succeeds on the retry.
        val freshResult = sendWithSingleRetry(
            cache = cache,
            resolveNode = {
                resolveCalls += 1
                val id = if (resolveCalls == 1) "fresh-bad" else "fresh-good"
                cache.put(id)
                id
            },
            send = { nodeId ->
                sentTo.add(nodeId)
                if (nodeId == "fresh-bad") Result.failure(IllegalStateException("drop")) else Result.success(Unit)
            },
        )
        assertTrue(freshResult.isSuccess)
        assertEquals(listOf("fresh-bad", "fresh-good"), sentTo)
        assertEquals("fresh-good", cache.getIfFresh())

        // Cached node fails twice: performs exactly one retry and returns failure without looping.
        sentTo.clear()
        resolveCalls = 0
        val cachedFail = sendWithSingleRetry(
            cache = cache,
            resolveNode = {
                resolveCalls += 1
                cache.put("retry-bad")
                "retry-bad"
            },
            send = { nodeId ->
                sentTo.add(nodeId)
                Result.failure(IllegalStateException("still down"))
            },
        )
        assertTrue(cachedFail.isFailure)
        assertEquals(listOf("fresh-good", "retry-bad"), sentTo)
        assertEquals(1, resolveCalls)
        assertNull(cache.getIfFresh())
    }

    @Test
    fun runWithIpcTimeoutConvertsTimeoutsAndPropagatesCancellation() = runTest {
        val timedOut = runWithIpcTimeout(timeoutMs = 50L) {
            delay(500L)
            "late"
        }
        assertTrue(timedOut.isFailure)

        // An enclosing withTimeout must propagate before code after runWithIpcTimeout executes.
        var enclosingTimedOut = false
        var reachedAfterHelper = false
        try {
            withTimeout(50L) {
                runWithIpcTimeout(timeoutMs = 2_500L) {
                    delay(5_000L)
                    "too late"
                }
                reachedAfterHelper = true
            }
        } catch (_: TimeoutCancellationException) {
            enclosingTimedOut = true
        }
        assertTrue(enclosingTimedOut)
        assertTrue(!reachedAfterHelper)

        var propagated = false
        try {
            runWithIpcTimeout<Unit>(timeoutMs = 1_000L) {
                throw CancellationException("parent cancelled")
            }
        } catch (_: CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
    }
}

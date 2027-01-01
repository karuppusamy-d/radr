package net.techbuz.ridehud.navigation

import com.google.android.gms.location.Priority
import net.techbuz.ridehud.data.navigation.locationRequestConfig
import net.techbuz.ridehud.sidecar.InFlightSend
import net.techbuz.ridehud.sidecar.LatestNavTickDispatcher
import net.techbuz.ridehud.sidecar.WatchNodeCache
import net.techbuz.ridehud.sidecar.ridersDispatcher
import net.techbuz.ridehud.sidecar.runWithIpcTimeout
import net.techbuz.ridehud.sidecar.sendWithSingleRetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import net.techbuz.ridehud.core.protocol.RidersPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun deferredSend(gate: CompletableDeferred<Result<Unit>>): InFlightSend = object : InFlightSend {
        override suspend fun awaitCompletion(): Result<Unit> = gate.await()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun latestNavTickDispatcherCoalescesBacklogToNewestTickOnly() = runTest {
        val gate = CompletableDeferred<Result<Unit>>()
        var inFlight = 0
        var maxInFlight = 0
        val sent = mutableListOf<Int>()
        val dispatcher = LatestNavTickDispatcher<Int>(
            scope = this,
            resolveNode = { "watch-1" },
            invalidateNode = {},
            submitSend = { _, value ->
                inFlight += 1
                if (inFlight > maxInFlight) maxInFlight = inFlight
                sent.add(value)
                if (value == 1) {
                    object : InFlightSend {
                        override suspend fun awaitCompletion(): Result<Unit> = gate.await().also { inFlight -= 1 }
                    }
                } else {
                    inFlight -= 1
                    deferredSend(CompletableDeferred(Result.success(Unit)))
                }
            },
        )

        dispatcher.enqueue(1)
        runCurrent()
        assertEquals(listOf(1), sent)

        // While tick 1 is blocked on Bluetooth, newer ticks overwrite the single pending slot.
        dispatcher.enqueue(2)
        dispatcher.enqueue(3)
        dispatcher.enqueue(4)
        dispatcher.enqueue(5)
        runCurrent()
        assertEquals(listOf(1), sent)

        gate.complete(Result.success(Unit))
        runCurrent()
        assertEquals(1, maxInFlight)
        assertEquals(listOf(1, 5), sent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun timedOutGmsTaskCompletesAfterNewerTick() = runTest {
        val task1 = CompletableDeferred<Result<Unit>>()
        val task2 = CompletableDeferred<Result<Unit>>(Result.success(Unit))
        val invalidated = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        val submitted = mutableListOf<Pair<String, Int>>()
        var resolveCount = 0
        val dispatcher = LatestNavTickDispatcher<Int>(
            scope = this,
            resolveNode = {
                resolveCount += 1
                if (resolveCount == 1) "watch-old" else "watch-fresh"
            },
            invalidateNode = { invalidated.add(it) },
            submitSend = { nodeId, value ->
                submitted.add(nodeId to value)
                if (value == 1) deferredSend(task1) else deferredSend(task2)
            },
            ipcTimeoutMs = 1_500L,
            abandonTimeoutMs = 5_000L,
            onError = { errors.add(it) },
        )

        dispatcher.enqueue(1)
        runCurrent()
        assertEquals(listOf("watch-old" to 1), submitted)

        // Past ipcTimeoutMs, cache invalidates but single-flight holds until task1 actually settles.
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(listOf("watch-old"), invalidated)
        assertEquals(1, errors.size)

        dispatcher.enqueue(2)
        dispatcher.enqueue(3)
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(listOf("watch-old" to 1), submitted)

        // Once task1 settles, only the newest pending tick (3) submits to a freshly resolved node.
        task1.complete(Result.success(Unit))
        runCurrent()
        assertEquals(listOf("watch-old" to 1, "watch-fresh" to 3), submitted)

        // A permanently wedged task unblocks after abandonTimeoutMs.
        val wedged = CompletableDeferred<Result<Unit>>()
        val wedgedSubmitted = mutableListOf<Int>()
        val wedgedDispatcher = LatestNavTickDispatcher<Int>(
            scope = this,
            resolveNode = { "watch-w" },
            invalidateNode = {},
            submitSend = { _, value ->
                wedgedSubmitted.add(value)
                if (value == 10) deferredSend(wedged) else deferredSend(CompletableDeferred(Result.success(Unit)))
            },
            ipcTimeoutMs = 1_000L,
            abandonTimeoutMs = 3_000L,
        )
        wedgedDispatcher.enqueue(10)
        runCurrent()
        wedgedDispatcher.enqueue(11)
        advanceTimeBy(2_999L)
        runCurrent()
        assertEquals(listOf(10), wedgedSubmitted)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(10, 11), wedgedSubmitted)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun dispatcherDrainsPendingTerminalTickAfterSendException() = runTest {
        val gate1 = CompletableDeferred<Result<Unit>>()
        val errors = mutableListOf<Throwable>()
        val submitted = mutableListOf<Int>()
        val dispatcher = LatestNavTickDispatcher<Int>(
            scope = this,
            resolveNode = { "watch-1" },
            invalidateNode = {},
            submitSend = { _, value ->
                submitted.add(value)
                when (value) {
                    1 -> object : InFlightSend {
                        override suspend fun awaitCompletion(): Result<Unit> {
                            gate1.await()
                            throw IllegalStateException("boom")
                        }
                    }
                    3 -> error("serialize failed")
                    else -> deferredSend(CompletableDeferred(Result.success(Unit)))
                }
            },
            onError = { errors.add(it) },
        )

        dispatcher.enqueue(1)
        runCurrent()
        // Terminal tick 2 is enqueued before failing tick 1 throws, with no third enqueue to rescue it.
        dispatcher.enqueue(2)
        gate1.complete(Result.success(Unit))
        runCurrent()
        assertEquals(listOf(1, 2), submitted)
        assertEquals(1, errors.size)

        // Synchronous exception inside submitSend also logs and drains an already-pending item without crashing.
        lateinit var submitFailDispatcher: LatestNavTickDispatcher<Int>
        submitFailDispatcher = LatestNavTickDispatcher(
            scope = this,
            resolveNode = { "watch-2" },
            invalidateNode = {},
            submitSend = { _, value ->
                submitted.add(value)
                if (value == 3) {
                    submitFailDispatcher.enqueue(4)
                    error("serialize failed")
                } else {
                    deferredSend(CompletableDeferred(Result.success(Unit)))
                }
            },
            onError = { errors.add(it) },
        )
        submitFailDispatcher.enqueue(3)
        runCurrent()
        assertEquals(listOf(1, 2, 3, 4), submitted)
        assertEquals(2, errors.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun slowNodeResolutionDiscardsSupersededPoseBeforeSubmission() = runTest {
        val discoveryGate = CompletableDeferred<String?>()
        val submitted = mutableListOf<Pair<String, Int>>()
        val dispatcher = LatestNavTickDispatcher<Int>(
            scope = this,
            resolveNode = { discoveryGate.await() },
            invalidateNode = {},
            submitSend = { nodeId, value ->
                submitted.add(nodeId to value)
                deferredSend(CompletableDeferred(Result.success(Unit)))
            },
        )

        dispatcher.enqueue(10)
        runCurrent()
        assertTrue(submitted.isEmpty())

        dispatcher.enqueue(11)
        dispatcher.enqueue(12)
        dispatcher.enqueue(13)
        discoveryGate.complete("watch-1")
        runCurrent()

        assertEquals(listOf("watch-1" to 13), submitted)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun latestNavTickDispatcherInvalidatesCacheAndDropsStaleNavTick() = runTest {
        val cache = WatchNodeCache(ttlMs = 30_000L, monotonicClockMs = { 0L })
        cache.put("stale-watch")
        var sendCalls = 0
        var resolveResult: String? = "should-not-retry"
        val sentTo = mutableListOf<Pair<String, Int>>()
        val dispatcher = LatestNavTickDispatcher<Int>(
            scope = this,
            resolveNode = {
                cache.getIfFresh() ?: resolveResult?.also(cache::put)
            },
            invalidateNode = { cache.invalidate(it) },
            submitSend = { nodeId, value ->
                sendCalls += 1
                sentTo.add(nodeId to value)
                if (nodeId == "stale-watch") {
                    deferredSend(CompletableDeferred(Result.failure(IllegalStateException("bt down"))))
                } else {
                    deferredSend(CompletableDeferred(Result.success(Unit)))
                }
            },
        )

        // Failed ephemeral tick invalidates cache and performs zero retries.
        dispatcher.enqueue(1)
        runCurrent()
        assertEquals(1, sendCalls)
        assertEquals(listOf("stale-watch" to 1), sentTo)
        assertNull(cache.getIfFresh())

        // With BT off (no reachable node), submitSend is never invoked.
        resolveResult = null
        dispatcher.enqueue(2)
        runCurrent()
        assertEquals(1, sendCalls)

        // Once BT returns, next tick resolves fresh node and repopulates cache.
        resolveResult = "fresh-watch"
        dispatcher.enqueue(3)
        runCurrent()
        assertEquals(2, sendCalls)
        assertEquals(listOf("stale-watch" to 1, "fresh-watch" to 3), sentTo)
        assertEquals("fresh-watch", cache.getIfFresh())
    }

    @Test
    fun locationRequestConfigDisablesBatchingForScreenOffLiveGps() {
        val oneSecond = locationRequestConfig(1_000L)
        assertEquals(Priority.PRIORITY_HIGH_ACCURACY, oneSecond.priority)
        assertEquals(1_000L, oneSecond.intervalMs)
        assertEquals(500L, oneSecond.minUpdateIntervalMs)
        assertEquals(0L, oneSecond.maxUpdateDelayMs)
        assertFalse(oneSecond.waitForAccurateLocation)
        assertEquals(0f, oneSecond.minUpdateDistanceMeters)

        val halfSecond = locationRequestConfig(500L)
        assertEquals(Priority.PRIORITY_HIGH_ACCURACY, halfSecond.priority)
        assertEquals(500L, halfSecond.intervalMs)
        assertEquals(500L, halfSecond.minUpdateIntervalMs)
        assertEquals(0L, halfSecond.maxUpdateDelayMs)
        assertFalse(halfSecond.waitForAccurateLocation)
        assertEquals(0f, halfSecond.minUpdateDistanceMeters)
    }

    // The ticks look the watch up again every 30 seconds or after a failure, and the riders that go right behind one must not get lost.
    @Test
    fun theRidersReachTheWatchWhileItIsLookedUpAgain() = runTest {
        var nowMs = 0L
        val cache = WatchNodeCache(ttlMs = 30_000L, monotonicClockMs = { nowMs })
        val sentTo = mutableListOf<Pair<String, Long>>()
        var fails = false
        val dispatcher = ridersDispatcher(
            scope = backgroundScope,
            nodeCache = cache,
            submitSend = { node, riders ->
                sentTo += node to riders.sequenceNumber
                deferredSend(CompletableDeferred(if (fails) Result.failure(IllegalStateException("gone")) else Result.success(Unit)))
            },
            onError = {},
        )
        fun send(sequence: Long) {
            dispatcher.enqueue(RidersPayload(sessionId = "ride", sequenceNumber = sequence))
            runCurrent()
        }
        cache.put("node-1")
        nowMs = 40_000L
        assertNull(cache.getIfFresh())
        send(1)
        assertEquals(listOf("node-1" to 1L), sentTo)

        fails = true
        send(2)
        fails = false
        send(3)
        assertEquals("waits for the lookup of the tick", 2, sentTo.size)
        cache.put("node-2")
        runCurrent()
        assertEquals("node-2" to 3L, sentTo.last())

        cache.invalidate("node-1")
        send(4)
        assertEquals("an old failure says nothing about the new one", "node-2" to 4L, sentTo.last())

        cache.invalidate()
        send(5)
        advanceTimeBy(5_000L)
        cache.put("node-2")
        runCurrent()
        assertEquals("nothing old is sent once a watch is back", 4L, sentTo.last().second)
    }
}

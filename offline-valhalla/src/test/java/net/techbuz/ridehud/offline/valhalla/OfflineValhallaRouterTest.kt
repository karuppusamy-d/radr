package net.techbuz.ridehud.offline.valhalla

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OfflineValhallaRouterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val request = ValhallaRouteRequest(LatLon(13.0, 80.0), LatLon(12.9, 77.6), ValhallaCosting.MOTORCYCLE)

    private class FakeEngine(var onRoute: (String) -> String = { """{"trip":{}}""" }) : ValhallaEngine {
        val routeCalls = AtomicInteger()
        val interrupts = AtomicInteger()

        @Volatile
        var closed = false

        override fun route(requestJson: String): String {
            routeCalls.incrementAndGet()
            return onRoute(requestJson)
        }

        override fun status(requestJson: String): String = """{"version":"fake","request":$requestJson}"""

        override fun interrupt() {
            interrupts.incrementAndGet()
        }

        override fun close() {
            closed = true
        }
    }

    private fun tiles(bytes: Int = 1024): File = temp.newFile("valhalla_tiles.tar").apply { writeBytes(ByteArray(bytes) { 1 }) }

    private fun router(
        source: () -> ValhallaTileSource?,
        available: Boolean = true,
        factory: (ValhallaConfig) -> ValhallaEngine,
    ) = OfflineValhallaRouter(
        tileSource = source,
        engineFactory = factory,
        engineAvailable = { available },
        dispatcher = Dispatchers.IO,
    )

    private fun Result<*>.assertSuccess() {
        exceptionOrNull()?.let { throw AssertionError("expected success", it) }
    }

    @Test
    fun routesThroughEngineAndReusesIt() = runBlocking {
        val tar = tiles()
        val engine = FakeEngine()
        val configs = mutableListOf<ValhallaConfig>()
        val router = router({ ValhallaTileSource.extract(tar) }) { configs += it; engine }

        assertEquals("""{"trip":{}}""", router.route(request).getOrThrow())
        assertEquals("""{"trip":{}}""", router.routeJson(request.toJson()).getOrThrow())
        assertTrue(router.status("""{"verbose":true}""").getOrThrow().contains("\"verbose\":true"))
        assertEquals(1, configs.size)
        assertEquals(tar.absolutePath, configs.single().tiles.path)
        assertEquals(2, engine.routeCalls.get())
    }

    @Test
    fun sendsRequestJsonToEngine() = runBlocking {
        val seen = mutableListOf<String>()
        val router = router({ ValhallaTileSource.extract(tiles()) }) { FakeEngine { seen += it; "{}" } }
        router.route(request).assertSuccess()
        assertEquals(listOf(request.toJson()), seen)
    }

    @Test
    fun missingTilesFailWithoutLoadingEngine() = runBlocking {
        var factoryCalls = 0
        val missing = File(temp.root, "absent.tar")
        val noSource = router({ null }) { factoryCalls++; FakeEngine() }
        val absent = router({ ValhallaTileSource.extract(missing) }) { factoryCalls++; FakeEngine() }

        val first = noSource.route(request).exceptionOrNull()
        assertTrue(first is OfflineRoutingException.TilesNotInstalled)
        assertNull((first as OfflineRoutingException.TilesNotInstalled).path)

        val second = absent.route(request).exceptionOrNull()
        assertTrue(second is OfflineRoutingException.TilesNotInstalled)
        assertEquals(missing.absolutePath, (second as OfflineRoutingException.TilesNotInstalled).path)
        assertEquals(0, factoryCalls)
    }

    @Test
    fun emptyTileFileCountsAsNotInstalled() = runBlocking {
        val empty = temp.newFile("empty.tar")
        val result = router({ ValhallaTileSource.extract(empty) }) { FakeEngine() }.route(request)
        assertTrue(result.exceptionOrNull() is OfflineRoutingException.TilesNotInstalled)
    }

    @Test
    fun unavailableEngineFailsFirst() = runBlocking {
        var factoryCalls = 0
        val router = router({ null }, available = false) { factoryCalls++; FakeEngine() }
        assertTrue(router.route(request).exceptionOrNull() is OfflineRoutingException.EngineUnavailable)
        assertEquals(0, factoryCalls)
    }

    @Test
    fun factoryFailureMeansUnreadableTiles() = runBlocking {
        val tar = tiles()
        val router = router({ ValhallaTileSource.extract(tar) }) { throw ValhallaNativeException(-1, 500, "bad tar") }
        val error = router.route(request).exceptionOrNull()
        assertTrue(error is OfflineRoutingException.TilesUnreadable)
        assertEquals(tar.absolutePath, (error as OfflineRoutingException.TilesUnreadable).path)
        assertTrue(error.cause is ValhallaNativeException)

        val passThrough = router({ ValhallaTileSource.extract(tar) }) { throw OfflineRoutingException.EngineUnavailable(null) }
        assertTrue(passThrough.route(request).exceptionOrNull() is OfflineRoutingException.EngineUnavailable)
    }

    @Test
    fun failedLoadIsRetriedOnNextCall() = runBlocking {
        val tar = tiles()
        var attempts = 0
        val router = router({ ValhallaTileSource.extract(tar) }) {
            attempts++
            if (attempts == 1) throw IllegalStateException("first load fails")
            FakeEngine()
        }
        assertTrue(router.route(request).isFailure)
        assertTrue(router.route(request).isSuccess)
        assertEquals(2, attempts)
    }

    @Test
    fun reloadsWhenTileFileSizeChanges() = runBlocking {
        val tar = tiles()
        val engines = mutableListOf<FakeEngine>()
        val router = router({ ValhallaTileSource.extract(tar) }) { FakeEngine().also { engines += it } }

        router.route(request).assertSuccess()
        router.route(request).assertSuccess()
        assertEquals(1, engines.size)

        tar.appendBytes(ByteArray(16))
        router.route(request).assertSuccess()
        assertEquals(2, engines.size)
        assertTrue(engines[0].closed)
        assertFalse(engines[1].closed)
    }

    @Test
    fun reloadsWhenTileFileModifiedTimeChanges() = runBlocking {
        val tar = tiles()
        assertTrue(tar.setLastModified(1_700_000_000_000L))
        val engines = mutableListOf<FakeEngine>()
        val router = router({ ValhallaTileSource.extract(tar) }) { FakeEngine().also { engines += it } }

        router.route(request).assertSuccess()
        assertTrue(tar.setLastModified(1_700_000_600_000L))
        router.route(request).assertSuccess()
        assertEquals(2, engines.size)
        assertTrue(engines[0].closed)
    }

    @Test
    fun mapsValhallaErrorCodes() = runBlocking {
        val expectations = mapOf(
            171 to OfflineRoutingException.NoRoadNearLocation::class.java,
            170 to OfflineRoutingException.NoRoute::class.java,
            441 to OfflineRoutingException.NoRoute::class.java,
            442 to OfflineRoutingException.NoRoute::class.java,
            154 to OfflineRoutingException.TooFar::class.java,
            166 to OfflineRoutingException.TooFar::class.java,
            100 to OfflineRoutingException.InvalidRequest::class.java,
            130 to OfflineRoutingException.InvalidRequest::class.java,
            169 to OfflineRoutingException.InvalidRequest::class.java,
            443 to OfflineRoutingException.EngineFailure::class.java,
            ValhallaNativeException.CODE_NATIVE_FAILURE to OfflineRoutingException.EngineFailure::class.java,
            ValhallaNativeException.CODE_CLOSED to OfflineRoutingException.EngineFailure::class.java,
        )
        val tar = tiles()
        for ((code, type) in expectations) {
            val router = router({ ValhallaTileSource.extract(tar) }) {
                FakeEngine { throw ValhallaNativeException(code, 400, "valhalla $code") }
            }
            val error = router.route(request).exceptionOrNull()
            assertTrue("code $code gave $error", type.isInstance(error))
            assertEquals(code, (error as OfflineRoutingException).valhallaCode)
            assertEquals("valhalla $code", error.message)
        }
    }

    @Test
    fun unexpectedRuntimeAndLinkageErrorsAreWrapped() = runBlocking {
        val tar = tiles()
        val crashing = router({ ValhallaTileSource.extract(tar) }) { FakeEngine { throw IllegalStateException("boom") } }
        val failure = crashing.route(request).exceptionOrNull()
        assertTrue(failure is OfflineRoutingException.EngineFailure)
        assertNull((failure as OfflineRoutingException).valhallaCode)

        val unlinked = router({ ValhallaTileSource.extract(tar) }) { FakeEngine { throw UnsatisfiedLinkError("no symbol") } }
        assertTrue(unlinked.route(request).exceptionOrNull() is OfflineRoutingException.EngineUnavailable)
    }

    @Test
    fun cancellationInterruptsNativeSearch() = runBlocking {
        val started = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val engine = object : ValhallaEngine {
            val interrupts = AtomicInteger()

            override fun route(requestJson: String): String {
                started.countDown()
                check(interrupted.await(10, TimeUnit.SECONDS)) { "never interrupted" }
                throw ValhallaNativeException(ValhallaNativeException.CODE_INTERRUPTED, 499, "interrupted")
            }

            override fun status(requestJson: String): String = "{}"

            override fun interrupt() {
                interrupts.incrementAndGet()
                interrupted.countDown()
            }

            override fun close() = Unit
        }
        val router = router({ ValhallaTileSource.extract(tiles()) }) { engine }

        val call = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { router.route(request) }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        call.cancel()
        try {
            withTimeout(10_000) { call.await() }
            fail("cancelled route returned a result")
        } catch (e: CancellationException) {
            assertTrue(call.isCancelled)
        }
        assertEquals(1, engine.interrupts.get())
    }

    @Test
    fun interruptOfAFinishedCallNeverReachesTheNextOne() = runBlocking {
        val firstRunning = CountDownLatch(1)
        val interrupting = CountDownLatch(1)
        val secondRunning = CountDownLatch(1)
        val hitSecond = CompletableDeferred<Boolean>()
        val engine = object : ValhallaEngine {
            override fun route(requestJson: String): String {
                if (firstRunning.count == 0L) {
                    secondRunning.countDown()
                } else {
                    firstRunning.countDown()
                    check(interrupting.await(10, TimeUnit.SECONDS)) { "never interrupted" }
                }
                return "{}"
            }

            override fun status(requestJson: String): String = "{}"

            // Slow on purpose: the first call ends while its interrupt is still on the way.
            override fun interrupt() {
                interrupting.countDown()
                hitSecond.complete(secondRunning.await(300, TimeUnit.MILLISECONDS))
            }

            override fun close() = Unit
        }
        val tar = tiles()
        val router = router({ ValhallaTileSource.extract(tar) }) { engine }
        val first = launch(Dispatchers.Default) { router.route(request) }
        assertTrue(firstRunning.await(10, TimeUnit.SECONDS))
        val second = async(Dispatchers.Default) { router.route(request) }
        launch(Dispatchers.Default) { first.cancel() }
        withTimeout(10_000) {
            assertFalse(hitSecond.await())
            second.await().assertSuccess()
        }
    }

    @Test
    fun nativeInterruptSurfacesAsCancellation() = runBlocking {
        val router = router({ ValhallaTileSource.extract(tiles()) }) {
            FakeEngine { throw ValhallaNativeException(ValhallaNativeException.CODE_INTERRUPTED, 499, "interrupted") }
        }
        try {
            router.route(request)
            fail("interrupted route returned a result")
        } catch (e: CancellationException) {
            assertEquals("interrupted", e.message)
        }
    }

    @Test
    fun isReadyChecksLibraryAndTilesWithoutLoading() {
        val tar = tiles()
        var factoryCalls = 0
        val factory: (ValhallaConfig) -> ValhallaEngine = { factoryCalls++; FakeEngine() }
        assertTrue(router({ ValhallaTileSource.extract(tar) }, factory = factory).isReady())
        assertFalse(router({ ValhallaTileSource.extract(tar) }, available = false, factory = factory).isReady())
        assertFalse(router({ null }, factory = factory).isReady())
        assertFalse(router({ ValhallaTileSource.extract(File(temp.root, "missing.tar")) }, factory = factory).isReady())
        assertTrue(router({ ValhallaTileSource.directory(temp.root) }, factory = factory).isReady())
        assertEquals(0, factoryCalls)
    }

    @Test
    fun closeReleasesEngineAndNextCallReopens() = runBlocking {
        val tar = tiles()
        val engines = mutableListOf<FakeEngine>()
        val router = router({ ValhallaTileSource.extract(tar) }) { FakeEngine().also { engines += it } }

        router.close()
        router.route(request).assertSuccess()
        router.close()
        assertTrue(engines.single().closed)
        router.close()

        router.route(request).assertSuccess()
        assertEquals(2, engines.size)
        assertFalse(engines[1].closed)
        assertSame(engines[1], engines.last())
    }

    @Test
    fun cancellationOnSingleThreadedDispatcherInterruptsBlockedEngine() = runBlocking {
        val started = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val engine = object : ValhallaEngine {
            val interrupts = AtomicInteger()

            override fun route(requestJson: String): String {
                started.countDown()
                check(interrupted.await(10, TimeUnit.SECONDS)) { "never interrupted" }
                throw ValhallaNativeException(ValhallaNativeException.CODE_INTERRUPTED, 499, "interrupted")
            }

            override fun status(requestJson: String): String = "{}"

            override fun interrupt() {
                interrupts.incrementAndGet()
                interrupted.countDown()
            }

            override fun close() = Unit
        }
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { single ->
            val router = OfflineValhallaRouter(
                tileSource = { ValhallaTileSource.extract(tiles()) },
                engineFactory = { engine },
                engineAvailable = { true },
                dispatcher = single,
            )
            val call = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { router.route(request) }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            call.cancel()
            try {
                withTimeout(10_000) { call.await() }
                fail("cancelled route returned a result")
            } catch (e: CancellationException) {
                assertTrue(call.isCancelled)
            }
            assertEquals(1, engine.interrupts.get())
        }
    }

    @Test
    fun closeDuringOpenClosesFreshEngineWithoutPublishing() = runBlocking {
        val opening = CountDownLatch(1)
        val allowOpen = CountDownLatch(1)
        val created = mutableListOf<FakeEngine>()
        val router = router({ ValhallaTileSource.extract(tiles()) }) {
            opening.countDown()
            check(allowOpen.await(10, TimeUnit.SECONDS)) { "open never released" }
            FakeEngine().also { created += it }
        }

        val call = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { router.route(request) }
        assertTrue(opening.await(10, TimeUnit.SECONDS))
        router.close()
        allowOpen.countDown()

        try {
            withTimeout(10_000) { call.await() }
            fail("route returned after close during open")
        } catch (_: CancellationException) {
        }
        assertEquals(1, created.size)
        assertTrue(created.single().closed)
    }
}

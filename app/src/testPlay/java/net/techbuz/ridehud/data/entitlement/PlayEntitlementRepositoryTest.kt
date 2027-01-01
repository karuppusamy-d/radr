package net.techbuz.ridehud.data.entitlement

import android.app.Activity
import com.android.billingclient.api.BillingResult
import net.techbuz.ridehud.data.entitlement.RideHudTier.FREE
import net.techbuz.ridehud.data.entitlement.RideHudTier.PRO_LIFETIME
import net.techbuz.ridehud.data.entitlement.RideHudTier.PRO_SUBSCRIPTION
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PlayEntitlementRepositoryTest {
    private val alice = "firebase:project:RiderA"
    private val bob = alice.lowercase()
    private val owner = "b692542bba8480e0114ab80f837c408b0d6b3e3e6a386c757245a895e290591a"
    private val subject = MutableStateFlow<String?>(alice)
    private val sub = Receipt("annual", PRO_SUBSCRIPTION, "test-sub", false)
    private val life = Receipt("offline", PRO_LIFETIME, "test-life", false)
    private val offer = StoreOffer("annual", PRO_SUBSCRIPTION, "store quote", "P1Y", "yearly")
    private var receipts = listOf<Receipt>()
    private var storeOffline = false
    private var queries = 0
    private var beforeOwned: suspend () -> Unit = {}
    private val tokens = mutableListOf<String?>()
    private val store = object : PlayStore {
        override var onUpdate: (PurchaseStatus) -> Unit = {}
        override suspend fun offers() = listOf(offer)
        override suspend fun owned(): List<Receipt> {
            queries++
            beforeOwned()
            if (storeOffline) throw IOException()
            return receipts
        }

        override suspend fun checkout(activity: Activity, offer: StoreOffer, owner: String, isCurrent: () -> Boolean) =
            error("No Android checkout in unit tests")
    }
    private var verify: suspend (String, String?) -> Decision = { rider, token ->
        when {
            rider != alice -> Decision(sha256Hex(rider), FREE)
            token == life.token -> Decision(owner, PRO_LIFETIME)
            token == sub.token -> Decision(owner, PRO_SUBSCRIPTION, 10)
            else -> Decision(sha256Hex(rider), FREE)
        }
    }
    private var planRequests = 0
    private var serverPlan: suspend (String) -> Decision = { Decision(sha256Hex(it), FREE) }
    private val given: suspend (String) -> Decision = { Decision(sha256Hex(it), PRO_SUBSCRIPTION, 100_000) }
    private val savedLifetime = SavedGrant(Decision(owner, PRO_LIFETIME), sha256Hex(life.token))
    private val savedSubscription = SavedGrant(Decision(owner, PRO_SUBSCRIPTION, 10), sha256Hex(sub.token))
    private val saved = mutableMapOf<String, List<SavedGrant>>()
    private val cache = object : OfflineGrants {
        override suspend fun read(owner: String) = saved[owner].orEmpty()
        override suspend fun write(owner: String, grants: List<SavedGrant>) {
            saved[owner] = grants
        }
    }

    private fun TestScope.repository() = PlayEntitlementRepository(
        subject, backgroundScope, store, object : BillingBackend {
            override suspend fun verify(subject: String, productId: String, tier: RideHudTier, token: String?): Decision {
                tokens += token
                return verify(subject, token)
            }

            override suspend fun plan(subject: String): Decision {
                planRequests++
                return serverPlan(subject)
            }
        }, cache,
        now = { testScheduler.currentTime / 1000 },
    )

    @Test
    fun pendingThenPurchasedVerifiesBeforeUnlockAndRefreshesToken() = runTest {
        val repo = repository()
        runCurrent()
        assertEquals(listOf(offer), repo.offers().getOrThrow())
        repo.checkout(offer) { account, current ->
            assertTrue(current())
            assertEquals(owner, account)
        }.getOrThrow()
        assertEquals(PurchaseStatus.LAUNCHED, repo.status.value)
        assertEquals(FREE, repo.state.value.tier)
        receipts = listOf(Receipt("annual", PRO_SUBSCRIPTION, "pending", true))
        store.onUpdate(PurchaseStatus.PENDING)
        runCurrent()
        assertEquals(PurchaseStatus.PENDING, repo.status.value)
        assertEquals(listOf<String?>(null), tokens)
        assertEquals(FREE, repo.state.value.tier)
        receipts = listOf(sub)
        store.onUpdate(PurchaseStatus.IDLE)
        runCurrent()
        assertEquals(PurchaseStatus.VERIFIED, repo.status.value)
        assertTrue(repo.state.first().hasAccess(ProFeature.ONLINE_STADIA_ROUTING))
        assertEquals(sub.headers(), repo.purchaseHeaders(alice))
        receipts = listOf(Receipt("annual", PRO_SUBSCRIPTION, "renewed", false))
        verify = { _, _ -> Decision(owner, PRO_SUBSCRIPTION, 20) }
        assertEquals(PRO_SUBSCRIPTION, repo.refresh().getOrThrow().tier)
        assertEquals("renewed", repo.purchaseHeaders(alice).playPurchaseToken)
    }

    @Test
    fun updateRetriesTransientVerificationAndStopsAfterSignOut() = runTest {
        val repo = repository()
        runCurrent()
        receipts = listOf(life)
        val normal = verify
        verify = { _, _ -> throw IOException() }
        store.onUpdate(PurchaseStatus.IDLE)
        runCurrent()
        assertEquals(PurchaseStatus.PENDING, repo.status.value)
        assertFalse(repo.state.value.isPro)
        verify = normal
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(PurchaseStatus.VERIFIED, repo.status.value)
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        verify = { _, _ -> throw IOException() }
        store.onUpdate(PurchaseStatus.IDLE)
        runCurrent()
        subject.value = null
        val previous = queries
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(previous, queries)
        assertFalse(repo.state.value.isPro)
    }

    @Test
    fun duplicatePlayCallbackOnlyDeliversFirstResult() = runTest {
        val ok = BillingResult.newBuilder().setResponseCode(0).build()
        val result = awaitPlay<String> { done ->
            done(ok, "first")
            done(ok, "second")
        }
        assertEquals("first", result)
    }

    @Test
    fun successfulUpdateRetriesEmptyInventoryOnceForCurrentRider() = runTest {
        val repo = repository()
        runCurrent()
        store.onUpdate(PurchaseStatus.IDLE)
        runCurrent()
        assertFalse(repo.state.value.isPro)
        receipts = listOf(life)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        assertEquals(PurchaseStatus.VERIFIED, repo.status.value)
        val afterRetry = queries
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(afterRetry, queries)
    }

    @Test
    fun aPaidPurchaseStaysPendingUntilTheSecondLookAndFailsOnlyThen() = runTest {
        val repo = repository()
        runCurrent()
        store.onUpdate(PurchaseStatus.IDLE)
        runCurrent()
        assertEquals(PurchaseStatus.PENDING, repo.status.value)
        // The app comes back to the front right after paying, while Play still lists nothing.
        repo.onReturn()
        assertEquals(PurchaseStatus.PENDING, repo.status.value)
        storeOffline = true
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(PurchaseStatus.UNVERIFIED, repo.status.value)
        repo.onReturn()
        assertEquals(PurchaseStatus.UNVERIFIED, repo.status.value)
        storeOffline = false
        receipts = listOf(life)
        repo.onReturn()
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        assertEquals(PurchaseStatus.VERIFIED, repo.status.value)
    }

    @Test
    fun aPaidPurchaseThatPlayNeverListsIsNotForgotten() = runTest {
        val repo = repository()
        runCurrent()
        val seen = mutableListOf<PurchaseStatus>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.status.collect { seen += it } }
        store.onUpdate(PurchaseStatus.IDLE)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(listOf(PurchaseStatus.IDLE, PurchaseStatus.PENDING, PurchaseStatus.UNVERIFIED), seen)
        repo.onReturn()
        assertEquals(PurchaseStatus.UNVERIFIED, repo.status.value)
        repo.restore().getOrThrow()
        assertEquals(PurchaseStatus.IDLE, repo.status.value)
    }

    @Test
    fun aSlowReturnFromAnOldCheckoutLeavesANewerOneOpen() = runTest {
        val repo = repository()
        runCurrent()
        repo.checkout(offer) { _, _ -> }.getOrThrow()
        val list = CompletableDeferred<Unit>()
        beforeOwned = { list.await() }
        backgroundScope.launch { repo.onReturn() }
        runCurrent()
        store.onUpdate(PurchaseStatus.CANCELED)
        backgroundScope.launch { repo.checkout(offer) { _, _ -> }.getOrThrow() }
        runCurrent()
        list.complete(Unit)
        runCurrent()
        assertEquals(PurchaseStatus.LAUNCHED, repo.status.value)
    }

    @Test
    fun aPurchaseThatPlayCalledFailedIsStillFound() = runTest {
        receipts = listOf(life)
        val repo = repository()
        runCurrent()
        store.onUpdate(PurchaseStatus.FAILED)
        repo.onReturn()
        assertEquals(PurchaseStatus.FAILED, repo.status.value)
        receipts = listOf(life, sub)
        repo.onReturn()
        assertEquals(PRO_SUBSCRIPTION, repo.state.value.tier)
        assertEquals(PurchaseStatus.VERIFIED, repo.status.value)
    }

    @Test
    fun returningBeforePlayReportsThePurchaseNeverFreesTheButtonsInBetween() = runTest {
        val repo = repository()
        runCurrent()
        repo.checkout(offer) { _, _ -> }.getOrThrow()
        receipts = listOf(sub)
        val answer = CompletableDeferred<Decision>()
        verify = { _, _ -> answer.await() }
        backgroundScope.launch { repo.onReturn() }
        runCurrent()
        assertEquals(PurchaseStatus.LAUNCHED, repo.status.value)
        store.onUpdate(PurchaseStatus.IDLE)
        runCurrent()
        assertEquals(PurchaseStatus.PENDING, repo.status.value)
        assertTrue(repo.checkout(offer) { _, _ -> error("A second checkout opened") }.isFailure)
        answer.complete(Decision(owner, PRO_SUBSCRIPTION, 10))
        runCurrent()
        assertEquals(PurchaseStatus.VERIFIED, repo.status.value)
    }

    @Test
    fun aRefreshThatStillSeesNothingLeavesAReportedPurchasePending() = runTest {
        val repo = repository()
        runCurrent()
        repo.checkout(offer) { _, _ -> }.getOrThrow()
        val list = CompletableDeferred<Unit>()
        beforeOwned = { list.await() }
        backgroundScope.launch { repo.onReturn() }
        runCurrent()
        store.onUpdate(PurchaseStatus.IDLE)
        val seen = mutableListOf<PurchaseStatus>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.status.collect { seen += it } }
        beforeOwned = { receipts = listOf(life) }
        list.complete(Unit)
        runCurrent()
        assertEquals(listOf(PurchaseStatus.PENDING, PurchaseStatus.VERIFIED), seen)
    }

    @Test
    fun aSubscriptionThatEndsIsNotCalledUnverified() = runTest {
        receipts = listOf(sub)
        val repo = repository()
        runCurrent()
        assertEquals(PRO_SUBSCRIPTION, repo.restore().getOrThrow().tier)
        // Play still lists it at the second it ends, and the server already says Free.
        verify = { _, _ -> Decision(owner, FREE) }
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(FREE, repo.state.value.tier)
        assertEquals(PurchaseStatus.IDLE, repo.status.value)
    }

    @Test
    fun aFailedRestoreDoesNotDoubtAPurchaseThatIsVerified() = runTest {
        receipts = listOf(life)
        val repo = repository()
        runCurrent()
        repo.restore().getOrThrow()
        verify = { _, _ -> throw IOException() }
        assertTrue(repo.restore().isFailure)
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        assertEquals(PurchaseStatus.VERIFIED, repo.status.value)
    }

    @Test
    fun anUnansweredCheckoutDoesNotForgetAPaidPurchase() = runTest {
        val repo = repository()
        runCurrent()
        store.onUpdate(PurchaseStatus.IDLE)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(PurchaseStatus.UNVERIFIED, repo.status.value)
        repo.checkout(offer) { _, _ -> }.getOrThrow()
        repo.onReturn()
        assertEquals(PurchaseStatus.UNVERIFIED, repo.status.value)
    }

    @Test
    fun aNewPurchaseTheServerCannotCheckOnReturnIsUnverified() = runTest {
        val repo = repository()
        runCurrent()
        repo.checkout(offer) { _, _ -> }.getOrThrow()
        receipts = listOf(sub)
        verify = { _, _ -> throw IOException() }
        repo.onReturn()
        assertEquals(PurchaseStatus.UNVERIFIED, repo.status.value)
    }

    @Test
    fun onlyAPurchaseThatExistsCanBeUnverified() = runTest {
        val repo = repository()
        runCurrent()
        assertTrue(repo.checkout(offer) { _, _ -> throw IOException() }.isFailure)
        assertEquals(PurchaseStatus.IDLE, repo.status.value)
        storeOffline = true
        assertTrue(repo.restore().isFailure)
        assertEquals(PurchaseStatus.IDLE, repo.status.value)
        storeOffline = false
        receipts = listOf(life)
        verify = { _, _ -> throw IOException() }
        assertTrue(repo.restore().isFailure)
        assertEquals(PurchaseStatus.UNVERIFIED, repo.status.value)
        assertTrue(repo.checkout(offer) { _, _ -> }.isFailure)
        assertEquals(PurchaseStatus.UNVERIFIED, repo.status.value)
    }

    @Test
    fun returningFromACheckoutPlayNeverAnsweredAllowsAnother() = runTest {
        val repo = repository()
        runCurrent()
        repo.checkout(offer) { _, _ -> }.getOrThrow()
        assertTrue(repo.checkout(offer) { _, _ -> }.isFailure)
        storeOffline = true
        repo.onReturn()
        assertEquals(PurchaseStatus.IDLE, repo.status.value)
        repo.checkout(offer) { _, _ -> }.getOrThrow()
        store.onUpdate(PurchaseStatus.CANCELED)
        repo.onReturn()
        assertEquals(PurchaseStatus.CANCELED, repo.status.value)
    }

    @Test
    fun matchingReceiptCanUseSavedDecisionWithoutPersistingToken() = runTest {
        receipts = listOf(life)
        val repo = repository()
        runCurrent()
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        assertEquals(listOf(savedLifetime), saved[owner])
        val disk = FileGrants(files.root)
        disk.write(owner, saved.getValue(owner))
        assertFalse(files.root.listFiles()!!.single().readText().contains(life.token))
        saved[owner] = disk.read(owner)
        verify = { _, _ -> throw IOException() }
        val restarted = repository()
        runCurrent()
        assertEquals(PRO_LIFETIME, restarted.state.value.tier)
        assertNull(restarted.purchaseHeaders(alice).playPurchaseToken)
    }

    @Test
    fun restartDoesNotReplayRevokedGrantOnSameTierOutage() = runTest {
        val other = Receipt("offline", PRO_LIFETIME, "other-token", false)
        receipts = listOf(life)
        val first = repository()
        runCurrent()
        assertEquals(PRO_LIFETIME, first.state.value.tier)
        receipts = listOf(life, other)
        verify = { _, token -> if (token == other.token) throw IOException() else Decision(owner, FREE) }
        val restarted = repository()
        runCurrent()
        assertEquals(FREE, restarted.state.value.tier)
        assertTrue(saved[owner].orEmpty().isEmpty())
    }

    @Test
    fun offlineExpiryFallsBackToLifetimeAndRefundRevokesIt() = runTest {
        receipts = listOf(life, sub)
        val repo = repository()
        runCurrent()
        assertEquals(PRO_SUBSCRIPTION, repo.state.value.tier)
        storeOffline = true
        assertTrue(repo.refresh().isFailure)
        advanceTimeBy(10000)
        runCurrent()
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        assertTrue(repo.state.value.hasAccess(ProFeature.THEME_STUDIO))
        assertFalse(repo.state.value.hasAccess(ProFeature.ONLINE_STADIA_ROUTING))
        assertFalse(repo.state.value.hasAccess(ProFeature.CLOUD_SYNC))
        assertEquals(life.headers(), repo.purchaseHeaders(alice))
        storeOffline = false
        verify = { _, _ -> Decision(owner, FREE) }
        assertEquals(FREE, repo.restore().getOrThrow().tier)
        assertEquals(BackendProxyAuthHeaders(), repo.purchaseHeaders(alice))
        assertTrue(saved[owner].orEmpty().isEmpty())
    }

    @Test
    fun expiredOrMissingSubscriptionsNeverUnlock() = runTest {
        receipts = listOf(sub)
        verify = { _, _ -> Decision(owner, PRO_SUBSCRIPTION, 0) }
        val repo = repository()
        runCurrent()
        assertFalse(repo.state.value.isPro)
        verify = { _, _ -> Decision(owner, PRO_SUBSCRIPTION, 10) }
        assertTrue(repo.restore().getOrThrow().isPro)
        receipts = emptyList()
        assertFalse(repo.refresh().getOrThrow().isPro)
        assertNull(repo.purchaseHeaders(alice).playPurchaseToken)
    }

    @Test
    fun guestCannotLaunchOrQueryPlay() = runTest {
        subject.value = null
        val repo = repository()
        runCurrent()
        assertTrue(repo.checkout(offer) { _, _ -> error("Unexpected launch") }.isFailure)
        assertTrue(repo.restore().isFailure)
        assertEquals(FREE, repo.refresh().getOrThrow().tier)
        assertEquals(0, queries)
        assertTrue(tokens.isEmpty())
    }

    @Test
    fun staleHeadersAndStateAreBlockedBeforeCollectorRuns() = runTest {
        receipts = listOf(life)
        val repo = repository()
        runCurrent()
        assertEquals(life.headers(), repo.purchaseHeaders(alice))
        assertNull(repo.purchaseHeaders(bob).playPurchaseToken)
        subject.value = bob
        assertNull(repo.purchaseHeaders(alice).playPurchaseToken)
        assertNull(repo.purchaseHeaders(bob).playPurchaseToken)
        assertFalse(repo.state.value.isPro)
        runCurrent()
        assertEquals(FREE, repo.state.value.tier)
        subject.value = alice
        runCurrent()
        assertTrue(repo.state.value.isPro)
        subject.value = null
        assertFalse(repo.state.value.isPro)
        assertNull(repo.purchaseHeaders(alice).playPurchaseToken)
    }

    @Test
    fun signOutDuringPreflightCannotLaunchCheckout() = runTest {
        val repo = repository()
        runCurrent()
        verify = { _, _ ->
            subject.value = null
            Decision(owner, FREE)
        }
        var launched = false
        assertTrue(repo.checkout(offer) { _, _ -> launched = true }.isFailure)
        assertFalse(launched)
    }

    @Test
    fun checkoutRechecksRiderAfterOfferLookupAndBeforeLaunch() = runTest {
        val repo = repository()
        runCurrent()
        val result = repo.checkout(offer) { _, isCurrent ->
            subject.value = bob
            assertFalse(isCurrent())
            check(isCurrent())
        }
        assertTrue(result.isFailure)
        runCurrent()
        receipts = listOf(sub)
        store.onUpdate(PurchaseStatus.IDLE)
        runCurrent()
        assertFalse(repo.state.value.isPro)
        assertNull(repo.purchaseHeaders(bob).playPurchaseToken)
    }

    @Test
    fun switchedRiderDiscardsDelayedRestoreAndRejectsWrongOwner() = runTest {
        val repo = repository()
        runCurrent()
        receipts = listOf(life)
        val response = CompletableDeferred<Decision>()
        verify = { _, _ -> response.await() }
        val restore = async { repo.restore() }
        runCurrent()
        subject.value = bob
        response.complete(Decision(owner, PRO_LIFETIME))
        assertTrue(restore.await().isFailure)
        runCurrent()
        assertFalse(repo.state.value.isPro)
        assertNull(repo.purchaseHeaders(bob).playPurchaseToken)
        assertTrue(saved.values.all { it.isEmpty() })
    }

    @Test
    fun offlineRestartUsesOnlyRiderBoundUnexpiredGrantsAndNoHeaders() = runTest {
        saved[owner] = listOf(savedSubscription, savedLifetime.copy(decision = Decision(sha256Hex(bob), PRO_LIFETIME)))
        storeOffline = true
        val repo = repository()
        runCurrent()
        assertEquals(PRO_SUBSCRIPTION, repo.state.value.tier)
        assertNull(repo.purchaseHeaders(alice).playPurchaseToken)
        advanceTimeBy(10000)
        runCurrent()
        assertEquals(FREE, repo.state.value.tier)
        subject.value = bob
        runCurrent()
        assertEquals(FREE, repo.state.value.tier)
    }

    @Test
    fun outagePreservesVerifiedLifetimeButDoesNotGrantNewSubscription() = runTest {
        receipts = listOf(life)
        val repo = repository()
        runCurrent()
        receipts = listOf(life, sub)
        verify = { _, _ -> throw IOException() }
        assertTrue(repo.refresh().isFailure)
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        verify = { _, token -> if (token == sub.token) throw IOException() else Decision(owner, FREE) }
        assertTrue(repo.refresh().isFailure)
        assertEquals(FREE, repo.state.value.tier)
    }

    @get:Rule val files = TemporaryFolder()

    @Test
    fun grantReplacementKeepsPriorFileIntactForOpenReader() = runTest {
        val grants = FileGrants(files.root)
        val original = listOf(savedLifetime)
        grants.write(owner, original)
        val file = files.root.listFiles()!!.single()
        val prior = file.readText()
        val replacement = listOf(savedSubscription)
        file.bufferedReader().use { reader ->
            grants.write(owner, replacement)
            assertEquals(prior, reader.readText())
        }
        assertEquals(replacement, grants.read(owner))
        assertEquals(1, files.root.listFiles()!!.size)
    }

    @Test
    fun anAccountTheServerGivesProHasItWithoutAPurchase() = runTest {
        serverPlan = given
        val repo = repository()
        runCurrent()
        assertTrue(repo.state.value.hasAccess(ProFeature.THEME_STUDIO))
        // The server knows the account, and a made-up receipt would only be refused.
        assertEquals(BackendProxyAuthHeaders(), repo.purchaseHeaders(alice))
        assertEquals(PRO_SUBSCRIPTION, repo.restore().getOrThrow().tier)
        assertEquals(PurchaseStatus.IDLE, repo.status.value)
        serverPlan = { Decision(sha256Hex(it), FREE) }
        assertEquals(FREE, repo.restore().getOrThrow().tier)
        assertTrue(saved[owner].orEmpty().isEmpty())
    }

    @Test
    fun aPurchaseGoesBeforeThePlanOfTheServer() = runTest {
        serverPlan = given
        receipts = listOf(life)
        val repo = repository()
        runCurrent()
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        assertEquals(0, planRequests)
    }

    @Test
    fun theGivenPlanLastsThroughAnOutageButNotForeverOrForAnotherRider() = runTest {
        serverPlan = given
        repository()
        runCurrent()
        serverPlan = { throw IOException() }
        val restarted = repository()
        runCurrent()
        assertTrue(restarted.state.value.isPro)
        subject.value = bob
        runCurrent()
        assertFalse(restarted.state.value.isPro)
        subject.value = alice
        runCurrent()
        assertTrue(restarted.state.value.isPro)
        advanceTimeBy(100_001_000)
        runCurrent()
        assertFalse(restarted.state.value.isPro)
    }

    @Test
    fun aPlanForAnotherAccountUnlocksNothing() = runTest {
        serverPlan = { Decision(sha256Hex(bob), PRO_SUBSCRIPTION, 100_000) }
        val repo = repository()
        runCurrent()
        assertFalse(repo.state.value.isPro)
    }

    @Test
    fun comingBackToTheAppAsksForThePlanAtMostOnceAnHour() = runTest {
        serverPlan = given
        val repo = repository()
        runCurrent()
        repeat(3) { repo.onReturn() }
        assertEquals(1, planRequests)
        assertTrue(repo.state.value.isPro)
        advanceTimeBy(3_601_000)
        repo.onReturn()
        assertEquals(2, planRequests)
    }

    @Test
    fun offlineFileRoundTripsAndClears() = runTest {
        val grants = FileGrants(files.root)
        val decisions = listOf(savedLifetime, savedSubscription)
        grants.write(owner, decisions)
        assertEquals(decisions, grants.read(owner))
        assertTrue(grants.read(sha256Hex(bob)).isEmpty())
        grants.write(owner, emptyList())
        assertTrue(grants.read(owner).isEmpty())
    }

    @Test
    fun workerUsesFreshAuthAndExactPurchaseFields() = runTest {
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).code(200).message("OK").protocol(Protocol.HTTP_1_1)
                .body("""{"subjectHash":"$owner","tier":"PRO_SUBSCRIPTION","expiresAtEpochSec":10,"addedLater":true}""".toResponseBody())
                .build()
        }.build()
        var calls = 0
        val auth = BackendProxyAuthProvider { BackendProxyAuthHeaders(appCheckToken = "fresh-${++calls}") }
        val worker = WorkerBillingBackend("https://worker.invalid/", auth, { subject.value }, client)
        repeat(2) {
            assertEquals(Decision(owner, PRO_SUBSCRIPTION, 10), worker.verify(alice, "annual", PRO_SUBSCRIPTION, "test-$it"))
            val request = requests.last()
            assertEquals("POST", request.method)
            assertEquals("https://worker.invalid/v1/entitlement", request.url.toString())
            assertEquals("fresh-${it + 1}", request.header("X-Firebase-AppCheck"))
            assertEquals("test-$it", request.header("X-Play-Purchase-Token"))
            assertEquals("annual", request.header("X-Play-Product-Id"))
            assertEquals("subscription", request.header("X-Play-Purchase-Type"))
        }
        worker.plan(alice)
        val names = requests.last().headers.names()
        assertTrue(names.none { it.startsWith("X-Play-P") })
        assertEquals("fresh-3", requests.last().header("X-Firebase-AppCheck"))
        subject.value = bob
        assertTrue(runCatching { worker.plan(alice) }.isFailure)
        assertTrue(runCatching { worker.verify(alice, "annual", PRO_SUBSCRIPTION, "test") }.isFailure)
        assertEquals(3, requests.size)
    }
}

package net.techbuz.ridehud.ui.upgrade

import android.app.Activity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.BillingBackend
import net.techbuz.ridehud.data.entitlement.Decision
import net.techbuz.ridehud.data.entitlement.OfflineGrants
import net.techbuz.ridehud.data.entitlement.PlayEntitlementRepository
import net.techbuz.ridehud.data.entitlement.PlayStore
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.entitlement.PurchaseStatus
import net.techbuz.ridehud.data.entitlement.Receipt
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.entitlement.RideHudTier.FREE
import net.techbuz.ridehud.data.entitlement.RideHudTier.PRO_LIFETIME
import net.techbuz.ridehud.data.entitlement.RideHudTier.PRO_SUBSCRIPTION
import net.techbuz.ridehud.data.entitlement.SavedGrant
import net.techbuz.ridehud.data.entitlement.StoreOffer
import net.techbuz.ridehud.data.entitlement.sha256Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayUpgradeBillingTest {
    private val subject = MutableStateFlow<String?>("rider")
    private val first = StoreOffer("pro", PRO_SUBSCRIPTION, "store quote", "P1Y", "one")
    private val second = first.copy(basePlanId = "two")
    private val life = StoreOffer("life", PRO_LIFETIME, "offline quote")
    private val launches = mutableListOf<StoreOffer>()
    private var receipts = emptyList<Receipt>()
    private var failCheckout = false
    private var failRestore = false
    private var ownsReceipts = true
    private var offers: suspend () -> List<StoreOffer> = { listOf(first, second, life) }
    private val store = object : PlayStore {
        override var onUpdate: (PurchaseStatus) -> Unit = {}
        override suspend fun offers() = this@PlayUpgradeBillingTest.offers()
        override suspend fun owned(): List<Receipt> {
            check(!failRestore)
            return receipts
        }

        override suspend fun checkout(activity: Activity, offer: StoreOffer, owner: String, isCurrent: () -> Boolean) =
            error("No Android checkout in unit tests")
    }
    private val cache = object : OfflineGrants {
        override suspend fun read(owner: String) = emptyList<SavedGrant>()
        override suspend fun write(owner: String, grants: List<SavedGrant>) = Unit
    }
    private lateinit var repo: PlayEntitlementRepository
    private lateinit var states: StateFlow<UpgradeUiState>
    private val ui get() = states.value.forAccess(repo.state.value)

    private fun TestScope.bind(isConfigured: Boolean = true) {
        repo = PlayEntitlementRepository(
            subject, backgroundScope, store.takeIf { isConfigured },
            object : BillingBackend {
                override suspend fun verify(subject: String, productId: String, tier: RideHudTier, token: String?) =
                    Decision(sha256Hex(subject), if (token == null || !ownsReceipts) FREE else tier, 1000)

                override suspend fun plan(subject: String) = Decision(sha256Hex(subject), FREE)
            },
            cache, now = { 1 },
        )
        runCurrent()
        open()
    }

    private fun TestScope.open() {
        states = backgroundScope.upgradeStates(repo, subject, subject.value) { offer ->
            assertSame(repo.purchases, this)
            // The real checkout with its owner check; only the Play screen itself is replaced.
            repo.checkout(offer) { _, isCurrent ->
                check(isCurrent() && !failCheckout)
                launches += offer
            }
        }
        runCurrent()
    }

    private fun TestScope.load() {
        ui.onLoadOffers!!.invoke()
        runCurrent()
    }

    private fun TestScope.restore() {
        ui.onRestore!!.invoke()
        runCurrent()
    }

    private fun TestScope.report(status: PurchaseStatus) {
        store.onUpdate(status)
        runCurrent()
    }

    @Test
    fun aDoubleTapBuysTheExactOfferOnceAndOnlyAVerifiedPurchaseUnlocks() = runTest {
        bind()
        load()
        assertEquals(3, ui.options.size)
        val buy = ui.options[1].onPurchase
        buy()
        buy()
        runCurrent()
        assertSame(second, launches.single())
        assertEquals(R.string.upgrade_waiting_for_play, ui.messageRes)
        assertTrue(ui.options.isEmpty())
        assertNull(ui.onRestore)
        receipts = listOf(Receipt("pro", PRO_SUBSCRIPTION, "pending", true))
        report(PurchaseStatus.PENDING)
        assertEquals(R.string.upgrade_payment_pending, ui.messageRes)
        assertEquals(FREE, repo.state.value.tier)
        buy()
        runCurrent()
        receipts = listOf(Receipt("pro", PRO_SUBSCRIPTION, "completed", false))
        report(PurchaseStatus.IDLE)
        assertFalse(ui.busy)
        assertNull(ui.messageRes)
        assertTrue(ui.options.isEmpty())
        assertTrue(repo.state.value.hasAccess(ProFeature.GROUP_RIDE_LEADING))
        buy()
        runCurrent()
        assertEquals(1, launches.size)
    }

    @Test
    fun aCanceledPurchaseFreesTheButtonsAndIsNotMentionedTheNextTime() = runTest {
        bind()
        load()
        ui.options.first().onPurchase()
        runCurrent()
        report(PurchaseStatus.CANCELED)
        assertFalse(ui.busy)
        assertEquals(R.string.upgrade_canceled, ui.messageRes)
        assertEquals(3, ui.options.size)
        load()
        assertNull(ui.messageRes)
        ui.options.first().onPurchase()
        runCurrent()
        report(PurchaseStatus.CANCELED)
        assertEquals(R.string.upgrade_canceled, ui.messageRes)
        assertEquals(2, launches.size)
    }

    @Test
    fun aRotationDuringTheCheckoutDoesNotHideHowItEnded() = runTest {
        bind()
        load()
        ui.options.first().onPurchase()
        runCurrent()
        open()
        report(PurchaseStatus.CANCELED)
        load()
        assertEquals(R.string.upgrade_canceled, ui.messageRes)
        load()
        assertNull(ui.messageRes)
    }

    @Test
    fun anOutcomeThatCameBeforeTheScreenWasRebuiltIsShownOnce() = runTest {
        bind()
        load()
        ui.options.first().onPurchase()
        runCurrent()
        report(PurchaseStatus.CANCELED)
        open()
        load()
        assertEquals(R.string.upgrade_canceled, ui.messageRes)
        states.value.onClose()
        runCurrent()
        open()
        load()
        assertNull(ui.messageRes)
    }

    @Test
    fun closingTheDialogForgetsTheLastAnswer() = runTest {
        bind()
        restore()
        assertEquals(R.string.upgrade_restore_none, ui.messageRes)
        states.value.onClose()
        runCurrent()
        assertEquals(R.string.upgrade_prices_unavailable, ui.messageRes)
    }

    @Test
    fun aPurchasePlayRefusedIsForgottenButAPaidOneAsksToBeRestored() = runTest {
        bind()
        load()
        ui.options.first().onPurchase()
        runCurrent()
        report(PurchaseStatus.FAILED)
        assertFalse(ui.busy)
        assertEquals(R.string.upgrade_checkout_failed, ui.messageRes)
        load()
        assertNull(ui.messageRes)
        ui.options.first().onPurchase()
        runCurrent()
        receipts = listOf(Receipt("pro", PRO_SUBSCRIPTION, "paid", false))
        ownsReceipts = false
        report(PurchaseStatus.IDLE)
        assertEquals(R.string.upgrade_not_verified, ui.messageRes)
        load()
        assertEquals(R.string.upgrade_not_verified, ui.messageRes)
        assertEquals(FREE, repo.state.value.tier)
        assertTrue(ui.onRestore != null)
    }

    @Test
    fun aCheckoutThatDoesNotOpenSaysSo() = runTest {
        bind()
        load()
        failCheckout = true
        ui.options.last().onPurchase()
        runCurrent()
        assertFalse(ui.busy)
        assertEquals(R.string.upgrade_checkout_failed, ui.messageRes)
        assertEquals(FREE, repo.state.value.tier)
        failCheckout = false
        load()
        assertNull(ui.messageRes)
    }

    @Test
    fun restoringTellsNothingFoundFromFailedAndFromAnotherAccount() = runTest {
        bind()
        failRestore = true
        restore()
        assertEquals(R.string.upgrade_restore_failed, ui.messageRes)
        load()
        assertNull(ui.messageRes)
        failRestore = false
        restore()
        assertEquals(R.string.upgrade_restore_none, ui.messageRes)
        receipts = listOf(Receipt("life", PRO_LIFETIME, "owned", false))
        ownsReceipts = false
        restore()
        assertEquals(R.string.upgrade_restore_unverified, ui.messageRes)
        ownsReceipts = true
        restore()
        assertEquals(R.string.upgrade_restored, ui.messageRes)
        assertEquals(PRO_LIFETIME, repo.state.value.tier)
        load()
        assertTrue(ui.options.isNotEmpty() && ui.options.all { it.tier == PRO_SUBSCRIPTION })
    }

    @Test
    fun anOldPriceOrAnOldRiderCannotOpenACheckout() = runTest {
        bind()
        load()
        val old = ui.options.first().onPurchase
        val prices = CompletableDeferred<List<StoreOffer>>()
        offers = { prices.await() }
        load()
        assertEquals(R.string.upgrade_checking_prices, ui.messageRes)
        assertTrue(ui.options.isEmpty())
        prices.completeExceptionally(IllegalStateException())
        runCurrent()
        assertEquals(R.string.upgrade_prices_failed, ui.messageRes)
        assertTrue(ui.options.isEmpty())
        assertTrue(ui.onRestore != null)
        offers = { listOf(first) }
        load()
        old()
        runCurrent()
        assertTrue(launches.isEmpty())
        subject.value = "different rider"
        ui.options.single().onPurchase()
        runCurrent()
        assertTrue(launches.isEmpty())
    }

    @Test
    fun aBuildWithoutProductsHasNoStore() = runTest {
        bind(isConfigured = false)
        assertNull(ui.onLoadOffers)
        assertNull(ui.onRestore)
        assertEquals(R.string.upgrade_store_unavailable, ui.messageRes)
    }

    @Test
    fun aGuestIsAskedToSignIn() = runTest {
        subject.value = null
        bind()
        assertEquals(R.string.upgrade_sign_in, ui.messageRes)
        assertNull(ui.onLoadOffers)
        assertNull(ui.onRestore)
    }
}

package net.techbuz.ridehud.data.entitlement

import android.app.Activity
import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.i18n.AppLocales
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
internal data class SavedGrant(val decision: Decision, val receiptDigest: String)

internal interface OfflineGrants {
    suspend fun read(owner: String): List<SavedGrant>
    suspend fun write(owner: String, grants: List<SavedGrant>)
}

private const val PLAN_CHECK_SECONDS = 60 * 60

// Takes the place of a receipt digest, which is never empty.
private const val NO_RECEIPT = ""

private class Grant(val saved: SavedGrant, val receipt: Receipt? = null) {
    val decision get() = saved.decision

    fun active(now: Long): Boolean = when (decision.tier) {
        RideHudTier.PRO_SUBSCRIPTION -> (decision.expiresAtEpochSec ?: 0) > now
        RideHudTier.PRO_LIFETIME -> true
        else -> false
    }
}

private class Checkout(val before: PurchaseStatus)

private class Snapshot(val subject: String?, val grants: List<Grant> = emptyList()) {
    fun best(now: Long) = grants.filter { it.active(now) }.firstOrNull {
        it.decision.tier == RideHudTier.PRO_SUBSCRIPTION
    } ?: grants.firstOrNull { it.active(now) }
}

class PlayEntitlementRepository internal constructor(
    private val subject: StateFlow<String?>,
    private val scope: CoroutineScope,
    private val store: PlayStore?,
    private val backend: BillingBackend,
    private val cache: OfflineGrants,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val context: Context? = null,
) : EntitlementRepository, PurchaseController {
    private fun msg(resId: Int, fallback: String): String =
        context?.let(AppLocales::localizedContext)?.getString(resId) ?: fallback
    private val lock = Mutex()
    private val snapshot = MutableStateFlow(Snapshot(null))
    private val mutableStatus = MutableStateFlow(PurchaseStatus.IDLE)
    private var expiry: Job? = null
    @Volatile private var confirmation: Job? = null
    @Volatile private var lastCheckout: Checkout? = null

    // Rider and time of the last answer. Only used under the lock.
    private var planAnswer: Pair<String, Long>? = null
    override val purchases: PurchaseController? get() = if (store == null) null else this
    override val status = mutableStatus.asStateFlow()

    private fun current(): Grant? = snapshot.value.takeIf { it.subject == subject.value }?.best(now())

    private fun currentState() = EntitlementState(
        current()?.decision?.tier ?: RideHudTier.FREE,
        DistributionChannel.PLAY,
        billingAvailable = store != null,
    )

    // Read the live identity even in the gap before the subject collector runs.
    @OptIn(kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi::class)
    override val state: StateFlow<EntitlementState> = object : StateFlow<EntitlementState> {
        override val value get() = currentState()
        override val replayCache get() = listOf(value)
        override suspend fun collect(collector: kotlinx.coroutines.flow.FlowCollector<EntitlementState>): Nothing {
            combine(subject, snapshot) { _, _ -> currentState() }.distinctUntilChanged().collect(collector)
            error("State flows never complete")
        }
    }

    override fun purchaseHeaders(expectedSubject: String): BackendProxyAuthHeaders {
        val data = snapshot.value
        if (data.subject != expectedSubject || subject.value != expectedSubject) return BackendProxyAuthHeaders()
        return data.best(now())?.receipt?.headers() ?: BackendProxyAuthHeaders()
    }

    init {
        store?.onUpdate = { update ->
            when (update) {
                PurchaseStatus.IDLE, PurchaseStatus.PENDING -> {
                    val rider = subject.value
                    if (!rider.isNullOrBlank()) {
                        // At once, so nothing can be bought again while the purchase waits to be checked.
                        mutableStatus.value = PurchaseStatus.PENDING
                        confirmation?.cancel()
                        confirmation = scope.launch { confirm(rider) }
                    }
                }
                else -> mutableStatus.value = update
            }
        }
        if (store != null) scope.launch {
            subject.collectLatest { rider ->
                mutableStatus.value = PurchaseStatus.IDLE
                snapshot.value = Snapshot(rider)
                expiry?.cancel()
                confirmation?.cancel()
                if (!rider.isNullOrBlank()) refresh()
            }
        }
    }

    override fun forgetOutcome() {
        mutableStatus.compareAndSet(PurchaseStatus.CANCELED, PurchaseStatus.IDLE)
        mutableStatus.compareAndSet(PurchaseStatus.FAILED, PurchaseStatus.IDLE)
    }

    private suspend fun confirm(rider: String) {
        // The rider may have paid already, so this is no failure before the second look.
        if (subject.value != rider || reconcile(explicit = true, fromUpdate = true, ifFailed = PurchaseStatus.PENDING).isSuccess) return
        delay(30_000)
        if (subject.value == rider && status.value != PurchaseStatus.VERIFIED) reconcile(explicit = true, fromUpdate = true)
    }

    override suspend fun offers(): Result<List<StoreOffer>> = attempt {
        checkNotNull(store).offers()
    }

    override suspend fun purchase(activity: Activity, offer: StoreOffer): Result<Unit> = checkout(offer) { owner, current ->
        checkNotNull(store).checkout(activity, offer, owner, current)
    }

    internal suspend fun checkout(offer: StoreOffer, launch: suspend (String, () -> Boolean) -> Unit): Result<Unit> {
        val rider = subject.value
        val isOpen = { status.value == PurchaseStatus.LAUNCHED || status.value == PurchaseStatus.PENDING }
        val refused = { Result.failure<Unit>(IllegalStateException(msg(R.string.billing_checkout_open, "Checkout is already open"))) }
        // Before the lock too, or this would wait for the purchase being checked and then open another one.
        if (isOpen()) return refused()
        return lock.withLock {
            if (isOpen()) return refused()
            val before = status.value
            attempt {
                check(store != null && !rider.isNullOrBlank() && rider == subject.value)
                val owner = sha256Hex(rider)
                // Confirm the backend knows this product and agrees on the account before charging.
                val response = backend.verify(rider, offer.productId, offer.tier, null)
                check(response.subjectHash == owner && subject.value == rider)
                lastCheckout = Checkout(before)
                mutableStatus.value = PurchaseStatus.LAUNCHED
                try {
                    launch(owner) { subject.value == rider }
                } catch (cancelled: CancellationException) {
                    if (subject.value == rider) mutableStatus.value = before
                    throw cancelled
                }
            }.onFailure { if (subject.value == rider) mutableStatus.value = before }
        }
    }

    override suspend fun restore(): Result<EntitlementState> = reconcile(explicit = true)

    override suspend fun refresh(): Result<EntitlementState> = reconcile(explicit = false)

    // Play says nothing if its checkout dies, and buying would then stay blocked until the app is restarted.
    internal suspend fun onReturn() {
        // The app can be back before Play reports the purchase, so look first and give up the checkout only then.
        val left = lastCheckout
        refresh()
        lock.withLock {
            if (lastCheckout !== left) return@withLock
            val status = if (left?.before == PurchaseStatus.UNVERIFIED) PurchaseStatus.UNVERIFIED else PurchaseStatus.IDLE
            mutableStatus.compareAndSet(PurchaseStatus.LAUNCHED, status)
        }
    }

    private suspend fun reconcile(
        explicit: Boolean,
        fromUpdate: Boolean = false,
        ifFailed: PurchaseStatus = PurchaseStatus.UNVERIFIED,
    ): Result<EntitlementState> {
        val rider = subject.value
        if (store == null || rider.isNullOrBlank()) {
            return if (explicit) {
                Result.failure(
                    IllegalStateException(msg(R.string.billing_verified_rider_required, "Verified rider and Google Play required")),
                )
            } else {
                Result.success(currentState())
            }
        }
        var hasPurchase = fromUpdate
        return attempt {
            lock.withLock {
                check(subject.value == rider)
                val owner = sha256Hex(rider)
                if (snapshot.value.subject != rider || snapshot.value.grants.isEmpty()) {
                    val saved = cache.read(owner).filter { it.decision.subjectHash == owner }.map { Grant(it) }
                    publish(rider, saved)
                }
                val receipts = store.owned()
                val trusted = snapshot.value.grants.filter { it.active(now()) }.map { it.saved.receiptDigest }
                hasPurchase = hasPurchase || receipts.any { !it.pending && sha256Hex(it.token) !in trusted }
                check(subject.value == rider)
                // Play can notify before the purchase appears in inventory. Retry once before treating absence as removal.
                check(!fromUpdate || receipts.isNotEmpty()) {
                    msg(R.string.billing_inventory_stale, "Google Play inventory has not updated")
                }
                val verified = mutableListOf<Grant>()
                var failure: Throwable? = null
                for (receipt in receipts.filterNot { it.pending }) {
                    check(subject.value == rider)
                    val digest = sha256Hex(receipt.token)
                    val result = attempt {
                        val decision = backend.verify(rider, receipt.productId, receipt.tier, receipt.token)
                        check(decision.subjectHash == owner)
                        check(decision.tier == receipt.tier || decision.tier == RideHudTier.FREE)
                        Grant(SavedGrant(decision, digest), receipt)
                    }
                    result.onSuccess { if (it.active(now())) verified += it }
                    result.onFailure {
                        // An outage for one product must not undo a confirmed revocation of another.
                        failure = it
                        verified += snapshot.value.grants.filter { old ->
                            old.decision.tier == receipt.tier && old.saved.receiptDigest == digest
                        }
                    }
                }
                check(subject.value == rider)
                val active = verified.filter { it.active(now()) }
                val known = snapshot.value.grants.map { it.saved.receiptDigest }
                val hasNew = active.any { it.saved.receiptDigest !in known }
                val grants = active.ifEmpty { listOfNotNull(givenPlan(rider, owner, explicit)) }
                publish(rider, grants)
                cache.write(owner, grants.map { it.saved })
                check(subject.value == rider)
                failure?.let { throw it }
                val awaitsAnswer = when (status.value) {
                    PurchaseStatus.PENDING, PurchaseStatus.VERIFIED, PurchaseStatus.UNVERIFIED -> true
                    PurchaseStatus.LAUNCHED -> receipts.isNotEmpty()
                    // Play can report an error although the payment went through.
                    PurchaseStatus.FAILED, PurchaseStatus.CANCELED -> hasNew
                    PurchaseStatus.IDLE -> false
                }
                if (explicit || receipts.any { it.pending } || awaitsAnswer) {
                    mutableStatus.value = when {
                        receipts.any { it.pending } -> PurchaseStatus.PENDING
                        active.isNotEmpty() -> PurchaseStatus.VERIFIED
                        // Play can still list a subscription at the moment it ends.
                        !explicit && status.value == PurchaseStatus.VERIFIED -> PurchaseStatus.IDLE
                        receipts.isNotEmpty() -> PurchaseStatus.UNVERIFIED
                        !explicit && confirmation?.isActive == true -> PurchaseStatus.PENDING
                        // An empty list is no proof that a reported purchase is gone. Only a restore gives it up.
                        !explicit && status.value == PurchaseStatus.UNVERIFIED -> PurchaseStatus.UNVERIFIED
                        else -> PurchaseStatus.IDLE
                    }
                }
                currentState()
            }
        }.onFailure {
            val awaitsAnswer = explicit || status.value == PurchaseStatus.LAUNCHED
            if (awaitsAnswer && hasPurchase && subject.value == rider) mutableStatus.value = ifFailed
        }
    }

    // The server gives some accounts Pro without a purchase, such as the one Google's reviewers sign in with.
    private suspend fun givenPlan(rider: String, owner: String, explicit: Boolean): Grant? {
        val old = snapshot.value.grants.firstOrNull { it.saved.receiptDigest == NO_RECEIPT && it.active(now()) }
        val isFresh = planAnswer?.let { (of, at) -> of == rider && now() - at < PLAN_CHECK_SECONDS } == true
        if (isFresh && !explicit) return old
        // An outage takes nothing away, and is no failure for a rider who only looks for a purchase.
        val plan = attempt { backend.plan(rider).also { check(it.subjectHash == owner) } }.getOrElse { return old }
        planAnswer = rider to now()
        return Grant(SavedGrant(plan, NO_RECEIPT)).takeIf { it.active(now()) }
    }

    private fun publish(rider: String, grants: List<Grant>) {
        check(subject.value == rider)
        val data = Snapshot(rider, grants)
        snapshot.value = data
        expiry?.cancel()
        val until = data.best(now())?.decision?.expiresAtEpochSec ?: return
        expiry = scope.launch {
            delay((until - now()).coerceAtLeast(0) * 1000)
            if (snapshot.compareAndSet(data, Snapshot(rider, grants.filter { it.active(now()) }))) {
                scope.launch { refresh() }
            }
        }
    }

    private suspend fun <T> attempt(action: suspend () -> T): Result<T> = try {
        Result.success(action())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
}

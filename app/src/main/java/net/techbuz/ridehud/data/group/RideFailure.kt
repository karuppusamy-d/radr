package net.techbuz.ridehud.data.group

internal sealed interface RideResult<out T> {
    class Done<out T>(val value: T) : RideResult<T>

    class Failed(val why: RideFailure) : RideResult<Nothing>
}

internal val done = RideResult.Done(Unit)

// What each one means for a screen is in docs/group-rides-connection.md.
internal sealed interface RideFailure {
    // Without an answer the server may still have done it. The phone sends the same bytes again when it matters.
    data object NoSignal : RideFailure

    data object SignInAgain : RideFailure

    // The phone is online but could not prove that it is a genuine app and rider.
    data object NotVerified : RideFailure

    // Group rides are turned off on the server.
    data object SwitchedOff : RideFailure

    // This build has no group rides at all, for example the FOSS build.
    data object NotAvailable : RideFailure

    data class TooManyRequests(val waitMs: Long) : RideFailure

    // Everything a screen has no own words for. With [mayRepeat] the server had trouble, otherwise it refused for good.
    data class Failed(val mayRepeat: Boolean) : RideFailure

    data object SubscriptionRequired : RideFailure

    data object BillingUnavailable : RideFailure

    data class TooManyNewRides(val waitMs: Long) : RideFailure

    data object NotAnInvite : RideFailure

    data object InviteNeedsUpdate : RideFailure

    // The ride has ended, or the invite was replaced. The server does not say which.
    data object Gone : RideFailure

    data object Removed : RideFailure

    data object Declined : RideFailure

    data class OnOtherPhone(val number: Int?, val state: RideMemberState?) : RideFailure

    data object RideFull : RideFailure

    data object RequestsFull : RideFailure

    data object JoinLimit : RideFailure

    data object NotLeader : RideFailure

    data object NotAccepted : RideFailure

    data object NotStarted : RideFailure

    // Too early to take over. Null when the server heard from the leader less than 15 minutes ago; from the repository it is a time of this phone's clock.
    data class LeaderPresent(val takeOverAtMs: Long?) : RideFailure

    data object SweepPresent : RideFailure

    data object HandOverFirst : RideFailure

    // Null when the server does not know the member at all.
    data class WrongMemberState(val state: RideMemberState?) : RideFailure

    // This phone did not know the newest state of the ride. It gets it now, and then the rider can try again.
    data object OutOfDate : RideFailure

    data object NoRide : RideFailure

    // A phone can be in one ride at a time.
    data object InAnotherRide : RideFailure

    data object InThisRide : RideFailure

    data object NameNotAllowed : RideFailure

    // Somebody this account has blocked is in the ride.
    data object HasBlocked : RideFailure

    // The guest and one of the riders are apart. The server does not say who has blocked whom.
    data object RiderBlocked : RideFailure

    data object BlockLimit : RideFailure

    // The phone could not store the ride, so nothing was sent.
    data object StorageFailed : RideFailure

    // The stored ride cannot be read just now, see [GroupRideState.StorageBusy].
    data object StorageBusy : RideFailure

    // This phone lacks the newest ride key or a rider's public key, so it cannot do what only a leader can.
    data object KeyMissing : RideFailure

    // The guest's request does not open. It can only be declined.
    data object UnreadableRequest : RideFailure

    // An earlier command still waits for the server, and [why] it does. This one was not stored, because its bytes would build on that.
    data class NotStored(val why: RideFailure) : RideFailure

    // The same command may still succeed, or already has.
    val isOpen: Boolean
        get() = when (this) {
            NoSignal, SignInAgain, NotVerified, SwitchedOff, BillingUnavailable, is TooManyRequests -> true
            is Failed -> mayRepeat
            else -> false
        }
}

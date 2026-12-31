package net.techbuz.ridehud.ui.group

import android.content.Context
import androidx.annotation.StringRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat

// These say what the phone knows, never why, and promise no help.

internal val RideEnding.title: Int
    @StringRes get() = when (this) {
        RideEnding.LEFT -> R.string.group_end_left_title
        RideEnding.ENDED, RideEnding.EXPIRED -> R.string.group_end_ended_title
        RideEnding.REMOVED -> R.string.group_end_removed_title
        RideEnding.DECLINED -> R.string.group_end_declined_title
        RideEnding.INVITE_GONE -> R.string.group_end_invite_title
        RideEnding.OTHER_PHONE -> R.string.group_end_other_phone_title
        RideEnding.SIGNED_OUT -> R.string.group_end_signed_out_title
        RideEnding.REFUSED -> R.string.group_end_refused_title
        RideEnding.LOST -> R.string.group_end_lost_title
    }

internal val RideEnding.sentence: Int
    @StringRes get() = when (this) {
        RideEnding.LEFT -> R.string.group_end_left
        RideEnding.ENDED -> R.string.group_end_ended
        RideEnding.EXPIRED -> R.string.group_end_expired
        RideEnding.REMOVED -> R.string.group_end_removed
        RideEnding.DECLINED -> R.string.group_end_declined
        RideEnding.INVITE_GONE -> R.string.group_end_invite
        RideEnding.OTHER_PHONE -> R.string.group_end_other_phone
        RideEnding.SIGNED_OUT -> R.string.group_end_signed_out
        RideEnding.REFUSED -> R.string.group_end_refused
        RideEnding.LOST -> R.string.group_end_lost
    }

internal fun RideFailure.text(context: Context): String {
    fun plain(@StringRes id: Int) = context.getString(id)
    fun minutes(id: Int, waitMs: Long): String {
        val minutes = ((waitMs.coerceAtLeast(0) + 59_999) / 60_000).toInt().coerceAtLeast(1)
        return context.resources.getQuantityString(id, minutes, minutes)
    }
    return when (this) {
        RideFailure.NoSignal -> plain(R.string.group_fail_no_signal)
        RideFailure.SignInAgain -> plain(R.string.group_fail_sign_in)
        RideFailure.NotVerified -> plain(R.string.group_fail_not_verified)
        RideFailure.SwitchedOff -> plain(R.string.group_fail_switched_off)
        RideFailure.NotAvailable -> plain(R.string.group_fail_not_available)
        is RideFailure.TooManyRequests -> minutes(R.plurals.group_fail_too_many_requests, waitMs)
        is RideFailure.Failed -> plain(if (mayRepeat) R.string.group_fail_server else R.string.group_fail_refused)
        RideFailure.SubscriptionRequired -> plain(R.string.group_fail_subscription)
        RideFailure.BillingUnavailable -> plain(R.string.group_fail_billing)
        is RideFailure.TooManyNewRides -> minutes(R.plurals.group_fail_too_many_rides, waitMs)
        RideFailure.NotAnInvite -> plain(R.string.group_fail_not_invite)
        RideFailure.InviteNeedsUpdate -> plain(R.string.group_fail_invite_update)
        RideFailure.Gone -> plain(R.string.group_fail_gone)
        RideFailure.Removed -> plain(R.string.group_fail_removed)
        RideFailure.Declined -> plain(R.string.group_fail_declined)
        is RideFailure.OnOtherPhone -> plain(R.string.group_fail_other_phone)
        RideFailure.RideFull -> plain(R.string.group_fail_full)
        RideFailure.RequestsFull -> plain(R.string.group_fail_requests_full)
        RideFailure.JoinLimit -> plain(R.string.group_fail_join_limit)
        RideFailure.NotLeader -> plain(R.string.group_fail_not_leader)
        RideFailure.NotAccepted -> plain(R.string.group_fail_not_accepted)
        RideFailure.NotStarted -> plain(R.string.group_fail_not_started)
        is RideFailure.LeaderPresent -> takeOverAtMs?.let { context.getString(R.string.group_fail_leader_away_until, RideHudFormat.clock(context, it)) } ?: plain(R.string.group_fail_leader_present)
        RideFailure.SweepPresent -> plain(R.string.group_fail_sweep_present)
        RideFailure.HandOverFirst -> plain(R.string.group_fail_hand_over_first)
        is RideFailure.WrongMemberState -> plain(R.string.group_fail_member_changed)
        RideFailure.OutOfDate -> plain(R.string.group_fail_out_of_date)
        RideFailure.NoRide -> plain(R.string.group_fail_no_ride)
        RideFailure.InAnotherRide -> plain(R.string.group_fail_other_ride)
        RideFailure.InThisRide -> plain(R.string.group_fail_this_ride)
        RideFailure.NameNotAllowed -> plain(R.string.group_fail_name)
        RideFailure.HasBlocked -> plain(R.string.group_fail_has_blocked)
        RideFailure.RiderBlocked -> plain(R.string.group_fail_rider_blocked)
        RideFailure.BlockLimit -> plain(R.string.group_fail_block_limit)
        RideFailure.StorageFailed -> plain(R.string.group_fail_storage)
        RideFailure.StorageBusy -> plain(R.string.group_fail_storage_busy)
        RideFailure.KeyMissing -> plain(R.string.group_fail_key)
        RideFailure.UnreadableRequest -> plain(R.string.group_fail_unreadable)
        is RideFailure.NotStored -> plain(R.string.group_fail_not_stored) + " " + why.text(context)
    }
}

// One line where the rider is, when no group page is there to say it. [why] fills the gap in the text.
internal data class GroupMessage(@StringRes val text: Int, val why: RideFailure? = null) {
    fun resolve(context: Context): String {
        val localized = AppLocales.localizedContext(context)
        return if (why == null) localized.getString(text) else localized.getString(text, why.text(localized))
    }
}

// Null when there is nothing the rider has to know.
internal val RideLink.note: Int?
    @StringRes get() = when (this) {
        RideLink.IDLE, RideLink.CONNECTING, RideLink.ONLINE -> null
        RideLink.WAITING -> R.string.group_link_waiting
        RideLink.SIGN_IN_AGAIN -> R.string.group_link_sign_in
        RideLink.OTHER_PHONE -> R.string.group_link_other_phone
        RideLink.SWITCHED_OFF -> R.string.group_link_switched_off
    }

internal val RideMemberState.label: Int
    @StringRes get() = when (this) {
        RideMemberState.PENDING -> R.string.group_state_pending
        RideMemberState.JOINED -> R.string.group_state_joined
        RideMemberState.STARTED -> R.string.group_state_started
        RideMemberState.ARRIVED -> R.string.group_state_arrived
        RideMemberState.LEFT -> R.string.group_state_left
        RideMemberState.REMOVED -> R.string.group_state_removed
        RideMemberState.DECLINED -> R.string.group_state_declined
    }

// What the card on the map says about a ride or request in progress. No name of a rider, because it can be read in traffic.
internal val GroupRideState.cardText: Int?
    @StringRes get() = when (this) {
        is GroupRideState.Asked -> R.string.group_card_waiting
        is GroupRideState.InRide -> when {
            guests.isNotEmpty() -> R.string.group_card_requests
            phase == RidePhase.LOBBY -> R.string.group_card_lobby
            else -> R.string.group_card_riding
        }
        GroupRideState.StorageBusy -> R.string.group_card_storage
        is GroupRideState.None -> ending?.title
        GroupRideState.Loading, GroupRideState.NotAvailable -> null
    }

// A form or an invite that waits can be opened from the map too.
internal val GroupUi.cardText: Int?
    @StringRes get() = when {
        join?.isAsking == false -> R.string.group_card_invite
        else -> ride.cardText ?: R.string.group_card_form.takeIf { create?.isCreating == false }
    }

// What the row in the ride menu opens.
internal val GroupUi.menuText: Int?
    @StringRes get() = if (page in setOf(GroupScreen.RIDE, GroupScreen.INVITE, GroupScreen.REGROUP, GroupScreen.CHECK_IN)) R.string.group_menu_riders else cardText

internal fun GroupRider.shownName(context: Context): String = name ?: context.getString(R.string.group_rider_number, RideHudFormat.formatInt(number + 1, AppLocales.effectiveLocale(context)))


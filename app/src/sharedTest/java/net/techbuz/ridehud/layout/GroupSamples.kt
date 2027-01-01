package net.techbuz.ridehud.layout

import com.google.crypto.tink.util.Bytes
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.group.BlockedRider
import net.techbuz.ridehud.data.group.GroupGuest
import net.techbuz.ridehud.data.group.GroupLive
import net.techbuz.ridehud.data.group.GroupRegroup
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.Invitation
import net.techbuz.ridehud.data.group.LiveRider
import net.techbuz.ridehud.data.group.PlannedRide
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RideId
import net.techbuz.ridehud.data.group.RideInvite
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.RidePreview
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.group.alongCm
import net.techbuz.ridehud.data.group.regroupStopAt
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.group.Freshness
import net.techbuz.ridehud.domain.group.NoGap
import net.techbuz.ridehud.domain.group.RiderGap
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.navigation.LinePlace
import net.techbuz.ridehud.offline.valhalla.RideStyle
import net.techbuz.ridehud.ui.group.BlockedRiders
import net.techbuz.ridehud.ui.group.CreateDraft
import net.techbuz.ridehud.ui.group.GroupLine
import net.techbuz.ridehud.ui.group.GroupPhone
import net.techbuz.ridehud.ui.group.GroupSeen
import net.techbuz.ridehud.ui.group.GroupUi
import net.techbuz.ridehud.ui.group.JoinDraft
import net.techbuz.ridehud.ui.group.JoinStep
import net.techbuz.ridehud.ui.group.MeetingDraft
import net.techbuz.ridehud.ui.group.MeetingPlace
import net.techbuz.ridehud.ui.group.MeetingType
import net.techbuz.ridehud.ui.group.RegroupDraft
import net.techbuz.ridehud.ui.group.Terms

// Group rides as the screens see them, without a server.
internal object GroupSamples {
    const val NOW = 1_798_000_000_000

    private val line = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
    val gate = RouteStop(line.geometry.first(), "Town Gate")
    private val cafe = RouteStop(line.geometry[1], "Hill Cafe")
    val lake = RouteStop(line.geometry.last(), "Lake View")
    val cafeStop = RegroupStop(cafe, ReplayNavigationEngine.haversineMeters(line.geometry[0], line.geometry[1]))
    val shared = SharedRoute(
        line.copy(routeId = "group-1-ab", destinationLabel = lake.label, stops = listOf(cafe), totalDistanceMeters = 24_300), gate, listOf(cafeStop), 1, Bytes.copyFrom(ByteArray(32)),
    )
    val fuel = shared.regroupStopAt(cafeStop.alongMeters + 300, "Fuel station, Ridge Road")
    private val pump = shared.regroupStopAt(100.0, "Fuel station, Old Mill Road")
    val trip = SharedTrip(lake, gate, listOf(cafe), RiderProfile.MOTORCYCLE, RideStyle.BALANCED, RouteAvoid(), emptySet())
    val gaps = LineMapGaps.along(line.geometry) { false }
    val regions = BundledRegionCatalog.catalog.regions

    val asha = GroupRider(0, "Asha", RideRole.LEADER, RideMemberState.JOINED, isSelf = true)
    val kiran = GroupRider(1, "Kiran", RideRole.SWEEP, RideMemberState.STARTED, isSelf = false)
    val joel = GroupRider(2, "Joel", RideRole.RIDER, RideMemberState.ARRIVED, isSelf = false)
    val gone = GroupRider(3, "Ravi", RideRole.RIDER, RideMemberState.LEFT, isSelf = false)
    val removed = GroupRider(4, null, RideRole.RIDER, RideMemberState.REMOVED, isSelf = false)

    val invite = RideInvite.create(RideId.random())
    val link = invite.link(RideInvite.HOST)
    val leading = GroupRideState.InRide(
        rideId = "ride", rideName = "Sunday hills", isCreated = true, phase = RidePhase.LOBBY, riders = listOf(asha, kiran, joel, gone, removed),
        guests = listOf(GroupGuest(5, "Meera"), GroupGuest(6, null)), inviteLink = link, route = GroupRouteState.Ready(shared),
        takeOverAtMs = null, endsAtMs = null, isSending = false, isKeyMissing = false, link = RideLink.ONLINE,
    )
    val riding = leading.copy(phase = RidePhase.RIDING, endsAtMs = NOW + 43_200_000, guests = emptyList())
    val joined = leading.copy(riders = listOf(asha.copy(isSelf = false), kiran, joel.copy(state = RideMemberState.JOINED, isSelf = true)), guests = emptyList(), inviteLink = null)
    val leaderAway = joined.copy(phase = RidePhase.RIDING, endsAtMs = NOW + 43_200_000, takeOverAtMs = NOW - 1_000)

    // Joel is this phone. Two have checked in, and the time of one of them cannot be read.
    val regroup = GroupRegroup(listOf(cafeStop), everyoneAt = null, checkedIn = mapOf(0 to NOW - 240_000, 1 to null))
    val waiting = joined.copy(
        phase = RidePhase.RIDING, endsAtMs = NOW + 43_200_000, regroup = regroup,
        riders = listOf(asha.copy(isSelf = false), kiran, joel.copy(state = RideMemberState.STARTED, isSelf = true), gone.copy(state = RideMemberState.STARTED)),
    )
    private val setting = GroupUi(riding.copy(regroup = regroup), isOpen = true, isSignedIn = true, mayLead = true, regroup = RegroupDraft(places = listOf(fuel)))

    // Nila is this phone. The others show everything that a list can say about a rider.
    private val names = listOf("Nila", "Asha", "Meera", "Joel", "Kiran", "Ravi", "Anand", "Divya", "Elan", "Farah", "Meenakshi")
    val live = leading.copy(
        phase = RidePhase.RIDING, endsAtMs = NOW + 43_200_000, guests = emptyList(), hasPositions = true,
        riders = names.mapIndexed { i, name ->
            val role = if (i == 0) RideRole.LEADER else if (i == 4) RideRole.SWEEP else RideRole.RIDER
            GroupRider(i, name, role, if (i == 8) RideMemberState.JOINED else RideMemberState.STARTED, isSelf = i == 0)
        },
    )
    private val end = line.geometry.last()
    private fun place(share: Double) = GeoPoint(gate.point.latitude + (end.latitude - gate.point.latitude) * share, gate.point.longitude + (end.longitude - gate.point.longitude) * share)
    fun liveRider(number: Int, gap: RiderGap, share: Double = 0.5, freshness: Freshness? = Freshness.LIVE, heardMinutesAgo: Int = 0, placeMinutesAgo: Int = heardMinutesAgo, isOnRoute: Boolean = true) =
        LiveRider(number, freshness, NOW - heardMinutesAgo * 60_000L, heardMinutesAgo, place(share), placeMinutesAgo, NOW - placeMinutesAgo * 60_000L, isOnRoute, gap)
    val near = listOf(
        liveRider(1, RiderGap.Along(300), 0.62), liveRider(2, RiderGap.Along(100), 0.55), liveRider(3, RiderGap.Along(-150), 0.44), liveRider(4, RiderGap.Along(-300), 0.38),
    )
    val quiet = liveRider(5, RiderGap.Along(-1_400), 0.12, Freshness.NO_UPDATE, heardMinutesAgo = 2)
    val lost = quiet.copy(freshness = Freshness.LOST_CONTACT, heardAtMs = NOW - 480_000, heardMinutesAgo = 8, placeAtMs = NOW - 480_000, placeMinutesAgo = 8)
    val away = liveRider(6, RiderGap.Straight(1_200), 0.7, isOnRoute = false)
    val underARoof = liveRider(7, RiderGap.None(NoGap.NO_GPS), 0.3, placeMinutesAgo = 3)
    private val notStarted = LiveRider(8, null, null, null, null, null, null, false, RiderGap.None(NoGap.NOT_STARTED))
    private val arrived = liveRider(9, RiderGap.None(NoGap.ARRIVED), 1.0, freshness = null)
    private val unheard = notStarted.copy(number = 10, gap = RiderGap.None(NoGap.NO_POSITION))
    private val sharing = RideSharing(connection = 1, riders = 10, isConnected = true, isSending = true)
    val everything = GroupSeen(GroupLive(true, near + quiet + away + underARoof + notStarted + arrived + unheard, listOf(1, 2, 0, 3, 4, 5), together = 5, riding = 8, isAllTogether = false, staleMinutes = null), sharing)
    val together = GroupSeen(GroupLive(true, near, listOf(1, 2, 0, 3, 4), together = 5, riding = 5, isAllTogether = true, staleMinutes = null), sharing.copy(riders = 4))

    val blockedLists = mapOf(
        "loading" to BlockedRiders(),
        "nobody" to BlockedRiders(emptyList(), isBusy = false),
        "riders" to BlockedRiders(listOf(BlockedRider("a", "Ravi", NOW), BlockedRider("b", null, NOW - 86_400_000)), isBusy = false),
        "not taken back" to BlockedRiders(listOf(BlockedRider("a", "Ravi", NOW)), isBusy = false, RideFailure.NoSignal),
    )

    // What the pages below see besides the ride itself, by their name.
    val seen: Map<String, GroupSeen> = mapOf(
        "positions" to everything,
        "positions: rider" to together,
        "positions: no signal" to everything.copy(live = everything.live?.copy(isConnected = false, staleMinutes = 4), sharing = sharing.copy(connection = null, isConnected = false, isSending = false)),
        "positions: no directions" to GroupSeen(together.live?.copy(riders = near.map { it.copy(gap = RiderGap.None(NoGap.NO_OWN_POSITION)) })),
        "leave: sharing" to everything,
    )

    // What the line under the turn card can say, also with a name that is too long for it.
    val lines = listOf(
        GroupLine.Regroup(cafe, 1_900), GroupLine.Regroup(cafe, 4_000), GroupLine.Regroup(cafe, null), GroupLine.Regroup(fuel.place, 1_900),
        GroupLine.Regroup(RouteStop(cafe.point, "The old tea stall behind the temple tank"), 104_000), GroupLine.Riding(6), GroupLine.Riding(1),
        GroupLine.Old(4, isTrying = true), GroupLine.Old(674, isTrying = true), GroupLine.Old(674, isTrying = false), GroupLine.Together(2), GroupLine.Together(20),
    )

    val preview = RidePreview("Sunday hills", "Asha", 24_300, 0)
    val asked = GroupRideState.Asked(preview, isSent = true, RideLink.ONLINE)
    val ready = RidePlan.Ready(PlannedRide(shared, ByteArray(0)))
    val create = CreateDraft(trip, "Sunday hills", "Asha", gate, ready, isAdult = true, terms = Terms.ACCEPTED)
    fun invitation(phase: RidePhase = RidePhase.LOBBY, hasLivePositions: Boolean = false) = Invitation(invite, preview, phase, freePlaces = 17, hasLivePositions)
    val join = JoinDraft(link, "Joel", JoinStep.Ready(invitation()), isAdult = true, terms = Terms.ACCEPTED)
    val phone = GroupPhone(position = line.geometry[1], regions = regions, sellsPlans = true, now = { NOW })

    private fun north(km: Int) = GeoPoint(gate.point.latitude + km * 0.009, gate.point.longitude)
    val tea = MeetingPlace(RouteStop(north(3), "Station Tea Stall"), "Cafe, Temple Junction", MeetingType.TEA)
    val choosing = MeetingDraft(
        suggested = listOf(
            MeetingPlace(RouteStop(north(2), "Hilltop Petrol"), "Fuel station, Old Town", MeetingType.FUEL), tea,
            MeetingPlace(RouteStop(north(4), "Highway Mess"), "Restaurant, North Gate", MeetingType.MEAL),
        ),
        onTrip = listOf(MeetingPlace(gate)), saved = listOf(MeetingPlace(lake)),
    )

    // Where this phone is, so it also has the warning.
    val tapped = MeetingPlace(cafe, "Old Town")

    val none = GroupUi(GroupRideState.None(), isOpen = true, isSignedIn = true, mayLead = true)

    private fun planned(plan: SharedRoutePlan) = none.copy(create = create.copy(plan = RidePlan.NotPlanned(plan), isAdult = false))

    private fun cannotJoin(why: RideFailure) = none.copy(join = join.copy(step = JoinStep.Failed(why)))

    // Every page, and every part that only some states show.
    val screens: Map<String, Pair<GroupUi, GroupPhone>> = buildMap {
        fun page(name: String, ui: GroupUi, on: GroupPhone = phone) = put(name, ui to on)
        fun ride(name: String, ride: GroupRideState, on: GroupPhone = phone) = page(name, none.copy(ride = ride), on)
        page("create", none.copy(create = create))
        page("create: live positions", none.copy(create = create.copy(showsPositions = true)))
        page("create: first ride", none.copy(create = create.copy(showsPositions = true, terms = Terms.ASKED, isAdult = false)))
        page("create: planning", none.copy(create = create.copy(plan = null)))
        page("create: basic router, refused", none.copy(create = create.copy(plan = RidePlan.Ready(PlannedRide(shared, ByteArray(0), usesBasicRouter = true)), failure = RideFailure.NoSignal)))
        page("create: route", none.copy(create = create.copy(showsRoute = true)))
        page("create: sign in again", none.copy(create = create.copy(failure = RideFailure.SignInAgain)))
        page("create: too long", none.copy(create = create.copy(plan = RidePlan.TooLong, isCreating = true)))
        page("create: no meeting point", planned(SharedRoutePlan.NeedsMeetingPoint).let { it.copy(create = it.create?.copy(meetingPoint = null)) })
        page("create: own position", planned(SharedRoutePlan.UsesOwnPosition))
        page("create: missing maps", planned(SharedRoutePlan.MissingMaps(gaps, isEstimate = false)))
        page("create: maps loading", planned(SharedRoutePlan.MissingMaps(gaps, isEstimate = true)), phone.copy(loadingRegions = regions.mapTo(HashSet()) { it.regionId }))
        page("create: no route", planned(SharedRoutePlan.NoRoute(IllegalStateException())))
        fun meeting(name: String, meeting: MeetingDraft, on: GroupPhone = phone) = page("create: $name", none.copy(create = create.copy(meetingPoint = null, meeting = meeting, preview = line.geometry)), on)
        meeting("meeting point", choosing.with(tea))
        meeting("meeting point, nothing chosen", choosing)
        meeting("meeting point, looking", MeetingDraft(), phone.copy(position = null))
        meeting("meeting point on the map", choosing.with(tapped).copy(unmapped = setOf(tapped.point)))
        meeting("meeting point without a map", choosing.copy(suggested = emptyList(), gap = LineMapGaps.atPlaces(listOf(gate.point)) { false }))
        meeting("search opened", choosing.copy(query = ""))
        meeting("searching", choosing.copy(query = "Tea"))
        meeting("found", choosing.copy(query = "Tea", found = listOf(tea, tea.copy(detail = "Cafe, North Gate"))))
        meeting("nothing found", choosing.copy(query = "Tea", found = emptyList()))
        page("needs the subscription", none.copy(create = create, mayLead = false))
        page("sign in", none.copy(create = create, isSignedIn = false))
        page("invite", none.copy(ride = leading, showsInvite = true))
        page("join", none.copy(join = join))
        page("join: live positions", none.copy(join = join.copy(step = JoinStep.Ready(invitation(hasLivePositions = true), showsPositions = true))))
        page("join: first ride", none.copy(join = join.copy(terms = Terms.ASKED)))
        page("join: riding, other phone", none.copy(join = join.copy(step = JoinStep.Ready(Invitation(invite, preview, RidePhase.RIDING, 1)), failure = RideFailure.OnOtherPhone(null, null))))
        page("join: opening", none.copy(join = join.copy(step = JoinStep.Loading)))
        page("join: asking", none.copy(join = join.copy(isAsking = true)))
        for (why in listOf(RideFailure.SignInAgain, RideFailure.Gone, RideFailure.RideFull, RideFailure.InAnotherRide, RideFailure.HasBlocked, RideFailure.NoSignal, RideFailure.InviteNeedsUpdate)) page("join: $why", cannotJoin(why))
        ride("waiting", asked)
        ride("waiting: not sent", asked.copy(isSent = false, link = RideLink.WAITING))
        ride("lobby: leader", leading)
        ride("lobby: leader, not created", leading.copy(isCreated = false, inviteLink = null, link = RideLink.OTHER_PHONE, guests = emptyList(), route = GroupRouteState.None))
        ride("lobby: rider", joined)
        page("lobby: rider, blocked", none.copy(ride = joined, blocked = setOf(1)))
        ride("riding: leader", riding.copy(isSending = true, link = RideLink.SIGN_IN_AGAIN, refusal = RideFailure.NotStored(RideFailure.NoSignal)))
        ride("riding: rider, leader away", leaderAway.copy(link = RideLink.SWITCHED_OFF, isKeyMissing = true))
        ride("riding: rider, leader away for a moment", leaderAway.copy(takeOverAtMs = NOW + 600_000, route = GroupRouteState.Loading))
        ride("riding: leader away, moving", leaderAway.copy(route = GroupRouteState.NeedsUpdate), phone.copy(isMoving = true))
        ride("riding: route damaged", riding.copy(route = GroupRouteState.Damaged))
        page("riding: maps missing", none.copy(ride = leaderAway.copy(takeOverAtMs = null), routeGaps = gaps))
        ride("riding: regroup stop", riding.copy(regroup = regroup.copy(everyoneAt = pump, checkedIn = mapOf(1 to NOW - 60_000), isChangeWaiting = true), link = RideLink.WAITING), phone.copy(line = LinePlace(-1_000.0, isOnLine = true), position = line.geometry[0]))
        ride("riding: at the regroup stop", waiting.copy(regroup = regroup))
        val onTheWay = phone.copy(directionsRouteId = "group-1-ab")
        ride("positions", live, onTheWay)
        ride("positions: rider", live.copy(riders = live.riders.take(5).map { it.copy(role = if (it.isSelf) RideRole.RIDER else it.role) }), onTheWay)
        ride("positions: no signal", live.copy(link = RideLink.WAITING), onTheWay)
        ride("positions: no directions", live.copy(riders = live.riders.take(5)))
        ride("positions: no precise location", live, phone.copy(hasPreciseLocation = false))
        page("leave: sharing", none.copy(ride = live, isOpen = false, asksToLeave = true), phone.copy(directionsRouteId = "group-1-ab"))
        page("regroup", setting.copy(regroup = setting.regroup?.copy(chosen = fuel)), phone.copy(line = LinePlace(-2_400.0, isOnLine = true)))
        page("regroup: place not known", setting.copy(regroup = RegroupDraft(), failure = RideFailure.StorageFailed))
        page("regroup: moving", setting, phone.copy(isMoving = true))
        page("regroup: map", setting.copy(regroup = RegroupDraft(isPicking = true)))
        page("regroup: not on the route", setting.copy(regroup = RegroupDraft(isPicking = true, picked = emptyList())))
        page("regroup: not ahead", setting.copy(regroup = RegroupDraft(isPicking = true, picked = emptyList(), isNotAhead = true)))
        page("regroup: on the map", setting.copy(regroup = RegroupDraft(isPicking = true, picked = listOf(fuel), chosen = fuel)))
        page("regroup: twice", setting.copy(regroup = RegroupDraft(isPicking = true, picked = listOf(fuel, cafeStop), chosen = fuel)))
        page("check-in", none.copy(ride = waiting, checkInAtCm = cafeStop.alongCm), phone.copy(line = LinePlace(cafeStop.alongMeters, isOnLine = true)))
        page("check-in: not sent", none.copy(ride = waiting.copy(regroup = regroup.copy(checkedIn = mapOf(0 to NOW - 240_000, 2 to NOW), isCheckInWaiting = true), link = RideLink.WAITING), checkInAtCm = cafeStop.alongCm))
        page("leave: leader on the way", none.copy(ride = riding, isOpen = false, asksToLeave = true), phone.copy(directionsRouteId = "group-1-ab"))
        page("leave: leader, sending", none.copy(ride = riding, isOpen = false, asksToLeave = true, isBusy = true))
        page("leave: leader without a sweep, moving", none.copy(ride = riding.copy(riders = listOf(asha, joel)), isOpen = false, asksToLeave = true), phone.copy(isMoving = true))
        page("leave: leader alone", none.copy(ride = riding.copy(riders = listOf(asha)), isOpen = false, asksToLeave = true))
        page("leave: rider", none.copy(ride = joined, isOpen = false, asksToLeave = true))
        page("leave: request", none.copy(ride = asked, isOpen = false, asksToLeave = true))
        page("locked: invite", none.copy(join = join.copy(step = JoinStep.Loading)), phone.copy(isLocked = true, isMoving = true))
        page("locked", none.copy(ride = riding), phone.copy(isLocked = true, isMoving = true))
        page("storage busy", none.copy(ride = GroupRideState.StorageBusy))
        for (ending in RideEnding.entries) ride("ended: $ending", GroupRideState.None(ending, RideFailure.SubscriptionRequired.takeIf { ending == RideEnding.REFUSED }))
    }
}

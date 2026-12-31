package net.techbuz.ridehud.ui.group

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.techbuz.ridehud.BuildConfig
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.group.GroupLive
import net.techbuz.ridehud.data.group.GroupRideRepository
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.MAX_RIDER_NAME_CHARS
import net.techbuz.ridehud.data.group.MAX_RIDE_NAME_CHARS
import net.techbuz.ridehud.data.group.MAX_OFF_LINE_METERS
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.RideResult
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.group.cleanName
import net.techbuz.ridehud.data.group.regroupStopAt
import net.techbuz.ridehud.data.group.canRegroupAt
import net.techbuz.ridehud.data.group.alongCm
import net.techbuz.ridehud.data.group.regroupStopsNear
import net.techbuz.ridehud.data.group.isAtHome
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.NearbyPlaces
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.di.AppContainer
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.map.TapSource

// The screens of a group ride. Nothing here is saved by Android: names, places and the invite link live only in memory, so a killed app asks for the link again.
@OptIn(ExperimentalCoroutinesApi::class)
class GroupRideViewModel internal constructor(
    private val rides: GroupRideRepository,
    private val invites: MutableStateFlow<String?>,
    mayLead: Flow<Boolean>,
    // A new value whenever the maps on this phone have changed.
    installedMaps: Flow<Any?>,
    private val accountName: suspend () -> String?,
    private val places: GroupPlaces,
    // Whether the terms of use have been accepted on this phone, and how to note that they are.
    private val hasAcceptedTerms: Flow<Boolean>,
    private val acceptTerms: suspend () -> Unit,
    // Whether this build asks for live positions and agrees to them.
    private val asksForPositions: Boolean = false,
    // Precise location, when this is made: the locked screen can come first, and it never calls [onPreciseLocation].
    mayLocate: Boolean = false,
    // Goes on while the phone sleeps.
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
    private val _ui = MutableStateFlow(GroupUi(ride = rides.state.value))
    internal val ui: StateFlow<GroupUi> = _ui.asStateFlow()

    // Sharing goes both ways: without the precise location this phone sends nothing, so it shows nothing.
    private val hasPrecise = MutableStateFlow(mayLocate)

    // Where the others are. Apart from [ui], because it changes with every position.
    internal val seen: Flow<GroupSeen> = combine(rides.positions.live, rides.positions.sharing, hasPrecise) { live, sharing, may -> if (may) GroupSeen(live, sharing) else GroupSeen() }.distinctUntilChanged()

    private val _messages = MutableSharedFlow<GroupMessage>(extraBufferCapacity = 4)
    internal val messages: SharedFlow<GroupMessage> = _messages.asSharedFlow()

    // The trip that has become a ride. Its plan has done its job, but the map can show another one.
    private val _created = MutableSharedFlow<SharedTrip>(extraBufferCapacity = 1)
    internal val created: SharedFlow<SharedTrip> = _created.asSharedFlow()

    private var planning: Job? = null
    private var previewing: Job? = null
    private var searching: Job? = null
    private var suggesting: Job? = null
    private var checkingMaps: Job? = null
    private var naming: Job? = null
    private var looking: Job? = null

    // Null while the page is closed.
    private val _blockedRiders = MutableStateFlow<BlockedRiders?>(null)
    internal val blockedRiders: StateFlow<BlockedRiders?> = _blockedRiders.asStateFlow()

    private val halt = RiderHalt()
    private var halting: Job? = null
    private var isLocked = false
    private var canLock = true
    private var hasDirections = false
    private var isVisible = false
    private var wasHidden = false

    // Set at each return to the app. The motion it reports first can be the one from before.
    private var trustsHaltAtMs = 0L

    // Nothing opens before the app has said how the rider moves, because it could open over the map of a ride that already goes on.
    private val knowsMotion = CompletableDeferred<Unit>()

    // A page that waits for the next halt.
    private var waits = false

    // Whether the ending has already opened by itself. A form and an invite know it themselves.
    private var endingHasOpened = false

    init {
        viewModelScope.launch { mayLead.collect { may -> _ui.update { it.copy(mayLead = may) } } }
        viewModelScope.launch { rides.isSignedIn.collect(::onSignedIn) }
        viewModelScope.launch { hasAcceptedTerms.filter { it }.collect { noteTerms() } }
        viewModelScope.launch {
            knowsMotion.await()
            rides.state.collect(::show)
        }
        viewModelScope.launch { invites.filterNotNull().collect(::openInvite) }
        viewModelScope.launch {
            installedMaps.collect {
                if (((_ui.value.create?.plan as? RidePlan.NotPlanned)?.plan) is SharedRoutePlan.MissingMaps) plan()
                if (_ui.value.create?.meeting != null) {
                    suggestPlaces()
                    checkMaps()
                }
            }
        }
        viewModelScope.launch {
            val lines = rides.state.map { ((it as? GroupRideState.InRide)?.route as? GroupRouteState.Ready)?.shared?.route?.geometry }.distinctUntilChanged()
            combine(lines, installedMaps) { line, _ -> line }.mapLatest { line -> line?.let { places.gapsAlong(it) } }
                .collect { gaps -> _ui.update { it.copy(routeGaps = gaps?.takeIf { it.gaps.isNotEmpty() }) } }
        }
    }

    private fun show(ride: GroupRideState) {
        val before = _ui.value
        _ui.update { it.copy(ride = ride) }
        when (ride) {
            is GroupRideState.Asked -> _ui.update { it.copy(create = null, join = if (ride.isSent) it.join?.takeUnless(JoinDraft::isAsking) else it.join) }
            is GroupRideState.InRide -> {
                val created = before.create?.takeIf { ride.isCreated && it.isCreating }
                _ui.update {
                    it.copy(
                        join = it.join?.takeUnless(JoinDraft::isAsking),
                        create = it.create?.takeIf { draft -> draft.isCreating && created == null },
                        showsInvite = it.showsInvite || created != null,
                        // Neither comes back by itself for another leader or another stop.
                        regroup = it.regroup?.takeIf { ride.isLeader && ride.regroup != null },
                        checkInAtCm = it.checkInAtCm?.takeIf { cm -> cm == ride.regroup?.active?.alongCm },
                        // The question was whether to cancel the request.
                        asksToLeave = it.asksToLeave && before.ride !is GroupRideState.Asked,
                    )
                }
                created?.let { _created.tryEmit(it.trip) }
                if (ride.refusal != null && ride.refusal != (before.ride as? GroupRideState.InRide)?.refusal && !showsFailures) say(R.string.group_command_failed, ride.refusal)
            }
            is GroupRideState.None -> {
                _ui.update { it.copy(blocked = emptySet()) }
                ride.ending?.let { onEnding(it, ride.refusal) }
            }
            else -> Unit
        }
    }

    private fun onEnding(ending: RideEnding, refusal: RideFailure?) {
        val now = _ui.value
        val isRefused = ending == RideEnding.REFUSED && (now.create?.isCreating == true || now.join?.isAsking == true)
        _ui.update { it.copy(showsInvite = false, regroup = null, checkInAtCm = null, asksToLeave = false, failure = null) }
        when {
            // Back to what the rider typed, which says why.
            isRefused -> {
                _ui.update { it.copy(create = it.create?.refused(refusal), join = it.join?.refused(refusal)) }
                dismissEnding()
                openOrWait(refusal?.let { GroupMessage(R.string.group_command_failed, it) } ?: GroupMessage(ending.sentence))
            }
            // The rider did this themselves, so there is nothing to explain.
            ending == RideEnding.LEFT -> {
                say(ending.sentence)
                dropSentDrafts()
                // An invite that has just been opened is about another ride.
                if (_ui.value.join == null) _ui.update { it.copy(isOpen = false) }
                dismissEnding()
            }
            else -> {
                dropSentDrafts()
                endingHasOpened = false
                openOrWait(GroupMessage(ending.sentence))
            }
        }
    }

    // Their ride or request is over, so no answer comes any more.
    private fun dropSentDrafts() = _ui.update { it.copy(create = it.create?.takeUnless(CreateDraft::isCreating), join = it.join?.takeUnless(JoinDraft::isAsking)) }

    // A refusal is news, so it may open by itself again.
    private fun CreateDraft.refused(why: RideFailure?): CreateDraft = if (isCreating) copy(isCreating = false, failure = why ?: failure, hasOpened = false) else this

    private fun JoinDraft.refused(why: RideFailure?): JoinDraft =
        if (isAsking) copy(isAsking = false, failure = why ?: failure, step = if (why?.endsInvite == true) JoinStep.Failed(why) else step, hasOpened = false) else this

    private fun dismissEnding() {
        viewModelScope.launch { rides.dismissEnding() }
    }

    private fun say(text: Int, why: RideFailure? = null) {
        _messages.tryEmit(GroupMessage(text, why))
    }

    // While moving

    internal fun onMotion(motion: RiderMotion) {
        val setsOff = motion.isLocked && !isLocked
        isLocked = motion.isLocked
        canLock = motion.canLock
        hasDirections = motion.hasDirections
        if (wasHidden) trustsHaltAtMs = now() + RiderHalt.MIN_STILL_MS
        wasHidden = false
        isVisible = true
        halt.onSpeed(motion.speedKmh, motion.hasDirections, now())
        // A rider in the settings looks at no group page. Coming back from there closes it.
        if (setsOff && _ui.value.screen != GroupScreen.NONE) closeForRiding()
        openAtHalt()
        knowsMotion.complete(Unit)
    }

    // The screen is off or another app is in front. The last speed says nothing any more, and a page that opens now would be used up unseen.
    internal fun onHidden() {
        isVisible = false
        wasHidden = true
        halting?.cancel()
        halt.onSpeed(null, hasDirections, now())
    }

    // A rider who sets off needs the map back. What they typed or opened stays, and is promised only if it will open by itself.
    private fun closeForRiding() {
        close()
        if (waits && _ui.value.page != GroupScreen.ENDED) say(R.string.group_locked_body)
    }

    // Nothing opens by itself over the map of a rider who is moving: one line now, and the page at the next halt.
    private fun openOrWait(line: GroupMessage) {
        val isOpen = _ui.value.isOpen
        when {
            isVisible && !isLocked && msToOpening() == 0L -> openByItself()
            // A passenger, or a slow rider, already looks at the page.
            isOpen && !isLocked -> Unit
            else -> {
                _messages.tryEmit(line)
                if (!isOpen) waits = true
                openAtHalt()
            }
        }
    }

    // For a page that opens by itself. An invite that the rider taps needs only the halt.
    private fun msToOpening(): Long? = halt.msLeft(now())?.let { maxOf(it, trustsHaltAtMs - now()) }

    private fun openAtHalt() {
        halting?.cancel()
        if (!isVisible) return
        halting = viewModelScope.launch {
            delay(msToOpening() ?: return@launch)
            if (waits && !isLocked) openByItself()
        }
    }

    // Once for each thing, or it would come back at every traffic light.
    private fun openByItself() {
        val wasOpen = _ui.value.isOpen
        openPage()
        if (wasOpen) return
        when (_ui.value.page) {
            GroupScreen.JOIN -> changeJoin { it.copy(hasOpened = true) }
            GroupScreen.ENDED -> endingHasOpened = true
            in FORM -> changeCreate { it.copy(hasOpened = true) }
            else -> Unit
        }
    }

    private fun openPage() {
        waits = false
        _ui.update { it.copy(isOpen = it.page != GroupScreen.NONE) }
        if (_ui.value.join?.step == JoinStep.Loading && previewing?.isActive != true) lookAtInvite()
    }

    internal fun onPreciseLocation(isAllowed: Boolean) {
        hasPrecise.value = isAllowed
    }

    // Opening and closing

    fun open() {
        _ui.update { it.copy(away = null, showsInvite = false, regroup = null, checkInAtCm = null, failure = null) }
        openPage()
    }

    // One step back, and out of the last page.
    fun back() {
        val now = _ui.value
        when (now.screen) {
            GroupScreen.INVITE -> _ui.update { it.copy(showsInvite = false) }
            GroupScreen.REGROUP -> if (now.regroup?.isPicking == true) pickRegroup(false) else closeRegroup()
            GroupScreen.CHECK_IN -> _ui.update { it.copy(checkInAtCm = null, failure = null) }
            GroupScreen.ENDED -> {
                _ui.update { it.copy(isOpen = it.create != null) }
                dismissEnding()
            }
            GroupScreen.CREATE -> when {
                now.create?.meeting?.query != null -> closeSearch()
                now.create?.meeting != null -> closeMeetingPoint()
                now.create?.showsRoute == true -> showRoute(false)
                else -> closeForm()
            }
            GroupScreen.NEEDS_PLAN, GroupScreen.SIGN_IN -> closeForm()
            GroupScreen.JOIN -> closeInvite()
            else -> _ui.update { it.copy(isOpen = false) }
        }
    }

    // What was already sent goes on, and its answer may need the draft.
    private fun closeForm() {
        if (_ui.value.create?.isCreating == true) return _ui.update { it.copy(isOpen = false) }
        planning?.cancel()
        stopLookingForPlaces()
        _ui.update { it.copy(create = null, isOpen = false) }
    }

    // Shows what was behind it: an ending, or the form of a ride of their own.
    private fun closeInvite() {
        if (_ui.value.join?.isAsking == true) return _ui.update { it.copy(isOpen = false) }
        previewing?.cancel()
        _ui.update { it.copy(join = null) }
        _ui.update { it.copy(isOpen = it.page == GroupScreen.ENDED || it.page in FORM) }
    }

    // From an invite to another ride, which goes.
    fun openRideInstead() {
        previewing?.cancel()
        _ui.update { it.copy(join = null, isOpen = true, showsInvite = false, failure = null) }
    }

    // Out of the group pages in one step. Nothing is thrown away: a form, an invite and an ending come back at the next halt, or wait on the map once they have done so.
    fun close() {
        val now = _ui.value
        waits = when (now.page) {
            GroupScreen.JOIN -> now.join?.hasOpened == false
            GroupScreen.ENDED -> !endingHasOpened
            in FORM -> now.create?.hasOpened == false
            else -> false
        }
        _ui.update { it.copy(isOpen = false) }
    }

    fun showInvite() = _ui.update { it.copy(showsInvite = true, failure = null) }

    internal fun goAway(errand: GroupErrand) = _ui.update { it.copy(away = errand) }

    // The rider has left the account or the maps, done or not.
    fun comeBack() {
        _ui.update { it.copy(away = null) }
        if (isLocked && _ui.value.isOpen) closeForRiding()
    }

    private fun onSignedIn(isSignedIn: Boolean) {
        _ui.update { it.copy(isSignedIn = isSignedIn) }
        if (!isSignedIn) return
        changeCreate { if (it.failure == RideFailure.SignInAgain) it.copy(failure = null) else it }
        changeJoin { if (it.failure == RideFailure.SignInAgain) it.copy(failure = null) else it }
        if (_ui.value.away == GroupErrand.ACCOUNT) comeBack()
        if ((_ui.value.join?.step as? JoinStep.Failed)?.why == RideFailure.SignInAgain) lookAtInvite()
    }

    // Creating

    // [preview] is the line of this trip on the map, if it is planned there.
    internal fun rideTogether(trip: SharedTrip, name: String?, preview: List<GeoPoint> = emptyList()) {
        val ride = _ui.value.ride
        waits = false
        if (ride is GroupRideState.InRide || ride is GroupRideState.Asked) {
            _ui.update { it.copy(isOpen = true, away = null, showsInvite = false, failure = RideFailure.InAnotherRide) }
            return
        }
        _ui.update {
            it.copy(isOpen = true, away = null, join = null, create = CreateDraft(trip, name?.let { cleanName(it, MAX_RIDE_NAME_CHARS) }.orEmpty(), meetingPoint = null, preview = preview, showsPositions = asksForPositions))
        }
        planning?.cancel()
        stopLookingForPlaces()
        planning = viewModelScope.launch {
            // Before the form names a place, because it could be this one.
            val home = places.home()
            ensureActive()
            changeCreate { it.copy(home = home, meetingPoint = trip.defaultMeetingPoint(home)) }
            plan()
        }
        viewModelScope.launch {
            val own = ownName()
            changeCreate { if (it.riderName.isEmpty()) it.copy(riderName = own) else it }
            lookAtTerms()
        }
    }

    private suspend fun ownName(): String = accountName()?.let { cleanName(it, MAX_RIDER_NAME_CHARS) }.orEmpty()

    private fun changeCreate(change: (CreateDraft) -> CreateDraft) = _ui.update { it.copy(create = it.create?.let(change)) }

    fun setRideName(name: String) = changeCreate { it.copy(rideName = name.takeChars(MAX_RIDE_NAME_CHARS)) }

    fun setRiderName(name: String) = _ui.update {
        val short = name.takeChars(MAX_RIDER_NAME_CHARS)
        if (it.join != null) it.copy(join = it.join.copy(riderName = short)) else it.copy(create = it.create?.copy(riderName = short))
    }

    fun setAdult(isAdult: Boolean) = _ui.update {
        if (it.join != null) it.copy(join = it.join.copy(isAdult = isAdult)) else it.copy(create = it.create?.copy(isAdult = isAdult))
    }

    fun setTerms(isTicked: Boolean) = _ui.update {
        val terms = if (isTicked) Terms.TICKED else Terms.ASKED
        if (it.join != null) it.copy(join = it.join.copy(terms = terms)) else it.copy(create = it.create?.copy(terms = terms))
    }

    private suspend fun lookAtTerms() {
        if (hasAcceptedTerms.first()) noteTerms()
    }

    // For both forms, because the rider accepts them for every ride.
    private fun noteTerms() = _ui.update { it.copy(join = it.join?.copy(terms = Terms.ACCEPTED), create = it.create?.copy(terms = Terms.ACCEPTED)) }

    private fun plan() {
        planning?.cancel()
        val draft = _ui.value.create ?: return
        changeCreate { it.copy(plan = null, failure = null, showsRoute = false) }
        planning = viewModelScope.launch {
            val plan = rides.plan(draft.trip, draft.meetingPoint)
            ensureActive()
            changeCreate { it.copy(plan = plan) }
        }
    }

    fun planAgain() = plan()

    fun showRoute(shows: Boolean) = changeCreate { it.copy(showsRoute = shows) }

    // The meeting point

    // [position] is where the leader is, if the phone knows it.
    fun pickMeetingPoint(position: GeoPoint?) {
        stopLookingForPlaces()
        val draft = _ui.value.create ?: return
        val now = draft.meetingPoint?.let { MeetingPlace(it) }
        val onTrip = draft.trip.meetingPoints(draft.home).map { MeetingPlace(it) }.withoutTwins()
        val open = MeetingDraft(onTrip = onTrip, position = position, mayMoveMap = now == null, aim = MapAim((now?.point ?: draft.meetingArea(position)).surroundings()))
        changeCreate { it.copy(meeting = if (now == null) open else open.with(now)) }
        suggestPlaces()
        viewModelScope.launch {
            val saved = places.saved().filter { !it.point.isAtHome(draft.home) }.map { MeetingPlace(it) }
            changeMeeting { open -> open.copy(saved = saved.without(open.onTrip), suggested = open.suggested?.without(saved)).settled() }
            checkMaps()
        }
        checkMaps()
    }

    // The first position after the page has opened. A later one changes nothing under the finger of the leader.
    fun meetNear(position: GeoPoint) {
        val draft = _ui.value.create ?: return
        val open = draft.meeting?.takeIf { it.position == null } ?: return
        val movesMap = open.mayMoveMap && draft.meetingArea(position) != draft.meetingArea(null)
        changeMeeting { it.copy(position = position, aim = if (movesMap) it.aim.moveTo(draft.meetingArea(position).surroundings()) else it.aim) }
        suggestPlaces()
    }

    private fun changeMeeting(change: (MeetingDraft) -> MeetingDraft) = changeCreate { it.copy(meeting = it.meeting?.let(change)) }

    private fun List<MeetingPlace>.without(others: List<MeetingPlace>) = withoutTwins().filter { place -> others.none { it.isSame(place) } }

    // A place from the map or the meeting point until now can turn up in a list that comes later.
    private fun MeetingDraft.settled(): MeetingDraft {
        // A new look at the suggestions can also drop the one that is chosen.
        val lost = chosen?.takeIf { it != added && it !in rows } ?: added ?: return this
        val row = rows.firstOrNull { it.isAt(lost) } ?: return copy(added = lost)
        return copy(added = null, chosen = if (chosen == lost) row else chosen)
    }

    private fun suggestPlaces() {
        suggesting?.cancel()
        val draft = _ui.value.create ?: return
        val open = draft.meeting ?: return
        changeMeeting { it.copy(suggested = null) }
        suggesting = viewModelScope.launch {
            val avoid = draft.privatePlaces(open.position)
            val around = draft.suggestsAround(open.position)
            // A map is offered only where it would bring suggestions.
            val gap = if (draft.preview.size >= 2 || around != null) places.gapAt(draft.meetingArea(open.position)) else null
            val found = when {
                gap != null -> emptyList()
                draft.preview.size >= 2 -> places.publicPlacesAlong(draft.preview, avoid)
                around != null -> places.publicPlacesAround(around, avoid)
                else -> emptyList()
            }
            ensureActive()
            changeMeeting { now ->
                val shown = found.without(now.onTrip + now.saved)
                val movesMap = now.mayMoveMap && shown.isNotEmpty()
                now.copy(
                    suggested = shown, gap = gap, mayMoveMap = now.mayMoveMap && !movesMap,
                    aim = if (movesMap) now.aim.moveTo(shown.map { it.point } + draft.meetingArea(now.position)) else now.aim,
                ).settled()
            }
        }
    }

    // The suggestions come from the maps, so only the other places can be without one.
    private fun checkMaps() {
        checkingMaps?.cancel()
        checkingMaps = viewModelScope.launch {
            val open = _ui.value.create?.meeting ?: return@launch
            val unmapped = places.unmapped((listOfNotNull(open.added) + open.onTrip + open.saved).map { it.point })
            ensureActive()
            changeMeeting { it.copy(unmapped = unmapped) }
        }
    }

    // Only the maps on this phone, because the route has to run inside them anyway.
    fun searchMeetingPoint(query: String) {
        searching?.cancel()
        changeMeeting { it.copy(query = query, found = null) }
        val draft = _ui.value.create ?: return
        if (query.isBlank()) return
        val near = draft.meetingArea(draft.meeting?.position)
        searching = viewModelScope.launch {
            delay(SEARCH_PAUSE_MS)
            val found = places.search(query.trim(), near)
            ensureActive()
            changeMeeting { it.copy(found = found) }
        }
    }

    private fun closeSearch() {
        searching?.cancel()
        changeMeeting { it.copy(query = null, found = null) }
    }

    // From a list or the search. The map goes there if it does not show the place.
    internal fun chooseMeetingPlace(place: MeetingPlace) {
        closeSearch()
        changeMeeting { it.with(place).run { copy(aim = aim.moveTo(listOf(place.point)), mayMoveMap = false) } }
        checkMaps()
    }

    internal fun tapMeetingMap(tap: MapTap) {
        naming?.cancel()
        val open = _ui.value.create?.meeting ?: return
        val pin = tap.place?.takeIf { it.source == TapSource.RESULT }?.let { pin -> open.suggested?.minByOrNull { ReplayNavigationEngine.haversineMeters(it.point, pin.point) } }
        val place = pin ?: places.named(tap)
        // The place is in view already, so this only tells a map that opens again, for example after a rotation, where to look.
        changeMeeting { it.with(place).run { copy(aim = aim.copy(at = listOf(place.point)), mayMoveMap = false) } }
        checkMaps()
        if (_ui.value.create?.meeting?.added != place) return
        naming = viewModelScope.launch {
            val named = places.withArea(place)
            ensureActive()
            changeMeeting { if (it.added == place) it.copy(added = named, chosen = if (it.chosen == place) named else it.chosen) else it }
        }
    }

    fun onMeetingMapMoved() = changeMeeting { it.copy(mayMoveMap = false) }

    fun meetHere() {
        val draft = _ui.value.create ?: return
        val place = draft.meeting?.chosen?.place ?: return
        if (place == draft.meetingPoint) closeMeetingPoint() else setMeetingPoint(place)
    }

    internal fun setMeetingPoint(place: RouteStop) {
        closeMeetingPoint()
        changeCreate { it.copy(meetingPoint = place) }
        plan()
    }

    private fun closeMeetingPoint() {
        stopLookingForPlaces()
        changeCreate { it.copy(meeting = null) }
    }

    private fun stopLookingForPlaces() = listOf(searching, suggesting, checkingMaps, naming).forEach { it?.cancel() }

    fun create() {
        val draft = _ui.value.create ?: return
        val ready = (draft.plan as? RidePlan.Ready)?.takeIf { draft.canCreate } ?: return
        changeCreate { it.copy(isCreating = true, failure = null) }
        viewModelScope.launch {
            acceptTerms()
            val result = rides.create(ready.ride, draft.rideName, draft.riderName, agreesToPositions = draft.showsPositions)
            // Once the ride is stored, its own state says how it goes on.
            if (result is RideResult.Failed && rides.state.value is GroupRideState.None && _ui.value.create?.isCreating == true) {
                changeCreate { it.refused(result.why) }
                if (!_ui.value.isOpen) openOrWait(GroupMessage(R.string.group_command_failed, result.why))
            }
        }
    }

    // Joining

    private suspend fun openInvite(link: String) {
        invites.value = null
        // The first look at the storage is still under way when a link has started the app.
        if (rides.state.first { it != GroupRideState.Loading } == GroupRideState.NotAvailable) return
        val own = ownName()
        knowsMotion.await()
        previewing?.cancel()
        _ui.update { it.copy(away = null, showsInvite = false, join = JoinDraft(link, own)) }
        lookAtTerms()
        // The rider has just tapped the link, so only the lock makes it wait.
        if (!isLocked && (!canLock || halt.msLeft(now()) == 0L)) return openPage()
        close()
        say(R.string.group_invite_waits)
        openAtHalt()
    }

    fun lookAtInvite() {
        previewing?.cancel()
        val link = _ui.value.join?.link ?: return
        changeJoin { it.copy(step = JoinStep.Loading, failure = null) }
        previewing = viewModelScope.launch {
            val answer = rides.preview(link)
            ensureActive()
            val ride = rides.state.value
            when {
                answer is RideResult.Failed && answer.why == RideFailure.InThisRide -> _ui.update { it.copy(join = null) }
                answer is RideResult.Failed -> changeJoin { it.copy(step = JoinStep.Failed(answer.why)) }
                ride is GroupRideState.InRide || ride is GroupRideState.Asked -> changeJoin { it.copy(step = JoinStep.Failed(RideFailure.InAnotherRide)) }
                answer is RideResult.Done && answer.value.freePlaces <= 0 -> changeJoin { it.copy(step = JoinStep.Failed(RideFailure.RideFull)) }
                answer is RideResult.Done -> changeJoin { it.copy(step = JoinStep.Ready(answer.value, showsPositions = asksForPositions && answer.value.hasLivePositions)) }
            }
        }
    }

    private fun changeJoin(change: (JoinDraft) -> JoinDraft) = _ui.update { it.copy(join = it.join?.let(change)) }

    fun askToJoin(leaveOtherPhone: Boolean = false) {
        val draft = _ui.value.join ?: return
        val step = (draft.step as? JoinStep.Ready)?.takeIf { draft.canAsk } ?: return
        val otherPlace = (draft.failure as? RideFailure.OnOtherPhone)?.number?.takeIf { leaveOtherPhone }
        changeJoin { it.copy(isAsking = true, failure = null) }
        viewModelScope.launch {
            acceptTerms()
            val why = (rides.join(step.invitation, draft.riderName, otherPlace, agreesToPositions = step.showsPositions) as? RideResult.Failed)?.why ?: return@launch
            if (rides.state.value !is GroupRideState.None) return@launch
            // Another invite may have been opened since.
            if (_ui.value.join?.run { isAsking && this.link == draft.link } != true) return@launch
            changeJoin { it.refused(why) }
            if (!_ui.value.isOpen) openOrWait(GroupMessage(R.string.group_command_failed, why))
        }
    }

    // In the ride

    // Whether the page that the rider sees has room for the reason of a command that failed.
    private val showsFailures: Boolean get() = !isLocked && _ui.value.screen in setOf(GroupScreen.RIDE, GroupScreen.INVITE, GroupScreen.REGROUP, GroupScreen.CHECK_IN, GroupScreen.WAITING)

    private fun command(run: suspend () -> RideResult<Unit>) {
        // The buttons are off by then, but a question can still be open.
        if (_ui.value.isBusy) return say(R.string.group_command_busy)
        _ui.update { it.copy(isBusy = true, failure = null) }
        viewModelScope.launch {
            val why = (run() as? RideResult.Failed)?.why?.takeIf { rides.state.value !is GroupRideState.None }
            _ui.update { it.copy(isBusy = false, failure = why.takeIf { showsFailures }) }
            if (why != null && !showsFailures) say(R.string.group_command_failed, why)
        }
    }

    // Regroup stops

    // [fromMeters] is where the leader is on the shared line. What lies behind them is not looked for.
    fun openRegroup(fromMeters: Double?) {
        looking?.cancel()
        val shared = ((_ui.value.ride as? GroupRideState.InRide)?.route as? GroupRouteState.Ready)?.shared ?: return
        _ui.update { it.copy(regroup = RegroupDraft(), failure = null) }
        looking = viewModelScope.launch {
            val found = places.stopsAlong(shared, fromMeters ?: 0.0)
            ensureActive()
            changeRegroup { it.copy(places = found) }
        }
    }

    private fun closeRegroup() {
        looking?.cancel()
        _ui.update { it.copy(regroup = null, failure = null) }
    }

    private fun changeRegroup(change: (RegroupDraft) -> RegroupDraft) = _ui.update { it.copy(regroup = it.regroup?.let(change)) }

    internal fun chooseRegroup(stop: RegroupStop) = changeRegroup { it.copy(chosen = stop) }

    fun pickRegroup(isPicking: Boolean) = changeRegroup { it.copy(isPicking = isPicking, chosen = null, picked = null, isNotAhead = false) }

    fun tapRegroup(point: GeoPoint, name: String?, fromMeters: Double?) {
        val shared = ((_ui.value.ride as? GroupRideState.InRide)?.route as? GroupRouteState.Ready)?.shared ?: return
        val near = shared.regroupStopsNear(point, name)
        val ahead = near.filter { shared.canRegroupAt(it) && it.alongMeters >= (fromMeters ?: 0.0) - AT_STOP_METERS }
        changeRegroup { it.copy(picked = ahead, chosen = ahead.singleOrNull(), isNotAhead = near.isNotEmpty() && ahead.isEmpty()) }
    }

    fun setRegroup() {
        val stop = _ui.value.regroup?.chosen ?: return
        keep({ rides.setRegroupStop(stop) }, ::closeRegroup)
    }

    internal fun clearRegroup(stop: RegroupStop) = keep({ rides.clearRegroupStop(stop) }, ::closeRegroup)

    internal fun showCheckIn(stop: RegroupStop) = _ui.update { it.copy(checkInAtCm = stop.alongCm, failure = null) }

    internal fun checkIn(stop: RegroupStop) = keep({ rides.checkIn(stop) })

    // Only stored, and sent when there is a signal, so it waits for no other command.
    private fun keep(run: suspend () -> RideResult<Unit>, onKept: () -> Unit = {}) {
        viewModelScope.launch {
            val why = (run() as? RideResult.Failed)?.why ?: return@launch onKept()
            if (rides.state.value is GroupRideState.None) return@launch
            if (showsFailures) _ui.update { it.copy(failure = why) } else say(R.string.group_command_failed, why)
        }
    }

    // Blocking

    // It reaches only the rides to come. In this one the leader can part the two, and everyone else has to leave.
    fun block(number: Int) = command {
        val answer = rides.block(number)
        if (answer is RideResult.Failed) return@command answer
        _ui.update { it.copy(blocked = it.blocked + number) }
        val ride = (rides.state.value as? GroupRideState.InRide)?.takeIf { it.isLeader } ?: return@command answer
        val parted = when {
            ride.guests.any { it.number == number } -> rides.decline(number)
            ride.riders.any { it.number == number && it.state != RideMemberState.REMOVED } -> rides.remove(number)
            else -> answer
        }
        // They have gone by themselves.
        if (parted is RideResult.Failed && parted.why is RideFailure.WrongMemberState) answer else parted
    }

    fun openBlockedRiders() {
        _blockedRiders.value = BlockedRiders()
        viewModelScope.launch { lookUpBlocked() }
    }

    fun closeBlockedRiders() {
        _blockedRiders.value = null
    }

    fun unblock(id: String) {
        _blockedRiders.update { it?.copy(isBusy = true, failure = null) }
        viewModelScope.launch {
            val answer = rides.unblock(id)
            if (answer is RideResult.Failed) _blockedRiders.update { it?.copy(isBusy = false, failure = answer.why) } else lookUpBlocked()
        }
    }

    private suspend fun lookUpBlocked() {
        val answer = rides.blocks()
        _blockedRiders.update {
            when (answer) {
                is RideResult.Failed -> it?.copy(isBusy = false, failure = answer.why)
                is RideResult.Done -> it?.copy(riders = answer.value, isBusy = false, failure = null)
            }
        }
    }

    // Commands of the leader

    fun letIn(number: Int) = command { rides.accept(number) }

    fun decline(number: Int) = command { rides.decline(number) }

    fun remove(number: Int) = command { rides.remove(number) }

    fun setSweep(number: Int, isSweep: Boolean) = command { rides.setSweep(number, isSweep) }

    fun handOver(number: Int) = command { rides.handOver(number) }

    fun takeOver() = command { rides.takeOver() }

    fun makeNewLink() = command { rides.makeNewLink() }

    fun startForAll() = command { rides.start() }

    fun endForEveryone() {
        _ui.update { it.copy(asksToLeave = false) }
        command { rides.endForEveryone() }
    }

    fun retry() = command { rides.retry() }

    fun connectAgain() {
        viewModelScope.launch { rides.connectAgain() }
    }

    fun dismissFailure() {
        _ui.update { it.copy(failure = null) }
        dismissEnding()
    }

    fun askToLeave(asks: Boolean) = _ui.update { it.copy(asksToLeave = asks) }

    // Never waits for another command or for a signal.
    fun leave() {
        _ui.update { it.copy(asksToLeave = false) }
        viewModelScope.launch { rides.leave() }
    }

    // Told by the rider and not by the directions, which may have arrived or stopped by themselves. First, or the group hears of an arrival.
    fun leaveAndEndDirections(endDirections: () -> Unit) {
        leave()
        endDirections()
    }

    fun giveUpStoredRide() {
        _ui.update { it.copy(isOpen = false) }
        viewModelScope.launch { rides.giveUpStoredRide() }
    }

    internal companion object {
        private const val SEARCH_PAUSE_MS = 250L

        // The pages of a ride that is not created yet.
        private val FORM = setOf(GroupScreen.CREATE, GroupScreen.NEEDS_PLAN, GroupScreen.SIGN_IN)

        fun factory(container: AppContainer, mayLocate: Boolean): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                GroupRideViewModel(
                    rides = container.groupRides,
                    invites = container.incomingInvite,
                    mayLead = container.entitlements.state.map { it.hasAccess(ProFeature.GROUP_RIDE_LEADING) },
                    installedMaps = container.installedRegions.regions,
                    accountName = { container.account.state.first().displayName },
                    places = AppPlaces(container),
                    hasAcceptedTerms = container.settingsRepository.settings.map { it.groupTermsAccepted }.distinctUntilChanged(),
                    acceptTerms = container.settingsRepository::acceptGroupTerms,
                    asksForPositions = BuildConfig.GROUP_POSITIONS_ENABLED,
                    mayLocate = mayLocate,
                )
            }
        }
    }
}

internal fun GroupRideViewModel.actions(): GroupActions = GroupActions(
    onBack = ::back,
    onClose = ::close,
    onRideName = ::setRideName,
    onRiderName = ::setRiderName,
    onAdult = ::setAdult,
    onTerms = ::setTerms,
    onPickMeetingPoint = ::pickMeetingPoint,
    onMeetingPosition = ::meetNear,
    onSearch = ::searchMeetingPoint,
    onMeetingPlace = ::chooseMeetingPlace,
    onMeetingTap = ::tapMeetingMap,
    onMeetingMapMoved = ::onMeetingMapMoved,
    onMeetHere = ::meetHere,
    onPlanAgain = ::planAgain,
    onShowRoute = ::showRoute,
    onCreate = ::create,
    onLookAgain = ::lookAtInvite,
    onAskToJoin = ::askToJoin,
    onOpenRide = ::openRideInstead,
    onInvite = ::showInvite,
    onNewLink = ::makeNewLink,
    onLetIn = ::letIn,
    onDecline = ::decline,
    onRemove = ::remove,
    onBlock = ::block,
    onSweep = ::setSweep,
    onHandOver = ::handOver,
    onTakeOver = ::takeOver,
    onStartForAll = ::startForAll,
    onOpenRegroup = ::openRegroup,
    onChooseRegroup = ::chooseRegroup,
    onPickRegroup = ::pickRegroup,
    onMapTap = ::tapRegroup,
    onSetRegroup = ::setRegroup,
    onClearRegroup = ::clearRegroup,
    onShowCheckIn = ::showCheckIn,
    onCheckIn = ::checkIn,
    onRetry = ::retry,
    onConnectAgain = ::connectAgain,
    onDismissFailure = ::dismissFailure,
    onAskToLeave = ::askToLeave,
    onLeave = ::leave,
    onEndForEveryone = ::endForEveryone,
    onGiveUp = ::giveUpStoredRide,
)

// Where a meeting point or a regroup stop can come from, and what has no map on this phone. All of it comes from the phone itself.
internal interface GroupPlaces {
    suspend fun home(): GeoPoint?

    suspend fun saved(): List<RouteStop>

    suspend fun search(query: String, near: GeoPoint): List<MeetingPlace>

    // Public places in the first part of the ride, none of them close to [avoid].
    suspend fun publicPlacesAlong(line: List<GeoPoint>, avoid: List<GeoPoint>): List<MeetingPlace>

    suspend fun publicPlacesAround(point: GeoPoint, avoid: List<GeoPoint>): List<MeetingPlace>

    // What the map knows about the thing under the finger.
    fun named(tap: MapTap): MeetingPlace

    suspend fun withArea(place: MeetingPlace): MeetingPlace

    // Null when this phone has a map there.
    suspend fun gapAt(point: GeoPoint): LineMapGaps?

    suspend fun unmapped(points: List<GeoPoint>): Set<GeoPoint>

    suspend fun gapsAlong(line: List<GeoPoint>): LineMapGaps

    // Places beside the line where a group can stop, in the order of the ride.
    suspend fun stopsAlong(shared: SharedRoute, fromMeters: Double): List<RegroupStop>
}

private class AppPlaces(private val container: AppContainer) : GroupPlaces {
    override suspend fun home(): GeoPoint? = container.savedPins.pins.first().firstOrNull { it.role == PinRole.HOME }?.point

    // Home stays out, so that nobody sends it to a group with one wrong tap.
    override suspend fun saved(): List<RouteStop> = container.savedPins.pins.first().filter { it.role != PinRole.HOME }.map { RouteStop(it.point, it.label) }

    override suspend fun search(query: String, near: GeoPoint) = meetingPlacesNamed(query, near, container.placesOnPhone, container.geocoder)

    override suspend fun publicPlacesAlong(line: List<GeoPoint>, avoid: List<GeoPoint>) = container.nearbyPlaces.meetingPlacesAlong(line, avoid)

    override suspend fun publicPlacesAround(point: GeoPoint, avoid: List<GeoPoint>) = container.nearbyPlaces.meetingPlacesAround(point, avoid)

    override fun named(tap: MapTap): MeetingPlace = tap.toMeetingPlace(container.appContext)

    override suspend fun withArea(place: MeetingPlace): MeetingPlace {
        val area = container.placeAreas(place.point) ?: return place
        if (area == place.place.label || area == place.detail) return place
        val detail = place.detail?.let { AppLocales.localizedContext(container.appContext).getString(R.string.place_subtitle_context_pair, it, area) } ?: area
        return place.copy(detail = detail)
    }

    override suspend fun gapAt(point: GeoPoint): LineMapGaps? = withContext(Dispatchers.IO) {
        LineMapGaps.atPlaces(listOf(point), container.mapCoverage::covers).takeIf { it.gaps.isNotEmpty() }
    }

    override suspend fun unmapped(points: List<GeoPoint>): Set<GeoPoint> = withContext(Dispatchers.IO) {
        points.filterTo(HashSet()) {
            ensureActive()
            !container.mapCoverage.covers(it)
        }
    }

    override suspend fun gapsAlong(line: List<GeoPoint>): LineMapGaps = withContext(Dispatchers.IO) {
        LineMapGaps.along(line) {
            ensureActive()
            container.mapCoverage.covers(it)
        }
    }

    override suspend fun stopsAlong(shared: SharedRoute, fromMeters: Double) = shared.stopsFrom(container.nearbyPlaces, fromMeters)
}

private val REGROUP_PLACES = listOf(NearbyPlace.FUEL, NearbyPlace.TOILETS, NearbyPlace.WATER)
private const val MAX_REGROUP_PLACES = 8

// The first ones after [fromMeters], because a search along the whole line would fill up with places behind the leader.
internal suspend fun SharedRoute.stopsFrom(places: NearbyPlaces, fromMeters: Double): List<RegroupStop> = withContext(Dispatchers.Default) {
    // The rest of a line is never shorter than a metre.
    val from = fromMeters.coerceIn(0.0, (line.lengthMeters - 1).coerceAtLeast(0.0))
    val ahead = line.after(from)
    REGROUP_PLACES.flatMap { places.findAlong(it, ahead).getOrDefault(emptyList()) }
        .mapNotNull { found -> found.offset?.takeIf { it.offMeters <= MAX_OFF_LINE_METERS }?.let { regroupStopAt(from + it.alongMeters, found.place.title) } }
        .filter(::canRegroupAt).sortedBy { it.alongMeters }.take(MAX_REGROUP_PLACES)
}

// Whole characters, so that an emoji at the end is not cut in half.
internal fun String.takeChars(max: Int): String = if (codePointCount(0, length) <= max) this else substring(0, offsetByCodePoints(0, max))

// These cannot be solved on the join screen, so it makes room for the reason.
private val RideFailure.endsInvite: Boolean
    get() = this in setOf(RideFailure.Gone, RideFailure.Declined, RideFailure.Removed, RideFailure.RideFull, RideFailure.RequestsFull, RideFailure.JoinLimit, RideFailure.HasBlocked, RideFailure.SwitchedOff)

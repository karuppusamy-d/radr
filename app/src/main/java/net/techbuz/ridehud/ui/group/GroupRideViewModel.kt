package net.techbuz.ridehud.ui.group

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.group.GroupRideRepository
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.MAX_RIDER_NAME_CHARS
import net.techbuz.ridehud.data.group.MAX_RIDE_NAME_CHARS
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.RideResult
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.group.cleanName
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.di.AppContainer
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.i18n.UiText
import net.techbuz.ridehud.navigation.NavigationService

// The screens of a group ride. Nothing here is saved by Android: names, places and the invite link live only in memory, so a killed app asks for the link again.
@OptIn(ExperimentalCoroutinesApi::class)
class GroupRideViewModel internal constructor(
    private val rides: GroupRideRepository,
    private val invites: MutableStateFlow<String?>,
    mayLead: Flow<Boolean>,
    // Whether directions are running, on whatever route.
    isRiding: Flow<Boolean>,
    // A new value whenever the maps on this phone have changed.
    installedMaps: Flow<Any?>,
    private val accountName: suspend () -> String?,
    private val places: GroupPlaces,
) : ViewModel() {
    private val _ui = MutableStateFlow(GroupUi(ride = rides.state.value))
    internal val ui: StateFlow<GroupUi> = _ui.asStateFlow()

    private val _messages = MutableSharedFlow<UiText>(extraBufferCapacity = 4)
    val messages: SharedFlow<UiText> = _messages.asSharedFlow()

    // The trip that has become a ride. Its plan has done its job, but the map can show another one.
    private val _created = MutableSharedFlow<SharedTrip>(extraBufferCapacity = 1)
    internal val created: SharedFlow<SharedTrip> = _created.asSharedFlow()

    private var planning: Job? = null
    private var previewing: Job? = null
    private var searching: Job? = null

    init {
        viewModelScope.launch { mayLead.collect { may -> _ui.update { it.copy(mayLead = may) } } }
        viewModelScope.launch { rides.isSignedIn.collect(::onSignedIn) }
        viewModelScope.launch { combine(rides.state, isRiding, ::Pair).collect { (ride, isRiding) -> show(ride, isRiding) } }
        viewModelScope.launch { invites.filterNotNull().collect(::openInvite) }
        viewModelScope.launch {
            installedMaps.collect { if (((_ui.value.create?.plan as? RidePlan.NotPlanned)?.plan) is SharedRoutePlan.MissingMaps) plan() }
        }
        viewModelScope.launch {
            val lines = rides.state.map { ((it as? GroupRideState.InRide)?.route as? GroupRouteState.Ready)?.shared?.route?.geometry }.distinctUntilChanged()
            combine(lines, installedMaps) { line, _ -> line }.mapLatest { line -> line?.let { places.gapsAlong(it) } }
                .collect { gaps -> _ui.update { it.copy(routeGaps = gaps?.takeIf { it.gaps.isNotEmpty() }) } }
        }
    }

    private fun show(ride: GroupRideState, isRiding: Boolean) {
        val before = _ui.value
        _ui.update { it.copy(ride = ride) }
        when (ride) {
            is GroupRideState.Asked -> if (ride.isSent) _ui.update { it.copy(join = it.join?.takeUnless(JoinDraft::isAsking)) }
            is GroupRideState.InRide -> {
                _ui.update { it.copy(join = it.join?.takeUnless(JoinDraft::isAsking)) }
                if (ride.isCreated && before.create?.isCreating == true) {
                    _ui.update { it.copy(create = null, showsInvite = true) }
                    _created.tryEmit(before.create.trip)
                }
            }
            is GroupRideState.None -> ride.ending?.let { onEnding(it, ride.refusal, isRiding) } ?: run { told = null }
            else -> Unit
        }
    }

    // The ending the rider has already heard of. Riding, it is only one line, and the page about it waits until the directions have ended.
    private var told: RideEnding? = null

    private fun onEnding(ending: RideEnding, refusal: RideFailure?, isRiding: Boolean) {
        val now = _ui.value
        _ui.update { it.copy(showsInvite = false, asksToLeave = false, failure = null) }
        if (ending == RideEnding.REFUSED && (now.create?.isCreating == true || now.join?.isAsking == true)) {
            // Back to what the rider typed, which says why.
            _ui.update {
                it.copy(
                    create = it.create?.copy(isCreating = false, failure = refusal ?: it.create.failure),
                    join = it.join?.copy(isAsking = false, failure = refusal ?: it.join.failure),
                )
            }
            dismissEnding()
            return
        }
        // An invite that has just been opened is about another ride.
        _ui.update { it.copy(create = it.create?.takeUnless(CreateDraft::isCreating), join = it.join?.takeUnless(JoinDraft::isAsking)) }
        if ((isRiding || ending == RideEnding.LEFT) && told != ending) _messages.tryEmit(UiText.of(ending.sentence))
        told = ending
        when {
            // The rider did this themselves, so there is nothing to explain.
            ending == RideEnding.LEFT -> {
                if (_ui.value.join == null) _ui.update { it.copy(isOpen = false) }
                dismissEnding()
            }
            !isRiding -> _ui.update { it.copy(isOpen = true) }
        }
    }

    private fun dismissEnding() {
        viewModelScope.launch { rides.dismissEnding() }
    }

    // Opening and closing

    fun open() = _ui.update { it.copy(isOpen = true, showsInvite = false, failure = null) }

    // One step back, and out of the last page.
    fun back() {
        val now = _ui.value
        when (now.screen) {
            GroupScreen.INVITE -> _ui.update { it.copy(showsInvite = false) }
            GroupScreen.ENDED -> {
                _ui.update { it.copy(isOpen = false) }
                dismissEnding()
            }
            GroupScreen.CREATE -> if (now.create?.isPicking == true) pickMeetingPoint(false) else closeDrafts()
            GroupScreen.JOIN, GroupScreen.NEEDS_PLAN, GroupScreen.SIGN_IN -> closeDrafts()
            else -> _ui.update { it.copy(isOpen = false) }
        }
    }

    private fun closeDrafts() {
        planning?.cancel()
        previewing?.cancel()
        searching?.cancel()
        _ui.update { it.copy(isOpen = false, create = null, join = null) }
    }

    // From an invite to another ride, which goes.
    fun openRideInstead() {
        previewing?.cancel()
        _ui.update { it.copy(join = null, isOpen = true, showsInvite = false, failure = null) }
    }

    fun close() = _ui.update { it.copy(isOpen = false) }

    fun showInvite() = _ui.update { it.copy(showsInvite = true, failure = null) }

    fun signIn() = _ui.update { it.copy(isSigningIn = true) }

    // The rider has left the account page, signed in or not.
    fun stopSigningIn() = _ui.update { it.copy(isSigningIn = false) }

    private fun onSignedIn(isSignedIn: Boolean) {
        _ui.update { it.copy(isSignedIn = isSignedIn, isSigningIn = it.isSigningIn && !isSignedIn) }
        if (isSignedIn && (_ui.value.join?.step as? JoinStep.Failed)?.why == RideFailure.SignInAgain) lookAtInvite()
    }

    // Creating

    internal fun rideTogether(trip: SharedTrip, name: String?) {
        val ride = _ui.value.ride
        if (ride is GroupRideState.InRide || ride is GroupRideState.Asked) {
            _ui.update { it.copy(isOpen = true, showsInvite = false, failure = RideFailure.InAnotherRide) }
            return
        }
        _ui.update {
            it.copy(isOpen = true, join = null, create = CreateDraft(trip, name?.let { cleanName(it, MAX_RIDE_NAME_CHARS) }.orEmpty(), meetingPoint = trip.defaultMeetingPoint))
        }
        plan()
        viewModelScope.launch {
            val own = ownName()
            changeCreate { if (it.riderName.isEmpty()) it.copy(riderName = own) else it }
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

    private fun plan() {
        planning?.cancel()
        val draft = _ui.value.create ?: return
        changeCreate { it.copy(plan = null, failure = null) }
        planning = viewModelScope.launch {
            val plan = rides.plan(draft.trip, draft.meetingPoint)
            ensureActive()
            changeCreate { it.copy(plan = plan) }
        }
    }

    fun planAgain() = plan()

    fun pickMeetingPoint(isPicking: Boolean) {
        searching?.cancel()
        changeCreate { it.copy(isPicking = isPicking, query = "", found = null) }
        if (isPicking) {
            viewModelScope.launch {
                val saved = places.saved()
                changeCreate { it.copy(saved = saved) }
            }
        }
    }

    // Only the maps on this phone, because the route has to run inside them anyway.
    fun searchMeetingPoint(query: String) {
        searching?.cancel()
        changeCreate { it.copy(query = query, found = null) }
        if (query.isBlank()) return
        val near = _ui.value.create?.trip?.destination?.point ?: return
        searching = viewModelScope.launch {
            delay(SEARCH_PAUSE_MS)
            val found = places.search(query.trim(), near)
            ensureActive()
            changeCreate { it.copy(found = found) }
        }
    }

    internal fun setMeetingPoint(place: RouteStop) {
        pickMeetingPoint(false)
        changeCreate { it.copy(meetingPoint = place) }
        plan()
    }

    fun create() {
        val draft = _ui.value.create ?: return
        val ready = (draft.plan as? RidePlan.Ready)?.takeIf { draft.canCreate } ?: return
        changeCreate { it.copy(isCreating = true, failure = null) }
        viewModelScope.launch {
            val result = rides.create(ready.ride, draft.rideName, draft.riderName)
            // Once the ride is stored, its own state says how it goes on.
            if (result is RideResult.Failed && rides.state.value is GroupRideState.None) changeCreate { it.copy(isCreating = false, failure = result.why) }
        }
    }

    // Joining

    private suspend fun openInvite(link: String) {
        invites.value = null
        // The first look at the storage is still under way when a link has started the app.
        if (rides.state.first { it != GroupRideState.Loading } == GroupRideState.NotAvailable) return
        val own = ownName()
        _ui.update { it.copy(isOpen = true, isSigningIn = false, showsInvite = false, join = JoinDraft(link, own)) }
        lookAtInvite()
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
                answer is RideResult.Failed && answer.why == RideFailure.InThisRide -> _ui.update { it.copy(join = null, isOpen = true) }
                answer is RideResult.Failed -> changeJoin { it.copy(step = JoinStep.Failed(answer.why)) }
                ride is GroupRideState.InRide || ride is GroupRideState.Asked -> changeJoin { it.copy(step = JoinStep.Failed(RideFailure.InAnotherRide)) }
                answer is RideResult.Done && answer.value.freePlaces <= 0 -> changeJoin { it.copy(step = JoinStep.Failed(RideFailure.RideFull)) }
                answer is RideResult.Done -> changeJoin { it.copy(step = JoinStep.Ready(answer.value)) }
            }
        }
    }

    private fun changeJoin(change: (JoinDraft) -> JoinDraft) = _ui.update { it.copy(join = it.join?.let(change)) }

    fun askToJoin(leaveOtherPhone: Boolean = false) {
        val draft = _ui.value.join ?: return
        val invitation = (draft.step as? JoinStep.Ready)?.invitation?.takeIf { draft.canAsk } ?: return
        changeJoin { it.copy(isAsking = true, failure = null) }
        viewModelScope.launch {
            val why = (rides.join(invitation, draft.riderName, leaveOtherPhone) as? RideResult.Failed)?.why ?: return@launch
            if (rides.state.value !is GroupRideState.None) return@launch
            changeJoin { it.copy(isAsking = false, failure = why, step = if (why.endsInvite) JoinStep.Failed(why) else it.step) }
        }
    }

    // In the ride

    private fun command(run: suspend () -> RideResult<Unit>) {
        if (_ui.value.isBusy) return
        _ui.update { it.copy(isBusy = true, failure = null) }
        viewModelScope.launch {
            val why = (run() as? RideResult.Failed)?.why
            _ui.update { it.copy(isBusy = false, failure = why.takeIf { rides.state.value !is GroupRideState.None }) }
        }
    }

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

    fun giveUpStoredRide() {
        _ui.update { it.copy(isOpen = false) }
        viewModelScope.launch { rides.giveUpStoredRide() }
    }

    internal companion object {
        private const val SEARCH_PAUSE_MS = 250L

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                GroupRideViewModel(
                    rides = container.groupRides,
                    invites = container.incomingInvite,
                    mayLead = container.entitlements.state.map { it.hasAccess(ProFeature.GROUP_RIDE_LEADING) },
                    isRiding = combine(NavigationService.isRunning, NavigationService.isFreeRoam) { isRunning, isFreeRoam -> isRunning && !isFreeRoam }.distinctUntilChanged(),
                    installedMaps = container.installedRegions.regions,
                    accountName = { container.account.state.first().displayName },
                    places = AppPlaces(container),
                )
            }
        }
    }
}

internal fun GroupRideViewModel.actions(): GroupActions = GroupActions(
    onBack = ::back,
    onRideName = ::setRideName,
    onRiderName = ::setRiderName,
    onAdult = ::setAdult,
    onPickMeetingPoint = ::pickMeetingPoint,
    onSearch = ::searchMeetingPoint,
    onMeetingPoint = ::setMeetingPoint,
    onPlanAgain = ::planAgain,
    onCreate = ::create,
    onLookAgain = ::lookAtInvite,
    onAskToJoin = ::askToJoin,
    onOpenRide = ::openRideInstead,
    onInvite = ::showInvite,
    onNewLink = ::makeNewLink,
    onLetIn = ::letIn,
    onDecline = ::decline,
    onRemove = ::remove,
    onSweep = ::setSweep,
    onHandOver = ::handOver,
    onTakeOver = ::takeOver,
    onStartForAll = ::startForAll,
    onRetry = ::retry,
    onConnectAgain = ::connectAgain,
    onDismissFailure = ::dismissFailure,
    onAskToLeave = ::askToLeave,
    onLeave = ::leave,
    onEndForEveryone = ::endForEveryone,
    onGiveUp = ::giveUpStoredRide,
)

// Where a meeting point can come from, and which part of a line has no map on this phone.
internal interface GroupPlaces {
    suspend fun saved(): List<RouteStop>

    suspend fun search(query: String, near: GeoPoint): List<RouteStop>

    suspend fun gapsAlong(line: List<GeoPoint>): LineMapGaps
}

private class AppPlaces(private val container: AppContainer) : GroupPlaces {
    // Home stays out, so that nobody sends it to a group with one wrong tap.
    override suspend fun saved(): List<RouteStop> = container.savedPins.pins.first().filter { it.role != PinRole.HOME }.map { RouteStop(it.point, it.label) }

    override suspend fun search(query: String, near: GeoPoint): List<RouteStop> =
        container.geocoder.search(query, near).getOrDefault(emptyList()).mapNotNull { found -> found.point?.let { RouteStop(it, found.title) } }

    override suspend fun gapsAlong(line: List<GeoPoint>): LineMapGaps = withContext(Dispatchers.IO) {
        LineMapGaps.along(line) {
            ensureActive()
            container.mapCoverage.covers(it)
        }
    }
}

// Whole characters, so that an emoji at the end is not cut in half.
private fun String.takeChars(max: Int): String = if (codePointCount(0, length) <= max) this else substring(0, offsetByCodePoints(0, max))

// These cannot be solved on the join screen, so it makes room for the reason.
private val RideFailure.endsInvite: Boolean
    get() = this in setOf(RideFailure.Gone, RideFailure.Declined, RideFailure.Removed, RideFailure.RideFull, RideFailure.RequestsFull, RideFailure.JoinLimit, RideFailure.SwitchedOff)

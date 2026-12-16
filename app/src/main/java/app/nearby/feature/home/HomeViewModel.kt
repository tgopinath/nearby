package app.nearby.feature.home

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import app.nearby.core.data.local.SettingsStore
import app.nearby.core.data.repository.*
import app.nearby.core.model.*
import app.nearby.navigation.SeeAllRoute
import app.nearby.platform.Analytics
import app.nearby.platform.LocationProvider
import app.nearby.platform.LocationResult
import app.nearby.ui.Loadable
import app.nearby.ui.userMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One-shot UI messages (snackbars) and navigations requested by a ViewModel. */
sealed interface UiEffect {
    data class Snack(val message: String, val action: String? = null, val onAction: (() -> Unit)? = null) : UiEffect
    data class OpenUrl(val url: String) : UiEffect
    data class Navigate(val route: Any) : UiEffect
}

/** Join/save actions shared by every feed screen (cards behave the same everywhere). */
abstract class FeedActionsViewModel(
    protected val events: EventRepository,
    protected val activities: ActivityRepository,
    protected val communities: CommunityRepository,
    protected val analytics: Analytics,
) : ViewModel() {
    protected val _effects = MutableSharedFlow<UiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<UiEffect> = _effects
    protected abstract fun patchEvent(id: String, f: (EventSummary) -> EventSummary)
    protected abstract fun patchActivity(id: String, f: (ActivitySummary) -> ActivitySummary)
    protected abstract fun patchCommunity(id: String, f: (CommunitySummary) -> CommunitySummary)

    fun toggleSave(e: EventSummary) = viewModelScope.launch {
        patchEvent(e.id) { it.copy(isSaved = !e.isSaved) }
        runCatching { events.setSaved(e.id, !e.isSaved) }
            .onSuccess { if (!e.isSaved) analytics.track("event_saved", mapOf("item_id" to e.id, "category" to e.category)) }
            .onFailure { err -> patchEvent(e.id) { it.copy(isSaved = e.isSaved) }; _effects.emit(UiEffect.Snack(err.userMessage())) }
    }

    fun joinEvent(e: EventSummary) = viewModelScope.launch {
        if (e.isExternal) { e.externalUrl?.let { _effects.emit(UiEffect.OpenUrl(it)) }; return@launch }
        if (e.myRsvp == RsvpStatus.GOING || e.myRsvp == RsvpStatus.WAITLISTED) { _effects.emit(UiEffect.Navigate(app.nearby.navigation.EventDetailRoute(e.id))); return@launch }
        runCatching { events.rsvp(e.id, RsvpStatus.GOING) }.onSuccess { r ->
            patchEvent(e.id) { it.copy(myRsvp = r.status, goingCount = r.goingCount) }
            analytics.track("event_joined", mapOf("item_id" to e.id, "status" to r.status.name))
            _effects.emit(UiEffect.Snack(if (r.status == RsvpStatus.WAITLISTED) "It's full — you're on the waitlist" else "You're going to ${e.title}", "Undo") {
                viewModelScope.launch { runCatching { events.rsvp(e.id, RsvpStatus.CANCELLED) }.onSuccess { r2 -> patchEvent(e.id) { it.copy(myRsvp = null, goingCount = r2.goingCount) } } }
            })
        }.onFailure { _effects.emit(UiEffect.Snack(it.userMessage())) }
    }

    fun joinActivity(a: ActivitySummary) = viewModelScope.launch {
        runCatching { activities.join(a.id, null) }.onSuccess { r ->
            patchActivity(a.id) { it.copy(myStatus = r.status, participantCount = r.participantCount) }
            analytics.track("activity_joined", mapOf("item_id" to a.id, "status" to r.status.name))
            _effects.emit(UiEffect.Snack(if (r.status == ParticipantStatus.PENDING) "Request sent to ${a.creatorName ?: "the organizer"}" else "You joined ${a.title}"))
        }.onFailure { _effects.emit(UiEffect.Snack(it.userMessage())) }
    }

    fun joinCommunity(c: CommunitySummary) = viewModelScope.launch {
        runCatching { communities.join(c.id) }.onSuccess { r ->
            patchCommunity(c.id) { it.copy(myStatus = r.status, memberCount = if (r.status == MembershipStatus.ACTIVE) c.memberCount + 1 else c.memberCount) }
            analytics.track("community_joined", mapOf("item_id" to c.id, "status" to r.status.name))
            _effects.emit(UiEffect.Snack(if (r.status == MembershipStatus.PENDING) "Request sent — an admin will review it" else "Welcome to ${c.name}!"))
        }.onFailure { _effects.emit(UiEffect.Snack(it.userMessage())) }
    }
}

data class HomeUi(
    val location: BrowseLocation? = null,
    val radiusKm: Int = 10,
    val category: String? = null,
    val feed: Loadable<HomeFeed> = Loadable(),
    val isDemo: Boolean = false,
    val unread: Int = 0,
    val locating: Boolean = false,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val discovery: DiscoveryRepository,
    private val locations: LocationRepository,
    private val locationProvider: LocationProvider,
    private val settings: SettingsStore,
    private val notifications: NotificationRepository,
    private val auth: AuthRepository,
    bus: ChangeBus,
    events: EventRepository, activities: ActivityRepository, communities: CommunityRepository, analytics: Analytics,
) : FeedActionsViewModel(events, activities, communities, analytics) {
    private val _ui = MutableStateFlow(HomeUi(isDemo = auth.isDemo))
    val ui: StateFlow<HomeUi> = _ui
    val profile = auth.state.map { (it as? AuthState.SignedIn)?.profile }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            combine(locations.location, locations.radiusKm) { l, r -> l to r }.distinctUntilChanged().collect { (l, r) ->
                _ui.update { it.copy(location = l ?: LocationRepository.DEFAULT, radiusKm = r) }; load()
            }
        }
        viewModelScope.launch { notifications.unread.collect { n -> _ui.update { it.copy(unread = n) } } }
        viewModelScope.launch { runCatching { notifications.list() } }
        viewModelScope.launch { bus.changes.filter { it is ContentChange.Saved || it is ContentChange.Community }.collect { load(silent = true) } }
    }

    fun selectCategory(slug: String?) { _ui.update { it.copy(category = slug) }; load() }

    fun load(silent: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val u = _ui.value; val loc = u.location ?: return@launch
            if (!silent) _ui.update { it.copy(feed = it.feed.loading()) }
            if (u.feed.data == null) discovery.cachedHome(loc, u.category)?.let { cached -> _ui.update { it.copy(feed = it.feed.copy(data = cached)) } }
            val interests = auth.profile?.interests ?: settings.current().interests
            runCatching { discovery.home(loc, u.radiusKm, u.category, interests) }
                .onSuccess { f -> _ui.update { it.copy(feed = it.feed.success(f)) } }
                .onFailure { e -> _ui.update { it.copy(feed = it.feed.failure(e)) } }
        }
    }

    fun useCurrentLocation() = viewModelScope.launch {
        _ui.update { it.copy(locating = true) }
        when (val r = locationProvider.current()) {
            is LocationResult.Found -> locations.set(r.location)
            LocationResult.NoPermission -> _effects.emit(UiEffect.Snack("Allow location access in Settings, or choose a city."))
            LocationResult.Unavailable -> _effects.emit(UiEffect.Snack("Location unavailable right now. Choose a city instead."))
        }
        _ui.update { it.copy(locating = false) }
    }

    private fun HomeFeed.mapEvents(f: (List<EventSummary>) -> List<EventSummary>) =
        copy(today = f(today), nearYou = f(nearYou), trending = f(trending), weekend = f(weekend), recommended = f(recommended),
            friends = f(friends), online = f(online), ticketed = f(ticketed))
    override fun patchEvent(id: String, f: (EventSummary) -> EventSummary) = _ui.update { u ->
        u.copy(feed = u.feed.copy(data = u.feed.data?.mapEvents { l -> l.map { if (it.id == id) f(it) else it } }))
    }
    override fun patchActivity(id: String, f: (ActivitySummary) -> ActivitySummary) = _ui.update { u ->
        u.copy(feed = u.feed.copy(data = u.feed.data?.let { d -> d.copy(needPeople = d.needPeople.map { if (it.id == id) f(it) else it }) }))
    }
    override fun patchCommunity(id: String, f: (CommunitySummary) -> CommunitySummary) = _ui.update { u ->
        u.copy(feed = u.feed.copy(data = u.feed.data?.let { d -> d.copy(communities = d.communities.map { if (it.id == id) f(it) else it }) }))
    }
}

// ================================================================== See all
data class SeeAllUi(
    val section: HomeSection,
    val events: List<EventSummary> = emptyList(),
    val activities: List<ActivitySummary> = emptyList(),
    val communities: List<CommunitySummary> = emptyList(),
    val places: List<Place> = emptyList(),
    val loading: Boolean = true,
    val endReached: Boolean = false,
    val error: String? = null,
    val isDemo: Boolean = false,
    val isPremium: Boolean = false,
)

@HiltViewModel
class SeeAllViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val discovery: DiscoveryRepository,
    private val locations: LocationRepository,
    private val auth: AuthRepository,
    private val premium: PremiumRepository,
    events: EventRepository, activities: ActivityRepository, communities: CommunityRepository, analytics: Analytics,
) : FeedActionsViewModel(events, activities, communities, analytics) {
    private val route = handle.toRoute<SeeAllRoute>()
    private val _ui = MutableStateFlow(SeeAllUi(HomeSection.valueOf(route.section), isDemo = auth.isDemo, isPremium = premium.isPremium))
    val ui: StateFlow<SeeAllUi> = _ui
    private var page = 0
    private var busy = false

    init { loadMore() }

    fun loadMore() {
        if (busy || _ui.value.endReached) return
        busy = true
        viewModelScope.launch {
            val loc = locations.current(); val radius = locations.radiusKm.first()
            val cats = route.category?.let { setOf(it) } ?: emptySet()
            val q = DiscoveryQuery(loc.point, radius, categories = cats)
            val offset = page * 20
            runCatching {
                when (_ui.value.section) {
                    HomeSection.TODAY -> discovery.events(q.copy(time = TimeWindow.TODAY), offset).let { l -> _ui.update { it.copy(events = it.events + l) }; l.size }
                    HomeSection.NEAR -> discovery.events(q, offset, "distance").let { l -> _ui.update { it.copy(events = it.events + l) }; l.size }
                    HomeSection.TRENDING -> discovery.events(q.copy(radiusKm = maxOf(radius, 25)), offset, "trending").let { l -> _ui.update { it.copy(events = it.events + l) }; l.size }
                    HomeSection.WEEKEND -> discovery.events(q.copy(time = TimeWindow.WEEKEND), offset).let { l -> _ui.update { it.copy(events = it.events + l) }; l.size }
                    HomeSection.RECOMMENDED -> {
                        val interests = auth.profile?.interests.orEmpty().flatMap { Categories.expand(it) }.toSet()
                        discovery.events(q.copy(categories = cats.ifEmpty { interests }), offset, "popular").let { l -> _ui.update { it.copy(events = it.events + l) }; l.size }
                    }
                    HomeSection.NEED_PEOPLE -> discovery.activities(q.copy(needsPeople = true), offset).let { l -> _ui.update { it.copy(activities = it.activities + l) }; l.size }
                    HomeSection.COMMUNITIES -> discovery.communities(loc.point, maxOf(radius, 25), cats, offset = offset).let { l -> _ui.update { it.copy(communities = it.communities + l) }; l.size }
                    HomeSection.PLACES -> if (page == 0) discovery.places(loc.point, radius).let { l -> _ui.update { it.copy(places = l) }; 0 } else 0
                    HomeSection.FRIENDS -> if (page == 0) discovery.friendsEvents(loc.point)
                        .filter { cats.isEmpty() || cats.flatMap { c -> Categories.expand(c) }.contains(it.category) }
                        .let { l -> _ui.update { it.copy(events = l) }; 0 } else 0
                    HomeSection.ONLINE -> discovery.events(q.copy(online = OnlineMode.ONLY), offset).let { l -> _ui.update { it.copy(events = it.events + l) }; l.size }
                    HomeSection.TICKETED -> {
                        val tc = if (cats.isEmpty()) TICKETED_CATEGORIES else TICKETED_CATEGORIES.intersect(cats.flatMap { Categories.expand(it) }.toSet())
                        if (tc.isEmpty()) 0 else discovery.events(q.copy(radiusKm = maxOf(radius, 25), categories = tc), offset)
                            .let { l -> _ui.update { it.copy(events = it.events + l.filter { e -> e.isExternal }) }; l.size }
                    }
                }
            }.onSuccess { n -> page++; _ui.update { it.copy(loading = false, endReached = n < 20, error = null) } }
                .onFailure { e -> _ui.update { it.copy(loading = false, error = e.userMessage()) } }
            busy = false
        }
    }

    override fun patchEvent(id: String, f: (EventSummary) -> EventSummary) = _ui.update { u -> u.copy(events = u.events.map { if (it.id == id) f(it) else it }) }
    override fun patchActivity(id: String, f: (ActivitySummary) -> ActivitySummary) = _ui.update { u -> u.copy(activities = u.activities.map { if (it.id == id) f(it) else it }) }
    override fun patchCommunity(id: String, f: (CommunitySummary) -> CommunitySummary) = _ui.update { u -> u.copy(communities = u.communities.map { if (it.id == id) f(it) else it }) }
}

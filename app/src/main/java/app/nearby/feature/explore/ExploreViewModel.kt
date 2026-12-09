package app.nearby.feature.explore

import androidx.lifecycle.viewModelScope
import app.nearby.core.data.repository.*
import app.nearby.core.model.*
import app.nearby.feature.home.FeedActionsViewModel
import app.nearby.feature.home.UiEffect
import app.nearby.platform.Analytics
import app.nearby.platform.LocationProvider
import app.nearby.platform.LocationResult
import app.nearby.ui.userMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class Layer(val label: String) { EVENTS("Events"), ACTIVITIES("Activities"), COMMUNITIES("Communities"), PLACES("Places") }

/** Anything that can sit on the map. Coordinates are public venues/meeting places — never people. */
sealed interface MapItem {
    val id: String; val point: GeoPoint; val title: String
    data class Ev(val e: EventSummary) : MapItem { override val id = "e:${e.id}"; override val point = e.point; override val title = e.title }
    data class Act(val a: ActivitySummary) : MapItem { override val id = "a:${a.id}"; override val point = a.point; override val title = a.title }
    data class Comm(val c: CommunitySummary) : MapItem { override val id = "c:${c.id}"; override val point = GeoPoint(c.latitude!!, c.longitude!!); override val title = c.name }
    data class Pl(val p: Place) : MapItem { override val id = "p:${p.id}"; override val point = GeoPoint(p.latitude, p.longitude); override val title = p.name }
}

data class ExploreUi(
    val query: DiscoveryQuery? = null,
    val mapView: Boolean = true,
    val layers: Set<Layer> = setOf(Layer.EVENTS, Layer.ACTIVITIES, Layer.COMMUNITIES, Layer.PLACES),
    val events: List<EventSummary> = emptyList(),
    val activities: List<ActivitySummary> = emptyList(),
    val communities: List<CommunitySummary> = emptyList(),
    val places: List<Place> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val selected: MapItem? = null,
    val pendingCenter: GeoPoint? = null,     // camera moved: offer "Search this area"
    val locationLabel: String = "",
    val isDemo: Boolean = false,
    val isPremium: Boolean = false,
) {
    val items: List<MapItem> get() = buildList {
        if (Layer.EVENTS in layers) events.forEach { add(MapItem.Ev(it)) }
        if (Layer.ACTIVITIES in layers) activities.forEach { add(MapItem.Act(it)) }
        if (Layer.COMMUNITIES in layers) communities.filter { it.latitude != null && it.longitude != null }.forEach { add(MapItem.Comm(it)) }
        if (Layer.PLACES in layers) places.forEach { add(MapItem.Pl(it)) }
    }
    val premiumFiltersAvailable get() = isPremium
}

@HiltViewModel
class ExploreViewModel @Inject constructor(
    private val discovery: DiscoveryRepository,
    private val locations: LocationRepository,
    private val locationProvider: LocationProvider,
    private val premium: PremiumRepository,
    auth: AuthRepository,
    events: EventRepository, activities: ActivityRepository, communities: CommunityRepository, analytics: Analytics,
) : FeedActionsViewModel(events, activities, communities, analytics) {
    private val _ui = MutableStateFlow(ExploreUi(isDemo = auth.isDemo, isPremium = premium.isPremium))
    val ui: StateFlow<ExploreUi> = _ui
    private var job: Job? = null

    init {
        viewModelScope.launch {
            combine(locations.location, locations.radiusKm) { l, r -> (l ?: LocationRepository.DEFAULT) to r }.distinctUntilChanged().collect { (l, r) ->
                _ui.update { it.copy(query = (it.query ?: DiscoveryQuery(l.point)).copy(center = l.point, radiusKm = r), locationLabel = l.label) }
                load()
            }
        }
    }

    fun update(f: (DiscoveryQuery) -> DiscoveryQuery) { _ui.update { it.copy(query = it.query?.let(f), selected = null) }; load() }
    fun setRadius(km: Int) { viewModelScope.launch { locations.setRadius(km) } }
    fun toggleView() = _ui.update { it.copy(mapView = !it.mapView, selected = null) }     // filters live in `query`, so they survive
    fun toggleLayer(l: Layer) = _ui.update { u -> u.copy(layers = if (l in u.layers && u.layers.size > 1) u.layers - l else u.layers + l, selected = null) }
    fun select(item: MapItem?) = _ui.update { it.copy(selected = item) }
    fun cameraMoved(center: GeoPoint) {
        val q = _ui.value.query ?: return
        if (Geo.distanceMeters(center, q.center) > q.radiusKm * 300.0) _ui.update { it.copy(pendingCenter = center) }
    }
    fun searchThisArea() { val c = _ui.value.pendingCenter ?: return; _ui.update { it.copy(pendingCenter = null) }; update { it.copy(center = c) } }

    fun recenter() = viewModelScope.launch {
        when (val r = locationProvider.current()) {
            is LocationResult.Found -> { locations.set(r.location); _ui.update { it.copy(pendingCenter = null) } }
            LocationResult.NoPermission -> _effects.emit(UiEffect.Snack("Allow location access to recenter, or choose a city on Home."))
            LocationResult.Unavailable -> _effects.emit(UiEffect.Snack("Location unavailable right now."))
        }
    }

    fun load() {
        val q = _ui.value.query ?: return
        job?.cancel()
        job = viewModelScope.launch {
            _ui.update { it.copy(loading = true, error = null) }
            runCatching {
                val ev = async { discovery.events(q) }
                val act = async { discovery.activities(q) }
                val com = async { discovery.communities(q.center, q.radiusKm, q.categories) }
                val pl = async { runCatching { discovery.places(q.center, q.radiusKm.coerceAtMost(10)) }.getOrDefault(emptyList()) }
                val evs = ev.await()
                _ui.update { it.copy(events = evs, activities = act.await(), communities = com.await(), places = pl.await(), loading = false) }
            }.onFailure { e -> _ui.update { it.copy(loading = false, error = e.userMessage()) } }
        }
    }

    override fun patchEvent(id: String, f: (EventSummary) -> EventSummary) = _ui.update { u ->
        u.copy(events = u.events.map { if (it.id == id) f(it) else it }, selected = (u.selected as? MapItem.Ev)?.takeIf { it.e.id == id }?.let { MapItem.Ev(f(it.e)) } ?: u.selected)
    }
    override fun patchActivity(id: String, f: (ActivitySummary) -> ActivitySummary) = _ui.update { u ->
        u.copy(activities = u.activities.map { if (it.id == id) f(it) else it }, selected = (u.selected as? MapItem.Act)?.takeIf { it.a.id == id }?.let { MapItem.Act(f(it.a)) } ?: u.selected)
    }
    override fun patchCommunity(id: String, f: (CommunitySummary) -> CommunitySummary) = _ui.update { u ->
        u.copy(communities = u.communities.map { if (it.id == id) f(it) else it }, selected = (u.selected as? MapItem.Comm)?.takeIf { it.c.id == id }?.let { MapItem.Comm(f(it.c)) } ?: u.selected)
    }
}

package app.nearby.feature.explore

import com.baniantree.lang.asTyped
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.nearby.BuildConfig
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyIcons
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.feature.home.HandleEffects
import app.nearby.navigation.*
import app.nearby.platform.Links
import app.nearby.ui.DemoModeBanner
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.clustering.ClusterItem
import com.google.maps.android.compose.*
import com.google.maps.android.compose.clustering.Clustering
import kotlin.math.cos
import kotlin.math.ln

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(navigate: (Any) -> Unit, snackbar: SnackbarHostState, vm: ExploreViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    var filters by remember { mutableStateOf(false) }
    HandleEffects(vm.effects, snackbar, navigate)
    val q = ui.query ?: return

    Box(Modifier.fillMaxSize().background(c.background)) {
        if (ui.mapView) {
            if (BuildConfig.HAS_MAPS_KEY) GoogleMapLayer(ui, q, vm) else RadarMap(ui, q, vm)
        } else {
            ExploreList(ui, vm, navigate)
        }

        // ---- top controls
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(top = Spacing.sm)) {
            Row(Modifier.padding(horizontal = Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
                SearchField("", {}, "Search ${ui.locationLabel.ifBlank { "nearby" }}", Modifier.weight(1f).shadow(8.dp, Radius.button), onClick = { navigate(SearchRoute()) })
                Spacer(Modifier.width(Spacing.sm))
                IconCircleButton(if (ui.mapView) Icons.Outlined.ViewList else Icons.Outlined.Map, if (ui.mapView) "Show list" else "Show map", vm::toggleView,
                    size = 52.dp, background = c.surface)
            }
            LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter, vertical = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { NearbyChip(if (q.activeFilterCount > 0) "Filters · ${q.activeFilterCount}" else "Filters", q.activeFilterCount > 0, { filters = true }, icon = Icons.Outlined.Tune) }
                item { RadiusChip(q.radiusKm, vm::setRadius) }
                items(listOf(TimeWindow.TODAY, TimeWindow.TOMORROW, TimeWindow.WEEKEND, TimeWindow.WEEK)) { w ->
                    NearbyChip(w.label, q.time == w, { vm.update { it.copy(time = if (it.time == w) TimeWindow.ANY else w) } })
                }
                item { NearbyChip("Free", q.price == PriceFilter.FREE, { vm.update { it.copy(price = if (it.price == PriceFilter.FREE) PriceFilter.ANY else PriceFilter.FREE) } }) }
                items(Layer.entries) { l -> NearbyChip(l.label, l in ui.layers, { vm.toggleLayer(l) }) }
            }
            if (ui.isDemo) DemoModeBanner()
            if (!BuildConfig.HAS_MAPS_KEY && ui.mapView) InlineBanner("Approximate radar view — add a Google Maps key to show the full map.", Icons.Outlined.Radar,
                Modifier.padding(horizontal = Spacing.gutter, vertical = 4.dp), tone = BadgeTone.Accent)
            AnimatedVisibility(ui.pendingCenter != null && ui.mapView, Modifier.align(Alignment.CenterHorizontally)) {
                NearbyButton("Search this area", vm::searchThisArea, Modifier.padding(top = Spacing.sm).shadow(8.dp, Radius.button), icon = Icons.Outlined.Refresh, compact = true)
            }
        }

        if (ui.mapView) {
            Column(Modifier.align(Alignment.BottomEnd).padding(end = Spacing.gutter, bottom = if (ui.selected != null) 280.dp else 120.dp)) {
                IconCircleButton(Icons.Outlined.MyLocation, "Recenter on my location", vm::recenter, size = 52.dp, background = c.surface, tint = c.accent)
            }
            if (ui.loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding(), color = c.accent)
            AnimatedVisibility(ui.selected != null, Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it }, exit = slideOutVertically { it }) {
                ui.selected?.let { MarkerPreview(it, vm, navigate) }
            }
            if (!ui.loading && ui.items.isEmpty() && ui.error == null) {
                Box(Modifier.align(Alignment.Center).padding(Spacing.xl).clip(Radius.card).background(c.surface)) {
                    EmptyState(Icons.Outlined.TravelExplore, "Nothing in this area", "Try a wider radius or fewer filters.", actionLabel = "Widen to 25 km") { vm.setRadius(25) }
                }
            }
            if (ui.error != null) Box(Modifier.align(Alignment.Center).padding(Spacing.xl).clip(Radius.card).background(c.surface)) { ErrorState(ui.error!!, vm::load) }
        }
    }
    if (filters) FilterSheet(q, ui, onDismiss = { filters = false }, onApply = { nq -> vm.update { nq }; filters = false }, vm = vm, navigate = navigate)
}

@Composable
private fun RadiusChip(km: Int, onSet: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        NearbyChip("$km km", true, { open = true }, icon = Icons.Outlined.Radar, trailingIcon = Icons.Outlined.ExpandMore)
        DropdownMenu(open, { open = false }, containerColor = NearbyTheme.colors.surface) {
            Geo.radiusOptionsKm.forEach { r -> DropdownMenuItem(text = { Text("$r km", fontWeight = if (r == km) androidx.compose.ui.text.font.FontWeight.Bold else null) }, onClick = { onSet(r); open = false }) }
        }
    }
}

// ---------------------------------------------------------------- Google Map with clustering
private data class Pin(val item: MapItem) : ClusterItem {
    override val position: LatLng get() = LatLng(item.point.latitude, item.point.longitude)
    override val title: String get() = item.title
    override val snippet: String? get() = null
    override val zIndex: Float get() = 0f
}

private fun zoomFor(radiusKm: Int): Float = (14.5 - ln(radiusKm.toDouble()) / ln(2.0)).toFloat().coerceIn(7f, 16f)

@OptIn(MapsComposeExperimentalApi::class)
@Composable
private fun GoogleMapLayer(ui: ExploreUi, q: DiscoveryQuery, vm: ExploreViewModel) {
    val c = NearbyTheme.colors
    val camera = rememberCameraPositionState { position = CameraPosition.fromLatLngZoom(LatLng(q.center.latitude, q.center.longitude), zoomFor(q.radiusKm)) }
    LaunchedEffect(q.center, q.radiusKm) { camera.animate(CameraUpdateFactory.newLatLngZoom(LatLng(q.center.latitude, q.center.longitude), zoomFor(q.radiusKm))) }
    LaunchedEffect(camera.isMoving) { if (!camera.isMoving) camera.position.target.let { vm.cameraMoved(GeoPoint(it.latitude, it.longitude)) } }
    val pins = remember(ui.items) { ui.items.map { Pin(it) } }
    GoogleMap(
        modifier = Modifier.fillMaxSize(),
        cameraPositionState = camera,
        properties = MapProperties(isMyLocationEnabled = false, mapStyleOptions = if (c.isDark) com.google.android.gms.maps.model.MapStyleOptions(DARK_STYLE) else null),
        uiSettings = MapUiSettings(zoomControlsEnabled = false, myLocationButtonEnabled = false, mapToolbarEnabled = false),
        contentPadding = PaddingValues(top = 140.dp, bottom = 96.dp),
        onMapClick = { vm.select(null) },
    ) {
        // Search radius ring around the (approximate) browse point — never another user's position.
        Circle(center = LatLng(q.center.latitude, q.center.longitude), radius = q.radiusKm * 1000.0, strokeColor = c.accent, strokeWidth = 3f, fillColor = c.accent.copy(alpha = 0.06f))
        Clustering(
            items = pins,
            onClusterClick = { cl -> camera.move(CameraUpdateFactory.zoomIn()); false },
            onClusterItemClick = { vm.select(it.item); true },
            clusterContent = { cl -> Box(Modifier.size(44.dp).clip(CircleShape).background(c.accent).border(3.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
                Text("${cl.size}", color = Color.White, style = NearbyTheme.type.label) } },
            clusterItemContent = { pin -> MarkerBubble(pin.item, selected = ui.selected?.id == pin.item.id) },
        )
    }
}

@Composable
private fun MarkerBubble(item: MapItem, selected: Boolean) {
    val (icon, color) = when (item) {
        is MapItem.Ev -> NearbyIcons.category(item.e.category) to NearbyTheme.colors.accent
        is MapItem.Act -> NearbyIcons.category(item.a.category) to NearbyTheme.colors.success
        is MapItem.Comm -> Icons.Outlined.Groups to NearbyTheme.colors.accentSecondary
        is MapItem.Pl -> Icons.Outlined.Storefront to NearbyTheme.colors.warning
    }
    Box(Modifier.size(if (selected) 46.dp else 38.dp).clip(CircleShape).background(color).border(3.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, item.title, tint = Color.White, modifier = Modifier.size(if (selected) 24.dp else 20.dp))
    }
}

// ---------------------------------------------------------------- fallback radar (no Maps key / offline)
@Composable
private fun RadarMap(ui: ExploreUi, q: DiscoveryQuery, vm: ExploreViewModel) {
    val c = NearbyTheme.colors
    val items = ui.items
    var size by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }
    fun project(p: GeoPoint, w: Float, h: Float): Offset {
        val r = minOf(w, h) * 0.42f
        val dxKm = (p.longitude - q.center.longitude) * 111.0 * cos(Math.toRadians(q.center.latitude))
        val dyKm = (p.latitude - q.center.latitude) * 111.0
        return Offset(w / 2 + (dxKm / q.radiusKm * r).toFloat(), h * 0.55f - (dyKm / q.radiusKm * r).toFloat())
    }
    Box(Modifier.fillMaxSize().background(c.background)) {
        Canvas(Modifier.fillMaxSize().pointerInput(items) {
            detectTapGestures { tap ->
                val hit = items.minByOrNull { (project(it.point, size.width, size.height) - tap).getDistance() }
                vm.select(hit?.takeIf { (project(it.point, size.width, size.height) - tap).getDistance() < 60f })
            }
        }) {
            size = this.size
            val center = Offset(this.size.width / 2, this.size.height * 0.55f)
            val r = minOf(this.size.width, this.size.height) * 0.42f
            listOf(1f, 0.66f, 0.33f).forEach { f -> drawCircle(c.border, r * f, center, style = Stroke(1.5f)) }
            drawCircle(c.accent.copy(alpha = 0.06f), r, center)
            drawCircle(c.accent, 10f, center)
            items.forEach { item ->
                val o = project(item.point, this.size.width, this.size.height)
                val color = when (item) { is MapItem.Ev -> c.accent; is MapItem.Act -> c.success; is MapItem.Comm -> c.accentSecondary; is MapItem.Pl -> c.warning }
                drawCircle(Color.White, if (ui.selected?.id == item.id) 20f else 15f, o)
                drawCircle(color, if (ui.selected?.id == item.id) 16f else 11f, o)
            }
        }
        Text("${q.radiusKm} km", style = NearbyTheme.type.labelSmall, color = c.textTertiary, modifier = Modifier.align(Alignment.Center).offset(y = 120.dp))
    }
}

// ---------------------------------------------------------------- marker preview sheet
@Composable
private fun MarkerPreview(item: MapItem, vm: ExploreViewModel, navigate: (Any) -> Unit) {
    val c = NearbyTheme.colors
    val context = LocalContext.current
    Box(Modifier.fillMaxWidth().padding(Spacing.gutter).padding(bottom = 96.dp)) {
        when (item) {
            is MapItem.Ev -> EventRowCard(item.e, { navigate(EventDetailRoute(item.e.id)) }, { vm.toggleSave(item.e) }, Modifier.shadow(12.dp, Radius.cardSmall))
            is MapItem.Act -> ActivityCard(item.a, { navigate(ActivityDetailRoute(item.a.id)) }, { vm.joinActivity(item.a) }, Modifier.fillMaxWidth().shadow(12.dp, Radius.card), width = androidx.compose.ui.unit.Dp.Unspecified)
            is MapItem.Comm -> CommunityCard(item.c, { navigate(CommunityDetailRoute(item.c.id)) }, { vm.joinCommunity(item.c) }, Modifier.fillMaxWidth().shadow(12.dp, Radius.card), width = androidx.compose.ui.unit.Dp.Unspecified)
            is MapItem.Pl -> Row(Modifier.fillMaxWidth().shadow(12.dp, Radius.card).clip(Radius.card).background(c.surface).padding(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(asTyped(item.p.name), style = NearbyTheme.type.titleSmall)
                    Text(listOfNotNull(item.p.address, Geo.formatKm(item.p.distanceKm)).joinToString(" · "), style = NearbyTheme.type.bodySmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (item.p.attribution != null) Text(item.p.attribution!!, style = NearbyTheme.type.labelSmall, color = c.textTertiary)
                }
                NearbyButton("Directions", { Links.directions(context, item.point, item.p.name) }, compact = true, icon = Icons.Outlined.Directions)
            }
        }
    }
}

// ---------------------------------------------------------------- list view
@Composable
private fun ExploreList(ui: ExploreUi, vm: ExploreViewModel, navigate: (Any) -> Unit) {
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Spacing.gutter, 190.dp, Spacing.gutter, 120.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (ui.loading) items(5) { SkeletonRow() }
        if (ui.error != null) item { ErrorState(ui.error!!, vm::load) }
        val list = ui.items.sortedBy { Geo.distanceMeters(ui.query!!.center, it.point) }.let { l ->
            if (ui.query?.sort == SortOrder.SOONEST) l.sortedBy { (it as? MapItem.Ev)?.e?.startTime ?: (it as? MapItem.Act)?.a?.startTime ?: java.time.Instant.MAX } else l
        }
        if (!ui.loading && list.isEmpty() && ui.error == null) item {
            EmptyState(Icons.Outlined.SearchOff, "No results with these filters", "Your filters are kept when you switch between map and list.", actionLabel = "Clear filters") {
                vm.update { DiscoveryQuery(it.center, it.radiusKm) }
            }
        }
        items(list, key = { it.id }) { item ->
            when (item) {
                is MapItem.Ev -> EventRowCard(item.e, { navigate(EventDetailRoute(item.e.id)) }, { vm.toggleSave(item.e) })
                is MapItem.Act -> ActivityCard(item.a, { navigate(ActivityDetailRoute(item.a.id)) }, { vm.joinActivity(item.a) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified)
                is MapItem.Comm -> CommunityCard(item.c, { navigate(CommunityDetailRoute(item.c.id)) }, { vm.joinCommunity(item.c) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified)
                is MapItem.Pl -> PlaceCard(item.p, { Links.directions(context, item.point, item.p.name) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified)
            }
        }
    }
}

// ---------------------------------------------------------------- filters
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(q: DiscoveryQuery, ui: ExploreUi, onDismiss: () -> Unit, onApply: (DiscoveryQuery) -> Unit, vm: ExploreViewModel, navigate: (Any) -> Unit) {
    var draft by remember { mutableStateOf(q) }
    val c = NearbyTheme.colors
    NearbyBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = Spacing.lg).heightIn(max = 620.dp).verticalScrollable()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Filters", style = NearbyTheme.type.title, modifier = Modifier.weight(1f))
                TextButton(onClick = { draft = DiscoveryQuery(q.center, q.radiusKm) }) { Text("Reset", color = c.accent) }
            }
            FilterGroup("When") { TimeWindow.entries.forEach { w -> NearbyChip(w.label, draft.time == w, { draft = draft.copy(time = w) }) } }
            FilterGroup("Price") {
                NearbyChip("Any", draft.price == PriceFilter.ANY, { draft = draft.copy(price = PriceFilter.ANY) })
                NearbyChip("Free events", draft.price == PriceFilter.FREE, { draft = draft.copy(price = PriceFilter.FREE) })
                NearbyChip("Paid events", draft.price == PriceFilter.PAID, { draft = draft.copy(price = PriceFilter.PAID) })
            }
            FilterGroup("Categories") {
                listOf("sports", "music", "food", "travel", "outdoors", "technology", "networking", "art", "education", "fitness").forEach { slug ->
                    NearbyChip(Categories.of(slug).label, slug in draft.categories, {
                        draft = draft.copy(categories = if (slug in draft.categories) draft.categories - slug else draft.categories + slug)
                    }, icon = NearbyIcons.category(slug))
                }
            }
            FilterGroup("More") {
                NearbyChip("Family-friendly", draft.familyFriendly, { draft = draft.copy(familyFriendly = !draft.familyFriendly) }, icon = Icons.Outlined.FamilyRestroom)
                NearbyChip("Friends going", draft.friendsGoingOnly, {
                    if (ui.premiumFiltersAvailable) draft = draft.copy(friendsGoingOnly = !draft.friendsGoingOnly) else navigate(PremiumRoute("Friends-going is a Premium filter"))
                }, icon = Icons.Outlined.Diversity3, locked = !ui.premiumFiltersAvailable)
            }
            FilterGroup("Sort by") { SortOrder.entries.forEach { s -> NearbyChip(s.label, draft.sort == s, { draft = draft.copy(sort = s) }) } }
            Spacer(Modifier.height(Spacing.md))
            NearbyButton("Show results", { onApply(draft) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Modifier.verticalScrollable() = this.verticalScroll(androidx.compose.foundation.rememberScrollState())

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterGroup(title: String, content: @Composable FlowRowScope.() -> Unit) {
    Spacer(Modifier.height(Spacing.md))
    Text(title, style = NearbyTheme.type.label, color = NearbyTheme.colors.textSecondary)
    Spacer(Modifier.height(Spacing.sm))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

private const val DARK_STYLE = """[{"elementType":"geometry","stylers":[{"color":"#1b1d23"}]},{"elementType":"labels.text.fill","stylers":[{"color":"#a1a1aa"}]},
{"elementType":"labels.text.stroke","stylers":[{"color":"#101114"}]},{"featureType":"road","elementType":"geometry","stylers":[{"color":"#2a2d35"}]},
{"featureType":"water","elementType":"geometry","stylers":[{"color":"#0e1626"}]},{"featureType":"poi","elementType":"geometry","stylers":[{"color":"#23262e"}]},
{"featureType":"poi.park","elementType":"geometry","stylers":[{"color":"#16261f"}]},{"featureType":"transit","stylers":[{"visibility":"off"}]}]"""

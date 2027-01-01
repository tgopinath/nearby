package app.nearby.feature.home

import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.nearby.core.data.repository.HomeFeed
import app.nearby.core.data.repository.HomeSection
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.feature.onboarding.BrandMark
import app.nearby.navigation.*
import app.nearby.platform.Links
import app.nearby.ui.DemoModeBanner
import app.nearby.ui.NearbyScaffold
import kotlinx.coroutines.flow.SharedFlow

/** Collects one-shot effects into a snackbar / navigation / external link. */
@Composable
fun HandleEffects(effects: SharedFlow<UiEffect>, snackbar: SnackbarHostState, navigate: (Any) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(effects) {
        effects.collect { e ->
            when (e) {
                is UiEffect.Snack -> if (snackbar.showSnackbar(tr(e.message), tr(e.action), duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) e.onAction?.invoke()
                is UiEffect.OpenUrl -> Links.openExternal(context, e.url)
                is UiEffect.Navigate -> navigate(e.route)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(navigate: (Any) -> Unit, snackbar: SnackbarHostState, isPremium: Boolean, vm: HomeViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val profile by vm.profile.collectAsState()
    val c = NearbyTheme.colors
    var locationSheet by remember { mutableStateOf(false) }
    HandleEffects(vm.effects, snackbar, navigate)
    val listState = rememberLazyListState()

    PullToRefreshBox(isRefreshing = ui.feed.refreshing, onRefresh = { vm.load() }, modifier = Modifier.fillMaxSize().background(c.background)) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp)) {
            item(key = "header") {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Spacing.gutter, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    BrandMark(36.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f).clip(Radius.badge).clickable { locationSheet = true }.padding(4.dp)) {
                        Text("Nearby", style = NearbyTheme.type.labelSmall, color = c.textSecondary)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (ui.location?.isFromDevice == true) Icons.Outlined.MyLocation else Icons.Outlined.Place, null, tint = c.accentSecondary, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(ui.location?.label ?: "Choose location", style = NearbyTheme.type.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                            Icon(Icons.Outlined.ExpandMore, "Change location", tint = c.textSecondary)
                        }
                    }
                    IconCircleButton(Icons.Outlined.Notifications, "Notifications", { navigate(NotificationsRoute) }, badge = ui.unread)
                    Spacer(Modifier.width(Spacing.sm))
                    Box(Modifier.clip(androidx.compose.foundation.shape.CircleShape).clickable { navigate(ProfileTab) }) {
                        Avatar(profile?.avatarUrl, profile?.fullName ?: "You", 40.dp)
                    }
                }
            }
            item(key = "search") {
                SearchField("", {}, "Find events, activities and people near you", Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm),
                    onClick = { navigate(SearchRoute()) })
            }
            item(key = "chips") {
                LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = Spacing.sm)) {
                    items(Categories.homeChips, key = { it.second }) { (slug, label) ->
                        NearbyChip(label, ui.category == slug, { vm.selectCategory(slug) }, icon = slug?.let { app.nearby.core.designsystem.theme.NearbyIcons.category(it) })
                    }
                }
            }
            if (ui.isDemo) item(key = "demo") { DemoModeBanner(Modifier.padding(vertical = Spacing.sm)) }

            val feed = ui.feed.data
            when {
                ui.feed.showSkeleton -> item(key = "skeleton") { HomeSkeleton() }
                ui.feed.showError -> item(key = "error") {
                    ErrorState(ui.feed.error?.message ?: "", { vm.load() }, Modifier.padding(top = 48.dp), offline = ui.feed.error?.isOffline == true)
                }
                feed != null && feed.isEmpty -> item(key = "empty") {
                    EmptyState(Icons.Outlined.TravelExplore, "Nothing nearby yet",
                        "Be the first — create an event or post an activity, or widen your search radius in Explore.",
                        Modifier.padding(top = 32.dp), "Create something") { navigate(CreateTab) }
                }
                feed != null -> {
                    if (ui.feed.error?.isOffline == true) item(key = "offline") {
                        InlineBanner("You're offline — showing what we saved earlier.", Icons.Outlined.WifiOff, Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm))
                    }
                    eventSection(HomeSection.TODAY, feed.today, ui.category, vm, navigate, "Starts soon")
                    eventSection(HomeSection.NEAR, feed.nearYou, ui.category, vm, navigate, "Within ${ui.radiusKm} km")
                    eventSection(HomeSection.FRIENDS, feed.friends, ui.category, vm, navigate, "People you follow are going")
                    if (feed.needPeople.isNotEmpty()) {
                        item(key = "need-h") { SectionHeader(HomeSection.NEED_PEOPLE.title, Modifier.padding(top = Spacing.lg, bottom = Spacing.sm), "Spots open right now") {
                            navigate(SeeAllRoute(HomeSection.NEED_PEOPLE.name, ui.category)) } }
                        item(key = "need") {
                            LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(feed.needPeople, key = { it.id }) { a -> ActivityCard(a, { navigate(ActivityDetailRoute(a.id)) }, { vm.joinActivity(a) }) }
                            }
                        }
                    }
                    eventSection(HomeSection.TRENDING, feed.trending, ui.category, vm, navigate, "Popular with people near you")
                    eventSection(HomeSection.WEEKEND, feed.weekend, ui.category, vm, navigate, null)
                    eventSection(HomeSection.ONLINE, feed.online, ui.category, vm, navigate, "Join from anywhere")
                    eventSection(HomeSection.TICKETED, feed.ticketed, ui.category, vm, navigate, "Listed by ticket sites · book on their official page")
                    if (feed.communities.isNotEmpty()) {
                        item(key = "comm-h") { SectionHeader(HomeSection.COMMUNITIES.title, Modifier.padding(top = Spacing.lg, bottom = Spacing.sm), "Groups that meet near you") {
                            navigate(SeeAllRoute(HomeSection.COMMUNITIES.name, ui.category)) } }
                        item(key = "comm") {
                            LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(feed.communities, key = { it.id }) { cm -> CommunityCard(cm, { navigate(CommunityDetailRoute(cm.id)) }, { vm.joinCommunity(cm) }) }
                            }
                        }
                    }
                    if (feed.places.isNotEmpty()) {
                        item(key = "places-h") { SectionHeader(HomeSection.PLACES.title, Modifier.padding(top = Spacing.lg, bottom = Spacing.sm), "Venues with things going on") {
                            navigate(SeeAllRoute(HomeSection.PLACES.name)) } }
                        item(key = "places") {
                            val context = LocalContext.current
                            LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(feed.places, key = { it.id }) { p -> PlaceCard(p, { Links.directions(context, GeoPoint(p.latitude, p.longitude), p.name) }) }
                            }
                        }
                    }
                    if (feed.recommended.isNotEmpty()) {
                        item(key = "rec-h") { SectionHeader(HomeSection.RECOMMENDED.title, Modifier.padding(top = Spacing.lg, bottom = Spacing.sm),
                            if (feed.reasons.isEmpty()) "Based on your interests" else "From what you join, save and follow. Worked out on your phone.") {
                            navigate(SeeAllRoute(HomeSection.RECOMMENDED.name, ui.category)) } }
                        items(feed.recommended, key = { "rec-${it.id}" }) { e ->
                            EventRowCard(e, { navigate(EventDetailRoute(e.id)) }, { vm.toggleSave(e) }, Modifier.padding(horizontal = Spacing.gutter, vertical = 6.dp), feed.reasons[e.id])
                        }
                    }
                }
            }
        }
    }
    if (locationSheet) LocationSheet(ui.location, ui.locating, onDismiss = { locationSheet = false }, onUseCurrent = { vm.useCurrentLocation(); locationSheet = false },
        onChooseCity = { locationSheet = false; navigate(ManualCity(fromSettings = true)) })
}

private fun androidx.compose.foundation.lazy.LazyListScope.eventSection(
    section: HomeSection, list: List<EventSummary>, category: String?, vm: HomeViewModel, navigate: (Any) -> Unit, subtitle: String?,
) {
    if (list.isEmpty()) return
    item(key = "${section.name}-h") {
        SectionHeader(section.title, Modifier.padding(top = Spacing.lg, bottom = Spacing.sm), subtitle) { navigate(SeeAllRoute(section.name, category)) }
    }
    item(key = section.name) {
        LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(list, key = { it.id }) { e -> EventCard(e, { navigate(EventDetailRoute(e.id)) }, { vm.toggleSave(e) }, { vm.joinEvent(e) }) }
        }
    }
}

@Composable
private fun HomeSkeleton() {
    Column {
        repeat(2) {
            Spacer(Modifier.height(Spacing.lg))
            Shimmer(Modifier.padding(horizontal = Spacing.gutter).width(180.dp).height(20.dp).clip(Radius.badge))
            Spacer(Modifier.height(Spacing.md))
            Row(Modifier.padding(horizontal = Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(12.dp)) { SkeletonCard(); SkeletonCard() }
        }
    }
}

@Composable
fun LocationSheet(current: BrowseLocation?, locating: Boolean, onDismiss: () -> Unit, onUseCurrent: () -> Unit, onChooseCity: () -> Unit) {
    val c = NearbyTheme.colors
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { g -> if (g.values.any { it }) onUseCurrent() else onChooseCity() }
    NearbyBottomSheet(onDismiss) {
        Text("Browsing near", style = NearbyTheme.type.title, modifier = Modifier.padding(horizontal = Spacing.lg))
        Text(current?.label ?: "—", style = NearbyTheme.type.body, color = c.textSecondary, modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 4.dp))
        Spacer(Modifier.height(Spacing.sm))
        SheetAction(Icons.Outlined.MyLocation, if (locating) "Finding you…" else "Use my current location", {
            launcher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }, subtitle = "Approximate, only while the app is open")
        SheetAction(Icons.Outlined.LocationCity, "Choose a city or area", onChooseCity)
    }
}

// ================================================================== See all
@Composable
fun SeeAllScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: SeeAllViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    HandleEffects(vm.effects, snackbar, navigate)
    val state = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= state.layoutInfo.totalItemsCount - 4 } ?: false } }
    LaunchedEffect(nearEnd) { if (nearEnd) vm.loadMore() }
    NearbyScaffold(ui.section.title, onBack, snackbar = snackbar) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), state = state, contentPadding = PaddingValues(Spacing.gutter, 0.dp, Spacing.gutter, 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (ui.isDemo) item { DemoModeBanner(Modifier.padding(bottom = 4.dp)) }
            items(ui.events, key = { it.id }) { e -> EventRowCard(e, { navigate(EventDetailRoute(e.id)) }, { vm.toggleSave(e) }) }
            items(ui.activities, key = { it.id }) { a -> ActivityCard(a, { navigate(ActivityDetailRoute(a.id)) }, { vm.joinActivity(a) }, width = androidx.compose.ui.unit.Dp.Unspecified, modifier = Modifier.fillMaxWidth()) }
            items(ui.communities, key = { it.id }) { cm -> CommunityCard(cm, { navigate(CommunityDetailRoute(cm.id)) }, { vm.joinCommunity(cm) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified) }
            items(ui.places, key = { it.id }) { p -> PlaceCard(p, { Links.directions(context, GeoPoint(p.latitude, p.longitude), p.name) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified) }
            if (ui.loading) items(4) { SkeletonRow() }
            val empty = !ui.loading && ui.events.isEmpty() && ui.activities.isEmpty() && ui.communities.isEmpty() && ui.places.isEmpty()
            if (empty && ui.error == null) item { EmptyState(Icons.Outlined.SearchOff, "Nothing here yet", "Try another category or a wider radius in Explore.") }
            if (ui.error != null) item { ErrorState(ui.error!!, vm::loadMore) }
        }
    }
}

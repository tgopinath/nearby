package app.nearby.feature.search

import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import app.nearby.core.data.repository.*
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyIcons
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.navigation.*
import app.nearby.platform.*
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

// ================================================================== global search
data class SearchUi(val query: String = "", val type: String? = null, val category: String? = null, val time: TimeWindow = TimeWindow.ANY,
                    val sortByDistance: Boolean = false, val results: List<SearchResult> = emptyList(), val loading: Boolean = false,
                    val error: String? = null, val searched: Boolean = false, val popular: List<String> = emptyList())

@HiltViewModel
class SearchViewModel @Inject constructor(handle: SavedStateHandle, private val discovery: DiscoveryRepository, private val locations: LocationRepository,
                                          private val analytics: Analytics) : ViewModel() {
    private val _ui = MutableStateFlow(SearchUi(query = handle.toRoute<SearchRoute>().query))
    val ui: StateFlow<SearchUi> = _ui
    val recent = discovery.recentSearches.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private var job: Job? = null
    init {
        viewModelScope.launch { _ui.update { it.copy(popular = discovery.popular()) } }
        if (_ui.value.query.isNotBlank()) search(debounce = false)
    }
    fun setQuery(q: String) { _ui.update { it.copy(query = q) }; search() }
    fun setType(t: String?) { _ui.update { it.copy(type = t) }; search(false) }
    fun setCategory(c: String?) { _ui.update { it.copy(category = c) }; search(false) }
    fun setTime(t: TimeWindow) { _ui.update { it.copy(time = t) }; search(false) }
    fun toggleDistance() = _ui.update { it.copy(sortByDistance = !it.sortByDistance) }
    fun clearRecent() = viewModelScope.launch { discovery.clearRecent() }
    fun commit() = viewModelScope.launch { discovery.addRecent(_ui.value.query) }

    fun search(debounce: Boolean = true) {
        job?.cancel()
        val u = _ui.value
        if (u.query.trim().length < 2) { _ui.update { it.copy(results = emptyList(), searched = false, loading = false) }; return }
        job = viewModelScope.launch {
            if (debounce) delay(300)
            _ui.update { it.copy(loading = true, error = null) }
            val loc = locations.current()
            runCatching { discovery.search(u.query, loc.point, 50, u.type?.let { setOf(it) } ?: setOf("event", "activity", "community", "user", "place"), u.category, u.time) }
                .onSuccess { r -> _ui.update { it.copy(results = r, loading = false, searched = true) }; analytics.track("search_performed", mapOf("count" to r.size, "type" to (u.type ?: "all"))) }
                .onFailure { e -> _ui.update { it.copy(loading = false, error = e.userMessage(), searched = true) } }
        }
    }
}

@Composable
fun SearchScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: SearchViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val recent by vm.recent.collectAsState()
    val c = NearbyTheme.colors
    val context = LocalContext.current
    Scaffold(containerColor = c.background, topBar = {
        Row(Modifier.statusBarsPadding().padding(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            SearchField(ui.query, vm::setQuery, "Events, activities, people, places", Modifier.weight(1f), onSearch = { vm.commit(); vm.search(false) }, autoFocus = true)
        }
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf(null to "All", "event" to "Events", "activity" to "Activities", "community" to "Communities", "user" to "People", "place" to "Places")) { (t, l) ->
                        NearbyChip(l, ui.type == t, { vm.setType(t) })
                    }
                }
                LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { NearbyChip("Nearest first", ui.sortByDistance, vm::toggleDistance, icon = Icons.Outlined.NearMe) }
                    items(listOf(TimeWindow.TODAY, TimeWindow.WEEKEND, TimeWindow.WEEK)) { w -> NearbyChip(w.label, ui.time == w, { vm.setTime(if (ui.time == w) TimeWindow.ANY else w) }) }
                    items(Categories.homeChips.drop(1)) { (slug, label) -> NearbyChip(label, ui.category == slug, { vm.setCategory(if (ui.category == slug) null else slug) }) }
                }
            }
            if (ui.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter), color = c.accent) }
            if (!ui.searched) {
                if (recent.isNotEmpty()) {
                    item { Row(Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                        Text("Recent", style = NearbyTheme.type.label, modifier = Modifier.weight(1f)); TextButton(onClick = vm::clearRecent) { Text("Clear", color = c.accent) } } }
                    items(recent) { q -> SettingsRow(q, icon = Icons.Outlined.History, onClick = { vm.setQuery(q) }) }
                }
                if (ui.popular.isNotEmpty()) {
                    item { Text("Popular near you", style = NearbyTheme.type.label, modifier = Modifier.padding(Spacing.gutter)) }
                    items(ui.popular) { q -> SettingsRow(q, icon = Icons.Outlined.TrendingUp, onClick = { vm.setQuery(q) }) }
                }
            } else {
                val results = if (ui.sortByDistance) ui.results.sortedBy { it.distanceKm ?: 999.0 } else ui.results
                if (ui.error != null) item { ErrorState(ui.error!!, { vm.search(false) }) }
                else if (results.isEmpty() && !ui.loading) item {
                    EmptyState(Icons.Outlined.SearchOff, "No results for \"${ui.query}\"", "Check the spelling, try a broader word like \"running\", or remove filters.",
                        actionLabel = "Create an activity instead") { navigate(CreateActivityRoute()) }
                }
                items(results, key = { it.type + it.id }) { r ->
                    Row(Modifier.fillMaxWidth().clickable {
                        vm.commit()
                        when (r.type) {
                            "event" -> navigate(EventDetailRoute(r.id)); "activity" -> navigate(ActivityDetailRoute(r.id)); "community" -> navigate(CommunityDetailRoute(r.id))
                            "user" -> navigate(UserProfileRoute(r.id)); else -> Unit
                        }
                    }.padding(horizontal = Spacing.gutter, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (r.type == "user") Avatar(r.image, r.title, 48.dp) else CoverImage(r.image, r.category, null, Modifier.size(48.dp).clip(Radius.badge), iconSize = 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.title, style = NearbyTheme.type.label, maxLines = 1)
                            Text(listOfNotNull(r.type.replaceFirstChar { it.uppercase() }, r.startTime?.let { Format.dayTime(it) }, r.subtitle, Geo.formatKm(r.distanceKm).ifEmpty { null })
                                .joinToString(" · "), style = NearbyTheme.type.bodySmall, color = c.textSecondary, maxLines = 1)
                        }
                        if (r.type == "place") IconButton(onClick = { /* places open directions */ }) { Icon(Icons.Outlined.Directions, "Directions", tint = c.accent) }
                    }
                }
            }
        }
    }
}


// ================================================================== notifications
@HiltViewModel
class NotificationsViewModel @Inject constructor(private val repo: NotificationRepository) : ViewModel() {
    val state = MutableStateFlow(Loadable<List<AppNotification>>())
    init { load() }
    fun load() = viewModelScope.launch {
        state.update { it.loading() }
        runCatching { repo.list() }.onSuccess { l -> state.update { it.success(l) } }.onFailure { e -> state.update { it.failure(e) } }
    }
    fun markAll() = viewModelScope.launch { runCatching { repo.markAllRead() }; state.update { s -> s.copy(data = s.data?.map { it.copy(isRead = true) }) } }
    fun open(n: AppNotification) = viewModelScope.launch { if (!n.isRead) runCatching { repo.markRead(n.id) }; state.update { s -> s.copy(data = s.data?.map { if (it.id == n.id) it.copy(isRead = true) else it }) } }
}

@Composable
fun NotificationsScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: NotificationsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    val c = NearbyTheme.colors
    NearbyScaffold("Notifications", onBack, actions = { TextButton(onClick = vm::markAll) { Text("Mark all read", color = c.accent) } }) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(state, { vm.load() }) { list ->
                if (list.isEmpty()) EmptyState(Icons.Outlined.NotificationsNone, "You're all caught up", "Invitations, approvals and reminders will show up here.")
                else LazyColumn {
                    items(list, key = { it.id }) { n ->
                        Row(Modifier.fillMaxWidth().background(if (n.isRead) c.background else c.accent.copy(alpha = 0.06f)).clickable {
                            vm.open(n)
                            when (n.relatedItemType) {
                                "event" -> n.relatedItemId?.let { navigate(EventDetailRoute(it)) }; "activity" -> n.relatedItemId?.let { navigate(ActivityDetailRoute(it)) }
                                "community" -> n.relatedItemId?.let { navigate(CommunityDetailRoute(it)) }; "user" -> n.relatedItemId?.let { navigate(UserProfileRoute(it)) }
                                "conversation" -> n.relatedItemId?.let { navigate(ChatRoute(it, n.title)) }
                            }
                        }.padding(horizontal = Spacing.gutter, vertical = 14.dp), verticalAlignment = Alignment.Top) {
                            Box(Modifier.size(40.dp).clip(Radius.button).background(c.surface), contentAlignment = Alignment.Center) {
                                Icon(when (n.type) {
                                    "follow" -> Icons.Outlined.PersonAdd; "message" -> Icons.Outlined.ChatBubbleOutline; "event_reminder" -> Icons.Outlined.Alarm
                                    "event_cancelled" -> Icons.Outlined.EventBusy; "join_request" -> Icons.Outlined.HowToReg; "join_approved" -> Icons.Outlined.CheckCircle
                                    "join_rejected" -> Icons.Outlined.Cancel; "event_invite", "activity_invite" -> Icons.Outlined.Mail
                                    "community_member", "community_announcement" -> Icons.Outlined.Groups; else -> Icons.Outlined.Place
                                }, null, tint = c.accent)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(n.title, style = NearbyTheme.type.label)
                                if (n.body != null) Text(n.body!!, style = NearbyTheme.type.bodySmall, color = c.textSecondary)
                            }
                            Text(Format.relative(n.createdAt), style = NearbyTheme.type.labelSmall, color = c.textTertiary)
                        }
                    }
                }
            }
        }
    }
}

// ================================================================== invite friends (followers/following + external share)
@HiltViewModel
class InviteViewModel @Inject constructor(handle: SavedStateHandle, private val social: SocialRepository, private val events: EventRepository,
                                          private val communities: CommunityRepository, private val auth: AuthRepository) : ViewModel() {
    val route = handle.toRoute<InviteRoute>()
    val people = MutableStateFlow(Loadable<List<UserSummary>>())
    val invited = MutableStateFlow<Set<String>>(emptySet())
    val message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    init { viewModelScope.launch {
        val me = auth.userId ?: return@launch
        runCatching { (social.following(me) + social.followers(me)).distinctBy { it.id } }.onSuccess { l -> people.value = Loadable<List<UserSummary>>().success(l) }
            .onFailure { e -> people.update { it.failure(e) } }
    } }
    fun invite(u: UserSummary) = viewModelScope.launch {
        runCatching { if (route.itemType == "community") communities.invite(route.itemId, u.id) else events.invite(route.itemType, route.itemId, u.id) }
            .onSuccess { invited.update { it + u.id } }.onFailure { message.emit(it.userMessage()) }
    }
}

@Composable
fun InviteScreen(onBack: () -> Unit, vm: InviteViewModel = hiltViewModel()) {
    val people by vm.people.collectAsState(); val invited by vm.invited.collectAsState()
    val context = LocalContext.current
    val c = NearbyTheme.colors
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(tr(it)) } }
    val link = when (vm.route.itemType) { "event" -> Links.event(vm.route.itemId); "activity" -> Links.activity(vm.route.itemId); else -> Links.community(vm.route.itemId) }
    NearbyScaffold("Invite to ${vm.route.title}", onBack, snackbar = snackbar) { pad ->
        Column(Modifier.padding(pad)) {
            Row(Modifier.padding(Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                NearbyButton("WhatsApp", { Links.shareText(context, "Join me: ${vm.route.title} — $link", whatsapp = true) }, Modifier.weight(1f), ButtonVariant.Secondary, compact = true)
                NearbyButton("Other apps", { Links.shareText(context, "Join me: ${vm.route.title} — $link") }, Modifier.weight(1f), ButtonVariant.Secondary, compact = true, icon = Icons.Outlined.IosShare)
            }
            Text("People you know on Nearby", style = NearbyTheme.type.label, color = c.textSecondary, modifier = Modifier.padding(horizontal = Spacing.gutter))
            LoadableContent(people, {}) { list ->
                if (list.isEmpty()) EmptyState(Icons.Outlined.People, "No connections yet", "Follow people you meet, or share the link above.")
                else LazyColumn { items(list, key = { it.id }) { u ->
                    UserRow(u) { NearbyButton(if (u.id in invited) "Invited" else "Invite", { vm.invite(u) }, variant = if (u.id in invited) ButtonVariant.Ghost else ButtonVariant.Primary,
                        enabled = u.id !in invited, compact = true) }
                } }
            }
        }
    }
}

// ================================================================== premium
@HiltViewModel
class PremiumViewModel @Inject constructor(handle: SavedStateHandle, val billing: BillingManager, private val premium: PremiumRepository, private val auth: AuthRepository) : ViewModel() {
    val reason = runCatching { handle.toRoute<PremiumRoute>().reason }.getOrNull()
    val pricing = MutableStateFlow<RegionalPricing?>(null)
    val isPremium get() = premium.isPremium
    val userId get() = auth.userId
    val isDemo = auth.isDemo
    init { billing.connect(); viewModelScope.launch { pricing.value = runCatching { premium.pricing() }.getOrNull() } }
}

@Composable
fun PremiumScreen(onBack: () -> Unit, vm: PremiumViewModel = hiltViewModel()) {
    val state by vm.billing.state.collectAsState()
    val pricing by vm.pricing.collectAsState()
    val c = NearbyTheme.colors
    val context = LocalContext.current
    var plan by remember { mutableStateOf("annual") }
    NearbyScaffold("Nearby Premium", onBack) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(Spacing.gutter)) {
            Box(Modifier.fillMaxWidth().clip(Radius.cardLarge).background(c.accentGradient).padding(Spacing.lg)) {
                Column {
                    Icon(Icons.Outlined.WorkspacePremium, null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(36.dp))
                    Spacer(Modifier.height(Spacing.sm))
                    Text("Do more with your city", style = NearbyTheme.type.headline, color = androidx.compose.ui.graphics.Color.White)
                    if (vm.reason != null) Text(vm.reason, style = NearbyTheme.type.body, color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.9f))
                }
            }
            Spacer(Modifier.height(Spacing.lg))
            listOf(
                Icons.Outlined.EventAvailable to "30 events and 100 activities a month (free: 3 and 10)",
                Icons.Outlined.Groups to "Run up to 10 communities",
                Icons.Outlined.Tune to "Advanced & premium discovery filters (friends going, more)",
                Icons.Outlined.Insights to "Organizer analytics: views, saves and RSVP conversion",
                Icons.Outlined.AutoAwesome to "Profile customization and featured-profile options",
            ).forEach { (i, t) -> Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(i, null, tint = c.accent); Spacer(Modifier.width(12.dp)); Text(t, style = NearbyTheme.type.body) } }
            Spacer(Modifier.height(Spacing.md))
            if (vm.isPremium) { InlineBanner("You're on Premium. Thank you!", Icons.Outlined.CheckCircle, tone = BadgeTone.Success, action = "Manage") { Links.openExternal(context, vm.billing.manageSubscriptionUrl()) }; return@Column }
            when (val s = state) {
                is BillingState.Ready -> {
                    val monthly = s.offers.firstOrNull { it.basePlanId.contains("month") }; val annual = s.offers.firstOrNull { it.basePlanId.contains("annual") || it.basePlanId.contains("year") }
                    PlanCard("Annual", annual?.price ?: "", "Best value", plan == "annual") { plan = "annual" }
                    Spacer(Modifier.height(Spacing.sm))
                    PlanCard("Monthly", monthly?.price ?: "", null, plan == "monthly") { plan = "monthly" }
                    Spacer(Modifier.height(Spacing.md))
                    NearbyButton("Continue", { (if (plan == "annual") annual else monthly)?.let { o -> vm.userId?.let { uid -> vm.billing.buy(context as Activity, o, uid) } } },
                        Modifier.fillMaxWidth())
                }
                BillingState.Connecting, BillingState.Purchasing, BillingState.Verifying -> Box(Modifier.fillMaxWidth().padding(Spacing.lg), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(color = c.accent); if (s == BillingState.Verifying) Text("Confirming your purchase…", color = c.textSecondary) }
                }
                BillingState.Purchased -> InlineBanner("Welcome to Premium! Your benefits are active.", Icons.Outlined.CheckCircle, tone = BadgeTone.Success)
                is BillingState.Failed -> InlineBanner(s.message, Icons.Outlined.ErrorOutline, tone = BadgeTone.Danger, action = "Retry") { vm.billing.connect() }
                is BillingState.Unavailable -> {
                    pricing?.let { p ->
                        PlanCard("Annual", Format.price(p.annual, p.currency) + " / year", "Best value", plan == "annual") { plan = "annual" }
                        Spacer(Modifier.height(Spacing.sm))
                        PlanCard("Monthly", Format.price(p.monthly, p.currency) + " / month", null, plan == "monthly") { plan = "monthly" }
                        p.note?.let { Text(it, style = NearbyTheme.type.labelSmall, color = c.textTertiary, modifier = Modifier.padding(top = 6.dp)) }
                        Spacer(Modifier.height(Spacing.md))
                    }
                    InlineBanner(s.reason, Icons.Outlined.Info, tone = BadgeTone.Warning)
                }
            }
            Spacer(Modifier.height(Spacing.md))
            Text("Payment is handled by Google Play. Subscriptions renew automatically until cancelled in Play Store settings.", style = NearbyTheme.type.labelSmall, color = c.textTertiary)
            TextButton(onClick = { vm.billing.restore() }) { Text("Restore purchases", color = c.accent) }
        }
    }
}

@Composable
private fun PlanCard(title: String, price: String, badge: String?, selected: Boolean, onClick: () -> Unit) {
    val c = NearbyTheme.colors
    Row(Modifier.fillMaxWidth().clip(Radius.card).background(c.surface).border(2.dp, if (selected) c.accent else c.border, Radius.card).clickable(onClick = onClick).padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick, colors = RadioButtonDefaults.colors(selectedColor = c.accent))
        Column(Modifier.weight(1f)) { Text(title, style = NearbyTheme.type.titleSmall); Text(price, style = NearbyTheme.type.body, color = c.textSecondary) }
        if (badge != null) NearbyBadge(badge, BadgeTone.Coral)
    }
}

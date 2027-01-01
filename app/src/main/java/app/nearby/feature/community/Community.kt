package app.nearby.feature.community

import com.baniantree.lang.asTyped
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import android.content.Context
import android.net.Uri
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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import app.nearby.feature.event.ShareSheet
import app.nearby.feature.home.FeedActionsViewModel
import app.nearby.feature.home.HandleEffects
import app.nearby.feature.home.UiEffect
import app.nearby.navigation.*
import app.nearby.platform.Analytics
import app.nearby.platform.ImageCompressor
import app.nearby.platform.Links
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

// ================================================================== Communities tab
data class CommunitiesUi(val mine: Loadable<List<CommunitySummary>> = Loadable(), val discover: Loadable<List<CommunitySummary>> = Loadable(),
                         val category: String? = null, val isDemo: Boolean = false)

@HiltViewModel
class CommunitiesViewModel @Inject constructor(
    private val discovery: DiscoveryRepository, private val locations: LocationRepository, auth: AuthRepository, bus: ChangeBus,
    events: EventRepository, activities: ActivityRepository, communities: CommunityRepository, analytics: Analytics,
) : FeedActionsViewModel(events, activities, communities, analytics) {
    private val _ui = MutableStateFlow(CommunitiesUi(isDemo = auth.isDemo))
    val ui: StateFlow<CommunitiesUi> = _ui
    init { load(); viewModelScope.launch { bus.changes.filter { it is ContentChange.Community }.collect { load() } } }
    fun setCategory(c: String?) { _ui.update { it.copy(category = c) }; load() }
    fun load() = viewModelScope.launch {
        val loc = locations.current()
        _ui.update { it.copy(mine = it.mine.loading(), discover = it.discover.loading()) }
        runCatching { discovery.communities(loc.point, 50, emptySet(), mine = true) }.onSuccess { l -> _ui.update { it.copy(mine = it.mine.success(l)) } }.onFailure { e -> _ui.update { it.copy(mine = it.mine.failure(e)) } }
        runCatching { discovery.communities(loc.point, 50, _ui.value.category?.let { setOf(it) } ?: emptySet()) }
            .onSuccess { l -> _ui.update { it.copy(discover = it.discover.success(l.filter { c -> c.myStatus != MembershipStatus.ACTIVE })) } }
            .onFailure { e -> _ui.update { it.copy(discover = it.discover.failure(e)) } }
    }
    override fun patchEvent(id: String, f: (EventSummary) -> EventSummary) = Unit
    override fun patchActivity(id: String, f: (ActivitySummary) -> ActivitySummary) = Unit
    override fun patchCommunity(id: String, f: (CommunitySummary) -> CommunitySummary) =
        _ui.update { u -> u.copy(discover = u.discover.copy(data = u.discover.data?.map { if (it.id == id) f(it) else it })) }
}

@Composable
fun CommunitiesScreen(navigate: (Any) -> Unit, snackbar: SnackbarHostState, vm: CommunitiesViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    HandleEffects(vm.effects, snackbar, navigate)
    LazyColumn(Modifier.fillMaxSize().background(c.background), contentPadding = PaddingValues(bottom = 120.dp)) {
        item {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
                Text("Communities", style = NearbyTheme.type.headline, modifier = Modifier.weight(1f))
                IconCircleButton(Icons.Outlined.Search, "Search communities", { navigate(SearchRoute()) })
                Spacer(Modifier.width(8.dp))
                IconCircleButton(Icons.Outlined.Add, "Create community", { navigate(CreateCommunityRoute()) }, background = c.accent, tint = Color.White)
            }
        }
        if (ui.isDemo) item { DemoModeBanner(Modifier.padding(bottom = Spacing.sm)) }
        item { SectionHeader("Your communities", Modifier.padding(vertical = Spacing.sm)) }
        item {
            LoadableContent(ui.mine, { vm.load() }, skeleton = { Row(Modifier.padding(horizontal = Spacing.gutter)) { SkeletonCard(width = 236.dp) } }) { mine ->
                if (mine.isEmpty()) InlineBanner("You haven't joined any communities yet. Find one below or start your own.", Icons.Outlined.Groups,
                    Modifier.padding(horizontal = Spacing.gutter), tone = BadgeTone.Accent)
                else LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(mine, key = { it.id }) { cm -> CommunityCard(cm, { navigate(CommunityDetailRoute(cm.id)) }, { navigate(CommunityDetailRoute(cm.id)) }) }
                }
            }
        }
        item { SectionHeader("Discover near you", Modifier.padding(top = Spacing.lg, bottom = Spacing.sm)) }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Categories.homeChips) { (slug, label) -> NearbyChip(label, ui.category == slug, { vm.setCategory(slug) }) }
            }
            Spacer(Modifier.height(Spacing.sm))
        }
        item {
            LoadableContent(ui.discover, { vm.load() }) { list ->
                Column(Modifier.padding(horizontal = Spacing.gutter), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (list.isEmpty()) EmptyState(Icons.Outlined.Diversity3, "No communities here yet", "Start the first one for your area.", actionLabel = "Create community") { navigate(CreateCommunityRoute()) }
                    list.forEach { cm -> CommunityCard(cm, { navigate(CommunityDetailRoute(cm.id)) }, { vm.joinCommunity(cm) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified) }
                }
            }
        }
    }
}

// ================================================================== Community detail
data class CommunityUi(
    val community: Loadable<CommunityDetail> = Loadable(),
    val feed: List<CommunityPost> = emptyList(),
    val events: List<EventSummary> = emptyList(),
    val activities: List<ActivitySummary> = emptyList(),
    val tab: Int = 0,
    val busy: Boolean = false,
)

@HiltViewModel
class CommunityViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val repo: CommunityRepository,
    private val discovery: DiscoveryRepository,
    private val locations: LocationRepository,
    private val analytics: Analytics,
    bus: ChangeBus,
) : ViewModel() {
    val id = handle.toRoute<CommunityDetailRoute>().id
    private val _ui = MutableStateFlow(CommunityUi())
    val ui: StateFlow<CommunityUi> = _ui
    private val _effects = MutableSharedFlow<UiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<UiEffect> = _effects
    init { load(); viewModelScope.launch { bus.changes.filter { it == ContentChange.Community(id) }.collect { load() } } }

    fun load() = viewModelScope.launch {
        _ui.update { it.copy(community = it.community.loading()) }
        runCatching { repo.get(id) }.onSuccess { c ->
            _ui.update { it.copy(community = it.community.success(c)) }
            if (c.contentVisible) {
                runCatching { repo.feed(id) }.onSuccess { f -> _ui.update { it.copy(feed = f) } }
                val q = DiscoveryQuery(locations.current().point, 50, communityId = id)
                runCatching { discovery.events(q) }.onSuccess { l -> _ui.update { it.copy(events = l) } }
                runCatching { discovery.activities(q) }.onSuccess { l -> _ui.update { it.copy(activities = l) } }
            }
        }.onFailure { e -> _ui.update { it.copy(community = it.community.failure(e)) } }
    }

    fun setTab(t: Int) = _ui.update { it.copy(tab = t) }
    private fun mutate(block: suspend () -> Unit) = viewModelScope.launch {
        _ui.update { it.copy(busy = true) }; runCatching { block() }.onFailure { _effects.emit(UiEffect.Snack(it.userMessage())) }; _ui.update { it.copy(busy = false) }
    }
    fun join() = mutate {
        val r = repo.join(id); analytics.track("community_joined", mapOf("item_id" to id))
        _effects.emit(UiEffect.Snack(if (r.status == MembershipStatus.PENDING) "Request sent — an admin will review it" else "Welcome! You're now a member."))
    }
    fun leave() = mutate { repo.leave(id); _effects.emit(UiEffect.Snack("You left the community")) }
    fun vote(o: PollOption) = mutate { repo.vote(o.id); _ui.update { it.copy(feed = repo.feed(id)) } }
    fun deletePost(p: CommunityPost) = mutate { repo.deletePost(p.id); _ui.update { it.copy(feed = it.feed - p) } }
    fun reportPost(p: CommunityPost, r: ReportReason) = mutate { repo.report(p.id, r, null, p.author.id, "post"); _effects.emit(UiEffect.Snack("Reported. Thank you.")) }
    fun report(r: ReportReason, d: String?) = mutate { repo.report(id, r, d, _ui.value.community.data?.ownerId); _effects.emit(UiEffect.Snack("Thanks — our team will review this report.")) }
    fun delete(onDone: () -> Unit) = mutate { repo.delete(id); onDone() }
}

@Composable
fun CommunityDetailScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: CommunityViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    val snackbar = remember { SnackbarHostState() }
    HandleEffects(vm.effects, snackbar, navigate)
    var share by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var reportPost by remember { mutableStateOf<CommunityPost?>(null) }

    Scaffold(containerColor = c.background, snackbarHost = { SnackbarHost(snackbar) }, floatingActionButton = {
        val cm = ui.community.data
        if (cm?.isMember == true) ExtendedFloatingActionButton(onClick = { navigate(PostComposerRoute(cm.id)) }, containerColor = c.accent, contentColor = Color.White,
            shape = Radius.button, modifier = Modifier.navigationBarsPadding()) { Icon(Icons.Outlined.Edit, null); Spacer(Modifier.width(8.dp)); Text("Post") }
    }) { pad ->
        LoadableContent(ui.community, { vm.load() }) { cm ->
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = pad.calculateBottomPadding() + 96.dp)) {
                item {
                    Box(Modifier.fillMaxWidth().height(210.dp)) {
                        CoverImage(cm.coverImage, cm.category, cm.name, Modifier.fillMaxSize(), iconSize = 64.dp)
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.4f), 0.4f to Color.Transparent, 1f to c.background)))
                        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(Spacing.sm)) {
                            IconCircleButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onBack, background = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                            Spacer(Modifier.weight(1f))
                            IconCircleButton(Icons.Outlined.IosShare, "Share", { share = true }, background = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Box {
                                IconCircleButton(Icons.Outlined.MoreVert, "More", { menu = true }, background = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                                DropdownMenu(menu, { menu = false }, containerColor = c.surface) {
                                    if (CommunityRules.canEditCommunity(cm.myRole)) DropdownMenuItem({ Text("Edit community") }, { menu = false; navigate(CreateCommunityRoute(cm.id)) })
                                    if (cm.isMember) DropdownMenuItem({ Text("Invite people") }, { menu = false; navigate(InviteRoute("community", cm.id, cm.name)) })
                                    if (cm.isMember && cm.myRole != MemberRole.OWNER) DropdownMenuItem({ Text("Leave community", color = c.danger) }, { menu = false; confirm = "leave" })
                                    if (cm.myRole == MemberRole.OWNER) DropdownMenuItem({ Text("Delete community", color = c.danger) }, { menu = false; confirm = "delete" })
                                    if (cm.myRole != MemberRole.OWNER) DropdownMenuItem({ Text("Report") }, { menu = false; report = true })
                                }
                            }
                        }
                    }
                }
                item {
                    Column(Modifier.padding(horizontal = Spacing.gutter)) {
                        Box(Modifier.offset(y = (-36).dp).size(72.dp).clip(Radius.cardSmall).border(4.dp, c.background, Radius.cardSmall)) {
                            CoverImage(cm.iconImage, cm.category, null, Modifier.fillMaxSize(), iconSize = 30.dp)
                        }
                        Column(Modifier.offset(y = (-24).dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(asTyped(cm.name), style = NearbyTheme.type.headline, modifier = Modifier.weight(1f, false))
                                if (cm.isSample) { Spacer(Modifier.width(8.dp)); SampleBadge() }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(listOfNotNull("${Format.compact(cm.memberCount)} members", Categories.of(cm.category).label, cm.city,
                                if (cm.visibility == Visibility.PRIVATE) "Private" else "Public").joinToString(" · "), style = NearbyTheme.type.bodySmall, color = c.textSecondary)
                            Spacer(Modifier.height(Spacing.md))
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                when (cm.myStatus) {
                                    MembershipStatus.ACTIVE -> {
                                        NearbyButton("Group chat", { cm.conversationId?.let { navigate(ChatRoute(it, cm.name)) } }, Modifier.weight(1f), icon = Icons.AutoMirrored.Outlined.Chat)
                                        NearbyButton("Invite", { navigate(InviteRoute("community", cm.id, cm.name)) }, Modifier.weight(1f), ButtonVariant.Secondary, icon = Icons.Outlined.PersonAdd)
                                    }
                                    MembershipStatus.PENDING -> NearbyButton("Request pending", {}, Modifier.weight(1f), ButtonVariant.Secondary, enabled = false)
                                    MembershipStatus.BANNED -> NearbyButton("You can't join this community", {}, Modifier.weight(1f), enabled = false)
                                    MembershipStatus.INVITED -> NearbyButton("Accept invitation", vm::join, Modifier.weight(1f), loading = ui.busy)
                                    else -> NearbyButton(if (cm.visibility == Visibility.PRIVATE || cm.requiresApproval) "Request to join" else "Join community", vm::join, Modifier.weight(1f), loading = ui.busy)
                                }
                            }
                            if (cm.pendingRequests > 0) {
                                Spacer(Modifier.height(Spacing.sm))
                                InlineBanner("${cm.pendingRequests} membership request${if (cm.pendingRequests > 1) "s" else ""} waiting", Icons.Outlined.HowToReg, tone = BadgeTone.Accent,
                                    action = "Review") { navigate(MembersRoute(cm.id, pending = true)) }
                            }
                        }
                    }
                }
                if (!cm.contentVisible) item {
                    EmptyState(Icons.Outlined.Lock, "This community is private", "Posts, events and members are visible to members only. Request to join or ask for an invitation.")
                } else {
                    item {
                        TabRow(ui.tab, containerColor = c.background, contentColor = c.text, divider = { NearbyDivider() }) {
                            listOf("Feed", "Upcoming", "About").forEachIndexed { i, t -> Tab(ui.tab == i, { vm.setTab(i) }, text = { Text(t, style = NearbyTheme.type.label) }) }
                        }
                    }
                    when (ui.tab) {
                        0 -> {
                            if (ui.feed.isEmpty()) item { EmptyState(Icons.Outlined.Forum, "No posts yet", if (cm.isMember) "Start the conversation." else "Join to post.") }
                            items(ui.feed, key = { it.id }) { p -> PostCard(p, cm, vm, onReport = { reportPost = p }, navigate) }
                        }
                        1 -> {
                            if (ui.events.isEmpty() && ui.activities.isEmpty()) item { EmptyState(Icons.Outlined.EventAvailable, "Nothing scheduled", "Staff can create events for this community.") }
                            items(ui.events, key = { it.id }) { e -> EventRowCard(e, { navigate(EventDetailRoute(e.id)) }, {}, Modifier.padding(horizontal = Spacing.gutter, vertical = 6.dp)) }
                            items(ui.activities, key = { it.id }) { a -> ActivityCard(a, { navigate(ActivityDetailRoute(a.id)) }, { navigate(ActivityDetailRoute(a.id)) },
                                Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = 6.dp), width = androidx.compose.ui.unit.Dp.Unspecified) }
                            if (CommunityRules.canModerate(cm.myRole)) item {
                                Row(Modifier.padding(Spacing.gutter), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                    NearbyButton("New event", { navigate(CreateEventRoute(communityId = cm.id)) }, Modifier.weight(1f), ButtonVariant.Secondary, icon = Icons.Outlined.Event)
                                    NearbyButton("New activity", { navigate(CreateActivityRoute(communityId = cm.id)) }, Modifier.weight(1f), ButtonVariant.Secondary, icon = Icons.Outlined.DirectionsRun)
                                }
                            }
                        }
                        else -> item {
                            Column(Modifier.padding(Spacing.gutter)) {
                                Text(asTyped(cm.description ?: ""), style = NearbyTheme.type.body, color = c.textSecondary)
                                if (!cm.rules.isNullOrBlank()) { Spacer(Modifier.height(Spacing.md)); Text("Community rules", style = NearbyTheme.type.titleSmall); Text(cm.rules!!, style = NearbyTheme.type.body, color = c.textSecondary) }
                                Spacer(Modifier.height(Spacing.md))
                                Text("Admins & moderators", style = NearbyTheme.type.titleSmall)
                                cm.admins.forEach { a -> UserRow(a, Modifier.offset(x = (-Spacing.gutter)), subtitle = a.role?.name?.lowercase()?.replaceFirstChar { it.uppercase() }, onClick = { navigate(UserProfileRoute(a.id)) }) }
                                NearbyButton("See all members", { navigate(MembersRoute(cm.id)) }, Modifier.fillMaxWidth(), ButtonVariant.Secondary, icon = Icons.Outlined.People)
                                Spacer(Modifier.height(Spacing.md))
                                SafetyNote("Community meetups should happen in public places. Admins can remove members who break the rules.")
                            }
                        }
                    }
                }
            }
        }
    }
    val cm = ui.community.data
    if (cm != null) {
        if (share) ShareSheet("community", cm.id, cm.name, "${cm.memberCount} members", cm.city ?: "Nearby", Links.community(cm.id), { share = false }, navigate)
        if (report) ReportSheet("this community", { report = false }) { r, d -> vm.report(r, d); report = false }
        reportPost?.let { p -> ReportSheet("this post", { reportPost = null }) { r, _ -> vm.reportPost(p, r); reportPost = null } }
        when (confirm) {
            "leave" -> ConfirmDialog("Leave ${cm.name}?", "You'll leave the group chat too.", "Leave", { confirm = null; vm.leave() }, { confirm = null }, true)
            "delete" -> ConfirmDialog("Delete ${cm.name}?", "This removes the community, its feed and chat for everyone.", "Delete", { confirm = null; vm.delete(onBack) }, { confirm = null }, true)
        }
    }
}

@Composable
private fun PostCard(p: CommunityPost, cm: CommunityDetail, vm: CommunityViewModel, onReport: () -> Unit, navigate: (Any) -> Unit) {
    val c = NearbyTheme.colors
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = 6.dp).clip(Radius.card).background(c.surface).padding(Spacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(p.author.avatarUrl, p.author.fullName, 36.dp, Modifier.clickable { navigate(UserProfileRoute(p.author.id)) })
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(asTyped(p.author.fullName), style = NearbyTheme.type.label)
                Text(Format.relative(p.createdAt), style = NearbyTheme.type.labelSmall, color = c.textTertiary)
            }
            if (p.isPinned) NearbyBadge("Pinned", BadgeTone.Accent, icon = Icons.Outlined.PushPin)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreHoriz, "Post options", tint = c.textSecondary) }
                DropdownMenu(menu, { menu = false }, containerColor = c.surface) {
                    if (p.author.id == cm.ownerId || CommunityRules.canModerate(cm.myRole)) DropdownMenuItem({ Text("Delete post", color = c.danger) }, { menu = false; vm.deletePost(p) })
                    DropdownMenuItem({ Text("Report post") }, { menu = false; onReport() })
                }
            }
        }
        when (p.postType) {
            PostType.EVENT -> InlineBanner("Event announcement", Icons.Outlined.Event, Modifier.padding(top = 8.dp), BadgeTone.Accent, "Open") { p.relatedEventId?.let { navigate(EventDetailRoute(it)) } }
            PostType.ACTIVITY -> InlineBanner("Activity announcement", Icons.Outlined.DirectionsRun, Modifier.padding(top = 8.dp), BadgeTone.Success, "Open") { p.relatedActivityId?.let { navigate(ActivityDetailRoute(it)) } }
            else -> Unit
        }
        if (!p.content.isNullOrBlank()) { Spacer(Modifier.height(8.dp)); Text(asTyped(p.content!!), style = NearbyTheme.type.body) }
        p.mediaUrls.firstOrNull()?.let { url -> Spacer(Modifier.height(8.dp)); CoverImage(url, cm.category, "Post photo", Modifier.fillMaxWidth().height(200.dp).clip(Radius.cardSmall)) }
        p.poll?.let { options ->
            Spacer(Modifier.height(8.dp))
            options.forEach { o ->
                val pct = if (p.totalVotes == 0) 0f else o.votes.toFloat() / p.totalVotes
                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(44.dp).clip(Radius.button).background(c.surfaceRaised)
                    .border(1.dp, if (p.myVote == o.id) c.accent else c.border, Radius.button).clickable(enabled = cm.isMember) { vm.vote(o) }) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(pct).background(c.accent.copy(alpha = 0.22f)))
                    Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(asTyped(o.label), style = NearbyTheme.type.label, modifier = Modifier.weight(1f))
                        Text("${(pct * 100).toInt()}%", style = NearbyTheme.type.labelSmall, color = c.textSecondary)
                    }
                }
            }
            Text("${p.totalVotes} votes${if (!cm.isMember) " · join to vote" else ""}", style = NearbyTheme.type.labelSmall, color = c.textTertiary)
        }
    }
}

// ================================================================== Members & roles
@HiltViewModel
class MembersViewModel @Inject constructor(handle: SavedStateHandle, private val repo: CommunityRepository) : ViewModel() {
    val route = handle.toRoute<MembersRoute>()
    val members = MutableStateFlow(Loadable<List<CommunityMember>>())
    val pending = MutableStateFlow<List<CommunityMember>>(emptyList())
    val myRole = MutableStateFlow<MemberRole?>(null)
    val message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    init { load() }
    fun load() = viewModelScope.launch {
        members.update { it.loading() }
        runCatching {
            val c = repo.get(route.communityId); myRole.value = c.myRole
            members.value = Loadable<List<CommunityMember>>().success(repo.members(route.communityId))
            if (CommunityRules.canModerate(c.myRole)) pending.value = repo.members(route.communityId, MembershipStatus.PENDING)
        }.onFailure { e -> members.update { it.failure(e) } }
    }
    private fun act(block: suspend () -> Unit, msg: String) = viewModelScope.launch { runCatching { block() }.onSuccess { message.emit(msg); load() }.onFailure { message.emit(it.userMessage()) } }
    fun decide(m: CommunityMember, approve: Boolean) = act({ repo.decide(route.communityId, m.id, approve) }, if (approve) "Approved" else "Declined")
    fun setRole(m: CommunityMember, r: MemberRole) = act({ repo.setRole(route.communityId, m.id, r) }, "Role updated")
    fun ban(m: CommunityMember) = act({ repo.setRole(route.communityId, m.id, MemberRole.MEMBER, ban = true) }, "Member removed and banned")
}

@Composable
fun MembersScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: MembersViewModel = hiltViewModel()) {
    val members by vm.members.collectAsState()
    val pending by vm.pending.collectAsState()
    val role by vm.myRole.collectAsState()
    val c = NearbyTheme.colors
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(tr(it)) } }
    var acting by remember { mutableStateOf<CommunityMember?>(null) }
    NearbyScaffold("Members", onBack, snackbar = snackbar) { pad ->
        LoadableContent(members, { vm.load() }) { list ->
            LazyColumn(Modifier.padding(pad)) {
                if (pending.isNotEmpty()) {
                    item { Text("Requests (${pending.size})", style = NearbyTheme.type.label, color = c.textSecondary, modifier = Modifier.padding(Spacing.gutter)) }
                    items(pending, key = { "p-" + it.id }) { m -> m.user?.let { u ->
                        UserRow(u, subtitle = "Wants to join", onClick = { navigate(UserProfileRoute(u.id)) }) {
                            IconButton(onClick = { vm.decide(m, false) }) { Icon(Icons.Outlined.Close, "Decline", tint = c.danger) }
                            IconButton(onClick = { vm.decide(m, true) }) { Icon(Icons.Outlined.Check, "Approve", tint = c.success) }
                        }
                    } }
                    item { NearbyDivider(Modifier.padding(vertical = Spacing.sm)) }
                }
                items(list, key = { it.id }) { m -> m.user?.let { u ->
                    UserRow(u, subtitle = m.role.name.lowercase().replaceFirstChar { it.uppercase() }, onClick = { navigate(UserProfileRoute(u.id)) }) {
                        if (CommunityRules.canModerate(role) && m.role != MemberRole.OWNER && !m.id.startsWith("sample-")) IconButton(onClick = { acting = m }) { Icon(Icons.Outlined.MoreVert, "Manage ${u.fullName}") }
                    }
                } }
            }
        }
    }
    acting?.let { m ->
        NearbyBottomSheet({ acting = null }) {
            Text(asTyped(m.user?.fullName ?: tr("Member")), style = NearbyTheme.type.title, modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm))
            listOf(MemberRole.ADMIN, MemberRole.MODERATOR, MemberRole.MEMBER).filter { it != m.role && CommunityRules.canChangeRole(role, m.role, it) }.forEach { r ->
                SheetAction(Icons.Outlined.Shield, "Make ${r.name.lowercase()}", { vm.setRole(m, r); acting = null })
            }
            SheetAction(Icons.Outlined.PersonRemove, "Remove from community", { vm.ban(m); acting = null }, destructive = true, subtitle = "They won't be able to rejoin")
        }
    }
}

// ================================================================== Post composer
@HiltViewModel
class ComposerViewModel @Inject constructor(handle: SavedStateHandle, @ApplicationContext private val context: Context, private val repo: CommunityRepository,
                                            private val social: SocialRepository) : ViewModel() {
    val route = handle.toRoute<PostComposerRoute>()
    val text = MutableStateFlow(""); val options = MutableStateFlow(listOf("", "")); val image = MutableStateFlow<Pair<Uri, String?>?>(null)
    val busy = MutableStateFlow(false); val error = MutableStateFlow<String?>(null)
    fun pick(uri: Uri) = viewModelScope.launch {
        image.value = uri to null; busy.value = true
        val bytes = ImageCompressor.compress(context, uri) ?: run { error.value = "Couldn't read that image"; busy.value = false; return@launch }
        runCatching { social.upload("covers", "post-${UUID.randomUUID()}.jpg", bytes) }.onSuccess { image.value = uri to it }.onFailure { error.value = it.userMessage(); image.value = null }
        busy.value = false
    }
    fun submit(onDone: () -> Unit) = viewModelScope.launch {
        busy.value = true; error.value = null
        runCatching {
            if (route.poll) repo.poll(route.communityId, text.value.trim(), options.value.map { it.trim() }.filter { it.isNotEmpty() })
            else repo.post(route.communityId, text.value.trim(), listOfNotNull(image.value?.second))
        }.onSuccess { onDone() }.onFailure { error.value = it.userMessage() }
        busy.value = false
    }
}

@Composable
fun PostComposerScreen(onBack: () -> Unit, onSwitchToPoll: () -> Unit, vm: ComposerViewModel = hiltViewModel()) {
    val text by vm.text.collectAsState(); val options by vm.options.collectAsState(); val image by vm.image.collectAsState()
    val busy by vm.busy.collectAsState(); val error by vm.error.collectAsState()
    val picker = rememberImagePicker(vm::pick)
    val c = NearbyTheme.colors
    val valid = if (vm.route.poll) text.isNotBlank() && options.count { it.isNotBlank() } >= 2 else text.isNotBlank() || image?.second != null
    NearbyScaffold(if (vm.route.poll) "New poll" else "New post", onBack, actions = {
        TextButton(onClick = { vm.submit(onBack) }, enabled = valid && !busy) { Text("Post", color = if (valid) c.accent else c.textTertiary, style = NearbyTheme.type.label) }
    }) { pad ->
        Column(Modifier.padding(pad).padding(Spacing.gutter).verticalScroll(rememberScrollState()).imePadding()) {
            NearbyTextField(text, { vm.text.value = it }, if (vm.route.poll) "Question" else "What's on your mind?", singleLine = false, minLines = if (vm.route.poll) 1 else 5, maxLength = 4000)
            if (vm.route.poll) {
                options.forEachIndexed { i, o ->
                    Spacer(Modifier.height(Spacing.sm))
                    NearbyTextField(o, { v -> vm.options.value = options.toMutableList().also { it[i] = v.take(80) } }, "Option ${i + 1}",
                        trailing = if (options.size > 2) ({ IconButton(onClick = { vm.options.value = options.filterIndexed { j, _ -> j != i } }) { Icon(Icons.Outlined.Close, "Remove option") } }) else null)
                }
                if (options.size < 6) TextButton(onClick = { vm.options.value = options + "" }) { Icon(Icons.Outlined.Add, null); Text("Add option") }
            } else {
                Spacer(Modifier.height(Spacing.md))
                if (image != null) CoverImage(image!!.first.toString(), null, "Selected photo", Modifier.fillMaxWidth().height(220.dp).clip(Radius.card))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.padding(top = Spacing.sm)) {
                    NearbyButton(if (image == null) "Add photo" else "Change photo", { picker.launch(imageOnly()) }, variant = ButtonVariant.Secondary, icon = Icons.Outlined.Image, compact = true)
                    NearbyButton("Create poll", onSwitchToPoll, variant = ButtonVariant.Secondary, icon = Icons.Outlined.Poll, compact = true)
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Spacing.md), color = c.accent)
            if (error != null) Text(error!!, color = c.danger, modifier = Modifier.padding(top = Spacing.sm))
        }
    }
}

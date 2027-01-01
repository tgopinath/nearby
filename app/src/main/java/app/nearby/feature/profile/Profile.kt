package app.nearby.feature.profile

import com.baniantree.lang.asTyped
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import app.nearby.core.data.repository.*
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.feature.home.HandleEffects
import app.nearby.feature.home.UiEffect
import app.nearby.navigation.*
import app.nearby.platform.ImageCompressor
import app.nearby.platform.Links
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

// ================================================================== profile (mine or someone else's)
data class ProfileUi(val profile: Loadable<Profile> = Loadable(), val isMe: Boolean = false, val busy: Boolean = false,
                     val upcoming: List<EventSummary> = emptyList(), val activities: List<ActivitySummary> = emptyList())

@HiltViewModel
class ProfileViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val social: SocialRepository,
    private val auth: AuthRepository,
    private val events: EventRepository,
    private val activities: ActivityRepository,
    private val messaging: MessagingRepository,
    bus: ChangeBus,
) : ViewModel() {
    private val userId: String? = runCatching { handle.toRoute<UserProfileRoute>().id }.getOrNull()
    private val _ui = MutableStateFlow(ProfileUi(isMe = userId == null || userId == auth.userId))
    val ui: StateFlow<ProfileUi> = _ui
    private val _effects = MutableSharedFlow<UiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<UiEffect> = _effects
    val isDemo = auth.isDemo

    init { load(); viewModelScope.launch { bus.changes.filter { it is ContentChange.Profile || it is ContentChange.User || it is ContentChange.Event || it is ContentChange.Activity }.collect { load() } } }

    fun load() = viewModelScope.launch {
        val id = userId ?: auth.userId ?: return@launch
        _ui.update { it.copy(profile = it.profile.loading()) }
        runCatching { social.profile(id) }.onSuccess { p -> _ui.update { it.copy(profile = it.profile.success(p)) } }.onFailure { e -> _ui.update { it.copy(profile = it.profile.failure(e)) } }
        if (_ui.value.isMe) {
            runCatching { events.mine() }.onSuccess { l -> _ui.update { it.copy(upcoming = l.filter { e -> e.startTime.isAfter(java.time.Instant.now().minusSeconds(3 * 3600)) }.sortedBy { e -> e.startTime }) } }
            runCatching { activities.mine() }.onSuccess { l -> _ui.update { it.copy(activities = l) } }
        }
    }
    private fun act(block: suspend () -> Unit) = viewModelScope.launch {
        _ui.update { it.copy(busy = true) }; runCatching { block() }.onFailure { _effects.emit(UiEffect.Snack(it.userMessage())) }; _ui.update { it.copy(busy = false) }
    }
    fun toggleFollow() = act { val p = _ui.value.profile.data ?: return@act; social.setFollowing(p.id, !p.isFollowing) }
    fun block() = act { val p = _ui.value.profile.data ?: return@act; social.setBlocked(p.id, true); _effects.emit(UiEffect.Snack("${p.fullName} is blocked. They can't see your profile or message you.")) }
    fun unblock() = act { val p = _ui.value.profile.data ?: return@act; social.setBlocked(p.id, false); load() }
    fun report(r: ReportReason, d: String?) = act { social.report(_ui.value.profile.data!!.id, r, d); _effects.emit(UiEffect.Snack("Thanks — our safety team will review this.")) }
    fun message() = act { val p = _ui.value.profile.data ?: return@act; _effects.emit(UiEffect.Navigate(ChatRoute(messaging.direct(p.id), p.fullName))) }
}

@Composable
fun ProfileScreen(navigate: (Any) -> Unit, onBack: (() -> Unit)?, vm: ProfileViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    val snackbar = remember { SnackbarHostState() }
    HandleEffects(vm.effects, snackbar, navigate)
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    Scaffold(containerColor = c.background, snackbarHost = { SnackbarHost(snackbar) }, topBar = {
        NearbyTopBar(if (ui.isMe) "Profile" else ui.profile.data?.username?.let { "@$it" } ?: "", onBack, actions = {
            val p = ui.profile.data
            if (p != null) IconButton(onClick = { Links.shareText(context, "${p.fullName} on Nearby: ${Links.user(p.id)}") }) { Icon(Icons.Outlined.IosShare, "Share profile") }
            if (ui.isMe) {
                IconButton(onClick = { navigate(InboxRoute) }) { Icon(Icons.AutoMirrored.Outlined.Chat, "Messages") }
                IconButton(onClick = { navigate(SettingsRoute) }) { Icon(Icons.Outlined.Settings, "Settings") }
            } else Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }, containerColor = c.surface) {
                    DropdownMenuItem({ Text(if (p?.isBlocked == true) "Unblock" else "Block") }, { menu = false; if (p?.isBlocked == true) vm.unblock() else confirmBlock = true })
                    DropdownMenuItem({ Text("Report", color = c.danger) }, { menu = false; report = true })
                }
            }
        })
    }) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(ui.profile, { vm.load() }) { p ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.gutter)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(p.avatarUrl, p.fullName, 84.dp, ring = p.isPremium)
                        Spacer(Modifier.width(Spacing.md))
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceAround) {
                            StatBlock(Format.compact(p.followerCount ?: 0), "Followers") { navigate(FollowListRoute(p.id, false)) }
                            StatBlock(Format.compact(p.followingCount ?: 0), "Following") { navigate(FollowListRoute(p.id, true)) }
                            StatBlock("${p.eventsAttended ?: "–"}", "Events")
                        }
                    }
                    Spacer(Modifier.height(Spacing.md))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(asTyped(p.fullName), style = NearbyTheme.type.title)
                        if (p.isVerified) { Spacer(Modifier.width(6.dp)); Icon(Icons.Filled.Verified, "Verified", tint = c.accent, modifier = Modifier.size(18.dp)) }
                        if (p.isPremium) { Spacer(Modifier.width(6.dp)); NearbyBadge("Premium", BadgeTone.Coral, icon = Icons.Outlined.WorkspacePremium) }
                        if (p.isSample) { Spacer(Modifier.width(6.dp)); SampleBadge() }
                    }
                    Text(asTyped("@${p.username}" + (p.city?.let { " · $it" } ?: "")), style = NearbyTheme.type.bodySmall, color = c.textSecondary)
                    if (!p.bio.isNullOrBlank()) { Spacer(Modifier.height(Spacing.sm)); Text(asTyped(p.bio!!), style = NearbyTheme.type.body) }
                    if (!ui.isMe && p.mutualCount > 0) {
                        Spacer(Modifier.height(Spacing.sm))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AvatarStack(p.mutuals.map { it.avatarUrl to it.fullName }, 0, size = 22.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("Followed by ${p.mutuals.firstOrNull()?.fullName ?: ""}${if (p.mutualCount > 1) " and ${p.mutualCount - 1} others you follow" else ""}",
                                style = NearbyTheme.type.labelSmall, color = c.textSecondary)
                        }
                    }
                    Spacer(Modifier.height(Spacing.md))
                    if (ui.isMe) Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        NearbyButton("Edit profile", { navigate(EditProfileRoute) }, Modifier.weight(1f), ButtonVariant.Secondary, compact = true)
                        NearbyButton("Saved", { navigate(SavedRoute) }, Modifier.weight(1f), ButtonVariant.Secondary, icon = Icons.Outlined.Bookmarks, compact = true)
                        NearbyButton("Invite", { Links.shareText(context, "Join me on Nearby — discover what's happening around you: ${Links.invite(p.referralCode ?: p.username)}") },
                            Modifier.weight(1f), ButtonVariant.Secondary, icon = Icons.Outlined.PersonAdd, compact = true)
                    }
                    if (ui.isMe) {
                        Spacer(Modifier.height(Spacing.sm))
                        NearbyButton("My tickets", { navigate(MyTicketsRoute) }, Modifier.fillMaxWidth(), ButtonVariant.Secondary, icon = Icons.Outlined.ConfirmationNumber, compact = true)
                    } else if (p.isBlocked) {
                        InlineBanner("You blocked this person.", Icons.Outlined.Block, tone = BadgeTone.Danger, action = "Unblock") { vm.unblock() }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        NearbyButton(if (p.isFollowing) "Following" else if (p.followsYou) "Follow back" else "Follow", vm::toggleFollow, Modifier.weight(1f),
                            if (p.isFollowing) ButtonVariant.Secondary else ButtonVariant.Primary, loading = ui.busy, compact = true)
                        NearbyButton("Message", vm::message, Modifier.weight(1f), ButtonVariant.Secondary, enabled = p.canMessage, compact = true, icon = Icons.AutoMirrored.Outlined.Chat)
                    }
                    if (!ui.isMe && !p.canMessage && !p.isBlocked) Text("Only people they follow can message them.", style = NearbyTheme.type.labelSmall, color = c.textTertiary, modifier = Modifier.padding(top = 4.dp))
                    if (!p.detailsVisible) {
                        Spacer(Modifier.height(Spacing.lg))
                        EmptyState(Icons.Outlined.Lock, "This profile is private", "Follow to see their interests and activity.")
                    } else {
                        if (p.interests.isNotEmpty()) {
                            Spacer(Modifier.height(Spacing.lg)); Text("Interests", style = NearbyTheme.type.titleSmall); Spacer(Modifier.height(Spacing.sm))
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                p.interests.forEach { NearbyBadge(Categories.of(it).label, BadgeTone.Accent, icon = app.nearby.core.designsystem.theme.NearbyIcons.category(it)) }
                            }
                        }
                        Spacer(Modifier.height(Spacing.lg))
                        Row(Modifier.fillMaxWidth().clip(Radius.card).background(c.surface).padding(Spacing.sm), horizontalArrangement = Arrangement.SpaceAround) {
                            StatBlock("${p.eventsAttended ?: "–"}", "Events attended")
                            StatBlock("${p.communitiesJoined ?: "–"}", "Communities")
                            StatBlock("${p.activitiesCreated ?: "–"}", "Activities created")
                        }
                    }
                    if (ui.isMe) {
                        if (ui.upcoming.isNotEmpty()) {
                            Spacer(Modifier.height(Spacing.lg))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Your upcoming events", style = NearbyTheme.type.titleSmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { navigate(MyContentRoute) }) { Text("Manage", color = c.accent) }
                            }
                            ui.upcoming.take(3).forEach { e -> EventRowCard(e, { navigate(EventDetailRoute(e.id)) }, {}, Modifier.padding(vertical = 4.dp)) }
                        }
                        Spacer(Modifier.height(Spacing.lg))
                        SettingsRow("My events & activities", icon = Icons.Outlined.EventNote, onClick = { navigate(MyContentRoute) }, modifier = Modifier.offset(x = (-Spacing.gutter)))
                        if (!p.isPremium) InlineBanner("Go Premium: more events, advanced filters and organizer analytics.", Icons.Outlined.WorkspacePremium,
                            tone = BadgeTone.Accent, action = "See plans") { navigate(PremiumRoute()) }
                    }
                    Spacer(Modifier.height(120.dp))
                }
            }
        }
    }
    ui.profile.data?.let { p ->
        if (report) ReportSheet(p.fullName, { report = false }) { r, d -> vm.report(r, d); report = false }
        if (confirmBlock) ConfirmDialog("Block ${p.fullName}?", "They won't be able to find your profile, see your activity or message you. They aren't notified.", "Block",
            { confirmBlock = false; vm.block() }, { confirmBlock = false }, true)
    }
}

// ================================================================== edit profile
@HiltViewModel
class EditProfileViewModel @Inject constructor(@ApplicationContext private val context: Context, private val auth: AuthRepository, private val social: SocialRepository) : ViewModel() {
    private val p = auth.profile
    val name = MutableStateFlow(p?.fullName.orEmpty()); val bio = MutableStateFlow(p?.bio.orEmpty()); val city = MutableStateFlow(p?.city.orEmpty())
    val area = MutableStateFlow(p?.area.orEmpty()); val interests = MutableStateFlow(p?.interests?.toSet() ?: emptySet()); val avatar = MutableStateFlow(p?.avatarUrl)
    val visibility = MutableStateFlow(p?.profileVisibility ?: "public"); val busy = MutableStateFlow(false); val error = MutableStateFlow<String?>(null)
    val preview = MutableStateFlow<Uri?>(null)
    fun pick(uri: Uri) = viewModelScope.launch {
        preview.value = uri; busy.value = true
        val bytes = ImageCompressor.compress(context, uri, 800)
        if (bytes == null) { error.value = "Couldn't read that image"; busy.value = false; return@launch }
        runCatching { social.upload("avatars", "avatar-${UUID.randomUUID()}.jpg", bytes) }.onSuccess { avatar.value = it }.onFailure { error.value = it.userMessage() }
        busy.value = false
    }
    fun save(onDone: () -> Unit) = viewModelScope.launch {
        if (name.value.isBlank()) { error.value = "Name can't be empty"; return@launch }
        busy.value = true
        runCatching { auth.updateProfile(name.value.trim(), bio.value.ifBlank { null }, city.value.ifBlank { null }, area.value.ifBlank { null }, interests.value.toList(), avatar.value, visibility.value) }
            .onSuccess { onDone() }.onFailure { error.value = it.userMessage() }
        busy.value = false
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditProfileScreen(onBack: () -> Unit, vm: EditProfileViewModel = hiltViewModel()) {
    val name by vm.name.collectAsState(); val bio by vm.bio.collectAsState(); val city by vm.city.collectAsState(); val area by vm.area.collectAsState()
    val interests by vm.interests.collectAsState(); val avatar by vm.avatar.collectAsState(); val preview by vm.preview.collectAsState()
    val visibility by vm.visibility.collectAsState(); val busy by vm.busy.collectAsState(); val error by vm.error.collectAsState()
    val picker = rememberImagePicker(vm::pick)
    NearbyScaffold("Edit profile", onBack, actions = { TextButton(onClick = { vm.save(onBack) }, enabled = !busy) { Text("Save", color = NearbyTheme.colors.accent) } }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).imePadding().padding(Spacing.gutter)) {
            Box(Modifier.align(Alignment.CenterHorizontally).clickable { picker.launch(imageOnly()) }) {
                Avatar(preview?.toString() ?: avatar, name, 96.dp, ring = true)
                NearbyBadge("Change", BadgeTone.OnImage, Modifier.align(Alignment.BottomCenter))
            }
            Spacer(Modifier.height(Spacing.lg))
            NearbyTextField(name, { vm.name.value = it.take(80) }, "Full name")
            Spacer(Modifier.height(Spacing.md))
            NearbyTextField(bio, { vm.bio.value = it }, "Bio", singleLine = false, minLines = 3, maxLength = 280)
            Spacer(Modifier.height(Spacing.md))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                NearbyTextField(city, { vm.city.value = it.take(60) }, "City", Modifier.weight(1f)); NearbyTextField(area, { vm.area.value = it.take(60) }, "Area", Modifier.weight(1f))
            }
            Spacer(Modifier.height(Spacing.lg))
            Text("Who can see your profile details", style = NearbyTheme.type.label)
            Spacer(Modifier.height(Spacing.sm))
            SegmentedChoice(listOf("public" to "Everyone", "followers" to "Followers", "private" to "Only me"), visibility, { vm.visibility.value = it })
            Spacer(Modifier.height(Spacing.lg))
            Text("Interests", style = NearbyTheme.type.label)
            Spacer(Modifier.height(Spacing.sm))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Categories.interests.forEach { cat -> NearbyChip(cat.label, cat.slug in interests, { vm.interests.value = if (cat.slug in interests) interests - cat.slug else interests + cat.slug }) }
            }
            if (error != null) Text(error!!, color = NearbyTheme.colors.danger, modifier = Modifier.padding(top = Spacing.md))
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

// ================================================================== follow lists, saved, my content
@HiltViewModel
class FollowListViewModel @Inject constructor(handle: SavedStateHandle, private val social: SocialRepository) : ViewModel() {
    val route = handle.toRoute<FollowListRoute>()
    val state = MutableStateFlow(Loadable<List<UserSummary>>())
    init { load() }
    fun load() = viewModelScope.launch {
        state.update { it.loading() }
        runCatching { if (route.following) social.following(route.userId) else social.followers(route.userId) }.onSuccess { l -> state.update { it.success(l) } }.onFailure { e -> state.update { it.failure(e) } }
    }
}

@Composable
fun FollowListScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: FollowListViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    NearbyScaffold(if (vm.route.following) "Following" else "Followers", onBack) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(state, { vm.load() }) { list ->
                if (list.isEmpty()) EmptyState(Icons.Outlined.People, "No one here yet", "Follow people you meet at events to stay in touch.")
                else LazyColumn { items(list, key = { it.id }) { u -> UserRow(u, onClick = { navigate(UserProfileRoute(u.id)) }) } }
            }
        }
    }
}

@HiltViewModel
class SavedViewModel @Inject constructor(private val social: SocialRepository, private val locations: LocationRepository, private val events: EventRepository) : ViewModel() {
    val state = MutableStateFlow(Loadable<SavedItems>())
    init { load() }
    fun load() = viewModelScope.launch {
        state.update { it.loading() }
        runCatching { social.saved(locations.current().point) }.onSuccess { s -> state.update { it.success(s) } }.onFailure { e -> state.update { it.failure(e) } }
    }
    fun unsave(e: EventSummary) = viewModelScope.launch { runCatching { events.setSaved(e.id, false) }; load() }
}

@Composable
fun SavedScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: SavedViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    NearbyScaffold("Saved", onBack) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(state, { vm.load() }) { s ->
                if (s.events.isEmpty() && s.activities.isEmpty() && s.communities.isEmpty())
                    EmptyState(Icons.Outlined.BookmarkBorder, "Nothing saved yet", "Tap the bookmark on any event to keep it here — it's available offline too.")
                else LazyColumn(contentPadding = PaddingValues(Spacing.gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (s.events.isNotEmpty()) item { Text("Events", style = NearbyTheme.type.titleSmall) }
                    items(s.events, key = { "e" + it.id }) { e -> EventRowCard(e, { navigate(EventDetailRoute(e.id)) }, { vm.unsave(e) }) }
                    if (s.activities.isNotEmpty()) item { Text("Activities", style = NearbyTheme.type.titleSmall) }
                    items(s.activities, key = { "a" + it.id }) { a -> ActivityCard(a, { navigate(ActivityDetailRoute(a.id)) }, { navigate(ActivityDetailRoute(a.id)) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified) }
                    if (s.communities.isNotEmpty()) item { Text("Communities", style = NearbyTheme.type.titleSmall) }
                    items(s.communities, key = { "c" + it.id }) { cm -> CommunityCard(cm, { navigate(CommunityDetailRoute(cm.id)) }, { navigate(CommunityDetailRoute(cm.id)) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified) }
                }
            }
        }
    }
}

@HiltViewModel
class MyContentViewModel @Inject constructor(private val events: EventRepository, private val activities: ActivityRepository, private val auth: AuthRepository) : ViewModel() {
    val ev = MutableStateFlow(Loadable<List<EventSummary>>()); val act = MutableStateFlow(Loadable<List<ActivitySummary>>())
    val myId = auth.userId
    init { load() }
    fun load() = viewModelScope.launch {
        runCatching { events.mine() }.onSuccess { l -> ev.value = Loadable<List<EventSummary>>().success(l) }.onFailure { e -> ev.update { it.failure(e) } }
        runCatching { activities.mine() }.onSuccess { l -> act.value = Loadable<List<ActivitySummary>>().success(l) }.onFailure { e -> act.update { it.failure(e) } }
    }
}

@Composable
fun MyContentScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: MyContentViewModel = hiltViewModel()) {
    val ev by vm.ev.collectAsState(); val act by vm.act.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val c = NearbyTheme.colors
    NearbyScaffold("My events & activities", onBack) { pad ->
        Column(Modifier.padding(pad)) {
            TabRow(tab, containerColor = c.background, contentColor = c.text) {
                Tab(tab == 0, { tab = 0 }, text = { Text("Events") }); Tab(tab == 1, { tab = 1 }, text = { Text("Activities") })
            }
            if (tab == 0) LoadableContent(ev, { vm.load() }) { list ->
                if (list.isEmpty()) EmptyState(Icons.Outlined.Event, "No events yet", "Events you organize or RSVP to show up here.", actionLabel = "Create event") { navigate(CreateEventRoute()) }
                else LazyColumn(contentPadding = PaddingValues(Spacing.gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(list, key = { it.id }) { e -> Column {
                        if (e.organizerId == vm.myId) NearbyBadge("Organizer", BadgeTone.Accent, Modifier.padding(bottom = 4.dp))
                        EventRowCard(e, { navigate(EventDetailRoute(e.id)) }, {})
                    } }
                }
            } else LoadableContent(act, { vm.load() }) { list ->
                if (list.isEmpty()) EmptyState(Icons.Outlined.DirectionsRun, "No activities yet", "Activities you create or join show up here.", actionLabel = "Create activity") { navigate(CreateActivityRoute()) }
                else LazyColumn(contentPadding = PaddingValues(Spacing.gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(list, key = { it.id }) { a -> ActivityCard(a, { navigate(ActivityDetailRoute(a.id)) }, { navigate(ActivityDetailRoute(a.id)) }, Modifier.fillMaxWidth(), width = androidx.compose.ui.unit.Dp.Unspecified) }
                }
            }
        }
    }
}

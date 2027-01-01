package app.nearby.feature.event

import com.baniantree.lang.asTyped
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import app.nearby.core.designsystem.theme.NearbyIcons
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.feature.home.HandleEffects
import app.nearby.feature.home.UiEffect
import app.nearby.navigation.*
import app.nearby.platform.Analytics
import app.nearby.platform.Links
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class EventUi(val event: Loadable<EventDetail> = Loadable(), val busy: Boolean = false, val myId: String? = null, val isDemo: Boolean = false) {
    val isOrganizer get() = event.data?.organizerId != null && event.data?.organizerId == myId
}

@HiltViewModel
class EventViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val events: EventRepository,
    private val locations: LocationRepository,
    private val messaging: MessagingRepository,
    private val auth: AuthRepository,
    private val analytics: Analytics,
    bus: ChangeBus,
) : ViewModel() {
    val id = handle.toRoute<EventDetailRoute>().id
    private val _ui = MutableStateFlow(EventUi(myId = auth.userId, isDemo = auth.isDemo))
    val ui: StateFlow<EventUi> = _ui
    private val _effects = MutableSharedFlow<UiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<UiEffect> = _effects

    init {
        load(true)
        viewModelScope.launch { bus.changes.filter { it == ContentChange.Event(id) }.collect { load(false) } }
    }

    fun load(first: Boolean = false) = viewModelScope.launch {
        _ui.update { it.copy(event = it.event.loading()) }
        if (first) events.cached(id)?.let { c -> _ui.update { it.copy(event = it.event.copy(data = c)) } }
        runCatching { events.get(id, locations.current().point) }
            .onSuccess { e -> _ui.update { it.copy(event = it.event.success(e)) }; if (first) analytics.track("event_viewed", mapOf("item_id" to id, "category" to e.category, "source" to e.source)) }
            .onFailure { e -> _ui.update { it.copy(event = it.event.failure(e)) } }
    }

    private fun mutate(block: suspend () -> Unit) = viewModelScope.launch {
        _ui.update { it.copy(busy = true) }
        runCatching { block() }.onFailure { _effects.emit(UiEffect.Snack(it.userMessage())) }
        _ui.update { it.copy(busy = false) }
    }

    fun rsvp(status: RsvpStatus) = mutate {
        val r = events.rsvp(id, status)
        _ui.update { u -> u.copy(event = u.event.copy(data = u.event.data?.copy(myRsvp = r.status, goingCount = r.goingCount))) }
        if (r.duplicate) _effects.emit(UiEffect.Snack("You're already marked as ${r.status.name.lowercase()}"))
        else {
            if (r.status == RsvpStatus.GOING) analytics.track("event_joined", mapOf("item_id" to id))
            _effects.emit(UiEffect.Snack(when (r.status) {
                RsvpStatus.GOING -> "You're going! We'll remind you 2 hours before."
                RsvpStatus.WAITLISTED -> "The event is full — you're on the waitlist and will be notified if a spot opens."
                RsvpStatus.CANCELLED -> "RSVP cancelled"
                RsvpStatus.INTERESTED -> "Marked as interested"
                RsvpStatus.MAYBE -> "Marked as maybe"
            }))
        }
    }

    fun toggleSave() = mutate {
        val e = _ui.value.event.data ?: return@mutate
        events.setSaved(id, !e.isSaved)
        _ui.update { u -> u.copy(event = u.event.copy(data = e.copy(isSaved = !e.isSaved))) }
        if (!e.isSaved) analytics.track("event_saved", mapOf("item_id" to id))
    }

    fun openTickets() = viewModelScope.launch { _ui.value.event.data?.externalUrl?.let { _effects.emit(UiEffect.OpenUrl(it)) } }

    /** Claims a free ticket: you're going and get a pass. Paid tickets never reach here (no payment provider yet). */
    fun claim(t: TicketType) = mutate {
        val r = events.claimTicket(id, t.id)
        if (r.duplicate) _effects.emit(UiEffect.Snack("You already have a ticket"))
        else {
            if (r.status == RsvpStatus.GOING) analytics.track("event_joined", mapOf("item_id" to id, "ticket" to "free"))
            _effects.emit(UiEffect.Snack(if (r.status == RsvpStatus.WAITLISTED) "The event is full — you're on the waitlist with a ${t.name} ticket."
                else "Ticket confirmed. Your pass is under Show my pass and in My tickets."))
        }
        load()
    }

    /** Join from the bottom bar: on a ticketed event this claims the only free ticket type, or points at the list. */
    fun join() {
        val e = _ui.value.event.data ?: return
        if (e.ticketTypes.isEmpty()) { rsvp(RsvpStatus.GOING); return }
        val free = e.ticketTypes.filter { Tickets.claimBlock(it) == null }
        if (free.size == 1) claim(free.single())
        else viewModelScope.launch { _effects.emit(UiEffect.Snack(if (free.isEmpty()) "No free tickets left. See the ticket types on this page." else "Choose a ticket type on this page.")) }
    }

    fun openOnline() = viewModelScope.launch { _ui.value.event.data?.onlineUrl?.let { _effects.emit(UiEffect.OpenUrl(it)) } }
    suspend fun friendsGoing() = events.friendsGoing(id)

    fun contactOrganizer() = mutate {
        val e = _ui.value.event.data ?: return@mutate
        val org = e.organizerId ?: return@mutate
        val cid = messaging.direct(org)
        _effects.emit(UiEffect.Navigate(ChatRoute(cid, e.organizer?.fullName ?: "Organizer")))
    }

    fun openGroupChat() = viewModelScope.launch {
        val e = _ui.value.event.data ?: return@launch
        val cid = e.conversationId
        if (cid != null && (e.myRsvp == RsvpStatus.GOING || _ui.value.isOrganizer)) _effects.emit(UiEffect.Navigate(ChatRoute(cid, e.title)))
        else _effects.emit(UiEffect.Snack("The group chat opens once you're going."))
    }

    fun cancelEvent() = mutate { events.cancel(id); _effects.emit(UiEffect.Snack("Event cancelled. Attendees have been notified.")); load() }
    fun deleteEvent(onDone: () -> Unit) = mutate { events.delete(id); onDone() }
    fun report(reason: ReportReason, details: String?) = mutate { events.report(id, reason, details, _ui.value.event.data?.organizerId); _effects.emit(UiEffect.Snack("Thanks — our team will review this report.")) }
    fun shared() = analytics.track("event_shared", mapOf("item_id" to id))
    suspend fun pass() = events.pass(id)
}

@Composable
fun EventDetailScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: EventViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    HandleEffects(vm.effects, snackbar, navigate)
    val c = NearbyTheme.colors
    var showReport by remember { mutableStateOf(false) }
    var showShare by remember { mutableStateOf(false) }
    var showManage by remember { mutableStateOf(false) }
    var showPass by remember { mutableStateOf(false) }
    var showFriends by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }

    Scaffold(containerColor = c.background, snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
        ui.event.data?.let { e -> EventActionBar(e, ui, vm, onManage = { showManage = true }) }
    }) { pad ->
        LoadableContent(ui.event, { vm.load() }) { e ->
            Column(Modifier.padding(bottom = pad.calculateBottomPadding()).fillMaxSize().verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().height(300.dp)) {
                    CoverImage(e.coverImage, e.category, e.title, Modifier.fillMaxSize(), iconSize = 72.dp)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 0.3f to Color.Transparent, 1f to c.background)))
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(Spacing.sm)) {
                        IconCircleButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onBack, background = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                        Spacer(Modifier.weight(1f))
                        IconCircleButton(Icons.Outlined.IosShare, "Share", { showShare = true }, background = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        IconCircleButton(if (e.isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (e.isSaved) "Remove from saved" else "Save", vm::toggleSave,
                            background = Color.Black.copy(alpha = 0.45f), tint = if (e.isSaved) c.accentSecondary else Color.White)
                        Spacer(Modifier.width(8.dp))
                        IconCircleButton(Icons.Outlined.Flag, "Report", { showReport = true }, background = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                    }
                    e.coverAttribution?.let { attr -> Text(attr, style = NearbyTheme.type.labelSmall, color = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)) }
                }
                Column(Modifier.padding(horizontal = Spacing.gutter).offset(y = (-24).dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NearbyBadge(Categories.of(e.category).label, BadgeTone.Accent, icon = NearbyIcons.category(e.category))
                        if (e.status == "cancelled") NearbyBadge("Cancelled", BadgeTone.Danger)
                        if (e.visibility == Visibility.PRIVATE) NearbyBadge("Private", BadgeTone.Neutral, icon = Icons.Outlined.Lock)
                        if (e.isSponsored) NearbyBadge("Sponsored", BadgeTone.Coral)
                        if (e.isSample) SampleBadge()
                    }
                    Spacer(Modifier.height(Spacing.sm))
                    Text(asTyped(e.title), style = NearbyTheme.type.headline)
                    Spacer(Modifier.height(Spacing.md))
                    // organizer or provider
                    if (e.isExternal) {
                        InlineBanner("Listed by ${e.provider?.displayName ?: Format.providerName(e.source)}. Tickets are sold on their official page — Nearby doesn't sell tickets.",
                            Icons.Outlined.Verified, tone = BadgeTone.Accent)
                    } else e.organizer?.let { o ->
                        Row(Modifier.fillMaxWidth().clip(Radius.button).clickable { navigate(UserProfileRoute(o.id)) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(o.avatarUrl, o.fullName, 40.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Organized by", style = NearbyTheme.type.labelSmall, color = c.textSecondary)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(asTyped(o.fullName), style = NearbyTheme.type.label)
                                    if (o.isVerified) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.Verified, "Verified", tint = c.accent, modifier = Modifier.size(14.dp)) }
                                }
                            }
                            e.community?.let { cm -> NearbyBadge(cm.name, BadgeTone.Neutral, Modifier.clickable { navigate(CommunityDetailRoute(cm.id)) }, Icons.Outlined.Groups) }
                        }
                    }
                    Spacer(Modifier.height(Spacing.md))
                    InfoRow(Icons.Outlined.CalendarMonth, Format.fullDate(e.startTime),
                        if (e.isOnline) OnlineEvents.timeLabel(e.startTime, e.timeZone) else Format.timeRange(e.startTime, e.endTime))
                    val context = LocalContext.current
                    if (e.isOnline) {
                        InfoRow(Icons.Outlined.Videocam, "Online event", when {
                            e.onlineUrl != null -> "Join link: ${e.onlineUrl}"
                            ui.isOrganizer -> "Add the join link in Edit details"
                            else -> "The join link appears here once you're going"
                        }, action = if (e.onlineUrl != null) "Join" else null) { vm.openOnline() }
                    } else InfoRow(Icons.Outlined.Place, e.venueName, listOfNotNull(e.address, e.distanceKm?.let { "~${Geo.formatKm(it)} away" }).joinToString(" · "),
                        action = "Directions") { Links.directions(context, e.point, e.venueName) }
                    InfoRow(Icons.Outlined.ConfirmationNumber, when {
                        e.ticketTypes.isNotEmpty() -> e.ticketTypes.minOf { it.price }.let { if (it <= 0.0) "Free tickets" else "From ${Format.price(it, e.currency)}" }
                        e.isFree -> "Free"; else -> Format.price(e.price, e.currency) },
                        when { e.isExternal -> "On the official ticket page"; e.ticketTypes.isNotEmpty() -> "${e.ticketTypes.size} ticket type${if (e.ticketTypes.size > 1) "s" else ""} below"
                            e.capacity == null -> "Open entry"; e.isFull -> "Full · waitlist open"; else -> "${e.spotsLeft ?: ((e.capacity ?: 0) - e.goingCount)} of ${e.capacity} spots left" })
                    if (!e.isOnline) MapPreview(e.point, e.venueName)
                    Spacer(Modifier.height(Spacing.lg))
                    // attendees
                    Row(Modifier.fillMaxWidth().clip(Radius.button).clickable(enabled = !e.isExternal) { navigate(AttendeesRoute(e.id)) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${e.goingCount} going · ${e.interestedCount} interested", style = NearbyTheme.type.label)
                            if (e.friendsGoing > 0) Text("${e.friendsGoing} people you follow are going", style = NearbyTheme.type.labelSmall, color = c.accent)
                        }
                        AvatarStack(e.attendeePreview.map { it.avatarUrl to it.fullName }, 0, size = 30.dp)
                        if (!e.isExternal) Icon(Icons.Outlined.ChevronRight, null, tint = c.textTertiary)
                    }
                    FriendsGoingRow(e) { showFriends = true }
                    Spacer(Modifier.height(Spacing.lg))
                    TicketTypesSection(e, ui.busy, ui.isOrganizer, vm::claim, vm::contactOrganizer)
                    Text("About", style = NearbyTheme.type.titleSmall)
                    Spacer(Modifier.height(Spacing.sm))
                    Text(asTyped(e.description?.ifBlank { null } ?: tr("No description yet.")), style = NearbyTheme.type.body, color = c.textSecondary)
                    if (!e.isExternal && e.myRsvp == RsvpStatus.GOING) {
                        Spacer(Modifier.height(Spacing.md))
                        if (e.status != "cancelled") {
                            NearbyButton("Show my pass", { showPass = true }, Modifier.fillMaxWidth(), icon = Icons.Outlined.QrCode2)
                            Spacer(Modifier.height(Spacing.sm))
                        }
                        NearbyButton("Open event group chat", vm::openGroupChat, Modifier.fillMaxWidth(), ButtonVariant.Secondary, icon = Icons.AutoMirrored.Outlined.Chat)
                    }
                    Spacer(Modifier.height(Spacing.lg))
                    SafetyNote()
                    Spacer(Modifier.height(Spacing.xl))
                }
            }
        }
    }

    val e = ui.event.data
    if (showReport && e != null) ReportSheet("this event", { showReport = false }) { r, d -> vm.report(r, d); showReport = false }
    if (showShare && e != null) ShareSheet("event", e.id, e.title, Format.dayTime(e.startTime), e.venueName, Links.event(e.id), { showShare = false; vm.shared() }, navigate)
    if (showPass && e != null) PassSheet(e.id, e.title, whenText(e.startTime, e.isOnline, e.timeZone), vm::pass) { showPass = false }
    if (showFriends && e != null) FriendsGoingSheet(vm::friendsGoing, navigate) { showFriends = false }
    if (showManage && e != null) NearbyBottomSheet({ showManage = false }) {
        Text("Manage event", style = NearbyTheme.type.title, modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm))
        SheetAction(Icons.Outlined.Edit, "Edit details", { showManage = false; navigate(CreateEventRoute(editId = e.id)) })
        SheetAction(Icons.Outlined.People, "Attendees", { showManage = false; navigate(AttendeesRoute(e.id)) }, subtitle = "View and remove participants")
        if (e.status != "cancelled") SheetAction(Icons.Outlined.QrCodeScanner, "Check in guests", { showManage = false; navigate(CheckInRoute(e.id, e.title)) }, subtitle = "Scan passes or tick names at the door")
        SheetAction(Icons.AutoMirrored.Outlined.Chat, "Group chat", { showManage = false; vm.openGroupChat() })
        SheetAction(Icons.Outlined.PersonAdd, "Invite people", { showManage = false; navigate(InviteRoute("event", e.id, e.title)) })
        if (e.status != "cancelled") SheetAction(Icons.Outlined.EventBusy, "Cancel event", { showManage = false; confirm = "cancel" }, destructive = true, subtitle = "Everyone who RSVP'd is notified")
        SheetAction(Icons.Outlined.DeleteOutline, "Delete event", { showManage = false; confirm = "delete" }, destructive = true)
    }
    when (confirm) {
        "cancel" -> ConfirmDialog("Cancel this event?", "Attendees will be notified. This can't be undone.", "Cancel event", { confirm = null; vm.cancelEvent() }, { confirm = null }, destructive = true)
        "delete" -> ConfirmDialog("Delete this event?", "It will be removed for everyone, including the group chat.", "Delete", { confirm = null; vm.deleteEvent(onBack) }, { confirm = null }, destructive = true)
    }
}

@Composable
private fun EventActionBar(e: EventDetail, ui: EventUi, vm: EventViewModel, onManage: () -> Unit) {
    val c = NearbyTheme.colors
    var rsvpMenu by remember { mutableStateOf(false) }
    Surface(color = c.surface, tonalElevation = 0.dp) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Spacing.gutter, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            when {
                ui.isOrganizer -> NearbyButton("Manage event", onManage, Modifier.weight(1f), icon = Icons.Outlined.Settings)
                e.isExternal -> NearbyButton("Get tickets", vm::openTickets, Modifier.weight(1f), icon = Icons.Outlined.OpenInNew)
                e.status == "cancelled" -> NearbyButton("This event was cancelled", {}, Modifier.weight(1f), enabled = false)
                EventRules.rsvpBlock(e.toSummary(), ui.myId) == JoinBlock.Ended -> NearbyButton("This event has ended", {}, Modifier.weight(1f), enabled = false)
                e.myRsvp == RsvpStatus.GOING || e.myRsvp == RsvpStatus.WAITLISTED || e.myRsvp == RsvpStatus.INTERESTED || e.myRsvp == RsvpStatus.MAYBE -> Box(Modifier.weight(1f)) {
                    NearbyButton(when (e.myRsvp) { RsvpStatus.GOING -> "Going ✓"; RsvpStatus.WAITLISTED -> "On waitlist"; RsvpStatus.INTERESTED -> "Interested"; else -> "Maybe" },
                        { rsvpMenu = true }, Modifier.fillMaxWidth(), if (e.myRsvp == RsvpStatus.GOING) ButtonVariant.Success else ButtonVariant.Secondary,
                        icon = Icons.Outlined.ExpandMore, loading = ui.busy)
                    DropdownMenu(rsvpMenu, { rsvpMenu = false }, containerColor = c.surface) {
                        if (e.myRsvp != RsvpStatus.GOING) DropdownMenuItem({ Text(if (e.ticketTypes.isNotEmpty()) "Get a ticket" else if (e.isFull) "Join waitlist" else "Going") }, { rsvpMenu = false; vm.join() })
                        if (e.myRsvp != RsvpStatus.INTERESTED) DropdownMenuItem({ Text("Interested") }, { rsvpMenu = false; vm.rsvp(RsvpStatus.INTERESTED) })
                        if (e.myRsvp != RsvpStatus.MAYBE) DropdownMenuItem({ Text("Maybe") }, { rsvpMenu = false; vm.rsvp(RsvpStatus.MAYBE) })
                        DropdownMenuItem({ Text("Cancel RSVP", color = c.danger) }, { rsvpMenu = false; vm.rsvp(RsvpStatus.CANCELLED) })
                    }
                }
                else -> {
                    NearbyButton("Interested", { vm.rsvp(RsvpStatus.INTERESTED) }, Modifier.weight(0.8f), ButtonVariant.Secondary, icon = Icons.Outlined.StarOutline)
                    NearbyButton(when { e.ticketTypes.isNotEmpty() -> "Get a ticket"; e.isFull -> "Join waitlist"; e.registrationMethod == RegistrationMethod.APPROVAL -> "Register"; else -> "Join event" },
                        vm::join, Modifier.weight(1.2f), loading = ui.busy)
                }
            }
            if (!ui.isOrganizer && !e.isExternal && e.organizerId != null)
                IconCircleButton(Icons.Outlined.MailOutline, "Contact organizer", vm::contactOrganizer, size = 52.dp)
        }
    }
}

@Composable
fun InfoRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String?, action: String? = null, onAction: (() -> Unit)? = null) {
    val c = NearbyTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(Radius.button).background(c.surface).border(1.dp, c.border, Radius.button), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = c.accent)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = NearbyTheme.type.label)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = NearbyTheme.type.bodySmall, color = c.textSecondary)
        }
        if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action, color = c.accent, style = NearbyTheme.type.labelSmall) }
    }
}

/** Static map preview: lite-mode Google map when a key exists, otherwise a branded tile. Tapping opens directions. */
@Composable
fun MapPreview(p: GeoPoint, label: String) {
    val context = LocalContext.current
    val c = NearbyTheme.colors
    Box(Modifier.padding(top = Spacing.sm).fillMaxWidth().height(150.dp).clip(Radius.card).border(1.dp, c.border, Radius.card)
        .clickable { Links.directions(context, p, label) }) {
        if (app.nearby.BuildConfig.HAS_MAPS_KEY) {
            com.google.maps.android.compose.GoogleMap(
                modifier = Modifier.fillMaxSize(),
                googleMapOptionsFactory = { com.google.android.gms.maps.GoogleMapOptions().liteMode(true) },
                cameraPositionState = com.google.maps.android.compose.rememberCameraPositionState {
                    position = com.google.android.gms.maps.model.CameraPosition.fromLatLngZoom(com.google.android.gms.maps.model.LatLng(p.latitude, p.longitude), 15f)
                },
                uiSettings = com.google.maps.android.compose.MapUiSettings(zoomControlsEnabled = false, mapToolbarEnabled = false),
                onMapClick = { Links.directions(context, p, label) },
            ) { com.google.maps.android.compose.Marker(state = com.google.maps.android.compose.rememberMarkerState(position = com.google.android.gms.maps.model.LatLng(p.latitude, p.longitude)), title = label) }
        } else {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF1E2230), Color(0xFF151821)))), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Place, null, tint = Color.White) }
                    Spacer(Modifier.height(6.dp))
                    Text("Open in Maps", style = NearbyTheme.type.labelSmall, color = c.textSecondary)
                }
            }
        }
    }
}

/** Share sheet used by events, activities and communities: branded card, WhatsApp, link, invite friends. */
@Composable
fun ShareSheet(type: String, id: String, title: String, whenText: String, whereText: String, link: String, onDismiss: () -> Unit, navigate: (Any) -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val text = "$title\n$whenText · $whereText\nJoin me on Nearby: $link"
    NearbyBottomSheet(onDismiss) {
        Text("Share", style = NearbyTheme.type.title, modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm))
        SheetAction(Icons.Outlined.Image, "Share as image card", {
            val card = Links.shareCard(context, title, whenText, whereText, type); Links.shareText(context, text, card); onDismiss()
        }, subtitle = "Great for stories and status")
        SheetAction(Icons.AutoMirrored.Outlined.Chat, "Share on WhatsApp", { Links.shareText(context, text, whatsapp = true); onDismiss() })
        SheetAction(Icons.Outlined.PersonAdd, "Invite friends on Nearby", { onDismiss(); navigate(InviteRoute(type, id, title)) })
        SheetAction(Icons.Outlined.Link, "Copy link", { clipboard.setText(AnnotatedString(link)); onDismiss() })
        SheetAction(Icons.Outlined.MoreHoriz, "More apps", { Links.shareText(context, text); onDismiss() })
    }
}

// ================================================================== attendees (organizer can remove)
@HiltViewModel
class AttendeesViewModel @Inject constructor(handle: SavedStateHandle, private val events: EventRepository, private val auth: AuthRepository) : ViewModel() {
    val eventId = handle.toRoute<AttendeesRoute>().eventId
    val state = MutableStateFlow(Loadable<List<Pair<UserSummary, RsvpStatus>>>())
    val isOrganizer = MutableStateFlow(false)
    val message = MutableSharedFlow<String>(extraBufferCapacity = 2)
    init { load() }
    fun load() = viewModelScope.launch {
        state.update { it.loading() }
        runCatching { isOrganizer.value = events.cached(eventId)?.organizerId == auth.userId; events.attendees(eventId) }
            .onSuccess { l -> state.update { it.success(l) } }.onFailure { e -> state.update { it.failure(e) } }
    }
    fun remove(userId: String) = viewModelScope.launch {
        runCatching { events.removeAttendee(eventId, userId) }.onSuccess { message.emit("Removed from the event"); load() }.onFailure { message.emit(it.userMessage()) }
    }
}

@Composable
fun AttendeesScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: AttendeesViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    val organizer by vm.isOrganizer.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(tr(it)) } }
    var removing by remember { mutableStateOf<UserSummary?>(null) }
    NearbyScaffold("Attendees", onBack, snackbar = snackbar) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(state, { vm.load() }) { list ->
                if (list.isEmpty()) EmptyState(Icons.Outlined.People, "No one yet", "Be the first to RSVP — or share the event with friends.")
                else LazyColumn {
                    item { Text("Only people who choose to show their attendance are listed.", style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textTertiary,
                        modifier = Modifier.padding(horizontal = Spacing.gutter, vertical = 8.dp)) }
                    items(list, key = { it.first.id }) { (u, s) ->
                        UserRow(u, subtitle = s.name.lowercase().replaceFirstChar { it.uppercase() }, onClick = { navigate(UserProfileRoute(u.id)) }) {
                            if (organizer) TextButton(onClick = { removing = u }) { Text("Remove", color = NearbyTheme.colors.danger) }
                        }
                    }
                }
            }
        }
    }
    removing?.let { u -> ConfirmDialog("Remove ${u.fullName}?", "They'll lose their spot and leave the group chat.", "Remove", { vm.remove(u.id); removing = null }, { removing = null }, true) }
}

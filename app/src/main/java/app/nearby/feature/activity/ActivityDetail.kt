package app.nearby.feature.activity

import com.baniantree.lang.tr
import com.baniantree.lang.asTyped
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import app.nearby.feature.event.InfoRow
import app.nearby.feature.event.MapPreview
import app.nearby.feature.event.ShareSheet
import app.nearby.feature.home.HandleEffects
import app.nearby.feature.home.UiEffect
import app.nearby.navigation.*
import app.nearby.platform.Analytics
import app.nearby.platform.Links
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

data class ActivityUi(
    val activity: Loadable<ActivitySummary> = Loadable(),
    val participants: List<Participant> = emptyList(),
    val busy: Boolean = false,
    val myId: String? = null,
) {
    val isCreator get() = activity.data?.creatorId == myId
    val pending get() = participants.filter { it.status == ParticipantStatus.PENDING }
    val approved get() = participants.filter { it.status == ParticipantStatus.APPROVED }
}

@HiltViewModel
class ActivityViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val activities: ActivityRepository,
    private val locations: LocationRepository,
    private val messaging: MessagingRepository,
    private val analytics: Analytics,
    auth: AuthRepository,
    bus: ChangeBus,
) : ViewModel() {
    val id = handle.toRoute<ActivityDetailRoute>().id
    private val _ui = MutableStateFlow(ActivityUi(myId = auth.userId))
    val ui: StateFlow<ActivityUi> = _ui
    private val _effects = MutableSharedFlow<UiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<UiEffect> = _effects

    init { load(); viewModelScope.launch { bus.changes.filter { it == ContentChange.Activity(id) }.collect { load() } } }

    fun load() = viewModelScope.launch {
        _ui.update { it.copy(activity = it.activity.loading()) }
        runCatching { activities.get(id, locations.current().point) to activities.participants(id) }
            .onSuccess { (a, p) -> _ui.update { it.copy(activity = it.activity.success(a), participants = p) } }
            .onFailure { e -> _ui.update { it.copy(activity = it.activity.failure(e)) } }
    }

    private fun mutate(block: suspend () -> Unit) = viewModelScope.launch {
        _ui.update { it.copy(busy = true) }
        runCatching { block() }.onFailure { _effects.emit(UiEffect.Snack(it.userMessage())) }
        _ui.update { it.copy(busy = false) }
    }

    fun join(message: String?) = mutate {
        val r = activities.join(id, message)
        analytics.track("activity_joined", mapOf("item_id" to id, "status" to r.status.name))
        _effects.emit(UiEffect.Snack(when { r.duplicate -> "You've already asked to join"; r.status == ParticipantStatus.PENDING -> "Request sent — you'll be notified when the organizer responds"; else -> "You're in! Say hi in the group chat." }))
    }
    fun leave() = mutate { activities.leave(id); _effects.emit(UiEffect.Snack("You left this activity")) }
    fun decide(p: Participant, approve: Boolean) = mutate { activities.decide(id, p.id, approve) }
    fun remove(userId: String) = mutate { activities.remove(id, userId); _effects.emit(UiEffect.Snack("Participant removed")) }
    fun toggleSave() = mutate { val a = _ui.value.activity.data ?: return@mutate; activities.setSaved(id, !a.isSaved); _ui.update { u -> u.copy(activity = u.activity.copy(data = a.copy(isSaved = !a.isSaved))) } }
    fun cancel() = mutate { activities.cancel(id); _effects.emit(UiEffect.Snack("Activity cancelled. Participants were notified.")) }
    fun delete(onDone: () -> Unit) = mutate { activities.delete(id); onDone() }
    fun report(r: ReportReason, d: String?) = mutate { activities.report(id, r, d, _ui.value.activity.data?.creatorId); _effects.emit(UiEffect.Snack("Thanks — our team will review this report.")) }
    fun openChat() = viewModelScope.launch {
        val a = _ui.value.activity.data ?: return@launch
        val cid = a.conversationId
        if (cid != null && (a.myStatus == ParticipantStatus.APPROVED || _ui.value.isCreator)) _effects.emit(UiEffect.Navigate(ChatRoute(cid, a.title)))
        else _effects.emit(UiEffect.Snack("The group chat opens once you've joined."))
    }
    fun message() = mutate { val a = _ui.value.activity.data ?: return@mutate; _effects.emit(UiEffect.Navigate(ChatRoute(messaging.direct(a.creatorId), a.creatorName ?: ""))) }
}

@Composable
fun ActivityDetailScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: ActivityViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    val snackbar = remember { SnackbarHostState() }
    HandleEffects(vm.effects, snackbar, navigate)
    var joinSheet by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var manage by remember { mutableStateOf(false) }
    val a = ui.activity.data

    NearbyScaffold("Activity", onBack, snackbar = snackbar, actions = {
        IconButton(onClick = { share = true }) { Icon(Icons.Outlined.IosShare, "Share") }
        if (a != null) IconButton(onClick = vm::toggleSave) { Icon(if (a.isSaved) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder, "Save", tint = if (a.isSaved) c.accentSecondary else c.text) }
        if (ui.isCreator) IconButton(onClick = { manage = true }) { Icon(Icons.Outlined.MoreVert, "Manage") }
        else IconButton(onClick = { report = true }) { Icon(Icons.Outlined.Flag, "Report") }
    }, bottomBar = {
        if (a != null) Surface(color = c.surface) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Spacing.gutter, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                val block = ActivityRules.joinBlock(a, ui.myId)
                when {
                    ui.isCreator -> NearbyButton(if (ui.pending.isNotEmpty()) "Review ${ui.pending.size} request${if (ui.pending.size > 1) "s" else ""}" else "Open group chat",
                        { if (ui.pending.isNotEmpty()) manage = true else vm.openChat() }, Modifier.weight(1f))
                    a.myStatus == ParticipantStatus.APPROVED -> {
                        NearbyButton("Group chat", vm::openChat, Modifier.weight(1f), icon = Icons.AutoMirrored.Outlined.Chat)
                        NearbyButton("Leave", { confirm = "leave" }, variant = ButtonVariant.Danger)
                    }
                    a.myStatus == ParticipantStatus.PENDING -> NearbyButton("Request pending · Withdraw", { vm.leave() }, Modifier.weight(1f), ButtonVariant.Secondary, loading = ui.busy)
                    block == JoinBlock.Full -> NearbyButton("This activity is full", {}, Modifier.weight(1f), enabled = false)
                    block == JoinBlock.Ended -> NearbyButton("Already started", {}, Modifier.weight(1f), enabled = false)
                    block == JoinBlock.Cancelled -> NearbyButton("Cancelled by organizer", {}, Modifier.weight(1f), enabled = false)
                    block == JoinBlock.Removed -> NearbyButton("You can't rejoin this activity", {}, Modifier.weight(1f), enabled = false)
                    else -> NearbyButton(if (a.requiresApproval) "Request to join" else "Join activity", { if (a.requiresApproval) joinSheet = true else vm.join(null) },
                        Modifier.weight(1f), loading = ui.busy)
                }
                if (!ui.isCreator) IconCircleButton(Icons.Outlined.MailOutline, "Message organizer", vm::message, size = 52.dp)
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(ui.activity, { vm.load() }) { act -> ActivityBody(act, ui, vm, navigate) }
        }
    }
    if (a != null) {
        if (joinSheet) JoinRequestSheet(a, { joinSheet = false }) { msg -> joinSheet = false; vm.join(msg) }
        if (share) ShareSheet("activity", a.id, a.title, Format.dayTime(a.startTime), a.meetingPlace, Links.activity(a.id), { share = false }, navigate)
        if (report) ReportSheet("this activity", { report = false }) { r, d -> vm.report(r, d); report = false }
        if (manage) ManageActivitySheet(a, ui, vm, { manage = false }, navigate, onConfirm = { confirm = it })
    }
    when (confirm) {
        "leave" -> ConfirmDialog("Leave this activity?", "Your spot opens up for someone else.", "Leave", { confirm = null; vm.leave() }, { confirm = null }, true)
        "cancel" -> ConfirmDialog("Cancel activity?", "Everyone who joined will be notified.", "Cancel activity", { confirm = null; vm.cancel() }, { confirm = null }, true)
        "delete" -> ConfirmDialog("Delete activity?", "This removes it for everyone.", "Delete", { confirm = null; vm.delete(onBack) }, { confirm = null }, true)
    }
}

@Composable
private fun ActivityBody(a: ActivitySummary, ui: ActivityUi, vm: ActivityViewModel, navigate: (Any) -> Unit) {
    val c = NearbyTheme.colors
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.gutter)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).clip(CircleShape).background(Brush.linearGradient(NearbyIcons.coverColors(a.category))), contentAlignment = Alignment.Center) {
                Icon(NearbyIcons.category(a.category), null, tint = Color.White, modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(Categories.of(a.category).label.uppercase(), style = NearbyTheme.type.overline, color = c.accentSecondary)
                Text(asTyped(a.title), style = NearbyTheme.type.title)
            }
        }
        Row(Modifier.padding(top = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (a.requiresApproval) NearbyBadge("Approval required", BadgeTone.Neutral, icon = Icons.Outlined.HowToReg)
            if (a.visibility == Visibility.PRIVATE) NearbyBadge("Private", BadgeTone.Neutral, icon = Icons.Outlined.Lock)
            if (a.status == "cancelled") NearbyBadge("Cancelled", BadgeTone.Danger)
            if (a.isSample) SampleBadge()
        }
        Spacer(Modifier.height(Spacing.md))
        // capacity meter
        Column(Modifier.fillMaxWidth().clip(Radius.card).background(c.surface).padding(Spacing.md)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${a.participantCount}", style = NearbyTheme.type.headline)
                Text(" / ${a.maxParticipants} joined", style = NearbyTheme.type.body, color = c.textSecondary, modifier = Modifier.padding(bottom = 3.dp))
                Spacer(Modifier.weight(1f))
                Text(if (a.isFull) "Full" else "${a.remainingSlots} spots left", style = NearbyTheme.type.label, color = if (a.isFull) c.textTertiary else c.success)
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator({ a.participantCount.toFloat() / a.maxParticipants }, Modifier.fillMaxWidth().height(8.dp).clip(Radius.chip),
                color = if (a.isFull) c.textTertiary else c.success, trackColor = c.surfaceRaised, drawStopIndicator = {})
            val needed = ActivityRules.stillNeeded(a.requiredParticipants, a.participantCount)
            if (needed > 0) { Spacer(Modifier.height(8.dp)); Text("Needs $needed more to go ahead", style = NearbyTheme.type.labelSmall, color = c.warning) }
        }
        Spacer(Modifier.height(Spacing.md))
        InfoRow(Icons.Outlined.Schedule, Format.dayTime(a.startTime), a.endTime?.let { "Until ${Format.messageTime(it)}" })
        InfoRow(Icons.Outlined.Place, a.meetingPlace, a.distanceKm?.let { "~${Geo.formatKm(it)} away · public meeting place" }, "Directions") { Links.directions(context, a.point, a.meetingPlace) }
        InfoRow(Icons.Outlined.Payments, if (a.isFree) "Free" else Format.price(a.price, a.currency), if (a.isFree) null else "Paid to the organizer in person — Nearby doesn't handle payments")
        MapPreview(a.point, a.meetingPlace)
        Spacer(Modifier.height(Spacing.lg))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Avatar(a.creatorAvatar, a.creatorName ?: "Organizer", 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Organizer", style = NearbyTheme.type.labelSmall, color = c.textSecondary)
                Text(asTyped(a.creatorName ?: tr("Organizer")), style = NearbyTheme.type.label)
            }
            TextButton(onClick = { navigate(UserProfileRoute(a.creatorId)) }) { Text("View profile", color = c.accent) }
        }
        if (!a.description.isNullOrBlank()) { Spacer(Modifier.height(Spacing.md)); Text(asTyped(a.description!!), style = NearbyTheme.type.body, color = c.textSecondary) }
        if (!a.groupRules.isNullOrBlank()) {
            Spacer(Modifier.height(Spacing.md)); Text("Group rules", style = NearbyTheme.type.titleSmall); Spacer(Modifier.height(4.dp))
            Text(a.groupRules!!, style = NearbyTheme.type.body, color = c.textSecondary)
        }
        Spacer(Modifier.height(Spacing.lg))
        Text("Who's going", style = NearbyTheme.type.titleSmall)
        ui.approved.forEach { p -> p.user?.let { u ->
            UserRow(u, Modifier.offset(x = (-Spacing.gutter)), subtitle = if (u.id == a.creatorId) "Organizer" else null, onClick = { navigate(UserProfileRoute(u.id)) })
        } }
        if (a.status == "completed" || a.endTime?.isBefore(Instant.now()) == true) {
            Spacer(Modifier.height(Spacing.md))
            InlineBanner("How did it go? Share photos with the group and invite others to the next one.", Icons.Outlined.PhotoLibrary, tone = BadgeTone.Success,
                action = "Share") { Links.shareText(context, "We just did \"${a.title}\" — join us next time on Nearby: ${Links.activity(a.id)}") }
        }
        Spacer(Modifier.height(Spacing.lg))
        SafetyNote()
        Spacer(Modifier.height(Spacing.xl))
    }
}

@Composable
private fun JoinRequestSheet(a: ActivitySummary, onDismiss: () -> Unit, onSend: (String?) -> Unit) {
    var msg by remember { mutableStateOf("") }
    NearbyBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = Spacing.lg)) {
            Text("Ask to join", style = NearbyTheme.type.title)
            Text("${a.creatorName ?: "The organizer"} approves each request.", style = NearbyTheme.type.bodySmall, color = NearbyTheme.colors.textSecondary)
            Spacer(Modifier.height(Spacing.md))
            NearbyTextField(msg, { msg = it }, "Message (optional)", singleLine = false, minLines = 2, maxLength = 280, placeholder = "Hi! I play intermediate level…")
            Spacer(Modifier.height(Spacing.md))
            NearbyButton("Send request", { onSend(msg.ifBlank { null }) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ManageActivitySheet(a: ActivitySummary, ui: ActivityUi, vm: ActivityViewModel, onDismiss: () -> Unit, navigate: (Any) -> Unit, onConfirm: (String) -> Unit) {
    val c = NearbyTheme.colors
    NearbyBottomSheet(onDismiss) {
        Text("Manage activity", style = NearbyTheme.type.title, modifier = Modifier.padding(horizontal = Spacing.lg))
        if (ui.pending.isNotEmpty()) {
            Text("Join requests", style = NearbyTheme.type.label, color = c.textSecondary, modifier = Modifier.padding(start = Spacing.lg, top = Spacing.md))
            ui.pending.forEach { p -> p.user?.let { u ->
                UserRow(u, subtitle = p.message ?: "Wants to join") {
                    IconButton(onClick = { vm.decide(p, false) }) { Icon(Icons.Outlined.Close, "Decline", tint = c.danger) }
                    IconButton(onClick = { vm.decide(p, true) }, enabled = !a.isFull) { Icon(Icons.Outlined.Check, "Approve", tint = c.success) }
                }
            } }
        }
        val others = ui.approved.filter { it.userId != a.creatorId }
        if (others.isNotEmpty()) {
            Text("Participants", style = NearbyTheme.type.label, color = c.textSecondary, modifier = Modifier.padding(start = Spacing.lg, top = Spacing.md))
            others.forEach { p -> p.user?.let { u -> UserRow(u) { TextButton(onClick = { vm.remove(u.id) }) { Text("Remove", color = c.danger) } } } }
        }
        NearbyDivider(Modifier.padding(vertical = Spacing.sm))
        SheetAction(Icons.Outlined.Edit, "Edit activity", { onDismiss(); navigate(CreateActivityRoute(editId = a.id)) })
        SheetAction(Icons.AutoMirrored.Outlined.Chat, "Group chat", { onDismiss(); vm.openChat() })
        SheetAction(Icons.Outlined.PersonAdd, "Invite people", { onDismiss(); navigate(InviteRoute("activity", a.id, a.title)) })
        if (a.status != "cancelled") SheetAction(Icons.Outlined.EventBusy, "Cancel activity", { onDismiss(); onConfirm("cancel") }, destructive = true)
        SheetAction(Icons.Outlined.DeleteOutline, "Delete activity", { onDismiss(); onConfirm("delete") }, destructive = true)
    }
}

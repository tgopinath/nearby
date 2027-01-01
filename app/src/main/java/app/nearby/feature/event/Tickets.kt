package app.nearby.feature.event

import com.baniantree.lang.asTyped
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.nearby.core.data.repository.EventRepository
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.navigation.EventDetailRoute
import app.nearby.navigation.UserProfileRoute
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

/** When an event starts: the online time label (event zone + your time) for online events, else the usual date. */
fun whenText(start: java.time.Instant, isOnline: Boolean, timeZone: String?) =
    if (isOnline) OnlineEvents.timeLabel(start, timeZone) else Format.dayTime(start)

// ================================================================== ticket types on the event page
/**
 * The event's ticket types. Free ones are claimed in the app (you become "going" and get a pass);
 * paid ones show their price, but paying in the app isn't available yet, so the button explains that.
 */
@Composable
fun TicketTypesSection(e: EventDetail, busy: Boolean, isOrganizer: Boolean, onClaim: (TicketType) -> Unit, onContact: () -> Unit) {
    if (e.isExternal || e.ticketTypes.isEmpty()) return
    val c = NearbyTheme.colors
    var paid by remember { mutableStateOf<TicketType?>(null) }
    Text("Tickets", style = NearbyTheme.type.titleSmall)
    Spacer(Modifier.height(Spacing.sm))
    e.ticketTypes.forEach { t ->
        val mine = e.myTicketTypeId == t.id
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(Radius.card).background(c.surface).border(1.dp, if (mine) c.success else c.border, Radius.card)
            .padding(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.name, style = NearbyTheme.type.label)
                Text(Tickets.label(t), style = NearbyTheme.type.bodySmall, color = c.textSecondary)
            }
            when {
                mine -> NearbyBadge("Your ticket", BadgeTone.Success, icon = Icons.Filled.CheckCircle)
                isOrganizer || e.status == "cancelled" || e.myRsvp == RsvpStatus.GOING || e.myRsvp == RsvpStatus.WAITLISTED -> Unit
                else -> {
                    val block = Tickets.claimBlock(t)
                    when (block) {
                        null -> NearbyButton("Get ticket", { onClaim(t) }, compact = true, loading = busy)
                        TicketBlock.PaymentRequired -> NearbyButton("Buy", { paid = t }, compact = true, variant = ButtonVariant.Secondary)
                        else -> NearbyBadge(block.message, BadgeTone.Neutral)
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(Spacing.lg))
    paid?.let { t ->
        AlertDialog(onDismissRequest = { paid = null }, containerColor = c.surface,
            title = { Text("${t.name} · ${Tickets.label(t)}") },
            text = { Text("Paying for tickets in the app isn't available yet. Message the organizer to arrange payment; they can add you to the event.") },
            confirmButton = { TextButton(onClick = { paid = null; onContact() }) { Text("Message organizer", color = c.accent) } },
            dismissButton = { TextButton(onClick = { paid = null }) { Text("Close") } })
    }
}

// ================================================================== friends going
@Composable
fun FriendsGoingRow(e: EventDetail, onOpen: () -> Unit) {
    if (e.friendsGoing <= 0) return
    val c = NearbyTheme.colors
    Row(Modifier.fillMaxWidth().clip(Radius.button).clickable(onClick = onOpen).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        AvatarStack(e.friendsPreview.map { it.avatarUrl to it.fullName }, 0, size = 30.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Friends going", style = NearbyTheme.type.labelSmall, color = c.textSecondary)
            Text(FriendsGoing.summary(e.friendsPreview.map { it.fullName.substringBefore(' ') }, e.friendsGoing), style = NearbyTheme.type.label, color = c.accent)
        }
        Icon(Icons.Outlined.ChevronRight, "See friends going", tint = c.textTertiary)
    }
}

/** Everyone I follow who is going (and lets me see it). */
@Composable
fun FriendsGoingSheet(load: suspend () -> List<UserSummary>, navigate: (Any) -> Unit, onDismiss: () -> Unit) {
    var list by remember { mutableStateOf<List<UserSummary>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { runCatching { load() }.onSuccess { list = it }.onFailure { error = it.userMessage() } }
    NearbyBottomSheet(onDismiss) {
        Text("Friends going", style = NearbyTheme.type.title, modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm))
        Text("People you follow who let you see the events they go to.", style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textTertiary,
            modifier = Modifier.padding(horizontal = Spacing.lg))
        Spacer(Modifier.height(Spacing.sm))
        val l = list
        when {
            error != null -> InlineBanner(error!!, Icons.Outlined.ErrorOutline, Modifier.padding(Spacing.lg))
            l == null -> CircularProgressIndicator(Modifier.padding(Spacing.xl).align(Alignment.CenterHorizontally), color = NearbyTheme.colors.accent)
            l.isEmpty() -> Text("None of the people you follow are showing that they're going.", style = NearbyTheme.type.body, modifier = Modifier.padding(Spacing.lg))
            else -> l.forEach { u -> UserRow(u, onClick = { onDismiss(); navigate(UserProfileRoute(u.id)) }) }
        }
        Spacer(Modifier.height(Spacing.lg))
    }
}

// ================================================================== my tickets
@HiltViewModel
class MyTicketsViewModel @Inject constructor(private val events: EventRepository) : ViewModel() {
    val state = MutableStateFlow(Loadable<List<MyTicket>>())
    init { load() }
    fun load() = viewModelScope.launch {
        state.update { it.loading() }
        runCatching { events.myTickets() }.onSuccess { l -> state.update { it.success(l) } }.onFailure { e -> state.update { it.failure(e) } }
    }
}

@Composable
fun MyTicketsScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: MyTicketsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    var open by remember { mutableStateOf<MyTicket?>(null) }
    val c = NearbyTheme.colors
    NearbyScaffold("My tickets", onBack) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(state, { vm.load() }) { list ->
                if (list.isEmpty()) EmptyState(Icons.Outlined.ConfirmationNumber, "No tickets yet",
                    "When you're going to a Nearby event, its pass shows up here — and it opens without signal.")
                else LazyColumn(contentPadding = PaddingValues(Spacing.gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(list, key = { it.event.id }) { t ->
                        Row(Modifier.fillMaxWidth().clip(Radius.card).background(c.surface).border(1.dp, c.border, Radius.card).clickable { open = t }.padding(Spacing.md),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(asTyped(t.event.title), style = NearbyTheme.type.label)
                                Text(whenText(t.event.startTime, t.event.isOnline, t.event.timeZone), style = NearbyTheme.type.bodySmall, color = c.textSecondary)
                                Text(listOfNotNull(t.event.venueName, t.ticketName, if (t.price > 0) "Paid ${Format.price(t.price, t.currency)}" else "Free").joinToString(" · "),
                                    style = NearbyTheme.type.bodySmall, color = c.textSecondary)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                                    if (t.event.status == "cancelled") NearbyBadge("Cancelled", BadgeTone.Danger)
                                    if (t.checkedInAt != null) NearbyBadge("Checked in", BadgeTone.Success)
                                    if (t.isSample) SampleBadge()
                                }
                                Text("Event page", style = NearbyTheme.type.labelSmall, color = c.accent,
                                    modifier = Modifier.padding(top = 6.dp).clip(Radius.badge).clickable { navigate(EventDetailRoute(t.event.id)) }.padding(vertical = 4.dp))
                            }
                            Icon(Icons.Outlined.QrCode2, "Show pass", tint = c.accent, modifier = Modifier.size(32.dp))
                        }
                    }
                    item {
                        Text("Passes are saved on this phone, so they open at the venue with no signal.", style = NearbyTheme.type.labelSmall, color = c.textTertiary)
                    }
                }
            }
        }
    }
    open?.let { t -> PassSheet(t.event.id, t.event.title, whenText(t.event.startTime, t.event.isOnline, t.event.timeZone), { t.pass }) { open = null } }
}

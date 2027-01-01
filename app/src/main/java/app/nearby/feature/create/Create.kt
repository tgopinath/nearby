package app.nearby.feature.create

import com.baniantree.lang.asTyped
import com.baniantree.lang.tr
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import app.nearby.core.data.remote.ActivityDraft
import app.nearby.core.data.remote.CommunityDraft
import app.nearby.core.data.remote.EventDraft
import app.nearby.core.data.repository.*
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.navigation.*
import app.nearby.platform.Analytics
import app.nearby.platform.ImageCompressor
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

// ================================================================== hub
@Composable
fun CreateHubScreen(navigate: (Any) -> Unit, isPremium: Boolean) {
    val c = NearbyTheme.colors
    Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().verticalScroll(rememberScrollState()).padding(Spacing.gutter)) {
        Text("Create", style = NearbyTheme.type.headline)
        Text("Bring people together around something you love.", style = NearbyTheme.type.body, color = c.textSecondary)
        Spacer(Modifier.height(Spacing.lg))
        CreateOption(Icons.Outlined.Event, "Create an event", "A planned gathering with a venue, time and RSVPs — meetups, workshops, tournaments.",
            listOf(Color(0xFF6D28D9), Color(0xFFEC4899))) { navigate(CreateEventRoute()) }
        Spacer(Modifier.height(Spacing.md))
        CreateOption(Icons.AutoMirrored.Outlined.DirectionsRun, "Create an activity", "Casual and quick — \"need 2 badminton partners\", \"Sunday cycling group\".",
            listOf(Color(0xFF0F766E), Color(0xFF34D399))) { navigate(CreateActivityRoute()) }
        Spacer(Modifier.height(Spacing.md))
        CreateOption(Icons.Outlined.Groups, "Start a community", "An ongoing group with a feed, events and a group chat.",
            listOf(Color(0xFFEA580C), Color(0xFFFBBF24))) { navigate(CreateCommunityRoute()) }
        Spacer(Modifier.height(Spacing.lg))
        val limits = PlanLimits.of(if (isPremium) Plan.PREMIUM else Plan.FREE)
        InlineBanner("Your plan: ${limits.eventsPerMonth} events and ${limits.activitiesPerMonth} activities per month, ${limits.communitiesOwned} communit${if (limits.communitiesOwned == 1) "y" else "ies"}.",
            Icons.Outlined.Info, tone = BadgeTone.Accent, action = if (isPremium) null else "Get more") { navigate(PremiumRoute("More creation slots")) }
        Spacer(Modifier.height(Spacing.md))
        SafetyNote("Always choose public meeting places. Never post a home address.")
        Spacer(Modifier.height(120.dp))
    }
}

@Composable
private fun CreateOption(icon: ImageVector, title: String, body: String, colors: List<Color>, onClick: () -> Unit) {
    val c = NearbyTheme.colors
    Row(Modifier.fillMaxWidth().clip(Radius.card).background(c.surface).border(1.dp, c.border, Radius.card).clickable(onClick = onClick).padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp).clip(Radius.button).background(Brush.linearGradient(colors)), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Color.White) }
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(title, style = NearbyTheme.type.titleSmall)
            Text(body, style = NearbyTheme.type.bodySmall, color = c.textSecondary)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = c.textTertiary)
    }
}

// ================================================================== shared form state
data class VenueState(val name: String = "", val address: String? = null, val point: GeoPoint? = null, val placeAttribution: String? = null)

abstract class FormViewModel(@ApplicationContext protected val context: Context, private val social: SocialRepository, protected val discovery: DiscoveryRepository,
                             protected val locations: LocationRepository) : ViewModel() {
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val coverUrl = MutableStateFlow<String?>(null)
    val coverPreview = MutableStateFlow<Uri?>(null)
    val uploading = MutableStateFlow(false)
    val showErrors = MutableStateFlow(false)
    val venue = MutableStateFlow(VenueState())
    suspend fun center() = locations.current().point
    suspend fun searchVenues(q: String) = discovery.venues(q, center())

    fun pickCover(uri: Uri) = viewModelScope.launch {
        coverPreview.value = uri; uploading.value = true
        val bytes = ImageCompressor.compress(context, uri) ?: run { error.value = "Couldn't read that image"; uploading.value = false; return@launch }
        runCatching { social.upload("covers", "cover-${UUID.randomUUID()}.jpg", bytes) }.onSuccess { coverUrl.value = it }.onFailure { error.value = it.userMessage(); coverPreview.value = null }
        uploading.value = false
    }
    fun pickVenue(p: Place) { venue.value = VenueState(p.name, p.address, GeoPoint(p.latitude, p.longitude), p.attribution) }
    protected fun run(block: suspend () -> Unit) = viewModelScope.launch {
        busy.value = true; error.value = null
        runCatching { block() }.onFailure { error.value = it.userMessage() }
        busy.value = false
    }
}

// ================================================================== event form
@HiltViewModel
class CreateEventViewModel @Inject constructor(
    handle: SavedStateHandle, @ApplicationContext context: Context, social: SocialRepository, discovery: DiscoveryRepository, locations: LocationRepository,
    private val events: EventRepository, private val analytics: Analytics,
) : FormViewModel(context, social, discovery, locations) {
    val route = handle.toRoute<CreateEventRoute>()
    val title = MutableStateFlow(""); val description = MutableStateFlow(""); val category = MutableStateFlow<String?>(null)
    val start = MutableStateFlow<java.time.Instant?>(null); val end = MutableStateFlow<java.time.Instant?>(null)
    val capacity = MutableStateFlow<Int?>(null); val price = MutableStateFlow(""); val visibility = MutableStateFlow(Visibility.PUBLIC)
    val method = MutableStateFlow(RegistrationMethod.RSVP); val contact = MutableStateFlow(""); val family = MutableStateFlow(false)
    val online = MutableStateFlow(false); val onlineUrl = MutableStateFlow(""); val timeZone = MutableStateFlow(java.time.ZoneId.systemDefault().id)
    /** Ticket types being edited (empty = plain RSVP). */
    val tickets = MutableStateFlow<List<TicketTypeDraft>>(emptyList())

    init {
        route.editId?.let { id -> viewModelScope.launch {
            runCatching { events.get(id, null) }.onSuccess { e ->
                title.value = e.title; description.value = e.description.orEmpty(); category.value = e.category; start.value = e.startTime; end.value = e.endTime
                capacity.value = e.capacity; price.value = if (e.price > 0) e.price.toString() else ""; visibility.value = e.visibility; method.value = e.registrationMethod
                contact.value = e.organizerContact.orEmpty(); family.value = e.isFamilyFriendly; coverUrl.value = e.coverImage
                online.value = e.isOnline; onlineUrl.value = e.onlineUrl.orEmpty(); e.timeZone?.let { timeZone.value = it }
                tickets.value = e.ticketTypes.map { TicketTypeDraft(it.id, it.name, it.price, it.quantity, it.salesEnd) }
                if (!e.isOnline) venue.value = VenueState(e.venueName, e.address, e.point)
            }.onFailure { error.value = it.userMessage() }
        } }
    }

    fun errors() = Validation.validateEvent(title.value, venue.value.name, venue.value.point != null, start.value, end.value, capacity.value, price.value.toDoubleOrNull(),
        onlineUrl = if (online.value) onlineUrl.value else null)
    fun ticketError() = Tickets.validate(tickets.value)
    fun addTicket() { if (tickets.value.size < Tickets.MAX_TYPES) tickets.value = tickets.value + TicketTypeDraft(name = if (tickets.value.isEmpty()) "General admission" else "") }
    fun editTicket(i: Int, t: TicketTypeDraft) { tickets.value = tickets.value.toMutableList().also { it[i] = t } }
    fun removeTicket(i: Int) { tickets.value = tickets.value.toMutableList().also { it.removeAt(i) } }

    fun save(onSaved: (String) -> Unit) {
        showErrors.value = true
        if (!errors().isValid || category.value == null) { error.value = if (category.value == null) "Choose a category" else "Fix the highlighted fields"; return }
        ticketError()?.let { error.value = it; return }
        val v = venue.value
        val isOnline = online.value
        val d = EventDraft(title.value.trim(), description.value.trim(), category.value!!, coverUrl.value, if (isOnline) null else v.placeAttribution?.let { "Venue info: $it" },
            if (isOnline) "Online" else v.name, if (isOnline) null else v.address, null, if (isOnline) null else v.point!!.latitude, if (isOnline) null else v.point!!.longitude,
            start.value!!, end.value, capacity.value, price.value.toDoubleOrNull() ?: 0.0, visibility = visibility.value,
            registrationMethod = method.value, organizerContact = contact.value.ifBlank { null }, familyFriendly = family.value, communityId = route.communityId,
            isOnline = isOnline, onlineUrl = if (isOnline) onlineUrl.value.trim() else null, timeZone = timeZone.value.takeIf { OnlineEvents.isValidZone(it) },
            ticketTypes = tickets.value.map { it.copy(name = it.name.trim()) })
        run {
            val id = route.editId?.also { events.update(it, d) } ?: events.create(d).also { analytics.track("event_created", mapOf("category" to d.category)) }
            onSaved(id)
        }
    }
}

@Composable
fun CreateEventScreen(onBack: () -> Unit, onSaved: (String) -> Unit, navigate: (Any) -> Unit, vm: CreateEventViewModel = hiltViewModel()) {
    val title by vm.title.collectAsState(); val description by vm.description.collectAsState(); val category by vm.category.collectAsState()
    val start by vm.start.collectAsState(); val end by vm.end.collectAsState(); val capacity by vm.capacity.collectAsState(); val price by vm.price.collectAsState()
    val visibility by vm.visibility.collectAsState(); val method by vm.method.collectAsState(); val contact by vm.contact.collectAsState(); val family by vm.family.collectAsState()
    val online by vm.online.collectAsState(); val onlineUrl by vm.onlineUrl.collectAsState(); val timeZone by vm.timeZone.collectAsState(); val tickets by vm.tickets.collectAsState()
    val busy by vm.busy.collectAsState(); val error by vm.error.collectAsState(); val show by vm.showErrors.collectAsState()
    val cover by vm.coverUrl.collectAsState(); val preview by vm.coverPreview.collectAsState(); val uploading by vm.uploading.collectAsState(); val venue by vm.venue.collectAsState()
    val errs = if (show) vm.errors() else Validation.EventDraftErrors()
    var venueSheet by remember { mutableStateOf(false) }
    val picker = rememberImagePicker(vm::pickCover)
    var center by remember { mutableStateOf<GeoPoint?>(null) }
    LaunchedEffect(Unit) { center = vm.center() }

    FormScaffold(if (vm.route.editId != null) "Edit event" else "Create event", onBack, if (vm.route.editId != null) "Save changes" else "Publish event", busy, error, onSubmit = { vm.save(onSaved) }) {
        CoverPickerField(cover, preview, category, { picker.launch(imageOnly()) }, uploading)
        FormGap()
        NearbyTextField(title, { vm.title.value = it }, "Title", error = errs.title, maxLength = 120)
        FormGap()
        NearbyTextField(description, { vm.description.value = it }, "Description", singleLine = false, minLines = 4, maxLength = 5000)
        FormSection("Category") { CategoryPicker(category, { vm.category.value = it }) }
        FormSection("When") {
            DateTimeField("Starts", start, { vm.start.value = it; if (end == null || !end!!.isAfter(it)) vm.end.value = it.plusSeconds(7200) }, error = errs.time)
            FormGap(8)
            DateTimeField("Ends", end, { vm.end.value = it })
        }
        FormSection("Where") {
            SegmentedChoice(listOf("place" to "In person", "online" to "Online"), if (online) "online" else "place", { vm.online.value = it == "online" })
            FormGap(8)
            if (online) {
                NearbyTextField(onlineUrl, { vm.onlineUrl.value = it.trim() }, "Join link", error = errs.venue, placeholder = "https://…", maxLength = 500,
                    helper = "Only people who are going (and you) can see it",
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri))
                FormGap(8)
                Text("Time zone", style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textSecondary)
                FormGap(4)
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(OnlineEvents.commonZones().size) { i -> val z = OnlineEvents.commonZones()[i]
                        NearbyChip(z.substringAfterLast('/').replace('_', ' '), z == timeZone, { vm.timeZone.value = z }) }
                }
                FormGap(4)
                Text("Attendees see the time in this zone and in their own.", style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textTertiary)
            } else VenueField(venue, errs.venue) { venueSheet = true }
        }
        FormSection("Tickets & capacity") {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                NumberField("Capacity (optional)", capacity, { vm.capacity.value = it }, Modifier.weight(1f), errs.capacity, "Blank = unlimited")
                NearbyTextField(price, { v -> vm.price.value = v.filter { it.isDigit() || it == '.' }.take(8) }, "Price (₹)", Modifier.weight(1f), error = errs.price, helper = "Blank = free",
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
            }
            FormGap(8)
            Text("Registration", style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textSecondary)
            FormGap(4)
            SegmentedChoice(listOf("rsvp" to "Open RSVP", "approval" to "Registration"), if (method == RegistrationMethod.RSVP) "rsvp" else "approval",
                { vm.method.value = if (it == "rsvp") RegistrationMethod.RSVP else RegistrationMethod.APPROVAL })
            if ((price.toDoubleOrNull() ?: 0.0) > 0) { FormGap(8); InlineBanner("Collect payment directly with attendees. Nearby doesn't process ticket payments.", Icons.Outlined.Info, tone = BadgeTone.Accent) }
            FormGap(12)
            Text("Ticket types (optional)", style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textSecondary)
            Text("Add ticket types to give everyone going a ticket with their pass. Free tickets are claimed in the app; paid ones are listed with their price, but paying in the app isn't available yet.",
                style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textTertiary)
            tickets.forEachIndexed { i, t ->
                FormGap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    NearbyTextField(t.name, { vm.editTicket(i, t.copy(name = it)) }, "Name", Modifier.weight(1.4f), maxLength = 60)
                    NearbyTextField(if (t.price > 0) t.price.toBigDecimal().stripTrailingZeros().toPlainString() else "", { v -> vm.editTicket(i, t.copy(price = v.filter { it.isDigit() || it == '.' }.take(8).toDoubleOrNull() ?: 0.0)) },
                        "Price (₹)", Modifier.weight(1f), helper = "Blank = free",
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    NumberField("How many (optional)", t.quantity, { vm.editTicket(i, t.copy(quantity = it)) }, Modifier.weight(1f), helper = "Blank = no limit")
                    TextButton(onClick = { vm.removeTicket(i) }) { Text("Remove", color = NearbyTheme.colors.danger) }
                }
            }
            if (show) vm.ticketError()?.let { Text(it, color = NearbyTheme.colors.danger, style = NearbyTheme.type.labelSmall) }
            if (tickets.size < Tickets.MAX_TYPES) { FormGap(8); NearbyButton("Add a ticket type", vm::addTicket, variant = ButtonVariant.Secondary, icon = Icons.Outlined.ConfirmationNumber, compact = true) }
        }
        FormSection("Visibility") {
            SegmentedChoice(listOf("public" to "Public", "private" to "Invite only"), visibility.name.lowercase(), { vm.visibility.value = if (it == "public") Visibility.PUBLIC else Visibility.PRIVATE })
            FormGap(8)
            ToggleRow("Family-friendly", "Shown to people filtering for family events", family) { vm.family.value = it }
        }
        FormSection("Organizer contact") { NearbyTextField(contact, { vm.contact.value = it }, "Email or phone (optional)", helper = "Shown to attendees who are going", maxLength = 120) }
    }
    if (venueSheet && center != null) VenuePickerSheet(venue.name, center!!, vm::searchVenues, { vm.pickVenue(it); venueSheet = false }, { venueSheet = false })
}

// ================================================================== activity form
@HiltViewModel
class CreateActivityViewModel @Inject constructor(
    handle: SavedStateHandle, @ApplicationContext context: Context, social: SocialRepository, discovery: DiscoveryRepository, locations: LocationRepository,
    private val activities: ActivityRepository, private val analytics: Analytics,
) : FormViewModel(context, social, discovery, locations) {
    val route = handle.toRoute<CreateActivityRoute>()
    val title = MutableStateFlow(""); val description = MutableStateFlow(""); val category = MutableStateFlow<String?>(null)
    val start = MutableStateFlow<java.time.Instant?>(null); val end = MutableStateFlow<java.time.Instant?>(null)
    val max = MutableStateFlow<Int?>(4); val required = MutableStateFlow<Int?>(1); val price = MutableStateFlow("")
    val visibility = MutableStateFlow(Visibility.PUBLIC); val approval = MutableStateFlow(false); val rules = MutableStateFlow("")

    init {
        route.editId?.let { id -> viewModelScope.launch {
            runCatching { activities.get(id, null) }.onSuccess { a ->
                title.value = a.title; description.value = a.description.orEmpty(); category.value = a.category; start.value = a.startTime; end.value = a.endTime
                max.value = a.maxParticipants; required.value = a.requiredParticipants; price.value = if (a.price > 0) a.price.toString() else ""
                visibility.value = a.visibility; approval.value = a.requiresApproval; rules.value = a.groupRules.orEmpty(); venue.value = VenueState(a.meetingPlace, null, a.point)
            }.onFailure { error.value = it.userMessage() }
        } }
    }
    fun errors() = Validation.validateActivity(title.value, venue.value.name, venue.value.point != null, start.value, max.value, required.value)
    fun save(onSaved: (String) -> Unit) {
        showErrors.value = true
        if (errors().isNotEmpty() || category.value == null) { error.value = if (category.value == null) "Choose a category" else "Fix the highlighted fields"; return }
        val v = venue.value
        val d = ActivityDraft(title.value.trim(), description.value.trim(), category.value!!, v.name, null, v.point!!.latitude, v.point.longitude, start.value!!, end.value,
            max.value!!, required.value!!, price.value.toDoubleOrNull() ?: 0.0, visibility.value, approval.value, rules.value.ifBlank { null }, route.communityId)
        run {
            val id = route.editId?.also { activities.update(it, d) } ?: activities.create(d).also { analytics.track("activity_created", mapOf("category" to d.category)) }
            onSaved(id)
        }
    }
}

@Composable
fun CreateActivityScreen(onBack: () -> Unit, onSaved: (String) -> Unit, vm: CreateActivityViewModel = hiltViewModel()) {
    val title by vm.title.collectAsState(); val description by vm.description.collectAsState(); val category by vm.category.collectAsState()
    val start by vm.start.collectAsState(); val end by vm.end.collectAsState(); val max by vm.max.collectAsState(); val required by vm.required.collectAsState()
    val price by vm.price.collectAsState(); val visibility by vm.visibility.collectAsState(); val approval by vm.approval.collectAsState(); val rules by vm.rules.collectAsState()
    val busy by vm.busy.collectAsState(); val error by vm.error.collectAsState(); val show by vm.showErrors.collectAsState(); val venue by vm.venue.collectAsState()
    val errs = if (show) vm.errors() else emptyMap()
    var venueSheet by remember { mutableStateOf(false) }
    var center by remember { mutableStateOf<GeoPoint?>(null) }
    LaunchedEffect(Unit) { center = vm.center() }
    FormScaffold(if (vm.route.editId != null) "Edit activity" else "Create activity", onBack, if (vm.route.editId != null) "Save changes" else "Post activity", busy, error, onSubmit = { vm.save(onSaved) }) {
        NearbyTextField(title, { vm.title.value = it }, "What are you up to?", placeholder = "Need 2 badminton partners", error = errs["title"], maxLength = 120)
        FormSection("Category") { CategoryPicker(category, { vm.category.value = it }, options = Categories.interests) }
        FormGap()
        NearbyTextField(description, { vm.description.value = it }, "Details", singleLine = false, minLines = 3, maxLength = 3000, placeholder = "Skill level, what to bring, cost split…")
        FormSection("When") {
            DateTimeField("Starts", start, { vm.start.value = it; if (end == null) vm.end.value = it.plusSeconds(7200) }, error = errs["time"])
            FormGap(8); DateTimeField("Ends (optional)", end, { vm.end.value = it })
        }
        FormSection("Meeting place") { VenueField(venue, errs["place"]) { venueSheet = true } }
        FormSection("People") {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                NumberField("Participant limit", max, { vm.max.value = it }, Modifier.weight(1f), errs["max"], "Including you")
                NumberField("Minimum needed", required, { vm.required.value = it }, Modifier.weight(1f), errs["required"], "To go ahead")
            }
            FormGap(8)
            ToggleRow("Approve each person", "You'll review join requests before people get in", approval) { vm.approval.value = it }
        }
        FormSection("Cost & visibility") {
            NearbyTextField(price, { v -> vm.price.value = v.filter { it.isDigit() || it == '.' }.take(8) }, "Cost per person (₹)", helper = "Blank = free · settled in person",
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
            FormGap(8)
            SegmentedChoice(listOf("public" to "Public", "private" to "Private"), visibility.name.lowercase(), { vm.visibility.value = if (it == "public") Visibility.PUBLIC else Visibility.PRIVATE })
        }
        FormSection("Group rules") { NearbyTextField(rules, { vm.rules.value = it }, "Rules (optional)", singleLine = false, minLines = 2, maxLength = 2000) }
    }
    if (venueSheet && center != null) VenuePickerSheet(venue.name, center!!, vm::searchVenues, { vm.pickVenue(it); venueSheet = false }, { venueSheet = false })
}

// ================================================================== community form
@HiltViewModel
class CreateCommunityViewModel @Inject constructor(
    handle: SavedStateHandle, @ApplicationContext context: Context, social: SocialRepository, discovery: DiscoveryRepository, locations: LocationRepository,
    private val repo: CommunityRepository, private val analytics: Analytics,
) : FormViewModel(context, social, discovery, locations) {
    val route = handle.toRoute<CreateCommunityRoute>()
    val name = MutableStateFlow(""); val description = MutableStateFlow(""); val category = MutableStateFlow<String?>(null); val city = MutableStateFlow("")
    val rules = MutableStateFlow(""); val visibility = MutableStateFlow(Visibility.PUBLIC); val approval = MutableStateFlow(false)
    init {
        viewModelScope.launch { city.value = locations.current().label.substringAfterLast(", ").trim() }
        route.editId?.let { id -> viewModelScope.launch {
            runCatching { repo.get(id) }.onSuccess { c ->
                name.value = c.name; description.value = c.description.orEmpty(); category.value = c.category; city.value = c.city.orEmpty(); rules.value = c.rules.orEmpty()
                visibility.value = c.visibility; approval.value = c.requiresApproval; coverUrl.value = c.coverImage
            }
        } }
    }
    fun save(onSaved: (String) -> Unit) {
        showErrors.value = true
        if (name.value.trim().length < 3 || category.value == null) { error.value = if (category.value == null) "Choose a category" else "Name needs at least 3 characters"; return }
        run {
            val center = locations.current().point
            val d = CommunityDraft(name.value.trim(), description.value.trim(), category.value!!, city.value.ifBlank { null }, center.latitude, center.longitude,
                coverUrl.value, rules.value.ifBlank { null }, visibility.value, approval.value || visibility.value == Visibility.PRIVATE)
            val id = route.editId?.also { repo.update(it, d) } ?: repo.create(d).also { analytics.track("community_created", mapOf("category" to d.category)) }
            onSaved(id)
        }
    }
}

@Composable
fun CreateCommunityScreen(onBack: () -> Unit, onSaved: (String) -> Unit, vm: CreateCommunityViewModel = hiltViewModel()) {
    val name by vm.name.collectAsState(); val description by vm.description.collectAsState(); val category by vm.category.collectAsState(); val city by vm.city.collectAsState()
    val rules by vm.rules.collectAsState(); val visibility by vm.visibility.collectAsState(); val approval by vm.approval.collectAsState()
    val busy by vm.busy.collectAsState(); val error by vm.error.collectAsState(); val show by vm.showErrors.collectAsState()
    val cover by vm.coverUrl.collectAsState(); val preview by vm.coverPreview.collectAsState(); val uploading by vm.uploading.collectAsState()
    val picker = rememberImagePicker(vm::pickCover)
    FormScaffold(if (vm.route.editId != null) "Edit community" else "Start a community", onBack, if (vm.route.editId != null) "Save changes" else "Create community", busy, error, onSubmit = { vm.save(onSaved) }) {
        CoverPickerField(cover, preview, category, { picker.launch(imageOnly()) }, uploading)
        FormGap()
        NearbyTextField(name, { vm.name.value = it }, "Community name", placeholder = "Weekend Cyclists", error = if (show && name.trim().length < 3) "At least 3 characters" else null, maxLength = 60)
        FormGap()
        NearbyTextField(description, { vm.description.value = it }, "What's it about?", singleLine = false, minLines = 3, maxLength = 2000)
        FormSection("Category") { CategoryPicker(category, { vm.category.value = it }) }
        FormSection("Location") { NearbyTextField(city, { vm.city.value = it }, "City", leading = Icons.Outlined.LocationCity, helper = "Approximate area only — no addresses") }
        FormSection("Membership") {
            SegmentedChoice(listOf("public" to "Public", "private" to "Private"), visibility.name.lowercase(), { vm.visibility.value = if (it == "public") Visibility.PUBLIC else Visibility.PRIVATE })
            FormGap(8)
            if (visibility == Visibility.PRIVATE) InlineBanner("Private communities need approval or an invitation to join. Content is visible to members only.", Icons.Outlined.Lock, tone = BadgeTone.Accent)
            else ToggleRow("Require approval", "Admins approve new members", approval) { vm.approval.value = it }
        }
        FormSection("Community rules") { NearbyTextField(rules, { vm.rules.value = it }, "Rules", singleLine = false, minLines = 3, maxLength = 2000, placeholder = "Be kind. Meet in public places. No spam.") }
    }
}

// ================================================================== form building blocks
@Composable
private fun FormScaffold(title: String, onBack: () -> Unit, submit: String, busy: Boolean, error: String?, onSubmit: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = NearbyTheme.colors
    NearbyScaffold(title, onBack, bottomBar = {
        Surface(color = c.surface) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = Spacing.gutter, vertical = 12.dp)) {
                if (error != null) { Text(error, color = c.danger, style = NearbyTheme.type.bodySmall); Spacer(Modifier.height(6.dp)) }
                NearbyButton(submit, onSubmit, Modifier.fillMaxWidth(), loading = busy)
            }
        }
    }) { pad -> Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.gutter, vertical = Spacing.sm), content = content) }
}

@Composable private fun FormGap(dp: Int = 16) = Spacer(Modifier.height(dp.dp))

@Composable
private fun FormSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Spacer(Modifier.height(Spacing.lg))
    Text(title, style = NearbyTheme.type.label, color = NearbyTheme.colors.textSecondary)
    Spacer(Modifier.height(Spacing.sm))
    Column(content = content)
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(Radius.button).clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = NearbyTheme.type.body); Text(subtitle, style = NearbyTheme.type.bodySmall, color = NearbyTheme.colors.textSecondary) }
        NearbySwitch(checked, onChange)
    }
}

@Composable
private fun VenueField(v: VenueState, error: String?, onClick: () -> Unit) {
    val c = NearbyTheme.colors
    Column {
        Row(Modifier.fillMaxWidth().clip(Radius.input).background(c.surface).border(1.dp, if (error != null) c.danger else c.border, Radius.input).clickable(onClick = onClick)
            .padding(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(c.accent.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Place, null, tint = c.accent) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(asTyped(v.name.ifBlank { tr("Choose a public venue") }), style = NearbyTheme.type.label, color = if (v.name.isBlank()) c.textTertiary else c.text)
                if (v.address != null) Text(v.address, style = NearbyTheme.type.bodySmall, color = c.textSecondary, maxLines = 1)
            }
            Icon(Icons.Outlined.Search, null, tint = c.textSecondary)
        }
        if (error != null) Text(error, color = c.danger, style = NearbyTheme.type.labelSmall, modifier = Modifier.padding(start = Spacing.md, top = 4.dp))
    }
}

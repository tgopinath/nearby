package app.nearby.ui

import com.baniantree.lang.asTyped
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.nearby.core.data.remote.NearbyException
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyIcons
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Screen state for anything loaded from the network with a cached/offline fallback. */
data class Loadable<T>(val data: T? = null, val loading: Boolean = true, val error: NearbyException? = null, val refreshing: Boolean = false) {
    val showSkeleton get() = loading && data == null
    val showError get() = error != null && data == null
    fun loading() = copy(loading = data == null, refreshing = data != null, error = null)
    fun success(d: T) = Loadable(d, false, null, false)
    fun failure(e: Throwable) = copy(loading = false, refreshing = false, error = e as? NearbyException ?: NearbyException("unknown", e.message ?: "Something went wrong", e))
}

fun Throwable.userMessage() = (this as? NearbyException)?.message ?: "Something went wrong. Please try again."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyTopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}, subtitle: String? = null) {
    val c = NearbyTheme.colors
    TopAppBar(
        title = { Column { Text(title, style = NearbyTheme.type.titleSmall, maxLines = 1); if (subtitle != null) Text(subtitle, style = NearbyTheme.type.labelSmall, color = c.textSecondary) } },
        navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = c.background, titleContentColor = c.text, navigationIconContentColor = c.text, actionIconContentColor = c.text),
    )
}

@Composable
fun NearbyScaffold(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbar: SnackbarHostState? = null,
    subtitle: String? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = { NearbyTopBar(title, onBack, actions, subtitle) },
        bottomBar = bottomBar,
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
        containerColor = NearbyTheme.colors.background,
        content = content,
    )
}

/** Persistent label shown while running without a configured backend. */
@Composable
fun DemoModeBanner(modifier: Modifier = Modifier) {
    InlineBanner("Demo mode — all events, people and communities here are sample content, not live listings.", Icons.Outlined.Science, modifier.padding(horizontal = Spacing.gutter))
}

@Composable
fun <T> LoadableContent(state: Loadable<T>, onRetry: () -> Unit, skeleton: @Composable () -> Unit = { repeat(5) { SkeletonRow() } }, content: @Composable (T) -> Unit) {
    when {
        state.showSkeleton -> Column(Modifier.fillMaxWidth().padding(top = Spacing.sm)) { skeleton() }
        state.showError -> ErrorState(state.error!!.message ?: "", onRetry, Modifier.fillMaxWidth().padding(top = 48.dp), offline = state.error.isOffline)
        state.data != null -> content(state.data)
    }
}

// ---------------------------------------------------------------- report
@Composable
fun ReportSheet(subject: String, onDismiss: () -> Unit, onSubmit: (ReportReason, String?) -> Unit) {
    var reason by remember { mutableStateOf<ReportReason?>(null) }
    var details by remember { mutableStateOf("") }
    val c = NearbyTheme.colors
    NearbyBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = Spacing.lg)) {
            Text("Report $subject", style = NearbyTheme.type.title)
            Spacer(Modifier.height(4.dp))
            Text("Reports are confidential. If someone is in immediate danger, contact local emergency services (112 in India).",
                style = NearbyTheme.type.bodySmall, color = c.textSecondary)
            Spacer(Modifier.height(Spacing.md))
        }
        ReportReason.entries.forEach { r ->
            Row(Modifier.fillMaxWidth().clickable { reason = r }.padding(horizontal = Spacing.lg, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(reason == r, { reason = r }, colors = RadioButtonDefaults.colors(selectedColor = c.accent))
                Text(r.label, style = NearbyTheme.type.body)
            }
        }
        Column(Modifier.padding(Spacing.lg)) {
            NearbyTextField(details, { details = it }, "Details (optional)", singleLine = false, minLines = 2, maxLength = 1000)
            Spacer(Modifier.height(Spacing.md))
            NearbyButton("Submit report", { reason?.let { onSubmit(it, details.ifBlank { null }) } }, Modifier.fillMaxWidth(), ButtonVariant.Danger, enabled = reason != null)
        }
    }
}

// ---------------------------------------------------------------- pickers
@Composable
fun DateTimeField(label: String, value: Instant?, onChange: (Instant) -> Unit, modifier: Modifier = Modifier, error: String? = null) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val c = NearbyTheme.colors
    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(56.dp).clip(Radius.input).background(c.surface).border(1.dp, if (error != null) c.danger else c.border, Radius.input)
            .clickable {
                val base = (value ?: Instant.now().plusSeconds(3600)).atZone(zone).toLocalDateTime()
                DatePickerDialog(context, { _, y, m, d ->
                    TimePickerDialog(context, { _, h, min -> onChange(LocalDateTime.of(y, m + 1, d, h, min).atZone(zone).toInstant()) }, base.hour, base.minute, false).show()
                }, base.year, base.monthValue - 1, base.dayOfMonth).apply { datePicker.minDate = System.currentTimeMillis() - 1000 }.show()
            }.padding(horizontal = Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CalendarMonth, null, tint = c.textSecondary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(label, style = NearbyTheme.type.labelSmall, color = c.textSecondary)
                Text(value?.let { Format.dayTime(it) } ?: "Choose date & time", style = NearbyTheme.type.body, color = if (value == null) c.textTertiary else c.text)
            }
        }
        if (error != null) Text(error, style = NearbyTheme.type.labelSmall, color = c.danger, modifier = Modifier.padding(start = Spacing.md, top = 4.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoryPicker(selected: String?, onSelect: (String) -> Unit, modifier: Modifier = Modifier, options: List<Category> = Categories.all) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { cat -> NearbyChip(cat.label, selected == cat.slug, { onSelect(cat.slug) }, icon = NearbyIcons.category(cat.slug)) }
    }
}

@Composable
fun SegmentedChoice(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = NearbyTheme.colors
    Row(modifier.fillMaxWidth().clip(Radius.button).background(c.surface).border(1.dp, c.border, Radius.button).padding(4.dp)) {
        options.forEach { (key, label) ->
            Box(Modifier.weight(1f).height(40.dp).clip(Radius.badge).background(if (selected == key) c.accent else androidx.compose.ui.graphics.Color.Transparent)
                .clickable { onSelect(key) }, contentAlignment = Alignment.Center) {
                Text(label, style = NearbyTheme.type.label, color = if (selected == key) c.onAccent else c.textSecondary)
            }
        }
    }
}

@Composable
fun NumberField(label: String, value: Int?, onChange: (Int?) -> Unit, modifier: Modifier = Modifier, error: String? = null, helper: String? = null) =
    NearbyTextField(value?.toString() ?: "", { onChange(it.filter(Char::isDigit).take(5).toIntOrNull()) }, label, modifier, error = error, helper = helper,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))

/** Picks a public venue: searches Places (via backend), and shows the pin it will use. */
@Composable
fun VenuePickerSheet(initialQuery: String, center: GeoPoint, search: suspend (String) -> List<Place>, onPick: (Place) -> Unit, onDismiss: () -> Unit) {
    var q by remember { mutableStateOf(initialQuery) }
    var results by remember { mutableStateOf<List<Place>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(q) {
        if (q.trim().length < 2) { results = emptyList(); return@LaunchedEffect }
        delay(350); loading = true; error = null
        runCatching { search(q) }.onSuccess { results = it }.onFailure { error = it.userMessage() }
        loading = false
    }
    val c = NearbyTheme.colors
    NearbyBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = Spacing.lg)) {
            Text("Choose a public meeting place", style = NearbyTheme.type.title)
            Spacer(Modifier.height(4.dp))
            Text("Pick a public venue — parks, cafés, sports grounds. Never use a home address.", style = NearbyTheme.type.bodySmall, color = c.textSecondary)
            Spacer(Modifier.height(Spacing.md))
            SearchField(q, { q = it }, "Search venues", autoFocus = true)
            Spacer(Modifier.height(Spacing.sm))
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
            if (error != null) Text(error!!, color = c.danger, style = NearbyTheme.type.bodySmall)
        }
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(results, key = { it.id }) { p ->
                Row(Modifier.fillMaxWidth().clickable { onPick(p) }.padding(horizontal = Spacing.lg, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Place, null, tint = c.accent)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(asTyped(p.name), style = NearbyTheme.type.label)
                        Text(listOfNotNull(p.address, Geo.formatKm(Geo.roundedKm(Geo.distanceMeters(center, GeoPoint(p.latitude, p.longitude))))).joinToString(" · "),
                            style = NearbyTheme.type.bodySmall, color = c.textSecondary, maxLines = 1)
                    }
                    if (p.isSample) SampleBadge()
                }
            }
        }
        if (results.isNotEmpty()) Text("Results: Google Places", style = NearbyTheme.type.labelSmall, color = c.textTertiary, modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 8.dp))
    }
}

@Composable
fun rememberImagePicker(onPicked: (android.net.Uri) -> Unit) =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) onPicked(uri) }

fun imageOnly() = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

@Composable
fun CoverPickerField(coverUrl: String?, localPreview: android.net.Uri?, category: String?, onPick: () -> Unit, uploading: Boolean) {
    val c = NearbyTheme.colors
    Box(Modifier.fillMaxWidth().height(180.dp).clip(Radius.card).border(1.dp, c.border, Radius.card).clickable(onClick = onPick)) {
        CoverImage(localPreview?.toString() ?: coverUrl, category, "Cover photo", Modifier.fillMaxSize())
        Row(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
            NearbyBadge(if (uploading) "Uploading…" else if (coverUrl == null && localPreview == null) "Add cover photo" else "Change cover", BadgeTone.OnImage, icon = Icons.Outlined.AddPhotoAlternate)
        }
    }
}

@Composable
fun SafetyNote(text: String = "Meet in public places, tell a friend where you're going, and report anything that feels off.") {
    InlineBanner(text, Icons.Outlined.Shield, tone = BadgeTone.Accent)
}

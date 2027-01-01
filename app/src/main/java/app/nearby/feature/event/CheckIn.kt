package app.nearby.feature.event

import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import app.nearby.core.data.repository.EventRepository
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.navigation.CheckInRoute
import app.nearby.navigation.UserProfileRoute
import app.nearby.ui.*
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/** Draws [text] as a QR code on the device (no network). */
fun qrBitmap(text: String, size: Int = 512): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val px = IntArray(size * size) { i -> if (m[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

private val timeFmt get() = DateTimeFormatter.ofPattern("h:mm a").withZone(ZoneId.systemDefault())

// ================================================================== attendee: my pass
/** The attendee's paperless pass: QR code + readable code. Loads from cache when there's no signal at the venue. */
@Composable
fun PassSheet(eventId: String, title: String, whenText: String, load: suspend () -> EventPass, onDismiss: () -> Unit) {
    var pass by remember { mutableStateOf<EventPass?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(eventId) { runCatching { load() }.onSuccess { pass = it }.onFailure { error = it.userMessage() } }
    val c = NearbyTheme.colors
    NearbyBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg).padding(bottom = Spacing.xl), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Your pass", style = NearbyTheme.type.title)
            Text(title, style = NearbyTheme.type.label, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
            Text(whenText, style = NearbyTheme.type.bodySmall, color = c.textSecondary)
            Spacer(Modifier.height(Spacing.md))
            val p = pass
            when {
                p != null -> {
                    val bmp = remember(p.payload) { qrBitmap(p.payload).asImageBitmap() }
                    Box(Modifier.size(240.dp).clip(Radius.card).background(Color.White).padding(12.dp)) {
                        Image(bmp, "Pass QR code for $title", Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
                    }
                    Spacer(Modifier.height(Spacing.md))
                    Text(CheckIn.format(p.code), fontFamily = FontFamily.Monospace, fontSize = 26.sp, letterSpacing = 3.sp,
                        modifier = Modifier.semantics { contentDescription = tr("Pass code ${p.code.toList().joinToString(" ")}") })
                    Spacer(Modifier.height(Spacing.sm))
                    if (p.checkedInAt != null) NearbyBadge("Checked in at ${timeFmt.format(p.checkedInAt)}", BadgeTone.Success, icon = Icons.Filled.CheckCircle)
                    else Text("Show this at the door. The host scans it or types the code. It works without signal once opened.",
                        style = NearbyTheme.type.bodySmall, color = c.textSecondary, textAlign = TextAlign.Center)
                    if (p.isSample) { Spacer(Modifier.height(Spacing.sm)); SampleBadge() }
                    Spacer(Modifier.height(Spacing.md))
                    val context = LocalContext.current
                    NearbyButton("Save or share pass image", {
                        val file = app.nearby.platform.Links.passImage(context, title, whenText, p.code, qrBitmap(p.payload))
                        app.nearby.platform.Links.shareText(context, "My pass for $title ($whenText): ${CheckIn.format(p.code)}", file)
                    }, Modifier.fillMaxWidth(), ButtonVariant.Secondary, icon = Icons.Outlined.Download)
                }
                error != null -> InlineBanner(error!!, Icons.Outlined.ErrorOutline)
                else -> CircularProgressIndicator(Modifier.padding(Spacing.xl), color = c.accent)
            }
        }
    }
}

// ================================================================== organizer: door list
data class CheckInUi(val guests: Loadable<List<Guest>> = Loadable(), val busy: Boolean = false, val lastResult: String? = null, val lastOk: Boolean = true)

@HiltViewModel
class CheckInViewModel @Inject constructor(handle: SavedStateHandle, private val events: EventRepository) : ViewModel() {
    private val route = handle.toRoute<CheckInRoute>()
    val eventId = route.eventId
    val title = route.title
    private val _ui = MutableStateFlow(CheckInUi())
    val ui: StateFlow<CheckInUi> = _ui

    init { load() }

    fun load() = viewModelScope.launch {
        _ui.update { it.copy(guests = it.guests.loading()) }
        runCatching { events.guests(eventId) }
            .onSuccess { l -> _ui.update { it.copy(guests = it.guests.success(l)) } }
            .onFailure { e -> _ui.update { it.copy(guests = it.guests.failure(e)) } }
    }

    private fun replace(g: Guest) = _ui.update { u ->
        val list = u.guests.data.orEmpty()
        u.copy(guests = u.guests.copy(data = if (list.any { it.user.id == g.user.id }) list.map { if (it.user.id == g.user.id) g else it } else list + g))
    }

    private fun result(text: String, ok: Boolean) = _ui.update { it.copy(lastResult = text, lastOk = ok, busy = false) }

    /** A scanned QR payload or a typed code. */
    fun submit(raw: String) = viewModelScope.launch {
        when (val p = CheckIn.parse(raw, eventId)) {
            PassInput.Invalid -> result("That isn't a Nearby pass code.", false)
            PassInput.WrongEvent -> result("This pass is for a different event.", false)
            is PassInput.Valid -> {
                val before = _ui.value.guests.data.orEmpty()
                _ui.update { it.copy(busy = true) }
                runCatching { events.checkInByCode(eventId, p.code) }
                    .onSuccess { g ->
                        val already = before.firstOrNull { it.user.id == g.user.id }?.isCheckedIn == true
                        replace(g)
                        result(if (already) "${g.user.fullName} was already checked in at ${timeFmt.format(g.checkedInAt)}." else "${g.user.fullName} is checked in.", !already)
                    }
                    .onFailure { result(it.userMessage(), false) }
            }
        }
    }

    fun toggle(g: Guest) = viewModelScope.launch {
        _ui.update { it.copy(busy = true) }
        runCatching { events.setCheckedIn(eventId, g.user.id, !g.isCheckedIn) }
            .onSuccess { n -> replace(n); result(if (n.isCheckedIn) "${n.user.fullName} is checked in." else "Check-in undone for ${n.user.fullName}.", true) }
            .onFailure { result(it.userMessage(), false) }
    }

    fun scanFailed() = result("Couldn't open the scanner. Type the code instead.", false)
}

@Composable
fun CheckInScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: CheckInViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    val context = LocalContext.current
    var code by remember { mutableStateOf("") }
    var undo by remember { mutableStateOf<Guest?>(null) }
    val scan = {
        val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
        GmsBarcodeScanning.getClient(context, opts).startScan()
            .addOnSuccessListener { b -> b.rawValue?.let(vm::submit) }
            .addOnFailureListener { vm.scanFailed() }
        Unit
    }
    NearbyScaffold("Check in guests", onBack, subtitle = vm.title) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.padding(horizontal = Spacing.gutter)) {
                NearbyButton("Scan a pass", scan, Modifier.fillMaxWidth(), icon = Icons.Outlined.QrCodeScanner)
                Spacer(Modifier.height(Spacing.sm))
                val submit = { if (code.isNotBlank()) { vm.submit(code); code = "" } }
                NearbyTextField(code, { code = it.uppercase().take(12) }, "Or type the code", placeholder = "ABCD-2345",
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    trailing = { TextButton(onClick = submit, enabled = !ui.busy && code.isNotBlank()) { Text("Check in", color = c.accent) } })
                ui.lastResult?.let { msg ->
                    Spacer(Modifier.height(Spacing.sm))
                    InlineBanner(msg, if (ui.lastOk) Icons.Filled.CheckCircle else Icons.Outlined.ErrorOutline, tone = if (ui.lastOk) BadgeTone.Success else BadgeTone.Warning)
                }
                ui.guests.data?.let { list ->
                    Spacer(Modifier.height(Spacing.md))
                    Text(CheckIn.progress(list), style = NearbyTheme.type.titleSmall)
                    Text("Tap a name to check someone in without a pass.", style = NearbyTheme.type.labelSmall, color = c.textTertiary)
                }
            }
            Box(Modifier.weight(1f)) {
                LoadableContent(ui.guests, { vm.load() }) { list ->
                    val ordered = CheckIn.order(list)
                    if (ordered.isEmpty()) EmptyState(Icons.Outlined.People, "No one going yet", "People who RSVP as going show up here with their passes.")
                    else LazyColumn {
                        items(ordered, key = { it.user.id }) { g ->
                            UserRow(g.user, subtitle = g.checkedInAt?.let { "Checked in ${timeFmt.format(it)}" } ?: "Not here yet",
                                onClick = { if (g.isCheckedIn) undo = g else vm.toggle(g) }) {
                                if (g.isCheckedIn) Icon(Icons.Filled.CheckCircle, "Checked in", tint = c.success)
                                else TextButton(onClick = { vm.toggle(g) }, enabled = !ui.busy) { Text("Check in", color = c.accent) }
                            }
                        }
                    }
                }
            }
        }
    }
    undo?.let { g -> ConfirmDialog("Undo check-in for ${g.user.fullName}?", "They'll show as not here yet.", "Undo", { vm.toggle(g); undo = null }, { undo = null }, false) }
}

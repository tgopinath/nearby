package app.nearby.feature.settings

import com.baniantree.lang.Lang
import com.baniantree.lang.LanguageDialog
import com.baniantree.lang.Text
import com.baniantree.lang.tr
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.nearby.BuildConfig
import app.nearby.core.data.local.SettingsStore
import app.nearby.core.data.repository.AuthRepository
import app.nearby.core.data.repository.PremiumRepository
import app.nearby.core.data.repository.SocialRepository
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.navigation.*
import app.nearby.platform.*
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val auth: AuthRepository, private val social: SocialRepository, private val settings: SettingsStore, val billing: BillingManager, private val premium: PremiumRepository,
) : ViewModel() {
    val prefs = MutableStateFlow(Loadable<UserPreferences>())
    val theme = settings.settings.map { it.theme }.stateIn(viewModelScope, SharingStarted.Eagerly, "dark")
    val message = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val busy = MutableStateFlow(false)
    val blocked = MutableStateFlow(Loadable<List<UserSummary>>())
    val isDemo = auth.isDemo
    val isPremium get() = premium.isPremium
    val profile get() = auth.profile

    init { loadPrefs() }
    fun loadPrefs() = viewModelScope.launch {
        prefs.update { it.loading() }
        runCatching { social.preferences() }.onSuccess { p -> prefs.update { it.success(p) } }.onFailure { e -> prefs.update { it.failure(e) } }
    }
    fun update(f: (UserPreferences) -> UserPreferences) = viewModelScope.launch {
        val cur = prefs.value.data ?: return@launch
        val next = f(cur); prefs.update { it.copy(data = next) }
        runCatching { social.savePreferences(next) }.onFailure { prefs.update { s -> s.copy(data = cur) }; message.emit(it.userMessage()) }
    }
    fun setTheme(t: String) = viewModelScope.launch { settings.setTheme(t) }
    fun loadBlocked() = viewModelScope.launch {
        blocked.update { it.loading() }
        runCatching { social.blocked() }.onSuccess { l -> blocked.update { it.success(l) } }.onFailure { e -> blocked.update { it.failure(e) } }
    }
    fun unblock(u: UserSummary) = viewModelScope.launch { runCatching { social.setBlocked(u.id, false) }.onSuccess { loadBlocked() }.onFailure { message.emit(it.userMessage()) } }
    fun signOut(onDone: () -> Unit) = viewModelScope.launch { auth.signOut(); onDone() }
    fun deleteAccount(onDone: () -> Unit) = viewModelScope.launch {
        busy.value = true
        runCatching { auth.deleteAccount() }.onSuccess { onDone() }.onFailure { message.emit(it.userMessage()) }
        busy.value = false
    }
    fun export(onFile: (File) -> Unit, dir: File) = viewModelScope.launch {
        busy.value = true
        runCatching { auth.exportData() }.onSuccess { json -> val f = File(dir.apply { mkdirs() }, "nearby-data-export.json"); f.writeText(json); onFile(f) }.onFailure { message.emit(it.userMessage()) }
        busy.value = false
    }
}

@Composable
fun SettingsScreen(onBack: () -> Unit, navigate: (Any) -> Unit, onSignedOut: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val c = NearbyTheme.colors
    val context = LocalContext.current
    val theme by vm.theme.collectAsState()
    val busy by vm.busy.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.message.collect { snackbar.showSnackbar(tr(it)) } }
    var confirm by remember { mutableStateOf<String?>(null) }
    var typed by remember { mutableStateOf("") }
    var pickLanguage by remember { mutableStateOf(false) }
    if (pickLanguage) LanguageDialog { pickLanguage = false }
    NearbyScaffold("Settings", onBack, snackbar = snackbar) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState())) {
            if (vm.isDemo) DemoModeBanner(Modifier.padding(bottom = Spacing.sm))
            Group("Account")
            SettingsRow("Edit profile", icon = Icons.Outlined.Person, onClick = { navigate(EditProfileRoute) })
            SettingsRow("Nearby Premium", subtitle = if (vm.isPremium) "Active" else "More events, advanced filters", icon = Icons.Outlined.WorkspacePremium, onClick = { navigate(PremiumRoute()) })
            SettingsRow("Location", subtitle = "Change your city or area", icon = Icons.Outlined.Place, onClick = { navigate(ManualCity(fromSettings = true)) })
            Group("Privacy & safety")
            SettingsRow("Privacy", subtitle = "Messages, attendance, discoverability", icon = Icons.Outlined.Lock, onClick = { navigate(PrivacyRoute) })
            SettingsRow("Blocked people", icon = Icons.Outlined.Block, onClick = { navigate(BlockedRoute) })
            SettingsRow("Location permission", subtitle = "Foreground only. Manage in Android settings", icon = Icons.Outlined.MyLocation, onClick = {
                context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            })
            Group("Notifications")
            SettingsRow("Notification preferences", icon = Icons.Outlined.Notifications, onClick = { navigate(NotificationPrefsRoute) })
            Group("Appearance")
            SettingsRow("Language", subtitle = Lang.currentName, icon = Icons.Outlined.Language, onClick = { pickLanguage = true })
            Box(Modifier.padding(horizontal = Spacing.gutter, vertical = Spacing.sm)) {
                SegmentedChoice(listOf("dark" to "Dark", "light" to "Light", "system" to "System"), theme, vm::setTheme)
            }
            Group("Your data")
            SettingsRow("Download my data", subtitle = "A JSON copy of your profile, content and activity", icon = Icons.Outlined.Download, onClick = {
                vm.export({ f ->
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Save your data")))
                }, File(context.cacheDir, "shares"))
            })
            SettingsRow("Terms of service", icon = Icons.Outlined.Description, onClick = { Links.openExternal(context, "${Links.WEB}/terms") })
            SettingsRow("Privacy policy", icon = Icons.Outlined.PrivacyTip, onClick = { Links.openExternal(context, "${Links.WEB}/privacy") })
            SettingsRow("Community guidelines & safety", icon = Icons.Outlined.Shield, onClick = { Links.openExternal(context, "${Links.WEB}/safety") })
            Group("")
            SettingsRow("Sign out", icon = Icons.AutoMirrored.Outlined.Logout, onClick = { confirm = "signout" })
            SettingsRow("Delete account", subtitle = "Permanently delete your account and data", icon = Icons.Outlined.DeleteForever, onClick = { confirm = "delete" })
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
            Text("Nearby ${BuildConfig.VERSION_NAME} · Map data © Google / OpenStreetMap contributors · Event data may come from Ticketmaster",
                style = NearbyTheme.type.labelSmall, color = c.textTertiary, modifier = Modifier.padding(Spacing.gutter))
            Spacer(Modifier.height(Spacing.xl))
        }
    }
    when (confirm) {
        "signout" -> ConfirmDialog("Sign out?", "You can sign back in any time.", "Sign out", { confirm = null; com.baniantree.signin.GoogleSignIn.signedOut(context); vm.signOut(onSignedOut) }, { confirm = null })
        "delete" -> AlertDialog(onDismissRequest = { confirm = null }, containerColor = c.surface,
            title = { Text("Delete your account?") },
            text = { Column {
                Text("This permanently deletes your profile, events, activities, messages and saved items. Communities you own move to another admin, or are removed. This can't be undone.",
                    color = c.textSecondary)
                Spacer(Modifier.height(Spacing.md))
                NearbyTextField(typed, { typed = it }, "Type DELETE to confirm")
            } },
            confirmButton = { TextButton(onClick = { confirm = null; com.baniantree.signin.GoogleSignIn.signedOut(context); vm.deleteAccount(onSignedOut) }, enabled = typed == "DELETE") { Text("Delete forever", color = c.danger) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

@Composable private fun Group(title: String) {
    Spacer(Modifier.height(Spacing.md))
    if (title.isNotEmpty()) Text(title.uppercase(), style = NearbyTheme.type.overline, color = NearbyTheme.colors.textTertiary, modifier = Modifier.padding(horizontal = Spacing.gutter, vertical = 4.dp))
}

@Composable
fun PrivacyScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val state by vm.prefs.collectAsState()
    NearbyScaffold("Privacy", onBack) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(state, { vm.loadPrefs() }) { p ->
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Who can message you", style = NearbyTheme.type.label, modifier = Modifier.padding(Spacing.gutter))
                    Box(Modifier.padding(horizontal = Spacing.gutter)) {
                        SegmentedChoice(listOf("everyone" to "Everyone", "followers" to "Followers", "mutuals" to "Mutuals", "nobody" to "No one"),
                            when (p.privacy.allowDms) { DmPolicy.EVERYONE -> "everyone"; DmPolicy.FOLLOWERS -> "followers"; DmPolicy.MUTUALS -> "mutuals"; DmPolicy.NOBODY -> "nobody" },
                            { k -> vm.update { it.copy(privacy = it.privacy.copy(allowDms = DmPolicy.entries.first { e -> e.name.lowercase() == k })) } })
                    }
                    Text("Group chats for events, activities and communities you join are not affected.", style = NearbyTheme.type.labelSmall,
                        color = NearbyTheme.colors.textTertiary, modifier = Modifier.padding(horizontal = Spacing.gutter, vertical = 6.dp))
                    Text("Who can see the events you're going to", style = NearbyTheme.type.label, modifier = Modifier.padding(Spacing.gutter))
                    Box(Modifier.padding(horizontal = Spacing.gutter)) {
                        SegmentedChoice(AttendanceVisibility.entries.map { it.name to it.label }, p.privacy.attendance.name,
                            { k -> vm.update { it.copy(privacy = it.privacy.withAttendance(AttendanceVisibility.valueOf(k))) } })
                    }
                    Text(when (p.privacy.attendance) {
                        AttendanceVisibility.EVERYONE -> "You appear in attendee lists, and people who follow you see you under 'Friends going'."
                        AttendanceVisibility.FOLLOWING -> "Only people you follow see you in attendee lists and under 'Friends going'."
                        AttendanceVisibility.NOBODY -> "Only the organizer sees that you're going (they need it for the door list)."
                    }, style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textTertiary, modifier = Modifier.padding(horizontal = Spacing.gutter, vertical = 6.dp))
                    SettingsRow("Show communities I've joined", trailing = { NearbySwitch(p.privacy.showCommunities) { v -> vm.update { it.copy(privacy = it.privacy.copy(showCommunities = v)) } } })
                    SettingsRow("Appear in search", subtitle = "People can find you by name or username", trailing = {
                        NearbySwitch(p.privacy.discoverable) { v -> vm.update { it.copy(privacy = it.privacy.copy(discoverable = v)) } } })
                    InlineBanner("Your exact location is never shown to anyone. Distances are rounded and only venues appear on the map.",
                        Icons.Outlined.VisibilityOff, Modifier.padding(Spacing.gutter), BadgeTone.Success)
                }
            }
        }
    }
}

@Composable
fun NotificationPrefsScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val state by vm.prefs.collectAsState()
    NearbyScaffold("Notifications", onBack) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(state, { vm.loadPrefs() }) { p ->
                val n = p.notifications
                fun set(f: (NotificationSettings) -> NotificationSettings) = vm.update { it.copy(notifications = f(it.notifications)) }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SettingsRow("New events near you", trailing = { NearbySwitch(n.nearbyEvents) { v -> set { it.copy(nearbyEvents = v) } } })
                    SettingsRow("Invitations", subtitle = "Event, activity and community invites", trailing = { NearbySwitch(n.invitations) { v -> set { it.copy(invitations = v) } } })
                    SettingsRow("Join requests & approvals", trailing = { NearbySwitch(n.joinRequests) { v -> set { it.copy(joinRequests = v) } } })
                    SettingsRow("Community updates", subtitle = "Announcements and new members", trailing = { NearbySwitch(n.community) { v -> set { it.copy(community = v) } } })
                    SettingsRow("Reminders & cancellations", trailing = { NearbySwitch(n.reminders) { v -> set { it.copy(reminders = v) } } })
                    SettingsRow("Messages", trailing = { NearbySwitch(n.messages) { v -> set { it.copy(messages = v) } } })
                    SettingsRow("New followers", trailing = { NearbySwitch(n.follows) { v -> set { it.copy(follows = v) } } })
                    SettingsRow("Promotions & tips", subtitle = "Off by default", trailing = { NearbySwitch(n.promotional) { v -> set { it.copy(promotional = v) } } })
                    Text("Daily limit: at most ${n.dailyPushCap} push notifications a day (messages aside).", style = NearbyTheme.type.labelSmall,
                        color = NearbyTheme.colors.textTertiary, modifier = Modifier.padding(Spacing.gutter))
                    Slider(n.dailyPushCap.toFloat(), { v -> set { it.copy(dailyPushCap = v.toInt()) } }, valueRange = 1f..12f, steps = 10, modifier = Modifier.padding(horizontal = Spacing.gutter))
                }
            }
        }
    }
}

@Composable
fun BlockedScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val state by vm.blocked.collectAsState()
    LaunchedEffect(Unit) { vm.loadBlocked() }
    NearbyScaffold("Blocked people", onBack) { pad ->
        Box(Modifier.padding(pad)) {
            LoadableContent(state, { vm.loadBlocked() }) { list ->
                if (list.isEmpty()) EmptyState(Icons.Outlined.Block, "No one blocked", "People you block can't see your profile, find you in search or message you.")
                else LazyColumn { items(list, key = { it.id }) { u -> UserRow(u) { TextButton(onClick = { vm.unblock(u) }) { Text("Unblock", color = NearbyTheme.colors.accent) } } } }
            }
        }
    }
}

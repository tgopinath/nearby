package app.nearby.feature.messages

import com.baniantree.lang.asTyped
import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import app.nearby.core.data.remote.LiveEvent
import app.nearby.core.data.repository.*
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*
import app.nearby.navigation.*
import app.nearby.platform.Analytics
import app.nearby.platform.ImageCompressor
import app.nearby.platform.SyncWorker
import app.nearby.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

// ================================================================== inbox
@HiltViewModel
class InboxViewModel @Inject constructor(private val repo: MessagingRepository, auth: AuthRepository) : ViewModel() {
    val state = MutableStateFlow(Loadable<List<Conversation>>())
    val isDemo = auth.isDemo
    init { load() }
    fun load() = viewModelScope.launch {
        if (state.value.data == null) repo.cachedConversations().takeIf { it.isNotEmpty() }?.let { c -> state.update { it.copy(data = c) } }
        state.update { it.loading() }
        runCatching { repo.conversations() }.onSuccess { l -> state.update { it.success(l) } }.onFailure { e -> state.update { it.failure(e) } }
    }
}

@Composable
fun InboxScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: InboxViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val c = NearbyTheme.colors
    NearbyScaffold("Messages", onBack) { pad ->
        Column(Modifier.padding(pad)) {
            TabRow(tab, containerColor = c.background, contentColor = c.text) {
                Tab(tab == 0, { tab = 0 }, text = { Text("Direct") }); Tab(tab == 1, { tab = 1 }, text = { Text("Groups") })
            }
            LoadableContent(state, { vm.load() }) { all ->
                val list = all.filter { if (tab == 0) it.type == ConversationType.DIRECT else it.type != ConversationType.DIRECT }
                if (list.isEmpty()) EmptyState(Icons.Outlined.Forum, if (tab == 0) "No messages yet" else "No group chats yet",
                    if (tab == 0) "Say hi to someone you met at an event." else "Join an event, activity or community to get its group chat.")
                else LazyColumn {
                    items(list, key = { it.id }) { cv ->
                        Row(Modifier.fillMaxWidth().clickable { navigate(ChatRoute(cv.id, cv.title.orEmpty())) }.padding(horizontal = Spacing.gutter, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                if (cv.type == ConversationType.DIRECT) Avatar(cv.avatarUrl, cv.title ?: "?", 52.dp)
                                else CoverImage(null, when (cv.type) { ConversationType.EVENT -> "festivals"; ConversationType.ACTIVITY -> "sports"; else -> "social" }, null,
                                    Modifier.size(52.dp).clip(Radius.button), iconSize = 22.dp)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(asTyped(cv.title ?: tr("Chat")), style = NearbyTheme.type.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    cv.lastMessageAt?.let { Text(Format.relative(it), style = NearbyTheme.type.labelSmall, color = if (cv.unread > 0) c.accent else c.textTertiary) }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (cv.isMuted) { Icon(Icons.Outlined.NotificationsOff, "Muted", Modifier.size(14.dp), tint = c.textTertiary); Spacer(Modifier.width(4.dp)) }
                                    Text(asTyped(cv.lastMessagePreview ?: tr(if (cv.type == ConversationType.DIRECT) "Start the conversation" else "${cv.memberCount} members")),
                                        style = NearbyTheme.type.bodySmall, color = if (cv.unread > 0) c.text else c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    if (cv.unread > 0) Box(Modifier.size(22.dp).clip(RoundedCornerShape(50)).background(c.accent), contentAlignment = Alignment.Center) {
                                        Text("${cv.unread}", style = NearbyTheme.type.overline, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ================================================================== chat
data class ChatUi(val title: String, val conversation: Conversation? = null, val loadingOlder: Boolean = false, val hasMore: Boolean = true,
                  val error: String? = null, val myId: String? = null, val uploading: Boolean = false)

@HiltViewModel
class ChatViewModel @Inject constructor(
    handle: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val repo: MessagingRepository,
    private val social: SocialRepository,
    private val analytics: Analytics,
    auth: AuthRepository,
) : ViewModel() {
    private val route = handle.toRoute<ChatRoute>()
    val id = route.id
    private val _ui = MutableStateFlow(ChatUi(route.title, myId = auth.userId))
    val ui: StateFlow<ChatUi> = _ui
    val messages = repo.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val draft = MutableStateFlow("")
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private val mediaUrls = mutableMapOf<String, MutableStateFlow<String?>>()

    init {
        viewModelScope.launch {
            runCatching { repo.conversations().firstOrNull { it.id == id } }.getOrNull()?.let { c -> _ui.update { it.copy(conversation = c, title = c.title ?: it.title) } }
            runCatching { _ui.update { it.copy(hasMore = repo.loadPage(id, null)) } }.onFailure { e -> _ui.update { it.copy(error = e.userMessage()) } }
            repo.markRead(id)
        }
        // Supabase Realtime: new messages stream straight into the Room cache the UI observes.
        viewModelScope.launch {
            repo.live(id).catch { }.collect { ev -> if (ev is LiveEvent.NewMessage && ev.message.conversationId == id) { repo.onLive(ev.message); repo.markRead(id) } }
        }
    }

    fun loadOlder() {
        val oldest = messages.value.lastOrNull()?.createdAt ?: return
        if (_ui.value.loadingOlder || !_ui.value.hasMore) return
        viewModelScope.launch {
            _ui.update { it.copy(loadingOlder = true) }
            runCatching { repo.loadPage(id, oldest) }.onSuccess { more -> _ui.update { it.copy(hasMore = more) } }
            _ui.update { it.copy(loadingOlder = false) }
        }
    }

    fun send() {
        val text = draft.value.trim().takeIf { it.isNotEmpty() } ?: return
        draft.value = ""
        viewModelScope.launch {
            runCatching { repo.send(id, text) }.onSuccess { analytics.track("message_sent", mapOf("type" to (_ui.value.conversation?.type?.name ?: "chat"))) }
                .onFailure { toast.emit(it.userMessage()) }
            SyncWorker.runNow(context)   // delivers anything that failed offline once we're back online
        }
    }

    fun sendImage(uri: Uri) = viewModelScope.launch {
        _ui.update { it.copy(uploading = true) }
        val bytes = ImageCompressor.compress(context, uri, 1280) ?: run { toast.emit("Couldn't read that image"); _ui.update { it.copy(uploading = false) }; return@launch }
        runCatching { repo.send(id, null, repo.upload(id, bytes)) }.onFailure { toast.emit(it.userMessage()) }
        _ui.update { it.copy(uploading = false) }
    }

    fun mediaUrl(path: String): StateFlow<String?> = mediaUrls.getOrPut(path) {
        MutableStateFlow<String?>(if (path.startsWith("http") || path.startsWith("file")) path else null).also { f ->
            if (f.value == null) viewModelScope.launch { f.value = runCatching { repo.mediaUrl(path) }.getOrNull() }
        }
    }

    fun retry(m: ChatMessage) = viewModelScope.launch { runCatching { repo.retry(m.clientId) }.onFailure { toast.emit(it.userMessage()) } }
    fun discard(m: ChatMessage) = viewModelScope.launch { repo.discard(m.clientId) }
    fun report(m: ChatMessage, r: ReportReason) = viewModelScope.launch { m.serverId?.let { runCatching { social.reportMessage(it, m.senderId, r) } }; toast.emit("Message reported") }
    fun blockOther() = viewModelScope.launch { _ui.value.conversation?.otherUserId?.let { runCatching { social.setBlocked(it, true) }.onSuccess { toast.emit("Blocked") } } }
    fun toggleMute() = viewModelScope.launch {
        val c = _ui.value.conversation ?: return@launch
        runCatching { repo.setMuted(id, !c.isMuted) }.onSuccess { _ui.update { it.copy(conversation = c.copy(isMuted = !c.isMuted)) }; toast.emit(if (!c.isMuted) "Muted" else "Unmuted") }
    }
    fun leave(onDone: () -> Unit) = viewModelScope.launch { runCatching { repo.leave(id) }.onSuccess { onDone() }.onFailure { toast.emit(it.userMessage()) } }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(onBack: () -> Unit, navigate: (Any) -> Unit, vm: ChatViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val messages by vm.messages.collectAsState()
    val draft by vm.draft.collectAsState()
    val c = NearbyTheme.colors
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.toast.collect { snackbar.showSnackbar(tr(it)) } }
    val list = rememberLazyListState()
    LaunchedEffect(messages.firstOrNull()?.clientId) { if (messages.isNotEmpty()) list.animateScrollToItem(0) }
    val nearTop by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= messages.size - 3 } ?: false } }
    LaunchedEffect(nearTop) { if (nearTop) vm.loadOlder() }
    var menu by remember { mutableStateOf(false) }
    var actionOn by remember { mutableStateOf<ChatMessage?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }
    val picker = rememberImagePicker(vm::sendImage)
    val isDirect = ui.conversation?.type == ConversationType.DIRECT

    NearbyScaffold(ui.title.ifBlank { "Chat" }, onBack, snackbar = snackbar,
        subtitle = ui.conversation?.let { if (it.type == ConversationType.DIRECT) null else "${it.memberCount} members" },
        actions = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Chat options") }
                DropdownMenu(menu, { menu = false }, containerColor = c.surface) {
                    if (isDirect) ui.conversation?.otherUserId?.let { uid -> DropdownMenuItem({ Text("View profile") }, { menu = false; navigate(UserProfileRoute(uid)) }) }
                    DropdownMenuItem({ Text(if (ui.conversation?.isMuted == true) "Unmute" else "Mute") }, { menu = false; vm.toggleMute() })
                    if (isDirect) DropdownMenuItem({ Text("Block", color = c.danger) }, { menu = false; vm.blockOther() })
                    else DropdownMenuItem({ Text("Leave group", color = c.danger) }, { menu = false; confirmLeave = true })
                }
            }
        },
        bottomBar = {
            Surface(color = c.surface) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
                    IconButton(onClick = { picker.launch(imageOnly()) }, enabled = !ui.uploading) {
                        if (ui.uploading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = c.accent) else Icon(Icons.Outlined.Image, "Send a photo", tint = c.textSecondary)
                    }
                    OutlinedTextField(draft, { vm.draft.value = it.take(4000) }, Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 5, shape = Radius.cardLarge,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.border, focusedContainerColor = c.background, unfocusedContainerColor = c.background))
                    IconButton(onClick = vm::send, enabled = draft.isNotBlank()) { Icon(Icons.AutoMirrored.Outlined.Send, "Send", tint = if (draft.isNotBlank()) c.accent else c.textTertiary) }
                }
            }
        }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), state = list, reverseLayout = true, contentPadding = PaddingValues(horizontal = Spacing.gutter, vertical = Spacing.sm)) {
            if (messages.isEmpty() && ui.error == null) item { EmptyState(Icons.Outlined.WavingHand, "Say hello 👋", "Keep plans in public places. Never share passwords or payment codes.") }
            items(messages, key = { it.clientId }) { m ->
                val mine = m.senderId == ui.myId
                val idx = messages.indexOf(m)
                val showDay = idx == messages.lastIndex || LocalDate.ofInstant(messages[idx + 1].createdAt, ZoneId.systemDefault()) != LocalDate.ofInstant(m.createdAt, ZoneId.systemDefault())
                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                    if (showDay) Text(Format.dayTime(m.createdAt).substringBefore(" ·"), style = NearbyTheme.type.labelSmall, color = c.textTertiary,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp))
                    Column(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp, 18.dp, if (mine) 4.dp else 18.dp, if (mine) 18.dp else 4.dp))
                        .background(if (mine) c.accent else c.surface).combinedClickable(onClick = { if (m.state == SendState.FAILED) vm.retry(m) }, onLongClick = { actionOn = m })
                        .padding(horizontal = 12.dp, vertical = 8.dp)) {
                        m.mediaUrl?.let { path ->
                            val url by vm.mediaUrl(path).collectAsState()
                            CoverImage(url, null, "Photo", Modifier.size(220.dp, 180.dp).clip(Radius.badge))
                            if (m.content != null) Spacer(Modifier.height(6.dp))
                        }
                        m.content?.let { t -> Text(asTyped(t), style = NearbyTheme.type.body, color = if (mine) Color.White else c.text) }
                        Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                            Text(Format.messageTime(m.createdAt), style = NearbyTheme.type.labelSmall, color = if (mine) Color.White.copy(alpha = 0.7f) else c.textTertiary)
                            if (mine) {
                                Spacer(Modifier.width(4.dp))
                                Icon(when (m.state) { SendState.SENDING -> Icons.Outlined.Schedule; SendState.FAILED -> Icons.Outlined.ErrorOutline
                                    SendState.SENT -> if (m.readAt != null) Icons.Outlined.DoneAll else Icons.Outlined.Done },
                                    when (m.state) { SendState.SENDING -> "Sending"; SendState.FAILED -> "Not sent — tap to retry"; SendState.SENT -> if (m.readAt != null) "Read" else "Sent" },
                                    Modifier.size(14.dp), tint = if (m.state == SendState.FAILED) c.warning else Color.White.copy(alpha = 0.8f))
                            }
                        }
                    }
                    if (m.state == SendState.FAILED) Text("Not sent · tap to retry", style = NearbyTheme.type.labelSmall, color = c.warning)
                }
            }
            if (ui.loadingOlder) item { Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), color = c.accent) } }
        }
    }
    actionOn?.let { m ->
        NearbyBottomSheet({ actionOn = null }) {
            if (m.state == SendState.FAILED) {
                SheetAction(Icons.Outlined.Refresh, "Retry sending", { vm.retry(m); actionOn = null })
                SheetAction(Icons.Outlined.DeleteOutline, "Discard", { vm.discard(m); actionOn = null }, destructive = true)
            }
            if (m.senderId != ui.myId) {
                SheetAction(Icons.Outlined.Flag, "Report message as spam", { vm.report(m, ReportReason.SPAM); actionOn = null })
                SheetAction(Icons.Outlined.Report, "Report harassment", { vm.report(m, ReportReason.HARASSMENT); actionOn = null }, destructive = true)
            }
        }
    }
    if (confirmLeave) ConfirmDialog("Leave this group chat?", "You won't get new messages from this group.", "Leave", { confirmLeave = false; vm.leave(onBack) }, { confirmLeave = false }, true)
}

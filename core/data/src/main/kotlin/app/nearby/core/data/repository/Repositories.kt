package app.nearby.core.data.repository

import app.nearby.core.data.local.*
import app.nearby.core.data.remote.*
import app.nearby.core.data.supabase.SessionStore
import app.nearby.core.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Broadcast after any mutation so every screen showing that item refreshes. */
sealed interface ContentChange {
    data class Event(val id: String) : ContentChange
    data class Activity(val id: String) : ContentChange
    data class Community(val id: String) : ContentChange
    data class User(val id: String) : ContentChange
    data object Saved : ContentChange
    data object Profile : ContentChange
}

@Singleton
class ChangeBus @Inject constructor() {
    private val _changes = MutableSharedFlow<ContentChange>(extraBufferCapacity = 32)
    val changes: SharedFlow<ContentChange> = _changes
    fun emit(c: ContentChange) { _changes.tryEmit(c) }
}

// ================================================================== auth & profile
sealed interface AuthState {
    data object Loading : AuthState
    data object SignedOut : AuthState
    data class NeedsProfile(val userId: String) : AuthState
    data class SignedIn(val profile: Profile) : AuthState
}

@Singleton
class AuthRepository @Inject constructor(
    private val remote: RemoteDataSource,
    private val sessions: SessionStore,
    private val settings: SettingsStore,
    private val cache: JsonCache,
    private val db: NearbyDatabase,
    private val bus: ChangeBus,
) {
    private val _state = MutableStateFlow<AuthState>(AuthState.Loading)
    val state: StateFlow<AuthState> = _state
    val isDemo get() = remote.isDemo
    val userId: String? get() = sessions.session.value?.userId
    val profile: Profile? get() = (state.value as? AuthState.SignedIn)?.profile

    suspend fun restore() {
        val s = sessions.load() ?: run { _state.value = AuthState.SignedOut; return }
        val cached = cache.get("me", Profile.serializer())
        if (cached != null) _state.value = AuthState.SignedIn(cached)
        if (cached != null && remote is app.nearby.core.data.demo.DemoRemote) remote.adopt(cached)
        runCatching { remote.myProfile() }.onSuccess { p ->
            _state.value = if (p == null) AuthState.NeedsProfile(s.userId) else AuthState.SignedIn(p).also { cache.put("me", Profile.serializer(), p) }
            remote.touchDaily()
        }.onFailure { e ->
            if (e is NearbyException && e.isAuth) { sessions.save(null); _state.value = AuthState.SignedOut }
            else if (cached == null) _state.value = AuthState.NeedsProfile(s.userId)   // offline first launch after sign-in
        }
    }

    suspend fun sendOtp(phone: String) = remote.sendOtp(phone)
    suspend fun verifyOtp(phone: String, code: String) = onSession(remote.verifyOtp(phone, code))
    suspend fun signInWithGoogle(idToken: String, nonce: String?) = onSession(remote.signInWithGoogle(idToken, nonce))

    private suspend fun onSession(s: AuthSession): AuthState {
        sessions.save(s)
        val p = remote.myProfile()
        _state.value = if (p == null) AuthState.NeedsProfile(s.userId) else AuthState.SignedIn(p).also { cache.put("me", Profile.serializer(), p) }
        return _state.value
    }

    suspend fun usernameAvailable(u: String) = remote.usernameAvailable(u)

    suspend fun completeProfile(d: ProfileDraft): Profile {
        val p = remote.completeProfile(d.copy(referralCode = d.referralCode ?: settings.current().referralCode))
        cache.put("me", Profile.serializer(), p)
        settings.setInterests(d.interests)
        _state.value = AuthState.SignedIn(p)
        return p
    }

    suspend fun updateProfile(fullName: String, bio: String?, city: String?, area: String?, interests: List<String>, avatarUrl: String?, visibility: String): Profile {
        val p = remote.updateProfile(fullName, bio, city, area, interests, avatarUrl, visibility)
        cache.put("me", Profile.serializer(), p); _state.value = AuthState.SignedIn(p); bus.emit(ContentChange.Profile)
        return p
    }

    suspend fun refreshProfile() { runCatching { remote.myProfile() }.getOrNull()?.let { _state.value = AuthState.SignedIn(it); cache.put("me", Profile.serializer(), it) } }

    suspend fun signOut() {
        remote.signOut(); sessions.save(null); cache.clear(); db.messages().clear(); settings.clearAccountData()
        _state.value = AuthState.SignedOut
    }

    suspend fun deleteAccount() { remote.deleteAccount(); signOut() }
    suspend fun exportData() = remote.exportData()
}

// ================================================================== location & local settings
@Singleton
class LocationRepository @Inject constructor(private val settings: SettingsStore) {
    val location: Flow<BrowseLocation?> = settings.settings.map { it.location }.distinctUntilChanged()
    val radiusKm: Flow<Int> = settings.settings.map { it.radiusKm }.distinctUntilChanged()
    suspend fun current(): BrowseLocation = settings.current().location ?: DEFAULT
    suspend fun set(l: BrowseLocation) = settings.setLocation(l)
    suspend fun setRadius(km: Int) = settings.setRadius(km)
    companion object { val DEFAULT = BrowseLocation("Chennai", Cities.india.first().point, isFromDevice = false) }
}

// ================================================================== discovery
data class HomeFeed(
    val today: List<EventSummary> = emptyList(),
    val nearYou: List<EventSummary> = emptyList(),
    val trending: List<EventSummary> = emptyList(),
    val weekend: List<EventSummary> = emptyList(),
    val communities: List<CommunitySummary> = emptyList(),
    val needPeople: List<ActivitySummary> = emptyList(),
    val places: List<Place> = emptyList(),
    val recommended: List<EventSummary> = emptyList(),
    /** Why each "For you" event was picked (event id → short reason). */
    val reasons: Map<String, String> = emptyMap(),
    /** Events people you follow are going to (only those who let you see it). */
    val friends: List<EventSummary> = emptyList(),
    val online: List<EventSummary> = emptyList(),
    /** Movies and sports listed by ticketing sites; tickets are bought on their official pages. */
    val ticketed: List<EventSummary> = emptyList(),
) {
    val isEmpty get() = listOf(today, nearYou, trending, weekend, communities, needPeople, places, recommended, friends, online, ticketed).all { it.isEmpty() }
}

@kotlinx.serialization.Serializable
private data class HomeFeedCache(
    val today: List<EventSummary>, val nearYou: List<EventSummary>, val trending: List<EventSummary>, val weekend: List<EventSummary>,
    val communities: List<CommunitySummary>, val needPeople: List<ActivitySummary>, val places: List<Place>, val recommended: List<EventSummary>,
    val reasons: Map<String, String> = emptyMap(),
    val friends: List<EventSummary> = emptyList(), val online: List<EventSummary> = emptyList(), val ticketed: List<EventSummary> = emptyList(),
)

enum class HomeSection(val title: String) {
    TODAY("Happening today"), NEAR("Near you"), TRENDING("Trending around you"), WEEKEND("This weekend"),
    COMMUNITIES("Join a community"), NEED_PEOPLE("Activities looking for people"), PLACES("Popular places"), RECOMMENDED("Recommended for you"),
    FRIENDS("Where friends are going"), ONLINE("Online events"), TICKETED("Movies & sports"),
}

/** Categories for the Movies & sports section. */
val TICKETED_CATEGORIES: Set<String> = Categories.expand("movies") + Categories.expand("sports")

@Singleton
class DiscoveryRepository @Inject constructor(
    private val remote: RemoteDataSource,
    private val cache: JsonCache,
    private val searches: SearchDao,
    private val settings: SettingsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun cachedHome(loc: BrowseLocation, category: String?): HomeFeed? =
        cache.get(homeKey(loc, category), HomeFeedCache.serializer())?.let { HomeFeed(it.today, it.nearYou, it.trending, it.weekend, it.communities, it.needPeople, it.places, it.recommended, it.reasons, it.friends, it.online, it.ticketed) }

    private fun homeKey(loc: BrowseLocation, category: String?) = "home:${"%.2f".format(loc.point.latitude)}:${"%.2f".format(loc.point.longitude)}:${category ?: "all"}"

    /** Builds every Home section in parallel. Recommendations blend interests + popularity; never fabricated. */
    suspend fun home(loc: BrowseLocation, radiusKm: Int, category: String?, interests: List<String>): HomeFeed = coroutineScope {
        scope.launch { remote.syncExternalEvents(loc.point, radiusKm.coerceAtLeast(10)) }   // fire-and-forget licensed provider refresh
        val cats = category?.let { setOf(it) } ?: emptySet()
        val base = DiscoveryQuery(center = loc.point, radiusKm = radiusKm, categories = cats)
        val today = async { remote.events(base.copy(time = TimeWindow.TODAY), limit = 10) }
        val near = async { remote.events(base, sort = "distance", limit = 10) }
        val trending = async { remote.events(base.copy(radiusKm = maxOf(radiusKm, 25)), sort = "trending", limit = 10) }
        val weekend = async { remote.events(base.copy(time = TimeWindow.WEEKEND), limit = 10) }
        val comms = async { remote.communities(loc.point, maxOf(radiusKm, 25), cats, limit = 10) }
        val need = async { remote.activities(base.copy(needsPeople = true), limit = 10) }
        val places = async { runCatching { remote.places(loc.point, radiusKm.coerceAtMost(10), 10) }.getOrDefault(emptyList()) }
        val forYou = async {
            val picked = (if (category == null) interests.toSet() else cats)
            if (picked.isEmpty()) remote.events(base, sort = "popular", limit = 10)
            else remote.events(base.copy(categories = picked.flatMap { Categories.expand(it) }.toSet()), sort = "popular", limit = 10)
        }
        // what the user has gone to or saved, for on-device "For you" ranking (best effort: the feed never waits on a failure here)
        val history = async {
            runCatching { remote.myEvents() }.getOrDefault(emptyList()).filter { it.myRsvp != null && it.myRsvp != RsvpStatus.CANCELLED } +
                runCatching { remote.saved(loc.point).events }.getOrDefault(emptyList())
        }
        val friends = async { runCatching { remote.friendsEvents(loc.point, 10) }.getOrDefault(emptyList())
            .filter { category == null || Categories.expand(category).contains(it.category) } }
        val online = async { runCatching { remote.events(base.copy(online = OnlineMode.ONLY), limit = 10) }.getOrDefault(emptyList()) }
        val ticketed = async {
            val cats = if (category == null) TICKETED_CATEGORIES else TICKETED_CATEGORIES.intersect(Categories.expand(category))
            if (cats.isEmpty()) emptyList() else runCatching { remote.events(base.copy(radiusKm = maxOf(radiusKm, 25), categories = cats), limit = 20) }
                .getOrDefault(emptyList()).filter { it.isExternal }.take(10)
        }
        val pool = (today.await() + near.await() + trending.await() + weekend.await() + forYou.await()).distinctBy { it.id }
        val picks = ForYou.rank(pool.filter { category == null || Categories.expand(category).contains(it.category) }, interests, history.await())
        val recommended = picks.map { it.event }.ifEmpty { forYou.await() }
        val feed = HomeFeed(today.await(), near.await(), trending.await().filter { it.goingCount + it.interestedCount > 0 }, weekend.await(),
            comms.await().filter { it.myStatus != MembershipStatus.ACTIVE }, need.await().filter { !it.isFull && it.myStatus == null }, places.await(), recommended,
            picks.associate { it.event.id to it.reason }, friends.await(), online.await(), ticketed.await())
        cache.put(homeKey(loc, category), HomeFeedCache.serializer(),
            HomeFeedCache(feed.today, feed.nearYou, feed.trending, feed.weekend, feed.communities, feed.needPeople, feed.places, feed.recommended, feed.reasons,
                feed.friends, feed.online, feed.ticketed))
        feed
    }

    suspend fun events(q: DiscoveryQuery, offset: Int = 0, sort: String = q.sort.wire) = remote.events(q, sort, 20, offset)
    suspend fun friendsEvents(center: GeoPoint) = remote.friendsEvents(center, 50)
    suspend fun activities(q: DiscoveryQuery, offset: Int = 0) = remote.activities(q, 20, offset)
    suspend fun communities(center: GeoPoint, radiusKm: Int, categories: Set<String> = emptySet(), mine: Boolean = false, offset: Int = 0) =
        remote.communities(center, radiusKm, categories, mine, 20, offset)
    suspend fun places(center: GeoPoint, radiusKm: Int) = remote.places(center, radiusKm, 30)
    suspend fun venues(query: String, center: GeoPoint) = remote.searchVenues(query, center)

    suspend fun search(query: String, center: GeoPoint, radiusKm: Int, types: Set<String>, category: String?, window: TimeWindow): List<SearchResult> {
        val (from, to) = if (window == TimeWindow.ANY) (null to null) else TimeWindows.range(window)
        return remote.search(query.trim(), center, radiusKm, types, category, from, to)
    }
    val recentSearches: Flow<List<String>> = searches.recent().map { l -> l.map { it.query } }
    suspend fun addRecent(q: String) { if (q.isNotBlank()) searches.add(RecentSearchEntity(q.trim().lowercase(), System.currentTimeMillis())) }
    suspend fun clearRecent() = searches.clear()
    suspend fun popular() = runCatching { remote.popularSearches() }.getOrDefault(emptyList())
}

// ================================================================== events
@Singleton
class EventRepository @Inject constructor(private val remote: RemoteDataSource, private val cache: JsonCache, private val bus: ChangeBus) {
    suspend fun cached(id: String) = cache.get("event:$id", EventDetail.serializer())
    suspend fun get(id: String, from: GeoPoint?): EventDetail = remote.event(id, from).also { cache.put("event:$id", EventDetail.serializer(), it) }
    suspend fun rsvp(id: String, status: RsvpStatus) = remote.rsvp(id, status).also { bus.emit(ContentChange.Event(id)) }
    suspend fun setSaved(id: String, saved: Boolean) { remote.setSaved("event", id, saved); bus.emit(ContentChange.Event(id)); bus.emit(ContentChange.Saved) }
    suspend fun create(d: EventDraft) = remote.createEvent(d).also { bus.emit(ContentChange.Event(it)) }
    suspend fun update(id: String, d: EventDraft) { remote.updateEvent(id, d); bus.emit(ContentChange.Event(id)) }
    suspend fun cancel(id: String) { remote.setEventStatus(id, "cancelled"); bus.emit(ContentChange.Event(id)) }
    suspend fun delete(id: String) { remote.deleteEvent(id); bus.emit(ContentChange.Event(id)) }
    suspend fun attendees(id: String) = remote.eventAttendees(id)
    suspend fun removeAttendee(id: String, userId: String) { remote.removeAttendee(id, userId); bus.emit(ContentChange.Event(id)) }
    suspend fun mine() = remote.myEvents()
    suspend fun invite(type: String, id: String, userId: String) = remote.invite(type, id, userId)
    suspend fun report(id: String, reason: ReportReason, details: String?, organizerId: String?) = remote.report("event", id, organizerId, reason, details)

    // paperless check-in: the pass is cached so it still opens at a venue with no signal
    suspend fun pass(id: String): EventPass = runCatching { remote.myPass(id).also { cache.put("pass:$id", EventPass.serializer(), it) } }
        .getOrElse { e -> if (e is NearbyException && e.isOffline) cache.get("pass:$id", EventPass.serializer()) ?: throw e else throw e }
    suspend fun guests(id: String) = remote.guestList(id)
    suspend fun checkInByCode(id: String, code: String) = remote.checkInByCode(id, code)
    suspend fun setCheckedIn(id: String, userId: String, checkedIn: Boolean) = remote.setCheckedIn(id, userId, checkedIn)

    // tickets: the list is cached so passes still open with no signal
    suspend fun claimTicket(id: String, ticketTypeId: String) = remote.claimTicket(id, ticketTypeId).also { bus.emit(ContentChange.Event(id)) }
    suspend fun myTickets(): List<MyTicket> = runCatching { remote.myTickets().also { cache.put("tickets", ListSerializer(MyTicket.serializer()), it) } }
        .getOrElse { e -> if (e is NearbyException && e.isOffline) cache.get("tickets", ListSerializer(MyTicket.serializer())) ?: throw e else throw e }
    suspend fun friendsGoing(id: String) = remote.friendsGoing(id)
}

@Singleton
class ActivityRepository @Inject constructor(private val remote: RemoteDataSource, private val bus: ChangeBus) {
    suspend fun get(id: String, from: GeoPoint?) = remote.activity(id, from)
    suspend fun join(id: String, message: String?) = remote.joinActivity(id, message).also { bus.emit(ContentChange.Activity(id)) }
    suspend fun leave(id: String) { remote.leaveActivity(id); bus.emit(ContentChange.Activity(id)) }
    suspend fun remove(id: String, userId: String) { remote.leaveActivity(id, userId); bus.emit(ContentChange.Activity(id)) }
    suspend fun participants(id: String) = remote.participants(id)
    suspend fun decide(activityId: String, participantId: String, approve: Boolean) { remote.decideParticipant(participantId, approve); bus.emit(ContentChange.Activity(activityId)) }
    suspend fun create(d: ActivityDraft) = remote.createActivity(d).also { bus.emit(ContentChange.Activity(it)) }
    suspend fun update(id: String, d: ActivityDraft) { remote.updateActivity(id, d); bus.emit(ContentChange.Activity(id)) }
    suspend fun cancel(id: String) { remote.setActivityStatus(id, "cancelled"); bus.emit(ContentChange.Activity(id)) }
    suspend fun delete(id: String) { remote.deleteActivity(id); bus.emit(ContentChange.Activity(id)) }
    suspend fun setSaved(id: String, saved: Boolean) { remote.setSaved("activity", id, saved); bus.emit(ContentChange.Activity(id)); bus.emit(ContentChange.Saved) }
    suspend fun mine() = remote.myActivities()
    suspend fun report(id: String, reason: ReportReason, details: String?, creatorId: String?) = remote.report("activity", id, creatorId, reason, details)
}

@Singleton
class CommunityRepository @Inject constructor(private val remote: RemoteDataSource, private val bus: ChangeBus) {
    suspend fun get(id: String) = remote.community(id)
    suspend fun join(id: String) = remote.joinCommunity(id).also { bus.emit(ContentChange.Community(id)) }
    suspend fun leave(id: String) { remote.leaveCommunity(id); bus.emit(ContentChange.Community(id)) }
    suspend fun members(id: String, status: MembershipStatus = MembershipStatus.ACTIVE) = remote.members(id, status)
    suspend fun decide(communityId: String, memberId: String, approve: Boolean) { remote.decideMember(memberId, approve); bus.emit(ContentChange.Community(communityId)) }
    suspend fun setRole(communityId: String, memberId: String, role: MemberRole, ban: Boolean = false) { remote.setMemberRole(memberId, role, ban); bus.emit(ContentChange.Community(communityId)) }
    suspend fun invite(id: String, userId: String) = remote.inviteToCommunity(id, userId)
    suspend fun create(d: CommunityDraft) = remote.createCommunity(d).also { bus.emit(ContentChange.Community(it)) }
    suspend fun update(id: String, d: CommunityDraft) { remote.updateCommunity(id, d); bus.emit(ContentChange.Community(id)) }
    suspend fun delete(id: String) { remote.deleteCommunity(id); bus.emit(ContentChange.Community(id)) }
    suspend fun feed(id: String, before: Instant? = null) = remote.feed(id, before)
    suspend fun post(id: String, content: String, media: List<String>, type: PostType = if (media.isEmpty()) PostType.TEXT else PostType.IMAGE, relatedId: String? = null) =
        remote.createPost(id, content, media, type, relatedId)
    suspend fun poll(id: String, q: String, options: List<String>) = remote.createPoll(id, q, options)
    suspend fun vote(optionId: String) = remote.vote(optionId)
    suspend fun deletePost(postId: String) = remote.deletePost(postId)
    suspend fun setSaved(id: String, saved: Boolean) { remote.setSaved("community", id, saved); bus.emit(ContentChange.Saved) }
    suspend fun report(id: String, reason: ReportReason, details: String?, ownerId: String?, type: String = "community") = remote.report(type, id, ownerId, reason, details)
}

@Singleton
class SocialRepository @Inject constructor(private val remote: RemoteDataSource, private val bus: ChangeBus, private val cache: JsonCache) {
    suspend fun profile(id: String) = remote.profile(id)
    suspend fun followers(id: String) = remote.followers(id, following = false)
    suspend fun following(id: String) = remote.followers(id, following = true)
    suspend fun setFollowing(id: String, follow: Boolean) { remote.setFollowing(id, follow); bus.emit(ContentChange.User(id)) }
    suspend fun setBlocked(id: String, blocked: Boolean) { remote.setBlocked(id, blocked); bus.emit(ContentChange.User(id)) }
    suspend fun blocked() = remote.blockedUsers()
    suspend fun report(userId: String, reason: ReportReason, details: String?) = remote.report("user", userId, userId, reason, details)
    suspend fun reportMessage(messageId: String, senderId: String, reason: ReportReason) = remote.report("message", messageId, senderId, reason, null)
    suspend fun saved(from: GeoPoint): SavedItems = runCatching { remote.saved(from).also { cache.put("saved", SavedItems.serializer(), it) } }
        .getOrElse { e -> cache.get("saved", SavedItems.serializer()) ?: throw e }
    suspend fun preferences() = remote.preferences()
    suspend fun savePreferences(p: UserPreferences) = remote.savePreferences(p)
    suspend fun registerDevice(token: String) = runCatching { remote.registerDevice(token) }
    suspend fun upload(bucket: String, name: String, bytes: ByteArray) = remote.upload(bucket, name, bytes, "image/jpeg")
}

// ================================================================== messaging (offline-friendly)
data class ChatMessage(val clientId: String, val serverId: String?, val senderId: String, val content: String?, val mediaUrl: String?,
                       val createdAt: Instant, val readAt: Instant?, val state: SendState)

@Singleton
class MessagingRepository @Inject constructor(
    private val remote: RemoteDataSource,
    private val dao: MessageDao,
    private val cache: JsonCache,
    private val sessions: SessionStore,
) {
    suspend fun cachedConversations() = cache.get("conversations", ListSerializer(Conversation.serializer())) ?: emptyList()
    suspend fun conversations(): List<Conversation> = remote.conversations().also { cache.put("conversations", ListSerializer(Conversation.serializer()), it) }

    fun observe(conversationId: String, limit: Int = 200): Flow<List<ChatMessage>> = dao.observe(conversationId, limit).map { l ->
        l.map { ChatMessage(it.clientId, it.serverId, it.senderId, it.content, it.mediaUrl, Instant.ofEpochMilli(it.createdAt), it.readAt?.let(Instant::ofEpochMilli), SendState.valueOf(it.state)) }
    }

    private fun Message.entity(state: SendState = SendState.SENT) = MessageEntity(clientId ?: id, id, conversationId, senderId, content, mediaUrl,
        createdAt.toEpochMilli(), readAt?.toEpochMilli(), state.name)

    /** Loads a page from the server into the cache. Returns false when there are no older messages. */
    suspend fun loadPage(conversationId: String, before: Instant?): Boolean {
        val page = remote.messages(conversationId, before)
        dao.upsert(page.map { m -> (dao.byServerId(m.id)?.clientId)?.let { cid -> m.entity().copy(clientId = cid) } ?: m.entity() })
        return page.size >= 40
    }

    suspend fun send(conversationId: String, text: String?, mediaUrl: String? = null) {
        val clientId = UUID.randomUUID().toString()
        val uid = sessions.session.value?.userId ?: return
        dao.upsert(listOf(MessageEntity(clientId, null, conversationId, uid, text, mediaUrl, System.currentTimeMillis(), null, SendState.SENDING.name)))
        deliver(clientId, conversationId, text, mediaUrl)
    }

    private suspend fun deliver(clientId: String, conversationId: String, text: String?, mediaUrl: String?) {
        runCatching { remote.sendMessage(conversationId, text, mediaUrl, clientId) }
            .onSuccess { m -> dao.upsert(listOf(m.entity().copy(clientId = clientId))) }
            .onFailure { e -> dao.setState(clientId, SendState.FAILED.name); if (e is NearbyException && !e.isOffline) throw e }
    }

    suspend fun retry(clientId: String) {
        val e = dao.pending().firstOrNull { it.clientId == clientId } ?: return
        dao.setState(clientId, SendState.SENDING.name)
        deliver(e.clientId, e.conversationId, e.content, e.mediaUrl)
    }

    /** Called by the background worker when connectivity returns. */
    suspend fun retryAllPending(): Boolean {
        var ok = true
        dao.pending().forEach { e -> runCatching { deliver(e.clientId, e.conversationId, e.content, e.mediaUrl) }.onFailure { ok = false } }
        return ok && dao.pending().isEmpty()
    }

    suspend fun discard(clientId: String) = dao.delete(clientId)
    suspend fun onLive(m: Message) { if (dao.byServerId(m.id) == null) dao.upsert(listOf(m.entity())) }
    fun live(conversationId: String?) = sessions.session.value?.userId?.let { remote.live(it, conversationId) } ?: emptyFlow()
    suspend fun markRead(conversationId: String) = remote.markRead(conversationId)
    suspend fun direct(userId: String) = remote.directConversation(userId)
    suspend fun leave(conversationId: String) = remote.leaveConversation(conversationId)
    suspend fun setMuted(conversationId: String, muted: Boolean) = remote.setMuted(conversationId, muted)
    suspend fun upload(conversationId: String, bytes: ByteArray) = remote.upload("chat-media", "$conversationId/${UUID.randomUUID()}.jpg", bytes, "image/jpeg")
    suspend fun mediaUrl(path: String) = remote.mediaUrl("chat-media", path)
}

@Singleton
class NotificationRepository @Inject constructor(private val remote: RemoteDataSource, private val cache: JsonCache) {
    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread
    suspend fun list(before: Instant? = null): List<AppNotification> = runCatching { remote.notifications(before) }
        .onSuccess { if (before == null) { cache.put("notifications", ListSerializer(AppNotification.serializer()), it); _unread.value = it.count { n -> !n.isRead } } }
        .getOrElse { e -> if (before == null) cache.get("notifications", ListSerializer(AppNotification.serializer())) ?: throw e else throw e }
    suspend fun markAllRead() { remote.markNotificationsRead(null); _unread.value = 0 }
    suspend fun markRead(id: String) { remote.markNotificationsRead(listOf(id)); _unread.value = (_unread.value - 1).coerceAtLeast(0) }
    fun onLive() { _unread.value += 1 }
}

@Singleton
class PremiumRepository @Inject constructor(private val remote: RemoteDataSource, private val auth: AuthRepository) {
    suspend fun pricing(region: String = "IN") = remote.pricing(region)
    /** Server verifies the Play purchase token and writes the entitlement; the app only reads it back. */
    suspend fun verify(productId: String, token: String): Boolean = remote.verifyPurchase(productId, token).also { auth.refreshProfile() }
    val isPremium get() = auth.profile?.let { it.isPremium && (it.premiumUntil == null || it.premiumUntil!!.isAfter(Instant.now())) } == true
}

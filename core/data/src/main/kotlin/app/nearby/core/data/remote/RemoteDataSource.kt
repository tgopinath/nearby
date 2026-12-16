package app.nearby.core.data.remote

import app.nearby.core.model.*
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/** Session for the signed-in user. */
data class AuthSession(val userId: String, val accessToken: String, val refreshToken: String, val expiresAt: Instant, val phone: String? = null)

data class EventDraft(
    val title: String, val description: String, val category: String, val coverImage: String?, val coverAttribution: String? = null,
    /** "Online" for online events. */
    val venueName: String, val address: String?, val city: String?,
    /** Null for online events. */
    val latitude: Double?, val longitude: Double?,
    val startTime: Instant, val endTime: Instant?, val capacity: Int?, val price: Double, val currency: String = "INR",
    val visibility: Visibility, val registrationMethod: RegistrationMethod, val organizerContact: String?, val familyFriendly: Boolean,
    val communityId: String? = null,
    val isOnline: Boolean = false,
    /** The join link; only the organizer and people going can read it. */
    val onlineUrl: String? = null,
    /** IANA zone the organizer set the time in (e.g. "Asia/Kolkata"). */
    val timeZone: String? = null,
    /** Ticket types; empty = plain RSVP. Types that already have tickets out can't be removed. */
    val ticketTypes: List<TicketTypeDraft> = emptyList(),
)

data class ActivityDraft(
    val title: String, val description: String, val category: String, val meetingPlace: String, val city: String?,
    val latitude: Double, val longitude: Double, val startTime: Instant, val endTime: Instant?, val maxParticipants: Int,
    val requiredParticipants: Int, val price: Double, val visibility: Visibility, val requiresApproval: Boolean, val groupRules: String?,
    val communityId: String? = null,
)

data class CommunityDraft(
    val name: String, val description: String, val category: String, val city: String?, val latitude: Double?, val longitude: Double?,
    val coverImage: String?, val rules: String?, val visibility: Visibility, val requiresApproval: Boolean,
)

data class ProfileDraft(
    val username: String, val fullName: String, val dateOfBirth: java.time.LocalDate, val city: String, val area: String?,
    val bio: String?, val interests: List<String>, val avatarUrl: String?, val referralCode: String? = null,
)

/** Realtime events pushed to the app. */
sealed interface LiveEvent {
    data class NewMessage(val message: Message) : LiveEvent
    data class NewNotification(val notification: AppNotification) : LiveEvent
}

/**
 * Everything the app needs from a backend. [SupabaseRemote] is production; [app.nearby.core.data.demo.DemoRemote]
 * is used only when no backend is configured and marks every item it returns as sample content.
 */
interface RemoteDataSource {
    val isDemo: Boolean

    // auth
    suspend fun sendOtp(phone: String)
    suspend fun verifyOtp(phone: String, code: String): AuthSession
    suspend fun signInWithGoogle(idToken: String, nonce: String?): AuthSession
    suspend fun refresh(session: AuthSession): AuthSession
    suspend fun signOut()

    // profile
    suspend fun myProfile(): Profile?
    suspend fun usernameAvailable(username: String): Boolean
    suspend fun completeProfile(draft: ProfileDraft): Profile
    suspend fun updateProfile(fullName: String, bio: String?, city: String?, area: String?, interests: List<String>, avatarUrl: String?, visibility: String): Profile
    suspend fun profile(userId: String): Profile
    suspend fun followers(userId: String, following: Boolean): List<UserSummary>
    suspend fun setFollowing(userId: String, follow: Boolean)
    suspend fun setBlocked(userId: String, blocked: Boolean)
    suspend fun blockedUsers(): List<UserSummary>
    suspend fun report(contentType: String, contentId: String, reportedUserId: String?, reason: ReportReason, details: String?)
    suspend fun preferences(): UserPreferences
    suspend fun savePreferences(prefs: UserPreferences)
    suspend fun registerDevice(fcmToken: String)
    suspend fun exportData(): String
    suspend fun deleteAccount()
    suspend fun touchDaily()

    // discovery
    suspend fun events(q: DiscoveryQuery, sort: String = q.sort.wire, limit: Int = 20, offset: Int = 0): List<EventSummary>
    suspend fun activities(q: DiscoveryQuery, limit: Int = 20, offset: Int = 0): List<ActivitySummary>
    suspend fun communities(center: GeoPoint, radiusKm: Int, categories: Set<String>, mine: Boolean = false, limit: Int = 20, offset: Int = 0): List<CommunitySummary>
    suspend fun places(center: GeoPoint, radiusKm: Int, limit: Int = 20): List<Place>
    suspend fun search(query: String, center: GeoPoint, radiusKm: Int, types: Set<String>, category: String?, from: Instant?, to: Instant?): List<SearchResult>
    suspend fun popularSearches(): List<String>
    suspend fun syncExternalEvents(center: GeoPoint, radiusKm: Int)
    suspend fun searchVenues(query: String, center: GeoPoint): List<Place>

    // events
    suspend fun event(id: String, from: GeoPoint?): EventDetail
    suspend fun rsvp(eventId: String, status: RsvpStatus): RsvpResult
    suspend fun createEvent(d: EventDraft): String
    suspend fun updateEvent(id: String, d: EventDraft)
    suspend fun setEventStatus(id: String, status: String)
    suspend fun deleteEvent(id: String)
    suspend fun eventAttendees(id: String): List<Pair<UserSummary, RsvpStatus>>
    suspend fun removeAttendee(eventId: String, userId: String)
    suspend fun myEvents(): List<EventSummary>
    suspend fun invite(itemType: String, itemId: String, userId: String)

    // paperless check-in
    /** The signed-in attendee's pass (created on first ask). Only for people who are going. */
    suspend fun myPass(eventId: String): EventPass
    /** Organizer only: everyone going, with check-in times. */
    suspend fun guestList(eventId: String): List<Guest>
    /** Organizer only: checks in the holder of [code]. Returns the guest (already-checked-in guests come back unchanged). */
    suspend fun checkInByCode(eventId: String, code: String): Guest
    /** Organizer only: checks a guest in by name, or undoes a check-in. */
    suspend fun setCheckedIn(eventId: String, userId: String, checkedIn: Boolean): Guest

    // tickets (supabase/migrations/20261216000007_tickets_friends_online.sql)
    /** Claims a free ticket (you become "going" and get a pass). Paid types fail with payment_required: no payment provider yet. */
    suspend fun claimTicket(eventId: String, ticketTypeId: String): TicketResult
    /** Every upcoming event I'm going to, with its pass code. */
    suspend fun myTickets(): List<MyTicket>

    // friends
    /** People I follow who are going to [eventId] and let me see it. */
    suspend fun friendsGoing(eventId: String): List<UserSummary>
    /** Upcoming events that people I follow are going to (who is going in [EventSummary.friendsPreview]). */
    suspend fun friendsEvents(center: GeoPoint, limit: Int = 20): List<EventSummary>

    // activities
    suspend fun activity(id: String, from: GeoPoint?): ActivitySummary
    suspend fun joinActivity(id: String, message: String?): JoinActivityResult
    suspend fun leaveActivity(id: String, removeUserId: String? = null)
    suspend fun participants(activityId: String): List<Participant>
    suspend fun decideParticipant(participantId: String, approve: Boolean)
    suspend fun createActivity(d: ActivityDraft): String
    suspend fun updateActivity(id: String, d: ActivityDraft)
    suspend fun setActivityStatus(id: String, status: String)
    suspend fun deleteActivity(id: String)
    suspend fun myActivities(): List<ActivitySummary>

    // communities
    suspend fun community(id: String): CommunityDetail
    suspend fun joinCommunity(id: String): JoinCommunityResult
    suspend fun leaveCommunity(id: String)
    suspend fun members(communityId: String, status: MembershipStatus = MembershipStatus.ACTIVE): List<CommunityMember>
    suspend fun decideMember(memberId: String, approve: Boolean)
    suspend fun setMemberRole(memberId: String, role: MemberRole, ban: Boolean = false)
    suspend fun inviteToCommunity(communityId: String, userId: String)
    suspend fun createCommunity(d: CommunityDraft): String
    suspend fun updateCommunity(id: String, d: CommunityDraft)
    suspend fun deleteCommunity(id: String)
    suspend fun feed(communityId: String, before: Instant?): List<CommunityPost>
    suspend fun createPost(communityId: String, content: String, mediaUrls: List<String>, type: PostType, relatedId: String? = null)
    suspend fun createPoll(communityId: String, question: String, options: List<String>)
    suspend fun vote(optionId: String)
    suspend fun deletePost(postId: String)

    // saved
    suspend fun saved(from: GeoPoint): SavedItems
    suspend fun setSaved(type: String, id: String, saved: Boolean)

    // messaging
    suspend fun conversations(): List<Conversation>
    suspend fun messages(conversationId: String, before: Instant?, limit: Int = 40): List<Message>
    suspend fun sendMessage(conversationId: String, content: String?, mediaUrl: String?, clientId: String): Message
    suspend fun markRead(conversationId: String)
    suspend fun directConversation(userId: String): String
    suspend fun leaveConversation(conversationId: String)
    suspend fun setMuted(conversationId: String, muted: Boolean)
    fun live(userId: String, conversationId: String?): Flow<LiveEvent>

    // notifications
    suspend fun notifications(before: Instant?): List<AppNotification>
    suspend fun markNotificationsRead(ids: List<String>?)

    // media
    suspend fun upload(bucket: String, path: String, bytes: ByteArray, contentType: String): String
    suspend fun mediaUrl(bucket: String, path: String): String

    // premium
    suspend fun pricing(region: String): RegionalPricing?
    suspend fun verifyPurchase(productId: String, purchaseToken: String): Boolean
}

/** Domain error with a message safe to show users. */
class NearbyException(val code: String, message: String, cause: Throwable? = null) : Exception(message, cause) {
    val isOffline get() = code == "offline"
    val isAuth get() = code == "not_authenticated" || code == "session_expired"

    companion object {
        /** Maps server error tokens (raised in SQL / functions) to friendly copy. */
        fun fromServer(raw: String?, cause: Throwable? = null): NearbyException {
            val token = raw.orEmpty().substringBefore(':').trim()
            val msg = when (token) {
                "activity_full" -> "This activity is full."
                "activity_started", "event_ended" -> "This has already started."
                "activity_not_open", "event_not_open" -> "This isn't open for joining."
                "external_event" -> "Tickets are sold on the organizer's official page."
                "organizer_cannot_rsvp", "creator_cannot_join" -> "You're the organizer."
                "invite_only" -> "This event is invite-only."
                "removed_by_organizer" -> "The organizer removed you from this activity."
                "banned_from_community" -> "You can't join this community."
                "owner_must_transfer" -> "Transfer ownership before leaving."
                "dm_not_allowed" -> "This person only accepts messages from people they know."
                "blocked" -> "You can't message this person."
                "awaiting_reply" -> "Wait for a reply before sending more messages."
                "spam_detected" -> "That looks like spam, so it wasn't sent."
                "rate_limited" -> "You're doing that a lot. Try again in a bit."
                "plan_limit_events", "plan_limit_activities", "plan_limit_communities" -> "You've reached your plan's limit. Upgrade to Premium for more."
                "username_taken" -> "That username is taken."
                "must_be_18" -> "Nearby is for people 18 and over."
                "account_banned" -> "Your account is suspended."
                "not_found" -> "This is no longer available."
                "forbidden", "admin_forbidden" -> "You don't have permission to do that."
                "not_authenticated" -> "Please sign in again."
                "poll_options_2_to_6" -> "Polls need 2 to 6 options."
                "members_only" -> "Join the community to take part."
                "pass_not_found" -> "No pass with that code for this event."
                "not_going" -> "Passes are for people who are going."
                "not_deployed" -> "This isn't switched on yet. Try again after the next update."
                "payment_required" -> "Paying in the app isn't available yet. Contact the organizer to pay for this ticket."
                "sold_out" -> "This ticket type is sold out."
                "sales_ended" -> "Ticket sales have ended."
                "ticket_type_in_use" -> "A ticket type that people already hold can't be removed."
                "invalid_online_url" -> "Add the https:// link people use to join."
                else -> "Something went wrong. Please try again."
            }
            return NearbyException(token.ifEmpty { "unknown" }, msg, cause)
        }
        val offline get() = NearbyException("offline", "You're offline.")
    }
}

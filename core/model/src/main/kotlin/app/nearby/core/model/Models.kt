@file:UseSerializers(InstantSerializer::class)

package app.nearby.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.Instant

// Field names mirror the Supabase RPC/JSON output (snake_case), so the same classes serve as DTOs and
// domain models. `isSample` is true only for content produced by the offline demo source, and the UI
// labels every such item.

@Serializable
enum class RsvpStatus { @SerialName("interested") INTERESTED, @SerialName("going") GOING, @SerialName("maybe") MAYBE,
    @SerialName("cancelled") CANCELLED, @SerialName("waitlisted") WAITLISTED }

@Serializable
enum class ParticipantStatus { @SerialName("pending") PENDING, @SerialName("approved") APPROVED, @SerialName("rejected") REJECTED,
    @SerialName("left") LEFT, @SerialName("removed") REMOVED }

@Serializable
enum class MemberRole { @SerialName("owner") OWNER, @SerialName("admin") ADMIN, @SerialName("moderator") MODERATOR, @SerialName("member") MEMBER }

@Serializable
enum class MembershipStatus { @SerialName("pending") PENDING, @SerialName("invited") INVITED, @SerialName("active") ACTIVE,
    @SerialName("rejected") REJECTED, @SerialName("left") LEFT, @SerialName("banned") BANNED }

@Serializable
enum class Visibility { @SerialName("public") PUBLIC, @SerialName("private") PRIVATE }

@Serializable
enum class RegistrationMethod { @SerialName("rsvp") RSVP, @SerialName("approval") APPROVAL, @SerialName("external") EXTERNAL }

@Serializable
data class UserSummary(
    val id: String,
    @SerialName("full_name") val fullName: String = "",
    val username: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("is_verified") val isVerified: Boolean = false,
    val role: MemberRole? = null,
)

@Serializable
data class EventSummary(
    val id: String,
    val title: String,
    val category: String,
    @SerialName("cover_image") val coverImage: String? = null,
    @SerialName("venue_name") val venueName: String,
    val city: String? = null,
    /** 0.0 for online events, which have no location (see [isOnline]). */
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    @SerialName("start_time") val startTime: Instant,
    @SerialName("end_time") val endTime: Instant? = null,
    @SerialName("is_online") val isOnline: Boolean = false,
    @SerialName("time_zone") val timeZone: String? = null,
    val price: Double = 0.0,
    val currency: String = "INR",
    val capacity: Int? = null,
    @SerialName("going_count") val goingCount: Int = 0,
    @SerialName("interested_count") val interestedCount: Int = 0,
    val source: String = "nearby",
    @SerialName("external_url") val externalUrl: String? = null,
    @SerialName("is_sponsored") val isSponsored: Boolean = false,
    @SerialName("is_featured") val isFeatured: Boolean = false,
    val status: String = "published",
    @SerialName("organizer_id") val organizerId: String? = null,
    @SerialName("organizer_name") val organizerName: String? = null,
    @SerialName("organizer_username") val organizerUsername: String? = null,
    @SerialName("organizer_avatar") val organizerAvatar: String? = null,
    @SerialName("organizer_verified") val organizerVerified: Boolean = false,
    @SerialName("distance_km") val distanceKm: Double? = null,
    @SerialName("my_rsvp") val myRsvp: RsvpStatus? = null,
    @SerialName("is_saved") val isSaved: Boolean = false,
    @SerialName("friends_going") val friendsGoing: Int = 0,
    /** A few of the people you follow who are going (only those whose privacy setting lets you see it). */
    @SerialName("friends_preview") val friendsPreview: List<UserSummary> = emptyList(),
    @SerialName("is_sample") val isSample: Boolean = false,
) {
    val isFree get() = price <= 0.0
    val isExternal get() = source != "nearby"
    val spotsLeft get() = capacity?.let { (it - goingCount).coerceAtLeast(0) }
    val isFull get() = capacity != null && goingCount >= capacity
    val point get() = GeoPoint(latitude, longitude)
}

@Serializable
data class Provider(val id: String, @SerialName("display_name") val displayName: String, val attribution: String)

@Serializable
data class CommunityRef(val id: String, val name: String)

@Serializable
data class EventDetail(
    val id: String,
    val title: String,
    val description: String? = null,
    val category: String,
    @SerialName("cover_image") val coverImage: String? = null,
    @SerialName("cover_attribution") val coverAttribution: String? = null,
    @SerialName("venue_name") val venueName: String,
    val address: String? = null,
    val city: String? = null,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    @SerialName("start_time") val startTime: Instant,
    @SerialName("end_time") val endTime: Instant? = null,
    @SerialName("is_online") val isOnline: Boolean = false,
    @SerialName("time_zone") val timeZone: String? = null,
    /** Only sent to the organizer and to people who are going. */
    @SerialName("online_url") val onlineUrl: String? = null,
    val capacity: Int? = null,
    val price: Double = 0.0,
    val currency: String = "INR",
    val visibility: Visibility = Visibility.PUBLIC,
    val status: String = "published",
    @SerialName("registration_method") val registrationMethod: RegistrationMethod = RegistrationMethod.RSVP,
    @SerialName("organizer_contact") val organizerContact: String? = null,
    @SerialName("is_family_friendly") val isFamilyFriendly: Boolean = false,
    @SerialName("is_sponsored") val isSponsored: Boolean = false,
    val source: String = "nearby",
    @SerialName("external_url") val externalUrl: String? = null,
    @SerialName("going_count") val goingCount: Int = 0,
    @SerialName("interested_count") val interestedCount: Int = 0,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("organizer_id") val organizerId: String? = null,
    @SerialName("community_id") val communityId: String? = null,
    val organizer: UserSummary? = null,
    val provider: Provider? = null,
    val community: CommunityRef? = null,
    @SerialName("distance_km") val distanceKm: Double? = null,
    @SerialName("my_rsvp") val myRsvp: RsvpStatus? = null,
    @SerialName("is_saved") val isSaved: Boolean = false,
    @SerialName("spots_left") val spotsLeft: Int? = null,
    @SerialName("attendee_preview") val attendeePreview: List<UserSummary> = emptyList(),
    @SerialName("friends_going") val friendsGoing: Int = 0,
    @SerialName("friends_preview") val friendsPreview: List<UserSummary> = emptyList(),
    @SerialName("ticket_types") val ticketTypes: List<TicketType> = emptyList(),
    @SerialName("my_ticket_type_id") val myTicketTypeId: String? = null,
    @SerialName("is_sample") val isSample: Boolean = false,
) {
    val myTicket get() = ticketTypes.firstOrNull { it.id == myTicketTypeId }
    val isFree get() = price <= 0.0
    val isExternal get() = source != "nearby"
    val isFull get() = capacity != null && goingCount >= capacity
    val point get() = GeoPoint(latitude, longitude)
    fun toSummary() = EventSummary(
        id = id, title = title, category = category, coverImage = coverImage, venueName = venueName, city = city,
        latitude = latitude, longitude = longitude, startTime = startTime, endTime = endTime, isOnline = isOnline, timeZone = timeZone, price = price, currency = currency,
        capacity = capacity, goingCount = goingCount, interestedCount = interestedCount, source = source, externalUrl = externalUrl,
        isSponsored = isSponsored, status = status, organizerId = organizerId, organizerName = organizer?.fullName,
        organizerAvatar = organizer?.avatarUrl, organizerVerified = organizer?.isVerified ?: false, distanceKm = distanceKm,
        myRsvp = myRsvp, isSaved = isSaved, friendsGoing = friendsGoing, friendsPreview = friendsPreview, isSample = isSample,
    )
}

@Serializable
data class ActivitySummary(
    val id: String,
    val title: String,
    val category: String,
    val description: String? = null,
    @SerialName("cover_image") val coverImage: String? = null,
    @SerialName("meeting_place") val meetingPlace: String,
    val city: String? = null,
    val latitude: Double,
    val longitude: Double,
    @SerialName("start_time") val startTime: Instant,
    @SerialName("end_time") val endTime: Instant? = null,
    @SerialName("max_participants") val maxParticipants: Int,
    @SerialName("required_participants") val requiredParticipants: Int = 1,
    @SerialName("participant_count") val participantCount: Int = 1,
    val price: Double = 0.0,
    val currency: String = "INR",
    @SerialName("requires_approval") val requiresApproval: Boolean = false,
    val visibility: Visibility = Visibility.PUBLIC,
    @SerialName("group_rules") val groupRules: String? = null,
    val status: String = "published",
    @SerialName("creator_id") val creatorId: String,
    @SerialName("creator_name") val creatorName: String? = null,
    @SerialName("creator_username") val creatorUsername: String? = null,
    @SerialName("creator_avatar") val creatorAvatar: String? = null,
    @SerialName("creator_verified") val creatorVerified: Boolean = false,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("distance_km") val distanceKm: Double? = null,
    @SerialName("my_status") val myStatus: ParticipantStatus? = null,
    @SerialName("is_saved") val isSaved: Boolean = false,
    @SerialName("is_sample") val isSample: Boolean = false,
) {
    val remainingSlots get() = ActivityRules.remainingSlots(maxParticipants, participantCount)
    val isFull get() = remainingSlots == 0
    val isFree get() = price <= 0.0
    val point get() = GeoPoint(latitude, longitude)
}

@Serializable
data class Participant(
    val id: String,
    @SerialName("user_id") val userId: String,
    val status: ParticipantStatus,
    val message: String? = null,
    val user: UserSummary? = null,
)

@Serializable
data class CommunitySummary(
    val id: String,
    val name: String,
    val description: String? = null,
    val category: String,
    @SerialName("cover_image") val coverImage: String? = null,
    @SerialName("icon_image") val iconImage: String? = null,
    val city: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val visibility: Visibility = Visibility.PUBLIC,
    @SerialName("requires_approval") val requiresApproval: Boolean = false,
    @SerialName("member_count") val memberCount: Int = 0,
    @SerialName("is_featured") val isFeatured: Boolean = false,
    @SerialName("distance_km") val distanceKm: Double? = null,
    @SerialName("my_role") val myRole: MemberRole? = null,
    @SerialName("my_status") val myStatus: MembershipStatus? = null,
    @SerialName("owner_id") val ownerId: String? = null,
    @SerialName("is_sample") val isSample: Boolean = false,
)

@Serializable
data class CommunityDetail(
    val id: String,
    val name: String,
    val description: String? = null,
    val category: String,
    @SerialName("cover_image") val coverImage: String? = null,
    @SerialName("icon_image") val iconImage: String? = null,
    val city: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val visibility: Visibility = Visibility.PUBLIC,
    @SerialName("requires_approval") val requiresApproval: Boolean = false,
    val rules: String? = null,
    @SerialName("member_count") val memberCount: Int = 0,
    @SerialName("owner_id") val ownerId: String,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("my_role") val myRole: MemberRole? = null,
    @SerialName("my_status") val myStatus: MembershipStatus? = null,
    @SerialName("content_visible") val contentVisible: Boolean = true,
    val admins: List<UserSummary> = emptyList(),
    @SerialName("pending_requests") val pendingRequests: Int = 0,
    @SerialName("is_sample") val isSample: Boolean = false,
) {
    val isMember get() = myStatus == MembershipStatus.ACTIVE
    fun toSummary() = CommunitySummary(id, name, description, category, coverImage, iconImage, city, latitude, longitude, visibility,
        requiresApproval, memberCount, false, null, myRole, myStatus, ownerId, isSample)
}

@Serializable
data class CommunityMember(
    val id: String,
    @SerialName("user_id") val userId: String,
    val role: MemberRole,
    @SerialName("membership_status") val status: MembershipStatus,
    val user: UserSummary? = null,
)

@Serializable
enum class PostType { @SerialName("text") TEXT, @SerialName("image") IMAGE, @SerialName("poll") POLL, @SerialName("event") EVENT, @SerialName("activity") ACTIVITY }

@Serializable
data class PollOption(val id: String, val label: String, val votes: Int = 0)

@Serializable
data class CommunityPost(
    val id: String,
    val content: String? = null,
    @SerialName("media_urls") val mediaUrls: List<String> = emptyList(),
    @SerialName("post_type") val postType: PostType = PostType.TEXT,
    @SerialName("related_event_id") val relatedEventId: String? = null,
    @SerialName("related_activity_id") val relatedActivityId: String? = null,
    @SerialName("is_pinned") val isPinned: Boolean = false,
    @SerialName("created_at") val createdAt: Instant,
    val author: UserSummary,
    val poll: List<PollOption>? = null,
    @SerialName("my_vote") val myVote: String? = null,
    @SerialName("is_sample") val isSample: Boolean = false,
) {
    val totalVotes get() = poll?.sumOf { it.votes } ?: 0
}

@Serializable
data class Place(
    val id: String,
    val name: String,
    val address: String? = null,
    val category: String? = null,
    val latitude: Double,
    val longitude: Double,
    val rating: Double? = null,
    @SerialName("photo_url") val photoUrl: String? = null,
    val attribution: String? = null,
    @SerialName("distance_km") val distanceKm: Double? = null,
    @SerialName("upcoming_events") val upcomingEvents: Int = 0,
    @SerialName("is_sample") val isSample: Boolean = false,
)

@Serializable
data class Profile(
    val id: String,
    val username: String,
    @SerialName("full_name") val fullName: String,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    val bio: String? = null,
    val city: String? = null,
    val area: String? = null,
    val interests: List<String> = emptyList(),
    @SerialName("is_verified") val isVerified: Boolean = false,
    @SerialName("is_premium") val isPremium: Boolean = false,
    @SerialName("premium_until") val premiumUntil: Instant? = null,
    @SerialName("profile_visibility") val profileVisibility: String = "public",
    @SerialName("referral_code") val referralCode: String? = null,
    @SerialName("follower_count") val followerCount: Int? = 0,
    @SerialName("following_count") val followingCount: Int? = 0,
    @SerialName("details_visible") val detailsVisible: Boolean = true,
    @SerialName("is_following") val isFollowing: Boolean = false,
    @SerialName("follows_you") val followsYou: Boolean = false,
    @SerialName("is_blocked") val isBlocked: Boolean = false,
    @SerialName("mutual_count") val mutualCount: Int = 0,
    val mutuals: List<UserSummary> = emptyList(),
    @SerialName("events_attended") val eventsAttended: Int? = null,
    @SerialName("communities_joined") val communitiesJoined: Int? = null,
    @SerialName("activities_created") val activitiesCreated: Int? = null,
    @SerialName("can_message") val canMessage: Boolean = false,
    @SerialName("is_sample") val isSample: Boolean = false,
) {
    fun toSummary() = UserSummary(id, fullName, username, avatarUrl, isVerified)
}

@Serializable
enum class ConversationType { @SerialName("direct") DIRECT, @SerialName("event") EVENT, @SerialName("activity") ACTIVITY, @SerialName("community") COMMUNITY }

@Serializable
data class Conversation(
    val id: String,
    @SerialName("conversation_type") val type: ConversationType,
    val title: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("other_user_id") val otherUserId: String? = null,
    @SerialName("related_item_id") val relatedItemId: String? = null,
    @SerialName("last_message_at") val lastMessageAt: Instant? = null,
    @SerialName("last_message_preview") val lastMessagePreview: String? = null,
    val unread: Int = 0,
    @SerialName("member_count") val memberCount: Int = 2,
    @SerialName("is_muted") val isMuted: Boolean = false,
    @SerialName("is_sample") val isSample: Boolean = false,
)

@Serializable
data class Message(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    val content: String? = null,
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("client_id") val clientId: String? = null,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("read_at") val readAt: Instant? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
)

enum class SendState { SENDING, SENT, FAILED }

@Serializable
data class AppNotification(
    val id: String,
    val type: String,
    val title: String,
    val body: String? = null,
    @SerialName("related_item_id") val relatedItemId: String? = null,
    @SerialName("related_item_type") val relatedItemType: String? = null,
    @SerialName("actor_id") val actorId: String? = null,
    @SerialName("is_read") val isRead: Boolean = false,
    @SerialName("created_at") val createdAt: Instant,
)

@Serializable
data class SearchResult(
    @SerialName("item_type") val type: String,
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val image: String? = null,
    val category: String? = null,
    @SerialName("start_time") val startTime: Instant? = null,
    @SerialName("distance_km") val distanceKm: Double? = null,
    val rank: Double = 0.0,
)

@Serializable
data class NotificationSettings(
    @SerialName("nearby_events") val nearbyEvents: Boolean = true,
    val invitations: Boolean = true,
    @SerialName("join_requests") val joinRequests: Boolean = true,
    val community: Boolean = true,
    val reminders: Boolean = true,
    val messages: Boolean = true,
    val follows: Boolean = true,
    val promotional: Boolean = false,
    @SerialName("daily_push_cap") val dailyPushCap: Int = 6,
)

@Serializable
enum class DmPolicy { @SerialName("everyone") EVERYONE, @SerialName("followers") FOLLOWERS, @SerialName("mutuals") MUTUALS, @SerialName("nobody") NOBODY }

@Serializable
data class PrivacySettings(
    @SerialName("allow_dms") val allowDms: DmPolicy = DmPolicy.FOLLOWERS,
    @SerialName("show_attendance") val showAttendance: Boolean = true,
    /** Finer version of [showAttendance]; null on older saves, where showAttendance decides. */
    @SerialName("attendance_visibility") val attendanceVisibility: AttendanceVisibility? = null,
    @SerialName("show_communities") val showCommunities: Boolean = true,
    val discoverable: Boolean = true,
) {
    val attendance get() = attendanceVisibility ?: if (showAttendance) AttendanceVisibility.EVERYONE else AttendanceVisibility.NOBODY
    /** Keeps the old boolean in step, so older server code that reads show_attendance still hides "Only me". */
    fun withAttendance(v: AttendanceVisibility) = copy(attendanceVisibility = v, showAttendance = v != AttendanceVisibility.NOBODY)
}

@Serializable
data class UserPreferences(
    @SerialName("selected_interests") val selectedInterests: List<String> = emptyList(),
    @SerialName("preferred_radius") val preferredRadius: Int = 10,
    @SerialName("preferred_city") val preferredCity: String? = null,
    @SerialName("notification_settings") val notifications: NotificationSettings = NotificationSettings(),
    @SerialName("privacy_settings") val privacy: PrivacySettings = PrivacySettings(),
)

@Serializable
data class SavedItems(
    val events: List<EventSummary> = emptyList(),
    val activities: List<ActivitySummary> = emptyList(),
    val communities: List<CommunitySummary> = emptyList(),
)

@Serializable
data class RegionalPricing(
    val region: String,
    val currency: String,
    @SerialName("monthly_price") val monthly: Double,
    @SerialName("annual_price") val annual: Double,
    val note: String? = null,
)

/** Results of server-side mutations. */
@Serializable
data class RsvpResult(val status: RsvpStatus, @SerialName("going_count") val goingCount: Int, val duplicate: Boolean = false)

@Serializable
data class JoinActivityResult(val status: ParticipantStatus, @SerialName("participant_count") val participantCount: Int, val duplicate: Boolean = false)

@Serializable
data class JoinCommunityResult(val status: MembershipStatus, @SerialName("member_count") val memberCount: Int = 0, val duplicate: Boolean = false)

enum class ReportReason(val wire: String, val label: String) {
    SPAM("spam", "Spam"), HARASSMENT("harassment", "Harassment or bullying"), INAPPROPRIATE("inappropriate", "Inappropriate content"),
    SCAM("scam", "Scam or fraud"), UNSAFE("unsafe_meetup", "Unsafe meetup"), IMPERSONATION("impersonation", "Impersonation"),
    UNDERAGE("underage", "Under 18"), OTHER("other", "Something else"),
}

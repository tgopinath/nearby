package app.nearby.navigation

import kotlinx.serialization.Serializable

// Type-safe Navigation Compose destinations.
@Serializable data object Welcome
@Serializable data object Intro
@Serializable data object LocationPermission
@Serializable data class ManualCity(val fromSettings: Boolean = false)
@Serializable data object Interests
@Serializable data class SignUp(val login: Boolean = false)
@Serializable data object PhoneAuth
@Serializable data object ProfileSetup

@Serializable data object HomeTab
@Serializable data object ExploreTab
@Serializable data object CreateTab
@Serializable data object CommunitiesTab
@Serializable data object ProfileTab

@Serializable data class EventDetailRoute(val id: String)
@Serializable data class AttendeesRoute(val eventId: String)
@Serializable data class CheckInRoute(val eventId: String, val title: String)
@Serializable data object MyTicketsRoute
@Serializable data class ActivityDetailRoute(val id: String)
@Serializable data class CommunityDetailRoute(val id: String)
@Serializable data class MembersRoute(val communityId: String, val pending: Boolean = false)
@Serializable data class PostComposerRoute(val communityId: String, val poll: Boolean = false)
@Serializable data class UserProfileRoute(val id: String)
@Serializable data class FollowListRoute(val userId: String, val following: Boolean)
@Serializable data object EditProfileRoute
@Serializable data object SavedRoute
@Serializable data object MyContentRoute
@Serializable data object SettingsRoute
@Serializable data object PrivacyRoute
@Serializable data object NotificationPrefsRoute
@Serializable data object BlockedRoute
@Serializable data class PremiumRoute(val reason: String? = null)
@Serializable data object InboxRoute
@Serializable data class ChatRoute(val id: String, val title: String = "")
@Serializable data object NotificationsRoute
@Serializable data class SearchRoute(val query: String = "")
@Serializable data class SeeAllRoute(val section: String, val category: String? = null)
@Serializable data class CreateEventRoute(val editId: String? = null, val communityId: String? = null)
@Serializable data class CreateActivityRoute(val editId: String? = null, val communityId: String? = null)
@Serializable data class CreateCommunityRoute(val editId: String? = null)
@Serializable data class InviteRoute(val itemType: String, val itemId: String, val title: String)

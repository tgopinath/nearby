package app.nearby.core.data.supabase

import app.nearby.core.data.remote.*
import app.nearby.core.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.IOException
import java.time.Instant
import java.util.UUID

data class SupabaseConfig(val url: String, val anonKey: String)

/** Production backend: Supabase Auth + PostgREST (RLS) + RPCs + Storage + Edge Functions + Realtime. */
class SupabaseRemote(
    private val config: SupabaseConfig,
    private val api: SupabaseApi,
    private val sessions: SessionStore,
    private val realtime: RealtimeClient,
) : RemoteDataSource {
    override val isDemo = false
    private val json = NearbyJson
    private val jsonType = "application/json".toMediaType()
    private val refreshLock = Mutex()

    private fun body(o: JsonElement): RequestBody = o.toString().toRequestBody(jsonType)
    private fun obj(vararg pairs: Pair<String, Any?>): JsonObject = buildJsonObject { pairs.forEach { (k, v) -> put(k, v.toJson()) } }
    private fun Any?.toJson(): JsonElement = when (this) {
        null -> JsonNull
        is JsonElement -> this
        is String -> JsonPrimitive(this)
        is Number -> JsonPrimitive(this)
        is Boolean -> JsonPrimitive(this)
        is Instant -> JsonPrimitive(this.toString())
        is Collection<*> -> JsonArray(this.map { it.toJson() })
        is Enum<*> -> JsonPrimitive(json.encodeToJsonElement(serializerFor(this), this).jsonPrimitive.content)
        else -> JsonPrimitive(this.toString())
    }
    @Suppress("UNCHECKED_CAST")
    private fun serializerFor(e: Enum<*>): KSerializer<Any> = when (e) {
        is RsvpStatus -> RsvpStatus.serializer(); is Visibility -> Visibility.serializer(); is MemberRole -> MemberRole.serializer()
        is RegistrationMethod -> RegistrationMethod.serializer(); is MembershipStatus -> MembershipStatus.serializer(); is PostType -> PostType.serializer()
        else -> error("no serializer for $e")
    } as KSerializer<Any>
    private fun Any.wire(): String = (this.toJson() as JsonPrimitive).content

    private val uid: String get() = sessions.session.value?.userId ?: throw NearbyException("not_authenticated", "Please sign in again.")

    /** Refreshes the access token a minute before expiry (single-flight). */
    private suspend fun ensureFresh() {
        val s = sessions.session.value ?: return
        if (s.expiresAt.isAfter(Instant.now().plusSeconds(60))) return
        refreshLock.withLock {
            val cur = sessions.session.value ?: return
            if (cur.expiresAt.isAfter(Instant.now().plusSeconds(60))) return
            runCatching { sessions.save(refresh(cur)) }.onFailure { if (it is NearbyException && it.isAuth) sessions.save(null) }
        }
    }

    private suspend fun call(authed: Boolean = true, block: suspend () -> Response<ResponseBody>): String {
        if (authed) ensureFresh()
        val res = try { block() } catch (e: IOException) { throw NearbyException.offline }
        val text = res.body()?.string() ?: res.errorBody()?.string().orEmpty()
        if (res.isSuccessful) return text
        val err = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val raw = err?.get("message")?.jsonPrimitive?.contentOrNull ?: err?.get("msg")?.jsonPrimitive?.contentOrNull
            ?: err?.get("error_description")?.jsonPrimitive?.contentOrNull ?: err?.get("error")?.jsonPrimitive?.contentOrNull
        if (res.code() == 401 && raw?.contains("JWT", true) == true) { sessions.save(null); throw NearbyException("session_expired", "Please sign in again.") }
        if (res.code() == 429) throw NearbyException.fromServer("rate_limited")
        // PostgREST PGRST202: the RPC isn't on the server yet (a migration still to be applied)
        if (res.code() == 404 && (err?.get("code")?.jsonPrimitive?.contentOrNull == "PGRST202" || raw?.contains("Could not find the function", true) == true))
            throw NearbyException.fromServer("not_deployed")
        throw NearbyException.fromServer(raw ?: "http_${res.code()}")
    }

    private suspend fun rpc(fn: String, args: JsonObject = JsonObject(emptyMap())): String = call { api.rpc(fn, body(args)) }
    private suspend fun <T> rpcAs(fn: String, s: KSerializer<T>, args: JsonObject = JsonObject(emptyMap())): T = json.decodeFromString(s, rpc(fn, args))
    private suspend fun <T> select(table: String, s: KSerializer<T>, q: Map<String, String>): List<T> =
        json.decodeFromString(ListSerializer(s), call { api.select(table, q) })

    // ================================================================ auth
    private fun parseSession(text: String): AuthSession {
        val o = json.parseToJsonElement(text).jsonObject
        val user = o["user"]?.jsonObject ?: throw NearbyException("auth_failed", "Couldn't sign in. Try again.")
        return AuthSession(
            userId = user["id"]!!.jsonPrimitive.content,
            accessToken = o["access_token"]!!.jsonPrimitive.content,
            refreshToken = o["refresh_token"]!!.jsonPrimitive.content,
            expiresAt = Instant.now().plusSeconds(o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600),
            phone = user["phone"]?.jsonPrimitive?.contentOrNull,
        )
    }

    override suspend fun sendOtp(phone: String) { call(false) { api.otp(body(obj("phone" to phone, "create_user" to true))) } }
    override suspend fun verifyOtp(phone: String, code: String): AuthSession =
        parseSession(runCatching { call(false) { api.verify(body(obj("type" to "sms", "phone" to phone, "token" to code))) } }
            .getOrElse { throw NearbyException("otp_invalid", "That code didn't work. Check it and try again.", it) })
    override suspend fun signInWithGoogle(idToken: String, nonce: String?): AuthSession =
        parseSession(call(false) { api.token("id_token", body(obj("provider" to "google", "id_token" to idToken, "nonce" to nonce))) })
    override suspend fun refresh(session: AuthSession): AuthSession =
        parseSession(call(false) { api.token("refresh_token", body(obj("refresh_token" to session.refreshToken))) })
    override suspend fun signOut() { runCatching { call { api.logout() } } }

    // ================================================================ profile
    override suspend fun myProfile(): Profile? = select("profiles", Profile.serializer(), mapOf("id" to "eq.$uid", "select" to "*")).firstOrNull()
    override suspend fun usernameAvailable(username: String) = rpc("username_available", obj("p_username" to username)).trim() == "true"
    override suspend fun completeProfile(draft: ProfileDraft): Profile = json.decodeFromString(Profile.serializer(), rpc("complete_profile", obj(
        "p_username" to draft.username, "p_full_name" to draft.fullName, "p_dob" to draft.dateOfBirth.toString(), "p_city" to draft.city,
        "p_area" to draft.area, "p_bio" to draft.bio, "p_interests" to draft.interests, "p_avatar_url" to draft.avatarUrl,
        "p_referral_code" to draft.referralCode)))
    override suspend fun updateProfile(fullName: String, bio: String?, city: String?, area: String?, interests: List<String>, avatarUrl: String?, visibility: String): Profile {
        call { api.update("profiles", mapOf("id" to "eq.$uid"), body(obj("full_name" to fullName, "bio" to bio, "city" to city, "area" to area,
            "interests" to interests, "avatar_url" to avatarUrl, "profile_visibility" to visibility))) }
        return myProfile()!!
    }
    override suspend fun profile(userId: String) = rpcAs("get_profile", Profile.serializer(), obj("p_user" to userId))
    override suspend fun followers(userId: String, following: Boolean) =
        rpcAs("list_follows", ListSerializer(UserSummary.serializer()), obj("p_user" to userId, "p_following" to following))
    override suspend fun setFollowing(userId: String, follow: Boolean) {
        if (follow) call { api.insert("follows", body(obj("following_id" to userId)), "resolution=ignore-duplicates,return=minimal") }
        else call { api.delete("follows", mapOf("follower_id" to "eq.$uid", "following_id" to "eq.$userId")) }
    }
    override suspend fun setBlocked(userId: String, blocked: Boolean) {
        if (blocked) call { api.insert("user_blocks", body(obj("blocked_id" to userId)), "resolution=ignore-duplicates,return=minimal") }
        else call { api.delete("user_blocks", mapOf("blocker_id" to "eq.$uid", "blocked_id" to "eq.$userId")) }
    }
    override suspend fun blockedUsers() = rpcAs("my_blocked_users", ListSerializer(UserSummary.serializer()))
    override suspend fun report(contentType: String, contentId: String, reportedUserId: String?, reason: ReportReason, details: String?) {
        call { api.insert("reports", body(obj("content_type" to contentType, "content_id" to contentId, "reported_user_id" to reportedUserId,
            "reason" to reason.wire, "details" to details)), "resolution=ignore-duplicates,return=minimal") }
    }
    override suspend fun preferences(): UserPreferences =
        select("user_preferences", UserPreferences.serializer(), mapOf("user_id" to "eq.$uid", "select" to "*")).firstOrNull() ?: UserPreferences()
    override suspend fun savePreferences(prefs: UserPreferences) {
        val o = json.encodeToJsonElement(UserPreferences.serializer(), prefs).jsonObject.toMutableMap().apply { put("user_id", JsonPrimitive(uid)) }
        call { api.insert("user_preferences", body(JsonObject(o)), "resolution=merge-duplicates,return=minimal") }
    }
    override suspend fun registerDevice(fcmToken: String) {
        call { api.insert("device_tokens", body(obj("fcm_token" to fcmToken, "platform" to "android", "updated_at" to Instant.now())),
            "resolution=merge-duplicates,return=minimal", mapOf("on_conflict" to "fcm_token")) }
    }
    override suspend fun exportData() = rpc("export_my_data")
    override suspend fun deleteAccount() { call { api.function("delete-account", body(obj("confirm" to "DELETE"))) }; sessions.save(null) }
    override suspend fun touchDaily() { runCatching { rpc("touch_daily_activity") } }

    // ================================================================ discovery
    private fun discoveryArgs(q: DiscoveryQuery, extra: Map<String, Any?>): JsonObject {
        val (from, to) = TimeWindows.range(q.time)
        val coarse = Geo.coarsen(q.center)
        return obj("p_lat" to coarse.latitude, "p_lng" to coarse.longitude, "p_radius_km" to q.radiusKm,
            "p_categories" to q.categories.takeIf { it.isNotEmpty() }?.toList(), "p_from" to from, "p_to" to to,
            "p_price" to q.price.wire, "p_community" to q.communityId, *extra.toList().toTypedArray())
    }

    override suspend fun events(q: DiscoveryQuery, sort: String, limit: Int, offset: Int): List<EventSummary> =
        rpcAs("discover_events", ListSerializer(EventSummary.serializer()), discoveryArgs(q, mapOf("p_family_only" to q.familyFriendly, "p_sort" to sort,
            "p_limit" to limit, "p_offset" to offset, "p_online" to q.online.wire))).let { list -> if (q.friendsGoingOnly) list.filter { it.friendsGoing > 0 } else list }

    override suspend fun activities(q: DiscoveryQuery, limit: Int, offset: Int): List<ActivitySummary> =
        rpcAs("discover_activities", ListSerializer(ActivitySummary.serializer()), discoveryArgs(q, mapOf("p_needs_people" to q.needsPeople,
            "p_sort" to (if (q.sort == SortOrder.DISTANCE) "distance" else "soonest"), "p_limit" to limit, "p_offset" to offset)))

    override suspend fun communities(center: GeoPoint, radiusKm: Int, categories: Set<String>, mine: Boolean, limit: Int, offset: Int) =
        Geo.coarsen(center).let { c -> rpcAs("discover_communities", ListSerializer(CommunitySummary.serializer()), obj("p_lat" to c.latitude, "p_lng" to c.longitude,
            "p_radius_km" to radiusKm, "p_categories" to categories.takeIf { it.isNotEmpty() }?.toList(), "p_mine" to mine, "p_limit" to limit, "p_offset" to offset)) }

    override suspend fun places(center: GeoPoint, radiusKm: Int, limit: Int): List<Place> {
        val c = Geo.coarsen(center)
        val args = obj("p_lat" to c.latitude, "p_lng" to c.longitude, "p_radius_km" to radiusKm, "p_limit" to limit)
        val cached = rpcAs("discover_places", ListSerializer(Place.serializer()), args)
        if (cached.size >= 6) return cached
        runCatching { call { api.function("places", body(obj("mode" to "nearby", "lat" to c.latitude, "lng" to c.longitude, "radius_km" to radiusKm.coerceAtMost(10)))) } }
        return rpcAs("discover_places", ListSerializer(Place.serializer()), args)
    }

    override suspend fun search(query: String, center: GeoPoint, radiusKm: Int, types: Set<String>, category: String?, from: Instant?, to: Instant?): List<SearchResult> {
        val c = Geo.coarsen(center)
        return rpcAs("search_all", ListSerializer(SearchResult.serializer()), obj("p_query" to query, "p_lat" to c.latitude, "p_lng" to c.longitude,
            "p_radius_km" to radiusKm, "p_types" to types.toList(), "p_category" to category, "p_from" to from, "p_to" to to))
    }

    @Serializable private data class Popular(val query: String, val hits: Long)
    override suspend fun popularSearches() = rpcAs("popular_searches", ListSerializer(Popular.serializer())).map { it.query }

    override suspend fun syncExternalEvents(center: GeoPoint, radiusKm: Int) {
        val c = Geo.coarsen(center)
        runCatching { call { api.function("events-sync", body(obj("lat" to c.latitude, "lng" to c.longitude, "radius_km" to radiusKm.coerceIn(5, 50)))) } }
    }

    @Serializable private data class PlacesResponse(val places: List<Place> = emptyList())
    override suspend fun searchVenues(query: String, center: GeoPoint): List<Place> = runCatching {
        json.decodeFromString(PlacesResponse.serializer(), call { api.function("places", body(obj("mode" to "text", "query" to query,
            "lat" to center.latitude, "lng" to center.longitude, "radius_km" to 25))) }).places
    }.getOrElse { if (it is NearbyException && it.isOffline) throw it else emptyList() }

    // ================================================================ events
    override suspend fun event(id: String, from: GeoPoint?): EventDetail = rpc("get_event", obj("p_id" to id, "p_lat" to from?.latitude, "p_lng" to from?.longitude)).let {
        if (it.trim() == "null") throw NearbyException.fromServer("not_found") else json.decodeFromString(EventDetail.serializer(), it)
    }
    override suspend fun rsvp(eventId: String, status: RsvpStatus) = rpcAs("rsvp_event", RsvpResult.serializer(), obj("p_event" to eventId, "p_status" to status))

    private fun eventBody(d: EventDraft) = obj("title" to d.title.trim(), "description" to d.description.trim(), "category" to d.category, "cover_image" to d.coverImage,
        "cover_attribution" to d.coverAttribution, "venue_name" to d.venueName, "address" to d.address, "city" to d.city, "latitude" to d.latitude,
        "longitude" to d.longitude, "start_time" to d.startTime, "end_time" to d.endTime, "capacity" to d.capacity, "price" to d.price,
        "currency" to d.currency, "visibility" to d.visibility, "registration_method" to d.registrationMethod, "organizer_contact" to d.organizerContact,
        "is_family_friendly" to d.familyFriendly, "community_id" to d.communityId, "is_online" to d.isOnline, "time_zone" to d.timeZone)

    /** Join link and ticket types live outside the events table (supabase/migrations/20261216000007_tickets_friends_online.sql). */
    private suspend fun saveExtras(id: String, d: EventDraft, editing: Boolean) {
        if (d.isOnline || editing) rpc("set_online_link", obj("p_event" to id, "p_url" to d.onlineUrl?.trim()?.takeIf { d.isOnline }))
        if (d.ticketTypes.isNotEmpty() || editing) rpc("set_ticket_types", obj("p_event" to id, "p_types" to JsonArray(d.ticketTypes.map { t ->
            obj("id" to t.id, "name" to t.name.trim(), "price" to t.price, "quantity" to t.quantity, "sales_end" to t.salesEnd) })))
    }

    @Serializable private data class IdRow(val id: String)
    private suspend fun insertReturningId(table: String, b: JsonObject): String =
        json.decodeFromString(ListSerializer(IdRow.serializer()), call { api.insert(table, body(b), "return=representation", mapOf("select" to "id")) }).first().id

    override suspend fun createEvent(d: EventDraft) = insertReturningId("events", eventBody(d)).also { saveExtras(it, d, editing = false) }
    override suspend fun updateEvent(id: String, d: EventDraft) { call { api.update("events", mapOf("id" to "eq.$id"), body(eventBody(d))) }; saveExtras(id, d, editing = true) }
    override suspend fun setEventStatus(id: String, status: String) { call { api.update("events", mapOf("id" to "eq.$id"), body(obj("status" to status))) } }
    override suspend fun deleteEvent(id: String) { call { api.delete("events", mapOf("id" to "eq.$id")) } }

    @Serializable private data class AttendeeRow(val user: UserSummary, val status: RsvpStatus)
    override suspend fun eventAttendees(id: String) = rpcAs("event_attendees_list", ListSerializer(AttendeeRow.serializer()), obj("p_event" to id)).map { it.user to it.status }
    override suspend fun removeAttendee(eventId: String, userId: String) { rpc("remove_event_attendee", obj("p_event" to eventId, "p_user" to userId)) }
    override suspend fun myEvents() = rpcAs("my_events", ListSerializer(EventSummary.serializer()))
    override suspend fun invite(itemType: String, itemId: String, userId: String) { rpc("invite_to_item", obj("p_item_type" to itemType, "p_item" to itemId, "p_user" to userId)) }

    // ================================================================ paperless check-in (supabase/migrations/20261215000006_check_in.sql)
    override suspend fun myPass(eventId: String) = rpcAs("my_event_pass", EventPass.serializer(), obj("p_event" to eventId))
    override suspend fun guestList(eventId: String) = rpcAs("event_guest_list", ListSerializer(Guest.serializer()), obj("p_event" to eventId))
    override suspend fun checkInByCode(eventId: String, code: String) = rpcAs("check_in_by_code", Guest.serializer(), obj("p_event" to eventId, "p_code" to code))
    override suspend fun setCheckedIn(eventId: String, userId: String, checkedIn: Boolean) =
        rpcAs("set_checked_in", Guest.serializer(), obj("p_event" to eventId, "p_user" to userId, "p_checked_in" to checkedIn))

    // ================================================================ tickets and friends (supabase/migrations/20261216000007_tickets_friends_online.sql)
    override suspend fun claimTicket(eventId: String, ticketTypeId: String) = rpcAs("claim_ticket", TicketResult.serializer(), obj("p_ticket_type" to ticketTypeId))
    override suspend fun myTickets() = rpcAs("my_tickets", ListSerializer(MyTicket.serializer()))
    override suspend fun friendsGoing(eventId: String) = rpcAs("friends_going", ListSerializer(UserSummary.serializer()), obj("p_event" to eventId))
    override suspend fun friendsEvents(center: GeoPoint, limit: Int) = Geo.coarsen(center).let { c ->
        rpcAs("friends_events", ListSerializer(EventSummary.serializer()), obj("p_lat" to c.latitude, "p_lng" to c.longitude, "p_limit" to limit)) }

    // ================================================================ activities
    override suspend fun activity(id: String, from: GeoPoint?) = rpcAs("get_activity", ActivitySummary.serializer(), obj("p_id" to id, "p_lat" to from?.latitude, "p_lng" to from?.longitude))
    override suspend fun joinActivity(id: String, message: String?) = rpcAs("join_activity", JoinActivityResult.serializer(), obj("p_activity" to id, "p_message" to message))
    override suspend fun leaveActivity(id: String, removeUserId: String?) { rpc("leave_activity", obj("p_activity" to id, "p_remove_user" to removeUserId)) }
    override suspend fun participants(activityId: String) = rpcAs("activity_participants_list", ListSerializer(Participant.serializer()), obj("p_activity" to activityId))
    override suspend fun decideParticipant(participantId: String, approve: Boolean) { rpc("decide_activity_request", obj("p_participant" to participantId, "p_approve" to approve)) }
    private fun activityBody(d: ActivityDraft) = obj("title" to d.title.trim(), "description" to d.description.trim(), "category" to d.category, "meeting_place" to d.meetingPlace,
        "city" to d.city, "latitude" to d.latitude, "longitude" to d.longitude, "start_time" to d.startTime, "end_time" to d.endTime,
        "max_participants" to d.maxParticipants, "required_participants" to d.requiredParticipants, "price" to d.price, "visibility" to d.visibility,
        "requires_approval" to d.requiresApproval, "group_rules" to d.groupRules, "community_id" to d.communityId)
    override suspend fun createActivity(d: ActivityDraft) = insertReturningId("activities", activityBody(d))
    override suspend fun updateActivity(id: String, d: ActivityDraft) { call { api.update("activities", mapOf("id" to "eq.$id"), body(activityBody(d))) } }
    override suspend fun setActivityStatus(id: String, status: String) { call { api.update("activities", mapOf("id" to "eq.$id"), body(obj("status" to status))) } }
    override suspend fun deleteActivity(id: String) { call { api.delete("activities", mapOf("id" to "eq.$id")) } }
    override suspend fun myActivities() = rpcAs("my_activities", ListSerializer(ActivitySummary.serializer()))

    // ================================================================ communities
    override suspend fun community(id: String) = rpcAs("get_community", CommunityDetail.serializer(), obj("p_id" to id))
    override suspend fun joinCommunity(id: String) = rpcAs("join_community", JoinCommunityResult.serializer(), obj("p_community" to id))
    override suspend fun leaveCommunity(id: String) { rpc("leave_community", obj("p_community" to id)) }
    override suspend fun members(communityId: String, status: MembershipStatus) =
        rpcAs("community_members_list", ListSerializer(CommunityMember.serializer()), obj("p_community" to communityId, "p_status" to status.toJson()))
    override suspend fun decideMember(memberId: String, approve: Boolean) { rpc("decide_membership", obj("p_member" to memberId, "p_approve" to approve)) }
    override suspend fun setMemberRole(memberId: String, role: MemberRole, ban: Boolean) { rpc("set_member_role", obj("p_member" to memberId, "p_role" to role, "p_ban" to ban)) }
    override suspend fun inviteToCommunity(communityId: String, userId: String) { rpc("invite_to_community", obj("p_community" to communityId, "p_user" to userId)) }
    private fun communityBody(d: CommunityDraft) = obj("name" to d.name.trim(), "description" to d.description.trim(), "category" to d.category, "city" to d.city,
        "latitude" to d.latitude, "longitude" to d.longitude, "cover_image" to d.coverImage, "rules" to d.rules, "visibility" to d.visibility,
        "requires_approval" to d.requiresApproval)
    override suspend fun createCommunity(d: CommunityDraft) = insertReturningId("communities", communityBody(d))
    override suspend fun updateCommunity(id: String, d: CommunityDraft) { call { api.update("communities", mapOf("id" to "eq.$id"), body(communityBody(d))) } }
    override suspend fun deleteCommunity(id: String) { call { api.delete("communities", mapOf("id" to "eq.$id")) } }
    override suspend fun feed(communityId: String, before: Instant?) =
        rpcAs("community_feed", ListSerializer(CommunityPost.serializer()), obj("p_community" to communityId, "p_before" to before))
    override suspend fun createPost(communityId: String, content: String, mediaUrls: List<String>, type: PostType, relatedId: String?) {
        call { api.insert("community_posts", body(obj("community_id" to communityId, "content" to content, "media_urls" to mediaUrls, "post_type" to type,
            "related_event_id" to relatedId.takeIf { type == PostType.EVENT }, "related_activity_id" to relatedId.takeIf { type == PostType.ACTIVITY })), "return=minimal") }
    }
    override suspend fun createPoll(communityId: String, question: String, options: List<String>) {
        rpc("create_poll", obj("p_community" to communityId, "p_question" to question, "p_options" to options))
    }
    override suspend fun vote(optionId: String) { rpc("vote_poll", obj("p_option" to optionId)) }
    override suspend fun deletePost(postId: String) { call { api.delete("community_posts", mapOf("id" to "eq.$postId")) } }

    // ================================================================ saved
    override suspend fun saved(from: GeoPoint) = rpcAs("my_saved", SavedItems.serializer(), obj("p_lat" to from.latitude, "p_lng" to from.longitude))
    override suspend fun setSaved(type: String, id: String, saved: Boolean) {
        if (saved) call { api.insert("saved_items", body(obj("item_type" to type, "item_id" to id)), "resolution=ignore-duplicates,return=minimal") }
        else call { api.delete("saved_items", mapOf("user_id" to "eq.$uid", "item_type" to "eq.$type", "item_id" to "eq.$id")) }
    }

    // ================================================================ messaging
    override suspend fun conversations() = rpcAs("my_conversations", ListSerializer(Conversation.serializer()))
    override suspend fun messages(conversationId: String, before: Instant?, limit: Int): List<Message> =
        select("messages", Message.serializer(), buildMap {
            put("conversation_id", "eq.$conversationId"); put("order", "created_at.desc"); put("limit", "$limit"); put("select", "*")
            if (before != null) put("created_at", "lt.$before")
        })
    override suspend fun sendMessage(conversationId: String, content: String?, mediaUrl: String?, clientId: String): Message =
        json.decodeFromString(ListSerializer(Message.serializer()), call {
            api.insert("messages", body(obj("conversation_id" to conversationId, "content" to content?.trim()?.ifEmpty { null }, "media_url" to mediaUrl, "client_id" to clientId)))
        }).first()
    override suspend fun markRead(conversationId: String) { runCatching { rpc("mark_read", obj("p_conversation" to conversationId)) } }
    override suspend fun directConversation(userId: String) = rpc("get_or_create_direct", obj("p_user" to userId)).trim().trim('"')
    override suspend fun leaveConversation(conversationId: String) { rpc("leave_conversation", obj("p_conversation" to conversationId)) }
    override suspend fun setMuted(conversationId: String, muted: Boolean) {
        call { api.update("conversation_members", mapOf("conversation_id" to "eq.$conversationId", "user_id" to "eq.$uid"), body(obj("is_muted" to muted))) }
    }
    override fun live(userId: String, conversationId: String?): Flow<LiveEvent> = realtime.subscribe(userId, conversationId) { sessions.session.value?.accessToken }

    // ================================================================ notifications
    override suspend fun notifications(before: Instant?) = select("notifications", AppNotification.serializer(), buildMap {
        put("order", "created_at.desc"); put("limit", "40"); put("select", "*"); if (before != null) put("created_at", "lt.$before")
    })
    override suspend fun markNotificationsRead(ids: List<String>?) {
        call { api.update("notifications", if (ids == null) mapOf("user_id" to "eq.$uid", "is_read" to "eq.false") else mapOf("id" to "in.(${ids.joinToString(",")})"),
            body(obj("is_read" to true))) }
    }

    // ================================================================ media
    override suspend fun upload(bucket: String, path: String, bytes: ByteArray, contentType: String): String {
        val full = "$uid/$path"
        call { api.upload(bucket, full, bytes.toRequestBody(contentType.toMediaType())) }
        return if (bucket == "chat-media") full else "${config.url}/storage/v1/object/public/$bucket/$full"
    }
    override suspend fun mediaUrl(bucket: String, path: String): String {
        if (path.startsWith("http")) return path
        val signed = json.parseToJsonElement(call { api.sign(bucket, path, body(obj("expiresIn" to 3600))) }).jsonObject["signedURL"]!!.jsonPrimitive.content
        return "${config.url}/storage/v1$signed"
    }

    // ================================================================ premium
    override suspend fun pricing(region: String) = select("regional_pricing", RegionalPricing.serializer(), mapOf("region" to "eq.$region", "select" to "*")).firstOrNull()
    override suspend fun verifyPurchase(productId: String, purchaseToken: String): Boolean =
        json.parseToJsonElement(call { api.function("verify-purchase", body(obj("product_id" to productId, "purchase_token" to purchaseToken))) })
            .jsonObject["premium"]?.jsonPrimitive?.booleanOrNull == true

    companion object { fun newClientId() = UUID.randomUUID().toString() }
}


/** Adds Supabase headers. The bearer is the user's JWT when signed in, else the anon key. */
class SupabaseHeaders(private val config: SupabaseConfig, private val sessions: SessionStore) : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val token = sessions.session.value?.accessToken ?: config.anonKey
        val req = chain.request().newBuilder()
            .header("apikey", config.anonKey)
            .header("Authorization", "Bearer $token")
            .header("X-Client-Info", "nearby-android/1.0")
            .apply { if (chain.request().header("Content-Type") == null) header("Content-Type", "application/json") }
            .build()
        return chain.proceed(req)
    }
}

fun buildSupabaseClient(config: SupabaseConfig, sessions: SessionStore, debug: Boolean): Pair<OkHttpClient, SupabaseApi> {
    val ok = OkHttpClient.Builder()
        .addInterceptor(SupabaseHeaders(config, sessions))
        .apply { if (debug) addInterceptor(okhttp3.logging.HttpLoggingInterceptor().apply { level = okhttp3.logging.HttpLoggingInterceptor.Level.BASIC }) }
        .connectTimeout(java.time.Duration.ofSeconds(15)).readTimeout(java.time.Duration.ofSeconds(30))
        .build()
    val api = retrofit2.Retrofit.Builder().baseUrl(config.url.trimEnd('/') + "/").client(ok).build().create(SupabaseApi::class.java)
    return ok to api
}

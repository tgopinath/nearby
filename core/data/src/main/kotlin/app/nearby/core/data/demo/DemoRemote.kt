package app.nearby.core.data.demo

import app.nearby.core.data.remote.*
import app.nearby.core.model.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import kotlin.math.cos

/**
 * Offline demo backend, used ONLY when no Supabase project is configured.
 * Every item it returns has `isSample = true`, and the app shows a persistent "Demo mode" banner plus a
 * "Sample" badge on each card. It enforces the same rules as the server (capacity, approvals, privacy)
 * so every button is exercisable end to end.
 */
class DemoRemote(private val latencyMs: Long = 250) : RemoteDataSource {
    override val isDemo = true
    private val lock = Mutex()
    private val live = MutableSharedFlow<LiveEvent>(extraBufferCapacity = 64)
    private val me = "demo-me"
    private var anchor: GeoPoint? = null
    private var signedIn = false
    private val zone = ZoneId.systemDefault()

    // ---------------------------------------------------------------- state
    private var myProfile: Profile? = null
    private var prefs = UserPreferences()
    private val people = mutableMapOf<String, Profile>()
    private val follows = mutableSetOf<Pair<String, String>>()           // follower → following
    private val blocks = mutableSetOf<String>()
    private val events = mutableListOf<EventDetail>()
    private val rsvps = mutableMapOf<Pair<String, String>, RsvpStatus>() // (event, user)
    private val activities = mutableListOf<ActivitySummary>()
    private val participants = mutableListOf<Participant>()
    private val activityIds = mutableMapOf<String, String>()             // participant id → activity id
    private val communities = mutableListOf<CommunityDetail>()
    private val members = mutableListOf<Pair<String, CommunityMember>>()  // (community id, member)
    private val posts = mutableMapOf<String, MutableList<CommunityPost>>()
    private val places = mutableListOf<Place>()
    private val saved = mutableSetOf<Pair<String, String>>()
    private val conversations = mutableListOf<Conversation>()
    private val messages = mutableMapOf<String, MutableList<Message>>()
    private val notifications = mutableListOf<AppNotification>()
    private val reports = mutableListOf<String>()
    private val passes = mutableMapOf<Pair<String, String>, String>()        // (event, user) → pass code
    private val checkedIn = mutableMapOf<Pair<String, String>, Instant>()   // (event, user) → when
    private val attendance = mutableMapOf<String, AttendanceVisibility>()   // sample people's "who can see I'm going"
    private val typesByEvent = mutableMapOf<String, MutableList<TicketType>>() // event → ticket types
    private val heldTickets = mutableMapOf<Pair<String, String>, String>()  // (event, user) → ticket type id
    private val onlineLinks = mutableMapOf<String, String>()                // event → join link

    private suspend fun <T> op(block: suspend () -> T): T { delay(latencyMs); return lock.withLock { block() } }
    private fun newId() = UUID.randomUUID().toString()
    private fun fail(token: String): Nothing = throw NearbyException.fromServer(token)

    // ---------------------------------------------------------------- seeding around the user's area
    private fun offset(c: GeoPoint, northKm: Double, eastKm: Double) =
        GeoPoint(c.latitude + northKm / 111.0, c.longitude + eastKm / (111.0 * cos(Math.toRadians(c.latitude))))

    private fun at(daysFromToday: Long, hour: Int, minute: Int = 0): Instant =
        LocalDate.now(zone).plusDays(daysFromToday).atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant()

    private fun weekend(day: DayOfWeek, hour: Int): Instant {
        val today = LocalDate.now(zone)
        val d = if (today.dayOfWeek == day) today else today.with(TemporalAdjusters.next(day))
        return d.atTime(hour, 0).atZone(zone).toInstant()
    }

    private fun ensureSeeded(center: GeoPoint) {
        val a = anchor
        if (a != null && Geo.distanceMeters(a, center) < 40_000) return
        anchor = center
        val mine = events.filter { it.organizerId == me }
        events.clear(); events.addAll(mine)
        activities.removeAll { it.creatorId != me }
        communities.removeAll { it.ownerId != me }
        places.clear()
        seedPeople(); seedPlaces(center); seedCommunities(center); seedEvents(center); seedActivities(center); seedInbox()
    }

    private fun person(id: String, name: String, user: String, bio: String, interests: List<String>, verified: Boolean = false) {
        people[id] = Profile(id = id, username = user, fullName = name, bio = bio, city = "Nearby", interests = interests, isVerified = verified,
            followerCount = (40..900).random(), followingCount = (20..300).random(), eventsAttended = (2..40).random(), communitiesJoined = (1..8).random(),
            activitiesCreated = (0..12).random(), isSample = true)
    }

    private fun seedPeople() {
        if (people.isNotEmpty()) return
        person("p-asha", "Asha Raman", "asha.runs", "Sunrise runner. 10K PB 48:12. Always up for a beach run.", listOf("running", "fitness"), true)
        person("p-karthik", "Karthik S", "karthik.codes", "Android dev, startup nerd. Organizes Tech Tuesdays.", listOf("technology", "startups"), true)
        person("p-meera", "Meera Iyer", "meera.frames", "Street photographer. Weekend photo walks.", listOf("photography", "art", "travel"))
        person("p-arjun", "Arjun Nair", "arjun_bats", "Weekend cricket captain. Need players most Sundays!", listOf("cricket", "football"))
        person("p-divya", "Divya K", "divya.eats", "Food trails and filter coffee. Volunteer on weekends.", listOf("food", "volunteering"))
        person("p-rahul", "Rahul M", "rahul.rides", "100 km club. Early-morning rides.", listOf("cycling", "outdoors"))
        follows += "p-asha" to "p-meera"; follows += "p-karthik" to "p-asha"; follows += me to "p-asha"
        follows += me to "p-divya"; attendance["p-divya"] = AttendanceVisibility.NOBODY   // followed, but keeps attendance private
    }

    private fun seedPlaces(c: GeoPoint) {
        listOf(
            Triple("Seaside Promenade", "park", offset(c, -2.0, 3.1)), Triple("City Sports Complex", "stadium", offset(c, 1.4, -1.2)),
            Triple("The Roastery Café", "cafe", offset(c, 0.6, 0.4)), Triple("Heritage Museum", "museum", offset(c, 2.8, 1.9)),
            Triple("Lakeview Park", "park", offset(c, -4.5, -2.2)), Triple("Makers Hub Coworking", "event_venue", offset(c, 0.9, 1.7)),
        ).forEachIndexed { i, (n, t, p) ->
            places += Place(id = "pl-$i", name = n, category = t, latitude = p.latitude, longitude = p.longitude, rating = listOf(4.6, 4.3, 4.7, 4.5, 4.4, 4.8)[i],
                address = "Sample address", attribution = "Sample data", isSample = true)
        }
    }

    private fun seedCommunities(c: GeoPoint) {
        fun comm(id: String, name: String, cat: String, desc: String, members: Int, owner: String, vis: Visibility = Visibility.PUBLIC, km: Pair<Double, Double> = 0.0 to 0.0) {
            val p = offset(c, km.first, km.second)
            communities += CommunityDetail(id = id, name = name, description = desc, category = cat, city = "Nearby", latitude = p.latitude, longitude = p.longitude,
                visibility = vis, requiresApproval = vis == Visibility.PRIVATE, memberCount = members, ownerId = owner, conversationId = "conv-$id",
                rules = "Be kind. Meet in public places. No spam or selling.", admins = listOfNotNull(people[owner]?.toSummary()?.copy(role = MemberRole.OWNER)), isSample = true)
            this.members += id to CommunityMember(newId(), owner, MemberRole.OWNER, MembershipStatus.ACTIVE, people[owner]?.toSummary())
            posts[id] = mutableListOf(
                CommunityPost(newId(), "Welcome! Introduce yourself and tell us what you'd like to do this month 👋", createdAt = Instant.now().minus(3, ChronoUnit.DAYS),
                    author = people[owner]!!.toSummary(), isPinned = true, isSample = true),
                CommunityPost(newId(), "Which day works best for our next meetup?", postType = PostType.POLL, createdAt = Instant.now().minus(20, ChronoUnit.HOURS),
                    author = people[owner]!!.toSummary(), poll = listOf(PollOption(newId(), "Saturday morning", 14), PollOption(newId(), "Sunday morning", 22), PollOption(newId(), "Weekday evening", 6)),
                    isSample = true),
            )
        }
        comm("c-runners", "City Runners", "running", "Group runs every weekend, all paces welcome. Coffee after!", 1240, "p-asha", km = -1.0 to 2.0)
        comm("c-cyclists", "Weekend Cyclists", "cycling", "Sunday rides from 30 to 100 km. Helmets mandatory.", 860, "p-rahul", km = 3.0 to -2.0)
        comm("c-photo", "Photography Club", "photography", "Photo walks, critiques and gear swaps.", 540, "p-meera", km = 1.5 to 1.0)
        comm("c-devs", "Local Developers", "technology", "Meetups, talks and hack nights for developers.", 2310, "p-karthik", km = 0.8 to 1.6)
        comm("c-cricket", "Sunday Cricket Crew", "cricket", "Tennis-ball cricket every Sunday. Invite-only to keep teams balanced.", 96, "p-arjun", Visibility.PRIVATE, 2.0 to -1.0)
        comm("c-founders", "Startup Founders Circle", "startups", "Founders helping founders. Monthly dinners.", 312, "p-karthik", Visibility.PRIVATE, 1.0 to 1.2)
    }

    private fun seedEvents(c: GeoPoint) {
        fun ev(id: String, title: String, cat: String, venue: String, start: Instant, hours: Long, km: Pair<Double, Double>, organizer: String?, going: Int,
               capacity: Int? = null, price: Double = 0.0, desc: String, source: String = "nearby", community: String? = null, family: Boolean = false) {
            val p = offset(c, km.first, km.second)
            val org = organizer?.let { people[it] }
            events += EventDetail(id = id, title = title, description = desc, category = cat, venueName = venue, address = "Sample address",
                city = "Nearby", latitude = p.latitude, longitude = p.longitude, startTime = start, endTime = start.plus(hours, ChronoUnit.HOURS),
                capacity = capacity, price = price, goingCount = going, interestedCount = going / 2, source = source, organizerId = organizer,
                organizer = org?.toSummary(), conversationId = if (source == "nearby") "conv-$id" else null, isFamilyFriendly = family,
                externalUrl = if (source != "nearby") "https://www.ticketmaster.com/" else null,
                provider = if (source != "nearby") Provider(source, "Ticketmaster", "Sample of an external listing") else null,
                registrationMethod = if (source != "nearby") RegistrationMethod.EXTERNAL else RegistrationMethod.RSVP,
                community = community?.let { cid -> communities.find { it.id == cid }?.let { CommunityRef(it.id, it.name) } }, communityId = community,
                attendeePreview = people.values.shuffled().take(4).map { it.toSummary() }, isSample = true)
        }
        ev("e-5k", "Sunrise 5K Beach Run", "running", "Seaside Promenade", at(0, 18, 30).coerceAtLeastNow(), 2, -2.0 to 3.1, "p-asha", 48, 60,
            desc = "Easy-paced 5K along the promenade followed by stretching. All levels.", community = "c-runners")
        ev("e-techtue", "Tech Tuesday: Jetpack Compose in Production", "technology", "Makers Hub Coworking", at(0, 19), 2, 0.9 to 1.7, "p-karthik", 86, 120,
            desc = "Talks on Compose performance, then pizza and networking.", community = "c-devs")
        ev("e-jazz", "Open-Air Jazz Evening", "music", "Lakeview Park", weekend(DayOfWeek.SATURDAY, 18), 3, -4.5 to -2.2, null, 420, price = 499.0,
            desc = "Sample of an external ticketed event. Tickets are sold on the provider's official page.", source = "ticketmaster")
        ev("e-food", "Street Food Trail", "food", "Old Market Square", weekend(DayOfWeek.SATURDAY, 17), 3, 1.2 to -0.6, "p-divya", 34, 40, price = 250.0,
            desc = "Walk through 8 iconic stalls. Price covers tastings.", family = true)
        ev("e-photo", "Golden Hour Photo Walk", "photography", "Heritage Museum", weekend(DayOfWeek.SUNDAY, 16), 2, 2.8 to 1.9, "p-meera", 22, 25,
            desc = "Bring any camera, phones welcome. We'll cover composition basics.", community = "c-photo")
        ev("e-ride", "Sunday 50K Group Ride", "cycling", "City Sports Complex", weekend(DayOfWeek.SUNDAY, 6), 4, 1.4 to -1.2, "p-rahul", 31, 40,
            desc = "No-drop ride at 25 km/h average. Helmet required.", community = "c-cyclists")
        ev("e-volunteer", "Beach Clean-up Drive", "volunteering", "Seaside Promenade", at(3, 7), 3, -2.2 to 3.4, "p-divya", 64,
            desc = "Gloves and bags provided. Great for families.", family = true)
        ev("e-startup", "Founders Breakfast", "startups", "The Roastery Café", at(4, 8, 30), 2, 0.6 to 0.4, "p-karthik", 18, 20, price = 350.0,
            desc = "Small-group breakfast for early-stage founders.")
        ev("e-standup", "Comedy Night", "cultural", "City Auditorium", at(5, 20), 2, 3.6 to 0.8, null, 380, price = 699.0,
            desc = "Sample of an external ticketed event.", source = "ticketmaster")
        ev("e-dance", "Salsa Social for Beginners", "dance", "Makers Hub Coworking", at(6, 19), 2, 0.9 to 1.6, "p-meera", 25, 30, price = 200.0,
            desc = "Short lesson followed by social dancing. No partner needed.")
        ev("e-film", "Classic Film Night", "movies", "City Cinema", at(2, 19, 30), 3, 1.1 to 0.5, null, 210, price = 180.0,
            desc = "Sample of an external movie listing. Seats are booked on the cinema's official page.", source = "ticketmaster")
        ev("e-match", "Club Football Match", "football", "City Stadium", weekend(DayOfWeek.SUNDAY, 17), 2, 2.4 to -1.6, null, 3200, price = 300.0,
            desc = "Sample of an external sports listing. Tickets are sold on the official page.", source = "ticketmaster")
        // an online event: no venue or map, a join link for people going, and a time zone
        events += EventDetail(id = "e-online", title = "Intro to Kotlin Multiplatform (online)", description = "A one-hour online session with live Q&A. The join link appears once you're going.",
            category = "technology", venueName = "Online", city = null, startTime = at(2, 18), endTime = at(2, 19), isOnline = true, timeZone = "Asia/Kolkata",
            goingCount = 140, interestedCount = 60, organizerId = "p-karthik", organizer = people["p-karthik"]?.toSummary(), conversationId = "conv-e-online",
            attendeePreview = people.values.shuffled().take(4).map { it.toSummary() }, isSample = true)
        onlineLinks["e-online"] = "https://meet.example.com/sample-kmp-session"
        // ticket types: a free ticket with a limited number, and a paid one (paying in the app isn't available)
        typesByEvent["e-techtue"] = mutableListOf(TicketType("tt-techtue-general", "e-techtue", "General admission", quantity = 120, soldCount = 86, sortOrder = 1))
        typesByEvent["e-food"] = mutableListOf(TicketType("tt-food-pass", "e-food", "Tasting pass", price = 250.0, quantity = 40, soldCount = 34, sortOrder = 1))
        rsvps[("e-5k" to "p-asha")] = RsvpStatus.GOING
        rsvps[("e-techtue" to "p-asha")] = RsvpStatus.GOING; heldTickets[("e-techtue" to "p-asha")] = "tt-techtue-general"
        rsvps[("e-ride" to "p-divya")] = RsvpStatus.GOING
    }

    private fun Instant.coerceAtLeastNow(): Instant = if (isBefore(Instant.now())) Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.HOURS) else this

    private fun seedActivities(c: GeoPoint) {
        fun act(id: String, title: String, cat: String, place: String, start: Instant, max: Int, joined: Int, required: Int, creator: String, km: Pair<Double, Double>,
                approval: Boolean = false, desc: String) {
            val p = offset(c, km.first, km.second); val cr = people[creator]!!
            activities += ActivitySummary(id = id, title = title, description = desc, category = cat, meetingPlace = place, city = "Nearby", latitude = p.latitude,
                longitude = p.longitude, startTime = start, endTime = start.plus(2, ChronoUnit.HOURS), maxParticipants = max, requiredParticipants = required,
                participantCount = joined, requiresApproval = approval, creatorId = creator, creatorName = cr.fullName, creatorUsername = cr.username,
                creatorVerified = cr.isVerified, conversationId = "conv-$id", groupRules = "Be on time. Meet at the main gate.", isSample = true)
            participants += Participant(newId(), creator, ParticipantStatus.APPROVED, user = cr.toSummary()).also { activityIds[it.id] = id }
        }
        act("a-cricket", "Need 3 players for Sunday cricket", "cricket", "City Sports Complex, Ground 2", weekend(DayOfWeek.SUNDAY, 7), 12, 9, 3, "p-arjun", 1.4 to -1.2,
            desc = "Tennis-ball match, 6 overs a side. Bring water.")
        act("a-badminton", "Looking for 2 badminton partners", "badminton", "Indoor Stadium Court 4", at(1, 19), 4, 2, 2, "p-asha", 0.4 to 1.1, approval = true,
            desc = "Intermediate doubles. Court booked, split cost ₹100 each.")
        act("a-run", "Morning running partner (6 min/km)", "running", "Lakeview Park main gate", at(1, 6), 3, 1, 1, "p-asha", -4.5 to -2.2,
            desc = "Easy 8K loop around the lake.")
        act("a-trek", "Weekend trek to the hills", "outdoors", "Central Bus Stand", weekend(DayOfWeek.SATURDAY, 5), 10, 10, 2, "p-rahul", 0.2 to 0.2,
            desc = "Full day trek. Carpool from the bus stand.")
        act("a-boardgames", "Board game meetup", "gaming", "The Roastery Café", at(2, 18), 8, 5, 2, "p-karthik", 0.6 to 0.4, desc = "Catan, Codenames and more.")
        act("a-pickle", "Casual pickleball session", "pickleball", "City Sports Complex", at(0, 20).coerceAtLeastNow(), 6, 3, 1, "p-arjun", 1.4 to -1.2,
            desc = "Paddles available. Beginners welcome.")
        act("a-study", "Group study: system design", "education", "Public Library, 2nd floor", at(3, 17), 6, 4, 2, "p-karthik", 2.1 to 0.3, approval = true,
            desc = "Working through classic system design problems together.")
    }

    private fun seedInbox() {
        if (conversations.any { it.id == "conv-dm-asha" }) return
        val t = Instant.now()
        conversations += Conversation("conv-dm-asha", ConversationType.DIRECT, "Asha Raman", otherUserId = "p-asha", lastMessageAt = t.minus(12, ChronoUnit.MINUTES),
            lastMessagePreview = "See you at the promenade at 6:15!", unread = 1, isSample = true)
        messages["conv-dm-asha"] = mutableListOf(
            Message(newId(), "conv-dm-asha", me, "Hey! Is the 5K okay for beginners?", createdAt = t.minus(40, ChronoUnit.MINUTES), readAt = t.minus(30, ChronoUnit.MINUTES)),
            Message(newId(), "conv-dm-asha", "p-asha", "Totally — we keep an easy pace and regroup at every km.", createdAt = t.minus(30, ChronoUnit.MINUTES)),
            Message(newId(), "conv-dm-asha", "p-asha", "See you at the promenade at 6:15!", createdAt = t.minus(12, ChronoUnit.MINUTES)),
        )
        notifications += AppNotification(newId(), "follow", "New follower", "Asha Raman started following you", "p-asha", "user", "p-asha", createdAt = t.minus(2, ChronoUnit.HOURS))
        notifications += AppNotification(newId(), "nearby_event", "New near you", "Sunrise 5K Beach Run is happening today", "e-5k", "event", createdAt = t.minus(5, ChronoUnit.HOURS))
        notifications += AppNotification(newId(), "community_announcement", "Local Developers", "Tech Tuesday is on! RSVP for a seat.", "c-devs", "community",
            createdAt = t.minus(1, ChronoUnit.DAYS), isRead = true)
    }

    private fun notify(type: String, title: String, body: String, item: String?, itemType: String?) {
        val n = AppNotification(newId(), type, title, body, item, itemType, createdAt = Instant.now())
        notifications.add(0, n); live.tryEmit(LiveEvent.NewNotification(n))
    }

    // ---------------------------------------------------------------- decorators (apply per-user state)
    /** Same rule as public.attendance_visible_to(): everyone / people the attendee follows / only them. */
    private fun canSeeAttendance(userId: String) = !isBlocked(userId) &&
        FriendsGoing.visible(attendance[userId] ?: AttendanceVisibility.EVERYONE, (userId to me) in follows, userId == me)
    private fun friendsGoingTo(eventId: String): List<UserSummary> = rsvps
        .filter { (k, v) -> k.first == eventId && v == RsvpStatus.GOING && (me to k.second) in follows && canSeeAttendance(k.second) }
        .mapNotNull { people[it.key.second]?.toSummary() }.sortedBy { it.fullName }

    private fun EventDetail.view(from: GeoPoint?): EventDetail {
        val my = rsvps[id to me]
        val friends = friendsGoingTo(id)
        return copy(myRsvp = my, isSaved = ("event" to id) in saved, distanceKm = if (isOnline) null else from?.let { Geo.roundedKm(Geo.distanceMeters(it, point)) },
            spotsLeft = capacity?.let { (it - goingCount).coerceAtLeast(0) }, friendsGoing = friends.size, friendsPreview = friends.take(3),
            attendeePreview = attendeePreview.filter { canSeeAttendance(it.id) },
            ticketTypes = typesByEvent[id].orEmpty().sortedBy { it.sortOrder }, myTicketTypeId = heldTickets[id to me],
            onlineUrl = if (isOnline && (organizerId == me || my == RsvpStatus.GOING)) onlineLinks[id] else null)
    }
    private fun ActivitySummary.view(from: GeoPoint?) = copy(myStatus = participants.firstOrNull { activityIds[it.id] == id && it.userId == me }?.status,
        isSaved = ("activity" to id) in saved, distanceKm = from?.let { Geo.roundedKm(Geo.distanceMeters(it, point)) })
    private fun CommunityDetail.view(): CommunityDetail {
        val m = members.firstOrNull { it.first == id && it.second.userId == me }?.second
        return copy(myRole = m?.role?.takeIf { m.status == MembershipStatus.ACTIVE }, myStatus = m?.status,
            contentVisible = visibility == Visibility.PUBLIC || m?.status == MembershipStatus.ACTIVE,
            pendingRequests = if (m?.role in setOf(MemberRole.OWNER, MemberRole.ADMIN, MemberRole.MODERATOR)) members.count { it.first == id && it.second.status == MembershipStatus.PENDING } else 0)
    }
    private fun isBlocked(userId: String?) = userId != null && userId in blocks

    // ================================================================ auth
    /** Demo state lives in memory; after an app restart the cached profile is re-adopted so the user stays signed in. */
    suspend fun adopt(p: Profile) = lock.withLock { if (myProfile == null) myProfile = p; signedIn = true }

    override suspend fun sendOtp(phone: String) = op { Unit }
    override suspend fun verifyOtp(phone: String, code: String) = op {
        if (code != DEMO_OTP) throw NearbyException("otp_invalid", "That code didn't work. In demo mode the code is $DEMO_OTP.")
        signedIn = true; AuthSession(me, "demo", "demo", Instant.now().plus(365, ChronoUnit.DAYS), phone)
    }
    override suspend fun signInWithGoogle(idToken: String, nonce: String?) = op { signedIn = true; AuthSession(me, "demo", "demo", Instant.now().plus(365, ChronoUnit.DAYS)) }
    override suspend fun refresh(session: AuthSession) = session
    override suspend fun signOut() = op { signedIn = false }

    // ================================================================ profile
    override suspend fun myProfile() = op { myProfile }
    override suspend fun usernameAvailable(username: String) = op { Validation.isValidUsername(username) && people.values.none { it.username.equals(username, true) } }
    override suspend fun completeProfile(draft: ProfileDraft) = op {
        if (!Validation.isAdult(draft.dateOfBirth)) fail("must_be_18")
        if (people.values.any { it.username.equals(draft.username, true) }) fail("username_taken")
        Profile(me, draft.username, draft.fullName, draft.avatarUrl, draft.bio, draft.city, draft.area, draft.interests, referralCode = "DEMO1234",
            followerCount = follows.count { it.second == me }, followingCount = follows.count { it.first == me }).also {
            myProfile = it; prefs = prefs.copy(selectedInterests = draft.interests, preferredCity = draft.city)
        }
    }
    override suspend fun updateProfile(fullName: String, bio: String?, city: String?, area: String?, interests: List<String>, avatarUrl: String?, visibility: String) = op {
        myProfile!!.copy(fullName = fullName, bio = bio, city = city, area = area, interests = interests, avatarUrl = avatarUrl, profileVisibility = visibility).also { myProfile = it }
    }
    override suspend fun profile(userId: String) = op {
        if (userId == me) return@op myProfile!!.copy(followerCount = follows.count { it.second == me }, followingCount = follows.count { it.first == me },
            eventsAttended = rsvps.count { it.key.second == me && it.value == RsvpStatus.GOING }, communitiesJoined = members.count { it.second.userId == me && it.second.status == MembershipStatus.ACTIVE },
            activitiesCreated = activities.count { it.creatorId == me })
        val p = people[userId] ?: fail("not_found")
        if (isBlocked(userId)) fail("not_found")
        val iFollow = (me to userId) in follows; val followsMe = (userId to me) in follows
        p.copy(isFollowing = iFollow, followsYou = followsMe, followerCount = (p.followerCount ?: 0) + if (iFollow) 1 else 0,
            canMessage = iFollow || followsMe, mutualCount = follows.count { it.first == me && (userId to it.second) in follows },
            mutuals = follows.filter { it.first == me && (userId to it.second) in follows }.mapNotNull { people[it.second]?.toSummary() })
    }
    override suspend fun followers(userId: String, following: Boolean) = op {
        follows.filter { if (following) it.first == userId else it.second == userId }.map { if (following) it.second else it.first }
            .mapNotNull { if (it == me) myProfile?.toSummary() else people[it]?.toSummary() }.filterNot { isBlocked(it.id) }
    }
    override suspend fun setFollowing(userId: String, follow: Boolean) = op { if (follow) follows += me to userId else follows -= me to userId; Unit }
    override suspend fun setBlocked(userId: String, blocked: Boolean) = op {
        if (blocked) { blocks += userId; follows.removeAll { (it.first == me && it.second == userId) || (it.first == userId && it.second == me) } } else blocks -= userId; Unit
    }
    override suspend fun blockedUsers() = op { blocks.mapNotNull { people[it]?.toSummary() } }
    override suspend fun report(contentType: String, contentId: String, reportedUserId: String?, reason: ReportReason, details: String?) = op { reports += "$contentType:$contentId"; Unit }
    override suspend fun preferences() = op { prefs }
    override suspend fun savePreferences(prefs: UserPreferences) = op { this.prefs = prefs }
    override suspend fun registerDevice(fcmToken: String) = op { Unit }
    override suspend fun exportData() = op {
        NearbyJson.encodeToString(Profile.serializer(), myProfile ?: fail("not_authenticated")).let { """{"demo":true,"note":"Sample export from demo mode","profile":$it}""" }
    }
    override suspend fun deleteAccount() = op { myProfile = null; signedIn = false }
    override suspend fun touchDaily() = Unit

    // ================================================================ discovery
    override suspend fun events(q: DiscoveryQuery, sort: String, limit: Int, offset: Int) = op {
        ensureSeeded(q.center)
        val list = events.map { it.view(q.center).toSummary() }
            .filter { q.matches(it) && it.status == "published" && !isBlocked(it.organizerId) && (q.communityId == null || events.first { e -> e.id == it.id }.communityId == q.communityId) }
            .filter { !q.familyFriendly || events.first { e -> e.id == it.id }.isFamilyFriendly }
        val sorted = when (sort) {
            "distance" -> list.sortedBy { Geo.distanceMeters(q.center, it.point) }
            "popular" -> list.sortedByDescending { it.goingCount * 3 + it.interestedCount }
            "trending" -> list.sortedByDescending { (it.goingCount * 3 + it.interestedCount).toDouble() / (1 + ChronoUnit.HOURS.between(Instant.now(), it.startTime).coerceAtLeast(0)) }
            else -> list.sortedBy { it.startTime }
        }
        sorted.drop(offset).take(limit)
    }
    override suspend fun activities(q: DiscoveryQuery, limit: Int, offset: Int) = op {
        ensureSeeded(q.center)
        activities.map { it.view(q.center) }.filter { q.matches(it) && !isBlocked(it.creatorId) && it.visibility == Visibility.PUBLIC }
            .let { l -> if (q.needsPeople) l.sortedBy { it.remainingSlots } else if (q.sort == SortOrder.DISTANCE) l.sortedBy { Geo.distanceMeters(q.center, it.point) } else l.sortedBy { it.startTime } }
            .drop(offset).take(limit)
    }
    override suspend fun communities(center: GeoPoint, radiusKm: Int, categories: Set<String>, mine: Boolean, limit: Int, offset: Int) = op {
        ensureSeeded(center)
        communities.map { it.view() }.filter { c ->
            (categories.isEmpty() || c.category in categories.flatMap { Categories.expand(it) }) &&
                if (mine) c.myStatus in setOf(MembershipStatus.ACTIVE, MembershipStatus.PENDING, MembershipStatus.INVITED) else true
        }.map { it.toSummary().copy(distanceKm = it.latitude?.let { lat -> Geo.roundedKm(Geo.distanceMeters(center, GeoPoint(lat, it.longitude ?: 0.0))) }) }
            .sortedByDescending { it.memberCount }.drop(offset).take(limit)
    }
    override suspend fun places(center: GeoPoint, radiusKm: Int, limit: Int) = op {
        ensureSeeded(center)
        places.map { p -> p.copy(distanceKm = Geo.roundedKm(Geo.distanceMeters(center, GeoPoint(p.latitude, p.longitude))),
            upcomingEvents = events.count { it.venueName == p.name && it.startTime.isAfter(Instant.now()) }) }.take(limit)
    }
    override suspend fun search(query: String, center: GeoPoint, radiusKm: Int, types: Set<String>, category: String?, from: Instant?, to: Instant?) = op {
        ensureSeeded(center)
        val out = mutableListOf<SearchResult>()
        fun d(p: GeoPoint) = Geo.roundedKm(Geo.distanceMeters(center, p))
        if ("event" in types) events.filter { (category == null || it.category == category) && (from == null || !it.startTime.isBefore(from)) && (to == null || it.startTime.isBefore(to)) }
            .forEach { e -> val s = maxOf(FuzzySearch.score(query, e.title), if (e.category == query.lowercase()) 0.9 else 0.0); if (s >= 0.3) out += SearchResult("event", e.id, e.title, e.venueName, e.coverImage, e.category, e.startTime, d(e.point), s) }
        if ("activity" in types) activities.filter { category == null || it.category == category }
            .forEach { a -> val s = FuzzySearch.score(query, a.title); if (s >= 0.3) out += SearchResult("activity", a.id, a.title, a.meetingPlace, null, a.category, a.startTime, d(a.point), s) }
        if ("community" in types) communities.forEach { c -> val s = FuzzySearch.score(query, c.name); if (s >= 0.3) out += SearchResult("community", c.id, c.name, "${c.memberCount} members", null, c.category, rank = s) }
        if ("user" in types) people.values.filterNot { isBlocked(it.id) }.forEach { p -> val s = maxOf(FuzzySearch.score(query, p.fullName), FuzzySearch.score(query, p.username)); if (s >= 0.3) out += SearchResult("user", p.id, p.fullName, "@${p.username}", p.avatarUrl, rank = s) }
        if ("place" in types) places.forEach { p -> val s = FuzzySearch.score(query, p.name); if (s >= 0.3) out += SearchResult("place", p.id, p.name, p.address, null, p.category, distanceKm = d(GeoPoint(p.latitude, p.longitude)), rank = s) }
        out.sortedWith(compareByDescending<SearchResult> { it.rank }.thenBy { it.distanceKm ?: 999.0 })
    }
    override suspend fun popularSearches() = listOf("running", "cricket", "photo walk", "tech meetup", "food trail")
    override suspend fun syncExternalEvents(center: GeoPoint, radiusKm: Int) = Unit
    override suspend fun searchVenues(query: String, center: GeoPoint) = op {
        ensureSeeded(center)
        val matches = places.filter { FuzzySearch.matches(query, it.name) }
        matches.ifEmpty { listOf(Place("venue-${query.hashCode()}", query.trim().replaceFirstChar { it.uppercase() }, "Sample — pin dropped at your area", "event_venue",
            center.latitude, center.longitude, isSample = true)) }
    }

    // ================================================================ events
    override suspend fun event(id: String, from: GeoPoint?) = op {
        val e = events.firstOrNull { it.id == id } ?: fail("not_found")
        if (isBlocked(e.organizerId)) fail("not_found")
        if (e.visibility == Visibility.PRIVATE && e.organizerId != me && rsvps[id to me] == null) fail("not_found")
        e.view(from)
    }
    override suspend fun rsvp(eventId: String, status: RsvpStatus) = op { doRsvp(eventId, status, claim = null) }

    /** RSVP rules shared by [rsvp] and [claimTicket]; mirrors rsvp_event() plus the ticket triggers on the server. */
    private fun doRsvp(eventId: String, status: RsvpStatus, claim: String?): RsvpResult {
        val i = events.indexOfFirst { it.id == eventId }.takeIf { it >= 0 } ?: fail("not_found")
        val e = events[i]
        when (EventRules.rsvpBlock(e.toSummary(), me)) {
            JoinBlock.External -> fail("external_event"); JoinBlock.Ended -> fail("event_ended"); JoinBlock.Cancelled -> fail("event_not_open")
            JoinBlock.IsOrganizer -> fail("organizer_cannot_rsvp"); else -> Unit
        }
        val prev = rsvps[eventId to me]
        if (prev == status) return RsvpResult(status, e.goingCount, duplicate = true)
        val final = if (status == RsvpStatus.GOING) EventRules.goingOutcome(e.capacity, e.goingCount, prev) else status
        val holds = setOf(RsvpStatus.GOING, RsvpStatus.WAITLISTED)
        if (final in holds && prev !in holds && typesByEvent[eventId].orEmpty().isNotEmpty() && claim == null) fail("ticket_required")
        val heldBefore = heldTickets[eventId to me]
        if (final in holds) { if (claim != null) heldTickets[eventId to me] = claim } else heldTickets.remove(eventId to me)
        if (prev == RsvpStatus.GOING && final != RsvpStatus.GOING) heldBefore?.let { adjustSold(eventId, it, -1) }
        if (final == RsvpStatus.GOING && prev != RsvpStatus.GOING) heldTickets[eventId to me]?.let { adjustSold(eventId, it, +1) }
        rsvps[eventId to me] = final
        val (dg, di) = EventRules.counterDelta(prev, final)
        events[i] = e.copy(goingCount = e.goingCount + dg, interestedCount = e.interestedCount + di)
        if (final == RsvpStatus.GOING && e.conversationId != null && conversations.none { it.id == e.conversationId }) {
            conversations += Conversation(e.conversationId!!, ConversationType.EVENT, e.title, relatedItemId = e.id, lastMessageAt = Instant.now(),
                lastMessagePreview = "You joined the event chat", memberCount = e.goingCount + dg, isSample = true)
        }
        return RsvpResult(final, events[i].goingCount)
    }
    private fun adjustSold(eventId: String, typeId: String, by: Int) {
        typesByEvent[eventId]?.replaceAll { if (it.id == typeId) it.copy(soldCount = (it.soldCount + by).coerceAtLeast(0)) else it }
    }
    private fun saveTicketTypes(eventId: String, drafts: List<TicketTypeDraft>, currency: String) {
        val old = typesByEvent[eventId].orEmpty()
        val kept = drafts.mapIndexed { n, d ->
            val ex = old.firstOrNull { it.id == d.id } ?: old.firstOrNull { it.name.equals(d.name.trim(), ignoreCase = true) }
            TicketType(ex?.id ?: "tt-${newId().take(8)}", eventId, d.name.trim(), price = d.price, currency = currency, quantity = d.quantity,
                soldCount = ex?.soldCount ?: 0, salesEnd = d.salesEnd, sortOrder = n + 1)
        }
        if (old.any { o -> kept.none { it.id == o.id } && (o.soldCount > 0 || heldTickets.containsValue(o.id)) }) fail("ticket_type_in_use")
        if (kept.isEmpty()) typesByEvent.remove(eventId) else typesByEvent[eventId] = kept.toMutableList()
    }

    // ================================================================ tickets and friends
    override suspend fun claimTicket(eventId: String, ticketTypeId: String) = op {
        val t = typesByEvent[eventId]?.firstOrNull { it.id == ticketTypeId } ?: fail("not_found")
        val prev = rsvps[eventId to me]
        val e = events.firstOrNull { it.id == eventId } ?: fail("not_found")
        if (prev == RsvpStatus.GOING || prev == RsvpStatus.WAITLISTED) return@op TicketResult(prev, heldTickets[eventId to me], e.goingCount, duplicate = true)
        when (Tickets.claimBlock(t)) {
            TicketBlock.SalesEnded -> fail("sales_ended"); TicketBlock.SoldOut -> fail("sold_out"); TicketBlock.PaymentRequired -> fail("payment_required"); null -> Unit
        }
        val r = doRsvp(eventId, RsvpStatus.GOING, claim = t.id)
        TicketResult(r.status, t.id, r.goingCount)
    }
    override suspend fun myTickets() = op {
        events.filter { !it.isExternal && rsvps[it.id to me] == RsvpStatus.GOING && (it.endTime ?: it.startTime.plus(3, ChronoUnit.HOURS)).isAfter(Instant.now().minus(1, ChronoUnit.DAYS)) }
            .sortedBy { it.startTime }
            .map { e ->
                val t = typesByEvent[e.id]?.firstOrNull { it.id == heldTickets[e.id to me] }
                MyTicket(e.view(anchor).toSummary(), t?.name, t?.price ?: e.price, e.currency, passFor(e.id, me), checkedIn[e.id to me], isSample = true)
            }
    }
    override suspend fun friendsGoing(eventId: String) = op {
        val e = events.firstOrNull { it.id == eventId } ?: fail("not_found")
        if (e.visibility == Visibility.PRIVATE && e.organizerId != me && rsvps[eventId to me] == null) fail("not_found")
        friendsGoingTo(eventId)
    }
    override suspend fun friendsEvents(center: GeoPoint, limit: Int) = op {
        ensureSeeded(center)
        events.filter { it.status == "published" && it.visibility == Visibility.PUBLIC && !isBlocked(it.organizerId) &&
                (it.endTime ?: it.startTime.plus(3, ChronoUnit.HOURS)).isAfter(Instant.now()) }
            .map { it.view(center).toSummary() }.filter { it.friendsGoing > 0 }
            .sortedWith(compareByDescending<EventSummary> { it.friendsGoing }.thenBy { it.startTime }).take(limit)
    }
    private fun EventDraft.toDetail(id: String, existing: EventDetail? = null) = EventDetail(id = id, title = title, description = description, category = category,
        coverImage = coverImage, venueName = if (isOnline) "Online" else venueName, address = if (isOnline) null else address, city = city,
        latitude = if (isOnline) 0.0 else latitude ?: 0.0, longitude = if (isOnline) 0.0 else longitude ?: 0.0, isOnline = isOnline, timeZone = timeZone,
        startTime = startTime, endTime = endTime,
        capacity = capacity, price = price, currency = currency, visibility = visibility, registrationMethod = registrationMethod, organizerContact = organizerContact,
        isFamilyFriendly = familyFriendly, organizerId = me, organizer = myProfile?.toSummary(), goingCount = existing?.goingCount ?: 0,
        interestedCount = existing?.interestedCount ?: 0, conversationId = existing?.conversationId ?: "conv-$id", communityId = communityId, isSample = true)
    override suspend fun createEvent(d: EventDraft) = op {
        val limit = PlanLimits.of(if (myProfile?.isPremium == true) Plan.PREMIUM else Plan.FREE).eventsPerMonth
        if (events.count { it.organizerId == me } >= limit) fail("plan_limit_events")
        if (d.isOnline && (d.onlineUrl == null || !OnlineEvents.isValidUrl(d.onlineUrl!!))) fail("invalid_online_url")
        val id = "e-${newId().take(8)}"
        saveTicketTypes(id, d.ticketTypes, d.currency)
        events.add(0, d.toDetail(id))
        if (d.isOnline) onlineLinks[id] = d.onlineUrl!!.trim()
        conversations += Conversation("conv-$id", ConversationType.EVENT, d.title, relatedItemId = id, lastMessageAt = Instant.now(), lastMessagePreview = "Event chat created", memberCount = 1, isSample = true)
        id
    }
    override suspend fun updateEvent(id: String, d: EventDraft) = op {
        val i = events.indexOfFirst { it.id == id && it.organizerId == me }; if (i < 0) fail("forbidden")
        if (d.isOnline && (d.onlineUrl == null || !OnlineEvents.isValidUrl(d.onlineUrl!!))) fail("invalid_online_url")
        saveTicketTypes(id, d.ticketTypes, d.currency)
        events[i] = d.toDetail(id, events[i])
        if (d.isOnline) onlineLinks[id] = d.onlineUrl!!.trim() else onlineLinks.remove(id)
        Unit
    }
    override suspend fun setEventStatus(id: String, status: String) = op {
        val i = events.indexOfFirst { it.id == id && it.organizerId == me }; if (i < 0) fail("forbidden"); events[i] = events[i].copy(status = status)
    }
    override suspend fun deleteEvent(id: String) = op { if (!events.removeIf { it.id == id && it.organizerId == me }) fail("forbidden") }
    override suspend fun eventAttendees(id: String) = op {
        val e = events.firstOrNull { it.id == id } ?: fail("not_found")
        val listed = rsvps.filter { it.key.first == id && it.value != RsvpStatus.CANCELLED }.mapNotNull { (k, v) ->
            (if (k.second == me) myProfile?.toSummary() else people[k.second]?.toSummary())?.let { it to v } }
        (listed + e.attendeePreview.filter { a -> listed.none { it.first.id == a.id } }.map { it to RsvpStatus.GOING }).filterNot { isBlocked(it.first.id) }
    }
    override suspend fun removeAttendee(eventId: String, userId: String) = op {
        val i = events.indexOfFirst { it.id == eventId && it.organizerId == me }; if (i < 0) fail("forbidden")
        if (rsvps.remove(eventId to userId) == RsvpStatus.GOING) {
            events[i] = events[i].copy(goingCount = events[i].goingCount - 1)
            heldTickets.remove(eventId to userId)?.let { adjustSold(eventId, it, -1) }
        }
        events[i] = events[i].copy(attendeePreview = events[i].attendeePreview.filterNot { it.id == userId }); Unit
    }
    override suspend fun myEvents() = op {
        events.filter { it.organizerId == me || rsvps[it.id to me]?.let { s -> s != RsvpStatus.CANCELLED } == true }.map { it.view(anchor).toSummary() }
    }
    override suspend fun invite(itemType: String, itemId: String, userId: String) = op { Unit }

    // ================================================================ paperless check-in
    private fun passFor(eventId: String, userId: String) = passes.getOrPut(eventId to userId) {
        var c: String; do { c = CheckIn.newCode() } while (passes.any { it.key.first == eventId && it.value == c }); c
    }
    private fun myEvent(eventId: String) = events.firstOrNull { it.id == eventId && it.organizerId == me } ?: fail("forbidden")
    private fun guest(eventId: String, userId: String): Guest {
        val u = (if (userId == me) myProfile?.toSummary() else people[userId]?.toSummary()) ?: UserSummary(userId, "Guest")
        return Guest(u, rsvps[eventId to userId] ?: RsvpStatus.GOING, checkedIn[eventId to userId])
    }
    /** People going to [eventId]: real RSVPs plus the sample attendees shown on the card. */
    private fun goingIds(eventId: String): List<String> {
        val e = events.firstOrNull { it.id == eventId } ?: return emptyList()
        return (rsvps.filter { it.key.first == eventId && it.value == RsvpStatus.GOING }.map { it.key.second } + e.attendeePreview.map { it.id }).distinct()
    }
    /** Tests only: someone else RSVPs (the demo has no second signed-in user). */
    internal fun seedRsvp(eventId: String, userId: String, status: RsvpStatus = RsvpStatus.GOING) { rsvps[eventId to userId] = status }

    override suspend fun myPass(eventId: String) = op {
        val e = events.firstOrNull { it.id == eventId } ?: fail("not_found")
        if (e.isExternal) fail("external_event")
        if (rsvps[eventId to me] != RsvpStatus.GOING) fail("not_going")
        EventPass(eventId, passFor(eventId, me), checkedIn[eventId to me], isSample = true)
    }
    override suspend fun guestList(eventId: String) = op { myEvent(eventId); goingIds(eventId).map { guest(eventId, it) } }
    override suspend fun checkInByCode(eventId: String, code: String) = op {
        myEvent(eventId)
        val wanted = CheckIn.normalise(code)
        // sample attendees get passes too, so a host can try the door flow in demo mode
        goingIds(eventId).forEach { passFor(eventId, it) }
        val userId = passes.entries.firstOrNull { it.key.first == eventId && it.value == wanted }?.key?.second ?: fail("pass_not_found")
        if (rsvps[eventId to userId]?.let { it != RsvpStatus.GOING } == true) fail("not_going")
        checkedIn.putIfAbsent(eventId to userId, Instant.now())
        guest(eventId, userId)
    }
    override suspend fun setCheckedIn(eventId: String, userId: String, checkedIn: Boolean) = op {
        myEvent(eventId)
        if (userId !in goingIds(eventId)) fail("not_going")
        if (checkedIn) this.checkedIn.putIfAbsent(eventId to userId, Instant.now()) else this.checkedIn.remove(eventId to userId)
        guest(eventId, userId)
    }

    // ================================================================ activities
    override suspend fun activity(id: String, from: GeoPoint?) = op {
        (activities.firstOrNull { it.id == id } ?: fail("not_found")).also { if (isBlocked(it.creatorId)) fail("not_found") }.view(from)
    }
    override suspend fun joinActivity(id: String, message: String?) = op {
        val i = activities.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: fail("not_found")
        val a = activities[i].view(null)
        when (ActivityRules.joinBlock(a, me)) {
            JoinBlock.AlreadyJoined -> return@op JoinActivityResult(a.myStatus!!, a.participantCount, duplicate = true)
            JoinBlock.Full -> fail("activity_full"); JoinBlock.Ended -> fail("activity_started"); JoinBlock.IsOrganizer -> fail("creator_cannot_join")
            JoinBlock.Removed -> fail("removed_by_organizer"); JoinBlock.Cancelled -> fail("activity_not_open"); else -> Unit
        }
        val status = ActivityRules.joinOutcome(a.requiresApproval)
        participants.removeAll { activityIds[it.id] == id && it.userId == me }
        participants += Participant(newId(), me, status, message, myProfile?.toSummary()).also { activityIds[it.id] = id }
        if (status == ParticipantStatus.APPROVED) {
            activities[i] = activities[i].copy(participantCount = a.participantCount + 1)
            if (conversations.none { it.id == a.conversationId }) conversations += Conversation(a.conversationId ?: "conv-$id", ConversationType.ACTIVITY, a.title,
                relatedItemId = id, lastMessageAt = Instant.now(), lastMessagePreview = "You joined the group", memberCount = a.participantCount + 1, isSample = true)
        } else {
            // simulate the organizer approving a little later so the flow can be seen end to end
            notify("join_request", "Request sent", "We'll let you know when ${a.creatorName} responds", id, "activity")
        }
        JoinActivityResult(status, activities[i].participantCount)
    }
    override suspend fun leaveActivity(id: String, removeUserId: String?) = op {
        val i = activities.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: fail("not_found")
        val target = removeUserId ?: me
        if (removeUserId != null && activities[i].creatorId != me) fail("forbidden")
        val p = participants.firstOrNull { activityIds[it.id] == id && it.userId == target } ?: return@op
        participants.remove(p); participants += p.copy(status = if (removeUserId == null) ParticipantStatus.LEFT else ParticipantStatus.REMOVED).also { activityIds[it.id] = id }
        if (p.status == ParticipantStatus.APPROVED) activities[i] = activities[i].copy(participantCount = (activities[i].participantCount - 1).coerceAtLeast(1))
        if (removeUserId == null) conversations.removeIf { it.id == activities[i].conversationId }
    }
    override suspend fun participants(activityId: String) = op {
        val a = activities.firstOrNull { it.id == activityId } ?: fail("not_found")
        participants.filter { activityIds[it.id] == activityId && it.status in setOf(ParticipantStatus.APPROVED, ParticipantStatus.PENDING) && (a.creatorId == me || it.status == ParticipantStatus.APPROVED || it.userId == me) }
    }
    override suspend fun decideParticipant(participantId: String, approve: Boolean) = op {
        val p = participants.firstOrNull { it.id == participantId } ?: fail("not_found")
        val i = activities.indexOfFirst { it.id == activityIds[participantId] }
        if (activities[i].creatorId != me) fail("forbidden")
        if (p.status != ParticipantStatus.PENDING) fail("not_pending")
        if (approve && activities[i].isFull) fail("activity_full")
        participants.remove(p); participants += p.copy(status = if (approve) ParticipantStatus.APPROVED else ParticipantStatus.REJECTED).also { activityIds[it.id] = activities[i].id }
        if (approve) activities[i] = activities[i].copy(participantCount = activities[i].participantCount + 1)
    }
    private fun ActivityDraft.toSummary(id: String, existing: ActivitySummary? = null) = ActivitySummary(id = id, title = title, description = description, category = category,
        meetingPlace = meetingPlace, city = city, latitude = latitude, longitude = longitude, startTime = startTime, endTime = endTime, maxParticipants = maxParticipants,
        requiredParticipants = requiredParticipants, participantCount = existing?.participantCount ?: 1, price = price, requiresApproval = requiresApproval,
        visibility = visibility, groupRules = groupRules, creatorId = me, creatorName = myProfile?.fullName, creatorUsername = myProfile?.username,
        conversationId = existing?.conversationId ?: "conv-$id", isSample = true)
    override suspend fun createActivity(d: ActivityDraft) = op {
        val id = "a-${newId().take(8)}"; activities.add(0, d.toSummary(id))
        participants += Participant(newId(), me, ParticipantStatus.APPROVED, user = myProfile?.toSummary()).also { activityIds[it.id] = id }
        // A sample request arrives so organizers can try approve/reject.
        if (d.requiresApproval) participants += Participant(newId(), "p-meera", ParticipantStatus.PENDING, "Hi! I'd love to join.", people["p-meera"]?.toSummary()).also { activityIds[it.id] = id }
        conversations += Conversation("conv-$id", ConversationType.ACTIVITY, d.title, relatedItemId = id, lastMessageAt = Instant.now(), lastMessagePreview = "Group created", memberCount = 1, isSample = true)
        id
    }
    override suspend fun updateActivity(id: String, d: ActivityDraft) = op {
        val i = activities.indexOfFirst { it.id == id && it.creatorId == me }; if (i < 0) fail("forbidden")
        if (d.maxParticipants < activities[i].participantCount) throw NearbyException("limit_below_joined", "The limit can't be lower than people already joined.")
        activities[i] = d.toSummary(id, activities[i])
    }
    override suspend fun setActivityStatus(id: String, status: String) = op {
        val i = activities.indexOfFirst { it.id == id && it.creatorId == me }; if (i < 0) fail("forbidden"); activities[i] = activities[i].copy(status = status)
    }
    override suspend fun deleteActivity(id: String) = op { if (!activities.removeIf { it.id == id && it.creatorId == me }) fail("forbidden") }
    override suspend fun myActivities() = op {
        activities.filter { a -> a.creatorId == me || participants.any { activityIds[it.id] == a.id && it.userId == me && it.status in setOf(ParticipantStatus.APPROVED, ParticipantStatus.PENDING) } }.map { it.view(anchor) }
    }

    // ================================================================ communities
    override suspend fun community(id: String) = op { (communities.firstOrNull { it.id == id } ?: fail("not_found")).view().let { if (it.contentVisible) it else it.copy(rules = null) } }
    override suspend fun joinCommunity(id: String) = op {
        val i = communities.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: fail("not_found")
        val c = communities[i].view()
        if (c.myStatus == MembershipStatus.BANNED) fail("banned_from_community")
        if (c.myStatus == MembershipStatus.ACTIVE || c.myStatus == MembershipStatus.PENDING) return@op JoinCommunityResult(c.myStatus!!, c.memberCount, true)
        val status = CommunityRules.joinOutcome(c.visibility, c.requiresApproval, c.myStatus)
        members.removeAll { it.first == id && it.second.userId == me }
        members += id to CommunityMember(newId(), me, MemberRole.MEMBER, status, myProfile?.toSummary())
        if (status == MembershipStatus.ACTIVE) {
            communities[i] = communities[i].copy(memberCount = c.memberCount + 1)
            if (conversations.none { it.id == c.conversationId }) conversations += Conversation(c.conversationId!!, ConversationType.COMMUNITY, c.name, relatedItemId = id,
                lastMessageAt = Instant.now(), lastMessagePreview = "Welcome to ${c.name}!", memberCount = c.memberCount + 1, isSample = true)
        }
        JoinCommunityResult(status, communities[i].memberCount)
    }
    override suspend fun leaveCommunity(id: String) = op {
        val i = communities.indexOfFirst { it.id == id }
        val m = members.firstOrNull { it.first == id && it.second.userId == me } ?: return@op
        if (m.second.role == MemberRole.OWNER) fail("owner_must_transfer")
        members.remove(m)
        if (m.second.status == MembershipStatus.ACTIVE) communities[i] = communities[i].copy(memberCount = communities[i].memberCount - 1)
        conversations.removeIf { it.id == communities[i].conversationId }
    }
    override suspend fun members(communityId: String, status: MembershipStatus) = op {
        val c = communities.firstOrNull { it.id == communityId }?.view() ?: fail("not_found")
        if (status != MembershipStatus.ACTIVE && !CommunityRules.canModerate(c.myRole)) fail("forbidden")
        if (!c.contentVisible) return@op emptyList()
        val real = members.filter { it.first == communityId && it.second.status == status }.map { it.second }
        if (status == MembershipStatus.ACTIVE) real + people.values.filter { p -> real.none { it.userId == p.id } }.take(4)
            .map { CommunityMember("sample-${it.id}-$communityId", it.id, MemberRole.MEMBER, MembershipStatus.ACTIVE, it.toSummary()) } else real
    }
    override suspend fun decideMember(memberId: String, approve: Boolean) = op {
        val idx = members.indexOfFirst { it.second.id == memberId }.takeIf { it >= 0 } ?: fail("not_found")
        val (cid, m) = members[idx]
        if (!CommunityRules.canModerate(communities.first { it.id == cid }.view().myRole)) fail("forbidden")
        members[idx] = cid to m.copy(status = if (approve) MembershipStatus.ACTIVE else MembershipStatus.REJECTED)
        if (approve) communities.replaceAll { if (it.id == cid) it.copy(memberCount = it.memberCount + 1) else it }
    }
    override suspend fun setMemberRole(memberId: String, role: MemberRole, ban: Boolean) = op {
        val idx = members.indexOfFirst { it.second.id == memberId }.takeIf { it >= 0 } ?: fail("not_found")
        val (cid, m) = members[idx]
        val actor = communities.first { it.id == cid }.view().myRole
        if (!ban && !CommunityRules.canChangeRole(actor, m.role, role)) fail("forbidden")
        if (ban && !CommunityRules.canModerate(actor)) fail("forbidden")
        members[idx] = cid to if (ban) m.copy(status = MembershipStatus.BANNED, role = MemberRole.MEMBER) else m.copy(role = role)
    }
    override suspend fun inviteToCommunity(communityId: String, userId: String) = op { Unit }
    override suspend fun createCommunity(d: CommunityDraft) = op {
        val limit = PlanLimits.of(if (myProfile?.isPremium == true) Plan.PREMIUM else Plan.FREE).communitiesOwned
        if (communities.count { it.ownerId == me } >= limit) fail("plan_limit_communities")
        val id = "c-${newId().take(8)}"
        communities.add(0, CommunityDetail(id = id, name = d.name, description = d.description, category = d.category, coverImage = d.coverImage, city = d.city,
            latitude = d.latitude, longitude = d.longitude, visibility = d.visibility, requiresApproval = d.requiresApproval, rules = d.rules, memberCount = 1,
            ownerId = me, conversationId = "conv-$id", admins = listOfNotNull(myProfile?.toSummary()?.copy(role = MemberRole.OWNER)), isSample = true))
        members += id to CommunityMember(newId(), me, MemberRole.OWNER, MembershipStatus.ACTIVE, myProfile?.toSummary())
        if (d.visibility == Visibility.PRIVATE || d.requiresApproval) members += id to CommunityMember(newId(), "p-divya", MemberRole.MEMBER, MembershipStatus.PENDING, people["p-divya"]?.toSummary())
        posts[id] = mutableListOf()
        conversations += Conversation("conv-$id", ConversationType.COMMUNITY, d.name, relatedItemId = id, lastMessageAt = Instant.now(), lastMessagePreview = "Community chat created", memberCount = 1, isSample = true)
        id
    }
    override suspend fun updateCommunity(id: String, d: CommunityDraft) = op {
        val i = communities.indexOfFirst { it.id == id }; if (i < 0 || !CommunityRules.canEditCommunity(communities[i].view().myRole)) fail("forbidden")
        communities[i] = communities[i].copy(name = d.name, description = d.description, category = d.category, city = d.city, coverImage = d.coverImage ?: communities[i].coverImage,
            rules = d.rules, visibility = d.visibility, requiresApproval = d.requiresApproval)
    }
    override suspend fun deleteCommunity(id: String) = op { if (!communities.removeIf { it.id == id && it.ownerId == me }) fail("forbidden") }
    override suspend fun feed(communityId: String, before: Instant?) = op {
        val c = communities.firstOrNull { it.id == communityId }?.view() ?: fail("not_found")
        if (!c.contentVisible) emptyList() else (posts[communityId] ?: emptyList()).filter { before == null || it.createdAt.isBefore(before) }
            .filterNot { isBlocked(it.author.id) }.sortedWith(compareByDescending<CommunityPost> { it.isPinned }.thenByDescending { it.createdAt })
    }
    override suspend fun createPost(communityId: String, content: String, mediaUrls: List<String>, type: PostType, relatedId: String?) = op {
        if (!CommunityRules.canPost(communities.first { it.id == communityId }.view().myStatus)) fail("members_only")
        posts.getOrPut(communityId) { mutableListOf() }.add(0, CommunityPost(newId(), content, mediaUrls, type,
            relatedEventId = relatedId.takeIf { type == PostType.EVENT }, relatedActivityId = relatedId.takeIf { type == PostType.ACTIVITY },
            createdAt = Instant.now(), author = myProfile!!.toSummary(), isSample = true)); Unit
    }
    override suspend fun createPoll(communityId: String, question: String, options: List<String>) = op {
        if (options.size !in 2..6) fail("poll_options_2_to_6")
        if (!CommunityRules.canPost(communities.first { it.id == communityId }.view().myStatus)) fail("members_only")
        posts.getOrPut(communityId) { mutableListOf() }.add(0, CommunityPost(newId(), question, postType = PostType.POLL, createdAt = Instant.now(),
            author = myProfile!!.toSummary(), poll = options.map { PollOption(newId(), it, 0) }, isSample = true)); Unit
    }
    override suspend fun vote(optionId: String) = op {
        posts.forEach { (cid, list) ->
            val i = list.indexOfFirst { p -> p.poll?.any { it.id == optionId } == true }
            if (i >= 0) {
                if (!CommunityRules.canPost(communities.first { it.id == cid }.view().myStatus)) fail("members_only")
                val p = list[i]
                if (p.myVote == optionId) return@op
                list[i] = p.copy(myVote = optionId, poll = p.poll!!.map { o -> when (o.id) { optionId -> o.copy(votes = o.votes + 1); p.myVote -> o.copy(votes = o.votes - 1); else -> o } })
            }
        }
    }
    override suspend fun deletePost(postId: String) = op { posts.values.forEach { l -> l.removeAll { it.id == postId && it.author.id == me } } }

    // ================================================================ saved
    override suspend fun saved(from: GeoPoint) = op {
        SavedItems(events.filter { ("event" to it.id) in saved }.map { it.view(from).toSummary() },
            activities.filter { ("activity" to it.id) in saved }.map { it.view(from) },
            communities.filter { ("community" to it.id) in saved }.map { it.view().toSummary() })
    }
    override suspend fun setSaved(type: String, id: String, saved: Boolean) = op { if (saved) this.saved += type to id else this.saved -= type to id; Unit }

    // ================================================================ messaging
    override suspend fun conversations() = op {
        seedPeople(); seedInbox()   // the inbox doesn't depend on location, so it's available before any feed loads
        conversations.filterNot { isBlocked(it.otherUserId) }.map { c ->
            val last = messages[c.id]?.lastOrNull()
            c.copy(lastMessageAt = last?.createdAt ?: c.lastMessageAt, lastMessagePreview = last?.let { it.content ?: "📷 Photo" } ?: c.lastMessagePreview,
                unread = messages[c.id]?.count { it.senderId != me && it.readAt == null } ?: c.unread)
        }.sortedByDescending { it.lastMessageAt }
    }
    override suspend fun messages(conversationId: String, before: Instant?, limit: Int) = op {
        (messages[conversationId] ?: emptyList()).filter { before == null || it.createdAt.isBefore(before) }.sortedByDescending { it.createdAt }.take(limit)
    }
    override suspend fun sendMessage(conversationId: String, content: String?, mediaUrl: String?, clientId: String) = op {
        val conv = conversations.firstOrNull { it.id == conversationId } ?: fail("not_found")
        if (isBlocked(conv.otherUserId)) fail("blocked")
        val list = messages.getOrPut(conversationId) { mutableListOf() }
        list.firstOrNull { it.clientId == clientId }?.let { return@op it }   // idempotent retries
        if (list.count { it.senderId == me && it.createdAt.isAfter(Instant.now().minusSeconds(60)) } >= 30) fail("rate_limited")
        val m = Message(newId(), conversationId, me, content?.trim(), mediaUrl, clientId, Instant.now())
        list += m
        m
    }
    override suspend fun markRead(conversationId: String) = op { messages[conversationId]?.replaceAll { if (it.senderId != me && it.readAt == null) it.copy(readAt = Instant.now()) else it }; Unit }
    override suspend fun directConversation(userId: String) = op {
        if (isBlocked(userId)) fail("blocked")
        val p = people[userId] ?: fail("not_found")
        if ((me to userId) !in follows && (userId to me) !in follows) fail("dm_not_allowed")
        conversations.firstOrNull { it.type == ConversationType.DIRECT && it.otherUserId == userId }?.id
            ?: "conv-dm-${p.username}".also { conversations += Conversation(it, ConversationType.DIRECT, p.fullName, p.avatarUrl, userId, lastMessageAt = Instant.now(), isSample = true) }
    }
    override suspend fun leaveConversation(conversationId: String) = op { conversations.removeIf { it.id == conversationId }; Unit }
    override suspend fun setMuted(conversationId: String, muted: Boolean) = op { conversations.replaceAll { if (it.id == conversationId) it.copy(isMuted = muted) else it } }
    override fun live(userId: String, conversationId: String?): Flow<LiveEvent> =
        live.filter { conversationId == null || it !is LiveEvent.NewMessage || it.message.conversationId == conversationId }

    // ================================================================ notifications
    override suspend fun notifications(before: Instant?) = op { notifications.filter { before == null || it.createdAt.isBefore(before) } }
    override suspend fun markNotificationsRead(ids: List<String>?) = op { notifications.replaceAll { if (ids == null || it.id in ids) it.copy(isRead = true) else it } }

    // ================================================================ media (kept on-device in demo mode)
    override suspend fun upload(bucket: String, path: String, bytes: ByteArray, contentType: String): String = op {
        val f = java.io.File.createTempFile("nearby-demo-", ".jpg"); f.writeBytes(bytes); f.toURI().toString()
    }
    override suspend fun mediaUrl(bucket: String, path: String) = path

    // ================================================================ premium
    override suspend fun pricing(region: String) = RegionalPricing("IN", "INR", 99.0, 699.0, "Launch test price — not a confirmed market price")
    override suspend fun verifyPurchase(productId: String, purchaseToken: String) = false

    companion object { const val DEMO_OTP = "123456" }
}

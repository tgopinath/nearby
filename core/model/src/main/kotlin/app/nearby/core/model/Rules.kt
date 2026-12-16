package app.nearby.core.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Client-side mirrors of the server rules. The server is authoritative; these drive UI state and offline/demo mode. */

sealed interface JoinBlock {
    data object Ended : JoinBlock
    data object Cancelled : JoinBlock
    data object Full : JoinBlock
    data object IsOrganizer : JoinBlock
    data object External : JoinBlock
    data object Removed : JoinBlock
    data object AlreadyJoined : JoinBlock
}

object EventRules {
    /** What happens when someone taps Going. */
    fun goingOutcome(capacity: Int?, goingCount: Int, current: RsvpStatus?): RsvpStatus = when {
        current == RsvpStatus.GOING -> RsvpStatus.GOING
        capacity != null && goingCount >= capacity -> RsvpStatus.WAITLISTED
        else -> RsvpStatus.GOING
    }

    fun rsvpBlock(e: EventSummary, userId: String?, now: Instant = Instant.now()): JoinBlock? = when {
        e.isExternal -> JoinBlock.External
        e.status == "cancelled" -> JoinBlock.Cancelled
        (e.endTime ?: e.startTime.plusSeconds(3 * 3600)).isBefore(now) -> JoinBlock.Ended
        userId != null && e.organizerId == userId -> JoinBlock.IsOrganizer
        else -> null
    }

    /** Counter deltas for a status transition, mirroring rsvp_event(). */
    fun counterDelta(prev: RsvpStatus?, next: RsvpStatus): Pair<Int, Int> {
        fun going(s: RsvpStatus?) = if (s == RsvpStatus.GOING) 1 else 0
        fun interested(s: RsvpStatus?) = if (s == RsvpStatus.INTERESTED || s == RsvpStatus.MAYBE) 1 else 0
        return (going(next) - going(prev)) to (interested(next) - interested(prev))
    }
}

object ActivityRules {
    fun remainingSlots(max: Int, joined: Int) = (max - joined).coerceAtLeast(0)

    fun joinBlock(a: ActivitySummary, userId: String?, now: Instant = Instant.now()): JoinBlock? = when {
        a.status == "cancelled" -> JoinBlock.Cancelled
        a.startTime.isBefore(now.minusSeconds(15 * 60)) -> JoinBlock.Ended
        userId != null && a.creatorId == userId -> JoinBlock.IsOrganizer
        a.myStatus == ParticipantStatus.APPROVED || a.myStatus == ParticipantStatus.PENDING -> JoinBlock.AlreadyJoined
        a.myStatus == ParticipantStatus.REMOVED -> JoinBlock.Removed
        a.participantCount >= a.maxParticipants -> JoinBlock.Full
        else -> null
    }

    fun joinOutcome(requiresApproval: Boolean) = if (requiresApproval) ParticipantStatus.PENDING else ParticipantStatus.APPROVED

    /** How many more people the organizer still needs before the activity can happen. */
    fun stillNeeded(required: Int, joined: Int) = (required - (joined - 1)).coerceAtLeast(0)
}

object CommunityRules {
    private fun rank(r: MemberRole?) = when (r) { MemberRole.OWNER -> 4; MemberRole.ADMIN -> 3; MemberRole.MODERATOR -> 2; MemberRole.MEMBER -> 1; null -> 0 }

    fun canPost(status: MembershipStatus?) = status == MembershipStatus.ACTIVE
    fun canModerate(role: MemberRole?) = rank(role) >= 2
    fun canEditCommunity(role: MemberRole?) = rank(role) >= 3

    /** Mirrors set_member_role(): who may change whose role. */
    fun canChangeRole(actor: MemberRole?, target: MemberRole, to: MemberRole): Boolean = when {
        target == MemberRole.OWNER -> false
        actor == MemberRole.OWNER -> to != MemberRole.OWNER
        actor == MemberRole.ADMIN -> to in setOf(MemberRole.MODERATOR, MemberRole.MEMBER) && target != MemberRole.ADMIN
        actor == MemberRole.MODERATOR -> target == MemberRole.MEMBER && to == MemberRole.MEMBER
        else -> false
    }

    fun joinOutcome(visibility: Visibility, requiresApproval: Boolean, current: MembershipStatus?): MembershipStatus = when {
        current == MembershipStatus.INVITED -> MembershipStatus.ACTIVE
        visibility == Visibility.PRIVATE || requiresApproval -> MembershipStatus.PENDING
        else -> MembershipStatus.ACTIVE
    }
}

enum class Plan { FREE, PREMIUM }

object PlanLimits {
    data class Limits(val eventsPerMonth: Int, val activitiesPerMonth: Int, val communitiesOwned: Int)
    fun of(plan: Plan) = when (plan) {
        Plan.FREE -> Limits(eventsPerMonth = 3, activitiesPerMonth = 10, communitiesOwned = 1)
        Plan.PREMIUM -> Limits(eventsPerMonth = 30, activitiesPerMonth = 100, communitiesOwned = 10)
    }
    /** Premium-only discovery filters (spec §19). */
    val premiumFilters = setOf(DiscoveryFilter.FriendsGoing, DiscoveryFilter.HighlyRated)
}

enum class TimeWindow(val label: String) { ANY("Any time"), TODAY("Today"), TOMORROW("Tomorrow"), WEEKEND("This weekend"), WEEK("This week") }

object TimeWindows {
    /** [from, to) for a window in the user's zone. */
    fun range(w: TimeWindow, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Pair<Instant, Instant?> {
        val today = LocalDate.ofInstant(now, zone)
        fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant()
        return when (w) {
            TimeWindow.ANY -> now to null
            TimeWindow.TODAY -> now to start(today.plusDays(1))
            TimeWindow.TOMORROW -> start(today.plusDays(1)) to start(today.plusDays(2))
            TimeWindow.WEEKEND -> {
                val sat = if (today.dayOfWeek == DayOfWeek.SATURDAY || today.dayOfWeek == DayOfWeek.SUNDAY) today
                    else today.with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
                val satStart = if (sat == today) now else start(sat)
                val monday = (if (today.dayOfWeek == DayOfWeek.SUNDAY) today else sat).with(TemporalAdjusters.next(DayOfWeek.MONDAY))
                satStart to start(monday)
            }
            TimeWindow.WEEK -> now to start(today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)))
        }
    }
}

enum class PriceFilter(val wire: String) { ANY("any"), FREE("free"), PAID("paid") }
enum class SortOrder(val wire: String, val label: String) { SOONEST("soonest", "Soonest"), DISTANCE("distance", "Distance"), POPULAR("popular", "Popularity") }

sealed interface DiscoveryFilter {
    data object FriendsGoing : DiscoveryFilter
    data object HighlyRated : DiscoveryFilter
}

/** All Explore/See-all filters in one value so they survive map ↔ list switches. */
enum class OnlineMode(val wire: String) { EXCLUDE("exclude"), INCLUDE("include"), ONLY("only") }

data class DiscoveryQuery(
    val center: GeoPoint,
    val radiusKm: Int = 10,
    val time: TimeWindow = TimeWindow.ANY,
    val categories: Set<String> = emptySet(),
    val price: PriceFilter = PriceFilter.ANY,
    val familyFriendly: Boolean = false,
    val sort: SortOrder = SortOrder.SOONEST,
    val friendsGoingOnly: Boolean = false,
    val needsPeople: Boolean = false,
    val communityId: String? = null,
    /** Online events have no location: by default local feeds leave them out and the Online section shows them. */
    val online: OnlineMode = OnlineMode.EXCLUDE,
) {
    val activeFilterCount get() = listOf(time != TimeWindow.ANY, categories.isNotEmpty(), price != PriceFilter.ANY, familyFriendly,
        sort != SortOrder.SOONEST, friendsGoingOnly).count { it }

    /** Local filter used for cached/demo data; the server applies the same rules in discover_events(). */
    fun matches(e: EventSummary, now: Instant = Instant.now()): Boolean {
        val (from, to) = TimeWindows.range(time, now)
        val end = e.endTime ?: e.startTime.plusSeconds(3 * 3600)
        val distOk = when (online) {
            OnlineMode.EXCLUDE -> !e.isOnline && Geo.distanceMeters(center, e.point) <= radiusKm * 1000.0
            OnlineMode.ONLY -> e.isOnline
            OnlineMode.INCLUDE -> e.isOnline || Geo.distanceMeters(center, e.point) <= radiusKm * 1000.0
        }
        val catOk = categories.isEmpty() || categories.flatMap { Categories.expand(it) }.contains(e.category)
        val priceOk = when (price) { PriceFilter.ANY -> true; PriceFilter.FREE -> e.isFree; PriceFilter.PAID -> !e.isFree }
        return e.status == "published" && distOk && !end.isBefore(from) && (to == null || e.startTime.isBefore(to)) && catOk && priceOk &&
            (!friendsGoingOnly || e.friendsGoing > 0)
    }

    fun matches(a: ActivitySummary, now: Instant = Instant.now()): Boolean {
        val (from, to) = TimeWindows.range(time, now)
        val end = a.endTime ?: a.startTime.plusSeconds(2 * 3600)
        val catOk = categories.isEmpty() || categories.flatMap { Categories.expand(it) }.contains(a.category)
        val priceOk = when (price) { PriceFilter.ANY -> true; PriceFilter.FREE -> a.isFree; PriceFilter.PAID -> !a.isFree }
        return a.status == "published" && Geo.distanceMeters(center, a.point) <= radiusKm * 1000.0 && !end.isBefore(from) &&
            (to == null || a.startTime.isBefore(to)) && catOk && priceOk && (!needsPeople || !a.isFull)
    }

    fun sortEvents(list: List<EventSummary>): List<EventSummary> = when (sort) {
        SortOrder.SOONEST -> list.sortedBy { it.startTime }
        SortOrder.DISTANCE -> list.sortedBy { Geo.distanceMeters(center, it.point) }
        SortOrder.POPULAR -> list.sortedByDescending { it.goingCount * 3 + it.interestedCount }
    }
}

/** Small typo-tolerant matcher for local search (cache + demo). Server uses pg_trgm. */
object FuzzySearch {
    private fun trigrams(s: String): Set<String> {
        val p = "  ${s.lowercase().trim()} "
        return if (p.length < 3) setOf(p) else (0..p.length - 3).map { p.substring(it, it + 3) }.toSet()
    }

    fun similarity(a: String, b: String): Double {
        val x = trigrams(a); val y = trigrams(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return x.intersect(y).size.toDouble() / x.union(y).size
    }

    /** Best similarity of the query against the whole text or any word window of the same length. */
    fun score(query: String, text: String): Double {
        val q = query.lowercase().trim()
        val t = text.lowercase()
        if (q.isEmpty()) return 0.0
        if (t.contains(q)) return 1.0
        val words = t.split(Regex("\\W+")).filter { it.isNotEmpty() }
        val qWords = q.split(Regex("\\W+")).filter { it.isNotEmpty() }.size.coerceAtLeast(1)
        val windows = if (words.size <= qWords) listOf(t) else words.windowed(qWords).map { it.joinToString(" ") }
        return (windows + t).maxOf { similarity(q, it) }
    }

    fun matches(query: String, text: String, threshold: Double = 0.3) = score(query, text) >= threshold
}

object Validation {
    private val usernameRe = Regex("^[a-zA-Z0-9_.]{3,24}$")
    fun isValidUsername(u: String) = usernameRe.matches(u)
    fun usernameError(u: String): String? = when {
        u.length < 3 -> "At least 3 characters"
        u.length > 24 -> "At most 24 characters"
        !usernameRe.matches(u) -> "Letters, numbers, _ and . only"
        else -> null
    }
    fun isAdult(dob: LocalDate, today: LocalDate = LocalDate.now()) = !dob.isAfter(today.minusYears(18))

    /** E.164-ish: digits only after +, 10–15 digits. Indian numbers without +91 get it prefixed. */
    fun normalizePhone(raw: String, defaultCountry: String = "+91"): String? {
        val digits = raw.filter { it.isDigit() || it == '+' }
        val withCc = when {
            digits.startsWith("+") -> digits
            digits.length == 10 -> defaultCountry + digits
            digits.startsWith("0") && digits.length == 11 -> defaultCountry + digits.drop(1)
            else -> "+$digits"
        }
        return if (Regex("^\\+[1-9]\\d{9,14}$").matches(withCc)) withCc else null
    }

    data class EventDraftErrors(val title: String? = null, val venue: String? = null, val time: String? = null, val capacity: String? = null, val price: String? = null) {
        val isValid get() = listOf(title, venue, time, capacity, price).all { it == null }
    }

    fun validateEvent(title: String, venue: String, hasLocation: Boolean, start: Instant?, end: Instant?, capacity: Int?, price: Double?,
                      now: Instant = Instant.now(), onlineUrl: String? = null): EventDraftErrors = EventDraftErrors(
        title = when { title.isBlank() -> "Add a title"; title.trim().length < 3 -> "Title is too short"; title.length > 120 -> "Keep it under 120 characters"; else -> null },
        venue = when {
            onlineUrl != null -> if (OnlineEvents.isValidUrl(onlineUrl)) null else "Add the https:// link people use to join"
            venue.isBlank() -> "Add a venue"; !hasLocation -> "Pick the venue on the map"; else -> null
        },
        time = when { start == null -> "Choose a start time"; start.isBefore(now) -> "Start time is in the past"; end != null && !end.isAfter(start) -> "End must be after start"; else -> null },
        capacity = if (capacity != null && capacity <= 0) "Capacity must be at least 1" else null,
        price = if (price != null && price < 0) "Price can't be negative" else null,
    )

    fun validateActivity(title: String, place: String, hasLocation: Boolean, start: Instant?, max: Int?, required: Int?, now: Instant = Instant.now()): Map<String, String> = buildMap {
        if (title.trim().length < 3) put("title", "Add a short title")
        if (place.isBlank() || !hasLocation) put("place", "Choose a public meeting place")
        if (start == null) put("time", "Choose a time") else if (start.isBefore(now)) put("time", "Time is in the past")
        if (max == null || max < 2) put("max", "At least 2 people (including you)") else if (max > 500) put("max", "Up to 500 people")
        if (required == null || required < 1) put("required", "At least 1") else if (max != null && required > max) put("required", "Can't exceed the limit")
    }
}

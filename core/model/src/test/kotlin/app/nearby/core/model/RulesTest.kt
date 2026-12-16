package app.nearby.core.model

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class RulesTest {
    private val now = Instant.parse("2026-12-08T06:00:00Z")
    private val chennai = GeoPoint(13.0827, 80.2707)

    private fun event(capacity: Int? = null, going: Int = 0, source: String = "nearby", start: Instant = now.plusSeconds(86400),
                      organizer: String = "org", status: String = "published", price: Double = 0.0, category: String = "running",
                      at: GeoPoint = GeoPoint(13.0003, 80.2667)) =
        EventSummary(id = "e", title = "Sunrise 5K", category = category, venueName = "Beach", latitude = at.latitude, longitude = at.longitude,
            startTime = start, capacity = capacity, goingCount = going, source = source, organizerId = organizer, status = status, price = price,
            externalUrl = if (source != "nearby") "https://example.com" else null)

    private fun activity(max: Int = 4, joined: Int = 1, approval: Boolean = false, my: ParticipantStatus? = null, start: Instant = now.plusSeconds(3600)) =
        ActivitySummary(id = "a", title = "Need 2 badminton partners", category = "badminton", meetingPlace = "Indoor stadium",
            latitude = 13.01, longitude = 80.25, startTime = start, maxParticipants = max, participantCount = joined,
            requiresApproval = approval, creatorId = "creator", myStatus = my)

    // ---- events / RSVP
    @Test fun goingWhenSeatsLeft() = assertEquals(RsvpStatus.GOING, EventRules.goingOutcome(10, 9, null))
    @Test fun waitlistedWhenFull() = assertEquals(RsvpStatus.WAITLISTED, EventRules.goingOutcome(10, 10, RsvpStatus.INTERESTED))
    @Test fun alreadyGoingStaysGoingEvenIfFull() = assertEquals(RsvpStatus.GOING, EventRules.goingOutcome(10, 10, RsvpStatus.GOING))
    @Test fun unlimitedCapacityNeverWaitlists() = assertEquals(RsvpStatus.GOING, EventRules.goingOutcome(null, 10_000, null))
    @Test fun counterDeltaFromInterestedToGoing() = assertEquals(1 to -1, EventRules.counterDelta(RsvpStatus.INTERESTED, RsvpStatus.GOING))
    @Test fun counterDeltaDuplicateIsZero() = assertEquals(0 to 0, EventRules.counterDelta(RsvpStatus.GOING, RsvpStatus.GOING))
    @Test fun counterDeltaCancel() = assertEquals(-1 to 0, EventRules.counterDelta(RsvpStatus.GOING, RsvpStatus.CANCELLED))
    @Test fun externalEventsCannotRsvp() = assertEquals(JoinBlock.External, EventRules.rsvpBlock(event(source = "ticketmaster"), "u", now))
    @Test fun expiredEventsCannotRsvp() = assertEquals(JoinBlock.Ended, EventRules.rsvpBlock(event(start = now.minusSeconds(5 * 3600)), "u", now))
    @Test fun organizerCannotRsvpOwnEvent() = assertEquals(JoinBlock.IsOrganizer, EventRules.rsvpBlock(event(), "org", now))
    @Test fun cancelledEventsCannotRsvp() = assertEquals(JoinBlock.Cancelled, EventRules.rsvpBlock(event(status = "cancelled"), "u", now))
    @Test fun openEventAllowsRsvp() = assertNull(EventRules.rsvpBlock(event(), "u", now))
    @Test fun spotsLeft() { assertEquals(3, event(capacity = 5, going = 2).spotsLeft); assertTrue(event(capacity = 2, going = 2).isFull) }

    // ---- activities
    @Test fun activityFullDisablesJoin() = assertEquals(JoinBlock.Full, ActivityRules.joinBlock(activity(max = 3, joined = 3), "u", now))
    @Test fun activityRemainingSlots() = assertEquals(2, activity(max = 4, joined = 2).remainingSlots)
    @Test fun activityDuplicateJoinBlocked() = assertEquals(JoinBlock.AlreadyJoined, ActivityRules.joinBlock(activity(my = ParticipantStatus.PENDING), "u", now))
    @Test fun removedParticipantCannotRejoin() = assertEquals(JoinBlock.Removed, ActivityRules.joinBlock(activity(my = ParticipantStatus.REMOVED), "u", now))
    @Test fun creatorCannotJoin() = assertEquals(JoinBlock.IsOrganizer, ActivityRules.joinBlock(activity(), "creator", now))
    @Test fun startedActivityCannotJoin() = assertEquals(JoinBlock.Ended, ActivityRules.joinBlock(activity(start = now.minusSeconds(3600)), "u", now))
    @Test fun approvalCreatesPending() = assertEquals(ParticipantStatus.PENDING, ActivityRules.joinOutcome(true))
    @Test fun noApprovalJoinsImmediately() = assertEquals(ParticipantStatus.APPROVED, ActivityRules.joinOutcome(false))
    @Test fun stillNeeded() = assertEquals(1, ActivityRules.stillNeeded(required = 2, joined = 2))

    // ---- communities
    @Test fun privateCommunityRequiresApproval() = assertEquals(MembershipStatus.PENDING, CommunityRules.joinOutcome(Visibility.PRIVATE, false, null))
    @Test fun invitationSkipsApproval() = assertEquals(MembershipStatus.ACTIVE, CommunityRules.joinOutcome(Visibility.PRIVATE, true, MembershipStatus.INVITED))
    @Test fun publicCommunityJoinsImmediately() = assertEquals(MembershipStatus.ACTIVE, CommunityRules.joinOutcome(Visibility.PUBLIC, false, null))
    @Test fun ownerCanPromoteAdmin() = assertTrue(CommunityRules.canChangeRole(MemberRole.OWNER, MemberRole.MEMBER, MemberRole.ADMIN))
    @Test fun adminCannotPromoteAdmin() = assertFalse(CommunityRules.canChangeRole(MemberRole.ADMIN, MemberRole.MEMBER, MemberRole.ADMIN))
    @Test fun nobodyChangesOwner() = assertFalse(CommunityRules.canChangeRole(MemberRole.OWNER, MemberRole.OWNER, MemberRole.MEMBER))
    @Test fun moderatorCannotPromote() = assertFalse(CommunityRules.canChangeRole(MemberRole.MODERATOR, MemberRole.MEMBER, MemberRole.MODERATOR))
    @Test fun onlyActiveMembersPost() { assertTrue(CommunityRules.canPost(MembershipStatus.ACTIVE)); assertFalse(CommunityRules.canPost(MembershipStatus.PENDING)) }

    // ---- geo & privacy
    @Test fun haversine() = assertEquals(9.1, Geo.distanceMeters(chennai, GeoPoint(13.0003, 80.2667)) / 1000, 0.2)
    @Test fun roundedDistanceNeverBelowHalfKm() = assertEquals(0.5, Geo.roundedKm(40.0), 0.0)
    @Test fun roundedDistanceHalfSteps() = assertEquals(2.5, Geo.roundedKm(2_340.0), 0.0)
    @Test fun coarsenDropsPrecision() = assertEquals(GeoPoint(13.08, 80.27), Geo.coarsen(GeoPoint(13.08271, 80.27071)))
    @Test fun formatKm() { assertEquals("< 1 km", Geo.formatKm(0.5)); assertEquals("2.5 km", Geo.formatKm(2.5)); assertEquals("12 km", Geo.formatKm(12.0)) }

    // ---- filters & search
    @Test fun radiusFilter() {
        val q = DiscoveryQuery(center = chennai, radiusKm = 5)
        assertFalse(q.matches(event(), now))
        assertTrue(q.copy(radiusKm = 10).matches(event(), now))
    }
    @Test fun parentCategoryMatchesChildren() = assertTrue(DiscoveryQuery(chennai, 10, categories = setOf("sports")).matches(event(category = "cricket"), now))
    @Test fun freeFilter() {
        val q = DiscoveryQuery(chennai, 25, price = PriceFilter.FREE)
        assertTrue(q.matches(event(price = 0.0), now)); assertFalse(q.matches(event(price = 499.0), now))
    }
    @Test fun todayWindowExcludesTomorrow() {
        val zone = ZoneId.of("Asia/Kolkata")
        val (from, to) = TimeWindows.range(TimeWindow.TODAY, now, zone)
        assertEquals(now, from)
        assertEquals(ZonedDateTime.of(2026, 12, 9, 0, 0, 0, 0, zone).toInstant(), to)
    }
    @Test fun weekendWindowStartsSaturday() {
        val zone = ZoneId.of("Asia/Kolkata")  // 2026-12-08 is a Tuesday
        val (from, to) = TimeWindows.range(TimeWindow.WEEKEND, now, zone)
        assertEquals(ZonedDateTime.of(2026, 12, 12, 0, 0, 0, 0, zone).toInstant(), from)
        assertEquals(ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, zone).toInstant(), to)
    }
    @Test fun needsPeopleHidesFull() = assertFalse(DiscoveryQuery(GeoPoint(13.01, 80.25), 5, needsPeople = true).matches(activity(max = 2, joined = 2), now))
    @Test fun fuzzyToleratesTypos() { assertTrue(FuzzySearch.matches("badmintn", "Need 2 badminton partners")); assertTrue(FuzzySearch.matches("sunrse", "Sunrise 5K")) }
    @Test fun fuzzyRejectsUnrelated() = assertFalse(FuzzySearch.matches("photography", "Sunday cricket"))

    // ---- validation
    @Test fun adultCheck() { assertTrue(Validation.isAdult(LocalDate.of(2008, 12, 8), LocalDate.of(2026, 12, 8))); assertFalse(Validation.isAdult(LocalDate.of(2008, 12, 9), LocalDate.of(2026, 12, 8))) }
    @Test fun usernameRules() { assertNull(Validation.usernameError("asha_r")); assertNotNull(Validation.usernameError("a!")); assertNotNull(Validation.usernameError("ab")) }
    @Test fun phoneNormalization() { assertEquals("+919876543210", Validation.normalizePhone("98765 43210")); assertNull(Validation.normalizePhone("123")) }
    @Test fun eventValidation() {
        assertFalse(Validation.validateEvent("", "", false, null, null, 0, -1.0, now).isValid)
        assertTrue(Validation.validateEvent("Sunrise 5K", "Beach", true, now.plusSeconds(3600), now.plusSeconds(7200), 50, 0.0, now).isValid)
        assertEquals("End must be after start", Validation.validateEvent("Sunrise", "Beach", true, now.plusSeconds(7200), now.plusSeconds(3600), null, null, now).time)
    }
    @Test fun activityValidation() {
        assertTrue(Validation.validateActivity("Cricket", "Ground", true, now.plusSeconds(60), 11, 10, now).isEmpty())
        assertEquals("Can't exceed the limit", Validation.validateActivity("Cricket", "Ground", true, now.plusSeconds(60), 4, 6, now)["required"])
    }
    @Test fun planLimits() { assertEquals(3, PlanLimits.of(Plan.FREE).eventsPerMonth); assertTrue(PlanLimits.of(Plan.PREMIUM).eventsPerMonth > 3) }
    @Test fun parsesPostgresTimestamps() {
        assertEquals(Instant.parse("2026-12-08T05:17:22.319Z"), parseInstant("2026-12-08T05:17:22.319+00:00"))
        assertEquals(Instant.parse("2026-12-08T05:17:22Z"), parseInstant("2026-12-08 05:17:22+00"))
    }
    @Test fun decodesRpcRow() {
        val row = """{"id":"1","title":"Jam","category":"music","venue_name":"Hall","latitude":13,"longitude":80,"start_time":"2026-12-09T10:00:00+00:00",
            "price":0,"currency":"INR","going_count":3,"source":"nearby","distance_km":2.5,"my_rsvp":"going","unknown_col":1}"""
        val e = NearbyJson.decodeFromString(EventSummary.serializer(), row)
        assertEquals(RsvpStatus.GOING, e.myRsvp); assertEquals(2.5, e.distanceKm!!, 0.0); assertFalse(e.isSample)
    }

    // ---------------------------------------------------------------- paperless check-in
    @Test fun passCodesAreReadableAndParse() {
        repeat(50) { val c = CheckIn.newCode(); assertTrue(c, CheckIn.isWellFormed(c)); assertFalse(c.any { it in "01OIL" }) }
        assertEquals("ABCD-2345", CheckIn.format("ABCD2345"))
        assertEquals(PassInput.Valid(null, "ABCD2345"), CheckIn.parse(" abcd-2345 ", "e1"))
        assertEquals(PassInput.Valid("e1", "ABCD2345"), CheckIn.parse(CheckIn.payload("e1", "ABCD2345"), "e1"))
        assertEquals(PassInput.WrongEvent, CheckIn.parse(CheckIn.payload("e2", "ABCD2345"), "e1"))
        assertEquals(PassInput.Invalid, CheckIn.parse("ABCD0000", "e1"))
        assertEquals(PassInput.Invalid, CheckIn.parse("https://example.com", "e1"))
    }

    @Test fun doorListPutsArrivalsLast() {
        val a = Guest(UserSummary("a", "Zara"), checkedInAt = now)
        val b = Guest(UserSummary("b", "Bala"))
        val c = Guest(UserSummary("c", "Anu"), status = RsvpStatus.INTERESTED)
        assertEquals(listOf("b", "a"), CheckIn.order(listOf(a, b, c)).map { it.user.id })
        assertEquals("1 of 2 checked in", CheckIn.progress(listOf(a, b, c)))
    }

    // ---------------------------------------------------------------- for you
    @Test fun forYouRanksByInterestsHistoryAndFriends() {
        val run = event(category = "running").copy(id = "run")
        val tech = event(category = "technology").copy(id = "tech")
        val friends = event(category = "photography").copy(id = "photo", friendsGoing = 2)
        val joined = event(category = "running").copy(id = "joined", myRsvp = RsvpStatus.GOING)
        val past = event(category = "photography", start = now.minusSeconds(3600)).copy(id = "past")
        val picks = ForYou.rank(listOf(run, tech, friends, joined, past), interests = listOf("running"), history = listOf(joined), now = now)
        assertEquals(listOf("run", "photo"), picks.map { it.event.id })
        assertEquals("You've been to running events", picks[0].reason)
        assertEquals("2 people you follow are going", picks[1].reason)
    }

    @Test fun forYouSkipsFullAndEndedEvents() {
        val full = event(capacity = 5, going = 5, category = "running")
        assertTrue(ForYou.rank(listOf(full), listOf("running"), emptyList(), now).isEmpty())
    }
}

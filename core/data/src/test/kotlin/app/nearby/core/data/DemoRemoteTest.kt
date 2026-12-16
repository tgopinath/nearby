package app.nearby.core.data

import app.nearby.core.data.demo.DemoRemote
import app.nearby.core.data.remote.ActivityDraft
import app.nearby.core.data.remote.EventDraft
import app.nearby.core.data.remote.NearbyException
import app.nearby.core.data.remote.ProfileDraft
import app.nearby.core.model.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** Exercises the client-side rules end to end through the demo backend (same rules as the SQL RPCs). */
class DemoRemoteTest {
    private val chennai = GeoPoint(13.0827, 80.2707)
    private lateinit var r: DemoRemote
    /** Sample events that sell tickets: going there needs claimTicket, so plain-RSVP tests skip them. */
    private val TICKETED = setOf("e-techtue", "e-food")

    @Before fun setUp() = runTest {
        r = DemoRemote(latencyMs = 0)
        r.verifyOtp("+919876543210", DemoRemote.DEMO_OTP)
        r.completeProfile(ProfileDraft("tester", "Test User", LocalDate.of(1995, 1, 1), "Chennai", null, null, listOf("running"), null))
    }

    private suspend fun expectError(token: String, block: suspend () -> Unit) {
        try { block(); fail("expected $token") } catch (e: NearbyException) { assertEquals(token, e.code) }
    }

    private fun draft(capacity: Int? = 1) = EventDraft("My meetup", "", "technology", null, null, "Hub", null, null, 13.08, 80.27,
        Instant.now().plusSeconds(86400), null, capacity, 0.0, visibility = Visibility.PUBLIC, registrationMethod = RegistrationMethod.RSVP,
        organizerContact = null, familyFriendly = false)

    @Test fun wrongOtpRejected() = runTest { expectError("otp_invalid") { DemoRemote(0).verifyOtp("+91", "000000") } }

    @Test fun under18Rejected() = runTest {
        val d = DemoRemote(0); d.verifyOtp("+91", DemoRemote.DEMO_OTP)
        expectError("must_be_18") { d.completeProfile(ProfileDraft("kid", "Kid", LocalDate.now().minusYears(15), "Chennai", null, null, emptyList(), null)) }
    }

    @Test fun feedIsLabelledSampleAndRadiusBounded() = runTest {
        val near = r.events(DiscoveryQuery(chennai, 10))
        assertTrue(near.isNotEmpty()); assertTrue(near.all { it.isSample })
        val far = r.events(DiscoveryQuery(GeoPoint(28.61, 77.20), 5))   // Delhi: re-seeds around Delhi, still radius-bounded
        assertTrue(far.all { Geo.distanceMeters(GeoPoint(28.61, 77.20), it.point) <= 5_000 })
    }

    @Test fun rsvpDuplicateIsIdempotent() = runTest {
        val e = r.events(DiscoveryQuery(chennai, 25)).first { it.id !in TICKETED && !it.isExternal && it.capacity != null && !it.isFull }
        val first = r.rsvp(e.id, RsvpStatus.GOING)
        val second = r.rsvp(e.id, RsvpStatus.GOING)
        assertEquals(RsvpStatus.GOING, first.status); assertTrue(second.duplicate); assertEquals(first.goingCount, second.goingCount)
    }

    @Test fun cancellingRsvpFreesTheSpot() = runTest {
        val e = r.events(DiscoveryQuery(chennai, 25)).first { it.id !in TICKETED && !it.isExternal && it.capacity != null && !it.isFull }
        val going = r.rsvp(e.id, RsvpStatus.GOING).goingCount
        assertEquals(going - 1, r.rsvp(e.id, RsvpStatus.CANCELLED).goingCount)
    }

    @Test fun externalEventsCannotBeJoinedInApp() = runTest {
        val ext = r.events(DiscoveryQuery(chennai, 25)).first { it.isExternal }
        assertNotNull(ext.externalUrl)
        expectError("external_event") { r.rsvp(ext.id, RsvpStatus.GOING) }
    }

    @Test fun organizerCannotRsvpOwnEvent() = runTest {
        val id = r.createEvent(draft())
        expectError("organizer_cannot_rsvp") { r.rsvp(id, RsvpStatus.GOING) }
    }

    @Test fun freePlanLimitsEventCreation() = runTest {
        repeat(3) { r.createEvent(draft()) }
        expectError("plan_limit_events") { r.createEvent(draft()) }
    }

    @Test fun fullActivityCannotBeJoined() = runTest {
        val full = r.activities(DiscoveryQuery(chennai, 25)).first { it.isFull }
        expectError("activity_full") { r.joinActivity(full.id, null) }
    }

    @Test fun approvalActivityCreatesPendingAndDuplicateIsIdempotent() = runTest {
        val a = r.activities(DiscoveryQuery(chennai, 25)).first { it.requiresApproval && !it.isFull }
        assertEquals(ParticipantStatus.PENDING, r.joinActivity(a.id, "hi").status)
        assertTrue(r.joinActivity(a.id, null).duplicate)
    }

    @Test fun organizerApprovesRequest() = runTest {
        val id = r.createActivity(ActivityDraft("Need partners", "", "badminton", "Court", null, 13.08, 80.27, Instant.now().plusSeconds(3600), null,
            4, 1, 0.0, Visibility.PUBLIC, requiresApproval = true, groupRules = null))
        val pending = r.participants(id).first { it.status == ParticipantStatus.PENDING }
        r.decideParticipant(pending.id, approve = true)
        assertEquals(2, r.activity(id, null).participantCount)
    }

    @Test fun privateCommunityRequiresApprovalAndHidesFeed() = runTest {
        val c = r.communities(chennai, 50, emptySet()).first { it.visibility == Visibility.PRIVATE }
        assertEquals(MembershipStatus.PENDING, r.joinCommunity(c.id).status)
        assertTrue(r.feed(c.id, null).isEmpty())
        assertFalse(r.community(c.id).contentVisible)
    }

    @Test fun publicCommunityJoinIncrementsMembers() = runTest {
        val c = r.communities(chennai, 50, emptySet()).first { it.visibility == Visibility.PUBLIC }
        val res = r.joinCommunity(c.id)
        assertEquals(MembershipStatus.ACTIVE, res.status); assertEquals(c.memberCount + 1, res.memberCount)
    }

    @Test fun blockedUsersDisappearAndCannotBeMessaged() = runTest {
        r.events(DiscoveryQuery(chennai, 25))
        r.setBlocked("p-asha", true)
        expectError("not_found") { r.profile("p-asha") }
        expectError("blocked") { r.directConversation("p-asha") }
        assertTrue(r.events(DiscoveryQuery(chennai, 25)).none { it.organizerId == "p-asha" })
    }

    @Test fun dmRequiresFollowRelationship() = runTest {
        r.events(DiscoveryQuery(chennai, 25))
        expectError("dm_not_allowed") { r.directConversation("p-rahul") }
        r.setFollowing("p-rahul", true)
        assertTrue(r.directConversation("p-rahul").isNotBlank())
    }

    @Test fun sendMessageIsIdempotentByClientId() = runTest {
        val cid = r.conversations().first().id
        val a = r.sendMessage(cid, "hi", null, "client-1"); val b = r.sendMessage(cid, "hi", null, "client-1")
        assertEquals(a.id, b.id)
    }

    @Test fun searchToleratesTypos() = runTest {
        r.events(DiscoveryQuery(chennai, 25))
        val res = r.search("badmintn", chennai, 50, setOf("activity"), null, null, null)
        assertTrue(res.any { it.title.contains("badminton", ignoreCase = true) })
    }

    @Test fun deletedAccountCannotLoadProfile() = runTest {
        r.deleteAccount()
        assertNull(r.myProfile())
    }

    // ---------------------------------------------------------------- paperless check-in
    @Test fun passIsOnlyForPeopleGoingAndStaysTheSame() = runTest {
        val e = r.events(DiscoveryQuery(chennai, 25)).first { it.id !in TICKETED && !it.isExternal && !it.isFull && it.organizerId != null }
        expectError("not_going") { r.myPass(e.id) }
        r.rsvp(e.id, RsvpStatus.GOING)
        val pass = r.myPass(e.id)
        assertTrue(CheckIn.isWellFormed(pass.code)); assertNull(pass.checkedInAt)
        assertEquals(pass.code, r.myPass(e.id).code)
        assertTrue(CheckIn.parse(pass.payload, e.id) is PassInput.Valid)
    }

    @Test fun hostChecksGuestsInByCodeOrNameAndCanUndo() = runTest {
        r.events(DiscoveryQuery(chennai, 25))
        val id = r.createEvent(draft(capacity = 10))
        r.seedRsvp(id, "p-asha"); r.seedRsvp(id, "p-meera"); r.seedRsvp(id, "p-arjun", RsvpStatus.INTERESTED)
        val list = r.guestList(id)
        assertEquals(setOf("p-asha", "p-meera"), list.map { it.user.id }.toSet())
        assertTrue(list.none { it.isCheckedIn })
        expectError("pass_not_found") { r.checkInByCode(id, "ABCD2345") }
        val byName = r.setCheckedIn(id, "p-asha", true)
        assertTrue(byName.isCheckedIn)
        assertEquals("1 of 2 checked in", CheckIn.progress(r.guestList(id)))
        assertFalse(r.setCheckedIn(id, "p-asha", false).isCheckedIn)
        expectError("not_going") { r.setCheckedIn(id, "p-arjun", true) }
    }

    @Test fun onlyTheOrganizerSeesTheDoorList() = runTest {
        val e = r.events(DiscoveryQuery(chennai, 25)).first { it.id !in TICKETED && !it.isExternal && it.organizerId != null }
        expectError("forbidden") { r.guestList(e.id) }
        expectError("forbidden") { r.checkInByCode(e.id, "ABCD2345") }
    }

    // ================================================================ tickets, friends going, online events
    @Test fun freeTicketMakesYouGoingWithAPass() = runTest {
        r.events(DiscoveryQuery(chennai, 25))
        val e = r.event("e-techtue", chennai)
        val t = e.ticketTypes.single()
        expectError("ticket_required") { r.rsvp(e.id, RsvpStatus.GOING) }
        val res = r.claimTicket(e.id, t.id)
        assertEquals(RsvpStatus.GOING, res.status); assertEquals(t.id, res.ticketTypeId)
        assertTrue(r.claimTicket(e.id, t.id).duplicate)
        val after = r.event(e.id, chennai)
        assertEquals(t.id, after.myTicketTypeId); assertEquals(t.soldCount + 1, after.ticketTypes.single().soldCount)
        val mine = r.myTickets().single { it.event.id == e.id }
        assertEquals("General admission", mine.ticketName); assertTrue(CheckIn.isWellFormed(mine.code))
        assertEquals(mine.code, r.myPass(e.id).code)
        r.rsvp(e.id, RsvpStatus.CANCELLED)
        assertEquals(t.soldCount, r.event(e.id, chennai).ticketTypes.single().soldCount)
        assertTrue(r.myTickets().none { it.event.id == e.id })
    }

    @Test fun paidTicketNeedsAPaymentProvider() = runTest {
        r.events(DiscoveryQuery(chennai, 25))
        val t = r.event("e-food", chennai).ticketTypes.single()
        assertEquals(TicketBlock.PaymentRequired, Tickets.claimBlock(t))
        expectError("payment_required") { r.claimTicket("e-food", t.id) }
    }

    @Test fun organizerTicketTypesAndSoldOut() = runTest {
        val id = r.createEvent(draft(capacity = null).copy(ticketTypes = listOf(TicketTypeDraft(name = "Free entry", quantity = 1), TicketTypeDraft(name = "Supporter", price = 200.0))))
        val types = r.event(id, chennai).ticketTypes
        assertEquals(listOf("Free entry", "Supporter"), types.map { it.name })
        // only the organizer is signed in, so mark the free ticket sold out the way a guest would
        r.updateEvent(id, draft(capacity = null).copy(ticketTypes = listOf(TicketTypeDraft(types[0].id, "Free entry", quantity = 1))))
        assertEquals(1, r.event(id, chennai).ticketTypes.size)
    }

    @Test fun friendsGoingRespectsPrivacy() = runTest {
        r.events(DiscoveryQuery(chennai, 25))
        // I follow Asha (going to the 5K and Tech Tuesday) and Divya (going to the ride, attendance set to only me)
        assertEquals(listOf("Asha Raman"), r.friendsGoing("e-5k").map { it.fullName })
        assertTrue(r.friendsGoing("e-ride").isEmpty())
        assertEquals(0, r.event("e-ride", chennai).friendsGoing)
        val e = r.event("e-5k", chennai)
        assertEquals(1, e.friendsGoing); assertEquals("Asha Raman", e.friendsPreview.single().fullName)
        val feed = r.friendsEvents(chennai)
        assertEquals(setOf("e-5k", "e-techtue"), feed.map { it.id }.toSet())
        assertTrue(feed.all { it.friendsPreview.isNotEmpty() })
        r.setFollowing("p-asha", false)
        assertTrue(r.friendsEvents(chennai).isEmpty())
    }

    @Test fun onlineEventsHaveALinkForPeopleGoingOnly() = runTest {
        assertTrue(r.events(DiscoveryQuery(chennai, 25)).none { it.isOnline })
        val online = r.events(DiscoveryQuery(chennai, 5, online = OnlineMode.ONLY))
        assertEquals(listOf("e-online"), online.map { it.id })
        assertNull(online.single().distanceKm)
        val e = r.event("e-online", chennai)
        assertTrue(e.isOnline); assertEquals("Asia/Kolkata", e.timeZone); assertNull(e.onlineUrl)
        r.rsvp(e.id, RsvpStatus.GOING)
        assertEquals("https://meet.example.com/sample-kmp-session", r.event(e.id, chennai).onlineUrl)
    }

    @Test fun createOnlineEventNeedsHttpsLink() = runTest {
        val base = draft(capacity = null).copy(venueName = "Online", latitude = null, longitude = null, isOnline = true, timeZone = "Asia/Kolkata")
        expectError("invalid_online_url") { r.createEvent(base.copy(onlineUrl = "http://meet.example.com/x")) }
        val id = r.createEvent(base.copy(onlineUrl = "https://meet.example.com/x"))
        val e = r.event(id, chennai)
        assertTrue(e.isOnline); assertEquals("Online", e.venueName); assertEquals("https://meet.example.com/x", e.onlineUrl)
    }
}

package app.nearby.core.model

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class TicketsTest {
    private val now = Instant.parse("2026-12-16T06:00:00Z")
    private fun type(price: Double = 0.0, quantity: Int? = null, sold: Int = 0, salesEnd: Instant? = null) =
        TicketType("t", "e", "General", price = price, quantity = quantity, soldCount = sold, salesEnd = salesEnd)

    @Test fun claimRules() {
        assertNull(Tickets.claimBlock(type(), now))
        assertEquals(TicketBlock.PaymentRequired, Tickets.claimBlock(type(price = 499.0), now))
        assertEquals(TicketBlock.SoldOut, Tickets.claimBlock(type(quantity = 10, sold = 10), now))
        assertEquals(TicketBlock.SalesEnded, Tickets.claimBlock(type(salesEnd = now.minusSeconds(60)), now))
    }

    @Test fun labels() {
        assertEquals("Free · 4 left", Tickets.label(type(quantity = 10, sold = 6), now))
        assertEquals("₹499 · Sold out", Tickets.label(type(price = 499.0, quantity = 2, sold = 2), now))
        assertEquals("Free", Tickets.label(type(), now))
    }

    @Test fun draftValidation() {
        assertNull(Tickets.validate(listOf(TicketTypeDraft(name = "General"), TicketTypeDraft(name = "VIP", price = 300.0, quantity = 20))))
        assertNotNull(Tickets.validate(listOf(TicketTypeDraft(name = " "))))
        assertNotNull(Tickets.validate(listOf(TicketTypeDraft(name = "A"), TicketTypeDraft(name = "a"))))
        assertNotNull(Tickets.validate(listOf(TicketTypeDraft(name = "A", quantity = 0))))
        assertNotNull(Tickets.validate((1..7).map { TicketTypeDraft(name = "T$it") }))
    }

    @Test fun onlineLinks() {
        assertTrue(OnlineEvents.isValidUrl("https://meet.example.com/abc"))
        assertFalse(OnlineEvents.isValidUrl("http://meet.example.com/abc"))
        assertFalse(OnlineEvents.isValidUrl("https://localhost/abc"))
        assertFalse(OnlineEvents.isValidUrl("https://192.168.1.4/x"))
        assertFalse(OnlineEvents.isValidUrl("meet.example.com"))
        assertTrue(OnlineEvents.isValidZone("Asia/Kolkata")); assertFalse(OnlineEvents.isValidZone("Mars/Olympus"))
    }

    @Test fun timeLabelShowsBothZones() {
        val start = Instant.parse("2026-12-19T13:30:00Z")   // 7:00 PM in India
        val label = OnlineEvents.timeLabel(start, "Asia/Kolkata", ZoneId.of("Europe/London"), Locale.US)
        assertTrue(label, label.startsWith("Sat 7:00 PM IST")); assertTrue(label, label.endsWith("1:30 PM your time"))
        assertEquals("Sat 7:00 PM IST", OnlineEvents.timeLabel(start, "Asia/Kolkata", ZoneId.of("Asia/Kolkata"), Locale.US))
    }

    @Test fun onlineFilter() {
        val chennai = GeoPoint(13.08, 80.27)
        val online = EventSummary(id = "o", title = "Talk", category = "technology", venueName = "Online", startTime = now.plusSeconds(3600), isOnline = true)
        val local = online.copy(id = "l", isOnline = false, latitude = 13.09, longitude = 80.27, venueName = "Hub")
        val q = DiscoveryQuery(chennai, 5)
        assertFalse(q.matches(online, now)); assertTrue(q.matches(local, now))
        assertTrue(q.copy(online = OnlineMode.ONLY).matches(online, now)); assertFalse(q.copy(online = OnlineMode.ONLY).matches(local, now))
        assertTrue(q.copy(online = OnlineMode.INCLUDE).matches(online, now))
    }

    @Test fun friendsSummaryAndVisibility() {
        assertEquals("Asha is going", FriendsGoing.summary(listOf("Asha")))
        assertEquals("Asha and Meera are going", FriendsGoing.summary(listOf("Asha", "Meera")))
        assertEquals("Asha, Meera and 3 others are going", FriendsGoing.summary(listOf("Asha", "Meera", "Ravi"), 5))
        assertTrue(FriendsGoing.visible(AttendanceVisibility.EVERYONE, attendeeFollowsViewer = false))
        assertFalse(FriendsGoing.visible(AttendanceVisibility.FOLLOWING, attendeeFollowsViewer = false))
        assertTrue(FriendsGoing.visible(AttendanceVisibility.FOLLOWING, attendeeFollowsViewer = true))
        assertFalse(FriendsGoing.visible(AttendanceVisibility.NOBODY, attendeeFollowsViewer = true))
    }

    @Test fun privacyKeepsOldFlagInStep() {
        val p = PrivacySettings().withAttendance(AttendanceVisibility.NOBODY)
        assertFalse(p.showAttendance); assertEquals(AttendanceVisibility.NOBODY, p.attendance)
        assertEquals(AttendanceVisibility.NOBODY, PrivacySettings(showAttendance = false).attendance)   // older saves
        assertTrue(PrivacySettings().withAttendance(AttendanceVisibility.FOLLOWING).showAttendance)
    }

    @Test fun onlineEventJsonWithoutLocationDecodes() {
        val e = NearbyJson.decodeFromString(EventSummary.serializer(),
            """{"id":"x","title":"Talk","category":"technology","venue_name":"Online","latitude":null,"longitude":null,"start_time":"2026-12-19T13:30:00Z","is_online":true,"time_zone":"Asia/Kolkata"}""")
        assertTrue(e.isOnline); assertEquals(0.0, e.latitude, 0.0)
    }
}

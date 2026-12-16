package app.nearby.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.model.*
import app.nearby.feature.onboarding.WelcomeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Compose UI tests for the critical, reusable pieces of the main screens (run on the JVM via Robolectric). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ComponentUiTest {
    @get:Rule val rule = createComposeRule()

    private val event = EventSummary(id = "e", title = "Sunrise 5K", category = "running", venueName = "Beach", latitude = 13.0, longitude = 80.2,
        startTime = Instant.now().plusSeconds(86400), capacity = 10, goingCount = 3, organizerName = "Asha", isSample = true)
    private val activity = ActivitySummary(id = "a", title = "Need 2 partners", category = "badminton", meetingPlace = "Court", latitude = 13.0, longitude = 80.2,
        startTime = Instant.now().plusSeconds(3600), maxParticipants = 4, participantCount = 4, creatorId = "c", creatorName = "Arjun")

    @Test fun welcomeButtonsNavigate() {
        var started = false; var login = false
        rule.setContent { NearbyTheme { WelcomeScreen({ started = true }, { login = true }) } }
        rule.onNodeWithText("Get started").performClick()
        rule.onNodeWithText("I already have an account").performClick()
        assertTrue(started && login)
        rule.onNodeWithText("Your city. Your people.\nYour moments.").assertExists()
    }

    @Test fun eventCardShowsSampleLabelAndJoins() {
        var joined = 0; var saved = 0
        rule.setContent { NearbyTheme { EventCard(event, {}, { saved++ }, { joined++ }) } }
        rule.onNodeWithText("Sample").assertExists()
        rule.onNodeWithText("Free").assertExists()
        rule.onNodeWithText("Join").performClick()
        rule.onNodeWithContentDescription("Save").performClick()
        assertEquals(1, joined); assertEquals(1, saved)
    }

    @Test fun externalEventCardOffersTickets() {
        rule.setContent { NearbyTheme { EventCard(event.copy(source = "ticketmaster", externalUrl = "https://x", isSample = false), {}, {}, {}) } }
        rule.onNodeWithText("Tickets").assertExists()
        rule.onNodeWithText("Via Ticketmaster").assertExists()
        rule.onNodeWithText("Sample").assertDoesNotExist()
    }

    @Test fun fullActivityDisablesJoin() {
        var joined = false
        rule.setContent { NearbyTheme { ActivityCard(activity, {}, { joined = true }) } }
        rule.onNodeWithText("Full").performClick()
        assertTrue("full activity must not join", !joined)
        rule.onNodeWithText("Full · 4/4").assertExists()
    }

    @Test fun privateCommunityAsksToRequest() {
        rule.setContent { NearbyTheme { CommunityCard(CommunitySummary("c", "Founders", category = "startups", visibility = Visibility.PRIVATE, memberCount = 12), {}, {}) } }
        rule.onNodeWithText("Request to join").assertIsEnabled()
        rule.onNodeWithText("Private").assertExists()
    }

    @Test fun errorStateOfflineOffersRetry() {
        var retried = false
        rule.setContent { NearbyTheme { ErrorState("x", { retried = true }, offline = true) } }
        rule.onNodeWithText("You're offline").assertExists()
        rule.onNodeWithText("Try again").performClick()
        assertTrue(retried)
    }

    @Test fun reportSheetRequiresReason() {
        var submitted: ReportReason? = null
        rule.setContent { NearbyTheme { ReportSheet("this event", {}) { r, _ -> submitted = r } } }
        rule.onNodeWithText("Submit report").assertIsNotEnabled()
        rule.onNodeWithText("Scam or fraud").performClick()
        rule.onNodeWithText("Submit report").performClick()
        assertEquals(ReportReason.SCAM, submitted)
    }

    private val detail = EventDetail(id = "t", title = "Tech Tuesday", category = "technology", venueName = "Hub", latitude = 13.0, longitude = 80.2,
        startTime = Instant.now().plusSeconds(86400), organizerId = "org",
        ticketTypes = listOf(TicketType("free", "t", "General", quantity = 10, soldCount = 4), TicketType("vip", "t", "Front row", price = 299.0)))

    @Test fun ticketTypesClaimFreeAndExplainPaid() {
        val claimed = mutableListOf<String>(); var contacted = false
        rule.setContent { NearbyTheme { androidx.compose.foundation.layout.Column {
            app.nearby.feature.event.TicketTypesSection(detail, busy = false, isOrganizer = false, onClaim = { claimed += it.id }, onContact = { contacted = true }) } } }
        rule.onNodeWithText("Free · 6 left").assertExists()
        rule.onNodeWithText("Get ticket").performClick()
        assertEquals(listOf("free"), claimed)
        rule.onNodeWithText("Buy").performClick()
        rule.onNodeWithText("Paying for tickets in the app isn't available yet", substring = true).assertExists()
        rule.onNodeWithText("Message organizer").performClick()
        assertTrue(contacted)
    }

    @Test fun myTicketShowsAsYourTicket() {
        rule.setContent { NearbyTheme { androidx.compose.foundation.layout.Column {
            app.nearby.feature.event.TicketTypesSection(detail.copy(myRsvp = RsvpStatus.GOING, myTicketTypeId = "free"), false, false, {}, {}) } } }
        rule.onNodeWithText("Your ticket").assertExists()
        rule.onNodeWithText("Get ticket").assertDoesNotExist()
    }

    @Test fun friendsGoingRowNamesFriends() {
        var opened = false
        val e = detail.copy(friendsGoing = 3, friendsPreview = listOf(UserSummary("a", "Asha Raman"), UserSummary("m", "Meera Iyer")))
        rule.setContent { NearbyTheme { app.nearby.feature.event.FriendsGoingRow(e) { opened = true } } }
        rule.onNodeWithText("Asha, Meera and 1 other are going").performClick()
        assertTrue(opened)
    }
}

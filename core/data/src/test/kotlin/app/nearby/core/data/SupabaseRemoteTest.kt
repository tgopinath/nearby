package app.nearby.core.data

import androidx.test.core.app.ApplicationProvider
import app.nearby.core.data.remote.AuthSession
import app.nearby.core.data.remote.NearbyException
import app.nearby.core.data.supabase.*
import app.nearby.core.model.DiscoveryQuery
import app.nearby.core.model.GeoPoint
import app.nearby.core.model.RsvpStatus
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

/** Integration test of the Supabase client against a mock PostgREST/GoTrue server. */
@RunWith(RobolectricTestRunner::class)
class SupabaseRemoteTest {
    private lateinit var server: MockWebServer
    private lateinit var sessions: SessionStore
    private lateinit var remote: SupabaseRemote

    @Before fun setUp() = runTest {
        server = MockWebServer().apply { start() }
        sessions = SessionStore(ApplicationProvider.getApplicationContext())
        sessions.save(AuthSession("user-1", "jwt-abc", "refresh", Instant.now().plusSeconds(3600)))
        val cfg = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
        val (http, api) = buildSupabaseClient(cfg, sessions, debug = false)
        remote = SupabaseRemote(cfg, api, sessions, RealtimeClient(cfg, http))
    }
    @After fun tearDown() { server.shutdown() }

    @Test fun rpcSendsAuthHeadersAndCoarsenedLocation() = runTest {
        server.enqueue(MockResponse().setBody("[]"))
        remote.events(DiscoveryQuery(GeoPoint(13.082712, 80.270734), 10))
        val req = server.takeRequest()
        assertEquals("/rest/v1/rpc/discover_events", req.path)
        assertEquals("anon-key", req.getHeader("apikey"))
        assertEquals("Bearer jwt-abc", req.getHeader("Authorization"))
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("\"p_lat\":13.08") && body.contains("\"p_lng\":80.27"))
        assertFalse("never sends precise coordinates", body.contains("13.082712"))
        assertFalse("never sends a user id for authorization", body.contains("user-1"))
    }

    @Test fun rsvpParsesResult() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"waitlisted","going_count":60,"duplicate":false}"""))
        val r = remote.rsvp("e1", RsvpStatus.GOING)
        assertEquals(RsvpStatus.WAITLISTED, r.status)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"p_status\":\"going\""))
    }

    @Test fun serverErrorsMapToFriendlyMessages() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"code":"P0409","message":"activity_full"}"""))
        try { remote.joinActivity("a1", null); fail() } catch (e: NearbyException) {
            assertEquals("activity_full", e.code); assertEquals("This activity is full.", e.message)
        }
    }

    @Test fun rateLimitIsReported() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setBody("{}"))
        try { remote.sendMessage("c1", "hi", null, "x"); fail() } catch (e: NearbyException) { assertEquals("rate_limited", e.code) }
    }

    @Test fun expiredJwtSignsOut() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"JWT expired"}"""))
        try { remote.conversations(); fail() } catch (e: NearbyException) { assertTrue(e.isAuth) }
        assertNull(sessions.session.value)
    }

    @Test fun offlineIsDetected() = runTest {
        server.shutdown()
        try { remote.notifications(null); fail() } catch (e: NearbyException) { assertTrue(e.isOffline) }
    }

    @Test fun refreshesTokenBeforeExpiry() = runTest {
        sessions.save(AuthSession("user-1", "old", "refresh-1", Instant.now().plusSeconds(10)))
        server.enqueue(MockResponse().setBody("""{"access_token":"new","refresh_token":"refresh-2","expires_in":3600,"user":{"id":"user-1"}}"""))
        server.enqueue(MockResponse().setBody("[]"))
        remote.conversations()
        assertEquals("/auth/v1/token?grant_type=refresh_token", server.takeRequest().path)
        assertEquals("Bearer new", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun phoneOtpVerifyCreatesSession() = runTest {
        server.enqueue(MockResponse().setBody("""{"access_token":"a","refresh_token":"r","expires_in":3600,"user":{"id":"u9","phone":"919876543210"}}"""))
        val s = remote.verifyOtp("+919876543210", "123456")
        assertEquals("u9", s.userId)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"type\":\"sms\""))
    }

    @Test fun missingRpcMeansNotDeployedYet() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"code":"PGRST202","message":"Could not find the function public.my_event_pass(p_event) in the schema cache"}"""))
        try { remote.myPass("e1"); fail() } catch (e: NearbyException) { assertEquals("not_deployed", e.code) }
        assertEquals("/rest/v1/rpc/my_event_pass", server.takeRequest().path)
    }

    @Test fun checkInParsesGuest() = runTest {
        server.enqueue(MockResponse().setBody("""{"user":{"id":"u2","full_name":"Asha"},"status":"going","checked_in_at":"2026-12-15T10:00:00Z"}"""))
        val g = remote.checkInByCode("e1", "ABCD2345")
        assertTrue(g.isCheckedIn); assertEquals("Asha", g.user.fullName)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"p_code\":\"ABCD2345\""))
    }
}

package dev.wakeel.http

import dev.wakeel.agent.PlannerBusy
import dev.wakeel.agent.PlannerUnavailable
import dev.wakeel.agent.Step
import dev.wakeel.proto.BookRequest
import dev.wakeel.support.Http
import dev.wakeel.support.IntegrationTest
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class HttpApiTest : IntegrationTest() {
    @Inject lateinit var server: EmbeddedServer
    private lateinit var http: Http

    @BeforeEach
    fun client() { http = Http(server) }

    @Test
    fun `health answers GET and HEAD`() {
        assertEquals(200, http.get("/health").status)
        val head = java.net.http.HttpClient.newHttpClient().send(
            java.net.http.HttpRequest.newBuilder(server.uri.resolve("/health")).method("HEAD", java.net.http.HttpRequest.BodyPublishers.noBody()).build(),
            java.net.http.HttpResponse.BodyHandlers.discarding(),
        )
        assertEquals(200, head.statusCode())
    }

    @Test
    fun `public business page shows services and hours, and unknown businesses are 404`() {
        val r = http.get("/api/public/noor-hair")
        assertEquals(200, r.status)
        assertEquals("Noor Hair Studio", r.json["name"])
        assertEquals(404, http.get("/api/public/no-such-place").status)
        assertEquals("We couldn't find that business.", http.get("/api/public/no-such-place").json["error"])
    }

    @Test
    fun `the demo sign-in is hidden unless the demo data is on`() {
        assertEquals(404, http.get("/api/public/demo").status)
    }

    @Test
    fun `chat bodies are validated and malformed JSON is a 400 with the one error shape`() {
        assertEquals(400, http.post("/api/chat/noor-hair", "{nope").status)
        assertEquals("The request body isn't valid JSON.", http.post("/api/chat/noor-hair", "{nope").json["error"])
        val blank = http.chat("noor-hair", "", "m1")
        assertEquals(400, blank.status)
        assertTrue(blank.json["error"].toString().contains("must not be blank"))
        assertEquals(400, http.chat("noor-hair", "x".repeat(1001), "m1").status)
        assertEquals(400, http.chat("noor-hair", "hi", "bad id!").status)
    }

    @Test
    fun `no model configured is a friendly 503, and so is a busy model`() {
        planner.then { throw PlannerUnavailable() }
        val r = http.chat("noor-hair", "hi", "m1")
        assertEquals(503, r.status)
        assertEquals("Wakeel's assistant isn't switched on yet.", r.json["error"])
        planner.then { throw PlannerBusy() }
        assertEquals(503, http.chat("noor-hair", "hi", "m2").status)
    }

    @Test
    fun `chat is rate limited per address`() {
        planner.policy = { Step.Reply("hello") }
        val codes = (1..21).map { http.chat("noor-hair", "hi", "m$it").status }
        assertEquals(List(20) { 200 }, codes.take(20))
        assertEquals(429, codes.last())
    }

    @Test
    fun `cross-site posts are refused`() {
        planner.policy = { Step.Reply("hello") }
        assertEquals(403, http.post("/api/chat/noor-hair", mapOf("clientMessageId" to "m1", "message" to "hi"), mapOf("Sec-Fetch-Site" to "cross-site")).status)
        assertEquals(403, http.post("/api/chat/noor-hair", mapOf("clientMessageId" to "m1", "message" to "hi"), mapOf("Origin" to "https://evil.example")).status)
    }

    @Test
    fun `the owner API needs a session, and a session only sees its own business`() {
        assertEquals(401, http.get("/api/owner/me").status)
        assertEquals(401, http.login("owner@noor.example", "wrong-password").status)
        assertEquals(401, http.login("nobody@noor.example", "test-demo-pass-2027").status)

        // One booking at each business.
        listOf("noor-hair" to "Haircut", "sabr-physio" to "Assessment").forEach { (slug, svc) ->
            val slot = slots(svc, "2027-01-12", slug).first()
            stubs.scheduling(agentToken(slug)).book(
                BookRequest.newBuilder().setServiceId(service(svc, slug).id).setStaffId(slot.staffId).setStartsAt(slot.startsAt)
                    .setClientName("C").setClientEmail("c-$slug@example.com").setIdempotencyKey("k-$slug").build(),
            )
        }
        assertEquals(200, http.login("owner@noor.example", "test-demo-pass-2027").status)
        assertEquals("Noor Hair Studio", (http.get("/api/owner/me").json["business"] as Map<*, *>)["name"])
        val bookings = http.get("/api/owner/bookings?date=2027-01-12&days=1")
        assertEquals(200, bookings.status)
        assertTrue(bookings.body.contains("c-noor-hair@example.com"))
        assertTrue(!bookings.body.contains("c-sabr-physio@example.com"))
        listOf("/api/owner/summary", "/api/owner/approvals", "/api/owner/waitlist", "/api/owner/activity", "/api/owner/notifications", "/api/owner/settings")
            .forEach { assertEquals(200, http.get(it).status, it) }
    }

    @Test
    fun `a missing session never asks the browser for a password`() {
        val r = http.get("/api/owner/settings")
        assertEquals(401, r.status)
        assertTrue(r.headers.firstValue("WWW-Authenticate").isEmpty, "a Basic challenge makes the browser pop up its own sign-in box")
    }

    @Test
    fun `only failed sign-ins count towards the lockout`() {
        repeat(12) { assertEquals(200, http.login("owner@noor.example", "test-demo-pass-2027").status, "successful sign-in ${it + 1}") }
        repeat(10) { assertEquals(401, http.login("owner@noor.example", "wrong-password").status) }
        val locked = http.login("owner@noor.example", "test-demo-pass-2027")
        assertEquals(429, locked.status)
        assertTrue((locked.json["error"] as String).contains("Too many sign-in tries"))
    }

    @Test
    fun `owner settings changes are validated`() {
        http.login("owner@noor.example", "test-demo-pass-2027")
        assertEquals(400, http.post("/api/owner/services", mapOf("name" to "", "durationMinutes" to 30, "priceCents" to 100)).status)
        assertEquals(400, http.post("/api/owner/services", mapOf("name" to "Quick", "durationMinutes" to 2, "priceCents" to 100)).status)
        assertEquals(200, http.post("/api/owner/services", mapOf("name" to "Kids cut", "durationMinutes" to 30, "priceCents" to 2500)).status)
    }
}

package dev.wakeel.http

import dev.wakeel.agent.Step
import dev.wakeel.db.jooq.Tables.BOOKINGS
import dev.wakeel.db.jooq.Tables.BUSINESSES
import dev.wakeel.db.jooq.Tables.CONVERSATIONS
import dev.wakeel.db.jooq.Tables.SERVICES
import dev.wakeel.proto.BookRequest
import dev.wakeel.seed.DemoSeed
import dev.wakeel.support.Http
import dev.wakeel.support.IntegrationTest
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The public demo: a daily cap on chat messages, and a nightly return to the starting data. */
class DemoProtectionTest : IntegrationTest() {
    @Inject lateinit var server: EmbeddedServer
    @Inject lateinit var demo: DemoSeed
    private lateinit var http: Http

    override fun getProperties(): Map<String, String> = super.getProperties() + mapOf("wakeel.chat-daily-cap" to "2")

    @BeforeEach
    fun client() { http = Http(server); planner.policy = { Step.Reply("hello") } }

    @Test
    fun `chat stops at the daily cap with a friendly message, and a resend of an answered message still works`() {
        val first = http.chat("noor-hair", "hi", "cap1")
        assertEquals(200, first.status)
        assertEquals(200, http.chat("sabr-physio", "hi", "cap2").status)
        val third = http.chat("noor-hair", "hi again", "cap3")
        assertEquals(503, third.status)
        assertEquals("The demo has answered all the messages it can for today. Please come back tomorrow.", third.json["error"])
        assertEquals(2, planner.calls.size, "the refused message never reached the model")
        assertEquals("hello", http.chat("noor-hair", "hi", "cap1", first.json["conversationId"] as String).json["reply"], "a resend of an answered message gets its stored reply")
    }

    @Test
    fun `a stale demo goes back to its starting data, keeping its ids so signed-in owners stay signed in`() {
        val noor = businessId("noor-hair")
        val slot = slots("Haircut", "2027-01-12").first()
        stubs.scheduling(agentToken()).book(
            BookRequest.newBuilder().setServiceId(service("Haircut").id).setStaffId(slot.staffId).setStartsAt(slot.startsAt)
                .setClientName("Visitor").setClientEmail("visitor@example.com").setIdempotencyKey("demo-reset-key-1").build(),
        )
        http.chat("noor-hair", "hi", "reset-chat")
        dsl.update(SERVICES).set(SERVICES.NAME, "Renamed by a visitor").where(SERVICES.NAME.eq("Haircut")).execute()

        assertFalse(demo.resetIfStale(), "a demo seeded since the last reset time is left alone")

        dsl.update(BUSINESSES).set(BUSINESSES.CREATED_AT, DemoSeed.dayStart(dsl).minusDays(2)).execute()
        assertTrue(demo.resetIfStale())

        assertEquals(noor, businessId("noor-hair"))
        assertEquals(0, dsl.fetchCount(BOOKINGS))
        assertEquals(0, dsl.fetchCount(CONVERSATIONS))
        assertTrue(dsl.fetchExists(SERVICES, SERVICES.NAME.eq("Haircut").and(SERVICES.BUSINESS_ID.eq(noor))))
        assertFalse(dsl.fetchExists(SERVICES, SERVICES.NAME.eq("Renamed by a visitor")))
        assertEquals(200, http.login("owner@noor.example", "test-demo-pass-2027").status)
        assertFalse(demo.resetIfStale(), "a second check right after does nothing")
    }
}

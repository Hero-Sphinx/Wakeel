package dev.wakeel.services

import com.google.protobuf.Empty
import dev.wakeel.db.jooq.Tables.APPROVALS
import dev.wakeel.db.jooq.Tables.AUDIT_LOG
import dev.wakeel.db.jooq.Tables.BOOKINGS
import dev.wakeel.db.jooq.Tables.NOTIFICATIONS
import dev.wakeel.db.jooq.Tables.WAITLIST_OFFERS
import dev.wakeel.proto.BookRequest
import dev.wakeel.proto.Booking
import dev.wakeel.proto.BookingRef
import dev.wakeel.proto.CancelRequest
import dev.wakeel.proto.ClaimOfferRequest
import dev.wakeel.proto.JoinWaitlistRequest
import dev.wakeel.proto.ListBookingsRequest
import dev.wakeel.proto.RescheduleRequest
import dev.wakeel.proto.Slot
import dev.wakeel.security.Scope
import dev.wakeel.support.IntegrationTest
import dev.wakeel.waitlist.Offers
import io.grpc.Status
import io.grpc.StatusRuntimeException
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class ServicesTest : IntegrationTest() {
    @Inject lateinit var offers: Offers

    private fun book(slot: Slot, service: String = "Haircut", email: String = "zara@example.com", key: String = "k-$email", token: String = agentToken()): Booking =
        stubs.scheduling(token).book(
            BookRequest.newBuilder().setServiceId(service(service).id).setStaffId(slot.staffId).setStartsAt(slot.startsAt)
                .setClientName(email.substringBefore('@')).setClientEmail(email).setIdempotencyKey(key).build(),
        )

    private fun bookingCount() = dsl.fetchCount(BOOKINGS, BOOKINGS.STATUS.eq("booked"))

    @Test
    fun `two bookings for the same slot at once - exactly one succeeds`() {
        val slot = slots("Colour", "2027-01-12").first() // only Amina does colour
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val results = (1..8).map { i ->
            pool.submit<Result<Booking>> { start.await(); runCatching { book(slot, "Colour", "client$i@example.com") } }
        }
        start.countDown()
        val outcomes = results.map { it.get() }
        pool.shutdown()
        assertEquals(1, outcomes.count { it.isSuccess })
        assertTrue(outcomes.filter { it.isFailure }.all { (it.exceptionOrNull() as StatusRuntimeException).status.code in setOf(Status.Code.ALREADY_EXISTS, Status.Code.FAILED_PRECONDITION) })
        assertEquals(1, bookingCount())
    }

    @Test
    fun `the same idempotency key never books twice`() {
        val slot = slots("Haircut", "2027-01-12").first()
        val a = book(slot, key = "same-key")
        val b = book(slot, key = "same-key")
        assertEquals(a.code, b.code)
        assertEquals(1, bookingCount())
    }

    @Test
    fun `a time that isn't open can't be booked even if asked for directly`() {
        val slot = slots("Haircut", "2027-01-12").first()
        val off = slot.toBuilder().setStartsAt(slot.startsAt.toBuilder().setSeconds(slot.startsAt.seconds + 7 * 60)).build()
        val e = assertThrows<StatusRuntimeException> { book(off) }
        assertEquals(Status.Code.FAILED_PRECONDITION, e.status.code)
        assertEquals(0, bookingCount())
    }

    @Test
    fun `a booking from business A can't be seen or changed with a token for business B`() {
        val b = book(slots("Haircut", "2027-01-12").first())
        val other = stubs.scheduling(agentToken("sabr-physio"))
        val ref = BookingRef.newBuilder().setCode(b.code).setClientEmail("zara@example.com").build()
        assertEquals(Status.Code.NOT_FOUND, assertThrows<StatusRuntimeException> { other.getBooking(ref) }.status.code)
        assertEquals(Status.Code.NOT_FOUND, assertThrows<StatusRuntimeException> {
            other.cancel(CancelRequest.newBuilder().setCode(b.code).setClientEmail("zara@example.com").build())
        }.status.code)
        assertEquals(1, bookingCount())
    }

    @Test
    fun `the agent's token can't list a business's bookings, and the refusal is audited`() {
        val e = assertThrows<StatusRuntimeException> { stubs.scheduling(agentToken()).listBookings(ListBookingsRequest.newBuilder().setDays(7).build()) }
        assertEquals(Status.Code.PERMISSION_DENIED, e.status.code)
        val audit = dsl.selectFrom(AUDIT_LOG).where(AUDIT_LOG.ACTION.contains("ListBookings")).fetch()
        assertEquals(listOf("refused"), audit.map { it.outcome })
        assertEquals("agent", audit.single().actor)
    }

    @Test
    fun `forged, expired and wrong-scope tokens are refused`() {
        val good = agentToken()
        val forged = good.dropLast(4) + (if (good.endsWith("AAAA")) "BBBB" else "AAAA")
        assertEquals(Status.Code.UNAUTHENTICATED, assertThrows<StatusRuntimeException> { stubs.scheduling(forged).listServices(Empty.getDefaultInstance()) }.status.code)
        assertEquals(Status.Code.UNAUTHENTICATED, assertThrows<StatusRuntimeException> { stubs.scheduling("").listServices(Empty.getDefaultInstance()) }.status.code)

        val expiring = agentToken()
        clock.advance(Duration.ofMinutes(6))
        assertEquals(Status.Code.UNAUTHENTICATED, assertThrows<StatusRuntimeException> { stubs.scheduling(expiring).listServices(Empty.getDefaultInstance()) }.status.code)

        val readOnly = tokens.issue(businessId("noor-hair"), setOf(Scope.PUBLIC_READ), "public")
        val slot = slots("Haircut", "2027-01-12").first()
        assertEquals(Status.Code.PERMISSION_DENIED, assertThrows<StatusRuntimeException> { book(slot, token = readOnly) }.status.code)
    }

    @Test
    fun `cancelling inside the window sends the fee to the owner instead of charging it`() {
        val today = slots("Haircut", "2027-01-11", after = "15:00").first() // five hours away
        val b = book(today)
        val r = stubs.scheduling(agentToken()).cancel(CancelRequest.newBuilder().setCode(b.code).setClientEmail("zara@example.com").setReason("sick").build())
        assertTrue(r.late)
        assertNotEquals("", r.approvalId)
        val approval = dsl.selectFrom(APPROVALS).fetchSingle()
        assertEquals("fee" to "pending", approval.kind to approval.status)
        assertEquals(1500, approval.amountCents)
    }

    @Test
    fun `rescheduling keeps the code and frees the old time`() {
        val (first, second) = slots("Colour", "2027-01-12").let { it[0] to it[8] }
        val b = book(first, "Colour")
        val moved = stubs.scheduling(agentToken()).reschedule(
            RescheduleRequest.newBuilder().setCode(b.code).setClientEmail("ZARA@example.com").setNewStartsAt(second.startsAt).build(),
        )
        assertEquals(b.code, moved.code)
        assertEquals(second.startsAt, moved.startsAt)
        assertTrue(slots("Colour", "2027-01-12").any { it.startsAt == first.startsAt })
    }

    private fun join(email: String, date: String = "2027-01-12") = stubs.waitlist(agentToken()).join(
        JoinWaitlistRequest.newBuilder().setServiceId(service("Colour").id).setDate(date).setClientName(email.substringBefore('@')).setClientEmail(email).build(),
    )

    private fun offerToken(to: String): String {
        val body = dsl.select(NOTIFICATIONS.BODY).from(NOTIFICATIONS).where(NOTIFICATIONS.TO_EMAIL.eq(to)).fetch(NOTIFICATIONS.BODY).single { it.contains("/offer/") }
        return Regex("/offer/noor-hair/([A-Za-z0-9_-]+)").find(body)!!.groupValues[1]
    }

    private fun cancel(b: Booking) =
        stubs.scheduling(agentToken()).cancel(CancelRequest.newBuilder().setCode(b.code).setClientEmail(b.clientEmail).build())

    @Test
    fun `a cancellation offers the slot to the first person waiting, who can claim it`() {
        val b = book(slots("Colour", "2027-01-12").first(), "Colour")
        join("first@example.com"); join("second@example.com")
        cancel(b)
        val token = offerToken("first@example.com")
        val offerView = stubs.waitlist(tokens.issue(businessId("noor-hair"), setOf(Scope.OFFER), "client"))
        assertEquals("open", offerView.viewOffer(ClaimOfferRequest.newBuilder().setToken(token).build()).status)
        val claimed = offerView.claimOffer(ClaimOfferRequest.newBuilder().setToken(token).build())
        assertEquals("claimed", claimed.status)
        assertEquals("first@example.com", claimed.booking.clientEmail)
        assertEquals(b.startsAt, claimed.booking.startsAt)
        // Claiming again returns the same booking rather than booking twice.
        assertEquals(claimed.booking.code, offerView.claimOffer(ClaimOfferRequest.newBuilder().setToken(token).build()).booking.code)
        assertEquals(1, bookingCount())
    }

    @Test
    fun `an expired offer can't be claimed and the slot goes to the next person`() {
        val b = book(slots("Colour", "2027-01-12").first(), "Colour")
        join("first@example.com"); join("second@example.com")
        cancel(b)
        val token = offerToken("first@example.com")
        clock.advance(Duration.ofHours(3))
        offers.expireDue()
        val offerStub = stubs.waitlist(tokens.issue(businessId("noor-hair"), setOf(Scope.OFFER), "client"))
        val e = runCatching { offerStub.claimOffer(ClaimOfferRequest.newBuilder().setToken(token).build()) }
        val status = e.getOrNull()?.status ?: (e.exceptionOrNull() as StatusRuntimeException).status.code.name
        assertTrue(status == "expired" || status == Status.Code.FAILED_PRECONDITION.name, "got $status")
        assertEquals(0, bookingCount())
        assertTrue(dsl.fetchExists(NOTIFICATIONS, NOTIFICATIONS.TO_EMAIL.eq("second@example.com").and(NOTIFICATIONS.BODY.contains("/offer/"))))
    }

    @Test
    fun `an offer for a slot someone else took is refused with a clear status`() {
        val slot = slots("Colour", "2027-01-12").first()
        val b = book(slot, "Colour")
        join("first@example.com")
        cancel(b)
        val token = offerToken("first@example.com")
        book(slot, "Colour", "walkin@example.com")
        val e = assertThrows<StatusRuntimeException> {
            stubs.waitlist(tokens.issue(businessId("noor-hair"), setOf(Scope.OFFER), "client")).claimOffer(ClaimOfferRequest.newBuilder().setToken(token).build())
        }
        assertEquals(Status.Code.FAILED_PRECONDITION, e.status.code)
        assertTrue(e.status.description!!.contains("someone else booked that slot"))
        assertEquals(1, bookingCount())
        assertEquals("taken", dsl.select(WAITLIST_OFFERS.STATUS).from(WAITLIST_OFFERS).fetchSingle().value1())
    }
}

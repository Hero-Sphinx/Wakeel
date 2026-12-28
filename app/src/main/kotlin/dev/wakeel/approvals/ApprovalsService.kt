package dev.wakeel.approvals

import dev.wakeel.db.jooq.Tables.APPROVALS
import dev.wakeel.db.jooq.Tables.BOOKINGS
import dev.wakeel.db.jooq.Tables.CLIENTS
import dev.wakeel.grpc.Errors
import dev.wakeel.grpc.toProto
import dev.wakeel.proto.Approval
import dev.wakeel.proto.ApprovalList
import dev.wakeel.proto.ApprovalsGrpcKt
import dev.wakeel.proto.DecideRequest
import dev.wakeel.proto.ListApprovalsRequest
import dev.wakeel.proto.ProposeRequest
import dev.wakeel.scheduling.BookingEngine
import dev.wakeel.scheduling.Calendar
import dev.wakeel.security.TokenInterceptor
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.Record
import java.time.Clock
import java.time.ZoneOffset

/**
 * The owner's approval queue. The agent may only propose. Deciding records the owner's answer and
 * nothing else: Wakeel has no way to move money.
 */
@Singleton
class ApprovalsService(private val dsl: DSLContext, private val engine: BookingEngine, private val clock: Clock) : ApprovalsGrpcKt.ApprovalsCoroutineImplBase() {
    private val kinds = setOf("refund", "fee", "deposit")

    override suspend fun propose(request: ProposeRequest): Approval {
        val id = TokenInterceptor.identity()
        val b = Calendar.business(dsl, id.business())
        val kind = request.kind.trim().lowercase()
        if (kind !in kinds) throw Errors.invalid("Kind must be refund, fee or deposit")
        if (request.amountCents !in 0..1_000_000) throw Errors.invalid("That amount isn't valid")
        val reason = request.reason.trim().ifEmpty { throw Errors.invalid("Say why, in a sentence") }.take(1000)
        val booking = engine.find(b, request.bookingCode, request.clientEmail)
        val approvalId = dsl.insertInto(APPROVALS)
            .set(APPROVALS.BUSINESS_ID, b.id).set(APPROVALS.BOOKING_ID, booking.id).set(APPROVALS.KIND, kind)
            .set(APPROVALS.AMOUNT_CENTS, request.amountCents).set(APPROVALS.REASON, reason).set(APPROVALS.PROPOSED_BY, id.actor)
            .returning(APPROVALS.ID).fetchOne()!!.id
        return list(b.id, "").first { it.id == approvalId.toString() }
    }

    override suspend fun list(request: ListApprovalsRequest): ApprovalList =
        ApprovalList.newBuilder().addAllApprovals(list(TokenInterceptor.identity().business(), request.status.trim())).build()

    override suspend fun decide(request: DecideRequest): Approval {
        val id = TokenInterceptor.identity()
        val businessId = id.business()
        val approvalId = Calendar.uuid(request.approvalId, "That request")
        if (request.amountCents !in 0..1_000_000) throw Errors.invalid("That amount isn't valid")
        val update = dsl.update(APPROVALS)
            .set(APPROVALS.STATUS, if (request.approve) "approved" else "declined")
            .set(APPROVALS.DECIDED_BY, id.actor)
            .set(APPROVALS.DECIDED_NOTE, request.note.trim().take(1000).ifEmpty { null })
            .set(APPROVALS.DECIDED_AT, clock.instant().atOffset(ZoneOffset.UTC))
        val n = (if (request.approve && request.amountCents > 0) update.set(APPROVALS.AMOUNT_CENTS, request.amountCents) else update)
            .where(APPROVALS.ID.eq(approvalId).and(APPROVALS.BUSINESS_ID.eq(businessId)).and(APPROVALS.STATUS.eq("pending")))
            .execute()
        if (n == 0) throw Errors.failed("That request was already decided, or isn't here")
        return list(businessId, "").first { it.id == approvalId.toString() }
    }

    private fun list(businessId: java.util.UUID, status: String): List<Approval> =
        dsl.select(APPROVALS.asterisk(), BOOKINGS.CODE, CLIENTS.NAME, CLIENTS.EMAIL)
            .from(APPROVALS)
            .join(BOOKINGS).on(BOOKINGS.ID.eq(APPROVALS.BOOKING_ID))
            .join(CLIENTS).on(CLIENTS.ID.eq(BOOKINGS.CLIENT_ID))
            .where(APPROVALS.BUSINESS_ID.eq(businessId))
            .apply { if (status.isNotEmpty()) and(APPROVALS.STATUS.eq(status)) }
            .orderBy(APPROVALS.CREATED_AT.desc())
            .limit(200)
            .fetch { it.toApproval() }

    private fun Record.toApproval(): Approval {
        val a = into(APPROVALS)
        return Approval.newBuilder().setId(a.id.toString()).setKind(a.kind).setAmountCents(a.amountCents).setReason(a.reason)
            .setStatus(a.status).setBookingCode(get(BOOKINGS.CODE)).setClientName(get(CLIENTS.NAME)).setClientEmail(get(CLIENTS.EMAIL))
            .setDecidedNote(a.decidedNote.orEmpty()).setCreatedAt(a.createdAt.toInstant().toProto())
            .apply { a.decidedAt?.let { setDecidedAt(it.toInstant().toProto()) } }.build()
    }
}

package dev.wakeel.scheduling

import dev.wakeel.db.jooq.Keys
import dev.wakeel.db.jooq.Tables.APPROVALS
import dev.wakeel.db.jooq.Tables.BOOKINGS
import dev.wakeel.db.jooq.Tables.CLIENTS
import dev.wakeel.db.jooq.Tables.SERVICES
import dev.wakeel.db.jooq.Tables.STAFF
import dev.wakeel.db.jooq.tables.records.BookingsRecord
import dev.wakeel.grpc.Errors
import dev.wakeel.notify.Outbox
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.exception.DataAccessException
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** A booking as the services return it. */
data class BookingView(
    val id: UUID,
    val code: String,
    val serviceId: UUID,
    val serviceName: String,
    val staffId: UUID,
    val staffName: String,
    val start: Instant,
    val end: Instant,
    val clientName: String,
    val clientEmail: String,
    val status: String,
)

/** A slot that just became free: the waitlist may offer it. */
data class FreedSlot(val businessId: UUID, val serviceId: UUID, val staffId: UUID, val start: Instant, val end: Instant)

data class CancelOutcome(val booking: BookingView, val late: Boolean, val approvalId: UUID?, val freed: FreedSlot?)

/**
 * Books, moves and cancels. Hours, notice, overlap and the cancellation policy are enforced here in
 * code. A booking locks the staff member's row first, so two requests for the same person queue up
 * instead of racing; the exclusion constraint on bookings is the last line behind that.
 */
@Singleton
class BookingEngine(private val dsl: DSLContext, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(BookingEngine::class.java)
    private val random = SecureRandom()

    fun book(
        biz: Biz,
        serviceId: String,
        staffId: String,
        start: Instant,
        clientName: String,
        clientEmail: String,
        idempotencyKey: String,
    ): BookingView {
        val name = clientName.trim()
        val email = normaliseEmail(clientEmail)
        if (name.isEmpty() || name.length > 120) throw Errors.invalid("Please give the client's name")
        if (idempotencyKey.length !in 8..200) throw Errors.invalid("Missing idempotency key")
        return dsl.transactionResult { cfg ->
            val tx = DSL.using(cfg)
            val staff = Calendar.uuid(staffId, "That staff member")
            // Lock first: a retry of the same request waits here, then finds the first one's booking.
            lockStaff(tx, biz.id, listOf(staff))
            existing(tx, biz.id, idempotencyKey)?.let { prior ->
                if (prior.startsAt.toInstant() == start && prior.staffId.toString() == staffId && prior.serviceId.toString() == serviceId) {
                    return@transactionResult view(tx, prior)
                }
                throw Errors.failed("That request was already used for a different booking")
            }
            val svc = Calendar.service(tx, biz.id, serviceId)
            if (staff !in svc.staffIds) throw Errors.failed("That staff member doesn't do ${svc.name}")
            requireOpen(tx, biz, svc, staff, start, ignore = null)
            val clientId = upsertClient(tx, biz.id, name, email)
            val record = insert(tx, biz, svc, staff, clientId, start, idempotencyKey)
            val v = view(tx, record)
            Outbox.enqueue(tx, biz.id, email, "Booked: ${svc.name} at ${biz.name}", confirmation(biz, v, "is booked"))
            v
        }
    }

    fun find(biz: Biz, code: String, clientEmail: String): BookingView {
        val record = byCodeAndEmail(dsl, biz.id, code, clientEmail, lock = false)
        return view(dsl, record)
    }

    fun reschedule(biz: Biz, code: String, clientEmail: String, newStart: Instant, newStaffId: String?): Pair<BookingView, FreedSlot?> {
        val result = dsl.transactionResult { cfg ->
            val tx = DSL.using(cfg)
            val b = byCodeAndEmail(tx, biz.id, code, clientEmail, lock = true)
            if (b.status != "booked") throw Errors.failed("That booking was cancelled")
            if (!b.startsAt.toInstant().isAfter(clock.instant())) throw Errors.failed("That appointment has already started")
            val svc = Calendar.services(tx, biz.id, activeOnly = false).first { it.id == b.serviceId }
            val staff = newStaffId?.takeIf { it.isNotBlank() }?.let { Calendar.uuid(it, "That staff member") } ?: b.staffId
            if (staff !in svc.staffIds) throw Errors.failed("That staff member doesn't do ${svc.name}")
            if (staff == b.staffId && b.startsAt.toInstant() == newStart) return@transactionResult view(tx, b) to null
            lockStaff(tx, biz.id, setOf(staff, b.staffId).sorted())
            requireOpen(tx, biz, svc, staff, newStart, ignore = b.id)
            val freed = FreedSlot(biz.id, b.serviceId, b.staffId, b.startsAt.toInstant(), b.endsAt.toInstant())
            b.staffId = staff
            b.startsAt = newStart.atOffset(ZoneOffset.UTC)
            b.endsAt = newStart.plus(Duration.ofMinutes(svc.durationMinutes.toLong())).atOffset(ZoneOffset.UTC)
            b.rescheduledAt = clock.instant().atOffset(ZoneOffset.UTC)
            b.reminderSentAt = null
            try {
                b.store()
            } catch (e: DataAccessException) {
                if (sqlState(e) == "23P01") throw Errors.conflict("That time was just taken. Please pick another.")
                throw e
            }
            val v = view(tx, b)
            Outbox.enqueue(tx, biz.id, v.clientEmail, "Moved: ${svc.name} at ${biz.name}", confirmation(biz, v, "has moved"))
            v to freed
        }
        return result
    }

    /** Cancels by code and email (customers) or by id (owners). Late cancellations go to the owner for any fee. */
    fun cancel(biz: Biz, code: String?, clientEmail: String?, bookingId: UUID?, reason: String, actor: String): CancelOutcome =
        dsl.transactionResult { cfg ->
            val tx = DSL.using(cfg)
            val b = if (bookingId != null) {
                tx.selectFrom(BOOKINGS).where(BOOKINGS.BUSINESS_ID.eq(biz.id).and(BOOKINGS.ID.eq(bookingId))).forUpdate().fetchOne()
                    ?: throw Errors.notFound("Booking not found")
            } else {
                byCodeAndEmail(tx, biz.id, code.orEmpty(), clientEmail.orEmpty(), lock = true)
            }
            if (b.status == "cancelled") return@transactionResult CancelOutcome(view(tx, b), late = false, approvalId = null, freed = null)
            val now = clock.instant()
            val start = b.startsAt.toInstant()
            if (!start.isAfter(now)) throw Errors.failed("That appointment has already started, so it can't be cancelled here")
            val late = Duration.between(now, start) < Duration.ofHours(biz.cancelWindowHours.toLong())
            b.status = "cancelled"
            b.cancelledAt = now.atOffset(ZoneOffset.UTC)
            b.cancelReason = reason.trim().take(500).ifBlank { null }
            b.store()
            // A late cancellation by the client may carry a fee. Wakeel never charges it: the owner decides.
            val approval = if (late && bookingId == null && biz.lateFeeCents > 0) {
                tx.insertInto(APPROVALS)
                    .set(APPROVALS.BUSINESS_ID, biz.id)
                    .set(APPROVALS.BOOKING_ID, b.id)
                    .set(APPROVALS.KIND, "fee")
                    .set(APPROVALS.AMOUNT_CENTS, biz.lateFeeCents)
                    .set(APPROVALS.REASON, "Cancelled less than ${biz.cancelWindowHours} hours before the appointment")
                    .set(APPROVALS.PROPOSED_BY, "policy")
                    .returning(APPROVALS.ID).fetchOne()!!.id
            } else null
            val v = view(tx, b)
            val who = if (bookingId != null) "was cancelled by ${biz.name}" else "is cancelled"
            Outbox.enqueue(tx, biz.id, v.clientEmail, "Cancelled: ${v.serviceName} at ${biz.name}", confirmation(biz, v, who))
            CancelOutcome(v, late, approval, FreedSlot(biz.id, b.serviceId, b.staffId, start, b.endsAt.toInstant()))
        }

    fun list(biz: Biz, from: Instant, to: Instant): List<BookingView> =
        dsl.selectFrom(BOOKINGS)
            .where(BOOKINGS.BUSINESS_ID.eq(biz.id))
            .and(BOOKINGS.STARTS_AT.ge(from.atOffset(ZoneOffset.UTC)))
            .and(BOOKINGS.STARTS_AT.lt(to.atOffset(ZoneOffset.UTC)))
            .orderBy(BOOKINGS.STARTS_AT, BOOKINGS.STAFF_ID)
            .fetch()
            .map { view(dsl, it) }

    // ---------- helpers ----------

    private fun requireOpen(tx: DSLContext, biz: Biz, svc: Svc, staff: UUID, start: Instant, ignore: UUID?) {
        val day = start.atZone(biz.zone).toLocalDate()
        val open = Calendar.openSlots(tx, biz, svc, day, 1, listOf(staff), clock.instant(), ignore = ignore)
        if (open.none { it.start == start && it.staffId == staff }) {
            throw Errors.failed("That time isn't open. Please pick one of the times offered.")
        }
    }

    private fun lockStaff(tx: DSLContext, businessId: UUID, staff: Collection<UUID>) {
        val locked = tx.select(STAFF.ID).from(STAFF)
            .where(STAFF.BUSINESS_ID.eq(businessId).and(STAFF.ID.`in`(staff)).and(STAFF.ACTIVE.isTrue))
            .orderBy(STAFF.ID).forUpdate().fetch()
        if (locked.size != staff.toSet().size) throw Errors.notFound("That staff member isn't available")
    }

    private fun existing(tx: DSLContext, businessId: UUID, key: String): BookingsRecord? =
        tx.selectFrom(BOOKINGS).where(BOOKINGS.BUSINESS_ID.eq(businessId).and(BOOKINGS.IDEMPOTENCY_KEY.eq(key))).fetchOne()

    private fun insert(tx: DSLContext, biz: Biz, svc: Svc, staff: UUID, clientId: UUID, start: Instant, key: String): BookingsRecord {
        repeat(5) {
            try {
                val row = tx.insertInto(BOOKINGS)
                    .set(BOOKINGS.BUSINESS_ID, biz.id)
                    .set(BOOKINGS.CODE, newCode())
                    .set(BOOKINGS.SERVICE_ID, svc.id)
                    .set(BOOKINGS.STAFF_ID, staff)
                    .set(BOOKINGS.CLIENT_ID, clientId)
                    .set(BOOKINGS.STARTS_AT, start.atOffset(ZoneOffset.UTC))
                    .set(BOOKINGS.ENDS_AT, start.plus(Duration.ofMinutes(svc.durationMinutes.toLong())).atOffset(ZoneOffset.UTC))
                    .set(BOOKINGS.IDEMPOTENCY_KEY, key)
                    // A clash on the random code just tries another code; any other conflict is an error.
                    .onConflictOnConstraint(Keys.BOOKINGS_BUSINESS_ID_CODE_KEY).doNothing()
                    .returning()
                    .fetchOne()
                if (row != null) return row
                log.info("booking code clash, retrying")
            } catch (e: DataAccessException) {
                if (sqlState(e) == "23P01") throw Errors.conflict("That time was just taken. Please pick another.")
                throw e
            }
        }
        throw IllegalStateException("could not allocate a booking code")
    }

    private fun upsertClient(tx: DSLContext, businessId: UUID, name: String, email: String): UUID = Clients.upsert(tx, businessId, name, email)

    private fun byCodeAndEmail(tx: DSLContext, businessId: UUID, code: String, email: String, lock: Boolean): BookingsRecord {
        val c = code.trim().uppercase()
        val e = email.trim().lowercase()
        if (!c.matches(Regex("^[A-Z0-9]{6}$")) || e.isEmpty()) throw Errors.notFound("No booking matches that code and email")
        val q = tx.select(BOOKINGS.asterisk()).from(BOOKINGS).join(CLIENTS).on(CLIENTS.ID.eq(BOOKINGS.CLIENT_ID))
            .where(BOOKINGS.BUSINESS_ID.eq(businessId).and(BOOKINGS.CODE.eq(c)).and(CLIENTS.EMAIL.eq(e)))
        val row = (if (lock) q.forUpdate().of(BOOKINGS) else q).fetchOneInto(BOOKINGS)
            ?: throw Errors.notFound("No booking matches that code and email")
        return row.also { it.attach(tx.configuration()) }
    }

    fun view(tx: DSLContext, b: BookingsRecord): BookingView {
        val svc = tx.select(SERVICES.NAME).from(SERVICES).where(SERVICES.ID.eq(b.serviceId)).fetchOne()!!.value1()
        val staff = tx.select(STAFF.NAME).from(STAFF).where(STAFF.ID.eq(b.staffId)).fetchOne()!!.value1()
        val client = tx.selectFrom(CLIENTS).where(CLIENTS.ID.eq(b.clientId)).fetchOne()!!
        return BookingView(b.id, b.code, b.serviceId, svc, b.staffId, staff, b.startsAt.toInstant(), b.endsAt.toInstant(), client.name, client.email, b.status)
    }

    private fun confirmation(biz: Biz, v: BookingView, what: String): String =
        """
        Assalaamu alaykum ${v.clientName},

        Your ${v.serviceName} with ${v.staffName} on ${SlotFinder.localLabel(v.start, biz.zone)} $what.
        Booking code: ${v.code}

        To change it, chat with ${biz.name} and give this code and your email.
        """.trimIndent()

    private fun newCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..6).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }

    companion object {
        fun normaliseEmail(raw: String): String {
            val e = raw.trim().lowercase()
            if (e.length > 254 || !e.matches(Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$"))) throw Errors.invalid("Please give a valid email address")
            return e
        }

        fun sqlState(e: Throwable): String? {
            var t: Throwable? = e
            while (t != null) {
                if (t is SQLException && t.sqlState != null) return t.sqlState
                t = t.cause
            }
            return null
        }
    }
}

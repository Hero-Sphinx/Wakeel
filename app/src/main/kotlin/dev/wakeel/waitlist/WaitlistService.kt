package dev.wakeel.waitlist

import com.google.protobuf.Empty
import dev.wakeel.db.jooq.Tables.CLIENTS
import dev.wakeel.db.jooq.Tables.SERVICES
import dev.wakeel.db.jooq.Tables.WAITLIST_ENTRIES
import dev.wakeel.db.jooq.tables.records.WaitlistEntriesRecord
import dev.wakeel.grpc.Errors
import dev.wakeel.grpc.toProto
import dev.wakeel.proto.ClaimOfferRequest
import dev.wakeel.proto.JoinWaitlistRequest
import dev.wakeel.proto.OfferView
import dev.wakeel.proto.RemoveWaitlistRequest
import dev.wakeel.proto.WaitlistEntries
import dev.wakeel.proto.WaitlistEntry
import dev.wakeel.proto.WaitlistGrpcKt
import dev.wakeel.scheduling.BookingEngine
import dev.wakeel.scheduling.Calendar
import dev.wakeel.scheduling.Clients
import dev.wakeel.scheduling.SlotFinder
import dev.wakeel.security.TokenInterceptor
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeParseException

@Singleton
class WaitlistService(private val dsl: DSLContext, private val offers: Offers, private val clock: Clock) : WaitlistGrpcKt.WaitlistCoroutineImplBase() {
    private fun biz() = Calendar.business(dsl, TokenInterceptor.identity().business())

    override suspend fun join(request: JoinWaitlistRequest): WaitlistEntry {
        val b = biz()
        val svc = Calendar.service(dsl, b.id, request.serviceId)
        val day = try { LocalDate.parse(request.date.trim()) } catch (_: DateTimeParseException) { throw Errors.invalid("Dates look like 2027-01-14") }
        val today = LocalDate.now(clock.withZone(b.zone))
        if (day.isBefore(today) || day.isAfter(today.plusDays(60))) throw Errors.invalid("The waitlist takes days from today up to 60 days ahead")
        val name = request.clientName.trim().also { if (it.isEmpty() || it.length > 120) throw Errors.invalid("Please give the client's name") }
        val email = BookingEngine.normaliseEmail(request.clientEmail)
        val id = dsl.transactionResult { cfg ->
            val tx = DSL.using(cfg)
            val client = Clients.upsert(tx, b.id, name, email)
            val existing = tx.selectFrom(WAITLIST_ENTRIES).where(
                WAITLIST_ENTRIES.BUSINESS_ID.eq(b.id).and(WAITLIST_ENTRIES.SERVICE_ID.eq(svc.id)).and(WAITLIST_ENTRIES.CLIENT_ID.eq(client))
                    .and(WAITLIST_ENTRIES.DAY.eq(day)).and(WAITLIST_ENTRIES.STATUS.`in`("waiting", "offered")),
            ).fetchOne()
            existing?.id ?: tx.insertInto(WAITLIST_ENTRIES).set(WAITLIST_ENTRIES.BUSINESS_ID, b.id).set(WAITLIST_ENTRIES.SERVICE_ID, svc.id)
                .set(WAITLIST_ENTRIES.CLIENT_ID, client).set(WAITLIST_ENTRIES.DAY, day).returning(WAITLIST_ENTRIES.ID).fetchOne()!!.id
        }
        return entries(b.id).first { it.id == id.toString() }
    }

    override suspend fun viewOffer(request: ClaimOfferRequest): OfferView = offers.view(biz(), request.token).toView(biz())

    override suspend fun claimOffer(request: ClaimOfferRequest): OfferView {
        val b = biz()
        return offers.claim(b, request.token).toView(b)
    }

    override suspend fun list(request: Empty): WaitlistEntries = WaitlistEntries.newBuilder().addAllEntries(entries(biz().id)).build()

    override suspend fun remove(request: RemoveWaitlistRequest): WaitlistEntry {
        val b = biz()
        val id = Calendar.uuid(request.id, "That entry")
        val n = dsl.update(WAITLIST_ENTRIES).set(WAITLIST_ENTRIES.STATUS, "removed")
            .where(WAITLIST_ENTRIES.BUSINESS_ID.eq(b.id).and(WAITLIST_ENTRIES.ID.eq(id)).and(WAITLIST_ENTRIES.STATUS.eq("waiting"))).execute()
        if (n == 0) throw Errors.failed("Only someone still waiting can be removed")
        return entries(b.id, includeDone = true).first { it.id == id.toString() }
    }

    private fun entries(businessId: java.util.UUID, includeDone: Boolean = false): List<WaitlistEntry> {
        val rows = dsl.select(WAITLIST_ENTRIES.asterisk(), SERVICES.NAME, CLIENTS.NAME, CLIENTS.EMAIL)
            .from(WAITLIST_ENTRIES)
            .join(SERVICES).on(SERVICES.ID.eq(WAITLIST_ENTRIES.SERVICE_ID))
            .join(CLIENTS).on(CLIENTS.ID.eq(WAITLIST_ENTRIES.CLIENT_ID))
            .where(WAITLIST_ENTRIES.BUSINESS_ID.eq(businessId))
            .and(if (includeDone) DSL.trueCondition() else WAITLIST_ENTRIES.DAY.ge(LocalDate.now(clock).minusDays(1)))
            .orderBy(WAITLIST_ENTRIES.DAY, WAITLIST_ENTRIES.CREATED_AT, WAITLIST_ENTRIES.ID)
            .fetch()
        val position = mutableMapOf<Pair<Any, Any>, Int>()
        return rows.map { r ->
            val e = r.into(WAITLIST_ENTRIES)
            val pos = if (e.status == "waiting" || e.status == "offered") position.merge(e.serviceId to e.day, 1, Int::plus)!! else 0
            entry(e, r.get(SERVICES.NAME), r.get(CLIENTS.NAME), r.get(CLIENTS.EMAIL), pos)
        }
    }

    private fun entry(e: WaitlistEntriesRecord, service: String, name: String, email: String, position: Int) = WaitlistEntry.newBuilder()
        .setId(e.id.toString()).setServiceId(e.serviceId.toString()).setServiceName(service).setDate(e.day.toString())
        .setClientName(name).setClientEmail(email).setStatus(e.status).setPosition(position).setCreatedAt(e.createdAt.toInstant().toProto()).build()

    private fun OfferState.toView(b: dev.wakeel.scheduling.Biz): OfferView = OfferView.newBuilder()
        .setStatus(status).setServiceName(serviceName).setLocalTime(SlotFinder.localLabel(start, b.zone)).setExpiresAt(expiresAt.toProto())
        .apply { this@toView.booking?.let { setBooking(it.toProto(b.zone)) } }.build()
}

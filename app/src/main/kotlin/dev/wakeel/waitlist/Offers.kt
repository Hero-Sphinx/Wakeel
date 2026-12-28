package dev.wakeel.waitlist

import dev.wakeel.config.WakeelConfig
import dev.wakeel.db.jooq.Tables.CLIENTS
import dev.wakeel.db.jooq.Tables.SERVICES
import dev.wakeel.db.jooq.Tables.WAITLIST_ENTRIES
import dev.wakeel.db.jooq.Tables.WAITLIST_OFFERS
import dev.wakeel.grpc.Errors
import dev.wakeel.notify.Outbox
import dev.wakeel.scheduling.BookingEngine
import dev.wakeel.scheduling.BookingView
import dev.wakeel.scheduling.Biz
import dev.wakeel.scheduling.Calendar
import dev.wakeel.scheduling.FreedSlot
import dev.wakeel.scheduling.SlotFinder
import io.grpc.Status
import io.grpc.StatusRuntimeException
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.HexFormat

data class OfferState(val status: String, val serviceName: String, val start: Instant, val expiresAt: Instant, val booking: BookingView?)

/**
 * A freed slot goes to the waitlist one client at a time, in the order they joined, by an emailed
 * link that expires. Until someone claims it the slot stays open to anyone, so a claim can find it
 * taken; that client keeps their place in line.
 */
@Singleton
class Offers(private val dsl: DSLContext, private val clock: Clock, private val config: WakeelConfig, private val engine: BookingEngine) {
    private val log = LoggerFactory.getLogger(Offers::class.java)
    private val random = SecureRandom()

    /** Offers a freed slot to the next waiting client. Best effort: a failure here never undoes the cancellation. */
    fun offerFreedSlot(slot: FreedSlot) {
        try {
            offer(slot)
        } catch (e: Exception) {
            log.error("waitlist offer failed for {}", slot, e)
        }
    }

    private fun offer(slot: FreedSlot) {
        val biz = Calendar.business(dsl, slot.businessId)
        val now = clock.instant()
        val lastChance = slot.start.minus(Duration.ofMinutes(biz.minNoticeMinutes.toLong()))
        if (!lastChance.isAfter(now.plus(Duration.ofMinutes(5)))) return
        dsl.transaction { cfg ->
            val tx = DSL.using(cfg)
            val alreadyOffered = tx.fetchExists(
                tx.selectOne().from(WAITLIST_OFFERS).where(
                    WAITLIST_OFFERS.BUSINESS_ID.eq(biz.id)
                        .and(WAITLIST_OFFERS.STAFF_ID.eq(slot.staffId))
                        .and(WAITLIST_OFFERS.STARTS_AT.eq(slot.start.atOffset(ZoneOffset.UTC)))
                        .and(WAITLIST_OFFERS.STATUS.eq("open")),
                ),
            )
            if (alreadyOffered) return@transaction
            val day = slot.start.atZone(biz.zone).toLocalDate()
            val entry = tx.selectFrom(WAITLIST_ENTRIES)
                .where(WAITLIST_ENTRIES.BUSINESS_ID.eq(biz.id))
                .and(WAITLIST_ENTRIES.SERVICE_ID.eq(slot.serviceId))
                .and(WAITLIST_ENTRIES.DAY.eq(day))
                .and(WAITLIST_ENTRIES.STATUS.eq("waiting"))
                .orderBy(WAITLIST_ENTRIES.CREATED_AT, WAITLIST_ENTRIES.ID)
                .limit(1).forUpdate().skipLocked().fetchOne() ?: return@transaction
            val token = ByteArray(24).also { random.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
            val expires = minOf(now.plus(Duration.ofMinutes(config.offerMinutes)), lastChance)
            tx.insertInto(WAITLIST_OFFERS)
                .set(WAITLIST_OFFERS.BUSINESS_ID, biz.id)
                .set(WAITLIST_OFFERS.ENTRY_ID, entry.id)
                .set(WAITLIST_OFFERS.TOKEN_HASH, hash(token))
                .set(WAITLIST_OFFERS.STAFF_ID, slot.staffId)
                .set(WAITLIST_OFFERS.STARTS_AT, slot.start.atOffset(ZoneOffset.UTC))
                .set(WAITLIST_OFFERS.ENDS_AT, slot.end.atOffset(ZoneOffset.UTC))
                .set(WAITLIST_OFFERS.EXPIRES_AT, expires.atOffset(ZoneOffset.UTC))
                .execute()
            entry.status = "offered"
            entry.store()
            val client = tx.selectFrom(CLIENTS).where(CLIENTS.ID.eq(entry.clientId)).fetchOne()!!
            val service = tx.select(SERVICES.NAME).from(SERVICES).where(SERVICES.ID.eq(slot.serviceId)).fetchOne()!!.value1()
            Outbox.enqueue(
                tx, biz.id, client.email, "A $service slot opened at ${biz.name}",
                """
                Assalaamu alaykum ${client.name},

                A $service slot just opened on ${SlotFinder.localLabel(slot.start, biz.zone)}.
                It's yours if you claim it by ${SlotFinder.localLabel(expires, biz.zone)}:
                ${config.baseUrl}/offer/${biz.slug}/$token

                If you don't want it, do nothing and it goes to the next person.
                """.trimIndent(),
            )
        }
    }

    /** Expires offers whose time ran out and passes each slot to the next person in line. */
    fun expireDue(): Int {
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        val freed = dsl.transactionResult { cfg ->
            val tx = DSL.using(cfg)
            val due = tx.selectFrom(WAITLIST_OFFERS)
                .where(WAITLIST_OFFERS.STATUS.eq("open").and(WAITLIST_OFFERS.EXPIRES_AT.le(now)))
                .forUpdate().skipLocked().fetch()
            due.map { o ->
                o.status = "expired"
                o.store()
                tx.update(WAITLIST_ENTRIES).set(WAITLIST_ENTRIES.STATUS, "expired").where(WAITLIST_ENTRIES.ID.eq(o.entryId)).execute()
                val serviceId = tx.select(WAITLIST_ENTRIES.SERVICE_ID).from(WAITLIST_ENTRIES).where(WAITLIST_ENTRIES.ID.eq(o.entryId)).fetchOne()!!.value1()
                FreedSlot(o.businessId, serviceId, o.staffId, o.startsAt.toInstant(), o.endsAt.toInstant())
            }
        }
        freed.forEach { offerFreedSlot(it) }
        return freed.size
    }

    fun view(biz: Biz, token: String): OfferState {
        val o = find(dsl, biz, token)
        val entry = dsl.selectFrom(WAITLIST_ENTRIES).where(WAITLIST_ENTRIES.ID.eq(o.entryId)).fetchOne()!!
        val service = dsl.select(SERVICES.NAME).from(SERVICES).where(SERVICES.ID.eq(entry.serviceId)).fetchOne()!!.value1()
        val status = if (o.status == "open" && !o.expiresAt.toInstant().isAfter(clock.instant())) "expired" else o.status
        val booking = o.bookingId?.let { id -> engine.list(biz, o.startsAt.toInstant(), o.startsAt.toInstant().plusSeconds(1)).firstOrNull { it.id == id } }
        return OfferState(status, service, o.startsAt.toInstant(), o.expiresAt.toInstant(), booking)
    }

    /** Books the offered slot for the waitlisted client. Claiming twice returns the same booking. */
    fun claim(biz: Biz, token: String): OfferState {
        val o = find(dsl, biz, token)
        when {
            o.status == "claimed" -> return view(biz, token)
            o.status != "open" -> throw Errors.failed(if (o.status == "taken") "Sorry, someone else booked that slot first." else "Sorry, this offer has expired.")
            !o.expiresAt.toInstant().isAfter(clock.instant()) -> throw Errors.failed("Sorry, this offer has expired.")
        }
        val entry = dsl.selectFrom(WAITLIST_ENTRIES).where(WAITLIST_ENTRIES.ID.eq(o.entryId)).fetchOne()!!
        val client = dsl.selectFrom(CLIENTS).where(CLIENTS.ID.eq(entry.clientId)).fetchOne()!!
        val booking = try {
            engine.book(biz, entry.serviceId.toString(), o.staffId.toString(), o.startsAt.toInstant(), client.name, client.email, "offer:${o.id}")
        } catch (e: StatusRuntimeException) {
            if (e.status.code == Status.Code.FAILED_PRECONDITION || e.status.code == Status.Code.ALREADY_EXISTS) {
                dsl.transaction { cfg ->
                    val tx = DSL.using(cfg)
                    tx.update(WAITLIST_OFFERS).set(WAITLIST_OFFERS.STATUS, "taken").where(WAITLIST_OFFERS.ID.eq(o.id).and(WAITLIST_OFFERS.STATUS.eq("open"))).execute()
                    // They keep their place in line for the next slot that frees up.
                    tx.update(WAITLIST_ENTRIES).set(WAITLIST_ENTRIES.STATUS, "waiting").where(WAITLIST_ENTRIES.ID.eq(entry.id).and(WAITLIST_ENTRIES.STATUS.eq("offered"))).execute()
                }
                throw Errors.failed("Sorry, someone else booked that slot first. You're still on the waitlist.")
            }
            throw e
        }
        dsl.transaction { cfg ->
            val tx = DSL.using(cfg)
            tx.update(WAITLIST_OFFERS).set(WAITLIST_OFFERS.STATUS, "claimed").set(WAITLIST_OFFERS.BOOKING_ID, booking.id).where(WAITLIST_OFFERS.ID.eq(o.id)).execute()
            tx.update(WAITLIST_ENTRIES).set(WAITLIST_ENTRIES.STATUS, "booked").where(WAITLIST_ENTRIES.ID.eq(entry.id)).execute()
        }
        return OfferState("claimed", booking.serviceName, booking.start, o.expiresAt.toInstant(), booking)
    }

    private fun find(tx: DSLContext, biz: Biz, token: String) =
        tx.selectFrom(WAITLIST_OFFERS)
            .where(WAITLIST_OFFERS.BUSINESS_ID.eq(biz.id).and(WAITLIST_OFFERS.TOKEN_HASH.eq(hash(token.trim()))))
            .fetchOne() ?: throw Errors.notFound("That offer link isn't valid")

    companion object {
        fun hash(token: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))
    }

}

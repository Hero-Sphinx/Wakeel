package dev.wakeel.scheduling

import dev.wakeel.db.jooq.Tables.BOOKINGS
import dev.wakeel.db.jooq.Tables.BUSINESSES
import dev.wakeel.db.jooq.Tables.OPENING_HOURS
import dev.wakeel.db.jooq.Tables.SERVICES
import dev.wakeel.db.jooq.Tables.STAFF
import dev.wakeel.db.jooq.Tables.STAFF_SERVICES
import dev.wakeel.grpc.Errors
import org.jooq.DSLContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

data class Biz(
    val id: UUID,
    val slug: String,
    val name: String,
    val zone: ZoneId,
    val cancelWindowHours: Int,
    val lateFeeCents: Int,
    val stepMinutes: Int,
    val minNoticeMinutes: Int,
)

data class Svc(val id: UUID, val name: String, val durationMinutes: Int, val priceCents: Int, val active: Boolean, val staffIds: List<UUID>)

/** Reads a business's calendar. Every query is filtered by the business id it is given. */
object Calendar {
    fun business(dsl: DSLContext, id: UUID): Biz =
        dsl.selectFrom(BUSINESSES).where(BUSINESSES.ID.eq(id)).fetchOne()?.let {
            Biz(it.id, it.slug, it.name, ZoneId.of(it.timeZone), it.cancelWindowHours, it.lateCancelFeeCents, it.slotStepMinutes, it.minNoticeMinutes)
        } ?: throw Errors.notFound("Business not found")

    fun services(dsl: DSLContext, businessId: UUID, activeOnly: Boolean = true): List<Svc> {
        val links = dsl.select(STAFF_SERVICES.SERVICE_ID, STAFF_SERVICES.STAFF_ID)
            .from(STAFF_SERVICES).join(STAFF).on(STAFF.ID.eq(STAFF_SERVICES.STAFF_ID))
            .where(STAFF_SERVICES.BUSINESS_ID.eq(businessId).and(STAFF.ACTIVE.isTrue))
            .fetch().groupBy({ it.value1() }, { it.value2() })
        return dsl.selectFrom(SERVICES)
            .where(SERVICES.BUSINESS_ID.eq(businessId)).and(if (activeOnly) SERVICES.ACTIVE.isTrue else SERVICES.ACTIVE.isNotNull)
            .orderBy(SERVICES.NAME)
            .fetch { Svc(it.id, it.name, it.durationMinutes, it.priceCents, it.active, links[it.id].orEmpty().sorted()) }
    }

    fun service(dsl: DSLContext, businessId: UUID, serviceId: String): Svc {
        val id = uuid(serviceId, "That service")
        return services(dsl, businessId).firstOrNull { it.id == id } ?: throw Errors.notFound("That service isn't offered here")
    }

    fun staffNames(dsl: DSLContext, businessId: UUID): Map<UUID, String> =
        dsl.select(STAFF.ID, STAFF.NAME).from(STAFF).where(STAFF.BUSINESS_ID.eq(businessId).and(STAFF.ACTIVE.isTrue))
            .orderBy(STAFF.NAME).fetch().associate { it.value1() to it.value2() }

    fun hours(dsl: DSLContext, businessId: UUID): List<Stretch> =
        dsl.selectFrom(OPENING_HOURS).where(OPENING_HOURS.BUSINESS_ID.eq(businessId))
            .orderBy(OPENING_HOURS.WEEKDAY, OPENING_HOURS.OPENS)
            .fetch { Stretch(it.weekday, it.opens, it.closes) }

    /** Booked time for these staff between two instants, optionally ignoring one booking. */
    fun busy(dsl: DSLContext, businessId: UUID, staff: Collection<UUID>, from: Instant, to: Instant, ignore: UUID? = null): List<Busy> =
        dsl.select(BOOKINGS.STAFF_ID, BOOKINGS.STARTS_AT, BOOKINGS.ENDS_AT).from(BOOKINGS)
            .where(BOOKINGS.BUSINESS_ID.eq(businessId))
            .and(BOOKINGS.STATUS.eq("booked"))
            .and(BOOKINGS.STAFF_ID.`in`(staff))
            .and(BOOKINGS.STARTS_AT.lt(to.atOffset(ZoneOffset.UTC)))
            .and(BOOKINGS.ENDS_AT.gt(from.atOffset(ZoneOffset.UTC)))
            .apply { if (ignore != null) and(BOOKINGS.ID.ne(ignore)) }
            .fetch { Busy(it.value1(), it.value2().toInstant(), it.value3().toInstant()) }

    /** Open slots for a service, enforcing hours, step, notice and existing bookings. */
    fun openSlots(
        dsl: DSLContext,
        biz: Biz,
        svc: Svc,
        from: LocalDate,
        days: Int,
        staff: List<UUID>,
        now: Instant,
        afterTime: LocalTime? = null,
        ignore: UUID? = null,
    ): List<OpenSlot> {
        val rules = SlotRules(biz.zone, svc.durationMinutes, biz.stepMinutes, biz.minNoticeMinutes, hours(dsl, biz.id))
        val windowStart = from.minusDays(1).atStartOfDay(biz.zone).toInstant()
        val windowEnd = from.plusDays(days.toLong() + 1).atStartOfDay(biz.zone).toInstant()
        val busy = busy(dsl, biz.id, staff, windowStart, windowEnd, ignore)
        return SlotFinder.find(rules, from, days, staff, busy, now, afterTime)
    }

    fun uuid(value: String, what: String): UUID =
        runCatching { UUID.fromString(value.trim()) }.getOrNull() ?: throw Errors.invalid("$what wasn't recognised")
}

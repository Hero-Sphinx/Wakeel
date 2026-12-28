package dev.wakeel.owner

import dev.wakeel.db.jooq.Tables.APPROVALS
import dev.wakeel.db.jooq.Tables.AUDIT_LOG
import dev.wakeel.db.jooq.Tables.BOOKINGS
import dev.wakeel.db.jooq.Tables.BUSINESSES
import dev.wakeel.db.jooq.Tables.NOTIFICATIONS
import dev.wakeel.db.jooq.Tables.WAITLIST_ENTRIES
import dev.wakeel.grpc.Errors
import dev.wakeel.grpc.toProto
import dev.wakeel.proto.AuditEntry
import dev.wakeel.proto.AuditList
import dev.wakeel.proto.DailySummary
import dev.wakeel.proto.DailySummaryRequest
import dev.wakeel.proto.DirectoryGrpcKt
import dev.wakeel.proto.ListAuditRequest
import dev.wakeel.proto.ListNotificationsRequest
import dev.wakeel.proto.Notification
import dev.wakeel.proto.NotificationList
import dev.wakeel.proto.NotifyGrpcKt
import dev.wakeel.proto.OwnerGrpcKt
import dev.wakeel.proto.ResolveRequest
import dev.wakeel.proto.ResolvedBusiness
import dev.wakeel.scheduling.BookingEngine
import dev.wakeel.scheduling.Calendar
import dev.wakeel.scheduling.SlotFinder
import dev.wakeel.security.TokenInterceptor
import jakarta.inject.Singleton
import org.jooq.DSLContext
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

@Singleton
class OwnerService(private val dsl: DSLContext, private val engine: BookingEngine, private val clock: Clock) : OwnerGrpcKt.OwnerCoroutineImplBase() {
    override suspend fun audit(request: ListAuditRequest): AuditList {
        val businessId = TokenInterceptor.identity().business()
        val rows = dsl.selectFrom(AUDIT_LOG).where(AUDIT_LOG.BUSINESS_ID.eq(businessId))
            .orderBy(AUDIT_LOG.AT.desc()).limit(request.limit.coerceIn(1, 500)).fetch()
        return AuditList.newBuilder().addAllEntries(rows.map {
            AuditEntry.newBuilder().setId(it.id.toString()).setActor(it.actor).setAction(it.action).setDetail(it.detail.data())
                .setOutcome(it.outcome).setAt(it.at.toInstant().toProto()).build()
        }).build()
    }

    /** Today at a glance, from the calendar itself: no model involved. */
    override suspend fun summary(request: DailySummaryRequest): DailySummary {
        val b = Calendar.business(dsl, TokenInterceptor.identity().business())
        val date = if (request.date.isBlank()) LocalDate.now(clock.withZone(b.zone))
        else try { LocalDate.parse(request.date.trim()) } catch (_: DateTimeParseException) { throw Errors.invalid("Dates look like 2027-01-14") }
        val bookings = engine.list(b, date.atStartOfDay(b.zone).toInstant(), date.plusDays(1).atStartOfDay(b.zone).toInstant()).filter { it.status == "booked" }
        val since = clock.instant().minus(Duration.ofDays(1)).atOffset(ZoneOffset.UTC)
        fun count(cond: org.jooq.Condition) = dsl.fetchCount(BOOKINGS, BOOKINGS.BUSINESS_ID.eq(b.id).and(cond))
        val made = count(BOOKINGS.CREATED_AT.ge(since))
        val cancelled = count(BOOKINGS.CANCELLED_AT.ge(since))
        val moved = count(BOOKINGS.RESCHEDULED_AT.ge(since))
        val pending = dsl.fetchCount(APPROVALS, APPROVALS.BUSINESS_ID.eq(b.id).and(APPROVALS.STATUS.eq("pending")))
        val waiting = dsl.fetchCount(
            WAITLIST_ENTRIES,
            WAITLIST_ENTRIES.BUSINESS_ID.eq(b.id).and(WAITLIST_ENTRIES.STATUS.`in`("waiting", "offered")).and(WAITLIST_ENTRIES.DAY.ge(LocalDate.now(clock.withZone(b.zone)))),
        )
        val first = bookings.firstOrNull()
        val firstText = first?.let { "${SlotFinder.localLabel(it.start, b.zone).substringAfter(", ")} (${it.serviceName} with ${it.staffName})" }.orEmpty()
        val text = buildString {
            append(if (bookings.isEmpty()) "No appointments" else "${bookings.size} appointment${if (bookings.size == 1) "" else "s"}")
            append(" on ${date.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }} ${date.dayOfMonth} ${date.month.name.lowercase().replaceFirstChar { it.uppercase() }}")
            if (first != null) append(", the first at $firstText")
            append(". In the last day: $made new, $cancelled cancelled, $moved moved.")
            if (pending > 0) append(" $pending decision${if (pending == 1) "" else "s"} waiting for you.")
            if (waiting > 0) append(" $waiting on the waitlist.")
        }
        return DailySummary.newBuilder().setDate(date.toString()).setBookings(bookings.size).setBookedToday(made).setCancelledToday(cancelled)
            .setRescheduledToday(moved).setPendingApprovals(pending).setWaiting(waiting).setFirstAppointment(firstText).setText(text).build()
    }
}

@Singleton
class NotifyService(private val dsl: DSLContext) : NotifyGrpcKt.NotifyCoroutineImplBase() {
    override suspend fun list(request: ListNotificationsRequest): NotificationList {
        val businessId = TokenInterceptor.identity().business()
        val rows = dsl.selectFrom(NOTIFICATIONS).where(NOTIFICATIONS.BUSINESS_ID.eq(businessId))
            .orderBy(NOTIFICATIONS.CREATED_AT.desc()).limit(request.limit.coerceIn(1, 200)).fetch()
        return NotificationList.newBuilder().addAllNotifications(rows.map {
            Notification.newBuilder().setId(it.id.toString()).setTo(it.toEmail).setSubject(it.subject).setBody(it.body)
                .setStatus(it.status).setCreatedAt(it.createdAt.toInstant().toProto()).build()
        }).build()
    }
}

/** Public slug to business. Returns nothing private. */
@Singleton
class DirectoryService(private val dsl: DSLContext) : DirectoryGrpcKt.DirectoryCoroutineImplBase() {
    override suspend fun resolve(request: ResolveRequest): ResolvedBusiness {
        val slug = request.slug.trim().lowercase()
        if (!slug.matches(Regex("^[a-z0-9-]{3,60}$"))) throw Errors.notFound("No business here")
        val b = dsl.selectFrom(BUSINESSES).where(BUSINESSES.SLUG.eq(slug)).fetchOne() ?: throw Errors.notFound("No business here")
        return ResolvedBusiness.newBuilder().setBusinessId(b.id.toString()).setName(b.name).setSlug(b.slug).build()
    }
}

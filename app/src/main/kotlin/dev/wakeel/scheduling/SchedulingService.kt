package dev.wakeel.scheduling

import com.google.protobuf.Empty
import dev.wakeel.db.jooq.Tables.OPENING_HOURS
import dev.wakeel.db.jooq.Tables.SERVICES
import dev.wakeel.db.jooq.Tables.STAFF_SERVICES
import dev.wakeel.grpc.Errors
import dev.wakeel.grpc.toInstant
import dev.wakeel.grpc.toProto
import dev.wakeel.proto.Booking
import dev.wakeel.proto.BookingList
import dev.wakeel.proto.BookingRef
import dev.wakeel.proto.BookRequest
import dev.wakeel.proto.Business
import dev.wakeel.proto.CancelRequest
import dev.wakeel.proto.CancelResult
import dev.wakeel.proto.FindSlotsRequest
import dev.wakeel.proto.HoursList
import dev.wakeel.proto.ListBookingsRequest
import dev.wakeel.proto.OpeningHours
import dev.wakeel.proto.OwnerCancelRequest
import dev.wakeel.proto.RescheduleRequest
import dev.wakeel.proto.SaveServiceRequest
import dev.wakeel.proto.SchedulingGrpcKt
import dev.wakeel.proto.Service
import dev.wakeel.proto.ServiceList
import dev.wakeel.proto.Slot
import dev.wakeel.proto.SlotList
import dev.wakeel.proto.Staff
import dev.wakeel.proto.StaffList
import dev.wakeel.security.TokenInterceptor
import dev.wakeel.waitlist.Offers
import jakarta.inject.Singleton
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeParseException

/** The calendar as a gRPC service. The business is always the one in the verified call token. */
@Singleton
class SchedulingService(
    private val dsl: DSLContext,
    private val engine: BookingEngine,
    private val offers: Offers,
    private val clock: Clock,
) : SchedulingGrpcKt.SchedulingCoroutineImplBase() {

    private fun biz(): Biz = Calendar.business(dsl, TokenInterceptor.identity().business())

    override suspend fun getBusiness(request: Empty): Business {
        val b = biz()
        return Business.newBuilder().setName(b.name).setSlug(b.slug).setTimeZone(b.zone.id)
            .setCancelWindowHours(b.cancelWindowHours).setLateCancelFeeCents(b.lateFeeCents).build()
    }

    override suspend fun listServices(request: Empty): ServiceList {
        val owner = TokenInterceptor.identity().scopes.contains(dev.wakeel.security.Scope.OWNER)
        val list = Calendar.services(dsl, biz().id, activeOnly = !owner).map { it.toProto() }
        return ServiceList.newBuilder().addAllServices(list).build()
    }

    override suspend fun listStaff(request: Empty): StaffList =
        StaffList.newBuilder().addAllStaff(Calendar.staffNames(dsl, biz().id).map { (id, name) -> Staff.newBuilder().setId(id.toString()).setName(name).build() }).build()

    override suspend fun listHours(request: Empty): HoursList = hoursProto(biz())

    override suspend fun findSlots(request: FindSlotsRequest): SlotList {
        val b = biz()
        val svc = Calendar.service(dsl, b.id, request.serviceId)
        val from = date(request.fromDate) ?: LocalDate.now(clock.withZone(b.zone))
        val today = LocalDate.now(clock.withZone(b.zone))
        val days = request.days.coerceIn(1, 14)
        val staff = if (request.hasStaffId() && request.staffId.isNotBlank()) {
            val id = Calendar.uuid(request.staffId, "That staff member")
            if (id !in svc.staffIds) throw Errors.failed("That staff member doesn't do ${svc.name}")
            listOf(id)
        } else svc.staffIds
        val after = if (request.hasAfterTime() && request.afterTime.isNotBlank()) time(request.afterTime) else null
        val names = Calendar.staffNames(dsl, b.id)
        val slots = if (from.isBefore(today) || staff.isEmpty()) emptyList()
        else Calendar.openSlots(dsl, b, svc, from, days, staff, clock.instant(), after)
        val note = when {
            from.isBefore(today) -> "That date has passed."
            staff.isEmpty() -> "Nobody does ${svc.name} at the moment."
            slots.isEmpty() -> "Nothing is open for ${svc.name} in those days. The client could join the waitlist."
            else -> ""
        }
        return SlotList.newBuilder()
            .setTimeZone(b.zone.id)
            .setNote(note)
            .addAllSlots(slots.take(60).map {
                Slot.newBuilder().setStaffId(it.staffId.toString()).setStaffName(names[it.staffId].orEmpty())
                    .setStartsAt(it.start.toProto()).setEndsAt(it.end.toProto())
                    .setLocalTime(SlotFinder.localLabel(it.start, b.zone)).build()
            })
            .build()
    }

    override suspend fun book(request: BookRequest): Booking {
        val b = biz()
        if (!request.hasStartsAt()) throw Errors.invalid("Missing start time")
        return engine.book(b, request.serviceId, request.staffId, request.startsAt.toInstant(), request.clientName, request.clientEmail, request.idempotencyKey)
            .toProto(b.zone)
    }

    override suspend fun getBooking(request: BookingRef): Booking {
        val b = biz()
        return engine.find(b, request.code, request.clientEmail).toProto(b.zone)
    }

    override suspend fun reschedule(request: RescheduleRequest): Booking {
        val b = biz()
        if (!request.hasNewStartsAt()) throw Errors.invalid("Missing the new time")
        val (booking, freed) = engine.reschedule(b, request.code, request.clientEmail, request.newStartsAt.toInstant(), request.newStaffId.takeIf { request.hasNewStaffId() })
        freed?.let(offers::offerFreedSlot)
        return booking.toProto(b.zone)
    }

    override suspend fun cancel(request: CancelRequest): CancelResult {
        val b = biz()
        val out = engine.cancel(b, request.code, request.clientEmail, null, request.reason, TokenInterceptor.identity().actor)
        out.freed?.let(offers::offerFreedSlot)
        return CancelResult.newBuilder().setBooking(out.booking.toProto(b.zone)).setLate(out.late).setApprovalId(out.approvalId?.toString().orEmpty()).build()
    }

    override suspend fun listBookings(request: ListBookingsRequest): BookingList {
        val b = biz()
        val from = date(request.date) ?: LocalDate.now(clock.withZone(b.zone))
        val days = request.days.coerceIn(1, 31)
        val list = engine.list(b, from.atStartOfDay(b.zone).toInstant(), from.plusDays(days.toLong()).atStartOfDay(b.zone).toInstant())
        return BookingList.newBuilder().addAllBookings(list.map { it.toProto(b.zone) }).build()
    }

    override suspend fun ownerCancel(request: OwnerCancelRequest): Booking {
        val b = biz()
        val out = engine.cancel(b, null, null, Calendar.uuid(request.bookingId, "That booking"), request.reason, TokenInterceptor.identity().actor)
        out.freed?.let(offers::offerFreedSlot)
        return out.booking.toProto(b.zone)
    }

    override suspend fun saveService(request: SaveServiceRequest): Service {
        val b = biz()
        val name = request.name.trim()
        if (name.isEmpty() || name.length > 80) throw Errors.invalid("Give the service a name (up to 80 characters)")
        if (request.durationMinutes !in 5..480) throw Errors.invalid("A service lasts between 5 minutes and 8 hours")
        if (request.priceCents < 0) throw Errors.invalid("The price can't be negative")
        val staff = Calendar.staffNames(dsl, b.id).keys
        val chosen = request.staffIdsList.map { Calendar.uuid(it, "A staff member") }.toSet()
        if (!staff.containsAll(chosen)) throw Errors.invalid("Unknown staff member")
        val id = dsl.transactionResult { cfg ->
            val tx = DSL.using(cfg)
            val id = if (request.hasId() && request.id.isNotBlank()) {
                val id = Calendar.uuid(request.id, "That service")
                val n = tx.update(SERVICES).set(SERVICES.NAME, name).set(SERVICES.DURATION_MINUTES, request.durationMinutes)
                    .set(SERVICES.PRICE_CENTS, request.priceCents).set(SERVICES.ACTIVE, request.active)
                    .where(SERVICES.ID.eq(id).and(SERVICES.BUSINESS_ID.eq(b.id))).execute()
                if (n == 0) throw Errors.notFound("That service isn't here")
                id
            } else {
                tx.insertInto(SERVICES).set(SERVICES.BUSINESS_ID, b.id).set(SERVICES.NAME, name)
                    .set(SERVICES.DURATION_MINUTES, request.durationMinutes).set(SERVICES.PRICE_CENTS, request.priceCents)
                    .set(SERVICES.ACTIVE, request.active).returning(SERVICES.ID).fetchOne()!!.id
            }
            tx.deleteFrom(STAFF_SERVICES).where(STAFF_SERVICES.BUSINESS_ID.eq(b.id).and(STAFF_SERVICES.SERVICE_ID.eq(id))).execute()
            chosen.forEach { s ->
                tx.insertInto(STAFF_SERVICES).set(STAFF_SERVICES.BUSINESS_ID, b.id).set(STAFF_SERVICES.STAFF_ID, s).set(STAFF_SERVICES.SERVICE_ID, id).execute()
            }
            id
        }
        return Calendar.services(dsl, b.id, activeOnly = false).first { it.id == id }.toProto()
    }

    override suspend fun setHours(request: HoursList): HoursList {
        val b = biz()
        val rows = request.hoursList.map {
            if (it.weekday !in 1..7) throw Errors.invalid("Weekday must be 1 (Monday) to 7 (Sunday)")
            val opens = time(it.opens)
            val closes = time(it.closes)
            if (!closes.isAfter(opens)) throw Errors.invalid("Closing time must be after opening time on ${SlotFinder.weekdayName(it.weekday)}")
            Stretch(it.weekday, opens, closes)
        }
        rows.groupBy { it.weekday }.forEach { (day, list) ->
            list.sortedBy { it.opens }.zipWithNext().forEach { (a, c) ->
                if (c.opens < a.closes) throw Errors.invalid("Opening hours overlap on ${SlotFinder.weekdayName(day)}")
            }
        }
        dsl.transaction { cfg ->
            val tx = DSL.using(cfg)
            tx.deleteFrom(OPENING_HOURS).where(OPENING_HOURS.BUSINESS_ID.eq(b.id)).execute()
            rows.forEach { r ->
                tx.insertInto(OPENING_HOURS).set(OPENING_HOURS.BUSINESS_ID, b.id).set(OPENING_HOURS.WEEKDAY, r.weekday)
                    .set(OPENING_HOURS.OPENS, r.opens).set(OPENING_HOURS.CLOSES, r.closes).execute()
            }
        }
        return hoursProto(b)
    }

    private fun hoursProto(b: Biz) = HoursList.newBuilder().addAllHours(
        Calendar.hours(dsl, b.id).map { OpeningHours.newBuilder().setWeekday(it.weekday).setOpens(it.opens.toString()).setCloses(it.closes.toString()).build() },
    ).build()

    private fun Svc.toProto(): Service = Service.newBuilder().setId(id.toString()).setName(name).setDurationMinutes(durationMinutes)
        .setPriceCents(priceCents).setActive(active).addAllStaffIds(staffIds.map { it.toString() }).build()

    private fun date(s: String): LocalDate? =
        if (s.isBlank()) null else try { LocalDate.parse(s.trim()) } catch (_: DateTimeParseException) { throw Errors.invalid("Dates look like 2027-01-14") }

    private fun time(s: String): LocalTime =
        try { LocalTime.parse(s.trim()) } catch (_: DateTimeParseException) { throw Errors.invalid("Times look like 09:30") }

}

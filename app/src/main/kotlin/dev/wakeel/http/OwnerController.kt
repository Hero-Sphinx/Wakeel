package dev.wakeel.http

import com.google.protobuf.Empty
import com.google.protobuf.MessageOrBuilder
import com.google.protobuf.util.JsonFormat
import dev.wakeel.grpc.Stubs
import dev.wakeel.proto.DailySummaryRequest
import dev.wakeel.proto.DecideRequest
import dev.wakeel.proto.HoursList
import dev.wakeel.proto.ListApprovalsRequest
import dev.wakeel.proto.ListAuditRequest
import dev.wakeel.proto.ListBookingsRequest
import dev.wakeel.proto.ListNotificationsRequest
import dev.wakeel.proto.OpeningHours
import dev.wakeel.proto.OwnerCancelRequest
import dev.wakeel.proto.RemoveWaitlistRequest
import dev.wakeel.proto.SaveServiceRequest
import dev.wakeel.security.CallTokens
import dev.wakeel.security.Scope
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.util.UUID

@Serdeable
data class OwnerCancelBody(@field:Size(max = 300) val reason: String = "")

@Serdeable
data class DecideBody(
    val approve: Boolean,
    @field:Size(max = 300) val note: String = "",
    @field:Min(0) @field:Max(1_000_000) val amountCents: Int = 0,
)

@Serdeable
data class ServiceBody(
    @field:Size(max = 64) val id: String? = null,
    @field:NotBlank @field:Size(max = 80) val name: String,
    @field:Min(5) @field:Max(480) val durationMinutes: Int,
    @field:Min(0) @field:Max(1_000_000) val priceCents: Int,
    @field:Size(max = 50) val staffIds: List<String> = emptyList(),
    val active: Boolean = true,
)

@Serdeable
data class HoursRow(
    @field:Min(1) @field:Max(7) val weekday: Int,
    @field:Pattern(regexp = "^\\d{2}:\\d{2}$") val opens: String,
    @field:Pattern(regexp = "^\\d{2}:\\d{2}$") val closes: String,
)

@Serdeable
data class HoursBody(@field:Size(max = 50) val hours: List<@Valid HoursRow>)

/**
 * The owner dashboard's API. Every call goes to the services with a token for the signed-in
 * owner's business, taken from their session; nothing in the request can name another business.
 */
@Controller("/api/owner")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
open class OwnerController(private val stubs: Stubs, private val tokens: CallTokens) {
    private val printer = JsonFormat.printer().includingDefaultValueFields().omittingInsignificantWhitespace()

    private fun token(auth: Authentication): String {
        val business = UUID.fromString(auth.attributes["businessId"]?.toString() ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Please sign in again."))
        return tokens.issue(business, Scope.OWNER_ALL, "owner:${auth.name}")
    }

    private fun json(msg: MessageOrBuilder): HttpResponse<String> = HttpResponse.ok(printer.print(msg)).contentType(MediaType.APPLICATION_JSON_TYPE)

    @Get("/me")
    open fun me(auth: Authentication): HttpResponse<*> {
        val b = stubs.scheduling(token(auth)).getBusiness(Empty.getDefaultInstance())
        return HttpResponse.ok(mapOf("email" to auth.name, "name" to auth.attributes["name"], "business" to mapOf("name" to b.name, "slug" to b.slug, "timeZone" to b.timeZone)))
    }

    @Get("/summary{?date}")
    open fun summary(auth: Authentication, @QueryValue date: String?) =
        json(stubs.owner(token(auth)).summary(DailySummaryRequest.newBuilder().setDate(date.orEmpty()).build()))

    @Get("/bookings{?date,days}")
    open fun bookings(auth: Authentication, @QueryValue date: String?, @QueryValue days: Int?) =
        json(stubs.scheduling(token(auth)).listBookings(ListBookingsRequest.newBuilder().setDate(date.orEmpty()).setDays(days ?: 7).build()))

    @Post("/bookings/{id}/cancel")
    open fun cancel(auth: Authentication, id: String, @Valid @Body body: OwnerCancelBody) =
        json(stubs.scheduling(token(auth)).ownerCancel(OwnerCancelRequest.newBuilder().setBookingId(id).setReason(body.reason).build()))

    @Get("/approvals{?status}")
    open fun approvals(auth: Authentication, @QueryValue status: String?) =
        json(stubs.approvals(token(auth)).list(ListApprovalsRequest.newBuilder().setStatus(status.orEmpty()).build()))

    @Post("/approvals/{id}/decide")
    open fun decide(auth: Authentication, id: String, @Valid @Body body: DecideBody) =
        json(stubs.approvals(token(auth)).decide(DecideRequest.newBuilder().setApprovalId(id).setApprove(body.approve).setNote(body.note).setAmountCents(body.amountCents).build()))

    @Get("/waitlist")
    open fun waitlist(auth: Authentication) = json(stubs.waitlist(token(auth)).list(Empty.getDefaultInstance()))

    @Post("/waitlist/{id}/remove")
    open fun removeWaitlist(auth: Authentication, id: String) =
        json(stubs.waitlist(token(auth)).remove(RemoveWaitlistRequest.newBuilder().setId(id).build()))

    @Get("/activity")
    open fun activity(auth: Authentication) = json(stubs.owner(token(auth)).audit(ListAuditRequest.newBuilder().setLimit(100).build()))

    @Get("/notifications")
    open fun notifications(auth: Authentication) = json(stubs.notify(token(auth)).list(ListNotificationsRequest.newBuilder().setLimit(100).build()))

    @Get("/settings")
    open fun settings(auth: Authentication): HttpResponse<String> {
        val s = stubs.scheduling(token(auth))
        val parts = listOf(
            "business" to s.getBusiness(Empty.getDefaultInstance()),
            "services" to s.listServices(Empty.getDefaultInstance()),
            "staff" to s.listStaff(Empty.getDefaultInstance()),
            "hours" to s.listHours(Empty.getDefaultInstance()),
        )
        return HttpResponse.ok(parts.joinToString(",", "{", "}") { (k, v) -> "\"$k\":" + printer.print(v) }).contentType(MediaType.APPLICATION_JSON_TYPE)
    }

    @Post("/services")
    open fun saveService(auth: Authentication, @Valid @Body body: ServiceBody) = json(
        stubs.scheduling(token(auth)).saveService(
            SaveServiceRequest.newBuilder().apply { body.id?.let { setId(it) } }
                .setName(body.name.trim()).setDurationMinutes(body.durationMinutes).setPriceCents(body.priceCents)
                .addAllStaffIds(body.staffIds).setActive(body.active).build(),
        ),
    )

    @Put("/hours")
    open fun setHours(auth: Authentication, @Valid @Body body: HoursBody) = json(
        stubs.scheduling(token(auth)).setHours(
            HoursList.newBuilder().addAllHours(body.hours.map { OpeningHours.newBuilder().setWeekday(it.weekday).setOpens(it.opens).setCloses(it.closes).build() }).build(),
        ),
    )
}

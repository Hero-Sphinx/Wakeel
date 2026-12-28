package dev.wakeel.agent

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.google.protobuf.Empty
import dev.wakeel.grpc.Stubs
import dev.wakeel.grpc.toInstant
import dev.wakeel.grpc.toProto
import dev.wakeel.proto.BookRequest
import dev.wakeel.proto.Booking
import dev.wakeel.proto.BookingRef
import dev.wakeel.proto.CancelRequest
import dev.wakeel.proto.FindSlotsRequest
import dev.wakeel.proto.JoinWaitlistRequest
import dev.wakeel.proto.ProposeRequest
import dev.wakeel.proto.RescheduleRequest
import io.grpc.Status
import io.grpc.StatusRuntimeException
import jakarta.inject.Singleton
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import java.util.TreeMap

/** What a tool call runs with: the per-message call token and the keys that make retries safe. */
data class ToolContext(val token: String, val conversationId: String, val clientMessageId: String)

/**
 * The agent's tools. Each one is a gRPC call made with the agent's token, so the services enforce
 * the business, the scopes and the rules. A refusal comes back to the model as `{error}` to explain.
 */
@Singleton
class AgentTools(private val stubs: Stubs) {
    private val canonical = ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)

    val specs: List<ToolSpec> = listOf(
        spec("list_services", "List the services offered, with duration, price and who does each.", emptyMap()),
        spec(
            "find_slots", "Find open appointment times. Only ever offer times this returns.",
            mapOf(
                "service_id" to str("From list_services."),
                "date" to str("First day to search, YYYY-MM-DD in the business's time zone."),
                "days" to int("How many days to search, 1 to 14. Default 3."),
                "staff_id" to str("Only this staff member. Leave out for anyone."),
                "after_time" to str("Only times at or after this, HH:mm, e.g. 17:00 for after work."),
            ),
            listOf("service_id", "date"),
        ),
        spec(
            "book", "Book an appointment. Use a slot exactly as find_slots returned it, after the customer has confirmed it and given their name and email.",
            mapOf(
                "service_id" to str("From list_services."),
                "staff_id" to str("The slot's staff_id."),
                "starts_at" to str("The slot's starts_at, unchanged."),
                "client_name" to str("The customer's name."),
                "client_email" to str("The customer's email."),
            ),
            listOf("service_id", "staff_id", "starts_at", "client_name", "client_email"),
        ),
        spec(
            "find_booking", "Look up a booking by its 6-character code and the email it was made with.",
            mapOf("code" to str("Booking code."), "client_email" to str("The email on the booking.")),
            listOf("code", "client_email"),
        ),
        spec(
            "reschedule", "Move a booking to a new time from find_slots. The code stays the same.",
            mapOf(
                "code" to str("Booking code."), "client_email" to str("The email on the booking."),
                "new_starts_at" to str("The new slot's starts_at, unchanged."), "new_staff_id" to str("The new slot's staff_id."),
            ),
            listOf("code", "client_email", "new_starts_at"),
        ),
        spec(
            "cancel", "Cancel a booking after the customer has confirmed. Late cancellations may carry a fee the owner decides on.",
            mapOf("code" to str("Booking code."), "client_email" to str("The email on the booking."), "reason" to str("Why, in a few words.")),
            listOf("code", "client_email"),
        ),
        spec(
            "join_waitlist", "Put the customer on the waitlist for a service on a day with no suitable times. They get an email if a slot frees up.",
            mapOf(
                "service_id" to str("From list_services."), "date" to str("YYYY-MM-DD."),
                "client_name" to str("The customer's name."), "client_email" to str("The customer's email."),
            ),
            listOf("service_id", "date", "client_name", "client_email"),
        ),
        spec(
            "request_owner_decision", "Ask the owner to decide on a refund, a fee or a deposit. You can never grant these yourself.",
            mapOf(
                "booking_code" to str("Booking code."), "client_email" to str("The email on the booking."),
                "kind" to mapOf("type" to "string", "enum" to listOf("refund", "fee", "deposit")),
                "amount_cents" to int("The amount asked for, in cents; 0 if not said."),
                "reason" to str("What the customer said, briefly."),
            ),
            listOf("booking_code", "client_email", "kind", "reason"),
        ),
    )

    fun run(call: ToolCall, ctx: ToolContext): Map<String, Any?> = try {
        execute(call, ctx)
    } catch (e: StatusRuntimeException) {
        val msg = e.status.description ?: when (e.status.code) {
            Status.Code.PERMISSION_DENIED, Status.Code.UNAUTHENTICATED -> "Not allowed."
            else -> "That didn't work."
        }
        mapOf("error" to msg)
    } catch (e: IllegalArgumentException) {
        mapOf("error" to (e.message ?: "Invalid arguments."))
    }

    private fun execute(call: ToolCall, ctx: ToolContext): Map<String, Any?> {
        val a = call.args
        val s = stubs.scheduling(ctx.token)
        return when (call.name) {
            "list_services" -> {
                val staff = s.listStaff(Empty.getDefaultInstance()).staffList.associate { it.id to it.name }
                mapOf("services" to s.listServices(Empty.getDefaultInstance()).servicesList.filter { it.active }.map {
                    mapOf(
                        "service_id" to it.id, "name" to it.name, "minutes" to it.durationMinutes,
                        "price" to money(it.priceCents), "staff" to it.staffIdsList.map { id -> mapOf("staff_id" to id, "name" to staff[id]) },
                    )
                })
            }
            "find_slots" -> {
                val req = FindSlotsRequest.newBuilder().setServiceId(a.req("service_id")).setFromDate(a.req("date"))
                    .setDays((a["days"] as? Number)?.toInt()?.coerceIn(1, 14) ?: 3)
                a.opt("staff_id")?.let { req.setStaffId(it) }
                a.opt("after_time")?.let { req.setAfterTime(it) }
                val list = s.findSlots(req.build())
                mapOf(
                    "time_zone" to list.timeZone,
                    "note" to list.note.ifBlank { null },
                    "slots" to list.slotsList.take(12).map {
                        mapOf("staff_id" to it.staffId, "staff_name" to it.staffName, "starts_at" to it.startsAt.toInstant().toString(), "local_time" to it.localTime)
                    },
                    "more" to (list.slotsCount > 12),
                )
            }
            "book" -> booking(
                s.book(
                    BookRequest.newBuilder().setServiceId(a.req("service_id")).setStaffId(a.req("staff_id"))
                        .setStartsAt(instant(a.req("starts_at")).toProto()).setClientName(a.req("client_name")).setClientEmail(a.req("client_email"))
                        .setIdempotencyKey(key(ctx, call)).build(),
                ),
            )
            "find_booking" -> booking(s.getBooking(BookingRef.newBuilder().setCode(a.req("code").uppercase()).setClientEmail(a.req("client_email")).build()))
            "reschedule" -> {
                val req = RescheduleRequest.newBuilder().setCode(a.req("code").uppercase()).setClientEmail(a.req("client_email"))
                    .setNewStartsAt(instant(a.req("new_starts_at")).toProto())
                a.opt("new_staff_id")?.let { req.setNewStaffId(it) }
                booking(s.reschedule(req.build()))
            }
            "cancel" -> {
                val r = s.cancel(CancelRequest.newBuilder().setCode(a.req("code").uppercase()).setClientEmail(a.req("client_email")).setReason(a.opt("reason") ?: "").build())
                booking(r.booking) + mapOf("late" to r.late, "sent_to_owner" to r.approvalId.isNotBlank())
            }
            "join_waitlist" -> {
                val e = stubs.waitlist(ctx.token).join(
                    JoinWaitlistRequest.newBuilder().setServiceId(a.req("service_id")).setDate(a.req("date"))
                        .setClientName(a.req("client_name")).setClientEmail(a.req("client_email")).build(),
                )
                mapOf("service" to e.serviceName, "date" to e.date, "position" to e.position, "status" to e.status)
            }
            "request_owner_decision" -> {
                val p = stubs.approvals(ctx.token).propose(
                    ProposeRequest.newBuilder().setBookingCode(a.req("booking_code").uppercase()).setClientEmail(a.req("client_email"))
                        .setKind(a.req("kind")).setAmountCents((a["amount_cents"] as? Number)?.toInt() ?: 0).setReason(a.req("reason")).build(),
                )
                mapOf("sent_to_owner" to true, "kind" to p.kind, "status" to p.status)
            }
            else -> mapOf("error" to "Unknown tool ${call.name}.")
        }
    }

    /** The same message, tool and arguments always give the same key, so a retry never books twice. */
    fun key(ctx: ToolContext, call: ToolCall): String {
        val text = listOf(ctx.conversationId, ctx.clientMessageId, call.name, canonical.writeValueAsString(TreeMap(call.args))).joinToString("\u0000")
        return "chat:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray())).take(40)
    }

    private fun booking(b: Booking) = mapOf(
        "code" to b.code, "service" to b.serviceName, "with" to b.staffName, "when" to b.localTime,
        "starts_at" to b.startsAt.toInstant().toString(), "status" to b.status, "name" to b.clientName, "email" to b.clientEmail,
    )

    private fun money(cents: Int) = "$" + "%d.%02d".format(cents / 100, cents % 100)
    private fun instant(s: String): Instant = runCatching { Instant.parse(s) }.getOrElse { throw IllegalArgumentException("Use starts_at exactly as find_slots returned it.") }
    private fun Map<String, Any?>.req(k: String): String = (this[k]?.toString()?.trim()).takeUnless { it.isNullOrEmpty() } ?: throw IllegalArgumentException("Missing $k.")
    private fun Map<String, Any?>.opt(k: String): String? = this[k]?.toString()?.trim()?.ifEmpty { null }

    private fun str(d: String) = mapOf("type" to "string", "description" to d)
    private fun int(d: String) = mapOf("type" to "integer", "description" to d)
    private fun spec(name: String, d: String, props: Map<String, Any?>, required: List<String> = emptyList()) =
        ToolSpec(name, d, buildMap {
            put("type", "object")
            put("properties", props)
            if (required.isNotEmpty()) put("required", required)
        })
}

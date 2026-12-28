package dev.wakeel.grpc

import com.google.protobuf.Timestamp
import dev.wakeel.proto.Booking
import dev.wakeel.scheduling.BookingView
import dev.wakeel.scheduling.SlotFinder
import java.time.Instant
import java.time.ZoneId

fun Instant.toProto(): Timestamp = Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()
fun Timestamp.toInstant(): Instant = Instant.ofEpochSecond(seconds, nanos.toLong())

fun BookingView.toProto(zone: ZoneId): Booking = Booking.newBuilder()
    .setId(id.toString())
    .setCode(code)
    .setServiceId(serviceId.toString())
    .setServiceName(serviceName)
    .setStaffId(staffId.toString())
    .setStaffName(staffName)
    .setStartsAt(start.toProto())
    .setEndsAt(end.toProto())
    .setClientName(clientName)
    .setClientEmail(clientEmail)
    .setStatus(status)
    .setLocalTime(SlotFinder.localLabel(start, zone))
    .build()

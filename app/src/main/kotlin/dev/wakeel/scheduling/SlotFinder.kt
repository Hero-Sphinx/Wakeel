package dev.wakeel.scheduling

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** An open stretch of a day, in the business's own time. */
data class Stretch(val weekday: Int, val opens: LocalTime, val closes: LocalTime)

data class Busy(val staffId: UUID, val start: Instant, val end: Instant)

data class OpenSlot(val staffId: UUID, val start: Instant, val end: Instant)

data class SlotRules(
    val zone: ZoneId,
    val durationMinutes: Int,
    val stepMinutes: Int,
    val minNoticeMinutes: Int,
    val hours: List<Stretch>,
)

/**
 * Finds open slots. All of it happens in the business's time zone: a slot starts at a wall-clock
 * time inside opening hours, on a step boundary, and ends by closing time. Local times that don't
 * exist (the spring-forward gap) are skipped; on the fall-back day the earlier offset is used.
 */
object SlotFinder {
    fun find(
        rules: SlotRules,
        from: LocalDate,
        days: Int,
        staff: List<UUID>,
        busy: List<Busy>,
        now: Instant,
        afterTime: LocalTime? = null,
    ): List<OpenSlot> {
        val earliest = now.plus(Duration.ofMinutes(rules.minNoticeMinutes.toLong()))
        val byStaff = busy.groupBy { it.staffId }
        val out = mutableListOf<OpenSlot>()
        for (d in 0 until days) {
            val day = from.plusDays(d.toLong())
            val weekday = day.dayOfWeek.value
            for (stretch in rules.hours.filter { it.weekday == weekday }.sortedBy { it.opens }) {
                var t = stretch.opens
                while (true) {
                    val localStart = LocalDateTime.of(day, t)
                    val localEnd = localStart.plusMinutes(rules.durationMinutes.toLong())
                    if (localEnd.toLocalDate() != day || localEnd.toLocalTime() > stretch.closes) break
                    val start = resolve(localStart, rules.zone)
                    if (start != null && (afterTime == null || t >= afterTime) && !start.isBefore(earliest)) {
                        val end = start.plus(Duration.ofMinutes(rules.durationMinutes.toLong()))
                        for (s in staff) {
                            if (byStaff[s].orEmpty().none { it.start < end && start < it.end }) out += OpenSlot(s, start, end)
                        }
                    }
                    val next = t.plusMinutes(rules.stepMinutes.toLong())
                    if (next <= t) break // wrapped past midnight
                    t = next
                }
            }
        }
        return out.sortedWith(compareBy({ it.start }, { it.staffId }))
    }

    /** The instant for a wall-clock time, or null when that time doesn't exist in the zone. */
    fun resolve(local: LocalDateTime, zone: ZoneId): Instant? {
        val offsets = zone.rules.getValidOffsets(local)
        if (offsets.isEmpty()) return null
        return local.atOffset(offsets.first()).toInstant()
    }

    private val label = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)

    fun localLabel(instant: Instant, zone: ZoneId): String = ZonedDateTime.ofInstant(instant, zone).format(label)

    fun weekdayName(weekday: Int): String = DayOfWeek.of(weekday).name.lowercase().replaceFirstChar { it.uppercase() }
}

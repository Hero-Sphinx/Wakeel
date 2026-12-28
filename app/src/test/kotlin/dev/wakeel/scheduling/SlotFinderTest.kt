package dev.wakeel.scheduling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

class SlotFinderTest {
    private val zone = ZoneId.of("America/Toronto")
    private val amina = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val yusuf = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private fun rules(duration: Int = 60, hours: List<Stretch> = (1..7).map { Stretch(it, LocalTime.of(9, 0), LocalTime.of(12, 0)) }) =
        SlotRules(zone, duration, 30, 60, hours)
    private val longAgo = Instant.parse("2020-01-01T00:00:00Z")

    @Test
    fun `slots start on step boundaries inside opening hours and end by closing`() {
        val slots = SlotFinder.find(rules(), LocalDate.of(2027, 1, 14), 1, listOf(amina), emptyList(), longAgo)
        val times = slots.map { SlotFinder.localLabel(it.start, zone) }
        assertEquals(listOf("Thu 14 Jan, 09:00", "Thu 14 Jan, 09:30", "Thu 14 Jan, 10:00", "Thu 14 Jan, 10:30", "Thu 14 Jan, 11:00"), times)
    }

    @Test
    fun `a busy staff member is skipped but the other is offered`() {
        val start = SlotFinder.resolve(LocalDate.of(2027, 1, 14).atTime(9, 0), zone)!!
        val busy = listOf(Busy(amina, start, start.plusSeconds(3600)))
        val at9 = SlotFinder.find(rules(), LocalDate.of(2027, 1, 14), 1, listOf(amina, yusuf), busy, longAgo).filter { it.start == start }
        assertEquals(listOf(yusuf), at9.map { it.staffId })
        val at930 = SlotFinder.find(rules(), LocalDate.of(2027, 1, 14), 1, listOf(amina), busy, longAgo).map { it.start }
        assertTrue(start.plusSeconds(1800) !in at930, "09:30 overlaps the 09:00-10:00 booking")
        assertTrue(start.plusSeconds(3600) in at930)
    }

    @Test
    fun `minimum notice hides slots that start too soon`() {
        val now = SlotFinder.resolve(LocalDate.of(2027, 1, 14).atTime(9, 10), zone)!!
        val first = SlotFinder.find(rules(), LocalDate.of(2027, 1, 14), 1, listOf(amina), emptyList(), now).first()
        assertEquals("Thu 14 Jan, 10:30", SlotFinder.localLabel(first.start, zone))
    }

    @Test
    fun `closed days have no slots`() {
        val mondayOnly = listOf(Stretch(1, LocalTime.of(9, 0), LocalTime.of(17, 0)))
        assertTrue(SlotFinder.find(rules(hours = mondayOnly), LocalDate.of(2027, 1, 14), 1, listOf(amina), emptyList(), longAgo).isEmpty())
    }

    @Test
    fun `spring forward skips the missing hour and keeps wall-clock times`() {
        // 14 March 2027: clocks in Toronto jump from 02:00 to 03:00.
        val night = listOf(Stretch(7, LocalTime.of(1, 0), LocalTime.of(5, 0)))
        val slots = SlotFinder.find(rules(duration = 30, hours = night), LocalDate.of(2027, 3, 14), 1, listOf(amina), emptyList(), longAgo)
        val labels = slots.map { SlotFinder.localLabel(it.start, zone) }
        assertTrue(labels.none { it.contains("02:") }, "02:00-02:59 doesn't exist that night: $labels")
        assertTrue("Sun 14 Mar, 03:00" in labels)
        assertTrue("Sun 14 Mar, 01:30" in labels)
    }

    @Test
    fun `a normal day's 9am is 14h UTC in winter and 13h UTC in summer`() {
        val winter = SlotFinder.find(rules(), LocalDate.of(2027, 1, 14), 1, listOf(amina), emptyList(), longAgo).first()
        val summer = SlotFinder.find(rules(), LocalDate.of(2027, 7, 14), 1, listOf(amina), emptyList(), longAgo).first()
        assertEquals(Instant.parse("2027-01-14T14:00:00Z"), winter.start)
        assertEquals(Instant.parse("2027-07-14T13:00:00Z"), summer.start)
    }
}

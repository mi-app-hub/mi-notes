package com.jlees.minotes

import com.jlees.minotes.notes.Reminder
import com.jlees.minotes.notes.Repeat
import com.jlees.minotes.notes.nextTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** When a reminder rings next: once, or again each day, week, month or year at the same time of day and date. */
class RemindersTest {
    private val zone = ZoneId.of("America/New_York")
    private fun ms(t: String) = LocalDateTime.parse(t).atZone(zone).toInstant().toEpochMilli()
    private fun next(at: String, repeat: Repeat, now: String) = nextTime(Reminder(ms(at), repeat), ms(now), zone)

    @Test fun aOneOffRingsOnceThenNoMore() {
        assertEquals(ms("2026-12-10T09:00"), next("2026-12-10T09:00", Repeat.NONE, "2026-12-01T00:00"))
        assertNull(next("2026-12-10T09:00", Repeat.NONE, "2026-12-11T00:00"))
    }

    @Test fun repeatsKeepTheirTimeOfDayAcrossTheClocksChanging() {
        // 9 AM before the clocks go back (Nov 1, 2026) is still 9 AM after
        assertEquals(ms("2026-11-02T09:00"), next("2026-10-30T09:00", Repeat.DAILY, "2026-11-01T12:00"))
        assertEquals(ms("2026-11-06T09:00"), next("2026-10-30T09:00", Repeat.WEEKLY, "2026-10-31T00:00"))
    }

    @Test fun monthlyKeepsItsDateEvenAfterAShortMonth() {
        // the 31st: Feb's last day, then back to the 31st in March
        assertEquals(ms("2027-02-28T08:00"), next("2027-01-31T08:00", Repeat.MONTHLY, "2027-02-01T00:00"))
        assertEquals(ms("2027-03-31T08:00"), next("2027-01-31T08:00", Repeat.MONTHLY, "2027-03-01T00:00"))
        assertEquals(ms("2030-05-04T10:00"), next("2026-05-04T10:00", Repeat.YEARLY, "2030-01-01T00:00"))
    }
}

package dev.andreicosovan.tempustrace

import dev.andreicosovan.tempustrace.data.Break
import dev.andreicosovan.tempustrace.data.WorkDay
import dev.andreicosovan.tempustrace.data.WorkDayWithBreaks
import dev.andreicosovan.tempustrace.data.WorkTimeCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale
import java.util.TimeZone

class WorkTimeCalculatorTest {

    @Test
    fun eightHourSixMinuteDayHasPositiveSixMinuteBalance() {
        val wednesday = LocalDate.of(2026, 9, 23)
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val stats = WorkTimeCalculator.stats(
                listOf(entry(wednesday, LocalTime.of(8, 0), LocalTime.of(17, 0), listOf(18, 36))),
                wednesday,
                DayOfWeek.MONDAY
            )

            assertEquals(486L, stats.averageDailyMinutes)
            assertEquals(6L, stats.timeBalanceMinutes)
            assertEquals("+0h 06m", WorkTimeCalculator.formatSignedHoursAndMinutes(stats.timeBalanceMinutes))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun sevenHourThirtyMinuteDayHasNegativeThirtyMinuteBalance() {
        val wednesday = LocalDate.of(2026, 9, 23)
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val stats = WorkTimeCalculator.stats(
                listOf(entry(wednesday, LocalTime.of(9, 0), LocalTime.of(16, 30), emptyList())),
                wednesday,
                DayOfWeek.MONDAY
            )

            assertEquals(450L, stats.averageDailyMinutes)
            assertEquals(-30L, stats.timeBalanceMinutes)
            assertEquals("-0h 30m", WorkTimeCalculator.formatSignedHoursAndMinutes(stats.timeBalanceMinutes))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun eightHourDayHasZeroBalance() {
        val wednesday = LocalDate.of(2026, 9, 23)
        val stats = WorkTimeCalculator.stats(
            listOf(entry(wednesday, LocalTime.of(9, 0), LocalTime.of(17, 0), emptyList())),
            wednesday,
            DayOfWeek.MONDAY
        )

        assertEquals(WorkTimeCalculator.DAILY_TARGET_MINUTES.toLong(), stats.averageDailyMinutes)
        assertEquals(0L, stats.timeBalanceMinutes)
    }

    @Test
    fun defaultShiftDoesNotDefineTheDailyTarget() {
        val wednesday = LocalDate.of(2026, 9, 23)
        // 09:00-17:00 minus the default 18+36 minute breaks is 7h 06m, not the 8h target.
        val stats = WorkTimeCalculator.stats(
            listOf(entry(wednesday, LocalTime.of(9, 0), LocalTime.of(17, 0), listOf(18, 36))),
            wednesday,
            DayOfWeek.MONDAY
        )

        assertEquals(426L, stats.averageDailyMinutes)
        assertEquals(426L - WorkTimeCalculator.DAILY_TARGET_MINUTES, stats.timeBalanceMinutes)
    }

    @Test
    fun balanceSumsCompletedDaysAgainstEachDaysSnapshottedTarget() {
        val wednesday = LocalDate.of(2026, 9, 23)
        val monday = LocalDate.of(2026, 9, 21)
        val stats = WorkTimeCalculator.stats(
            listOf(
                entry(monday, LocalTime.of(8, 0), LocalTime.of(17, 0), listOf(18, 36), targetMinutes = 480),
                entry(wednesday, LocalTime.of(9, 0), LocalTime.of(16, 30), emptyList(), targetMinutes = 420)
            ),
            wednesday,
            DayOfWeek.MONDAY
        )

        assertEquals(2, stats.totalTrackedDays)
        assertEquals((486L - 480L) + (450L - 420L), stats.timeBalanceMinutes)
    }

    @Test
    fun changingTheCurrentSettingDoesNotRewritePastBalances() {
        val wednesday = LocalDate.of(2026, 9, 23)
        val recorded = entry(
            wednesday,
            LocalTime.of(9, 0),
            LocalTime.of(17, 0),
            emptyList(),
            targetMinutes = 480
        )
        val before = WorkTimeCalculator.stats(listOf(recorded), wednesday, DayOfWeek.MONDAY)
        val afterSettingChange = WorkTimeCalculator.stats(listOf(recorded), wednesday, DayOfWeek.MONDAY)

        assertEquals(0L, before.timeBalanceMinutes)
        assertEquals(before.timeBalanceMinutes, afterSettingChange.timeBalanceMinutes)
        assertEquals(480, recorded.workDay.targetMinutes)
    }

    @Test
    fun incompleteDaysAreExcludedFromBalance() {
        val wednesday = LocalDate.of(2026, 9, 23)
        val stats = WorkTimeCalculator.stats(
            listOf(
                entry(wednesday, LocalTime.of(9, 0), LocalTime.of(17, 0), emptyList()),
                incompleteEntry(wednesday, LocalTime.of(9, 0))
            ),
            wednesday,
            DayOfWeek.MONDAY
        )

        assertEquals(1, stats.totalTrackedDays)
        assertEquals(0L, stats.timeBalanceMinutes)
    }

    @Test
    fun thisWeekIsTheCalendarWeek() {
        val wednesday = LocalDate.of(2026, 9, 23)
        val previousSunday = LocalDate.of(2026, 9, 20)
        val monday = LocalDate.of(2026, 9, 21)
        val stats = WorkTimeCalculator.stats(
            listOf(
                entry(previousSunday, LocalTime.of(9, 0), LocalTime.of(17, 0), emptyList()),
                entry(monday, LocalTime.of(9, 0), LocalTime.of(17, 0), emptyList()),
                entry(wednesday, LocalTime.of(9, 0), LocalTime.of(17, 0), emptyList())
            ),
            wednesday,
            DayOfWeek.MONDAY
        )

        assertEquals(2, stats.daysWorkedThisWeek)
        assertEquals(3, stats.daysWorkedThisMonth)
        assertEquals(16 * 60L, stats.totalWeekMinutes)
    }

    @Test
    fun endTimeMustBeAfterStartAndBreaksMustFit() {
        val start = LocalTime.of(9, 0)
        val end = LocalTime.of(17, 0)

        assertEquals(
            "End time must be after start time.",
            WorkTimeCalculator.validateEntry(end, start, 18, 36)
        )
        assertEquals(
            "Breaks are longer than the work period.",
            WorkTimeCalculator.validateEntry(start, start.plusMinutes(30), 18, 36)
        )
        assertNull(WorkTimeCalculator.validateEntry(start, end, 18, 36))
    }

    @Test
    fun datePickerSelectionStaysOnTheUtcCalendarDay() {
        val previous = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            val date = LocalDate.of(2026, 9, 23)
            val utcMidnight = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            assertEquals(date, WorkTimeCalculator.localDateFromPicker(utcMidnight))
            assertEquals(utcMidnight, WorkTimeCalculator.pickerSelectionMillis(date))
        } finally {
            TimeZone.setDefault(previous)
        }
    }

    private fun entry(
        date: LocalDate,
        start: LocalTime,
        end: LocalTime,
        breakMinutes: List<Int>,
        targetMinutes: Int = WorkTimeCalculator.DAILY_TARGET_MINUTES
    ): WorkDayWithBreaks {
        val workDay = WorkDay(
            id = 1,
            date = date,
            startTime = start,
            endTime = end,
            targetMinutes = targetMinutes
        )
        val breaks = breakMinutes.map { minutes ->
            Break(workDayId = workDay.id, startTime = start, durationMinutes = minutes)
        }
        return WorkDayWithBreaks(workDay, breaks)
    }

    private fun incompleteEntry(date: LocalDate, start: LocalTime): WorkDayWithBreaks {
        val workDay = WorkDay(id = 2, date = date, startTime = start, endTime = null)
        return WorkDayWithBreaks(workDay, emptyList())
    }
}

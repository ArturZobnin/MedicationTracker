package app.medicationtracker

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class ForecastCalculatorTest {
    private val today = LocalDate.of(2026, 12, 5)
    private val now = today.atTime(10, 0)

    private fun medication(
        stock: Double, mode: String = "precise", pack: Double? = null, name: String = "Тест",
    ): TrackerData {
        val item = Tracker.newMedication(name, "Таблетки", mode, "табл.", 1.0).copy(packageQuantity = pack)
        return Tracker.saveMedication(TrackerData(), item, stock)
    }

    private fun schedule(
        data: TrackerData, dose: Double, vararg times: String, start: LocalDate = today, end: LocalDate? = today,
        days: List<Int> = (1..7).toList(),
    ) = Tracker.saveSchedule(data, null, data.inventory.first().id, "Доза", dose, times.toList(),
        days, start.toString(), end?.toString())

    private fun single(data: TrackerData, range: ForecastRange = ForecastRange(today, null), past: Boolean = false) =
        ForecastCalculator.calculate(data, now, range, past).single()

    private fun decimal(expected: String, actual: BigDecimal?) {
        assertNotNull(actual)
        assertEquals(0, BigDecimal(expected).compareTo(actual))
    }

    @Test fun preciseDosesAndPackageRoundingDoNotDrift() {
        val data = schedule(medication(0.3, pack = 0.15), 0.1, "10:00", "11:00", "12:00", "13:00", "14:00")
        val row = single(data)
        assertEquals(5L, row.doses)
        assertEquals(3L, row.coveredDoses)
        assertEquals(60, row.coverage)
        assertEquals(today.atTime(12, 0), row.runsOutAt)
        assertEquals(today.atTime(13, 0), row.firstShortage)
        assertEquals(false, row.courseCoverage)
        decimal("0.5", row.required)
        decimal("0.2", row.deficit)
        decimal("0", row.remaining)
        decimal("2", row.packages?.count)
        decimal("0.3", row.packages?.units)
        decimal("0.1", row.packages?.remaining)
        decimal("0.3", BigDecimal.valueOf(data.inventory.single().quantity))
    }

    @Test fun todayFilterExcludesResolvedEventsAndCanIncludeEarlierPendingDoses() {
        val baseline = schedule(medication(10.0), 1.0, "07:00", "08:00", "09:00", "11:00")
        val events = Tracker.events(baseline, today)
        val firstTaken = Tracker.confirm(baseline, events[0])
        val secondTaken = Tracker.confirm(firstTaken, events[1])
        val withCancellation = Tracker.undo(secondTaken, events[1])
        assertEquals(1L, single(withCancellation).doses)
        assertEquals(2L, single(withCancellation, past = true).doses)
        decimal("9", single(withCancellation).stock)
    }

    @Test fun futureRangeConsumesEarlierDosesAndOnlyReportsDeficitInsideRange() {
        val start = today.plusDays(2)
        val baseline = schedule(medication(3.0), 1.0, "12:00", end = today.plusDays(4))
        val row = single(baseline, ForecastRange(start, today.plusDays(4)))
        decimal("1", row.stockAtStart)
        decimal("3", row.required)
        decimal("2", row.deficit)
        assertEquals(1L, row.coveredDoses)
        assertEquals(start.plusDays(1).atTime(12, 0), row.firstShortage)

        val emptyBeforeStart = schedule(medication(1.0), 1.0, "12:00", end = today.plusDays(4))
        val later = single(emptyBeforeStart, ForecastRange(start, start))
        decimal("0", later.stockAtStart)
        decimal("1", later.deficit)
        assertEquals(start.atTime(12, 0), later.firstShortage)
    }

    @Test fun coursesUseWeekdaysBoundariesAndIndependentOpenHorizon() {
        val finiteStart = today.plusDays(9)
        val baseline = schedule(medication(4.0), 1.0, "12:00", end = null, days = listOf(6))
        val mixed = schedule(baseline, 2.0, "11:00", start = finiteStart, end = finiteStart.plusDays(1),
            days = listOf(finiteStart.dayOfWeek.value))
        val row = single(mixed, ForecastRange(today, null, openCourseDays = 7))
        assertEquals(listOf(1L, 1L), row.courses.map { it.doses })
        decimal("3", row.required)
        assertTrue(row.hasOpenCourse)
        assertNull(row.courseCoverage)
        val finite = single(mixed.copy(schedules = mixed.schedules.drop(1)))
        assertEquals(true, finite.courseCoverage)
        assertEquals(1L, finite.doses)
    }

    @Test fun sameDaySchedulesMergeChronologicallyForEachMedication() {
        val baseline = schedule(medication(1.5), 0.5, "12:00")
        val mixed = schedule(baseline, 1.0, "11:00", "13:00")
        val row = single(mixed)
        assertEquals(3L, row.doses)
        assertEquals(2L, row.coveredDoses)
        assertEquals(today.atTime(12, 0), row.runsOutAt)
        assertEquals(today.atTime(13, 0), row.firstShortage)
        assertEquals(listOf(1L, 2L), row.courses.map { it.doses })
    }

    @Test fun unitModeHasNumericForecastAndUsageModeOnlyCountsApplications() {
        val units = single(schedule(medication(1.0, "unit", 2.0), 1.0, "11:00", "12:00"))
        decimal("1", units.deficit)
        decimal("1", units.packages?.remaining)
        val usage = single(schedule(medication(1.0, "usage", 2.0), 1.0, "11:00", "12:00"))
        assertEquals(2L, usage.doses)
        assertNull(usage.required)
        assertNull(usage.coverage)
        assertNull(usage.firstShortage)
        assertNull(usage.packages)
    }

    @Test fun finishedDisabledDeletedAndArchivedRowsAreExcluded() {
        val pastDay = today.minusDays(1)
        val ended = schedule(medication(3.0), 1.0, "11:00", start = pastDay, end = pastDay)
        val valid = schedule(ended, 1.0, "11:00")
        val active = valid.schedules.last()
        val many = valid.copy(schedules = valid.schedules + listOf(
            active.copy(id = "disabled", active = false),
            active.copy(id = "deleted", deletedAt = "2026-12-04T00:00:00Z")
        ))
        assertEquals(listOf(active.id), single(many).courses.map { it.schedule.id })
        val archived = many.copy(inventory = many.inventory.map { it.copy(archived = true) })
        assertTrue(ForecastCalculator.calculate(archived, now, ForecastRange(today, null), false).isEmpty())
    }

    @Test fun packageFieldRoundTripsAndOlderBackupsDefaultToNoPackage() {
        val old = medication(4.0)
        val encoded = com.google.gson.JsonParser.parseString(Backup.encode(old)).asJsonObject
        encoded["inventory"].asJsonArray[0].asJsonObject.remove("packageQuantity")
        assertNull(Backup.parse(encoded.toString()).inventory.single().packageQuantity)
        val item = old.inventory.single().copy(packageQuantity = 2.5)
        val edited = Tracker.saveMedication(old, item)
        Tracker.validate(edited)
        assertEquals(edited, Backup.parse(Backup.encode(edited)))
        assertEquals(4.0, edited.inventory.single().quantity, 0.0)
    }
}

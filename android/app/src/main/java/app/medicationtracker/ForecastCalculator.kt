package app.medicationtracker

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.PriorityQueue

internal data class ForecastRange(val start: LocalDate, val end: LocalDate?, val openCourseDays: Int = 30) {
    init {
        require(end == null || end >= start)
        require(openCourseDays > 0)
    }
}

internal data class CourseDemand(val schedule: Schedule, val doses: Long, val required: BigDecimal?)
internal data class PackagePurchase(val count: BigDecimal, val units: BigDecimal, val remaining: BigDecimal)
internal data class MedicationForecast(
    val medication: Medication,
    val courses: List<CourseDemand>,
    val stock: BigDecimal,
    val stockAtStart: BigDecimal,
    val required: BigDecimal?,
    val deficit: BigDecimal?,
    val remaining: BigDecimal?,
    val coverage: Int?,
    val coveredDoses: Long?,
    val firstShortage: LocalDateTime?,
    val runsOutAt: LocalDateTime?,
    val courseCoverage: Boolean?,
    val packages: PackagePurchase?,
) {
    val doses get() = courses.sumOf { it.doses }
    val hasOpenCourse get() = courses.any { it.schedule.endDate == null }
}

internal object ForecastCalculator {
    private val zero = BigDecimal.ZERO

    fun calculate(
        data: TrackerData, now: LocalDateTime, range: ForecastRange, includePastToday: Boolean,
        checkCancelled: () -> Unit = {},
    ): List<MedicationForecast> {
        require(range.start >= now.toLocalDate())
        val today = now.toLocalDate()
        val schedulesByMedication = data.schedules.filter {
            it.active && it.deletedAt == null && (it.endDate == null || LocalDate.parse(it.endDate) >= today)
        }.groupBy { it.medicationId }
        val records = data.medicationHistory.mapValues { (_, entries) -> entries.associateBy { it.eventId } }
        return data.inventory.asSequence().filterNot { it.archived }.mapNotNull { item ->
            checkCancelled()
            schedulesByMedication[item.id]?.let { schedules ->
                forecast(item, schedules, records, now, range, includePastToday, checkCancelled)
            }
        }.toList()
    }

    private data class Dose(val at: LocalDateTime, val event: Event)
    private data class Cursor(val iterator: Iterator<Dose>, val dose: Dose)
    private data class Accumulator(var count: Long = 0, var units: BigDecimal = BigDecimal.ZERO)

    private fun forecast(
        item: Medication, schedules: List<Schedule>, records: Map<String, Map<String, Intake>>,
        now: LocalDateTime, range: ForecastRange, includePast: Boolean, checkCancelled: () -> Unit,
    ): MedicationForecast? {
        val queue = PriorityQueue(compareBy<Cursor>({ it.dose.at }, { it.dose.event.id }))
        for (schedule in schedules) {
            val iterator = doses(item, schedule, records, now, range, includePast, checkCancelled).iterator()
            if (iterator.hasNext()) queue.add(Cursor(iterator, iterator.next()))
        }
        val usage = item.trackingMode == "usage"
        val stock = BigDecimal.valueOf(item.quantity)
        var available = stock
        var startStock: BigDecimal? = null
        var needed = zero
        var covered = 0L
        var shortage: LocalDateTime? = null
        var exhausted: LocalDateTime? = null
        var lastFiniteDose: LocalDateTime? = null
        val finiteIds = schedules.filter { it.endDate != null }.map { it.id }.toSet()
        val counts = mutableMapOf<String, Accumulator>()
        while (queue.isNotEmpty()) {
            checkCancelled()
            val (iterator, dose) = queue.remove()
            val quantity = if (usage) zero else BigDecimal.valueOf(dose.event.snapshot.quantity)
            if (dose.at.toLocalDate() < range.start) {
                available = (available - quantity).max(zero)
            } else {
                if (startStock == null) startStock = available
                val detail = counts.getOrPut(dose.event.scheduleId) { Accumulator() }
                detail.count++
                detail.units += quantity
                needed += quantity
                if (dose.event.scheduleId in finiteIds) lastFiniteDose = dose.at
                if (!usage) {
                    if (shortage == null && available >= quantity) covered++
                    if (available < quantity && shortage == null) shortage = dose.at
                    if (exhausted == null && available.signum() > 0 && available <= quantity) exhausted = dose.at
                    available = (available - quantity).max(zero)
                }
            }
            if (iterator.hasNext()) queue.add(Cursor(iterator, iterator.next()))
        }
        val stockAtStart = startStock ?: return null
        val deficit = (needed - stockAtStart).max(zero)
        val details = schedules.mapNotNull { schedule ->
            counts[schedule.id]?.let { CourseDemand(schedule, it.count, it.units.takeUnless { usage }) }
        }
        val packages = item.packageQuantity?.takeIf { !usage && deficit.signum() > 0 }?.let { size ->
            val packageSize = BigDecimal.valueOf(size)
            val count = deficit.divide(packageSize, 0, RoundingMode.CEILING)
            val units = packageSize * count
            PackagePurchase(count, units, stockAtStart + units - needed)
        }
        val courseCoverage = lastFiniteDose?.takeIf { !usage && range.end == null }?.let { last ->
            when {
                shortage?.let { it <= last } == true -> false
                last.toLocalDate() < range.start.plusDays(range.openCourseDays.toLong()) -> true
                schedules.none { it.endDate == null && LocalDate.parse(it.startDate) <= last.toLocalDate() } -> true
                else -> null
            }
        }
        return MedicationForecast(
            item, details, stock, stockAtStart, needed.takeUnless { usage }, deficit.takeUnless { usage },
            available.takeUnless { usage },
            if (usage) null else stockAtStart.min(needed).multiply(BigDecimal(100)).divide(needed, 0, RoundingMode.DOWN).toInt(),
            covered.takeUnless { usage }, shortage, exhausted,
            courseCoverage,
            packages,
        )
    }

    private fun doses(
        item: Medication, schedule: Schedule, records: Map<String, Map<String, Intake>>,
        now: LocalDateTime, range: ForecastRange, includePast: Boolean, checkCancelled: () -> Unit,
    ): Sequence<Dose> = sequence {
        val courseEnd = schedule.endDate?.let(LocalDate::parse)
        val end = when {
            range.end != null && courseEnd != null -> minOf(range.end, courseEnd)
            range.end != null -> range.end
            courseEnd != null -> courseEnd
            else -> range.start.plusDays(range.openCourseDays - 1L)
        }
        val doses = schedule.times.sortedWith(compareBy(DoseTime::time, DoseTime::id))
        val days = schedule.days.toSet()
        var date = maxOf(now.toLocalDate(), LocalDate.parse(schedule.startDate))
        while (date <= end) {
            checkCancelled()
            if (date.dayOfWeek.value in days) {
                val day = date.toString()
                val dayRecords = records[day].orEmpty()
                for (time in doses) {
                    val at = date.atTime(LocalTime.parse(time.time))
                    if (!includePast && at < now) continue
                    val event = Tracker.eventForDose(item, schedule, time, day, dayRecords)
                    // A confirmed or expressly cancelled occurrence is already resolved.
                    if (event.record == null) yield(Dose(at, event))
                }
            }
            date = date.plusDays(1)
        }
    }
}

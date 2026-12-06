package app.medicationtracker

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal const val STOCK_FORECAST_DAYS = 30
private val dateLabel = DateTimeFormatter.ofPattern("dd.MM.yyyy", russian)
private val doseLabel = DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm", russian)
private fun BigDecimal.pretty() = stripTrailingZeros().toPlainString().replace('.', ',')
private fun MedicationForecast.quantity(value: BigDecimal) = "${value.pretty()} ${medication.unit}"

private data class ForecastResult(
    val data: TrackerData, val now: LocalDateTime, val range: ForecastRange,
    val includePast: Boolean, val rows: List<MedicationForecast>
)

@Composable
internal fun forecastResults(
    data: TrackerData, now: LocalDateTime, range: ForecastRange, includePast: Boolean
): List<MedicationForecast>? {
    val result by produceState<ForecastResult?>(null, data, now, range to includePast) {
        val rows = withContext(Dispatchers.Default) {
            ForecastCalculator.calculate(data, now, range, includePast) { ensureActive() }
        }
        value = ForecastResult(data, now, range, includePast, rows)
    }
    return result?.takeIf { it.data === data && it.now == now && it.range == range && it.includePast == includePast }?.rows
}

@Composable
internal fun ForecastScreen(data: TrackerData, now: LocalDateTime, close: () -> Unit): LazyListScope.() -> Unit {
    val today = now.toLocalDate()
    var period by rememberSaveable { mutableStateOf("course") }
    var horizon by rememberSaveable { mutableIntStateOf(STOCK_FORECAST_DAYS) }
    var startText by rememberSaveable { mutableStateOf(today.toString()) }
    var endText by rememberSaveable { mutableStateOf(today.plusDays(6).toString()) }
    var includePast by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    var order by rememberSaveable { mutableStateOf("name") }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectingDate by remember { mutableStateOf<String?>(null) }
    var shopping by rememberSaveable { mutableStateOf(false) }
    val start = if (period == "custom") maxOf(today, LocalDate.parse(startText)) else today
    val end = when (period) {
        "custom" -> maxOf(start, LocalDate.parse(endText))
        "course" -> null
        else -> today.plusDays(period.toLong() - 1)
    }
    val range = ForecastRange(start, end, horizon)
    val forecast = forecastResults(data, now, range, includePast)
    val names = compareBy<MedicationForecast, String>(russianNames) { it.medication.name }
    val displayed = remember(forecast, search, filter, order) {
        forecast.orEmpty().filter { row ->
            row.medication.name.contains(search.trim(), ignoreCase = true) && when (filter) {
                "shortage" -> row.firstShortage != null
                "covered" -> row.coverage == 100
                "usage" -> row.coverage == null
                else -> true
            }
        }.let { rows ->
            when (order) {
                "shortage" -> rows.sortedWith(compareBy<MedicationForecast, LocalDateTime?>(nullsLast()) { it.firstShortage }.then(names))
                "coverage" -> rows.sortedWith(compareBy<MedicationForecast, Int?>(nullsLast()) { it.coverage }.then(names))
                else -> rows.sortedWith(names)
            }
        }
    }
    val purchases = remember(forecast) { forecast.orEmpty().filter { it.deficit?.signum() == 1 }.sortedWith(names) }

    selectingDate?.let { target ->
        CalendarDialog(if (target == "start") start else end ?: start, { selectingDate = null }) { day ->
            if (target == "start") {
                startText = maxOf(day, today).toString()
                endText = maxOf(LocalDate.parse(startText), LocalDate.parse(endText)).toString()
            } else {
                endText = maxOf(day, start).toString()
            }
            selectingDate = null
        }
    }
    if (shopping) ShoppingDialog(purchases, range) { shopping = false }

    return {
        item("header") {
            Column {
                TextButton(onClick = close) { Text("‹ Расписание") }
                Text("Потребность в препаратах", style = MaterialTheme.typography.headlineSmall)
            }
        }
        item("period") {
            SheetCard {
                Choice("Период расчёта", period, listOf("course" to "До окончания курса", "7" to "На 7 дней",
                    "14" to "На 14 дней", "30" to "На 30 дней", "custom" to "Произвольный период")) { period = it }
                if (period == "course") {
                    Choice("Горизонт для бессрочных расписаний", horizon.toString(),
                        listOf(7, 14, 30, 60, 90, 180, 365).map { it.toString() to "$it дн." }) { horizon = it.toInt() }
                }
                if (period == "custom") {
                    OutlinedButton(onClick = { selectingDate = "start" }) { Text("Начало · ${start.format(dateLabel)}") }
                    OutlinedButton(onClick = { selectingDate = "end" }) { Text("Конец · ${end?.format(dateLabel)}") }
                    Hint("Период начинается не раньше сегодня. Обе даты включены.")
                } else if (end != null) {
                    Hint("${start.format(dateLabel)} — ${end.format(dateLabel)} · включительно")
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Включить прошедшие приёмы без отметки за сегодня", Modifier.weight(1f))
                    Switch(checked = includePast, onCheckedChange = { includePast = it })
                }
                Hint("Подтверждённые и отменённые приёмы уже учтены в истории.")
            }
        }
        item("summary") {
            SheetCard {
                Text("Обеспеченность", style = MaterialTheme.typography.titleMedium)
                if (forecast == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    val enough = forecast.count { it.coverage == 100 }
                    val usage = forecast.count { it.coverage == null }
                    Hint("Хватает: $enough · Докупить: ${purchases.size} · Без расчёта расхода: $usage")
                    Hint("Запланировано приёмов и применений: ${forecast.sumOf { it.doses }}")
                    Button(onClick = { shopping = true }, enabled = purchases.isNotEmpty()) { Text("Список покупок") }
                }
            }
        }
        item("filters") {
            SheetCard {
                Input("Поиск препарата", search, { search = it })
                Choice("Показать", filter, listOf("all" to "Все", "shortage" to "Нужно докупить",
                    "covered" to "Хватает", "usage" to "Без расчёта расхода")) { filter = it }
                Choice("Сортировка", order, listOf("name" to "По названию", "shortage" to "По первому дефициту",
                    "coverage" to "По обеспеченности")) { order = it }
            }
        }
        if (forecast != null && displayed.isEmpty()) item("empty") {
            EmptyCard(if (forecast.isEmpty()) "В этом периоде нет запланированных приёмов."
                else "По выбранным параметрам ничего не найдено.")
        }
        items(displayed, key = { it.medication.id }) { row ->
            ForecastCard(row, start > today, expandedId == row.medication.id) {
                expandedId = if (expandedId == row.medication.id) null else row.medication.id
            }
        }
    }
}

@Composable
private fun ForecastCard(row: MedicationForecast, future: Boolean, expanded: Boolean, toggle: () -> Unit) {
    SheetCard {
        Text(row.medication.name, style = MaterialTheme.typography.titleLarge)
        val required = row.required
        Text(if (required == null) "Запланировано применений: ${row.doses}" else "Осталось приёмов: ${row.doses}")
        Hint("Сейчас на складе: ${row.quantity(row.stock)}")
        if (required == null) {
            Hint("Для этого режима количественный расход не прогнозируется.")
        } else {
            if (future) Hint("Прогноз на начало периода: ${row.quantity(row.stockAtStart)}")
            Hint("Необходимо: ${row.quantity(required)}")
            Text("Докупить: ${row.quantity(requireNotNull(row.deficit))}", color = MaterialTheme.colorScheme.primary)
            Hint("Остаток к концу периода без покупки: ${row.quantity(requireNotNull(row.remaining))}")
            val coverage = requireNotNull(row.coverage)
            Text("Обеспеченность: $coverage%")
            LinearProgressIndicator(progress = { coverage / 100f }, modifier = Modifier.fillMaxWidth())
            Hint(row.firstShortage?.let { "Первый необеспеченный приём: ${it.format(doseLabel)}" }
                ?: "На все приёмы периода препарата хватает.")
            row.packages?.let { purchase ->
                Hint("К покупке: ${purchase.count.pretty()} упак. · ${row.quantity(purchase.units)}")
                Hint("Остаток после покупки и периода: ${row.quantity(purchase.remaining)}")
            }
        }
        TextButton(onClick = toggle) { Text(if (expanded) "Свернуть" else "По расписаниям") }
        if (expanded) for (course in row.courses) {
            HorizontalDivider()
            Text("${course.schedule.dosage} · ${course.schedule.times.joinToString { it.time }}")
            Hint(course.schedule.days.joinToString { weekdays[it - 1] } + " · " +
                "${course.schedule.startDate} — ${course.schedule.endDate ?: "бессрочно"}")
            Hint("${course.doses} приёмов" + (course.required?.let { " · ${row.quantity(it)}" } ?: ""))
        }
    }
}

@Composable
internal fun StockForecastBlock(row: MedicationForecast) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Прогноз по расписанию", style = MaterialTheme.typography.labelLarge)
    if (row.required == null) {
        Hint("Запланировано применений: ${row.doses}. Расход в единицах не рассчитывается.")
        if (row.hasOpenCourse) Hint("Бессрочные расписания: ближайшие $STOCK_FORECAST_DAYS дн.")
        return
    }
    Hint("Запаса хватит на ${row.coveredDoses} из ${row.doses} приёмов подряд.")
    if (row.stock.signum() == 0) Hint("Запас уже закончился.")
    else if (row.runsOutAt != null) Hint("Запас исчерпается: ${row.runsOutAt.format(doseLabel)}")
    else Hint("К концу расчёта останется ${row.quantity(requireNotNull(row.remaining))}.")
    Hint(row.firstShortage?.let { "Первый необеспеченный приём: ${it.format(doseLabel)}" }
        ?: "Необеспеченных приёмов в прогнозе нет.")
    Hint(when (row.courseCoverage) {
        true -> "Запасов хватит до окончания курса."
        false -> "Запасов до конца курса не хватит."
        null -> "Оценка до конца курса недоступна для этого горизонта."
    })
    if (row.hasOpenCourse) Hint("Бессрочные расписания: ближайшие $STOCK_FORECAST_DAYS дн.")
    if (row.deficit?.signum() == 1) {
        Text("Докупить: ${row.quantity(row.deficit)}", color = MaterialTheme.colorScheme.primary)
        row.packages?.let { Hint("${it.count.pretty()} упак. · ${row.quantity(it.units)}") }
    } else {
        Hint("Докупать на этот период не нужно.")
    }
}

@Composable
private fun ShoppingDialog(rows: List<MedicationForecast>, range: ForecastRange, close: () -> Unit) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val lines = remember(rows) { rows.map { row ->
        "${row.medication.name} — ${row.quantity(requireNotNull(row.deficit))}" +
            (row.packages?.let { " (${it.count.pretty()} упак., всего ${row.quantity(it.units)})" } ?: "")
    } }
    val title = "Список покупок"
    val subtitle = if (range.end == null) "До конца курсов · бессрочные на ${range.openCourseDays} дн."
        else "${range.start.format(dateLabel)} — ${range.end.format(dateLabel)}"
    val text = (listOf(title, subtitle) + lines).joinToString("\n")
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        containerColor = MaterialTheme.colorScheme.surface,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Hint(subtitle)
                LazyColumn(Modifier.heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lines) { Text(it) }
                }
                if (copied) Hint("Список скопирован.")
                OutlinedButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText(title, text))
                    copied = true
                }, enabled = lines.isNotEmpty()) { Text("Копировать") }
                OutlinedButton(onClick = {
                    val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(share, title))
                }, enabled = lines.isNotEmpty()) { Text("Поделиться") }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Закрыть") } })
}

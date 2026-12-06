@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.medicationtracker

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import java.time.temporal.ChronoUnit
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

private val timestampFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm", russian)
private fun timestamp(value: String) = Instant.parse(value).atZone(ZoneId.systemDefault()).format(timestampFormat)
internal fun amount(value: Double) = java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
internal val weekdays = listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс")

@Composable
internal fun SheetCard(content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.outlinedCardColors(
        containerColor = MaterialTheme.colorScheme.surface
    )) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun EmptyCard(message: String) = SheetCard { Hint(message) }

@Composable
internal fun IntakeScreen(events: List<Event>, day: LocalDate, editable: Boolean,
                          onConfirm: (Event) -> Unit = {}, onUndo: (Event) -> Unit = {}): LazyListScope.() -> Unit = {
    val taken = events.count { it.record?.status == "taken" }
    val progress = if (events.isEmpty()) 0f else taken.toFloat() / events.size
    item("progress") { Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(
        containerColor = Color(0xFF1F3829), contentColor = Color.White
    )) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (editable) "Выполнение расписания" else "Выполнение за день", color = Color(0xFFC4D9CA))
            Text("$taken из ${events.size}", fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(100))
                .background(Color(0xFF48604E)).semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                }) {
                if (progress > 0f) Box(Modifier.fillMaxWidth(progress).fillMaxHeight()
                    .clip(RoundedCornerShape(100)).background(Color(0xFF9CE0B1)))
            }
        }
    }
    }
    if (events.isEmpty()) item { EmptyCard("На выбранную дату приёмов нет.") }
    items(events, key = { it.id }) { event ->
        val item = event.snapshot
        val status = when (event.record?.status) {
            "taken" -> "Принято"
            "undone" -> "Приём отменён"
            else -> if (day.isBefore(LocalDate.now())) "Нет отметки" else "Запланировано"
        }
        SheetCard {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(item.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(status, modifier = Modifier.background(MaterialTheme.colorScheme.secondaryContainer,
                    RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelSmall)
            }
            Text(event.time, color = MaterialTheme.colorScheme.primary)
            Hint("${item.form} · ${item.dosage}")
            Hint("На приём: ${amount(item.quantity)} ${item.unit}")
            if (!editable) {
                event.record?.let { Hint("Подтверждено ${timestamp(it.takenAt)}") }
                event.record?.undoneAt?.let { Hint("Отменено ${timestamp(it)}") }
            } else if (event.record == null) {
                FilledTonalButton(onClick = { onConfirm(event) }) { Text("Принять") }
            } else if (event.record.status == "taken") {
                OutlinedButton(onClick = { onUndo(event) }) { Text("Отменить приём") }
            }
        }
    }
}

@Composable
internal fun HistoryScreen(data: TrackerData, day: LocalDate, select: (LocalDate) -> Unit): LazyListScope.() -> Unit {
    var calendar by remember { mutableStateOf(false) }
    if (calendar) CalendarDialog(day, { calendar = false }) { select(it); calendar = false }
    val history = IntakeScreen(remember(data, day) { Tracker.events(data, day, history = true) }, day, editable = false)
    return {
        item("historyDate") { SheetCard {
            Text("Дата приёма", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                OutlinedButton(onClick = { select(day.minusDays(1)) }) { Text("‹") }
                FilledTonalButton(onClick = { calendar = true }) { Text(day.format(shortDay)) }
                OutlinedButton(onClick = { select(day.plusDays(1)) }) { Text("›") }
            }
        }
        }
        history()
    }
}

@Composable
internal fun CalendarDialog(day: LocalDate, close: () -> Unit, select: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(onDismissRequest = close,
        confirmButton = { TextButton(onClick = {
            state.selectedDateMillis?.let { select(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
        }) { Text("Выбрать") } },
        dismissButton = { TextButton(onClick = close) { Text("Отмена") } }) {
        DatePicker(state, title = { Text("Выбери дату", Modifier.padding(16.dp)) })
    }
}

typealias Update = ((TrackerData) -> TrackerData) -> Unit

private val firstWeek = LocalDate.of(1, 1, 1)
private const val weekCount = 521_700

@Composable
private fun WeekCalendar(today: LocalDate, day: LocalDate, selectDay: (LocalDate) -> Unit) {
    val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val selectedWeek = ChronoUnit.WEEKS.between(firstWeek, monday).toInt()
    val pager = rememberPagerState(initialPage = selectedWeek) { weekCount }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager.settledPage, day.dayOfWeek) {
        if (pager.settledPage != selectedWeek) {
            selectDay(firstWeek.plusWeeks(pager.settledPage.toLong()).plusDays(day.dayOfWeek.value - 1L))
        }
    }
    HorizontalPager(pager, modifier = Modifier.fillMaxWidth(), key = { it }) { index ->
        val week = firstWeek.plusWeeks(index.toLong())
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { scope.launch { pager.animateScrollToPage((index - 1).coerceAtLeast(0)) } }) { Text("‹") }
                Text("${week.format(shortDay)} – ${week.plusDays(6).format(shortDay)}", fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { scope.launch { pager.animateScrollToPage((index + 1).coerceAtMost(weekCount - 1)) } }) { Text("›") }
            }
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                (0L..6L).forEach { offset ->
                    val date = week.plusDays(offset)
                    val selected = date.dayOfWeek == day.dayOfWeek
                    val colors = MaterialTheme.colorScheme
                    val shape = RoundedCornerShape(12.dp)
                    val tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
                    Column(Modifier.weight(1f).heightIn(min = 58.dp).clip(shape)
                        .background(if (selected) colors.secondaryContainer else colors.surface)
                        .border(if (date == today) 2.dp else 1.dp,
                            if (selected || date == today) colors.primary else colors.outlineVariant, shape)
                        .selectable(selected, role = Role.Tab, onClick = { selectDay(date) }).padding(vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(weekdays[offset.toInt()], fontSize = 12.sp, color = tint, maxLines = 1)
                        Text(date.dayOfMonth.toString(), fontSize = 16.sp, color = tint, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ScheduleCalendar(data: TrackerData, today: LocalDate, day: LocalDate,
                              selectDay: (LocalDate) -> Unit): LazyListScope.() -> Unit {
    val events = remember(data, day) { Tracker.events(data, day) }
    return {
        item("week") { WeekCalendar(today, day, selectDay) }
        item("date") { Text(day.format(fullDay), style = MaterialTheme.typography.titleLarge) }
        if (events.isEmpty()) item { EmptyCard("На этот день расписание пусто.") }
        items(events, key = { it.id }) { event -> SheetCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center) { Text("💊", fontSize = 20.sp) }
                Column(Modifier.weight(1f)) {
                    Text(event.snapshot.name, fontWeight = FontWeight.SemiBold)
                    Hint("${event.snapshot.dosage} · ${amount(event.snapshot.quantity)} ${event.snapshot.unit}")
                }
                Text(event.time, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            }
        }
    }

        }
    }

@Composable
internal fun ScheduleList(data: TrackerData, update: Update): LazyListScope.() -> Unit {
    var search by rememberSaveable { mutableStateOf("") }
    var add by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Schedule?>(null) }
    var remove by remember { mutableStateOf<Schedule?>(null) }
    val activeMedications = data.inventory.filterNot { it.archived }
    val names = remember(data.inventory) { data.inventory.associate { it.id to it.name } }
    val archivedIds = data.inventory.filter { it.archived }.map { it.id }.toSet()
    val schedules = data.schedules.filter { it.deletedAt == null }
    val today = LocalDate.now().toString()
    val query = search.trim()
    val matching = remember(schedules, names, query) {
        schedules.filter { names[it.medicationId].orEmpty().contains(query, ignoreCase = true) }
    }
    if (add || edit != null) ScheduleEditor(data, edit, { add = false; edit = null }) { transform ->
        update(transform); add = false; edit = null
    }
    remove?.let { schedule ->
        ConfirmDialog("Удалить расписание?", "Приёмы с отметками сохранятся в истории.",
            close = { remove = null }, accept = { update { Tracker.deleteSchedule(it, schedule.id) }; remove = null })
    }
    return {
        item("search") { Input("Поиск по названию препарата", search, { search = it }) }
        item("add") { Button(onClick = { add = true }, enabled = activeMedications.isNotEmpty()) { Text("+ Добавить расписание") } }
        if (activeMedications.isEmpty()) item { Hint("Сначала добавьте препарат на склад.") }
        if (matching.isEmpty()) item {
            EmptyCard(if (schedules.isEmpty()) "Расписаний пока нет." else "Расписания не найдены.")
        }
        items(matching, key = { it.id }) { schedule -> SheetCard {
            val name = names[schedule.medicationId].orEmpty()
            Text(name, style = MaterialTheme.typography.titleMedium)
            Hint(when {
                schedule.endDate != null && schedule.endDate < today -> "Завершено"
                !schedule.active -> "Отключено"
                schedule.startDate > today -> "Запланировано"
                else -> "Действует"
            })
            Hint("${schedule.dosage} · ${schedule.times.joinToString { it.time }}")
            Hint(schedule.days.joinToString { weekdays[it - 1] })
            Hint("${schedule.startDate} — ${schedule.endDate ?: "без окончания"}")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (schedule.medicationId !in archivedIds) {
                    OutlinedButton(onClick = { edit = schedule }) { Text("Изменить") }
                }
                TextButton(onClick = { remove = schedule }) { Text("Удалить") }
            }
        }
        }
    }
}

@Composable
internal fun SectionTabs(labels: List<String>, tab: Int, selectTab: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup().background(colors.surfaceVariant, RoundedCornerShape(14.dp))
        .padding(5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { index, label ->
            val selected = tab == index
            Box(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                .background(if (selected) colors.surface else Color.Transparent)
                .selectable(selected, role = Role.Tab, onClick = { selectTab(index) }),
                contentAlignment = Alignment.Center) {
                Text(label, fontSize = 13.sp, color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
internal fun StockScreen(data: TrackerData, tab: Int, now: LocalDateTime, update: Update): LazyListScope.() -> Unit {
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable(stateSaver = StockFilter.Saver) { mutableStateOf(StockFilter()) }
    var filterOpen by remember { mutableStateOf(false) }
    var add by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Medication?>(null) }
    var archive by remember { mutableStateOf<Medication?>(null) }
    var stockAction by remember { mutableStateOf<Pair<Medication, String>?>(null) }
    val planned = if (tab == 0) forecastResults(
        data, now, ForecastRange(now.toLocalDate(), end = null), includePast = false
    ) else null
    val byMedication = remember(planned) { planned?.associateBy { it.medication.id } }
    if (add || edit != null) MedicationEditor(data.settings, edit, { add = false; edit = null }) { transform ->
        update(transform); add = false; edit = null
    }
    stockAction?.let { (item, action) ->
        StockEditor(item, action, { stockAction = null }) { transform -> update(transform); stockAction = null }
    }
    archive?.let { item ->
        ConfirmDialog(if (item.archived) "Восстановить препарат?" else "Убрать препарат со склада?",
            if (item.archived) item.name else "Препарат со связанными записями будет архивирован.",
            close = { archive = null }, accept = { update { Tracker.toggleArchive(it, item.id) }; archive = null })
    }
    if (filterOpen) StockFilterDialog(tab, filter, { filterOpen = false }) { filter = it; filterOpen = false }
    return {
        val current = data.inventory.filterNot { it.archived }
        item("summary") { SheetCard {
            Text("Препаратов: ${current.size}", style = MaterialTheme.typography.titleMedium)
            Hint("Мало: ${current.count { it.quantity > 0 && it.quantity <= it.warningThreshold }} · Закончилось: ${current.count { it.quantity == 0.0 }}")
        }
        }
        item("filter") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Input("Поиск", search, { search = it }) }
                OutlinedButton(onClick = { filterOpen = true }) {
                    Text(if (filter == StockFilter()) "Фильтры" else "Фильтры •")
                }
            }
        }
        if (tab == 0) item("add") { Button(onClick = { add = true }) { Text("+ Добавить препарат") } }
        val term = search.trim()
        if (tab == 2) {
            val items = data.inventory.associateBy { it.id }
            val operations = data.inventoryHistory.filter { operation ->
                (filter.kind.isEmpty() || filter.kind == operation.type) && filter.includesDate(operation.createdAt) &&
                    listOf(items[operation.medicationId]?.name.orEmpty(), operation.reason).any { it.contains(term, ignoreCase = true) }
            }.let { entries ->
                if (filter.order == "old") entries.sortedBy { Instant.parse(it.createdAt) }
                else entries.sortedByDescending { Instant.parse(it.createdAt) }
            }
            if (operations.isEmpty()) item { EmptyCard("Складских операций нет.") }
            items(operations, key = { it.id }) { operation -> SheetCard {
                val item = items[operation.medicationId]
                Text(item?.name ?: "Препарат", style = MaterialTheme.typography.titleMedium)
                val sign = when {
                    operation.type == "intake" && item?.trackingMode == "usage" -> ""
                    operation.type == "intake" || operation.direction == "decrease" -> "−"
                    else -> "+"
                }
                Text("${operationLabel(operation.type)} · $sign${amount(operation.quantity)} ${item?.unit.orEmpty()}")
                if (operation.reason.isNotBlank()) Hint(operation.reason)
                Hint(timestamp(operation.createdAt))
            } }
        } else {
            val names = compareBy<Medication, String>(russianNames) { it.name }
            val ordering = when (filter.order) {
                "least" -> compareBy<Medication> { it.quantity }.then(names)
                "most" -> compareByDescending<Medication> { it.quantity }.then(names)
                "new" -> compareByDescending<Medication> { it.archivedAt?.let(Instant::parse) }.then(names)
                "old" -> compareBy<Medication> { it.archivedAt?.let(Instant::parse) }.then(names)
                else -> names
            }
            val matching = data.inventory.filter { it.archived == (tab == 1) && it.name.contains(term, true) &&
                (filter.kind.isEmpty() || filter.kind == it.stockStatus()) && filter.includesDate(it.archivedAt)
            }.sortedWith(ordering)
            if (matching.isEmpty()) item { EmptyCard(if (tab == 1 && term.isEmpty() && filter == StockFilter()) "Архив пуст." else "Препараты не найдены.") }
            items(matching, key = { it.id }) { item -> SheetCard {
                val status = when {
                    item.archived -> "В архиве"
                    item.quantity == 0.0 -> "Закончилось"
                    item.quantity <= item.warningThreshold -> "Мало"
                    else -> "В наличии"
                }
                Text(item.name, style = MaterialTheme.typography.titleMedium)
                Text("${amount(item.quantity)} ${item.unit} · $status", color = MaterialTheme.colorScheme.primary)
                Hint("${item.form} · Порог: ${amount(item.warningThreshold)} ${item.unit}")
                if (item.archived) {
                    OutlinedButton(onClick = { archive = item }) { Text("Восстановить") }
                } else {
                    if (byMedication != null) {
                        val row = byMedication[item.id]
                        if (row != null) StockForecastBlock(row)
                        else Hint("Прогноз: нет предстоящих приёмов.")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        FilledTonalButton(onClick = { stockAction = item to "replenishment" }) { Text("Пополнить") }
                        OutlinedButton(onClick = { stockAction = item to "manual_adjustment" }) { Text("Корректировать") }
                        OutlinedButton(onClick = { edit = item }) { Text("Изменить") }
                        TextButton(onClick = { archive = item }) { Text("Убрать со склада") }
                    }
                }
            }
        }
        }
    }
}

internal fun operationLabel(type: String) = when (type) {
    "initial" -> "Начальный остаток"
    "replenishment" -> "Пополнение"
    "manual_adjustment" -> "Корректировка"
    "intake" -> "Приём"
    "intake_undo" -> "Отмена приёма"
    else -> "Использование"
}

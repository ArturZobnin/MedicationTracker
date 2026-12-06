@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.medicationtracker

import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalTime

@Composable
internal fun Input(label: String, value: String, change: (String) -> Unit, numeric: Boolean = false) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default)
}

@Composable
internal fun Choice(label: String, selection: String, options: List<Pair<String, String>>, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Hint(label)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(options.firstOrNull { it.first == selection }?.second ?: selection)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((value, title) in options) DropdownMenuItem(text = { Text(title) }, onClick = { select(value); open = false })
            }
        }
    }
}

@Composable
internal fun ConfirmDialog(title: String, body: String, close: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = { Text(body) },
        dismissButton = { TextButton(onClick = close) { Text("Отмена") } },
        confirmButton = { Button(onClick = accept) { Text("Подтвердить") } })
}

@Composable
private fun EditDialog(title: String, close: () -> Unit, accept: () -> Unit, fields: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(title) }, text = {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp), content = fields)
    }, dismissButton = { TextButton(onClick = close) { Text("Отмена") } },
        confirmButton = { Button(onClick = accept) { Text("Сохранить") } })
}

private fun number(value: String) = value.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

@Composable
internal fun MedicationEditor(preferences: Preferences, old: Medication?, close: () -> Unit, save: Update) {
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var form by remember { mutableStateOf(old?.form ?: Tracker.forms.keys.first()) }
    var unit by remember { mutableStateOf(old?.unit ?: Tracker.forms.getValue(form).second.first()) }
    var quantity by remember { mutableStateOf("0") }
    var threshold by remember { mutableStateOf(old?.warningThreshold?.let(::amount) ?: preferences.stockThreshold.toString()) }
    var packageSize by remember { mutableStateOf(old?.packageQuantity?.let(::amount).orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val formRule = Tracker.forms[form]
    EditDialog(if (old == null) "Новый препарат" else "Изменить препарат", close, accept = {
        val initial = number(quantity)
        val limit = number(threshold)
        val mode = old?.trackingMode ?: formRule?.first.orEmpty()
        val pack = number(packageSize)
        if (name.isBlank() || limit == null || initial == null || limit < 0 || initial < 0 ||
            (mode != "precise" && (limit % 1 != 0.0 || initial % 1 != 0.0))) {
            error = "Укажи название и корректные количества для выбранного режима."
        } else if (packageSize.isNotBlank() && (pack == null || pack <= 0 || (mode != "precise" && pack % 1 != 0.0))) {
            error = "Укажи положительное количество в упаковке или оставь поле пустым."
        } else {
            val item = old?.copy(name = name, warningThreshold = limit)
                ?: Tracker.newMedication(name, form, mode, unit, limit)
            save { Tracker.saveMedication(it, item.copy(packageQuantity = pack), initial) }
        }
    }) {
        Input("Название", name, { name = it })
        if (old == null && formRule != null) {
            Choice("Форма выпуска", form, Tracker.forms.keys.map { it to it }) {
                form = it
                unit = Tracker.forms.getValue(it).second.first()
            }
            val mode = when (formRule.first) { "precise" -> "Дробное количество"; "usage" -> "Без автосписания"; else -> "Целые единицы" }
            Hint("Режим: $mode")
            Choice("Единица учёта", unit, formRule.second.map { it to it }) { unit = it }
            Input("Начальный остаток", quantity, { quantity = it }, numeric = true)
        } else if (old != null) {
            Hint("${old.form} · ${old.unit}")
        }
        Input("Порог предупреждения", threshold, { threshold = it }, numeric = true)
        Input("Количество в упаковке ($unit)", packageSize, { packageSize = it }, numeric = true)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun StockEditor(item: Medication, action: String, close: () -> Unit, save: Update) {
    var quantity by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var direction by remember { mutableStateOf("increase") }
    var error by remember { mutableStateOf<String?>(null) }
    val isAdjustment = action == "manual_adjustment"
    EditDialog(if (isAdjustment) "Корректировка остатка" else "Пополнить остаток", close, accept = {
        val count = number(quantity)
        if (count == null || count <= 0 || (item.trackingMode != "precise" && count % 1 != 0.0) ||
            (isAdjustment && direction == "decrease" && count > item.quantity) || reason.isBlank()) {
            error = "Укажи допустимое количество и причину операции."
        } else save { Tracker.stock(it, StockOperation(item.id, action, count, reason.trim(),
            direction = direction.takeIf { isAdjustment })) }
    }) {
        Hint("${item.name} · ${amount(item.quantity)} ${item.unit}")
        if (isAdjustment) Choice("Направление", direction, listOf("increase" to "Увеличить", "decrease" to "Уменьшить")) { direction = it }
        Input("Количество (${item.unit})", quantity, { quantity = it }, numeric = true)
        Input("Причина", reason, { reason = it })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun MedicationPicker(items: List<Medication>, selected: String, close: () -> Unit, select: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    val sorted = remember(items) { items.sortedWith(compareBy(russianNames) { it.name }) }
    val matches = remember(sorted, search) { sorted.filter { it.name.contains(search.trim(), ignoreCase = true) } }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large) {
            BoxWithConstraints {
                val listHeight = maxHeight * .65f
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Выбрать препарат", style = MaterialTheme.typography.titleLarge)
                    Input("Поиск по названию", search, { search = it })
                    LazyColumn(Modifier.fillMaxWidth().heightIn(min = 96.dp, max = listHeight)
                        .weight(1f, fill = false)) {
                        if (matches.isEmpty()) item { Hint("Препараты не найдены.") }
                        items(matches, key = { it.id }) { item ->
                            TextButton(onClick = { select(item.id) }, modifier = Modifier.fillMaxWidth()) {
                                Text(item.name, modifier = Modifier.weight(1f),
                                    color = if (item.id == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                    TextButton(onClick = close, modifier = Modifier.align(Alignment.End)) { Text("Отмена") }
                }
            }
        }
    }
}

@Composable
internal fun ScheduleEditor(data: TrackerData, existing: Schedule?, close: () -> Unit, save: Update) {
    val items = data.inventory.filterNot { it.archived }
    if (items.isEmpty()) return
    val context = LocalContext.current
    var medication by remember { mutableStateOf(existing?.medicationId ?: items.first().id) }
    var dosage by remember { mutableStateOf(existing?.dosage.orEmpty()) }
    var quantity by remember { mutableStateOf(existing?.quantityPerIntake?.let(::amount) ?: "1") }
    var days by remember { mutableStateOf(existing?.days?.toSet() ?: (1..7).toSet()) }
    var times by remember { mutableStateOf(existing?.times?.map { it.time } ?: listOf("08:00")) }
    var start by remember { mutableStateOf(existing?.startDate?.let(LocalDate::parse) ?: LocalDate.now()) }
    var end by remember { mutableStateOf(existing?.endDate?.let(LocalDate::parse)) }
    var dateTarget by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val item = items.first { it.id == medication }
    var pickingMedication by remember { mutableStateOf(false) }
    val hasHistory = existing != null && data.medicationHistory.values.any { records -> records.any { it.scheduleId == existing.id } }
    fun pickTime(old: String?) {
        val oldTime = LocalTime.parse(old ?: "08:00")
        TimePickerDialog(context, { _, hour, minute ->
            val value = LocalTime.of(hour, minute).format(clockFormat)
            if (value in times && value != old) error = "Это время уже добавлено."
            else {
                times = (times.filterNot { it == old } + value).sorted()
                error = null
            }
        }, oldTime.hour, oldTime.minute, true).show()
    }
    EditDialog(if (existing == null) "Новое расписание" else "Изменить расписание", close, accept = {
        val count = number(quantity)
        if (dosage.isBlank() || count == null || count <= 0 || (item.trackingMode != "precise" && count % 1 != 0.0) ||
            days.isEmpty() || times.isEmpty() || end?.isBefore(start) == true) {
            error = "Проверь дозировку, количество, дни, время и даты курса."
        } else save { Tracker.saveSchedule(it, existing, medication, dosage, count, times, days.toList(),
            start.toString(), end?.toString()) }
    }) {
        if (hasHistory) Hint(item.name)
        else {
            Hint("Препарат")
            OutlinedButton(onClick = { pickingMedication = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Выбрать препарат · ${item.name}")
            }
        }
        Input("Дозировка", dosage, { dosage = it })
        Input("На один приём (${item.unit})", quantity, { quantity = it }, numeric = true)
        OutlinedButton(onClick = { dateTarget = "start" }) { Text("Начало: ${start.format(fullDay)}") }
        OutlinedButton(onClick = { dateTarget = "end" }) { Text("Окончание: ${end?.format(fullDay) ?: "без окончания"}") }
        if (end != null) TextButton(onClick = { end = null }) { Text("Убрать дату окончания") }
        Hint("Дни приёма")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            weekdays.forEachIndexed { index, label ->
                val day = index + 1
                val selected = day in days
                val colors = MaterialTheme.colorScheme
                val shape = RoundedCornerShape(10.dp)
                Box(Modifier.weight(1f).heightIn(min = 44.dp).clip(shape)
                    .background(if (selected) colors.secondaryContainer else colors.surface)
                    .border(1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
                    .toggleable(value = selected, role = Role.Checkbox,
                        onValueChange = { checked -> days = if (checked) days + day else days - day }),
                    contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 12.sp, maxLines = 1,
                        color = if (selected) colors.onSecondaryContainer else colors.onSurface)
                }
            }
        }
        Hint("Время приёма")
        for (time in times) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickTime(time) }) { Text(time) }
            TextButton(onClick = { times = times - time }) { Text("Убрать") }
        }
        TextButton(onClick = { pickTime(null) }) { Text("+ Добавить время") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if (pickingMedication) MedicationPicker(items, medication, { pickingMedication = false }) {
        medication = it
        pickingMedication = false
    }
    dateTarget?.let { target ->
        CalendarDialog((if (target == "start") start else end) ?: start, { dateTarget = null }) {
            if (target == "start") start = it else end = it
            dateTarget = null
        }
    }
}

@Composable
internal fun PreferencesScreen(
    preferences: Preferences, working: Boolean,
    applyApplication: ((Preferences) -> Preferences) -> Unit, saveReminders: (Boolean, Int) -> Unit,
    requestNotification: () -> Unit, requestExact: () -> Unit, canNotify: Boolean,
    canScheduleExactly: Boolean, export: () -> Unit, import: () -> Unit, clear: () -> Unit
) {
    var threshold by remember { mutableStateOf(preferences.stockThreshold.toString()) }
    var enabled by remember(preferences.remindersEnabled) { mutableStateOf(preferences.remindersEnabled) }
    var lead by remember(preferences.reminderLead) { mutableStateOf(preferences.reminderLead.toString()) }
    var warning by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    SheetCard {
        Text("Приложение", style = MaterialTheme.typography.titleMedium)
        Choice("Тема", preferences.theme, listOf("system" to "Как в системе", "light" to "Светлая", "dark" to "Тёмная")) { theme ->
            applyApplication { it.copy(theme = theme) }
        }
        Choice("Стартовая вкладка", preferences.startPage,
            listOf("todayPage" to "Сегодня", "schedulePage" to "Расписание", "stockPage" to "Склад")) { page ->
            applyApplication { it.copy(startPage = page) }
        }
        Choice("Начальная дата в истории", preferences.historyDate, listOf("latest" to "Последняя дата с записями", "today" to "Сегодня")) { date ->
            applyApplication { it.copy(historyDate = date) }
        }
        Input("Порог остатка для новых препаратов", threshold, { value ->
            threshold = value
            value.toIntOrNull()?.takeIf { it >= 0 }?.let { limit ->
                applyApplication { it.copy(stockThreshold = limit) }
            }
        }, numeric = true)
        if (threshold.toIntOrNull()?.let { it >= 0 } != true) {
            Text("Введи целое число от 0.", color = MaterialTheme.colorScheme.error)
        }
        Hint("Порог можно изменить в карточке препарата.")
    }
    SheetCard {
        Text("Напоминания о приёме", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Включить уведомления")
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        Input("За сколько минут напомнить", lead, { lead = it }, numeric = true)
        Hint("0 означает время по расписанию.")
        if (enabled && !canNotify) {
            OutlinedButton(onClick = requestNotification) { Text("Разрешить уведомления") }
        }
        if (enabled && !canScheduleExactly) {
            Hint("Без разрешения Android может доставлять уведомления с задержкой.")
            OutlinedButton(onClick = requestExact) { Text("Разрешить точное время") }
        }
        Button(enabled = !working, onClick = {
            val minutes = lead.toIntOrNull()
            if (minutes == null || minutes !in 0..1440) {
                warning = "Время напоминания — от 0 до 1440 минут."
            } else {
                warning = null
                saveReminders(enabled, minutes)
            }
        }) { Text("Сохранить напоминания") }
        warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    SheetCard {
        Text("Резервная копия", style = MaterialTheme.typography.titleMedium)
        Hint("JSON включает данные и настройки. Импорт доступен для пустой базы.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !working, onClick = export) { Text("Скачать JSON") }
            FilledTonalButton(enabled = !working, onClick = import) { Text("Импортировать") }
        }
    }
    SheetCard {
        Text("Очистка базы SQLite", style = MaterialTheme.typography.titleMedium)
        TextButton(enabled = !working, onClick = { confirmClear = true }) {
            Text("Очистить базу", color = MaterialTheme.colorScheme.error)
        }
    }
    if (confirmClear) ConfirmDialog("Очистить базу?", "Будут удалены препараты, расписания и история. Это действие нельзя отменить.",
        close = { confirmClear = false }, accept = { confirmClear = false; clear() })
}

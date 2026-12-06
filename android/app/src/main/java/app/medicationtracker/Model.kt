package app.medicationtracker

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID

internal val json = GsonBuilder().serializeNulls().setPrettyPrinting().create()
internal val clockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
internal fun newId(kind: String) = "$kind-${UUID.randomUUID()}"
private fun now() = Instant.now().toString()

data class Preferences(
    val theme: String = "system", val startPage: String = "todayPage",
    val historyDate: String = "latest", val stockThreshold: Int = 0,
    val remindersEnabled: Boolean = false, val reminderLead: Int = 10
)

data class Medication(
    val id: String, val name: String, val form: String, val trackingMode: String,
    val quantity: Double, val unit: String, val warningThreshold: Double,
    val createdAt: String, val updatedAt: String, val archived: Boolean = false,
    val archivedAt: String? = null,
    val packageQuantity: Double? = null
)

data class DoseTime(val id: String, val time: String)
data class Schedule(
    val id: String, val medicationId: String, val dosage: String,
    val quantityPerIntake: Double, val times: List<DoseTime>, val days: List<Int>,
    val createdAt: String, val updatedAt: String, val active: Boolean = true,
    val startDate: String, val endDate: String? = null, val deletedAt: String? = null
)

data class Snapshot(
    val name: String, val form: String, val dosage: String, val quantity: Double,
    val unit: String, val trackingMode: String
)

data class Intake(
    val id: String, val eventId: String, val scheduleId: String, val timeId: String,
    val medicationId: String, val scheduledDate: String, val scheduledTime: String,
    val takenAt: String, val medicationSnapshot: Snapshot, val status: String = "taken",
    val undoneAt: String? = null, val undoOperationId: String? = null
)

data class StockOperation(
    val medicationId: String, val type: String, val quantity: Double, val reason: String = "",
    val id: String = newId("operation"), val createdAt: String = now(),
    val direction: String? = null, val relatedOperationId: String? = null,
    val intakeEventId: String? = null, val intakeRecordId: String? = null
)

data class Event(
    val id: String, val scheduleId: String, val timeId: String, val medicationId: String,
    val date: String, val time: String, val snapshot: Snapshot, val record: Intake? = null
)

data class TrackerData(
    val version: Int = 2, val inventory: List<Medication> = emptyList(),
    val schedules: List<Schedule> = emptyList(), val medicationHistory: Map<String, List<Intake>> = emptyMap(),
    val inventoryHistory: List<StockOperation> = emptyList(), val preferences: Preferences? = null
) {
    val settings get() = preferences ?: Preferences()
    val empty get() = inventory.isEmpty() && schedules.isEmpty() && medicationHistory.isEmpty() && inventoryHistory.isEmpty()
}

object Backup {
    fun parse(text: String): TrackerData {
        try {
            val root = JsonParser.parseString(text.trimStart('\uFEFF')).asJsonObject
            val wrapped = root.getAsJsonObject("data")?.get("medicationAppDataV2")
            val snapshot = if (wrapped == null) root else JsonParser.parseString(wrapped.asString).asJsonObject
            require(snapshot.get("version")?.asInt == 2) { "Поддерживается JSON версии 2." }
            require(listOf("inventory", "schedules", "inventoryHistory").all { snapshot[it]?.isJsonArray == true } &&
                snapshot["medicationHistory"]?.isJsonObject == true) { "В файле отсутствуют разделы данных." }
            return json.fromJson(snapshot, TrackerData::class.java).also(Tracker::validate)
        } catch (error: IllegalArgumentException) {
            throw error
        } catch (error: Exception) {
            throw IllegalArgumentException("Не удалось прочитать структуру резервной копии.", error)
        }
    }

    fun encode(data: TrackerData): String {
        val snapshot = json.toJsonTree(data).asJsonObject
        if (data.preferences == null) snapshot.remove("preferences")
        return json.toJson(snapshot)
    }
}

object Tracker {
    private val modes = setOf("precise", "unit", "usage")
    val forms = linkedMapOf(
        "Таблетки" to ("precise" to listOf("таблетки")), "Капсулы" to ("unit" to listOf("капсулы")),
        "Ампулы" to ("unit" to listOf("ампулы")), "Саше" to ("unit" to listOf("саше")),
        "Раствор" to ("precise" to listOf("мл")), "Капли" to ("precise" to listOf("мл", "капли")),
        "Сироп" to ("precise" to listOf("мл")), "Мазь" to ("usage" to listOf("г", "тубы")),
        "Крем" to ("usage" to listOf("г", "тубы")), "Гель" to ("usage" to listOf("г", "тубы")),
        "Спрей" to ("usage" to listOf("флаконы"))
    )

    private fun validQuantity(value: Double, mode: String, minimum: Double = 0.0) =
        value.isFinite() && value >= minimum && (mode == "precise" || value % 1 == 0.0)

    fun validate(data: TrackerData) {
        require(data.version == 2)
        val prefs = data.settings
        require(prefs.theme in setOf("system", "dark", "light") &&
            prefs.startPage in setOf("todayPage", "schedulePage", "stockPage") &&
            prefs.historyDate in setOf("today", "latest") && prefs.stockThreshold >= 0 && prefs.reminderLead in 0..1440) {
            "Некорректные настройки."
        }
        val medications = data.inventory.associateBy { it.id }
        require(medications.size == data.inventory.size) { "Повторяющиеся ID препаратов." }
        for (item in data.inventory) {
            require(listOf(item.id, item.name, item.form, item.unit).none(String::isBlank) && item.trackingMode in modes &&
                validQuantity(item.quantity, item.trackingMode) && validQuantity(item.warningThreshold, item.trackingMode)) {
                "Некорректная карточка препарата."
            }
            Instant.parse(item.createdAt)
            Instant.parse(item.updatedAt)
            require(item.packageQuantity == null ||
                (item.packageQuantity > 0 && validQuantity(item.packageQuantity, item.trackingMode))) {
                "Некорректное количество в упаковке."
            }
        }
        require(data.schedules.map { it.id }.toSet().size == data.schedules.size) { "Повторяющиеся ID расписаний." }
        for (schedule in data.schedules) {
            val item = requireNotNull(medications[schedule.medicationId]) { "В расписании указан отсутствующий препарат." }
            require(schedule.id.isNotBlank() && schedule.dosage.isNotBlank() && schedule.days.isNotEmpty() &&
                schedule.days.toSet().size == schedule.days.size && schedule.days.all { it in 1..7 } &&
                schedule.times.isNotEmpty() && schedule.times.map { it.id }.toSet().size == schedule.times.size &&
                schedule.times.map { it.time }.toSet().size == schedule.times.size &&
                schedule.quantityPerIntake > 0 && validQuantity(schedule.quantityPerIntake, item.trackingMode) &&
                !(schedule.active && item.archived)) { "Некорректное расписание." }
            require(schedule.times.all { it.id.isNotBlank() && validTime(it.time) }) { "Некорректное время приёма." }
            val start = LocalDate.parse(schedule.startDate)
            require(schedule.endDate == null || LocalDate.parse(schedule.endDate) >= start) { "Неверные даты курса." }
        }
        val records = data.medicationHistory.values.flatten()
        require(records.map { it.id }.toSet().size == records.size && records.map { it.eventId }.toSet().size == records.size) {
            "Повторяющиеся записи истории."
        }
        for ((day, entries) in data.medicationHistory) {
            LocalDate.parse(day)
            for (record in entries) {
                val snapshot = record.medicationSnapshot
                require(record.id.isNotBlank() && record.eventId.isNotBlank() && record.medicationId.isNotBlank() &&
                    record.scheduleId.isNotBlank() && record.timeId.isNotBlank() && record.scheduledDate == day &&
                    validTime(record.scheduledTime) && record.status in setOf("taken", "undone") &&
                    listOf(snapshot.name, snapshot.form, snapshot.dosage, snapshot.unit).none(String::isBlank) &&
                    snapshot.trackingMode in modes && snapshot.quantity > 0 && validQuantity(snapshot.quantity, snapshot.trackingMode)) {
                    "Некорректная запись истории приёма."
                }
                Instant.parse(record.takenAt)
                if (record.status == "undone") Instant.parse(requireNotNull(record.undoneAt))
            }
        }
        val operations = data.inventoryHistory.associateBy { it.id }
        val intakeRecords = records.associateBy { it.id }
        val intakeOperations = data.inventoryHistory.filter { it.type == "intake" }.groupBy { it.intakeRecordId }
        val undoOperations = data.inventoryHistory.filter { it.type == "intake_undo" }.groupBy { it.relatedOperationId }
        require(operations.size == data.inventoryHistory.size) { "Повторяющиеся складские операции." }
        for (op in data.inventoryHistory) {
            val item = requireNotNull(medications[op.medicationId]) { "Складская операция без препарата." }
            require(op.id.isNotBlank() && op.type in setOf("initial", "replenishment", "manual_adjustment", "usage", "intake", "intake_undo") &&
                op.quantity > 0 && validQuantity(op.quantity, item.trackingMode) &&
                (if (op.type == "manual_adjustment") op.direction in setOf("increase", "decrease") else op.direction == null)) {
                "Некорректная складская операция."
            }
            if (op.type == "intake") require(intakeRecords.containsKey(op.intakeRecordId)) { "Операция приёма без записи." }
            if (op.type == "intake_undo") require(operations[op.relatedOperationId]?.type == "intake") { "Отмена без исходной операции." }
            Instant.parse(op.createdAt)
        }
        for (record in records) {
            val op = requireNotNull(intakeOperations[record.id]?.singleOrNull()) { "Запись приёма без складской операции." }
            require(op.medicationId == record.medicationId && op.intakeEventId == record.eventId &&
                op.quantity == record.medicationSnapshot.quantity) { "Нарушена связь истории со складом." }
            val undo = undoOperations[op.id].orEmpty()
            require(if (record.status == "taken") undo.isEmpty() else
                undo.singleOrNull()?.let { it.id == record.undoOperationId && it.quantity == op.quantity && it.medicationId == op.medicationId } == true) {
                "Нарушена связь отмены приёма со складом."
            }
        }
    }

    private fun validTime(time: String) = runCatching { LocalTime.parse(time).format(clockFormat) == time }.getOrDefault(false)

    fun events(data: TrackerData, date: LocalDate, history: Boolean = false): List<Event> {
        val day = date.toString()
        val records = data.medicationHistory[day].orEmpty().associateBy { it.eventId }
        val items = data.inventory.associateBy { it.id }
        val planned = data.schedules.asSequence().filter { it.active && day >= it.startDate &&
            (it.endDate == null || day <= it.endDate) && date.dayOfWeek.value in it.days }.flatMap { schedule ->
            val item = items[schedule.medicationId]?.takeUnless { it.archived } ?: return@flatMap emptySequence()
            schedule.times.asSequence().map { eventForDose(item, schedule, it, day, records) }
        }.associateBy { it.id }.toMutableMap()
        if (history) {
            for (record in records.values) {
                planned[record.eventId] = Event(record.eventId, record.scheduleId, record.timeId,
                    record.medicationId, day, record.scheduledTime, record.medicationSnapshot, record)
            }
        }
        return planned.values.sortedWith(compareBy(Event::time, { it.snapshot.name }, Event::id))
    }

    internal fun eventForDose(
        item: Medication, schedule: Schedule, time: DoseTime, day: String, records: Map<String, Intake>
    ): Event {
        val id = "${schedule.id}:${time.id}:$day"
        return Event(id, schedule.id, time.id, item.id, day, time.time,
            Snapshot(item.name, item.form, schedule.dosage, schedule.quantityPerIntake, item.unit, item.trackingMode),
            records[id])
    }

    fun saveMedication(data: TrackerData, item: Medication, initialQuantity: Double = 0.0): TrackerData {
        val previous = data.inventory.find { it.id == item.id }
        if (previous != null) {
            return data.copy(inventory = data.inventory.map { if (it.id == item.id)
                it.copy(name = item.name.trim(), warningThreshold = item.warningThreshold,
                    packageQuantity = item.packageQuantity, updatedAt = now()) else it })
        }
        require(validQuantity(initialQuantity, item.trackingMode)) { "Проверьте начальный остаток." }
        val next = data.copy(inventory = data.inventory + item.copy(quantity = 0.0))
        return if (initialQuantity == 0.0) next else stock(next, StockOperation(item.id, "initial", initialQuantity, "Начальный остаток"))
    }

    fun newMedication(name: String, form: String, mode: String, unit: String, threshold: Double): Medication =
        Medication(newId("medication"), name.trim(), form, mode, 0.0, unit.trim(), threshold, now(), now())

    fun toggleArchive(data: TrackerData, id: String, today: LocalDate = LocalDate.now()): TrackerData {
        val item = data.inventory.first { it.id == id }
        if (item.archived) return data.copy(inventory = data.inventory.map {
            if (it.id == id) it.copy(archived = false, archivedAt = null, updatedAt = now()) else it
        })
        val date = today.toString()
        val activeSchedules = data.schedules.filter { it.medicationId == id && it.active }
        require(activeSchedules.all { it.endDate != null && it.endDate < date }) {
            "Сначала отключите действующие и будущие расписания этого препарата."
        }
        val hasHistory = data.schedules.any { it.medicationId == id } ||
            data.inventoryHistory.any { it.medicationId == id } ||
            data.medicationHistory.values.any { records -> records.any { it.medicationId == id } }
        val timestamp = now()
        val endedIds = activeSchedules.map { it.id }.toSet()
        return data.copy(
            inventory = if (!hasHistory) data.inventory.filterNot { it.id == id } else data.inventory.map {
                if (it.id == id) it.copy(archived = true, archivedAt = timestamp, updatedAt = timestamp) else it
            },
            schedules = data.schedules.map {
                if (it.id in endedIds) it.copy(active = false, updatedAt = timestamp) else it
            }
        )
    }

    fun saveSchedule(data: TrackerData, existing: Schedule?, medicationId: String, dosage: String,
                     quantity: Double, times: List<String>, days: List<Int>, start: String, end: String?): TrackerData {
        require(existing == null || existing.medicationId == medicationId ||
            data.medicationHistory.values.none { records -> records.any { it.scheduleId == existing.id } }) {
            "У расписания уже есть история приёмов. Препарат изменить нельзя."
        }
        val schedule = Schedule(existing?.id ?: newId("schedule"), medicationId, dosage.trim(), quantity,
            times.map { time -> existing?.times?.find { it.time == time } ?: DoseTime(newId("time"), time) },
            days.sorted(), existing?.createdAt ?: now(), now(), startDate = start, endDate = end)
        return data.copy(schedules = if (existing == null) data.schedules + schedule else
            data.schedules.map { if (it.id == existing.id) schedule else it })
    }

    fun deleteSchedule(data: TrackerData, id: String) = data.copy(schedules = data.schedules.map {
        if (it.id == id) it.copy(active = false, deletedAt = now()) else it
    })

    fun stock(data: TrackerData, operation: StockOperation): TrackerData {
        val medication = data.inventory.first { it.id == operation.medicationId }
        require(!medication.archived && operation.quantity > 0 && validQuantity(operation.quantity, medication.trackingMode)) {
            "Некорректное количество для этого режима учёта."
        }
        val delta = when (operation.type) {
            "initial", "replenishment" -> operation.quantity
            "manual_adjustment" -> if (operation.direction == "increase") operation.quantity else -operation.quantity
            "intake" -> if (medication.trackingMode == "usage") 0.0 else -operation.quantity
            "intake_undo" -> if (medication.trackingMode == "usage") 0.0 else operation.quantity
            else -> error("Неизвестная складская операция.")
        }
        val balance = BigDecimal.valueOf(medication.quantity).add(BigDecimal.valueOf(delta))
        val nextQuantity = balance.toDouble()
        require(balance.signum() >= 0 && nextQuantity.isFinite()) { "Недостаточно препарата на складе." }
        return data.copy(inventory = data.inventory.map {
            if (it.id == medication.id) it.copy(quantity = nextQuantity, updatedAt = now()) else it
        }, inventoryHistory = data.inventoryHistory + operation)
    }

    fun confirm(data: TrackerData, event: Event): TrackerData {
        val current = events(data, LocalDate.parse(event.date)).firstOrNull { it.id == event.id }
        require(current != null && current.record == null) { "Приём был изменён или уже отмечен." }
        val record = Intake(newId("intake"), current.id, current.scheduleId, current.timeId,
            current.medicationId, current.date, current.time, now(), current.snapshot)
        val next = stock(data, StockOperation(current.medicationId, "intake", current.snapshot.quantity,
            "Приём препарата", intakeEventId = current.id, intakeRecordId = record.id))
        return next.copy(medicationHistory = next.medicationHistory +
            (current.date to (next.medicationHistory[current.date].orEmpty() + record)))
    }

    fun undo(data: TrackerData, event: Event): TrackerData {
        val records = data.medicationHistory[event.date].orEmpty()
        val record = requireNotNull(records.firstOrNull { it.eventId == event.id && it.status == "taken" }) { "Приём уже отменён." }
        val original = data.inventoryHistory.single { it.intakeRecordId == record.id && it.type == "intake" }
        val operation = StockOperation(original.medicationId, "intake_undo", original.quantity,
            "Отмена подтверждения приёма", relatedOperationId = original.id)
        val next = stock(data, operation)
        return next.copy(medicationHistory = next.medicationHistory + (event.date to records.map {
            if (it.id == record.id) it.copy(status = "undone", undoneAt = now(), undoOperationId = operation.id) else it
        }))
    }
}

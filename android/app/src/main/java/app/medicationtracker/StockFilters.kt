package app.medicationtracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.Collator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private val russianCollator = Collator.getInstance(russian).apply { strength = Collator.PRIMARY }
internal val russianNames = Comparator<String> { left, right -> russianCollator.compare(left, right) }

internal data class StockFilter(
    val kind: String = "", val order: String = "", val from: String = "", val to: String = ""
) {
    fun includesDate(timestamp: String?): Boolean {
        if (from.isEmpty() && to.isEmpty()) return true
        val day = timestamp?.let { Instant.parse(it).atZone(ZoneId.systemDefault()).toLocalDate().toString() } ?: return false
        return (from.isEmpty() || day >= from) && (to.isEmpty() || day <= to)
    }
    companion object {
        val Saver = Saver<StockFilter, ArrayList<String>>(
            save = { arrayListOf(it.kind, it.order, it.from, it.to) },
            restore = { StockFilter(it[0], it[1], it[2], it[3]) }
        )
    }
}

internal fun Medication.stockStatus() = when {
    quantity == 0.0 -> "empty"
    quantity <= warningThreshold -> "low"
    else -> "available"
}

@Composable
internal fun StockFilterDialog(tab: Int, initial: StockFilter, close: () -> Unit, apply: (StockFilter) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var dateSide by remember { mutableStateOf<String?>(null) }
    val orders = when (tab) {
        0 -> listOf("" to "По названию", "least" to "Сначала меньший остаток", "most" to "Сначала больший остаток")
        1 -> listOf("" to "По названию", "new" to "Сначала недавние", "old" to "Сначала давние")
        else -> listOf("" to "Сначала новые", "old" to "Сначала старые")
    }
    val valid = draft.from.isEmpty() || draft.to.isEmpty() || draft.from <= draft.to
    AlertDialog(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("Фильтры") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("Сортировка", draft.order, orders) { draft = draft.copy(order = it) }
                if (tab == 0) {
                    Choice("Остаток", draft.kind, listOf("" to "Все", "available" to "Есть",
                        "low" to "Мало", "empty" to "Закончились")) { draft = draft.copy(kind = it) }
                }
                if (tab == 2) {
                    val kinds = listOf("initial", "replenishment", "manual_adjustment", "usage", "intake", "intake_undo")
                    Choice("Тип операции", draft.kind, listOf("" to "Все") + kinds.map { it to operationLabel(it) }) {
                        draft = draft.copy(kind = it)
                    }
                }
                if (tab != 0) {
                    Hint(if (tab == 1) "Дата архивации" else "Период операций")
                    OutlinedButton(onClick = { dateSide = "from" }) { Text("С: ${draft.from.ifEmpty { "любой даты" }}") }
                    OutlinedButton(onClick = { dateSide = "to" }) { Text("По: ${draft.to.ifEmpty { "любую дату" }}") }
                    if (!valid) Text("Дата начала позже даты окончания.", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { draft = StockFilter() }) { Text("Сбросить фильтры") }
            }
        },
        confirmButton = { Button(enabled = valid, onClick = { apply(draft) }) { Text("Применить") } },
        dismissButton = { TextButton(onClick = close) { Text("Отмена") } })
    dateSide?.let { side ->
        val current = (if (side == "from") draft.from else draft.to).ifEmpty { LocalDate.now().toString() }
        CalendarDialog(LocalDate.parse(current), { dateSide = null }) {
            draft = if (side == "from") draft.copy(from = it.toString()) else draft.copy(to = it.toString())
            dateSide = null
        }
    }
}

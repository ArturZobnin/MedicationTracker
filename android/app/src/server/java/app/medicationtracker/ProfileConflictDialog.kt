package app.medicationtracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.text.NumberFormat

internal fun <T> differenceCount(phone: List<T>, server: List<T>, key: (T) -> String): Int {
    val local = phone.associateBy(key)
    val remote = server.associateBy(key)
    return (local.keys + remote.keys).count { local[it] != remote[it] }
}

@Composable
internal fun ProfileConflictDialog(
    conflict: ProfileConflict,
    close: () -> Unit,
    resolve: (ConflictChoice) -> Unit
) {
    var choice by remember(conflict) { mutableStateOf<ConflictChoice?>(null) }
    val remote = conflict.remote
    val local = conflict.local
    val changedMedications = remember(conflict) {
        val phone = local.inventory.associateBy { it.id }
        val server = remote?.inventory.orEmpty().associateBy { it.id }
        (phone.keys + server.keys).mapNotNull { id ->
            val here = phone[id]
            val there = server[id]
            if (here == there) null else here to there
        }.sortedBy { (here, there) -> here?.name ?: there?.name }
    }
    val counts = remember(conflict) {
        listOf(
            "Препараты" to changedMedications.size,
            "Расписания" to differenceCount(local.schedules, remote?.schedules.orEmpty()) { it.id },
            "Приёмы в истории" to differenceCount(local.medicationHistory.values.flatten(),
                remote?.medicationHistory?.values?.flatten().orEmpty()) { it.id },
            "Складские операции" to differenceCount(local.inventoryHistory, remote?.inventoryHistory.orEmpty()) { it.id }
        )
    }
    val number = remember { NumberFormat.getNumberInstance(russian).apply { maximumFractionDigits = 8 } }
    fun describe(medication: Medication?): String = medication?.let {
        "${number.format(it.quantity)} ${it.unit}" + if (it.archived) " · в архиве" else ""
    } ?: "Отсутствует"

    AlertDialog(
        onDismissRequest = close,
        title = { Text("Конфликт синхронизации") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text("Выбранная копия заменит другую целиком. Перед заменой приложение сохранит резервные копии.") }
                item {
                    Text("Различия", style = MaterialTheme.typography.titleSmall)
                    counts.forEach { (label, count) -> Text("$label — $count") }
                }
                items(changedMedications) { (here, there) ->
                    Text(here?.name ?: requireNotNull(there).name, style = MaterialTheme.typography.titleSmall)
                    Text("Телефон — ${describe(here)}")
                    val serverName = there?.name?.takeIf { here != null && here.name != it }
                    Text("Сервер — ${serverName?.let { "$it · " }.orEmpty()}${describe(there)}")
                }
                item {
                    Text("Какую копию сохранить?", style = MaterialTheme.typography.titleSmall)
                    ConflictChoice.entries.forEach { candidate ->
                        val enabled = candidate != ConflictChoice.Server || remote != null
                        Row(
                            Modifier.fillMaxWidth().selectable(choice == candidate, enabled = enabled,
                                role = Role.RadioButton) { choice = candidate }.heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(choice == candidate, onClick = null, enabled = enabled)
                            Text(if (candidate == ConflictChoice.Phone) "Данные с телефона" else "Данные с сервера")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = choice != null, onClick = { choice?.let(resolve) }) { Text("Применить") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Отмена") } }
    )
}

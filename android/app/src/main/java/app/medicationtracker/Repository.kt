package app.medicationtracker

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "sent_reminders", primaryKeys = ["eventId"])
data class SentReminder(val eventId: String, val date: String)

@Dao
interface TrackerDao {
    @Query("SELECT eventId FROM sent_reminders WHERE date >= :earliest")
    suspend fun reminded(earliest: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun claim(reminder: SentReminder): Long

    @Query("DELETE FROM sent_reminders WHERE date < :earliest")
    suspend fun prune(earliest: String)

    @Query("DELETE FROM sent_reminders")
    suspend fun clearReminders()
}

@Database(
    entities = [MedicationRow::class, ScheduleRow::class, IntakeDayRow::class, IntakeRow::class,
        OperationRow::class, PreferencesRow::class, SentReminder::class],
    version = 2,
    exportSchema = true
)
abstract class TrackerDatabase : RoomDatabase() {
    abstract fun tracker(): TrackerDao
}

class TrackerRepository internal constructor(private val database: TrackerDatabase) {
    private val dao = database.tracker()

    suspend fun read(): TrackerData = database.withTransaction {
        read(database.openHelper.writableDatabase)
    }

    private fun read(db: SupportSQLiteDatabase): TrackerData {
        fun <T> rows(table: String, type: Class<T>): List<T> =
            db.query("SELECT json FROM $table ORDER BY position").use { cursor ->
                buildList { while (cursor.moveToNext()) add(json.fromJson(cursor.getString(0), type)) }
            }

        val history = db.query("SELECT id FROM intake_days ORDER BY position").use { cursor ->
            buildMap<String, List<Intake>> {
                while (cursor.moveToNext()) put(cursor.getString(0), emptyList())
            }.toMutableMap()
        }
        history.putAll(rows("intake_records", Intake::class.java).groupBy { it.scheduledDate })
        return TrackerData(
            inventory = rows("medications", Medication::class.java),
            schedules = rows("schedules", Schedule::class.java),
            medicationHistory = history,
            inventoryHistory = rows("inventory_operations", StockOperation::class.java),
            preferences = rows("preferences", Preferences::class.java).singleOrNull()
        )
    }

    suspend fun change(transform: (TrackerData) -> TrackerData): TrackerData = database.withTransaction {
        val db = database.openHelper.writableDatabase
        val before = read(db)
        val after = transform(before)
        Tracker.validate(after)
        writeChanges(db, before, after)
        after
    }

    suspend fun clear(): TrackerData = database.withTransaction {
        val db = database.openHelper.writableDatabase
        val before = read(db)
        val after = TrackerData(preferences = before.preferences)
        writeChanges(db, before, after)
        dao.clearReminders()
        after
    }

    suspend fun reminded(earliest: String) = dao.reminded(earliest).toSet()

    suspend fun claimReminder(event: Event, earliest: String): Boolean = database.withTransaction {
        dao.prune(earliest)
        dao.claim(SentReminder(event.id, event.date)) != -1L
    }

    private data class Entry(val id: String, val position: Int, val value: Any?, val references: List<String> = emptyList()) {
        fun arguments(): List<Any> =
            listOf(position) + listOfNotNull(value?.let(json::toJson)) + references + id
    }

    private enum class Table(val sqlName: String, val columns: String) {
        Medications("medications", "position, json"),
        Days("intake_days", "position"),
        Preferences("preferences", "position, json"),
        Schedules("schedules", "position, json, medicationId"),
        Intakes("intake_records", "position, json, day, eventId"),
        Operations("inventory_operations", "position, json, medicationId")
    }

    private fun entries(data: TrackerData, table: Table): List<Entry> = when (table) {
        Table.Medications -> data.inventory.mapIndexed { i, item -> Entry(item.id, i, item) }
        Table.Days -> data.medicationHistory.keys.mapIndexed { i, day -> Entry(day, i, null) }
        Table.Preferences -> listOfNotNull(data.preferences?.let { Entry("local", 0, it) })
        Table.Schedules -> data.schedules.mapIndexed { i, item -> Entry(item.id, i, item, listOf(item.medicationId)) }
        Table.Intakes -> data.medicationHistory.values.flatten().mapIndexed { i, item ->
            Entry(item.id, i, item, listOf(item.scheduledDate, item.eventId))
        }
        Table.Operations -> data.inventoryHistory.mapIndexed { i, item -> Entry(item.id, i, item, listOf(item.medicationId)) }
    }

    private fun writeChanges(db: SupportSQLiteDatabase, before: TrackerData, after: TrackerData) {
        val previous = Table.entries.associateWith { table -> entries(before, table).associateBy { it.id } }
        val next = Table.entries.associateWith { table -> entries(after, table).associateBy { it.id } }

        // Insert or update parent rows before moving links. Remove children before removing parents.
        for (table in Table.entries) {
            val oldRows = previous.getValue(table)
            val assignments = table.columns.split(", ").joinToString { "$it = ?" }
            for ((id, row) in next.getValue(table)) {
                val old = oldRows[id]
                if (old == row) continue
                val arguments = row.arguments().toTypedArray()
                if (old == null) {
                    val placeholders = arguments.joinToString { "?" }
                    db.execSQL("INSERT INTO ${table.sqlName} (${table.columns}, id) VALUES ($placeholders)", arguments)
                } else {
                    db.execSQL("UPDATE ${table.sqlName} SET $assignments WHERE id = ?", arguments)
                }
            }
        }
        for (table in Table.entries.asReversed()) {
            for (id in previous.getValue(table).keys - next.getValue(table).keys) {
                db.execSQL("DELETE FROM ${table.sqlName} WHERE id = ?", arrayOf(id))
            }
        }
    }

    companion object {
        @Volatile private var instance: TrackerRepository? = null

        fun get(context: Context): TrackerRepository = instance ?: synchronized(this) {
            instance ?: TrackerRepository(
                Room.databaseBuilder(context.applicationContext, TrackerDatabase::class.java, "medication-tracker.sqlite")
                    .addMigrations(migration1To2)
                    .build()
            ).also { instance = it }
        }
    }
}

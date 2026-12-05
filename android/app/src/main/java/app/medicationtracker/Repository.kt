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

@Entity(tableName = "tracker_records", primaryKeys = ["kind", "id"])
data class StoredRecord(val kind: String, val id: String, val position: Int, val json: String)

@Entity(tableName = "sent_reminders", primaryKeys = ["eventId"])
data class SentReminder(val eventId: String, val date: String)

@Dao
interface TrackerDao {
    @Query("SELECT * FROM tracker_records ORDER BY kind, position")
    suspend fun read(): List<StoredRecord>

    @Insert
    suspend fun insert(records: List<StoredRecord>)

    @Query("DELETE FROM tracker_records")
    suspend fun clear()

    @Query("SELECT eventId FROM sent_reminders WHERE date >= :earliest")
    suspend fun reminded(earliest: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun claim(reminder: SentReminder): Long

    @Query("DELETE FROM sent_reminders WHERE date < :earliest")
    suspend fun prune(earliest: String)

    @Query("DELETE FROM sent_reminders")
    suspend fun clearReminders()
}

@Database(entities = [StoredRecord::class, SentReminder::class], version = 1, exportSchema = false)
abstract class TrackerDatabase : RoomDatabase() {
    abstract fun tracker(): TrackerDao
}

class TrackerRepository private constructor(private val database: TrackerDatabase) {
    private val dao = database.tracker()

    suspend fun read(): TrackerData {
        val records = dao.read().groupBy { it.kind }
        fun <T> rows(kind: String, type: Class<T>) = records[kind].orEmpty().map { json.fromJson(it.json, type) }
        val history = records["day"].orEmpty().associate { it.id to emptyList<Intake>() }.toMutableMap()
        history.putAll(rows("intake", Intake::class.java).groupBy { it.scheduledDate })
        return TrackerData(inventory = rows("medication", Medication::class.java),
            schedules = rows("schedule", Schedule::class.java), medicationHistory = history,
            inventoryHistory = rows("operation", StockOperation::class.java),
            preferences = rows("preferences", Preferences::class.java).singleOrNull())
    }

    suspend fun change(transform: (TrackerData) -> TrackerData): TrackerData = database.withTransaction {
        val next = transform(read())
        Tracker.validate(next)
        val records = buildList {
            next.inventory.forEachIndexed { i, item -> add(StoredRecord("medication", item.id, i, json.toJson(item))) }
            next.schedules.forEachIndexed { i, item -> add(StoredRecord("schedule", item.id, i, json.toJson(item))) }
            next.medicationHistory.keys.forEachIndexed { i, day -> add(StoredRecord("day", day, i, "null")) }
            next.medicationHistory.values.flatten().forEachIndexed { i, item -> add(StoredRecord("intake", item.id, i, json.toJson(item))) }
            next.inventoryHistory.forEachIndexed { i, item -> add(StoredRecord("operation", item.id, i, json.toJson(item))) }
            next.preferences?.let { add(StoredRecord("preferences", "local", 0, json.toJson(it))) }
        }
        dao.clear()
        dao.insert(records)
        next
    }

    suspend fun clear(): TrackerData = database.withTransaction {
        val next = TrackerData(preferences = read().preferences)
        dao.clear()
        dao.clearReminders()
        next.preferences?.let { dao.insert(listOf(StoredRecord("preferences", "local", 0, json.toJson(it)))) }
        next
    }

    suspend fun reminded(earliest: String) = dao.reminded(earliest).toSet()
    suspend fun claimReminder(event: Event, earliest: String): Boolean = database.withTransaction {
        dao.prune(earliest)
        dao.claim(SentReminder(event.id, event.date)) != -1L
    }

    companion object {
        @Volatile private var instance: TrackerRepository? = null
        fun get(context: Context): TrackerRepository = instance ?: synchronized(this) {
            instance ?: TrackerRepository(
                Room.databaseBuilder(context.applicationContext, TrackerDatabase::class.java, "medication-tracker.sqlite").build()
            ).also { instance = it }
        }
    }
}

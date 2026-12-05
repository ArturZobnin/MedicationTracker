package app.medicationtracker

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "medications")
data class MedicationRow(@PrimaryKey val id: String, val position: Int, val json: String)

@Entity(
    tableName = "schedules",
    foreignKeys = [ForeignKey(entity = MedicationRow::class, parentColumns = ["id"], childColumns = ["medicationId"])],
    indices = [Index("medicationId")]
)
data class ScheduleRow(@PrimaryKey val id: String, val position: Int, val json: String, val medicationId: String)

@Entity(tableName = "intake_days")
data class IntakeDayRow(@PrimaryKey val id: String, val position: Int)

@Entity(
    tableName = "intake_records",
    foreignKeys = [ForeignKey(entity = IntakeDayRow::class, parentColumns = ["id"], childColumns = ["day"])],
    indices = [Index("day"), Index(value = ["eventId"], unique = true)]
)
data class IntakeRow(@PrimaryKey val id: String, val position: Int, val json: String, val day: String, val eventId: String)

@Entity(
    tableName = "inventory_operations",
    foreignKeys = [ForeignKey(entity = MedicationRow::class, parentColumns = ["id"], childColumns = ["medicationId"])],
    indices = [Index("medicationId")]
)
data class OperationRow(@PrimaryKey val id: String, val position: Int, val json: String, val medicationId: String)

@Entity(tableName = "preferences")
data class PreferencesRow(@PrimaryKey val id: String, val position: Int, val json: String)

internal val migration1To2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE medications (id TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, json TEXT NOT NULL)")
        db.execSQL("CREATE TABLE schedules (id TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, json TEXT NOT NULL, medicationId TEXT NOT NULL REFERENCES medications(id))")
        db.execSQL("CREATE INDEX index_schedules_medicationId ON schedules(medicationId)")
        db.execSQL("CREATE TABLE intake_days (id TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE intake_records (id TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, json TEXT NOT NULL, day TEXT NOT NULL REFERENCES intake_days(id), eventId TEXT NOT NULL)")
        db.execSQL("CREATE INDEX index_intake_records_day ON intake_records(day)")
        db.execSQL("CREATE UNIQUE INDEX index_intake_records_eventId ON intake_records(eventId)")
        db.execSQL("CREATE TABLE inventory_operations (id TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, json TEXT NOT NULL, medicationId TEXT NOT NULL REFERENCES medications(id))")
        db.execSQL("CREATE INDEX index_inventory_operations_medicationId ON inventory_operations(medicationId)")
        db.execSQL("CREATE TABLE preferences (id TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, json TEXT NOT NULL)")

        db.query("SELECT COUNT(*) FROM tracker_records WHERE kind NOT IN ('medication','schedule','day','intake','operation','preferences')").use {
            check(it.moveToFirst() && it.getLong(0) == 0L) { "Unknown records in the original database" }
        }
        db.execSQL("INSERT INTO medications SELECT id, position, json FROM tracker_records WHERE kind = 'medication'")
        db.execSQL("INSERT INTO intake_days SELECT id, position FROM tracker_records WHERE kind = 'day'")
        db.execSQL("INSERT INTO preferences SELECT id, position, json FROM tracker_records WHERE kind = 'preferences'")

        copyWithReferences(db, "schedule", "schedules", listOf("medicationId"))
        copyWithReferences(db, "intake", "intake_records", listOf("scheduledDate", "eventId"))
        copyWithReferences(db, "operation", "inventory_operations", listOf("medicationId"))

        db.query("PRAGMA foreign_key_check").use {
            check(!it.moveToFirst()) { "Broken reference in the original database" }
        }
        db.execSQL("DROP TABLE tracker_records")
    }

    private fun copyWithReferences(db: SupportSQLiteDatabase, kind: String, table: String, fields: List<String>) {
        val placeholders = List(3 + fields.size) { "?" }.joinToString()
        db.compileStatement("INSERT INTO $table VALUES ($placeholders)").use { insert ->
            db.query("SELECT id, position, json FROM tracker_records WHERE kind = ?", arrayOf(kind)).use { records ->
                while (records.moveToNext()) {
                    insert.bindString(1, records.getString(0))
                    insert.bindLong(2, records.getLong(1))
                    val payload = records.getString(2)
                    insert.bindString(3, payload)
                    val record = com.google.gson.JsonParser.parseString(payload).asJsonObject
                    fields.forEachIndexed { index, field -> insert.bindString(index + 4, record[field].asString) }
                    insert.executeInsert()
                }
            }
        }
    }
}

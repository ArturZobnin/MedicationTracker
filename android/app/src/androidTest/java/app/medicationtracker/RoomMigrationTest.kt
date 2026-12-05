package app.medicationtracker

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomMigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val day = LocalDate.of(2026, 11, 4)

    private fun fixture(): TrackerData {
        val item = Tracker.newMedication("Тест", "Таблетки", "precise", "таблетки", 1.0)
        val stocked = Tracker.saveMedication(TrackerData(), item, 10.0)
        val scheduled = Tracker.saveSchedule(stocked, null, item.id, "1", 1.0,
            listOf("08:00", "10:00"), (1..7).toList(), day.toString(), null)
        val event = Tracker.events(scheduled, day).first()
        val undone = Tracker.undo(Tracker.confirm(scheduled, event), event)
        return undone.copy(
            medicationHistory = linkedMapOf(day.minusDays(1).toString() to emptyList<Intake>()) + undone.medicationHistory,
            preferences = Preferences(theme = "dark", remindersEnabled = true)
        )
    }

    private fun makeVersion1(name: String, data: TrackerData, unknown: Boolean = false) {
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE tracker_records (kind TEXT NOT NULL,id TEXT NOT NULL,position INTEGER NOT NULL,json TEXT NOT NULL,PRIMARY KEY(kind,id))")
            db.execSQL("CREATE TABLE sent_reminders (eventId TEXT NOT NULL PRIMARY KEY,date TEXT NOT NULL)")
            fun add(kind: String, id: String, position: Int, payload: Any?) {
                db.execSQL("INSERT INTO tracker_records VALUES (?,?,?,?)", arrayOf(kind, id, position, json.toJson(payload)))
            }
            data.inventory.forEachIndexed { index, item -> add("medication", item.id, index, item) }
            data.schedules.forEachIndexed { index, item -> add("schedule", item.id, index, item) }
            data.medicationHistory.keys.forEachIndexed { index, date -> add("day", date, index, null) }
            data.medicationHistory.values.flatten().forEachIndexed { index, item -> add("intake", item.id, index, item) }
            data.inventoryHistory.forEachIndexed { index, item -> add("operation", item.id, index, item) }
            data.preferences?.let { add("preferences", "local", 0, it) }
            if (unknown) add("unknown", "extra", 0, null)
            db.execSQL("INSERT INTO sent_reminders VALUES (?,?)", arrayOf("notified-event", day.toString()))
            db.version = 1
        }
    }

    private fun open(name: String): TrackerDatabase =
        Room.databaseBuilder(context, TrackerDatabase::class.java, name).addMigrations(migration1To2).build()

    private inline fun <T> withDatabase(name: String, block: (TrackerDatabase) -> T): T {
        val database = open(name)
        try {
            return block(database)
        } finally {
            database.close()
        }
    }

    @Test fun upgradePreservesAllRecordsAndOnlyWritesChangedMedication() = runBlocking {
        val name = "migration-${UUID.randomUUID()}.sqlite"
        val before = fixture()
        try {
            makeVersion1(name, before)
            withDatabase(name) { db ->
                val repo = TrackerRepository(db)
                assertEquals(before, repo.read())
                assertEquals(setOf("notified-event"), repo.reminded(day.toString()))
                val connection = db.openHelper.writableDatabase
                assertEquals(2, connection.version)
                connection.query("SELECT name FROM sqlite_master WHERE name = 'tracker_records'").use {
                    assertFalse(it.moveToFirst())
                }
                connection.execSQL("CREATE TRIGGER forbid_schedule_delete BEFORE DELETE ON schedules BEGIN SELECT RAISE(ABORT, 'unchanged schedule deleted'); END")
                val original = before.inventory.single()
                val edited = repo.change { Tracker.saveMedication(it, original.copy(name = "Новое имя")) }
                assertEquals("Новое имя", edited.inventory.single().name)
                assertEquals(before.schedules, edited.schedules)
                assertEquals(before.medicationHistory, edited.medicationHistory)
            }
            withDatabase(name) { assertEquals("Новое имя", TrackerRepository(it).read().inventory.single().name) }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test fun invalidLegacyDataLeavesVersion1DatabaseIntact() {
        val name = "migration-recovery-${UUID.randomUUID()}.sqlite"
        try {
            makeVersion1(name, fixture(), unknown = true)
            withDatabase(name) {
                assertThrows(IllegalStateException::class.java) { it.openHelper.writableDatabase.version }
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { original ->
                assertEquals(1, original.version)
                original.rawQuery("SELECT id FROM tracker_records WHERE kind = 'unknown'", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("extra", it.getString(0))
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}

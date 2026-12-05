package app.medicationtracker

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class TrackerRegressionTest {
    private val day = LocalDate.of(2026, 11, 4)
    private val item = Tracker.newMedication("Тест", "Таблетки", "precise", "таблетки", 0.0)

    private fun stock(quantity: Double = 0.3) = Tracker.saveMedication(TrackerData(), item, quantity)

    private fun course(start: LocalDate = day, end: LocalDate? = day): TrackerData =
        Tracker.saveSchedule(stock(), null, item.id, "0.1", 0.1, listOf("08:00", "12:00", "20:00"),
            (1..7).toList(), start.toString(), end?.toString())

    @Test fun fractionalIntakesReachZeroAndUndoRestoresOneDose() {
        val original = course()
        val events = Tracker.events(original, day)
        val taken = events.fold(original) { data, event -> Tracker.confirm(data, event) }
        assertEquals(0.0, taken.inventory.single().quantity, 0.0)
        assertEquals(3, taken.inventoryHistory.count { it.type == "intake" })
        assertThrows(IllegalArgumentException::class.java) { Tracker.confirm(taken, events.last()) }
        val undone = Tracker.undo(taken, events.last())
        assertEquals(0.1, undone.inventory.single().quantity, 0.0)
        assertThrows(IllegalArgumentException::class.java) { Tracker.undo(undone, events.last()) }
        Tracker.validate(undone)
    }

    @Test fun trulyInsufficientStockDoesNotCreateARecord() {
        val original = course()
        val event = Tracker.events(original, day).first()
        val insufficient = original.copy(inventory = original.inventory.map { it.copy(quantity = 0.09) })
        assertThrows(IllegalArgumentException::class.java) { Tracker.confirm(insufficient, event) }
        assertTrue(insufficient.medicationHistory.isEmpty())
        assertEquals(1, insufficient.inventoryHistory.size)
    }

    @Test fun finishedCourseCanBeArchivedWithItsHistory() {
        val original = course()
        val taken = Tracker.confirm(original, Tracker.events(original, day).first())
        val archived = Tracker.toggleArchive(taken, item.id, day.plusDays(1))
        assertTrue(archived.inventory.single().archived)
        assertFalse(archived.schedules.single().active)
        assertNull(archived.schedules.single().deletedAt)
        assertEquals(taken.medicationHistory, archived.medicationHistory)
        assertEquals(taken.inventoryHistory, archived.inventoryHistory)
        Tracker.validate(archived)
    }

    @Test fun courseEndingTodayAndFutureCourseStillBlockArchive() {
        assertThrows(IllegalArgumentException::class.java) { Tracker.toggleArchive(course(), item.id, day) }
        val future = course(day.plusDays(1), null)
        assertThrows(IllegalArgumentException::class.java) { Tracker.toggleArchive(future, item.id, day) }
    }

    @Test fun exportOmitsMissingPreferencesAndStillAcceptsOldNullField() {
        val data = course()
        val snapshot = JsonParser.parseString(Backup.encode(data)).asJsonObject
        assertFalse(snapshot.has("preferences"))
        assertTrue(snapshot["schedules"].asJsonArray[0].asJsonObject["deletedAt"].isJsonNull)
        assertEquals(data, Backup.parse(snapshot.toString()))
        snapshot.add("preferences", com.google.gson.JsonNull.INSTANCE)
        assertEquals(data, Backup.parse(snapshot.toString()))
        val configured = data.copy(preferences = Preferences(theme = "dark"))
        assertEquals(configured, Backup.parse(Backup.encode(configured)))
    }
}

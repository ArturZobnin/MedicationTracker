package app.medicationtracker

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileSyncTest {
    private data class Record(val id: String, val value: Int)

    @Test fun firstSync() {
        assertEquals(SyncAction.Upload, syncAction("phone", null, null, false))
        assertEquals(SyncAction.Download, syncAction("empty", "cloud", null, true))
        assertEquals(SyncAction.Conflict, syncAction("phone", "cloud", null, false))
    }

    @Test fun changesAndLostResponse() {
        assertEquals(SyncAction.Upload, syncAction("phone-new", "old", "old", false))
        assertEquals(SyncAction.Download, syncAction("old", "cloud-new", "old", false))
        assertEquals(SyncAction.Current, syncAction("same", "same", "old", false))
        assertEquals(SyncAction.Conflict, syncAction("phone-new", "cloud-new", "old", false))
        assertEquals(SyncAction.Conflict, syncAction("phone-new", null, "old", false))
    }

    @Test fun comparesEntriesByIdAndIgnoresOrder() {
        val phone = listOf(Record("same", 1), Record("changed", 2), Record("phone-only", 5))
        val server = listOf(Record("server-only", 7), Record("changed", 3), Record("same", 1))
        assertEquals(3, differenceCount(phone, server) { it.id })
        assertEquals(0, differenceCount(phone, phone.reversed()) { it.id })
        assertEquals(3, differenceCount(phone, emptyList()) { it.id })
    }

    @Test fun emptyLocalCopyRequiresManualUploadWhenServerHasData() {
        assertEquals(SyncAction.ManualRequired, syncAction("empty", "old", "old", localEmpty = true, automatic = true))
        assertEquals(SyncAction.Upload, syncAction("empty", "old", "old", localEmpty = true))
        assertEquals(SyncAction.Download, syncAction("empty", "changed", "empty", localEmpty = true, automatic = true))
        assertEquals(SyncAction.Conflict, syncAction("changed", "different", "old", localEmpty = false, automatic = true))
    }
}

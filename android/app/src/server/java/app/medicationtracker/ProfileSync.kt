package app.medicationtracker

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class SyncAction { Upload, Download, Current, Conflict, ManualRequired }
internal enum class ConflictChoice { Phone, Server }

internal class ProfileConflict(
    val profileId: String,
    val local: TrackerData,
    val remote: TrackerData?,
    val revision: Long
) : IllegalStateException()

internal fun syncAction(
    local: String,
    remote: String?,
    previous: String?,
    localEmpty: Boolean,
    automatic: Boolean = false
): SyncAction = when {
    remote == local -> SyncAction.Current
    remote == null && previous == null -> SyncAction.Upload
    remote == null -> SyncAction.Conflict
    previous == null && localEmpty -> SyncAction.Download
    previous == local -> SyncAction.Download
    previous == remote -> if (automatic && localEmpty) SyncAction.ManualRequired else SyncAction.Upload
    else -> SyncAction.Conflict
}

internal class ProfileSync(private val context: Context, private val api: LocalServerApi) {
    private val status = ProfileSyncStatusStore(context)
    private val prefs = status.prefs

    suspend fun sync(
        token: String,
        profileId: String,
        automatic: Boolean = false,
        onLocalChanged: (TrackerData) -> Unit
    ): String = lock.withLock {
        val result = withContext(Dispatchers.IO) {
            val bound = prefs.getString("profile", null)
            val runtime = status.read()
            if (automatic && (runtime.automaticProfileId != profileId ||
                    runtime.issue in setOf(SyncIssue.Conflict, SyncIssue.SignIn, SyncIssue.ManualRequired))) {
                return@withContext null
            }
            check(bound == null || bound == profileId) {
                "Эта локальная база уже привязана к другому профилю на сервере."
            }
            val repository = TrackerRepository.get(context)
            val local = repository.read().copy(preferences = null)
            val localJson = encode(local)
            check(localJson.length <= 5_000_000) { "Объём данных превышает лимит синхронизации." }
            val localHash = hash(localJson)
            val server = api.snapshot(token, profileId)
            val remote = server.snapshot?.let { Backup.parse(it).copy(preferences = null) }
            val remoteHash = remote?.let { hash(encode(it)) }
            val previous = prefs.getString("baseline", null)
            var changed: TrackerData? = null
            val baseline = when (syncAction(localHash, remoteHash, previous, local.empty, automatic)) {
                SyncAction.Upload -> {
                    api.upload(token, profileId, server.revision, localJson)
                    localHash
                }
                SyncAction.Download -> {
                    val downloaded = requireNotNull(remote)
                    changed = repository.change { current ->
                        check(current.copy(preferences = null) == local) {
                            "Локальные данные изменились во время синхронизации. Повторите её."
                        }
                        downloaded.copy(preferences = current.preferences)
                    }
                    requireNotNull(remoteHash)
                }
                SyncAction.Current -> localHash
                SyncAction.Conflict -> {
                    if (bound == profileId) status.issue(SyncIssue.Conflict)
                    throw ProfileConflict(profileId, local, remote, server.revision)
                }
                SyncAction.ManualRequired -> {
                    status.issue(SyncIssue.ManualRequired)
                    return@withContext null
                }
            }
            status.success(profileId, baseline)
            changed
        }
        if (result != null) {
            onLocalChanged(TrackerRepository.get(context).read())
            ReminderPlanner.refresh(context)
        }
        "Данные синхронизированы."
    }

    suspend fun resolve(
        token: String,
        conflict: ProfileConflict,
        choice: ConflictChoice,
        onLocalChanged: (TrackerData) -> Unit
    ) = lock.withLock {
        val repository = TrackerRepository.get(context)
        withContext(Dispatchers.IO) {
            val bound = prefs.getString("profile", null)
            check(bound == null || bound == conflict.profileId) {
                "Эта локальная база уже привязана к другому профилю на сервере."
            }
            val current = repository.read()
            checkUnchanged(current, conflict)
            val latest = api.snapshot(token, conflict.profileId)
            val latestData = latest.snapshot?.let { Backup.parse(it).copy(preferences = null) }
            if (latest.revision != conflict.revision || latestData != conflict.remote) {
                throw ProfileConflict(conflict.profileId, current.copy(preferences = null),
                    latestData, latest.revision)
            }
            archive(conflict, current)
            val kept = when (choice) {
                ConflictChoice.Phone -> {
                    checkUnchanged(repository.read(), conflict)
                    api.upload(token, conflict.profileId, latest.revision, encode(conflict.local))
                    conflict.local
                }
                ConflictChoice.Server -> {
                    val remote = checkNotNull(conflict.remote) { "На сервере нет сохранённой копии." }
                    repository.change { before ->
                        checkUnchanged(before, conflict)
                        remote.copy(preferences = before.preferences)
                    }
                    remote
                }
            }
            status.success(conflict.profileId, hash(encode(kept)))
        }
        if (choice == ConflictChoice.Server) {
            onLocalChanged(repository.read())
            ReminderPlanner.refresh(context)
        }
    }

    suspend fun latestArchive(profileId: String): File? = withContext(Dispatchers.IO) {
        archiveDirectory(profileId).listFiles { file -> file.extension == "zip" }
            ?.maxByOrNull(File::lastModified)
    }

    private fun checkUnchanged(current: TrackerData, conflict: ProfileConflict) {
        check(current.copy(preferences = null) == conflict.local) {
            "Локальные данные изменились. Запусти синхронизацию снова, чтобы сравнить актуальные копии."
        }
    }

    private fun archiveDirectory(profileId: String): File =
        File(context.filesDir, "sync-conflicts/${UUID.fromString(profileId)}")

    private fun archive(conflict: ProfileConflict, current: TrackerData) {
        val directory = archiveDirectory(conflict.profileId)
        check(directory.isDirectory || directory.mkdirs()) { "Не удалось создать папку резервных копий." }
        val temp = File.createTempFile("conflict-", ".tmp", directory)
        try {
            ZipOutputStream(temp.outputStream().buffered()).use { zip ->
                mapOf("phone.json" to current, "server.json" to conflict.remote).forEach { (name, snapshot) ->
                    if (snapshot != null) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(Backup.encode(snapshot).toByteArray())
                        zip.closeEntry()
                    }
                }
            }
            check(temp.renameTo(File(directory, "${temp.nameWithoutExtension}.zip"))) {
                "Не удалось сохранить резервные копии."
            }
        } finally {
            temp.delete()
        }
    }

    private fun encode(data: TrackerData): String =
        Backup.encode(data.copy(medicationHistory = data.medicationHistory.toSortedMap()))

    private fun hash(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        val lock = Mutex()
    }
}

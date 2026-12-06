package app.medicationtracker

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

private const val syncJobId = 5001
private const val syncPeriodMillis = 15 * 60 * 1000L
private val backgroundDataChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
internal val backgroundSyncRunning = MutableStateFlow(false)

@Composable
internal fun ObserveBackgroundSync(activity: MainActivity, onChanged: (TrackerData) -> Unit) {
    val callback = rememberUpdatedState(onChanged)
    LaunchedEffect(activity) {
        backgroundDataChanged.collect {
            callback.value(TrackerRepository.get(activity).read())
        }
    }
}

internal fun setAutomaticSync(context: Context, profileId: String?) {
    val status = ProfileSyncStatusStore(context)
    val scheduler = context.getSystemService(JobScheduler::class.java)
    if (profileId == null) {
        status.automatic(null)
        scheduler.cancel(syncJobId)
        return
    }
    check(BuildConfig.TRACKER_CLOUD_URL.isNotEmpty() && status.read().profileId == profileId) {
        "Сначала синхронизируйте этот профиль вручную."
    }
    val info = JobInfo.Builder(syncJobId, ComponentName(context, ProfileSyncJob::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPeriodic(syncPeriodMillis)
        .setPersisted(true)
        .build()
    status.automatic(profileId)
    try {
        check(scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS) {
            "Android не смог запланировать фоновую синхронизацию."
        }
    } catch (error: Exception) {
        status.automatic(null)
        throw error
    }
}

class ProfileSyncJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = CoroutineScope(Dispatchers.Main).launch {
            try {
                runSync()
            } finally {
                if (work == coroutineContext[Job]) {
                    work = null
                    backgroundSyncRunning.value = false
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val active = work
        work = null
        active?.cancel()
        backgroundSyncRunning.value = false
        return false
    }

    private suspend fun runSync() {
        if (BuildConfig.TRACKER_CLOUD_URL.isEmpty()) return
        val context = applicationContext
        val statuses = ProfileSyncStatusStore(context)
        val state = statuses.read()
        val profile = state.automaticProfileId ?: return
        if (profile != state.profileId ||
            state.issue in setOf(SyncIssue.Conflict, SyncIssue.SignIn, SyncIssue.ManualRequired)) return
        val saved = ServerSessionStore(context).read()
        if (saved == null) {
            statuses.issue(SyncIssue.SignIn)
            return
        }
        backgroundSyncRunning.value = true
        try {
            ProfileSync(context, LocalServerApi()).sync(saved.token, profile, automatic = true) {
                backgroundDataChanged.tryEmit(Unit)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: ProfileConflict) {
            statuses.issue(SyncIssue.Conflict)
        } catch (error: LocalServerApi.Rejected) {
            statuses.issue(when (error.status) {
                401, 403, 404 -> SyncIssue.SignIn
                409 -> SyncIssue.Conflict
                502, 503, 504 -> SyncIssue.Network
                else -> SyncIssue.Failed
            })
        } catch (_: IOException) {
            statuses.issue(SyncIssue.Network)
        } catch (_: Exception) {
            statuses.issue(SyncIssue.Failed)
        }
    }
}

package app.medicationtracker

import android.content.Context
import android.content.SharedPreferences

internal enum class SyncIssue { Conflict, SignIn, Network, Failed, ManualRequired }

internal data class ProfileSyncStatus(
    val profileId: String?,
    val lastSuccessMillis: Long?,
    val automaticProfileId: String?,
    val issue: SyncIssue?
)

internal class ProfileSyncStatusStore(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences("profile_sync", Context.MODE_PRIVATE)

    fun read(): ProfileSyncStatus = ProfileSyncStatus(
        profileId = prefs.getString("profile", null),
        lastSuccessMillis = prefs.getLong("lastSuccessMillis", 0).takeIf { it > 0 },
        automaticProfileId = prefs.getString("automaticProfile", null),
        issue = SyncIssue.entries.firstOrNull { it.name == prefs.getString("issue", null) }
    )

    fun success(profileId: String, baseline: String) {
        check(prefs.edit().putString("profile", profileId).putString("baseline", baseline)
            .putLong("lastSuccessMillis", System.currentTimeMillis()).remove("issue").commit()) {
            "Не удалось сохранить состояние синхронизации. Повторите её."
        }
    }

    fun issue(issue: SyncIssue) {
        prefs.edit().putString("issue", issue.name).apply()
    }

    fun automatic(profileId: String?) {
        check(prefs.edit().putString("automaticProfile", profileId).commit()) {
            "Не удалось сохранить настройку синхронизации."
        }
    }
}

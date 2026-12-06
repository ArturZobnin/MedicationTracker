package app.medicationtracker

import android.content.ActivityNotFoundException
import android.content.SharedPreferences
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

private data class LocalSession(
    val token: String,
    val profiles: List<ServerProfile>,
    val selected: String? = null,
    val google: Boolean = false
)

private var session by mutableStateOf<LocalSession?>(null)

@Composable
internal fun LocalServerSettings(activity: MainActivity, onLocalChanged: (TrackerData) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val cloud = BuildConfig.TRACKER_CLOUD_URL.isNotEmpty()
    val serverTitle = when {
        !cloud -> "Локальный сервер"
        BuildConfig.DEBUG -> "Тестовый облачный сервер"
        else -> "Облачная синхронизация"
    }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text(serverTitle)
    }
    if (!open) return

    val scope = rememberCoroutineScope()
    val api = remember { LocalServerApi() }
    val credentials = remember(activity) { CredentialManager.create(activity) }
    val store = remember(activity) { ServerSessionStore(activity.applicationContext) }
    val profileSync = remember(activity, api) { ProfileSync(activity.applicationContext, api) }
    val statuses = remember(activity) { ProfileSyncStatusStore(activity.applicationContext) }
    var syncStatus by remember(statuses) { mutableStateOf(statuses.read()) }
    val automaticRunning by backgroundSyncRunning.collectAsState()
    DisposableEffect(statuses) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> syncStatus = statuses.read() }
        statuses.prefs.registerOnSharedPreferenceChangeListener(listener)
        syncStatus = statuses.read()
        onDispose { statuses.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var tokenInput by remember { mutableStateOf("") }
    var profileName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmSync by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf<ProfileConflict?>(null) }
    var archivePath by rememberSaveable { mutableStateOf<String?>(null) }
    var syncComplete by remember { mutableStateOf(false) }
    val current = session
    val waitingForYandex = YandexLogin.pending != null
    val yandexResult by YandexLogin.result

    suspend fun startSession(token: String, google: Boolean): LocalSession {
        val profiles = api.profiles(token)
        val bound = statuses.read().profileId
        return LocalSession(token, profiles, bound?.takeIf { id -> profiles.any { it.id == id } }, google)
    }

    fun close() {
        YandexLogin.cancel()
        open = false
    }

    fun submit(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        syncComplete = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GetCredentialCancellationException) {
                message = null
            } catch (_: GetCredentialException) {
                message = "Google не завершил вход. Проверьте аккаунт Google и конфигурацию OAuth."
            } catch (changed: ProfileConflict) {
                conflict = changed
                message = "Данные на телефоне и сервере различаются. Обе копии сохранены."
            } catch (error: LocalServerApi.Rejected) {
                if (error.status == 401) {
                    if (cloud) setAutomaticSync(activity, null)
                    store.clear()
                    session = null
                    message = "Токен недействителен или срок сессии истёк."
                } else if (error.status == 503) {
                    message = "Сервис недоступен. Проверьте настройки OAuth на сервере."
                } else if (error.status == 409) {
                    message = "Профиль изменился на другом устройстве. Повторите синхронизацию."
                } else {
                    message = "Сервер вернул ошибку HTTP ${error.status}."
                }
            } catch (error: IllegalStateException) {
                message = error.message ?: "Не удалось синхронизировать данные."
            } catch (error: IOException) {
                Log.w("TrackerServer", "API transport: ${error.javaClass.simpleName}")
                message = if (cloud) "Облачный сервер не ответил. Проверьте интернет и повторите запрос."
                    else "Сервер недоступен. На телефоне проверьте USB-подключение и проброс порта 8080 через adb reverse."
            } catch (error: Exception) {
                Log.w("TrackerServer", "Unexpected sign-in or sync failure: ${error.javaClass.simpleName}")
                message = "Не удалось завершить операцию. Повторите попытку."
            } finally {
                busy = false
            }
        }
    }

    val exportConflictBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val path = archivePath
        archivePath = null
        if (uri != null && path != null) submit {
            withContext(Dispatchers.IO) {
                File(path).inputStream().use { input ->
                    checkNotNull(activity.contentResolver.openOutputStream(uri, "wt")) {
                        "Не удалось открыть файл для сохранения."
                    }.use { output -> input.copyTo(output) }
                }
            }
            message = "Резервные копии сохранены в ZIP."
            syncComplete = true
        }
    }

    LaunchedEffect(Unit) {
        if (session == null) submit {
            val saved = store.read() ?: return@submit
            session = startSession(saved.token, saved.google)
        }
    }

    LaunchedEffect(yandexResult, busy) {
        val result = yandexResult ?: return@LaunchedEffect
        if (!busy) {
            YandexLogin.cancel()
            submit {
                val code = result.code
                if (code == null) {
                    message = "Вход через Яндекс ID отменён или не завершён."
                    return@submit
                }
                val token = api.exchangeYandex(result.challenge, code)
                store.save(token, google = false)
                session = startSession(token, google = false)
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(serverTitle) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (current == null) {
                    item {
                        Button(enabled = !busy && !waitingForYandex, onClick = {
                            submit {
                                val challenge = api.startGoogle()
                                val option = GetSignInWithGoogleOption.Builder(challenge.clientId)
                                    .setNonce(challenge.state).build()
                                val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                                val credential = credentials.getCredential(activity, request).credential
                                if (credential !is CustomCredential ||
                                    credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                                    message = "Google не вернул данные для входа."
                                    return@submit
                                }
                                val idToken = try {
                                    GoogleIdTokenCredential.createFrom(credential.data).idToken
                                } catch (error: Exception) {
                                    Log.w("TrackerServer", "Google credential decoding: ${error.javaClass.simpleName}")
                                    message = "Не удалось прочитать токен Google. Повторите выбор аккаунта."
                                    return@submit
                                }
                                val token = api.exchangeGoogle(challenge, idToken)
                                store.save(token, google = true)
                                session = startSession(token, google = true)
                            }
                        }) { Text("Войти через Google") }
                    }
                    item {
                        OutlinedButton(enabled = !busy, onClick = {
                            if (waitingForYandex) {
                                YandexLogin.cancel()
                            } else submit {
                                val intent = YandexLogin.begin(api.startYandex())
                                if (intent == null) {
                                    message = "Сервер вернул неверный адрес входа через Яндекс ID."
                                    return@submit
                                }
                                try {
                                    activity.startActivity(intent)
                                } catch (_: ActivityNotFoundException) {
                                    YandexLogin.cancel()
                                    message = "На телефоне нет браузера для входа через Яндекс ID."
                                }
                            }
                        }) { Text(if (waitingForYandex) "Отменить вход через Яндекс ID" else "Войти через Яндекс ID") }
                    }
                    if (!cloud) item { Text("Введите временный токен тестового аккаунта.") }
                    if (!cloud) item {
                        OutlinedTextField(
                            value = tokenInput, onValueChange = { tokenInput = it }, singleLine = true,
                            enabled = !busy && !waitingForYandex, visualTransformation = PasswordVisualTransformation(),
                            label = { Text("Тестовый токен") }
                        )
                    }
                } else {
                    item { Text("Профили на сервере", style = MaterialTheme.typography.titleSmall) }
                    if (current.profiles.isEmpty()) item { Text("Профилей пока нет.") }
                    item {
                        Column(Modifier.selectableGroup()) {
                            LazyColumn(Modifier.heightIn(max = 160.dp)) {
                                items(current.profiles, key = { it.id }) { profile ->
                                    val selected = profile.id == current.selected
                                    Row(
                                        Modifier.fillMaxWidth().selectable(selected, enabled = !busy, role = Role.RadioButton) {
                                            session = current.copy(selected = profile.id)
                                        }.heightIn(min = 48.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RadioButton(selected = selected, onClick = null, enabled = !busy)
                                        Text(profile.name, Modifier.padding(start = 8.dp))
                                    }
                                }
                            }
                        }
                    }
                    item {
                        OutlinedTextField(
                            value = profileName, onValueChange = { profileName = it.take(100) }, singleLine = true,
                            enabled = !busy, label = { Text("Название профиля") }
                        )
                    }
                    item {
                        TextButton(enabled = !busy && profileName.isNotBlank(), onClick = {
                            submit {
                                val profile = api.createProfile(current.token, profileName.trim())
                                session = current.copy(profiles = current.profiles + profile, selected = profile.id)
                                profileName = ""
                            }
                        }) { Text("Создать профиль") }
                    }
                    item {
                        OutlinedButton(enabled = !busy && current.selected != null, onClick = { confirmSync = true }) {
                            Text("Синхронизировать")
                        }
                    }
                    if (current.selected != null && current.selected == syncStatus.profileId) {
                        item {
                            SyncStatusPanel(syncStatus, automaticRunning, busy, cloud) { enabled ->
                                submit {
                                    withContext(Dispatchers.IO) {
                                        setAutomaticSync(activity, current.selected.takeIf { enabled })
                                    }
                                }
                            }
                        }
                    }
                    current.selected?.let { profileId ->
                        item {
                            TextButton(enabled = !busy, onClick = {
                                submit {
                                    val archive = profileSync.latestArchive(profileId)
                                    if (archive == null) {
                                        message = "У этого профиля пока нет резервных копий конфликтов."
                                    } else {
                                        archivePath = archive.absolutePath
                                        exportConflictBackup.launch("medicationtracker-conflict.zip")
                                    }
                                }
                            }) { Text("Экспорт копий последнего конфликта") }
                        }
                    }
                }
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                message?.let { notice ->
                    item { Text(notice, color = if (syncComplete) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            if (current == null && !cloud) {
                TextButton(enabled = !busy && !waitingForYandex && tokenInput.isNotBlank(), onClick = {
                    submit {
                        val token = tokenInput.trim()
                        api.account(token)
                        val profiles = api.profiles(token)
                        store.clear()
                        session = LocalSession(token, profiles)
                        tokenInput = ""
                    }
                }) { Text("Войти") }
            } else if (current != null) {
                TextButton(enabled = !busy, onClick = {
                    submit {
                        if (cloud) setAutomaticSync(activity, null)
                        api.logout(current.token)
                        store.clear()
                        session = null
                        if (current.google) {
                            try {
                                credentials.clearCredentialState(ClearCredentialStateRequest())
                            } catch (_: ClearCredentialException) {
                                message = "Вы вышли. Google не сбросил состояние выбора аккаунта."
                            }
                        }
                    }
                }) { Text("Выйти") }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = ::close) { Text("Закрыть") }
        }
    )

    val selectedProfile = current?.profiles?.find { it.id == current.selected }
    if (confirmSync && current != null && selectedProfile != null) {
        AlertDialog(
            onDismissRequest = { confirmSync = false },
            title = { Text("Синхронизировать с профилем «${selectedProfile.name}»?") },
            text = { Text("Препараты, расписания, остатки и история будут синхронизированы с выбранным профилем.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSync = false
                    submit {
                        message = profileSync.sync(current.token, selectedProfile.id, onLocalChanged = onLocalChanged)
                        syncComplete = true
                    }
                }) { Text("Синхронизировать") }
            },
            dismissButton = { TextButton(onClick = { confirmSync = false }) { Text("Отмена") } }
        )
    }
    val pendingConflict = conflict
    if (pendingConflict != null && current != null && selectedProfile?.id == pendingConflict.profileId) {
        ProfileConflictDialog(pendingConflict, close = { conflict = null }) { choice ->
            conflict = null
            submit {
                profileSync.resolve(current.token, pendingConflict, choice, onLocalChanged)
                message = "Конфликт разрешён. Резервные копии сохранены."
                syncComplete = true
            }
        }
    }
}

@Composable
private fun SyncStatusPanel(
    status: ProfileSyncStatus,
    running: Boolean,
    busy: Boolean,
    cloud: Boolean,
    onAutomatic: (Boolean) -> Unit
) {
    val timestamp = remember(status.lastSuccessMillis) {
        status.lastSuccessMillis?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, russian).format(Date(it)) }
    }
    Text(timestamp?.let { "Последняя синхронизация — $it" } ?: "Время последней синхронизации появится после обмена.")
    if (running) Text("Идёт фоновая синхронизация.")
    val notice = when (status.issue) {
        SyncIssue.Conflict -> "Есть конфликт. Нажмите «Синхронизировать», чтобы сравнить копии."
        SyncIssue.SignIn -> "Для фоновой синхронизации войдите и выполните ручной обмен."
        SyncIssue.Network -> "Последний фоновый обмен не удался. Android повторит попытку при следующем запуске задачи."
        SyncIssue.Failed -> "Фоновый обмен не завершился. Попробуйте синхронизировать вручную."
        SyncIssue.ManualRequired -> "Локальная база пуста. Подтвердите синхронизацию вручную."
        null -> null
    }
    notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (cloud) {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Фоновая синхронизация", Modifier.weight(1f))
            Switch(checked = status.automaticProfileId != null, onCheckedChange = onAutomatic, enabled = !busy)
        }
        if (status.automaticProfileId != null) Text("Android запускает обмен при наличии интернета. Время запуска зависит от системы.")
    }
}

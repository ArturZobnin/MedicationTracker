@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.medicationtracker

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val russian = Locale.forLanguageTag("ru-RU")
internal val shortDay = DateTimeFormatter.ofPattern("d MMM", russian)
internal val fullDay = DateTimeFormatter.ofPattern("d MMMM, EEEE", russian)

class MainActivity : ComponentActivity() {
    var notificationsAllowed by mutableStateOf(false)
        private set
    var exactAlarmsAllowed by mutableStateOf(false)
        private set

    fun refreshPermissions() {
        notificationsAllowed = ReminderPlanner.canNotify(this)
        exactAlarmsAllowed = ReminderPlanner.canScheduleExactly(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { TrackerApp(this, TrackerRepository.get(this)) }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        lifecycleScope.launch {
            runCatching { ReminderPlanner.refresh(this@MainActivity) }
        }
    }
}

private enum class Page(val key: String, val title: String, val symbol: String) {
    Today("todayPage", "Сегодня", "☑"), Schedule("schedulePage", "Расписание", "▦"),
    Stock("stockPage", "Склад", "▤"), History("historyPage", "История", "◷"), Settings("settingsPage", "Настройки", "⚙")
}

@Composable
private fun TrackerApp(activity: MainActivity, repository: TrackerRepository) {
    var data by remember { mutableStateOf<TrackerData?>(null) }
    ObserveBackgroundSync(activity) { data = it }
    var activePage by rememberSaveable { mutableStateOf<Page?>(null) }
    var historyKey by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsGeneration by remember { mutableIntStateOf(0) }
    var scheduleDay by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val schedulePager = rememberPagerState { 2 }
    val stockPager = rememberPagerState { 3 }
    val pageState = rememberSaveableStateHolder()
    var forecastOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = forecastOpen) { forecastOpen = false }
    val localTime by produceState(LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES)) {
        while (true) {
            val currentTime = LocalDateTime.now()
            value = currentTime.truncatedTo(ChronoUnit.MINUTES)
            delay((60L - currentTime.second) * 1_000 - currentTime.nano / 1_000_000)
        }
    }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val preferencesLock = remember { Mutex() }
    val snackbar = remember { SnackbarHostState() }
    val contentResolver = activity.contentResolver

    fun runOperation(action: suspend () -> Unit) {
        if (working) return
        working = true
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message = error.message ?: "Не удалось выполнить действие."
            } finally {
                working = false
            }
        }
    }

    fun update(change: (TrackerData) -> TrackerData) = runOperation {
        data = repository.change(change)
        runCatching { ReminderPlanner.refresh(activity) }
    }

    suspend fun updatePreferences(change: (Preferences) -> Preferences) {
        preferencesLock.withLock {
            val before = data?.settings?.historyDate
            val saved = repository.change { it.copy(preferences = change(it.settings)) }
            data = saved
            if (before != saved.settings.historyDate) historyKey = null
        }
    }

    LaunchedEffect(Unit) {
        runCatching { repository.read() }.onSuccess { snapshot ->
            data = snapshot
            if (activePage == null) activePage = Page.entries.first { it.key == snapshot.settings.startPage }
        }.onFailure { message = "Не удалось открыть локальную базу." }
    }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); message = null }
    }

    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runOperation {
            val backup = withContext(Dispatchers.IO) {
                val stream = requireNotNull(contentResolver.openInputStream(uri)) { "Не удалось открыть файл." }
                stream.bufferedReader().use { reader ->
                    val chars = CharArray(8192)
                    val buffer = StringBuilder()
                    while (true) {
                        val count = reader.read(chars)
                        if (count < 0) break
                        require(buffer.length + count <= 20_000_000) { "Файл резервной копии слишком большой." }
                        buffer.append(chars, 0, count)
                    }
                    Backup.parse(buffer.toString())
                }
            }
            data = repository.change { current ->
                require(current.empty) { "Импорт доступен для пустой базы." }
                backup.copy(preferences = backup.preferences ?: current.preferences)
            }
            historyKey = null
            settingsGeneration++
            message = "Данные импортированы."
            runCatching { ReminderPlanner.refresh(activity) }
        }
    }
    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runOperation {
            val snapshot = repository.read()
            withContext(Dispatchers.IO) {
                requireNotNull(contentResolver.openOutputStream(uri, "wt")) { "Не удалось сохранить файл." }
                    .bufferedWriter().use { it.write(Backup.encode(snapshot)) }
            }
            message = "Резервная копия сохранена."
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        activity.refreshPermissions()
        scope.launch { runCatching { ReminderPlanner.refresh(activity) } }
        if (!it) message = "Разрешите уведомления в настройках Android."
    }

    val selectedTheme = data?.settings?.theme ?: "system"
    val dark = selectedTheme == "dark" || (selectedTheme == "system" && isSystemInDarkTheme())
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFFA3D8B1), onPrimary = Color(0xFF153622), primaryContainer = Color(0xFF294333),
        onPrimaryContainer = Color(0xFFDFF2E5), background = Color(0xFF151D18), surface = Color(0xFF202C24),
        surfaceVariant = Color(0xFF2B392F), onSurface = Color(0xFFE4EEE7), onSurfaceVariant = Color(0xFFB1C3B6),
        secondaryContainer = Color(0xFF293F31), onSecondaryContainer = Color(0xFFA3D8B1), outlineVariant = Color(0xFF3D5042)
    ) else lightColorScheme(
        primary = Color(0xFF287345), onPrimary = Color.White, primaryContainer = Color(0xFFE9F5ED),
        onPrimaryContainer = Color(0xFF184628), background = Color(0xFFF4F7F5), surface = Color.White,
        surfaceVariant = Color(0xFFE9EFEB), onSurface = Color(0xFF1D2922), onSurfaceVariant = Color(0xFF64736A),
        secondaryContainer = Color(0xFFEAF3ED), onSecondaryContainer = Color(0xFF287345), outlineVariant = Color(0xFFE5EBE7)
    )
    SideEffect {
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = colors, shapes = Shapes(
        small = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        medium = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        large = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
    )) {
        Scaffold(containerColor = colors.background, snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
            if (!forecastOpen) Column(Modifier.fillMaxWidth().background(colors.surface).navigationBarsPadding()) {
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.selectableGroup().padding(vertical = 5.dp)) {
                    for (page in Page.entries) {
                        val selected = page == activePage
                        val tint = if (selected) colors.primary else colors.onSurfaceVariant
                        Column(
                            Modifier.weight(1f).heightIn(min = 52.dp).selectable(
                                selected = selected, enabled = data != null, role = Role.Tab,
                                onClick = { activePage = page }
                            ), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(Modifier.height(28.dp), contentAlignment = Alignment.Center) {
                                if (page == Page.History) HistoryNavIcon(tint)
                                else Text(page.symbol, fontSize = 21.sp, color = tint)
                            }
                            Text(page.title, fontSize = 11.sp, maxLines = 1, color = tint,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
            }
        }) { insets ->
            val current = data
            if (current == null) {
                Box(Modifier.padding(insets).padding(24.dp)) { CircularProgressIndicator() }
                return@Scaffold
            }
            val today = localTime.toLocalDate()
            val page = activePage ?: return@Scaffold
            val modifier = Modifier.fillMaxSize().padding(insets)
            if (forecastOpen) {
                pageState.SaveableStateProvider("forecast") {
                    PageList(modifier.navigationBarsPadding(), ForecastScreen(current, localTime) { forecastOpen = false })
                }
                return@Scaffold
            }
            when (page) {
                Page.Schedule, Page.Stock -> {
                    val pager = if (page == Page.Schedule) schedulePager else stockPager
                    val labels = if (page == Page.Schedule) listOf("Календарь", "Все расписания")
                        else listOf("В наличии", "Архив", "Журнал")
                    Column(modifier) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            PageHeading(page, today)
                            SectionTabs(labels, pager.currentPage) { index ->
                                scope.launch { pager.animateScrollToPage(index) }
                            }
                            if (page == Page.Schedule) {
                                OutlinedButton(onClick = { forecastOpen = true }, modifier = Modifier.fillMaxWidth()) {
                                    Text("Потребность в препаратах")
                                }
                            }
                        }
                        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { it }) { panel ->
                            pageState.SaveableStateProvider("${page.key}:$panel") {
                                val content = when {
                                    page == Page.Stock -> StockScreen(current, panel, localTime, ::update)
                                    panel == 0 -> ScheduleCalendar(current, today, LocalDate.parse(scheduleDay)) {
                                        scheduleDay = it.toString()
                                    }
                                    else -> ScheduleList(current, ::update)
                                }
                                PageList(Modifier.fillMaxSize(), content)
                            }
                        }
                    }
                }
                else -> pageState.SaveableStateProvider(page.key) {
                    val content: LazyListScope.() -> Unit = when (page) {
                        Page.Today -> IntakeScreen(remember(current, today) { Tracker.events(current, today) }, today, editable = true,
                            onConfirm = { event -> update { Tracker.confirm(it, event) } },
                            onUndo = { event -> update { Tracker.undo(it, event) } })
                        Page.History -> {
                            val latest = remember(current) { current.medicationHistory.filterValues { it.isNotEmpty() }.keys.maxOrNull() }
                            val selected = LocalDate.parse(historyKey ?: latest.takeIf { current.settings.historyDate == "latest" }
                                ?: today.toString())
                            HistoryScreen(current, selected) { historyKey = it.toString() }
                        }
                        else -> {
                            {
                                item("settings:$settingsGeneration") {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        LocalServerSettings(activity) { data = it }
                                        PreferencesScreen(current.settings, working,
                                    applyApplication = { change ->
                                        scope.launch {
                                            try {
                                                updatePreferences(change)
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (error: Exception) {
                                                message = error.message ?: "Не удалось сохранить настройки приложения."
                                            }
                                        }
                                    },
                                    saveReminders = { enabled, minutes ->
                                        runOperation {
                                            updatePreferences { it.copy(remindersEnabled = enabled, reminderLead = minutes) }
                                            ReminderPlanner.refresh(activity)
                                            message = "Напоминания сохранены."
                                        }
                                    },
                                    requestNotification = {
                                        when {
                                            ReminderPlanner.canNotify(activity) -> message = "Уведомления разрешены."
                                            Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                                android.content.pm.PackageManager.PERMISSION_GRANTED ->
                                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            else -> activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
                                        }
                                    },
                                    requestExact = {
                                        if (Build.VERSION.SDK_INT >= 31 && !ReminderPlanner.canScheduleExactly(activity)) {
                                            activity.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                                Uri.parse("package:${activity.packageName}")))
                                        }
                                    },
                                    canNotify = activity.notificationsAllowed,
                                    canScheduleExactly = activity.exactAlarmsAllowed,
                                    export = { exportFile.launch("medication-tracker-$today.json") },
                                    import = { importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                                    clear = { runOperation {
                                        data = repository.clear()
                                        historyKey = null
                                        message = "База очищена."
                                        runCatching { ReminderPlanner.refresh(activity) }
                                    } })
                                    }
                                }
                            }
                        }
                    }
                    PageList(modifier) {
                        item("heading") { PageHeading(page, today) }
                        content()
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryNavIcon(tint: Color) {
    Canvas(Modifier.size(19.dp)) {
        val stroke = 1.45.dp.toPx()
        drawCircle(tint, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
        drawLine(tint, center, Offset(center.x, size.height * .24f), stroke, StrokeCap.Round)
        drawLine(tint, center, Offset(size.width * .75f, center.y), stroke, StrokeCap.Round)
    }
}

@Composable
private fun PageList(modifier: Modifier, content: LazyListScope.() -> Unit) {
    LazyColumn(modifier, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
private fun PageHeading(page: Page, today: LocalDate) {
    Column {
        Text(today.format(fullDay), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (page == Page.Today) "Мои лекарства" else page.title,
            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    }
}

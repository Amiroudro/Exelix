package com.depu.vocabapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.room.Room
import com.depu.vocabapp.data.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

private fun readUriTextLimited(context: android.content.Context, uri: android.net.Uri, maxBytes: Int): String {
    val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Could not read selected file")
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    input.use { stream ->
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxBytes) throw IllegalArgumentException("Selected file is too large (limit ${maxBytes / 1_000_000} MB).")
            output.write(buffer, 0, count)
        }
    }
    return output.toString(Charsets.UTF_8.name())
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = Room.databaseBuilder(applicationContext, ExelixDatabase::class.java, "exelix_rebuild.db").build()
        setContent { ExelixApp(database.vocabDao()) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExelixApp(dao: VocabDao) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("exelix_preferences", android.content.Context.MODE_PRIVATE) }
    var dailyGoal by remember { mutableIntStateOf(preferences.getInt("daily_goal", 20).coerceIn(5, 100)) }
    var themePreference by remember { mutableStateOf(preferences.getString("theme", "System") ?: "System") }
    var backupFeedback by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            try {
                val snapshot = dao.observeAll().first()
                val fullHistory = dao.observeAllHistoryForBackup().first()
                val data = BackupFormat.encode(snapshot, fullHistory, dailyGoal, themePreference)
                val stream = context.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("Could not create backup file")
                stream.use { it.write(data.toByteArray(Charsets.UTF_8)) }
                backupFeedback = "Full backup saved: ${snapshot.size} words, ${fullHistory.size} review events, settings."
            } catch (error: Exception) {
                backupFeedback = "Backup failed: ${error.message ?: "unknown error"}"
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val raw = readUriTextLimited(context, uri, 10_000_000)
                val restored = BackupFormat.decodeSnapshot(raw)
                val result = dao.mergeImport("JSON backup", restored.words)
                val existingHistory = dao.observeAllHistoryForBackup().first()
                val existingKeys = existingHistory.map { "${it.word.trim().lowercase()}|${it.remembered}|${it.reviewedAt}" }.toSet()
                val historyToRestore = restored.history.distinctBy { "${it.word.trim().lowercase()}|${it.remembered}|${it.reviewedAt}" }.filter { event ->
                    "${event.word.trim().lowercase()}|${event.remembered}|${event.reviewedAt}" !in existingKeys
                }.mapNotNull { event ->
                    val vocabulary = dao.findWordByNormalized(event.word.trim().lowercase())
                    vocabulary?.let { StudyHistoryEvent(vocabularyId = it.id, word = it.word, remembered = event.remembered, reviewedAt = event.reviewedAt) }
                }
                if (historyToRestore.isNotEmpty()) dao.insertHistoryBatch(historyToRestore)
                dailyGoal = restored.dailyGoal
                themePreference = restored.theme
                preferences.edit().putInt("daily_goal", dailyGoal).putString("theme", themePreference).apply()
                backupFeedback = "Restore complete: ${result.added} words added, ${result.duplicates} duplicates skipped, ${historyToRestore.size} review events restored. Settings restored."
            } catch (error: Exception) {
                backupFeedback = "Restore failed: ${error.message ?: "invalid backup"}"
            }
        }
    }
    var pendingImport by remember { mutableStateOf<List<VocabWord>>(emptyList()) }
    var importSource by remember { mutableStateOf("CSV/TSV import") }
    var showImportPreview by remember { mutableStateOf(false) }
    val csvImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val raw = readUriTextLimited(context, uri, 2_000_000)
                importSource = "CSV/TSV import"
                pendingImport = DelimitedVocabularyImporter.parse(raw)
                if (pendingImport.isEmpty()) backupFeedback = "No vocabulary rows found. Check the file headers and content."
                else showImportPreview = true
            } catch (error: Exception) {
                backupFeedback = "Import failed: ${error.message ?: "invalid file"}"
            }
        }
    }
    val markdownImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val raw = readUriTextLimited(context, uri, 2_000_000)
                importSource = "Markdown import"
                pendingImport = MarkdownVocabularyImporter.parse(raw)
                if (pendingImport.isEmpty()) backupFeedback = "No vocabulary entries found in this Markdown file."
                else showImportPreview = true
            } catch (error: Exception) {
                backupFeedback = "Markdown import failed: " + (error.message ?: "invalid file")
            }
        }
    }
    val markdownExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) scope.launch {
            try {
                val snapshot = dao.observeAll().first()
                val markdown = MarkdownVocabularyExporter.export(snapshot)
                val stream = context.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("Could not create Markdown file")
                stream.use { it.write(markdown.toByteArray(Charsets.UTF_8)) }
                backupFeedback = "Markdown export saved: " + snapshot.size + " vocabulary entries."
            } catch (error: Exception) {
                backupFeedback = "Markdown export failed: " + (error.message ?: "unknown error")
            }
        }
    }
    val words by dao.observeAll().collectAsState(initial = emptyList())
    val wordCount by dao.observeCount().collectAsState(initial = 0)
    val masteredCount by dao.observeMasteredCount().collectAsState(initial = 0)
    val history by dao.observeHistory().collectAsState(initial = emptyList())
    val allReviewCount by dao.observeAllReviewCount().collectAsState(initial = 0)
    val allRememberedCount by dao.observeAllRememberedCount().collectAsState(initial = 0)
    val allReviewTimestamps by dao.observeReviewTimestamps().collectAsState(initial = emptyList())
    val importBatches by dao.observeBatches().collectAsState(initial = emptyList())
    var todayStart by remember { mutableLongStateOf(StudyCalendar.startOfDay(System.currentTimeMillis())) }
    var weekStart by remember { mutableLongStateOf(StudyCalendar.sevenDayStart(System.currentTimeMillis())) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(5 * 60_000L)
            val newTodayStart = StudyCalendar.startOfDay(System.currentTimeMillis())
            if (newTodayStart != todayStart) {
                todayStart = newTodayStart
                weekStart = StudyCalendar.sevenDayStart(System.currentTimeMillis())
            }
        }
    }
    val reviewedToday by dao.observeReviewCountSince(todayStart).collectAsState(initial = 0)
    val rememberedToday by dao.observeRememberedCountSince(todayStart).collectAsState(initial = 0)
    val reviewedThisWeek by dao.observeReviewCountSince(weekStart).collectAsState(initial = 0)
    val rememberedThisWeek by dao.observeRememberedCountSince(weekStart).collectAsState(initial = 0)
    val analyticsHistory by dao.observeHistorySince(weekStart).collectAsState(initial = emptyList())
    val weeklyRecallPercent = if (reviewedThisWeek > 0) rememberedThisWeek * 100 / reviewedThisWeek else 0
    val darkTheme = themePreference == "Dark" || (themePreference == "System" && androidx.compose.foundation.isSystemInDarkTheme())
    var tab by remember { mutableStateOf("Home") }
    var showAdd by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<VocabWord?>(null) }
    var editingId by remember { mutableStateOf<Long?>(null) }
    var search by remember { mutableStateOf("") }
    var word by remember { mutableStateOf("") }
    var meaning by remember { mutableStateOf("") }
    var definition by remember { mutableStateOf("") }
    var pos by remember { mutableStateOf("") }
    var example by remember { mutableStateOf("") }
    var synonyms by remember { mutableStateOf("") }
    var antonyms by remember { mutableStateOf("") }
    var collocations by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var sessionReviewed by remember { mutableIntStateOf(0) }
    var selectedTreeWord by remember { mutableStateOf<VocabWord?>(null) }
    val due = ReviewQueue.dueFirst(words, System.currentTimeMillis())
    val filtered = words.filter { listOf(it.word, it.banglaMeaning, it.englishDefinition, it.partOfSpeech, it.tags, it.synonym.orEmpty(), it.antonym.orEmpty(), it.collocation.orEmpty(), it.examSourceRef.orEmpty()).any { value -> value.contains(search, ignoreCase = true) } }

    MaterialTheme(colorScheme = if (darkTheme) darkColorScheme(primary = Color(0xFF8DEB77), secondary = Color(0xFFFFD36D), background = Color(0xFF071A17), surface = Color(0xFF10251F), surfaceVariant = Color(0xFF19352C), onBackground = Color(0xFFEAF4E7), onSurface = Color(0xFFEAF4E7)) else lightColorScheme(primary = Color(0xFF176B48), secondary = Color(0xFFB7791F))) {
        Scaffold(
            topBar = { TopAppBar(title = { Column { Text("Exelix"); Text("The Word Tree • Every word has a place", style = MaterialTheme.typography.bodySmall) } }) },
            bottomBar = {
                NavigationBar {
                    listOf("Home", "Library", "Review", "History", "More").forEach { name ->
                        val icon = when (name) {
                            "Home" -> Icons.Default.Home
                            "Library" -> Icons.Default.Book
                            "Review" -> Icons.Default.Check
                            "History" -> Icons.Default.History
                            else -> Icons.Default.MoreHoriz
                        }
                        NavigationBarItem(
                            selected = tab == name || (name == "More" && tab in listOf("Analytics", "Backup", "Settings", "Achievements")),
                            onClick = { tab = name },
                            label = { Text(when (name) { "Home" -> "Word Tree"; "Library" -> "Explore"; "History" -> "Progress"; else -> name }) },
                            icon = { Icon(icon, contentDescription = name) }
                        )
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 10.dp).then(if (tab in listOf("Home", "Analytics", "More", "Backup", "Settings")) Modifier.verticalScroll(rememberScrollState()) else Modifier), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (tab) {
                    "Home" -> {
                        WordTreeHome(
                            words = words,
                            dueCount = due.size,
                            masteredCount = masteredCount,
                            learningCount = words.count { it.masteryStatus == "Learning" },
                            onOpenWord = { selectedTreeWord = it },
                            onOpenLibrary = { tab = "Library" },
                            onOpenReview = { tab = "Review" },
                            onOpenProgress = { tab = "Analytics" }
                        )
                    }
                    "Analytics" -> {
                        val dayKeys = (0..6).map { offset ->
                            java.util.Calendar.getInstance().apply {
                                set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
                                add(java.util.Calendar.DAY_OF_YEAR, -offset)
                            }.timeInMillis
                        }.reversed()
                        val dailyCounts = dayKeys.map { start ->
                            val end = start + 24L * 60 * 60 * 1000
                            analyticsHistory.count { it.reviewedAt >= start && it.reviewedAt < end }
                        }
                        val dailyRemembered = dayKeys.map { start ->
                            val end = start + 24L * 60 * 60 * 1000
                            analyticsHistory.count { it.reviewedAt >= start && it.reviewedAt < end && it.remembered }
                        }
                        val activeDays = dailyCounts.count { it > 0 }
                        val maxDaily = (dailyCounts.maxOrNull() ?: 0).coerceAtLeast(1)
                        val streak = StudyStreak.calculate(allReviewTimestamps)
                        val totalRemembered = allRememberedCount
                        val totalRecall = if (allReviewCount == 0) 0 else totalRemembered * 100 / allReviewCount
                        Text("Learning analytics", style = MaterialTheme.typography.headlineSmall)
                        Text("Insights from your saved review history", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SummaryCard("All-time reviews", allReviewCount.toString(), Modifier.weight(1f))
                            SummaryCard("Overall recall", if (allReviewCount == 0) "—" else "$totalRecall%", Modifier.weight(1f))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SummaryCard("Active days (7d)", activeDays.toString(), Modifier.weight(1f))
                            SummaryCard("Current streak", "$streak day(s)", Modifier.weight(1f))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SummaryCard("7-day reviews", reviewedThisWeek.toString(), Modifier.weight(1f))
                            SummaryCard("7-day recall", if (reviewedThisWeek == 0) "—" else "$weeklyRecallPercent%", Modifier.weight(1f))
                        }
                        Text("Daily activity — last 7 days", style = MaterialTheme.typography.titleMedium)
                        dayKeys.forEachIndexed { index, start ->
                            val dateLabel = java.text.SimpleDateFormat("EEE, d", java.util.Locale.getDefault()).format(java.util.Date(start))
                            val count = dailyCounts[index]
                            val recallForDay = if (count == 0) "—" else "${dailyRemembered[index] * 100 / count}% recall"
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(dateLabel, modifier = Modifier.width(72.dp), style = MaterialTheme.typography.bodySmall)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    LinearProgressIndicator(progress = { count.toFloat() / maxDaily }, modifier = Modifier.fillMaxWidth())
                                    Text("$count reviews • $recallForDay", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Text("Recall rate is the share of review attempts marked Remembered. It is a learning signal, not a grade.", style = MaterialTheme.typography.bodySmall)
                        if (allReviewCount == 0) Text("No review history yet. Review vocabulary to start building analytics.")
                    }
                    "Achievements" -> {
                        val streakDays = StudyStreak.calculate(allReviewTimestamps)
                        val milestones = listOf(
                            Triple("First Leaf", "Save your first vocabulary word.", wordCount >= 1),
                            Triple("Growing Branch", "Collect 50 vocabulary words.", wordCount >= 50),
                            Triple("Word Grove", "Collect 250 vocabulary words.", wordCount >= 250),
                            Triple("First Mastery", "Master your first word.", masteredCount >= 1),
                            Triple("Forest Keeper", "Master 100 words.", masteredCount >= 100),
                            Triple("Seven-Day Flame", "Study on seven consecutive days.", streakDays >= 7)
                        )
                        Text("Achievements", style = MaterialTheme.typography.headlineSmall)
                        Text("Small steps grow into a strong vocabulary.", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SummaryCard("Unlocked", milestones.count { it.third }.toString(), Modifier.weight(1f))
                            SummaryCard("Available", (milestones.size - milestones.count { it.third }).toString(), Modifier.weight(1f))
                        }
                        milestones.forEach { (title, description, unlocked) ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = if (unlocked) Color(0xFF173B2A) else MaterialTheme.colorScheme.surface)) {
                                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text(if (unlocked) "🏆" else "🔒", style = MaterialTheme.typography.headlineMedium)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(title, style = MaterialTheme.typography.titleMedium)
                                        Text(description, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text(if (unlocked) "Unlocked" else "Locked", color = if (unlocked) Color(0xFF8DEB77) else MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Text("Achievements are calculated from your local vocabulary and review history.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                    "More" -> {
                        Text("Your learning forest", style = MaterialTheme.typography.headlineSmall)
                        Text("Track your growth, protect your vocabulary, and shape your study experience.")
                        listOf(
                            Triple("Analytics", "Learning trends, recall, activity, and streaks.", "Analytics"),
                            Triple("Achievements", "Celebrate vocabulary milestones and consistent study.", "Achievements"),
                            Triple("Backup & transfer", "Export or restore your vocabulary backup.", "Backup"),
                            Triple("Settings", "Daily goal, appearance, and preferences.", "Settings")
                        ).forEach { (title, description, destination) ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(title, style = MaterialTheme.typography.titleMedium)
                                    Text(description, style = MaterialTheme.typography.bodyMedium)
                                    Button(onClick = { tab = destination }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Open $title")
                                    }
                                }
                            }
                        }
                    }
                    "Settings" -> {
                        Text("Settings & preferences", style = MaterialTheme.typography.headlineSmall)
                        Text("Personalize your study experience. Preferences are saved on this device.", style = MaterialTheme.typography.bodyMedium)
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Daily study goal", style = MaterialTheme.typography.titleMedium)
                                Text("$dailyGoal review attempts per day", style = MaterialTheme.typography.bodyMedium)
                                Slider(value = dailyGoal.toFloat(), onValueChange = { dailyGoal = (it / 5f).toInt() * 5 }, valueRange = 5f..100f, steps = 18, onValueChangeFinished = { preferences.edit().putInt("daily_goal", dailyGoal).apply() })
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("5", style = MaterialTheme.typography.labelSmall)
                                    Text("100", style = MaterialTheme.typography.labelSmall)
                                }
                                Text("Your goal tracks review attempts, not vocabulary added.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Appearance", style = MaterialTheme.typography.titleMedium)
                                listOf("System", "Light", "Dark").forEach { option ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        RadioButton(selected = themePreference == option, onClick = {
                                            themePreference = option
                                            preferences.edit().putString("theme", option).apply()
                                        })
                                        Text(option, modifier = Modifier.padding(start = 6.dp))
                                    }
                                }
                            }
                        }
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Review schedule", style = MaterialTheme.typography.titleMedium)
                                Text("Exelix schedules remembered words using progressively longer intervals and returns words marked Again to the learning queue.")
                                Text("Current scheduler intervals are built into the app. Custom interval controls and reminders are not available yet.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Storage & privacy", style = MaterialTheme.typography.titleMedium)
                                Text("Vocabulary, review history, and preferences are stored locally on this device. The app works offline.")
                                Text("Export a backup from Backup before moving devices or reinstalling.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Text("Exelix • 1.0.0", style = MaterialTheme.typography.labelSmall)
                    }
                    "Library" -> {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Vocabulary library", style = MaterialTheme.typography.headlineSmall)
                            Button(onClick = { editingId = null; word = ""; meaning = ""; definition = ""; pos = ""; example = ""; synonyms = ""; antonyms = ""; collocations = ""; source = ""; tags = ""; feedback = ""; showAdd = true }) { Text("Add word") }
                        }
                        OutlinedTextField(search, { search = it }, label = { Text("Search vocabulary") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Text("${filtered.size} words", style = MaterialTheme.typography.labelMedium)
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(filtered, key = { it.id }) { item ->
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(item.word, style = MaterialTheme.typography.titleLarge)
                                        if (item.partOfSpeech.isNotBlank()) Text(item.partOfSpeech, style = MaterialTheme.typography.labelMedium)
                                        if (item.banglaMeaning.isNotBlank()) Text(item.banglaMeaning, style = MaterialTheme.typography.bodyLarge)
                                        if (item.englishDefinition.isNotBlank()) Text(item.englishDefinition, style = MaterialTheme.typography.bodyMedium)
                                        if (!item.exampleSentence.isNullOrBlank()) Text("Example: ${item.exampleSentence}", style = MaterialTheme.typography.bodySmall)
                                        if (!item.synonym.isNullOrBlank()) Text("Synonyms: ${item.synonym}", style = MaterialTheme.typography.bodySmall)
                                        if (!item.antonym.isNullOrBlank()) Text("Antonyms: ${item.antonym}", style = MaterialTheme.typography.bodySmall)
                                        if (item.tags.isNotBlank()) Text("Tags: ${item.tags}", style = MaterialTheme.typography.labelSmall)
                                        Text(item.masteryStatus, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            TextButton(onClick = {
                                                editingId = item.id
                                                word = item.word
                                                meaning = item.banglaMeaning
                                                definition = item.englishDefinition
                                                pos = item.partOfSpeech
                                                example = item.exampleSentence.orEmpty()
                                                synonyms = item.synonym.orEmpty()
                                                antonyms = item.antonym.orEmpty()
                                                collocations = item.collocation.orEmpty()
                                                source = item.examSourceRef.orEmpty()
                                                tags = item.tags
                                                feedback = ""
                                                showAdd = true
                                            }) { Text("Edit") }
                                            TextButton(onClick = { pendingDelete = item }) { Text("Delete") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    "Review" -> {
                        Text("Revision Garden", style = MaterialTheme.typography.headlineSmall)
                        Text("${due.size} due now", style = MaterialTheme.typography.labelLarge)
                        Text("Completed this session: $sessionReviewed", style = MaterialTheme.typography.bodyMedium)
                        val sessionTotal = (sessionReviewed + due.size).coerceAtLeast(1)
                        LinearProgressIndicator(
                            progress = { (sessionReviewed.toFloat() / sessionTotal).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Session progress: $sessionReviewed / $sessionTotal", style = MaterialTheme.typography.labelSmall)
                        val current = due.firstOrNull()
                        if (current == null) Text(if (sessionReviewed > 0) "Session complete. Great work!" else "Nothing due right now. Nice work.")
                        else {
                            var revealed by remember(current.id) { mutableStateOf(false) }
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(current.word, style = MaterialTheme.typography.headlineMedium)
                                    if (current.partOfSpeech.isNotBlank()) Text(current.partOfSpeech, style = MaterialTheme.typography.labelMedium)
                                    if (revealed) {
                                        Text(current.banglaMeaning, style = MaterialTheme.typography.titleLarge)
                                        if (current.englishDefinition.isNotBlank()) Text(current.englishDefinition)
                                        if (!current.exampleSentence.isNullOrBlank()) Text(current.exampleSentence, style = MaterialTheme.typography.bodySmall)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = {
                                                scope.launch {
                                                    dao.insertHistory(StudyHistoryEvent(vocabularyId = current.id, word = current.word, remembered = false))
                                                    val result = ReviewScheduler.again()
                                                    dao.update(current.copy(correctStreak = 0, incorrectStreak = current.incorrectStreak + 1, masteryStatus = result.status, nextReviewDate = result.nextReviewAt))
                                                    sessionReviewed++
                                                }
                                            }) { Text("Again") }
                                            Button(onClick = {
                                                scope.launch {
                                                    dao.insertHistory(StudyHistoryEvent(vocabularyId = current.id, word = current.word, remembered = true))
                                                    val result = ReviewScheduler.remembered(current.correctStreak)
                                                    dao.update(current.copy(correctStreak = result.streak, incorrectStreak = 0, masteryStatus = result.status, nextReviewDate = result.nextReviewAt))
                                                    sessionReviewed++
                                                }
                                            }) { Text("Remembered") }
                                        }
                                    } else Button(onClick = { revealed = true }) { Text("Reveal answer") }
                                }
                            }
                        }
                    }
                    "History" -> {
                        Text("Study history", style = MaterialTheme.typography.headlineSmall)
                        Text("Showing the most recent 200 review events.")
                        Text("Today: $reviewedToday reviews • $rememberedToday remembered", style = MaterialTheme.typography.bodyMedium)
                        if (history.isEmpty()) Text("Your review activity will appear here after your first review.")
                        else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(history, key = { it.eventId }) { event ->
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(event.word, style = MaterialTheme.typography.titleMedium)
                                        Text(if (event.remembered) "Remembered" else "Again", color = if (event.remembered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary)
                                        Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(event.reviewedAt)), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        Text("Backup & transfer", style = MaterialTheme.typography.headlineSmall)
                        Text("Full JSON backups include vocabulary, review history, study goal, and appearance. Restore merges vocabulary and safely skips duplicate review events; current entries are preserved.")
                        Button(onClick = { exportLauncher.launch("Exelix-backup.json") }, modifier = Modifier.fillMaxWidth()) { Text("Export JSON backup") }
                        OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/json")) }, modifier = Modifier.fillMaxWidth()) { Text("Restore / merge JSON backup") }
                        OutlinedButton(onClick = { csvImportLauncher.launch(arrayOf("text/*", "application/vnd.ms-excel")) }, modifier = Modifier.fillMaxWidth()) { Text("Import CSV / TSV with preview") }
                        OutlinedButton(onClick = { markdownImportLauncher.launch(arrayOf("text/markdown", "text/plain", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Text("Import Exelix Markdown with preview") }
                        OutlinedButton(onClick = { markdownExportLauncher.launch("Exelix-vocabulary.md") }, modifier = Modifier.fillMaxWidth()) { Text("Export vocabulary as Markdown") }
                        if (backupFeedback.isNotBlank()) Text(backupFeedback, color = MaterialTheme.colorScheme.primary)
                        Text("Recent imports", style = MaterialTheme.typography.titleMedium)
                        if (importBatches.isEmpty()) Text("Import history will appear here after your first CSV, TSV, or JSON restore.")
                        else importBatches.take(5).forEach { batch ->
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(batch.fileName, style = MaterialTheme.typography.titleSmall)
                                    Text("${batch.wordCount} words added", style = MaterialTheme.typography.bodyMedium)
                                    Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(batch.importedAt)), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showImportPreview) AlertDialog(
        onDismissRequest = { showImportPreview = false },
        title = { Text("Import preview (${pendingImport.size} rows)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Preview of the first rows. Existing vocabulary will be skipped.")
                val existingWordKeys = words.map { it.normalizedWord }.toSet()
                val alreadyInLibrary = pendingImport.count { it.normalizedWord in existingWordKeys }
                val repeatedInFile = pendingImport.groupBy { it.normalizedWord }.values.sumOf { group -> (group.size - 1).coerceAtLeast(0) }
                Text("Already in library: $alreadyInLibrary • Repeated in file: $repeatedInFile", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                pendingImport.take(5).forEach { item ->
                    Column {
                        Text(item.word, style = MaterialTheme.typography.titleMedium)
                        if (item.banglaMeaning.isNotBlank()) Text(item.banglaMeaning)
                        if (item.englishDefinition.isNotBlank()) Text(item.englishDefinition, style = MaterialTheme.typography.bodySmall)
                    }
                    Divider()
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                scope.launch {
                    val result = dao.mergeImport(importSource, pendingImport)
                    backupFeedback = "Import complete: ${result.added} added, ${result.duplicates} duplicates skipped."
                    pendingImport = emptyList()
                    showImportPreview = false
                }
            }) { Text("Import ${pendingImport.size} words") }
        },
        dismissButton = { TextButton(onClick = { showImportPreview = false }) { Text("Cancel") } }
    )
    if (selectedTreeWord != null) {
        val selected = selectedTreeWord!!
        AlertDialog(
            onDismissRequest = { selectedTreeWord = null },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(selected.word, style = MaterialTheme.typography.headlineSmall)
                    Text(selected.partOfSpeech.ifBlank { "Vocabulary" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (selected.banglaMeaning.isNotBlank()) {
                        Text("বাংলা অর্থ", color = Color(0xFF79DCA5), style = MaterialTheme.typography.titleSmall)
                        Text(selected.banglaMeaning)
                    }
                    if (selected.englishDefinition.isNotBlank()) {
                        Text("Definition", style = MaterialTheme.typography.titleSmall)
                        Text(selected.englishDefinition)
                    }
                    if (!selected.synonym.isNullOrBlank()) { Text("Synonyms", style = MaterialTheme.typography.titleSmall); Text(selected.synonym!!) }
                    if (!selected.antonym.isNullOrBlank()) { Text("Antonyms", style = MaterialTheme.typography.titleSmall); Text(selected.antonym!!) }
                    if (!selected.exampleSentence.isNullOrBlank()) { Text("Example", style = MaterialTheme.typography.titleSmall); Text("“${selected.exampleSentence}”") }
                    if (!selected.collocation.isNullOrBlank()) { Text("Collocations", style = MaterialTheme.typography.titleSmall); Text(selected.collocation!!) }
                    Text("Learning status: ${selected.masteryStatus}", style = MaterialTheme.typography.labelMedium)
                    if (selected.tags.isNotBlank()) Text("Branches: ${selected.tags}")
                    val selectedTags = selected.tags.split(',', ';', '|').map { it.trim().lowercase() }.filter { it.isNotBlank() }
                    val related = words.asSequence().filter { candidate ->
                        candidate.id != selected.id && (
                            (selectedTags.isNotEmpty() && candidate.tags.split(',', ';', '|').any { it.trim().lowercase() in selectedTags }) ||
                            candidate.synonym.orEmpty().split(',', ';').any { it.trim().equals(selected.word, true) } ||
                            selected.synonym.orEmpty().split(',', ';').any { syn -> syn.trim().equals(candidate.word, true) }
                        )
                    }.distinctBy { it.id }.take(8).toList()
                    if (related.isNotEmpty()) {
                        Text("Related words in your tree", style = MaterialTheme.typography.titleSmall, color = Color(0xFF79DCA5))
                        related.forEach { relatedWord ->
                            TextButton(onClick = { selectedTreeWord = relatedWord }, modifier = Modifier.fillMaxWidth()) {
                                Text("${relatedWord.word}  ·  ${relatedWord.banglaMeaning}", modifier = Modifier.weight(1f))
                                Text("›")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    word = selected.word
                    meaning = selected.banglaMeaning
                    definition = selected.englishDefinition
                    pos = selected.partOfSpeech
                    example = selected.exampleSentence.orEmpty()
                    synonyms = selected.synonym.orEmpty()
                    antonyms = selected.antonym.orEmpty()
                    collocations = selected.collocation.orEmpty()
                    source = selected.examSourceRef.orEmpty()
                    tags = selected.tags
                    editingId = selected.id
                    selectedTreeWord = null
                    showAdd = true
                }) { Text("Edit word") }
            },
            dismissButton = { TextButton(onClick = { selectedTreeWord = null }) { Text("Close") } }
        )
    }
    if (pendingDelete != null) AlertDialog(
        onDismissRequest = { pendingDelete = null },
        title = { Text("Delete vocabulary?") },
        text = { Text("Delete \"${pendingDelete?.word}\" from your library? This cannot be undone.") },
        confirmButton = {
            Button(onClick = {
                val target = pendingDelete
                pendingDelete = null
                if (target != null) scope.launch { dao.delete(target) }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
    )
    if (showAdd) AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(if (editingId == null) "Add vocabulary" else "Edit vocabulary") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                    OutlinedTextField(word, { word = it }, label = { Text("Word *") }, singleLine = true)
                    OutlinedTextField(meaning, { meaning = it }, label = { Text("Bangla meaning") })
                    OutlinedTextField(definition, { definition = it }, label = { Text("English definition") })
                    OutlinedTextField(pos, { pos = it }, label = { Text("Part of speech") })
                    OutlinedTextField(example, { example = it }, label = { Text("Example sentence") })
                    OutlinedTextField(synonyms, { synonyms = it }, label = { Text("Synonyms") })
                    OutlinedTextField(antonyms, { antonyms = it }, label = { Text("Antonyms") })
                    OutlinedTextField(collocations, { collocations = it }, label = { Text("Collocations") })
                    OutlinedTextField(source, { source = it }, label = { Text("Source / exam") })
                    OutlinedTextField(tags, { tags = it }, label = { Text("Tree branches / tags") }, supportingText = { Text("Separate branches with commas. Use / for nested branches, e.g. Politics/Government/Policy.") })
                    if (feedback.isNotBlank()) Text(feedback, color = MaterialTheme.colorScheme.primary)
                }
            },
            confirmButton = {
                Button(enabled = word.isNotBlank(), onClick = {
                    scope.launch {
                        val normalized = word.trim().lowercase()
                        val common = VocabWord(word = word.trim(), normalizedWord = normalized, banglaMeaning = meaning.trim(), englishDefinition = definition.trim(), partOfSpeech = pos.trim(), exampleSentence = example.trim().ifBlank { null }, synonym = synonyms.trim().ifBlank { null }, antonym = antonyms.trim().ifBlank { null }, collocation = collocations.trim().ifBlank { null }, examSourceRef = source.trim().ifBlank { null }, tags = tags.trim())
                        val currentId = editingId
                        if (currentId != null) {
                            val duplicate = words.any { it.id != currentId && it.normalizedWord == normalized }
                            val existing = words.firstOrNull { it.id == currentId }
                            if (duplicate) feedback = "Another entry already uses this word."
                            else if (existing != null) {
                                dao.update(existing.copy(word = common.word, normalizedWord = common.normalizedWord, banglaMeaning = common.banglaMeaning, englishDefinition = common.englishDefinition, partOfSpeech = common.partOfSpeech, exampleSentence = common.exampleSentence, synonym = common.synonym, antonym = common.antonym, collocation = common.collocation, examSourceRef = common.examSourceRef, tags = common.tags))
                                showAdd = false
                                editingId = null
                                feedback = ""
                            }
                        } else {
                            val id = dao.insertIgnore(common)
                            feedback = if (id == -1L) "This word already exists." else "Added."
                            if (id != -1L) { word = ""; meaning = ""; definition = ""; pos = ""; example = ""; synonyms = ""; antonyms = ""; collocations = ""; source = ""; tags = ""; showAdd = false }
                        }
                    }
                }) { Text(if (editingId == null) "Save" else "Save changes") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Cancel") } }
        )
    }
}


@Composable
private fun WordTreeHome(
    words: List<VocabWord>,
    dueCount: Int,
    masteredCount: Int,
    learningCount: Int,
    onOpenWord: (VocabWord) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenProgress: () -> Unit
) {
    val forest = Color(0xFF071A17)
    val leaf = Color(0xFF8DEB77)
    var query by remember { mutableStateOf("") }
    var chosenBranch by remember { mutableStateOf<String?>(null) }
    fun pathsFor(entry: VocabWord): List<String> =
        entry.tags.split(',', ';', '|').map { it.trim().trim('/') }.filter { it.isNotBlank() }
            .ifEmpty { listOf("General") }
    val categories = remember(words) {
        words.flatMap { entry ->
            pathsFor(entry).map { it.substringBefore('/') to entry }
        }.groupBy({ it.first }, { it.second })
            .mapValues { (_, entries) -> entries.distinctBy { it.id } }
            .toList().sortedByDescending { it.second.size }
    }
    val subcategories = remember(words, chosenBranch) {
        if (chosenBranch == null) emptyList() else words.flatMap { entry ->
            pathsFor(entry).mapNotNull { path ->
                if (path.startsWith("$chosenBranch/", ignoreCase = true)) path.removePrefix("$chosenBranch/").substringBefore('/').takeIf { it.isNotBlank() }?.let { it to entry } else null
            }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.distinctBy { word -> word.id } }.toList().sortedByDescending { it.second.size }
    }
    val visibleWords = remember(words, chosenBranch, query) {
        words.filter { entry ->
            (chosenBranch == null || pathsFor(entry).any { it.equals(chosenBranch, true) || it.startsWith("$chosenBranch/", true) } || (chosenBranch == "General" && entry.tags.isBlank())) &&
                (query.isBlank() || listOf(entry.word, entry.banglaMeaning, entry.englishDefinition, entry.tags, entry.synonym.orEmpty(), entry.antonym.orEmpty()).any { it.contains(query, true) })
        }.sortedBy { it.word.lowercase() }
    }
    val total = words.size
    val progress = if (total == 0) 0 else masteredCount * 100 / total
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = forest),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                Modifier.fillMaxWidth().padding(18.dp),
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("🌿  Exelix", color = leaf, style = MaterialTheme.typography.titleMedium)
                Text("The Word Tree", color = Color(0xFFFFE69A), style = MaterialTheme.typography.headlineMedium)
                Text("Every word has a place.", color = Color(0xFFE1E9D8), style = MaterialTheme.typography.bodyMedium)
                Text("🌳", style = MaterialTheme.typography.displayLarge)
                Text("$total words growing in your tree", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TreeMetric("🌱", "Mastered", masteredCount.toString(), Modifier.weight(1f))
                    TreeMetric("🍃", "Learning", learningCount.toString(), Modifier.weight(1f))
                    TreeMetric("🔥", "To revise", dueCount.toString(), Modifier.weight(1f))
                }
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = leaf,
                    trackColor = Color(0xFF29463A)
                )
                Text("$progress% mastered", color = Color(0xFFCDEBCB), style = MaterialTheme.typography.labelMedium)
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search words and branches") },
            leadingIcon = { Text("⌕", style = MaterialTheme.typography.headlineSmall) },
            shape = RoundedCornerShape(18.dp)
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (chosenBranch == null) "Explore your branches" else chosenBranch!!.replace("/", "  ›  "), style = MaterialTheme.typography.titleLarge)
            if (chosenBranch != null) TextButton(onClick = { chosenBranch = chosenBranch!!.substringBeforeLast("/", "").takeIf { it.isNotBlank() } }) { Text("Back") }
        }
        if (categories.isEmpty()) {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your tree is waiting for its first leaves.", style = MaterialTheme.typography.titleMedium)
                    Text("Add vocabulary and assign branch names in the Tags field. Each tag becomes a branch here.")
                    Button(onClick = onOpenLibrary) { Text("Add your first words") }
                }
            }
        } else if (chosenBranch == null && query.isBlank()) {
            WordTreeMap(categories.take(7), onBranch = { chosenBranch = it })
            Text("Tap a branch to explore its words.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            categories.drop(7).take(8).forEach { (name, entries) ->
                TextButton(onClick = { chosenBranch = name }, modifier = Modifier.fillMaxWidth()) {
                    Text("🌿  $name  •  ${entries.size} words", modifier = Modifier.weight(1f))
                }
            }
        }
        if (chosenBranch != null || query.isNotBlank()) {
            if (subcategories.isNotEmpty()) {
                Text("Sub-branches", style = MaterialTheme.typography.titleMedium)
                subcategories.forEach { (name, entries) ->
                    Card(onClick = { chosenBranch = "$chosenBranch/$name" }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("🌿  $name")
                            Text("${entries.size} words  ›", color = leaf)
                        }
                    }
                }
            }
            Text("${visibleWords.size} words in this view", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
            if (visibleWords.isEmpty()) Text("No matching words in this branch.")
            visibleWords.take(250).forEach { entry ->
                Card(
                    onClick = { onOpenWord(entry) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(Modifier.fillMaxWidth().padding(13.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(if (entry.masteryStatus == "Mastered") "🍃" else if (entry.masteryStatus == "Learning") "🌱" else "🌾", style = MaterialTheme.typography.titleLarge)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(entry.word, style = MaterialTheme.typography.titleMedium)
                            if (entry.banglaMeaning.isNotBlank()) Text(entry.banglaMeaning, color = MaterialTheme.colorScheme.secondary)
                            Text(entry.partOfSpeech.ifBlank { entry.masteryStatus }, style = MaterialTheme.typography.labelSmall)
                        }
                        Text("›", style = MaterialTheme.typography.headlineSmall, color = leaf)
                    }
                }
            }
            if (visibleWords.size > 250) Text("Showing the first 250 results. Refine your search to narrow the branch.", style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenLibrary, modifier = Modifier.weight(1f)) { Text("Explore words") }
            Button(onClick = onOpenReview, modifier = Modifier.weight(1f)) { Text("Revision garden") }
        }
        OutlinedButton(onClick = onOpenProgress, modifier = Modifier.fillMaxWidth()) { Text("View your learning progress  →") }
    }
}


@Composable
private fun WordTreeMap(branches: List<Pair<String, List<VocabWord>>>, onBranch: (String) -> Unit) {
    val wood = Color(0xFFB77A35)
    val glow = Color(0xFFFFD36D)
    BoxWithConstraints(Modifier.fillMaxWidth().height(330.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xFF071B1C))) {
        val w = maxWidth
        val h = maxHeight
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width * .5f
            val base = size.height * .94f
            val crown = size.height * .28f
            val trunk = Path().apply {
                moveTo(cx - 17.dp.toPx(), base)
                cubicTo(cx - 28.dp.toPx(), size.height*.72f, cx - 4.dp.toPx(), size.height*.54f, cx, crown)
                cubicTo(cx + 3.dp.toPx(), size.height*.55f, cx + 28.dp.toPx(), size.height*.73f, cx + 18.dp.toPx(), base)
                close()
            }
            drawPath(trunk, wood)
            drawLine(glow, Offset(cx, size.height*.78f), Offset(cx, crown+12.dp.toPx()), 5.dp.toPx())
            val limbs = listOf(
                Offset(cx, size.height*.69f) to Offset(size.width*.18f, size.height*.40f),
                Offset(cx, size.height*.61f) to Offset(size.width*.82f, size.height*.37f),
                Offset(cx, size.height*.52f) to Offset(size.width*.30f, size.height*.22f),
                Offset(cx, size.height*.45f) to Offset(size.width*.70f, size.height*.19f),
                Offset(cx, size.height*.38f) to Offset(size.width*.50f, size.height*.10f)
            )
            limbs.forEach { (a,b) ->
                drawLine(wood, a, b, 8.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawLine(glow, a, b, 2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
            listOf(.12f to .18f,.23f to .11f,.38f to .08f,.62f to .08f,.77f to .13f,.88f to .22f,.08f to .34f,.92f to .34f,.18f to .52f,.82f to .52f).forEachIndexed { i,p ->
                drawCircle(if(i%2==0) Color(0xFF2E9B55) else Color(0xFF67B95A), 10.dp.toPx(), Offset(size.width*p.first,size.height*p.second))
            }
        }
        val spots = listOf(.50f to .10f,.16f to .30f,.84f to .30f,.27f to .56f,.73f to .56f,.50f to .40f,.50f to .73f)
        branches.forEachIndexed { i, pair ->
            val (name, entries) = pair
            val spot = spots[i]
            Box(
                Modifier.offset(x=w*spot.first-49.dp,y=h*spot.second-42.dp).size(98.dp,84.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(if(i==0) Color(0xFF164C32) else Color(0xE6102928))
                    .border(1.5.dp,if(i==0) glow else Color(0xFF75C87B),RoundedCornerShape(24.dp))
                    .clickable { onBranch(name) }.padding(5.dp),
                contentAlignment=androidx.compose.ui.Alignment.Center
            ) {
                Column(horizontalAlignment=androidx.compose.ui.Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    Text(if(i==0) "🌳" else "🍃",style=MaterialTheme.typography.titleMedium)
                    Text(name,color=Color.White,style=MaterialTheme.typography.labelMedium,maxLines=2,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    Text(entries.size.toString(),color=Color(0xFFB9F58C),style=MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun TreeMetric(emoji: String, label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF19352C)), shape = RoundedCornerShape(15.dp)) {
        Column(Modifier.fillMaxWidth().padding(9.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            Text(emoji, style = MaterialTheme.typography.titleMedium)
            Text(value, color = Color.White, style = MaterialTheme.typography.titleMedium)
            Text(label, color = Color(0xFFBBD4C1), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
fun SummaryCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.headlineMedium)
        }
    }
}
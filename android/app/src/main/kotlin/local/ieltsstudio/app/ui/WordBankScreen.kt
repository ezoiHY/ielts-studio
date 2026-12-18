package local.ieltsstudio.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import local.ieltsstudio.app.AppGraph
import local.ieltsstudio.core.Days
import local.ieltsstudio.core.now
import local.ieltsstudio.core.words.StudyWord
import local.ieltsstudio.core.words.WordMastery
import local.ieltsstudio.core.words.WordMemory
import local.ieltsstudio.core.words.WordSkill
import local.ieltsstudio.core.words.Words
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WordBankScreen(graph: AppGraph) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<StudyWord?>(null) }
    val results by produceState(initialValue = emptyList<StudyWord>(), query) {
        value = withContext(Dispatchers.Default) {
            if (query.isBlank()) Words.bank.entries else Words.bank.search(query.trim())
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp)) {
            Text("词库", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            Text(
                "${Words.bank.entries.size} 个雅思备考词汇，释义来自 ECDICT",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                placeholder = { Text("英文、中文释义或搭配") },
                shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(results, key = { it.word }) { item ->
                Column(Modifier.fillMaxWidth().clickable { selected = item }.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(item.word, fontFamily = Serif, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                        if (item.phonetic.isNotEmpty()) {
                            Text("  /${item.phonetic}/", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(item.meaning, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            }
        }
    }
    selected?.let { item ->
        // Open at full height: the detail is long, and one back press should close it.
        ModalBottomSheet(
            onDismissRequest = { selected = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) { WordDetail(graph, item) }
    }
}

@Composable
private fun WordDetail(graph: AppGraph, item: StudyWord) {
    val state by produceState<Pair<WordMemory?, WordMastery?>>(null to null, item) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val store = graph.store
                val memory = store.db.query(
                    "SELECT at,stability,difficulty,due FROM word_reviews WHERE word=? ORDER BY id DESC LIMIT 1", listOf(item.word),
                ).firstOrNull()?.let { WordMemory(it.double("at")!!, it.double("stability")!!, it.double("difficulty")!!, it.double("due")!!) }
                memory to store.wordMastery(local.ieltsstudio.core.now())[item.word]
            }.getOrDefault(null to null)
        }
    }
    LaunchedEffect(item) { if (graph.settings.autoSpeak) graph.speaker.say(item.word) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                item.word, Modifier.weight(1f, fill = false),
                autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = 34.sp, stepSize = 1.sp),
                fontFamily = Serif, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
            )
            SpeakButton { graph.speaker.say(item.word) }
        }
        if (item.phonetic.isNotEmpty()) Text("/${item.phonetic}/", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(item.meaning, style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill(item.topic)
            item.uses.forEach { Pill(it.label, MaterialTheme.colorScheme.secondary) }
        }
        if (item.phrase.isNotEmpty()) Text("常用搭配  ${item.phrase}", fontFamily = Serif, fontStyle = FontStyle.Italic)
        if (item.alternate.isNotEmpty()) Text("另一种拼法  ${item.alternate}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Words.guides[item.word]?.let {
            Text("英文释义  ${it.paraphrase}")
            Text("分段记忆  ${it.chunks}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val examples = Words.bundled[item.word].orEmpty() + Words.families[item.word].orEmpty()
        if (examples.isNotEmpty()) {
            HorizontalDivider()
            Text("例句", style = MaterialTheme.typography.titleSmall)
            examples.forEach { e ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.sentence, fontFamily = Serif)
                        Text(e.translation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SpeakButton { graph.speaker.say(e.sentence) }
                }
            }
        }
        HorizontalDivider()
        val (memory, mastery) = state
        Text("学习情况", style = MaterialTheme.typography.titleSmall)
        if (memory == null) {
            Text("还没学过。每日背词会按词表顺序安排新词。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val due = java.time.Instant.ofEpochSecond(memory.due.toLong()).atZone(Days.zone)
            // Day-based intervals land on midnight; only short retries need a clock time.
            val pattern = if (due.toLocalTime() == java.time.LocalTime.MIDNIGHT) "M月d日" else "M月d日 HH:mm"
            val whenText = if (memory.due <= now()) "已到期" else "下次复习  " + due.format(DateTimeFormatter.ofPattern(pattern))
            Text("$whenText · 记忆稳定性 ${"%.1f".format(memory.stability)} 天")
            mastery?.let { profile ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    WordSkill.entries.forEach { skill ->
                        val record = profile.records[skill]
                        val text = when {
                            record == null || record.recent.size < 3 -> "${skill.title} 待评估"
                            else -> "${skill.title} ${record.correct}/${record.recent.size}"
                        }
                        Pill(text, if (record?.persistent == true) Palette.wrong else MaterialTheme.colorScheme.secondary)
                    }
                }
                Text(profile.reason, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

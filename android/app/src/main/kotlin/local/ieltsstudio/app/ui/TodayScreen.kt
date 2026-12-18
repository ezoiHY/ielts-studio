package local.ieltsstudio.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.ieltsstudio.app.AppGraph
import local.ieltsstudio.core.Days
import local.ieltsstudio.core.now
import local.ieltsstudio.core.words.RoundDashboard
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

class TodayViewModel(private val graph: AppGraph) : ViewModel() {
    var dashboard by mutableStateOf<RoundDashboard?>(null)
        private set
    var streak by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun refresh() {
        val exam = graph.settings.examDate
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val store = graph.store
                    store.roundDashboard(exam = exam) to store.learningStreak()
                }
            }.onSuccess { (board, days) ->
                dashboard = board
                streak = days
                error = null
            }.onFailure { error = it.message }
        }
    }
}

@Composable
fun TodayScreen(vm: TodayViewModel, graph: AppGraph, onStart: (focus: Boolean) -> Unit, onSettings: () -> Unit) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    val board = vm.dashboard
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Header() }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("${vm.streak}", "连续学习天数", Modifier.weight(1f))
                StatTile("${board?.day?.memory?.size ?: "–"}", "已学词数", Modifier.weight(1f))
                StatTile("${board?.day?.due?.size ?: "–"}", "到期待复习", Modifier.weight(1f))
            }
        }
        item { ExamCard(graph.settings.examDate, onSettings) }
        item { WordsCard(board, vm.error, onStart) }
        if (board != null && (board.count > 0 || board.activeTime > 0)) item { ProgressCard(board) }
        item { RoadmapCard() }
    }
}

@Composable
private fun Header() {
    val today = Days.date(now())
    val week = today.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CHINA)
    Column {
        Text("今日", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Text(
            today.format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)) + " · " + week,
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ExamCard(exam: Double?, onSettings: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Event, null, tint = MaterialTheme.colorScheme.secondary)
            Spacer(Modifier.size(10.dp))
            if (exam != null) {
                val days = Days.between(now(), exam)
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            days > 0 -> "距离考试 $days 天"
                            days == 0 -> "今天考试，加油"
                            else -> "考试日期已过"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        Days.date(exam).format(DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)) +
                            if (days in 0..6) " · 考前一周，背词以巩固为主" else "",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text("设置考试日期后，背词计划会在考前一周自动转向巩固。", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = onSettings) { Text(if (exam == null) "设置" else "修改") }
        }
    }
}

@Composable
private fun WordsCard(board: RoundDashboard?, error: String?, onStart: (Boolean) -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.size(10.dp))
            Text("每日背词", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (board?.complete == true) Pill("今日已达标", Palette.correct)
        }
        when {
            error != null -> Text(error, color = MaterialTheme.colorScheme.error)
            board == null -> Text("正在读取学习记录…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                Text(board.subtitle, style = MaterialTheme.typography.bodyLarge)
                Text(board.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!board.available) {
                    board.refreshAt?.let {
                        val at = java.time.Instant.ofEpochSecond(it.toLong()).atZone(Days.zone)
                        Text("下一个词 ${at.format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))} 到期", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Button(onClick = { onStart(false) }, enabled = board.available, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text(board.button + " · 6 分钟", style = MaterialTheme.typography.titleMedium)
                }
                if (board.focusCount > 0 && !board.resuming) {
                    FilledTonalButton(onClick = { onStart(true) }, modifier = Modifier.fillMaxWidth()) {
                        Text("弱项加练 · ${board.focusCount} 词")
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressCard(board: RoundDashboard) {
    SectionCard {
        Text("今天的背词", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("完成 ${board.count} 轮")
            Pill("新学 ${board.fresh} 词", MaterialTheme.colorScheme.secondary)
            Pill("复习 ${board.reviewed} 词", MaterialTheme.colorScheme.secondary)
            if (board.spelling.total > 0) Pill("拼写 ${board.spelling.rate}", Palette.correct)
            if (board.context.total > 0) Pill("语境 ${board.context.rate}", Palette.correct)
            Pill("用时 ${(board.activeTime / 60).roundToInt()} 分钟", MaterialTheme.colorScheme.tertiary)
        }
        if (board.upcoming.isNotEmpty()) {
            Text("接下来的新词：" + board.upcoming.joinToString("、"), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RoadmapCard() {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Construction, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.size(10.dp))
            Text("迁移中", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            "接下来加入：语境实练、四科短练、阅读热身。背词记录可以在「设置 → 与 Mac 同步」里和 Mac 版合并。",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

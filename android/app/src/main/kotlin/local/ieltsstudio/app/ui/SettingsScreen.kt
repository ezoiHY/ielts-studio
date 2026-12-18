package local.ieltsstudio.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import local.ieltsstudio.app.AppGraph
import local.ieltsstudio.app.BuildInfo
import local.ieltsstudio.app.Speaker
import local.ieltsstudio.core.Days
import local.ieltsstudio.core.Epoch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(graph: AppGraph, onSync: () -> Unit) {
    val settings = graph.settings
    val context = LocalContext.current
    var picking by rememberSaveable { mutableStateOf(false) }
    var license by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)

        SectionCard {
            Text("考试", style = MaterialTheme.typography.titleMedium)
            val exam = settings.examDate
            Text(
                exam?.let { "考试日期  " + Days.date(it).format(DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE", Locale.CHINA)) }
                    ?: "还没有设置考试日期",
            )
            Text("考前一周，背词计划会减少新词、优先巩固。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picking = true }) { Text(if (exam == null) "选择日期" else "修改日期") }
                if (exam != null) TextButton(onClick = { settings.updateExamDate(null) }) { Text("清除") }
            }
        }

        SectionCard {
            Text("朗读", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("自动发音")
                    Text("出题时朗读单词，答完朗读例句", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = settings.autoSpeak, onCheckedChange = settings::updateAutoSpeak)
            }
            Text("当前语音  ${graph.speaker.voice.label}")
            if (graph.speaker.voice != Speaker.Voice.British && graph.speaker.voice != Speaker.Voice.Loading) {
                Text(
                    "可以在系统的「文字转语音」里安装英文语音包，或换用支持英音的语音引擎。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { graph.speaker.say("Welcome to IELTS Studio. Accommodation, evidence, sustainable.") }) { Text("试听") }
                TextButton(onClick = { runCatching { context.startActivity(Speaker.settingsIntent()) } }) { Text("系统语音设置") }
            }
        }

        SectionCard {
            Text("与 Mac 同步", style = MaterialTheme.typography.titleMedium)
            val last = settings.lastSync
            if (last == null) {
                Text("还没有和 Mac 同步过")
            } else {
                Text("上次同步  ${syncTime(last.at)} · ${last.mac}")
                Text(last.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "在 Mac 版左侧栏打开「手机同步」，点「开始配对」，再在这里扫码。两台设备要连同一个 Wi-Fi。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(onClick = onSync) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("扫码同步")
            }
        }

        SectionCard {
            Text("学习记录", style = MaterialTheme.typography.titleMedium)
            Text("保存在本机，表结构与 Mac 版相同，同步时两边按时间合并。")
            Text(
                "背词例句目前只用内置例句（覆盖前 120 个主题词）。没有例句的词会提示「留待补练」，不影响分数。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard {
            Text("关于", style = MaterialTheme.typography.titleMedium)
            Text("IELTS Studio 安卓版 ${BuildInfo.versionName(context)}")
            Text(
                "词表参考 ECDICT 的 IELTS 标签，例句和练习为本项目原创。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { license = true }) { Text("词库说明与许可") }
        }
    }

    if (picking) {
        val initial = settings.examDate?.let { Days.date(it) } ?: LocalDate.now(Days.zone).plusDays(30)
        // DatePicker works in UTC milliseconds at midnight.
        val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        val day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        settings.updateExamDate(Days.start(day))
                    }
                    picking = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("取消") } },
        ) { DatePicker(state = state) }
    }

    if (license) {
        val text = remember { graph.asset("Sources.txt") + "\n\n" + graph.asset("ECDICT-LICENSE.txt") }
        AlertDialog(
            onDismissRequest = { license = false },
            confirmButton = { TextButton(onClick = { license = false }) { Text("关闭") } },
            title = { Text("词库说明与许可") },
            text = { Text(text, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) },
        )
    }
}

private fun syncTime(at: Epoch): String =
    Instant.ofEpochSecond(at.toLong()).atZone(Days.zone).format(DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA))

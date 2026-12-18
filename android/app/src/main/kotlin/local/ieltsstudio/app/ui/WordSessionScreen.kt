package local.ieltsstudio.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import local.ieltsstudio.app.AppGraph
import local.ieltsstudio.core.words.RoundCard
import local.ieltsstudio.core.words.StudyWord
import local.ieltsstudio.core.words.VocabGrade
import local.ieltsstudio.core.words.WordExercise
import local.ieltsstudio.core.words.WordFocus
import local.ieltsstudio.core.words.WordRound
import local.ieltsstudio.core.words.WordSkill
import local.ieltsstudio.core.words.WordStage
import local.ieltsstudio.core.words.Words
import local.ieltsstudio.core.words.assessedSkill
import local.ieltsstudio.core.words.task
import local.ieltsstudio.core.words.title

@Composable
fun WordSessionScreen(vm: WordSessionViewModel, graph: AppGraph, onClose: () -> Unit) {
    val close = {
        vm.leave()
        onClose()
    }
    BackHandler(onBack = close)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.checkpoint() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.resumeClock() }

    val card = vm.card
    val round = vm.round
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        TopBar(vm, graph, card, round, close)
        HorizontalDivider()
        val issue = vm.issue
        val item = card?.let { Words.bank.byWord[it.word] }
        when {
            issue != null -> Paused(issue, close)
            card != null && item != null -> CardBody(vm, graph, card, item)
            round?.finished != null -> Summary(round, onAgain = { vm.start() }, onDone = close)
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
    }
}

@Composable
private fun TopBar(vm: WordSessionViewModel, graph: AppGraph, card: RoundCard?, round: WordRound?, close: () -> Unit) {
    var tick by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(card, vm.checked) {
        while (true) {
            tick = vm.cardSeconds
            delay(500)
        }
    }
    Column(Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.Filled.Close, contentDescription = "返回") }
            Text(
                card?.title ?: "本轮小结", style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f), maxLines = 1,
            )
            Text("发音", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.size(6.dp))
            Switch(checked = graph.settings.autoSpeak, onCheckedChange = graph.settings::updateAutoSpeak)
        }
        if (round != null && card != null) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(progress = { round.progress.toFloat() }, modifier = Modifier.weight(1f))
                Spacer(Modifier.size(12.dp))
                val time = round.elapsed + tick
                Text(
                    "${round.answered}/${round.answered + round.queue.size} · " +
                        if (time >= WordRound.DURATION) "答完本题收尾" else "${WordRound.clock(time)} / 6:00",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Paused(issue: String, close: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.PauseCircle, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text("学习已暂停", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(issue, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))
        Button(onClick = close) { Text("返回") }
    }
}

@Composable
private fun CardBody(vm: WordSessionViewModel, graph: AppGraph, card: RoundCard, item: StudyWord) {
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(vm.checked) {
        when (vm.checked) {
            true -> haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            false -> haptic.performHapticFeedback(HapticFeedbackType.Reject)
            null -> Unit
        }
    }
    Column(Modifier.fillMaxSize()) {
        // On the first pass, a tap anywhere on the card turns it over.
        val flip = card.stage == WordStage.look && !vm.revealed
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, null, enabled = flip) { vm.revealed = true }
                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!card.task.choice || vm.checked != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill(item.topic)
                    item.uses.forEach { Pill(it.label, MaterialTheme.colorScheme.secondary) }
                    card.example?.source?.let { Pill(it, MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            Spacer(Modifier.height(8.dp))
            when {
                card.stage == WordStage.look -> Look(vm, graph, item)
                card.stage.isSentence && card.example == null -> Unavailable()
                card.task.choice -> Choice(vm, graph, card, item)
                else -> Question(vm, graph, card, item)
            }
        }
        Controls(vm, card, item)
    }
}

@Composable
private fun Headword(text: String, modifier: Modifier = Modifier, size: Int = 44) {
    // Long words shrink to fit the line instead of pushing the speaker button off screen.
    val single = ' ' !in text
    Text(
        text, modifier,
        autoSize = TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = size.sp, stepSize = 1.sp),
        fontFamily = Serif, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 1.2.em,
        maxLines = if (single) 1 else 2, softWrap = !single,
    )
}

@Composable
private fun Look(vm: WordSessionViewModel, graph: AppGraph, item: StudyWord) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Headword(item.word, Modifier.weight(1f, fill = false))
            SpeakButton { graph.speaker.say(item.word) }
        }
        if (item.phonetic.isNotEmpty()) Text("/${item.phonetic}/", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        if (vm.revealed) {
            Text(item.meaning, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (item.phrase.isNotEmpty()) Text(item.phrase, fontFamily = Serif, fontStyle = FontStyle.Italic, fontSize = 20.sp, textAlign = TextAlign.Center)
            if (item.alternate.isNotEmpty()) Text("另一种拼法  ${item.alternate}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text("跟读一遍，试着想起词义。点卡片显示释义。", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun Unavailable() {
    Icon(Icons.Outlined.Cancel, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("这个词暂时没有新例句", style = MaterialTheme.typography.titleLarge)
    Text(
        "可以重新检查，或先继续。跳过不会扣分，有新句后会安排补练。",
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
    )
}

@Composable
private fun Choice(vm: WordSessionViewModel, graph: AppGraph, card: RoundCard, item: StudyWord) {
    val example = card.example
    when {
        example != null -> {
            Text(example.sentence, fontFamily = Serif, fontSize = 22.sp, textAlign = TextAlign.Center, lineHeight = 32.sp)
            if (vm.checked == null) Text("句中的 ${example.answer} 是什么意思？", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else Text(example.translation, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        card.task == WordExercise.paraphrase -> {
            Text(Words.guides[item.word]?.paraphrase ?: item.meaning, fontFamily = Serif, fontSize = 24.sp, textAlign = TextAlign.Center)
            if (vm.checked == null) Text("选择含义最接近的单词", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (card.task == WordExercise.meaning) Headword(item.word, Modifier.weight(1f, fill = false), 38)
            else if (vm.checked == null) Text("听发音，选择对应的词义", style = MaterialTheme.typography.titleLarge)
            SpeakButton { graph.speaker.say(item.word) }
        }
    }
    val checked = vm.checked
    if (checked != null) {
        Verdict(checked, "${item.word}  ·  ${item.meaning}")
        if (!checked) Words.bank.byWord[vm.typed]?.let {
            Text("你选了 ${it.word}  ·  ${it.meaning}", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (!checked || card.intensive == true) Coaching(vm, card, item)
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            card.options.orEmpty().forEachIndexed { index, key ->
                val option = Words.bank.byWord[key] ?: return@forEachIndexed
                OutlinedCard(
                    onClick = { vm.choose(key) }, enabled = !vm.busy,
                    shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1}", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 14.dp))
                        Text(if (card.task == WordExercise.paraphrase) key else option.meaning, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun Verdict(correct: Boolean, text: String) {
    val color = if (correct) Palette.correct else Palette.wrong
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(if (correct) Icons.Filled.CheckCircle else Icons.Outlined.Cancel, null, tint = color)
        Text(text, color = color, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Coaching(vm: WordSessionViewModel, card: RoundCard, item: StudyWord) {
    val skill = card.assessedSkill(if (vm.checked == true) VocabGrade.Good else VocabGrade.Again, vm.typed)
    val answer = (card.example ?: card.transformation)?.answer
    if (skill == WordSkill.form && answer != null && !item.accepts(answer)) {
        Text("词形变化   ${item.word}  →  $answer", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
    } else {
        val note = WordFocus.tip(item, skill)
        if (note.isNotEmpty()) Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
    }
}

/** Spelling must not be helped by the keyboard: a password-type field turns off suggestions in most IMEs. */
private val spellingKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Password,
    imeAction = ImeAction.Done,
)

@Composable
private fun Question(vm: WordSessionViewModel, graph: AppGraph, card: RoundCard, item: StudyWord) {
    val form = card.transformation
    val example = card.example
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when {
        form != null -> {
            Headword(item.word, size = 36)
            Text("写出这个词的${form.transformationLabel ?: "另一种形式"}", style = MaterialTheme.typography.titleMedium)
            if (card.hint && vm.checked == null) Text("首字母 ${form.answer.take(1)} · ${form.answer.length} 个字母", color = muted)
        }
        example != null -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (vm.checked == null) example.blank(showInitial = card.task == WordExercise.initial) else example.sentence,
                    fontFamily = Serif, fontSize = 22.sp, lineHeight = 32.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (vm.checked != null) {
                    Spacer(Modifier.size(8.dp))
                    SpeakButton { graph.speaker.say(example.sentence) }
                }
            }
            if (vm.checked != null) {
                Text(example.translation, color = muted, textAlign = TextAlign.Center)
            } else if (card.task == WordExercise.form) {
                val label = Words.families[item.word]?.firstOrNull { it.answer == example.answer }?.transformationLabel
                val clue = label ?: "${example.answer.length} 个字母"
                Text("用 ${item.word} 的正确形式填空" + if (card.hint) "  ·  $clue" else "", color = muted, textAlign = TextAlign.Center)
            } else {
                val guide = if (card.task == WordExercise.initial) "根据首字母和语境，填入完整单词。注意词形。" else "根据语境，填入学过的单词。注意词形。"
                Text(if (card.hint) item.meaning else guide, color = muted, textAlign = TextAlign.Center)
            }
        }
        else -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SpeakButton { graph.speaker.say(item.word) }
                Text(item.meaning, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false))
            }
            if (vm.checked == null && card.intensive == true && card.hint) {
                Text(WordFocus.spellingHint(item), fontFamily = FontFamily.Monospace, fontSize = 20.sp, color = muted)
            } else if (vm.checked == null) {
                Text(if (card.hint) "首字母 ${item.word.take(1)} · ${item.word.length} 个字母" else "听发音，拼出完整单词。点喇叭可以重听。", color = muted)
            }
        }
    }
    val checked = vm.checked
    if (checked != null) {
        Result(vm, card, item, checked)
    } else {
        val focus = remember(card) { FocusRequester() }
        AnswerField(
            value = vm.typed, onValueChange = { vm.typed = it },
            placeholder = if (example == null) "输入英文单词" else "填入完整单词",
            onDone = vm::check, modifier = Modifier.focusRequester(focus),
        )
        LaunchedEffect(card) { focus.requestFocus() }
    }
}

@Composable
private fun AnswerField(value: String, onValueChange: (String) -> Unit, placeholder: String, onDone: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, singleLine = true,
        placeholder = { Text(placeholder, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
        textStyle = TextStyle(fontFamily = Serif, fontSize = 24.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
        keyboardOptions = spellingKeyboard,
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun Result(vm: WordSessionViewModel, card: RoundCard, item: StudyWord, correct: Boolean) {
    val expected = (card.example ?: card.transformation)?.answer ?: item.word
    if (correct) {
        Verdict(true, "$expected · ${if (card.hint) "提示后答对" else "正确"}")
        if (card.intensive == true) Coaching(vm, card, item)
        else if (card.example == null && item.phrase.isNotEmpty()) {
            Text(item.phrase, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        SpellingDiff(vm.typed, expected)
        Coaching(vm, card, item)
        if (card.task == WordExercise.dictation) {
            val focus = remember(card) { FocusRequester() }
            AnswerField(
                value = vm.correction,
                onValueChange = { vm.correction = it },
                placeholder = "对照正确拼法再打一遍", onDone = { if (item.accepts(vm.correction)) vm.next() },
                modifier = Modifier.focusRequester(focus),
            )
            LaunchedEffect(card) { focus.requestFocus() }
        }
    }
}

@Composable
private fun Controls(vm: WordSessionViewModel, card: RoundCard, item: StudyWord) {
    Surface(tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val checked = vm.checked
            val enabled = !vm.busy
            when {
                card.stage == WordStage.look -> if (vm.revealed) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GradeButton("不认识", Palette.wrong, enabled) { vm.submit(VocabGrade.Again) }
                        GradeButton("模糊", Palette.hard, enabled) { vm.submit(VocabGrade.Hard) }
                        GradeButton("秒懂", Palette.correct, enabled) { vm.submit(VocabGrade.Good) }
                    }
                } else {
                    WideButton("显示释义", enabled) { vm.revealed = true }
                }
                card.stage.isSentence && card.example == null -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = vm::next, enabled = enabled, modifier = Modifier.weight(1f).height(52.dp)) { Text("检查新例句") }
                    Button(onClick = { vm.submit(null) }, enabled = enabled, modifier = Modifier.weight(1f).height(52.dp)) { Text("留待补练") }
                }
                checked != null -> {
                    if (!checked && card.task == WordExercise.dictation && !item.accepts(vm.correction)) {
                        OutlinedButton(onClick = vm::next, enabled = enabled, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("跳过抄写，稍后重测") }
                    } else {
                        WideButton(if (vm.round?.finished == null) "下一题" else "查看本轮结果", enabled, vm::next)
                    }
                }
                card.task.choice -> OutlinedButton(onClick = vm::giveUp, enabled = enabled, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("想不起来") }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = vm::giveUp, enabled = enabled) { Text("想不起来") }
                    TextButton(onClick = vm::hint, enabled = enabled && !card.hint) {
                        Text(if (card.intensive == true && card.task == WordExercise.dictation) "拆词提示" else "提示")
                    }
                    Button(
                        onClick = vm::check, enabled = enabled && vm.typed.isNotBlank(),
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) {
                        Text(if (card.task == WordExercise.form) "检查词形" else if (card.stage.isSentence) "检查填空" else "检查拼写")
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.GradeButton(label: String, color: Color, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = Modifier.weight(1f).height(56.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color.copy(alpha = 0.16f), contentColor = color),
    ) { Text(label, style = MaterialTheme.typography.titleMedium) }
}

@Composable
private fun WideButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().height(54.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Summary(done: WordRound, onAgain: () -> Unit, onDone: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Icon(Icons.Filled.Verified, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        Text("本轮完成 · ${WordRound.clock(done.elapsed)}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("新学 ${done.newWords.size} 词")
            Pill("复习 ${done.oldWords.size} 词", MaterialTheme.colorScheme.secondary)
            if (done.spelling.total > 0) Pill("拼写 ${done.spelling.rate}", Palette.correct)
            if (done.context.total > 0) Pill("语境 ${done.context.rate}", Palette.correct)
            done.otherResults?.toSortedMap()?.forEach { (key, score) -> Pill("$key ${score.rate}", MaterialTheme.colorScheme.secondary) }
        }
        if (done.errors.isNotEmpty()) {
            Text("需要巩固", style = MaterialTheme.typography.titleMedium)
            Text(
                done.errors.keys.sorted().take(6).joinToString("    ") { "$it · ${done.errors[it]}" },
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
        }
        if (done.deferred.isNotEmpty()) Text("有 ${done.deferred.size} 个词待补练例句", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            if (done.queue.isEmpty()) "已保存本轮记录，错词将优先复习。" else "剩余 ${done.queue.size} 题会在下一轮继续。",
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        WideButton("再学一轮 · 6 分钟", true, onAgain)
        OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("先到这里") }
    }
}

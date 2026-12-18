package local.ieltsstudio.app.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.ieltsstudio.app.AppGraph
import local.ieltsstudio.core.words.RoundCard
import local.ieltsstudio.core.words.VocabGrade
import local.ieltsstudio.core.words.WordExercise
import local.ieltsstudio.core.words.WordMemory
import local.ieltsstudio.core.words.WordRound
import local.ieltsstudio.core.words.WordStage
import local.ieltsstudio.core.words.Words
import local.ieltsstudio.core.words.task

/**
 * One six-minute round. Follows WordSession.swift: the store advances on submit, and the
 * answered card stays visible until the learner continues. Every answer is saved at once,
 * so leaving or losing the app never loses more than the visible card's timer.
 */
class WordSessionViewModel(private val graph: AppGraph) : ViewModel() {
    // One writer at a time, in order.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val io = Dispatchers.IO.limitedParallelism(1)

    var round by mutableStateOf<WordRound?>(null)
        private set
    var card by mutableStateOf<RoundCard?>(null)
        private set
    var checked by mutableStateOf<Boolean?>(null)
        private set
    var revealed by mutableStateOf(false)
    var typed by mutableStateOf("")
    var correction by mutableStateOf("")
    var issue by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    private var focusOnly = false
    private var memory: Map<String, WordMemory> = emptyMap()
    private var seconds = 0.0
    private var started: Long? = null

    /** Active time on the visible card, paused while the app is in the background. */
    val cardSeconds: Double get() = seconds + (started?.let { (SystemClock.elapsedRealtime() - it) / 1000.0 } ?: 0.0)

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                issue = e.message ?: "学习已暂停"
            } finally {
                busy = false
            }
        }
    }

    /** Clear the previous session. The next screen calls [begin]. */
    fun reset() {
        round = null
        card = null
        checked = null
        issue = null
        typed = ""
        correction = ""
        revealed = false
        seconds = 0.0
        started = null
    }

    fun begin(focus: Boolean) {
        reset()
        focusOnly = focus
        start()
    }

    /** Only the first round of a weak-word session is focus-only; "再学一轮" is a normal round. */
    fun start() = work {
        val focus = focusOnly && round == null
        val exam = graph.settings.examDate
        val opened = withContext(io) {
            val store = graph.store
            val info = store.roundDashboard(exam = exam, focusOnly = focus)
            if (!info.available) null else store.openRound(info) to info.day.memory
        }
        if (opened == null) {
            issue = "暂时没有新词或到期词，稍后再来。"
            return@work
        }
        round = opened.first
        memory = opened.second
        prepareNow()
    }

    fun next() = work { prepareNow() }

    private suspend fun prepareNow() {
        val state = round ?: return
        graph.speaker.stop()
        val ready = withContext(io) { graph.store.prepareCard(state) }
        round = ready
        card = ready.current
        checked = null
        revealed = false
        typed = ""
        correction = ""
        seconds = ready.current?.spent ?: 0.0
        started = if (card == null) null else SystemClock.elapsedRealtime()
        card?.let { if (!it.stage.isSentence && graph.settings.autoSpeak && it.task != WordExercise.paraphrase) graph.speaker.say(it.word) }
    }

    fun check() {
        val current = card ?: return
        val item = Words.bank.byWord[current.word] ?: return
        if (typed.isBlank()) return
        submit(if (current.accepts(typed, item)) (if (current.hint) VocabGrade.Hard else VocabGrade.Good) else VocabGrade.Again)
    }

    fun choose(word: String) {
        typed = word
        check()
    }

    fun giveUp() {
        typed = ""
        submit(VocabGrade.Again)
    }

    fun hint() {
        card = card?.copy(hint = true)
    }

    fun submit(grade: VocabGrade?) {
        val state = round ?: return
        val current = card ?: return
        if (checked != null || state.current?.word != current.word) return
        work {
            pauseClock()
            val input = typed
            val time = seconds
            round = withContext(io) { graph.store.recordRound(state, grade, time, memory, input = input) }
            seconds = 0.0
            if (current.stage == WordStage.look || grade == null) {
                prepareNow()
                return@work
            }
            checked = grade != VocabGrade.Again
            val example = current.example
            if (example != null && graph.settings.autoSpeak) graph.speaker.say(example.sentence)
        }
    }

    fun pauseClock() {
        started?.let { seconds += (SystemClock.elapsedRealtime() - it) / 1000.0 }
        started = null
    }

    fun resumeClock() {
        if (started == null && card != null && checked == null) started = SystemClock.elapsedRealtime()
    }

    /** Keep the visible card's time and hint if the app goes to the background or the learner leaves. */
    fun checkpoint() {
        pauseClock()
        val state = round ?: return
        val current = card ?: return
        if (checked != null || issue != null || busy) return
        val time = seconds
        viewModelScope.launch {
            runCatching { withContext(io) { graph.store.checkpoint(state, time, current.hint) } }
                .onSuccess { if (round === state) round = it }
        }
    }

    fun leave() {
        checkpoint()
        graph.speaker.stop()
    }
}

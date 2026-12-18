package local.ieltsstudio.core.words

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import local.ieltsstudio.core.Epoch
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** Ported from WordRound.swift. Constant names equal the Swift raw values stored in study.db. */
@Suppress("EnumEntryName")
@Serializable
enum class WordStage(val title: String) {
    review("到期复习 · 听写"),
    dueContext("到期复习 · 语境"),
    look("第一遍 · 看词回忆"),
    spell("第二遍 · 听音拼写"),
    cloze("第三遍 · 语境填空"),
    probe("跨轮抽查 · 听写"),
    contextReview("跨轮复习 · 语境"),
    retry("错词重测 · 拼写"),
    retryContext("错词重测 · 换句填空"),
    supplement("补练 · 语境填空");

    val isSentence: Boolean get() = this in setOf(cloze, contextReview, dueContext, retryContext, supplement)
    val retrying: Boolean get() = this == retry || this == retryContext
    val isNew: Boolean get() = this == look || this == spell || this == cloze

    companion object {
        fun of(raw: String?): WordStage? = entries.firstOrNull { it.name == raw }
    }
}

@Serializable
data class RoundCard(
    val word: String,
    val stage: WordStage,
    val example: WordExample? = null,
    // Optional overrides keep in-progress rounds from earlier versions decodable.
    val exercise: WordExercise? = null,
    val transformation: WordExample? = null,
    val options: List<String>? = null,
    val intensive: Boolean? = null,
    val hint: Boolean = false,
    val spent: Double = 0.0,
) {
    fun accepts(input: String, item: StudyWord): Boolean {
        if (task.choice) return input == word
        (example ?: transformation)?.let { return it.accepts(input, item) }
        return !stage.isSentence && item.accepts(input)
    }
}

@Serializable
data class RoundScore(var correct: Int = 0, var total: Int = 0) {
    val rate: String get() = if (total == 0) "—" else "${Math.round(100.0 * correct / total)}%"

    fun record(grade: Int) {
        total += 1
        if (grade >= VocabGrade.Good.raw) correct += 1
    }
}

/** Swift's default JSONEncoder writes Date as seconds since 2001-01-01. Keep that, so study.db opens on both platforms. */
object AppleDateSerializer : KSerializer<Double> {
    private const val REFERENCE = 978_307_200.0
    override val descriptor = PrimitiveSerialDescriptor("AppleDate", PrimitiveKind.DOUBLE)
    override fun serialize(encoder: Encoder, value: Double) = encoder.encodeDouble(value - REFERENCE)
    override fun deserialize(decoder: Decoder): Double = decoder.decodeDouble() + REFERENCE
}

val studyJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
class WordRound(
    var id: String = UUID.randomUUID().toString().uppercase(),
    var version: Int = 0,
    var queue: MutableList<RoundCard>,
    @Serializable(with = AppleDateSerializer::class) var finished: Epoch? = null,
    var elapsed: Double = 0.0,
    var answered: Int = 0,
    var newWords: MutableSet<String> = linkedSetOf(),
    var oldWords: MutableSet<String> = linkedSetOf(),
    var spelling: RoundScore = RoundScore(),
    var context: RoundScore = RoundScore(),
    var otherResults: MutableMap<String, RoundScore>? = null,
    var errors: MutableMap<String, String> = linkedMapOf(),
    var deferred: MutableSet<String> = linkedSetOf(),
    // Only unfinished new words need their previous pass results in a subsequent round.
    var partial: MutableMap<String, Partial> = linkedMapOf(),
) {
    @Serializable
    data class Partial(var seconds: Double = 0.0, var recall: Int = 0, var spelling: Int = 0)

    /** One due check or one complete three-pass cycle can advance the scheduler once. */
    data class Schedule(val grade: VocabGrade, val mode: String, val seconds: Double)

    val current: RoundCard? get() = if (finished == null) queue.firstOrNull() else null
    val progress: Double get() = answered.toDouble() / max(1, answered + queue.size)
    val summary: String
        get() {
            val fresh = queue.filter { it.stage.isNew }.map { it.word }.toSet().size
            val review = queue.map { it.word }.toSet().size - fresh
            return "复习 $review 词 · 新词 $fresh 个"
        }

    /** Swift structs copy on assignment; the store relies on that, so every mutation starts from a copy. */
    fun copy(): WordRound = WordRound(
        id, version, queue.toMutableList(), finished, elapsed, answered,
        newWords.toMutableSet(), oldWords.toMutableSet(), spelling.copy(), context.copy(),
        otherResults?.mapValuesTo(linkedMapOf()) { it.value.copy() }, errors.toMutableMap(),
        deferred.toMutableSet(), partial.mapValuesTo(linkedMapOf()) { it.value.copy() },
    )

    fun encode(): String = studyJson.encodeToString(serializer(), this)

    /** A corrective retype and a tail retry never count as another FSRS success. */
    fun answer(grade: VocabGrade?, seconds: Double, at: Epoch, skill: WordSkill? = null): Schedule? {
        val card = queue.removeAt(0)
        val key = card.word
        val stage = card.stage
        val missed = grade == VocabGrade.Again
        answered += 1
        elapsed += seconds
        if (grade == null) deferred += key
        if (stage != WordStage.look && grade != null && !stage.retrying) {
            val target = skill ?: card.task.skill
            when (target) {
                WordSkill.spelling -> spelling.record(grade.raw)
                WordSkill.context -> context.record(grade.raw)
                else -> (otherResults ?: linkedMapOf<String, RoundScore>().also { otherResults = it })
                    .getOrPut(target.title) { RoundScore() }.record(grade.raw)
            }
            if (missed) {
                errors[key] = target.title
                queue += RoundCard(
                    key,
                    if (stage.isSentence || target == WordSkill.form) WordStage.retryContext else WordStage.retry,
                    exercise = if (target == WordSkill.form) WordExercise.form else card.exercise,
                    intensive = card.intensive,
                )
            }
        }
        var outcome: Schedule? = null
        when (stage) {
            WordStage.look -> partial[key] = Partial(seconds = seconds, recall = grade?.raw ?: 0)
            WordStage.spell -> {
                val steps = partial.getOrPut(key) { Partial() }
                steps.seconds += seconds
                steps.spelling = grade?.raw ?: 0
            }
            WordStage.cloze -> {
                val steps = partial.remove(key) ?: Partial()
                val failedSpelling = card.task != WordExercise.reading && steps.spelling == VocabGrade.Again.raw
                val confident = steps.recall >= 2 && (card.task == WordExercise.reading || steps.spelling >= 2) &&
                    grade == VocabGrade.Good
                val result = if (missed || failedSpelling) VocabGrade.Again else if (confident) VocabGrade.Good else VocabGrade.Hard
                val mode = when {
                    card.task == WordExercise.reading && grade == null -> "recall"
                    failedSpelling || grade == null -> "spell"
                    else -> "context"
                }
                outcome = Schedule(result, mode, steps.seconds + seconds)
                newWords += key
            }
            WordStage.review, WordStage.dueContext, WordStage.contextReview, WordStage.probe, WordStage.supplement -> {
                if (grade != null) {
                    oldWords += key
                    if (stage == WordStage.review || stage == WordStage.dueContext || missed) {
                        val mode = if (card.task == WordExercise.dictation) "spell" else card.task.skill.name
                        outcome = Schedule(grade, mode, seconds)
                    }
                }
            }
            WordStage.retry, WordStage.retryContext -> Unit
        }
        // Finish the visible card even if it runs over. Never open a new word in the final minute.
        if (queue.isEmpty() || elapsed >= DURATION || (elapsed >= DURATION - 60 && queue.firstOrNull()?.stage == WordStage.look)) {
            finished = at
            queue.removeAll { it.stage.retrying }
        }
        return outcome
    }

    companion object {
        const val DURATION = 360.0

        fun clock(seconds: Double): String {
            val n = max(0, seconds.toInt())
            return "%d:%02d".format(n / 60, n % 60)
        }

        fun decode(raw: String): WordRound = studyJson.decodeFromString(serializer(), raw)
    }
}

data class RoundDashboard(
    val day: WordDay,
    val mastery: Map<String, WordMastery>,
    val weak: List<WordMastery>,
    val focusCount: Int,
    val round: WordRound,
    val resuming: Boolean,
    val count: Int,
    val activeTime: Double,
    val appliedWords: Int,
    val fresh: Int,
    val reviewed: Int,
    val spelling: RoundScore,
    val context: RoundScore,
    val legacyComplete: Boolean,
    val pending: List<String>,
    val upcoming: List<String>,
    val refreshAt: Epoch?,
) {
    val complete: Boolean get() = count > 0 || legacyComplete
    val available: Boolean get() = round.queue.isNotEmpty()
    val button: String get() = if (resuming) "继续本轮" else if (complete) "再学一轮" else "开始一轮"
    val subtitle: String
        get() {
            if (!available) return "今天暂时没有到期词或新词"
            val card = round.current
            if (resuming && card != null) return "${card.title} · 还剩 ${round.queue.size} 题"
            return round.summary + " · 约 6 分钟"
        }
    val detail: String
        get() = when {
            resuming -> "从上次离开的地方继续，已答题目不会重做。"
            legacyComplete && count == 0 -> "今天的原计划已达标，可以继续加练。"
            day.due.isNotEmpty() -> "有 ${day.due.size} 个词到期，先复习再学新词。"
            else -> "看词回忆 → 听音拼写 → 语境填空"
        }
}

fun WordPace.roundCards(
    due: List<String>, checks: List<RoundCard>, unseen: List<String>, rounds: Int,
    daysToExam: Int?, spelling: RoundScore,
): List<RoundCard> {
    val reviewTime = seconds(reviewSeconds, 16.0)
    val learnTime = seconds(newSeconds, 70.0)
    val budget = WordRound.DURATION * 0.9
    val reviews = due.take(min(20, (budget / reviewTime).toInt())).map { RoundCard(it, WordStage.review) }
    val spare = budget - reviews.size * reviewTime - min(3, unseen.size) * learnTime
    val samples = checks.take(max(0, min(4, (spare / 25).toInt())))
    val left = budget - reviews.size * reviewTime - samples.size * 25
    var cap = max(2, 5 - rounds / 3)
    if (reviews.size < due.size) cap = 0
    if ((this.reviews >= 5 && (recall ?: 1.0) < 0.8) || (spelling.total >= 5 && spelling.correct * 5 < spelling.total * 4)) {
        cap = min(cap, 3)
    }
    if (daysToExam != null && daysToExam in 0..6) cap = min(cap, if (daysToExam < 3) 1 else 3)
    val n = min(cap, max(0, (left / learnTime).toInt()))
    val words = unseen.take(n)
    val queue = (reviews + samples).toMutableList()
    // Rotate rather than randomly placing the last card first in the next pass.
    val shift = if (words.size >= 3) 1 else 0
    for ((index, stage) in listOf(WordStage.look, WordStage.spell, WordStage.cloze).withIndex()) {
        for (i in words.indices) {
            val key = words[(i + index * shift) % words.size]
            val readingOnly = Words.bank.byWord[key]?.recognitionOnly == true
            if (readingOnly && stage == WordStage.spell) continue
            queue += RoundCard(key, stage, exercise = if (readingOnly && stage == WordStage.cloze) WordExercise.reading else null)
        }
    }
    return queue
}

/** Character-level diff for showing a misspelling, as in SpellingDifference.swift. */
object SpellingDifference {
    /** Offsets of characters to remove from [answer] and to insert from [expected]. */
    fun differences(answer: String, expected: String): Pair<Set<Int>, Set<Int>> {
        val a = answer
        val b = expected
        val lcs = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in a.length - 1 downTo 0) for (j in b.length - 1 downTo 0) {
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else max(lcs[i + 1][j], lcs[i][j + 1])
        }
        val extra = mutableSetOf<Int>()
        val missing = mutableSetOf<Int>()
        var i = 0
        var j = 0
        while (i < a.length || j < b.length) {
            when {
                i < a.length && j < b.length && a[i] == b[j] -> { i++; j++ }
                j < b.length && (i == a.length || lcs[i][j + 1] >= lcs[i + 1][j]) -> missing += j++
                else -> extra += i++
            }
        }
        return extra to missing
    }
}

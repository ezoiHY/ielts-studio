package local.ieltsstudio.core.words

import local.ieltsstudio.core.Epoch

/** Ported from WordMastery.swift. Constant names equal the Swift raw values stored in study.db. */
@Suppress("EnumEntryName")
enum class WordSkill(val title: String) {
    meaning("词义识别"), listening("听音识别"), spelling("独立拼写"), `context`("语境理解"), form("词形运用")
}

@Suppress("EnumEntryName")
enum class WordExercise(val label: String) {
    look("看词回忆"), meaning("看词选义"), listening("听音选义"), dictation("听音拼写"), initial("首字母填空"),
    independent("无首字母填空"), form("词形变换"), paraphrase("同义替换"), reading("读句选义");

    val skill: WordSkill
        get() = when (this) {
            look, meaning, paraphrase -> WordSkill.meaning
            listening -> WordSkill.listening
            dictation -> WordSkill.spelling
            initial, independent, reading -> WordSkill.context
            form -> WordSkill.form
        }
    val choice: Boolean get() = this in setOf(meaning, listening, reading, paraphrase)
    val sentence: Boolean get() = this in setOf(initial, independent, form, reading)

    companion object {
        fun original(stage: WordStage): WordExercise = when {
            stage == WordStage.look -> look
            stage.isSentence -> initial
            else -> dictation
        }

        fun of(raw: String?): WordExercise? = entries.firstOrNull { it.name == raw }
    }
}

class SkillRecord {
    val recent = mutableListOf<Int>()
    var misses = 0
        private set
    var consecutiveMisses = 0
        private set
    var successes = 0
        private set
    var persistent = false
        private set
    var last: Epoch = Double.NEGATIVE_INFINITY
        private set
    val correct: Int get() = recent.count { it >= 2 }
    val uncertain: Boolean get() = recent.isNotEmpty() && successes == 0

    fun record(grade: Int, skill: WordSkill, at: Epoch) {
        last = at
        recent += grade
        if (recent.size > 8) recent.removeAt(0)
        consecutiveMisses = if (grade == 0) consecutiveMisses + 1 else 0
        successes = if (grade >= 2) successes + 1 else 0
        if (grade == 0) misses += 1
        if ((skill == WordSkill.spelling && consecutiveMisses >= 3) || (skill == WordSkill.form && misses >= 2)) {
            persistent = true
        }
        if (successes >= 2) {
            misses = 0
            persistent = false
        }
    }
}

class WordMastery(val word: String) {
    val records = mutableMapOf<WordSkill, SkillRecord>()
    val passed = mutableSetOf<WordExercise>()
    var lastExercise: WordExercise? = null
        private set
    var last: Epoch = Double.NEGATIVE_INFINITY
        private set
    var initialRecall: Int? = null
        private set

    val misses: Int get() = records.values.sumOf { it.misses }
    val stubborn: Boolean get() = misses >= 4 || records.values.any { it.persistent }

    val focus: WordSkill?
        get() {
            val weak = WordSkill.entries.filter { skill ->
                val record = records[skill] ?: return@filter false
                record.uncertain || record.persistent || (stubborn && record.misses > 0)
            }
            fun priority(r: SkillRecord) = (if (r.persistent) 2 else 0) + (if (r.uncertain) 1 else 0)
            val top = weak.maxWithOrNull(
                compareBy<WordSkill>({ priority(records[it]!!) }, { records[it]!!.misses }, { records[it]!!.last })
            )
            if (top == null && (initialRecall ?: 2) < 2 && records[WordSkill.meaning] == null) return WordSkill.meaning
            return top
        }

    val reason: String
        get() {
            val skill = focus ?: return "按间隔复习"
            val record = records[skill] ?: return "初见时词义不熟"
            if (record.misses == 0) return "${skill.title}待巩固"
            if (stubborn && record.successes == 1) return "${skill.title}已答对 1 次，再独立答对 1 次"
            return "${skill.title}错过 ${record.misses} 次"
        }

    fun record(task: WordExercise, skill: WordSkill, grade: Int, at: Epoch) {
        last = at
        // First sight is a self-assessment, never a failed test or an independent success.
        if (task == WordExercise.look) {
            initialRecall = grade
            return
        }
        lastExercise = task
        records.getOrPut(skill) { SkillRecord() }.record(grade, skill, at)
        if (grade >= 2) passed += task
    }

    /** FSRS sets the date. Within that date, only one main task is selected. */
    fun next(item: StudyWord): WordExercise {
        focus?.let { skill ->
            return when (skill) {
                WordSkill.meaning -> if (lastExercise == WordExercise.paraphrase) WordExercise.paraphrase else WordExercise.meaning
                WordSkill.listening -> WordExercise.listening
                WordSkill.spelling -> WordExercise.dictation
                WordSkill.context -> when {
                    item.recognitionOnly -> WordExercise.reading
                    lastExercise == WordExercise.independent -> WordExercise.independent
                    else -> WordExercise.initial
                }
                WordSkill.form -> WordExercise.form
            }
        }
        if (item.recognitionOnly) return if (lastExercise == WordExercise.reading) WordExercise.meaning else WordExercise.reading
        if (WordExercise.listening !in passed) return WordExercise.listening
        if (WordExercise.dictation !in passed) return WordExercise.dictation
        if (WordExercise.initial !in passed) return WordExercise.initial
        if (WordExercise.independent !in passed) return WordExercise.independent
        if (WordExercise.form !in passed && Words.families[word] != null) return WordExercise.form
        if (WordExercise.paraphrase !in passed && Words.guides[word] != null) return WordExercise.paraphrase
        val cycle = mutableListOf(WordExercise.independent)
        if (WordUse.Listening in item.uses) cycle += listOf(WordExercise.dictation, WordExercise.listening)
        if (WordUse.Production in item.uses) cycle += WordExercise.form
        if (Words.guides[word] != null) cycle += WordExercise.paraphrase
        if (cycle.size == 1) cycle += WordExercise.meaning
        val index = lastExercise?.let { cycle.indexOf(it) } ?: -1
        if (index < 0) return cycle[0]
        return cycle[(index + 1) % cycle.size]
    }
}

val RoundCard.task: WordExercise get() = exercise ?: WordExercise.original(stage)

val RoundCard.title: String
    get() {
        if (exercise == null && intensive != true) return stage.title
        val kind = when {
            intensive == true -> "顽固词强化"
            stage.retrying -> "错词重测"
            stage.isNew -> "阅读识别"
            stage == WordStage.review || stage == WordStage.dueContext -> "到期复习"
            else -> "加练"
        }
        return "$kind · ${task.label}"
    }

/** Only a known member of the same family is evidence of a form error. */
fun RoundCard.assessedSkill(grade: VocabGrade, input: String): WordSkill {
    if (grade == VocabGrade.Again && (task == WordExercise.initial || task == WordExercise.independent)) {
        val item = Words.bank.byWord[word]
        val example = example
        if (item != null && example != null && WordExample.isFamilyMember(input, item) && !example.accepts(input, item)) {
            return WordSkill.form
        }
    }
    return task.skill
}

fun practiceCard(item: StudyWord, task: WordExercise, due: Boolean, intensive: Boolean): RoundCard {
    val stage = if (task.sentence) {
        if (due) WordStage.dueContext else WordStage.contextReview
    } else {
        if (due) WordStage.review else WordStage.probe
    }
    return RoundCard(
        item.word, stage,
        exercise = if (task != WordExercise.original(stage)) task else null,
        intensive = if (intensive) true else null,
    )
}

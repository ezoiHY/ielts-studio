package local.ieltsstudio.core.words

import local.ieltsstudio.core.Days
import local.ieltsstudio.core.Epoch
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Self-assessment during review. Ported from StudyStore+Vocab.swift; `ordinal` is the stored grade. */
enum class VocabGrade(val title: String) {
    Again("不认识"), Hard("模糊"), Good("认识"), Easy("太简单");

    val raw: Int get() = ordinal

    companion object {
        fun of(raw: Int): VocabGrade? = entries.getOrNull(raw)
    }
}

/** Stored in `word_reviews.mode`. */
enum class VocabReviewMode { recall, spell, context }

/**
 * FSRS-6 with the published default weights, 90% retention and local calendar days.
 * Ported from WordMemory.swift; values must stay identical to the Mac app.
 * https://github.com/open-spaced-repetition/awesome-fsrs/wiki/The-Algorithm#fsrs-6
 */
data class WordMemory(val reviewed: Epoch, val stability: Double, val difficulty: Double, val due: Epoch) {

    fun days(to: Epoch): Int = max(0, Days.between(reviewed, to))

    fun retrievability(after: Int): Double {
        val decay = -W[20]
        val factor = 0.9.pow(1 / decay) - 1
        return (1 + factor * max(0, after).toDouble() / max(0.001, stability)).pow(decay)
    }

    fun dueLabel(grade: VocabGrade): String {
        if (grade == VocabGrade.Again) return "10 分钟后"
        val count = days(due)
        return if (count == 1) "明天" else "$count 天后"
    }

    companion object {
        private val W = doubleArrayOf(
            0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001,
            1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014,
            1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
        )

        private fun initialDifficulty(value: Double) = W[4] - exp(W[5] * (value - 1)) + 1

        fun next(previous: WordMemory?, grade: VocabGrade, at: Epoch): WordMemory {
            val g = (grade.raw + 1).toDouble()
            var s = W[grade.raw]
            var d = initialDifficulty(g)
            if (previous != null) {
                val elapsed = previous.days(at)
                val p = previous.stability
                val q = previous.difficulty
                val shifted = q - W[6] * (g - 3) * (10 - q) / 9
                d = W[7] * initialDifficulty(4.0) + (1 - W[7]) * shifted
                val r = previous.retrievability(elapsed)
                s = if (elapsed == 0) {
                    val factor = exp(W[17] * (g - 3 + W[18])) * p.pow(-W[19])
                    p * (if (grade == VocabGrade.Again) factor else max(1.0, factor))
                } else if (grade == VocabGrade.Again) {
                    val forgotten = W[11] * q.pow(-W[12]) * ((p + 1).pow(W[13]) - 1) * exp(W[14] * (1 - r))
                    min(forgotten, p / exp(W[17] * W[18]))
                } else {
                    val modifier = when (grade) {
                        VocabGrade.Hard -> W[15]
                        VocabGrade.Easy -> W[16]
                        else -> 1.0
                    }
                    val growth = exp(W[8]) * (11 - q) * p.pow(-W[9]) * (exp(W[10] * (1 - r)) - 1)
                    p * (1 + modifier * growth)
                }
            }
            s = min(36_500.0, max(0.001, s))
            d = min(10.0, max(1.0, d))
            // At R = 0.9 the interval in days equals stability. Allow a short relearning step on failure.
            // Math.round matches Swift's rounded() (half away from zero) for positive values.
            val interval = max(1, Math.round(s).toInt())
            val due = if (grade == VocabGrade.Again) at + 600 else Days.adding(interval, Days.startOfDay(at))
            return WordMemory(at, s, d, due)
        }
    }
}

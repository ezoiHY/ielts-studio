package local.ieltsstudio.core.words

import kotlinx.serialization.Serializable
import local.ieltsstudio.core.Epoch
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Fixed after the first session starts, unless the learner changes the time budget. Ported from DailyWords.swift. */
@Serializable
data class WordPlan(
    val minutes: Int,
    val words: List<String>,
    val newCount: Int,
    val estimate: Int,
    val reason: String,
) {
    val reviewCount: Int get() = words.size - newCount
}

data class WordPace(
    var newSeconds: MutableList<Double> = mutableListOf(),
    var reviewSeconds: MutableList<Double> = mutableListOf(),
    var recalled: Int = 0,
    var reviews: Int = 0,
    var recentCompletion: Double? = null,
) {
    val recall: Double? get() = if (reviews == 0) null else recalled.toDouble() / reviews

    fun copyDeep() = copy(newSeconds = newSeconds.toMutableList(), reviewSeconds = reviewSeconds.toMutableList())

    /**
     * Combine recent median active time with conservative priors. Fast taps, pauses
     * and a single unusually long card shouldn't dominate tomorrow's workload.
     */
    fun seconds(values: List<Double>, prior: Double): Double {
        if (values.isEmpty()) return prior
        val median = values.sorted()[values.size / 2]
        val weight = min(0.75, values.size.toDouble() / 20)
        return prior * (1 - weight) + min(prior * 2, max(prior / 3, median)) * weight
    }

    fun plan(
        minutes: Int, due: List<String>, unseen: List<String>, daysToExam: Int?,
        completed: List<String> = emptyList(), completedNew: Int = 0,
    ): WordPlan {
        val budget = (min(60, max(1, minutes)) * 60).toDouble()
        val reviewTime = seconds(reviewSeconds, 15.0)
        val learnTime = seconds(newSeconds, 45.0)
        val reviewed = completed.size - completedNew
        val learnedTime = completedNew * learnTime
        val reviewSlots = max(0, ((budget - learnedTime) / reviewTime).toInt() - reviewed)
        val old = due.take(reviewSlots)
        val reviewCost = (reviewed + old.size) * reviewTime
        var factor = 1.0
        var reason = "先按预估用时安排，学习后会根据速度和记忆表现调整。"
        if (newSeconds.isNotEmpty() || reviews > 0) reason = "参考近 7 天的学习速度，先复习到期词，再学新词。"
        val rate = recall
        if (reviews >= 5 && rate != null && rate < 0.85) {
            factor = if (rate < 0.7) 0.4 else 0.7
            reason = "近 7 天隔日复习遗忘较多，今天少加新词。"
        }
        recentCompletion?.let {
            if (it < 0.7) {
                factor = min(factor, 0.6)
                reason = "最近几次计划未做完，今天减少新词。"
            }
        }
        if (daysToExam != null && daysToExam in 0..6) {
            factor = min(factor, if (daysToExam <= 2) 0.25 else 0.5)
            reason = "考前一周，优先巩固已学词汇。"
        }
        // Reserve part of the budget for difficult items and unexpected retries.
        val available = max(0.0, budget * 0.9 - reviewCost)
        val cap = if (newSeconds.size < 5) 15 else 35
        val allowance = min(cap.toDouble(), available / learnTime)
        val count = if (allowance > 0 && old.isEmpty()) max(1, (allowance * factor).toInt()) else (allowance * factor).toInt()
        val fresh = unseen.take(max(0, count - completedNew))
        if (old.isNotEmpty() && fresh.isEmpty() && completedNew == 0) {
            reason = if (old.size < due.size) "复习量较大，今天先巩固最容易忘的词。剩余到期词可继续复习。" else "今天优先巩固到期词。"
        }
        val newCount = completedNew + fresh.size
        val estimate = ceil((reviewCost + newCount * learnTime) / 60).toInt()
        return WordPlan(minutes, completed + old + fresh, newCount, estimate, reason)
    }
}

data class WordDay(
    val date: Epoch,
    val plan: WordPlan,
    val pace: WordPace,
    val memory: Map<String, WordMemory>,
    val studied: List<String>,
    val spelled: Set<String>,
    val due: List<String>,
    val nextReview: Epoch?,
    val extra: List<String>,
) {
    val remaining: List<String> get() = studied.toSet().let { seen -> plan.words.filter { it !in seen } }
    val done: Int get() = plan.words.size - remaining.size
    val complete: Boolean get() = plan.words.isNotEmpty() && done == plan.words.size
    val canSpell: List<String> get() = studied.filter { it !in spelled }
    val progress: String get() = "$done/${plan.words.size}"
    val summary: String get() = "复习 ${plan.reviewCount} · 新词 ${plan.newCount} · 约 ${plan.estimate} 分钟"
}

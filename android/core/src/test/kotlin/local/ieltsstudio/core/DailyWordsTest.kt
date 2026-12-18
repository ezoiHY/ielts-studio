package local.ieltsstudio.core

import local.ieltsstudio.core.store.StoreException
import local.ieltsstudio.core.words.RoundCard
import local.ieltsstudio.core.words.VocabGrade
import local.ieltsstudio.core.words.VocabReviewMode
import local.ieltsstudio.core.words.WordBank
import local.ieltsstudio.core.words.WordMemory
import local.ieltsstudio.core.words.WordPace
import local.ieltsstudio.core.words.WordStage
import local.ieltsstudio.core.words.Words
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ported from DailyWordsTests.swift. The expected values are the Mac app's. */
class DailyWordsTest : StoreTestBase() {

    @Test
    fun localDeckAndSpelling() {
        val deck = Words.bank
        assertTrue(deck.entries.size > 4500)
        assertEquals(deck.entries.size, deck.byWord.size)
        assertTrue(deck.entries.all { it.meaning.isNotEmpty() && it.topic.isNotEmpty() && it.accepts(it.word.uppercase()) })
        assertTrue(deck.entries.take(120).all { it.phrase.contains(it.word) })
        assertTrue(deck.entries.all { it.phonetic.isNotEmpty() && !it.meaning.lowercase().contains(it.word) })
        assertEquals("analyse", deck.search("ANALYZE").first().word)
        assertEquals("accommodation", deck.search("student accommodation").first().word)
        assertTrue(deck.search("住处").any { it.word == "accommodation" })
        val item = deck.byWord.getValue("analyse")
        assertTrue(item.accepts(" ANALYZE\n"))
        assertFalse(item.accepts("analyses"))
        assertFalse(item.accepts(""))
        assertFalse(item.accepts("an alyse"))
        val broken = WordBank("missing\tfields\nword\t释义\t测试\t\t\t-\nword\t释义\t测试\t\t\t-")
        assertEquals(1, broken.entries.size)
        assertThrows(StoreException::class.java) { store().wordDay(15, bank = WordBank("")) }
    }

    @Test
    fun fsrsInitialIntervalsAndRecall() {
        val now = noon()
        val initial = VocabGrade.entries.map { WordMemory.next(null, it, now) }
        assertEquals(listOf(0.212, 1.2931, 2.3065, 8.2956), initial.map { it.stability })
        assertEquals(600.0, initial[0].due - now, 0.0)
        assertEquals(listOf(0, 1, 2, 8), initial.map { it.days(it.due) })
        assertEquals(2.118103970459015, initial[2].difficulty, 0.00001)
        val old = WordMemory(now, 10.0, 4.0, noon(10))
        assertEquals(0.9, old.retrievability(10), 1e-10)
        val forgotten = WordMemory.next(old, VocabGrade.Again, noon(10))
        assertTrue(forgotten.stability < old.stability)
        assertTrue(forgotten.difficulty > old.difficulty)
        val same = WordMemory.next(forgotten, VocabGrade.Good, forgotten.due)
        assertTrue(same.stability >= forgotten.stability)
        val later = WordMemory.next(old, VocabGrade.Good, noon(10))
        assertTrue(later.stability > old.stability)
        assertTrue(later.difficulty < old.difficulty)
        assertEquals(Math.round(later.stability).toInt(), later.days(later.due))
    }

    @Test
    fun shortReviewAcrossMidnight() {
        val store = store()
        val midnight = Days.startOfDay(noon(1))
        val now = midnight - 180
        val tomorrow = WordMemory.next(null, VocabGrade.Hard, now)
        assertEquals("明天", tomorrow.dueLabel(VocabGrade.Hard))
        val step = store.gradeWord("survey", null, VocabGrade.Again, VocabReviewMode.spell, 20.0, now)
        assertEquals("10 分钟后", step.dueLabel(VocabGrade.Again))
        val early = store.wordDay(5, on = midnight, start = true)
        assertTrue(early.due.isEmpty())
        assertEquals(step.due, early.nextReview)
        val later = store.wordDay(5, on = step.due)
        assertEquals(listOf("survey"), later.due)
        assertNull(later.nextReview)
        assertEquals(early.plan, later.plan)
        assertEquals(RoundCard("survey", WordStage.review), store.roundDashboard(on = step.due).round.queue.first())
    }

    @Test
    fun rebudgetKeepsCompletedWordsAndAccountsForReviewTime() {
        val done = (1..20).map { it.toString() }
        val unseen = (21..50).map { it.toString() }
        val pace = WordPace()
        val small = pace.plan(5, emptyList(), unseen, null, done)
        assertEquals(done, small.words)
        assertEquals(5, small.estimate)
        val extended = pace.plan(15, emptyList(), unseen, null, done)
        assertEquals(20, extended.reviewCount)
        assertEquals(11, extended.newCount)
        assertEquals(14, extended.estimate)
        val reduced = pace.plan(5, listOf("review"), unseen, null, done, completedNew = 18)
        assertEquals(done, reduced.words)
        assertEquals(18, reduced.newCount)
    }

    @Test
    fun adaptiveVolumeAndBacklog() {
        val words = (0 until 150).map { it.toString() }
        fun n(pace: WordPace, days: Int? = null) = pace.plan(15, emptyList(), words, days).newCount
        val pace = WordPace()
        assertEquals(15, n(pace))
        val busy = pace.plan(5, words, listOf("new"), null)
        assertEquals(0, busy.newCount)
        assertEquals(words.take(20), busy.words)
        pace.newSeconds = MutableList(25) { 12.0 }
        val fast = n(pace)
        assertTrue(fast > 15)
        assertTrue(n(pace, 2) < fast)
        pace.reviews = 10
        pace.recalled = 5
        assertTrue(n(pace) < fast)
        pace.recalled = 10
        pace.recentCompletion = 0.3
        assertTrue(n(pace) < fast)
    }

    @Test
    fun resumeAcrossOpeningsAndSeparateProgress() {
        val file = tempDb().absolutePath
        val now = noon()
        val first = store(file)
        val initial = first.wordDay(15, on = now, start = true)
        val key = initial.remaining.first()
        val after = first.gradeWord(key, null, VocabGrade.Again, VocabReviewMode.recall, 31.0, now)
        assertThrows(StoreException::class.java) {
            first.gradeWord(key, null, VocabGrade.Easy, VocabReviewMode.recall, 0.0, now)
        }
        first.close()
        val restored = store(file)
        val info = restored.wordDay(15, on = now + 601)
        assertEquals(initial.plan, info.plan)
        assertEquals(1, info.done)
        assertEquals(initial.remaining.drop(1), info.remaining)
        assertEquals(listOf(key), info.canSpell)
        assertEquals(listOf(key), info.due)
        val next = restored.gradeWord(key, after, VocabGrade.Good, VocabReviewMode.spell, 8.0, after.due)
        val again = restored.wordDay(15, on = now + 610)
        assertEquals(1, again.done)
        assertEquals(next, again.memory[key])
        assertTrue(again.canSpell.isEmpty())
        assertTrue(again.due.isEmpty())
        assertEquals(1, restored.learningStreak(now))
        val reduced = restored.wordDay(5, on = now + 615, start = true)
        assertEquals(1, reduced.done)
        assertTrue(reduced.plan.words.size < initial.plan.words.size)
        val tomorrow = restored.wordDay(15, on = noon(1))
        assertEquals(0, tomorrow.done)
        assertEquals(key, tomorrow.plan.words.first())
        assertEquals(1, tomorrow.plan.reviewCount)
    }

    @Test
    fun firstCrossDayAnswerOnlyAndPlanCompletion() {
        val db = store()
        val now = noon()
        val s = db.gradeWord("evidence", null, VocabGrade.Hard, VocabReviewMode.recall, 15.0, noon(-2))
        val missed = db.gradeWord("evidence", s, VocabGrade.Again, VocabReviewMode.recall, 10.0, noon(-1))
        db.gradeWord("evidence", missed, VocabGrade.Good, VocabReviewMode.spell, 6.0, missed.due)
        val plan = db.wordDay(5, on = now, start = true)
        assertEquals(1, plan.pace.reviews)
        assertEquals(0, plan.pace.recalled)
        assertEquals(listOf(15.0), plan.pace.newSeconds)
        for (word in plan.remaining) {
            db.gradeWord(word, plan.memory[word], VocabGrade.Good, VocabReviewMode.recall, 5.0, now)
        }
        val end = db.wordDay(5, on = now)
        assertTrue(end.complete)
        assertTrue(end.remaining.isEmpty())
        assertEquals(plan.plan.words.size, end.done)
        assertEquals(3, db.learningStreak(now))
    }
}

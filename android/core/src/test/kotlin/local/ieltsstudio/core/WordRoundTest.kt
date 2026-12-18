package local.ieltsstudio.core

import local.ieltsstudio.core.store.StoreException
import local.ieltsstudio.core.words.RoundCard
import local.ieltsstudio.core.words.SpellingDifference
import local.ieltsstudio.core.words.VocabGrade
import local.ieltsstudio.core.words.VocabReviewMode
import local.ieltsstudio.core.words.WordExample
import local.ieltsstudio.core.words.WordRound
import local.ieltsstudio.core.words.WordStage
import local.ieltsstudio.core.words.Words
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Ported from WordRoundTests.swift. */
class WordRoundTest : StoreTestBase() {
    private val start = Days.at(9)

    @Test
    fun roundOrderPaceAndBacklog() {
        val db = store()
        val info = db.roundDashboard(on = start)
        assertFalse(info.complete)
        val cards = info.round.queue
        assertEquals(12, cards.size)
        assertEquals(List(4) { WordStage.look }, cards.take(4).map { it.stage })
        assertEquals(List(4) { WordStage.spell }, cards.subList(4, 8).map { it.stage })
        assertEquals(List(4) { WordStage.cloze }, cards.takeLast(4).map { it.stage })
        val targets = cards.take(4).map { it.word }.toSet()
        assertEquals(targets, cards.takeLast(4).map { it.word }.toSet())
        assertEquals(targets, cards.subList(4, 8).map { it.word }.toSet())
        assertFalse(cards.zipWithNext().any { it.first.word == it.second.word })
        val before = start - 1200
        for (item in Words.bank.entries.take(40)) {
            db.gradeWord(item.word, null, VocabGrade.Again, VocabReviewMode.spell, 8.0, before)
        }
        val busy = db.roundDashboard(on = start)
        assertTrue(busy.round.queue.isNotEmpty())
        assertTrue(busy.round.queue.all { it.stage == WordStage.review })
        assertTrue(busy.round.queue.size <= 20)
    }

    @Test
    fun oneGradePerWordAcrossThreePassesAndMoreRounds() {
        val db = store()
        val info = db.roundDashboard(on = start)
        var r = db.openRound(info)
        val first = r
        val keys = r.queue.map { it.word }.toSet()
        var i = 0
        while (r.current != null) {
            r = db.prepareCard(r)
            i += 1
            if (i <= 8) assertTrue(db.wordDay(6, on = start).memory.isEmpty())
            r = db.recordRound(r, VocabGrade.Good, 5.0, emptyMap(), at = start + i * 5)
            if (i == 1) {
                assertThrows(StoreException::class.java) { db.recordRound(first, VocabGrade.Good, 10.0, emptyMap()) }
            }
            if (i > 15) fail("unexpected retries")
        }
        assertEquals(keys, r.newWords)
        assertEquals(60.0, r.elapsed, 0.0)
        assertEquals(4, r.spelling.correct)
        assertEquals(4, r.context.correct)
        val next = db.roundDashboard(on = start + 180)
        assertTrue(next.complete)
        assertEquals(1, next.count)
        assertEquals(4, next.fresh)
        assertEquals(60.0, next.activeTime, 0.0)
        assertEquals(4, next.day.memory.size)
        assertTrue(keys.intersect(next.round.queue.map { it.word }.toSet()).isEmpty())
        assertEquals(4, db.db.scalarInt("SELECT COUNT(*) FROM word_reviews"))
        assertEquals(4, db.db.scalarInt("SELECT COUNT(*) FROM word_sentences WHERE used IS NOT NULL"))
        val check = db.roundDashboard(on = start + 3900)
        assertEquals(keys, check.round.queue.filter { it.stage == WordStage.probe }.map { it.word }.toSet())
        val later = db.roundDashboard(on = start + 14500)
        assertEquals(keys, later.round.queue.filter { it.stage == WordStage.contextReview }.map { it.word }.toSet())
        var second = db.openRound(next)
        while (second.current != null) {
            second = db.prepareCard(second)
            second = db.recordRound(second, VocabGrade.Good, 6.0, next.day.memory, at = start + 200)
        }
        val two = db.roundDashboard(on = start + 300)
        assertEquals(2, two.count)
        assertEquals(0, db.roundDashboard(on = start + 86400).count)
    }

    @Test
    fun restorePinnedSentenceAndCutoff() {
        val path = tempDb().absolutePath
        val db = store(path)
        var round = db.openRound(db.roundDashboard(on = start))
        val first = round
        round = db.recordRound(round, VocabGrade.Good, 310.0, emptyMap(), at = start)
        assertNotNull(round.finished)
        assertEquals(first.queue.drop(1), round.queue)
        val next = db.roundDashboard(on = start)
        assertFalse(next.resuming)
        var continued = db.openRound(next)
        assertNotEquals(first.id, continued.id)
        while (continued.current?.stage != WordStage.cloze) {
            continued = db.recordRound(continued, VocabGrade.Good, 5.0, emptyMap(), at = start)
        }
        val pinned = db.prepareCard(continued)
        assertNotNull(pinned.current?.example)
        db.checkpoint(pinned, 7.0, true)
        db.close()
        val reopened = store(path)
        val info = reopened.roundDashboard(on = start + 86400)
        assertTrue(info.resuming)
        var same = reopened.openRound(info)
        assertEquals(7.0, same.current!!.spent, 0.0)
        assertEquals(true, same.current?.hint)
        assertEquals(pinned.current?.example, same.current?.example)
        assertEquals(pinned.id, same.id)
        same = reopened.recordRound(same, VocabGrade.Hard, 331.0, emptyMap(), at = start + 86400)
        assertEquals(366.0, same.elapsed, 0.0)
        assertNotNull(same.finished)
        assertEquals(3, same.queue.size)
        assertEquals(0, same.context.correct)
        assertEquals(1, same.context.total)
    }

    @Test
    fun singleMissSchedulesDelayedRetryAndDoesNotInflateSpelling() {
        val db = store()
        val info = db.roundDashboard(on = start)
        var r = db.openRound(info)
        val key = r.queue.first().word
        var seenRetry = false
        while (true) {
            val card = r.current ?: break
            r = db.prepareCard(r)
            if (card.stage == WordStage.retry) {
                seenRetry = true
                assertEquals(key, card.word)
            }
            val grade = if (card.stage == WordStage.spell && card.word == key) VocabGrade.Again else VocabGrade.Good
            r = db.recordRound(r, grade, 3.0, emptyMap(), at = start)
        }
        assertTrue(seenRetry)
        assertEquals(3, r.spelling.correct)
        assertEquals(4, r.spelling.total)
        val later = db.roundDashboard(on = start + 605)
        assertEquals(RoundCard(key, WordStage.review), later.round.current)
        assertEquals(3, later.spelling.correct)
        assertEquals(start + 600, later.day.memory[key]!!.due, 0.0)
        val (extra, missing) = SpellingDifference.differences("accomodation", "accommodation")
        assertTrue(extra.isEmpty())
        assertEquals(1, missing.size)
    }

    @Test
    fun exampleQualityAndBlank() {
        val all = Words.bundled.values.flatten()
        assertTrue(all.size >= 120)
        for (word in Words.bank.entries.take(120)) assertNotNull(word.word, Words.bundled[word.word])
        for (example in all) {
            val item = Words.bank.byWord.getValue(example.word)
            assertTrue(example.sentence, example.valid(item))
            assertTrue(example.blank.contains("_______"))
        }
        val e = WordExample("survey", "The survey was sent to every student.", "survey", "调查问卷发给了每个学生。")
        assertEquals("The s_______ was sent to every student.", e.blank)
        assertEquals("The _______ was sent to every student.", e.blank(showInitial = false))
    }

    /** The round state JSON must stay readable by the Mac app: same keys, dates since 2001. */
    @Test
    fun roundJsonMatchesSwiftCodable() {
        val swift = """{"id":"A1","version":3,"queue":[{"word":"survey","stage":"review","hint":false,"spent":0}],""" +
            """"finished":787708800,"elapsed":12.5,"answered":2,"newWords":["evidence"],"oldWords":[],""" +
            """"spelling":{"correct":1,"total":1},"context":{"correct":0,"total":0},"errors":{},"deferred":[],""" +
            """"partial":{"evidence":{"seconds":4,"recall":2,"spelling":0}}}"""
        val round = WordRound.decode(swift)
        assertEquals(978_307_200.0 + 787_708_800, round.finished!!, 0.0)
        assertEquals(RoundCard("survey", WordStage.review), round.queue.single())
        assertEquals(2, round.partial["evidence"]!!.recall)
        val again = WordRound.decode(round.encode())
        assertEquals(round.finished, again.finished)
        assertTrue(round.encode().contains("\"finished\":7.877088E8") || round.encode().contains("\"finished\":787708800"))
        assertFalse(round.encode().contains("otherResults"))
    }
}

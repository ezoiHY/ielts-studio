package local.ieltsstudio.core

import local.ieltsstudio.core.words.WordRound
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Opens a copy of a study.db written by the Mac app. Skipped unless `-Pmac.studydb=<copy>` is given.
 * Never point it at the live database: the store creates missing tables and may write.
 *
 *     sqlite3 "file:$HOME/Library/Application Support/IELTSStudio/study.db?mode=ro" ".backup /tmp/study-copy.db"
 *     ./gradlew :core:test -Pmac.studydb=/tmp/study-copy.db
 */
class MacDatabaseTest : StoreTestBase() {

    @Test
    fun opensMacStudyDatabase() {
        val path = System.getProperty("mac.studydb").orEmpty()
        assumeTrue("set -Pmac.studydb to a copy of the Mac study.db", path.isNotEmpty() && File(path).exists())
        val store = store(path)
        val reviews = store.db.scalarInt("SELECT COUNT(*) FROM word_reviews") ?: 0
        val dashboard = store.roundDashboard()
        // Every saved round decodes, including the Swift-encoded dates.
        for (row in store.db.query("SELECT state FROM word_rounds")) WordRound.decode(row.string("state")!!)
        val learned = store.db.scalarInt("SELECT COUNT(DISTINCT word) FROM word_reviews") ?: 0
        assertEquals(learned, dashboard.day.memory.size)
        println("Mac study.db: $reviews reviews, ${dashboard.day.memory.size} words learned, " +
            "${dashboard.day.due.size} due, streak ${store.learningStreak()}, next round: ${dashboard.subtitle}")
    }
}

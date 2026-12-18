package local.ieltsstudio.core.sync

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import local.ieltsstudio.core.Days
import local.ieltsstudio.core.StoreTestBase
import local.ieltsstudio.core.store.SqlDb
import local.ieltsstudio.core.store.StudyStore
import local.ieltsstudio.core.words.VocabGrade
import local.ieltsstudio.core.words.WordRound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class SyncFilesTest : StoreTestBase() {
    private val start = Days.at(9)
    private val driver = BundledSQLiteDriver()

    /** A phone with one finished round and a second one left after two answers. */
    private fun phone(): Pair<StudyStore, WordRound> {
        val db = store(tempDb().path)
        var round = db.openRound(db.roundDashboard(on = start))
        var i = 0
        while (round.current != null) {
            round = db.prepareCard(round)
            i += 1
            round = db.recordRound(round, VocabGrade.Good, 5.0, emptyMap(), at = start + i * 5)
        }
        val next = db.roundDashboard(on = start + 600)
        var open = db.openRound(next)
        repeat(2) { k ->
            open = db.prepareCard(open)
            open = db.recordRound(open, VocabGrade.Good, 5.0, next.day.memory, at = start + 600 + k * 5)
        }
        // A frozen plan from an earlier day.
        db.db.execute("INSERT OR IGNORE INTO word_plans(day,plan) VALUES(?,'{}')", listOf(Days.startOfDay(start) - 86400))
        return db to open
    }

    /** What the Mac sends back: the upload with its unfinished round removed (PhoneSync.snapshot), then [edit]. */
    private fun macCopy(upload: File, edit: (SqlDb) -> Unit = {}): File {
        val snapshot = tempDb()
        upload.copyTo(snapshot, overwrite = true)
        SqlDb(driver.open(snapshot.path)).use { db ->
            db.execute("DELETE FROM word_rounds WHERE finished IS NULL")
            edit(db)
        }
        return snapshot
    }

    private fun upload(db: StudyStore): File = tempDb().also { SyncFiles.export(db.db, it) }

    @Test
    fun adoptKeepsThePhonesRoundAndAddsTheMacsRecords() {
        val (db, open) = phone()
        val reviews = db.db.scalarInt("SELECT count(*) FROM word_reviews")!!
        val steps = db.db.scalarInt("SELECT count(*) FROM word_steps")!!
        assertTrue(reviews > 0)
        val upload = upload(db)
        val snapshot = macCopy(upload) { mac ->
            mac.execute(
                """INSERT INTO word_reviews(word,at,grade,mode,seconds,fresh,stability,difficulty,due)
                   VALUES('accommodation',?,3,'recall',4,1,2.3,5.0,?)""",
                listOf(start - 86400, start),
            )
            mac.execute(
                """INSERT INTO word_rounds(id,version,finished,state)
                   SELECT 'mac-round',version,finished-100,replace(state,id,'mac-round') FROM word_rounds
                   WHERE finished IS NOT NULL LIMIT 1""",
            )
            // An unfinished round from the Mac must never reach the phone.
            mac.execute("INSERT INTO word_rounds(id,version,finished,state) VALUES('mac-open',1,NULL,'{}')")
        }
        assertEquals(Incoming(reviews = 1, rounds = 1), SyncFiles.adopt(driver, snapshot, upload))
        db.close()

        val adopted = store(snapshot.path)
        assertEquals(reviews + 1, adopted.db.scalarInt("SELECT count(*) FROM word_reviews"))
        assertEquals(steps, adopted.db.scalarInt("SELECT count(*) FROM word_steps"))
        assertEquals(0, adopted.db.scalarInt("SELECT count(*) FROM word_rounds WHERE id='mac-open'"))
        val info = adopted.roundDashboard(on = start + 700)
        assertTrue(info.resuming)
        val resumed = adopted.openRound(info)
        assertEquals(open.id, resumed.id)
        assertEquals(open.answered, resumed.answered)
        assertEquals(open.queue, resumed.queue)
        adopted.close()
    }

    @Test
    fun adoptRefusesACopyThatLostPhoneRecords() {
        val (db, _) = phone()
        val upload = upload(db)
        val losses = listOf(
            "DELETE FROM word_reviews WHERE id=(SELECT max(id) FROM word_reviews)",
            "DELETE FROM word_skill_steps WHERE rowid=(SELECT max(rowid) FROM word_skill_steps)",
            "DELETE FROM word_steps WHERE rowid=(SELECT max(rowid) FROM word_steps)",
            "DELETE FROM word_rounds WHERE finished IS NOT NULL",
            "DELETE FROM word_plans",
            "UPDATE word_sentences SET used=NULL",
        )
        for (loss in losses) {
            val snapshot = macCopy(upload) { it.execute(loss) }
            val error = assertThrows(loss, SyncException::class.java) { SyncFiles.adopt(driver, snapshot, upload) }
            assertTrue(error.message!!.startsWith("Mac 返回的记录不完整"))
            // A refused copy is left as it was: the phone's round was not added.
            SqlDb(driver.open(snapshot.path)).use {
                assertEquals(0, it.scalarInt("SELECT count(*) FROM word_rounds WHERE finished IS NULL"))
            }
        }
        db.close()
    }

    @Test
    fun adoptRefusesFilesThatAreNotStudyRecords() {
        val (db, _) = phone()
        val upload = upload(db)
        db.close()
        val text = tempDb().apply { writeText("<html>not a database</html>".repeat(10)) }
        assertEquals(
            "Mac 返回的不是数据库文件，已保留手机上的记录。",
            assertThrows(SyncException::class.java) { SyncFiles.adopt(driver, text, upload) }.message,
        )
        val other = tempDb()
        SqlDb(driver.open(other.path)).use { it.execute("CREATE TABLE notes(text TEXT)") }
        assertEquals(
            "Mac 返回的不是 IELTS Studio 的学习记录，已保留手机上的记录。",
            assertThrows(SyncException::class.java) { SyncFiles.adopt(driver, other, upload) }.message,
        )
        assertFalse(File(upload.path + "-journal").exists())
    }
}

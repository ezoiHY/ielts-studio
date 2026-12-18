package local.ieltsstudio.core.sync

import androidx.sqlite.SQLiteDriver
import local.ieltsstudio.core.store.SqlDb
import java.io.File

/** What the Mac's copy holds that the phone did not have before the sync. */
data class Incoming(val reviews: Int, val rounds: Int) {
    val isEmpty: Boolean get() = reviews == 0 && rounds == 0
}

/**
 * The phone's side of a sync. The phone uploads a copy of its whole study.db, the Mac merges it
 * into its own (PhoneSync.swift) and answers with a copy of the result, which replaces the
 * phone's database once [adopt] has checked it.
 */
object SyncFiles {
    /** Tables the phone writes, plus the ones whose unfinished rows the Mac leaves out. */
    private val TABLES = listOf(
        "word_reviews", "word_rounds", "word_steps", "word_skill_steps", "word_plans", "word_sentences",
        "word_use_rounds", "daily_briefs",
    )

    /** Rows uploaded by the phone that the Mac's copy lacks. Each count must be zero. */
    private val MISSING = listOf(
        "SELECT count(*) FROM phone.word_reviews p WHERE NOT EXISTS (SELECT 1 FROM main.word_reviews m WHERE m.word=p.word AND m.at=p.at)",
        "SELECT count(*) FROM phone.word_steps p WHERE NOT EXISTS (SELECT 1 FROM main.word_steps m WHERE m.round_id=p.round_id AND m.step=p.step)",
        "SELECT count(*) FROM phone.word_skill_steps p WHERE NOT EXISTS (SELECT 1 FROM main.word_skill_steps m WHERE m.round_id=p.round_id AND m.step=p.step)",
        "SELECT count(*) FROM phone.word_rounds p WHERE NOT EXISTS (SELECT 1 FROM main.word_rounds m WHERE m.id=p.id)",
        "SELECT count(*) FROM phone.word_plans p WHERE NOT EXISTS (SELECT 1 FROM main.word_plans m WHERE m.day=p.day)",
        """SELECT count(*) FROM phone.word_sentences p WHERE NOT EXISTS (SELECT 1 FROM main.word_sentences m
           WHERE m.fingerprint=p.fingerprint AND (p.used IS NULL OR m.used IS NOT NULL))""",
    )

    private const val INCOMPLETE = "Mac 返回的记录不完整，已保留手机上的记录。请在 Mac 上更新到最新版后再同步。"

    /** A consistent single-file copy of the database, for upload. */
    fun export(db: SqlDb, target: File) {
        target.parentFile?.mkdirs()
        target.delete()
        db.execute("VACUUM INTO ?", listOf(target.path))
    }

    /**
     * Checks the Mac's copy before it replaces the phone's database: everything the phone
     * uploaded must be in it. The Mac leaves unfinished rounds out, so the phone's own
     * unfinished round goes back in, and the learner resumes where they stopped.
     * Throws [SyncException] and leaves the phone's database alone when the copy will not do.
     */
    fun adopt(driver: SQLiteDriver, snapshot: File, upload: File): Incoming {
        if (!isDatabase(snapshot)) throw SyncException("Mac 返回的不是数据库文件，已保留手机上的记录。")
        val db = SqlDb(driver.open(snapshot.path))
        try {
            val check = db.query("PRAGMA quick_check").firstOrNull()?.values?.values?.firstOrNull()
            if (check != "ok") throw SyncException("Mac 返回的数据库已损坏，已保留手机上的记录。")
            val names = db.query("SELECT name FROM sqlite_master WHERE type='table'").mapNotNull { it.string("name") }.toSet()
            if (!names.containsAll(TABLES)) throw SyncException("Mac 返回的不是 IELTS Studio 的学习记录，已保留手机上的记录。")
            db.execute("ATTACH DATABASE ? AS phone", listOf(upload.path))
            try {
                db.execute("BEGIN IMMEDIATE")
                try {
                    // Only one device may hold a round open. The Mac keeps its own; the phone keeps its own.
                    db.executeScript(listOf(
                        "DELETE FROM main.word_rounds WHERE finished IS NULL",
                        "DELETE FROM main.word_use_rounds WHERE finished IS NULL",
                        "DELETE FROM main.daily_briefs WHERE finished IS NULL",
                        """INSERT INTO main.word_rounds(id,version,finished,state)
                           SELECT id,version,finished,state FROM phone.word_rounds WHERE finished IS NULL""",
                    ))
                    if (MISSING.any { (db.scalarLong(it) ?: 1L) > 0 }) throw SyncException(INCOMPLETE)
                    val incoming = Incoming(
                        reviews = count(db, """SELECT count(*) FROM main.word_reviews m
                            WHERE NOT EXISTS (SELECT 1 FROM phone.word_reviews p WHERE p.word=m.word AND p.at=m.at)"""),
                        rounds = count(db, """SELECT count(*) FROM main.word_rounds m
                            WHERE m.finished IS NOT NULL AND NOT EXISTS (SELECT 1 FROM phone.word_rounds p WHERE p.id=m.id)"""),
                    )
                    db.execute("COMMIT")
                    return incoming
                } catch (e: Exception) {
                    runCatching { db.execute("ROLLBACK") }
                    throw e
                }
            } finally {
                runCatching { db.execute("DETACH DATABASE phone") }
            }
        } finally {
            db.close()
        }
    }

    private fun count(db: SqlDb, sql: String) = db.scalarLong(sql)?.toInt() ?: 0

    private fun isDatabase(file: File): Boolean {
        if (!file.isFile || file.length() < 100) return false
        val head = ByteArray(16)
        file.inputStream().use { if (it.read(head) != head.size) return false }
        return head.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))
    }
}

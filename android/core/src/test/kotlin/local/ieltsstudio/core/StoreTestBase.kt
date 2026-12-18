package local.ieltsstudio.core

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import local.ieltsstudio.core.store.StudyStore
import local.ieltsstudio.core.words.TextSource
import local.ieltsstudio.core.words.Words
import org.junit.BeforeClass
import java.io.File

/** Loads the shared WordBank files that the Mac app and the APK both bundle. */
abstract class StoreTestBase {
    companion object {
        @BeforeClass
        @JvmStatic
        fun loadWords() {
            val dir = File(requireNotNull(System.getProperty("wordbank.dir")) { "wordbank.dir is not set" })
            Words.load(TextSource.directory(dir))
        }
    }

    protected fun store(path: String = ":memory:") = StudyStore.open(BundledSQLiteDriver(), path)

    protected fun noon(offset: Int = 0): Epoch = Days.at(12, 0, offset)

    protected fun tempDb(): File =
        File.createTempFile("study", ".db").also { it.delete(); it.deleteOnExit() }
}
